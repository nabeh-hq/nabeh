package io.github.nabehhq.nabeh.pipeline;

import java.util.LinkedHashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import io.github.nabehhq.nabeh.api.PageInfo;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;

/**
 * Serialization snapshot persisted in {@code nabeh_chat_message.pagination_json} so chat-history continuation restores
 * the full {@link PaginationCursorRecord} (including internal {@code baseSql}, {@code rootSql},
 * {@code defaultPageSize}, and {@code orderDeterministic}) without exposing {@code baseSql} on transcript HTTP
 * responses.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record StoredCursorSnapshot(@Nullable String cursorId, String rootQuestion, String rootSql, String baseSql,
        @Nullable String baseExplanation, String language, int defaultPageSize, int displayOffset, int currentOffset,
        int lastReturnedCount, int page, @Nullable Long totalRowCount, boolean hasMore, boolean scalarAggregate,
        boolean explicitRowLimit, boolean orderDeterministic, boolean continuation, @Nullable String continuationAction,
        boolean capReached, boolean reportRecommended, @Nullable Integer loadedStartOffset) {

    public StoredCursorSnapshot(@Nullable String cursorId, String rootQuestion, String rootSql, String baseSql,
            @Nullable String baseExplanation, String language, int defaultPageSize, int displayOffset,
            int currentOffset, int lastReturnedCount, int page, @Nullable Long totalRowCount, boolean hasMore,
            boolean scalarAggregate, boolean explicitRowLimit, boolean orderDeterministic, boolean continuation,
            @Nullable String continuationAction, boolean capReached, boolean reportRecommended) {
        this(cursorId, rootQuestion, rootSql, baseSql, baseExplanation, language, defaultPageSize, displayOffset,
                currentOffset, lastReturnedCount, page, totalRowCount, hasMore, scalarAggregate, explicitRowLimit,
                orderDeterministic, continuation, continuationAction, capReached, reportRecommended, displayOffset);
    }

    public int effectiveLoadedStartOffset() {
        return loadedStartOffset != null ? loadedStartOffset : displayOffset;
    }

    public static StoredCursorSnapshot from(PaginationCursorRecord record, PageInfo pageInfo) {
        return new StoredCursorSnapshot(record.cursorId(), record.rootQuestion(), record.rootSql(), record.baseSql(),
                record.baseExplanation(), record.language(), record.defaultPageSize(), pageInfo.offset(),
                pageInfo.offset(), record.lastReturnedCount(), pageInfo.page(), record.totalRowCount(),
                pageInfo.hasMore(), record.scalarAggregate(), record.explicitRowLimit(), record.orderDeterministic(),
                pageInfo.continuation(), pageInfo.continuationAction(), pageInfo.capReached(),
                pageInfo.reportRecommended(), pageInfo.offset());
    }

    /**
     * Snapshot for boundary-notice turns: never owns a cursor and never reports more rows.
     */
    public static StoredCursorSnapshot forBoundaryNotice(PaginationCursorRecord record, PageInfo pageInfo) {
        return forBoundaryNotice(record, pageInfo, record.language());
    }

    /**
     * Snapshot for boundary-notice turns using the turn's resolved language.
     */
    public static StoredCursorSnapshot forBoundaryNotice(PaginationCursorRecord record, PageInfo pageInfo,
            String language) {
        return new StoredCursorSnapshot(null, record.rootQuestion(), record.rootSql(), record.baseSql(),
                record.baseExplanation(), language, record.defaultPageSize(), pageInfo.offset(), pageInfo.offset(), 0,
                pageInfo.page(), record.totalRowCount(), false, record.scalarAggregate(), record.explicitRowLimit(),
                record.orderDeterministic(), true, pageInfo.continuationAction(), pageInfo.capReached(),
                pageInfo.reportRecommended(), pageInfo.offset());
    }

    /**
     * Applies an inline page fetch while keeping the turn's displayed page pinned, tracking the monotonic lowest loaded
     * offset for backward fetches, and advancing the high-water mark monotonically.
     */
    public StoredCursorSnapshot withCursorAdvance(int fetchedOffset, int fetchedCount, @Nullable Long reconciledTotal,
            boolean sliceHasMore, boolean sliceCapReached, boolean sliceReportRecommended) {
        int nextLoadedStart = Math.min(effectiveLoadedStartOffset(), Math.max(0, fetchedOffset));
        boolean advancesHighWater = fetchedOffset >= this.currentOffset
                && (long) fetchedOffset + fetchedCount >= (long) this.currentOffset + this.lastReturnedCount;
        if (advancesHighWater) {
            return new StoredCursorSnapshot(cursorId, rootQuestion, rootSql, baseSql, baseExplanation, language,
                    defaultPageSize, displayOffset, fetchedOffset, fetchedCount, page, reconciledTotal, sliceHasMore,
                    scalarAggregate, explicitRowLimit, orderDeterministic, continuation, continuationAction,
                    sliceCapReached, sliceReportRecommended || (this.reportRecommended && sliceHasMore),
                    nextLoadedStart);
        }
        return new StoredCursorSnapshot(cursorId, rootQuestion, rootSql, baseSql, baseExplanation, language,
                defaultPageSize, displayOffset, currentOffset, lastReturnedCount, page,
                reconciledTotal != null ? reconciledTotal : totalRowCount, hasMore, scalarAggregate, explicitRowLimit,
                orderDeterministic, continuation, continuationAction, capReached, reportRecommended, nextLoadedStart);
    }

    /**
     * Reconciles served rows after a caller (such as MCP byte-capping) returned fewer rows than fetched.
     */
    public StoredCursorSnapshot withSyncedServedRows(int offset, int servedCount) {
        return new StoredCursorSnapshot(cursorId, rootQuestion, rootSql, baseSql, baseExplanation, language,
                defaultPageSize, displayOffset, offset, servedCount, page, totalRowCount, true, scalarAggregate,
                explicitRowLimit, orderDeterministic, continuation, continuationAction, capReached, reportRecommended,
                effectiveLoadedStartOffset());
    }

    /**
     * Public transcript projection (excludes internal {@code baseSql} and transient cursor tokens).
     */
    public Map<String, Object> toPublicPageMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("offset", displayOffset);
        map.put("limit", defaultPageSize);
        map.put("page", page);
        map.put("hasMore", hasMore);
        map.put("nextCursor", null);
        map.put("prevCursor", null);
        map.put("continuation", continuation);
        map.put("continuationAction", continuationAction);
        map.put("rootQuestion", rootQuestion);
        map.put("rootSql", rootSql);
        map.put("explicitRowLimit", explicitRowLimit);
        map.put("reportCursor", null);
        map.put("capReached", capReached);
        map.put("reportRecommended", reportRecommended);
        return map;
    }
}
