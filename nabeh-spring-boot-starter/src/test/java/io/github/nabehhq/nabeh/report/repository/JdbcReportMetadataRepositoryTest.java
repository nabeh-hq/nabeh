package io.github.nabehhq.nabeh.report.repository;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportMetadata;
import io.github.nabehhq.nabeh.api.ReportOrigin;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.report.support.ReportFixtures;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdbcReportMetadataRepositoryTest {

    private final Instant base = Instant.parse("2026-10-25T12:00:00Z");
    private JdbcReportMetadataRepository repository;

    @BeforeEach
    void setUp() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:reports-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        repository = new JdbcReportMetadataRepository(dataSource);
        createReportsTable(dataSource);
    }

    @Test
    void saveAndFindOwnedRoundTripsAllFields() {
        ReportRecord record = ReportFixtures
                .withIdempotency(
                        new ReportRecord(ReportFixtures.metadata("rep-1", "tenant-1", "alice", ReportStatus.QUEUED,
                                ReportStage.QUEUED, base), "hashed/rep-1.csv", null, "Europe/Berlin", "conv-1"),
                        "key-1");

        repository.save(record);
        ReportRecord found = repository.findOwned("tenant-1", "alice", "rep-1").orElseThrow();

        assertThat(found.reportId()).isEqualTo("rep-1");
        assertThat(found.tenantId()).isEqualTo("tenant-1");
        assertThat(found.actorId()).isEqualTo("alice");
        assertThat(found.question()).isEqualTo("question rep-1");
        assertThat(found.format().id()).isEqualTo("csv");
        assertThat(found.status()).isEqualTo(ReportStatus.QUEUED);
        assertThat(found.storageKey()).isEqualTo("hashed/rep-1.csv");
        assertThat(found.idempotencyKey()).isEqualTo("key-1");
        assertThat(found.timezone()).isEqualTo("Europe/Berlin");
        assertThat(found.conversationId()).isEqualTo("conv-1");
        assertThat(found.createdAt()).isEqualTo(base);
        assertThat(found.expiresAt()).isEqualTo(base.plusSeconds(86_400));

        assertThat(repository.findOwned("tenant-1", "bob", "rep-1")).isEmpty();
        assertThat(repository.findOwned("tenant-2", "alice", "rep-1")).isEmpty();
    }

    @Test
    void duplicateIdempotencyKeyIsRejectedAndFirstRowSurvives() {
        repository.save(
                ReportFixtures.withIdempotency(ReportFixtures.queued("rep-1", "tenant-1", "alice", base), "key-1"));

        assertThatThrownBy(() -> repository.save(ReportFixtures
                .withIdempotency(ReportFixtures.queued("rep-2", "tenant-1", "alice", base.plusSeconds(1)), "key-1")))
                        .isInstanceOf(ReportIdempotencyConflictException.class);

        assertThat(repository.findById("rep-2")).isEmpty();
        assertThat(repository.findByIdempotencyKey("tenant-1", "alice", "key-1")).get()
                .extracting(ReportRecord::reportId).isEqualTo("rep-1");
        // A NULL idempotency key never dedupes.
        repository.save(ReportFixtures.queued("rep-3", "tenant-1", "alice", base.plusSeconds(2)));
        repository.save(ReportFixtures.queued("rep-4", "tenant-1", "alice", base.plusSeconds(3)));
        assertThat(repository.findById("rep-3")).isPresent();
        assertThat(repository.findById("rep-4")).isPresent();
    }

    @Test
    void casTransitionAndProgressHonorStatus() {
        repository.save(ReportFixtures.queued("rep-1", "t", "a", base));

        assertThat(repository.transition("rep-1", ReportStatus.QUEUED, ReportStatus.GENERATING, null, null)).isTrue();
        assertThat(repository.transition("rep-1", ReportStatus.QUEUED, ReportStatus.GENERATING, null, null)).isFalse();

        repository.updateProgress("rep-1", ReportStage.STREAMING, 7, 700, 9000);
        ReportRecord streaming = repository.findById("rep-1").orElseThrow();
        assertThat(streaming.stage()).isEqualTo(ReportStage.STREAMING);
        assertThat(streaming.rowCount()).isEqualTo(7);
        assertThat(streaming.byteSize()).isEqualTo(700);
        assertThat(streaming.estimatedScanRows()).isEqualTo(9000);

        assertThat(repository.transition("rep-1", ReportStatus.GENERATING, ReportStatus.CANCELLED, null, null))
                .isTrue();
        repository.updateProgress("rep-1", ReportStage.DONE, 99, 999, 0);
        ReportRecord cancelled = repository.findById("rep-1").orElseThrow();
        assertThat(cancelled.status()).isEqualTo(ReportStatus.CANCELLED);
        assertThat(cancelled.rowCount()).isEqualTo(7);
    }

    @Test
    void listPaginatesWithIsoCursorAndExcludesDeleted() {
        repository.save(ReportFixtures.queued("rep-a", "t", "a", base));
        repository.save(ReportFixtures.queued("rep-b", "t", "a", base.plusSeconds(1)));
        repository.save(ReportFixtures.queued("rep-c", "t", "a", base.plusSeconds(2)));
        repository.save(ReportFixtures.queued("rep-e", "t", "a", base.plusSeconds(3)));
        repository.save(ReportFixtures.queued("rep-d", "t", "a", base.plusSeconds(3)));
        repository.save(ReportFixtures.withStatus(ReportFixtures.queued("rep-deleted", "t", "a", base.plusSeconds(4)),
                ReportStatus.DELETED));

        List<ReportRecord> first = repository.listOwned("t", "a", 2, null);
        assertThat(first).extracting(ReportRecord::reportId).containsExactly("rep-e", "rep-d");

        ReportRecord last = first.get(1);
        List<ReportRecord> second = repository.listOwned("t", "a", 2, last.createdAt() + "|" + last.reportId());
        assertThat(second).extracting(ReportRecord::reportId).containsExactly("rep-c", "rep-b");

        ReportRecord lastSecond = second.get(1);
        List<ReportRecord> third = repository.listOwned("t", "a", 2,
                lastSecond.createdAt() + "|" + lastSecond.reportId());
        assertThat(third).extracting(ReportRecord::reportId).containsExactly("rep-a");
    }

    @Test
    void activeCountAndOrphanRecoveryUseStatus() {
        repository.save(ReportFixtures.queued("rep-q", "t", "a", base));
        repository.save(ReportFixtures.record("rep-g", "t", "a", ReportStatus.GENERATING, ReportStage.STREAMING, base));
        repository.save(ReportFixtures.record("rep-r", "t", "a", ReportStatus.READY, ReportStage.DONE, base));

        assertThat(repository.countActive("t", "a")).isEqualTo(2);
        assertThat(repository.failOrphans(base.plusSeconds(60))).isEqualTo(2);

        ReportRecord q = repository.findById("rep-q").orElseThrow();
        assertThat(q.status()).isEqualTo(ReportStatus.FAILED);
        assertThat(q.errorCode()).isEqualTo("WORKER_RESTARTED");
        assertThat(repository.findById("rep-r").orElseThrow().status()).isEqualTo(ReportStatus.READY);
    }

    @Test
    void freshHeartbeatSurvivesOrphanRecoveryAndAQuietOneFails() {
        Instant now = base.plusSeconds(120);
        repository.save(ReportFixtures.queued("rep-live", "t", "a", base).withLease("worker-a", now.minusSeconds(10)));
        repository.save(ReportFixtures.queued("rep-quiet", "t", "a", base).withLease("worker-b", now.minusSeconds(90)));

        assertThat(repository.failOrphans(now, Duration.ofSeconds(60))).isEqualTo(1);
        assertThat(repository.findById("rep-live").orElseThrow().status()).isEqualTo(ReportStatus.QUEUED);
        assertThat(repository.findById("rep-quiet").orElseThrow().status()).isEqualTo(ReportStatus.FAILED);

        assertThat(repository.heartbeat("worker-a", now)).isEqualTo(1);
        assertThat(repository.findById("rep-live").orElseThrow().heartbeatAt()).isEqualTo(now);
        assertThat(repository.findById("rep-live").orElseThrow().workerId()).isEqualTo("worker-a");
    }

    @Test
    void quietRowIsClaimedAndAnExhaustedOneIsFailed() {
        Instant now = base.plusSeconds(120);
        Duration grace = Duration.ofSeconds(60);
        repository
                .save(ReportFixtures.record("rep-quiet", "t", "a", ReportStatus.GENERATING, ReportStage.STREAMING, base)
                        .withLease("worker-dead", now.minusSeconds(90)));
        repository.save(ReportFixtures.queued("rep-tired", "t", "a", base)
                .withLease("worker-dead", now.minusSeconds(90)).withAttempts(3));
        repository.save(ReportFixtures.queued("rep-live", "t", "a", base).withLease("worker-b", now.minusSeconds(10)));

        assertThat(repository.findQuiet(now, grace)).extracting(ReportRecord::reportId).containsExactly("rep-quiet",
                "rep-tired");
        assertThat(repository.claimForRecovery("rep-quiet", 0, "worker-new", now, grace)).isTrue();
        assertThat(repository.claimForRecovery("rep-quiet", 0, "worker-other", now, grace)).isFalse();
        assertThat(repository.failQuiet("rep-tired", 3, now, grace)).isTrue();

        ReportRecord claimed = repository.findById("rep-quiet").orElseThrow();
        assertThat(claimed.status()).isEqualTo(ReportStatus.QUEUED);
        assertThat(claimed.attempts()).isEqualTo(1);
        assertThat(claimed.workerId()).isEqualTo("worker-new");
        assertThat(claimed.heartbeatAt()).isEqualTo(now);
        assertThat(repository.findById("rep-tired").orElseThrow().status()).isEqualTo(ReportStatus.FAILED);
        assertThat(repository.findById("rep-live").orElseThrow().workerId()).isEqualTo("worker-b");
    }

    @Test
    void expiredRowsAreFoundAndPurged() {
        repository.save(ReportFixtures.withIdempotency(ReportFixtures.queued("rep-old", "t", "a", base), "key-old"));
        repository.save(ReportFixtures.queued("rep-new", "t", "a", base.plusSeconds(7200)));
        repository.save(
                ReportFixtures.withStatus(ReportFixtures.queued("rep-del", "t", "a", base), ReportStatus.DELETED));

        List<ReportRecord> expired = repository.findExpired(base.plusSeconds(86_401));
        assertThat(expired).extracting(ReportRecord::reportId).containsExactlyInAnyOrder("rep-old", "rep-del");

        repository.purge("rep-old");
        assertThat(repository.findById("rep-old")).isEmpty();
        assertThat(repository.findByIdempotencyKey("t", "a", "key-old")).isEmpty();
    }

    @Test
    void savedQuerySqlAndLinkRoundTripThroughTheRow() {
        ReportRecord fromFavorite = ReportFixtures.withStatus(ReportFixtures.fromSavedQuery("rep-sq", "t", "a", "sq-1",
                "SELECT id FROM customers", ReportStatus.QUEUED, ReportStage.QUEUED, base), ReportStatus.READY);
        repository.save(fromFavorite);
        repository.save(ReportFixtures.queued("rep-q", "t", "a", base));

        ReportRecord found = repository.findById("rep-sq").orElseThrow();
        assertThat(found.status()).isEqualTo(ReportStatus.READY);
        assertThat(found.sql()).isEqualTo("SELECT id FROM customers");
        assertThat(found.savedQueryId()).isEqualTo("sq-1");
        assertThat(found.metadata().savedQueryId()).isEqualTo("sq-1");

        // A question-based report keeps both fields null rather than failing the read.
        ReportRecord plain = repository.findById("rep-q").orElseThrow();
        assertThat(plain.sql()).isNull();
        assertThat(plain.savedQueryId()).isNull();
    }

    @Test
    void queryOwnedComputesSummaryAndAppliesFiltersSortAndPaging() {
        Instant now = base.plusSeconds(3600);
        repository.save(new ReportRecord(new ReportMetadata("rep-ready", "t", "a", "Cairo revenue", ReportFormat.XLSX,
                ReportStatus.READY, ReportStage.DONE, 5000, 204800, 5000, base, base, now.plusSeconds(43_200), null,
                null, "sq-1", ReportOrigin.SCHEDULE), "t/1.xlsx", null, "UTC", null, "SELECT 1"));
        repository.save(new ReportRecord(
                new ReportMetadata("rep-gen", "t", "a", "Live export", ReportFormat.CSV, ReportStatus.GENERATING,
                        ReportStage.STREAMING, 1000, 10240, 2000, base.plusSeconds(60), base.plusSeconds(60),
                        now.plusSeconds(86_400 * 5), null, null, "sq-1", ReportOrigin.SAVED),
                "t/2.csv", null, "UTC", null, "SELECT 2"));
        repository.save(new ReportRecord(new ReportMetadata("rep-fail", "t", "a", "Broken export", ReportFormat.CSV,
                ReportStatus.FAILED, ReportStage.STREAMING, 0, 0, 1000, base.plusSeconds(120), base.plusSeconds(120),
                now.plusSeconds(86_400 * 5), "ROW_LIMIT_EXCEEDED", "Too many rows", null, ReportOrigin.QUESTION),
                "t/3.csv", null, "UTC", null));
        repository.save(new ReportRecord(new ReportMetadata("rep-exp", "t", "a", "Old CSV", ReportFormat.CSV,
                ReportStatus.READY, ReportStage.DONE, 200, 1024, 200, base.minusSeconds(3600), base.minusSeconds(3600),
                now.minusSeconds(60), null, null, null, null), "t/4.csv", null, "UTC", null));
        repository.save(new ReportRecord(new ReportMetadata("rep-fail-exp", "t", "a", "Old Failed", ReportFormat.CSV,
                ReportStatus.FAILED, ReportStage.STREAMING, 0, 0, 100, base.minusSeconds(3600), base.minusSeconds(3600),
                now.minusSeconds(60), "ERR", "failed", null, null), "t/5.csv", null, "UTC", null));

        ReportMetadataRepository.Page unfiltered = repository
                .queryOwned(
                        "t", "a", new ReportMetadataRepository.Query(0, 10, null, null, null, null, null, null, null,
                                null, null, null, null, null, null, ReportMetadataRepository.SortOrder.BYTE_SIZE_DESC),
                        now);
        assertThat(unfiltered.total()).isEqualTo(5);
        assertThat(unfiltered.summary().totalCount()).isEqualTo(5);
        assertThat(unfiltered.summary().activeCount()).isEqualTo(1);
        assertThat(unfiltered.summary().readyCount()).isEqualTo(1);
        assertThat(unfiltered.summary().readyBytes()).isEqualTo(204800L);
        assertThat(unfiltered.summary().expiringSoonCount()).isEqualTo(1);
        assertThat(unfiltered.summary().failedCount()).isEqualTo(2);
        assertThat(unfiltered.items()).extracting(ReportRecord::reportId).containsExactly("rep-ready", "rep-gen",
                "rep-exp", "rep-fail", "rep-fail-exp");

        ReportMetadataRepository.Page bySoon = repository.queryOwned("t", "a",
                new ReportMetadataRepository.Query(0, 10, null, null, "sq-1", null, null,
                        new ReportMetadataRepository.StatusFilter.Ready(), ReportOrigin.SCHEDULE, ReportFormat.XLSX,
                        ReportMetadataRepository.ExpiryFilter.SOON, 1000L, 10000L, 100000L, 300000L, null),
                now);
        assertThat(bySoon.items()).extracting(ReportRecord::reportId).containsExactly("rep-ready");

        ReportMetadataRepository.Page byExpired = repository.queryOwned("t", "a",
                new ReportMetadataRepository.Query(0, 10, null, null, null, null, null,
                        new ReportMetadataRepository.StatusFilter.Expired(), ReportOrigin.QUESTION, null, null, null,
                        null, null, null, null),
                now);
        assertThat(byExpired.items()).extracting(ReportRecord::reportId).containsExactly("rep-exp");

        ReportMetadataRepository.Page overflow = repository.queryOwned("t", "a",
                new ReportMetadataRepository.Query(Integer.MAX_VALUE, 10, null, null, null, null, null, null, null,
                        null, null, null, null, null, null, null),
                now);
        assertThat(overflow.items()).isEmpty();
    }

    private static void createReportsTable(DataSource dataSource) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS nabeh_reports (
                    report_id VARCHAR(64) PRIMARY KEY,
                    tenant_id VARCHAR(64) NOT NULL DEFAULT '',
                    actor_id VARCHAR(255) NOT NULL,
                    idempotency_key VARCHAR(128),
                    question TEXT NOT NULL,
                    sql_text TEXT,
                    format VARCHAR(16) NOT NULL,
                    storage_key VARCHAR(512) NOT NULL DEFAULT '',
                    status VARCHAR(16) NOT NULL,
                    progress_stage VARCHAR(24) NOT NULL,
                    row_count BIGINT NOT NULL DEFAULT 0,
                    byte_size BIGINT NOT NULL DEFAULT 0,
                    estimated_scan_rows BIGINT NOT NULL DEFAULT 0,
                    request_timezone VARCHAR(64) NOT NULL DEFAULT 'UTC',
                    conversation_id VARCHAR(255),
                    saved_query_id VARCHAR(64),
                    origin VARCHAR(16),
                    error_code VARCHAR(32),
                    error_message TEXT,
                    created_at TIMESTAMP NOT NULL,
                    updated_at TIMESTAMP NOT NULL,
                    expires_at TIMESTAMP NOT NULL,
                    worker_id VARCHAR(64),
                    heartbeat_at TIMESTAMP,
                    attempts INT NOT NULL DEFAULT 0
                )
                """);
        jdbc.execute(
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_nabeh_reports_idem ON nabeh_reports (tenant_id, actor_id, idempotency_key)");
    }
}
