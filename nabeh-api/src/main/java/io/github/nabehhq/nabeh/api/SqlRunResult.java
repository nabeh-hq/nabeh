package io.github.nabehhq.nabeh.api;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

/**
 * Result of executing caller-authored SQL through the shared validation pipeline.
 *
 * @param sql
 *            the guard-sanitized SQL that ran (or would run under {@code dryRun})
 * @param dryRun
 *            whether the call stopped after validation and EXPLAIN
 * @param estimatedRows
 *            EXPLAIN row estimate when available
 * @param columns
 *            result column metadata
 * @param rows
 *            full executed rows; the MCP layer caps the preview
 * @param rowCount
 *            executed row count, never the preview size
 * @param warnings
 *            non-fatal observations (for example the probe LIMIT)
 */
public record SqlRunResult(String sql, boolean dryRun, @Nullable Long estimatedRows, List<ColumnMeta> columns,
        List<Map<String, Object>> rows, int rowCount, List<String> warnings) {
    public SqlRunResult {
        sql = sql != null ? sql : "";
        columns = columns != null ? List.copyOf(columns) : List.of();
        rows = rows != null ? List.copyOf(rows) : List.of();
        warnings = warnings != null ? List.copyOf(warnings) : List.of();
    }
}
