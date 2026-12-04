package io.github.nabehhq.nabeh.core.executor;

import java.sql.SQLException;
import java.sql.Statement;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.ExecutionTimeoutException;
import io.github.nabehhq.nabeh.api.QueryCancellation;

/**
 * Thread-safe JDBC implementation of {@link QueryCancellation}. Allows disconnect/timeout threads to cancel active
 * statements without leaking resources.
 */
public class JdbcQueryCancellation implements QueryCancellation {

    private volatile boolean cancelled = false;
    private volatile @Nullable Statement boundStatement;

    /**
     * Binds an active JDBC statement to this cancellation hook. If cancellation was already signaled, cancels the
     * statement immediately and throws.
     *
     * @param statement
     *            the active statement to bind
     */
    public synchronized void bind(Statement statement) {
        if (cancelled) {
            try {
                statement.cancel();
            } catch (SQLException ignored) {
            }
            throw new ExecutionTimeoutException("Database query was cancelled before execution started");
        }
        this.boundStatement = statement;
    }

    /**
     * Unbinds the statement upon completion to prevent reference pinning and memory leaks.
     */
    public synchronized void unbind() {
        this.boundStatement = null;
    }

    @Override
    public synchronized void cancel() {
        this.cancelled = true;
        Statement stmt = this.boundStatement;
        if (stmt != null) {
            try {
                stmt.cancel();
            } catch (SQLException ignored) {
            }
        }
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }
}
