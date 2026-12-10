package com.campusfoodcourt.campus_foodcourt.validation;

/** Shared input rules for optional business contact details of an outlet. */
public final class ContactPatterns {

    /**
     * Optional phone number: empty, or 6-20 characters of digits, spaces, parentheses and hyphens with an optional
     * leading {@code +}. Deliberately permissive about formatting ("+91 98765 43210", "(080) 1234-5678").
     */
    public static final String PHONE = "^$|^\\+?[0-9 ()\\-]{6,19}$";

    public static final String PHONE_MESSAGE = "must be a phone number of digits, spaces, '(', ')', '-' and an"
            + " optional leading '+'";

    private ContactPatterns() {
    }
}
