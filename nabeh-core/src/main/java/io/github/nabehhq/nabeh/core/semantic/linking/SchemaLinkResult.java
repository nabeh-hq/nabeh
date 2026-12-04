package io.github.nabehhq.nabeh.core.semantic.linking;

import java.util.Objects;

/**
 * Result produced by a {@link SchemaLinker}.
 */
public record SchemaLinkResult(SchemaPromptSelection selection, String planHint, String summary, String resultStatus) {
    public SchemaLinkResult {
        Objects.requireNonNull(selection, "selection must not be null");
        Objects.requireNonNull(planHint, "planHint must not be null");
        Objects.requireNonNull(summary, "summary must not be null");
        Objects.requireNonNull(resultStatus, "resultStatus must not be null");
    }

    public static SchemaLinkResult of(SchemaPromptSelection selection, String planHint, String summary,
            String resultStatus) {
        return new SchemaLinkResult(selection, planHint, summary, resultStatus);
    }
}
