package io.github.nabehhq.nabeh.core.guard;

import java.sql.Connection;
import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * Performs a dry-run EXPLAIN inspection on candidate SQL before execution.
 */
public interface ExplainPlanAnalyzer {

    /**
     * Pre-flight EXPLAIN inspection status.
     */
    enum Status {
        OK, RUNAWAY, FAILED
    }

    /**
     * Results of the EXPLAIN plan inspection.
     *
     * @param status
     *            the outcome of the explain inspection
     * @param estimatedRows
     *            estimated rows to be scanned or processed
     * @param rawPlan
     *            the raw explain output string from the database, if available
     * @param warnings
     *            list of performance or indexing warnings generated from the plan
     */
    record ExplainAnalysis(Status status, long estimatedRows, @Nullable String rawPlan, List<String> warnings,
            @Nullable String sqlState) {
        public ExplainAnalysis {
            warnings = warnings != null ? List.copyOf(warnings) : List.of();
        }

        public ExplainAnalysis(Status status, long estimatedRows, @Nullable String rawPlan, List<String> warnings) {
            this(status, estimatedRows, rawPlan, warnings, null);
        }

        /**
         * Backwards-compatible constructor mapping boolean runaway flag to Status.
         */
        public ExplainAnalysis(boolean runaway, long estimatedRows, @Nullable String rawPlan, List<String> warnings) {
            this(runaway ? Status.RUNAWAY : Status.OK, estimatedRows, rawPlan, warnings, null);
        }

        public boolean runaway() {
            return status == Status.RUNAWAY;
        }

        public boolean failed() {
            return status == Status.FAILED;
        }

        public boolean isSyntaxOrSchemaError() {
            if (sqlState != null && sqlState.startsWith("42")) {
                return true;
            }
            for (String w : warnings) {
                String lower = w.toLowerCase();
                if (w.contains("42000") || w.contains("42S02") || w.contains("42S22") || lower.contains("syntax error")
                        || lower.contains("only_full_group_by") || lower.contains("unknown column")
                        || lower.contains("unknown table") || lower.contains("doesn't exist")
                        || lower.contains("does not exist")) {
                    return true;
                }
            }
            return false;
        }

        public static ExplainAnalysis ok(long estimatedRows, @Nullable String rawPlan, List<String> warnings) {
            return new ExplainAnalysis(Status.OK, estimatedRows, rawPlan, warnings, null);
        }

        public static ExplainAnalysis runaway(long estimatedRows, @Nullable String rawPlan, List<String> warnings) {
            return new ExplainAnalysis(Status.RUNAWAY, estimatedRows, rawPlan, warnings, null);
        }

        public static ExplainAnalysis failed(List<String> warnings) {
            return new ExplainAnalysis(Status.FAILED, 0, null, warnings, null);
        }

        public static ExplainAnalysis failed(List<String> warnings, @Nullable String sqlState) {
            return new ExplainAnalysis(Status.FAILED, 0, null, warnings, sqlState);
        }
    }

    /**
     * Analyze candidate SQL on the active connection.
     *
     * @param connection
     *            the database connection
     * @param sql
     *            the validated SQL query
     * @param dialect
     *            the database dialect name
     * @param maxEstimatedRows
     *            threshold above which queries are flagged runaway
     *
     * @return an analysis containing plan details and warnings
     */
    default ExplainAnalysis analyze(Connection connection, String sql, String dialect) {
        return analyze(connection, sql, dialect, 100_000L);
    }

    ExplainAnalysis analyze(Connection connection, String sql, String dialect, long maxEstimatedRows);
}
