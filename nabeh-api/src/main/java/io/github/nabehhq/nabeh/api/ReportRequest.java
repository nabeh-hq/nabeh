package io.github.nabehhq.nabeh.api;

import org.jspecify.annotations.Nullable;

/**
 * Report generation request. Carries no Jackson annotations; JSON binding happens in {@code ReportDtos} in the starter
 * module.
 *
 * @param question
 *            the natural-language question to export (may be omitted when {@code cursor} is provided)
 * @param format
 *            "csv" or "xlsx"
 * @param conversationId
 *            optional conversation to reuse context
 * @param timezone
 *            optional IANA zone id, defaults to UTC
 * @param cursor
 *            optional pagination cursor for zero-LLM full-data streaming export
 */
public record ReportRequest(@Nullable String question, @Nullable String format, @Nullable String conversationId,
        @Nullable String timezone, @Nullable String cursor) {
    public ReportRequest(String question, @Nullable String format, @Nullable String conversationId,
            @Nullable String timezone) {
        this(question, format, conversationId, timezone, null);
    }
}
