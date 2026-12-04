package io.github.nabehhq.nabeh.core.semantic.linking;

import java.util.List;
import java.util.Objects;

import io.github.nabehhq.nabeh.core.semantic.SemanticModel;

/**
 * Request payload for schema linking.
 */
public record SchemaLinkRequest(String question, String interpretedQuestion, List<String> historySql,
        SemanticModel model, SchemaLinkMode mode) {
    public SchemaLinkRequest {
        Objects.requireNonNull(question, "question must not be null");
        interpretedQuestion = interpretedQuestion != null ? interpretedQuestion : "";
        historySql = historySql != null ? List.copyOf(historySql) : List.of();
        Objects.requireNonNull(model, "model must not be null");
        Objects.requireNonNull(mode, "mode must not be null");
    }
}
