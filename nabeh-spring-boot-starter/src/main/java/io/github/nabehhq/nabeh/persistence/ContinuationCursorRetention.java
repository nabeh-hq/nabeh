package io.github.nabehhq.nabeh.persistence;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;

/**
 * Dedicated daemon sweep thread purging expired continuation cursors for non-Redis cursor stores.
 */
public class ContinuationCursorRetention {

    private static final Logger log = LoggerFactory.getLogger(ContinuationCursorRetention.class);
    private static final int BATCH_LIMIT = 500;

    private final PaginationCursorStore store;
    private final Duration sweepInterval;
    private final Clock clock;
    private @Nullable ScheduledExecutorService scheduler;

    public ContinuationCursorRetention(PaginationCursorStore store, Duration sweepInterval) {
        this(store, sweepInterval, Clock.systemUTC());
    }

    public ContinuationCursorRetention(PaginationCursorStore store, Duration sweepInterval, Clock clock) {
        this.store = store;
        this.sweepInterval = sweepInterval;
        this.clock = clock;
    }

    public void start() {
        if (store instanceof RedisPaginationCursorStore) {
            log.debug("Continuation cursor retention sweep skipped for Redis store (native PEXPIRE)");
            return;
        }
        if (sweepInterval == null || !sweepInterval.isPositive()) {
            throw new IllegalStateException("nabeh.continuation.sweep-interval must be positive");
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "nabeh-continuation-retention");
            thread.setDaemon(true);
            return thread;
        });
        long delayMs = sweepInterval.toMillis();
        scheduler.scheduleWithFixedDelay(this::sweepQuietly, delayMs, delayMs, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }

    public int sweep() {
        return store.deleteExpired(clock.millis(), BATCH_LIMIT);
    }

    private void sweepQuietly() {
        try {
            int removed = sweep();
            if (removed > 0) {
                log.debug("Continuation cursor retention removed {} expired cursor(s)", removed);
            }
        } catch (Exception ex) {
            log.warn("Continuation cursor retention sweep failed: {}", ex.getMessage());
        }
    }
}
