package io.github.nabehhq.nabeh.audit;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dedicated retention thread. It does not share the report scheduler, so the sweep runs while reports are disabled. A
 * zero retention starts no thread.
 */
public class AskAuditRetention {

    private static final Logger log = LoggerFactory.getLogger(AskAuditRetention.class);

    private final AskAudit audit;
    private final Duration retention;
    private final Duration sweepInterval;
    private @Nullable ScheduledExecutorService scheduler;

    public AskAuditRetention(AskAudit audit, Duration retention, Duration sweepInterval) {
        this.audit = audit;
        this.retention = retention;
        this.sweepInterval = sweepInterval;
    }

    public void start() {
        if (retention == null || retention.isZero() || retention.isNegative()) {
            log.info("Ask audit retention is off (nabeh.audit.retention={})", retention);
            return;
        }
        if (sweepInterval == null || !sweepInterval.isPositive()) {
            throw new IllegalStateException("nabeh.audit.sweep-interval must be positive");
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "nabeh-audit-retention");
            thread.setDaemon(true);
            return thread;
        });
        long delay = sweepInterval.toMillis();
        scheduler.scheduleWithFixedDelay(this::sweepQuietly, delay, delay, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }

    /** Visible for tests. Deletes rows older than the retention window. */
    public int sweep() {
        if (retention == null || !retention.isPositive()) {
            return 0;
        }
        return audit.deleteExpired(Instant.now().minus(retention));
    }

    private void sweepQuietly() {
        try {
            int removed = sweep();
            if (removed > 0) {
                log.info("Ask audit retention removed {} row(s)", removed);
            }
        } catch (Exception ex) {
            log.warn("Ask audit retention sweep failed: {}", ex.getMessage());
        }
    }
}
