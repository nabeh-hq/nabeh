package io.github.nabehhq.nabeh.audit;

import java.time.Instant;
import java.util.List;

/**
 * Append-only log of asks. A failed {@link #record} must not fail the ask; the caller catches that. There is no
 * application read API: {@link #list()} exists for tests and for the retention sweep's own bookkeeping.
 */
public interface AskAudit {

    void record(AskAuditRecord record);

    /**
     * Deletes rows with {@code created_at} strictly before {@code cutoff}, in batches of 1000, and returns how many
     * rows were removed.
     */
    int deleteExpired(Instant cutoff);

    /** Every retained row, ordered by {@code created_at} then {@code audit_id}. */
    List<AskAuditRecord> list();
}
