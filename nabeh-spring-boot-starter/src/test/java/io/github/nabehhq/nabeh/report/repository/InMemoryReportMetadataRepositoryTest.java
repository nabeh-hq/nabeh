package io.github.nabehhq.nabeh.report.repository;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportMetadata;
import io.github.nabehhq.nabeh.api.ReportOrigin;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.report.support.ReportFixtures;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InMemoryReportMetadataRepositoryTest {

    private final InMemoryReportMetadataRepository repository = new InMemoryReportMetadataRepository();
    private final Instant base = Instant.parse("2026-10-25T12:00:00Z");

    @Test
    void ownershipFiltersTenantAndActor() {
        repository.save(ReportFixtures.queued("rep-a", "tenant-1", "alice", base));
        repository.save(ReportFixtures.queued("rep-b", "tenant-1", "bob", base));
        repository.save(ReportFixtures.queued("rep-c", "tenant-2", "alice", base));

        assertThat(repository.findOwned("tenant-1", "alice", "rep-a")).isPresent();
        assertThat(repository.findOwned("tenant-1", "alice", "rep-b")).isEmpty();
        assertThat(repository.findOwned("tenant-2", "alice", "rep-a")).isEmpty();
        assertThat(repository.findOwned("tenant-1", "bob", "rep-b")).isPresent();
    }

    @Test
    void idempotencyKeyIsScopedToOwnerAndRejectsDuplicates() {
        ReportRecord first = ReportFixtures.withIdempotency(ReportFixtures.queued("rep-1", "tenant-1", "alice", base),
                "key-1");
        repository.save(first);

        assertThat(repository.findByIdempotencyKey("tenant-1", "alice", "key-1")).contains(first);
        assertThat(repository.findByIdempotencyKey("tenant-1", "bob", "key-1")).isEmpty();
        assertThat(repository.findByIdempotencyKey("tenant-2", "alice", "key-1")).isEmpty();

        ReportRecord duplicate = ReportFixtures
                .withIdempotency(ReportFixtures.queued("rep-2", "tenant-1", "alice", base.plusSeconds(1)), "key-1");
        assertThatThrownBy(() -> repository.save(duplicate)).isInstanceOf(ReportIdempotencyConflictException.class);
        assertThat(repository.findById("rep-2")).isEmpty();
        assertThat(repository.findOwned("tenant-1", "alice", "rep-1")).isPresent();
    }

    @Test
    void casTransitionsCannotBeOverwrittenAndProgressRequiresGenerating() {
        repository.save(ReportFixtures.queued("rep-1", "tenant-1", "alice", base));

        assertThat(repository.transition("rep-1", ReportStatus.QUEUED, ReportStatus.GENERATING, null, null)).isTrue();
        // A duplicate transition from the old status loses.
        assertThat(repository.transition("rep-1", ReportStatus.QUEUED, ReportStatus.GENERATING, null, null)).isFalse();

        repository.updateProgress("rep-1", ReportStage.STREAMING, 42, 4200, 1000);
        ReportRecord streaming = repository.findById("rep-1").orElseThrow();
        assertThat(streaming.stage()).isEqualTo(ReportStage.STREAMING);
        assertThat(streaming.rowCount()).isEqualTo(42);
        assertThat(streaming.byteSize()).isEqualTo(4200);
        assertThat(streaming.estimatedScanRows()).isEqualTo(1000);

        assertThat(repository.transition("rep-1", ReportStatus.GENERATING, ReportStatus.CANCELLED, null, null))
                .isTrue();
        repository.updateProgress("rep-1", ReportStage.DONE, 99, 9999, 0);
        ReportRecord cancelled = repository.findById("rep-1").orElseThrow();
        assertThat(cancelled.status()).isEqualTo(ReportStatus.CANCELLED);
        assertThat(cancelled.rowCount()).isEqualTo(42);
        assertThat(cancelled.stage()).isEqualTo(ReportStage.STREAMING);
    }

    @Test
    void idempotencyLookupReturnsTheCurrentRecordAfterTransitions() {
        repository.save(
                ReportFixtures.withIdempotency(ReportFixtures.queued("rep-1", "tenant-1", "alice", base), "key-1"));

        assertThat(repository.transition("rep-1", ReportStatus.QUEUED, ReportStatus.GENERATING, null, null)).isTrue();
        repository.updateProgress("rep-1", ReportStage.STREAMING, 12, 345, 100);
        assertThat(repository.transition("rep-1", ReportStatus.GENERATING, ReportStatus.READY, null, null)).isTrue();

        ReportRecord current = repository.findByIdempotencyKey("tenant-1", "alice", "key-1").orElseThrow();
        assertThat(current.status()).isEqualTo(ReportStatus.READY);
        assertThat(current.stage()).isEqualTo(ReportStage.STREAMING);
        assertThat(current.rowCount()).isEqualTo(12);
        assertThat(current.byteSize()).isEqualTo(345);
    }

    @Test
    void purgeRemovesTheIdempotencyKeyAfterTransitions() {
        repository.save(
                ReportFixtures.withIdempotency(ReportFixtures.queued("rep-1", "tenant-1", "alice", base), "key-1"));
        assertThat(repository.transition("rep-1", ReportStatus.QUEUED, ReportStatus.FAILED, "X", "failed")).isTrue();

        repository.purge("rep-1");

        assertThat(repository.findById("rep-1")).isEmpty();
        assertThat(repository.findByIdempotencyKey("tenant-1", "alice", "key-1")).isEmpty();

        // The key is free again once the report is purged.
        repository.save(
                ReportFixtures.withIdempotency(ReportFixtures.queued("rep-2", "tenant-1", "alice", base), "key-1"));
        assertThat(repository.findByIdempotencyKey("tenant-1", "alice", "key-1")).map(ReportRecord::reportId)
                .contains("rep-2");
    }

    @Test
    void activeCountIncludesQueuedAndGenerating() {
        repository.save(ReportFixtures.queued("rep-q", "t", "a", base));
        repository.save(ReportFixtures.record("rep-g", "t", "a", ReportStatus.GENERATING, ReportStage.STREAMING, base));
        repository.save(ReportFixtures.record("rep-r", "t", "a", ReportStatus.READY, ReportStage.DONE, base));
        repository.save(ReportFixtures.record("rep-f", "t", "a", ReportStatus.FAILED, ReportStage.QUEUED, base));

        assertThat(repository.countActive("t", "a")).isEqualTo(2);
        assertThat(repository.countActive("t", "other")).isZero();
    }

    @Test
    void listIsNewestFirstAndPaginatesDeterministically() {
        repository.save(ReportFixtures.queued("rep-a", "t", "a", base));
        repository.save(ReportFixtures.queued("rep-b", "t", "a", base.plusSeconds(1)));
        repository.save(ReportFixtures.queued("rep-c", "t", "a", base.plusSeconds(2)));
        // Equal timestamps fall back to report_id descending.
        repository.save(ReportFixtures.queued("rep-e", "t", "a", base.plusSeconds(3)));
        repository.save(ReportFixtures.queued("rep-d", "t", "a", base.plusSeconds(3)));
        repository.save(ReportFixtures.withStatus(ReportFixtures.queued("rep-del", "t", "a", base.plusSeconds(4)),
                ReportStatus.DELETED));

        List<ReportRecord> first = repository.listOwned("t", "a", 2, null);
        assertThat(first).extracting(ReportRecord::reportId).containsExactly("rep-e", "rep-d");

        String cursor = first.get(first.size() - 1).createdAt() + "|" + first.get(first.size() - 1).reportId();
        List<ReportRecord> second = repository.listOwned("t", "a", 2, cursor);
        assertThat(second).extracting(ReportRecord::reportId).containsExactly("rep-c", "rep-b");

        String secondCursor = second.get(second.size() - 1).createdAt() + "|"
                + second.get(second.size() - 1).reportId();
        List<ReportRecord> third = repository.listOwned("t", "a", 2, secondCursor);
        assertThat(third).extracting(ReportRecord::reportId).containsExactly("rep-a");
    }

    @Test
    void failOrphansMarksQueuedAndGeneratingFailed() {
        repository.save(ReportFixtures.queued("rep-q", "t", "a", base));
        repository.save(ReportFixtures.record("rep-g", "t", "a", ReportStatus.GENERATING, ReportStage.STREAMING, base));
        repository.save(ReportFixtures.record("rep-r", "t", "a", ReportStatus.READY, ReportStage.DONE, base));

        int failed = repository.failOrphans(base.plusSeconds(60));

        assertThat(failed).isEqualTo(2);
        ReportRecord q = repository.findById("rep-q").orElseThrow();
        assertThat(q.status()).isEqualTo(ReportStatus.FAILED);
        assertThat(q.errorCode()).isEqualTo("WORKER_RESTARTED");
        assertThat(q.updatedAt()).isEqualTo(base.plusSeconds(60));
        assertThat(repository.findById("rep-r").orElseThrow().status()).isEqualTo(ReportStatus.READY);
    }

    @Test
    void failOrphansLeavesAFreshHeartbeatAndFailsAQuietOne() {
        Instant now = base.plusSeconds(120);
        repository.save(ReportFixtures.queued("rep-live", "t", "a", base).withLease("worker-a", now.minusSeconds(10)));
        repository.save(ReportFixtures.queued("rep-quiet", "t", "a", base).withLease("worker-b", now.minusSeconds(90)));

        int failed = repository.failOrphans(now, Duration.ofSeconds(60));

        assertThat(failed).isEqualTo(1);
        assertThat(repository.findById("rep-live").orElseThrow().status()).isEqualTo(ReportStatus.QUEUED);
        assertThat(repository.findById("rep-quiet").orElseThrow().status()).isEqualTo(ReportStatus.FAILED);
        assertThat(repository.heartbeat("worker-a", now)).isEqualTo(1);
        assertThat(repository.findById("rep-live").orElseThrow().heartbeatAt()).isEqualTo(now);
    }

    @Test
    void quietRowIsClaimedOnceAndAFreshHeartbeatIsLeftAlone() {
        Instant now = base.plusSeconds(120);
        Duration grace = Duration.ofSeconds(60);
        repository
                .save(ReportFixtures.record("rep-quiet", "t", "a", ReportStatus.GENERATING, ReportStage.STREAMING, base)
                        .withLease("worker-dead", now.minusSeconds(90)));
        repository.save(ReportFixtures.queued("rep-live", "t", "a", base).withLease("worker-b", now.minusSeconds(10)));

        assertThat(repository.findQuiet(now, grace)).extracting(ReportRecord::reportId).containsExactly("rep-quiet");
        assertThat(repository.claimForRecovery("rep-quiet", 0, "worker-new", now, grace)).isTrue();
        assertThat(repository.claimForRecovery("rep-quiet", 0, "worker-other", now, grace)).isFalse();

        ReportRecord claimed = repository.findById("rep-quiet").orElseThrow();
        assertThat(claimed.status()).isEqualTo(ReportStatus.QUEUED);
        assertThat(claimed.workerId()).isEqualTo("worker-new");
        assertThat(claimed.heartbeatAt()).isEqualTo(now);
        assertThat(claimed.attempts()).isEqualTo(1);
        assertThat(repository.findById("rep-live").orElseThrow().status()).isEqualTo(ReportStatus.QUEUED);
        assertThat(repository.findById("rep-live").orElseThrow().workerId()).isEqualTo("worker-b");
    }

    @Test
    void quietRowAtTheAttemptLimitIsFailedInsteadOfClaimed() {
        Instant now = base.plusSeconds(120);
        Duration grace = Duration.ofSeconds(60);
        repository.save(ReportFixtures.queued("rep-tired", "t", "a", base)
                .withLease("worker-dead", now.minusSeconds(90)).withAttempts(3));

        assertThat(repository.failQuiet("rep-tired", 3, now, grace)).isTrue();
        ReportRecord failed = repository.findById("rep-tired").orElseThrow();
        assertThat(failed.status()).isEqualTo(ReportStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("WORKER_RESTARTED");
        assertThat(failed.attempts()).isEqualTo(3);
    }

    @Test
    void expiredIncludesDeletedAndPastTtlThenPurgeRemovesRow() {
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
    void queryOwnedComputesSummaryAndFiltersConsistently() {
        Instant now = base.plusSeconds(3600);
        repository.save(new ReportRecord(new ReportMetadata("rep-ready", "t", "a", "Cairo revenue", ReportFormat.XLSX,
                ReportStatus.READY, ReportStage.DONE, 5000, 204800, 5000, base, base, now.plusSeconds(43_200), null,
                null, "sq-1", ReportOrigin.SCHEDULE), "t/1.xlsx", null, "UTC", null, "SELECT 1"));
        repository.save(new ReportRecord(
                new ReportMetadata("rep-gen", "t", "a", "Live export", ReportFormat.CSV, ReportStatus.GENERATING,
                        ReportStage.STREAMING, 1000, 10240, 2000, base.plusSeconds(60), base.plusSeconds(60),
                        now.plusSeconds(86_400 * 5), null, null, "sq-1", ReportOrigin.SAVED),
                "t/2.csv", null, "UTC", null, "SELECT 2"));
        repository.save(new ReportRecord(new ReportMetadata("rep-exp", "t", "a", "Expired CSV", ReportFormat.CSV,
                ReportStatus.READY, ReportStage.DONE, 200, 1024, 200, base.minusSeconds(3600), base.minusSeconds(3600),
                now.minusSeconds(60), null, null, null, null), "t/4.csv", null, "UTC", null));
        repository.save(new ReportRecord(new ReportMetadata("rep-fail-exp", "t", "a", "Old Failed", ReportFormat.CSV,
                ReportStatus.FAILED, ReportStage.STREAMING, 0, 0, 100, base.minusSeconds(3600), base.minusSeconds(3600),
                now.minusSeconds(60), "ERR", "failed", null, null), "t/5.csv", null, "UTC", null));
        repository.save(new ReportRecord(new ReportMetadata("rep-no-exp", "t", "a", "No expiry", ReportFormat.CSV,
                ReportStatus.QUEUED, ReportStage.QUEUED, 0, 0, 100, base.minusSeconds(7200), base.minusSeconds(7200),
                null, null, null, null, null), "t/6.csv", null, "UTC", null));

        ReportMetadataRepository.Page page = repository.queryOwned("t", "a",
                new ReportMetadataRepository.Query(0, 10, null, "cairo", "sq-1", null, null,
                        new ReportMetadataRepository.StatusFilter.Ready(), ReportOrigin.SCHEDULE, ReportFormat.XLSX,
                        ReportMetadataRepository.ExpiryFilter.SOON, 1000L, 10000L, 1000L, 500000L,
                        ReportMetadataRepository.SortOrder.ROW_COUNT_DESC),
                now);
        assertThat(page.summary().activeCount()).isEqualTo(1);
        assertThat(page.summary().readyCount()).isEqualTo(1);
        assertThat(page.summary().readyBytes()).isEqualTo(204800L);
        assertThat(page.summary().expiringSoonCount()).isEqualTo(1);
        assertThat(page.items()).extracting(ReportRecord::reportId).containsExactly("rep-ready");

        // status=EXPIRED only includes expired READY reports, not FAILED rows whose TTL timestamp also elapsed.
        ReportMetadataRepository.Page expiredStatus = repository.queryOwned("t", "a",
                new ReportMetadataRepository.Query(0, 10, null, null, null, null, null,
                        new ReportMetadataRepository.StatusFilter.Expired(), null, null, null, null, null, null, null,
                        null),
                now);
        assertThat(expiredStatus.items()).extracting(ReportRecord::reportId).containsExactly("rep-exp");

        // expiresAt sorting tolerates null expiresAt and huge page offsets do not overflow.
        ReportMetadataRepository.Page byExpiryAsc = repository
                .queryOwned(
                        "t", "a", new ReportMetadataRepository.Query(0, 10, null, null, null, null, null, null, null,
                                null, null, null, null, null, null, ReportMetadataRepository.SortOrder.EXPIRES_ASC),
                        now);
        assertThat(byExpiryAsc.summary().activeCount()).isEqualTo(2);
        assertThat(byExpiryAsc.items()).hasSize(5).endsWith(repository.findById("rep-no-exp").orElseThrow());
        assertThat(byExpiryAsc.nextCursor()).isNull();

        ReportMetadataRepository.Page overflow = repository.queryOwned("t", "a",
                new ReportMetadataRepository.Query(Integer.MAX_VALUE, 10, null, null, null, null, null, null, null,
                        null, null, null, null, null, null, null),
                now);
        assertThat(overflow.items()).isEmpty();
    }
}
