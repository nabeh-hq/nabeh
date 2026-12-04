package io.github.nabehhq.nabeh.pipeline;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.core.QueryMode;

/**
 * Stages 0-4 of the text-to-sql pipeline: (optional) cache lookup, DML guard, interpret, schema link, generate,
 * validate/repair, and EXPLAIN.
 * <p>
 * Extracted from {@link DefaultNabehService} so report mode can reuse schema linking, generation, and AST checks
 * without the interactive row/byte limits or Stage 6 (answer synthesis).
 */
public interface SqlPlanner {

    /**
     * Stages 0-4 for INSIGHT: cache lookup, DML guard, interpret, link, generate, validate/repair, EXPLAIN. For REPORT:
     * no cache lookup; DML guard is normally already done at admission, but is repeated as defense in depth.
     * <p>
     * Implementations must not execute the SQL against the database except for the EXPLAIN dry-run. No row
     * materialization happens here.
     *
     * @param request
     *            the user question and context
     * @param scope
     *            caller identity scope
     * @param mode
     *            {@link QueryMode#INSIGHT} or {@link QueryMode#REPORT}
     * @param feedback
     *            optional prior SQL + database error for a repair attempt
     * @param events
     *            stage progress callbacks
     * @param cancellation
     *            cooperative cancellation token
     *
     * @return the planned SQL with diagnostics and timings
     */
    PlannedSql plan(AskRequest request, CallerScope scope, QueryMode mode, @Nullable PlanFeedback feedback,
            Consumer<StageEvent> events, QueryCancellation cancellation);

    /**
     * Same as {@link #plan(AskRequest, CallerScope, QueryMode, PlanFeedback, Consumer, QueryCancellation)}, but invokes
     * {@code beforeExpensiveStages} after any cache hit and the DML guard and before interpretation, schema linking, or
     * generation.
     * <p>
     * Insight mode uses this hook to acquire the query concurrency slot at the exact point the old synchronous pipeline
     * did: cache hits and mutative questions never consume a slot. Implementations that cannot defer the hook may use
     * the default, which runs it before planning; {@link DefaultSqlPlanner} overrides this method with the precise
     * ordering.
     *
     * @param beforeExpensiveStages
     *            runs once before the first LLM/database planning step; must not be null
     */
    default PlannedSql plan(AskRequest request, CallerScope scope, QueryMode mode, @Nullable PlanFeedback feedback,
            Consumer<StageEvent> events, QueryCancellation cancellation, Runnable beforeExpensiveStages) {
        Objects.requireNonNull(beforeExpensiveStages, "beforeExpensiveStages must not be null");
        beforeExpensiveStages.run();
        return plan(request, scope, mode, feedback, events, cancellation);
    }

    /**
     * Feedback supplied to a repair attempt after a validation or pre-stream error.
     *
     * @param previousSql
     *            the SQL that failed validation or execution
     * @param databaseError
     *            the violation or database error message
     */
    record PlanFeedback(String previousSql, String databaseError) {
    }

    /**
     * AST-only validation of a supplied statement: the same guard and limit rules the planner applies, with no database
     * access and no LLM call. Used by the saved-query save, edit, and admission paths, which are cheap enough to
     * validate synchronously.
     *
     * @param sql
     *            the candidate statement, untrusted client input
     * @param mode
     *            {@link QueryMode#INSIGHT} or {@link QueryMode#REPORT}
     * @param cancellation
     *            cooperative cancellation token
     *
     * @return the guard-sanitised statement and diagnostics
     *
     * @throws io.github.nabehhq.nabeh.api.GuardRejectedException
     *             on any violation
     */
    PlannedSql validate(String sql, QueryMode mode, QueryCancellation cancellation);

    /**
     * {@link #validate(String, QueryMode, QueryCancellation)} followed by the EXPLAIN dry-run guard with the mode's
     * estimated-row budget. The worker's direct SQL path (saved-query replay) calls this instead of {@link #plan};
     * there is no prompt, no schema linking, and no repair loop.
     *
     * @throws io.github.nabehhq.nabeh.api.GuardRejectedException
     *             on guard violations, runaway scans, or EXPLAIN failures
     */
    PlannedSql validateAndExplain(String sql, QueryMode mode, QueryCancellation cancellation);

    /**
     * Result of planning Stages 0-4.
     *
     * @param sql
     *            the validated, limit-injected SQL statement
     * @param question
     *            the (possibly interpreted) question
     * @param detectedLanguage
     *            detected language ("en"/"ar")
     * @param warnings
     *            diagnostics from EXPLAIN and validation
     * @param estimatedScanRows
     *            EXPLAIN estimated scan rows (diagnostic only)
     * @param stageTimings
     *            per-stage timing in milliseconds
     * @param explanation
     *            the model-supplied explanation for the SQL
     * @param degraded
     *            whether the schema-link tier is degraded (compact/timeout/error)
     * @param cached
     *            whether the SQL was served from cache
     * @param cacheKey
     *            cache key when cached (insight only)
     * @param cachePartition
     *            cache partition when cached (insight only)
     */
    record PlannedSql(String sql, String question, @Nullable String detectedLanguage, List<String> warnings,
            long estimatedScanRows, Map<Stage, Long> stageTimings, @Nullable String explanation, boolean degraded,
            boolean cached, @Nullable String cacheKey, @Nullable String cachePartition, boolean orderDeterministic) {
        public PlannedSql {
            warnings = List.copyOf(warnings);
            stageTimings = Map.copyOf(stageTimings);
        }

        public PlannedSql(String sql, String question, @Nullable String detectedLanguage, List<String> warnings,
                long estimatedScanRows, Map<Stage, Long> stageTimings, @Nullable String explanation, boolean degraded,
                boolean cached, @Nullable String cacheKey, @Nullable String cachePartition) {
            this(sql, question, detectedLanguage, warnings, estimatedScanRows, stageTimings, explanation, degraded,
                    cached, cacheKey, cachePartition, false);
        }
    }
}
