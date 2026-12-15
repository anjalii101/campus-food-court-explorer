package com.campusfoodcourt.campus_foodcourt.exception;

import java.util.Objects;

/**
 * The request is valid but conflicts with the current state of the resource (HTTP 409). The {@link Reason} is sent to
 * the client as a stable, machine-readable {@code code}; the message is a fixed, server-chosen text that never
 * contains SQL, constraint names or other internals.
 */
public class ConflictException extends RuntimeException {

    /** Machine-readable reason, returned as the {@code code} property of the problem response. */
    public enum Reason {
        /** The version sent by the client is not the current one (someone else changed the resource first). */
        STALE_VERSION,
        /** The resource is not in a state that allows the requested transition. */
        INVALID_STATE,
        /** The user already has a PENDING (or an APPROVED) vendor application. */
        DUPLICATE_APPLICATION,
        /** The applicant's account is not ACTIVE, so the application cannot be approved. */
        APPLICANT_NOT_ACTIVE,
        /** The applicant's stored role no longer allows the approval (it is not ROLE_USER). */
        APPLICANT_NOT_ELIGIBLE,
        /** Another outlet already uses this name (names are unique ignoring case). */
        OUTLET_NAME_TAKEN,
        /** The user already owns an outlet. */
        VENDOR_ALREADY_HAS_OUTLET,
        /** Another current dish of the same outlet already uses this name (ignoring case). */
        DISH_NAME_TAKEN,
        /** Another category of the same outlet already uses this name (ignoring case). */
        CATEGORY_NAME_TAKEN,
        /** The outlet already has the maximum number of menu categories. */
        CATEGORY_LIMIT_REACHED,
        /**
         * The dish's stored price is above the ceiling (a dish that existed before the ceiling was introduced); its
         * price must be changed to an allowed value before anything else about it can be changed (deleting it is
         * allowed without repricing).
         */
        PRICE_OUT_OF_RANGE,
        /**
         * The request ran into a concurrent change that PostgreSQL could only resolve by aborting it (deadlock). Nothing
         * was changed; the same request can simply be retried.
         */
        CONCURRENT_UPDATE
    }

    private final Reason reason;

    public ConflictException(Reason reason, String message) {
        super(message);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public Reason reason() {
        return reason;
    }

    public static ConflictException staleVersion() {
        return new ConflictException(Reason.STALE_VERSION,
                "The resource was modified by someone else. Reload it and try again.");
    }

    public static ConflictException concurrentUpdate() {
        return new ConflictException(Reason.CONCURRENT_UPDATE,
                "The request conflicted with a concurrent change and was not applied. Try again.");
    }
}
