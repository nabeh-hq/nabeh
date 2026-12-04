package io.github.nabehhq.nabeh.mcp;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.github.nabehhq.nabeh.api.ColumnMeta;

/**
 * Bounded {@code ask} payload returned to an MCP client. Pipeline stage timings and internal SQL stay on the server.
 * Null fields are omitted so the result passes the generated output schema when synthesis, SQL, or pagination are
 * absent.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AskToolResult(@Nullable String answer, @Nullable String sql, @Nullable String explanation,
        @Nullable String language, List<ColumnMeta> columns, List<Map<String, Object>> rows, int rowCount,
        @Nullable Long totalRowCount, boolean truncated, @Nullable Integer offset, @Nullable Integer limit,
        @Nullable Boolean hasMore, @Nullable String nextCursor, @Nullable String prevCursor,
        @Nullable String continuationHint, List<String> warnings) {

    public AskToolResult {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
        warnings = List.copyOf(warnings);
    }

    public AskToolResult(@Nullable String answer, @Nullable String sql, @Nullable String explanation,
            @Nullable String language, List<ColumnMeta> columns, List<Map<String, Object>> rows, int rowCount,
            boolean truncated, List<String> warnings) {
        this(answer, sql, explanation, language, columns, rows, rowCount, null, truncated, null, null, null, null, null,
                null, warnings);
    }
}
