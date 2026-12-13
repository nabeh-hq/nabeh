package io.github.nabehhq.nabeh.savedquery.repository;

import java.time.Instant;
import java.util.Collections;
import java.util.List;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ScheduleKind;

/** Schedule rows the ticker and the history API share. Not part of {@code SavedQuery}. */
public final class ScheduleRows {

    private ScheduleRows() {
    }

    public record StoredSchedule(String scheduleId, String savedQueryId, String tenantId, String actorId, String name,
            ReportFormat format, ScheduleKind kind, @Nullable String cron, @Nullable Instant runAt,
            String definitionKey, String timezone, boolean enabled, @Nullable Instant nextFireAt,
            int consecutiveFailures, @Nullable String pausedReason, @Nullable Instant lastRunAt,
            @Nullable String lastReportId, @Nullable String lastOutcome, Instant createdAt, Instant updatedAt,
            boolean notifyEmailEnabled, String notifyEvents, @Nullable String notifyEmailAddress) {

        public StoredSchedule(String scheduleId, String savedQueryId, String tenantId, String actorId, String name,
                ReportFormat format, ScheduleKind kind, @Nullable String cron, @Nullable Instant runAt,
                String definitionKey, String timezone, boolean enabled, @Nullable Instant nextFireAt,
                int consecutiveFailures, @Nullable String pausedReason, @Nullable Instant lastRunAt,
                @Nullable String lastReportId, @Nullable String lastOutcome, Instant createdAt, Instant updatedAt) {
            this(scheduleId, savedQueryId, tenantId, actorId, name, format, kind, cron, runAt, definitionKey, timezone,
                    enabled, nextFireAt, consecutiveFailures, pausedReason, lastRunAt, lastReportId, lastOutcome,
                    createdAt, updatedAt, false, "READY,FAILED,PAUSED", null);
        }

        public boolean paused() {
            return pausedReason != null;
        }
    }

    /**
     * One due schedule after this process won the compare-and-set. {@code claimedSlot} is the previous
     * {@code next_fire_at}.
     */
    public record DueSchedule(String scheduleId, String savedQueryId, String tenantId, String actorId,
            ScheduleKind kind, ReportFormat format, String timezone, Instant claimedSlot, int consecutiveFailures) {
    }

    public record ScheduleRunRow(String runId, String scheduleId, String savedQueryId, String tenantId, String actorId,
            Instant scheduledFor, Instant firedAt, String outcome, @Nullable String reportId,
            @Nullable String errorCode, @Nullable String errorMessage) {
    }

    public record PausedSchedule(String scheduleId, String runId, String savedQueryId, String tenantId, String actorId,
            String name, String timezone, String pausedReason, boolean notifyEmailEnabled, String notifyEvents,
            @Nullable String notifyEmailAddress) {
    }

    public record ScheduleClaim(List<DueSchedule> claimed, int lostClaims, List<PausedSchedule> pausedSchedules) {

        public ScheduleClaim(List<DueSchedule> claimed, int lostClaims, int invalidCronPauses) {
            this(claimed, lostClaims, Collections.nCopies(invalidCronPauses, null));
        }

        public int invalidCronPauses() {
            return pausedSchedules.size();
        }
    }
}
