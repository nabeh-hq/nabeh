package io.github.nabehhq.nabeh.savedquery.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.SavedQuery;
import io.github.nabehhq.nabeh.api.ScheduleKind;
import io.github.nabehhq.nabeh.notification.NotificationEventType;
import io.github.nabehhq.nabeh.notification.repository.InMemoryNotificationDeliveryRepository;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord.DeliveryStatus;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRepository;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRows.ScheduleClaim;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRows.ScheduleRunRow;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRows.StoredSchedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class InMemoryScheduleRepositoryTest {

    private InMemoryScheduleRepository repository;
    private SavedQueryRepository favorites;
    private Instant now;

    @BeforeEach
    void setUp() {
        favorites = mock(SavedQueryRepository.class);
        repository = new InMemoryScheduleRepository(favorites);
        now = Instant.now();
    }

    private StoredSchedule schedule(String id) {
        return new StoredSchedule(id, "sq-1", "tenant-1", "actor-1", "Daily report", ReportFormat.CSV,
                ScheduleKind.RECURRING, "0 9 * * *", null, "daily-csv", "UTC", true, now.plusSeconds(3600), 0, null,
                null, null, null, now, now, false, "READY,FAILED,PAUSED", null, null);
    }

    private StoredSchedule onceSchedule(String id) {
        return new StoredSchedule(id, "sq-1", "tenant-1", "actor-1", "One-time", ReportFormat.CSV, ScheduleKind.ONCE,
                null, now.plusSeconds(3600), "once-csv", "UTC", true, now.plusSeconds(3600), 0, null, null, null, null,
                now, now, false, "READY,FAILED,PAUSED", null, null);
    }

    @Test
    void insertAndFindById() {
        StoredSchedule s = schedule("sch-1");
        repository.insert(s);
        Optional<StoredSchedule> found = repository.findById("sch-1");
        assertThat(found).isPresent();
        assertThat(found.get().name()).isEqualTo("Daily report");
    }

    @Test
    void findByIdReturnsEmptyForMissingId() {
        assertThat(repository.findById("missing")).isEmpty();
    }

    @Test
    void listFiltersByTenant() {
        repository.insert(schedule("sch-1"));
        StoredSchedule s2 = new StoredSchedule("sch-2", "sq-1", "tenant-2", "actor-2", "Other", ReportFormat.CSV,
                ScheduleKind.RECURRING, "0 9 * * *", null, "daily-csv", "UTC", true, now.plusSeconds(3600), 0, null,
                null, null, null, now, now, false, "READY,FAILED,PAUSED", null, null);
        repository.insert(s2);

        List<StoredSchedule> tenant1 = repository.list("tenant-1", null);
        assertThat(tenant1).hasSize(1);
        assertThat(tenant1.get(0).scheduleId()).isEqualTo("sch-1");

        List<StoredSchedule> tenant2 = repository.list("tenant-2", null);
        assertThat(tenant2).hasSize(1);
        assertThat(tenant2.get(0).scheduleId()).isEqualTo("sch-2");
    }

    @Test
    void listFiltersBySavedQueryId() {
        repository.insert(schedule("sch-1"));
        StoredSchedule s2 = new StoredSchedule("sch-2", "sq-2", "tenant-1", "actor-1", "Other", ReportFormat.CSV,
                ScheduleKind.RECURRING, "0 9 * * *", null, "daily-csv", "UTC", true, now.plusSeconds(3600), 0, null,
                null, null, null, now, now, false, "READY,FAILED,PAUSED", null, null);
        repository.insert(s2);

        List<StoredSchedule> sq1 = repository.list("tenant-1", "sq-1");
        assertThat(sq1).hasSize(1);
        assertThat(sq1.get(0).scheduleId()).isEqualTo("sch-1");
    }

    @Test
    void countBySavedQuery() {
        repository.insert(schedule("sch-1"));
        repository.insert(schedule("sch-2"));
        StoredSchedule s3 = new StoredSchedule("sch-3", "sq-2", "tenant-1", "actor-1", "Other", ReportFormat.CSV,
                ScheduleKind.RECURRING, "0 9 * * *", null, "daily-csv", "UTC", true, now.plusSeconds(3600), 0, null,
                null, null, null, now, now, false, "READY,FAILED,PAUSED", null, null);
        repository.insert(s3);

        assertThat(repository.countBySavedQuery("sq-1")).isEqualTo(2);
        assertThat(repository.countBySavedQuery("sq-2")).isEqualTo(1);
        assertThat(repository.countBySavedQuery("sq-3")).isZero();
    }

    @Test
    void nameTakenDetectsDuplicate() {
        repository.insert(schedule("sch-1"));
        assertThat(repository.nameTaken("sq-1", "Daily report", null)).isTrue();
        assertThat(repository.nameTaken("sq-1", "Daily report", "sch-1")).isFalse();
        assertThat(repository.nameTaken("sq-1", "Other name", null)).isFalse();
    }

    @Test
    void definitionTakenDetectsDuplicate() {
        repository.insert(schedule("sch-1"));
        assertThat(repository.definitionTaken("sq-1", "daily-csv", null)).isTrue();
        assertThat(repository.definitionTaken("sq-1", "daily-csv", "sch-1")).isFalse();
    }

    @Test
    void replaceUpdatesSchedule() {
        repository.insert(schedule("sch-1"));
        StoredSchedule updated = new StoredSchedule("sch-1", "sq-1", "tenant-1", "actor-1", "Updated name",
                ReportFormat.CSV, ScheduleKind.RECURRING, "0 9 * * *", null, "daily-csv", "UTC", true,
                now.plusSeconds(3600), 0, null, null, null, null, now, now, false, "READY,FAILED,PAUSED", null, null);
        repository.replace(updated);
        assertThat(repository.findById("sch-1").get().name()).isEqualTo("Updated name");
    }

    @Test
    void deleteRemovesScheduleAndRuns() {
        repository.insert(schedule("sch-1"));
        repository.insertRun(new ScheduleRunRow("run-1", "sch-1", "sq-1", "tenant-1", "actor-1", now, now, "SUCCESS",
                "report-1", null, null));
        repository.delete("sch-1");
        assertThat(repository.findById("sch-1")).isEmpty();
        assertThat(repository.countRuns("sch-1")).isZero();
    }

    @Test
    void deleteBySavedQueryRemovesAllRelated() {
        repository.insert(schedule("sch-1"));
        repository.insert(schedule("sch-2"));
        StoredSchedule s3 = new StoredSchedule("sch-3", "sq-2", "tenant-1", "actor-1", "Other", ReportFormat.CSV,
                ScheduleKind.RECURRING, "0 9 * * *", null, "daily-csv", "UTC", true, now.plusSeconds(3600), 0, null,
                null, null, null, now, now, false, "READY,FAILED,PAUSED", null, null);
        repository.insert(s3);
        repository.deleteBySavedQuery("sq-1");
        assertThat(repository.findById("sch-1")).isEmpty();
        assertThat(repository.findById("sch-2")).isEmpty();
        assertThat(repository.findById("sch-3")).isPresent();
    }

    @Test
    void claimDueReturnsOnceSchedule() {
        StoredSchedule once = onceSchedule("sch-1");
        repository.insert(once);
        Instant claimTime = now.plusSeconds(3600);
        ScheduleClaim claim = repository.claimDue(claimTime, 10);
        assertThat(claim.claimed()).hasSize(1);
        assertThat(claim.claimed().get(0).scheduleId()).isEqualTo("sch-1");
        // Once schedule should be disabled after claim
        StoredSchedule after = repository.findById("sch-1").get();
        assertThat(after.enabled()).isFalse();
        assertThat(after.nextFireAt()).isNull();
    }

    @Test
    void claimDueSkipsDisabledSchedule() {
        StoredSchedule disabled = new StoredSchedule("sch-1", "sq-1", "tenant-1", "actor-1", "Disabled",
                ReportFormat.CSV, ScheduleKind.ONCE, null, now.plusSeconds(3600), "once-csv", "UTC", false,
                now.plusSeconds(3600), 0, null, null, null, null, now, now, false, "READY,FAILED,PAUSED", null, null);
        repository.insert(disabled);
        ScheduleClaim claim = repository.claimDue(now.plusSeconds(3600), 10);
        assertThat(claim.claimed()).isEmpty();
    }

    @Test
    void claimDueSkipsFutureSchedule() {
        repository.insert(schedule("sch-1"));
        ScheduleClaim claim = repository.claimDue(now, 10);
        assertThat(claim.claimed()).isEmpty();
    }

    @Test
    void claimDueRespectsLimit() {
        repository.insert(onceSchedule("sch-1"));
        repository.insert(onceSchedule("sch-2"));
        repository.insert(onceSchedule("sch-3"));
        Instant claimTime = now.plusSeconds(3600);
        ScheduleClaim claim = repository.claimDue(claimTime, 2);
        assertThat(claim.claimed()).hasSize(2);
    }

    @Test
    void claimDueAdvancesRecurringScheduleToNextCronFire() {
        Instant dueAt = Instant.parse("2026-10-01T08:00:00Z");
        StoredSchedule recurring = new StoredSchedule("sch-rec", "sq-1", "tenant-1", "actor-1", "Hourly",
                ReportFormat.CSV, ScheduleKind.RECURRING, "0 * * * *", null, "rec-hourly", "UTC", true, dueAt, 0, null,
                null, null, null, now, now, false, "READY,FAILED,PAUSED", null, null);
        repository.insert(recurring);

        ScheduleClaim claim = repository.claimDue(dueAt, 10);
        assertThat(claim.claimed()).hasSize(1);
        assertThat(claim.claimed().get(0).scheduleId()).isEqualTo("sch-rec");
        assertThat(claim.invalidCronPauses()).isZero();

        StoredSchedule after = repository.findById("sch-rec").orElseThrow();
        assertThat(after.enabled()).isTrue();
        assertThat(after.nextFireAt()).isEqualTo(Instant.parse("2026-10-01T09:00:00Z"));
    }

    @Test
    void claimDuePausesRecurringScheduleWithInvalidCronAndLogsRun() {
        Instant dueAt = Instant.parse("2026-10-01T08:00:00Z");
        StoredSchedule badCron = new StoredSchedule("sch-bad-cron", "sq-1", "tenant-1", "actor-1", "Bad cron",
                ReportFormat.CSV, ScheduleKind.RECURRING, "not a cron", null, "bad-cron", "UTC", true, dueAt, 0, null,
                null, null, null, now, now, false, "READY,FAILED,PAUSED", null, null);
        repository.insert(badCron);

        ScheduleClaim claim = repository.claimDue(dueAt, 10);
        assertThat(claim.claimed()).isEmpty();
        assertThat(claim.invalidCronPauses()).isEqualTo(1);

        StoredSchedule after = repository.findById("sch-bad-cron").orElseThrow();
        assertThat(after.enabled()).isFalse();
        assertThat(after.pausedReason()).isEqualTo("INVALID_CRON");
        assertThat(after.nextFireAt()).isNull();

        List<ScheduleRunRow> runs = repository.listRuns("sch-bad-cron", 0, 10);
        assertThat(runs).hasSize(1);
        assertThat(runs.get(0).outcome()).isEqualTo("INVALID_CRON");
        assertThat(runs.get(0).errorCode()).isEqualTo("INVALID_CRON");
    }

    @Test
    void claimDuePausesRecurringScheduleWithInvalidTimezone() {
        Instant dueAt = Instant.parse("2026-10-01T08:00:00Z");
        StoredSchedule badTz = new StoredSchedule("sch-bad-tz", "sq-1", "tenant-1", "actor-1", "Bad tz",
                ReportFormat.CSV, ScheduleKind.RECURRING, "0 8 * * *", null, "bad-tz", "Mars/Olympus", true, dueAt, 0,
                null, null, null, null, now, now, false, "READY,FAILED,PAUSED", null, null);
        repository.insert(badTz);

        ScheduleClaim claim = repository.claimDue(dueAt, 10);
        assertThat(claim.claimed()).isEmpty();
        assertThat(claim.invalidCronPauses()).isEqualTo(1);

        StoredSchedule after = repository.findById("sch-bad-tz").orElseThrow();
        assertThat(after.enabled()).isFalse();
        assertThat(after.pausedReason()).isEqualTo("INVALID_CRON");
    }

    @Test
    void recordFailureIncrementsFailures() {
        repository.insert(schedule("sch-1"));
        repository.recordFailure("sch-1", 3, false);
        assertThat(repository.findById("sch-1").get().consecutiveFailures()).isEqualTo(3);
    }

    @Test
    void recordFailureWithPauseDisablesSchedule() {
        repository.insert(schedule("sch-1"));
        repository.recordFailure("sch-1", 5, true);
        StoredSchedule after = repository.findById("sch-1").get();
        assertThat(after.enabled()).isFalse();
        assertThat(after.pausedReason()).isEqualTo("CONSECUTIVE_FAILURES");
        assertThat(after.consecutiveFailures()).isEqualTo(5);
    }

    @Test
    void clearFailuresResetsCounter() {
        repository.insert(schedule("sch-1"));
        repository.recordFailure("sch-1", 3, false);
        repository.clearFailures("sch-1");
        assertThat(repository.findById("sch-1").get().consecutiveFailures()).isZero();
    }

    @Test
    void noteRunUpdatesLastRunInfo() {
        repository.insert(schedule("sch-1"));
        Instant runAt = now.plusSeconds(100);
        repository.noteRun("sch-1", runAt, "SUCCESS", "report-1");
        StoredSchedule after = repository.findById("sch-1").get();
        assertThat(after.lastRunAt()).isEqualTo(runAt);
        assertThat(after.lastOutcome()).isEqualTo("SUCCESS");
        assertThat(after.lastReportId()).isEqualTo("report-1");
    }

    @Test
    void insertAndListRuns() {
        repository.insert(schedule("sch-1"));
        repository.insertRun(new ScheduleRunRow("run-1", "sch-1", "sq-1", "tenant-1", "actor-1", now, now, "SUCCESS",
                "report-1", null, null));
        repository.insertRun(new ScheduleRunRow("run-2", "sch-1", "sq-1", "tenant-1", "actor-1", now.plusSeconds(1),
                now.plusSeconds(1), "SUCCESS", "report-2", null, null));

        List<ScheduleRunRow> runs = repository.listRuns("sch-1", 0, 10);
        assertThat(runs).hasSize(2);
        assertThat(runs.get(0).runId()).isEqualTo("run-2");
    }

    @Test
    void listRunsPagination() {
        repository.insertRun(new ScheduleRunRow("run-1", "sch-1", "sq-1", "tenant-1", "actor-1", now, now, "SUCCESS",
                "r1", null, null));
        repository.insertRun(new ScheduleRunRow("run-2", "sch-1", "sq-1", "tenant-1", "actor-1", now.plusSeconds(1),
                now.plusSeconds(1), "SUCCESS", "r2", null, null));
        repository.insertRun(new ScheduleRunRow("run-3", "sch-1", "sq-1", "tenant-1", "actor-1", now.plusSeconds(2),
                now.plusSeconds(2), "SUCCESS", "r3", null, null));

        List<ScheduleRunRow> page1 = repository.listRuns("sch-1", 0, 2);
        assertThat(page1).hasSize(2);
        assertThat(page1.get(0).runId()).isEqualTo("run-3");

        List<ScheduleRunRow> page2 = repository.listRuns("sch-1", 2, 2);
        assertThat(page2).hasSize(1);
        assertThat(page2.get(0).runId()).isEqualTo("run-1");
    }

    @Test
    void countRuns() {
        repository.insertRun(new ScheduleRunRow("run-1", "sch-1", "sq-1", "tenant-1", "actor-1", now, now, "SUCCESS",
                "r1", null, null));
        repository.insertRun(new ScheduleRunRow("run-2", "sch-1", "sq-1", "tenant-1", "actor-1", now.plusSeconds(1),
                now.plusSeconds(1), "SUCCESS", "r2", null, null));
        assertThat(repository.countRuns("sch-1")).isEqualTo(2);
    }

    @Test
    void findRunByReportId() {
        repository.insertRun(new ScheduleRunRow("run-1", "sch-1", "sq-1", "tenant-1", "actor-1", now, now, "SUCCESS",
                "report-1", null, null));
        Optional<ScheduleRunRow> found = repository.findRunByReportId("report-1");
        assertThat(found).isPresent();
        assertThat(found.get().runId()).isEqualTo("run-1");
        assertThat(repository.findRunByReportId("missing")).isEmpty();
    }

    @Test
    void trimRunsKeepsLatest() {
        repository.insertRun(new ScheduleRunRow("run-1", "sch-1", "sq-1", "tenant-1", "actor-1", now, now, "SUCCESS",
                "r1", null, null));
        repository.insertRun(new ScheduleRunRow("run-2", "sch-1", "sq-1", "tenant-1", "actor-1", now.plusSeconds(1),
                now.plusSeconds(1), "SUCCESS", "r2", null, null));
        repository.insertRun(new ScheduleRunRow("run-3", "sch-1", "sq-1", "tenant-1", "actor-1", now.plusSeconds(2),
                now.plusSeconds(2), "SUCCESS", "r3", null, null));
        repository.trimRuns("sch-1", 2);
        assertThat(repository.listRuns("sch-1", 0, 10)).extracting(ScheduleRunRow::runId).containsExactly("run-3",
                "run-2");
    }

    @Test
    void savedQueryNameDelegatesToFavorites() {
        SavedQuery query = mock(SavedQuery.class);
        when(query.name()).thenReturn("My Query");
        SavedQueryRecord record = mock(SavedQueryRecord.class);
        when(record.query()).thenReturn(query);
        when(favorites.findById("sq-1")).thenReturn(Optional.of(record));

        String result = repository.savedQueryName("sq-1");
        assertThat(result).isEqualTo("My Query");
        assertThat(repository.savedQueryName("missing")).isNull();
    }

    @Test
    void restoreOnceReEnablesSchedule() {
        StoredSchedule once = onceSchedule("sch-1");
        repository.insert(once);
        // Claim it first (disables it)
        repository.claimDue(now.plusSeconds(3600), 10);
        assertThat(repository.findById("sch-1").get().enabled()).isFalse();
        // Restore
        repository.restoreOnce("sch-1", now.plusSeconds(7200));
        StoredSchedule after = repository.findById("sch-1").get();
        assertThat(after.enabled()).isTrue();
        assertThat(after.nextFireAt()).isEqualTo(now.plusSeconds(7200));
    }

    @Test
    void deleteAndDeleteBySavedQueryCancelPendingDeliveries() {
        InMemoryNotificationDeliveryRepository deliveries = new InMemoryNotificationDeliveryRepository();
        ObjectProvider<NotificationDeliveryRepository> provider = new ObjectProvider<>() {
            @Override
            public NotificationDeliveryRepository getObject() {
                return deliveries;
            }

            @Override
            public NotificationDeliveryRepository getIfAvailable() {
                return deliveries;
            }

            @Override
            public NotificationDeliveryRepository getIfUnique() {
                return deliveries;
            }
        };
        InMemoryScheduleRepository repoWithDeliveries = new InMemoryScheduleRepository(favorites, provider);
        repoWithDeliveries.insert(schedule("sch-1"));
        repoWithDeliveries.insert(schedule("sch-2"));
        deliveries.insertIgnore(new NotificationDeliveryRecord("ndl-1", "k1", "email", "tenant-1", "actor-1", "a@b.com",
                NotificationEventType.REPORT_READY, "sch-1", "rep-1", "{}", DeliveryStatus.PENDING, 0, 5, now, null,
                null, null, null, now, now));
        deliveries.insertIgnore(new NotificationDeliveryRecord("ndl-2", "k2", "email", "tenant-1", "actor-1", "a@b.com",
                NotificationEventType.REPORT_READY, "sch-1", "rep-2", "{}", DeliveryStatus.SENT, 1, 5, now, null, now,
                null, null, now, now));
        deliveries.insertIgnore(new NotificationDeliveryRecord("ndl-3", "k3", "email", "tenant-1", "actor-1", "a@b.com",
                NotificationEventType.REPORT_READY, "sch-2", "rep-3", "{}", DeliveryStatus.PENDING, 0, 5, now, null,
                null, null, null, now, now));

        repoWithDeliveries.delete("sch-1");
        assertThat(deliveries.findById("ndl-1")).isEmpty();
        assertThat(deliveries.findById("ndl-2")).isPresent();

        repoWithDeliveries.deleteBySavedQuery("sq-1");
        assertThat(deliveries.findById("ndl-3")).isEmpty();
    }
}
