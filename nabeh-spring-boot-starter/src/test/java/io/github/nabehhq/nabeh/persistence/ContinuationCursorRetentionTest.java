package io.github.nabehhq.nabeh.persistence;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ContinuationCursorRetentionTest {

    @Test
    void sweepDelegatesToStoreWithBatchLimit() {
        PaginationCursorStore store = mock(PaginationCursorStore.class);
        Clock fixed = Clock.fixed(Instant.parse("2026-11-26T12:00:00Z"), ZoneOffset.UTC);
        when(store.deleteExpired(fixed.millis(), 500)).thenReturn(7);

        ContinuationCursorRetention retention = new ContinuationCursorRetention(store, Duration.ofMinutes(5), fixed);
        assertThat(retention.sweep()).isEqualTo(7);
        verify(store).deleteExpired(fixed.millis(), 500);
    }

    @Test
    void startSkipsRedisStoreAndRejectsNonPositiveInterval() {
        RedisPaginationCursorStore redisStore = mock(RedisPaginationCursorStore.class);
        ContinuationCursorRetention redisRetention = new ContinuationCursorRetention(redisStore, Duration.ZERO);
        redisRetention.start();
        verify(redisStore, never()).deleteExpired(anyLong(), anyInt());
        redisRetention.stop();

        PaginationCursorStore jdbcStore = mock(PaginationCursorStore.class);
        ContinuationCursorRetention invalidRetention = new ContinuationCursorRetention(jdbcStore, Duration.ZERO);
        assertThatThrownBy(invalidRetention::start).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sweep-interval");
    }

    @Test
    void startSchedulesPeriodicSweepAndSwallowsTransientErrors() throws InterruptedException {
        PaginationCursorStore store = mock(PaginationCursorStore.class);
        CountDownLatch twoSweeps = new CountDownLatch(2);
        AtomicInteger calls = new AtomicInteger();
        when(store.deleteExpired(anyLong(), anyInt())).thenAnswer(inv -> {
            int n = calls.incrementAndGet();
            twoSweeps.countDown();
            if (n == 1) {
                throw new RuntimeException("transient DB error");
            }
            return 1;
        });

        ContinuationCursorRetention retention = new ContinuationCursorRetention(store, Duration.ofMillis(10),
                Clock.systemUTC());
        try {
            retention.start();
            assertThat(twoSweeps.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(calls.get()).isGreaterThanOrEqualTo(2);
        } finally {
            retention.stop();
        }
    }
}
