<?php
declare(strict_types=1);

function kino_server_now_ms(): int
{
    return (int)round(microtime(true) * 1000.0);
}

function kino_validate_fingerprint($value): ?string
{
    if (!is_string($value)) {
        return null;
    }
    $trimmed = strtolower(trim($value));
    // Kino's v2 identifier contains the file size and two SHA-256 digests.
    if ($trimmed === '' || strlen($trimmed) > 160) {
        return null;
    }
    if (!preg_match('/^[a-z0-9:_-]{8,160}$/', $trimmed)) {
        return null;
    }
    return $trimmed;
}

function kino_validate_fallback_key($value): ?string
{
    if ($value === null || $value === '') {
        return null;
    }
    if (!is_string($value)) {
        return null;
    }
    $trimmed = strtolower(trim($value));
    if ($trimmed === '' || strlen($trimmed) > 191) {
        return null;
    }
    // Must strictly match "<normalized_series_title>|s<digits>e<digits>" so unrelated files never merge
    if (!preg_match('/^[a-z0-9][a-z0-9 ]{1,160}\|s\d{1,3}e\d{1,4}$/', $trimmed)) {
        return null;
    }
    return $trimmed;
}

function kino_validate_series_key($value): ?string
{
    if (!is_string($value)) {
        return null;
    }
    $trimmed = strtolower(trim($value));
    if (strlen($trimmed) < 2 || strlen($trimmed) > 191) {
        return null;
    }
    if (!preg_match('/^[a-z0-9 _:\-\.]{2,191}$/', $trimmed)) {
        return null;
    }
    return $trimmed;
}

function kino_sanitize_device_name($value, string $fallbackDeviceId): string
{
    $raw = is_string($value) ? trim($value) : '';
    if ($raw === '') {
        $raw = $fallbackDeviceId;
    }
    $clean = preg_replace('/[^\p{L}\p{N}\s\-_\.\(\)]/u', '', $raw) ?? $fallbackDeviceId;
    $clean = trim($clean);
    if ($clean === '') {
        $clean = $fallbackDeviceId;
    }
    return mb_substr($clean, 0, 80);
}

/**
 * Applies incoming progress updates using authoritative SERVER timestamps and
 * never allowing an older position to overwrite a newer server state.
 */
