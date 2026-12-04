package io.github.nabehhq.nabeh.api;

import org.jspecify.annotations.Nullable;

/**
 * Thrown when statement execution against the database exceeds the configured timeout.
 */
public class ExecutionTimeoutException extends NabehException {
    public ExecutionTimeoutException(String message, @Nullable Throwable cause) {
        super("EXECUTION_TIMEOUT", message, cause);
    }

    public ExecutionTimeoutException(String message) {
        this(message, null);
    }
}
