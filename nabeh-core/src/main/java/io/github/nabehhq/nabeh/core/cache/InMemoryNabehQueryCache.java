package io.github.nabehhq.nabeh.core.cache;

import java.time.Clock;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

import org.jspecify.annotations.Nullable;

/**
 * Thread-safe, bounded, in-memory LRU query cache with TTL expiry.
 */
public class InMemoryNabehQueryCache implements NabehQueryCache {

    private final int maxSize;
    private final Duration expireAfter;
    private final Clock clock;
    private final ReentrantLock lock;
    private final LinkedHashMap<String, CacheEntry> entries;

    private record CacheEntry(@Nullable String partition, CachedSql cachedSql, long expiresAtMillis) {
    }

    public InMemoryNabehQueryCache(int maxSize, Duration expireAfter) {
        this(maxSize, expireAfter, Clock.systemUTC());
    }

    public InMemoryNabehQueryCache(int maxSize, Duration expireAfter, Clock clock) {
        if (maxSize <= 0) {
            throw new IllegalArgumentException("maxSize must be positive: " + maxSize);
        }
        this.maxSize = maxSize;
        this.expireAfter = Objects.requireNonNull(expireAfter, "expireAfter must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.lock = new ReentrantLock();
        this.entries = new LinkedHashMap<>(maxSize, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                return size() > InMemoryNabehQueryCache.this.maxSize;
            }
        };
    }

    @Override
    public Optional<CachedSql> get(String cacheKey) {
        Objects.requireNonNull(cacheKey, "cacheKey must not be null");
        lock.lock();
        try {
            CacheEntry entry = entries.get(cacheKey);
            if (entry == null) {
                return Optional.empty();
            }
            if (clock.millis() >= entry.expiresAtMillis()) {
                entries.remove(cacheKey);
                return Optional.empty();
            }
            return Optional.of(entry.cachedSql());
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void put(String cacheKey, CachedSql cachedSql) {
        put(cacheKey, null, null, cachedSql);
    }

    @Override
    public void put(String cacheKey, @Nullable String question, @Nullable String partition, CachedSql cachedSql) {
        Objects.requireNonNull(cacheKey, "cacheKey must not be null");
        Objects.requireNonNull(cachedSql, "cachedSql must not be null");
        lock.lock();
        try {
            long expiresAt = clock.millis() + expireAfter.toMillis();
            entries.put(cacheKey, new CacheEntry(partition, cachedSql, expiresAt));
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void invalidate(String cacheKey) {
        Objects.requireNonNull(cacheKey, "cacheKey must not be null");
        lock.lock();
        try {
            entries.remove(cacheKey);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void invalidateMatching(@Nullable String partition, String sql) {
        Objects.requireNonNull(sql, "sql must not be null");
        String normalized = sql.trim();
        lock.lock();
        try {
            Iterator<CacheEntry> it = entries.values().iterator();
            while (it.hasNext()) {
                CacheEntry entry = it.next();
                if (Objects.equals(partition, entry.partition()) && entry.cachedSql().sql().trim().equals(normalized)) {
                    it.remove();
                }
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void invalidateAll() {
        lock.lock();
        try {
            entries.clear();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public long size() {
        lock.lock();
        try {
            long now = clock.millis();
            entries.entrySet().removeIf(e -> now >= e.getValue().expiresAtMillis());
            return entries.size();
        } finally {
            lock.unlock();
        }
    }
}
