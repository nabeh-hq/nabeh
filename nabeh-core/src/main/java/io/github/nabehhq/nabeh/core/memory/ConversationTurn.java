package io.github.nabehhq.nabeh.core.memory;

import java.util.Objects;

import org.jspecify.annotations.Nullable;

/**
 * Represents a single question-to-SQL conversational turn.
 *
 * @param question
 *            the user's natural language question
 * @param sql
 *            the validated SQL generated for this turn
 * @param explanation
 *            optional LLM reasoning or explanation
 * @param answer
 *            optional synthesized natural language answer
 * @param timestampMillis
 *            creation timestamp in epoch milliseconds
 */
public record ConversationTurn(String question, String sql, @Nullable String explanation, @Nullable String answer,
        long timestampMillis) {
    public ConversationTurn {
        Objects.requireNonNull(question, "question must not be null");
        Objects.requireNonNull(sql, "sql must not be null");
    }

    public ConversationTurn(String question, String sql, @Nullable String explanation, @Nullable String answer) {
        this(question, sql, explanation, answer, System.currentTimeMillis());
    }
}
