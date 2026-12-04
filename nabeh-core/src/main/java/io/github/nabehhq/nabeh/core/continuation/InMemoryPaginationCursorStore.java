package io.github.nabehhq.nabeh.core.continuation;

import java.time.Clock;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

import org.jspecify.annotations.Nullable;

/**
 * Thread-safe bounded in-memory LRU implementation of {@link PaginationCursorStore} with idle TTL eviction.
 */
public class InMemoryPaginationCursorStore implements PaginationCursorStore {

    private final int maxEntries;
    private final Clock clock;
    private final ReentrantLock lock = new ReentrantLock();
    private final LinkedHashMap<String, CursorSlot> byId;
    private final Map<String, String> activeByConversation = new LinkedHashMap<>();

    private static final class CursorSlot {
        private PaginationCursorRecord record;
        private boolean active;

        private CursorSlot(PaginationCursorRecord record, boolean active) {
            this.record = record;
            this.active = active;
        }
    }

    public InMemoryPaginationCursorStore() {
        this(2000, Clock.systemUTC());
    }

    public InMemoryPaginationCursorStore(int maxEntries, Clock clock) {
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be positive: " + maxEntries);
        }
        this.maxEntries = maxEntries;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.byId = new LinkedHashMap<>(Math.min(maxEntries, 256), 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CursorSlot> eldest) {
                if (size() > InMemoryPaginationCursorStore.this.maxEntries) {
                    CursorSlot removed = eldest.getValue();
                    if (removed != null && removed.record.conversationId() != null) {
                        String convKey = convKey(removed.record.scopeKey(), removed.record.conversationId());
                        if (eldest.getKey().equals(activeByConversation.get(convKey))) {
                            activeByConversation.remove(convKey);
                        }
                    }
                    return true;
                }
                return false;
            }
        };
    }

    @Override
    public void save(PaginationCursorRecord record, boolean markActive) {
        Objects.requireNonNull(record, "record must not be null");
        lock.lock();
        try {
            boolean effectiveActive = markActive && record.conversationId() != null;
            if (effectiveActive) {
                String convKey = convKey(record.scopeKey(), record.conversationId());
                String prevId = activeByConversation.put(convKey, key(record.scopeKey(), record.cursorId()));
                if (prevId != null && !prevId.equals(key(record.scopeKey(), record.cursorId()))) {
                    CursorSlot prev = byId.get(prevId);
                    if (prev != null) {
                        prev.active = false;
                    }
                }
            }
            byId.put(key(record.scopeKey(), record.cursorId()), new CursorSlot(record, effectiveActive));
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Optional<PaginationCursorRecord> findActive(String scopeKey, String conversationId) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        lock.lock();
        try {
            long now = clock.millis();
            String convKey = convKey(scopeKey, conversationId);
            String entryKey = activeByConversation.get(convKey);
            if (entryKey == null) {
                return Optional.empty();
            }
            CursorSlot entry = byId.get(entryKey);
            if (entry == null || isExpired(entry.record, now) || !entry.active) {
                activeByConversation.remove(convKey);
                if (entry != null && isExpired(entry.record, now)) {
                    byId.remove(entryKey);
                }
                return Optional.empty();
            }
            return Optional.of(entry.record);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Optional<PaginationCursorRecord> findById(String scopeKey, String cursorId) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(cursorId, "cursorId must not be null");
        lock.lock();
        try {
            long now = clock.millis();
            String k = key(scopeKey, cursorId);
            CursorSlot entry = byId.get(k);
            if (entry == null) {
                return Optional.empty();
            }
            if (isExpired(entry.record, now)) {
                removeEntry(k, entry);
                return Optional.empty();
            }
            return Optional.of(entry.record);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Optional<PaginationCursorRecord> advanceAndGet(String scopeKey, String cursorId, int newOffset,
            int returnedCount, int pageSize, @Nullable Long totalRowCount, boolean hasMore,
            boolean updateActivePosition, long newExpiresAtMillis) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(cursorId, "cursorId must not be null");
        lock.lock();
        try {
            long now = clock.millis();
            String k = key(scopeKey, cursorId);
            CursorSlot entry = byId.get(k);
            if (entry == null || isExpired(entry.record, now)) {
                if (entry != null) {
                    removeEntry(k, entry);
                }
                return Optional.empty();
            }
            int nextPages = entry.record.consecutivePages() + 1;
            PaginationCursorRecord current = entry.record;
            boolean advancesHighWater = newOffset >= current.currentOffset()
                    && (long) newOffset + returnedCount >= (long) current.currentOffset() + current.lastReturnedCount();
            if (updateActivePosition) {
                entry.record = current.withPosition(newOffset, returnedCount, pageSize, totalRowCount, hasMore,
                        nextPages, newExpiresAtMillis);
            } else if (advancesHighWater) {
                entry.record = current.withPosition(newOffset, returnedCount, current.defaultPageSize(), totalRowCount,
                        hasMore, nextPages, newExpiresAtMillis);
            } else {
                entry.record = current.withPosition(current.currentOffset(), current.lastReturnedCount(),
                        current.defaultPageSize(), totalRowCount != null ? totalRowCount : current.totalRowCount(),
                        current.hasMore(), nextPages, newExpiresAtMillis);
            }
            return Optional.of(entry.record);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void syncServedRows(String scopeKey, String cursorId, int offset, int servedCount) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(cursorId, "cursorId must not be null");
        lock.lock();
        try {
            String k = key(scopeKey, cursorId);
            CursorSlot entry = byId.get(k);
            if (entry != null && !isExpired(entry.record, clock.millis())) {
                PaginationCursorRecord cur = entry.record;
                entry.record = cur.withPosition(offset, servedCount, cur.defaultPageSize(), cur.totalRowCount(), true,
                        cur.consecutivePages(), cur.expiresAtMillis());
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void clearConversation(String scopeKey, String conversationId) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        lock.lock();
        try {
            activeByConversation.remove(convKey(scopeKey, conversationId));
            Iterator<Map.Entry<String, CursorSlot>> it = byId.entrySet().iterator();
            while (it.hasNext()) {
                CursorSlot entry = it.next().getValue();
                if (scopeKey.equals(entry.record.scopeKey()) && conversationId.equals(entry.record.conversationId())) {
                    it.remove();
                }
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public int deleteExpired(long nowEpochMillis, int batchLimit) {
        if (batchLimit <= 0) {
            return 0;
        }
        lock.lock();
        try {
            int removed = 0;
            Iterator<Map.Entry<String, CursorSlot>> it = byId.entrySet().iterator();
            while (it.hasNext() && removed < batchLimit) {
                Map.Entry<String, CursorSlot> item = it.next();
                CursorSlot entry = item.getValue();
                if (isExpired(entry.record, nowEpochMillis)) {
                    if (entry.record.conversationId() != null) {
                        String ck = convKey(entry.record.scopeKey(), entry.record.conversationId());
                        if (item.getKey().equals(activeByConversation.get(ck))) {
                            activeByConversation.remove(ck);
                        }
                    }
                    it.remove();
                    removed++;
                }
            }
            return removed;
        } finally {
            lock.unlock();
        }
    }

    private void removeEntry(String k, CursorSlot entry) {
        byId.remove(k);
        if (entry.record.conversationId() != null) {
            String ck = convKey(entry.record.scopeKey(), entry.record.conversationId());
            if (k.equals(activeByConversation.get(ck))) {
                activeByConversation.remove(ck);
            }
        }
    }

    private static boolean isExpired(PaginationCursorRecord record, long nowMillis) {
        return record.expiresAtMillis() <= nowMillis;
    }

    private static String key(String scopeKey, String cursorId) {
        return scopeKey + "|" + cursorId;
    }

    private static String convKey(String scopeKey, String conversationId) {
        return scopeKey + "|" + conversationId;
    }
}
