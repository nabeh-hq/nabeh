package io.github.nabehhq.nabeh.web;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.InvalidCursorException;
import io.github.nabehhq.nabeh.api.PageRequest;

/**
 * HTTP request payload for {@code POST /nabeh/api/ask/page}.
 */
public record PageHttpRequest(@Nullable String cursor, @Nullable Integer pageSize, @Nullable Boolean synthesizeAnswer) {

    public PageRequest toPageRequest() {
        if (cursor == null || cursor.isBlank()) {
            throw new InvalidCursorException("Pagination cursor is missing");
        }
        return new PageRequest(cursor.trim(), pageSize, synthesizeAnswer);
    }
}
