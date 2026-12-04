package io.github.nabehhq.nabeh.core.semantic.linking;

/**
 * Mode of schema rendering into the generation prompt.
 */
public enum SelectionMode {
    /**
     * Renders every non-denied table, column, join, term, and verified query.
     */
    FULL,

    /**
     * Renders a bounded subset selected by hybrid vector and keyword retrieval.
     */
    LINKED,

    /**
     * Degraded fallback mode rendering compact table summaries and catalog index.
     */
    COMPACT
}
