package io.github.nabehhq.nabeh.core.cache;

import java.util.Optional;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Thread-safe cache of generated SQL. Supports Tier-1 canonical key lookups and Tier-2 semantic vector lookups. A hit
 * is re-executed so the caller sees current rows.
 */
@NullMarked
public interface NabehQueryCache {

    /**
     * Retrieve cached SQL for the given cache key.
     *
     * @param cacheKey
     *            the normalized cache key
     *
     * @return the cached SQL, or empty if not found or expired
     */
    Optional<CachedSql> get(String cacheKey);

    /**
     * Retrieve cached SQL using both the canonical cache key and semantic context.
     *
     * @param cacheKey
     *            the canonical cache key
     * @param question
     *            the natural language question
     * @param partition
     *            optional partition/catalog identifier to isolate semantic matches
     *
     * @return the cached SQL, or empty if not found or expired
     */
    default Optional<CachedSql> get(String cacheKey, @Nullable String question, @Nullable String partition) {
        return get(cacheKey);
    }

    /**
     * Store generated SQL in the cache.
     *
     * @param cacheKey
     *            the normalized cache key
     * @param cachedSql
     *            the generated SQL to store
     */
    void put(String cacheKey, CachedSql cachedSql);

    /**
     * Store generated SQL with semantic context for vector indexing.
     *
     * @param cacheKey
     *            the canonical cache key
     * @param question
     *            the natural language question
     * @param partition
     *            optional partition/catalog identifier to isolate semantic matches
     * @param cachedSql
     *            the generated SQL to store
     */
    default void put(String cacheKey, @Nullable String question, @Nullable String partition, CachedSql cachedSql) {
        put(cacheKey, cachedSql);
    }

    /**
     * Invalidate the entry for this cache key.
     *
     * @param cacheKey
     *            the normalized cache key
     */
    void invalidate(String cacheKey);

    /**
     * Drop every entry in the partition whose SQL matches, including paraphrase copies.
     *
     * @param partition
     *            the partition recorded with the entry
     * @param sql
     *            the statement to remove
     */
    void invalidateMatching(@Nullable String partition, String sql);

    /**
     * Invalidate all cached entries.
     */
    void invalidateAll();

    /**
     * Current number of active cached entries.
     *
     * @return the active entry count
     */
    long size();
}
