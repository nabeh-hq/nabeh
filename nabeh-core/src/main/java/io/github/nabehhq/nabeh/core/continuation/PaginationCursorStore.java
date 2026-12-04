package io.github.nabehhq.nabeh.core.continuation;

import java.util.Optional;

import org.jspecify.annotations.Nullable;

/**
 * Thread-safe store for active and card-scoped {@link PaginationCursorRecord} instances, isolated by {@code scopeKey}.
 */
public interface PaginationCursorStore {

    /**
     * Persists a newly created cursor record. When {@code markActive} is {@code true} and
     * {@code record.conversationId()} is non-null, any previously active cursor for the same
     * {@code (scopeKey, conversationId)} is marked inactive (while staying fetchable by {@code cursorId} until TTL).
     */
    void save(PaginationCursorRecord record, boolean markActive);

    /**
     * Finds the active cursor for {@code (scopeKey, conversationId)}, returning empty when absent or expired.
     */
    Optional<PaginationCursorRecord> findActive(String scopeKey, String conversationId);

    /**
     * Finds a cursor by {@code (scopeKey, cursorId)}, returning empty when absent or expired.
     */
    Optional<PaginationCursorRecord> findById(String scopeKey, String cursorId);

    /**
     * Atomically advances cursor coordinates (subject to a monotonic high-water guard when {@code updateActivePosition}
     * is {@code false}), increments {@code consecutivePages}, and returns the updated record.
     *
     * @return the updated record, or empty when the cursor is missing or expired
     */
    Optional<PaginationCursorRecord> advanceAndGet(String scopeKey, String cursorId, int newOffset, int returnedCount,
            int pageSize, @Nullable Long totalRowCount, boolean hasMore, boolean updateActivePosition,
            long newExpiresAtMillis);

    /**
     * Reconciles {@code currentOffset}/{@code lastReturnedCount} after a caller (such as MCP byte-capping) served fewer
     * rows than fetched.
     */
    void syncServedRows(String scopeKey, String cursorId, int offset, int servedCount);

    /**
     * Removes or invalidates all cursors belonging to {@code (scopeKey, conversationId)}.
     */
    void clearConversation(String scopeKey, String conversationId);

    /**
     * Deletes up to {@code batchLimit} expired records as of {@code nowEpochMillis}.
     */
    int deleteExpired(long nowEpochMillis, int batchLimit);
}
