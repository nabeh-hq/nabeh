package io.github.nabehhq.nabeh.history;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.nabehhq.nabeh.api.CallerKeys;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.ColumnMeta;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.PageInfo;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.audit.AuditDraft;
import io.github.nabehhq.nabeh.core.continuation.ContinuationAnswerFormatter;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;
import io.github.nabehhq.nabeh.core.memory.ConversationTurn;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import io.github.nabehhq.nabeh.history.ChatHistoryException.Kind;
import io.github.nabehhq.nabeh.history.ChatHistoryStore.AppendResult;
import io.github.nabehhq.nabeh.history.ChatHistoryStore.DeletedChat;
import io.github.nabehhq.nabeh.history.ChatHistoryStore.PaginatedTurnRef;
import io.github.nabehhq.nabeh.history.ChatRecords.StoredTurn;
import io.github.nabehhq.nabeh.observe.NabehObservationKeys;
import io.github.nabehhq.nabeh.observe.NabehObservations;
import io.github.nabehhq.nabeh.observe.NabehSpanLink;
import io.github.nabehhq.nabeh.pipeline.ContinuationService;
import io.github.nabehhq.nabeh.pipeline.StoredCursorSnapshot;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import tools.jackson.databind.json.JsonMapper;

/**
 * Chat history for one process: the store, prompt-cache seeding, and the title job.
 */
public final class NabehChatHistory {

    private static final Logger log = LoggerFactory.getLogger(NabehChatHistory.class);
    private static final int MAX_CONVERSATION_ID = 128;

    private final ChatHistoryStore store;
    private final NabehProperties properties;
    private final @Nullable NabehConversationMemory memory;
    private final @Nullable ChatTitleNamer titles;
    private final ExecutorService titleExecutor;
    private final ObservationRegistry observationRegistry;
    private final @Nullable ContinuationService continuationService;
    private final JsonMapper json = JsonMapper.builder().build();

    public NabehChatHistory(ChatHistoryStore store, NabehProperties properties,
            @Nullable NabehConversationMemory memory, @Nullable ChatTitleNamer titles,
            @Nullable ObservationRegistry observationRegistry) {
        this(store, properties, memory, titles, observationRegistry, null);
    }

    public NabehChatHistory(ChatHistoryStore store, NabehProperties properties,
            @Nullable NabehConversationMemory memory, @Nullable ChatTitleNamer titles,
            @Nullable ObservationRegistry observationRegistry, @Nullable ContinuationService continuationService) {
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.memory = memory;
        this.titles = titles;
        this.titleExecutor = Executors.newVirtualThreadPerTaskExecutor();
        this.observationRegistry = NabehObservations.registry(observationRegistry);
        this.continuationService = continuationService;
    }

    public ChatHistoryStore store() {
        return store;
    }

    public Instant clock() {
        return store.clock();
    }

    /**
     * Best-effort history write. Returns the {@code X-Nabeh-Chat-History} value, or null when no write was attempted.
     */
    public @Nullable String recordAsk(AuditDraft draft, @Nullable QueryResult result, @Nullable Instant askedAt) {
        CallerScope scope = draft.scope();
        String conversationId = draft.request().conversationId();
        if (!draft.shouldCreateHistoryChat()) {
            return null;
        }
        if (CallerScope.ANONYMOUS.equals(scope) || conversationId == null || conversationId.isBlank()) {
            return null;
        }
        if (conversationId.length() > MAX_CONVERSATION_ID) {
            log.warn("Chat history skipped for actor {} because conversationId length {} exceeds {}", scope.actorId(),
                    conversationId.length(), MAX_CONVERSATION_ID);
            return "skipped";
        }
        if (askedAt == null) {
            return "failed";
        }
        try {
            StoredTurn turn = toTurn(draft, result);
            AppendResult appended = store.append(scope, conversationId, askedAt, turn);
            if (appended.created() && properties.getChatHistory().getTitle().isEnabled() && titles != null) {
                scheduleTitle(scope, conversationId, turn.question(), turn.explanation(),
                        NabehSpanLink.capture(observationRegistry));
            }
            if ("skipped".equals(appended.header())) {
                clearMemory(scope, conversationId);
            }
            return appended.header();
        } catch (Exception ex) {
            log.warn("Chat history write failed; the answer is still returned: {}", ex.toString());
            return "failed";
        }
    }

