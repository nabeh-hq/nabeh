package io.github.nabehhq.nabeh.api;

import org.jspecify.annotations.Nullable;

/**
 * Thrown when the LLM service/client is unreachable, returns an error, or times out.
 */
public class LlmUnavailableException extends NabehException {
    public LlmUnavailableException(String message, @Nullable Throwable cause) {
        super("LLM_UNAVAILABLE", message, cause);
    }

    public LlmUnavailableException(String message) {
        this(message, null);
    }
}
