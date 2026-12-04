package io.github.nabehhq.nabeh.savedquery.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

/** Persistence for {@code nabeh_schedules} and {@code nabeh_schedule_runs}. */
public interface ScheduleRepository {

    void insert(ScheduleRows.StoredSchedule schedule);

    Optional<ScheduleRows.StoredSchedule> findById(String scheduleId);

    /**
     * Schedules visible in {@code tenantId}, newest {@code created_at} first. {@code savedQueryId} restricts to one
     * favorite. The service applies the text filter and the cursor, because the summary is computed.
     */
    List<ScheduleRows.StoredSchedule> list(@Nullable String tenantId, @Nullable String savedQueryId);

    int countBySavedQuery(String savedQueryId);

    boolean nameTaken(String savedQueryId, String name, @Nullable String exceptScheduleId);

    boolean definitionTaken(String savedQueryId, String definitionKey, @Nullable String exceptScheduleId);

    void replace(ScheduleRows.StoredSchedule schedule);

    /** Deletes the schedule and its run rows. Reports it produced stay. */
    void delete(String scheduleId);

    /** Deletes every schedule of a favorite and their run rows. */
    void deleteBySavedQuery(String savedQueryId);

    ScheduleRows.ScheduleClaim claimDue(Instant now, int limit);

    /** Puts a skipped once back on the clock at the same instant. */
    void restoreOnce(String scheduleId, Instant nextFireAt);

    void recordFailure(String scheduleId, int failures, boolean pause);

    /** Clears the failure streak without moving the clock. A ready recurring run. */
    void clearFailures(String scheduleId);

    void noteRun(String scheduleId, Instant at, String outcome, @Nullable String reportId);

    void insertRun(ScheduleRows.ScheduleRunRow row);

    /** Newest {@code scheduled_for} first, starting at a zero-based offset. */
    List<ScheduleRows.ScheduleRunRow> listRuns(String scheduleId, int offset, int limit);

    default List<ScheduleRows.ScheduleRunRow> listRuns(String scheduleId, int limit) {
        return listRuns(scheduleId, 0, limit);
    }

    int countRuns(String scheduleId);

    Optional<ScheduleRows.ScheduleRunRow> findRunByReportId(String reportId);

    void trimRuns(String scheduleId, int keep);

    @Nullable
    String savedQueryName(String savedQueryId);
}
