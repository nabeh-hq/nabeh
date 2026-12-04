package io.github.nabehhq.nabeh.persistence;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.autoconfigure.NabehLiquibaseAutoConfiguration;
import io.github.nabehhq.nabeh.autoconfigure.NabehPersistenceAutoConfiguration;
import io.github.nabehhq.nabeh.core.continuation.CursorTokenCodec;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;

import static org.assertj.core.api.Assertions.assertThat;

class JdbcPaginationCursorStoreTest {

    private static final String SCOPE_ADA = CursorTokenCodec.scopeKey(new CallerScope("ada", "acme"));
    private static final String SCOPE_BOB = CursorTokenCodec.scopeKey(new CallerScope("bob", "acme"));

    private AtomicReference<Instant> nowRef;
    private JdbcPaginationCursorStore store;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:cont_cursor_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        new ResourceDatabasePopulator(new ClassPathResource("db/sql/009-continuation-cursors.sql")).execute(ds);

        nowRef = new AtomicReference<>(Instant.parse("2026-11-25T10:00:00Z"));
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
                return nowRef.get();
            }
        };
        store = new JdbcPaginationCursorStore(ds, clock);
    }

    @Test
    void saveDeactivatesPreviousActiveCursorAndIsolatesByScope() {
        long now = nowRef.get().toEpochMilli();
        PaginationCursorRecord first = record("c1", SCOPE_ADA, "conv-1", now, now + 60_000);
        PaginationCursorRecord second = record("c2", SCOPE_ADA, "conv-1", now + 100, now + 60_000);
        PaginationCursorRecord bob = record("c3", SCOPE_BOB, "conv-1", now + 200, now + 60_000);

        store.save(first, true);
        store.save(second, true);
        store.save(bob, true);

        assertThat(store.findActive(SCOPE_ADA, "conv-1")).get().extracting(PaginationCursorRecord::cursorId)
                .isEqualTo("c2");
        assertThat(store.findById(SCOPE_ADA, "c1")).isPresent();
        assertThat(store.findActive(SCOPE_BOB, "conv-1")).get().extracting(PaginationCursorRecord::cursorId)
                .isEqualTo("c3");
        assertThat(store.findById(SCOPE_BOB, "c2")).isEmpty();
    }

    @Test
    void advancePositionRespectsUpdateActiveFlagAndAtomicConsecutivePages() {
        long now = nowRef.get().toEpochMilli();
        PaginationCursorRecord active = record("c-act", SCOPE_ADA, "conv-1", now, now + 60_000);
        PaginationCursorRecord historical = record("c-old", SCOPE_ADA, "conv-1", now - 100, now + 60_000);
        store.save(historical, true);
        store.save(active, true);

        // Card-scoped pagination (updateActivePosition=false) on an inactive cursor updates its own offset
        int histPages = advance(store, SCOPE_ADA, "c-old", 10, 5, 5, null, false, false, now + 120_000);
        assertThat(histPages).isEqualTo(1);
        PaginationCursorRecord updatedOld = store.findById(SCOPE_ADA, "c-old").orElseThrow();
        assertThat(updatedOld.currentOffset()).isEqualTo(10);
        assertThat(updatedOld.hasMore()).isFalse();

        // Card-scoped forward advance (updateActivePosition=false, newOffset >= currentOffset) advances frontier
        // while keeping defaultPageSize (5) immutable
        int cardOnActive = advance(store, SCOPE_ADA, "c-act", 15, 5, 25, 50L, true, false, now + 120_000);
        assertThat(cardOnActive).isEqualTo(1);
        assertThat(store.findActive(SCOPE_ADA, "c-act")).isEmpty();
        PaginationCursorRecord afterCard = store.findActive(SCOPE_ADA, "conv-1").orElseThrow();
        assertThat(afterCard.currentOffset()).isEqualTo(15);
        assertThat(afterCard.defaultPageSize()).isEqualTo(5);
        assertThat(afterCard.consecutivePages()).isEqualTo(1);

        // Card-scoped backward advance (newOffset < currentOffset) preserves forward frontier and preserves non-null
        // totalRowCount when incoming totalRowCount is null
        PaginationCursorRecord afterBack = store
                .advanceAndGet(SCOPE_ADA, "c-act", 5, 5, 5, null, true, false, now + 150_000).orElseThrow();
        assertThat(afterBack.consecutivePages()).isEqualTo(2);
        assertThat(afterBack.currentOffset()).isEqualTo(15);
        assertThat(afterBack.lastReturnedCount()).isEqualTo(5);
        assertThat(afterBack.totalRowCount()).isEqualTo(50L);

        // Same-offset lower-count call (newOffset == 15, newEnd = 17 < 20) preserves frontier & totalRowCount
        PaginationCursorRecord sameOffLower = store
                .advanceAndGet(SCOPE_ADA, "c-act", 15, 2, 2, null, true, false, now + 160_000).orElseThrow();
        assertThat(sameOffLower.consecutivePages()).isEqualTo(3);
        assertThat(sameOffLower.currentOffset()).isEqualTo(15);
        assertThat(sameOffLower.lastReturnedCount()).isEqualTo(5);
        assertThat(sameOffLower.totalRowCount()).isEqualTo(50L);

        // Forward card advance with null totalRowCount clears stale totalRowCount
        PaginationCursorRecord fwdClear = store
                .advanceAndGet(SCOPE_ADA, "c-act", 20, 5, 5, null, false, false, now + 170_000).orElseThrow();
        assertThat(fwdClear.consecutivePages()).isEqualTo(4);
        assertThat(fwdClear.currentOffset()).isEqualTo(20);
        assertThat(fwdClear.hasMore()).isFalse();
        assertThat(fwdClear.totalRowCount()).isNull();

        // Typed continuation advance (updateActivePosition=true) updates active cursor position and increments pages
        int typed = advance(store, SCOPE_ADA, "c-act", 5, 5, 5, 50L, true, true, now + 180_000);
        assertThat(typed).isEqualTo(5);
        PaginationCursorRecord afterTyped = store.findActive(SCOPE_ADA, "conv-1").orElseThrow();
        assertThat(afterTyped.currentOffset()).isEqualTo(5);
        assertThat(afterTyped.totalRowCount()).isEqualTo(50L);

        // Passing totalRowCount=null must clear stale cached total instead of preserving 50L via COALESCE
        int cleared = advance(store, SCOPE_ADA, "c-act", 10, 5, 5, null, true, true, now + 240_000);
        assertThat(cleared).isEqualTo(6);
        PaginationCursorRecord afterCleared = store.findActive(SCOPE_ADA, "conv-1").orElseThrow();
        assertThat(afterCleared.totalRowCount()).isNull();
    }

    @Test
    void syncServedRowsTtlExpirationDeleteExpiredAndClearConversation() {
        long now = nowRef.get().toEpochMilli();
        store.save(record("c-sync", SCOPE_ADA, "conv-1", now, now + 10_000), true);
        store.save(record("c-keep", SCOPE_ADA, "conv-2", now, now + 100_000), true);

        store.syncServedRows(SCOPE_ADA, "c-sync", 0, 2);
        PaginationCursorRecord synced = store.findById(SCOPE_ADA, "c-sync").orElseThrow();
        assertThat(synced.lastReturnedCount()).isEqualTo(2);
        assertThat(synced.hasMore()).isTrue();

        // Advance clock past c-sync expiry
        nowRef.set(Instant.ofEpochMilli(now + 20_000));
        assertThat(store.findById(SCOPE_ADA, "c-sync")).isEmpty();
        assertThat(store.findActive(SCOPE_ADA, "conv-1")).isEmpty();
        assertThat(advance(store, SCOPE_ADA, "c-sync", 2, 2, 5, null, false, true, now + 50_000)).isEqualTo(-1);

        assertThat(store.deleteExpired(now + 20_000, 10)).isEqualTo(1);
        assertThat(store.findActive(SCOPE_ADA, "conv-2")).isPresent();

        store.clearConversation(SCOPE_ADA, "conv-2");
        assertThat(store.findById(SCOPE_ADA, "c-keep")).isEmpty();
    }

    @Test
    void liquibaseAutoConfigRuns008And009ChangesetsAndWiresJdbcStore() {
        String url = "jdbc:h2:mem:cont_liq_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(NabehPersistenceAutoConfiguration.class,
                        NabehLiquibaseAutoConfiguration.class))
                .withPropertyValues("nabeh.persistence.jdbc.url=" + url, "nabeh.liquibase.enabled=true",
                        "nabeh.continuation.store=jdbc", "nabeh.chat-history.store=jdbc")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(PaginationCursorStore.class);
                    PaginationCursorStore bean = context.getBean(PaginationCursorStore.class);
                    assertThat(bean).isInstanceOf(JdbcPaginationCursorStore.class);
                    long now = System.currentTimeMillis();
                    String longSql = "SELECT order_id FROM orders WHERE note = '" + "x".repeat(8_500) + "'";
                    PaginationCursorRecord longRec = new PaginationCursorRecord("liq-1", SCOPE_ADA, "conv-liq",
                            "Show paid orders", longSql + " LIMIT 5", longSql, "Paid orders", "en", 5, 0, 5, 25L, true,
                            false, false, true, 0, now, now + 60_000);
                    bean.save(longRec, true);
                    assertThat(bean.findActive(SCOPE_ADA, "conv-liq")).get().extracting(PaginationCursorRecord::rootSql)
                            .isEqualTo(longSql + " LIMIT 5");
                    JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
                    jdbc.update(
                            "INSERT INTO nabeh_chat (conversation_id, tenant_id, actor_id, title, pinned, title_user_set, created_at, updated_at) "
                                    + "VALUES ('conv-liq', 'acme', 'ada', 'Long pagination', false, false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                    String longPagJson = "{\"sql\":\"" + "y".repeat(4_500) + "\"}";
                    jdbc.update(
                            "INSERT INTO nabeh_chat_message (message_id, conversation_id, tenant_id, actor_id, question, outcome, sql_text, answer, preview_truncated, is_continuation, pagination_json, cursor_id, created_at) "
                                    + "VALUES ('msg-1', 'conv-liq', 'acme', 'ada', 'q', 'SUCCESS', 'SELECT 1', 'a', false, true, ?, 'liq-1', CURRENT_TIMESTAMP)",
                            longPagJson);
                    String storedJson = jdbc.queryForObject(
                            "SELECT pagination_json FROM nabeh_chat_message WHERE message_id = 'msg-1'", String.class);
                    assertThat(storedJson).isEqualTo(longPagJson);
                    Integer ver = jdbc.queryForObject(
                            "SELECT pagination_version FROM nabeh_chat_message WHERE message_id = 'msg-1'",
                            Integer.class);
                    assertThat(ver).isZero();
                });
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
