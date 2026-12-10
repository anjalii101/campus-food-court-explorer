package com.campusfoodcourt.campus_foodcourt.auth;

import com.campusfoodcourt.campus_foodcourt.entity.AccountStatus;
import com.campusfoodcourt.campus_foodcourt.service.AccountStatusService;
import com.campusfoodcourt.campus_foodcourt.support.AbstractAuthApiTest;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Two-step session migration. Step 1, {@code POST /api/auth/migrate-session}, rotates the legacy session and puts the
 * successor in the <b>pending</b> cookie on the v1 path, never in the v1 refresh cookie. Step 2, the next v1 refresh,
 * sees both v1-path cookies: a usable primary wins and the pending family is discarded; otherwise the pending session
 * is promoted. v1 logout revokes both. Embedded PostgreSQL only.
 */
class SessionMigrationTest extends AbstractAuthApiTest {

    private static final String MIGRATE = "/api/auth/migrate-session";
    private static final String PENDING_COOKIE = "refresh_token_pending";

    @Autowired
    private AccountStatusService accountStatusService;

    // ================================================================ step 1: migration

    @Test
    void migrationWithoutAV1SessionIssuesOnlyThePendingCookie() throws Exception {
        Session legacy = newSession();
        UUID family = familyOf(legacy.refreshToken());

        MvcResult result = migrate(legacy.refreshToken()).andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.expiresIn").value(900))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().exists("Deprecation"))
                .andExpect(header().string(HttpHeaders.LINK, "</api/v1/auth/refresh>; rel=\"successor-version\""))
                .andReturn();

        String pending = cookieValue(result, PENDING_COOKIE);
        assertThat(cookieHeader(result, PENDING_COOKIE)).doesNotStartWith(PENDING_COOKIE + "=;")
                .contains("Path=/api/v1/auth;", "Max-Age=604800", "HttpOnly", "Secure", "SameSite=Strict");
        // The only refresh_token Set-Cookie deletes the legacy cookie; the v1 refresh cookie is never written.
        assertThat(headers(result, REFRESH_COOKIE)).singleElement().satisfies(h -> assertThat(h)
                .startsWith(REFRESH_COOKIE + "=;")
                .contains("Path=/api/auth;", "Max-Age=0", "HttpOnly", "Secure", "SameSite=Strict"));
        assertThat(result.getResponse().getContentAsString()).doesNotContain(pending)
                .doesNotContain(legacy.refreshToken()).doesNotContain("refreshToken");

        // Rotation within the legacy family: ROTATED and replaced by the pending token.
        assertThat(row(legacy.refreshToken())).containsEntry("revoked_reason", "ROTATED")
                .containsEntry("replaced_by_id", row(pending).get("id"));
        assertThat(row(pending)).containsEntry("family_id", family).containsEntry("revoked_reason", null);
    }