function kino_apply_progress_updates(PDO $pdo, array $updates, string $deviceName, int $serverNowMs): array
{
    $applied = 0;
    $skippedStale = 0;
    $rejected = 0;

    $findByFp = $pdo->prepare('SELECT * FROM sync_progress WHERE fingerprint = :fp LIMIT 1');
    $findByFallback = $pdo->prepare(
        'SELECT * FROM sync_progress WHERE fallback_key = :fk ORDER BY server_updated_at_ms DESC LIMIT 1'
    );

    $insertStmt = $pdo->prepare(
        'INSERT INTO sync_progress
            (fingerprint, fallback_key, position_ms, duration_ms, is_watched, hidden_from_continue,
             last_played_at_ms, updated_by_device, server_updated_at_ms)
         VALUES
            (:fp, :fk, :pos, :dur, :watched, :hidden, :played, :dev, :srv_ms)
         ON DUPLICATE KEY UPDATE
            fallback_key = COALESCE(VALUES(fallback_key), fallback_key),
            position_ms = VALUES(position_ms),
            duration_ms = VALUES(duration_ms),
            is_watched = VALUES(is_watched),
            hidden_from_continue = VALUES(hidden_from_continue),
            last_played_at_ms = VALUES(last_played_at_ms),
            updated_by_device = VALUES(updated_by_device),
            server_updated_at_ms = VALUES(server_updated_at_ms)'
    );

    $updateByFallback = $pdo->prepare(
        'UPDATE sync_progress
         SET position_ms = :pos,
             duration_ms = :dur,
             is_watched = :watched,
             hidden_from_continue = :hidden,
             last_played_at_ms = :played,
             updated_by_device = :dev,
             server_updated_at_ms = :srv_ms
         WHERE fallback_key = :fk AND server_updated_at_ms < :previous_srv_ms'
    );

    foreach (array_slice($updates, 0, 500) as $item) {
        if (!is_array($item)) {
            $rejected++;
            continue;
        }
        $fp = kino_validate_fingerprint($item['fingerprint'] ?? null);
        if ($fp === null) {
            $rejected++;
            continue;
        }
        $fk = kino_validate_fallback_key($item['fallback_key'] ?? null);
        $posMs = max(0, (int)($item['position_ms'] ?? 0));
        $durMs = max(0, (int)($item['duration_ms'] ?? 0));
        if ($durMs > 0 && $posMs > $durMs) {
            $posMs = $durMs;
        }
        $isWatched = !empty($item['is_watched']) ? 1 : 0;
        $hidden = !empty($item['hidden_from_continue']) ? 1 : 0;
        $lastPlayedMs = max(0, (int)($item['last_played_at_ms'] ?? 0));
        $baseServerMs = max(0, (int)($item['base_server_updated_at_ms'] ?? 0));
        $explicitReset = !empty($item['explicit_reset']);

        // Locate existing authoritative record (fingerprint primary, fallback_key secondary)
        $findByFp->execute([':fp' => $fp]);
        $existing = $findByFp->fetch();
        if (!$existing && $fk !== null) {
            $findByFallback->execute([':fk' => $fk]);
            $existing = $findByFallback->fetch();
        }

        if ($existing) {
            $existingServerMs = (int)$existing['server_updated_at_ms'];
            $existingPos = (int)$existing['position_ms'];
            $existingWatched = (int)$existing['is_watched'];

            // Conflict check: if another device wrote AFTER this client's last known server timestamp,
            // never let an older/smaller position overwrite a newer server state.
            if ($existingServerMs > $baseServerMs) {
                $isForwardProgress =
                    ($isWatched === 1 && $existingWatched === 0) ||
                    ($isWatched === $existingWatched && $posMs > $existingPos) ||
                    $explicitReset;
                if (!$isForwardProgress) {
                    $skippedStale++;
                    continue;
                }
            }
        }

        $stampMs = max($serverNowMs, $existing ? ((int)$existing['server_updated_at_ms'] + 1) : $serverNowMs);
        $insertStmt->execute([
            ':fp' => $fp,
            ':fk' => $fk,
            ':pos' => $posMs,
            ':dur' => $durMs,
            ':watched' => $isWatched,
            ':hidden' => $hidden,
            ':played' => $lastPlayedMs,
            ':dev' => $deviceName,
            ':srv_ms' => $stampMs,
        ]);

        // Also propagate to any sibling release matching the exact same series|sXXeYY fallback_key
        if ($fk !== null) {
            $updateByFallback->execute([
                ':pos' => $posMs,
                ':dur' => $durMs,
                ':watched' => $isWatched,
                ':hidden' => $hidden,
                ':played' => $lastPlayedMs,
                ':dev' => $deviceName,
                ':srv_ms' => $stampMs,
                ':previous_srv_ms' => $stampMs,
                ':fk' => $fk,
            ]);
        }
        $applied++;
    }

    return [
        'applied' => $applied,
        'skipped_stale' => $skippedStale,
        'rejected' => $rejected,
    ];
}

