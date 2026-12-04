package io.github.nabehhq.nabeh.api;

import org.jspecify.annotations.Nullable;

/**
 * A typed violation identified by the SQL Guard during AST validation.
 *
 * @param code
 *            machine-readable violation code (e.g. DML_DISALLOWED, FORBIDDEN_FUNCTION)
 * @param message
 *            actionable description of the violation
 * @param offendingToken
 *            the problematic table, function, or token if identifiable
 */
public record SqlViolation(String code, String message, @Nullable String offendingToken) {
    public SqlViolation(String code, String message) {
        this(code, message, null);
    }
}
