package io.github.nabehhq.nabeh.web;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import io.github.nabehhq.nabeh.api.AskRequest;

/**
 * Incoming HTTP request body for /ask and /ask/stream endpoints. Explicitly ignores unknown fields (such as client-side
 * fastMode flags) and prevents client-spoofed actor identity.
 *
 * @param synthesizeAnswer
 *            per-request answer control; absent keeps today's behavior
 * @param locale
 *            optional BCP 47 locale hint from the UI or caller (e.g. "en", "ar", "fr")
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AskHttpRequest(String question, @Nullable String timezone, @Nullable String conversationId,
        @Nullable Boolean useCache, @Nullable Boolean synthesizeAnswer, @Nullable String locale) {
    public AskHttpRequest(String question, @Nullable String timezone, @Nullable String conversationId,
            @Nullable Boolean useCache, @Nullable Boolean synthesizeAnswer) {
        this(question, timezone, conversationId, useCache, synthesizeAnswer, null);
    }

    public AskRequest toAskRequest() {
        return new AskRequest(question, timezone, conversationId, useCache == null || useCache, synthesizeAnswer,
                locale);
    }
}
