package com.urlshortener.controller;

import com.urlshortener.exception.UrlExpiredException;
import com.urlshortener.exception.UrlNotFoundException;
import com.urlshortener.service.UrlService;
import com.urlshortener.util.RateLimiter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(RedirectController.class)
class RedirectControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private UrlService urlService;

    @MockBean
    private RateLimiter rateLimiter;

    @Test
    void redirectReturns302WithLocationHeader() throws Exception {
        when(urlService.resolveUrl("aB9xZ")).thenReturn("https://spring.io");

        mockMvc.perform(get("/aB9xZ"))
            .andExpect(status().isFound())
            .andExpect(header().string("Location", "https://spring.io"));
    }

    @Test
    void redirectReturns404WhenNotFound() throws Exception {
        when(urlService.resolveUrl("unknown")).thenThrow(new UrlNotFoundException("Not found"));

        mockMvc.perform(get("/unknown"))
            .andExpect(status().isNotFound());
    }

    @Test
    void redirectReturns410WhenExpired() throws Exception {
        when(urlService.resolveUrl("expired1")).thenThrow(new UrlExpiredException("Expired"));

        mockMvc.perform(get("/expired1"))
            .andExpect(status().isGone());
    }
}
