package io.github.nabehhq.nabeh.notification.web;

import java.time.Instant;
import java.util.List;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.notification.NotificationService;
import io.github.nabehhq.nabeh.notification.repository.NotificationRecord;

/**
 * REST wire DTOs for {@link NabehNotificationController}.
 */
public final class NotificationDtos {

    private NotificationDtos() {
    }

    public record CapabilitiesResponse(boolean enabled, boolean inAppEnabled, boolean emailEnabled,
            boolean allowCustomRecipient, @Nullable String resolvedEmail) {

        public static CapabilitiesResponse from(NotificationService.Capabilities c) {
            return new CapabilitiesResponse(c.enabled(), c.inAppEnabled(), c.emailEnabled(), c.allowCustomRecipient(),
                    c.resolvedEmail());
        }
    }

    public record NotificationItem(String notificationId, String eventType, @Nullable String scheduleId,
            @Nullable String savedQueryId, @Nullable String reportId, String title, String message, boolean read,
            @Nullable Instant readAt, Instant createdAt, Instant expiresAt) {

        public static NotificationItem from(NotificationRecord r) {
            return new NotificationItem(r.notificationId(), r.eventType().name(), r.scheduleId(), r.savedQueryId(),
                    r.reportId(), r.title(), r.message(), r.readAt() != null, r.readAt(), r.createdAt(), r.expiresAt());
        }
    }

    public record NotificationPage(int page, int size, int total, int totalPages, int unreadCount,
            List<NotificationItem> items) {

        public static NotificationPage from(NotificationService.Page p) {
            return new NotificationPage(p.page(), p.size(), p.total(), p.totalPages(), p.unreadCount(),
                    p.items().stream().map(NotificationItem::from).toList());
        }
    }

    public record UnreadCountResponse(int unreadCount) {
    }

    public record ReadAllResponse(int updated) {
    }
}
