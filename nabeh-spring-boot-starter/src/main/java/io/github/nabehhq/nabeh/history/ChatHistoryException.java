package io.github.nabehhq.nabeh.history;

/**
 * A chat-history API failure. The kind selects the HTTP status.
 */
public final class ChatHistoryException extends RuntimeException {

    public enum Kind {
        NOT_FOUND, BAD_REQUEST, MEMORY_CLEAR_FAILED
    }

    private final Kind kind;

    public ChatHistoryException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
