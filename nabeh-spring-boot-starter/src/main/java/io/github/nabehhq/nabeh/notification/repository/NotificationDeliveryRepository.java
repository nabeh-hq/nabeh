package io.github.nabehhq.nabeh.notification.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.notification.NotificationEventType;

/**
 * Persistence for the {@code nabeh_notification_deliveries} transactional outbox.
 */
public interface NotificationDeliveryRepository {

    /**
     * Inserts a delivery outbox row if {@code (tenant_id, actor_id, event_key, channel_id)} does not already exist.
     *
     * @return {@code true} if inserted, {@code false} if ignored as a duplicate
     */
    boolean insertIgnore(NotificationDeliveryRecord record);

    Optional<NotificationDeliveryRecord> findById(String deliveryId);

    /**
     * Counts all outbox rows (across {@code PENDING}, {@code SENDING}, {@code SENT}, and {@code DEAD}) for a tenant,
     * schedule, and event type since {@code since}.
     */
    int countForScheduleSince(@Nullable String tenantId, String scheduleId, NotificationEventType eventType,
            Instant since);

    List<NotificationDeliveryRecord> findDueCandidates(Instant now, int limit);

    boolean claimForSending(String deliveryId, Instant now, Instant lockedUntil);

    boolean markLeaseExhaustedDead(String deliveryId, Instant now);

    boolean markSent(String deliveryId, Instant sentAt);

    boolean markRetry(String deliveryId, Instant nextAttemptAt, @Nullable String errorCode,
            @Nullable String errorMessage, Instant updatedAt);

    boolean markDead(String deliveryId, @Nullable String errorCode, @Nullable String errorMessage, Instant updatedAt);

    int cancelPendingBySchedule(String scheduleId);

    int cancelPendingBySchedules(Collection<String> scheduleIds);

    int deleteCompletedBefore(Instant cutoff);

    long countDead();
}
