package io.github.nabehhq.nabeh.savedquery;

import java.time.Instant;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.notification.NotificationService;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;
import io.github.nabehhq.nabeh.report.web.ReportDtos;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRows;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleService;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import jakarta.servlet.http.HttpServletRequest;

/** Schedules for saved queries. One favorite can have many, each with its own clock and format. */
@RestController
@RequestMapping("${nabeh.web.path:/nabeh}/api")
public class NabehScheduleController {

    private final ScheduleService schedules;
    private final NabehCallerResolver callerResolver;
    private final String basePath;

    public NabehScheduleController(ScheduleService schedules, NabehCallerResolver callerResolver, String basePath) {
        this.schedules = schedules;
        this.callerResolver = callerResolver;
        this.basePath = basePath == null || basePath.isBlank() || "/".equals(basePath) ? ""
                : (basePath.endsWith("/") ? basePath.substring(0, basePath.length() - 1) : basePath);
    }

    public record NotificationsBody(@Nullable Boolean emailEnabled, @Nullable List<String> events,
            @Nullable String emailAddress, @Nullable String notifyLocale) {
        public NotificationsBody(@Nullable Boolean emailEnabled, @Nullable List<String> events,
                @Nullable String emailAddress) {
            this(emailEnabled, events, emailAddress, null);
        }

        ScheduleService.NotificationsWrite toWrite() {
            return new ScheduleService.NotificationsWrite(emailEnabled, events, emailAddress, notifyLocale);
        }
    }

    public record NotificationsView(boolean emailEnabled, List<String> events, @Nullable String emailAddress,
            @Nullable String notifyLocale) {
    }

    public record Body(@Nullable String name, @Nullable Boolean enabled, @Nullable String format, @Nullable String kind,
            @Nullable String timezone, @Nullable String preset, @Nullable String time,
            @Nullable List<String> daysOfWeek, @Nullable Integer dayOfMonth, @Nullable String cron,
            @Nullable String runAt, @Nullable NotificationsBody notifications) {
        public Body(@Nullable String name, @Nullable Boolean enabled, @Nullable String format, @Nullable String kind,
                @Nullable String timezone, @Nullable String preset, @Nullable String time,
                @Nullable List<String> daysOfWeek, @Nullable Integer dayOfMonth, @Nullable String cron,
                @Nullable String runAt) {
            this(name, enabled, format, kind, timezone, preset, time, daysOfWeek, dayOfMonth, cron, runAt, null);
        }

        ScheduleService.Write toWrite() {
            return new ScheduleService.Write(name, enabled, format, kind, timezone, preset, time, daysOfWeek,
                    dayOfMonth, cron, runAt, notifications == null ? null : notifications.toWrite());
        }
    }

    public record Item(String scheduleId, String savedQueryId, @Nullable String savedQueryName, String name,
            String format, String kind, boolean enabled, boolean paused, @Nullable String pausedReason,
            @Nullable String cron, @Nullable Instant runAt, String timezone, String summary,
            @Nullable Instant nextFireAt, int consecutiveFailures, @Nullable Instant lastRunAt,
            @Nullable String lastReportId, @Nullable String lastOutcome, boolean mine,
            NotificationsView notifications) {
    }

    public record Page(List<Item> items, int page, int size, int total, int totalPages, @Nullable String nextCursor) {
    }

    public record Preview(String kind, @Nullable String cron, @Nullable Instant runAt, String timezone, String summary,
            Instant nextFireAt) {
    }

    public record RunItem(String runId, String scheduleId, Instant scheduledFor, Instant firedAt, String outcome,
            @Nullable String reportId, @Nullable String reportStatus, @Nullable String errorCode,
            @Nullable String errorMessage) {
    }

    public record Runs(List<RunItem> items, int page, int size, int total, int totalPages) {
    }

    @GetMapping(path = "/schedules", produces = MediaType.APPLICATION_JSON_VALUE)
    public Page list(@RequestParam(required = false) String q, @RequestParam(required = false) String savedQueryId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(required = false) Integer size,
            @RequestParam(defaultValue = "20") int limit, @RequestParam(required = false) String cursor,
            HttpServletRequest servletRequest) {
        int pageSize = size != null ? size : limit;
        ScheduleService.Page result = schedules.list(q, savedQueryId, page, pageSize, cursor, servletRequest);
        CallerScope caller = callerResolver.resolveCaller(servletRequest);
        return new Page(result.items().stream().map(row -> item(row, caller)).toList(), result.page(), result.size(),
                result.total(), result.totalPages(), result.nextCursor());
    }

