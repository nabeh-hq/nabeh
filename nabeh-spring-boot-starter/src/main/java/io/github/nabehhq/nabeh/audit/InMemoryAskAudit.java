package io.github.nabehhq.nabeh.audit;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Process-local audit for a deployment with no writable persistence datasource. Rows do not survive a restart. Each
 * expiry batch takes the same lock as append, then releases it, so a sweep does not block recording for the whole
 * history. {@link #list()} does not expire rows.
 */
public class InMemoryAskAudit implements AskAudit {

    private static final Logger log = LoggerFactory.getLogger(InMemoryAskAudit.class);
    private static final int BATCH = 1000;

    private final Object lock = new Object();
    private final List<AskAuditRecord> rows = new ArrayList<>();

    @Override
    public void record(AskAuditRecord record) {
        AskAuditRecord fitted = AskAuditRecords.fit(record, log);
        synchronized (lock) {
            rows.add(fitted);
        }
    }

    @Override
    public int deleteExpired(Instant cutoff) {
        int removed = 0;
        while (true) {
            int batch;
            synchronized (lock) {
                batch = 0;
                Iterator<AskAuditRecord> iterator = rows.iterator();
                while (iterator.hasNext() && batch < BATCH) {
                    if (iterator.next().createdAt().isBefore(cutoff)) {
                        iterator.remove();
                        batch++;
                    }
                }
            }
            removed += batch;
            if (batch < BATCH) {
                return removed;
            }
        }
    }

    @Override
    public List<AskAuditRecord> list() {
        synchronized (lock) {
            return rows.stream()
                    .sorted(Comparator.comparing(AskAuditRecord::createdAt).thenComparing(AskAuditRecord::auditId))
                    .toList();
        }
    }
}
