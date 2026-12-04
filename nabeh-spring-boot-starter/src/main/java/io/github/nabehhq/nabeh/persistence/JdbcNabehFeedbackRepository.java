package io.github.nabehhq.nabeh.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.nabehhq.nabeh.core.feedback.FeedbackEntry;
import io.github.nabehhq.nabeh.core.feedback.FeedbackRating;
import io.github.nabehhq.nabeh.core.feedback.NabehFeedbackRepository;

/**
 * JDBC-backed feedback repository shared across replicas. The table keeps at most {@code max-entries} rows; the oldest
 * are dropped after each save. A comment longer than the column is truncated, while an oversized question or SQL is
 * rejected.
 */
public class JdbcNabehFeedbackRepository implements NabehFeedbackRepository {

    static final String TABLE = "nabeh_feedback";
    static final int MAX_KEY_LENGTH = 512;
    static final int MAX_TEXT_LENGTH = 4000;
    static final int MAX_SQL_LENGTH = 8000;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final int maxEntries;

    public JdbcNabehFeedbackRepository(DataSource dataSource, int maxEntries) {
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("max-entries must be positive: " + maxEntries);
        }
        this.jdbc = new JdbcTemplate(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.maxEntries = maxEntries;
    }

    @Override
    public void save(FeedbackEntry entry) {
        Objects.requireNonNull(entry, "entry must not be null");
        validate(entry);
        String comment = entry.comment();
        if (comment != null && comment.length() > MAX_TEXT_LENGTH) {
            comment = comment.substring(0, MAX_TEXT_LENGTH);
        }
        String storedComment = comment;
        transactions.executeWithoutResult(status -> {
            jdbc.update("INSERT INTO nabeh_feedback "
                    + "(entry_id, conversation_key, actor_id, question, sql_text, rating, comment_text, created_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", entry.id(), entry.conversationId(), entry.actorId(),
                    entry.question(), entry.sql(), entry.rating().name(), storedComment, entry.timestampMillis());
            Long cutoff = cutoff();
            if (cutoff != null) {
                jdbc.update("DELETE FROM nabeh_feedback WHERE seq <= ?", cutoff);
            }
        });
    }

    /** Newest sequence number that falls outside the retained window, or null if none does. */
    private @Nullable Long cutoff() {
        try {
            return jdbc.queryForObject("SELECT seq FROM nabeh_feedback ORDER BY seq DESC LIMIT 1 OFFSET ?", Long.class,
                    maxEntries);
        } catch (EmptyResultDataAccessException ex) {
            return null;
        }
    }

    @Override
    public List<FeedbackEntry> findAll(int limit) {
        int effectiveLimit = Math.max(limit, 0);
        if (effectiveLimit == 0) {
            return List.of();
        }
        return jdbc.query(
                "SELECT entry_id, conversation_key, actor_id, question, sql_text, rating, comment_text, created_at "
                        + "FROM nabeh_feedback ORDER BY seq DESC LIMIT ?",
                (rs, rowNum) -> map(rs), effectiveLimit);
    }

    @Override
    public List<FeedbackEntry> findPositive(int limit) {
        int effectiveLimit = Math.max(limit, 0);
        if (effectiveLimit == 0) {
            return List.of();
        }
        return jdbc.query(
                "SELECT entry_id, conversation_key, actor_id, question, sql_text, rating, comment_text, created_at "
                        + "FROM nabeh_feedback WHERE rating = ? ORDER BY seq DESC LIMIT ?",
                (rs, rowNum) -> map(rs), FeedbackRating.POSITIVE.name(), effectiveLimit);
    }

    @Override
    public long count() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM nabeh_feedback", Long.class);
        return count != null ? count : 0L;
    }

    private static FeedbackEntry map(ResultSet rs) throws SQLException {
        return new FeedbackEntry(rs.getString("entry_id"), rs.getString("conversation_key"), rs.getString("actor_id"),
                rs.getString("question"), rs.getString("sql_text"), FeedbackRating.valueOf(rs.getString("rating")),
                rs.getString("comment_text"), rs.getLong("created_at"));
    }

    private static void validate(FeedbackEntry entry) {
        if (entry.id().length() > 64) {
            throw new IllegalArgumentException("feedback id exceeds the persistence limit of 64 characters");
        }
        if (entry.conversationId() != null && entry.conversationId().length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "conversationId exceeds the persistence limit of " + MAX_KEY_LENGTH + " characters");
        }
        if (entry.actorId() != null && entry.actorId().length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "actorId exceeds the persistence limit of " + MAX_KEY_LENGTH + " characters");
        }
        if (entry.question().length() > MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException(
                    "question exceeds the persistence limit of " + MAX_TEXT_LENGTH + " characters");
        }
        if (entry.sql().length() > MAX_SQL_LENGTH) {
            throw new IllegalArgumentException(
                    "SQL text exceeds the persistence limit of " + MAX_SQL_LENGTH + " characters");
        }
    }

}
