package io.github.nabehhq.nabeh.core.semantic.linking;

import java.util.Objects;

/**
 * Immutable description of one indexable schema fragment.
 */
public record SchemaFragment(String id, SchemaFragmentKind kind, String embeddingText, String tableName,
        String columnName, String term, String verifiedQuestion) {
    public SchemaFragment {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(kind, "kind must not be null");
        Objects.requireNonNull(embeddingText, "embeddingText must not be null");
        tableName = tableName != null ? tableName.trim() : "";
        columnName = columnName != null ? columnName.trim() : "";
        term = term != null ? term.trim() : "";
        verifiedQuestion = verifiedQuestion != null ? verifiedQuestion.trim() : "";
    }
}
