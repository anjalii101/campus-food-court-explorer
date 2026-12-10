package com.campusfoodcourt.campus_foodcourt.exception;

/**
 * The authenticated caller is not allowed to perform this operation (HTTP 403), decided by business data rather than
 * by the security configuration, e.g. "only an account whose stored role is exactly ROLE_USER may apply to become a
 * vendor". The message is a fixed, server-chosen text.
 */
public class OperationNotPermittedException extends RuntimeException {

    public OperationNotPermittedException(String message) {
        super(message);
    }
}
