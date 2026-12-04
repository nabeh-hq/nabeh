package io.github.nabehhq.nabeh.core.cache;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Production-grade two-tier query cache.
 * <p>
 * <ul>
 * <li>Tier 1: Canonical linguistic and temporal normalized key lookup in O(1) time.</li>
 * <li>Tier 2: Vector semantic similarity search using dense float embeddings when Tier 1 misses.</li>
 * </ul>
 * Thread-safe with LRU eviction and TTL expiration.
 */
@NullMarked
public class SemanticNabehQueryCache implements NabehQueryCache {

    private static final Logger log = LoggerFactory.getLogger(SemanticNabehQueryCache.class);

    private final int maxSize;
    private final Duration expireAfter;
    private final @Nullable QuestionEmbedder embedder;
    private final double similarityThreshold;
    private final Clock clock;

    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, CacheEntry> entries;

    private record CacheEntry(String key, @Nullable String question, @Nullable String partition,
            float @Nullable [] vector, CachedSql cachedSql, Instant expiresAt) {
    }

    public SemanticNabehQueryCache(int maxSize, Duration expireAfter) {
        this(maxSize, expireAfter, null, 0.95, Clock.systemUTC());
    }

    public SemanticNabehQueryCache(int maxSize, Duration expireAfter, @Nullable QuestionEmbedder embedder,
            double similarityThreshold) {
        this(maxSize, expireAfter, embedder, similarityThreshold, Clock.systemUTC());
    }

    public SemanticNabehQueryCache(int maxSize, Duration expireAfter, @Nullable QuestionEmbedder embedder,
            double similarityThreshold, Clock clock) {
        if (maxSize <= 0) {
            throw new IllegalArgumentException("maxSize must be positive, got: " + maxSize);
        }
        Objects.requireNonNull(expireAfter, "expireAfter must not be null");
        Objects.requireNonNull(clock, "clock must not be null");

        this.maxSize = maxSize;
        this.expireAfter = expireAfter;
        this.embedder = embedder;
        this.similarityThreshold = similarityThreshold;
        this.clock = clock;
        // LinkedHashMap in access-order for LRU eviction
        this.entries = new LinkedHashMap<>(16, 0.75f, true);
    }

    @Override
    public Optional<CachedSql> get(String cacheKey) {
        return get(cacheKey, null, null);
    }

    @Override
    public Optional<CachedSql> get(String cacheKey, @Nullable String question, @Nullable String partition) {
        Objects.requireNonNull(cacheKey, "cacheKey must not be null");

        Instant now = clock.instant();
        lock.lock();
        try {
            // Tier 1: Check L1 exact canonical hit
            CacheEntry direct = entries.get(cacheKey);
            if (direct != null) {
                if (now.isAfter(direct.expiresAt())) {
                    entries.remove(cacheKey);
                } else {
                    return Optional.of(direct.cachedSql());
                }
            }

            // Tier 2: Check L2 semantic similarity if embedder and question are available
            if (embedder == null || question == null || question.isBlank()) {
                return Optional.empty();
            }

            float[] queryVector;
            try {
                queryVector = embedder.embed(question);
            } catch (Exception e) {
                log.warn("Embedding computation failed during semantic cache lookup; degrading to L1 cache: {}",
                        e.getMessage());
                return Optional.empty();
            }

            CacheEntry bestCandidate = null;
            double bestSimilarity = similarityThreshold;

            Iterator<Map.Entry<String, CacheEntry>> it = entries.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, CacheEntry> item = it.next();
                CacheEntry candidate = item.getValue();

                if (now.isAfter(candidate.expiresAt())) {
                    it.remove();
                    continue;
                }

                // Partition isolation: do not cross-match different catalogs/dialects
                if (partition != null && !Objects.equals(partition, candidate.partition())) {
                    continue;
                }

                if (candidate.vector() != null) {
                    double similarity = cosineSimilarity(queryVector, candidate.vector());
                    if (similarity >= bestSimilarity) {
                        bestSimilarity = similarity;
                        bestCandidate = candidate;
                    }
                }
            }

            if (bestCandidate != null) {
                // Populate L1 cache for subsequent fast hits
                entries.put(cacheKey, new CacheEntry(cacheKey, question, partition, queryVector,
                        bestCandidate.cachedSql(), bestCandidate.expiresAt()));
                enforceCapacity();
                return Optional.of(bestCandidate.cachedSql());
            }

            return Optional.empty();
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

        float @Nullable [] vector = null;
        if (embedder != null && question != null && !question.isBlank()) {
            try {
                vector = embedder.embed(question);
            } catch (Exception e) {
                log.warn("Embedding computation failed during semantic cache storage; skipping vector index: {}",
                        e.getMessage());
            }
        }

        Instant expiresAt = clock.instant().plus(expireAfter);
        lock.lock();
        try {
            entries.put(cacheKey, new CacheEntry(cacheKey, question, partition, vector, cachedSql, expiresAt));
            enforceCapacity();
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
            entries.values().removeIf(entry -> Objects.equals(partition, entry.partition())
                    && entry.cachedSql().sql().trim().equals(normalized));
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
        Instant now = clock.instant();
        lock.lock();
        try {
            entries.values().removeIf(entry -> now.isAfter(entry.expiresAt()));
            return entries.size();
        } finally {
            lock.unlock();
        }
    }

    private void enforceCapacity() {
        while (entries.size() > maxSize) {
            Iterator<Map.Entry<String, CacheEntry>> it = entries.entrySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            } else {
                break;
            }
        }
    }

    /**
     * Compute cosine similarity between two float vectors.
     */
    public static double cosineSimilarity(float[] v1, float[] v2) {
        if (v1.length != v2.length || v1.length == 0) {
            return 0.0;
        }
        double dot = 0.0;
        double norm1 = 0.0;
        double norm2 = 0.0;
        for (int i = 0; i < v1.length; i++) {
            dot += (double) v1[i] * v2[i];
            norm1 += (double) v1[i] * v1[i];
            norm2 += (double) v2[i] * v2[i];
        }
        if (norm1 <= 0.0 || norm2 <= 0.0) {
            return 0.0;
        }
        double score = dot / (Math.sqrt(norm1) * Math.sqrt(norm2));
        return Math.clamp(score, -1.0, 1.0);
    }
}
