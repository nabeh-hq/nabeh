package io.github.nabehhq.nabeh.properties;

import java.time.Duration;

import io.github.nabehhq.nabeh.properties.storage.CacheJdbcConfig;
import io.github.nabehhq.nabeh.properties.storage.CacheRedisConfig;

/**
 * Configuration for SQL caching.
 */
public class Cache {
    /**
     * Where cached SQL lives. {@code memory} is this JVM only. {@code redis} and {@code jdbc} share hits across
     * processes. There is no {@code nabeh.cache.redis.host} and no {@code nabeh.cache.jdbc.url}: both stores reuse the
     * persistence connection.
     */
    private NabehStoreType store = NabehStoreType.MEMORY;
    private boolean enabled = true;
    private int maxSize = 1000;
    private Duration expireAfter = Duration.ofHours(1);
    private SemanticCache semantic = new SemanticCache();
    private final CacheRedisConfig redis = new CacheRedisConfig();
    private final CacheJdbcConfig jdbc = new CacheJdbcConfig();

    public NabehStoreType getStore() {
        return store;
    }

    public void setStore(NabehStoreType store) {
        this.store = store;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getMaxSize() {
        return maxSize;
    }

    public void setMaxSize(int maxSize) {
        this.maxSize = maxSize;
    }

    public Duration getExpireAfter() {
        return expireAfter;
    }

    public void setExpireAfter(Duration expireAfter) {
        this.expireAfter = expireAfter;
    }

    public SemanticCache getSemantic() {
        return semantic;
    }

    public void setSemantic(SemanticCache semantic) {
        this.semantic = semantic;
    }

    public CacheRedisConfig getRedis() {
        return redis;
    }

    public CacheJdbcConfig getJdbc() {
        return jdbc;
    }

    /**
     * Semantic cache configuration.
     */
    public static class SemanticCache {
        private boolean enabled = true;
        private double similarityThreshold = 0.95;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public double getSimilarityThreshold() {
            return similarityThreshold;
        }

        public void setSimilarityThreshold(double similarityThreshold) {
            this.similarityThreshold = similarityThreshold;
        }
    }
}
