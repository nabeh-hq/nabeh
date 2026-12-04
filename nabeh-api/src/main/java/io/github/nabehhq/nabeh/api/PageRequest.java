package io.github.nabehhq.nabeh.api;

import java.util.Objects;

import org.jspecify.annotations.Nullable;

/**
 * Request payload for cursor-based deterministic pagination without invoking the Text-to-SQL LLM.
 *
 * @param cursor
 *            opaque v1 pagination cursor returned by a prior {@link QueryResult}
 * @param pageSize
 *            optional page size override (clamped to server bounds)
 * @param synthesizeAnswer
 *            per-request answer control; {@code null} keeps the configured behavior
 */
public record PageRequest(String cursor, @Nullable Integer pageSize, @Nullable Boolean synthesizeAnswer) {
    public PageRequest {
        Objects.requireNonNull(cursor, "cursor must not be null");
        if (cursor.isBlank()) {
            throw new IllegalArgumentException("cursor must not be blank");
        }
    }

    public PageRequest(String cursor) {
        this(cursor, null, null);
    }

    public PageRequest(String cursor, @Nullable Integer pageSize) {
        this(cursor, pageSize, null);
    }
}
