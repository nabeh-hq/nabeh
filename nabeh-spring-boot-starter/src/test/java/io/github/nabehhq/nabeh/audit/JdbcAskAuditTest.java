package io.github.nabehhq.nabeh.audit;

import java.time.Instant;
import java.util.UUID;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.nabehhq.nabeh.api.AskOrigin;

import static org.assertj.core.api.Assertions.assertThat;

class JdbcAskAuditTest {

    private JdbcAskAudit audit;

    @BeforeEach
    void setUp() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:audit-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        audit = new JdbcAskAudit(dataSource);
        createAuditTable(dataSource);
    }

    private static void createAuditTable(DataSource dataSource) {
        new JdbcTemplate(dataSource).execute("""
                CREATE TABLE IF NOT EXISTS nabeh_ask_audit (
                    audit_id VARCHAR(64) NOT NULL PRIMARY KEY,
                    session_id VARCHAR(128),
                    tenant_id VARCHAR(256),
                    actor_id VARCHAR(512) NOT NULL,
                    question TEXT NOT NULL,
                    sql_text TEXT,
                    explanation TEXT,
                    answer TEXT,
                    language VARCHAR(16),
                    outcome VARCHAR(16) NOT NULL,
                    cancelled BOOLEAN NOT NULL,
                    error_type VARCHAR(128),
                    error_message VARCHAR(2000),
                    row_count INT,
                    cached BOOLEAN NOT NULL,
                    use_cache BOOLEAN NOT NULL,
                    answer_requested VARCHAR(8) NOT NULL,
                    origin VARCHAR(16) NOT NULL,
                    warnings_json TEXT,
                    stage_timings_json TEXT,
                    timezone VARCHAR(64),
                    created_at TIMESTAMP NOT NULL
                )
                """);
    }

    @Test
    void roundTripKeepsTheSessionAndDropsResultCells() {
        Instant first = Instant.parse("2026-11-01T08:00:00Z");
        Instant second = Instant.parse("2026-11-01T08:00:01Z");
        audit.record(sample("a", "conv-1", null, "admin", "first question", first));
        audit.record(sample("b", "conv-1", null, "admin", "second question", second));
        audit.record(sample("c", "conv-1", "other-tenant", "admin", "other tenant", first));

        assertThat(audit.list()).filteredOn(
                row -> row.tenantId() == null && "admin".equals(row.actorId()) && "conv-1".equals(row.sessionId()))
                .extracting(AskAuditRecord::question).containsExactly("first question", "second question");

        AskAuditRecord row = audit.list().get(0);
        assertThat(row.sqlText()).isEqualTo("SELECT 1");
        assertThat(row.explanation()).isEqualTo("because");
        assertThat(row.answer()).isEqualTo("one");
        assertThat(row.outcome()).isEqualTo(AskAuditOutcome.SUCCESS);
        assertThat(row.rowCount()).isEqualTo(1);
        assertThat(row.useCache()).isFalse();
        assertThat(row.answerRequested()).isEqualTo(AnswerRequested.FALSE);
        assertThat(row.origin()).isEqualTo(AskOrigin.REST);
        assertThat(row.toString()).doesNotContain("150.00");
    }

    @Test
    void oversizedSessionIdIsStoredNullAndTheQuestionRemains() {
        audit.record(
                sample("long", "s".repeat(129), null, "admin", "still here", Instant.parse("2026-11-01T09:00:00Z")));

        AskAuditRecord row = audit.list().get(0);
        assertThat(row.sessionId()).isNull();
        assertThat(row.question()).isEqualTo("still here");
    }

    @Test
    void retentionRemovesOnlyOlderRows() {
        Instant old = Instant.parse("2026-01-01T00:00:00Z");
        Instant fresh = Instant.parse("2026-11-01T00:00:00Z");
        audit.record(sample("old", "conv", null, "admin", "old", old));
        audit.record(sample("fresh", "conv", null, "admin", "fresh", fresh));

        assertThat(audit.deleteExpired(Instant.parse("2026-06-01T00:00:00Z"))).isEqualTo(1);
        assertThat(audit.list()).extracting(AskAuditRecord::question).containsExactly("fresh");
    }

    private static AskAuditRecord sample(String id, String sessionId, String tenantId, String actorId, String question,
            Instant createdAt) {
        return new AskAuditRecord(id, sessionId, tenantId, actorId, question, "SELECT 1", "because", "one", "en",
                AskAuditOutcome.SUCCESS, false, null, null, 1, false, false, AnswerRequested.FALSE, AskOrigin.REST,
                null, "{\"PLAN\":4}", "Africa/Cairo", createdAt);
    }
}
