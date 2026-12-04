package io.github.nabehhq.nabeh.pipeline;

import org.jspecify.annotations.Nullable;

/**
 * Extracted candidate SQL and metadata parsed from the LLM generation response.
 *
 * @param sql
 *            candidate SQL statement
 * @param explanation
 *            optional LLM reasoning or explanation
 * @param detectedLanguage
 *            detected language ("en" or "ar")
 */
public record SqlCandidate(String sql, @Nullable String explanation, String detectedLanguage) {
}
