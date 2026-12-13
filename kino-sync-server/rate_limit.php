<?php
declare(strict_types=1);

/**
 * Simple MySQL-backed fixed-window rate limiter suitable for cPanel shared hosting.
 * Returns [bool $allowed, int $retryAfterSeconds].
 */
function kino_check_rate_limit(PDO $pdo, string $bucketKey, int $maxRequests, int $windowSeconds): array
{
    $now = time();
    $windowStart = $now - ($now % max(1, $windowSeconds));
    $hashKey = hash('sha256', $bucketKey);

    // Opportunistic cleanup of expired buckets (~5% of requests)
    if (random_int(1, 20) === 1) {
        $cleanup = $pdo->prepare('DELETE FROM sync_rate_limits WHERE window_start_sec < :cutoff');
        $cleanup->execute([':cutoff' => $windowStart - $windowSeconds * 2]);
    }

    $select = $pdo->prepare('SELECT window_start_sec, request_count FROM sync_rate_limits WHERE bucket_key = :k LIMIT 1');
    $select->execute([':k' => $hashKey]);
    $row = $select->fetch();

    if (!$row || (int)$row['window_start_sec'] < $windowStart) {
        $upsert = $pdo->prepare(
            'INSERT INTO sync_rate_limits (bucket_key, window_start_sec, request_count)
             VALUES (:k, :ws, 1)
             ON DUPLICATE KEY UPDATE window_start_sec = VALUES(window_start_sec), request_count = 1'
        );
        $upsert->execute([':k' => $hashKey, ':ws' => $windowStart]);
        return [true, 0];
    }

    $count = (int)$row['request_count'];
    if ($count >= $maxRequests) {
        $retryAfter = max(1, ($windowStart + $windowSeconds) - $now);
        return [false, $retryAfter];
    }

    $inc = $pdo->prepare(
        'UPDATE sync_rate_limits SET request_count = request_count + 1 WHERE bucket_key = :k AND window_start_sec = :ws'
    );
    $inc->execute([':k' => $hashKey, ':ws' => $windowStart]);
    return [true, 0];
}
