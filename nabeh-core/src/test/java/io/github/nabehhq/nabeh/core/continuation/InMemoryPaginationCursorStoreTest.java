package io.github.nabehhq.nabeh.core.continuation;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class InMemoryPaginationCursorStoreTest {

    @Test
    void replacesActiveCursorWhileKeepingCardCursorFetchableById() {
        InMemoryPaginationCursorStore store = new InMemoryPaginationCursorStore(100, Clock.systemUTC());
        long now = System.currentTimeMillis();
        PaginationCursorRecord first = record("c1", "scopeA", "conv1", 0, true, now + 60_000);
        PaginationCursorRecord second = record("c2", "scopeA", "conv1", 0, false, now + 60_000);

        store.save(first, true);
        store.save(second, true);

        assertThat(store.findActive("scopeA", "conv1")).contains(second);
        assertThat(store.findById("scopeA", "c1")).contains(first);
    }

    @Test
    void isolatesByScopeKeyAndAdvancesPositions() {
        InMemoryPaginationCursorStore store = new InMemoryPaginationCursorStore(100, Clock.systemUTC());
        long now = System.currentTimeMillis();
        PaginationCursorRecord first = record("c1", "scopeA", "conv1", 0, true, now + 60_000);
        store.save(first, true);

        assertThat(store.findActive("scopeB", "conv1")).isEmpty();
        assertThat(store.findById("scopeB", "c1")).isEmpty();

        int pages = store.advanceAndGet("scopeA", "c1", 100, 50, 50, null, true, true, now + 120_000).orElseThrow()
                .consecutivePages();
        assertThat(pages).isEqualTo(1);
        assertThat(store.findActive("scopeA", "conv1")).get().satisfies(r -> {
            assertThat(r.currentOffset()).isEqualTo(100);
            assertThat(r.lastReturnedCount()).isEqualTo(50);
            assertThat(r.defaultPageSize()).isEqualTo(50);
            assertThat(r.consecutivePages()).isEqualTo(1);
        });

        // Forward card fetch (updateActivePosition=false, newOffset >= currentOffset) advances active frontier while
        // keeping defaultPageSize immutable
        int cardFwd = store.advanceAndGet("scopeA", "c1", 150, 25, 25, 200L, true, false, now + 150_000).orElseThrow()
                .consecutivePages();
        assertThat(cardFwd).isEqualTo(2);
        assertThat(store.findActive("scopeA", "conv1")).get().satisfies(r -> {
            assertThat(r.currentOffset()).isEqualTo(150);
            assertThat(r.lastReturnedCount()).isEqualTo(25);
            assertThat(r.defaultPageSize()).isEqualTo(50);
        });

        // Backward card fetch (updateActivePosition=false, newOffset < currentOffset) preserves forward frontier and
        // preserves existing totalRowCount when incoming totalRowCount is null
        PaginationCursorRecord cardBack = store
                .advanceAndGet("scopeA", "c1", 50, 50, 50, null, true, false, now + 160_000).orElseThrow();
        assertThat(cardBack.consecutivePages()).isEqualTo(3);
        assertThat(cardBack.currentOffset()).isEqualTo(150);
        assertThat(cardBack.lastReturnedCount()).isEqualTo(25);
        assertThat(cardBack.totalRowCount()).isEqualTo(200L);

        // Same-offset lower-count call (newOffset == currentOffset, newEnd < curEnd) must NOT regress frontier
        PaginationCursorRecord sameOffLowerCount = store
                .advanceAndGet("scopeA", "c1", 150, 10, 10, null, true, false, now + 165_000).orElseThrow();
        assertThat(sameOffLowerCount.consecutivePages()).isEqualTo(4);
        assertThat(sameOffLowerCount.currentOffset()).isEqualTo(150);
        assertThat(sameOffLowerCount.lastReturnedCount()).isEqualTo(25);
        assertThat(sameOffLowerCount.totalRowCount()).isEqualTo(200L);

        // Forward call passing null clears stale totalRowCount
        PaginationCursorRecord fwdClearTotal = store
                .advanceAndGet("scopeA", "c1", 175, 25, 25, null, false, false, now + 170_000).orElseThrow();
        assertThat(fwdClearTotal.consecutivePages()).isEqualTo(5);
        assertThat(fwdClearTotal.currentOffset()).isEqualTo(175);
        assertThat(fwdClearTotal.lastReturnedCount()).isEqualTo(25);
        assertThat(fwdClearTotal.hasMore()).isFalse();
        assertThat(fwdClearTotal.totalRowCount()).isNull();

        store.syncServedRows("scopeA", "c1", 100, 12);
        assertThat(store.findById("scopeA", "c1")).get().satisfies(r -> {
            assertThat(r.lastReturnedCount()).isEqualTo(12);
            assertThat(r.hasMore()).isTrue();
        });
    }

    @Test
    void enforcesTtlExpiryAndLruBound() {
        AtomicLong millis = new AtomicLong(1_000L);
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
                return Instant.ofEpochMilli(millis.get());
            }
        };

        InMemoryPaginationCursorStore store = new InMemoryPaginationCursorStore(2, clock);
        store.save(record("c1", "s", "conv1", 0, true, 2_000L), true);
        store.save(record("c2", "s", "conv2", 0, true, 5_000L), true);
        store.save(record("c3", "s", "conv3", 0, true, 5_000L), true);

        // LRU bound = 2 evicted c1
        assertThat(store.findById("s", "c1")).isEmpty();
        assertThat(store.findById("s", "c2")).isPresent();

        millis.set(6_000L);
        assertThat(store.findActive("s", "conv2")).isEmpty();
        assertThat(store.deleteExpired(6_000L, 10)).isEqualTo(1); // c3 still in map, c2 removed by findActive
    }

    private static PaginationCursorRecord record(String id, String scope, String conv, int offset, boolean hasMore,
            long expiresAt) {
        return new PaginationCursorRecord(id, scope, conv, "Show customers", "SELECT id FROM customers",
                "SELECT id FROM customers ORDER BY id ASC", "All customers", "en", 100, offset, 100, null, hasMore,
                false, false, true, 0, 1_000L, expiresAt);
    }
}
