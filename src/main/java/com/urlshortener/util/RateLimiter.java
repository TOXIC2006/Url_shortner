package com.urlshortener.util;

public interface RateLimiter {

    boolean isAllowed(String clientIp);

    long getRetryAfterSeconds(String clientIp);
}
