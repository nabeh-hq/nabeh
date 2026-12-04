package io.github.nabehhq.nabeh.persistence;

import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.core.StringRedisTemplate;

import tools.jackson.databind.json.JsonMapper;

/**
 * Redis-backed schema generation marker.
 */
public class RedisSchemaGenerationMarker implements SchemaGenerationMarker {

    static final String KEY = "nabeh:schema:generation";

    private final StringRedisTemplate redis;
    private final JsonMapper jsonMapper;

    public RedisSchemaGenerationMarker(StringRedisTemplate redis, JsonMapper jsonMapper) {
        this.redis = redis;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public @Nullable SchemaGeneration read(String catalogName) {
        String json = redis.opsForValue().get(KEY);
        if (json == null || json.isBlank()) {
            return null;
        }
        MarkerJson marker = jsonMapper.readValue(json, MarkerJson.class);
        return new SchemaGeneration(marker.catalog(), marker.fingerprint(), marker.modelId(), marker.dimensions(),
                marker.documentCount(), marker.updatedAt());
    }

    @Override
    public void write(SchemaGeneration generation) {
        MarkerJson marker = new MarkerJson(generation.catalogName(), generation.fingerprint(), generation.modelId(),
                generation.dimensions(), generation.documentCount(), generation.updatedAtEpochMillis());
        redis.opsForValue().set(KEY, jsonMapper.writeValueAsString(marker));
    }

    @Override
    public void clear(String catalogName) {
        redis.delete(KEY);
    }

    record MarkerJson(String catalog, String fingerprint, String modelId, int dimensions, int documentCount,
            long updatedAt) {
    }
}
