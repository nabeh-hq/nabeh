package io.github.nabehhq.nabeh.api;

import org.jspecify.annotations.Nullable;

/**
 * Pagination and continuation metadata attached to a {@link QueryResult}.
 *
 * @param offset
 *            0-based start offset of the returned rows
 * @param limit
 *            page size applied for this result
 * @param page
 *            1-based page number derived from {@code offset} and {@code limit}
 * @param hasMore
 *            {@code true} when at least one additional row exists beyond this page
 * @param nextCursor
 *            opaque cursor token for fetching the next page, or {@code null} when exhausted or capped
 * @param prevCursor
 *            opaque cursor token for fetching the previous page, or {@code null} when on the first page
 * @param continuation
 *            {@code true} when served via the deterministic continuation fast-path or {@code fetchPage}
 * @param continuationAction
 *            action label such as {@code NEXT_PAGE}, {@code NEXT_N}, {@code PREV_PAGE}, {@code GOTO_PAGE},
 *            {@code SHOW_ALL}, {@code CURSOR}, or {@code BOUNDARY}
 * @param rootQuestion
 *            original Turn 1 natural-language question (preserves Save, Schedule, Export, and Feedback)
 * @param rootSql
 *            clean Turn 1 sanitized SQL without OFFSET (preserves explicit {@code LIMIT N} and cache eviction)
 * @param explicitRowLimit
 *            {@code true} when the root question explicitly requested a bounded top-N limit
 * @param reportCursor
 *            opaque cursor token usable for zero-LLM streaming report handoff when reports are eligible
 * @param capReached
 *            {@code true} when the interactive offset ceiling prevents further pagination
 * @param reportRecommended
 *            {@code true} when ceiling/overflow was reached and full streaming report export is enabled and supported
 * @param deterministicSummary
 *            {@code Boolean.TRUE} when {@code answer} is a deterministic continuation summary eligible for client
 *            re-formatting during page merges; never {@code true} for LLM-synthesized answers
 * @param maxOffset
 *            interactive offset ceiling applied when computing this page or notice
 * @param boundaryCode
 *            canonical boundary/validation notice code when this page represents a boundary notice
 */
public record PageInfo(int offset, int limit, int page, boolean hasMore, @Nullable String nextCursor,
        @Nullable String prevCursor, boolean continuation, @Nullable String continuationAction,
        @Nullable String rootQuestion, @Nullable String rootSql, boolean explicitRowLimit,
        @Nullable String reportCursor, boolean capReached, boolean reportRecommended,
        @Nullable Boolean deterministicSummary, @Nullable Integer maxOffset, @Nullable BoundaryCode boundaryCode) {
}
