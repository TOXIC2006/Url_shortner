package com.urlshortener.util;

import com.urlshortener.exception.InvalidUrlException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class UrlValidator {

    public static final int MAX_URL_LENGTH = 2048;
    private static final Pattern ALIAS_PATTERN = Pattern.compile("^[a-zA-Z0-9-]{4,20}$");
    private static final Set<String> RESERVED_ALIASES = Set.of(
        "api", "error", "actuator", "health", "static", "favicon", "index"
    );

    private final String baseHost;
    private final int basePort;

    public UrlValidator() {
        this("http://localhost:8080");
    }

    @Autowired
    public UrlValidator(@Value("${app.base-url:http://localhost:8080}") String baseUrl) {
        URI parsed = URI.create(baseUrl.trim());
        this.baseHost = parsed.getHost() != null ? parsed.getHost().toLowerCase() : "localhost";
        this.basePort = effectivePort(parsed);
    }

    /**
     * Validates and normalizes the input URL:
     * - Non-blank, <= 2048 chars
     * - No whitespace or control characters
     * - Valid URI with http or https scheme and a non-empty host
     * - Does not point to this URL shortener's own origin (prevents redirect chains/loops)
     */
    public String validateAndNormalizeUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new InvalidUrlException("URL must not be blank");
        }
        String trimmed = rawUrl.trim();
        if (trimmed.length() > MAX_URL_LENGTH) {
            throw new InvalidUrlException("URL must not exceed " + MAX_URL_LENGTH + " characters");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                throw new InvalidUrlException("URL must not contain whitespace or control characters");
            }
        }

        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException e) {
            throw new InvalidUrlException("Malformed URL: " + e.getReason());
        }

        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new InvalidUrlException("Only http and https URLs are supported");
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new InvalidUrlException("URL must contain a valid host");
        }

        if (isSameOrigin(host, effectivePort(uri))) {
            throw new InvalidUrlException(
                "Cannot shorten a URL from this URL shortener service. Please enter the original destination URL instead."
            );
        }

        return trimmed;
    }

    /**
     * Validates an optional custom alias:
     * - 4 to 20 characters, alphanumeric or hyphen
     * - Cannot start or end with a hyphen
     * - Cannot collide with reserved application routes
     */
    public String validateCustomAlias(String rawAlias) {
        if (rawAlias == null || rawAlias.isBlank()) {
            return null;
        }
        String alias = rawAlias.trim();
        if (!ALIAS_PATTERN.matcher(alias).matches()) {
            throw new InvalidUrlException(
                "Custom alias must be 4-20 characters long and contain only letters, digits, or hyphens"
            );
        }
        if (alias.startsWith("-") || alias.endsWith("-")) {
            throw new InvalidUrlException("Custom alias cannot start or end with a hyphen");
        }
        if (RESERVED_ALIASES.contains(alias.toLowerCase())) {
            throw new InvalidUrlException("Custom alias '" + alias + "' is reserved");
        }
        return alias;
    }

    private boolean isSameOrigin(String host, int port) {
        if (port != basePort) {
            return false;
        }
        String normalizedHost = host.toLowerCase();
        if (normalizedHost.equals(baseHost)) {
            return true;
        }
        return isLoopbackHost(normalizedHost) && isLoopbackHost(baseHost);
    }

    private static boolean isLoopbackHost(String host) {
        return "localhost".equals(host) || "127.0.0.1".equals(host);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }
}
