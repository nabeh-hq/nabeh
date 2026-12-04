package io.github.nabehhq.nabeh.api;

import java.util.Map;

/**
 * Thrown when a client supplies a malformed, unsupported, or out-of-bounds pagination cursor.
 */
public class InvalidCursorException extends NabehException {

    public InvalidCursorException(String message) {
        super("INVALID_CURSOR", message);
    }

    public InvalidCursorException(String message, Map<String, Object> details) {
        super("INVALID_CURSOR", message, details);
    }
}