    @PostMapping(path = "/saved-queries/{id}/schedules", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Item> create(@PathVariable("id") String id, @RequestBody Body body,
            HttpServletRequest servletRequest) {
        ScheduleRows.StoredSchedule created = schedules.create(id, body.toWrite(), servletRequest);
        CallerScope caller = callerResolver.resolveCaller(servletRequest);
        return ResponseEntity.status(HttpStatus.CREATED).body(item(created, caller));
    }

    @PatchMapping(path = "/schedules/{scheduleId}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public Item patch(@PathVariable("scheduleId") String scheduleId, @RequestBody Body body,
            HttpServletRequest servletRequest) {
        ScheduleRows.StoredSchedule updated = schedules.patch(scheduleId, body.toWrite(), servletRequest);
        return item(updated, callerResolver.resolveCaller(servletRequest));
    }

    @DeleteMapping(path = "/schedules/{scheduleId}")
    public ResponseEntity<Void> delete(@PathVariable("scheduleId") String scheduleId,
            HttpServletRequest servletRequest) {
        schedules.delete(scheduleId, servletRequest);
        return ResponseEntity.noContent().build();
    }

    @PostMapping(path = "/schedules/{scheduleId}/run", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ReportDtos.StatusResponse> run(@PathVariable("scheduleId") String scheduleId,
            HttpServletRequest servletRequest) {
        ReportRecord record = schedules.runNow(scheduleId, servletRequest);
        HttpStatus status = record.status() == ReportStatus.QUEUED || record.status() == ReportStatus.GENERATING
                ? HttpStatus.ACCEPTED
                : HttpStatus.OK;
        return ResponseEntity.status(status).body(ReportDtos.StatusResponse.from(record, basePath));
    }

    @GetMapping(path = "/schedules/{scheduleId}/runs", produces = MediaType.APPLICATION_JSON_VALUE)
    public Runs runs(@PathVariable("scheduleId") String scheduleId, @RequestParam(defaultValue = "0") int page,
            @RequestParam(required = false) Integer size, @RequestParam(defaultValue = "20") int limit,
            HttpServletRequest servletRequest) {
        int pageSize = size != null ? size : limit;
        ScheduleService.RunPage result = schedules.history(scheduleId, page, pageSize, servletRequest);
        List<RunItem> items = result.items().stream()
                .map(view -> new RunItem(view.runId(), view.scheduleId(), view.scheduledFor(), view.firedAt(),
                        view.outcome(), view.reportId(), view.reportStatus(), view.errorCode(), view.errorMessage()))
                .toList();
        return new Runs(items, result.page(), result.size(), result.total(), result.totalPages());
    }

    @PostMapping(path = "/saved-queries/schedule/preview", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public Preview preview(@RequestBody Body body, HttpServletRequest servletRequest) {
        ScheduleService.Preview preview = schedules.preview(body.toWrite(), servletRequest);
        return new Preview(preview.kind(), preview.cron(), preview.runAt(), preview.timezone(), preview.summary(),
                preview.nextFireAt());
    }

    private Item item(ScheduleRows.StoredSchedule row, CallerScope caller) {
        boolean mine = caller.actorId().equals(row.actorId());
        NotificationsView notifView = new NotificationsView(row.notifyEmailEnabled(),
                NotificationService.parseEventTokens(row.notifyEvents()), mine ? row.notifyEmailAddress() : null,
                row.notifyLocale());
        return new Item(row.scheduleId(), row.savedQueryId(), schedules.savedQueryName(row.savedQueryId()), row.name(),
                row.format().id(), row.kind().name(), row.enabled(), row.paused(), row.pausedReason(), row.cron(),
                row.runAt(), row.timezone(), schedules.summary(row), row.nextFireAt(), row.consecutiveFailures(),
                row.lastRunAt(), schedules.visibleLastReport(caller, row), row.lastOutcome(), mine, notifView);
    }
}
