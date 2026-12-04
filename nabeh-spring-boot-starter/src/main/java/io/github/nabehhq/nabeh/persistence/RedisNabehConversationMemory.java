package io.github.nabehhq.nabeh.persistence;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;

import io.github.nabehhq.nabeh.core.memory.ConversationTurn;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import tools.jackson.databind.json.JsonMapper;

/**
 * Redis-backed conversation memory. A conversation is a Redis list; its key TTL is the idle expiry and at most
 * {@code max-turns} turns are retained.
 */
public class RedisNabehConversationMemory implements NabehConversationMemory {

    static final String KEY_PREFIX = "nabeh:memory:";

    private static final Logger log = LoggerFactory.getLogger(RedisNabehConversationMemory.class);

    private final StringRedisTemplate redis;
    private final JsonMapper jsonMapper;
    private final int maxTurns;
    private final Duration expireAfter;

    public RedisNabehConversationMemory(StringRedisTemplate redis, JsonMapper jsonMapper, int maxTurns,
            Duration expireAfter) {
        if (maxTurns <= 0) {
            throw new IllegalArgumentException("max-turns must be positive: " + maxTurns);
        }
        Objects.requireNonNull(expireAfter, "expireAfter must not be null");
        if (expireAfter.isZero() || expireAfter.isNegative()) {
            throw new IllegalArgumentException("expire-after must be positive: " + expireAfter);
        }
        this.redis = Objects.requireNonNull(redis, "redis must not be null");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper must not be null");
        this.maxTurns = maxTurns;
        this.expireAfter = expireAfter;
    }

    @Override
    public List<ConversationTurn> getHistory(String conversationId) {
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        String key = KEY_PREFIX + conversationId;
        List<String> entries = redis.opsForList().range(key, 0, -1);
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        List<ConversationTurn> turns = new ArrayList<>(entries.size());
        for (String entry : entries) {
            ConversationTurn turn = deserialize(entry);
            if (turn != null) {
                turns.add(turn);
            }
        }
        return List.copyOf(turns);
    }

    @Override
    public void addTurn(String conversationId, ConversationTurn turn) {
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        Objects.requireNonNull(turn, "turn must not be null");
        String key = KEY_PREFIX + conversationId;
        TurnJson json = new TurnJson(turn.question(), turn.sql(), turn.explanation(), turn.answer(),
                turn.timestampMillis());
        redis.opsForList().rightPush(key, jsonMapper.writeValueAsString(json));
        redis.opsForList().trim(key, -maxTurns, -1);
        redis.expire(key, expireAfter);
    }

    @Override
    public void clear(String conversationId) {
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        redis.delete(KEY_PREFIX + conversationId);
    }

    @Override
    public long conversationCount() {
        long count = 0;
        try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions().match(KEY_PREFIX + "*").count(100).build())) {
            while (cursor.hasNext()) {
                cursor.next();
                count++;
            }
        }
        return count;
    }

    private @Nullable ConversationTurn deserialize(String entry) {
        try {
            TurnJson json = jsonMapper.readValue(entry, TurnJson.class);
            return new ConversationTurn(json.question(), json.sql(), json.explanation(), json.answer(),
                    json.timestampMillis());
        } catch (Exception ex) {
            log.warn("Skipping unreadable conversation turn from Redis: {}", ex.getMessage());
            return null;
        }
    }

    record TurnJson(String question, String sql, @Nullable String explanation, @Nullable String answer,
            long timestampMillis) {
    }
}
