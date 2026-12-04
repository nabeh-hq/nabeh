package io.github.nabehhq.nabeh.cache;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.nabehhq.nabeh.core.cache.CachedSql;
import io.github.nabehhq.nabeh.core.cache.NabehQueryCache;
import tools.jackson.databind.ObjectMapper;

public class PgVectorNabehQueryCache implements NabehQueryCache {

    private static final Logger log = LoggerFactory.getLogger(PgVectorNabehQueryCache.class);

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;
    private final @Nullable VectorStore vectorStore;
    private final Duration expireAfter;
    private final double similarityThreshold;
    private final ObjectMapper objectMapper;
    private final String entryTable;
    private final boolean semanticEnabled;

    public PgVectorNabehQueryCache(DataSource dataSource, EmbeddingModel embeddingModel, String vectorTable,
            String entryTable, Duration expireAfter, boolean semanticEnabled, double similarityThreshold,
            boolean initializeSchema, ObjectMapper objectMapper) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource must not be null");
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        this.expireAfter = Objects.requireNonNull(expireAfter, "expireAfter must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.entryTable = Objects.requireNonNull(entryTable, "entryTable must not be null");
        this.semanticEnabled = semanticEnabled;
        this.similarityThreshold = similarityThreshold;

        VectorStore store = null;
        if (semanticEnabled) {
            if (embeddingModel == null) {
                throw new IllegalStateException(
                        "nabeh.cache.store=jdbc with semantic caching enabled requires an EmbeddingModel");
            }
            store = PgVectorStore.builder(jdbcTemplate, embeddingModel).vectorTableName(vectorTable)
                    .dimensions(embeddingModel.dimensions()).distanceType(PgVectorStore.PgDistanceType.COSINE_DISTANCE)
                    .indexType(PgVectorStore.PgIndexType.HNSW).initializeSchema(initializeSchema).build();
        }
        this.vectorStore = store;

        if (initializeSchema) {
            initializeEntryTable();
        }
    }

    private void initializeEntryTable() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS " + entryTable
                    + " (cache_key VARCHAR(64) PRIMARY KEY, payload TEXT NOT NULL, expires_at TIMESTAMP NOT NULL)");
        } catch (Exception e) {
            log.warn("Failed to initialize cache entry table", e);
        }
    }

    @Override
    public Optional<CachedSql> get(String cacheKey) {
        return get(cacheKey, null, null);
    }

    @Override
    public Optional<CachedSql> get(String cacheKey, @Nullable String question, @Nullable String partition) {
        Objects.requireNonNull(cacheKey, "cacheKey must not be null");
        try {
            // Try L1
            List<Map<String, Object>> rows = jdbcTemplate
                    .queryForList("SELECT payload, expires_at FROM " + entryTable + " WHERE cache_key = ?", cacheKey);
            if (!rows.isEmpty()) {
                Object expires = rows.get(0).get("expires_at");
                if (expires != null) {
                    Instant exp = toInstant(expires);
                    if (exp.isBefore(Instant.now())) {
                        try {
                            jdbcTemplate.update("DELETE FROM " + entryTable + " WHERE cache_key = ?", cacheKey);
                        } catch (Exception ignored) {
                        }
                    } else {
                        String payload = String.valueOf(rows.get(0).get("payload"));
                        CachedSql cached = deserialize(payload);
                        if (cached != null) {
                            return Optional.of(cached);
                        }
                    }
                }
            }

            // Try L2
            if (vectorStore != null && question != null && !question.isBlank()) {
                try {
                    SearchRequest.Builder builder = SearchRequest.builder().query(question).topK(1)
                            .similarityThreshold(similarityThreshold);
                    if (partition != null) {
                        builder.filterExpression("nabeh_partition == '" + escape(partition) + "'");
                    }
                    List<Document> results = vectorStore.similaritySearch(builder.build());
                    if (results != null && !results.isEmpty()) {
                        Document doc = results.get(0);
                        Map<String, Object> meta = doc.getMetadata();
                        Object expMeta = meta.get("nabeh_expires_at");
                        if (expMeta != null) {
                            try {
                                long expMs = Long.parseLong(String.valueOf(expMeta));
                                if (Instant.ofEpochMilli(expMs).isBefore(Instant.now())) {
                                    try {
                                        vectorStore.delete(List.of(doc.getId()));
                                    } catch (Exception ignored) {
                                    }
                                    return Optional.empty();
                                }
                            } catch (Exception ignored) {
                            }
                        }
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
                            // Write back to L1
                            try {
                                Instant expiresAt = Instant.now().plus(expireAfter);
                                String json = serialize(cachedSql);
                                jdbcTemplate.update("INSERT INTO " + entryTable
                                        + " (cache_key, payload, expires_at) VALUES (?, ?, ?) "
                                        + "ON CONFLICT (cache_key) DO UPDATE SET payload = EXCLUDED.payload, expires_at = EXCLUDED.expires_at",
                                        cacheKey, json, Timestamp.from(expiresAt));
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
            Instant expiresAt = Instant.now().plus(expireAfter);
            String json = serialize(cachedSql);
            jdbcTemplate.update("INSERT INTO " + entryTable + " (cache_key, payload, expires_at) VALUES (?, ?, ?) "
                    + "ON CONFLICT (cache_key) DO UPDATE SET payload = EXCLUDED.payload, expires_at = EXCLUDED.expires_at",
                    cacheKey, json, Timestamp.from(expiresAt));

            if (vectorStore != null && question != null && !question.isBlank()) {
                try {
                    Map<String, Object> meta = new HashMap<>();
                    if (partition != null) {
                        meta.put("nabeh_partition", partition);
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
                    meta.put("nabeh_expires_at", expiresAt.toEpochMilli());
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
            jdbcTemplate.update("DELETE FROM " + entryTable + " WHERE cache_key = ?", cacheKey);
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
                    if (partition != null) {
                        builder.filterExpression("nabeh_partition == '" + escape(partition) + "'");
                    }
                    List<Document> results = vectorStore.similaritySearch(builder.build());
                    if (results != null) {
                        for (Document doc : results) {
                            String id = doc.getId();
                            if (id != null) {
                                try {
                                    jdbcTemplate.update("DELETE FROM " + entryTable + " WHERE cache_key = ?", id);
                                } catch (Exception ignored) {
                                }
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
            jdbcTemplate.update("DELETE FROM " + entryTable);
            // Best effort for vector table
        } catch (Exception e) {
            log.debug("Cache invalidateAll failed", e);
        }
    }

    @Override
    public long size() {
        return -1;
    }

    private Instant toInstant(Object expires) {
        if (expires instanceof Timestamp ts) {
            return ts.toInstant();
        }
        if (expires instanceof LocalDateTime ldt) {
            return ldt.atZone(ZoneId.systemDefault()).toInstant();
        }
        if (expires instanceof Instant inst) {
            return inst;
        }
        try {
            return Timestamp.valueOf(String.valueOf(expires)).toInstant();
        } catch (Exception e) {
            return Instant.now().minusSeconds(1);
        }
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

    private String escape(String s) {
        return s.replace("\\", "\\\\").replace("'", "\\'");
    }
}
