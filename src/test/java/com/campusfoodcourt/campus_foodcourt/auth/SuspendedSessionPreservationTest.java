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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F5: a refresh refused only because the account is SUSPENDED keeps the session <b>and</b> the browser's cookies
 * (primary, pending, legacy), so the same session resumes after reactivation. Deactivation and every invalid-token case
 * (expired, revoked, replayed, unknown) keep clearing cookies. Embedded PostgreSQL only.
 */
class SuspendedSessionPreservationTest extends AbstractAuthApiTest {

    private static final String PENDING_COOKIE = "refresh_token_pending";
    private static final String INVALID_REFRESH_DETAIL = "Invalid or expired refresh token";

    @Autowired
    private AccountStatusService accountStatusService;

    // ================================================================ 1-2: primary v1 session

    @Test
    void suspendedPrimaryV1RefreshIsRejectedWithoutClearingTheCookieOrTouchingTheToken() throws Exception {
        String email = registerUser();
        String primary = cookieValue(v1Login(email), REFRESH_COOKIE);
        Map<String, Object> before = row(primary);
        suspend(email);

        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, primary)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value(INVALID_REFRESH_DETAIL)).andReturn();

        assertNoSetCookie(result);
        assertThat(json(result).has("token")).isFalse();
        assertThat(row(primary)).isEqualTo(before).containsEntry("revoked_reason", null)
                .containsEntry("replaced_by_id", null);
        assertThat(familySize(primary)).isOne();
    }

    @Test
    void sameV1CookieRefreshesNormallyAfterReactivation() throws Exception {
        String email = registerUser();
        String primary = cookieValue(v1Login(email), REFRESH_COOKIE);
        suspend(email);
        v1Refresh(new Cookie(REFRESH_COOKIE, primary)).andExpect(status().isUnauthorized());

        activate(email);
        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, primary)).andExpect(status().isOk()).andReturn();

        String next = cookieValue(result, REFRESH_COOKIE);
        assertThat(next).isNotEqualTo(primary);
        assertThat(cookieHeader(result, REFRESH_COOKIE)).contains("Path=/api/v1/auth;", "Max-Age=604800");
        assertThat(row(primary)).containsEntry("revoked_reason", "ROTATED").containsEntry("replaced_by_id",
                row(next).get("id"));
        assertThat(row(next)).containsEntry("family_id", familyOf(primary)).containsEntry("revoked_reason", null);
        assertThat(meEmail(result)).isEqualTo(email);
    }

    // ================================================================ 3-4: pending session promotion

    @Test
    void suspendedPendingPromotionIsRejectedWithoutClearingThePendingCookieOrTouchingItsFamily() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        Map<String, Object> before = row(pending);
        suspend(legacy.email());

        MvcResult result = v1Refresh(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value(INVALID_REFRESH_DETAIL)).andReturn();

        assertNoSetCookie(result);
        assertThat(row(pending)).isEqualTo(before).containsEntry("revoked_reason", null);
        assertThat(activeInFamily(pending)).isOne();
        assertThat(familySize(pending)).isEqualTo(2); // legacy token (ROTATED) + pending token, no successor
    }

    @Test
    void samePendingCookieIsPromotedAfterReactivation() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        suspend(legacy.email());
        v1Refresh(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isUnauthorized());

        activate(legacy.email());
        MvcResult result = v1Refresh(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isOk()).andReturn();

        String promoted = cookieValue(result, REFRESH_COOKIE);
        assertNewV1PrimaryCookie(result);
        assertPendingCookieCleared(result);
        assertThat(row(pending)).containsEntry("revoked_reason", "ROTATED")
                .containsEntry("replaced_by_id", row(promoted).get("id"));
        assertThat(row(promoted)).containsEntry("family_id", familyOf(pending)).containsEntry("revoked_reason", null);
        assertThat(meEmail(result)).isEqualTo(legacy.email());
    }

    // ================================================================ 5-6: legacy refresh

    @Test
    void suspendedLegacyRefreshIsRejectedWithoutClearingTheLegacyCookie() throws Exception {
        Session legacy = newSession();
        Map<String, Object> before = row(legacy.refreshToken());
        suspend(legacy.email());

        MvcResult result = refresh(legacy.refreshToken()).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value(INVALID_REFRESH_DETAIL)).andReturn();

        assertNoSetCookie(result);
        assertThat(row(legacy.refreshToken())).isEqualTo(before).containsEntry("revoked_reason", null);
        assertThat(activeInFamily(legacy.refreshToken())).isOne();
    }

    @Test
    void sameLegacyCookieRefreshesNormallyAfterReactivation() throws Exception {
        Session legacy = newSession();
        suspend(legacy.email());
        refresh(legacy.refreshToken()).andExpect(status().isUnauthorized());

        activate(legacy.email());
        MvcResult result = refresh(legacy.refreshToken()).andExpect(status().isOk()).andReturn();

        String next = cookieValue(result, REFRESH_COOKIE);
        assertThat(headers(result, REFRESH_COOKIE)).singleElement().satisfies(h -> assertThat(h)
                .doesNotStartWith(REFRESH_COOKIE + "=;")
                .contains("Path=/api/auth;", "Max-Age=604800", "HttpOnly", "Secure", "SameSite=Strict"));
        assertThat(row(legacy.refreshToken())).containsEntry("revoked_reason", "ROTATED")
                .containsEntry("replaced_by_id", row(next).get("id"));
        assertThat(row(next)).containsEntry("family_id", familyOf(legacy.refreshToken()))
                .containsEntry("revoked_reason", null);
        assertThat(meEmail(result)).isEqualTo(legacy.email());
    }

    // ================================================================ 7: legacy-to-v1 migration

    @Test
    void suspendedMigrationKeepsTheLegacyCookieIssuesNoPendingCookieAndSucceedsAfterReactivation() throws Exception {
        Session legacy = newSession();
        Map<String, Object> before = row(legacy.refreshToken());
        suspend(legacy.email());

        MvcResult rejected = migrate(legacy.refreshToken()).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value(INVALID_REFRESH_DETAIL)).andReturn();

        assertNoSetCookie(rejected);
        assertThat(row(legacy.refreshToken())).isEqualTo(before);
        assertThat(familySize(legacy.refreshToken())).as("no rotation, no pending successor").isOne();

        activate(legacy.email());
        MvcResult migrated = migrate(legacy.refreshToken()).andExpect(status().isOk()).andReturn();
        String pending = cookieValue(migrated, PENDING_COOKIE);
        assertThat(cookieHeader(migrated, PENDING_COOKIE)).doesNotStartWith(PENDING_COOKIE + "=;")
                .contains("Path=/api/v1/auth;", "Max-Age=604800", "HttpOnly", "Secure", "SameSite=Strict");
        // The legacy cookie is deleted; the v1 refresh cookie is never written by a migration.
        assertThat(headers(migrated, REFRESH_COOKIE)).singleElement().satisfies(h -> assertThat(h)
                .startsWith(REFRESH_COOKIE + "=;").contains("Path=/api/auth;", "Max-Age=0"));
        assertThat(row(legacy.refreshToken())).containsEntry("revoked_reason", "ROTATED")
                .containsEntry("replaced_by_id", row(pending).get("id"));
        assertThat(meEmail(migrated)).isEqualTo(legacy.email());

        MvcResult adopted = v1Refresh(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isOk()).andReturn();
        assertNewV1PrimaryCookie(adopted);
        assertPendingCookieCleared(adopted);
        assertThat(row(cookieValue(adopted, REFRESH_COOKIE))).containsEntry("family_id", familyOf(pending));
        assertThat(meEmail(adopted)).isEqualTo(legacy.email());
    }

    // ================================================================ 8: primary + pending precedence

    @Test
    void suspendedPrimaryKeepsPrecedenceOverAnActivePendingSessionAndNothingIsChanged() throws Exception {
        String suspendedEmail = registerUser();
        String primary = cookieValue(v1Login(suspendedEmail), REFRESH_COOKIE);
        Session other = newSession(); // a different, ACTIVE user's legacy session, migrated to pending
        String pending = migrateToPending(other.refreshToken());
        Map<String, Object> primaryBefore = row(primary);
        Map<String, Object> pendingBefore = row(pending);
        suspend(suspendedEmail);

        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isUnauthorized()).andReturn();

        // The suspended primary is not "conclusively unusable": the pending session neither replaces it (it would
        // overwrite the primary cookie) nor is discarded, and no cookie is deleted.
        assertNoSetCookie(result);
        assertThat(row(primary)).isEqualTo(primaryBefore);
        assertThat(row(pending)).isEqualTo(pendingBefore);
        assertThat(activeInFamily(primary)).isOne();
        assertThat(activeInFamily(pending)).isOne();

        // After reactivation the ordinary rule applies: the usable primary wins and the pending session is discarded.
        activate(suspendedEmail);
        MvcResult resumed = v1Refresh(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn();
        assertThat(meEmail(resumed)).isEqualTo(suspendedEmail);
        assertNewV1PrimaryCookie(resumed);
        assertThat(row(cookieValue(resumed, REFRESH_COOKIE))).containsEntry("family_id", familyOf(primary));
        assertThat(row(primary)).containsEntry("revoked_reason", "ROTATED");
        assertPendingCookieCleared(resumed);
        assertThat(row(pending)).containsEntry("revoked_reason", "LOGOUT");
        assertThat(activeInFamily(pending)).isZero();
    }

    @Test
    void suspendedPrimaryAndPendingOfTheSameUserAreBothKept() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        String primary = cookieValue(v1Login(legacy.email()), REFRESH_COOKIE);
        suspend(legacy.email());

        assertNoSetCookie(v1Refresh(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isUnauthorized()).andReturn());

        assertThat(activeInFamily(primary)).isOne();
        assertThat(activeInFamily(pending)).isOne();
        assertThat(row(primary)).containsEntry("replaced_by_id", null);
        assertThat(row(pending)).containsEntry("replaced_by_id", null);
    }

    @Test
    void unusablePrimaryFallsBackToASuspendedPendingSessionWhichIsKeptWithoutClearingCookies() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        String expiredPrimary = cookieValue(v1Login(registerUser()), REFRESH_COOKIE);
        expire(expiredPrimary);
        suspend(legacy.email());

        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, expiredPrimary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isUnauthorized()).andReturn();

        // The suspension of the fallback session decides the response: no cookie is deleted (approved policy; the
        // stale primary cookie stays, harmlessly, until the next successful refresh replaces it).
        assertNoSetCookie(result);
        assertThat(row(pending)).containsEntry("revoked_reason", null).containsEntry("replaced_by_id", null);
        assertThat(row(expiredPrimary)).containsEntry("revoked_reason", null); // expired, never rotated or revoked

        activate(legacy.email());
        MvcResult promoted = v1Refresh(new Cookie(REFRESH_COOKIE, expiredPrimary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn();
        assertThat(meEmail(promoted)).isEqualTo(legacy.email());
        assertNewV1PrimaryCookie(promoted);
        assertPendingCookieCleared(promoted);
        assertThat(row(cookieValue(promoted, REFRESH_COOKIE))).containsEntry("family_id", familyOf(pending));
    }

    // ================================================================ 8b: ACTIVE primary + SUSPENDED pending

    @Test
    void activePrimaryRefreshesWhileASuspendedPendingSessionOfAnotherFamilyIsKeptUntouched() throws Exception {
        // Approved exception to "a usable primary discards a different-family pending session": suspension never
        // ends a session, so the suspended owner's pending session and cookie are both left exactly as they were.
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        String activeEmail = registerUser();
        String primary = cookieValue(v1Login(activeEmail), REFRESH_COOKIE);
        suspend(legacy.email());
        Map<String, Object> pendingBefore = row(pending);

        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn();

        // The primary is refreshed normally: rotated within its family, new cookie issued, access token for its user.
        String rotated = cookieValue(result, REFRESH_COOKIE);
        assertNewV1PrimaryCookie(result);
        assertThat(row(primary)).containsEntry("revoked_reason", "ROTATED")
                .containsEntry("replaced_by_id", row(rotated).get("id"));
        assertThat(row(rotated)).containsEntry("family_id", familyOf(primary)).containsEntry("revoked_reason", null);
        assertThat(meEmail(result)).isEqualTo(activeEmail);

        // The pending cookie is neither cleared nor overwritten: the only Set-Cookie is the new primary cookie.
        assertThat(setCookieHeader(result, PENDING_COOKIE)).isEmpty();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).hasSize(1);
        // The pending token is not rotated, not revoked, and its family is still active.
        assertThat(row(pending)).isEqualTo(pendingBefore).containsEntry("revoked_reason", null)
                .containsEntry("replaced_by_id", null);
        assertThat(activeInFamily(pending)).isOne();
        assertThat(familySize(pending)).isEqualTo(2); // legacy token (ROTATED) + pending token, no successor

        // While the suspension lasts, the primary keeps refreshing and the pending session keeps being kept.
        MvcResult again = v1Refresh(new Cookie(REFRESH_COOKIE, rotated), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn();
        assertThat(setCookieHeader(again, PENDING_COOKIE)).isEmpty();
        assertThat(row(pending)).isEqualTo(pendingBefore);
        assertThat(row(rotated)).containsEntry("revoked_reason", "ROTATED");
    }

    @Test
    void keptSuspendedPendingSessionIsDiscardedNormallyOnceItsOwnerIsReactivated() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        String activeEmail = registerUser();
        String primary = cookieValue(v1Login(activeEmail), REFRESH_COOKIE);
        suspend(legacy.email());
        String rotated = cookieValue(v1Refresh(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn(), REFRESH_COOKIE);
        assertThat(activeInFamily(pending)).isOne();

        activate(legacy.email());
        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, rotated), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn();

        // Ordinary primary-wins rule: pending family revoked (LOGOUT) and its cookie deleted.
        assertPendingCookieCleared(result);
        assertThat(row(pending)).containsEntry("revoked_reason", "LOGOUT");
        assertThat(activeInFamily(pending)).isZero();
        // The primary session continues normally.
        String next = cookieValue(result, REFRESH_COOKIE);
        assertNewV1PrimaryCookie(result);
        assertThat(row(rotated)).containsEntry("revoked_reason", "ROTATED")
                .containsEntry("replaced_by_id", row(next).get("id"));
        assertThat(meEmail(result)).isEqualTo(activeEmail);
        MvcResult later = v1Refresh(new Cookie(REFRESH_COOKIE, next)).andExpect(status().isOk()).andReturn();
        assertThat(row(cookieValue(later, REFRESH_COOKIE))).containsEntry("family_id", familyOf(primary));
    }

    @Test
    void activePrimaryStillDiscardsAnActivePendingSessionOfAnotherFamily() throws Exception {
        // Unchanged rule when both owners are ACTIVE.
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        String activeEmail = registerUser();
        String primary = cookieValue(v1Login(activeEmail), REFRESH_COOKIE);

        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn();

        assertNewV1PrimaryCookie(result);
        assertThat(row(primary)).containsEntry("revoked_reason", "ROTATED");
        assertThat(meEmail(result)).isEqualTo(activeEmail);
        assertPendingCookieCleared(result);
        assertThat(row(pending)).containsEntry("revoked_reason", "LOGOUT").containsEntry("replaced_by_id", null);
        assertThat(activeInFamily(pending)).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = AccountStatus.class, names = {"ACTIVE", "SUSPENDED"})
    void expiredPendingBesideAnActivePrimaryIsDiscardedWhateverItsOwnersStatus(AccountStatus ownerStatus)
            throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        expire(pending);
        setStatus(legacy.email(), ownerStatus);
        String primary = cookieValue(v1Login(registerUser()), REFRESH_COOKIE);

        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn();

        assertNewV1PrimaryCookie(result);
        assertPendingCookieCleared(result);
        // An expired token is not a session suspension can preserve: discarded exactly as before.
        assertThat(row(pending)).containsEntry("revoked_reason", "LOGOUT").containsEntry("replaced_by_id", null);
        assertThat(activeInFamily(pending)).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = AccountStatus.class, names = {"ACTIVE", "SUSPENDED"})
    void revokedPendingBesideAnActivePrimaryIsDroppedWhateverItsOwnersStatus(AccountStatus ownerStatus)
            throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        mvc.perform(withCsrf(post("/api/v1/auth/logout")).cookie(new Cookie(PENDING_COOKIE, pending)))
                .andExpect(status().isNoContent());
        Map<String, Object> pendingBefore = row(pending);
        setStatus(legacy.email(), ownerStatus);
        String primary = cookieValue(v1Login(registerUser()), REFRESH_COOKIE);

        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn();

        assertNewV1PrimaryCookie(result);
        assertPendingCookieCleared(result);
        assertThat(row(pending)).isEqualTo(pendingBefore).containsEntry("revoked_reason", "LOGOUT");
    }

    @ParameterizedTest
    @EnumSource(value = AccountStatus.class, names = {"ACTIVE", "SUSPENDED"})
    void replayedPendingBesideAnActivePrimaryTriggersReuseDetectionWhateverItsOwnersStatus(AccountStatus ownerStatus)
            throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        String promoted = cookieValue(v1Refresh(new Cookie(PENDING_COOKIE, pending)).andExpect(status().isOk())
                .andReturn(), REFRESH_COOKIE); // pending is now ROTATED; presenting it again is a replay
        setStatus(legacy.email(), ownerStatus);
        String activeEmail = registerUser();
        String primary = cookieValue(v1Login(activeEmail), REFRESH_COOKIE);

        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isOk()).andReturn();

        assertNewV1PrimaryCookie(result);
        assertThat(meEmail(result)).isEqualTo(activeEmail);
        assertPendingCookieCleared(result);
        assertThat(row(promoted)).containsEntry("revoked_reason", "REUSE_DETECTED");
        assertThat(activeInFamily(pending)).isZero();
    }

    @Test
    void unknownPendingBesideAnActivePrimaryIsDropped() throws Exception {
        String primary = cookieValue(v1Login(registerUser()), REFRESH_COOKIE);

        MvcResult result = v1Refresh(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, "not-a-real-token"))
                .andExpect(status().isOk()).andReturn();

        assertNewV1PrimaryCookie(result);
        assertPendingCookieCleared(result);
    }

    // ================================================================ 9: deactivation unchanged

    @Test
    void deactivatedPrimaryIsRevokedRejectedAndClearedAndReactivationRequiresANewLogin() throws Exception {
        String email = registerUser();
        String primary = cookieValue(v1Login(email), REFRESH_COOKIE);
        accountStatusService.changeStatus(userId(email), AccountStatus.DEACTIVATED);

        assertThat(row(primary)).containsEntry("revoked_reason", "ACCOUNT_DEACTIVATED");
        assertBothV1CookiesCleared(v1Refresh(new Cookie(REFRESH_COOKIE, primary))
                .andExpect(status().isUnauthorized()).andReturn());

        activate(email);
        assertBothV1CookiesCleared(v1Refresh(new Cookie(REFRESH_COOKIE, primary))
                .andExpect(status().isUnauthorized()).andReturn());
        assertThat(activeInFamily(primary)).isZero();
        v1Login(email); // a fresh login is the only way back
    }

    @Test
    void deactivatedPendingAndLegacySessionsAreRejectedAndCleared() throws Exception {
        Session legacy = newSession();
        Session migrated = newSession();
        String pending = migrateToPending(migrated.refreshToken());
        accountStatusService.changeStatus(userId(legacy.email()), AccountStatus.DEACTIVATED);
        accountStatusService.changeStatus(userId(migrated.email()), AccountStatus.DEACTIVATED);

        assertBothV1CookiesCleared(v1Refresh(new Cookie(PENDING_COOKIE, pending))
                .andExpect(status().isUnauthorized()).andReturn());
        assertOnlyLegacyCookieCleared(refresh(legacy.refreshToken()).andExpect(status().isUnauthorized()).andReturn());
        assertOnlyLegacyCookieCleared(migrate(legacy.refreshToken()).andExpect(status().isUnauthorized()).andReturn());
        assertThat(row(pending)).containsEntry("revoked_reason", "ACCOUNT_DEACTIVATED");
        assertThat(row(legacy.refreshToken())).containsEntry("revoked_reason", "ACCOUNT_DEACTIVATED");
    }

    @Test
    void deactivatedStatusWrittenDirectlyIsStillAnOrdinaryInvalidTokenThatClearsTheCookie() throws Exception {
        // Defence in depth: tokens not revoked (no AccountStatusService), but only SUSPENDED preserves cookies.
        String email = registerUser();
        String primary = cookieValue(v1Login(email), REFRESH_COOKIE);
        jdbc.update("update users set account_status = 'DEACTIVATED' where email = ?", email);

        assertBothV1CookiesCleared(v1Refresh(new Cookie(REFRESH_COOKIE, primary))
                .andExpect(status().isUnauthorized()).andReturn());
        assertThat(row(primary)).containsEntry("revoked_reason", null).containsEntry("replaced_by_id", null);
    }

    // ================================================================ 10: invalid tokens of a suspended account

    @Test
    void expiredTokenOfASuspendedAccountStillClearsTheCookie() throws Exception {
        String email = registerUser();
        String primary = cookieValue(v1Login(email), REFRESH_COOKIE);
        expire(primary);
        suspend(email);

        assertBothV1CookiesCleared(v1Refresh(new Cookie(REFRESH_COOKIE, primary))
                .andExpect(status().isUnauthorized()).andReturn());
    }

    @Test
    void tokenThatExpiresDuringSuspensionIsTreatedAsExpiredAndCleared() throws Exception {
        String email = registerUser();
        String primary = cookieValue(v1Login(email), REFRESH_COOKIE);
        suspend(email);
        // While still valid, the suspended session is preserved.
        assertNoSetCookie(v1Refresh(new Cookie(REFRESH_COOKIE, primary)).andExpect(status().isUnauthorized())
                .andReturn());

        expire(primary); // the rolling inactivity window runs out during the suspension
        assertBothV1CookiesCleared(v1Refresh(new Cookie(REFRESH_COOKIE, primary))
                .andExpect(status().isUnauthorized()).andReturn());
        assertThat(row(primary)).containsEntry("revoked_reason", null).containsEntry("replaced_by_id", null);
        assertThat(familySize(primary)).isOne();

        activate(email); // reactivation does not revive an expired session
        assertBothV1CookiesCleared(v1Refresh(new Cookie(REFRESH_COOKIE, primary))
                .andExpect(status().isUnauthorized()).andReturn());
        assertThat(familySize(primary)).isOne();
    }

    @Test
    void revokedTokenOfASuspendedAccountStillClearsTheCookie() throws Exception {
        Session legacy = newSession();
        logout(legacy.refreshToken()).andExpect(status().isNoContent());
        suspend(legacy.email());

        assertOnlyLegacyCookieCleared(refresh(legacy.refreshToken()).andExpect(status().isUnauthorized()).andReturn());
        assertThat(row(legacy.refreshToken())).containsEntry("revoked_reason", "LOGOUT");
    }

    @Test
    void replayedTokenOfASuspendedAccountStillTriggersReuseDetectionAndClearsTheCookie() throws Exception {
        String email = registerUser();
        String original = cookieValue(v1Login(email), REFRESH_COOKIE);
        String successor = cookieValue(v1Refresh(new Cookie(REFRESH_COOKIE, original)).andExpect(status().isOk())
                .andReturn(), REFRESH_COOKIE);
        suspend(email);

        assertBothV1CookiesCleared(v1Refresh(new Cookie(REFRESH_COOKIE, original))
                .andExpect(status().isUnauthorized()).andReturn());
        assertThat(row(successor)).containsEntry("revoked_reason", "REUSE_DETECTED");
        assertThat(activeInFamily(original)).isZero();

        activate(email);
        v1Refresh(new Cookie(REFRESH_COOKIE, successor)).andExpect(status().isUnauthorized());
    }

    @Test
    void unknownTokenStillClearsTheCookieAndHasTheSameBodyAsASuspendedRejection() throws Exception {
        String email = registerUser();
        String primary = cookieValue(v1Login(email), REFRESH_COOKIE);
        suspend(email);

        MvcResult unknown = v1Refresh(new Cookie(REFRESH_COOKIE, "not-a-real-token"))
                .andExpect(status().isUnauthorized()).andReturn();
        MvcResult suspended = v1Refresh(new Cookie(REFRESH_COOKIE, primary))
                .andExpect(status().isUnauthorized()).andReturn();

        assertBothV1CookiesCleared(unknown);
        assertThat(suspended.getResponse().getContentAsString())
                .isEqualTo(unknown.getResponse().getContentAsString());
        assertThat(suspended.getResponse().getContentAsString().toLowerCase())
                .doesNotContain("suspend", "deactivat", "status\":\"");
    }

    @Test
    void logoutWhileSuspendedStillRevokesBothSessionsAndClearsEveryCookie() throws Exception {
        Session legacy = newSession();
        String pending = migrateToPending(legacy.refreshToken());
        String primary = cookieValue(v1Login(legacy.email()), REFRESH_COOKIE);
        suspend(legacy.email());

        MvcResult result = mvc.perform(withCsrf(post("/api/v1/auth/logout"))
                        .cookie(new Cookie(REFRESH_COOKIE, primary), new Cookie(PENDING_COOKIE, pending)))
                .andExpect(status().isNoContent()).andReturn();

        assertThat(headers(result, REFRESH_COOKIE)).hasSize(2).allSatisfy(h -> assertThat(h).contains("Max-Age=0"));
        assertThat(cookieHeader(result, PENDING_COOKIE)).contains("Max-Age=0");
        assertThat(row(primary)).containsEntry("revoked_reason", "LOGOUT");
        assertThat(row(pending)).containsEntry("revoked_reason", "LOGOUT");

        activate(legacy.email());
        v1Refresh(new Cookie(REFRESH_COOKIE, primary)).andExpect(status().isUnauthorized());
    }

    // ================================================================ helpers

    private String registerUser() throws Exception {
        String email = uniqueEmail();
        register("Test User", email, PASSWORD).andExpect(status().isCreated());
        return email;
    }

    private void suspend(String email) {
        accountStatusService.changeStatus(userId(email), AccountStatus.SUSPENDED);
    }

    private void activate(String email) {
        accountStatusService.changeStatus(userId(email), AccountStatus.ACTIVE);
    }

    private void setStatus(String email, AccountStatus status) {
        accountStatusService.changeStatus(userId(email), status);
    }

    /** Exactly one v1 primary Set-Cookie, carrying a new token with the full attributes and lifetime. */
    private static void assertNewV1PrimaryCookie(MvcResult result) {
        assertThat(headers(result, REFRESH_COOKIE)).singleElement().satisfies(h -> assertThat(h)
                .doesNotStartWith(REFRESH_COOKIE + "=;")
                .contains("Path=/api/v1/auth;", "Max-Age=604800", "HttpOnly", "Secure", "SameSite=Strict"));
    }

    /** The pending cookie is deleted, with the same path and attributes it was issued with. */
    private static void assertPendingCookieCleared(MvcResult result) {
        assertThat(headers(result, PENDING_COOKIE)).singleElement().satisfies(h -> assertThat(h)
                .startsWith(PENDING_COOKIE + "=;")
                .contains("Path=/api/v1/auth;", "Max-Age=0", "HttpOnly", "Secure", "SameSite=Strict"));
    }

    private ResultActions migrate(String legacyToken) throws Exception {
        return mvc.perform(withCsrf(post("/api/auth/migrate-session")).cookie(new Cookie(REFRESH_COOKIE, legacyToken)));
    }

    private String migrateToPending(String legacyToken) throws Exception {
        return cookieValue(migrate(legacyToken).andExpect(status().isOk()).andReturn(), PENDING_COOKIE);
    }

    private ResultActions v1Refresh(Cookie... cookies) throws Exception {
        return mvc.perform(withCsrf(post("/api/v1/auth/refresh")).cookie(cookies));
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

    /** No Set-Cookie at all: neither refresh cookie is cleared, changed or replaced. */
    private static void assertNoSetCookie(MvcResult result) {
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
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

    /** Every column that a rotation or revocation would change. */
    private Map<String, Object> row(String rawToken) {
        return jdbc.queryForMap("select id, family_id, expires_at, revoked_at, revoked_reason, replaced_by_id"
                + " from refresh_tokens where token_hash = ?", RefreshTokenService.hash(rawToken));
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
