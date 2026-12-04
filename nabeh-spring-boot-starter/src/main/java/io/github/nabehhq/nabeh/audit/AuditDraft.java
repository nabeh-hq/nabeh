package io.github.nabehhq.nabeh.audit;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.AskOrigin;
import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.InvalidSqlException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner.PlannedSql;

/**
 * Mutable notes for a single {@code ask}. {@link #toRecord} is called once, from {@code finally}, whether the ask
 * succeeded or failed.
 */
public final class AuditDraft {

    private static final int MAX_ERROR_MESSAGE = 2000;

    private final AskRequest request;
    private final CallerScope scope;
    private final AskOrigin origin;
    private @Nullable String sql;
    private @Nullable String explanation;
    private @Nullable String language;
    private final List<String> warnings = new ArrayList<>();
    private final Map<Stage, Long> timings = new EnumMap<>(Stage.class);
    private @Nullable String answer;
    private @Nullable Integer rowCount;
    private boolean cached;
    private boolean success;
    private boolean cancelled;
    private @Nullable Throwable error;
    private boolean continuation;
    private boolean createHistoryChat = true;
    private @Nullable String paginationJson;
    private @Nullable String cursorId;

    public AuditDraft(AskRequest request, CallerScope scope, AskOrigin origin) {
        this.request = Objects.requireNonNull(request, "request must not be null");
        this.scope = Objects.requireNonNull(scope, "scope must not be null");
        this.origin = origin == null ? AskOrigin.INTERNAL : origin;
    }

    /** Remember the latest plan. Later plans replace the SQL and merge timings. */
    public void notePlanned(PlannedSql planned) {
        sql = planned.sql();
        explanation = planned.explanation();
        language = planned.detectedLanguage();
        cached = planned.cached();
        warnings.addAll(planned.warnings());
        timings.putAll(planned.stageTimings());
    }

    public void noteRowCount(int rowCount) {
        this.rowCount = rowCount;
    }

    public void succeed(@Nullable String answer, Map<Stage, Long> stageTimings, List<String> accumulatedWarnings,
            boolean cached) {
        this.success = true;
        this.answer = answer;
        this.cached = cached;
        this.timings.clear();
        this.timings.putAll(stageTimings);
        this.warnings.clear();
        this.warnings.addAll(accumulatedWarnings);
    }

    public void noteContinuation(String sql, @Nullable String explanation, @Nullable String language, int rowCount,
            @Nullable String answer, Map<Stage, Long> stageTimings, List<String> warnings,
            @Nullable String paginationJson) {
        this.sql = sql;
        this.explanation = explanation;
        this.language = language;
        this.rowCount = rowCount;
        this.continuation = true;
        this.paginationJson = paginationJson;
        succeed(answer, stageTimings, warnings, false);
    }

    public void noteBoundaryNotice(@Nullable String sql, @Nullable String explanation, @Nullable String language,
            @Nullable String answer, boolean createHistoryChat, @Nullable String paginationJson) {
        this.sql = sql;
        this.explanation = explanation;
        this.language = language;
        this.continuation = true;
        this.createHistoryChat = createHistoryChat;
        this.paginationJson = paginationJson;
        this.success = true;
        this.answer = answer;
    }

    public void notePaginationJson(@Nullable String paginationJson) {
        this.paginationJson = paginationJson;
    }

    /** Cursor owned by this data-producing turn ({@code null} for errors and boundary notices). */
    public void noteCursorId(@Nullable String cursorId) {
        this.cursorId = cursorId;
    }

    public void fail(Throwable error) {
        this.error = error;
        this.success = false;
        if (sql == null) {
            if (error instanceof InvalidSqlException invalid && invalid.getSql() != null) {
                sql = invalid.getSql();
            } else if (error instanceof GuardRejectedException guard && guard.getSql() != null) {
                sql = guard.getSql();
            }
        }
        if (error instanceof NabehException nabeh && "QUERY_CANCELLED".equals(nabeh.getErrorCode())) {
            cancelled = true;
        }
    }

    public AskAuditRecord toRecord(Instant createdAt) {
        String message = null;
        String type = null;
        if (!success && error != null) {
            type = error.getClass().getSimpleName();
            message = error.getMessage();
            if (message != null && message.length() > MAX_ERROR_MESSAGE) {
                message = message.substring(0, MAX_ERROR_MESSAGE);
            }
        }
        return new AskAuditRecord(UUID.randomUUID().toString(), blankToNull(request.conversationId()),
                blankToNull(scope.tenantId()), scope.actorId(), request.question(), blankToNull(sql),
                blankToNull(explanation), success ? blankToNull(answer) : null, blankToNull(language),
                success ? AskAuditOutcome.SUCCESS : AskAuditOutcome.ERROR, cancelled, type, message, rowCount, cached,
                request.useCache(), answerRequested(request), origin, AuditJson.warnings(warnings),
                AuditJson.timings(timings), blankToNull(request.timezone()), createdAt);
    }

    public AskRequest request() {
        return request;
    }

    public CallerScope scope() {
        return scope;
    }

    public boolean succeeded() {
        return success;
    }

    public @Nullable Throwable error() {
        return error;
    }

    public @Nullable String sql() {
        return sql;
    }

    public @Nullable String explanation() {
        return explanation;
    }

    public @Nullable String answer() {
        return answer;
    }

    public @Nullable Integer rowCount() {
        return rowCount;
    }

    public boolean isContinuation() {
        return continuation;
    }

    public boolean shouldCreateHistoryChat() {
        return createHistoryChat;
    }

    public @Nullable String paginationJson() {
        return paginationJson;
    }

    public @Nullable String cursorId() {
        return cursorId;
    }

    private static AnswerRequested answerRequested(AskRequest request) {
        if (request.synthesizeAnswer() == null) {
            return AnswerRequested.DEFAULT;
        }
        return request.synthesizeAnswer() ? AnswerRequested.TRUE : AnswerRequested.FALSE;
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
