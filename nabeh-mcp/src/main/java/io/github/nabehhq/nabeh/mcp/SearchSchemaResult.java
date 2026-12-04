package io.github.nabehhq.nabeh.mcp;

import java.util.List;

/**
 * Ranked schema search result. Table and column metadata is already sanitized, so denied columns never appear.
 */
public record SearchSchemaResult(String schemaVersion, String query, List<Match> matches, List<String> warnings) {
    public SearchSchemaResult {
        matches = matches != null ? List.copyOf(matches) : List.of();
        warnings = warnings != null ? List.copyOf(warnings) : List.of();
    }

    public record Match(String table, double score, List<String> matchedColumns, List<String> matchedTerms) {
        public Match {
            matchedColumns = matchedColumns != null ? List.copyOf(matchedColumns) : List.of();
            matchedTerms = matchedTerms != null ? List.copyOf(matchedTerms) : List.of();
        }
    }
}
