-- Kino Cross-Device Sync — MySQL Schema (cPanel / phpMyAdmin)
-- Compatible with MySQL 5.7+, MySQL 8.0+, and MariaDB 10.3+
-- Import this file into your newly created cPanel database via phpMyAdmin.

SET NAMES utf8mb4;
SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS `sync_progress` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `fingerprint` VARCHAR(160) NOT NULL,
    `fallback_key` VARCHAR(191) DEFAULT NULL,
    `position_ms` BIGINT UNSIGNED NOT NULL DEFAULT 0,
    `duration_ms` BIGINT UNSIGNED NOT NULL DEFAULT 0,
    `is_watched` TINYINT(1) NOT NULL DEFAULT 0,
    `hidden_from_continue` TINYINT(1) NOT NULL DEFAULT 0,
    `last_played_at_ms` BIGINT UNSIGNED NOT NULL DEFAULT 0,
    `updated_by_device` VARCHAR(80) NOT NULL DEFAULT '',
    `server_updated_at_ms` BIGINT UNSIGNED NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_fingerprint` (`fingerprint`),
    KEY `idx_fallback_key` (`fallback_key`),
    KEY `idx_server_updated` (`server_updated_at_ms`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `sync_series_overrides` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `series_key` VARCHAR(191) NOT NULL,
    `custom_title` VARCHAR(191) DEFAULT NULL,
    `custom_cover_choice` VARCHAR(512) DEFAULT NULL,
    `tmdb_id` INT UNSIGNED DEFAULT NULL,
    `updated_by_device` VARCHAR(80) NOT NULL DEFAULT '',
    `server_updated_at_ms` BIGINT UNSIGNED NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_series_key` (`series_key`),
    KEY `idx_series_server_updated` (`server_updated_at_ms`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `sync_rate_limits` (
    `bucket_key` VARCHAR(128) NOT NULL,
    `window_start_sec` INT UNSIGNED NOT NULL,
    `request_count` INT UNSIGNED NOT NULL DEFAULT 1,
    PRIMARY KEY (`bucket_key`),
    KEY `idx_window_start` (`window_start_sec`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
