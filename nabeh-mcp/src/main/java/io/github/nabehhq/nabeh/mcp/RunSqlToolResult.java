package io.github.nabehhq.nabeh.mcp;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.github.nabehhq.nabeh.api.ColumnMeta;

/**
 * MCP result for caller-authored SQL. Rows are a preview; {@code rowCount} is the executed count and never the preview
 * size. Null fields are omitted for output-schema validity.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RunSqlToolResult(String sql, boolean dryRun, @Nullable Long estimatedRows, List<ColumnMeta> columns,
        List<Map<String, Object>> rows, int rowCount, boolean truncated, List<String> warnings) {
    public RunSqlToolResult {
        sql = sql != null ? sql : "";
        columns = columns != null ? List.copyOf(columns) : List.of();
        rows = rows != null ? List.copyOf(rows) : List.of();
        warnings = warnings != null ? List.copyOf(warnings) : List.of();
    }
}
