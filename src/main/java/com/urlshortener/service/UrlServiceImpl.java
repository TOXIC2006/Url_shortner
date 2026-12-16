package com.urlshortener.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.urlshortener.dto.PagedUrlResponse;
import com.urlshortener.dto.ShortenRequest;
import com.urlshortener.dto.ShortenResponse;
import com.urlshortener.dto.UrlStatsResponse;
import com.urlshortener.entity.UrlMapping;
import com.urlshortener.exception.AliasAlreadyExistsException;
import com.urlshortener.exception.InvalidUrlException;
import com.urlshortener.exception.UrlExpiredException;
import com.urlshortener.exception.UrlNotFoundException;
import com.urlshortener.repository.UrlMappingRepository;
import com.urlshortener.util.Base62Encoder;
import com.urlshortener.util.CachedUrl;
import com.urlshortener.util.UrlValidator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
public class UrlServiceImpl implements UrlService {

    private static final int AUTO_CODE_LENGTH = 5;
    private static final int MAX_COLLISION_RETRIES = 10;

    private final UrlMappingRepository repository;
    private final Cache<String, CachedUrl> urlCache;
    private final ClickTrackingService clickTrackingService;
    private final UrlValidator urlValidator;
    private final String baseUrl;

    public UrlServiceImpl(
            UrlMappingRepository repository,
            Cache<String, CachedUrl> urlCache,
            ClickTrackingService clickTrackingService,
            UrlValidator urlValidator,
            @Value("${app.base-url:http://localhost:8080}") String baseUrl) {
        this.repository = repository;
        this.urlCache = urlCache;
        this.clickTrackingService = clickTrackingService;
        this.urlValidator = urlValidator;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    @Override
    @Transactional
    public ShortenResponse shortenUrl(ShortenRequest request) {
        String normalizedUrl = urlValidator.validateAndNormalizeUrl(request.getOriginalUrl());
        LocalDateTime expiresAt = resolveExpiry(request);
        String customAlias = urlValidator.validateCustomAlias(request.getCustomAlias());

        // Reuse existing non-expired link only when no custom alias or explicit expiry was requested
        if (customAlias == null && expiresAt == null) {
            Optional<UrlMapping> existing = repository.findFirstByOriginalUrlOrderByCreatedAtDesc(normalizedUrl);
            if (existing.isPresent() && !existing.get().isExpired()) {
                UrlMapping reused = existing.get();
                urlCache.put(reused.getShortCode(), new CachedUrl(reused.getOriginalUrl(), reused.getExpiresAt()));
                log.debug("Reused existing shortCode={} for url={}", reused.getShortCode(), normalizedUrl);
                return toShortenResponse(reused, true);
            }
        }

        UrlMapping saved;
        if (customAlias != null) {
            if (repository.existsByShortCode(customAlias)) {
                throw new AliasAlreadyExistsException("Custom alias '" + customAlias + "' is already in use");
            }
            UrlMapping mapping = UrlMapping.builder()
                .originalUrl(normalizedUrl)
                .shortCode(customAlias)
                .expiresAt(expiresAt)
                .build();
            try {
                saved = repository.saveAndFlush(mapping);
            } catch (DataIntegrityViolationException ex) {
                throw new AliasAlreadyExistsException("Custom alias '" + customAlias + "' is already in use");
            }
        } else {
            saved = saveWithRandomCode(normalizedUrl, expiresAt);
        }

        urlCache.put(saved.getShortCode(), new CachedUrl(saved.getOriginalUrl(), saved.getExpiresAt()));
        log.info("Created shortCode={} for originalUrl={}", saved.getShortCode(), normalizedUrl);
        return toShortenResponse(saved, false);
    }

    @Override
    @Transactional(readOnly = true)
    public String resolveUrl(String shortCode) {
        CachedUrl cached = urlCache.getIfPresent(shortCode);
        if (cached != null) {
            if (cached.isExpired()) {
                urlCache.invalidate(shortCode);
                throw new UrlExpiredException("Short link '" + shortCode + "' has expired");
            }
            clickTrackingService.recordClick(shortCode);
            return cached.originalUrl();
        }

        UrlMapping mapping = repository.findByShortCode(shortCode)
            .orElseThrow(() -> new UrlNotFoundException("Short link '" + shortCode + "' was not found"));

        if (mapping.isExpired()) {
            throw new UrlExpiredException("Short link '" + shortCode + "' has expired");
        }

        urlCache.put(shortCode, new CachedUrl(mapping.getOriginalUrl(), mapping.getExpiresAt()));
        clickTrackingService.recordClick(shortCode);
        return mapping.getOriginalUrl();
    }

    @Override
    @Transactional(readOnly = true)
    public UrlStatsResponse getStats(String shortCode) {
        UrlMapping mapping = repository.findByShortCode(shortCode)
            .orElseThrow(() -> new UrlNotFoundException("Short link '" + shortCode + "' was not found"));
        return UrlStatsResponse.builder()
            .shortCode(mapping.getShortCode())
            .shortUrl(buildShortUrl(mapping.getShortCode()))
            .originalUrl(mapping.getOriginalUrl())
            .clickCount(mapping.getClickCount())
            .createdAt(mapping.getCreatedAt())
            .expiresAt(mapping.getExpiresAt())
            .lastAccessedAt(mapping.getLastAccessedAt())
            .expired(mapping.isExpired())
            .build();
    }

    @Override
    @Transactional(readOnly = true)
    public PagedUrlResponse listRecentUrls(int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        Page<UrlMapping> result = repository.findAllByOrderByCreatedAtDesc(PageRequest.of(safePage, safeSize));
        List<ShortenResponse> content = result.getContent().stream()
            .map(m -> toShortenResponse(m, false))
            .toList();

        return PagedUrlResponse.builder()
            .content(content)
            .page(result.getNumber())
            .size(result.getSize())
            .totalElements(result.getTotalElements())
            .totalPages(result.getTotalPages())
            .last(result.isLast())
            .build();
    }

    @Override
    @Transactional
    public void deleteUrl(String shortCode) {
        UrlMapping mapping = repository.findByShortCode(shortCode)
            .orElseThrow(() -> new UrlNotFoundException("Short link '" + shortCode + "' was not found"));
        repository.delete(mapping);
        urlCache.invalidate(shortCode);
        log.info("Deleted shortCode={}", shortCode);
    }

    private LocalDateTime resolveExpiry(ShortenRequest request) {
        if (request.getExpiryDays() != null && request.getExpiresAt() != null) {
            throw new InvalidUrlException("Specify either expiryDays or expiresAt, not both");
        }
        if (request.getExpiryDays() != null) {
            return LocalDateTime.now().plusDays(request.getExpiryDays());
        }
        if (request.getExpiresAt() != null) {
            if (!request.getExpiresAt().isAfter(LocalDateTime.now())) {
                throw new InvalidUrlException("expiresAt must be in the future");
            }
            return request.getExpiresAt();
        }
        return null;
    }

    private UrlMapping saveWithRandomCode(String normalizedUrl, LocalDateTime expiresAt) {
        for (int attempt = 0; attempt < MAX_COLLISION_RETRIES; attempt++) {
            String candidate = Base62Encoder.randomCode(AUTO_CODE_LENGTH);
            if (repository.existsByShortCode(candidate)) {
                continue;
            }
            UrlMapping mapping = UrlMapping.builder()
                .originalUrl(normalizedUrl)
                .shortCode(candidate)
                .expiresAt(expiresAt)
                .build();
            try {
                return repository.saveAndFlush(mapping);
            } catch (DataIntegrityViolationException ex) {
                log.debug("Short code collision on '{}', retrying ({}/{})", candidate, attempt + 1, MAX_COLLISION_RETRIES);
            }
        }
        throw new IllegalStateException("Failed to generate a unique short code after retries");
    }

    private ShortenResponse toShortenResponse(UrlMapping mapping, boolean reused) {
        return ShortenResponse.builder()
            .shortCode(mapping.getShortCode())
            .shortUrl(buildShortUrl(mapping.getShortCode()))
            .originalUrl(mapping.getOriginalUrl())
            .createdAt(mapping.getCreatedAt())
            .expiresAt(mapping.getExpiresAt())
            .clickCount(mapping.getClickCount())
            .reused(reused)
            .build();
    }

    private String buildShortUrl(String shortCode) {
        return baseUrl + "/" + shortCode;
    }
}
