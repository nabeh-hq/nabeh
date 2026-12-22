package io.github.nabehhq.nabeh.savedquery.repository;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ScheduleKind;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRows.ScheduleClaim;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRows.ScheduleRunRow;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRows.StoredSchedule;

import static org.assertj.core.api.Assertions.assertThat;

class JdbcScheduleRepositoryTest {

    private JdbcScheduleRepository repository;
    private JdbcDataSource dataSource;
    private JdbcTemplate jdbc;
    private Instant now;

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:schedule_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        jdbc = new JdbcTemplate(dataSource);
        createTables(dataSource);
        now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        seedSavedQueries();
        repository = new JdbcScheduleRepository(dataSource);
    }

    private static void createTables(DataSource dataSource) throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(conn, new ClassPathResource("db/sql/005-saved-queries.sql"));
            ScriptUtils.executeSqlScript(conn, new ClassPathResource("db/sql/007-schedules.sql"));
            ScriptUtils.executeSqlScript(conn, new ClassPathResource("db/sql/011-notifications.sql"));
            ScriptUtils.executeSqlScript(conn, new ClassPathResource("db/sql/012-schedule-locale.sql"));
        }
    }

    private void seedSavedQueries() {
        Timestamp ts = Timestamp.from(now);
        jdbc.update("""
                INSERT INTO nabeh_saved_queries (saved_query_id, tenant_id, actor_id, name, sql_text, sql_hash,
                    format, created_at, updated_at, last_used_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", "sq-1", "tenant-1", "actor-1", "Orders report", "SELECT 1",
                "hash-sq-1", "csv", ts, ts, ts);
        jdbc.update("""
                INSERT INTO nabeh_saved_queries (saved_query_id, tenant_id, actor_id, name, sql_text, sql_hash,
                    format, created_at, updated_at, last_used_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", "sq-2", "tenant-1", "actor-1", "Revenue report", "SELECT 2",
                "hash-sq-2", "csv", ts, ts, ts);
    }

    private StoredSchedule schedule(String id) {
        return schedule(id, "sq-1", "tenant-1", "Schedule " + id, "def-" + id);
    }

    private StoredSchedule schedule(String id, String savedQueryId, String tenantId, String name, String defKey) {
        return new StoredSchedule(id, savedQueryId, tenantId, "actor-1", name, ReportFormat.CSV, ScheduleKind.RECURRING,
                "0 9 * * *", null, defKey, "UTC", true, now.plusSeconds(3600), 0, null, null, null, null, now, now,
                false, "READY,FAILED,PAUSED", null, null);
    }

    @Test
    void insertAndFindById() {
        repository.insert(schedule("sch-1", "sq-1", "tenant-1", "Daily report", "daily-csv"));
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
        repository.insert(schedule("sch-1", "sq-1", "tenant-1", "Daily report", "daily-csv-1"));
        repository.insert(schedule("sch-2", "sq-1", "tenant-2", "Other", "daily-csv-2"));

        List<StoredSchedule> tenant1 = repository.list("tenant-1", null);
        assertThat(tenant1).hasSize(1);
        assertThat(tenant1.get(0).scheduleId()).isEqualTo("sch-1");
    }

    @Test
    void listFiltersBySavedQueryId() {
        repository.insert(schedule("sch-1", "sq-1", "tenant-1", "Daily report", "daily-csv"));
        repository.insert(schedule("sch-2", "sq-2", "tenant-1", "Other", "daily-csv"));

        List<StoredSchedule> sq1 = repository.list("tenant-1", "sq-1");
        assertThat(sq1).hasSize(1);
        assertThat(sq1.get(0).scheduleId()).isEqualTo("sch-1");
    }

    @Test
    void countBySavedQuery() {
        repository.insert(schedule("sch-1"));
        repository.insert(schedule("sch-2"));
        assertThat(repository.countBySavedQuery("sq-1")).isEqualTo(2);
        assertThat(repository.countBySavedQuery("sq-3")).isZero();
    }

    @Test
    void nameTakenDetectsDuplicate() {
        repository.insert(schedule("sch-1", "sq-1", "tenant-1", "Daily report", "daily-csv"));
        assertThat(repository.nameTaken("sq-1", "Daily report", null)).isTrue();
        assertThat(repository.nameTaken("sq-1", "Daily report", "sch-1")).isFalse();
    }

    @Test
    void definitionTakenDetectsDuplicate() {
        repository.insert(schedule("sch-1", "sq-1", "tenant-1", "Daily report", "daily-csv"));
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
        repository.insert(schedule("sch-3", "sq-2", "tenant-1", "Keep", "def-keep"));
        repository.deleteBySavedQuery("sq-1");
        assertThat(repository.findById("sch-1")).isEmpty();
        assertThat(repository.findById("sch-2")).isEmpty();
        assertThat(repository.findById("sch-3")).isPresent();
    }

    @Test
    void claimDueReturnsOnceSchedule() {
        Instant fireAt = now.plusSeconds(3600);
        StoredSchedule once = new StoredSchedule("sch-1", "sq-1", "tenant-1", "actor-1", "One-time", ReportFormat.CSV,
                ScheduleKind.ONCE, null, fireAt, "once-csv", "UTC", true, fireAt, 0, null, null, null, null, now, now,
                false, "READY,FAILED,PAUSED", null, null);
        repository.insert(once);
        ScheduleClaim claim = repository.claimDue(fireAt, 10);
        assertThat(claim.claimed()).hasSize(1);
        StoredSchedule after = repository.findById("sch-1").get();
        assertThat(after.enabled()).isFalse();
        assertThat(after.nextFireAt()).isNull();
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
    void claimDueRespectsLimit() {
        Instant fireAt = now.plusSeconds(3600);
        for (int i = 1; i <= 3; i++) {
            repository.insert(new StoredSchedule("sch-" + i, "sq-1", "tenant-1", "actor-1", "Once " + i,
                    ReportFormat.CSV, ScheduleKind.ONCE, null, fireAt, "once-" + i, "UTC", true, fireAt, 0, null, null,
                    null, null, now, now, false, "READY,FAILED,PAUSED", null, null));
        }

        ScheduleClaim claim = repository.claimDue(fireAt, 2);
        assertThat(claim.claimed()).hasSize(2);
    }

    @Test
    void claimDueSkipsFutureSchedule() {
        repository.insert(schedule("sch-1"));
        ScheduleClaim claim = repository.claimDue(now, 10);
        assertThat(claim.claimed()).isEmpty();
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
    }

    @Test
    void insertAndListRuns() {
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
        List<ScheduleRunRow> page2 = repository.listRuns("sch-1", 2, 2);
        assertThat(page2).hasSize(1);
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
    void savedQueryNameReturnsSavedNameOrNullWhenMissing() {
        assertThat(repository.savedQueryName("sq-1")).isEqualTo("Orders report");
        assertThat(repository.savedQueryName("missing")).isNull();
    }

    @Test
    void restoreOnceReEnablesSchedule() {
        Instant fireAt = now.plusSeconds(3600);
        StoredSchedule once = new StoredSchedule("sch-1", "sq-1", "tenant-1", "actor-1", "One-time", ReportFormat.CSV,
                ScheduleKind.ONCE, null, fireAt, "once-csv", "UTC", true, fireAt, 0, null, null, null, null, now, now,
                false, "READY,FAILED,PAUSED", null, null);
        repository.insert(once);
        repository.claimDue(fireAt, 10);
        assertThat(repository.findById("sch-1").get().enabled()).isFalse();
        Instant nextFire = now.plusSeconds(7200);
        repository.restoreOnce("sch-1", nextFire);
        StoredSchedule after = repository.findById("sch-1").get();
        assertThat(after.enabled()).isTrue();
        assertThat(after.nextFireAt()).isEqualTo(nextFire);
    }

    @Test
    void persistsNotificationColumnsAndCancelsPendingOutboxOnDeleteAndDeleteBySavedQuery() {
        StoredSchedule s1 = new StoredSchedule("sch-1", "sq-1", "tenant-1", "actor-1", "Daily", ReportFormat.CSV,
                ScheduleKind.RECURRING, "0 9 * * *", null, "def-1", "UTC", true, now.plusSeconds(3600), 0, null, null,
                null, null, now, now, true, "READY,PAUSED", "alice@company.com", "ar");
        StoredSchedule s2 = new StoredSchedule("sch-2", "sq-1", "tenant-1", "actor-1", "Weekly", ReportFormat.XLSX,
                ScheduleKind.RECURRING, "0 10 * * MON", null, "def-2", "UTC", true, now.plusSeconds(7200), 0, null,
                null, null, null, now, now, true, "READY", "alice@company.com", null);
        repository.insert(s1);
        repository.insert(s2);

        StoredSchedule loaded = repository.findById("sch-1").orElseThrow();
        assertThat(loaded.notifyEmailEnabled()).isTrue();
        assertThat(loaded.notifyEvents()).isEqualTo("READY,PAUSED");
        assertThat(loaded.notifyEmailAddress()).isEqualTo("alice@company.com");
        assertThat(loaded.notifyLocale()).isEqualTo("ar");

        Timestamp ts = Timestamp.from(now);
        jdbc.update("""
                INSERT INTO nabeh_notifications (notification_id, event_key, tenant_id, actor_id, event_type,
                    schedule_id, saved_query_id, report_id, title, message, read_at, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?)""", "ntf-1", "sched-ready:rep-1", "tenant-1",
                "actor-1", "REPORT_READY", "sch-1", "sq-1", "rep-1", "Daily ready", "Ready", ts, ts);
        insertDelivery("ndl-1-pending", "k1", "sch-1", "PENDING", ts);
        insertDelivery("ndl-1-sent", "k2", "sch-1", "SENT", ts);
        insertDelivery("ndl-2-pending", "k3", "sch-2", "PENDING", ts);
        insertDelivery("ndl-2-dead", "k4", "sch-2", "DEAD", ts);

        repository.delete("sch-1");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM nabeh_notification_deliveries WHERE delivery_id = 'ndl-1-pending'",
                Integer.class)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM nabeh_notification_deliveries WHERE delivery_id = 'ndl-1-sent'", Integer.class))
                        .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM nabeh_notifications WHERE notification_id = 'ntf-1'",
                Integer.class)).isEqualTo(1);

        repository.deleteBySavedQuery("sq-1");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM nabeh_notification_deliveries WHERE delivery_id = 'ndl-2-pending'",
                Integer.class)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM nabeh_notification_deliveries WHERE delivery_id = 'ndl-2-dead'", Integer.class))
                        .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM nabeh_notifications WHERE notification_id = 'ntf-1'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void claimDueReturnsPausedSchedulesWithRunIdForInvalidCronAndTimezone() {
        Instant dueAt = Instant.parse("2026-10-01T08:00:00Z");
        StoredSchedule badCron = new StoredSchedule("sch-bad-cron", "sq-1", "tenant-1", "actor-1", "Bad cron",
                ReportFormat.CSV, ScheduleKind.RECURRING, "not a cron", null, "bad-cron", "UTC", true, dueAt, 0, null,
                null, null, null, now, now, true, "READY,FAILED,PAUSED", "a@b.com", "ar");
        StoredSchedule badTz = new StoredSchedule("sch-bad-tz", "sq-1", "tenant-1", "actor-1", "Bad tz",
                ReportFormat.CSV, ScheduleKind.RECURRING, "0 8 * * *", null, "bad-tz", "Mars/Olympus", true, dueAt, 0,
                null, null, null, null, now, now, false, "PAUSED", null, null);
        repository.insert(badCron);
        repository.insert(badTz);

        ScheduleClaim claim = repository.claimDue(dueAt, 10);
        assertThat(claim.pausedSchedules()).hasSize(2);
        assertThat(claim.pausedSchedules()).extracting(ScheduleRows.PausedSchedule::scheduleId)
                .containsExactlyInAnyOrder("sch-bad-cron", "sch-bad-tz");
        assertThat(claim.pausedSchedules()).allSatisfy(p -> {
            assertThat(p.runId()).startsWith("sr-");
            assertThat(p.pausedReason()).isEqualTo("INVALID_CRON");
        });
    }

    private void insertDelivery(String id, String key, String scheduleId, String status, Timestamp ts) {
        jdbc.update("""
                INSERT INTO nabeh_notification_deliveries (delivery_id, event_key, channel_id, tenant_id, actor_id,
                    recipient, event_type, schedule_id, report_id, payload_json, status, attempts, max_attempts,
                    next_attempt_at, locked_until, sent_at, last_error_code, last_error_message, created_at, updated_at)
                VALUES (?, ?, 'email', 'tenant-1', 'actor-1', 'alice@company.com', 'REPORT_READY', ?, 'rep-1', '{}',
                    ?, 0, 5, ?, NULL, NULL, NULL, NULL, ?, ?)""", id, key, scheduleId, status, ts, ts, ts);
    }
}
