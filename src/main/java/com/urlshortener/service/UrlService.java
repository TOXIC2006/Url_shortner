package com.urlshortener.service;

import com.urlshortener.dto.PagedUrlResponse;
import com.urlshortener.dto.ShortenRequest;
import com.urlshortener.dto.ShortenResponse;
import com.urlshortener.dto.UrlStatsResponse;

public interface UrlService {

    ShortenResponse shortenUrl(ShortenRequest request);

    String resolveUrl(String shortCode);

    UrlStatsResponse getStats(String shortCode);

    PagedUrlResponse listRecentUrls(int page, int size);

    void deleteUrl(String shortCode);
}
