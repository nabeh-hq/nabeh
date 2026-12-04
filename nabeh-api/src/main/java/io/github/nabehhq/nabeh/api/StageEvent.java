package io.github.nabehhq.nabeh.api;

import java.time.Instant;

import org.jspecify.annotations.Nullable;

/**
 * An event emitted during pipeline stage transitions and milestones.
 *
 * @param stage
 *            the associated pipeline stage
 * @param type
 *            the event category
 * @param message
 *            human-readable progress or error detail
 * @param timestamp
 *            instant when the event occurred
 * @param payload
 *            optional stage-specific payload (e.g. candidate SQL, metrics)
 */
public record StageEvent(Stage stage, StageEventType type, String message, Instant timestamp,
        @Nullable Object payload) {
    public static StageEvent started(Stage stage, String message) {
        return new StageEvent(stage, StageEventType.STARTED, message, Instant.now(), null);
    }

    public static StageEvent completed(Stage stage, String message) {
        return new StageEvent(stage, StageEventType.COMPLETED, message, Instant.now(), null);
    }

    public static StageEvent completed(Stage stage, String message, @Nullable Object payload) {
        return new StageEvent(stage, StageEventType.COMPLETED, message, Instant.now(), payload);
    }

    public static StageEvent failed(Stage stage, String message) {
        return new StageEvent(stage, StageEventType.FAILED, message, Instant.now(), null);
    }

    public static StageEvent failed(Stage stage, String message, @Nullable Object payload) {
        return new StageEvent(stage, StageEventType.FAILED, message, Instant.now(), payload);
    }

    public static StageEvent info(Stage stage, String message) {
        return new StageEvent(stage, StageEventType.INFO, message, Instant.now(), null);
    }

    public static StageEvent info(Stage stage, String message, @Nullable Object payload) {
        return new StageEvent(stage, StageEventType.INFO, message, Instant.now(), payload);
    }
}
