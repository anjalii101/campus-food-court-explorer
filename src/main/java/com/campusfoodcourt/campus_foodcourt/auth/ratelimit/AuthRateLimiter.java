package com.campusfoodcourt.campus_foodcourt.auth.ratelimit;

import com.campusfoodcourt.campus_foodcourt.auth.AuthApiPaths;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * One independent {@link FixedWindowRateLimiter} per protected <b>logical</b> endpoint, keyed by client address, so
 * that exhausting one endpoint (or filling its table) never affects the others.
 * <p>
 * Each logical endpoint is reachable under both API prefixes ({@code /api/v1/auth/login} and the deprecated
 * {@code /api/auth/login}). Both paths count against the <b>same</b> limiter, so alternating between the two
 * versions does not double a client's budget.
 */
@Component
public class AuthRateLimiter {

    public static final String LOGIN_PATH = AuthApiPaths.LEGACY + AuthApiPaths.LOGIN;
    public static final String REGISTER_PATH = AuthApiPaths.LEGACY + AuthApiPaths.REGISTER;
    public static final String REFRESH_PATH = AuthApiPaths.LEGACY + AuthApiPaths.REFRESH;

    private record Limit(RequestMatcher matcher, FixedWindowRateLimiter limiter) {
    }

    private final List<Limit> limits;
    private final int ipv6PrefixLength;

    public AuthRateLimiter(AuthRateLimitProperties properties, Clock clock) {
        this.ipv6PrefixLength = properties.ipv6PrefixLength();
        PathPatternRequestMatcher.Builder paths = PathPatternRequestMatcher.withDefaults();
        this.limits = List.of(
                limit(paths, AuthApiPaths.LOGIN, "login", properties.login(), properties.maxTrackedClients(), clock),
                limit(paths, AuthApiPaths.REGISTER, "register", properties.register(), properties.maxTrackedClients(),
                        clock),
                // The session migration rotates a refresh token, so it spends the refresh budget.
                limit(paths, AuthApiPaths.REFRESH, "refresh", properties.refresh(), properties.maxTrackedClients(),
                        clock, AuthApiPaths.LEGACY_MIGRATE_SESSION));
    }

    /** Counts the request if it targets a protected endpoint; empty for every other request. */
    public Optional<FixedWindowRateLimiter.Decision> check(HttpServletRequest request) {
        for (Limit limit : limits) {
            if (limit.matcher().matches(request)) {
                return Optional.of(limit.limiter().tryAcquire(
                        ClientAddresses.key(request.getRemoteAddr(), ipv6PrefixLength)));
            }
        }
        return Optional.empty();
    }

    private static Limit limit(PathPatternRequestMatcher.Builder paths, String endpoint, String name,
                               AuthRateLimitProperties.Rule rule, int maxTrackedClients, Clock clock,
                               String... alsoCounted) {
        RequestMatcher bothVersions = new OrRequestMatcher(
                Stream.concat(Arrays.stream(AuthApiPaths.both(endpoint)), Arrays.stream(alsoCounted))
                        .map(path -> (RequestMatcher) paths.matcher(HttpMethod.POST, path))
                        .toList());
        return new Limit(bothVersions,
                new FixedWindowRateLimiter(name, rule.maxRequests(), rule.window(), maxTrackedClients, clock));
    }
}
