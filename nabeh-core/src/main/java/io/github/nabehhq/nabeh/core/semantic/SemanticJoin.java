package io.github.nabehhq.nabeh.core.semantic;

/**
 * Declared relationship between tables in the semantic model.
 */
public record SemanticJoin(String to, String type, String on) {
    public SemanticJoin {
        to = to != null ? to.trim() : "";
        type = type != null ? type.trim() : "many-to-one";
        on = on != null ? on.trim() : "";
    }
}
