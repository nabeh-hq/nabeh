package io.github.nabehhq.nabeh.cache;

import java.util.Objects;

/**
 * Identifies the static context of cached queries: the semantic layer fingerprint and the AI model ID.
 */
public record CacheIdentity(String semanticFingerprint, String modelId) {
    public CacheIdentity {
        Objects.requireNonNull(semanticFingerprint, "semanticFingerprint must not be null");
        Objects.requireNonNull(modelId, "modelId must not be null");
    }

    public static final CacheIdentity DEFAULT = new CacheIdentity("default", "unspecified");
}
