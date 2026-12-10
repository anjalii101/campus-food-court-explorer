package com.campusfoodcourt.campus_foodcourt.auth;

import com.campusfoodcourt.campus_foodcourt.support.AbstractAuthApiTest;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The authentication API under {@code /api/v1/auth} and, deprecated, under {@code /api/auth}: same behaviour, cookie
 * scoped to the version that issued it, logout clearing both, deprecation headers on legacy responses only. The
 * existing auth tests keep exercising the legacy paths unchanged.
 */
class AuthApiVersioningTest extends AbstractAuthApiTest {

    private static final String V1 = "/api/v1/auth";
    private static final String LEGACY = "/api/auth";
    /** app.auth.legacy-api.deprecated-at = 2026-11-29T00:00:00Z */
    private static final String DEPRECATION = "@1795910400";

    @Test
    void fullSessionLifecycleWorksOnV1WithAV1ScopedCookie() throws Exception {
        String email = uniqueEmail();
        MvcResult registered = v1Register(email).andExpect(status().isCreated())
                .andExpect(jsonPath("$.token").isNotEmpty()).andReturn();
        assertThat(setCookieHeader(registered, REFRESH_COOKIE).orElseThrow())
                .contains("Path=/api/v1/auth", "HttpOnly", "Secure", "SameSite=Strict", "Max-Age=604800");
        String access = json(registered).path("token").asText();

        mvc.perform(get(V1 + "/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email").value(email));

        MvcResult loggedIn = mvc.perform(withCsrf(jsonPost(V1 + "/login", Map.of("email", email, "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
        String token = cookieValue(loggedIn, REFRESH_COOKIE);
        assertThat(setCookieHeader(loggedIn, REFRESH_COOKIE).orElseThrow()).contains("Path=/api/v1/auth");

        MvcResult refreshed = mvc.perform(withCsrf(post(V1 + "/refresh")).cookie(new Cookie(REFRESH_COOKIE, token)))
                .andExpect(status().isOk()).andReturn();
        assertThat(setCookieHeader(refreshed, REFRESH_COOKIE).orElseThrow()).contains("Path=/api/v1/auth");
        String rotated = cookieValue(refreshed, REFRESH_COOKIE);
        assertThat(rotated).isNotEqualTo(token);

        mvc.perform(withCsrf(post(V1 + "/logout")).cookie(new Cookie(REFRESH_COOKIE, rotated)))
                .andExpect(status().isNoContent());
        mvc.perform(withCsrf(post(V1 + "/refresh")).cookie(new Cookie(REFRESH_COOKIE, rotated)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void legacyRoutesKeepTheirCookiePath() throws Exception {
        MvcResult registered = register("Legacy", uniqueEmail(), PASSWORD).andExpect(status().isCreated()).andReturn();
        assertThat(setCookieHeader(registered, REFRESH_COOKIE).orElseThrow())
                .contains("Path=/api/auth;").doesNotContain("/api/v1");
    }

    @Test
    void logoutClearsTheCookieOfBothVersionsOwnPathFirst() throws Exception {
        for (String prefix : List.of(V1, LEGACY)) {
            Session session = newSession();
            MvcResult result = mvc.perform(withCsrf(post(prefix + "/logout"))
                            .cookie(new Cookie(REFRESH_COOKIE, session.refreshToken())))
                    .andExpect(status().isNoContent()).andReturn();

            List<String> cleared = result.getResponse().getHeaders(HttpHeaders.SET_COOKIE).stream()
                    .filter(h -> h.startsWith(REFRESH_COOKIE + "=")).toList();
            assertThat(cleared).hasSize(2).allSatisfy(h -> assertThat(h).startsWith(REFRESH_COOKIE + "=;")
                    .contains("Max-Age=0", "HttpOnly", "Secure", "SameSite=Strict"));
            String other = prefix.equals(V1) ? LEGACY : V1;
            assertThat(cleared.get(0)).contains("Path=" + prefix + ";");
            assertThat(cleared.get(1)).contains("Path=" + other + ";");
        }
    }

    @Test
    void rejectedV1RefreshClearsTheV1Cookie() throws Exception {
        MvcResult result = mvc.perform(withCsrf(post(V1 + "/refresh")).cookie(new Cookie(REFRESH_COOKIE, "bogus")))
                .andExpect(status().isUnauthorized()).andReturn();
        assertThat(setCookieHeader(result, REFRESH_COOKIE).orElseThrow())
                .startsWith(REFRESH_COOKIE + "=;").contains("Path=/api/v1/auth", "Max-Age=0");
    }

    @Test
    void v1CookieEndpointsRequireCsrf() throws Exception {
        String email = uniqueEmail();
        mvc.perform(jsonPost(V1 + "/register", Map.of("name", "No CSRF", "email", email, "password", PASSWORD)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Missing or invalid CSRF token"));
        mvc.perform(jsonPost(V1 + "/login", Map.of("email", email, "password", PASSWORD)))
                .andExpect(status().isForbidden());
        mvc.perform(post(V1 + "/refresh").cookie(new Cookie(REFRESH_COOKIE, "x"))).andExpect(status().isForbidden());
        mvc.perform(post(V1 + "/logout").cookie(new Cookie(REFRESH_COOKIE, "x"))).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from users where email = ?", Integer.class, email)).isZero();
    }

    @Test
    void v1CsrfEndpointIsPublicAndItsTokenWorksForLegacyRoutesToo() throws Exception {
        String token = json(mvc.perform(get(V1 + "/csrf")).andExpect(status().isOk()).andReturn())
                .path("token").asText();
        mvc.perform(jsonPost(LEGACY + "/register", Map.of("name", "Shared", "email", uniqueEmail(),
                        "password", PASSWORD))
                        .cookie(new Cookie(CSRF_COOKIE, token)).header(CSRF_HEADER, token))
                .andExpect(status().isCreated());
    }

    @Test
    void meRequiresABearerTokenOnBothVersions() throws Exception {
        mvc.perform(get(V1 + "/me")).andExpect(status().isUnauthorized());
        mvc.perform(get(LEGACY + "/me")).andExpect(status().isUnauthorized());
    }

    // ---------------------------------------------------------------- deprecation headers

    @Test
    void legacyResponsesCarryDeprecationAndSuccessorLinkIncludingErrors() throws Exception {
        String email = uniqueEmail();
        expectDeprecated(register("Deprecated", email, PASSWORD).andExpect(status().isCreated()), "/register");
        expectDeprecated(login(email, PASSWORD).andExpect(status().isOk()), "/login");
        expectDeprecated(login(email, "wrong-password-1").andExpect(status().isUnauthorized()), "/login");
        expectDeprecated(mvc.perform(get(LEGACY + "/me")).andExpect(status().isUnauthorized()), "/me");
        expectDeprecated(mvc.perform(get(LEGACY + "/csrf")).andExpect(status().isOk()), "/csrf");
        expectDeprecated(mvc.perform(jsonPost(LEGACY + "/login", Map.of("email", email, "password", PASSWORD)))
                .andExpect(status().isForbidden()), "/login"); // missing CSRF
    }

    @Test
    void sunsetIsNotAnnouncedUntilADateIsConfigured() throws Exception {
        mvc.perform(get(LEGACY + "/csrf")).andExpect(header().doesNotExist("Sunset"));
    }

    @Test
    void v1AndOtherResponsesAreNotMarkedDeprecated() throws Exception {
        mvc.perform(get(V1 + "/csrf")).andExpect(status().isOk())
                .andExpect(header().doesNotExist("Deprecation")).andExpect(header().doesNotExist(HttpHeaders.LINK));
        v1Register(uniqueEmail()).andExpect(header().doesNotExist("Deprecation"));
        mvc.perform(get("/api/v1/outlets")).andExpect(header().doesNotExist("Deprecation"));
        mvc.perform(get("/api/authentic")).andExpect(header().doesNotExist("Deprecation")); // not under /api/auth/
    }

    // ---------------------------------------------------------------- helpers

    private ResultActions v1Register(String email) throws Exception {
        return mvc.perform(withCsrf(jsonPost(V1 + "/register",
                Map.of("name", "Versioned", "email", email, "password", PASSWORD))));
    }

    private static void expectDeprecated(ResultActions result, String endpoint) throws Exception {
        result.andExpect(header().string("Deprecation", DEPRECATION))
                .andExpect(header().string(HttpHeaders.LINK, "<" + V1 + endpoint + ">; rel=\"successor-version\""));
    }
}
