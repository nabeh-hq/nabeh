package io.github.nabehhq.nabeh.notification.web;

import java.util.Objects;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.nabehhq.nabeh.notification.NotificationService;
import jakarta.servlet.http.HttpServletRequest;

/**
 * REST API for notification capabilities and the creator-owned In-App notification center (§7.1).
 */
@RestController
@RequestMapping("${nabeh.web.path:/nabeh}/api/notifications")
public class NabehNotificationController {

    private final NotificationService notifications;

    public NabehNotificationController(NotificationService notifications) {
        this.notifications = Objects.requireNonNull(notifications, "notifications must not be null");
    }

    @GetMapping(path = "/capabilities", produces = MediaType.APPLICATION_JSON_VALUE)
    public NotificationDtos.CapabilitiesResponse capabilities(HttpServletRequest request) {
        return NotificationDtos.CapabilitiesResponse.from(notifications.capabilities(request));
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public NotificationDtos.NotificationPage list(@RequestParam(defaultValue = "false") boolean unreadOnly,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            HttpServletRequest request) {
        return NotificationDtos.NotificationPage.from(notifications.list(unreadOnly, page, size, request));
    }

    @GetMapping(path = "/unread-count", produces = MediaType.APPLICATION_JSON_VALUE)
    public NotificationDtos.UnreadCountResponse unreadCount(HttpServletRequest request) {
        return new NotificationDtos.UnreadCountResponse(notifications.unreadCount(request));
    }

    @PostMapping(path = "/{notificationId}/read")
    public ResponseEntity<Void> markRead(@PathVariable("notificationId") String notificationId,
            HttpServletRequest request) {
        notifications.markRead(notificationId, request);
        return ResponseEntity.noContent().build();
    }

    @PostMapping(path = "/read-all", produces = MediaType.APPLICATION_JSON_VALUE)
    public NotificationDtos.ReadAllResponse readAll(HttpServletRequest request) {
        return new NotificationDtos.ReadAllResponse(notifications.markAllRead(request));
    }

    @DeleteMapping(path = "/{notificationId}")
    public ResponseEntity<Void> delete(@PathVariable("notificationId") String notificationId,
            HttpServletRequest request) {
        notifications.delete(notificationId, request);
        return ResponseEntity.noContent().build();
    }
}
