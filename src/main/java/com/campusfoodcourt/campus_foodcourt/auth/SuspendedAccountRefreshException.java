package com.campusfoodcourt.campus_foodcourt.auth;

/**
 * The presented refresh token is itself valid (known, unexpired, not revoked), but its owner's account is SUSPENDED.
 * <p>
 * A subtype of {@link InvalidRefreshTokenException}, so every caller that refuses an invalid token refuses this one
 * too, and the client gets the same 401 status and body. Unlike an invalid token, the session is <b>kept</b>: nothing in
 * the token's family is rotated or revoked, and the 401 response does not delete the browser's refresh cookies, so the
 * same session can resume once the account is ACTIVE again (see GlobalExceptionHandler and
 * {@code AuthService.refresh(primary, pending)}).
 * <p>
 * The message is generic on purpose; it is never sent to the client.
 */
public class SuspendedAccountRefreshException extends InvalidRefreshTokenException {

    public SuspendedAccountRefreshException() {
        super("Refresh token is no longer valid");
    }
}
