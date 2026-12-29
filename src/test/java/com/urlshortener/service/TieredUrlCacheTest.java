package com.urlshortener.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.urlshortener.util.CachedUrl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TieredUrlCacheTest {

    @Mock
    private ObjectProvider<StringRedisTemplate> redisProvider;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    private Cache<String, CachedUrl> l1Cache;
    private ObjectMapper objectMapper;
    private TieredUrlCache tieredCache;

    @BeforeEach
    void setUp() {
        l1Cache = Caffeine.newBuilder().maximumSize(100).build();
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        tieredCache = new TieredUrlCache(l1Cache, redisProvider, objectMapper, true, 60);
    }

    @Test
    void getBackfillsL1FromRedisL2OnL1Miss() throws Exception {
        CachedUrl expected = new CachedUrl("https://spring.io", null);
        when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get("url:abc12")).thenReturn(objectMapper.writeValueAsString(expected));

        CachedUrl actual = tieredCache.get("abc12");

        assertNotNull(actual);
        assertEquals("https://spring.io", actual.originalUrl());
        assertNotNull(l1Cache.getIfPresent("abc12"));
    }

    @Test
    void putAndInvalidateSyncL1AndRedis() {
        when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        tieredCache.put("xyz99", new CachedUrl("https://example.com", null));
        verify(valueOps).set(eq("url:xyz99"), any(String.class), eq(Duration.ofMinutes(60)));
        assertNotNull(l1Cache.getIfPresent("xyz99"));

        tieredCache.invalidate("xyz99");
        verify(redisTemplate).delete("url:xyz99");
        assertNull(l1Cache.getIfPresent("xyz99"));
    }
}
