package io.github.nabehhq.nabeh.savedquery.repository;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.support.CronExpression;

import io.github.nabehhq.nabeh.api.ScheduleKind;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRepository;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleCompiler;

/** Process-local schedules. Lost on restart, same as the in-memory favorite store. */
public class InMemoryScheduleRepository implements ScheduleRepository {

    private final ConcurrentHashMap<String, ScheduleRows.StoredSchedule> schedules = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ScheduleRows.ScheduleRunRow> runs = new ConcurrentHashMap<>();
    private final SavedQueryRepository favorites;
    private final @Nullable ObjectProvider<NotificationDeliveryRepository> deliveries;
    private final Object claimLock = new Object();

    public InMemoryScheduleRepository(SavedQueryRepository favorites) {
        this(favorites, null);
    }

    public InMemoryScheduleRepository(SavedQueryRepository favorites,
            @Nullable ObjectProvider<NotificationDeliveryRepository> deliveries) {
        this.favorites = favorites;
        this.deliveries = deliveries;
    }

    @Override
    public void insert(ScheduleRows.StoredSchedule schedule) {
        schedules.put(schedule.scheduleId(), schedule);
    }

    @Override
    public Optional<ScheduleRows.StoredSchedule> findById(String scheduleId) {
        return Optional.ofNullable(schedules.get(scheduleId));
    }

    @Override
    public List<ScheduleRows.StoredSchedule> list(@Nullable String tenantId, @Nullable String savedQueryId) {
        String tenant = tenantId == null ? "" : tenantId;
        List<ScheduleRows.StoredSchedule> rows = new ArrayList<>();
        for (ScheduleRows.StoredSchedule row : schedules.values()) {
            if (!tenant.equals(row.tenantId() == null ? "" : row.tenantId())) {
                continue;
            }
            if (savedQueryId != null && !savedQueryId.isBlank() && !savedQueryId.equals(row.savedQueryId())) {
                continue;
            }
            rows.add(row);
        }
        rows.sort(Comparator.comparing(ScheduleRows.StoredSchedule::createdAt).reversed()
                .thenComparing(Comparator.comparing(ScheduleRows.StoredSchedule::scheduleId).reversed()));
        return rows;
    }

    @Override
    public int countBySavedQuery(String savedQueryId) {
        int count = 0;
        for (ScheduleRows.StoredSchedule row : schedules.values()) {
            if (savedQueryId.equals(row.savedQueryId())) {
                count++;
            }
        }
        return count;
    }

