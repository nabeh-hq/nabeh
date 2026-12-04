package io.github.nabehhq.nabeh.savedquery.repository;

import java.util.Objects;

import io.github.nabehhq.nabeh.api.SavedQuery;

/**
 * Storage row for a saved-query favorite: the public read model plus the SHA-256 of the exact stored statement
 * ({@code sql_hash}, §5.1). The hash never leaves the service — it backs per-creator dedupe on save and the
 * read-redaction verdict cache.
 *
 * @param query
 *            public read model
 * @param sqlHash
 *            SHA-256 hex of the exact stored SQL (after trim + one trailing {@code ;} is dropped; whitespace inside
 *            literals is preserved)
 */
public record SavedQueryRecord(SavedQuery query, String sqlHash) {

    public SavedQueryRecord {
        Objects.requireNonNull(query, "query must not be null");
        Objects.requireNonNull(sqlHash, "sqlHash must not be null");
    }
}
