package io.github.nabehhq.nabeh.core.continuation;

import java.util.Objects;

import org.jspecify.annotations.Nullable;

/**
 * Server-side pagination state record stored per active query and isolated by {@code scopeKey}.
 */
public record PaginationCursorRecord(String cursorId, String scopeKey, @Nullable String conversationId,
        String rootQuestion, String rootSql, String baseSql, @Nullable String baseExplanation, String language,
        int defaultPageSize, int currentOffset, int lastReturnedCount, @Nullable Long totalRowCount, boolean hasMore,
        boolean scalarAggregate, boolean explicitRowLimit, boolean orderDeterministic, int consecutivePages,
        long createdAtMillis, long expiresAtMillis) {

    public PaginationCursorRecord {
        Objects.requireNonNull(cursorId, "cursorId must not be null");
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(rootQuestion, "rootQuestion must not be null");
        Objects.requireNonNull(rootSql, "rootSql must not be null");
        Objects.requireNonNull(baseSql, "baseSql must not be null");
        Objects.requireNonNull(language, "language must not be null");
    }

    public PaginationCursorRecord withPosition(int newOffset, int newReturnedCount, int newDefaultPageSize,
            @Nullable Long newTotalRowCount, boolean newHasMore, int newConsecutivePages, long newExpiresAtMillis) {
        return new PaginationCursorRecord(cursorId, scopeKey, conversationId, rootQuestion, rootSql, baseSql,
                baseExplanation, language, newDefaultPageSize, newOffset, newReturnedCount, newTotalRowCount,
                newHasMore, scalarAggregate, explicitRowLimit, orderDeterministic, newConsecutivePages, createdAtMillis,
                newExpiresAtMillis);
    }
}
