package io.github.nabehhq.nabeh.notification;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.notification.NotificationService.ScheduleNotificationSettings;
import io.github.nabehhq.nabeh.notification.repository.InMemoryNotificationDeliveryRepository;
import io.github.nabehhq.nabeh.notification.repository.InMemoryNotificationRepository;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord.DeliveryStatus;
import io.github.nabehhq.nabeh.notification.repository.NotificationRecord;
import io.github.nabehhq.nabeh.notification.web.NabehNotificationController;
import io.github.nabehhq.nabeh.notification.web.NabehNotificationControllerAdvice;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class NotificationServiceAndControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-10T06:00:00Z");

    private final InMemoryNotificationRepository inbox = new InMemoryNotificationRepository();
    private final InMemoryNotificationDeliveryRepository deliveries = new InMemoryNotificationDeliveryRepository();
    private final NabehProperties properties = new NabehProperties();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AtomicReference<CallerScope> currentCaller = new AtomicReference<>(
            new CallerScope("alice", "tenant-1"));
    private final AtomicReference<Optional<String>> resolvedEmail = new AtomicReference<>(
            Optional.of("alice@company.com"));
    private NotificationService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        properties.getReport().setEnabled(true);
        properties.getNotification().setEnabled(true);
        properties.getNotification().getEmail().setEnabled(true);
        properties.getNotification().getEmail().setMaxFailureEmailsPerSchedulePerDay(3);
        NabehCallerResolver callerResolver = req -> currentCaller.get();
        CallerEmailResolver emailResolver = (req, caller) -> resolvedEmail.get();
        service = new NotificationService(inbox, deliveries, emailResolver, callerResolver, properties,
                new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC), meters, true, null);
        mockMvc = MockMvcBuilders.standaloneSetup(new NabehNotificationController(service))
                .setControllerAdvice(new NabehNotificationControllerAdvice()).build();
    }

    @Test
    void capabilitiesFeedReadAndOwnershipEndpointsWork() throws Exception {
        inbox.insertIgnore(new NotificationRecord("ntf-1", "k1", "tenant-1", "alice",
                NotificationEventType.REPORT_READY, "sch-1", "sq-1", "rep-1", "Sales is ready", "Generated 10 rows.",
                null, NOW, NOW.plus(Duration.ofDays(30))));
        inbox.insertIgnore(new NotificationRecord("ntf-2", "k2", "tenant-1", "alice",
                NotificationEventType.REPORT_FAILED, "sch-1", "sq-1", "rep-2", "Sales failed", "Timed out.", null,
                NOW.plusSeconds(10), NOW.plus(Duration.ofDays(30))));
        inbox.insertIgnore(
                new NotificationRecord("ntf-bob", "k3", "tenant-1", "bob", NotificationEventType.REPORT_READY, "sch-2",
                        "sq-2", "rep-3", "Bob's", "Bob only.", null, NOW, NOW.plus(Duration.ofDays(30))));

        mockMvc.perform(get("/nabeh/api/notifications/capabilities")).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true)).andExpect(jsonPath("$.inAppEnabled").value(true))
                .andExpect(jsonPath("$.emailEnabled").value(true))
                .andExpect(jsonPath("$.allowCustomRecipient").value(false))
                .andExpect(jsonPath("$.resolvedEmail").value("alice@company.com"));

        mockMvc.perform(get("/nabeh/api/notifications/unread-count")).andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(2));

        // Expired rows must be invisible before the hourly sweep removes them
        inbox.insertIgnore(new NotificationRecord("ntf-expired-live-test", "k-exp", "tenant-1", "alice",
                NotificationEventType.REPORT_READY, "sch-1", "sq-1", "rep-exp", "Expired", "Old.", null,
                NOW.minusSeconds(120), NOW.minusSeconds(1)));
        mockMvc.perform(get("/nabeh/api/notifications/unread-count")).andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(2));
        mockMvc.perform(post("/nabeh/api/notifications/ntf-expired-live-test/read")).andExpect(status().isNotFound());

        mockMvc.perform(get("/nabeh/api/notifications")).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.unreadCount").value(2))
                .andExpect(jsonPath("$.items[0].notificationId").value("ntf-2"));

        // Mark one read (idempotent) + cannot mark Bob's
        mockMvc.perform(post("/nabeh/api/notifications/ntf-2/read")).andExpect(status().isNoContent());
        mockMvc.perform(post("/nabeh/api/notifications/ntf-2/read")).andExpect(status().isNoContent());
        mockMvc.perform(post("/nabeh/api/notifications/ntf-bob/read")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));

        mockMvc.perform(get("/nabeh/api/notifications/unread-count")).andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(1));

        // Read all + delete
        mockMvc.perform(post("/nabeh/api/notifications/read-all")).andExpect(status().isOk())
                .andExpect(jsonPath("$.updated").value(1));
        mockMvc.perform(delete("/nabeh/api/notifications/ntf-1")).andExpect(status().isNoContent());
        mockMvc.perform(delete("/nabeh/api/notifications/ntf-bob")).andExpect(status().isNotFound());

        // Anonymous forbidden
        currentCaller.set(CallerScope.ANONYMOUS);
        mockMvc.perform(get("/nabeh/api/notifications")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOTIFICATION_REQUIRES_AUTH"));
    }

    @Test
    void enforcesCustomRecipientGatingAndEmailAndEventValidation() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        CallerScope alice = currentCaller.get();

        // allowCustomRecipient=false rejects different email with 403
        assertThatThrownBy(() -> service.resolveScheduleNotifications(req, alice, true, null, true, List.of("READY"),
                "other@company.com", null)).isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("CUSTOM_RECIPIENT_NOT_ALLOWED"));

        // Unknown event rejected
        assertThatThrownBy(() -> service.resolveScheduleNotifications(req, alice, true, null, false, List.of("UNKNOWN"),
                null, null)).isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NOTIFICATION_EVENT"));

        // Missing resolved email when emailEnabled=true rejected with 400
        resolvedEmail.set(Optional.empty());
        assertThatThrownBy(() -> service.resolveScheduleNotifications(req, alice, true, null, true, null, null, null))
                .isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NOTIFICATION_EMAIL"));

        // Custom recipient + domain allowlist
        properties.getNotification().getEmail().setAllowCustomRecipient(true);
        properties.getNotification().getEmail().setAllowedDomains(List.of("company.com"));
        assertThatThrownBy(
                () -> service.resolveScheduleNotifications(req, alice, true, null, true, null, "user@other.org", null))
                        .isInstanceOfSatisfying(NabehException.class,
                                e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NOTIFICATION_EMAIL"));

        ScheduleNotificationSettings ok = service.resolveScheduleNotifications(req, alice, true, null, true,
                List.of("READY", "FAILED"), "team@company.com", "ar");
        assertThat(ok.emailAddress()).isEqualTo("team@company.com");
        assertThat(ok.notifyLocale()).isEqualTo("ar");

        // Save-time RFC/dot validation rejects addresses that SMTP InternetAddress.parse rejects
        assertThatThrownBy(() -> service.resolveScheduleNotifications(req, alice, true, null, true, List.of("READY"),
                "user..dot@company.com", null)).isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NOTIFICATION_EMAIL"));
        assertThatThrownBy(() -> service.resolveScheduleNotifications(req, alice, true, null, true, List.of("READY"),
                ".bad@company.com", null)).isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NOTIFICATION_EMAIL"));

        // Explicit blank email clears stored custom recipient (omitted null preserves it)
        ScheduleNotificationSettings preserved = service.resolveScheduleNotifications(req, alice, false, ok, null, null,
                null, null);
        assertThat(preserved.emailAddress()).isEqualTo("team@company.com");
        assertThat(preserved.notifyLocale()).isEqualTo("ar");

        ScheduleNotificationSettings cleared = service.resolveScheduleNotifications(req, alice, false, ok, false, null,
                "", null);
        assertThat(cleared.emailEnabled()).isFalse();
        assertThat(cleared.emailAddress()).isNull();

        assertThatThrownBy(() -> service.resolveScheduleNotifications(req, alice, false, ok, true, null, "", null))
                .isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NOTIFICATION_EMAIL"));

        // Invalid locale rejected with INVALID_LOCALE
        assertThatThrownBy(() -> service.resolveScheduleNotifications(req, alice, false, ok, null, null, null, "ja"))
                .isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_LOCALE"));

        // When custom recipients are off and current email resolution fails, non-email patch preserves stored email
        properties.getNotification().getEmail().setAllowCustomRecipient(false);
        properties.getNotification().getEmail().setAllowedDomains(List.of());
        resolvedEmail.set(Optional.empty());
        ScheduleNotificationSettings existing = new ScheduleNotificationSettings(true, "READY,FAILED,PAUSED",
                "alice@company.com", "en");
        ScheduleNotificationSettings patched = service.resolveScheduleNotifications(req, alice, false, existing, null,
                List.of("READY"), null, null);
        assertThat(patched.emailEnabled()).isTrue();
        assertThat(patched.emailAddress()).isEqualTo("alice@company.com");

        // Turning email ON with no resolvable email still fails
        ScheduleNotificationSettings emailOff = new ScheduleNotificationSettings(false, "READY", null, null);
        assertThatThrownBy(
                () -> service.resolveScheduleNotifications(req, alice, false, emailOff, true, null, null, null))
                        .isInstanceOfSatisfying(NabehException.class,
                                e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NOTIFICATION_EMAIL"));
    }

    @Test
    void capsDailyFailureEmailsAcrossAllOutboxStatusesWhileStillRecordingInApp() {
        ScheduleNotificationSettings settings = new ScheduleNotificationSettings(true, "READY,FAILED,PAUSED",
                "alice@company.com", "en");

        // Pre-seed 1 SENT and 1 DEAD failure today
        deliveries.insertIgnore(new NotificationDeliveryRecord("ndl-sent", "k-sent", "email", "tenant-1", "alice",
                "alice@company.com", NotificationEventType.REPORT_FAILED, "sch-1", "rep-s", "{}", DeliveryStatus.SENT,
                1, 5, NOW.minusSeconds(60), null, NOW, null, null, NOW.minusSeconds(60), NOW));
        deliveries.insertIgnore(new NotificationDeliveryRecord("ndl-dead", "k-dead", "email", "tenant-1", "alice",
                "alice@company.com", NotificationEventType.REPORT_FAILED, "sch-1", "rep-d", "{}", DeliveryStatus.DEAD,
                5, 5, NOW.minusSeconds(30), null, null, "SMTP_550", "Rejected", NOW.minusSeconds(30), NOW));

        // 3rd failure (PENDING) allowed; 4th failure suppressed by cap of 3 while still inserting In-App!
        service.onScheduleEvent(settings,
                new ScheduleNotificationEvent("sched-failed:rep-3", NotificationEventType.REPORT_FAILED, "tenant-1",
                        "alice", "sch-1", "sq-1", "Daily", "Orders", "rep-3", ReportFormat.CSV, null, null, "UTC", NOW,
                        null, "QUERY_FAILED", "Timed out", null, "en"));
        service.onScheduleEvent(settings,
                new ScheduleNotificationEvent("sched-failed:rep-4", NotificationEventType.REPORT_FAILED, "tenant-1",
                        "alice", "sch-1", "sq-1", "Daily", "Orders", "rep-4", ReportFormat.CSV, null, null, "UTC", NOW,
                        null, "QUERY_FAILED", "Timed out", null, "en"));

        assertThat(inbox.count("tenant-1", "alice", false, NOW)).isEqualTo(2);
        assertThat(deliveries.countForScheduleSince("tenant-1", "sch-1", NotificationEventType.REPORT_FAILED,
                NOW.minus(Duration.ofHours(24)))).isEqualTo(3);
        assertThat(deliveries.countForScheduleSince("tenant-2", "sch-1", NotificationEventType.REPORT_FAILED,
                NOW.minus(Duration.ofHours(24)))).isZero();
        assertThat(meters.counter("nabeh.notification.enqueued", "channel", "email", "eventType", "REPORT_FAILED",
                "outcome", "suppressed_cap").count()).isEqualTo(1.0);
    }

    @Test
    void sweepDeletesExpiredAndExcessInboxAndPurgesOldCompletedOutbox() {
        properties.getNotification().getInApp().setMaxPerActor(20);
        properties.getNotification().setOutboxRetention(Duration.ofDays(14));

        // 21 non-expired items for alice -> oldest 1 trimmed; 1 already expired item deleted
        inbox.insertIgnore(
                new NotificationRecord("ntf-expired", "ke", "tenant-1", "alice", NotificationEventType.REPORT_READY,
                        "sch-1", "sq-1", "r0", "Exp", "Msg", null, NOW.minusSeconds(100), NOW.minusSeconds(1)));
        for (int i = 1; i <= 21; i++) {
            inbox.insertIgnore(new NotificationRecord("ntf-" + i, "k-" + i, "tenant-1", "alice",
                    NotificationEventType.REPORT_READY, "sch-1", "sq-1", "r" + i, String.valueOf(i), "Msg", null,
                    NOW.minusSeconds(50 - i), NOW.plusSeconds(3600)));
        }

        deliveries.insertIgnore(new NotificationDeliveryRecord("ndl-old-sent", "ko", "email", "tenant-1", "alice",
                "a@b.com", NotificationEventType.REPORT_READY, "sch-1", "r0", "{}", DeliveryStatus.SENT, 1, 5,
                NOW.minus(Duration.ofDays(20)), null, NOW.minus(Duration.ofDays(20)), null, null,
                NOW.minus(Duration.ofDays(20)), NOW.minus(Duration.ofDays(15))));
        deliveries.insertIgnore(new NotificationDeliveryRecord("ndl-fresh-sent", "kf", "email", "tenant-1", "alice",
                "a@b.com", NotificationEventType.REPORT_READY, "sch-1", "r1", "{}", DeliveryStatus.SENT, 1, 5,
                NOW.minus(Duration.ofDays(1)), null, NOW.minus(Duration.ofDays(1)), null, null,
                NOW.minus(Duration.ofDays(1)), NOW.minus(Duration.ofDays(1))));

        service.sweep(NOW);

        List<NotificationRecord> remaining = inbox.list("tenant-1", "alice", false, 0, 50, NOW);
        assertThat(remaining).hasSize(20);
        assertThat(remaining.get(0).notificationId()).isEqualTo("ntf-21");
        assertThat(remaining.get(19).notificationId()).isEqualTo("ntf-2");
        assertThat(deliveries.findById("ndl-old-sent")).isEmpty();
        assertThat(deliveries.findById("ndl-fresh-sent")).isPresent();
    }

    @Test
    void inAppAlwaysRecordsAllEventsRegardlessOfEmailOrEventFilter() {
        ScheduleNotificationSettings noEmailEmptyEvents = new ScheduleNotificationSettings(false, "", null, null);
        service.onScheduleEvent(noEmailEmptyEvents,
                new ScheduleNotificationEvent("sched-ready:r1", NotificationEventType.REPORT_READY, "tenant-1", "alice",
                        "sch-1", "sq-1", "Daily", "Orders", "r1", ReportFormat.CSV, 10L, 200L, "UTC", NOW,
                        NOW.plusSeconds(3600), null, null, null, "en"));

        ScheduleNotificationSettings failedEmailOnly = new ScheduleNotificationSettings(true, "FAILED",
                "alice@company.com", "en");
        service.onScheduleEvent(failedEmailOnly,
                new ScheduleNotificationEvent("sched-ready:r2", NotificationEventType.REPORT_READY, "tenant-1", "alice",
                        "sch-2", "sq-1", "Weekly", "Orders", "r2", ReportFormat.CSV, 10L, 200L, "UTC", NOW,
                        NOW.plusSeconds(3600), null, null, null, "en"));
        service.onScheduleEvent(failedEmailOnly,
                new ScheduleNotificationEvent("sched-failed:r3", NotificationEventType.REPORT_FAILED, "tenant-1",
                        "alice", "sch-2", "sq-1", "Weekly", "Orders", "r3", ReportFormat.CSV, null, null, "UTC", NOW,
                        null, "QUERY_FAILED", "Timed out", null, "en"));

        assertThat(inbox.count("tenant-1", "alice", false, NOW)).isEqualTo(3);
        List<NotificationDeliveryRecord> due = deliveries.findDueCandidates(NOW.plusSeconds(1), 10);
        assertThat(due).hasSize(1);
        assertThat(due.get(0).eventType()).isEqualTo(NotificationEventType.REPORT_FAILED);
    }
}
