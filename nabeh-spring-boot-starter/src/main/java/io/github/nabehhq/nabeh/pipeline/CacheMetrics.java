package io.github.nabehhq.nabeh.pipeline;

import java.util.concurrent.atomic.AtomicLong;

import org.jspecify.annotations.Nullable;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Thread-safe cache hit/miss counter that exposes {@code nabeh.cache.hit.rate} as a Micrometer gauge.
 * <p>
 * The gauge reports the ratio of hits to total lookups (hits + misses) as a value between 0.0 and 1.0. When no lookups
 * have occurred yet, the gauge returns {@code 0.0}.
 */
public class CacheMetrics {

    private final AtomicLong hits = new AtomicLong(0);
    private final AtomicLong misses = new AtomicLong(0);

    /**
     * Record a cache hit.
     */
    public void hit() {
        hits.incrementAndGet();
    }

    /**
     * Record a cache miss.
     */
    public void miss() {
        misses.incrementAndGet();
    }

    /**
     * Return the current hit count.
     */
    public long hits() {
        return hits.get();
    }

    /**
     * Return the current miss count.
     */
    public long misses() {
        return misses.get();
    }

    /**
     * Return the current hit rate as a double between 0.0 and 1.0. Returns 0.0 when no lookups have occurred.
     */
    public double hitRate() {
        long h = hits.get();
        long m = misses.get();
        long total = h + m;
        if (total == 0) {
            return 0.0;
        }
        return (double) h / total;
    }

    /**
     * Register the {@code nabeh.cache.hit.rate} gauge with the given {@link MeterRegistry}. This is idempotent —
     * calling it multiple times with the same registry is safe because Micrometer will reuse the existing gauge.
     *
     * @param meterRegistry
     *            the registry to register against; may be null (no-op)
     */
    public void register(@Nullable MeterRegistry meterRegistry) {
        if (meterRegistry == null) {
            return;
        }
        Gauge.builder("nabeh.cache.hit.rate", this, CacheMetrics::hitRate)
                .description("Cache hit rate (hits / (hits + misses))").register(meterRegistry);
    }
}
