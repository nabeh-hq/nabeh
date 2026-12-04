package io.github.nabehhq.nabeh.cache;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.redis.RedisVectorStore;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;

import io.github.nabehhq.nabeh.core.cache.CachedSql;
import io.github.nabehhq.nabeh.core.cache.NabehQueryCache;
import redis.clients.jedis.RedisClient;
import tools.jackson.databind.ObjectMapper;

public class RedisNabehQueryCache implements NabehQueryCache {

    private static final Logger log = LoggerFactory.getLogger(RedisNabehQueryCache.class);

    private final StringRedisTemplate redis;
    private final @Nullable VectorStore vectorStore;
    private final Duration expireAfter;
    private final double similarityThreshold;
    private final ObjectMapper objectMapper;
    private final String l1Prefix;
    private final boolean semanticEnabled;

    public RedisNabehQueryCache(StringRedisTemplate redis, @Nullable RedisClient redisClient,
            EmbeddingModel embeddingModel, String indexName, String prefix, Duration expireAfter,
            boolean semanticEnabled, double similarityThreshold, ObjectMapper objectMapper) {
        this.redis = Objects.requireNonNull(redis, "redis must not be null");
        this.expireAfter = Objects.requireNonNull(expireAfter, "expireAfter must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.l1Prefix = Objects.requireNonNull(prefix, "prefix must not be null") + "l1:";
        this.semanticEnabled = semanticEnabled;
        this.similarityThreshold = similarityThreshold;

        VectorStore store = null;
        if (semanticEnabled) {
            if (embeddingModel == null) {
                throw new IllegalStateException(
                        "nabeh.cache.store=redis with semantic caching enabled requires an EmbeddingModel");
            }
            if (redisClient == null) {
                throw new IllegalStateException(
                        "nabeh.cache.store=redis with semantic caching enabled requires a RedisClient");
            }
            RedisVectorStore redisVectorStore = RedisVectorStore.builder(redisClient, embeddingModel)
                    .indexName(indexName).prefix(prefix)
                    .metadataFields(RedisVectorStore.MetadataField.tag("nabeh_partition"),
                            RedisVectorStore.MetadataField.tag("nabeh_sql_sha256"))
                    .distanceMetric(RedisVectorStore.DistanceMetric.COSINE).initializeSchema(true).build();
            // Built outside the container, so Spring will not call this for us. Without it
            // the RediSearch index is never created and L2 lookup fails with "No such index".
            redisVectorStore.afterPropertiesSet();
            store = redisVectorStore;
        }
        this.vectorStore = store;
    }

    @Override
    public Optional<CachedSql> get(String cacheKey) {
        return get(cacheKey, null, null);
    }

    @Override
    public Optional<CachedSql> get(String cacheKey, @Nullable String question, @Nullable String partition) {
        Objects.requireNonNull(cacheKey, "cacheKey must not be null");
        try {
            // Try L1 first
            String l1Key = l1Prefix + cacheKey;
            String value = redis.opsForValue().get(l1Key);
            if (value != null) {
                CachedSql cached = deserialize(value);
                if (cached != null) {
                    return Optional.of(cached);
                }
            }

            // Try L2 if semantic enabled
            if (vectorStore != null && question != null && !question.isBlank()) {
                try {
                    SearchRequest.Builder builder = SearchRequest.builder().query(question).topK(1)
                            .similarityThreshold(similarityThreshold);
                    String tagPartition = tagPartition(partition);
                    if (tagPartition != null) {
                        builder.filterExpression("nabeh_partition == '" + tagPartition + "'");
                    }
                    List<Document> results = vectorStore.similaritySearch(builder.build());
                    if (results != null && !results.isEmpty()) {
                        Document doc = results.get(0);
                        Map<String, Object> meta = doc.getMetadata();
                        String sql = meta.get("sql") == null ? null : String.valueOf(meta.get("sql"));
                        String explanation = meta.get("explanation") == null ? null
                                : String.valueOf(meta.get("explanation"));
                        String language = meta.get("language") == null ? null : String.valueOf(meta.get("language"));
                        List<String> warnings = new ArrayList<>();
                        Object w = meta.get("warnings");
                        if (w instanceof List<?> list) {
                            for (Object o : list) {
                                if (o != null) {
                                    warnings.add(String.valueOf(o));
                                }
                            }
                        }
                        if (sql != null) {
                            CachedSql cachedSql = new CachedSql(sql, explanation, language, warnings);
                            // Write back to L1 with remaining TTL approximation
                            try {
                                String json = serialize(cachedSql);
                                redis.opsForValue().set(l1Key, json, expireAfter);
                            } catch (Exception ex) {
                                log.debug("Failed to write L1 from L2 hit", ex);
                            }
                            return Optional.of(cachedSql);
                        }
                    }
                } catch (Exception e) {
                    log.warn("Semantic cache lookup failed; degrading to L1 cache: {}", e.getMessage());
                }
            }
        } catch (Exception e) {
            log.debug("Cache get failed", e);
            return Optional.empty();
        }
        return Optional.empty();
    }

    @Override
    public void put(String cacheKey, CachedSql cachedSql) {
        put(cacheKey, null, null, cachedSql);
    }

    @Override
    public void put(String cacheKey, @Nullable String question, @Nullable String partition, CachedSql cachedSql) {
        Objects.requireNonNull(cacheKey, "cacheKey must not be null");
        Objects.requireNonNull(cachedSql, "cachedSql must not be null");
        try {
            String l1Key = l1Prefix + cacheKey;
            String json = serialize(cachedSql);
            redis.opsForValue().set(l1Key, json, expireAfter);

            if (vectorStore != null && question != null && !question.isBlank()) {
                try {
                    Map<String, Object> meta = new HashMap<>();
                    String tagPartition = tagPartition(partition);
                    if (tagPartition != null) {
                        meta.put("nabeh_partition", tagPartition);
                    }
                    meta.put("nabeh_sql_sha256", cacheKey);
                    meta.put("sql", cachedSql.sql());
                    if (cachedSql.explanation() != null) {
                        meta.put("explanation", cachedSql.explanation());
                    }
                    if (cachedSql.language() != null) {
                        meta.put("language", cachedSql.language());
                    }
                    if (cachedSql.warnings() != null && !cachedSql.warnings().isEmpty()) {
                        meta.put("warnings", cachedSql.warnings());
                    }
                    Document doc = new Document(cacheKey, question, meta);
                    vectorStore.add(List.of(doc));
                } catch (Exception e) {
                    log.warn("Embedding computation failed during semantic cache storage; skipping vector index: {}",
                            e.getMessage());
                }
            }
        } catch (Exception e) {
            log.debug("Cache put failed", e);
        }
    }

    @Override
    public void invalidate(String cacheKey) {
        Objects.requireNonNull(cacheKey, "cacheKey must not be null");
        try {
            redis.delete(l1Prefix + cacheKey);
            if (vectorStore != null) {
                try {
                    vectorStore.delete(List.of(cacheKey));
                } catch (Exception e) {
                    log.debug("Failed to delete vector document", e);
                }
            }
        } catch (Exception e) {
            log.debug("Cache invalidate failed", e);
        }
    }

    @Override
    public void invalidateMatching(@Nullable String partition, String sql) {
        Objects.requireNonNull(sql, "sql must not be null");
        try {
            if (vectorStore != null) {
                try {
                    SearchRequest.Builder builder = SearchRequest.builder().query(sql).topK(100);
                    String tagPartition = tagPartition(partition);
                    if (tagPartition != null) {
                        builder.filterExpression("nabeh_partition == '" + tagPartition + "'");
                    }
                    List<Document> results = vectorStore.similaritySearch(builder.build());
                    if (results != null) {
                        for (Document doc : results) {
                            String id = doc.getId();
                            if (id != null) {
                                redis.delete(l1Prefix + id);
                            }
                        }
                        List<String> ids = results.stream().map(Document::getId).filter(Objects::nonNull).toList();
                        if (!ids.isEmpty()) {
                            vectorStore.delete(ids);
                        }
                    }
                } catch (Exception e) {
                    log.debug("Failed to invalidate matching", e);
                }
            }
        } catch (Exception e) {
            log.debug("Cache invalidateMatching failed", e);
        }
    }

    @Override
    public void invalidateAll() {
        try {
            // Scan only l1 keys
            try (var cursor = redis.scan(ScanOptions.scanOptions().match(l1Prefix + "*").count(100).build())) {
                while (cursor.hasNext()) {
                    String key = cursor.next();
                    try {
                        redis.delete(key);
                    } catch (Exception ignored) {
                    }
                }
            }
            if (vectorStore != null) {
                // Best effort - vector store may not have bulk clear; skip
            }
        } catch (Exception e) {
            log.debug("Cache invalidateAll failed", e);
        }
    }

    @Override
    public long size() {
        return -1;
    }

    private String serialize(CachedSql cachedSql) {
        try {
            Map<String, Object> map = new HashMap<>();
            map.put("sql", cachedSql.sql());
            if (cachedSql.explanation() != null) {
                map.put("explanation", cachedSql.explanation());
            }
            if (cachedSql.language() != null) {
                map.put("language", cachedSql.language());
            }
            if (cachedSql.warnings() != null) {
                map.put("warnings", cachedSql.warnings());
            }
            return objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private @Nullable CachedSql deserialize(String value) {
        try {
            Map<String, Object> map = objectMapper.readValue(value, Map.class);
            String sql = map.get("sql") == null ? null : String.valueOf(map.get("sql"));
            if (sql == null) {
                return null;
            }
            String explanation = map.get("explanation") == null ? null : String.valueOf(map.get("explanation"));
            String language = map.get("language") == null ? null : String.valueOf(map.get("language"));
            List<String> warnings = new ArrayList<>();
            Object w = map.get("warnings");
            if (w instanceof List<?> list) {
                for (Object o : list) {
                    if (o != null) {
                        warnings.add(String.valueOf(o));
                    }
                }
            }
            return new CachedSql(sql, explanation, language, warnings);
        } catch (Exception e) {
            log.debug("Failed to deserialize cached sql", e);
            return null;
        }
    }

    /**
     * RediSearch tag filters need every special character escaped. The partition contains {@code |}, {@code =}, and
     * {@code :}, which Spring AI's tag converter does not all escape, so store a hex digest instead:
     * collision-resistant and safe inside a tag clause.
     */
    private static @Nullable String tagPartition(@Nullable String partition) {
        if (partition == null) {
            return null;
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(partition.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
