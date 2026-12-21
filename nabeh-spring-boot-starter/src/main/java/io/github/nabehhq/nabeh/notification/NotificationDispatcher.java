package io.github.nabehhq.nabeh.notification;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.nabehhq.nabeh.notification.NotificationChannel.DeliveryResult;
import io.github.nabehhq.nabeh.notification.NotificationChannel.Status;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord.DeliveryStatus;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRepository;
import io.github.nabehhq.nabeh.observe.NabehObservationKeys;
import io.github.nabehhq.nabeh.observe.NabehObservations;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import tools.jackson.databind.ObjectMapper;

/**
 * Polls {@code nabeh_notification_deliveries} off-thread, claims due rows atomically with a 2-minute lease, dispatches
 * through registered {@link NotificationChannel}s, applies bounded retry backoffs, and maintains the
 * {@code nabeh.notification.dead} gauge (§6.3, §11.2).
 */
public class NotificationDispatcher {

    private static final Logger log = LoggerFactory.getLogger(NotificationDispatcher.class);
    private static final int BATCH_SIZE = 20;
    private static final Duration LEASE_DURATION = Duration.ofMinutes(2);
    private static final int MAX_ERROR_MESSAGE = 1000;

    private final NotificationDeliveryRepository deliveryRepository;
    private final Map<String, NotificationChannel> channels;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final @Nullable MeterRegistry meterRegistry;
    private final ObservationRegistry observationRegistry;
    private final AtomicLong deadCount = new AtomicLong();

    public NotificationDispatcher(NotificationDeliveryRepository deliveryRepository,
            List<NotificationChannel> channelList, ObjectMapper objectMapper, Clock clock,
            @Nullable MeterRegistry meterRegistry, @Nullable ObservationRegistry observationRegistry) {
        this.deliveryRepository = Objects.requireNonNull(deliveryRepository, "deliveryRepository must not be null");
        Map<String, NotificationChannel> byId = new LinkedHashMap<>();
        if (channelList != null) {
            for (NotificationChannel channel : channelList) {
                if (channel != null) {
                    byId.put(channel.channelId(), channel);
                }
            }
        }
        this.channels = Map.copyOf(byId);
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.meterRegistry = meterRegistry;
        this.observationRegistry = NabehObservations.registry(observationRegistry);
        if (meterRegistry != null) {
            Gauge.builder("nabeh.notification.dead", deadCount, AtomicLong::doubleValue)
                    .description("Current count of DEAD notification deliveries in the outbox").register(meterRegistry);
        }
        refreshDeadGauge();
    }

    public void dispatchCycle() {
        dispatchCycle(clock.instant());
    }

    public void dispatchCycle(Instant now) {
        try {
            List<NotificationDeliveryRecord> candidates = deliveryRepository.findDueCandidates(now, BATCH_SIZE);
            for (NotificationDeliveryRecord candidate : candidates) {
                try {
                    processCandidate(candidate, now);
                } catch (RuntimeException e) {
                    log.warn("Failed to process notification delivery: deliveryId={}, scheduleId={}, error={} ({})",
                            candidate.deliveryId(), candidate.scheduleId(), e.getClass().getSimpleName(),
                            e.getMessage());
                }
            }
        } finally {
            refreshDeadGauge();
        }
    }

    public void refreshDeadGauge() {
        try {
            deadCount.set(deliveryRepository.countDead());
        } catch (RuntimeException e) {
            log.warn("Failed to refresh nabeh.notification.dead gauge ({}): {}", e.getClass().getSimpleName(),
                    e.getMessage());
        }
    }

