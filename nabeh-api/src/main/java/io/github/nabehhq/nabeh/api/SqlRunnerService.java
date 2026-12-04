package io.github.nabehhq.nabeh.api;

import java.util.function.Consumer;

/**
 * Port for executing caller-authored SQL through Nabeh's read-only validation pipeline.
 * <p>
 * This is deliberately separate from {@link NabehService}: in-process callers of the natural-language interface should
 * not see an execution method on it, and a host can wire or exclude the SQL runner independently.
 */
public interface SqlRunnerService {

    /**
     * Executes SQL for the trusted host caller with no progress events or cancellation.
     */
    default SqlRunResult runSql(String sql) {
        return runSql(new SqlRunRequest(sql), CallerScope.HOST, event -> {
        }, QueryCancellation.noop());
    }

    /**
     * Executes SQL through the guard, EXPLAIN dry-run, size contract, and read-only executor.
     *
     * @param request
     *            the SQL statement and dry-run flag
     * @param scope
     *            resolved caller identity
     * @param eventConsumer
     *            callback for VALIDATE/EXECUTE stage events
     * @param cancellation
     *            cooperative cancellation token
     *
     * @return the validated and/or executed result
     */
    SqlRunResult runSql(SqlRunRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
            QueryCancellation cancellation);
}
