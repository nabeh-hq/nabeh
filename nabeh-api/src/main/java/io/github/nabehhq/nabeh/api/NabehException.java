package io.github.nabehhq.nabeh.api;

import java.util.Map;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

/**
 * Root unchecked exception for all Nabeh Text-to-SQL errors.
 * <p>
 * Besides the stable {@link #getErrorCode() error code}, an exception may carry a small, serializable details map. The
 * MCP adapter surfaces these details in the structured JSON error envelope so agents can self-correct (counts, caps,
 * limits).
 */
public class NabehException extends RuntimeException {
    private final String errorCode;
    private final Map<String, Object> details;

    public NabehException(String errorCode, String message) {
        this(errorCode, message, null, Map.of());
    }

    public NabehException(String errorCode, String message, @Nullable Throwable cause) {
        this(errorCode, message, cause, Map.of());
    }

    public NabehException(String errorCode, String message, @Nullable Throwable cause, Map<String, Object> details) {
        super(message, cause);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode must not be null");
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    public NabehException(String errorCode, String message, Map<String, Object> details) {
        this(errorCode, message, null, details);
    }

    public String getErrorCode() {
        return errorCode;
    }

    /**
     * Additional machine-readable context for the error envelope. Never null.
     */
    public Map<String, Object> getDetails() {
        return details;
    }
}
