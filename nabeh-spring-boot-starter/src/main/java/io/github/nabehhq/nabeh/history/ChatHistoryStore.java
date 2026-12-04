package io.github.nabehhq.nabeh.history;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.history.ChatRecords.ChatList;
import io.github.nabehhq.nabeh.history.ChatRecords.StoredTurn;
import io.github.nabehhq.nabeh.history.ChatRecords.Transcript;

/**
 * Caller-scoped chats and turns. JDBC and the in-memory store share this contract.
 */
public interface ChatHistoryStore {

    Instant clock();

    AppendResult append(CallerScope scope, String conversationId, Instant askedAt, StoredTurn turn);

    ChatList list(CallerScope scope, int limit, @Nullable String cursor, @Nullable String query);

    Transcript transcript(CallerScope scope, String conversationId, int limit, @Nullable String before);

    void patch(CallerScope scope, String conversationId, @Nullable String title, @Nullable Boolean pinned);

    /** False when this caller has no such chat. A delete writes a tombstone. */
    boolean delete(CallerScope scope, String conversationId);

    /** Sets {@code context_cleared_at}. False when the chat is missing. */
    boolean markContextCleared(CallerScope scope, String conversationId);

    /** Clears {@code context_cleared_at} without moving {@code updated_at}. False when missing. */
    boolean restoreContext(CallerScope scope, String conversationId);

    List<StoredTurn> seedTurns(CallerScope scope, String conversationId, int maxTurns);

    /** Returns the most recent in-context successful turn that recorded pagination metadata, if any. */
    default Optional<StoredTurn> latestInContextTurn(CallerScope scope, String conversationId) {
        return Optional.empty();
    }

    /**
     * Narrow lookup (never reads {@code preview_json}) of the successful data turn that owns {@code cursorId} in this
     * conversation, honouring the context-cleared boundary.
     */
    Optional<PaginatedTurnRef> findPaginatedTurnByCursorId(CallerScope scope, String conversationId, String cursorId);

    /** Narrow lookup of a single turn by id, used to re-read the version after a lost compare-and-set. */
    Optional<PaginatedTurnRef> findPaginatedTurnByMessageId(CallerScope scope, String conversationId, String messageId);

    /**
     * Atomic optimistic-lock update of a turn's pagination state. Returns false when {@code expectedPaginationVersion}
     * no longer matches (or the turn is gone); the caller re-reads and retries.
     */
    default boolean updateTurnPagination(CallerScope scope, String conversationId, String messageId,
            int expectedPaginationVersion, int rowCount, boolean previewTruncated, String paginationJson) {
        return updateTurnPagination(scope, conversationId, messageId, expectedPaginationVersion, rowCount,
                previewTruncated, paginationJson, null);
    }

    /**
     * Atomic optimistic-lock update of a turn's pagination state and optional updated deterministic answer prose.
     * Passing {@code null} for {@code answer} leaves the stored answer untouched.
     */
    boolean updateTurnPagination(CallerScope scope, String conversationId, String messageId,
            int expectedPaginationVersion, int rowCount, boolean previewTruncated, String paginationJson,
            @Nullable String answer);

    /**
     * Up to {@code limit} chats whose {@code updated_at} is before {@code cutoff}, oldest first. Does not delete them.
     */
    List<DeletedChat> expired(Instant cutoff, int limit);

    /** Replaces a generated title only while the caller has not renamed the chat. */
    boolean replaceGeneratedTitle(CallerScope scope, String conversationId, String title);

    record PaginatedTurnRef(String messageId, @Nullable Integer rowCount, boolean previewTruncated,
            String paginationJson, int paginationVersion) {
    }

    record AppendResult(String header, boolean created) {
        public static AppendResult stored(boolean created) {
            return new AppendResult("stored", created);
        }

        public static AppendResult skipped() {
            return new AppendResult("skipped", false);
        }
    }

    record DeletedChat(CallerScope scope, String conversationId) {
    }
}
