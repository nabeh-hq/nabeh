package io.github.nabehhq.nabeh.properties;

import java.util.Locale;

import org.jspecify.annotations.Nullable;

/**
 * Selects the backing store for conversation memory, feedback, the query cache or the schema index.
 */
public enum NabehStoreType {
    MEMORY, JDBC, REDIS;

    /**
     * Parses a configured store token. Empty means {@link #MEMORY}; unknown tokens fail startup.
     */
    public static NabehStoreType from(@Nullable String value) {
        if (value == null) {
            return MEMORY;
        }
        String token = value.trim();
        if (token.isEmpty()) {
            return MEMORY;
        }
        try {
            return valueOf(token.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "Unknown Nabeh store '" + value + "'. Supported values are memory, jdbc, redis.", ex);
        }
    }
}
