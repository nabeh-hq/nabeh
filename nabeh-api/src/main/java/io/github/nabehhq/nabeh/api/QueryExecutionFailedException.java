package io.github.nabehhq.nabeh.api;

import java.util.Map;

import org.jspecify.annotations.Nullable;

/**
 * Thrown when an already-validated statement fails while the database executes it.
 * <p>
 * This is distinct from {@link InvalidSqlException}: the SQL passed the guard, so the failure is either a transient
 * database/connection problem (retryable) or a database-side semantic error such as an unknown column (not retryable).
 * Retryability is supplied by the caller from the standard JDBC exception hierarchy
 * ({@link java.sql.SQLTransientException} and {@link java.sql.SQLRecoverableException}), so it is not tied to one
 * database vendor. {@link #isRetryable()} tells an agent which one it is.
 */
public class QueryExecutionFailedException extends NabehException {

    private final boolean retryable;

    public QueryExecutionFailedException(String message, @Nullable Throwable cause, boolean retryable,
            @Nullable String sqlState) {
        super("QUERY_EXECUTION_FAILED", message, cause,
                sqlState == null || sqlState.isBlank() ? Map.of() : Map.of("sqlState", sqlState));
        this.retryable = retryable;
    }

    public boolean isRetryable() {
        return retryable;
    }
}
