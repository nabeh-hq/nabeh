package io.github.nabehhq.nabeh.api;

import org.jspecify.annotations.NullMarked;

/**
 * Cooperative query cancellation hook allowing callers or SSE disconnect threads to abort long-running pipelines and
 * JDBC queries.
 */
@NullMarked
public interface QueryCancellation {

    /**
     * Checks if cancellation has been requested.
     */
    boolean isCancelled();

    /**
     * Triggers query cancellation.
     */
    void cancel();

    /**
     * No-op cancellation instance for untracked synchronous queries.
     */
    static QueryCancellation noop() {
        return NoopQueryCancellation.INSTANCE;
    }

    enum NoopQueryCancellation implements QueryCancellation {
        INSTANCE;

        @Override
        public boolean isCancelled() {
            return false;
        }

        @Override
        public void cancel() {
            // no-op
        }
    }
}
