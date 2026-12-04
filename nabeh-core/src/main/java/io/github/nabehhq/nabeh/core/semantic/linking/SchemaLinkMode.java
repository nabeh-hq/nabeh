package io.github.nabehhq.nabeh.core.semantic.linking;

/**
 * Operating mode for embeddings-based schema linking.
 */
public enum SchemaLinkMode {
    /**
     * Automatically links when table count exceeds threshold; uses full render on small schemas.
     */
    AUTO,

    /**
     * Always performs linking even on small schemas.
     */
    ALWAYS,

    /**
     * Never performs linking; always emits full schema prompt.
     */
    NEVER;

    public static SchemaLinkMode fromString(String value) {
        if (value == null || value.isBlank()) {
            return AUTO;
        }
        return switch (value.trim().toLowerCase()) {
            case "never" -> NEVER;
            case "always" -> ALWAYS;
            default -> AUTO;
        };
    }
}
