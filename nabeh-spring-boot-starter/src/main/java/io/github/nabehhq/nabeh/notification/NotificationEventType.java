package io.github.nabehhq.nabeh.notification;

import java.util.Locale;

/**
 * Scheduled report notification event types (§5.2, §6.1).
 */
public enum NotificationEventType {

    REPORT_READY("READY"), REPORT_FAILED("FAILED"), SCHEDULE_PAUSED("PAUSED");

    private final String scheduleEventToken;

    NotificationEventType(String scheduleEventToken) {
        this.scheduleEventToken = scheduleEventToken;
    }

    /**
     * Token stored in {@code nabeh_schedules.notify_events} (e.g. {@code READY}, {@code FAILED}, {@code PAUSED}).
     */
    public String scheduleEventToken() {
        return scheduleEventToken;
    }

    public static NotificationEventType fromName(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Notification event type must not be blank");
        }
        return NotificationEventType.valueOf(value.trim().toUpperCase(Locale.ROOT));
    }
}
