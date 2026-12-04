package io.github.nabehhq.nabeh.persistence;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;

/**
 * Redis-backed {@link PaginationCursorStore} using a Redis Hash per cursor, an active cursor pointer key per
 * conversation, a bounded list ({@code MAX_CONV_CURSOR_IDS}) for cleanup, and an atomic Lua script for
 * {@link #advanceAndGet}.
 */
public class RedisPaginationCursorStore implements PaginationCursorStore {

    private static final String KEY_PREFIX = "nabeh:cont:{";
    private static final int MAX_CONV_CURSOR_IDS = 200;

    private static final String F_CURSOR_ID = "cursorId";
    private static final String F_SCOPE_KEY = "scopeKey";
    private static final String F_CONVERSATION_ID = "conversationId";
    private static final String F_ROOT_QUESTION = "rootQuestion";
    private static final String F_ROOT_SQL = "rootSql";
    private static final String F_BASE_SQL = "baseSql";
    private static final String F_BASE_EXPLANATION = "baseExplanation";
    private static final String F_LANGUAGE = "language";
    private static final String F_DEFAULT_PAGE_SIZE = "defaultPageSize";
    private static final String F_CURRENT_OFFSET = "currentOffset";
    private static final String F_LAST_RETURNED_COUNT = "lastReturnedCount";
    private static final String F_TOTAL_ROW_COUNT = "totalRowCount";
    private static final String F_HAS_MORE = "hasMore";
    private static final String F_SCALAR_AGGREGATE = "scalarAggregate";
    private static final String F_EXPLICIT_ROW_LIMIT = "explicitRowLimit";
    private static final String F_ORDER_DETERMINISTIC = "orderDeterministic";
    private static final String F_CONSECUTIVE_PAGES = "consecutivePages";
    private static final String F_CREATED_AT_MS = "createdAtMillis";
    private static final String F_EXPIRES_AT_MS = "expiresAtMillis";

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> ADVANCE_SCRIPT = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[1]) == 0 then
                return {}
            end
            local exp = tonumber(redis.call('HGET', KEYS[1], 'expiresAtMillis') or '0')
            local nowMs = tonumber(ARGV[1])
            if exp <= nowMs then
                redis.call('DEL', KEYS[1])
                return {}
            end
            redis.call('HINCRBY', KEYS[1], 'consecutivePages', 1)
            local isActive = 0
            if KEYS[2] and KEYS[2] ~= '' then
                local activeId = redis.call('GET', KEYS[2])
                if activeId == ARGV[2] then
                    isActive = 1
                end
            end
            local curOff = tonumber(redis.call('HGET', KEYS[1], 'currentOffset') or '0')
            local curRet = tonumber(redis.call('HGET', KEYS[1], 'lastReturnedCount') or '0')
            local newOff = tonumber(ARGV[4])
            local newRet = tonumber(ARGV[5])
            local advances = (newOff >= curOff) and ((newOff + newRet) >= (curOff + curRet))
            if ARGV[3] == '1' then
                redis.call('HSET', KEYS[1],
                    'currentOffset', ARGV[4],
                    'lastReturnedCount', ARGV[5],
                    'defaultPageSize', ARGV[6],
                    'hasMore', ARGV[7])
                if ARGV[8] ~= '' then
                    redis.call('HSET', KEYS[1], 'totalRowCount', ARGV[8])
                else
                    redis.call('HDEL', KEYS[1], 'totalRowCount')
                end
            elseif advances then
                redis.call('HSET', KEYS[1],
                    'currentOffset', ARGV[4],
                    'lastReturnedCount', ARGV[5],
                    'hasMore', ARGV[7])
                if ARGV[8] ~= '' then
                    redis.call('HSET', KEYS[1], 'totalRowCount', ARGV[8])
                else
                    redis.call('HDEL', KEYS[1], 'totalRowCount')
                end
            elseif ARGV[8] ~= '' then
                redis.call('HSET', KEYS[1], 'totalRowCount', ARGV[8])
            end
            redis.call('HSET', KEYS[1], 'expiresAtMillis', ARGV[9])
            local ttlMs = tonumber(ARGV[10])
            if ttlMs > 0 then
                redis.call('PEXPIRE', KEYS[1], ttlMs)
                if isActive == 1 and KEYS[2] and KEYS[2] ~= '' then
                    redis.call('PEXPIRE', KEYS[2], ttlMs)
                end
            end
            return redis.call('HGETALL', KEYS[1])
            """, List.class);

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> SAVE_LIST_SCRIPT = new DefaultRedisScript<>("""
            redis.call('LREM', KEYS[1], 0, ARGV[1])
            redis.call('LPUSH', KEYS[1], ARGV[1])
            local maxIds = tonumber(ARGV[2])
            local evicted = {}
            while redis.call('LLEN', KEYS[1]) > maxIds do
                local id = redis.call('RPOP', KEYS[1])
                if id then
                    table.insert(evicted, id)
                end
            end
            redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[3]))
            return evicted
            """, List.class);

    private static final DefaultRedisScript<Long> SYNC_SERVED_SCRIPT = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[1]) == 0 then
                return 0
            end
            redis.call('HSET', KEYS[1],
                'currentOffset', ARGV[1],
                'lastReturnedCount', ARGV[2],
                'hasMore', ARGV[3])
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final Clock clock;

    public RedisPaginationCursorStore(StringRedisTemplate redis) {
        this(redis, Clock.systemUTC());
    }

    public RedisPaginationCursorStore(StringRedisTemplate redis, Clock clock) {
        this.redis = Objects.requireNonNull(redis, "redis must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public void save(PaginationCursorRecord record, boolean markActive) {
        Objects.requireNonNull(record, "record must not be null");
        String curKey = cursorKey(record.scopeKey(), record.cursorId());
        long ttlMs = Math.max(1L, record.expiresAtMillis() - clock.millis());

        Map<String, String> fields = new HashMap<>();
        List<Object> staleFields = new ArrayList<>(3);
        fields.put(F_CURSOR_ID, record.cursorId());
        fields.put(F_SCOPE_KEY, record.scopeKey());
        if (record.conversationId() != null) {
            fields.put(F_CONVERSATION_ID, record.conversationId());
        } else {
            staleFields.add(F_CONVERSATION_ID);
        }
        fields.put(F_ROOT_QUESTION, record.rootQuestion());
        fields.put(F_ROOT_SQL, record.rootSql());
        fields.put(F_BASE_SQL, record.baseSql());
        if (record.baseExplanation() != null) {
            fields.put(F_BASE_EXPLANATION, record.baseExplanation());
        } else {
            staleFields.add(F_BASE_EXPLANATION);
        }
        fields.put(F_LANGUAGE, record.language());
        fields.put(F_DEFAULT_PAGE_SIZE, Integer.toString(record.defaultPageSize()));
        fields.put(F_CURRENT_OFFSET, Integer.toString(record.currentOffset()));
        fields.put(F_LAST_RETURNED_COUNT, Integer.toString(record.lastReturnedCount()));
        if (record.totalRowCount() != null) {
            fields.put(F_TOTAL_ROW_COUNT, Long.toString(record.totalRowCount()));
        } else {
            staleFields.add(F_TOTAL_ROW_COUNT);
        }
        fields.put(F_HAS_MORE, Boolean.toString(record.hasMore()));
        fields.put(F_SCALAR_AGGREGATE, Boolean.toString(record.scalarAggregate()));
        fields.put(F_EXPLICIT_ROW_LIMIT, Boolean.toString(record.explicitRowLimit()));
        fields.put(F_ORDER_DETERMINISTIC, Boolean.toString(record.orderDeterministic()));
        fields.put(F_CONSECUTIVE_PAGES, Integer.toString(record.consecutivePages()));
        fields.put(F_CREATED_AT_MS, Long.toString(record.createdAtMillis()));
        fields.put(F_EXPIRES_AT_MS, Long.toString(record.expiresAtMillis()));

        redis.opsForHash().putAll(curKey, fields);
        if (!staleFields.isEmpty()) {
            redis.opsForHash().delete(curKey, staleFields.toArray());
        }
        redis.expire(curKey, ttlMs, TimeUnit.MILLISECONDS);

        if (record.conversationId() != null) {
            if (markActive) {
                String actKey = activeKey(record.scopeKey(), record.conversationId());
                redis.opsForValue().set(actKey, record.cursorId(), ttlMs, TimeUnit.MILLISECONDS);
            }
            String listKey = listKey(record.scopeKey(), record.conversationId());
            @SuppressWarnings("rawtypes")
            List evicted = redis.execute(SAVE_LIST_SCRIPT, List.of(listKey), record.cursorId(),
                    Integer.toString(MAX_CONV_CURSOR_IDS), Long.toString(ttlMs));
            if (evicted != null && !evicted.isEmpty()) {
                List<String> keysToDelete = new ArrayList<>(evicted.size());
                for (Object idObj : evicted) {
                    String id = String.valueOf(idObj);
                    if (!id.isBlank()) {
                        keysToDelete.add(cursorKey(record.scopeKey(), id));
                    }
                }
                if (!keysToDelete.isEmpty()) {
                    redis.delete(keysToDelete);
                }
            }
        }
    }

    @Override
    public Optional<PaginationCursorRecord> findActive(String scopeKey, String conversationId) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        String actKey = activeKey(scopeKey, conversationId);
        String cursorId = redis.opsForValue().get(actKey);
        if (cursorId == null || cursorId.isBlank()) {
            return Optional.empty();
        }
        Optional<PaginationCursorRecord> record = findById(scopeKey, cursorId);
        if (record.isEmpty()) {
            redis.delete(actKey);
        }
        return record;
    }

    @Override
    public Optional<PaginationCursorRecord> findById(String scopeKey, String cursorId) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(cursorId, "cursorId must not be null");
        String curKey = cursorKey(scopeKey, cursorId);
        HashOperations<String, String, String> ops = redis.opsForHash();
        Map<String, String> entries = ops.entries(curKey);
        if (entries == null || entries.isEmpty()) {
            return Optional.empty();
        }
        PaginationCursorRecord record = fromMap(entries);
        if (record.expiresAtMillis() <= clock.millis()) {
            redis.delete(curKey);
            return Optional.empty();
        }
        return Optional.of(record);
    }

    @Override
    public Optional<PaginationCursorRecord> advanceAndGet(String scopeKey, String cursorId, int newOffset,
            int returnedCount, int pageSize, @Nullable Long totalRowCount, boolean hasMore,
            boolean updateActivePosition, long newExpiresAtMillis) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(cursorId, "cursorId must not be null");
        String curKey = cursorKey(scopeKey, cursorId);
        String conversationId = redis.<String, String> opsForHash().get(curKey, F_CONVERSATION_ID);
        String actKey = conversationId != null && !conversationId.isBlank() ? activeKey(scopeKey, conversationId) : "";
        long nowMs = clock.millis();
        long ttlMs = Math.max(1L, newExpiresAtMillis - nowMs);
        @SuppressWarnings("rawtypes")
        List result = redis.execute(ADVANCE_SCRIPT, actKey.isEmpty() ? List.of(curKey) : List.of(curKey, actKey),
                Long.toString(nowMs), cursorId, updateActivePosition ? "1" : "0", Integer.toString(newOffset),
                Integer.toString(returnedCount), Integer.toString(pageSize), Boolean.toString(hasMore),
                totalRowCount != null ? Long.toString(totalRowCount) : "", Long.toString(newExpiresAtMillis),
                Long.toString(ttlMs));
        if (result == null || result.isEmpty()) {
            return Optional.empty();
        }
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i + 1 < result.size(); i += 2) {
            map.put(String.valueOf(result.get(i)), String.valueOf(result.get(i + 1)));
        }
        return Optional.of(fromMap(map));
    }

    @Override
    public void syncServedRows(String scopeKey, String cursorId, int offset, int servedCount) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(cursorId, "cursorId must not be null");
        String curKey = cursorKey(scopeKey, cursorId);
        redis.execute(SYNC_SERVED_SCRIPT, List.of(curKey), Integer.toString(offset), Integer.toString(servedCount),
                Boolean.toString(true));
    }

    @Override
    public void clearConversation(String scopeKey, String conversationId) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        String actKey = activeKey(scopeKey, conversationId);
        String listKey = listKey(scopeKey, conversationId);
        List<String> keysToDelete = new ArrayList<>();
        keysToDelete.add(actKey);
        keysToDelete.add(listKey);
        List<String> ids = redis.opsForList().range(listKey, 0, -1);
        if (ids != null) {
            for (String id : ids) {
                if (id != null && !id.isBlank()) {
                    keysToDelete.add(cursorKey(scopeKey, id));
                }
            }
        }
        redis.delete(keysToDelete);
    }

    @Override
    public int deleteExpired(long nowEpochMillis, int batchLimit) {
        // Redis handles expiration natively via PEXPIRE.
        return 0;
    }

    private static PaginationCursorRecord fromMap(Map<String, String> m) {
        String totalRaw = m.get(F_TOTAL_ROW_COUNT);
        Long totalRowCount = totalRaw != null && !totalRaw.isBlank() ? Long.parseLong(totalRaw) : null;
        return new PaginationCursorRecord(Objects.requireNonNull(m.get(F_CURSOR_ID)),
                Objects.requireNonNull(m.get(F_SCOPE_KEY)), m.get(F_CONVERSATION_ID),
                Objects.requireNonNull(m.get(F_ROOT_QUESTION)), Objects.requireNonNull(m.get(F_ROOT_SQL)),
                Objects.requireNonNull(m.get(F_BASE_SQL)), m.get(F_BASE_EXPLANATION),
                Objects.requireNonNull(m.get(F_LANGUAGE)), Integer.parseInt(m.get(F_DEFAULT_PAGE_SIZE)),
                Integer.parseInt(m.get(F_CURRENT_OFFSET)), Integer.parseInt(m.get(F_LAST_RETURNED_COUNT)),
                totalRowCount, Boolean.parseBoolean(m.get(F_HAS_MORE)), Boolean.parseBoolean(m.get(F_SCALAR_AGGREGATE)),
                Boolean.parseBoolean(m.get(F_EXPLICIT_ROW_LIMIT)), Boolean.parseBoolean(m.get(F_ORDER_DETERMINISTIC)),
                Integer.parseInt(m.get(F_CONSECUTIVE_PAGES)), Long.parseLong(m.get(F_CREATED_AT_MS)),
                Long.parseLong(m.get(F_EXPIRES_AT_MS)));
    }

    private static String cursorKey(String scopeKey, String cursorId) {
        return KEY_PREFIX + scopeKey + "}:cur:" + cursorId;
    }

    private static String activeKey(String scopeKey, String conversationId) {
        return KEY_PREFIX + scopeKey + "}:act:" + conversationId;
    }

    private static String listKey(String scopeKey, String conversationId) {
        return KEY_PREFIX + scopeKey + "}:list:" + conversationId;
    }
}
