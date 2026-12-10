package com.campusfoodcourt.campus_foodcourt.auth;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import org.springframework.web.util.WebUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Builds and reads the refresh-token cookies. Issuing and clearing share one builder, so HttpOnly, Secure, SameSite
 * and Path are always identical for a given cookie; only value and Max-Age differ.
 * <p>
 * <b>Two API versions, two cookie paths.</b> The primary refresh cookie ({@code app.auth.cookie.name}) is path-scoped
 * to the auth endpoints that use it: {@code app.auth.cookie.path} ({@code /api/v1/auth}) for the current API and
 * {@code app.auth.cookie.legacy-path} ({@code /api/auth}) for the deprecated one. A response always sets it for the
 * path of the route that was called, so the browser sends it back only to that same API version. The two paths do not
 * overlap, so no request ever carries both versions' cookies.
 * <p>
 * <b>Pending cookie.</b> {@code POST /api/auth/migrate-session} moves a legacy session to v1 by rotating it and setting
 * the successor as {@value #PENDING_SUFFIX}-suffixed cookie ({@code refresh_token_pending}) on the <b>v1</b> path, with
 * the same attributes and lifetime policy as the primary cookie. Because it has a different name it never overwrites an
 * existing v1 refresh cookie, and because it lives on the v1 path every v1 endpoint receives both cookies, so the
 * server (not a client-side hint) decides which session survives (see {@code AuthService.refresh(primary, pending)}).
 * <p>
 * A token is only ever placed in <b>one</b> cookie: the rotating token is never copied, so a stale copy can never be
 * presented as a replay.
 */
@Component
public class RefreshTokenCookies {

    static final String PENDING_SUFFIX = "_pending";

    private final AuthProperties.Cookie settings;
    private final String pendingName;
    private final Clock clock;

    public RefreshTokenCookies(AuthProperties authProperties, Clock clock) {
        this.settings = authProperties.cookie();
        this.pendingName = settings.name() + PENDING_SUFFIX;
        this.clock = clock;
    }

    /** Name of the pending cookie ({@code refresh_token_pending}). */
    public String pendingName() {
        return pendingName;
    }

    /** Primary refresh cookie for the request's API version; lifetime matches the token's rolling inactivity expiry. */
    public List<ResponseCookie> issue(HttpServletRequest request, String rawToken, Instant expiresAt) {
        return List.of(issueAt(settings.name(), pathFor(request), rawToken, expiresAt));
    }

    /** Pending cookie on the v1 path, holding the successor of a migrated legacy session. */
    public ResponseCookie issuePending(String rawToken, Instant expiresAt) {
        return issueAt(pendingName, settings.path(), rawToken, expiresAt);
    }

    /**
     * Deletes what a rejected refresh of the request's API version leaves invalid: the legacy cookie, or on v1 both the
     * primary and the pending cookie (a v1 refresh fails only after every cookie it received was tried).
     */
    public List<ResponseCookie> clear(HttpServletRequest request) {
        return AuthApiPaths.isLegacy(request) ? List.of(clearLegacy())
                : List.of(cleared(settings.name(), settings.path()), clearPending());
    }

    /** Deletes only the legacy refresh cookie. */
    public ResponseCookie clearLegacy() {
        return cleared(settings.name(), settings.legacyPath());
    }

    /** Deletes only the pending cookie. */
    public ResponseCookie clearPending() {
        return cleared(pendingName, settings.path());
    }

    /**
     * Logout: deletes the primary cookie of the request's own path (first), the other version's primary cookie, and
     * the pending cookie. Browsers accept a Set-Cookie for a path other than the request's.
     */
    public List<ResponseCookie> clearAll(HttpServletRequest request) {
        String own = pathFor(request);
        String other = own.equals(settings.path()) ? settings.legacyPath() : settings.path();
        return List.of(cleared(settings.name(), own), cleared(settings.name(), other), clearPending());
    }

    /** The primary refresh cookie sent with the request (only the one matching the request's path is ever sent). */
    public Optional<String> read(HttpServletRequest request) {
        return value(request, settings.name());
    }

    /**
     * The pending cookie, honoured only on v1 requests (a browser sends it only there). Ignored on legacy routes, so a
     * pending session can never be promoted into a legacy cookie.
     */
    public Optional<String> readPending(HttpServletRequest request) {
        return AuthApiPaths.isLegacy(request) ? Optional.empty() : value(request, pendingName);
    }

    private static Optional<String> value(HttpServletRequest request, String name) {
        Cookie cookie = WebUtils.getCookie(request, name);
        return Optional.ofNullable(cookie).map(Cookie::getValue).filter(v -> !v.isBlank());
    }

    private String pathFor(HttpServletRequest request) {
        return AuthApiPaths.isLegacy(request) ? settings.legacyPath() : settings.path();
    }

    private ResponseCookie issueAt(String name, String path, String rawToken, Instant expiresAt) {
        long millis = Duration.between(clock.instant(), expiresAt).toMillis();
        long seconds = Math.max(0, (millis + 999) / 1000); // round up, never negative
        return base(name, path, rawToken).maxAge(Duration.ofSeconds(seconds)).build();
    }

    private ResponseCookie cleared(String name, String path) {
        return base(name, path, "").maxAge(Duration.ZERO).build();
    }

    private ResponseCookie.ResponseCookieBuilder base(String name, String path, String value) {
        return ResponseCookie.from(name, value)
                .httpOnly(true)
                .secure(settings.secure())
                .sameSite(settings.sameSite())
                .path(path);
    }
}
