package io.github.nabehhq.nabeh.notification.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.jspecify.annotations.Nullable;

/**
 * Process-local in-memory implementation of {@link NotificationRepository} matching JDBC parity (D13).
 */
public class InMemoryNotificationRepository implements NotificationRepository {

    private final ConcurrentHashMap<String, NotificationRecord> byId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<IdempKey, String> idByEvent = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();

    private record IdempKey(String tenantId, String actorId, String eventKey) {
    }

    @Override
    public boolean insertIgnore(NotificationRecord record) {
        String tenant = tenant(record.tenantId());
        IdempKey key = new IdempKey(tenant, record.actorId(), record.eventKey());
        synchronized (writeLock) {
            if (idByEvent.containsKey(key)) {
                return false;
            }
            NotificationRecord normalized = new NotificationRecord(record.notificationId(), record.eventKey(), tenant,
                    record.actorId(), record.eventType(), record.scheduleId(), record.savedQueryId(), record.reportId(),
                    record.title(), record.message(), record.readAt(), record.createdAt(), record.expiresAt());
            byId.put(normalized.notificationId(), normalized);
            idByEvent.put(key, normalized.notificationId());
            return true;
        }
    }

    @Override
    public List<NotificationRecord> list(@Nullable String tenantId, String actorId, boolean unreadOnly, int offset,
            int limit, Instant now) {
        int effective = Math.max(1, Math.min(limit, 100));
        int from = Math.max(offset, 0);
        List<NotificationRecord> matched = filtered(tenant(tenantId), actorId, unreadOnly, now);
        matched.sort(Comparator.comparing(NotificationRecord::createdAt).reversed()
                .thenComparing(Comparator.comparing(NotificationRecord::notificationId).reversed()));
        if (from >= matched.size()) {
            return List.of();
        }
        return List.copyOf(matched.subList(from, Math.min(from + effective, matched.size())));
    }

    @Override
    public int count(@Nullable String tenantId, String actorId, boolean unreadOnly, Instant now) {
        return filtered(tenant(tenantId), actorId, unreadOnly, now).size();
    }

    @Override
    public int countUnread(@Nullable String tenantId, String actorId, Instant now) {
        return count(tenantId, actorId, true, now);
    }

    @Override
    public boolean markRead(@Nullable String tenantId, String actorId, String notificationId, Instant readAt) {
        String tenant = tenant(tenantId);
        synchronized (writeLock) {
            NotificationRecord existing = byId.get(notificationId);
            if (existing == null || !tenant.equals(existing.tenantId()) || !actorId.equals(existing.actorId())
                    || !existing.expiresAt().isAfter(readAt)) {
                return false;
            }
            if (existing.readAt() == null) {
                byId.put(notificationId,
                        new NotificationRecord(existing.notificationId(), existing.eventKey(), existing.tenantId(),
                                existing.actorId(), existing.eventType(), existing.scheduleId(),
                                existing.savedQueryId(), existing.reportId(), existing.title(), existing.message(),
                                readAt, existing.createdAt(), existing.expiresAt()));
            }
            return true;
        }
    }

    @Override
    public int markAllRead(@Nullable String tenantId, String actorId, Instant readAt) {
        String tenant = tenant(tenantId);
        synchronized (writeLock) {
            int updated = 0;
            for (NotificationRecord existing : List.copyOf(byId.values())) {
                if (tenant.equals(existing.tenantId()) && actorId.equals(existing.actorId())
                        && existing.expiresAt().isAfter(readAt) && existing.readAt() == null) {
                    byId.put(existing.notificationId(),
                            new NotificationRecord(existing.notificationId(), existing.eventKey(), existing.tenantId(),
                                    existing.actorId(), existing.eventType(), existing.scheduleId(),
                                    existing.savedQueryId(), existing.reportId(), existing.title(), existing.message(),
                                    readAt, existing.createdAt(), existing.expiresAt()));
                    updated++;
                }
            }
            return updated;
        }
    }

    @Override
    public boolean delete(@Nullable String tenantId, String actorId, String notificationId) {
        String tenant = tenant(tenantId);
        synchronized (writeLock) {
            NotificationRecord existing = byId.get(notificationId);
            if (existing == null || !tenant.equals(existing.tenantId()) || !actorId.equals(existing.actorId())) {
                return false;
            }
            byId.remove(notificationId);
            idByEvent.remove(new IdempKey(existing.tenantId(), existing.actorId(), existing.eventKey()));
            return true;
        }
    }

    @Override
    public int deleteExpired(Instant now) {
        synchronized (writeLock) {
            int deleted = 0;
            for (NotificationRecord row : List.copyOf(byId.values())) {
                if (!row.expiresAt().isAfter(now)) {
                    byId.remove(row.notificationId());
                    idByEvent.remove(new IdempKey(row.tenantId(), row.actorId(), row.eventKey()));
                    deleted++;
                }
            }
            return deleted;
        }
    }

    @Override
    public int trimExcessPerActor(int maxPerActor) {
        if (maxPerActor < 1) {
            return 0;
        }
        synchronized (writeLock) {
            Map<String, List<NotificationRecord>> byOwner = new HashMap<>();
            for (NotificationRecord row : byId.values()) {
                byOwner.computeIfAbsent(row.tenantId() + "\u0000" + row.actorId(), k -> new ArrayList<>()).add(row);
            }
            int deleted = 0;
            for (List<NotificationRecord> list : byOwner.values()) {
                if (list.size() <= maxPerActor) {
                    continue;
                }
                list.sort(Comparator.comparing(NotificationRecord::createdAt)
                        .thenComparing(NotificationRecord::notificationId));
                int drop = list.size() - maxPerActor;
                for (int i = 0; i < drop; i++) {
                    NotificationRecord victim = list.get(i);
                    byId.remove(victim.notificationId());
                    idByEvent.remove(new IdempKey(victim.tenantId(), victim.actorId(), victim.eventKey()));
                    deleted++;
                }
            }
            return deleted;
        }
    }

    private List<NotificationRecord> filtered(String tenant, String actorId, boolean unreadOnly, Instant now) {
        List<NotificationRecord> matched = new ArrayList<>();
        for (NotificationRecord row : byId.values()) {
            if (!tenant.equals(row.tenantId()) || !actorId.equals(row.actorId())) {
                continue;
            }
            if (!row.expiresAt().isAfter(now)) {
                continue;
            }
            if (unreadOnly && row.readAt() != null) {
                continue;
            }
            matched.add(row);
        }
        return matched;
    }

    private static String tenant(@Nullable String tenantId) {
        return tenantId == null ? "" : tenantId;
    }
}
