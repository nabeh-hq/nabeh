package io.github.nabehhq.nabeh.core.semantic;

/**
 * A curated few-shot example pairing a natural-language question with verified SQL.
 */
public record SemanticVerifiedQuery(String question, String sql) {
    public SemanticVerifiedQuery {
        question = question != null ? question.trim() : "";
        sql = sql != null ? sql.trim() : "";
    }
}
