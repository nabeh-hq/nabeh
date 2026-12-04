package io.github.nabehhq.nabeh.api;

import java.util.List;

/**
 * Thrown when SQL fails one or more security or catalog checks in the SQL Guard.
 */
public class GuardRejectedException extends NabehException {
    private final String sql;
    private final List<SqlViolation> violations;

    public GuardRejectedException(String message, String sql, List<SqlViolation> violations) {
        super("GUARD_REJECTED", message);
        this.sql = sql;
        this.violations = List.copyOf(violations);
    }

    public String getSql() {
        return sql;
    }

    public List<SqlViolation> getViolations() {
        return violations;
    }
}
