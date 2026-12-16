package com.urlshortener.service;

import com.urlshortener.repository.UrlMappingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Slf4j
@Service
@RequiredArgsConstructor
public class ClickTrackingService {

    private final UrlMappingRepository repository;

    @Async("clickTrackingExecutor")
    public void recordClick(String shortCode) {
        try {
            repository.incrementClickCount(shortCode, LocalDateTime.now());
        } catch (Exception ex) {
            log.warn("Failed to record click for shortCode={}", shortCode, ex);
        }
    }
}
