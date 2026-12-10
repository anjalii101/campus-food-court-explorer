package com.campusfoodcourt.campus_foodcourt.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;

/**
 * Marks every response of the deprecated {@code /api/auth/**} routes:
 * <ul>
 *   <li>{@code Deprecation: @<epoch seconds>} (RFC 9745),</li>
 *   <li>{@code Link: </api/v1/auth/...>; rel="successor-version"} pointing at the equivalent v1 route,</li>
 *   <li>{@code Sunset: <HTTP-date>} (RFC 8594), only once a removal date is configured.</li>
 * </ul>
 * The headers are set before the rest of the chain runs, so they are also present on error responses (401, 403,
 * 429). Runs first in the security chain. Deliberately not a Spring bean, so it is registered only there.
 */
public class LegacyAuthApiDeprecationFilter extends OncePerRequestFilter {

    static final String DEPRECATION = "Deprecation";
    static final String SUNSET = "Sunset";

    private final String deprecationValue;
    private final String sunsetValue;

    public LegacyAuthApiDeprecationFilter(LegacyAuthApiProperties properties) {
        this.deprecationValue = "@" + properties.deprecatedAt().getEpochSecond();
        this.sunsetValue = properties.sunsetAt() == null ? null
                : DateTimeFormatter.RFC_1123_DATE_TIME.format(properties.sunsetAt().atOffset(ZoneOffset.UTC));
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !AuthApiPaths.isLegacy(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader(DEPRECATION, deprecationValue);
        response.addHeader(HttpHeaders.LINK, "<" + successor(request) + ">; rel=\"successor-version\"");
        if (sunsetValue != null) {
            response.setHeader(SUNSET, sunsetValue);
        }
        chain.doFilter(request, response);
    }

    /** Echoes the request path only if it is plainly safe to put in a header; otherwise links the v1 prefix. */
    private static String successor(HttpServletRequest request) {
        String path = AuthApiPaths.pathWithinApplication(request);
        return SAFE_PATH.matcher(path).matches() ? AuthApiPaths.successorOf(path) : AuthApiPaths.V1;
    }

    private static final Pattern SAFE_PATH = Pattern.compile("[A-Za-z0-9/_-]{1,100}");
}
