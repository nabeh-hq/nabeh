package io.github.nabehhq.nabeh.core.cache;

import java.util.List;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

/**
 * The generated statement stored in the query cache. Rows and the natural-language answer are not stored; a hit
 * re-executes this SQL.
 */
public record CachedSql(String sql, @Nullable String explanation, @Nullable String language, List<String> warnings) {
    public CachedSql {
        Objects.requireNonNull(sql, "sql must not be null");
        warnings = List.copyOf(warnings == null ? List.of() : warnings);
    }

    public CachedSql(String sql, @Nullable String explanation, @Nullable String language) {
        this(sql, explanation, language, List.of());
    }
}
