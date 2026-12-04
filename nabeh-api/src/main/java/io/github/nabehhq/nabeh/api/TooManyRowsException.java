package io.github.nabehhq.nabeh.api;

/**
 * Thrown when the result set exceeds the allowed maximum row limit.
 */
public class TooManyRowsException extends NabehException {
    private final int limit;

    public TooManyRowsException(String message, int limit) {
        super("TOO_MANY_ROWS", message);
        this.limit = limit;
    }

    public int getLimit() {
        return limit;
    }
}