    @Test
    void migrationNeverOverwritesAnExistingV1Session() throws Exception {
        Session legacy = newSession();
        String primary = cookieValue(v1Login(legacy.email()), REFRESH_COOKIE);

        MvcResult result = migrate(legacy.refreshToken()).andExpect(status().isOk()).andReturn();

        assertThat(headers(result, REFRESH_COOKIE)).noneMatch(h -> h.contains("Path=/api/v1/auth"));
        assertThat(setCookieHeader(result, PENDING_COOKIE)).isPresent();
        assertThat(row(primary)).containsEntry("revoked_reason", null);
        v1Refresh(new Cookie(REFRESH_COOKIE, primary)).andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- step 1 rejections (F4 regression)

    @Test
    void missingLegacyCookieIsRejected() throws Exception {
        MvcResult result = mvc.perform(withCsrf(post(MIGRATE))).andExpect(status().isUnauthorized()).andReturn();
        assertOnlyLegacyCookieCleared(result);
    }

    @Test
    void unknownLegacyTokenIsRejected() throws Exception {
        assertOnlyLegacyCookieCleared(migrate("not-a-real-refresh-token").andExpect(status().isUnauthorized())
                .andReturn());
    }

    @Test
    void expiredLegacyTokenIsRejectedAndNotRotated() throws Exception {
        Session legacy = newSession();
        expire(legacy.refreshToken());
        assertOnlyLegacyCookieCleared(migrate(legacy.refreshToken()).andExpect(status().isUnauthorized()).andReturn());
        assertThat(row(legacy.refreshToken())).containsEntry("revoked_reason", null);
        assertThat(familySize(legacy.refreshToken())).isOne();
    }

    @Test
    void revokedLegacyTokenIsRejected() throws Exception {
        Session legacy = newSession();
        logout(legacy.refreshToken()).andExpect(status().isNoContent());
        assertOnlyLegacyCookieCleared(migrate(legacy.refreshToken()).andExpect(status().isUnauthorized()).andReturn());
        assertThat(row(legacy.refreshToken())).containsEntry("revoked_reason", "LOGOUT");
        assertThat(familySize(legacy.refreshToken())).isOne();
    }

    @Test
    void replayedLegacyTokenTriggersReuseDetectionAndRevokesThePendingSuccessor() throws Exception {
        Session legacy = newSession();
        String pending = cookieValue(migrate(legacy.refreshToken()).andExpect(status().isOk()).andReturn(),
                PENDING_COOKIE);

        assertOnlyLegacyCookieCleared(migrate(legacy.refreshToken()).andExpect(status().isUnauthorized()).andReturn());
        assertThat(row(pending)).containsEntry("revoked_reason", "REUSE_DETECTED");
        assertThat(activeInFamily(legacy.refreshToken())).isZero();
        v1Refresh(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @EnumSource(value = AccountStatus.class, names = {"SUSPENDED", "DEACTIVATED"})
    void inactiveAccountsCannotMigrate(AccountStatus inactive) throws Exception {
        Session legacy = newSession();
        accountStatusService.changeStatus(userId(legacy.email()), inactive);

        MvcResult result = migrate(legacy.refreshToken()).andExpect(status().isUnauthorized()).andReturn();
        if (inactive == AccountStatus.SUSPENDED) {
            // F5: the legacy session is kept for reactivation, so its cookie is kept and no pending cookie is issued.
            assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        } else {
            assertOnlyLegacyCookieCleared(result);
        }
        assertThat(familySize(legacy.refreshToken())).as("no successor").isOne();
        assertThat(row(legacy.refreshToken())).containsEntry("revoked_reason",
                inactive == AccountStatus.SUSPENDED ? null : "ACCOUNT_DEACTIVATED");
    }

    @Test
    void csrfTokenIsRequired() throws Exception {
        Session legacy = newSession();
        mvc.perform(post(MIGRATE).cookie(new Cookie(REFRESH_COOKIE, legacy.refreshToken())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Missing or invalid CSRF token"));
        assertThat(row(legacy.refreshToken())).containsEntry("revoked_reason", null);
    }

    @Test
    void endpointExistsOnlyUnderTheLegacyPrefix() throws Exception {
        Session legacy = newSession();
        mvc.perform(withCsrf(post("/api/v1/auth/migrate-session"))
                        .cookie(new Cookie(REFRESH_COOKIE, legacy.refreshToken())))
                .andExpect(status().isUnauthorized());
        assertThat(row(legacy.refreshToken())).containsEntry("revoked_reason", null);
    }

    @Test
    void noMarkerCookieIsEverSet() throws Exception {
        Session legacy = newSession();
        MvcResult v1 = v1Login(legacy.email());
        MvcResult migrated = migrate(legacy.refreshToken()).andExpect(status().isOk()).andReturn();
        for (MvcResult r : List.of(v1, migrated)) {
            assertThat(r.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).noneMatch(h -> h.startsWith("auth_v1_session"));
        }
    }

    // ================================================================ step 2: v1 refresh precedence

    @Test
    void usablePrimaryIsKeptAndThePendingFamilyIsRevoked() throws Exception {
        Session legacy = newSession();
        String other = uniqueEmail();
        register("Primary Owner", other, PASSWORD).andExpect(status().isCreated());
        String primary = cookieValue(v1Login(other), REFRESH_COOKIE);
        String pending = migrateToPending(legacy.refreshToken());

        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn();

        String rotated = cookieValue(result, REFRESH_COOKIE);
        assertThat(cookieHeader(result, REFRESH_COOKIE)).contains("Path=/api/v1/auth;", "Max-Age=604800", "HttpOnly");
        assertThat(row(rotated)).containsEntry("family_id", familyOf(primary)).containsEntry("revoked_reason", null);
        assertThat(cookieHeader(result, PENDING_COOKIE)).startsWith(PENDING_COOKIE + "=;")
                .contains("Path=/api/v1/auth;", "Max-Age=0", "HttpOnly", "Secure", "SameSite=Strict");
        // The pending session is ended, not just forgotten by the browser.
        assertThat(row(pending)).containsEntry("revoked_reason", "LOGOUT");
        assertThat(activeInFamily(pending)).isZero();
        // The access token belongs to the primary session's user.
        assertThat(meEmail(result)).isEqualTo(other);
    }

    @Test
    void pendingIsPromotedWhenThereIsNoPrimary() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());

        MvcResult result = v1Refresh(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isOk()).andReturn();

        String promoted = cookieValue(result, REFRESH_COOKIE);
        assertThat(cookieHeader(result, REFRESH_COOKIE)).contains("Path=/api/v1/auth;", "Max-Age=604800", "HttpOnly",
                "Secure", "SameSite=Strict");
        assertThat(cookieHeader(result, PENDING_COOKIE)).startsWith(PENDING_COOKIE + "=;").contains("Max-Age=0");
        assertThat(row(pending)).containsEntry("revoked_reason", "ROTATED");
        assertThat(row(promoted)).containsEntry("family_id", familyOf(legacy.refreshToken()))
                .containsEntry("revoked_reason", null);
        assertThat(meEmail(result)).isEqualTo(legacy.email());
        v1Refresh(new Cookie(REFRESH_COOKIE, promoted)).andExpect(status().isOk());
    }

    @Test
    void pendingIsPromotedWhenThePrimaryIsUnusable() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        Session stale = newSession();
        String expiredPrimary = cookieValue(v1Login(stale.email()), REFRESH_COOKIE);
        expire(expiredPrimary);

        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, expiredPrimary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn();
        assertThat(row(cookieValue(result, REFRESH_COOKIE))).containsEntry("family_id", familyOf(pending));
        assertThat(meEmail(result)).isEqualTo(legacy.email());

        Session legacy2 = newSession();
        String pending2 = migrateToPending(legacy2.refreshToken());
        v1Refresh(new Cookie(REFRESH_COOKIE, "not-a-real-token"), new Cookie(PENDING_COOKIE, pending2))
                .andExpect(status().isOk());
        assertThat(row(pending2)).containsEntry("revoked_reason", "ROTATED");
    }

    @Test
    void unknownPendingIsDroppedBesideAValidPrimaryAndRejectedAlone() throws Exception {
        Session user = newSession();
        String primary = cookieValue(v1Login(user.email()), REFRESH_COOKIE);
        MvcResult kept = v1Refresh(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, "bogus"))
                .andExpect(status().isOk()).andReturn();
        assertThat(cookieHeader(kept, PENDING_COOKIE)).startsWith(PENDING_COOKIE + "=;");
        assertThat(row(cookieValue(kept, REFRESH_COOKIE))).containsEntry("revoked_reason", null);

        assertBothV1CookiesCleared(v1Refresh(new Cookie(PENDING_COOKIE, "bogus"))
                .andExpect(status().isUnauthorized()).andReturn());
    }

    @Test
    void expiredPendingIsRejectedAndNotRotated() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        expire(pending);

        assertBothV1CookiesCleared(v1Refresh(new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isUnauthorized()).andReturn());
        assertThat(row(pending)).containsEntry("revoked_reason", null);
        assertThat(familySize(pending)).isEqualTo(2); // legacy token + pending token, no successor
    }

