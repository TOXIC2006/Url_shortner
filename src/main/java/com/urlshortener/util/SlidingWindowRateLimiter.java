package com.urlshortener.util;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
@ConditionalOnProperty(name = "app.redis.enabled", havingValue = "false", matchIfMissing = true)
public class SlidingWindowRateLimiter implements RateLimiter {

    private final ConcurrentHashMap<String, Deque<Long>> requestLogs = new ConcurrentHashMap<>();
    private final int maxRequests;
    private final long windowMillis;

    public SlidingWindowRateLimiter(
            @Value("${app.rate-limit.max-requests:20}") int maxRequests,
            @Value("${app.rate-limit.window-seconds:60}") long windowSeconds) {
        this.maxRequests = maxRequests;
        this.windowMillis = windowSeconds * 1000L;
    }

    @Override
    public boolean isAllowed(String clientIp) {
        long now = System.currentTimeMillis();
        Deque<Long> timestamps = requestLogs.computeIfAbsent(clientIp, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            evictExpired(timestamps, now);
            if (timestamps.size() >= maxRequests) {
                return false;
            }
            timestamps.addLast(now);
            return true;
        }
    }

    @Override
    public long getRetryAfterSeconds(String clientIp) {
        long now = System.currentTimeMillis();
        Deque<Long> timestamps = requestLogs.get(clientIp);
        if (timestamps == null) {
            return 1L;
        }
        synchronized (timestamps) {
            evictExpired(timestamps, now);
            if (timestamps.size() < maxRequests || timestamps.isEmpty()) {
                return 1L;
            }
            long oldest = timestamps.peekFirst();
            long remainingMs = (oldest + windowMillis) - now;
            return Math.max(1L, (remainingMs + 999L) / 1000L);
        }
    }

    @Scheduled(fixedRate = 300_000)
    public void cleanupIdleEntries() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, Deque<Long>>> it = requestLogs.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Deque<Long>> entry = it.next();
            Deque<Long> timestamps = entry.getValue();
            synchronized (timestamps) {
                evictExpired(timestamps, now);
                if (timestamps.isEmpty()) {
                    it.remove();
                }
            }
        }
    }

    private void evictExpired(Deque<Long> timestamps, long now) {
        long cutoff = now - windowMillis;
        while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
            timestamps.pollFirst();
        }
    }
}