    @Override
    public boolean nameTaken(String savedQueryId, String name, @Nullable String exceptScheduleId) {
        for (ScheduleRows.StoredSchedule row : schedules.values()) {
            if (savedQueryId.equals(row.savedQueryId()) && name.equals(row.name())
                    && !row.scheduleId().equals(exceptScheduleId)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean definitionTaken(String savedQueryId, String definitionKey, @Nullable String exceptScheduleId) {
        for (ScheduleRows.StoredSchedule row : schedules.values()) {
            if (savedQueryId.equals(row.savedQueryId()) && definitionKey.equals(row.definitionKey())
                    && !row.scheduleId().equals(exceptScheduleId)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void replace(ScheduleRows.StoredSchedule schedule) {
        schedules.put(schedule.scheduleId(), schedule);
    }

    @Override
    public void delete(String scheduleId) {
        if (deliveries != null) {
            NotificationDeliveryRepository deliveryRepo = deliveries.getIfAvailable();
            if (deliveryRepo != null) {
                deliveryRepo.cancelPendingBySchedule(scheduleId);
            }
        }
        schedules.remove(scheduleId);
        runs.values().removeIf(run -> scheduleId.equals(run.scheduleId()));
    }

    @Override
    public void deleteBySavedQuery(String savedQueryId) {
        List<String> ids = new ArrayList<>();
        for (ScheduleRows.StoredSchedule row : schedules.values()) {
            if (savedQueryId.equals(row.savedQueryId())) {
                ids.add(row.scheduleId());
            }
        }
        for (String id : ids) {
            delete(id);
        }
    }

    @Override
    public ScheduleRows.ScheduleClaim claimDue(Instant now, int limit) {
        int effective = Math.max(1, Math.min(limit, 100));
        synchronized (claimLock) {
            List<ScheduleRows.StoredSchedule> due = new ArrayList<>();
            for (ScheduleRows.StoredSchedule row : schedules.values()) {
                if (!row.enabled() || row.nextFireAt() == null || row.nextFireAt().isAfter(now)) {
                    continue;
                }
                due.add(row);
            }
            due.sort(Comparator.comparing(ScheduleRows.StoredSchedule::nextFireAt)
                    .thenComparing(ScheduleRows.StoredSchedule::scheduleId));
            if (due.size() > effective) {
                due = due.subList(0, effective);
            }
            List<ScheduleRows.DueSchedule> claimed = new ArrayList<>();
            int lost = 0;
            List<ScheduleRows.PausedSchedule> pausedSchedules = new ArrayList<>();
            for (ScheduleRows.StoredSchedule row : due) {
                if (row.kind() == ScheduleKind.ONCE) {
                    if (claimOnce(row.scheduleId(), row.nextFireAt())) {
                        claimed.add(dueOf(row));
                    } else {
                        lost++;
                    }
                    continue;
                }
                CronExpression expression = ScheduleCompiler.tryParse(row.cron());
                ZoneId zone = zoneOrNull(row.timezone());
                ZonedDateTime next = expression == null || zone == null ? null : expression.next(now.atZone(zone));
                if (expression == null || zone == null || next == null) {
                    ScheduleRows.PausedSchedule paused = pauseInvalid(row.scheduleId(), row.nextFireAt(), now);
                    if (paused != null) {
                        pausedSchedules.add(paused);
                    } else {
                        lost++;
                    }
                    continue;
                }
                if (claimRecurring(row.scheduleId(), row.nextFireAt(), next.toInstant())) {
                    claimed.add(dueOf(row));
                } else {
                    lost++;
                }
            }
            return new ScheduleRows.ScheduleClaim(List.copyOf(claimed), lost, List.copyOf(pausedSchedules));
        }
    }

    @Override
    public void restoreOnce(String scheduleId, Instant nextFireAt) {
        schedules.computeIfPresent(scheduleId, (id, row) -> copy(row, true, nextFireAt, row.consecutiveFailures(),
                row.pausedReason(), row.lastRunAt(), row.lastReportId(), row.lastOutcome(), row.updatedAt()));
    }

    @Override
    public void recordFailure(String scheduleId, int failures, boolean pause) {
        schedules.computeIfPresent(scheduleId, (id, row) -> {
            if (pause) {
                return copy(row, false, null, failures, "CONSECUTIVE_FAILURES", row.lastRunAt(), row.lastReportId(),
                        row.lastOutcome(), Instant.now());
            }
            return copy(row, row.enabled(), row.nextFireAt(), failures, row.pausedReason(), row.lastRunAt(),
                    row.lastReportId(), row.lastOutcome(), row.updatedAt());
        });
    }

    @Override
    public void clearFailures(String scheduleId) {
        schedules.computeIfPresent(scheduleId, (id, row) -> copy(row, row.enabled(), row.nextFireAt(), 0,
                row.pausedReason(), row.lastRunAt(), row.lastReportId(), row.lastOutcome(), row.updatedAt()));
    }

    @Override
    public void noteRun(String scheduleId, Instant at, String outcome, @Nullable String reportId) {
        schedules.computeIfPresent(scheduleId,
                (id, row) -> copy(row, row.enabled(), row.nextFireAt(), row.consecutiveFailures(), row.pausedReason(),
                        at, reportId != null ? reportId : row.lastReportId(), outcome, at));
    }

    @Override
    public void insertRun(ScheduleRows.ScheduleRunRow row) {
        runs.put(row.runId(), row);
    }

    @Override
    public List<ScheduleRows.ScheduleRunRow> listRuns(String scheduleId, int offset, int limit) {
        int effective = Math.max(1, Math.min(limit, 200));
        int from = Math.max(offset, 0);
        List<ScheduleRows.ScheduleRunRow> rows = new ArrayList<>();
        for (ScheduleRows.ScheduleRunRow row : runs.values()) {
            if (scheduleId.equals(row.scheduleId())) {
                rows.add(row);
            }
        }
        rows.sort(Comparator.comparing(ScheduleRows.ScheduleRunRow::scheduledFor).reversed()
                .thenComparing(Comparator.comparing(ScheduleRows.ScheduleRunRow::runId).reversed()));
        if (from >= rows.size()) {
            return List.of();
        }
        return List.copyOf(rows.subList(from, Math.min(from + effective, rows.size())));
    }

    @Override
    public int countRuns(String scheduleId) {
        int count = 0;
        for (ScheduleRows.ScheduleRunRow row : runs.values()) {
            if (scheduleId.equals(row.scheduleId())) {
                count++;
            }
        }
        return count;
    }

    @Override
    public Optional<ScheduleRows.ScheduleRunRow> findRunByReportId(String reportId) {
        for (ScheduleRows.ScheduleRunRow row : runs.values()) {
            if (reportId.equals(row.reportId())) {
                return Optional.of(row);
            }
        }
        return Optional.empty();
    }

    @Override
    public void trimRuns(String scheduleId, int keep) {
        List<ScheduleRows.ScheduleRunRow> rows = new ArrayList<>(listRuns(scheduleId, 200));
        rows.sort(Comparator.comparing(ScheduleRows.ScheduleRunRow::scheduledFor)
                .thenComparing(ScheduleRows.ScheduleRunRow::runId));
        int drop = rows.size() - Math.max(keep, 0);
        for (int i = 0; i < drop; i++) {
            runs.remove(rows.get(i).runId());
        }
    }

    @Override
    public @Nullable String savedQueryName(String savedQueryId) {
        return favorites.findById(savedQueryId).map(row -> row.query().name()).orElse(null);
    }

    private boolean claimOnce(String scheduleId, @Nullable Instant expected) {
        ScheduleRows.StoredSchedule current = schedules.get(scheduleId);
        if (current == null || !current.enabled() || expected == null || !expected.equals(current.nextFireAt())) {
            return false;
        }
        schedules.put(scheduleId, copy(current, false, null, current.consecutiveFailures(), current.pausedReason(),
                current.lastRunAt(), current.lastReportId(), current.lastOutcome(), current.updatedAt()));
        return true;
    }

    private boolean claimRecurring(String scheduleId, @Nullable Instant expected, Instant next) {
        ScheduleRows.StoredSchedule current = schedules.get(scheduleId);
        if (current == null || !current.enabled() || expected == null || !expected.equals(current.nextFireAt())) {
            return false;
        }
        schedules.put(scheduleId, copy(current, true, next, current.consecutiveFailures(), current.pausedReason(),
                current.lastRunAt(), current.lastReportId(), current.lastOutcome(), current.updatedAt()));
        return true;
    }

    private ScheduleRows.@Nullable PausedSchedule pauseInvalid(String scheduleId, @Nullable Instant expected,
            Instant now) {
        ScheduleRows.StoredSchedule current = schedules.get(scheduleId);
        if (current == null || !current.enabled() || expected == null || !expected.equals(current.nextFireAt())) {
            return null;
        }
        schedules.put(scheduleId, copy(current, false, null, current.consecutiveFailures(), "INVALID_CRON",
                current.lastRunAt(), current.lastReportId(), current.lastOutcome(), now));
        String runId = "sr-" + UUID.randomUUID();
        insertRun(new ScheduleRows.ScheduleRunRow(runId, scheduleId, current.savedQueryId(), current.tenantId(),
                current.actorId(), expected, now, "INVALID_CRON", null, "INVALID_CRON",
                "The stored cron expression is no longer valid"));
        return new ScheduleRows.PausedSchedule(scheduleId, runId, current.savedQueryId(), current.tenantId(),
                current.actorId(), current.name(), current.timezone(), "INVALID_CRON", current.notifyEmailEnabled(),
                current.notifyEvents(), current.notifyEmailAddress(), current.notifyLocale());
    }

    private static ScheduleRows.DueSchedule dueOf(ScheduleRows.StoredSchedule row) {
        return new ScheduleRows.DueSchedule(row.scheduleId(), row.savedQueryId(), row.tenantId(), row.actorId(),
                row.kind(), row.format(), row.timezone(), row.nextFireAt(), row.consecutiveFailures());
    }

    private static ScheduleRows.StoredSchedule copy(ScheduleRows.StoredSchedule row, boolean enabled,
            @Nullable Instant nextFireAt, int failures, @Nullable String pausedReason, @Nullable Instant lastRunAt,
            @Nullable String lastReportId, @Nullable String lastOutcome, Instant updatedAt) {
        return new ScheduleRows.StoredSchedule(row.scheduleId(), row.savedQueryId(), row.tenantId(), row.actorId(),
                row.name(), row.format(), row.kind(), row.cron(), row.runAt(), row.definitionKey(), row.timezone(),
                enabled, nextFireAt, failures, pausedReason, lastRunAt, lastReportId, lastOutcome, row.createdAt(),
                updatedAt, row.notifyEmailEnabled(), row.notifyEvents(), row.notifyEmailAddress(), row.notifyLocale());
    }

    private static @Nullable ZoneId zoneOrNull(@Nullable String timezone) {
        if (timezone == null || timezone.isBlank()) {
            return null;
        }
        try {
            return ScheduleCompiler.zone(timezone);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
