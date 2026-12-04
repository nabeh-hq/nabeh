package io.github.nabehhq.nabeh.persistence;

import org.jspecify.annotations.Nullable;

/**
 * Records which schema index generation is already published in a shared store.
 * <p>
 * The marker is an optimisation: a replica that finds a matching marker skips embedding and re-publishing the whole
 * catalog. It is never the source of truth for retrieval.
 */
public interface SchemaGenerationMarker {

    /**
     * Read the marker for a catalog, or {@code null} when none exists or it cannot be read.
     */
    @Nullable
    SchemaGeneration read(String catalogName);

    /**
     * Write or replace the marker for a catalog.
     */
    void write(SchemaGeneration generation);

    /**
     * Remove the marker for a catalog. Implementations may treat this as best effort.
     */
    default void clear(String catalogName) {
    }
}
