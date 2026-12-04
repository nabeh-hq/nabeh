package io.github.nabehhq.nabeh.api;

import java.util.Objects;

/**
 * A caller-authored SQL statement submitted to {@link SqlRunnerService}.
 *
 * @param sql
 *            a single read-only SELECT statement
 * @param dryRun
 *            when true, validate and EXPLAIN only; execute nothing
 */
public record SqlRunRequest(String sql, boolean dryRun) {
    public SqlRunRequest {
        Objects.requireNonNull(sql, "sql must not be null");
    }

    public SqlRunRequest(String sql) {
        this(sql, false);
    }
}
