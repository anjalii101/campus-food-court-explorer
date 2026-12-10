package com.campusfoodcourt.campus_foodcourt.security;

/**
 * The values stored in {@code users.role}. Every user has exactly one role.
 * <p>
 * Effective authorities follow the role hierarchy configured in {@code SecurityConfig}: {@code ROLE_VENDOR > ROLE_USER}.
 * A vendor therefore keeps every student capability. {@code ROLE_ADMIN} deliberately does <b>not</b> include
 * {@code ROLE_USER}: administrators get administrative permissions only.
 * <p>
 * The hierarchy only widens what a role may do. Operations whose eligibility depends on the <i>stored</i> role
 * (for example, only a plain {@code ROLE_USER} may apply to become a vendor) read {@code users.role} from the database
 * and compare it exactly, rather than asking whether the effective authorities include a role.
 */
public final class Roles {

    public static final String USER = "ROLE_USER";
    public static final String VENDOR = "ROLE_VENDOR";
    public static final String ADMIN = "ROLE_ADMIN";

    /** Spring Security role hierarchy expression (higher role on the left). */
    public static final String HIERARCHY = VENDOR + " > " + USER;

    private Roles() {
    }
}
