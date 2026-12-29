package com.urlshortener.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RedisRateLimiterTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Test
    @SuppressWarnings("unchecked")
    void enforcesLuaScriptDecisionAndFailsOpenOnError() {
        RedisRateLimiter limiter = new RedisRateLimiter(redisTemplate, 20, 60);

        when(redisTemplate.execute(any(RedisScript.class), eq(List.of("ratelimit:1.2.3.4")),
            any(), any(), eq("20"), any())).thenReturn(1L, 0L);

        assertTrue(limiter.isAllowed("1.2.3.4"));
        assertFalse(limiter.isAllowed("1.2.3.4"));

        when(redisTemplate.execute(any(RedisScript.class), eq(List.of("ratelimit:9.9.9.9")),
            any(), any(), eq("20"), any())).thenThrow(new RuntimeException("Redis down"));
        assertTrue(limiter.isAllowed("9.9.9.9"));
    }
}
