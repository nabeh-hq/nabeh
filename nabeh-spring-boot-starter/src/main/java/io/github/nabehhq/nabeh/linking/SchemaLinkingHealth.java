package io.github.nabehhq.nabeh.linking;

import java.util.Objects;

/**
 * Health snapshot of schema linking for Actuator.
 */
public record SchemaLinkingHealth(SchemaLinkingStatus status, int indexedDocuments, String fingerprint,
        int embeddingDimensions, String storeScope, String storeType) {
    public SchemaLinkingHealth {
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        Objects.requireNonNull(storeScope, "storeScope must not be null");
        Objects.requireNonNull(storeType, "storeType must not be null");
    }

    /**
     * Backwards-compatible constructor for callers that only report the scope.
     */
    public SchemaLinkingHealth(SchemaLinkingStatus status, int indexedDocuments, String fingerprint,
            int embeddingDimensions, String storeScope) {
        this(status, indexedDocuments, fingerprint, embeddingDimensions, storeScope, "memory");
    }
}