    private static final int MAX_CAS_ATTEMPTS = 4;

    /**
     * Best-effort in-place sync of the turn that owns {@code cursorRecord.cursorId()} after an inline page fetch. The
     * turn keeps its displayed page pinned; the loaded span (including backward fetches), high-water mark, total, and
     * deterministic continuation summary prose stay in sync.
     */
    public void recordPageAdvance(CallerScope scope, PaginationCursorRecord cursorRecord,
            @Nullable PageInfo fetchedPage, int fetchedCount, @Nullable Long reconciledTotal) {
        if (fetchedPage == null || cursorRecord.conversationId() == null) {
            return;
        }
        syncTurn(scope, cursorRecord.conversationId(), cursorRecord.cursorId(), (snap, ref) -> {
            StoredCursorSnapshot updated = snap.withCursorAdvance(fetchedPage.offset(), fetchedCount, reconciledTotal,
                    fetchedPage.hasMore(), fetchedPage.capReached(), fetchedPage.reportRecommended());
            int existingRows = ref.rowCount() != null ? ref.rowCount() : 0;
            int startOffset = updated.effectiveLoadedStartOffset();
            int highWaterEnd = updated.currentOffset() + updated.lastReturnedCount();
            int spanRows = Math.max(0, highWaterEnd - startOffset);
            int rows = Math.max(existingRows, spanRows);
            boolean rangeChanged = startOffset != snap.effectiveLoadedStartOffset()
                    || updated.currentOffset() != snap.currentOffset()
                    || updated.lastReturnedCount() != snap.lastReturnedCount() || updated.hasMore() != snap.hasMore()
                    || updated.capReached() != snap.capReached();
            String updatedAnswer = null;
            if (rangeChanged && updated.continuation() && properties.getAnswer().isEnabled()
                    && !properties.getContinuation().isSynthesizeAnswer()) {
                int configuredMaxOffset = properties.getContinuation().getMaxOffset();
                int maxOffset = configuredMaxOffset > 0 ? configuredMaxOffset : Integer.MAX_VALUE;
                updatedAnswer = continuationService.formatMessage(updated.language(),
                        ContinuationAnswerFormatter.pageSummary(startOffset, spanRows, updated.totalRowCount(),
                                updated.hasMore(), updated.capReached(), updated.reportRecommended(), maxOffset));
            }
            return new TurnUpdate(updated, rows, ref.previewTruncated() || rows > existingRows, updatedAnswer);
        });
    }

    /** Best-effort sync after a caller (MCP byte-capping) served fewer rows than fetched. */
    public void recordServedRowsSync(CallerScope scope, String conversationId, String cursorId, int offset,
            int servedCount) {
        syncTurn(scope, conversationId, cursorId, (snap, ref) -> {
            StoredCursorSnapshot updated = snap.withSyncedServedRows(offset, servedCount);
            int rows = offset >= snap.displayOffset() ? Math.max(0, (offset + servedCount) - snap.displayOffset())
                    : (ref.rowCount() != null ? ref.rowCount() : 0);
            return new TurnUpdate(updated, rows, true, null);
        });
    }

    private record TurnUpdate(StoredCursorSnapshot snapshot, int rowCount, boolean previewTruncated,
            @Nullable String answer) {
    }

