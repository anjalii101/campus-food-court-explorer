package com.campusfoodcourt.campus_foodcourt.auth;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Instant;

/**
 * Deprecation metadata of the legacy {@code /api/auth} routes, bound from {@code app.auth.legacy-api.*}.
 *
 * @param deprecatedAt when the legacy routes were deprecated; sent as the {@code Deprecation} header (RFC 9745)
 * @param sunsetAt     when the legacy routes will be removed; sent as the {@code Sunset} header (RFC 8594) only when
 *                     configured. Left empty until a removal date has actually been decided, so clients are never
 *                     told a date nobody committed to.
 */
@Validated
@ConfigurationProperties(prefix = "app.auth.legacy-api")
public record LegacyAuthApiProperties(@NotNull Instant deprecatedAt, Instant sunsetAt) {

    public LegacyAuthApiProperties {
        if (deprecatedAt != null && sunsetAt != null && !sunsetAt.isAfter(deprecatedAt)) {
            throw new IllegalArgumentException("app.auth.legacy-api.sunset-at must be after deprecated-at");
        }
    }
}
