package com.campusfoodcourt.campus_foodcourt.controller;

import com.campusfoodcourt.campus_foodcourt.auth.AuthApiPaths;
import com.campusfoodcourt.campus_foodcourt.auth.InvalidRefreshTokenException;
import com.campusfoodcourt.campus_foodcourt.auth.RefreshTokenCookies;
import com.campusfoodcourt.campus_foodcourt.dto.AuthResponse;
import com.campusfoodcourt.campus_foodcourt.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/auth/migrate-session}: step 1 of moving a browser's legacy refresh-token session to the v1 API.
 * <p>
 * Mapped <b>only</b> under the legacy prefix, because the browser sends the legacy refresh cookie
 * ({@code Path=/api/auth}) only to legacy paths. Like every cookie endpoint it requires a CSRF token, and it counts
 * against the refresh rate-limit budget (SecurityConfig, AuthRateLimiter).
 * <p>
 * The legacy token is rotated by the ordinary refresh ({@link AuthService#refresh(String)}): validated under the
 * owner's share lock, account status checked, marked ROTATED, successor issued in the <b>same family</b>, access token
 * minted in the same transaction; an unknown, expired or revoked token, an inactive account, or a replay (reuse
 * detection, family revoked) is answered 401 and the legacy cookie is deleted. A valid token of a SUSPENDED account is
 * also answered 401, but the legacy session and cookie are kept (no rotation, no pending cookie), so the same session
 * can be migrated after reactivation.
 * <p>
 * The successor is set as the <b>pending</b> cookie on the v1 path, never as the v1 refresh cookie, so an existing v1
 * session in the browser cannot be overwritten. Step 2 is the next {@code POST /api/v1/auth/refresh}, which receives
 * both v1-path cookies and either promotes the pending session (no usable v1 session) or discards it (a usable v1
 * session exists and wins). The body is the normal authentication response (access token only).
 */
@RestController
@RequestMapping(AuthApiPaths.LEGACY)
public class AuthSessionMigrationController {

    private final AuthService authService;
    private final RefreshTokenCookies refreshTokenCookies;

    public AuthSessionMigrationController(AuthService authService, RefreshTokenCookies refreshTokenCookies) {
        this.authService = authService;
        this.refreshTokenCookies = refreshTokenCookies;
    }

    @PostMapping(AuthApiPaths.MIGRATE_SESSION)
    public ResponseEntity<AuthResponse> migrateSession(HttpServletRequest request) {
        String legacyToken = refreshTokenCookies.read(request)
                .orElseThrow(() -> new InvalidRefreshTokenException("Legacy refresh token cookie is missing"));
        AuthResponse body = authService.refresh(legacyToken); // 401; legacy cookie deleted unless suspended
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE,
                        refreshTokenCookies.issuePending(body.getRefreshToken(), body.getRefreshTokenExpiresAt())
                                .toString(),
                        refreshTokenCookies.clearLegacy().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body);
    }
}
