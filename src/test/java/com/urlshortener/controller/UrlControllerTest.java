package com.urlshortener.controller;

import com.urlshortener.dto.PagedUrlResponse;
import com.urlshortener.dto.ShortenResponse;
import com.urlshortener.dto.UrlStatsResponse;
import com.urlshortener.exception.AliasAlreadyExistsException;
import com.urlshortener.exception.UrlNotFoundException;
import com.urlshortener.service.UrlService;
import com.urlshortener.util.RateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(UrlController.class)
class UrlControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private UrlService urlService;

    @MockBean
    private RateLimiter rateLimiter;

    @BeforeEach
    void setUp() {
        when(rateLimiter.isAllowed(anyString())).thenReturn(true);
    }

    @Test
    void shortenUrlReturns201WhenCreated() throws Exception {
        ShortenResponse response = ShortenResponse.builder()
            .shortCode("aB9xZ")
            .shortUrl("http://localhost:8080/aB9xZ")
            .originalUrl("https://spring.io")
            .createdAt(LocalDateTime.now())
            .clickCount(0L)
            .reused(false)
            .build();
        when(urlService.shortenUrl(any())).thenReturn(response);

        mockMvc.perform(post("/api/urls")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"originalUrl\":\"https://spring.io\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.shortCode").value("aB9xZ"))
            .andExpect(jsonPath("$.reused").value(false));
    }

    @Test
    void shortenUrlReturns200WhenReused() throws Exception {
        ShortenResponse response = ShortenResponse.builder()
            .shortCode("aB9xZ")
            .shortUrl("http://localhost:8080/aB9xZ")
            .originalUrl("https://spring.io")
            .reused(true)
            .build();
        when(urlService.shortenUrl(any())).thenReturn(response);

        mockMvc.perform(post("/api/urls")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"originalUrl\":\"https://spring.io\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.reused").value(true));
    }

    @Test
    void shortenUrlReturns400OnBlankUrl() throws Exception {
        mockMvc.perform(post("/api/urls")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"originalUrl\":\"\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fieldErrors.originalUrl").exists());
    }

    @Test
    void shortenUrlReturns409OnAliasConflict() throws Exception {
        when(urlService.shortenUrl(any()))
            .thenThrow(new AliasAlreadyExistsException("Custom alias 'my-link' is already in use"));

        mockMvc.perform(post("/api/urls")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"originalUrl\":\"https://spring.io\",\"customAlias\":\"my-link\"}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void shortenUrlReturns429WhenRateLimited() throws Exception {
        when(rateLimiter.isAllowed(anyString())).thenReturn(false);
        when(rateLimiter.getRetryAfterSeconds(anyString())).thenReturn(15L);

        mockMvc.perform(post("/api/urls")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"originalUrl\":\"https://spring.io\"}"))
            .andExpect(status().isTooManyRequests())
            .andExpect(header().string("Retry-After", "15"));
    }

    @Test
    void listRecentUrlsReturns200() throws Exception {
        PagedUrlResponse page = PagedUrlResponse.builder()
            .content(List.of(ShortenResponse.builder().shortCode("aB9xZ").originalUrl("https://spring.io").build()))
            .page(0)
            .size(10)
            .totalElements(1)
            .totalPages(1)
            .last(true)
            .build();
        when(urlService.listRecentUrls(0, 10)).thenReturn(page);

        mockMvc.perform(get("/api/urls"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content[0].shortCode").value("aB9xZ"));
    }

    @Test
    void getStatsReturns200And404WhenMissing() throws Exception {
        UrlStatsResponse stats = UrlStatsResponse.builder()
            .shortCode("aB9xZ")
            .clickCount(5L)
            .expired(false)
            .build();
        when(urlService.getStats("aB9xZ")).thenReturn(stats);
        when(urlService.getStats("missing")).thenThrow(new UrlNotFoundException("Not found"));

        mockMvc.perform(get("/api/urls/aB9xZ/stats"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.clickCount").value(5));

        mockMvc.perform(get("/api/urls/missing/stats"))
            .andExpect(status().isNotFound());
    }

    @Test
    void deleteUrlReturns204() throws Exception {
        doNothing().when(urlService).deleteUrl("aB9xZ");
        doThrow(new UrlNotFoundException("Not found")).when(urlService).deleteUrl("missing");

        mockMvc.perform(delete("/api/urls/aB9xZ"))
            .andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/urls/missing"))
            .andExpect(status().isNotFound());
    }
}
