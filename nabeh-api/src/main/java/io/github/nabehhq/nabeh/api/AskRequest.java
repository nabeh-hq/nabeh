package io.github.nabehhq.nabeh.api;

import java.util.Objects;

import org.jspecify.annotations.Nullable;

/**
 * Request payload containing a natural language question and optional runtime context.
 *
 * @param question
 *            the natural-language question
 * @param timezone
 *            optional timezone override (e.g. "UTC", "Africa/Cairo")
 * @param conversationId
 *            optional conversation session identifier
 * @param useCache
 *            when false, skip the cache lookup and generate SQL again
 * @param synthesizeAnswer
 *            per-request answer control; {@code null} keeps the global {@code nabeh.answer.enabled} behavior
 * @param locale
 *            optional BCP 47 locale hint from the UI or caller (e.g. "en", "ar", "fr")
 */
public record AskRequest(String question, @Nullable String timezone, @Nullable String conversationId, boolean useCache,
        @Nullable Boolean synthesizeAnswer, @Nullable String locale) {
    public AskRequest {
        Objects.requireNonNull(question, "question must not be null");
        if (question.isBlank()) {
            throw new IllegalArgumentException("question must not be blank");
        }
    }

    public AskRequest(String question) {
        this(question, null, null, true, null, null);
    }

    public AskRequest(String question, @Nullable String timezone) {
        this(question, timezone, null, true, null, null);
    }

    public AskRequest(String question, @Nullable String timezone, @Nullable String conversationId) {
        this(question, timezone, conversationId, true, null, null);
    }

    public AskRequest(String question, @Nullable String timezone, @Nullable String conversationId, boolean useCache) {
        this(question, timezone, conversationId, useCache, null, null);
    }
}
