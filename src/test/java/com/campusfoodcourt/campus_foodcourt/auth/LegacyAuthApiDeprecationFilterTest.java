package com.campusfoodcourt.campus_foodcourt.auth;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Header values of {@link LegacyAuthApiDeprecationFilter}, including the optional Sunset header. */
class LegacyAuthApiDeprecationFilterTest {

    private static final Instant DEPRECATED = Instant.parse("2026-11-29T00:00:00Z");

    private static MockHttpServletResponse run(LegacyAuthApiProperties properties, String uri) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
        MockHttpServletResponse response = new MockHttpServletResponse();
        new LegacyAuthApiDeprecationFilter(properties).doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void sunsetIsAnHttpDateOnceConfigured() throws Exception {
        MockHttpServletResponse response = run(new LegacyAuthApiProperties(DEPRECATED,
                Instant.parse("2027-06-30T00:00:00Z")), "/api/auth/login");

        assertThat(response.getHeader("Deprecation")).isEqualTo("@" + DEPRECATED.getEpochSecond());
        assertThat(response.getHeader("Sunset")).isEqualTo("Wed, 30 Jun 2027 00:00:00 GMT");
        assertThat(response.getHeader("Link")).isEqualTo("</api/v1/auth/login>; rel=\"successor-version\"");
    }

    @Test
    void onlyLegacyPathsAreMarked() throws Exception {
        LegacyAuthApiProperties properties = new LegacyAuthApiProperties(DEPRECATED, null);
        assertThat(run(properties, "/api/v1/auth/login").getHeader("Deprecation")).isNull();
        assertThat(run(properties, "/api/authx").getHeader("Deprecation")).isNull();
        assertThat(run(properties, "/api/auth").getHeader("Deprecation")).isNotNull();
        assertThat(run(properties, "/api/auth/login").getHeader("Sunset")).isNull();
    }

    @Test
    void unusualPathsAreNotEchoedIntoTheLinkHeader() throws Exception {
        LegacyAuthApiProperties properties = new LegacyAuthApiProperties(DEPRECATED, null);
        assertThat(run(properties, "/api/auth/a%3Eb").getHeader("Link"))
                .isEqualTo("</api/v1/auth>; rel=\"successor-version\"");
    }
}
