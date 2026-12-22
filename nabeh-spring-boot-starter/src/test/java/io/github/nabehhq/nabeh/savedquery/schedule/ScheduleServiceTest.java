package io.github.nabehhq.nabeh.savedquery.schedule;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportMetadata;
import io.github.nabehhq.nabeh.api.ReportOrigin;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.api.SavedQuery;
import io.github.nabehhq.nabeh.api.ScheduleKind;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.report.ReportGenerationService;
import io.github.nabehhq.nabeh.report.repository.InMemoryReportMetadataRepository;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;
import io.github.nabehhq.nabeh.savedquery.repository.InMemorySavedQueryRepository;
import io.github.nabehhq.nabeh.savedquery.repository.InMemoryScheduleRepository;
import io.github.nabehhq.nabeh.savedquery.repository.SavedQueryRecord;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRows;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.HttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScheduleServiceTest {

    private static final Instant DUE = Instant.parse("2026-10-01T06:00:00Z");
    private static final Instant NOW = Instant.parse("2026-10-03T12:00:00Z");

    private final InMemorySavedQueryRepository saved = new InMemorySavedQueryRepository();
    private final InMemoryScheduleRepository schedules = new InMemoryScheduleRepository(saved);
    private final InMemoryReportMetadataRepository reports = new InMemoryReportMetadataRepository();
    private final SqlPlanner planner = mock(SqlPlanner.class);
    private final ReportGenerationService generation = mock(ReportGenerationService.class);
    private final NabehCallerResolver callers = mock(NabehCallerResolver.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final NabehProperties properties = new NabehProperties();
    private ScheduleService service;

    @BeforeEach
    void setUp() {
        properties.getReport().setEnabled(true);
        when(callers.resolveCaller(any())).thenReturn(new CallerScope("alice", "tenant"));
        when(generation.capabilities()).thenReturn(
                new ReportGenerationService.Capabilities(true, List.of("csv", "xlsx"), 1000, 1_000_000, false, true));
        service = new ScheduleService(schedules, saved, reports, generation, planner, new ScheduleCompiler(),
                properties, callers, meters);
        saved.save(favorite("SELECT 1", ReportFormat.CSV));
    }

    @Test
    void twoFormatsAdmitTwoReportsAndIgnoreALaterFavoriteEdit() {
        ScheduleRows.StoredSchedule csv = due("sch-csv", "Morning", ReportFormat.CSV, "0 8 * * *");
        ScheduleRows.StoredSchedule xlsx = due("sch-xlsx", "Workbook", ReportFormat.XLSX, "0 9 * * *");
        saved.update(new SavedQueryRecord(favorite("SELECT edited", ReportFormat.CSV).query(), "hash"), false);
        when(generation.admitSavedQuery(any(), any(), any(), any(), any(), any())).thenReturn(admitted("rep-csv"),
                admitted("rep-xlsx"));

        service.tick(NOW);

        ArgumentCaptor<ReportFormat> formats = ArgumentCaptor.forClass(ReportFormat.class);
        verify(generation, times(2)).admitSavedQuery(any(), formats.capture(), any(), any(), any(),
                eq(ReportOrigin.SCHEDULE));
        assertThat(formats.getAllValues()).containsExactlyInAnyOrder(ReportFormat.CSV, ReportFormat.XLSX);
        assertThat(schedules.findById(csv.scheduleId()).orElseThrow().lastOutcome()).isEqualTo("ADMITTED");
        assertThat(schedules.findById(xlsx.scheduleId()).orElseThrow().lastOutcome()).isEqualTo("ADMITTED");
    }

    @Test
    void duplicateClockIsRejectedUnlessTheFormatDiffers() {
        create("A", "csv", "RECURRING", "0 8 * * *", null);
        assertCode("SCHEDULE_DUPLICATE", () -> create("B", "csv", "RECURRING", "0 8 * * *", null));
        create("C", "xlsx", "RECURRING", "0 8 * * *", null);

        create("Once A", "csv", "ONCE", null, "2027-01-01T08:00:00");
        assertCode("SCHEDULE_DUPLICATE", () -> create("Once B", "csv", "ONCE", null, "2027-01-01T08:00:00"));
        create("Once C", "xlsx", "ONCE", null, "2027-01-01T08:00:00");
    }

    @Test
    void onceFiresOnceThenStaysOffAndADowntimeSlotStillFires() {
        dueOnce("sch-once", DUE);
        when(generation.admitSavedQuery(any(), any(), any(), any(), any(), any())).thenReturn(admitted("rep-1"));

        service.tick(NOW);
        service.tick(NOW.plusSeconds(120));

        verify(generation, times(1)).admitSavedQuery(any(), eq(ReportFormat.CSV), any(), any(), any(), any());
        ScheduleRows.StoredSchedule row = schedules.findById("sch-once").orElseThrow();
        assertThat(row.enabled()).isFalse();
        assertThat(row.nextFireAt()).isNull();
        assertThat(row.lastOutcome()).isEqualTo("ADMITTED");
    }

    @Test
    void overlapRestoresAOnceAndStillAdmitsTheOtherSchedule() {
        dueOnce("sch-a", DUE);
        due("sch-b", "Other", ReportFormat.CSV, "0 9 * * *");
        reports.save(active("rep-old", "sch-a"));
        when(generation.admitSavedQuery(any(), any(), any(), any(), any(), any())).thenReturn(admitted("rep-b"));

        service.tick(NOW);

        assertThat(schedules.listRuns("sch-a", 5)).extracting(ScheduleRows.ScheduleRunRow::outcome)
                .containsExactly("SKIPPED_OVERLAP");
        assertThat(schedules.findById("sch-a").orElseThrow().enabled()).isTrue();
        assertThat(schedules.findById("sch-a").orElseThrow().nextFireAt()).isEqualTo(DUE);
        assertThat(schedules.findById("sch-b").orElseThrow().lastOutcome()).isEqualTo("ADMITTED");
    }

    @Test
    void guardRejectionPausesAOnceImmediately() {
        dueOnce("sch-once", DUE);
        when(planner.validate(any(), eq(QueryMode.REPORT), any(QueryCancellation.class)))
                .thenThrow(new GuardRejectedException("no", "SELECT 1",
                        List.of(new SqlViolation("COLUMN_DENIED", "denied", "secret"))));

        service.tick(NOW);
        service.tick(NOW.plusSeconds(60));

        ScheduleRows.StoredSchedule paused = schedules.findById("sch-once").orElseThrow();
        assertThat(paused.enabled()).isFalse();
        assertThat(paused.paused()).isTrue();
        assertThat(paused.pausedReason()).isEqualTo("CONSECUTIVE_FAILURES");
        verify(generation, never()).admitSavedQuery(any(), any(), any(), any(), any(), any());
        assertThat(schedules.listRuns("sch-once", 5)).hasSize(1);
    }

    @Test
    void invalidClocksAndARerunOfAFinishedOnceAreRejected() {
        assertCode("INVALID_SCHEDULE", () -> create("Past", "csv", "ONCE", null, "2020-01-01T08:00:00"));
        assertCode("INVALID_SCHEDULE", () -> service.create("sq-1", new ScheduleService.Write("Mixed", true, "csv",
                "RECURRING", "UTC", null, null, null, null, "0 8 * * *", "2027-01-01T08:00:00"), request()));

        ScheduleRows.StoredSchedule ran = dueOnce("sch-ran", DUE);
        schedules.replace(new ScheduleRows.StoredSchedule(ran.scheduleId(), ran.savedQueryId(), ran.tenantId(),
                ran.actorId(), ran.name(), ran.format(), ran.kind(), ran.cron(), ran.runAt(), ran.definitionKey(),
                ran.timezone(), false, null, 0, null, NOW, "rep-1", "ADMITTED", ran.createdAt(), NOW, false,
                "READY,FAILED,PAUSED", null, null));
        assertCode("INVALID_SCHEDULE",
                () -> service.patch(ran.scheduleId(),
                        new ScheduleService.Write(null, true, null, null, null, null, null, null, null, null, null),
                        request()));
    }

    @Test
    void namesAreUniqueAndARenameLeavesTheClock() {
        ScheduleRows.StoredSchedule row = create("Morning", "csv", "RECURRING", "0 8 * * *", null);
        assertCode("SCHEDULE_NAME_TAKEN", () -> create("Morning", "csv", "RECURRING", "0 9 * * *", null));
        assertCode("INVALID_NAME", () -> create("  ", "csv", "RECURRING", "0 10 * * *", null));

        Instant next = row.nextFireAt();
        ScheduleRows.StoredSchedule renamed = service.patch(row.scheduleId(),
                new ScheduleService.Write("Evening", null, null, null, null, null, null, null, null, null, null),
                request());
        assertThat(renamed.name()).isEqualTo("Evening");
        assertThat(renamed.cron()).isEqualTo(row.cron());
        assertThat(renamed.nextFireAt()).isEqualTo(next);
        assertThat(renamed.consecutiveFailures()).isZero();
    }

    @Test
    void theTwentyFirstCreateHitsTheCap() {
        for (int hour = 0; hour < 20; hour++) {
            create("Slot " + hour, "csv", "RECURRING", "0 " + hour + " * * *", null);
        }
        assertCode("SCHEDULE_LIMIT", () -> create("Overflow", "csv", "RECURRING", "30 0 * * *", null));
    }

    @Test
    void twoTicksOfOneSlotAdmitOnce() {
        due("sch-1", "Daily", ReportFormat.CSV, "0 8 * * *");
        when(generation.admitSavedQuery(any(), any(), any(), any(), any(), any())).thenReturn(admitted("rep-1"));
        service.tick(NOW);
        service.tick(NOW.plusSeconds(30));
        verify(generation, times(1)).admitSavedQuery(any(), any(), any(), any(), any(), any());
    }

    @Test
    void unsupportedFormatPausesOnlyThatSchedule() {
        ScheduleRows.StoredSchedule bad = dueOnce("sch-bad", DUE);
        schedules.replace(new ScheduleRows.StoredSchedule(bad.scheduleId(), bad.savedQueryId(), bad.tenantId(),
                bad.actorId(), bad.name(), ReportFormat.XLSX, bad.kind(), bad.cron(), bad.runAt(), bad.definitionKey(),
                bad.timezone(), true, DUE, 0, null, null, null, null, bad.createdAt(), bad.updatedAt(), false,
                "READY,FAILED,PAUSED", null, null));
        due("sch-ok", "Ok", ReportFormat.CSV, "0 9 * * *");
        when(generation.admitSavedQuery(any(), eq(ReportFormat.XLSX), any(), any(), any(), any()))
                .thenThrow(new NabehException("UNSUPPORTED_FORMAT", "xlsx"));
        when(generation.admitSavedQuery(any(), eq(ReportFormat.CSV), any(), any(), any(), any()))
                .thenReturn(admitted("rep-ok"));

        service.tick(NOW);

        assertThat(schedules.findById("sch-bad").orElseThrow().paused()).isTrue();
        assertThat(schedules.findById("sch-ok").orElseThrow().lastOutcome()).isEqualTo("ADMITTED");
    }

    @Test
    void queueFullDoesNotCountAndTheFifthGuardPausesARecurringSchedule() {
        ScheduleRows.StoredSchedule row = due("sch-1", "Daily", ReportFormat.CSV, "0 8 * * *");
        when(generation.admitSavedQuery(any(), any(), any(), any(), any(), any()))
                .thenThrow(new NabehException("QUEUE_FULL", "full"));
        service.fire(schedules.claimDue(NOW, 10).claimed().get(0), NOW);
        assertThat(schedules.findById(row.scheduleId()).orElseThrow().consecutiveFailures()).isZero();

        when(planner.validate(any(), eq(QueryMode.REPORT), any(QueryCancellation.class)))
                .thenThrow(new GuardRejectedException("no", "SELECT 1",
                        List.of(new SqlViolation("COLUMN_DENIED", "denied", "secret"))));
        for (int i = 0; i < 5; i++) {
            schedules.replace(copyDue(schedules.findById(row.scheduleId()).orElseThrow(), DUE.plusSeconds(i)));
            service.fire(schedules.claimDue(NOW, 10).claimed().get(0), NOW);
        }
        assertThat(schedules.findById(row.scheduleId()).orElseThrow().paused()).isTrue();
        assertThat(schedules.findById(row.scheduleId()).orElseThrow().consecutiveFailures()).isEqualTo(5);
    }

    @Test
    void runHistoryPagesNewestFirst() {
        ScheduleRows.StoredSchedule row = due("sch-hist", "Morning", ReportFormat.CSV, "0 8 * * *");
        insertRun("sr-old", row.scheduleId(), Instant.parse("2026-10-01T00:00:00Z"));
        insertRun("sr-mid", row.scheduleId(), Instant.parse("2026-10-02T00:00:00Z"));
        insertRun("sr-new", row.scheduleId(), Instant.parse("2026-10-03T00:00:00Z"));

        ScheduleService.RunPage first = service.history(row.scheduleId(), 0, 2, request());
        assertThat(first.total()).isEqualTo(3);
        assertThat(first.totalPages()).isEqualTo(2);
        assertThat(first.items()).extracting(ScheduleService.RunView::runId).containsExactly("sr-new", "sr-mid");

        ScheduleService.RunPage second = service.history(row.scheduleId(), 1, 2, request());
        assertThat(second.items()).extracting(ScheduleService.RunView::runId).containsExactly("sr-old");
        assertThat(second.page()).isEqualTo(1);
    }

    @Test
    void runNowIsListedWithoutMovingTheClock() {
        ScheduleRows.StoredSchedule row = due("sch-now", "Morning", ReportFormat.CSV, "0 8 * * *");
        when(generation.admitSavedQuery(any(), any(), any(), any(), any(), eq(ReportOrigin.SAVED)))
                .thenReturn(admitted("rep-now"));

        service.runNow(row.scheduleId(), request());

        ScheduleRows.ScheduleRunRow run = schedules.listRuns(row.scheduleId(), 10).get(0);
        assertThat(run.outcome()).isEqualTo("ADMITTED");
        assertThat(run.reportId()).isEqualTo("rep-now");
        ScheduleRows.StoredSchedule after = schedules.findById(row.scheduleId()).orElseThrow();
        assertThat(after.enabled()).isTrue();
        assertThat(after.nextFireAt()).isEqualTo(DUE);
        assertThat(after.lastReportId()).isEqualTo("rep-now");
        assertThat(after.lastRunAt()).isNotNull();
        verify(generation).admitSavedQuery(any(), eq(ReportFormat.CSV), eq("UTC"), any(), any(),
                eq(ReportOrigin.SAVED));
    }

    @Test
    void listPagesNewestFirstAndStillAcceptsACursor() {
        insert("sch-old", "Old", Instant.parse("2026-10-01T00:00:00Z"));
        insert("sch-mid", "Mid", Instant.parse("2026-10-02T00:00:00Z"));
        insert("sch-new", "New", Instant.parse("2026-10-03T00:00:00Z"));

        ScheduleService.Page first = service.list(null, null, 0, 2, null, request());
        assertThat(first.items()).extracting(ScheduleRows.StoredSchedule::name).containsExactly("New", "Mid");
        assertThat(first.total()).isEqualTo(3);
        assertThat(first.totalPages()).isEqualTo(2);
        assertThat(first.page()).isZero();
        assertThat(first.size()).isEqualTo(2);
        assertThat(first.nextCursor()).isEqualTo("2026-10-02T00:00:00Z|sch-mid");

        ScheduleService.Page second = service.list(null, null, 1, 2, null, request());
        assertThat(second.items()).extracting(ScheduleRows.StoredSchedule::name).containsExactly("Old");
        assertThat(second.nextCursor()).isNull();

        ScheduleService.Page byCursor = service.list(null, null, 0, 2, first.nextCursor(), request());
        assertThat(byCursor.items()).extracting(ScheduleRows.StoredSchedule::name).containsExactly("Old");
        assertThat(byCursor.total()).isEqualTo(3);

        assertThat(service.list("new", null, 0, 20, null, request()).total()).isEqualTo(1);
        assertCode("INVALID_CURSOR", () -> service.list(null, null, 0, 20, "nope", request()));
    }

    @Test
    void previewCompilesCronAndComputesNextFire() {
        ScheduleService.Preview preview = service.preview(new ScheduleService.Write("Preview", true, "csv", "RECURRING",
                "UTC", "DAILY", "09:30", null, null, null, null), request());
        assertThat(preview.kind()).isEqualTo("RECURRING");
        assertThat(preview.cron()).isEqualTo("30 9 * * *");
        assertThat(preview.nextFireAt()).isNotNull();
    }

    @Test
    void patchPausesAndResumesScheduleAndUpdatesFields() {
        ScheduleRows.StoredSchedule created = create("Morning", "csv", "RECURRING", "0 8 * * *", null);
        assertThat(service.countFor("sq-1")).isEqualTo(1);

        ScheduleRows.StoredSchedule paused = service.patch(created.scheduleId(),
                new ScheduleService.Write(null, false, null, null, null, null, null, null, null, null, null),
                request());
        assertThat(paused.enabled()).isFalse();
        assertThat(paused.pausedReason()).isNull();
        assertThat(paused.nextFireAt()).isNull();

        ScheduleRows.StoredSchedule resumed = service.patch(created.scheduleId(), new ScheduleService.Write("Updated",
                true, "xlsx", null, "UTC", null, null, null, null, "0 10 * * *", null), request());
        assertThat(resumed.name()).isEqualTo("Updated");
        assertThat(resumed.enabled()).isTrue();
        assertThat(resumed.format()).isEqualTo(ReportFormat.XLSX);
        assertThat(resumed.cron()).isEqualTo("0 10 * * *");
        assertThat(resumed.pausedReason()).isNull();
    }

    @Test
    void onTerminalIncrementsFailuresAndClearsOnReady() {
        ScheduleRows.StoredSchedule created = create("Morning", "csv", "RECURRING", "0 8 * * *", null);

        schedules.insertRun(new ScheduleRows.ScheduleRunRow("sr-term-1", created.scheduleId(), "sq-1", "tenant",
                "alice", DUE, NOW, "ADMITTED", "rep-term-1", null, null));
        service.onTerminal("sq-1", "rep-term-1", ReportOrigin.SCHEDULE, ReportStatus.FAILED, "SQL_SCHEMA_MISMATCH");
        assertThat(schedules.findById(created.scheduleId()).orElseThrow().consecutiveFailures()).isEqualTo(1);

        schedules.insertRun(new ScheduleRows.ScheduleRunRow("sr-term-2", created.scheduleId(), "sq-1", "tenant",
                "alice", DUE, NOW, "ADMITTED", "rep-term-2", null, null));
        service.onTerminal("sq-1", "rep-term-2", ReportOrigin.SCHEDULE, ReportStatus.READY, null);
        assertThat(schedules.findById(created.scheduleId()).orElseThrow().consecutiveFailures()).isZero();
    }

    @Test
    void deleteRemovesSchedule() {
        ScheduleRows.StoredSchedule created = create("Morning", "csv", "RECURRING", "0 8 * * *", null);
        service.delete(created.scheduleId(), request());
        assertThat(schedules.findById(created.scheduleId())).isEmpty();
    }

    @Test
    void onceScheduleRestoresSlotWhenActiveReportCapReached() {
        dueOnce("sch-once-cap", DUE);
        when(generation.admitSavedQuery(any(), any(), any(), any(), any(), any()))
                .thenThrow(new NabehException("TOO_MANY_ACTIVE_REPORTS", "cap"));

        service.tick(NOW);

        ScheduleRows.StoredSchedule restoredOnce = schedules.findById("sch-once-cap").orElseThrow();
        assertThat(restoredOnce.enabled()).isTrue();
        assertThat(restoredOnce.nextFireAt()).isEqualTo(DUE);
        assertThat(schedules.listRuns("sch-once-cap", 5)).extracting(ScheduleRows.ScheduleRunRow::outcome)
                .containsExactly("SKIPPED_CAP");
    }

    private void insertRun(String runId, String scheduleId, Instant at) {
        schedules.insertRun(new ScheduleRows.ScheduleRunRow(runId, scheduleId, "sq-1", "tenant", "alice", at, at,
                "ADMITTED", null, null, null));
    }

    private void insert(String id, String name, Instant created) {
        schedules.insert(new ScheduleRows.StoredSchedule(id, "sq-1", "tenant", "alice", name, ReportFormat.CSV,
                ScheduleKind.RECURRING, "0 8 * * *", null, "R|0 8 * * *|UTC|csv|" + id, "UTC", true, DUE, 0, null, null,
                null, null, created, created, false, "READY,FAILED,PAUSED", null, null));
    }

    private ScheduleRows.StoredSchedule create(String name, String format, String kind, String cron, String runAt) {
        return service.create("sq-1",
                new ScheduleService.Write(name, true, format, kind, "UTC", null, null, null, null, cron, runAt),
                request());
    }

    private ScheduleRows.StoredSchedule due(String id, String name, ReportFormat format, String cron) {
        ScheduleRows.StoredSchedule row = new ScheduleRows.StoredSchedule(id, "sq-1", "tenant", "alice", name, format,
                ScheduleKind.RECURRING, cron, null, "R|" + cron + "|UTC|" + format.id(), "UTC", true, DUE, 0, null,
                null, null, null, DUE, DUE, false, "READY,FAILED,PAUSED", null, null);
        schedules.insert(row);
        return row;
    }

    private ScheduleRows.StoredSchedule dueOnce(String id, Instant runAt) {
        ScheduleRows.StoredSchedule row = new ScheduleRows.StoredSchedule(id, "sq-1", "tenant", "alice", id,
                ReportFormat.CSV, ScheduleKind.ONCE, null, runAt, "O|" + runAt.toEpochMilli() + "|csv", "UTC", true,
                runAt, 0, null, null, null, null, DUE, DUE, false, "READY,FAILED,PAUSED", null, null);
        schedules.insert(row);
        return row;
    }

    private static ScheduleRows.StoredSchedule copyDue(ScheduleRows.StoredSchedule row, Instant next) {
        return new ScheduleRows.StoredSchedule(row.scheduleId(), row.savedQueryId(), row.tenantId(), row.actorId(),
                row.name(), row.format(), row.kind(), row.cron(), row.runAt(), row.definitionKey(), row.timezone(),
                true, next, row.consecutiveFailures(), null, row.lastRunAt(), row.lastReportId(), row.lastOutcome(),
                row.createdAt(), row.updatedAt(), row.notifyEmailEnabled(), row.notifyEvents(),
                row.notifyEmailAddress(), row.notifyLocale());
    }

    private SavedQueryRecord favorite(String sql, ReportFormat format) {
        return new SavedQueryRecord(new SavedQuery("sq-1", "tenant", "alice", "Daily", sql, format, DUE, DUE, DUE, null,
                null, null, null, null, null, false), "hash");
    }

    private ReportRecord active(String reportId, String scheduleId) {
        Instant created = NOW.minusSeconds(30);
        ReportMetadata metadata = new ReportMetadata(reportId, "tenant", "alice", "Daily", ReportFormat.CSV,
                ReportStatus.GENERATING, ReportStage.STREAMING, 0, 0, 0, created, created, created.plusSeconds(86_400),
                null, null, "sq-1", ReportOrigin.SCHEDULE);
        return new ReportRecord(metadata, "key", "sched:" + scheduleId + ":2026-10-01T06:00:00Z", "UTC", null,
                "SELECT 1");
    }

    private ReportRecord admitted(String reportId) {
        Instant created = NOW;
        ReportMetadata metadata = new ReportMetadata(reportId, "tenant", "alice", "Daily", ReportFormat.CSV,
                ReportStatus.QUEUED, ReportStage.QUEUED, 0, 0, 0, created, created, created.plusSeconds(86_400), null,
                null, "sq-1", ReportOrigin.SCHEDULE);
        return new ReportRecord(metadata, "key", null, "UTC", null, "SELECT 1");
    }

    private static void assertCode(String code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOf(NabehException.class)
                .extracting(error -> ((NabehException) error).getErrorCode()).isEqualTo(code);
    }

    private static HttpServletRequest request() {
        return new MockHttpServletRequest();
    }
}
