package io.github.nabehhq.nabeh.audit;

import java.time.Instant;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.AskOrigin;

/**
 * One ask. Result cells are intentionally absent: an analysis of the generated response uses {@code rowCount}, not the
 * customer's rows.
 */
public record AskAuditRecord(String auditId, @Nullable String sessionId, @Nullable String tenantId, String actorId,
        String question, @Nullable String sqlText, @Nullable String explanation, @Nullable String answer,
        @Nullable String language, AskAuditOutcome outcome, boolean cancelled, @Nullable String errorType,
        @Nullable String errorMessage, @Nullable Integer rowCount, boolean cached, boolean useCache,
        AnswerRequested answerRequested, AskOrigin origin, @Nullable String warningsJson,
        @Nullable String stageTimingsJson, @Nullable String timezone, Instant createdAt) {
    public AskAuditRecord {
        Objects.requireNonNull(auditId, "auditId must not be null");
        Objects.requireNonNull(actorId, "actorId must not be null");
        Objects.requireNonNull(question, "question must not be null");
        Objects.requireNonNull(outcome, "outcome must not be null");
        Objects.requireNonNull(answerRequested, "answerRequested must not be null");
        Objects.requireNonNull(origin, "origin must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
    }
}
