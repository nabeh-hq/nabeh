package io.github.nabehhq.nabeh.core.executor;

import java.util.List;
import java.util.Map;

import io.github.nabehhq.nabeh.api.ColumnMeta;

/**
 * Result data extracted from JDBC ResultSet execution.
 */
public record ExecutionResult(List<ColumnMeta> columns, List<Map<String, Object>> rows, int rowCount, long byteCount,
        boolean hasMore) {
    public ExecutionResult {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
    }

    public ExecutionResult(List<ColumnMeta> columns, List<Map<String, Object>> rows, int rowCount, long byteCount) {
        this(columns, rows, rowCount, byteCount, false);
    }
}
