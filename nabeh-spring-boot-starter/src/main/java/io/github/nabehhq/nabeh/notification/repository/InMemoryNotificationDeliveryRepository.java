package io.github.nabehhq.nabeh.notification.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.notification.NotificationEventType;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord.DeliveryStatus;

/**
 * Process-local in-memory implementation of {@link NotificationDeliveryRepository} matching JDBC parity (D13).
 */
public class InMemoryNotificationDeliveryRepository implements NotificationDeliveryRepository {

    private final ConcurrentHashMap<String, NotificationDeliveryRecord> byId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<IdempKey, String> idByEvent = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();

    private record IdempKey(String tenantId, String actorId, String eventKey, String channelId) {
    }

    @Override
    public boolean insertIgnore(NotificationDeliveryRecord record) {
        String tenant = tenant(record.tenantId());
        IdempKey key = new IdempKey(tenant, record.actorId(), record.eventKey(), record.channelId());
        synchronized (writeLock) {
            if (idByEvent.containsKey(key)) {
                return false;
            }
            NotificationDeliveryRecord normalized = new NotificationDeliveryRecord(record.deliveryId(),
                    record.eventKey(), record.channelId(), tenant, record.actorId(), record.recipient(),
                    record.eventType(), record.scheduleId(), record.reportId(), record.payloadJson(), record.status(),
                    record.attempts(), record.maxAttempts(), record.nextAttemptAt(), record.lockedUntil(),
                    record.sentAt(), record.lastErrorCode(), record.lastErrorMessage(), record.createdAt(),
                    record.updatedAt());
            byId.put(normalized.deliveryId(), normalized);
            idByEvent.put(key, normalized.deliveryId());
            return true;
        }
    }

    @Override
    public Optional<NotificationDeliveryRecord> findById(String deliveryId) {
        return Optional.ofNullable(byId.get(deliveryId));
    }

    @Override
    public int countForScheduleSince(@Nullable String tenantId, String scheduleId, NotificationEventType eventType,
            Instant since) {
        String normalizedTenant = tenant(tenantId);
        int count = 0;
        for (NotificationDeliveryRecord row : byId.values()) {
            if (normalizedTenant.equals(row.tenantId()) && scheduleId.equals(row.scheduleId())
                    && eventType == row.eventType() && !row.createdAt().isBefore(since)) {
                count++;
            }
        }
        return count;
    }

    @Override
    public List<NotificationDeliveryRecord> findDueCandidates(Instant now, int limit) {
        int effective = Math.max(1, Math.min(limit, 100));
        List<NotificationDeliveryRecord> due = new ArrayList<>();
        for (NotificationDeliveryRecord row : byId.values()) {
            boolean pendingDue = row.status() == DeliveryStatus.PENDING && !row.nextAttemptAt().isAfter(now);
            boolean leaseExpired = row.status() == DeliveryStatus.SENDING && row.lockedUntil() != null
                    && !row.lockedUntil().isAfter(now);
            if (pendingDue || leaseExpired) {
                due.add(row);
            }
        }
        due.sort(Comparator.comparing(NotificationDeliveryRecord::nextAttemptAt)
                .thenComparing(NotificationDeliveryRecord::deliveryId));
        if (due.size() > effective) {
            return List.copyOf(due.subList(0, effective));
        }
        return List.copyOf(due);
    }

    @Override
    public boolean claimForSending(String deliveryId, Instant now, Instant lockedUntil) {
        synchronized (writeLock) {
            NotificationDeliveryRecord row = byId.get(deliveryId);
            if (row == null || row.attempts() >= row.maxAttempts()) {
                return false;
            }
            boolean pendingDue = row.status() == DeliveryStatus.PENDING && !row.nextAttemptAt().isAfter(now);
            boolean leaseExpired = row.status() == DeliveryStatus.SENDING && row.lockedUntil() != null
                    && !row.lockedUntil().isAfter(now);
            if (!pendingDue && !leaseExpired) {
                return false;
            }
            byId.put(deliveryId,
                    new NotificationDeliveryRecord(row.deliveryId(), row.eventKey(), row.channelId(), row.tenantId(),
                            row.actorId(), row.recipient(), row.eventType(), row.scheduleId(), row.reportId(),
                            row.payloadJson(), DeliveryStatus.SENDING, row.attempts() + 1, row.maxAttempts(),
                            row.nextAttemptAt(), lockedUntil, row.sentAt(), row.lastErrorCode(), row.lastErrorMessage(),
                            row.createdAt(), now));
            return true;
        }
    }

    @Override
    public boolean markLeaseExhaustedDead(String deliveryId, Instant now) {
        synchronized (writeLock) {
            NotificationDeliveryRecord row = byId.get(deliveryId);
            if (row == null || row.status() != DeliveryStatus.SENDING || row.attempts() < row.maxAttempts()
                    || row.lockedUntil() == null || row.lockedUntil().isAfter(now)) {
                return false;
            }
            byId.put(deliveryId,
                    new NotificationDeliveryRecord(row.deliveryId(), row.eventKey(), row.channelId(), row.tenantId(),
                            row.actorId(), row.recipient(), row.eventType(), row.scheduleId(), row.reportId(),
                            row.payloadJson(), DeliveryStatus.DEAD, row.attempts(), row.maxAttempts(),
                            row.nextAttemptAt(), null, row.sentAt(), "LEASE_EXHAUSTED",
                            "Delivery lease expired after maximum attempts", row.createdAt(), now));
            return true;
        }
    }

