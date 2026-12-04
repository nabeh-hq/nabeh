package io.github.nabehhq.nabeh.core.semantic;

import java.util.List;

/**
 * Glossary definition mapping domain terminology or metric calculations to SQL logic.
 */
public record SemanticBusinessTerm(String term, List<String> synonyms, String definition) {
    public SemanticBusinessTerm {
        term = term != null ? term.trim() : "";
        synonyms = synonyms != null ? List.copyOf(synonyms) : List.of();
        definition = definition != null ? definition.trim() : "";
    }
}
