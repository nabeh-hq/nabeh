package io.github.nabehhq.nabeh.history;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Deletes expired chats on its own daemon thread and clears their prompt cache. */
public final class ChatHistoryRetention {

    private static final Logger log = LoggerFactory.getLogger(ChatHistoryRetention.class);
    private static final int BATCH = 100;

    private final NabehChatHistory history;
    private final Duration retention;
    private final Duration sweepInterval;
    private @Nullable ScheduledExecutorService scheduler;

    public ChatHistoryRetention(NabehChatHistory history, Duration retention, Duration sweepInterval) {
        this.history = history;
        this.retention = retention;
        this.sweepInterval = sweepInterval;
    }

    public void start() {
        if (retention == null || retention.isZero() || retention.isNegative()) {
            log.info("Chat history retention is off (nabeh.chat-history.retention={})", retention);
            return;
        }
        if (sweepInterval == null || !sweepInterval.isPositive()) {
            throw new IllegalStateException("nabeh.chat-history.sweep-interval must be positive");
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "nabeh-chat-history-retention");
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

    public int sweep() {
        if (retention == null || !retention.isPositive()) {
            return 0;
        }
        return history.sweep(Instant.now().minus(retention), BATCH);
    }

    private void sweepQuietly() {
        try {
            int removed = sweep();
            if (removed > 0) {
                log.info("Chat history retention removed {} chat(s)", removed);
            }
        } catch (Exception ex) {
            log.warn("Chat history retention sweep failed: {}", ex.toString());
        }
    }
}
