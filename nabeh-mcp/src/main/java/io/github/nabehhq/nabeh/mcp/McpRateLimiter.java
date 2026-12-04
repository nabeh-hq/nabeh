package io.github.nabehhq.nabeh.mcp;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.nabehhq.nabeh.api.NabehException;

/**
 * Optional per-caller token bucket and in-flight cap. Default off; the global database semaphore remains the only
 * authority on database concurrency.
 */
public class McpRateLimiter {

    private final NabehMcpProperties properties;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public McpRateLimiter(NabehMcpProperties properties) {
        this.properties = properties;
    }

    /**
     * Acquires one request slot. The caller must close the returned permit.
     */
    public Permit acquire(String key) {
        NabehMcpProperties.RateLimit config = properties.getRateLimit();
        if (!config.isEnabled()) {
            return Permit.NOOP;
        }
        Bucket bucket = buckets.computeIfAbsent(key, ignored -> new Bucket(config.getRequestsPerMinute()));
        synchronized (bucket) {
            bucket.refill(config.getRequestsPerMinute());
            if (bucket.tokens < 1.0) {
                long retryAfter = Math.max(1L, (long) Math.ceil(60.0 / config.getRequestsPerMinute()));
                throw new NabehException("RATE_LIMITED", "Per-caller MCP rate limit exceeded",
                        Map.of("retryAfterSeconds", retryAfter, "requestsPerMinute", config.getRequestsPerMinute()));
            }
            bucket.tokens -= 1.0;
            if (bucket.inFlight.incrementAndGet() > config.getConcurrentPerCaller()) {
                bucket.inFlight.decrementAndGet();
                throw new NabehException("RATE_LIMITED", "Per-caller concurrent MCP tool limit exceeded",
                        Map.of("concurrentPerCaller", config.getConcurrentPerCaller(), "retryAfterSeconds", 1L));
            }
        }
        return new Permit(bucket);
    }

    private static final class Bucket {
        private double tokens;
        private long lastRefillNanos = System.nanoTime();
        private final AtomicInteger inFlight = new AtomicInteger();

        private Bucket(int capacity) {
            this.tokens = capacity;
        }

        private void refill(int capacity) {
            long now = System.nanoTime();
            double elapsedSeconds = (now - lastRefillNanos) / 1_000_000_000.0;
            lastRefillNanos = now;
            tokens = Math.min(capacity, tokens + elapsedSeconds * (capacity / 60.0));
        }
    }

    /**
     * Closeable permit releasing the in-flight slot.
     */
    public static final class Permit implements AutoCloseable {
        static final Permit NOOP = new Permit(null);
        private final Bucket bucket;

        private Permit(Bucket bucket) {
            this.bucket = bucket;
        }

        @Override
        public void close() {
            if (bucket != null) {
                bucket.inFlight.decrementAndGet();
            }
        }
    }
}
