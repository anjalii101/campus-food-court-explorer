package com.campusfoodcourt.campus_foodcourt.auth;

import com.campusfoodcourt.campus_foodcourt.support.AbstractAuthApiTest;
import com.campusfoodcourt.campus_foodcourt.support.PausingClock;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Deterministic interleavings of migration, v1 refresh and logout, through the real HTTP stack.
 * <p>
 * Request A is paused at its first clock read inside {@link RefreshTokenService}. Every token operation reads the clock
 * there only after it holds its locks (owner row FOR SHARE, then the token row FOR UPDATE), so a paused A is known to
 * hold them. Request B then runs; when B must wait, the test proves it via PostgreSQL's lock-wait state rather than by
 * timing. The assertions check the server-side outcome: which token families are still active. Embedded PostgreSQL only.
 */
class SessionMigrationConcurrencyTest extends AbstractAuthApiTest {

    private static final PausingClock CLOCK = new PausingClock();
    private static final String PENDING_COOKIE = "refresh_token_pending";

    @TestBean
    private Clock clock;

    static Clock clock() {
        return CLOCK;
    }

    private ExecutorService pool;

    @BeforeEach
    void startPool() {
        pool = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void stopPool() {
        CLOCK.releaseAll();
        pool.shutdownNow();
    }

    @Test
    void twoSimultaneousMigrationsOfOneLegacySessionLeaveNoActiveFamily() throws Exception {
        Session legacy = newSession();
        MockHttpServletRequestBuilder first = migrate(legacy.refreshToken());
        MockHttpServletRequestBuilder second = migrate(legacy.refreshToken());

        PausingClock.Pause pause = CLOCK.newPauseWhenCalledFrom(RefreshTokenService.class);
        Future<MvcResult> a = pool.submit(paused(pause, first));
        pause.awaitReached();                                   // A holds the legacy token row
        Future<MvcResult> b = pool.submit(() -> mvc.perform(second).andReturn());
        PausingClock.awaitWaitingOnLock(jdbc);                  // B waits for that row
        assertThat(b.isDone()).isFalse();

        pause.release();
        MvcResult winner = a.get(30, TimeUnit.SECONDS);
        MvcResult loser = b.get(30, TimeUnit.SECONDS);
        assertThat(winner.getResponse().getStatus()).isEqualTo(200);
        assertThat(loser.getResponse().getStatus()).isEqualTo(401);

        // B presented an already rotated token: reuse detection revoked the family, A's pending successor included.
        String pending = cookieValue(winner, PENDING_COOKIE);
        assertThat(reason(pending)).isEqualTo("REUSE_DETECTED");
        assertThat(activeTokensOf(legacy.email())).as("no surviving (orphanable) session").isZero();
    }

    @Test
    void migrationAndV1RefreshDoNotBlockEachOtherAndTheNextRefreshResolvesThePendingSession() throws Exception {
        Session legacy = newSession();
        String primary = cookieValue(v1Login(legacy.email()), REFRESH_COOKIE);
        MockHttpServletRequestBuilder migration = migrate(legacy.refreshToken());

        PausingClock.Pause pause = CLOCK.newPauseWhenCalledFrom(RefreshTokenService.class);
        Future<MvcResult> a = pool.submit(paused(pause, migration));
        pause.awaitReached();

        // Different token rows, compatible share locks on the owner: the v1 refresh completes while A is paused.
        MvcResult refreshed = pool.submit(() -> mvc.perform(withCsrf(post("/api/v1/auth/refresh"))
                .cookie(new Cookie(REFRESH_COOKIE, primary))).andReturn()).get(30, TimeUnit.SECONDS);
        assertThat(refreshed.getResponse().getStatus()).isEqualTo(200);

        pause.release();
        MvcResult migrated = a.get(30, TimeUnit.SECONDS);
        assertThat(migrated.getResponse().getStatus()).isEqualTo(200);
        assertThat(activeTokensOf(legacy.email())).as("primary + pending").isEqualTo(2);

        // Step 2 sees both cookies: the primary wins and the pending family is ended.
        MvcResult resolved = mvc.perform(withCsrf(post("/api/v1/auth/refresh")).cookie(
                        new Cookie(REFRESH_COOKIE, cookieValue(refreshed, REFRESH_COOKIE)),
                        new Cookie(PENDING_COOKIE, cookieValue(migrated, PENDING_COOKIE))))
                .andReturn();
        assertThat(resolved.getResponse().getStatus()).isEqualTo(200);
        assertThat(activeTokensOf(legacy.email())).as("exactly one session survives").isOne();
    }

    @Test
    void legacyLogoutWaitingForAnInFlightMigrationAlsoRevokesThePendingSuccessor() throws Exception {
        Session legacy = newSession();
        MockHttpServletRequestBuilder migration = migrate(legacy.refreshToken());
        MockHttpServletRequestBuilder logout = withCsrf(post("/api/auth/logout"))
                .cookie(new Cookie(REFRESH_COOKIE, legacy.refreshToken()));

        PausingClock.Pause pause = CLOCK.newPauseWhenCalledFrom(RefreshTokenService.class);
        Future<MvcResult> a = pool.submit(paused(pause, migration));
        pause.awaitReached();
        Future<MvcResult> b = pool.submit(() -> mvc.perform(logout).andReturn());
        PausingClock.awaitWaitingOnLock(jdbc);

        pause.release();
        MvcResult migrated = a.get(30, TimeUnit.SECONDS);
        assertThat(migrated.getResponse().getStatus()).isEqualTo(200);
        assertThat(b.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(204);

        // Logout revokes the whole family, so the successor issued a moment earlier is revoked as well.
        assertThat(reason(cookieValue(migrated, PENDING_COOKIE))).isEqualTo("LOGOUT");
        assertThat(activeTokensOf(legacy.email())).isZero();
    }

    @Test
    void migrationWaitingForAnInFlightLegacyLogoutIsRejected() throws Exception {
        Session legacy = newSession();
        MockHttpServletRequestBuilder logout = withCsrf(post("/api/auth/logout"))
                .cookie(new Cookie(REFRESH_COOKIE, legacy.refreshToken()));
        MockHttpServletRequestBuilder migration = migrate(legacy.refreshToken());

        PausingClock.Pause pause = CLOCK.newPauseWhenCalledFrom(RefreshTokenService.class);
        Future<MvcResult> a = pool.submit(paused(pause, logout));
        pause.awaitReached();                                   // logout holds the token row
        Future<MvcResult> b = pool.submit(() -> mvc.perform(migration).andReturn());
        PausingClock.awaitWaitingOnLock(jdbc);

        pause.release();
        assertThat(a.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(204);
        MvcResult rejected = b.get(30, TimeUnit.SECONDS);
        assertThat(rejected.getResponse().getStatus()).isEqualTo(401);
        assertThat(setCookieHeader(rejected, PENDING_COOKIE)).isEmpty();
        assertThat(activeTokensOf(legacy.email())).isZero();
    }

    @Test
    void twoSimultaneousPromotionsOfOnePendingSessionLeaveNoActiveFamily() throws Exception {
        Session legacy = newSession();
        String pending = cookieValue(mvc.perform(migrate(legacy.refreshToken())).andReturn(), PENDING_COOKIE);
        MockHttpServletRequestBuilder first = withCsrf(post("/api/v1/auth/refresh"))
                .cookie(new Cookie(PENDING_COOKIE, pending));
        MockHttpServletRequestBuilder second = withCsrf(post("/api/v1/auth/refresh"))
                .cookie(new Cookie(PENDING_COOKIE, pending));

        PausingClock.Pause pause = CLOCK.newPauseWhenCalledFrom(RefreshTokenService.class);
        Future<MvcResult> a = pool.submit(paused(pause, first));
        pause.awaitReached();
        Future<MvcResult> b = pool.submit(() -> mvc.perform(second).andReturn());
        PausingClock.awaitWaitingOnLock(jdbc);

        pause.release();
        MvcResult promoted = a.get(30, TimeUnit.SECONDS);
        assertThat(promoted.getResponse().getStatus()).isEqualTo(200);
        assertThat(b.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(401);
        assertThat(reason(cookieValue(promoted, REFRESH_COOKIE))).isEqualTo("REUSE_DETECTED");
        assertThat(activeTokensOf(legacy.email())).isZero();
    }

    /**
     * Documented limitation: a v1 logout cannot see a pending cookie that a concurrent migration has not yet set. The
     * server-side result is a live pending family; whether the browser keeps its cookie depends on the order in which
     * it applies the two responses (logout deletes it, migration sets it). Only a client that runs logout and migration
     * at the same time, against the documented single-flight flow, can get here.
     */
    @Test
    void v1LogoutRacingAMigrationCannotRevokeTheNewPendingSession() throws Exception {
        Session legacy = newSession();
        String primary = cookieValue(v1Login(legacy.email()), REFRESH_COOKIE);
        MockHttpServletRequestBuilder migration = migrate(legacy.refreshToken());

        PausingClock.Pause pause = CLOCK.newPauseWhenCalledFrom(RefreshTokenService.class);
        Future<MvcResult> a = pool.submit(paused(pause, migration));
        pause.awaitReached();
        MvcResult logout = pool.submit(() -> mvc.perform(withCsrf(post("/api/v1/auth/logout"))
                .cookie(new Cookie(REFRESH_COOKIE, primary))).andReturn()).get(30, TimeUnit.SECONDS);
        assertThat(logout.getResponse().getStatus()).isEqualTo(204);
        assertThat(setCookieHeader(logout, PENDING_COOKIE).orElseThrow()).startsWith(PENDING_COOKIE + "=;");

        pause.release();
        MvcResult migrated = a.get(30, TimeUnit.SECONDS);
        assertThat(migrated.getResponse().getStatus()).isEqualTo(200);
        assertThat(reason(primary)).isEqualTo("LOGOUT");
        assertThat(reason(cookieValue(migrated, PENDING_COOKIE))).as("the concurrent pending session stays live")
                .isNull();
        assertThat(activeTokensOf(legacy.email())).isOne();
    }

    // ---------------------------------------------------------------- helpers

    private MockHttpServletRequestBuilder migrate(String legacyToken) throws Exception {
        return withCsrf(post("/api/auth/migrate-session")).cookie(new Cookie(REFRESH_COOKIE, legacyToken));
    }

    private MvcResult v1Login(String email) throws Exception {
        return mvc.perform(withCsrf(jsonPost("/api/v1/auth/login", Map.of("email", email, "password", PASSWORD))))
                .andReturn();
    }

    private Callable<MvcResult> paused(PausingClock.Pause pause, MockHttpServletRequestBuilder request) {
        return () -> {
            pause.bindToCurrentThread();
            return mvc.perform(request).andReturn();
        };
    }

    private String reason(String rawToken) {
        return jdbc.queryForObject("select revoked_reason from refresh_tokens where token_hash = ?", String.class,
                RefreshTokenService.hash(rawToken));
    }

    private int activeTokensOf(String email) {
        return jdbc.queryForObject("select count(*) from refresh_tokens t join users u on u.id = t.user_id"
                + " where u.email = ? and t.revoked_at is null", Integer.class, email);
    }
}
