package io.github.nabehhq.nabeh.notification.repository;

import java.time.Instant;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.notification.NotificationEventType;

/**
 * Persisted row in {@code nabeh_notifications}.
 */
public record NotificationRecord(String notificationId, String eventKey, String tenantId, String actorId,
        NotificationEventType eventType, @Nullable String scheduleId, @Nullable String savedQueryId,
        @Nullable String reportId, String title, String message, @Nullable Instant readAt, Instant createdAt,
        Instant expiresAt) {
}
