package com.urlshortener.config;

import com.urlshortener.exception.RateLimitExceededException;
import com.urlshortener.util.SlidingWindowRateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitInterceptor implements HandlerInterceptor {

    private final SlidingWindowRateLimiter rateLimiter;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!HttpMethod.POST.matches(request.getMethod())) {
            return true;
        }
        String clientIp = extractClientIp(request);
        if (!rateLimiter.isAllowed(clientIp)) {
            long retryAfter = rateLimiter.getRetryAfterSeconds(clientIp);
            log.warn("Rate limit exceeded for IP: {} on {}", clientIp, request.getRequestURI());
            throw new RateLimitExceededException(
                "Too many URL creation requests. Please retry after " + retryAfter + " seconds.",
                retryAfter
            );
        }
        return true;
    }

    private String extractClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
