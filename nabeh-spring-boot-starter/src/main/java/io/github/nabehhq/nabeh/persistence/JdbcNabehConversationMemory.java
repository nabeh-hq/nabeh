package io.github.nabehhq.nabeh.persistence;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.nabehhq.nabeh.core.memory.ConversationTurn;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;

/**
 * JDBC-backed conversation memory. Idle conversations expire through {@code expires_at}; each conversation keeps at
 * most {@code max-turns} most recent turns.
 */
public class JdbcNabehConversationMemory implements NabehConversationMemory {

    static final String TABLE = "nabeh_conversation_turn";
    static final int MAX_CONVERSATION_KEY_LENGTH = 512;
    static final int MAX_SQL_LENGTH = 8000;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final int maxTurns;
    private final Duration expireAfter;
    private final Clock clock;

    public JdbcNabehConversationMemory(DataSource dataSource, int maxTurns, Duration expireAfter) {
        this(dataSource, maxTurns, expireAfter, Clock.systemUTC());
    }

    JdbcNabehConversationMemory(DataSource dataSource, int maxTurns, Duration expireAfter, Clock clock) {
        if (maxTurns <= 0) {
            throw new IllegalArgumentException("max-turns must be positive: " + maxTurns);
        }
        Objects.requireNonNull(expireAfter, "expireAfter must not be null");
        if (expireAfter.isZero() || expireAfter.isNegative()) {
            throw new IllegalArgumentException("expire-after must be positive: " + expireAfter);
        }
        this.jdbc = new JdbcTemplate(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.maxTurns = maxTurns;
        this.expireAfter = expireAfter;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public List<ConversationTurn> getHistory(String conversationId) {
        validateKey(conversationId);
        long now = clock.millis();
        jdbc.update("DELETE FROM nabeh_conversation_turn WHERE conversation_key = ? AND expires_at <= ?",
                conversationId, timestamp(now));
        List<ConversationTurn> turns = jdbc.query(
                "SELECT question, sql_text, explanation, answer, created_at "
                        + "FROM nabeh_conversation_turn WHERE conversation_key = ? " + "ORDER BY id DESC LIMIT ?",
                (rs, rowNum) -> new ConversationTurn(rs.getString("question"), rs.getString("sql_text"),
                        rs.getString("explanation"), rs.getString("answer"), rs.getTimestamp("created_at").getTime()),
                conversationId, maxTurns);
        List<ConversationTurn> ordered = new ArrayList<>(turns);
        Collections.reverse(ordered);
        return List.copyOf(ordered);
    }

    @Override
    public void addTurn(String conversationId, ConversationTurn turn) {
        validateKey(conversationId);
        Objects.requireNonNull(turn, "turn must not be null");
        validateTurn(turn);
        long now = clock.millis();
        Timestamp expiresAt = timestamp(now + expireAfter.toMillis());
        Timestamp createdAt = timestamp(turn.timestampMillis() > 0 ? turn.timestampMillis() : now);

        transactions.executeWithoutResult(status -> {
            jdbc.update(
                    "INSERT INTO nabeh_conversation_turn "
                            + "(conversation_key, question, sql_text, explanation, answer, created_at, expires_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                    conversationId, turn.question(), turn.sql(), turn.explanation(), turn.answer(), createdAt,
                    expiresAt);
            jdbc.update("DELETE FROM nabeh_conversation_turn WHERE conversation_key = ? AND id <= ("
                    + "SELECT id FROM nabeh_conversation_turn WHERE conversation_key = ? "
                    + "ORDER BY id DESC LIMIT 1 OFFSET ?)", conversationId, conversationId, maxTurns);
            jdbc.update("UPDATE nabeh_conversation_turn SET expires_at = ? WHERE conversation_key = ?", expiresAt,
                    conversationId);
        });
    }

    @Override
    public void clear(String conversationId) {
        validateKey(conversationId);
        jdbc.update("DELETE FROM nabeh_conversation_turn WHERE conversation_key = ?", conversationId);
    }

    @Override
    public long conversationCount() {
        long now = clock.millis();
        jdbc.update("DELETE FROM nabeh_conversation_turn WHERE expires_at <= ?", timestamp(now));
        Long count = jdbc.queryForObject("SELECT COUNT(DISTINCT conversation_key) FROM nabeh_conversation_turn",
                Long.class);
        return count != null ? count : 0L;
    }

    private static Timestamp timestamp(long epochMillis) {
        return Timestamp.from(Instant.ofEpochMilli(epochMillis));
    }

    private static void validateKey(String conversationId) {
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        if (conversationId.length() > MAX_CONVERSATION_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "conversationId exceeds the persistence limit of " + MAX_CONVERSATION_KEY_LENGTH + " characters");
        }
    }

    private static void validateTurn(ConversationTurn turn) {
        if (turn.sql().length() > MAX_SQL_LENGTH) {
            throw new IllegalArgumentException(
                    "SQL text exceeds the persistence limit of " + MAX_SQL_LENGTH + " characters");
        }
        if (turn.question().length() > 4000) {
            throw new IllegalArgumentException("question exceeds the persistence limit of 4000 characters");
        }
        if (turn.explanation() != null && turn.explanation().length() > 4000) {
            throw new IllegalArgumentException("explanation exceeds the persistence limit of 4000 characters");
        }
        if (turn.answer() != null && turn.answer().length() > 4000) {
            throw new IllegalArgumentException("answer exceeds the persistence limit of 4000 characters");
        }
    }
}
