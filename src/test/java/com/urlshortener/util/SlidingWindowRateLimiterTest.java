package com.urlshortener.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SlidingWindowRateLimiterTest {

    @Test
    void enforcesPerIpLimitAndIsolatesIps() {
        SlidingWindowRateLimiter limiter = new SlidingWindowRateLimiter(3, 60);

        assertTrue(limiter.isAllowed("10.0.0.1"));
        assertTrue(limiter.isAllowed("10.0.0.1"));
        assertTrue(limiter.isAllowed("10.0.0.1"));
        assertFalse(limiter.isAllowed("10.0.0.1"));

        // Different IP is unaffected
        assertTrue(limiter.isAllowed("10.0.0.2"));
    }

    @Test
    void allowsRequestsAgainAfterWindowElapses() throws InterruptedException {
        SlidingWindowRateLimiter limiter = new SlidingWindowRateLimiter(1, 1);

        assertTrue(limiter.isAllowed("127.0.0.1"));
        assertFalse(limiter.isAllowed("127.0.0.1"));

        Thread.sleep(1100);
        assertTrue(limiter.isAllowed("127.0.0.1"));
    }
}
