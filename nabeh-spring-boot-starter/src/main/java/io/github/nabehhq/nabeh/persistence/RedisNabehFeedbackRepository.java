package io.github.nabehhq.nabeh.persistence;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import io.github.nabehhq.nabeh.core.feedback.FeedbackEntry;
import io.github.nabehhq.nabeh.core.feedback.FeedbackRating;
import io.github.nabehhq.nabeh.core.feedback.NabehFeedbackRepository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Redis-backed feedback repository. Entries live in one Redis list, newest first, trimmed to {@code max-entries} on
 * every save. Feedback does not expire.
 */
public class RedisNabehFeedbackRepository implements NabehFeedbackRepository {

    static final String KEY = "nabeh:feedback";

    private static final Logger log = LoggerFactory.getLogger(RedisNabehFeedbackRepository.class);

    private final StringRedisTemplate redis;
    private final JsonMapper jsonMapper;
    private final int maxEntries;

    public RedisNabehFeedbackRepository(StringRedisTemplate redis, JsonMapper jsonMapper, int maxEntries) {
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("max-entries must be positive: " + maxEntries);
        }
        this.redis = Objects.requireNonNull(redis, "redis must not be null");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper must not be null");
        this.maxEntries = maxEntries;
    }

    @Override
    public void save(FeedbackEntry entry) {
        Objects.requireNonNull(entry, "entry must not be null");
        EntryJson json = new EntryJson(entry.id(), entry.conversationId(), entry.actorId(), entry.question(),
                entry.sql(), entry.rating().name(), entry.comment(), entry.timestampMillis());
        redis.opsForList().leftPush(KEY, jsonMapper.writeValueAsString(json));
        redis.opsForList().trim(KEY, 0, maxEntries - 1L);
    }

    @Override
    public List<FeedbackEntry> findAll(int limit) {
        int effectiveLimit = Math.max(limit, 0);
        if (effectiveLimit == 0) {
            return List.of();
        }
        List<String> raw = redis.opsForList().range(KEY, 0, effectiveLimit - 1L);
        return deserialize(raw, effectiveLimit, false);
    }

    @Override
    public List<FeedbackEntry> findPositive(int limit) {
        int effectiveLimit = Math.max(limit, 0);
        if (effectiveLimit == 0) {
            return List.of();
        }
        // The list is capped at max-entries, so scanning it whole is bounded.
        List<String> raw = redis.opsForList().range(KEY, 0, -1);
        return deserialize(raw, effectiveLimit, true);
    }

    @Override
    public long count() {
        Long size = redis.opsForList().size(KEY);
        return size != null ? size : 0L;
    }

    private List<FeedbackEntry> deserialize(@Nullable List<String> raw, int limit, boolean positiveOnly) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<FeedbackEntry> entries = new ArrayList<>(Math.min(raw.size(), limit));
        for (String item : raw) {
            if (entries.size() >= limit) {
                break;
            }
            FeedbackEntry entry = deserialize(item);
            if (entry != null && (!positiveOnly || entry.rating() == FeedbackRating.POSITIVE)) {
                entries.add(entry);
            }
        }
        return List.copyOf(entries);
    }

    private @Nullable FeedbackEntry deserialize(String item) {
        try {
            EntryJson json = jsonMapper.readValue(item, EntryJson.class);
            return new FeedbackEntry(json.id(), json.conversationId(), json.actorId(), json.question(), json.sql(),
                    FeedbackRating.valueOf(json.rating()), json.comment(), json.timestampMillis());
        } catch (Exception ex) {
            log.warn("Skipping unreadable feedback entry from Redis: {}", ex.getMessage());
            return null;
        }
    }

    record EntryJson(String id, @Nullable String conversationId, @Nullable String actorId, String question, String sql,
            String rating, @Nullable String comment, long timestampMillis) {
    }
}
