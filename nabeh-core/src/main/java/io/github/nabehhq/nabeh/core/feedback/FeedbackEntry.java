package io.github.nabehhq.nabeh.core.feedback;

import java.util.Objects;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

/**
 * Record representing user feedback on an executed query.
 *
 * @param id
 *            unique identifier for the feedback entry
 * @param conversationId
 *            optional conversation identifier
 * @param actorId
 *            optional authenticated actor identifier
 * @param question
 *            the original user question
 * @param sql
 *            the generated SQL query
 * @param rating
 *            positive or negative rating
 * @param comment
 *            optional user comment or correction
 * @param timestampMillis
 *            submission timestamp in epoch milliseconds
 */
public record FeedbackEntry(String id, @Nullable String conversationId, @Nullable String actorId, String question,
        String sql, FeedbackRating rating, @Nullable String comment, long timestampMillis) {
    public FeedbackEntry {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(question, "question must not be null");
        Objects.requireNonNull(sql, "sql must not be null");
        Objects.requireNonNull(rating, "rating must not be null");
    }

    public FeedbackEntry(String id, @Nullable String conversationId, String question, String sql, FeedbackRating rating,
            @Nullable String comment, long timestampMillis) {
        this(id, conversationId, null, question, sql, rating, comment, timestampMillis);
    }

    public FeedbackEntry(String question, String sql, FeedbackRating rating, @Nullable String comment) {
        this(UUID.randomUUID().toString(), null, null, question, sql, rating, comment, System.currentTimeMillis());
    }

    public FeedbackEntry(@Nullable String conversationId, String question, String sql, FeedbackRating rating,
            @Nullable String comment) {
        this(UUID.randomUUID().toString(), conversationId, null, question, sql, rating, comment,
                System.currentTimeMillis());
    }

    public FeedbackEntry(@Nullable String conversationId, @Nullable String actorId, String question, String sql,
            FeedbackRating rating, @Nullable String comment) {
        this(UUID.randomUUID().toString(), conversationId, actorId, question, sql, rating, comment,
                System.currentTimeMillis());
    }
}
