package io.github.nabehhq.nabeh.history;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.history.ChatHistoryException.Kind;
import io.github.nabehhq.nabeh.history.ChatRecords.StoredTurn;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChatHistoryStoreTest {

    private static final CallerScope ADA = new CallerScope("ada", "acme");
    private static final CallerScope BOB = new CallerScope("bob", "acme");

    @Test
    void memoryStoreKeepsCallersApartAndSkipsATombstone() {
        InMemoryChatHistoryStore store = new InMemoryChatHistoryStore(
                Clock.fixed(Instant.parse("2026-11-08T00:00:00Z"), ZoneOffset.UTC));
        Instant asked = store.clock();
        store.append(ADA, "conv-1", asked, turn("How many hubs", "SUCCESS", "SELECT 1", asked));
        store.append(ADA, "conv-1", asked, turn("And yesterday", "ERROR", null, asked.plusSeconds(1)));
        store.append(BOB, "conv-1", asked, turn("Bob question", "SUCCESS", "SELECT 2", asked));

        assertThat(store.list(ADA, 30, null, null).chats()).hasSize(1);
        assertThat(store.list(ADA, 30, null, "%").chats()).isEmpty();
        assertThat(store.list(ADA, 30, null, "hubs").chats()).hasSize(1);
        assertThat(store.transcript(ADA, "conv-1", 50, null).messages()).hasSize(2);
        assertThat(store.delete(ADA, "conv-1")).isTrue();
        assertThat(
                store.append(ADA, "conv-1", asked, turn("late", "SUCCESS", "SELECT 3", asked.plusSeconds(2))).header())
                        .isEqualTo("skipped");
        Instant later = asked.plusSeconds(30);
        assertThat(store.append(ADA, "conv-1", later, turn("again", "SUCCESS", "SELECT 4", later)).created()).isTrue();
    }

    @Test
    void clearContextKeepsOlderSuccessesOutOfTheSeed() {
        Instant start = Instant.parse("2026-11-08T00:00:00Z");
        InMemoryChatHistoryStore store = new InMemoryChatHistoryStore(
                Clock.fixed(start.plusSeconds(10), ZoneOffset.UTC));
        store.append(ADA, "conv-2", start, turn("one", "SUCCESS", "SELECT 1", start));
        store.append(ADA, "conv-2", start, turn("two", "ERROR", null, start.plusSeconds(1)));
        store.append(ADA, "conv-2", start, turn("three", "SUCCESS", "SELECT 3", start.plusSeconds(2)));
        assertThat(store.markContextCleared(ADA, "conv-2")).isTrue();
        Instant after = start.plusSeconds(11);
        store.append(ADA, "conv-2", after, turn("four", "SUCCESS", "SELECT 4", after));
        assertThat(store.seedTurns(ADA, "conv-2", 5)).extracting(StoredTurn::question).containsExactly("four");
    }

    @Test
    void jdbcStorePagesTurnsAndRejectsAStaleBefore() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:chat-history-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        JdbcChatHistoryStore store = new JdbcChatHistoryStore(dataSource);
        createChatTables(dataSource);
        Instant asked = store.clock();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            StoredTurn turn = turn("q" + i, "SUCCESS", "SELECT " + i, asked.plusMillis(i));
            store.append(ADA, "conv-page", asked, turn);
        }
        var first = store.transcript(ADA, "conv-page", 50, null);
        assertThat(first.messages()).hasSize(50);
        assertThat(first.olderMessageId()).isNotNull();
        assertThat(first.messages().get(0).question()).isEqualTo("q10");
        var older = store.transcript(ADA, "conv-page", 50, first.olderMessageId());
        assertThat(older.messages()).hasSize(10);
        assertThat(older.olderMessageId()).isNull();
        assertThatThrownBy(() -> store.transcript(ADA, "conv-page", 50, "missing"))
                .isInstanceOf(ChatHistoryException.class).extracting(ex -> ((ChatHistoryException) ex).kind())
                .isEqualTo(Kind.BAD_REQUEST);
        assertThat(store.transcript(ADA, "conv-page", 1, null).chat().title()).startsWith("q0");
        assertThat(store.seedTurns(ADA, "conv-page", 3)).extracting(StoredTurn::question).containsExactly("q57", "q58",
                "q59");
        store.patch(ADA, "conv-page", "Renamed title", true);
        assertThat(store.list(ADA, 10, null, null).chats().get(0).title()).isEqualTo("Renamed title");
        assertThat(store.list(ADA, 10, null, null).chats().get(0).pinned()).isTrue();
        ids.clear();
    }

    @Test
    void jdbcListFollowsTheCursor() {
        JdbcChatHistoryStore store = jdbc();
        Instant start = Instant.parse("2024-01-01T00:00:00Z");
        store.append(ADA, "c-old", start, turn("old", "SUCCESS", "SELECT 1", start));
        store.append(ADA, "c-new", start, turn("new", "SUCCESS", "SELECT 2", start.plusSeconds(5)));
        store.append(ADA, "c-pin", start, turn("pin", "SUCCESS", "SELECT 3", start.plusSeconds(1)));
        store.patch(ADA, "c-pin", null, true);

        List<String> ids = new ArrayList<>();
        String cursor = null;
        for (int i = 0; i < 5; i++) {
            var page = store.list(ADA, 1, cursor, null);
            if (page.chats().isEmpty()) {
                assertThat(page.nextCursor()).isNull();
                break;
            }
            ids.add(page.chats().get(0).conversationId());
            cursor = page.nextCursor();
            if (cursor == null) {
                break;
            }
        }
        assertThat(ids).containsExactly("c-pin", "c-new", "c-old");
    }

    @Test
    void concurrentFirstAsksBothKeepTheirTurn() throws Exception {
        JdbcChatHistoryStore store = jdbc();
        Instant asked = Instant.parse("2024-06-01T00:00:00Z");
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var first = pool.submit(() -> {
                start.await();
                return store.append(ADA, "race", asked, turn("one", "SUCCESS", "SELECT 1", asked));
            });
            var second = pool.submit(() -> {
                start.await();
                return store.append(ADA, "race", asked, turn("two", "SUCCESS", "SELECT 2", asked.plusMillis(1)));
            });
            start.countDown();
            var results = List.of(first.get(), second.get());
            assertThat(results).allMatch(result -> "stored".equals(result.header()));
            assertThat(results.stream().filter(result -> result.created()).count()).isEqualTo(1);
            assertThat(store.transcript(ADA, "race", 10, null).messages()).extracting(StoredTurn::question)
                    .containsExactlyInAnyOrder("one", "two");
        } finally {
            pool.shutdownNow();
        }
    }

    private static JdbcChatHistoryStore jdbc() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:chat-history-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        JdbcChatHistoryStore store = new JdbcChatHistoryStore(dataSource);
        createChatTables(dataSource);
        return store;
    }

    private static StoredTurn turn(String question, String outcome, String sql, Instant createdAt) {
        return new StoredTurn(null, question, outcome, sql, null, null, null, null, 1, false, null, createdAt);
    }

    private static void createChatTables(DataSource dataSource) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS nabeh_chat (
                    conversation_id VARCHAR(128) NOT NULL,
                    tenant_id VARCHAR(256) NOT NULL DEFAULT '',
                    actor_id VARCHAR(512) NOT NULL,
                    title VARCHAR(80) NOT NULL,
                    pinned BOOLEAN NOT NULL,
                    title_user_set BOOLEAN NOT NULL,
                    context_cleared_at TIMESTAMP,
                    created_at TIMESTAMP NOT NULL,
                    updated_at TIMESTAMP NOT NULL,
                    PRIMARY KEY (tenant_id, conversation_id, actor_id)
                )
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS nabeh_chat_message (
                    message_id VARCHAR(64) NOT NULL PRIMARY KEY,
                    conversation_id VARCHAR(128) NOT NULL,
                    tenant_id VARCHAR(256) NOT NULL DEFAULT '',
                    actor_id VARCHAR(512) NOT NULL,
                    question TEXT NOT NULL,
                    outcome VARCHAR(16) NOT NULL,
                    sql_text TEXT,
                    explanation TEXT,
                    answer TEXT,
                    error_code VARCHAR(64),
                    error_message VARCHAR(2000),
                    row_count INT,
                    preview_truncated BOOLEAN NOT NULL,
                    preview_json TEXT,
                    created_at TIMESTAMP NOT NULL,
                    is_continuation BOOLEAN NOT NULL DEFAULT FALSE,
                    pagination_json TEXT,
                    cursor_id VARCHAR(64),
                    pagination_version INT NOT NULL DEFAULT 0,
                    CONSTRAINT nabeh_chat_message_chat
                        FOREIGN KEY (tenant_id, conversation_id, actor_id)
                        REFERENCES nabeh_chat (tenant_id, conversation_id, actor_id)
                        ON DELETE CASCADE
                )
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS nabeh_chat_tombstone (
                    conversation_id VARCHAR(128) NOT NULL,
                    tenant_id VARCHAR(256) NOT NULL DEFAULT '',
                    actor_id VARCHAR(512) NOT NULL,
                    deleted_at TIMESTAMP NOT NULL,
                    PRIMARY KEY (tenant_id, conversation_id, actor_id)
                )
                """);
    }
}
