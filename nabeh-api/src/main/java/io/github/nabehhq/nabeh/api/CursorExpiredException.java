package io.github.nabehhq.nabeh.api;

import java.util.Map;

/**
 * Thrown when a syntactically valid pagination cursor cannot be resolved for the caller (expired TTL, evicted, cleared
 * context, or belonging to another caller).
 */
public class CursorExpiredException extends NabehException {

    public CursorExpiredException(String message) {
        super("CURSOR_EXPIRED", message);
    }

    public CursorExpiredException(String message, Map<String, Object> details) {
        super("CURSOR_EXPIRED", message, details);
    }
}
