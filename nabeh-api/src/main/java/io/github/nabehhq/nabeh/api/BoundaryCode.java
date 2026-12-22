package io.github.nabehhq.nabeh.api;

/**
 * Canonical, locale-independent code identifying a continuation boundary or validation notice.
 * <p>
 * UI clients match on this enum instead of parsing localized prose in {@link QueryResult#answer()}.
 */
public enum BoundaryCode {
    NO_ACTIVE_QUERY, INVALID_NUMBER, COUNT_TOO_LARGE, EXHAUSTED, PAGE_OUT_OF_RANGE, ALREADY_FIRST_PAGE,
    SHOW_ALL_CEILING, CAP_EXCEEDED
}
