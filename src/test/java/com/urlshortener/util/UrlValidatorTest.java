package com.urlshortener.util;

import com.urlshortener.exception.InvalidUrlException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UrlValidatorTest {

    private final UrlValidator validator = new UrlValidator();

    @Test
    void acceptsValidHttpAndHttpsUrls() {
        assertEquals("https://example.com/path?a=1",
            validator.validateAndNormalizeUrl("  https://example.com/path?a=1  "));
        assertEquals("http://localhost:9090/test",
            validator.validateAndNormalizeUrl("http://localhost:9090/test"));
    }

    @Test
    void rejectsSelfShorteningAndAlreadyShortenedUrls() {
        assertThrows(InvalidUrlException.class, () -> validator.validateAndNormalizeUrl("http://localhost:8080/3FX55"));
        assertThrows(InvalidUrlException.class, () -> validator.validateAndNormalizeUrl("http://localhost:8080/"));
        assertThrows(InvalidUrlException.class, () -> validator.validateAndNormalizeUrl("http://127.0.0.1:8080/abcde"));
    }

    @Test
    void rejectsNonHttpSchemesAndMalformedUrls() {
        assertThrows(InvalidUrlException.class, () -> validator.validateAndNormalizeUrl("ftp://example.com"));
        assertThrows(InvalidUrlException.class, () -> validator.validateAndNormalizeUrl("javascript:alert(1)"));
        assertThrows(InvalidUrlException.class, () -> validator.validateAndNormalizeUrl("not a url"));
        assertThrows(InvalidUrlException.class, () -> validator.validateAndNormalizeUrl("https://"));
    }

    @Test
    void rejectsUrlExceedingMaxLength() {
        String longUrl = "https://example.com/" + "a".repeat(2040);
        assertThrows(InvalidUrlException.class, () -> validator.validateAndNormalizeUrl(longUrl));
    }

    @Test
    void validatesCustomAliases() {
        assertNull(validator.validateCustomAlias("   "));
        assertEquals("my-alias-1", validator.validateCustomAlias("my-alias-1"));
        assertThrows(InvalidUrlException.class, () -> validator.validateCustomAlias("abc"));
        assertThrows(InvalidUrlException.class, () -> validator.validateCustomAlias("-leading"));
        assertThrows(InvalidUrlException.class, () -> validator.validateCustomAlias("trailing-"));
        assertThrows(InvalidUrlException.class, () -> validator.validateCustomAlias("api"));
    }
}
