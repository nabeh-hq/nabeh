package io.github.nabehhq.nabeh.notification;

import java.time.Instant;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import io.github.nabehhq.nabeh.api.ReportFormat;

/**
 * Metadata-only notification payload for scheduled report lifecycle events. Never carries raw SQL, storage keys, or
 * result rows (§10).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ScheduleNotificationEvent(String eventKey, NotificationEventType eventType, String tenantId,
        String actorId, String scheduleId, String savedQueryId, String scheduleName, @Nullable String savedQueryName,
        @Nullable String reportId, @Nullable ReportFormat format, @Nullable Long rowCount, @Nullable Long byteSize,
        String timezone, Instant occurredAt, @Nullable Instant expiresAt, @Nullable String errorCode,
        @Nullable String safeErrorMessage, @Nullable String pausedReason, @Nullable String locale) {

    public static ScheduleNotificationEvent reportReady(String eventKey, String tenantId, String actorId,
            String scheduleId, String savedQueryId, String scheduleName, @Nullable String savedQueryName,
            String reportId, ReportFormat format, @Nullable Long rowCount, @Nullable Long byteSize, String timezone,
            Instant occurredAt, @Nullable Instant expiresAt, @Nullable String locale) {
        return new ScheduleNotificationEvent(eventKey, NotificationEventType.REPORT_READY, tenantId, actorId,
                scheduleId, savedQueryId, scheduleName, savedQueryName, reportId, format, rowCount, byteSize, timezone,
                occurredAt, expiresAt, null, null, null, locale);
    }

    public static ScheduleNotificationEvent reportFailed(String eventKey, String tenantId, String actorId,
            String scheduleId, String savedQueryId, String scheduleName, @Nullable String savedQueryName,
            @Nullable String reportId, ReportFormat format, String timezone, Instant occurredAt,
            @Nullable String errorCode, @Nullable String safeErrorMessage, @Nullable String locale) {
        return new ScheduleNotificationEvent(eventKey, NotificationEventType.REPORT_FAILED, tenantId, actorId,
                scheduleId, savedQueryId, scheduleName, savedQueryName, reportId, format, null, null, timezone,
                occurredAt, null, errorCode, safeErrorMessage, null, locale);
    }

    public static ScheduleNotificationEvent schedulePaused(String eventKey, String tenantId, String actorId,
            String scheduleId, String savedQueryId, String scheduleName, @Nullable String savedQueryName,
            @Nullable String reportId, @Nullable ReportFormat format, String timezone, Instant occurredAt,
            @Nullable String errorCode, @Nullable String safeErrorMessage, String pausedReason,
            @Nullable String locale) {
        return new ScheduleNotificationEvent(eventKey, NotificationEventType.SCHEDULE_PAUSED, tenantId, actorId,
                scheduleId, savedQueryId, scheduleName, savedQueryName, reportId, format, null, null, timezone,
                occurredAt, null, errorCode, safeErrorMessage, pausedReason, locale);
    }
}
