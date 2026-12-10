package com.campusfoodcourt.campus_foodcourt.common;

import org.hibernate.exception.ConstraintViolationException;

import java.util.Locale;
import java.util.Set;

/** Identifies which database constraint an integrity violation came from, so it can be mapped to a safe response. */
public final class DatabaseConstraints {

    private DatabaseConstraints() {
    }

    /**
     * The name of the violated constraint (lower-case), if the cause chain contains a Hibernate
     * {@link ConstraintViolationException} that reports one; otherwise {@code null}.
     */
    public static String violatedConstraint(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ConstraintViolationException cve && cve.getConstraintName() != null) {
                return cve.getConstraintName().toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    /** True if {@code e} was caused by a violation of one of the named constraints. */
    public static boolean isViolationOf(Throwable e, Set<String> constraintNames) {
        String violated = violatedConstraint(e);
        return violated != null && constraintNames.contains(violated);
    }

    public static boolean isViolationOf(Throwable e, String constraintName) {
        return isViolationOf(e, Set.of(constraintName));
    }
}
