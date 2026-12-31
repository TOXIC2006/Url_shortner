package com.urlshortener.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.urlshortener.util.CachedUrl;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;

@Slf4j
@Service
public class TieredUrlCache {

    private static final String REDIS_KEY_PREFIX = "url:";

    private final Cache<String, CachedUrl> l1Cache;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final ObjectMapper objectMapper;
    private final boolean redisEnabled;
    private final long redisTtlMinutes;

    public TieredUrlCache(
            Cache<String, CachedUrl> l1Cache,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectMapper objectMapper,
            @Value("${app.redis.enabled:false}") boolean redisEnabled,
            @Value("${app.cache.redis-ttl-minutes:60}") long redisTtlMinutes) {
        this.l1Cache = l1Cache;
        this.redisTemplateProvider = redisTemplateProvider;
        this.objectMapper = objectMapper;
        this.redisEnabled = redisEnabled;
        this.redisTtlMinutes = redisTtlMinutes;
    }

    public CachedUrl get(String shortCode) {
        CachedUrl l1 = l1Cache.getIfPresent(shortCode);
        if (l1 != null) {
            return l1;
        }
        if (!redisEnabled) {
            return null;
        }
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return null;
        }
        try {
            String raw = redis.opsForValue().get(REDIS_KEY_PREFIX + shortCode);
            if (raw == null) {
                return null;
            }
            CachedUrl l2 = objectMapper.readValue(raw, CachedUrl.class);
            l1Cache.put(shortCode, l2);
            return l2;
        } catch (Exception ex) {
            log.warn("Redis L2 read failed for shortCode={}, falling back to DB", shortCode, ex);
            return null;
        }
    }

    public void put(String shortCode, CachedUrl cachedUrl) {
        l1Cache.put(shortCode, cachedUrl);
        if (!redisEnabled) {
            return;
        }
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        Duration ttl = computeRedisTtl(cachedUrl.expiresAt());
        if (ttl.isZero() || ttl.isNegative()) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(cachedUrl);
            redis.opsForValue().set(REDIS_KEY_PREFIX + shortCode, json, ttl);
        } catch (Exception ex) {
            log.warn("Redis L2 write failed for shortCode={}", shortCode, ex);
        }
    }

    public void invalidate(String shortCode) {
        l1Cache.invalidate(shortCode);
        if (!redisEnabled) {
            return;
        }
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        try {
            redis.delete(REDIS_KEY_PREFIX + shortCode);
        } catch (Exception ex) {
            log.warn("Redis L2 invalidate failed for shortCode={}", shortCode, ex);
        }
    }

    private Duration computeRedisTtl(LocalDateTime expiresAt) {
        Duration defaultTtl = Duration.ofMinutes(redisTtlMinutes);
        if (expiresAt == null) {
            return defaultTtl;
        }
        Duration remaining = Duration.between(LocalDateTime.now(), expiresAt);
        return remaining.compareTo(defaultTtl) < 0 ? remaining : defaultTtl;
    }
}
