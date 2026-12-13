<?php
declare(strict_types=1);

function kino_is_https(): bool
{
    if (!empty($_SERVER['HTTPS']) && strtolower((string)$_SERVER['HTTPS']) !== 'off') {
        return true;
    }
    if (isset($_SERVER['SERVER_PORT']) && (int)$_SERVER['SERVER_PORT'] === 443) {
        return true;
    }
    $forwardedProto = strtolower((string)($_SERVER['HTTP_X_FORWARDED_PROTO'] ?? ''));
    if ($forwardedProto === 'https') {
        return true;
    }
    $cfVisitor = (string)($_SERVER['HTTP_CF_VISITOR'] ?? '');
    if ($cfVisitor !== '' && stripos($cfVisitor, '"https"') !== false) {
        return true;
    }
    return false;
}

function kino_extract_bearer_token(): string
{
    $header = '';
    if (!empty($_SERVER['HTTP_AUTHORIZATION'])) {
        $header = (string)$_SERVER['HTTP_AUTHORIZATION'];
    } elseif (!empty($_SERVER['REDIRECT_HTTP_AUTHORIZATION'])) {
        $header = (string)$_SERVER['REDIRECT_HTTP_AUTHORIZATION'];
    } elseif (function_exists('apache_request_headers')) {
        $headers = apache_request_headers();
        if (is_array($headers)) {
            foreach ($headers as $k => $v) {
                if (strtolower((string)$k) === 'authorization') {
                    $header = (string)$v;
                    break;
                }
            }
        }
    }

    if (preg_match('/^\s*Bearer\s+(.+)\s*$/i', $header, $m)) {
        return trim($m[1]);
    }

    // Secondary header fallback for cPanel hosts that strip Authorization
    if (!empty($_SERVER['HTTP_X_KINO_TOKEN'])) {
        return trim((string)$_SERVER['HTTP_X_KINO_TOKEN']);
    }

    return '';
}

/**
 * Authenticates the request against configured per-device secret tokens using constant-time comparison.
 * Returns the authenticated device ID on success, or null on failure.
 */
function kino_authenticate_device(array $config): ?string
{
    $provided = kino_extract_bearer_token();
    if ($provided === '' || strlen($provided) < 16) {
        return null;
    }
    $tokens = $config['device_tokens'] ?? [];
    if (!is_array($tokens)) {
        return null;
    }
    $matchedDevice = null;
    foreach ($tokens as $deviceId => $secret) {
        if (!is_string($secret) || strlen($secret) < 16) {
            continue;
        }
        if (str_starts_with($secret, 'REPLACE_WITH_')) {
            continue;
        }
        if (hash_equals($secret, $provided)) {
            $matchedDevice = (string)$deviceId;
        }
    }
    return $matchedDevice;
}
