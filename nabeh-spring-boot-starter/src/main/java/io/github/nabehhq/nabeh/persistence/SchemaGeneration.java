package io.github.nabehhq.nabeh.persistence;

import java.util.Objects;

/**
 * Fingerprint of the schema index generation currently stored in a shared store.
 *
 * @param catalogName
 *            the semantic catalog name
 * @param fingerprint
 *            schema fingerprint
 * @param modelId
 *            embedding model identifier
 * @param dimensions
 *            embedding dimensions
 * @param documentCount
 *            number of indexed documents
 * @param updatedAtEpochMillis
 *            when the marker was written
 */
public record SchemaGeneration(String catalogName, String fingerprint, String modelId, int dimensions,
        int documentCount, long updatedAtEpochMillis) {
    public SchemaGeneration {
        Objects.requireNonNull(catalogName, "catalogName must not be null");
        Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        Objects.requireNonNull(modelId, "modelId must not be null");
    }

    /**
     * Whether this generation still matches the current catalog and embedding model.
     */
    public boolean matches(String fingerprint, String modelId, int dimensions) {
        return documentCount > 0 && this.fingerprint.equals(fingerprint) && this.modelId.equals(modelId)
                && this.dimensions == dimensions;
    }
}
