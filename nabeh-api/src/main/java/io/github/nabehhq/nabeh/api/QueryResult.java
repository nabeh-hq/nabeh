package io.github.nabehhq.nabeh.api;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

/**
 * The end-to-end outcome of a question processed by the Nabeh Text-to-SQL pipeline.
 *
 * @param sql
 *            the final executed SQL statement
 * @param explanation
 *            optional LLM reasoning/explanation for the generated query
 * @param answer
 *            optional natural-language summary synthesized from the resulting data
 * @param language
 *            detected or primary BCP 47 language tag (e.g. "en", "ar", "fr")
 * @param columns
 *            metadata for columns in the result set
 * @param rows
 *            rows returned by the query as key-value maps
 * @param rowCount
 *            count of rows returned (capped at max-rows)
 * @param stageTimings
 *            millisecond durations recorded for each pipeline stage
 * @param warnings
 *            informational warnings produced during planning, validation, or execution
 * @param cached
 *            whether this result was served directly from cache
 * @param totalRowCount
 *            real total number of matching rows when {@code rows} was truncated by the row limit; {@code null} when the
 *            result is complete or the total is unknown
 * @param pagination
 *            optional pagination and continuation metadata when cursor pagination applies
 */
public record QueryResult(String sql, @Nullable String explanation, @Nullable String answer, @Nullable String language,
        List<ColumnMeta> columns, List<Map<String, Object>> rows, int rowCount, Map<Stage, Long> stageTimings,
        List<String> warnings, boolean cached, @Nullable Long totalRowCount, @Nullable PageInfo pagination) {
    public QueryResult {
        Objects.requireNonNull(sql, "sql must not be null");
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
        stageTimings = Map.copyOf(stageTimings);
        warnings = List.copyOf(warnings);
    }

    public QueryResult(String sql, @Nullable String explanation, @Nullable String answer, @Nullable String language,
            List<ColumnMeta> columns, List<Map<String, Object>> rows, int rowCount, Map<Stage, Long> stageTimings,
            List<String> warnings) {
        this(sql, explanation, answer, language, columns, rows, rowCount, stageTimings, warnings, false, null, null);
    }

    public QueryResult(String sql, @Nullable String explanation, @Nullable String answer, @Nullable String language,
            List<ColumnMeta> columns, List<Map<String, Object>> rows, int rowCount, Map<Stage, Long> stageTimings,
            List<String> warnings, boolean cached) {
        this(sql, explanation, answer, language, columns, rows, rowCount, stageTimings, warnings, cached, null, null);
    }

    public QueryResult(String sql, @Nullable String explanation, @Nullable String answer, @Nullable String language,
            List<ColumnMeta> columns, List<Map<String, Object>> rows, int rowCount, Map<Stage, Long> stageTimings,
            List<String> warnings, boolean cached, @Nullable Long totalRowCount) {
        this(sql, explanation, answer, language, columns, rows, rowCount, stageTimings, warnings, cached, totalRowCount,
                null);
    }

    public QueryResult withCached(boolean cached) {
        return new QueryResult(sql, explanation, answer, language, columns, rows, rowCount, stageTimings, warnings,
                cached, totalRowCount, pagination);
    }

    public QueryResult withTotalRowCount(@Nullable Long totalRowCount) {
        return new QueryResult(sql, explanation, answer, language, columns, rows, rowCount, stageTimings, warnings,
                cached, totalRowCount, pagination);
    }

    public QueryResult withPagination(@Nullable PageInfo pagination) {
        return new QueryResult(sql, explanation, answer, language, columns, rows, rowCount, stageTimings, warnings,
                cached, totalRowCount, pagination);
    }
}
