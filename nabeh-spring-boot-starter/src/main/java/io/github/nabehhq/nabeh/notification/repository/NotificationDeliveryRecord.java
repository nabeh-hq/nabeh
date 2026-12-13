package io.github.nabehhq.nabeh.notification.repository;

import java.time.Instant;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.notification.NotificationEventType;

/**
 * Persisted row in {@code nabeh_notification_deliveries}.
 */
public record NotificationDeliveryRecord(String deliveryId, String eventKey, String channelId, String tenantId,
        String actorId, String recipient, NotificationEventType eventType, @Nullable String scheduleId,
        @Nullable String reportId, String payloadJson, DeliveryStatus status, int attempts, int maxAttempts,
        Instant nextAttemptAt, @Nullable Instant lockedUntil, @Nullable Instant sentAt, @Nullable String lastErrorCode,
        @Nullable String lastErrorMessage, Instant createdAt, Instant updatedAt) {

    public enum DeliveryStatus {
        PENDING, SENDING, SENT, DEAD
    }
}
