package com.campusfoodcourt.campus_foodcourt.exception;

import com.campusfoodcourt.campus_foodcourt.auth.InvalidRefreshTokenException;
import com.campusfoodcourt.campus_foodcourt.auth.RefreshTokenCookies;
import com.campusfoodcourt.campus_foodcourt.auth.SuspendedAccountRefreshException;
import com.campusfoodcourt.campus_foodcourt.common.SqlStates;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Maps application exceptions to RFC 9457 problem responses.
 * <p>
 * Deliberately no catch-all handler: an unexpected exception reaches Spring Boot's error handling, which answers a
 * generic 500 without message or stack trace ({@code server.error.include-message=never},
 * {@code include-stacktrace=never}), and security exceptions keep reaching the security chain's 401/403 handlers.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final RefreshTokenCookies refreshTokenCookies;

    public GlobalExceptionHandler(RefreshTokenCookies refreshTokenCookies) {
        this.refreshTokenCookies = refreshTokenCookies;
    }

    @ExceptionHandler(BadCredentialsException.class)
    ProblemDetail handleBadCredentials(BadCredentialsException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "Invalid credentials");
    }

    private static final String INVALID_REFRESH_TOKEN = "Invalid or expired refresh token";

    /** A rejected refresh token is also removed from the browser (the cookie of the API version that was called). */
    @ExceptionHandler(InvalidRefreshTokenException.class)
    ResponseEntity<ProblemDetail> handleInvalidRefreshToken(InvalidRefreshTokenException e, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .header(HttpHeaders.SET_COOKIE, refreshTokenCookies.clear(request).stream()
                        .map(ResponseCookie::toString).toArray(String[]::new))
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, INVALID_REFRESH_TOKEN));
    }

    /**
     * A valid session whose owner is SUSPENDED: the same 401 and body as an invalid token, but <b>no</b> Set-Cookie, so
     * the browser keeps its refresh cookies (primary, pending or legacy) and the session resumes after reactivation.
     * Being the more specific handler, it takes precedence over {@link #handleInvalidRefreshToken}.
     */
    @ExceptionHandler(SuspendedAccountRefreshException.class)
    ResponseEntity<ProblemDetail> handleSuspendedAccountRefresh(SuspendedAccountRefreshException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, INVALID_REFRESH_TOKEN));
    }

    @ExceptionHandler(EmailAlreadyInUseException.class)
    ProblemDetail handleEmailInUse(EmailAlreadyInUseException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    ProblemDetail handleNotFound(ResourceNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    /** Business-rule authorization failure; same status and shape as the security chain's 403. */
    @ExceptionHandler(OperationNotPermittedException.class)
    ProblemDetail handleNotPermitted(OperationNotPermittedException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage());
    }

    /** State, uniqueness or version conflict. {@code code} is a stable machine-readable reason. */
    @ExceptionHandler(ConflictException.class)
    ProblemDetail handleConflict(ConflictException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setProperty("code", e.reason().name());
        return problem;
    }

    /**
     * A concurrent update won the race between the service's version check and the write (JPA {@code @Version}).
     * Reported exactly like a stale version sent by the client; the underlying exception (entity names, ids) is never
     * exposed.
     */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    ProblemDetail handleOptimisticLock(OptimisticLockingFailureException e) {
        return handleConflict(ConflictException.staleVersion());
    }

    /**
     * PostgreSQL aborted the transaction to break a deadlock (SQLSTATE {@value SqlStates#DEADLOCK_DETECTED}). Nothing was
     * changed, and the request can be retried unchanged, so this is a 409 {@code CONCURRENT_UPDATE} rather than
     * {@code STALE_VERSION} (the client's version may well be current). Every other pessimistic locking failure (for
     * example a lock or statement timeout) is rethrown untouched and keeps its previous handling (a generic 500).
     */
    @ExceptionHandler(PessimisticLockingFailureException.class)
    ProblemDetail handlePessimisticLockingFailure(PessimisticLockingFailureException e) {
        if (!SqlStates.hasSqlState(e, SqlStates.DEADLOCK_DETECTED)) {
            throw e;
        }
        log.warn("Transaction aborted by a database deadlock; answered 409 CONCURRENT_UPDATE");
        return handleConflict(ConflictException.concurrentUpdate());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(@NonNull MethodArgumentNotValidException ex,
                                                                  @NonNull HttpHeaders headers,
                                                                  @NonNull HttpStatusCode status,
                                                                  @NonNull WebRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Request validation failed");
        Map<String, String> errors = new LinkedHashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            // A value that could not even be converted (e.g. ?sort=FOO) has a framework message naming Java types;
            // it is replaced by a fixed text so no internals reach the client.
            errors.putIfAbsent(error.getField(),
                    error.isBindingFailure() ? "has an invalid value" : error.getDefaultMessage());
        }
        problem.setProperty("errors", errors);
        return ResponseEntity.badRequest().body(problem);
    }
}
