package io.github.nabehhq.nabeh.notification;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.notification.NotificationChannel.DeliveryResult;
import io.github.nabehhq.nabeh.notification.repository.InMemoryNotificationDeliveryRepository;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord.DeliveryStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class NotificationDispatcherTest {

    private static final Instant T0 = Instant.parse("2026-12-10T06:00:00Z");

    private final InMemoryNotificationDeliveryRepository deliveries = new InMemoryNotificationDeliveryRepository();
    private final NotificationChannel channel = mock(NotificationChannel.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private NotificationDispatcher dispatcher;
    private String payloadJson;

    @BeforeEach
    void setUp() {
        when(channel.channelId()).thenReturn("email");
        dispatcher = new NotificationDispatcher(deliveries, List.of(channel), objectMapper,
                Clock.fixed(T0, ZoneOffset.UTC), meters, ObservationRegistry.NOOP);
        ScheduleNotificationEvent event = new ScheduleNotificationEvent("sched-ready:rep-1",
                NotificationEventType.REPORT_READY, "t1", "alice", "sch-1", "sq-1", "Daily", "Orders", "rep-1",
                ReportFormat.CSV, 10L, 128L, "UTC", T0, T0.plusSeconds(3600), null, null, null, "en");
        payloadJson = objectMapper.writeValueAsString(event);
    }

    @Test
    void claimsIncrementsAttemptsAndTransitionsToSent() {
        deliveries.insertIgnore(delivery("ndl-1", DeliveryStatus.PENDING, 0, 5, T0, null));
        when(channel.send(eq("alice@company.com"), any())).thenReturn(DeliveryResult.sent());

        dispatcher.dispatchCycle(T0);

        NotificationDeliveryRecord saved = deliveries.findById("ndl-1").orElseThrow();
        assertThat(saved.status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(saved.attempts()).isEqualTo(1);
        assertThat(saved.sentAt()).isEqualTo(T0);
        assertThat(saved.lockedUntil()).isNull();
        assertThat(meters.counter("nabeh.notification.dispatch", "channel", "email", "eventType", "REPORT_READY",
                "outcome", "sent").count()).isEqualTo(1.0);
        assertThat(meters.get("nabeh.notification.dead").gauge().value()).isZero();
    }

    @Test
    void appliesFixedBackoffOnRetryableFailureAndTransitionsToDeadAtMaxAttempts() {
        deliveries.insertIgnore(delivery("ndl-1", DeliveryStatus.PENDING, 0, 5, T0, null));
        when(channel.send(any(), any())).thenReturn(DeliveryResult.retryable("SMTP_552", "Mailbox full"));

        // Attempt 1 -> +1m
        dispatcher.dispatchCycle(T0);
        NotificationDeliveryRecord after1 = deliveries.findById("ndl-1").orElseThrow();
        assertThat(after1.status()).isEqualTo(DeliveryStatus.PENDING);
        assertThat(after1.attempts()).isEqualTo(1);
        assertThat(after1.nextAttemptAt()).isEqualTo(T0.plus(Duration.ofMinutes(1)));

        // Attempt 2 -> +5m
        Instant t1 = after1.nextAttemptAt();
        dispatcher.dispatchCycle(t1);
        NotificationDeliveryRecord after2 = deliveries.findById("ndl-1").orElseThrow();
        assertThat(after2.attempts()).isEqualTo(2);
        assertThat(after2.nextAttemptAt()).isEqualTo(t1.plus(Duration.ofMinutes(5)));

        // Attempt 3 -> +15m
        Instant t2 = after2.nextAttemptAt();
        dispatcher.dispatchCycle(t2);
        NotificationDeliveryRecord after3 = deliveries.findById("ndl-1").orElseThrow();
        assertThat(after3.attempts()).isEqualTo(3);
        assertThat(after3.nextAttemptAt()).isEqualTo(t2.plus(Duration.ofMinutes(15)));

        // Attempt 4 -> +1h
        Instant t3 = after3.nextAttemptAt();
        dispatcher.dispatchCycle(t3);
        NotificationDeliveryRecord after4 = deliveries.findById("ndl-1").orElseThrow();
        assertThat(after4.attempts()).isEqualTo(4);
        assertThat(after4.nextAttemptAt()).isEqualTo(t3.plus(Duration.ofHours(1)));

        // Attempt 5 (max_attempts) -> DEAD
        Instant t4 = after4.nextAttemptAt();
        dispatcher.dispatchCycle(t4);
        NotificationDeliveryRecord after5 = deliveries.findById("ndl-1").orElseThrow();
        assertThat(after5.status()).isEqualTo(DeliveryStatus.DEAD);
        assertThat(after5.attempts()).isEqualTo(5);
        assertThat(after5.lastErrorCode()).isEqualTo("SMTP_552");
        assertThat(meters.get("nabeh.notification.dead").gauge().value()).isEqualTo(1.0);
    }

    @Test
    void movesPermanentFailureDirectlyToDead() {
        deliveries.insertIgnore(delivery("ndl-perm", DeliveryStatus.PENDING, 0, 5, T0, null));
        when(channel.send(any(), any())).thenReturn(DeliveryResult.permanent("SMTP_550", "User unknown"));

        dispatcher.dispatchCycle(T0);

        NotificationDeliveryRecord after = deliveries.findById("ndl-perm").orElseThrow();
        assertThat(after.status()).isEqualTo(DeliveryStatus.DEAD);
        assertThat(after.attempts()).isEqualTo(1);
        assertThat(after.lastErrorCode()).isEqualTo("SMTP_550");
        assertThat(meters.get("nabeh.notification.dead").gauge().value()).isEqualTo(1.0);
    }

    @Test
    void reclaimsExpiredLeaseAndMarksExhaustedLeaseDead() {
        // Lease expired at T0 with attempts < max_attempts -> reclaims and sends
        deliveries.insertIgnore(delivery("ndl-reclaim", DeliveryStatus.SENDING, 2, 5, T0, T0.minusSeconds(1)));
        // Lease expired at T0 with attempts >= max_attempts -> DEAD with LEASE_EXHAUSTED
        deliveries.insertIgnore(delivery("ndl-exhausted", DeliveryStatus.SENDING, 5, 5, T0, T0.minusSeconds(1)));
        when(channel.send(any(), any())).thenReturn(DeliveryResult.sent());

        dispatcher.dispatchCycle(T0);

        NotificationDeliveryRecord reclaimed = deliveries.findById("ndl-reclaim").orElseThrow();
        assertThat(reclaimed.status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(reclaimed.attempts()).isEqualTo(3);

        NotificationDeliveryRecord exhausted = deliveries.findById("ndl-exhausted").orElseThrow();
        assertThat(exhausted.status()).isEqualTo(DeliveryStatus.DEAD);
        assertThat(exhausted.lastErrorCode()).isEqualTo("LEASE_EXHAUSTED");
        assertThat(meters.get("nabeh.notification.dead").gauge().value()).isEqualTo(1.0);
    }

    @Test
    void oneFailingCandidateDoesNotAbortRestOfBatchAndObservationOutcomeIsSetOnce() {
        InMemoryNotificationDeliveryRepository backing = new InMemoryNotificationDeliveryRepository();
        InMemoryNotificationDeliveryRepository spiedRepo = spy(backing);
        doThrow(new RuntimeException("Simulated DB write failure")).when(spiedRepo).markSent(eq("ndl-err"), any());

        List<String> startOutcomes = new ArrayList<>();
        List<List<String>> stopOutcomes = new ArrayList<>();
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return "nabeh.notification".equals(context.getName());
            }

            @Override
            public void onStart(Observation.Context context) {
                context.getLowCardinalityKeyValues().stream().filter(kv -> "outcome".equals(kv.getKey()))
                        .forEach(kv -> startOutcomes.add(kv.getValue()));
            }

            @Override
            public void onStop(Observation.Context context) {
                List<String> outcomes = context.getLowCardinalityKeyValues().stream()
                        .filter(kv -> "outcome".equals(kv.getKey())).map(kv -> kv.getValue()).toList();
                stopOutcomes.add(outcomes);
            }
        });

        NotificationDispatcher isolated = new NotificationDispatcher(spiedRepo, List.of(channel), objectMapper,
                Clock.fixed(T0, ZoneOffset.UTC), meters, registry);

        spiedRepo.insertIgnore(delivery("ndl-err", DeliveryStatus.PENDING, 0, 5, T0.minusSeconds(3), null));
        spiedRepo.insertIgnore(delivery("ndl-ok", DeliveryStatus.PENDING, 0, 5, T0.minusSeconds(2), null));
        spiedRepo.insertIgnore(delivery("ndl-retry", DeliveryStatus.PENDING, 0, 5, T0.minusSeconds(1), null));
        when(channel.send(any(), any())).thenReturn(DeliveryResult.sent(), DeliveryResult.sent(),
                DeliveryResult.retryable("SMTP_451", "Try later"));

        isolated.dispatchCycle(T0);

        assertThat(spiedRepo.findById("ndl-err").orElseThrow().status()).isEqualTo(DeliveryStatus.SENDING);
        assertThat(spiedRepo.findById("ndl-ok").orElseThrow().status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(spiedRepo.findById("ndl-retry").orElseThrow().status()).isEqualTo(DeliveryStatus.PENDING);

        assertThat(startOutcomes).isEmpty();
        assertThat(stopOutcomes).containsExactly(List.of("error"), List.of("sent"), List.of("retry"));
    }

    @Test
    void missingChannelAndInvalidPayloadMoveImmediatelyToDeadWithoutGettingStuck() {
        deliveries.insertIgnore(new NotificationDeliveryRecord("ndl-no-channel", "sched-ready:rep-nc", "webhook", "t1",
                "alice", "alice@company.com", NotificationEventType.REPORT_READY, "sch-1", "rep-nc", payloadJson,
                DeliveryStatus.PENDING, 0, 5, T0, null, null, null, null, T0, T0));
        // attempts = 4 with maxAttempts = 5: claim succeeds (attempt becomes 5) and markDead moves it to DEAD
        deliveries.insertIgnore(new NotificationDeliveryRecord("ndl-bad-json", "sched-ready:rep-bj", "email", "t1",
                "alice", "alice@company.com", NotificationEventType.REPORT_READY, "sch-1", "rep-bj", "{broken",
                DeliveryStatus.PENDING, 4, 5, T0, null, null, null, null, T0, T0));
        // Defense-in-depth: markLeaseExhaustedDead must refuse rows below maxAttempts
        deliveries.insertIgnore(delivery("ndl-under-cap", DeliveryStatus.SENDING, 2, 5, T0, T0.minusSeconds(1)));
        assertThat(deliveries.markLeaseExhaustedDead("ndl-under-cap", T0)).isFalse();

        when(channel.send(any(), any())).thenReturn(DeliveryResult.sent());
        dispatcher.dispatchCycle(T0);

        NotificationDeliveryRecord noChannel = deliveries.findById("ndl-no-channel").orElseThrow();
        assertThat(noChannel.status()).isEqualTo(DeliveryStatus.DEAD);
        assertThat(noChannel.attempts()).isEqualTo(1);
        assertThat(noChannel.lastErrorCode()).isEqualTo("CHANNEL_UNAVAILABLE");

        NotificationDeliveryRecord badJson = deliveries.findById("ndl-bad-json").orElseThrow();
        assertThat(badJson.status()).isEqualTo(DeliveryStatus.DEAD);
        assertThat(badJson.attempts()).isEqualTo(5);
        assertThat(badJson.lastErrorCode()).isEqualTo("INVALID_PAYLOAD");

        assertThat(deliveries.findById("ndl-under-cap").orElseThrow().status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(meters.get("nabeh.notification.dead").gauge().value()).isEqualTo(2.0);
    }

    private NotificationDeliveryRecord delivery(String id, DeliveryStatus status, int attempts, int maxAttempts,
            Instant nextAttemptAt, Instant lockedUntil) {
        return new NotificationDeliveryRecord(id, "sched-ready:rep-1-" + id, "email", "t1", "alice",
                "alice@company.com", NotificationEventType.REPORT_READY, "sch-1", "rep-1", payloadJson, status,
                attempts, maxAttempts, nextAttemptAt, lockedUntil, null, null, null, T0, T0);
    }
}
