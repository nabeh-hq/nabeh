package io.github.nabehhq.nabeh.core.semantic;

/**
 * Execution limits defined inside the semantic layer.
 */
public record SemanticSettings(int defaultLimit, int maxLimit) {
    public static final int DEFAULT_LIMIT_VALUE = 100;
    public static final int DEFAULT_MAX_LIMIT_VALUE = 1000;

    public SemanticSettings() {
        this(DEFAULT_LIMIT_VALUE, DEFAULT_MAX_LIMIT_VALUE);
    }

    public SemanticSettings(Integer defaultLimit, Integer maxLimit) {
        this(defaultLimit != null && defaultLimit > 0 ? defaultLimit : DEFAULT_LIMIT_VALUE,
                maxLimit != null && maxLimit > 0 ? maxLimit : DEFAULT_MAX_LIMIT_VALUE);
    }
}
