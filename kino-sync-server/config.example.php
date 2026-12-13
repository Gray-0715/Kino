<?php
declare(strict_types=1);

/**
 * Kino Sync Server Configuration Template.
 *
 * 1. Copy this file to `config.php` on your cPanel server (NEVER commit `config.php` to Git).
 * 2. Fill in your cPanel MySQL database credentials.
 * 3. Generate one unique 64-character random hex secret token per device (phone, tablet, Windows PC).
 *    Example command (PowerShell / Linux / macOS):
 *      python3 -c "import secrets; print(secrets.token_hex(32))"
 * 4. Enter the matching device token in each Kino app under Settings -> Cross-Device Sync.
 */
return [
    // MySQL database connection (from cPanel -> MySQL Databases)
    'db_host' => 'localhost',
    'db_port' => 3306,
    'db_name' => 'cpaneluser_kino_sync',
    'db_user' => 'cpaneluser_kino',
    'db_pass' => 'REPLACE_WITH_STRONG_DB_PASSWORD',

    // One long random secret token per device (minimum 32 characters recommended).
    // Map: 'device_id' => 'secret_token'
    'device_tokens' => [
        'galaxy-s25' => 'REPLACE_WITH_64_HEX_TOKEN_FOR_PHONE',
        'galaxy-tab' => 'REPLACE_WITH_64_HEX_TOKEN_FOR_TABLET',
        'windows-pc' => 'REPLACE_WITH_64_HEX_TOKEN_FOR_DESKTOP',
    ],

    // Require HTTPS for all API requests (keep true in production on cPanel!)
    'require_https' => true,

    // Basic sliding-window rate limit per device/IP
    'rate_limit_max_requests' => 60,
    'rate_limit_window_seconds' => 60,

    // Maximum JSON payload size in bytes (512 KB)
    'max_body_bytes' => 524288,
];