function kino_apply_series_overrides(PDO $pdo, array $overrides, string $deviceName, int $serverNowMs): array
{
    $applied = 0;
    $skippedStale = 0;
    $rejected = 0;

    $findStmt = $pdo->prepare('SELECT * FROM sync_series_overrides WHERE series_key = :sk LIMIT 1');
    $upsertStmt = $pdo->prepare(
        'INSERT INTO sync_series_overrides
            (series_key, custom_title, custom_cover_choice, tmdb_id, updated_by_device, server_updated_at_ms)
         VALUES
            (:sk, :title, :cover, :tmdb, :dev, :srv_ms)
         ON DUPLICATE KEY UPDATE
            custom_title = VALUES(custom_title),
            custom_cover_choice = VALUES(custom_cover_choice),
            tmdb_id = VALUES(tmdb_id),
            updated_by_device = VALUES(updated_by_device),
            server_updated_at_ms = VALUES(server_updated_at_ms)'
    );

    foreach (array_slice($overrides, 0, 200) as $item) {
        if (!is_array($item)) {
            $rejected++;
            continue;
        }
        $sk = kino_validate_series_key($item['series_key'] ?? null);
        if ($sk === null) {
            $rejected++;
            continue;
        }
        $customTitle = isset($item['custom_title']) && is_string($item['custom_title'])
            ? mb_substr(trim($item['custom_title']), 0, 191)
            : null;
        if ($customTitle === '') {
            $customTitle = null;
        }
        $customCover = isset($item['custom_cover_choice']) && is_string($item['custom_cover_choice'])
            ? mb_substr(trim($item['custom_cover_choice']), 0, 512)
            : null;
        if ($customCover === '') {
            $customCover = null;
        }
        $tmdbId = isset($item['tmdb_id']) && is_numeric($item['tmdb_id']) && (int)$item['tmdb_id'] > 0
            ? (int)$item['tmdb_id']
            : null;
        $baseServerMs = max(0, (int)($item['base_server_updated_at_ms'] ?? 0));

        $findStmt->execute([':sk' => $sk]);
        $existing = $findStmt->fetch();
        if ($existing && (int)$existing['server_updated_at_ms'] > $baseServerMs) {
            $skippedStale++;
            continue;
        }

        $stampMs = max($serverNowMs, $existing ? ((int)$existing['server_updated_at_ms'] + 1) : $serverNowMs);
        $upsertStmt->execute([
            ':sk' => $sk,
            ':title' => $customTitle,
            ':cover' => $customCover,
            ':tmdb' => $tmdbId,
            ':dev' => $deviceName,
            ':srv_ms' => $stampMs,
        ]);
        $applied++;
    }

    return [
        'applied' => $applied,
        'skipped_stale' => $skippedStale,
        'rejected' => $rejected,
    ];
}

function kino_fetch_changes(PDO $pdo, int $sinceServerMs): array
{
    $progStmt = $pdo->prepare(
        'SELECT fingerprint, fallback_key, position_ms, duration_ms, is_watched,
                hidden_from_continue, last_played_at_ms, updated_by_device, server_updated_at_ms
         FROM sync_progress
         WHERE server_updated_at_ms > :since
         ORDER BY server_updated_at_ms ASC
         LIMIT 2000'
    );
    $progStmt->execute([':since' => max(0, $sinceServerMs)]);
    $progressRows = array_map(static function (array $r): array {
        return [
            'fingerprint' => (string)$r['fingerprint'],
            'fallback_key' => $r['fallback_key'] !== null ? (string)$r['fallback_key'] : null,
            'position_ms' => (int)$r['position_ms'],
            'duration_ms' => (int)$r['duration_ms'],
            'is_watched' => ((int)$r['is_watched']) === 1,
            'hidden_from_continue' => ((int)$r['hidden_from_continue']) === 1,
            'last_played_at_ms' => (int)$r['last_played_at_ms'],
            'updated_by_device' => (string)$r['updated_by_device'],
            'server_updated_at_ms' => (int)$r['server_updated_at_ms'],
        ];
    }, $progStmt->fetchAll());

    $ovStmt = $pdo->prepare(
        'SELECT series_key, custom_title, custom_cover_choice, tmdb_id,
                updated_by_device, server_updated_at_ms
         FROM sync_series_overrides
         WHERE server_updated_at_ms > :since
         ORDER BY server_updated_at_ms ASC
         LIMIT 1000'
    );
    $ovStmt->execute([':since' => max(0, $sinceServerMs)]);
    $overrideRows = array_map(static function (array $r): array {
        return [
            'series_key' => (string)$r['series_key'],
            'custom_title' => $r['custom_title'] !== null ? (string)$r['custom_title'] : null,
            'custom_cover_choice' => $r['custom_cover_choice'] !== null ? (string)$r['custom_cover_choice'] : null,
            'tmdb_id' => $r['tmdb_id'] !== null ? (int)$r['tmdb_id'] : null,
            'updated_by_device' => (string)$r['updated_by_device'],
            'server_updated_at_ms' => (int)$r['server_updated_at_ms'],
        ];
    }, $ovStmt->fetchAll());

    return [
        'progress_items' => $progressRows,
        'series_overrides' => $overrideRows,
    ];
}
