package io.github.nabehhq.nabeh.audit;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Column limits applied at the write, so both stores keep the same row shape.
 */
final class AskAuditRecords {

    static final int MAX_SESSION_ID = 128;

    private AskAuditRecords() {
    }

    /**
     * A session id longer than the column is stored as null. The question is kept. The log names the actor and the
     * length, not the id.
     */
    static AskAuditRecord fit(AskAuditRecord record, Logger log) {
        String sessionId = record.sessionId();
        if (sessionId == null || sessionId.length() <= MAX_SESSION_ID) {
            return record;
        }
        log.warn("Ask audit session id for actor {} is {} characters and was stored as null", record.actorId(),
                sessionId.length());
        return copy(record, null);
    }

    private static AskAuditRecord copy(AskAuditRecord record, @Nullable String sessionId) {
        return new AskAuditRecord(record.auditId(), sessionId, record.tenantId(), record.actorId(), record.question(),
                record.sqlText(), record.explanation(), record.answer(), record.language(), record.outcome(),
                record.cancelled(), record.errorType(), record.errorMessage(), record.rowCount(), record.cached(),
                record.useCache(), record.answerRequested(), record.origin(), record.warningsJson(),
                record.stageTimingsJson(), record.timezone(), record.createdAt());
    }
}
