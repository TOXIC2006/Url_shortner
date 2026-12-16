package com.urlshortener.util;

import java.time.LocalDateTime;

public record CachedUrl(String originalUrl, LocalDateTime expiresAt) {

    public boolean isExpired() {
        return expiresAt != null && expiresAt.isBefore(LocalDateTime.now());
    }
}
