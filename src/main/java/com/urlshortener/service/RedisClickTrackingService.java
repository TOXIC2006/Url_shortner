package com.urlshortener.service;

import com.urlshortener.repository.UrlMappingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.redis.enabled", havingValue = "true")
public class RedisClickTrackingService implements ClickTracker {

    static final String PENDING_CLICKS_KEY = "clicks:pending";
    static final String LAST_SEEN_KEY = "clicks:last_seen";

    private final StringRedisTemplate redisTemplate;
    private final UrlMappingRepository repository;

    @Override
    @Async("clickTrackingExecutor")
    public void recordClick(String shortCode) {
        try {
            HashOperations<String, String, String> hashOps = redisTemplate.opsForHash();
            hashOps.increment(PENDING_CLICKS_KEY, shortCode, 1L);
            hashOps.put(LAST_SEEN_KEY, shortCode, LocalDateTime.now().toString());
        } catch (Exception ex) {
            log.warn("Redis click tracking failed for shortCode={}, falling back to DB", shortCode, ex);
            repository.incrementClickCount(shortCode, LocalDateTime.now());
        }
    }

    /**
     * Atomically swaps out the pending clicks hash and batch-flushes deltas to the database.
     */
    @Scheduled(fixedDelayString = "${app.click-flush.interval-ms:10000}")
    public void flushClicks() {
        Boolean exists = redisTemplate.hasKey(PENDING_CLICKS_KEY);
        if (!Boolean.TRUE.equals(exists)) {
            return;
        }

        String processingKey = PENDING_CLICKS_KEY + ":flushing:" + UUID.randomUUID();
        try {
            redisTemplate.rename(PENDING_CLICKS_KEY, processingKey);
        } catch (Exception ex) {
            // Key may have disappeared between hasKey and rename
            log.debug("Skipped click flush rename: {}", ex.getMessage());
            return;
        }

        try {
            HashOperations<String, String, String> hashOps = redisTemplate.opsForHash();
            Map<String, String> deltas = hashOps.entries(processingKey);
            for (Map.Entry<String, String> entry : deltas.entrySet()) {
                String shortCode = entry.getKey();
                long delta = Long.parseLong(entry.getValue());
                if (delta <= 0) {
                    continue;
                }
                LocalDateTime accessedAt = resolveLastSeen(hashOps.get(LAST_SEEN_KEY, shortCode));
                repository.incrementClickCountBy(shortCode, delta, accessedAt);
            }
            if (!deltas.isEmpty()) {
                log.debug("Flushed {} click counter batches from Redis to DB", deltas.size());
            }
        } catch (Exception ex) {
            log.warn("Error flushing batched clicks from Redis", ex);
        } finally {
            redisTemplate.delete(processingKey);
        }
    }

    private LocalDateTime resolveLastSeen(String rawTimestamp) {
        if (rawTimestamp == null || rawTimestamp.isBlank()) {
            return LocalDateTime.now();
        }
        try {
            return LocalDateTime.parse(rawTimestamp);
        } catch (Exception ex) {
            return LocalDateTime.now();
        }
    }
}
