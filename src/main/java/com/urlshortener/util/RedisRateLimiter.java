package com.urlshortener.util;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Component
@ConditionalOnProperty(name = "app.redis.enabled", havingValue = "true")
public class RedisRateLimiter implements RateLimiter {

    private static final String KEY_PREFIX = "ratelimit:";
    private static final DefaultRedisScript<Long> SLIDING_WINDOW_SCRIPT = new DefaultRedisScript<>(
        "local key = KEYS[1] " +
        "local now = tonumber(ARGV[1]) " +
        "local window = tonumber(ARGV[2]) " +
        "local maxReq = tonumber(ARGV[3]) " +
        "local member = ARGV[4] " +
        "redis.call('ZREMRANGEBYSCORE', key, 0, now - window) " +
        "local count = redis.call('ZCARD', key) " +
        "if count >= maxReq then return 0 end " +
        "redis.call('ZADD', key, now, member) " +
        "redis.call('PEXPIRE', key, window) " +
        "return 1",
        Long.class
    );

    private final StringRedisTemplate redisTemplate;
    private final int maxRequests;
    private final long windowMillis;

    public RedisRateLimiter(
            StringRedisTemplate redisTemplate,
            @Value("${app.rate-limit.max-requests:20}") int maxRequests,
            @Value("${app.rate-limit.window-seconds:60}") long windowSeconds) {
        this.redisTemplate = redisTemplate;
        this.maxRequests = maxRequests;
        this.windowMillis = windowSeconds * 1000L;
    }

    @Override
    public boolean isAllowed(String clientIp) {
        long now = System.currentTimeMillis();
        String key = KEY_PREFIX + clientIp;
        String member = now + ":" + UUID.randomUUID();
        try {
            Long result = redisTemplate.execute(
                SLIDING_WINDOW_SCRIPT,
                List.of(key),
                String.valueOf(now),
                String.valueOf(windowMillis),
                String.valueOf(maxRequests),
                member
            );
            return result != null && result == 1L;
        } catch (Exception ex) {
            log.warn("Redis rate limiter unavailable for ip={}, failing open", clientIp, ex);
            return true;
        }
    }

    @Override
    public long getRetryAfterSeconds(String clientIp) {
        long now = System.currentTimeMillis();
        String key = KEY_PREFIX + clientIp;
        try {
            Set<ZSetOperations.TypedTuple<String>> oldest =
                redisTemplate.opsForZSet().rangeWithScores(key, 0, 0);
            if (oldest == null || oldest.isEmpty()) {
                return 1L;
            }
            Double score = oldest.iterator().next().getScore();
            if (score == null) {
                return 1L;
            }
            long remainingMs = (score.longValue() + windowMillis) - now;
            return Math.max(1L, (remainingMs + 999L) / 1000L);
        } catch (Exception ex) {
            log.warn("Failed to compute retry-after from Redis for ip={}", clientIp, ex);
            return 1L;
        }
    }
}