    private void syncTurn(CallerScope scope, String conversationId, String cursorId,
            BiFunction<StoredCursorSnapshot, PaginatedTurnRef, TurnUpdate> compute) {
        if (continuationService == null) {
            return;
        }
        try {
            Optional<PaginatedTurnRef> found = store.findPaginatedTurnByCursorId(scope, conversationId, cursorId);
            for (int attempt = 0; attempt < MAX_CAS_ATTEMPTS && found.isPresent(); attempt++) {
                PaginatedTurnRef ref = found.get();
                StoredCursorSnapshot existing = continuationService.deserializeSnapshot(ref.paginationJson());
                if (existing == null) {
                    return;
                }
                TurnUpdate update = compute.apply(existing, ref);
                int existingRows = ref.rowCount() != null ? ref.rowCount() : 0;
                if (update.snapshot().equals(existing) && update.rowCount() == existingRows
                        && update.previewTruncated() == ref.previewTruncated() && update.answer() == null) {
                    return;
                }
                String serialized = continuationService.serializeSnapshot(update.snapshot());
                if (serialized == null) {
                    return;
                }
                if (store.updateTurnPagination(scope, conversationId, ref.messageId(), ref.paginationVersion(),
                        update.rowCount(), update.previewTruncated(), serialized, update.answer())) {
                    return;
                }
                found = store.findPaginatedTurnByMessageId(scope, conversationId, ref.messageId());
            }
        } catch (RuntimeException ex) {
            log.warn("Chat history pagination sync failed; the page is still returned: {}", ex.toString());
        }
    }

    public void continueChat(CallerScope scope, String conversationId, boolean restore) {
        boolean memoryActive = properties.getMemory().isEnabled() && memory != null;
        boolean contActive = properties.getContinuation().isEnabled() && continuationService != null;
        if (!memoryActive && !contActive) {
            return;
        }
        if (restore && !store.restoreContext(scope, conversationId)) {
            throw new ChatHistoryException(Kind.NOT_FOUND, "Chat not found");
        }
        if (memoryActive) {
            int max = Math.max(1, properties.getMemory().getMaxTurns());
            List<StoredTurn> seed = store.seedTurns(scope, conversationId, max);
            String key = CallerKeys.conversation(scope, conversationId);
            try {
                memory.clear(key);
                for (StoredTurn turn : seed) {
                    memory.addTurn(key, new ConversationTurn(turn.question(), Objects.requireNonNull(turn.sql(), "sql"),
                            turn.explanation(), turn.answer(), turn.createdAt().toEpochMilli()));
                }
            } catch (RuntimeException ex) {
                log.warn("Continuing the chat failed after the transcript was loaded: {}", ex.toString());
                try {
                    memory.clear(key);
                } catch (RuntimeException ignored) {
                    log.warn("Prompt memory could not be cleared after a failed continue: {}", ignored.toString());
                }
                throw new ChatHistoryException(Kind.MEMORY_CLEAR_FAILED, "Continuing the chat failed");
            }
        }
        if (contActive) {
            try {
                store.latestInContextTurn(scope, conversationId).map(StoredTurn::paginationJson)
                        .map(continuationService::deserializeSnapshot)
                        .ifPresentOrElse(snap -> continuationService.restoreFromSnapshot(scope, conversationId, snap),
                                () -> continuationService.clearConversation(scope, conversationId));
            } catch (RuntimeException ex) {
                log.warn("Restoring continuation cursor from history failed: {}", ex.toString());
            }
        }
    }

    public void clearContext(CallerScope scope, String conversationId) {
        boolean memoryActive = properties.getMemory().isEnabled() && memory != null;
        boolean contActive = properties.getContinuation().isEnabled() && continuationService != null;
        if (!memoryActive && !contActive) {
            return;
        }
        if (!store.markContextCleared(scope, conversationId)) {
            throw new ChatHistoryException(Kind.NOT_FOUND, "Chat not found");
        }
        clearContinuationCursor(scope, conversationId);
        if (!memoryActive) {
            return;
        }
        try {
            memory.clear(CallerKeys.conversation(scope, conversationId));
        } catch (RuntimeException ex) {
            log.warn("Clear context stored the timestamp but memory clear failed: {}", ex.toString());
            throw new ChatHistoryException(Kind.MEMORY_CLEAR_FAILED, "Prompt context could not be cleared");
        }
    }

    public boolean delete(CallerScope scope, String conversationId) {
        boolean removed = store.delete(scope, conversationId);
        if (removed) {
            clearMemory(scope, conversationId);
            clearContinuationCursor(scope, conversationId);
        }
        return removed;
    }

    public int sweep(Instant cutoff, int limit) {
        int removed = 0;
        for (DeletedChat chat : store.expired(cutoff, limit)) {
            if (store.delete(chat.scope(), chat.conversationId())) {
                clearMemory(chat.scope(), chat.conversationId());
                clearContinuationCursor(chat.scope(), chat.conversationId());
                removed++;
            }
        }
        return removed;
    }

