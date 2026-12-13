<?php
declare(strict_types=1);

header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: no-store, no-cache, must-revalidate');

require_once __DIR__ . '/db.php';
require_once __DIR__ . '/auth.php';
require_once __DIR__ . '/rate_limit.php';
require_once __DIR__ . '/sync_logic.php';

function kino_json_response(int $status, array $payload): void
{
    http_response_code($status);
    echo json_encode($payload, JSON_UNESCAPED_SLASHES | JSON_UNESCAPED_UNICODE);
    exit;
}

$configPath = __DIR__ . '/config.php';
if (!is_file($configPath)) {
    kino_json_response(500, [
        'ok' => false,
        'error' => 'Server not configured: copy config.example.php to config.php and set your DB credentials and device tokens.',
    ]);
}

$config = require $configPath;
if (!is_array($config)) {
    kino_json_response(500, ['ok' => false, 'error' => 'Invalid config.php format.']);
}

if (!empty($config['require_https']) && !kino_is_https()) {
    kino_json_response(403, ['ok' => false, 'error' => 'HTTPS is required.']);
}

$deviceId = kino_authenticate_device($config);
if ($deviceId === null) {
    kino_json_response(401, ['ok' => false, 'error' => 'Invalid or missing device token.']);
}

try {
    $pdo = kino_connect_db($config);
} catch (Throwable $e) {
    kino_json_response(500, ['ok' => false, 'error' => 'Database connection failed. Check config.php credentials.']);
}

$clientIp = (string)($_SERVER['REMOTE_ADDR'] ?? 'unknown');
$maxReqs = max(10, (int)($config['rate_limit_max_requests'] ?? 60));
$windowSec = max(10, (int)($config['rate_limit_window_seconds'] ?? 60));

[$allowedToken, $retryToken] = kino_check_rate_limit($pdo, 'tok:' . $deviceId, $maxReqs, $windowSec);
[$allowedIp, $retryIp] = kino_check_rate_limit($pdo, 'ip:' . $clientIp, $maxReqs * 2, $windowSec);
if (!$allowedToken || !$allowedIp) {
    $retry = max($retryToken, $retryIp);
    header('Retry-After: ' . $retry);
    kino_json_response(429, ['ok' => false, 'error' => 'Rate limit exceeded. Retry later.', 'retry_after' => $retry]);
}

// Resolve REST action from clean path (/health, /sync, /pull, /push) OR ?action=...
$action = strtolower(trim((string)($_GET['action'] ?? '')));
if ($action === '') {
    $uriPath = (string)(parse_url((string)($_SERVER['REQUEST_URI'] ?? ''), PHP_URL_PATH) ?? '');
    $scriptDir = rtrim(str_replace('\\', '/', dirname((string)($_SERVER['SCRIPT_NAME'] ?? ''))), '/');
    if ($scriptDir !== '' && str_starts_with($uriPath, $scriptDir)) {
        $uriPath = substr($uriPath, strlen($scriptDir));
    }
    $uriPath = trim($uriPath, '/');
    if (str_starts_with($uriPath, 'index.php/')) {
        $uriPath = substr($uriPath, strlen('index.php/'));
    } elseif ($uriPath === 'index.php') {
        $uriPath = '';
    }
    $action = strtolower(explode('/', $uriPath)[0] ?? '');
}

$method = strtoupper((string)($_SERVER['REQUEST_METHOD'] ?? 'GET'));
$maxBody = max(4096, (int)($config['max_body_bytes'] ?? 524288));

function kino_read_json_body(int $maxBytes): array
{
    $raw = file_get_contents('php://input', false, null, 0, $maxBytes + 1);
    if ($raw === false || $raw === '') {
        return [];
    }
    if (strlen($raw) > $maxBytes) {
        kino_json_response(413, ['ok' => false, 'error' => 'Payload too large.']);
    }
    $decoded = json_decode($raw, true);
    if (!is_array($decoded)) {
        kino_json_response(400, ['ok' => false, 'error' => 'Invalid JSON body.']);
    }
    return $decoded;
}

$serverNowMs = kino_server_now_ms();

try {
    if ($action === '' || $action === 'health') {
        kino_json_response(200, [
            'ok' => true,
            'service' => 'kino-sync-server',
            'version' => '1.0.0',
            'device_id' => $deviceId,
            'server_time_ms' => $serverNowMs,
        ]);
    }

    if ($action === 'pull' && $method === 'GET') {
        $since = max(0, (int)($_GET['since_server_ms'] ?? 0));
        $changes = kino_fetch_changes($pdo, $since);
        kino_json_response(200, [
            'ok' => true,
            'server_time_ms' => $serverNowMs,
            'progress_items' => $changes['progress_items'],
            'series_overrides' => $changes['series_overrides'],
        ]);
    }

    if ($action === 'push' && $method === 'POST') {
        $body = kino_read_json_body($maxBody);
        $deviceName = kino_sanitize_device_name($body['device_name'] ?? null, $deviceId);
        $progUpdates = is_array($body['progress_updates'] ?? null) ? $body['progress_updates'] : [];
        $ovUpdates = is_array($body['series_overrides'] ?? null) ? $body['series_overrides'] : [];

        $pdo->beginTransaction();
        $progRes = kino_apply_progress_updates($pdo, $progUpdates, $deviceName, $serverNowMs);
        $ovRes = kino_apply_series_overrides($pdo, $ovUpdates, $deviceName, $serverNowMs);
        $pdo->commit();

        kino_json_response(200, [
            'ok' => true,
            'server_time_ms' => kino_server_now_ms(),
            'applied_progress' => $progRes['applied'],
            'skipped_stale_progress' => $progRes['skipped_stale'],
            'applied_overrides' => $ovRes['applied'],
            'skipped_stale_overrides' => $ovRes['skipped_stale'],
        ]);
    }

    if ($action === 'sync' && $method === 'POST') {
        $body = kino_read_json_body($maxBody);
        $deviceName = kino_sanitize_device_name($body['device_name'] ?? null, $deviceId);
        $since = max(0, (int)($body['since_server_ms'] ?? 0));
        $progUpdates = is_array($body['progress_updates'] ?? null) ? $body['progress_updates'] : [];
        $ovUpdates = is_array($body['series_overrides'] ?? null) ? $body['series_overrides'] : [];

        $pdo->beginTransaction();
        $progRes = kino_apply_progress_updates($pdo, $progUpdates, $deviceName, $serverNowMs);
        $ovRes = kino_apply_series_overrides($pdo, $ovUpdates, $deviceName, $serverNowMs);
        $pdo->commit();

        $changes = kino_fetch_changes($pdo, $since);

        kino_json_response(200, [
            'ok' => true,
            'server_time_ms' => kino_server_now_ms(),
            'applied_progress' => $progRes['applied'],
            'skipped_stale_progress' => $progRes['skipped_stale'],
            'applied_overrides' => $ovRes['applied'],
            'skipped_stale_overrides' => $ovRes['skipped_stale'],
            'progress_items' => $changes['progress_items'],
            'series_overrides' => $changes['series_overrides'],
        ]);
    }

    kino_json_response(404, ['ok' => false, 'error' => 'Unknown endpoint. Use /health, /sync, /pull, or /push.']);
} catch (Throwable $e) {
    if ($pdo->inTransaction()) {
        $pdo->rollBack();
    }
    kino_json_response(500, ['ok' => false, 'error' => 'Sync operation failed.']);
}
