-- MySQL 8 Schema for URL Shortener
CREATE DATABASE IF NOT EXISTS url_shortener
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

USE url_shortener;

CREATE TABLE IF NOT EXISTS url_mapping (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    original_url VARCHAR(2048) NOT NULL,
    short_code VARCHAR(20) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at DATETIME(6) NULL,
    click_count BIGINT NOT NULL DEFAULT 0,
    last_accessed_at DATETIME(6) NULL,

    UNIQUE KEY uk_url_mapping_short_code (short_code),
    KEY idx_url_mapping_expires_at (expires_at),
    KEY idx_url_mapping_created_at (created_at),
    KEY idx_url_mapping_original_url (original_url(255))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
