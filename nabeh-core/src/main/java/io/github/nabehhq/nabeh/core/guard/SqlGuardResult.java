package io.github.nabehhq.nabeh.core.guard;

import java.util.List;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.SqlViolation;

/**
 * Result of SQL Guard validation.
 *
 * @param valid
 *            true if the SQL passed all security, schema, and limit rules
 * @param violations
 *            list of detected violations if invalid
 * @param sanitizedSql
 *            sanitized and limit-injected SQL string if valid
 */
public record SqlGuardResult(boolean valid, List<SqlViolation> violations, @Nullable String sanitizedSql) {
    public SqlGuardResult {
        violations = List.copyOf(violations);
    }

    public static SqlGuardResult success(String sanitizedSql) {
        return new SqlGuardResult(true, List.of(), sanitizedSql);
    }

    public static SqlGuardResult rejected(List<SqlViolation> violations) {
        return new SqlGuardResult(false, violations, null);
    }

    public static SqlGuardResult rejected(String code, String message, @Nullable String offendingToken) {
        return new SqlGuardResult(false, List.of(new SqlViolation(code, message, offendingToken)), null);
    }

    public static SqlGuardResult failure(List<SqlViolation> violations) {
        return rejected(violations);
    }

    public static SqlGuardResult failure(SqlViolation violation) {
        return rejected(List.of(violation));
    }
}
