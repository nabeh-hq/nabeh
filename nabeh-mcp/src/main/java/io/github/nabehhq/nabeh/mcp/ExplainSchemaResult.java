package io.github.nabehhq.nabeh.mcp;

import java.util.List;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticJoin;
import io.github.nabehhq.nabeh.core.semantic.SemanticVerifiedQuery;

/**
 * Catalog index, or one table, for {@code explain-schema}. Index calls leave the detail fields null. Detail calls leave
 * {@code tables} null.
 * <p>
 * Null fields are omitted from the MCP structured result. Spring AI generates an output schema in which these fields
 * are optional but typed, so emitting an explicit JSON {@code null} would fail the server's own output validation.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ExplainSchemaResult(String catalog, String dialect, String schemaVersion,
        @Nullable List<TableIndex> tables, @Nullable List<TermIndex> businessTerms,
        @Nullable List<String> verifiedQuestions, @Nullable String table, @Nullable String description,
        @Nullable List<String> synonyms, @Nullable List<SemanticColumn> columns, @Nullable List<SemanticJoin> joins,
        @Nullable List<SemanticVerifiedQuery> verifiedQueries) {
    public ExplainSchemaResult {
        tables = tables == null ? null : List.copyOf(tables);
        businessTerms = businessTerms == null ? null : List.copyOf(businessTerms);
        verifiedQuestions = verifiedQuestions == null ? null : List.copyOf(verifiedQuestions);
        synonyms = synonyms == null ? null : List.copyOf(synonyms);
        columns = columns == null ? null : List.copyOf(columns);
        joins = joins == null ? null : List.copyOf(joins);
        verifiedQueries = verifiedQueries == null ? null : List.copyOf(verifiedQueries);
    }

    public record TableIndex(String name, String description, List<String> columnNames) {
        public TableIndex {
            columnNames = List.copyOf(columnNames);
        }
    }

    public record TermIndex(String name, String description) {
    }
}
