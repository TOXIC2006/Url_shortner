package com.urlshortener.service;

import com.urlshortener.repository.UrlMappingRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.LocalDateTime;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RedisClickTrackingServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private HashOperations<String, Object, Object> hashOps;

    @Mock
    private UrlMappingRepository repository;

    @Test
    void recordClickIncrementsRedisHash() {
        when(redisTemplate.opsForHash()).thenReturn(hashOps);
        RedisClickTrackingService service = new RedisClickTrackingService(redisTemplate, repository);

        service.recordClick("abc12");

        verify(hashOps).increment(RedisClickTrackingService.PENDING_CLICKS_KEY, "abc12", 1L);
        verify(hashOps).put(eq(RedisClickTrackingService.LAST_SEEN_KEY), eq("abc12"), anyString());
    }

    @Test
    void flushClicksBatchesDeltasToDatabase() {
        when(redisTemplate.hasKey(RedisClickTrackingService.PENDING_CLICKS_KEY)).thenReturn(true);
        when(redisTemplate.opsForHash()).thenReturn(hashOps);
        when(hashOps.entries(anyString())).thenReturn(Map.of("abc12", "5"));
        when(hashOps.get(RedisClickTrackingService.LAST_SEEN_KEY, "abc12"))
            .thenReturn("2026-12-27T10:00:00");

        RedisClickTrackingService service = new RedisClickTrackingService(redisTemplate, repository);
        service.flushClicks();

        verify(redisTemplate).rename(eq(RedisClickTrackingService.PENDING_CLICKS_KEY), anyString());
        verify(repository).incrementClickCountBy("abc12", 5L, LocalDateTime.parse("2026-12-27T10:00:00"));
        verify(redisTemplate).delete(anyString());
    }
}
