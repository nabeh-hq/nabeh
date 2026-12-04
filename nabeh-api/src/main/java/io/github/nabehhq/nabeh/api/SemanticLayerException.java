package io.github.nabehhq.nabeh.api;

import org.jspecify.annotations.Nullable;

/**
 * Thrown when loading, parsing, or validating semantic layer definitions fails.
 */
public class SemanticLayerException extends NabehException {
    public SemanticLayerException(String message, @Nullable Throwable cause) {
        super("SEMANTIC_LAYER_ERROR", message, cause);
    }

    public SemanticLayerException(String message) {
        this(message, null);
    }
}
