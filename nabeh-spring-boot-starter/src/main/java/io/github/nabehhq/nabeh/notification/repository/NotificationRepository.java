package io.github.nabehhq.nabeh.notification.repository;

import java.time.Instant;
import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * Persistence for the {@code nabeh_notifications} in-app inbox.
 */
public interface NotificationRepository {

    /**
     * Inserts a notification row if {@code (tenant_id, actor_id, event_key)} does not already exist.
     *
     * @return {@code true} if inserted, {@code false} if ignored as a duplicate
     */
    boolean insertIgnore(NotificationRecord record);

    List<NotificationRecord> list(@Nullable String tenantId, String actorId, boolean unreadOnly, int offset, int limit,
            Instant now);

    int count(@Nullable String tenantId, String actorId, boolean unreadOnly, Instant now);

    int countUnread(@Nullable String tenantId, String actorId, Instant now);

    /**
     * Marks a single notification read if it belongs to {@code (tenantId, actorId)}. Idempotent if already read.
     *
     * @return {@code true} if owned row exists, {@code false} if not found or owned by another actor/tenant
     */
    boolean markRead(@Nullable String tenantId, String actorId, String notificationId, Instant readAt);

    int markAllRead(@Nullable String tenantId, String actorId, Instant readAt);

    /**
     * Deletes a single notification if it belongs to {@code (tenantId, actorId)}.
     */
    boolean delete(@Nullable String tenantId, String actorId, String notificationId);

    int deleteExpired(Instant now);

    int trimExcessPerActor(int maxPerActor);
}