    @Test
    void revokedPendingIsRejected() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        v1Logout(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isNoContent());

        assertBothV1CookiesCleared(v1Refresh(new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isUnauthorized()).andReturn());
        assertThat(row(pending)).containsEntry("revoked_reason", "LOGOUT");
    }

    @Test
    void replayedPendingAloneTriggersReuseDetection() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        String promoted = cookieValue(v1Refresh(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isOk())
                .andReturn(), REFRESH_COOKIE);

        assertBothV1CookiesCleared(v1Refresh(new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isUnauthorized()).andReturn());
        assertThat(row(promoted)).containsEntry("revoked_reason", "REUSE_DETECTED");
        assertThat(activeInFamily(pending)).isZero();
    }

    @Test
    void replayedPendingBesideAValidPrimaryIsReportedAsReuseAndThePrimaryIsKept() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        String promoted = cookieValue(v1Refresh(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isOk())
                .andReturn(), REFRESH_COOKIE);
        Session other = newSession();
        String primary = cookieValue(v1Login(other.email()), REFRESH_COOKIE);

        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn();

        assertThat(meEmail(result)).isEqualTo(other.email());
        assertThat(row(cookieValue(result, REFRESH_COOKIE))).containsEntry("revoked_reason", null);
        // The replayed pending token's family is revoked as REUSE_DETECTED (not LOGOUT), its live token included.
        assertThat(row(promoted)).containsEntry("revoked_reason", "REUSE_DETECTED");
    }

    @Test
    void pendingCopyFromThePrimarysOwnFamilyNeverRevokesThePrimary() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        String promoted = cookieValue(v1Refresh(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isOk())
                .andReturn(), REFRESH_COOKIE);

        // Same family: the stale pending copy (already ROTATED) is dropped, not treated as a replay of the primary.
        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, promoted), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn();
        String next = cookieValue(result, REFRESH_COOKIE);
        assertThat(cookieHeader(result, PENDING_COOKIE)).startsWith(PENDING_COOKIE + "=;");
        assertThat(row(next)).containsEntry("revoked_reason", null);
        assertThat(activeInFamily(pending)).isOne();
        assertThat(jdbc.queryForObject("select count(*) from refresh_tokens where family_id = ?"
                + " and revoked_reason = 'REUSE_DETECTED'", Integer.class, familyOf(pending))).isZero();
    }

    @Test
    void legacyRefreshIgnoresAPendingCookie() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(newSession().refreshToken());
        MvcResult result = mvc.perform(withCsrf(post("/api/auth/refresh"))
                        .cookie(new Cookie(REFRESH_COOKIE, legacy.refreshToken()), new Cookie(PENDING_COOKIE, pending)))
                .andExpect(status().isOk()).andReturn();
        assertThat(cookieHeader(result, REFRESH_COOKIE)).contains("Path=/api/auth;");
        assertThat(setCookieHeader(result, PENDING_COOKIE)).isEmpty();
        assertThat(row(pending)).containsEntry("revoked_reason", null);
    }

    // ================================================================ v1 logout

    @Test
    void logoutWithBothCookiesRevokesBothFamiliesAndClearsEverything() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        Session other = newSession();
        String primary = cookieValue(v1Login(other.email()), REFRESH_COOKIE);

        MvcResult result = v1Logout(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isNoContent()).andReturn();

        assertThat(activeInFamily(primary)).isZero();
        assertThat(activeInFamily(pending)).isZero();
        assertThat(row(primary)).containsEntry("revoked_reason", "LOGOUT");
        assertThat(row(pending)).containsEntry("revoked_reason", "LOGOUT");
        List<String> refresh = headers(result, REFRESH_COOKIE);
        assertThat(refresh).hasSize(2);
        assertThat(refresh.get(0)).startsWith(REFRESH_COOKIE + "=;").contains("Path=/api/v1/auth;", "Max-Age=0");
        assertThat(refresh.get(1)).startsWith(REFRESH_COOKIE + "=;").contains("Path=/api/auth;", "Max-Age=0");
        assertThat(cookieHeader(result, PENDING_COOKIE)).startsWith(PENDING_COOKIE + "=;")
                .contains("Path=/api/v1/auth;", "Max-Age=0", "HttpOnly", "Secure", "SameSite=Strict");
    }

    @Test
    void logoutWithOnlyAPendingCookieRevokesThePendingFamily() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());

        v1Logout(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isNoContent());
        assertThat(activeInFamily(pending)).isZero();
        assertThat(row(pending)).containsEntry("revoked_reason", "LOGOUT");
    }

    @Test
    void logoutWithBothCookiesFromTheSameFamilyIsSafe() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        String promoted = cookieValue(v1Refresh(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isOk())
                .andReturn(), REFRESH_COOKIE);

        v1Logout(new Cookie(REFRESH_COOKIE, promoted), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isNoContent());
        assertThat(activeInFamily(promoted)).isZero();
        assertThat(row(promoted)).containsEntry("revoked_reason", "LOGOUT");
    }

    @Test
    void legacyLogoutDeletesThePendingCookieWithoutSeeingIt() throws Exception {
        // Documented residual (approved "logout clears both" policy): a browser never sends the pending cookie to a
        // legacy route, so a legacy logout deletes it without being able to revoke its family.
        Session legacy = newSession();
        String pending = migrateToPending(newSession().refreshToken());
        MvcResult result = logout(legacy.refreshToken()).andExpect(status().isNoContent()).andReturn();
        assertThat(cookieHeader(result, PENDING_COOKIE)).startsWith(PENDING_COOKIE + "=;").contains("Path=/api/v1/auth;");
        assertThat(row(pending)).containsEntry("revoked_reason", null);
    }

    // ================================================================ F5 (see SuspendedSessionPreservationTest)

    @Test
    void suspendedOwnersPendingSessionIsNotPromotedButItsCookieAndFamilyAreKept() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        accountStatusService.changeStatus(userId(legacy.email()), AccountStatus.SUSPENDED);

        MvcResult result = v1Refresh(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isUnauthorized())
                .andReturn();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(row(pending)).containsEntry("revoked_reason", null).containsEntry("replaced_by_id", null);
    }

    // ================================================================ helpers

    private ResultActions migrate(String legacyToken) throws Exception {
        return mvc.perform(withCsrf(post(MIGRATE)).cookie(new Cookie(REFRESH_COOKIE, legacyToken)));
    }

    private String migrateToPending(String legacyToken) throws Exception {
        return cookieValue(migrate(legacyToken).andExpect(status().isOk()).andReturn(), PENDING_COOKIE);
    }

    private ResultActions v1Refresh(Cookie... cookies) throws Exception {
        return mvc.perform(withCsrf(post("/api/v1/auth/refresh")).cookie(cookies));
    }

    private ResultActions v1Logout(Cookie... cookies) throws Exception {
        return mvc.perform(withCsrf(post("/api/v1/auth/logout")).cookie(cookies));
    }

    private MvcResult v1Login(String email) throws Exception {
        return mvc.perform(withCsrf(jsonPost("/api/v1/auth/login", Map.of("email", email, "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
    }

    private String meEmail(MvcResult authResult) throws Exception {
        String access = json(authResult).path("token").asText();
        return json(mvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isOk()).andReturn()).path("email").asText();
    }

    /** Set-Cookie headers for exactly this cookie name ("refresh_token" does not match "refresh_token_pending"). */
    private static List<String> headers(MvcResult result, String name) {
        return result.getResponse().getHeaders(HttpHeaders.SET_COOKIE).stream()
                .filter(h -> h.startsWith(name + "=")).toList();
    }

    private static String cookieHeader(MvcResult result, String name) {
        return setCookieHeader(result, name).orElseThrow(() -> new AssertionError("no Set-Cookie for " + name));
    }

    private static void assertOnlyLegacyCookieCleared(MvcResult result) {
        assertThat(headers(result, REFRESH_COOKIE)).singleElement().satisfies(h -> assertThat(h)
                .startsWith(REFRESH_COOKIE + "=;").contains("Path=/api/auth;", "Max-Age=0"));
        assertThat(setCookieHeader(result, PENDING_COOKIE)).isEmpty();
    }

    private static void assertBothV1CookiesCleared(MvcResult result) {
        assertThat(headers(result, REFRESH_COOKIE)).singleElement().satisfies(h -> assertThat(h)
                .startsWith(REFRESH_COOKIE + "=;").contains("Path=/api/v1/auth;", "Max-Age=0"));
        assertThat(cookieHeader(result, PENDING_COOKIE)).startsWith(PENDING_COOKIE + "=;")
                .contains("Path=/api/v1/auth;", "Max-Age=0");
    }

    private void expire(String rawToken) {
        jdbc.update("update refresh_tokens set expires_at = now() - interval '1 minute' where token_hash = ?",
                RefreshTokenService.hash(rawToken));
    }

    private Map<String, Object> row(String rawToken) {
        return jdbc.queryForMap("select id, family_id, revoked_reason, replaced_by_id from refresh_tokens"
                + " where token_hash = ?", RefreshTokenService.hash(rawToken));
    }

    private UUID familyOf(String rawToken) {
        return jdbc.queryForObject("select family_id from refresh_tokens where token_hash = ?", UUID.class,
                RefreshTokenService.hash(rawToken));
    }

    private int activeInFamily(String rawToken) {
        return jdbc.queryForObject("select count(*) from refresh_tokens where family_id = ? and revoked_at is null",
                Integer.class, familyOf(rawToken));
    }

    private int familySize(String rawToken) {
        return jdbc.queryForObject("select count(*) from refresh_tokens where family_id = ?", Integer.class,
                familyOf(rawToken));
    }

    private long userId(String email) {
        return jdbc.queryForObject("select id from users where email = ?", Long.class, email);
    }
}
