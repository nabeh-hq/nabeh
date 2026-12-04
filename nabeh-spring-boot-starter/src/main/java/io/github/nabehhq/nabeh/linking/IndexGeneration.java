package io.github.nabehhq.nabeh.linking;

import java.util.Map;
import java.util.Objects;

import io.github.nabehhq.nabeh.core.semantic.linking.SchemaFragment;

/**
 * Immutable snapshot of a published schema index generation.
 */
public record IndexGeneration(String fingerprint, String catalogName, long publishedTimestamp, int documentCount,
        Map<String, SchemaFragment> catalog) {
    public IndexGeneration {
        Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        Objects.requireNonNull(catalogName, "catalogName must not be null");
        catalog = catalog != null ? Map.copyOf(catalog) : Map.of();
    }
}
