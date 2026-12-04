package io.github.nabehhq.nabeh.audit;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.AskOrigin;

import static org.assertj.core.api.Assertions.assertThat;

class InMemoryAskAuditTest {

    @Test
    void sweepDropsExpiredRowsAndListDoesNot() {
        InMemoryAskAudit audit = new InMemoryAskAudit();
        audit.record(row("old", Instant.now().minus(Duration.ofDays(100))));
        audit.record(row("fresh", Instant.now()));

        assertThat(audit.list()).hasSize(2);
        assertThat(new AskAuditRetention(audit, Duration.ofDays(90), Duration.ofHours(1)).sweep()).isEqualTo(1);
        assertThat(audit.list()).extracting(AskAuditRecord::question).containsExactly("fresh");
    }

    @Test
    void sweepDropsMoreThanOneBatchAndStillAcceptsAFreshRow() {
        InMemoryAskAudit audit = new InMemoryAskAudit();
        Instant old = Instant.now().minus(Duration.ofDays(100));
        for (int i = 0; i < 1001; i++) {
            audit.record(row("old-" + i, old.plusMillis(i)));
        }
        audit.record(row("fresh", Instant.now()));

        assertThat(new AskAuditRetention(audit, Duration.ofDays(90), Duration.ofHours(1)).sweep()).isEqualTo(1001);
        assertThat(audit.list()).extracting(AskAuditRecord::question).containsExactly("fresh");
    }

    @Test
    void zeroRetentionRemovesNothing() {
        InMemoryAskAudit audit = new InMemoryAskAudit();
        audit.record(row("old", Instant.now().minus(Duration.ofDays(400))));
        AskAuditRetention retention = new AskAuditRetention(audit, Duration.ZERO, Duration.ofHours(1));
        retention.start();

        assertThat(retention.sweep()).isZero();
        assertThat(audit.list()).hasSize(1);
        retention.stop();
    }

    private static AskAuditRecord row(String question, Instant createdAt) {
        return new AskAuditRecord(question + "-id", "conv", null, "admin", question, null, null, null, null,
                AskAuditOutcome.ERROR, false, "NabehException", "failed", null, false, true, AnswerRequested.DEFAULT,
                AskOrigin.INTERNAL, null, null, null, createdAt);
    }
}
