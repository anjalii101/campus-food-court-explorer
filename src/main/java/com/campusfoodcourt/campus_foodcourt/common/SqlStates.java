package com.campusfoodcourt.campus_foodcourt.common;

import java.sql.SQLException;

/** Identifies database failures by their SQLSTATE, independent of how Spring or Hibernate wrapped them. */
public final class SqlStates {

    /** PostgreSQL {@code deadlock_detected}: the transaction was aborted to break a lock cycle. */
    public static final String DEADLOCK_DETECTED = "40P01";

    private SqlStates() {
    }

    /** True if the cause chain of {@code e} contains a {@link SQLException} with exactly this SQLSTATE. */
    public static boolean hasSqlState(Throwable e, String sqlState) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sqlState.equals(sql.getSQLState())) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }
}
