package io.github.nabehhq.nabeh.persistence;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.core.continuation.CursorTokenCodec;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Exercises {@link RedisPaginationCursorStore} against an in-memory Redis stand-in, verifying cluster hash tags, Lua
 * atomic transitions, TTL expiration, and scope isolation.
 */
class RedisPaginationCursorStoreTest {

    private static final String SCOPE_ADA = CursorTokenCodec.scopeKey(new CallerScope("ada", "acme"));
    private static final String SCOPE_BOB = CursorTokenCodec.scopeKey(new CallerScope("bob", "acme"));

    private final Map<String, Map<String, String>> hashes = new HashMap<>();
    private final Map<String, String> values = new HashMap<>();
    private final Map<String, List<String>> lists = new HashMap<>();
    private final List<List<String>> recordedScriptKeys = new ArrayList<>();
    private final List<String> recordedScripts = new ArrayList<>();

    private AtomicLong nowMs;
    private StringRedisTemplate redis;
    private RedisPaginationCursorStore store;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        nowMs = new AtomicLong(1_000_000L);
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return Instant.ofEpochMilli(nowMs.get());
            }
        };

        redis = mock(StringRedisTemplate.class);
        HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        ListOperations<String, String> listOps = mock(ListOperations.class);

        when(redis.opsForHash()).thenReturn(hashOps);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(redis.opsForList()).thenReturn(listOps);

        doAnswer(inv -> {
            String key = inv.getArgument(0);
            Map<String, String> entries = inv.getArgument(1);
            hashes.computeIfAbsent(key, k -> new HashMap<>()).putAll(entries);
            return null;
        }).when(hashOps).putAll(anyString(), any());

        when(hashOps.delete(anyString(), any(Object[].class))).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            Map<String, String> map = hashes.get(key);
            if (map == null) {
                return 0L;
            }
            long removed = 0;
            for (int i = 1; i < inv.getArguments().length; i++) {
                Object arg = inv.getArgument(i);
                if (arg instanceof Object[] arr) {
                    for (Object f : arr) {
                        if (map.remove(String.valueOf(f)) != null) {
                            removed++;
                        }
                    }
                } else if (map.remove(String.valueOf(arg)) != null) {
                    removed++;
                }
            }
            return removed;
        });

        when(hashOps.entries(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            Map<String, String> map = hashes.get(key);
            return map == null ? Map.of() : new HashMap<>(map);
        });

        when(hashOps.get(anyString(), any())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            String field = String.valueOf((Object) inv.getArgument(1));
            Map<String, String> map = hashes.get(key);
            return map == null ? null : map.get(field);
        });

        doAnswer(inv -> {
            values.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(anyString(), anyString(), anyLong(), any(TimeUnit.class));

        when(valueOps.get(anyString())).thenAnswer(inv -> values.get(inv.getArgument(0)));

        when(listOps.leftPush(anyString(), anyString())).thenAnswer(inv -> {
            List<String> l = lists.computeIfAbsent(inv.getArgument(0), k -> new ArrayList<>());
            l.add(0, inv.getArgument(1));
            return (long) l.size();
        });

        doAnswer(inv -> {
            String key = inv.getArgument(0);
            long start = inv.getArgument(1);
            long end = inv.getArgument(2);
            List<String> l = lists.get(key);
            if (l != null && end >= 0 && l.size() > end + 1) {
                lists.put(key, new ArrayList<>(l.subList((int) start, (int) end + 1)));
            }
            return null;
        }).when(listOps).trim(anyString(), anyLong(), anyLong());

        when(listOps.range(anyString(), anyLong(), anyLong())).thenAnswer(inv -> {
            List<String> l = lists.get(inv.getArgument(0));
            return l == null ? List.of() : new ArrayList<>(l);
        });

        when(redis.expire(anyString(), anyLong(), any(TimeUnit.class))).thenReturn(true);

        when(redis.delete(anyCollection())).thenAnswer(inv -> {
            Collection<String> keys = inv.getArgument(0);
            long count = 0;
            for (String k : keys) {
                if (hashes.remove(k) != null || values.remove(k) != null || lists.remove(k) != null) {
                    count++;
                }
            }
            return count;
        });

        when(redis.execute(any(RedisScript.class), any(), any(Object[].class))).thenAnswer(inv -> {
            RedisScript<?> script = inv.getArgument(0);
            List<String> keys = inv.getArgument(1);
            recordedScriptKeys.add(keys);
            recordedScripts.add(script.getScriptAsString());

            String scriptText = script.getScriptAsString();
            String firstKey = keys.get(0);
            if (scriptText.contains("LPUSH")) {
                String cursorId = String.valueOf((Object) inv.getArgument(2));
                int maxIds = Integer.parseInt(String.valueOf((Object) inv.getArgument(3)));
                List<String> list = lists.computeIfAbsent(firstKey, k -> new ArrayList<>());
                list.removeIf(cursorId::equals);
                list.add(0, cursorId);
                List<String> evicted = new ArrayList<>();
                while (list.size() > maxIds) {
                    evicted.add(list.remove(list.size() - 1));
                }
                return evicted;
            }
            Map<String, String> hash = hashes.get(firstKey);
            if (scriptText.contains("consecutivePages")) {
                if (hash == null) {
                    return List.of();
                }
                long exp = Long.parseLong(hash.getOrDefault("expiresAtMillis", "0"));
                long now = Long.parseLong(String.valueOf((Object) inv.getArgument(2)));
                if (exp <= now) {
                    hashes.remove(firstKey);
                    return List.of();
                }
                long nextPages = Long.parseLong(hash.getOrDefault("consecutivePages", "0")) + 1L;
                hash.put("consecutivePages", Long.toString(nextPages));
                boolean updateActive = "1".equals(inv.getArgument(4));
                int newOff = Integer.parseInt(String.valueOf((Object) inv.getArgument(5)));
                int newRet = Integer.parseInt(String.valueOf((Object) inv.getArgument(6)));
                int curOff = Integer.parseInt(hash.getOrDefault("currentOffset", "0"));
                int curRet = Integer.parseInt(hash.getOrDefault("lastReturnedCount", "0"));
                boolean advances = (newOff >= curOff) && ((newOff + newRet) >= (curOff + curRet));
                String total = String.valueOf((Object) inv.getArgument(9));
                if (updateActive) {
                    hash.put("currentOffset", String.valueOf((Object) inv.getArgument(5)));
                    hash.put("lastReturnedCount", String.valueOf((Object) inv.getArgument(6)));
                    hash.put("defaultPageSize", String.valueOf((Object) inv.getArgument(7)));
                    hash.put("hasMore", String.valueOf((Object) inv.getArgument(8)));
                    if (!total.isEmpty()) {
                        hash.put("totalRowCount", total);
                    } else {
                        hash.remove("totalRowCount");
                    }
                } else if (advances) {
                    hash.put("currentOffset", String.valueOf((Object) inv.getArgument(5)));
                    hash.put("lastReturnedCount", String.valueOf((Object) inv.getArgument(6)));
                    hash.put("hasMore", String.valueOf((Object) inv.getArgument(8)));
                    if (!total.isEmpty()) {
                        hash.put("totalRowCount", total);
                    } else {
                        hash.remove("totalRowCount");
                    }
                } else if (!total.isEmpty()) {
                    hash.put("totalRowCount", total);
                }
                hash.put("expiresAtMillis", String.valueOf((Object) inv.getArgument(10)));
                List<String> flat = new ArrayList<>(hash.size() * 2);
                for (Map.Entry<String, String> entry : hash.entrySet()) {
                    flat.add(entry.getKey());
                    flat.add(entry.getValue());
                }
                return flat;
            }
            if (hash == null) {
                return 0L;
            }
            hash.put("currentOffset", String.valueOf((Object) inv.getArgument(2)));
            hash.put("lastReturnedCount", String.valueOf((Object) inv.getArgument(3)));
            hash.put("hasMore", String.valueOf((Object) inv.getArgument(4)));
            return 1L;
        });

        store = new RedisPaginationCursorStore(redis, clock);
    }

    @Test
    void clusterHashTagsColocateKeysPerScopeAcrossMultiKeyScriptsAndClear() {
        long now = nowMs.get();
        store.save(record("c1", SCOPE_ADA, "conv-1", now, now + 60_000), true);
        store.save(record("c2", SCOPE_BOB, "conv-1", now, now + 60_000), true);

        assertThat(store.findActive(SCOPE_ADA, "conv-1")).get().extracting(PaginationCursorRecord::cursorId)
                .isEqualTo("c1");
        assertThat(store.findActive(SCOPE_BOB, "conv-1")).get().extracting(PaginationCursorRecord::cursorId)
                .isEqualTo("c2");
        assertThat(store.findById(SCOPE_BOB, "c1")).isEmpty();

        Set<String> adaHashTags = extractHashTags(hashes.keySet());
        adaHashTags.addAll(extractHashTags(values.keySet()));
        adaHashTags.addAll(extractHashTags(lists.keySet()));
        assertThat(adaHashTags).containsExactlyInAnyOrder(SCOPE_ADA, SCOPE_BOB);
        assertThat(hashes.keySet()).anyMatch(k -> k.equals("nabeh:cont:{" + SCOPE_ADA + "}:cur:c1"));
        assertThat(values.keySet()).anyMatch(k -> k.equals("nabeh:cont:{" + SCOPE_ADA + "}:act:conv-1"));
        assertThat(lists.keySet()).anyMatch(k -> k.equals("nabeh:cont:{" + SCOPE_ADA + "}:list:conv-1"));

        advance(store, SCOPE_ADA, "c1", 5, 5, 5, null, true, true, now + 90_000);
        assertThat(recordedScriptKeys.stream().filter(k -> k.size() == 2).findFirst()).get()
                .satisfies(k -> assertThat(k).containsExactly("nabeh:cont:{" + SCOPE_ADA + "}:cur:c1",
                        "nabeh:cont:{" + SCOPE_ADA + "}:act:conv-1"));

        store.clearConversation(SCOPE_ADA, "conv-1");
        assertThat(store.findById(SCOPE_ADA, "c1")).isEmpty();
        assertThat(store.findById(SCOPE_BOB, "c2")).isPresent();
    }

    @Test
    void advanceScriptClearsTotalOnNullRespectsForwardCardAdvanceAndSyncUsesLua() {
        long now = nowMs.get();
        store.save(record("c1", SCOPE_ADA, "conv-1", now, now + 60_000), true);

        // Forward card advance on active cursor updates offset & clears totalRowCount when null passed
        PaginationCursorRecord afterFwd = store
                .advanceAndGet(SCOPE_ADA, "c1", 10, 5, 25, null, true, false, now + 120_000).orElseThrow();
        assertThat(afterFwd.consecutivePages()).isEqualTo(1);
        assertThat(recordedScripts).anyMatch(s -> s.contains("HDEL") && s.contains("newOff >= curOff"));
        assertThat(afterFwd.currentOffset()).isEqualTo(10);
        assertThat(afterFwd.defaultPageSize()).isEqualTo(5);
        assertThat(afterFwd.totalRowCount()).isNull();

        // Set totalRowCount via forward advance, then verify backward & same-offset lower-count preserve it
        PaginationCursorRecord withTotal = store
                .advanceAndGet(SCOPE_ADA, "c1", 10, 5, 5, 40L, true, false, now + 140_000).orElseThrow();
        assertThat(withTotal.totalRowCount()).isEqualTo(40L);

        // Backward card advance preserves forward frontier 10 and existing totalRowCount=40L when null passed
        PaginationCursorRecord afterBack = store
                .advanceAndGet(SCOPE_ADA, "c1", 5, 5, 5, null, true, false, now + 150_000).orElseThrow();
        assertThat(afterBack.consecutivePages()).isEqualTo(3);
        assertThat(afterBack.currentOffset()).isEqualTo(10);
        assertThat(afterBack.lastReturnedCount()).isEqualTo(5);
        assertThat(afterBack.totalRowCount()).isEqualTo(40L);

        // Same-offset lower-count call does NOT regress frontier or clear totalRowCount
        PaginationCursorRecord sameOffLower = store
                .advanceAndGet(SCOPE_ADA, "c1", 10, 2, 2, null, true, false, now + 155_000).orElseThrow();
        assertThat(sameOffLower.consecutivePages()).isEqualTo(4);
        assertThat(sameOffLower.currentOffset()).isEqualTo(10);
        assertThat(sameOffLower.lastReturnedCount()).isEqualTo(5);
        assertThat(sameOffLower.totalRowCount()).isEqualTo(40L);

        // syncServedRows uses atomic Lua script instead of hasKey + putAll
        store.syncServedRows(SCOPE_ADA, "c1", 10, 2);
        verify(redis, never()).hasKey(anyString());
        assertThat(store.findById(SCOPE_ADA, "c1")).get().satisfies(r -> {
            assertThat(r.lastReturnedCount()).isEqualTo(2);
            assertThat(r.hasMore()).isTrue();
        });

        // Expired cursor fails advance and returns empty on find
        nowMs.set(now + 200_000);
        assertThat(store.findById(SCOPE_ADA, "c1")).isEmpty();
        assertThat(advance(store, SCOPE_ADA, "c1", 15, 5, 5, null, false, true, now + 250_000)).isEqualTo(-1);
        assertThat(store.deleteExpired(now + 200_000, 100)).isZero();
    }

    @Test
    void saveDeduplicatesListEvictsOverflowCursorsAndClearLeavesZeroSurvivingKeys() {
        long now = nowMs.get();
        // Save same cursorId twice (simulating restoreFromSnapshot reusing cursorId after totalRowCount/baseExplanation
        // cleared to null) -> deduplicates list and HDELs stale nullable fields from existing hash
        store.save(record("c-reuse", SCOPE_ADA, "conv-dedup", now, now + 60_000), true);
        assertThat(store.findById(SCOPE_ADA, "c-reuse")).get().satisfies(r -> {
            assertThat(r.totalRowCount()).isEqualTo(25L);
            assertThat(r.baseExplanation()).isEqualTo("Paid orders");
        });
        PaginationCursorRecord clearedNullables = new PaginationCursorRecord("c-reuse", SCOPE_ADA, "conv-dedup",
                "Show paid orders", "SELECT order_id FROM orders LIMIT 5", "SELECT order_id FROM orders", null, "en", 5,
                5, 5, null, true, false, false, true, 0, now, now + 120_000);
        store.save(clearedNullables, true);
        assertThat(store.findById(SCOPE_ADA, "c-reuse")).get().satisfies(r -> {
            assertThat(r.totalRowCount()).isNull();
            assertThat(r.baseExplanation()).isNull();
            assertThat(r.currentOffset()).isEqualTo(5);
        });
        String dedupListKey = "nabeh:cont:{" + SCOPE_ADA + "}:list:conv-dedup";
        assertThat(lists.get(dedupListKey)).containsExactly("c-reuse");
        assertThat(recordedScripts.stream().filter(s -> s.contains("LPUSH")).findFirst()).get()
                .satisfies(s -> assertThat(s).doesNotContain("'DEL'"));

        // Save 205 cursors in one conversation (MAX_CONV_CURSOR_IDS = 200) -> oldest 5 actively evicted & deleted
        for (int i = 0; i < 205; i++) {
            store.save(record("c-" + i, SCOPE_ADA, "conv-many", now, now + 60_000), true);
        }
        String manyListKey = "nabeh:cont:{" + SCOPE_ADA + "}:list:conv-many";
        assertThat(lists.get(manyListKey)).hasSize(200);
        for (int i = 0; i < 5; i++) {
            assertThat(store.findById(SCOPE_ADA, "c-" + i)).isEmpty();
        }
        assertThat(store.findById(SCOPE_ADA, "c-204")).isPresent();

        store.clearConversation(SCOPE_ADA, "conv-many");
        assertThat(hashes.keySet().stream().filter(k -> k.contains(SCOPE_ADA) && !k.contains("c-reuse"))).isEmpty();
        assertThat(lists.containsKey(manyListKey)).isFalse();
        assertThat(values.containsKey("nabeh:cont:{" + SCOPE_ADA + "}:act:conv-many")).isFalse();
    }

    private static Set<String> extractHashTags(Collection<String> keys) {
        Set<String> tags = new LinkedHashSet<>();
        for (String k : keys) {
            int start = k.indexOf('{');
            int end = k.indexOf('}');
            if (start >= 0 && end > start) {
                tags.add(k.substring(start + 1, end));
            }
        }
        return tags;
    }

    private static PaginationCursorRecord record(String id, String scopeKey, String conversationId, long createdAt,
            long expiresAt) {
        return new PaginationCursorRecord(id, scopeKey, conversationId, "Show paid orders",
                "SELECT order_id FROM orders LIMIT 5", "SELECT order_id FROM orders", "Paid orders", "en", 5, 0, 5, 25L,
                true, false, false, true, 0, createdAt, expiresAt);
    }

    private static int advance(io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore store, String scope,
            String id, int offset, int returned, int pageSize, Long total, boolean hasMore, boolean updateActive,
            long expiresAt) {
        return store.advanceAndGet(scope, id, offset, returned, pageSize, total, hasMore, updateActive, expiresAt)
                .map(PaginationCursorRecord::consecutivePages).orElse(-1);
    }
}
