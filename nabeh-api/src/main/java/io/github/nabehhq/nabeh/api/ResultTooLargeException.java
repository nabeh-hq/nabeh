package io.github.nabehhq.nabeh.api;

import java.util.Map;

/**
 * Thrown when a result set exceeds the configured in-memory byte budget before the row cap is reached. A subclass of
 * {@link TooManyRowsException} keeps existing callers that catch the row-cap type working while giving MCP a precise
 * {@code RESULT_TOO_LARGE} code and observed byte counts.
 */
public class ResultTooLargeException extends TooManyRowsException {

    private final long bytes;
    private final long maxBytes;

    public ResultTooLargeException(String message, long bytes, long maxBytes) {
        super(message, 0);
        this.bytes = bytes;
        this.maxBytes = maxBytes;
    }

    public long getBytes() {
        return bytes;
    }

    public long getMaxBytes() {
        return maxBytes;
    }

    @Override
    public Map<String, Object> getDetails() {
        return Map.of("bytes", bytes, "maxBytes", maxBytes);
    }
}
