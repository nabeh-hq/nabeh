package io.github.nabehhq.nabeh.notification;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportMetadata;
import io.github.nabehhq.nabeh.api.ReportOrigin;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.api.SavedQuery;
import io.github.nabehhq.nabeh.api.ScheduleKind;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.notification.repository.InMemoryNotificationDeliveryRepository;
import io.github.nabehhq.nabeh.notification.repository.InMemoryNotificationRepository;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord;
import io.github.nabehhq.nabeh.notification.repository.NotificationRecord;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.report.ReportGenerationService;
import io.github.nabehhq.nabeh.report.repository.InMemoryReportMetadataRepository;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;
import io.github.nabehhq.nabeh.savedquery.SavedQueryService;
import io.github.nabehhq.nabeh.savedquery.repository.InMemorySavedQueryRepository;
import io.github.nabehhq.nabeh.savedquery.repository.InMemoryScheduleRepository;
import io.github.nabehhq.nabeh.savedquery.repository.SavedQueryRecord;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRows;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleCompiler;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleService;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ScheduleServiceNotificationTest {

    private static final Instant NOW = Instant.parse("2026-12-10T06:00:00Z");

    private final InMemorySavedQueryRepository savedQueries = new InMemorySavedQueryRepository();
    private final InMemoryNotificationRepository inbox = new InMemoryNotificationRepository();
    private final InMemoryNotificationDeliveryRepository deliveries = new InMemoryNotificationDeliveryRepository();
    private final InMemoryScheduleRepository schedules = new InMemoryScheduleRepository(savedQueries,
            providerOf(deliveries));
    private final InMemoryReportMetadataRepository reports = new InMemoryReportMetadataRepository();
    private final SqlPlanner planner = mock(SqlPlanner.class);
    private final ReportGenerationService generation = mock(ReportGenerationService.class);
    private final NabehCallerResolver callers = req -> new CallerScope("alice", "tenant-1");
    private final NabehProperties properties = new NabehProperties();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AtomicReference<Optional<String>> creatorEmail = new AtomicReference<>(Optional.of("alice@corp.com"));
    private NotificationService notificationService;
    private ScheduleService scheduleService;

    @BeforeEach
    void setUp() {
        properties.getReport().setEnabled(true);
        properties.getReport().getSchedule().setFailurePauseThreshold(2);
        properties.getNotification().setEnabled(true);
        properties.getNotification().getEmail().setEnabled(true);
        when(generation.capabilities()).thenReturn(
                new ReportGenerationService.Capabilities(true, List.of("csv", "xlsx"), 1000, 1_000_000, false, true));

        notificationService = new NotificationService(inbox, deliveries, (req, caller) -> creatorEmail.get(), callers,
                properties, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC), meters, true, null);
        scheduleService = new ScheduleService(schedules, savedQueries, reports, generation, planner,
                new ScheduleCompiler(), properties, callers, meters, ObservationRegistry.NOOP,
                providerOf(notificationService));

        savedQueries.save(
                new SavedQueryRecord(new SavedQuery("sq-1", "tenant-1", "alice", "Orders", "SELECT id FROM orders",
                        ReportFormat.CSV, NOW, NOW, NOW, null, null, null, null, null, null, false), "h1"));
    }

    @Test
    void readyForOnceAndRecurringEmitsIdempotentInAppAndEmailNotifications() {
        ScheduleRows.StoredSchedule once = new ScheduleRows.StoredSchedule("sch-once", "sq-1", "tenant-1", "alice",
                "One-shot", ReportFormat.CSV, ScheduleKind.ONCE, null, NOW.plusSeconds(60), "k1", "UTC", true,
                NOW.plusSeconds(60), 0, null, null, null, null, NOW, NOW, true, "READY,FAILED,PAUSED", "alice@corp.com",
                null);
        schedules.insert(once);
        schedules.insertRun(new ScheduleRows.ScheduleRunRow("sr-once", "sch-once", "sq-1", "tenant-1", "alice", NOW,
                NOW, "ADMITTED", "rep-once", null, null));
        reports.save(new ReportRecord(new ReportMetadata("rep-once", "tenant-1", "alice", "Orders", ReportFormat.CSV,
                ReportStatus.READY, ReportStage.DONE, 50, 1024, 50, NOW, NOW, NOW.plusSeconds(86400), null, null,
                "sq-1", ReportOrigin.SCHEDULE), "k", null, "UTC", null));

        scheduleService.onTerminal("sq-1", "rep-once", ReportOrigin.SCHEDULE, ReportStatus.READY, null);
        // Duplicate callback is idempotent
        scheduleService.onTerminal("sq-1", "rep-once", ReportOrigin.SCHEDULE, ReportStatus.READY, null);

        List<NotificationRecord> items = inbox.list("tenant-1", "alice", false, 0, 10, NOW);
        assertThat(items).hasSize(1);
        assertThat(items.get(0).eventType()).isEqualTo(NotificationEventType.REPORT_READY);
        assertThat(items.get(0).reportId()).isEqualTo("rep-once");

        List<NotificationDeliveryRecord> due = deliveries.findDueCandidates(NOW.plusSeconds(1), 10);
        assertThat(due).hasSize(1);
        assertThat(due.get(0).recipient()).isEqualTo("alice@corp.com");
    }

    @Test
    void pauseCollapsesToSingleNotificationAndSameSecondRePauseCreatesDistinctKeys() {
        ScheduleRows.StoredSchedule once = new ScheduleRows.StoredSchedule("sch-once-rej", "sq-1", "tenant-1", "alice",
                "Once Reject", ReportFormat.CSV, ScheduleKind.ONCE, null, NOW.minusSeconds(10), "ko", "UTC", true,
                NOW.minusSeconds(10), 0, null, null, null, null, NOW, NOW, true, "READY,FAILED,PAUSED",
                "alice@corp.com", null);
        schedules.insert(once);
        doThrow(new GuardRejectedException("QUERY_REJECTED", "Rejected",
                List.of(new SqlViolation("BAD_SQL", "Rejected", null)))).when(planner).validate(any(), any(), any());

        // ONCE + QUERY_REJECTED auto-pauses -> emits ONLY SCHEDULE_PAUSED (not REPORT_FAILED + SCHEDULE_PAUSED)
        scheduleService.tick(NOW);

        List<NotificationRecord> afterOnce = inbox.list("tenant-1", "alice", false, 0, 10, NOW);
        assertThat(afterOnce).hasSize(1);
        assertThat(afterOnce.get(0).eventType()).isEqualTo(NotificationEventType.SCHEDULE_PAUSED);

        // If PAUSED is unchecked while FAILED is checked, In-App still records SCHEDULE_PAUSED while Email falls back
        // to REPORT_FAILED
        ScheduleRows.StoredSchedule onlyFailed = new ScheduleRows.StoredSchedule("sch-fail-only", "sq-1", "tenant-1",
                "alice", "Fail Only", ReportFormat.CSV, ScheduleKind.ONCE, null, NOW.minusSeconds(10), "kf", "UTC",
                true, NOW.minusSeconds(10), 0, null, null, null, null, NOW, NOW, true, "FAILED", "alice@corp.com",
                null);
        schedules.insert(onlyFailed);
        scheduleService.tick(NOW);

        List<NotificationRecord> all = inbox.list("tenant-1", "alice", false, 0, 10, NOW);
        assertThat(all).hasSize(2);
        assertThat(
                all.stream().filter(n -> "sch-fail-only".equals(n.scheduleId())).findFirst().orElseThrow().eventType())
                        .isEqualTo(NotificationEventType.SCHEDULE_PAUSED);
        List<NotificationDeliveryRecord> due = deliveries.findDueCandidates(NOW.plusSeconds(1), 10);
        assertThat(
                due.stream().filter(d -> "sch-fail-only".equals(d.scheduleId())).findFirst().orElseThrow().eventType())
                        .isEqualTo(NotificationEventType.REPORT_FAILED);

        // Resume-then-pause in the exact same instant (NOW) produces a distinct notification via runId
        schedules.replace(new ScheduleRows.StoredSchedule("sch-once-rej", "sq-1", "tenant-1", "alice", "Once Reject",
                ReportFormat.CSV, ScheduleKind.ONCE, null, NOW.minusSeconds(1), "ko", "UTC", true, NOW.minusSeconds(1),
                0, null, null, null, null, NOW, NOW, true, "READY,FAILED,PAUSED", "alice@corp.com", null));
        scheduleService.tick(NOW);
        assertThat(inbox.list("tenant-1", "alice", false, 0, 10, NOW).stream()
                .filter(n -> "sch-once-rej".equals(n.scheduleId())).count()).isEqualTo(2);
    }

    @Test
    void skipsManualRunsAndQuestionExportsNeverNotifyAndSavedQueryDeleteCancelsPendingOutbox() {
        // Manual runNow never notifies
        when(generation.admitSavedQuery(any(), any(), any(), any(), any(), any()))
                .thenReturn(new ReportRecord(new ReportMetadata("rep-manual", "tenant-1", "alice", "Orders",
                        ReportFormat.CSV, ReportStatus.READY, ReportStage.DONE, 5, 100, 5, NOW, NOW,
                        NOW.plusSeconds(3600), null, null, "sq-1", ReportOrigin.SAVED), "k", null, "UTC", null));
        ScheduleRows.StoredSchedule s = scheduleService.create("sq-1",
                new ScheduleService.Write("Daily", true, "csv", "RECURRING", "UTC", "DAILY", "08:00", null, null, null,
                        null, new ScheduleService.NotificationsWrite(true, List.of("READY", "FAILED", "PAUSED"), null)),
                new MockHttpServletRequest());
        scheduleService.runNow(s.scheduleId(), new MockHttpServletRequest());
        scheduleService.onTerminal("sq-1", "rep-manual", ReportOrigin.SAVED, ReportStatus.READY, null);
        scheduleService.onTerminal("sq-1", "rep-q", ReportOrigin.QUESTION, ReportStatus.READY, null);
        assertThat(inbox.list("tenant-1", "alice", false, 0, 10, NOW)).isEmpty();

        // Pending outbox cancelled when parent saved query deleted, inbox preserved
        deliveries.insertIgnore(new NotificationDeliveryRecord("ndl-pending", "k-p", "email", "tenant-1", "alice",
                "alice@corp.com", NotificationEventType.REPORT_READY, s.scheduleId(), "rep-1", "{}",
                NotificationDeliveryRecord.DeliveryStatus.PENDING, 0, 5, NOW, null, null, null, null, NOW, NOW));
        inbox.insertIgnore(new NotificationRecord("ntf-keep", "k-keep", "tenant-1", "alice",
                NotificationEventType.REPORT_READY, s.scheduleId(), "sq-1", "rep-1", "Keep", "Still downloadable", null,
                NOW, NOW.plusSeconds(3600)));

        SavedQueryService favService = new SavedQueryService(savedQueries, planner, generation, properties, callers,
                mock(SemanticModel.class), schedules);
        favService.delete("sq-1", new MockHttpServletRequest());

        assertThat(deliveries.findById("ndl-pending")).isEmpty();
        assertThat(inbox.list("tenant-1", "alice", false, 0, 10, NOW)).hasSize(1);
    }

    @Test
    void nameOnlyPatchPreservesStoredEmailWhenResolverReturnsEmptyButTurningEmailOnFails() {
        ScheduleRows.StoredSchedule created = scheduleService.create("sq-1",
                new ScheduleService.Write("Daily", true, "csv", "RECURRING", "UTC", "DAILY", "08:00", null, null, null,
                        null, new ScheduleService.NotificationsWrite(true, List.of("READY", "FAILED"), null)),
                new MockHttpServletRequest());
        assertThat(created.notifyEmailEnabled()).isTrue();
        assertThat(created.notifyEmailAddress()).isEqualTo("alice@corp.com");

        // Next caller session has no resolved email (e.g., IdP omits email or localUser.email is blank)
        creatorEmail.set(Optional.empty());

        ScheduleRows.StoredSchedule renamed = scheduleService.patch(created.scheduleId(),
                new ScheduleService.Write("Daily Renamed", null, null, null, null, null, null, null, null, null, null,
                        null),
                new MockHttpServletRequest());
        assertThat(renamed.name()).isEqualTo("Daily Renamed");
        assertThat(renamed.notifyEmailEnabled()).isTrue();
        assertThat(renamed.notifyEmailAddress()).isEqualTo("alice@corp.com");

        // Turning email on when none was stored and resolver returns empty must still fail
        ScheduleRows.StoredSchedule emailOff = scheduleService.create("sq-1",
                new ScheduleService.Write("InApp Only", true, "csv", "RECURRING", "UTC", "DAILY", "09:00", null, null,
                        null, null, new ScheduleService.NotificationsWrite(false, List.of("READY"), null)),
                new MockHttpServletRequest());
        assertThatThrownBy(() -> scheduleService.patch(emailOff.scheduleId(),
                new ScheduleService.Write(null, null, null, null, null, null, null, null, null, null, null,
                        new ScheduleService.NotificationsWrite(true, null, null)),
                new MockHttpServletRequest())).isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NOTIFICATION_EMAIL"));
    }

    @Test
    void fallbackWithoutNotificationServiceEnforcesValidationAndCustomRecipientGate() {
        ScheduleService fallbackService = new ScheduleService(schedules, savedQueries, reports, generation, planner,
                new ScheduleCompiler(), properties, callers, meters, ObservationRegistry.NOOP, null);

        // Custom recipient disabled -> client email rejected
        assertThatThrownBy(() -> fallbackService.create("sq-1",
                new ScheduleService.Write("Custom", true, "csv", "RECURRING", "UTC", "DAILY", "07:00", null, null, null,
                        null, new ScheduleService.NotificationsWrite(true, null, "evil@corp.com")),
                new MockHttpServletRequest())).isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("CUSTOM_RECIPIENT_NOT_ALLOWED"));

        // Enabling email with no creator email available fails cleanly
        assertThatThrownBy(() -> fallbackService.create("sq-1",
                new ScheduleService.Write("NoEmail", true, "csv", "RECURRING", "UTC", "DAILY", "07:00", null, null,
                        null, null, new ScheduleService.NotificationsWrite(true, null, null)),
                new MockHttpServletRequest())).isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NOTIFICATION_EMAIL"));

        // Invalid event token rejected even when NotificationService bean is absent
        assertThatThrownBy(() -> fallbackService.create("sq-1",
                new ScheduleService.Write("BadEvent", true, "csv", "RECURRING", "UTC", "DAILY", "07:00", null, null,
                        null, null, new ScheduleService.NotificationsWrite(false, List.of("NOPE"), null)),
                new MockHttpServletRequest())).isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NOTIFICATION_EVENT"));

        // Custom recipient + domain allowlist enforced in fallback too
        properties.getNotification().getEmail().setAllowCustomRecipient(true);
        properties.getNotification().getEmail().setAllowedDomains(List.of("corp.com"));
        assertThatThrownBy(() -> fallbackService.create("sq-1",
                new ScheduleService.Write("BadDomain", true, "csv", "RECURRING", "UTC", "DAILY", "07:00", null, null,
                        null, null, new ScheduleService.NotificationsWrite(true, List.of("READY"), "ops@other.org")),
                new MockHttpServletRequest())).isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NOTIFICATION_EMAIL"));

        assertThatThrownBy(() -> fallbackService.create("sq-1",
                new ScheduleService.Write("Crlf", true, "csv", "RECURRING", "UTC", "DAILY", "07:00", null, null, null,
                        null,
                        new ScheduleService.NotificationsWrite(true, List.of("READY"), "ops@corp.com\r\nBcc: x@y.com")),
                new MockHttpServletRequest())).isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NOTIFICATION_EMAIL"));

        ScheduleRows.StoredSchedule created = fallbackService.create("sq-1",
                new ScheduleService.Write("ValidFallback", true, "csv", "RECURRING", "UTC", "DAILY", "07:00", null,
                        null, null, null,
                        new ScheduleService.NotificationsWrite(true, List.of("READY"), "ops@corp.com")),
                new MockHttpServletRequest());
        assertThat(created.notifyEmailAddress()).isEqualTo("ops@corp.com");
    }

    @Test
    void emailDisabledScheduleWithEmptyEventsStillNotifiesInApp() {
        ScheduleRows.StoredSchedule noEmail = scheduleService.create("sq-1",
                new ScheduleService.Write("Quiet Email", true, "csv", "RECURRING", "UTC", "DAILY", "06:00", null, null,
                        null, null, new ScheduleService.NotificationsWrite(false, List.of(), null)),
                new MockHttpServletRequest());
        schedules.insertRun(new ScheduleRows.ScheduleRunRow("sr-quiet", noEmail.scheduleId(), "sq-1", "tenant-1",
                "alice", NOW, NOW, "ADMITTED", "rep-quiet", null, null));
        reports.save(new ReportRecord(new ReportMetadata("rep-quiet", "tenant-1", "alice", "Orders", ReportFormat.CSV,
                ReportStatus.READY, ReportStage.DONE, 12, 512, 20, NOW, NOW, NOW.plusSeconds(3600), null, null, "sq-1",
                ReportOrigin.SCHEDULE), "k", null, "UTC", null));

        scheduleService.onTerminal("sq-1", "rep-quiet", ReportOrigin.SCHEDULE, ReportStatus.READY, null);

        List<NotificationRecord> items = inbox.list("tenant-1", "alice", false, 0, 10, NOW);
        assertThat(items).hasSize(1);
        assertThat(items.get(0).eventType()).isEqualTo(NotificationEventType.REPORT_READY);
        assertThat(deliveries.findDueCandidates(NOW.plusSeconds(1), 10)).isEmpty();
    }

    @Test
    void invalidCronPauseRespectsEmailSubscriptionWhileStillRecordingInApp() {
        ScheduleRows.StoredSchedule badCronReadyOnly = new ScheduleRows.StoredSchedule("sch-bad-cron", "sq-1",
                "tenant-1", "alice", "Bad Cron", ReportFormat.CSV, ScheduleKind.RECURRING, "not a cron", null, "k-bad",
                "UTC", true, NOW.minusSeconds(10), 0, null, null, null, null, NOW, NOW, true, "READY", "alice@corp.com",
                null);
        schedules.insert(badCronReadyOnly);

        scheduleService.tick(NOW);

        List<NotificationRecord> items = inbox.list("tenant-1", "alice", false, 0, 10, NOW);
        assertThat(items).hasSize(1);
        assertThat(items.get(0).eventType()).isEqualTo(NotificationEventType.SCHEDULE_PAUSED);
        assertThat(deliveries.findDueCandidates(NOW.plusSeconds(1), 10)).isEmpty();
    }

    private static <T> ObjectProvider<T> providerOf(T instance) {
        return new ObjectProvider<>() {
            @Override
            public T getObject() {
                return instance;
            }

            @Override
            public T getIfAvailable() {
                return instance;
            }

            @Override
            public T getIfUnique() {
                return instance;
            }
        };
    }
}