    private void processCandidate(NotificationDeliveryRecord candidate, Instant now) {
        if (candidate.status() == DeliveryStatus.SENDING && candidate.attempts() >= candidate.maxAttempts()) {
            if (deliveryRepository.markLeaseExhaustedDead(candidate.deliveryId(), now)) {
                countDispatch(candidate.channelId(), candidate.eventType(), "dead");
                log.warn(
                        "Notification delivery transitioned to DEAD after lease exhaustion: deliveryId={}, scheduleId={}, errorCode=LEASE_EXHAUSTED",
                        candidate.deliveryId(), candidate.scheduleId());
            }
            return;
        }

        if (!deliveryRepository.claimForSending(candidate.deliveryId(), now, now.plus(LEASE_DURATION))) {
            countDispatch(candidate.channelId(), candidate.eventType(), "lost_claim");
            return;
        }

        int currentAttempt = candidate.attempts() + 1;
        NotificationChannel channel = channels.get(candidate.channelId());
        if (channel == null) {
            deliveryRepository.markDead(candidate.deliveryId(), "CHANNEL_UNAVAILABLE",
                    "Notification channel is not available", now);
            countDispatch(candidate.channelId(), candidate.eventType(), "dead");
            log.warn(
                    "Notification delivery moved to DEAD (channel unavailable): deliveryId={}, scheduleId={}, channel={}",
                    candidate.deliveryId(), candidate.scheduleId(), candidate.channelId());
            return;
        }

        ScheduleNotificationEvent event;
        try {
            event = objectMapper.readValue(candidate.payloadJson(), ScheduleNotificationEvent.class);
        } catch (RuntimeException e) {
            deliveryRepository.markDead(candidate.deliveryId(), "INVALID_PAYLOAD",
                    "Stored notification payload could not be parsed", now);
            countDispatch(candidate.channelId(), candidate.eventType(), "dead");
            log.warn("Notification delivery moved to DEAD (invalid payload): deliveryId={}, scheduleId={}",
                    candidate.deliveryId(), candidate.scheduleId());
            return;
        }

        Observation observation = Observation.createNotStarted(NabehObservationKeys.NOTIFICATION, observationRegistry)
                .lowCardinalityKeyValue("channel", candidate.channelId())
                .lowCardinalityKeyValue("eventType", candidate.eventType().name()).start();
        Timer.Sample timerSample = meterRegistry == null ? null : Timer.start(meterRegistry);

        try (Observation.Scope ignored = observation.openScope()) {
            DeliveryResult result;
            try {
                result = channel.send(candidate.recipient(), event);
            } catch (RuntimeException e) {
                result = DeliveryResult.retryable("CHANNEL_EXCEPTION",
                        "Notification channel threw an unexpected error");
            }

            if (result.status() == Status.SENT) {
                deliveryRepository.markSent(candidate.deliveryId(), now);
                observation.lowCardinalityKeyValue("outcome", "sent");
                countDispatch(candidate.channelId(), candidate.eventType(), "sent");
            } else if (result.status() == Status.PERMANENT_FAILURE || currentAttempt >= candidate.maxAttempts()) {
                String errorCode = result.errorCode() != null ? result.errorCode() : "DELIVERY_FAILED";
                String errorMessage = sanitizeError(result.errorMessage());
                deliveryRepository.markDead(candidate.deliveryId(), errorCode, errorMessage, now);
                observation.lowCardinalityKeyValue("outcome", "dead");
                observation.lowCardinalityKeyValue("error", errorCode);
                countDispatch(candidate.channelId(), candidate.eventType(), "dead");
                log.warn("Notification delivery moved to DEAD: deliveryId={}, scheduleId={}, attempts={}, errorCode={}",
                        candidate.deliveryId(), candidate.scheduleId(), currentAttempt, errorCode);
            } else {
                String errorCode = result.errorCode() != null ? result.errorCode() : "RETRYABLE_ERROR";
                String errorMessage = sanitizeError(result.errorMessage());
                Instant nextAttemptAt = now.plus(backoffForAttempt(currentAttempt));
                deliveryRepository.markRetry(candidate.deliveryId(), nextAttemptAt, errorCode, errorMessage, now);
                observation.lowCardinalityKeyValue("outcome", "retry");
                observation.lowCardinalityKeyValue("error", errorCode);
                countDispatch(candidate.channelId(), candidate.eventType(), "retry");
                log.warn(
                        "Notification delivery scheduled for retry: deliveryId={}, scheduleId={}, attempt={}/{}, errorCode={}",
                        candidate.deliveryId(), candidate.scheduleId(), currentAttempt, candidate.maxAttempts(),
                        errorCode);
            }
        } catch (RuntimeException e) {
            observation.lowCardinalityKeyValue("outcome", "error");
            observation.error(e);
            throw e;
        } finally {
            if (timerSample != null && meterRegistry != null) {
                timerSample.stop(
                        meterRegistry.timer("nabeh.notification.dispatch.duration", "channel", candidate.channelId()));
            }
            observation.stop();
        }
    }

    public static Duration backoffForAttempt(int attempt) {
        return switch (attempt) {
            case 1 -> Duration.ofMinutes(1);
            case 2 -> Duration.ofMinutes(5);
            case 3 -> Duration.ofMinutes(15);
            default -> Duration.ofHours(1);
        };
    }

    private void countDispatch(String channelId, NotificationEventType eventType, String outcome) {
        if (meterRegistry == null) {
            return;
        }
        meterRegistry.counter("nabeh.notification.dispatch", "channel", channelId, "eventType", eventType.name(),
                "outcome", outcome).increment();
    }

    private static @Nullable String sanitizeError(@Nullable String message) {
        if (message == null || message.isBlank()) {
            return null;
        }
        String cleaned = message.replace('\r', ' ').replace('\n', ' ').trim();
        return cleaned.length() > MAX_ERROR_MESSAGE ? cleaned.substring(0, MAX_ERROR_MESSAGE) : cleaned;
    }
}
