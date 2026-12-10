package com.campusfoodcourt.campus_foodcourt.auth;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PropertiesValidationTest {

    private static final String ISSUER = "campus-foodcourt";

    @Test
    void acceptsBase64SecretOf32Bytes() {
        String secret = Base64.getEncoder().encodeToString(new byte[32]);
        assertThatCode(() -> new JwtProperties(secret, 900_000, ISSUER)).doesNotThrowAnyException();
    }

    @Test
    void rejectsShortSecret() {
        String secret = Base64.getEncoder().encodeToString(new byte[31]);
        assertThatThrownBy(() -> new JwtProperties(secret, 900_000, ISSUER))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 32 bytes");
    }

    @Test
    void rejectsNonBase64Secret() {
        assertThatThrownBy(() -> new JwtProperties("your_super_secret_key_here!", 900_000, ISSUER))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Base64");
    }

    @Test
    void decodedSecretIgnoresSurroundingWhitespaceExactlyLikeValidation() {
        byte[] key = new byte[32];
        java.util.Arrays.fill(key, (byte) 7);
        String secret = "  " + Base64.getEncoder().encodeToString(key) + "\n";
        JwtProperties properties = new JwtProperties(secret, 900_000, ISSUER);
        org.assertj.core.api.Assertions.assertThat(properties.decodedSecret()).isEqualTo(key);
    }

    @Test
    void rejectsNonPositiveRefreshTtl() {
        AuthProperties.Cookie cookie = new AuthProperties.Cookie("refresh_token", "/api/v1/auth", "/api/auth", true,
                "Strict");
        assertThatThrownBy(() -> new AuthProperties(Duration.ZERO, 12, cookie))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("refresh-token-ttl");
        assertThatThrownBy(() -> new AuthProperties(Duration.ofDays(-1), 12, cookie))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("refresh-token-ttl");
        assertThatCode(() -> new AuthProperties(Duration.ofDays(7), 12, cookie)).doesNotThrowAnyException();
    }

    @Test
    void rejectsInvalidSameSiteAndInsecureSameSiteNone() {
        assertThatThrownBy(() -> new AuthProperties.Cookie("refresh_token", "/api/v1/auth", "/api/auth", true,
                "strictest"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AuthProperties.Cookie("refresh_token", "/api/v1/auth", "/api/auth", false,
                "None"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("requires");
    }

    @Test
    void currentAndLegacyCookiePathsMustDiffer() {
        assertThatThrownBy(() -> new AuthProperties.Cookie("refresh_token", "/api/auth", "/api/auth", true, "Strict"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("legacy-path");
    }

    @Test
    void legacyApiSunsetMustBeAfterDeprecation() {
        Instant deprecated = Instant.parse("2026-11-29T00:00:00Z");
        assertThatThrownBy(() -> new LegacyAuthApiProperties(deprecated,
                deprecated))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sunset-at");
        assertThatCode(() -> new LegacyAuthApiProperties(deprecated, null))
                .doesNotThrowAnyException();
    }
}
