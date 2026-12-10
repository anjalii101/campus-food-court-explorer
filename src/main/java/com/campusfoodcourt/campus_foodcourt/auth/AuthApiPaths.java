package com.campusfoodcourt.campus_foodcourt.auth;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The two route prefixes of the authentication API, served by the same controller and the same services.
 * <ul>
 *   <li>{@link #V1} ({@code /api/v1/auth}) is the current API.</li>
 *   <li>{@link #LEGACY} ({@code /api/auth}) is deprecated and kept so that existing clients keep working. Its
 *       responses carry {@code Deprecation} / {@code Link} (and, once configured, {@code Sunset}) headers, see
 *       {@link LegacyAuthApiDeprecationFilter}.</li>
 * </ul>
 * Security rules, CSRF protection and rate limiting cover both prefixes (see SecurityConfig and AuthRateLimiter).
 */
public final class AuthApiPaths {

    public static final String V1 = "/api/v1/auth";
    public static final String LEGACY = "/api/auth";

    /** Endpoints that read or set the refresh-token cookie, relative to the prefix. */
    public static final String REGISTER = "/register";
    public static final String LOGIN = "/login";
    public static final String REFRESH = "/refresh";
    public static final String LOGOUT = "/logout";
    public static final String CSRF = "/csrf";

    /**
     * One-time move of a legacy session to the v1 API. Exists <b>only</b> under the legacy prefix, because the
     * browser sends the legacy refresh cookie ({@code Path=/api/auth}) only to legacy paths.
     */
    public static final String MIGRATE_SESSION = "/migrate-session";
    public static final String LEGACY_MIGRATE_SESSION = LEGACY + MIGRATE_SESSION;

    private AuthApiPaths() {
    }

    /** The endpoint under both prefixes: {@code /api/v1/auth<endpoint>} and {@code /api/auth<endpoint>}. */
    public static String[] both(String endpoint) {
        return new String[]{V1 + endpoint, LEGACY + endpoint};
    }

    /** True if the request targets the deprecated {@code /api/auth} prefix. */
    public static boolean isLegacy(HttpServletRequest request) {
        return isUnder(pathWithinApplication(request), LEGACY);
    }

    /**
     * The successor ({@code /api/v1/auth/...}) of a legacy path; the path itself if it is not a legacy path. The
     * migration endpoint has no v1 twin: once migrated, a client keeps its session alive with v1 refresh.
     */
    public static String successorOf(String path) {
        if (path.equals(LEGACY_MIGRATE_SESSION)) {
            return V1 + REFRESH;
        }
        return isUnder(path, LEGACY) ? V1 + path.substring(LEGACY.length()) : path;
    }

    static String pathWithinApplication(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        return contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)
                ? uri.substring(contextPath.length()) : uri;
    }

    private static boolean isUnder(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }
}