    @Override
    public boolean markSent(String deliveryId, Instant sentAt) {
        synchronized (writeLock) {
            NotificationDeliveryRecord row = byId.get(deliveryId);
            if (row == null || row.status() != DeliveryStatus.SENDING) {
                return false;
            }
            byId.put(deliveryId,
                    new NotificationDeliveryRecord(row.deliveryId(), row.eventKey(), row.channelId(), row.tenantId(),
                            row.actorId(), row.recipient(), row.eventType(), row.scheduleId(), row.reportId(),
                            row.payloadJson(), DeliveryStatus.SENT, row.attempts(), row.maxAttempts(),
                            row.nextAttemptAt(), null, sentAt, null, null, row.createdAt(), sentAt));
            return true;
        }
    }

    @Override
    public boolean markRetry(String deliveryId, Instant nextAttemptAt, @Nullable String errorCode,
            @Nullable String errorMessage, Instant updatedAt) {
        synchronized (writeLock) {
            NotificationDeliveryRecord row = byId.get(deliveryId);
            if (row == null || row.status() != DeliveryStatus.SENDING) {
                return false;
            }
            byId.put(deliveryId,
                    new NotificationDeliveryRecord(row.deliveryId(), row.eventKey(), row.channelId(), row.tenantId(),
                            row.actorId(), row.recipient(), row.eventType(), row.scheduleId(), row.reportId(),
                            row.payloadJson(), DeliveryStatus.PENDING, row.attempts(), row.maxAttempts(), nextAttemptAt,
                            null, row.sentAt(), errorCode, errorMessage, row.createdAt(), updatedAt));
            return true;
        }
    }

    @Override
    public boolean markDead(String deliveryId, @Nullable String errorCode, @Nullable String errorMessage,
            Instant updatedAt) {
        synchronized (writeLock) {
            NotificationDeliveryRecord row = byId.get(deliveryId);
            if (row == null || row.status() != DeliveryStatus.SENDING) {
                return false;
            }
            byId.put(deliveryId, new NotificationDeliveryRecord(row.deliveryId(), row.eventKey(), row.channelId(),
                    row.tenantId(), row.actorId(), row.recipient(), row.eventType(), row.scheduleId(), row.reportId(),
                    row.payloadJson(), DeliveryStatus.DEAD, row.attempts(), row.maxAttempts(), row.nextAttemptAt(),
                    null, row.sentAt(), errorCode, errorMessage, row.createdAt(), updatedAt));
            return true;
        }
    }

    @Override
    public int cancelPendingBySchedule(String scheduleId) {
        synchronized (writeLock) {
            int deleted = 0;
            for (NotificationDeliveryRecord row : List.copyOf(byId.values())) {
                if (row.status() == DeliveryStatus.PENDING && scheduleId.equals(row.scheduleId())) {
                    byId.remove(row.deliveryId());
                    idByEvent.remove(new IdempKey(row.tenantId(), row.actorId(), row.eventKey(), row.channelId()));
                    deleted++;
                }
            }
            return deleted;
        }
    }

    @Override
    public int cancelPendingBySchedules(Collection<String> scheduleIds) {
        if (scheduleIds == null || scheduleIds.isEmpty()) {
            return 0;
        }
        Set<String> targets = new HashSet<>(scheduleIds);
        synchronized (writeLock) {
            int deleted = 0;
            for (NotificationDeliveryRecord row : List.copyOf(byId.values())) {
                if (row.status() == DeliveryStatus.PENDING && row.scheduleId() != null
                        && targets.contains(row.scheduleId())) {
                    byId.remove(row.deliveryId());
                    idByEvent.remove(new IdempKey(row.tenantId(), row.actorId(), row.eventKey(), row.channelId()));
                    deleted++;
                }
            }
            return deleted;
        }
    }

    @Override
    public int deleteCompletedBefore(Instant cutoff) {
        synchronized (writeLock) {
            int deleted = 0;
            for (NotificationDeliveryRecord row : List.copyOf(byId.values())) {
                if ((row.status() == DeliveryStatus.SENT || row.status() == DeliveryStatus.DEAD)
                        && row.updatedAt().isBefore(cutoff)) {
                    byId.remove(row.deliveryId());
                    idByEvent.remove(new IdempKey(row.tenantId(), row.actorId(), row.eventKey(), row.channelId()));
                    deleted++;
                }
            }
            return deleted;
        }
    }

    @Override
    public long countDead() {
        long count = 0;
        for (NotificationDeliveryRecord row : byId.values()) {
            if (row.status() == DeliveryStatus.DEAD) {
                count++;
            }
        }
        return count;
    }

    private static String tenant(@Nullable String tenantId) {
        return tenantId == null ? "" : tenantId;
    }
}
