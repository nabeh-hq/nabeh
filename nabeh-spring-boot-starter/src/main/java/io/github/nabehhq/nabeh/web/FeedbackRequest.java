package io.github.nabehhq.nabeh.web;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Payload for submitting user feedback on generated SQL or answers.
 */
@NullMarked
public record FeedbackRequest(String question, String sql, String rating, @Nullable String userComment,
        @Nullable String correction) {
    public FeedbackRequest(String question, String sql, String rating) {
        this(question, sql, rating, null, null);
    }
}
