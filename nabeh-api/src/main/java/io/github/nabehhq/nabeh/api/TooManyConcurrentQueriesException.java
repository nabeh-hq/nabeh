package io.github.nabehhq.nabeh.api;

/**
 * Thrown when concurrent queries exceed the configured semaphore capacity (HTTP 429).
 */
public class TooManyConcurrentQueriesException extends NabehException {
    private final int maxConcurrent;

    public TooManyConcurrentQueriesException(String message, int maxConcurrent) {
        super("TOO_MANY_CONCURRENT_QUERIES", message);
        this.maxConcurrent = maxConcurrent;
    }

    public int getMaxConcurrent() {
        return maxConcurrent;
    }
}
