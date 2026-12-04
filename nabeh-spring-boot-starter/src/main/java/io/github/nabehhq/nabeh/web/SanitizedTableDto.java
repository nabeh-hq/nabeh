package io.github.nabehhq.nabeh.web;

import java.util.List;

import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticJoin;

/**
 * Sanitized table metadata for the web UI, guaranteeing that sensitive denied columns are excluded.
 */
public record SanitizedTableDto(String name, String description, List<String> synonyms, List<SemanticColumn> columns,
        List<SemanticJoin> joins) {
    public SanitizedTableDto {
        synonyms = List.copyOf(synonyms);
        columns = List.copyOf(columns);
        joins = List.copyOf(joins);
    }
}
