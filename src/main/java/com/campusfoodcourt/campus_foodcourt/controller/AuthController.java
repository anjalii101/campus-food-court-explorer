package com.campusfoodcourt.campus_foodcourt.controller;

import com.campusfoodcourt.campus_foodcourt.auth.AuthApiPaths;
import com.campusfoodcourt.campus_foodcourt.auth.InvalidRefreshTokenException;
import com.campusfoodcourt.campus_foodcourt.auth.RefreshTokenCookies;
import com.campusfoodcourt.campus_foodcourt.dto.AuthRequest;
import com.campusfoodcourt.campus_foodcourt.dto.AuthResponse;
import com.campusfoodcourt.campus_foodcourt.dto.RegisterRequest;
import com.campusfoodcourt.campus_foodcourt.dto.UserResponse;
import com.campusfoodcourt.campus_foodcourt.entity.User;
import com.campusfoodcourt.campus_foodcourt.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Access tokens are returned in the JSON body and sent back as {@code Authorization: Bearer}.
 * Refresh tokens live only in an HttpOnly cookie; every endpoint that reads or sets that cookie
 * requires a CSRF token (see SecurityConfig), obtained from {@code GET /api/v1/auth/csrf}.
 * <p>
 * Served under {@code /api/v1/auth} and, deprecated, under {@code /api/auth} (see {@link AuthApiPaths}). Both
 * prefixes run exactly the same code; the only difference is the path of the refresh cookie a response sets
 * (see {@link RefreshTokenCookies}).
 */
@RestController
@RequestMapping({AuthApiPaths.V1, AuthApiPaths.LEGACY})
public class AuthController {

    private final AuthService authService;
    private final RefreshTokenCookies refreshTokenCookies;

    public AuthController(AuthService authService, RefreshTokenCookies refreshTokenCookies) {
        this.authService = authService;
        this.refreshTokenCookies = refreshTokenCookies;
    }

    /**
     * Issues the CSRF token to send in the X-XSRF-TOKEN header. It is also set as the host-only
     * {@code __Host-XSRF-TOKEN} cookie; a frontend that cannot read that cookie (e.g. on another origin)
     * uses the token from this response body.
     */
    @GetMapping(AuthApiPaths.CSRF)
    public Map<String, String> csrf(CsrfToken csrfToken) {
        return Map.of("headerName", csrfToken.getHeaderName(), "token", csrfToken.getToken());
    }

    @PostMapping(AuthApiPaths.REGISTER)
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request,
                                                 HttpServletRequest httpRequest) {
        User user = User.builder()
                .name(request.name().trim())
                .email(request.email())
                .password(request.password())
                .build();
        return withRefreshCookie(httpRequest, HttpStatus.CREATED, authService.register(user));
    }

    @PostMapping(AuthApiPaths.LOGIN)
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody AuthRequest request, HttpServletRequest httpRequest) {
        return withRefreshCookie(httpRequest, HttpStatus.OK, authService.login(request));
    }

    /**
     * On v1 the request may also carry the pending cookie of a migrated legacy session; {@link AuthService#refresh(
     * String, String)} decides which session survives, and after a successful refresh the pending cookie is deleted (it
     * has either been promoted into the new primary cookie or discarded), except when it belongs to a SUSPENDED account
     * and was kept beside the refreshed primary: then it is left untouched (no Set-Cookie for it). A failed refresh is
     * answered by GlobalExceptionHandler: it deletes the cookies, except when the session was refused only because its
     * account is SUSPENDED, in which case every cookie is kept. Legacy routes never read a pending cookie.
     */
    @PostMapping(AuthApiPaths.REFRESH)
    public ResponseEntity<AuthResponse> refresh(HttpServletRequest request) {
        String primary = refreshTokenCookies.read(request).orElse(null);
        String pending = refreshTokenCookies.readPending(request).orElse(null);
        if (primary == null && pending == null) {
            throw new InvalidRefreshTokenException("Refresh token cookie is missing");
        }
        AuthService.PendingRefresh result = authService.refresh(primary, pending);
        return pending == null || result.keepPendingCookie()
                ? withRefreshCookie(request, HttpStatus.OK, result.response())
                : withRefreshCookie(request, HttpStatus.OK, result.response(), refreshTokenCookies.clearPending());
    }

    /**
     * Revokes the session of every refresh cookie it receives (on v1: the primary and the pending one) and deletes the
     * refresh cookie of <b>both</b> API versions plus the pending cookie. The other version's cookie is deleted
     * without being revoked, because a browser never sends it here (see docs/authentication.md, residual gap).
     */
    @PostMapping(AuthApiPaths.LOGOUT)
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        refreshTokenCookies.read(request).ifPresent(authService::logout);
        refreshTokenCookies.readPending(request).ifPresent(authService::logout);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, refreshTokenCookies.clearAll(request).stream()
                        .map(ResponseCookie::toString).toArray(String[]::new))
                .build();
    }

    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal UserDetails principal) {
        return UserResponse.from(authService.getByEmail(principal.getUsername()));
    }

    private ResponseEntity<AuthResponse> withRefreshCookie(HttpServletRequest request, HttpStatus status,
                                                           AuthResponse body, ResponseCookie... alsoSet) {
        List<ResponseCookie> cookies = new ArrayList<>(refreshTokenCookies.issue(request, body.getRefreshToken(),
                body.getRefreshTokenExpiresAt()));
        cookies.addAll(List.of(alsoSet));
        return ResponseEntity.status(status)
                .header(HttpHeaders.SET_COOKIE, cookies.stream().map(ResponseCookie::toString).toArray(String[]::new))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body);
    }
}
