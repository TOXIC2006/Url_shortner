package com.urlshortener.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.urlshortener.dto.PagedUrlResponse;
import com.urlshortener.dto.ShortenRequest;
import com.urlshortener.dto.ShortenResponse;
import com.urlshortener.dto.UrlStatsResponse;
import com.urlshortener.entity.UrlMapping;
import com.urlshortener.exception.AliasAlreadyExistsException;
import com.urlshortener.exception.UrlExpiredException;
import com.urlshortener.exception.UrlNotFoundException;
import com.urlshortener.repository.UrlMappingRepository;
import com.urlshortener.util.CachedUrl;
import com.urlshortener.util.UrlValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UrlServiceImplTest {

    @Mock
    private UrlMappingRepository repository;

    @Mock
    private ClickTracker clickTracker;

    private Cache<String, CachedUrl> l1Cache;
    private TieredUrlCache tieredUrlCache;
    private UrlServiceImpl urlService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        l1Cache = Caffeine.newBuilder().maximumSize(100).build();
        ObjectProvider<StringRedisTemplate> emptyProvider = mock(ObjectProvider.class);
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        tieredUrlCache = new TieredUrlCache(l1Cache, emptyProvider, mapper, false, 60);
        urlService = new UrlServiceImpl(
            repository,
            tieredUrlCache,
            clickTracker,
            new UrlValidator(),
            "http://localhost:8080"
        );
    }

    @Test
    void shortenUrlGeneratesRandomFiveCharCode() {
        ShortenRequest request = ShortenRequest.builder()
            .originalUrl("https://spring.io/projects/spring-boot")
            .build();

        when(repository.findFirstByOriginalUrlOrderByCreatedAtDesc(request.getOriginalUrl()))
            .thenReturn(Optional.empty());
        when(repository.existsByShortCode(any())).thenReturn(false);
        when(repository.saveAndFlush(any(UrlMapping.class))).thenAnswer(inv -> {
            UrlMapping m = inv.getArgument(0);
            m.setId(125L);
            m.setCreatedAt(LocalDateTime.now());
            return m;
        });

        ShortenResponse response = urlService.shortenUrl(request);

        assertEquals(5, response.getShortCode().length());
        assertTrue(response.getShortCode().matches("^[0-9A-Za-z]{5}$"));
        assertEquals("http://localhost:8080/" + response.getShortCode(), response.getShortUrl());
        assertFalse(response.isReused());
        assertNotNull(l1Cache.getIfPresent(response.getShortCode()));
    }

    @Test
    void shortenUrlReusesExistingActiveLink() {
        String url = "https://example.com/reuse";
        UrlMapping existing = UrlMapping.builder()
            .id(10L)
            .originalUrl(url)
            .shortCode("A")
            .createdAt(LocalDateTime.now().minusHours(1))
            .clickCount(5L)
            .build();

        when(repository.findFirstByOriginalUrlOrderByCreatedAtDesc(url))
            .thenReturn(Optional.of(existing));

        ShortenResponse response = urlService.shortenUrl(ShortenRequest.builder().originalUrl(url).build());

        assertTrue(response.isReused());
        assertEquals("A", response.getShortCode());
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void shortenUrlThrowsConflictWhenCustomAliasTaken() {
        ShortenRequest request = ShortenRequest.builder()
            .originalUrl("https://example.com")
            .customAlias("taken-alias")
            .build();

        when(repository.existsByShortCode("taken-alias")).thenReturn(true);

        assertThrows(AliasAlreadyExistsException.class, () -> urlService.shortenUrl(request));
    }

    @Test
    void resolveUrlUsesCacheHitWithoutHittingDatabase() {
        tieredUrlCache.put("hot1", new CachedUrl("https://example.com/hot", null));

        String resolved = urlService.resolveUrl("hot1");

        assertEquals("https://example.com/hot", resolved);
        verify(repository, never()).findByShortCode(any());
        verify(clickTracker).recordClick("hot1");
    }

    @Test
    void resolveUrlThrowsGoneWhenExpired() {
        UrlMapping expired = UrlMapping.builder()
            .id(1L)
            .shortCode("old1")
            .originalUrl("https://example.com/old")
            .expiresAt(LocalDateTime.now().minusMinutes(5))
            .build();

        when(repository.findByShortCode("old1")).thenReturn(Optional.of(expired));

        assertThrows(UrlExpiredException.class, () -> urlService.resolveUrl("old1"));
    }

    @Test
    void getStatsReturnsStatsAndDeleteInvalidatesCache() {
        UrlMapping mapping = UrlMapping.builder()
            .id(1L)
            .shortCode("stat1")
            .originalUrl("https://example.com/stat")
            .clickCount(12L)
            .createdAt(LocalDateTime.now().minusDays(1))
            .build();

        when(repository.findByShortCode("stat1")).thenReturn(Optional.of(mapping));
        tieredUrlCache.put("stat1", new CachedUrl("https://example.com/stat", null));

        UrlStatsResponse stats = urlService.getStats("stat1");
        assertEquals(12L, stats.getClickCount());
        assertFalse(stats.isExpired());

        urlService.deleteUrl("stat1");
        verify(repository).delete(mapping);
        assertNull(l1Cache.getIfPresent("stat1"));
    }

    @Test
    void listRecentUrlsReturnsPagedResponse() {
        UrlMapping mapping = UrlMapping.builder()
            .id(1L)
            .shortCode("21")
            .originalUrl("https://example.com")
            .createdAt(LocalDateTime.now())
            .clickCount(0L)
            .build();
        when(repository.findAllByOrderByCreatedAtDesc(any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(mapping)));

        PagedUrlResponse page = urlService.listRecentUrls(0, 10);

        assertEquals(1, page.getContent().size());
        assertEquals("21", page.getContent().get(0).getShortCode());
    }

    @Test
    void deleteMissingUrlThrowsNotFound() {
        when(repository.findByShortCode("missing")).thenReturn(Optional.empty());
        assertThrows(UrlNotFoundException.class, () -> urlService.deleteUrl("missing"));
    }
}
