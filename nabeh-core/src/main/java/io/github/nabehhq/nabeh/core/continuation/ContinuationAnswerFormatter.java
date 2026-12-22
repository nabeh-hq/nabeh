package io.github.nabehhq.nabeh.core.continuation;

import java.util.LinkedHashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.BoundaryCode;
import io.github.nabehhq.nabeh.core.i18n.MessageRef;

/**
 * Deterministic key-and-argument resolver for continuation page summaries and boundary notices.
 * <p>
 * Returns {@link MessageRef} values rather than formatted strings so {@code nabeh-core} stays free of ICU4J and all
 * backend formatting runs through a single {@code IcuMessageFormatter} in {@code nabeh-spring-boot-starter}.
 */
public final class ContinuationAnswerFormatter {

    private ContinuationAnswerFormatter() {
    }

    public static MessageRef pageSummary(int offset, int returnedCount, @Nullable Long totalRowCount, boolean hasMore,
            boolean capReached, boolean reportRecommended, int maxOffset) {
        return pageSummary(offset, returnedCount, totalRowCount, hasMore, capReached, reportRecommended, maxOffset,
                false);
    }

    public static MessageRef pageSummary(int offset, int returnedCount, @Nullable Long totalRowCount, boolean hasMore,
            boolean capReached, boolean reportRecommended, int maxOffset, boolean scalarAggregate) {
        if (returnedCount == 0) {
            return alreadyExhausted(totalRowCount, scalarAggregate);
        }

        long start = (long) offset + 1L;
        long end = (long) offset + returnedCount;
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("offset", offset);
        args.put("returnedCount", returnedCount);
        args.put("start", start);
        args.put("end", end);
        args.put("maxOffset", maxOffset);
        if (totalRowCount != null) {
            args.put("total", totalRowCount);
        }

        String key = pageSummaryKey(offset, returnedCount, totalRowCount, hasMore, capReached, reportRecommended,
                scalarAggregate);
        return MessageRef.of(key, args);
    }

    /**
     * Evaluates the normative 6-branch page-summary predicate matched by {@code page-summary-cases.json} and the
     * Angular SPA's {@code ChatService.loadPage}.
     */
    public static String pageSummaryKey(int offset, int returnedCount, @Nullable Long totalRowCount, boolean hasMore,
            boolean capReached, boolean reportRecommended, boolean scalarAggregate) {
        if (returnedCount == 0) {
            if (scalarAggregate) {
                return "continuation.exhausted.scalar";
            }
            return totalRowCount != null ? "continuation.exhausted.rowsWithTotal" : "continuation.exhausted.rows";
        }
        if (capReached) {
            if (reportRecommended) {
                return totalRowCount != null ? "continuation.pageSummary.capReachedReportWithTotal"
                        : "continuation.pageSummary.capReachedReport";
            }
            return totalRowCount != null ? "continuation.pageSummary.capReachedNarrowWithTotal"
                    : "continuation.pageSummary.capReachedNarrow";
        }
        if (!hasMore) {
            if (offset == 0) {
                return "continuation.pageSummary.all";
            }
            return totalRowCount != null ? "continuation.pageSummary.finalWithTotal" : "continuation.pageSummary.final";
        }
        return totalRowCount != null ? "continuation.pageSummary.moreWithTotal" : "continuation.pageSummary.more";
    }

    public static MessageRef alreadyExhausted(@Nullable Long totalRowCount, boolean scalarAggregate) {
        if (scalarAggregate) {
            return MessageRef.of("continuation.exhausted.scalar");
        }
        if (totalRowCount != null) {
            return MessageRef.of("continuation.exhausted.rowsWithTotal", Map.of("total", totalRowCount));
        }
        return MessageRef.of("continuation.exhausted.rows");
    }

    public static MessageRef pageOutOfRange(int targetPage, @Nullable Long totalRowCount, int pageSize) {
        if (totalRowCount != null && totalRowCount > 0 && pageSize > 0) {
            long totalPages = (totalRowCount + pageSize - 1L) / pageSize;
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("targetPage", targetPage);
            args.put("totalPages", totalPages);
            args.put("total", totalRowCount);
            return MessageRef.of("continuation.boundary.pageOutOfRangeWithTotal", args);
        }
        return MessageRef.of("continuation.boundary.pageOutOfRange", Map.of("targetPage", targetPage));
    }

    public static MessageRef alreadyFirstPage(int firstPageSize) {
        return MessageRef.of("continuation.boundary.alreadyFirstPage", Map.of("end", Math.max(1, firstPageSize)));
    }

    public static MessageRef noActiveQuery() {
        return MessageRef.of("continuation.boundary.noActiveQuery");
    }

    public static MessageRef invalidNumber() {
        return MessageRef.of("continuation.boundary.invalidNumber");
    }

    public static MessageRef invalidCountTooLarge(int maxLimit) {
        return MessageRef.of("continuation.boundary.countTooLarge", Map.of("maxLimit", maxLimit));
    }

    public static MessageRef showAllCeiling(int ceiling, int maxOffset, boolean reportRecommended) {
        boolean hasCap = maxOffset < Integer.MAX_VALUE;
        String variant = reportRecommended ? (hasCap ? "reportWithCap" : "report")
                : (hasCap ? "narrowWithCap" : "narrow");
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("ceiling", ceiling);
        args.put("variant", variant);
        if (hasCap) {
            args.put("maxOffset", maxOffset);
        }
        return MessageRef.of("continuation.boundary.showAllCeiling", args);
    }

    public static MessageRef capExceeded(int maxOffset, boolean reportRecommended) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("maxOffset", maxOffset);
        args.put("report", reportRecommended ? "yes" : "no");
        return MessageRef.of("continuation.boundary.capExceeded", args);
    }

    /**
     * Exhaustive {@link BoundaryCode} catalog-key mapping for tests and callers inspecting a code directly.
     */
    public static String boundaryKey(BoundaryCode code, boolean hasTotal, boolean scalarAggregate) {
        return switch (code) {
            case NO_ACTIVE_QUERY -> "continuation.boundary.noActiveQuery";
            case INVALID_NUMBER -> "continuation.boundary.invalidNumber";
            case COUNT_TOO_LARGE -> "continuation.boundary.countTooLarge";
            case EXHAUSTED -> scalarAggregate ? "continuation.exhausted.scalar"
                    : (hasTotal ? "continuation.exhausted.rowsWithTotal" : "continuation.exhausted.rows");
            case PAGE_OUT_OF_RANGE ->
                    hasTotal ? "continuation.boundary.pageOutOfRangeWithTotal" : "continuation.boundary.pageOutOfRange";
            case ALREADY_FIRST_PAGE -> "continuation.boundary.alreadyFirstPage";
            case SHOW_ALL_CEILING -> "continuation.boundary.showAllCeiling";
            case CAP_EXCEEDED -> "continuation.boundary.capExceeded";
        };
    }
}