    /** Stops title generation. In-flight calls are given a moment to finish. */
    public void close() {
        titleExecutor.shutdown();
        try {
            if (!titleExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                titleExecutor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            titleExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private void scheduleTitle(CallerScope scope, String conversationId, String question, @Nullable String explanation,
            @Nullable NabehSpanLink askLink) {
        titleExecutor.submit(() -> {
            Observation observation = NabehObservations.start(observationRegistry, NabehObservationKeys.CHAT_TITLE,
                    askLink);
            try (Observation.Scope ignored = observation.openScope()) {
                String title = titles.title(question, explanation);
                if (title != null && !title.isBlank()) {
                    store.replaceGeneratedTitle(scope, conversationId, title);
                }
            } catch (Exception ex) {
                observation.error(ex);
                log.warn("Chat title generation failed; the placeholder title stays: {}", ex.toString());
            } finally {
                observation.stop();
            }
        });
    }

    private void clearMemory(CallerScope scope, String conversationId) {
        if (memory == null) {
            return;
        }
        try {
            memory.clear(CallerKeys.conversation(scope, conversationId));
        } catch (RuntimeException ex) {
            log.warn("Conversation memory clear failed for a removed chat: {}", ex.toString());
        }
    }

    private void clearContinuationCursor(CallerScope scope, String conversationId) {
        if (continuationService == null) {
            return;
        }
        try {
            continuationService.clearConversation(scope, conversationId);
        } catch (RuntimeException ex) {
            log.warn("Continuation cursor clear failed: {}", ex.getMessage());
        }
    }

    private StoredTurn toTurn(AuditDraft draft, @Nullable QueryResult result) {
        String errorCode = null;
        String errorMessage = null;
        if (!draft.succeeded() && draft.error() != null) {
            Throwable error = draft.error();
            if (error instanceof NabehException nabeh) {
                errorCode = nabeh.getErrorCode();
            }
            errorMessage = error.getMessage();
            if (errorMessage != null && errorMessage.length() > 2000) {
                errorMessage = errorMessage.substring(0, 2000);
            }
        }
        Preview preview = draft.succeeded() ? preview(result) : Preview.none();
        return new StoredTurn(null, draft.request().question(), draft.succeeded() ? "SUCCESS" : "ERROR", draft.sql(),
                draft.explanation(), draft.succeeded() ? draft.answer() : null, errorCode, errorMessage,
                draft.rowCount(), preview.truncated(), preview.json(), null, draft.isContinuation(),
                draft.paginationJson(), draft.cursorId(), 0);
    }

    private Preview preview(@Nullable QueryResult result) {
        if (result == null) {
            return Preview.none();
        }
        int rowCap = properties.getChatHistory().getPreviewRows();
        int byteCap = properties.getChatHistory().getPreviewBytes();
        List<Map<String, String>> columns = new ArrayList<>();
        for (ColumnMeta column : result.columns()) {
            columns.add(Map.of("name", column.name(), "typeName", column.typeName()));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        boolean truncated = result.rows().size() > rowCap;
        int last = Math.min(rowCap, result.rows().size());
        for (int i = 0; i < last; i++) {
            rows.add(result.rows().get(i));
            String json = write(columns, rows);
            if (json.getBytes(StandardCharsets.UTF_8).length > byteCap) {
                rows.remove(rows.size() - 1);
                truncated = true;
                break;
            }
        }
        if (rows.isEmpty() && !result.rows().isEmpty()) {
            truncated = true;
        }
        return new Preview(write(columns, rows), truncated);
    }

    private String write(List<Map<String, String>> columns, List<Map<String, Object>> rows) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("columns", columns);
        body.put("rows", rows);
        return json.writeValueAsString(body);
    }

    private record Preview(@Nullable String json, boolean truncated) {
        static Preview none() {
            return new Preview(null, false);
        }
    }

    /** Short title from the question. Null leaves the placeholder. */
    @FunctionalInterface
    public interface ChatTitleNamer {
        @Nullable
        String title(String question, @Nullable String explanation);
    }
}
