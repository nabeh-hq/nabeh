package io.github.nabehhq.nabeh.savedquery.schedule;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportOrigin;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.api.SavedQuery;
import io.github.nabehhq.nabeh.api.ScheduleKind;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.i18n.CallerLocaleResolver;
import io.github.nabehhq.nabeh.notification.NotificationService;
import io.github.nabehhq.nabeh.notification.ScheduleNotificationEvent;
import io.github.nabehhq.nabeh.observe.NabehObservationKeys;
import io.github.nabehhq.nabeh.observe.NabehObservations;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.Report;
import io.github.nabehhq.nabeh.report.ReportGenerationService;
import io.github.nabehhq.nabeh.report.repository.ReportMetadataRepository;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;
import io.github.nabehhq.nabeh.savedquery.SavedQueryService;
import io.github.nabehhq.nabeh.savedquery.repository.SavedQueryRecord;
import io.github.nabehhq.nabeh.savedquery.repository.SavedQueryRepository;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRepository;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRows;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Many named schedules per saved query. Each row is either one absolute fire or a recurring cron, and carries its own
 * file format.
 */
public class ScheduleService implements ScheduleRunListener {

    private static final Logger log = LoggerFactory.getLogger(ScheduleService.class);
    private static final int MAX_NAME = 120;

    private final ScheduleRepository schedules;
    private final SavedQueryRepository favorites;
    private final ReportMetadataRepository reports;
    private final ReportGenerationService reportService;
    private final SqlPlanner planner;
    private final ScheduleCompiler compiler;
    private final NabehProperties properties;
    private final NabehCallerResolver callerResolver;
    private final @Nullable MeterRegistry meterRegistry;
    private final ObservationRegistry observationRegistry;
    private final @Nullable ObjectProvider<NotificationService> notifications;
    private final LocaleRegistry localeRegistry;
    private final CallerLocaleResolver callerLocaleResolver;

    public ScheduleService(ScheduleRepository schedules, SavedQueryRepository favorites,
            ReportMetadataRepository reports, ReportGenerationService reportService, SqlPlanner planner,
            ScheduleCompiler compiler, NabehProperties properties, NabehCallerResolver callerResolver,
            @Nullable MeterRegistry meterRegistry) {
        this(schedules, favorites, reports, reportService, planner, compiler, properties, callerResolver, meterRegistry,
                ObservationRegistry.NOOP, null, LocaleRegistry.loadDefault(), CallerLocaleResolver.noop());
    }

    public ScheduleService(ScheduleRepository schedules, SavedQueryRepository favorites,
            ReportMetadataRepository reports, ReportGenerationService reportService, SqlPlanner planner,
            ScheduleCompiler compiler, NabehProperties properties, NabehCallerResolver callerResolver,
            @Nullable MeterRegistry meterRegistry, @Nullable ObservationRegistry observationRegistry) {
        this(schedules, favorites, reports, reportService, planner, compiler, properties, callerResolver, meterRegistry,
                observationRegistry, null, LocaleRegistry.loadDefault(), CallerLocaleResolver.noop());
    }

    public ScheduleService(ScheduleRepository schedules, SavedQueryRepository favorites,
            ReportMetadataRepository reports, ReportGenerationService reportService, SqlPlanner planner,
            ScheduleCompiler compiler, NabehProperties properties, NabehCallerResolver callerResolver,
            @Nullable MeterRegistry meterRegistry, @Nullable ObservationRegistry observationRegistry,
            @Nullable ObjectProvider<NotificationService> notifications) {
        this(schedules, favorites, reports, reportService, planner, compiler, properties, callerResolver, meterRegistry,
                observationRegistry, notifications, LocaleRegistry.loadDefault(), CallerLocaleResolver.noop());
    }

    public ScheduleService(ScheduleRepository schedules, SavedQueryRepository favorites,
            ReportMetadataRepository reports, ReportGenerationService reportService, SqlPlanner planner,
            ScheduleCompiler compiler, NabehProperties properties, NabehCallerResolver callerResolver,
            @Nullable MeterRegistry meterRegistry, @Nullable ObservationRegistry observationRegistry,
            @Nullable ObjectProvider<NotificationService> notifications, LocaleRegistry localeRegistry,
            CallerLocaleResolver callerLocaleResolver) {
        this.schedules = Objects.requireNonNull(schedules);
        this.favorites = Objects.requireNonNull(favorites);
        this.reports = Objects.requireNonNull(reports);
        this.reportService = Objects.requireNonNull(reportService);
        this.planner = Objects.requireNonNull(planner);
        this.compiler = Objects.requireNonNull(compiler);
        this.properties = Objects.requireNonNull(properties);
        this.callerResolver = Objects.requireNonNull(callerResolver);
        this.meterRegistry = meterRegistry;
        this.observationRegistry = NabehObservations.registry(observationRegistry);
        this.notifications = notifications;
        this.localeRegistry = Objects.requireNonNull(localeRegistry, "localeRegistry must not be null");
        this.callerLocaleResolver = Objects.requireNonNull(callerLocaleResolver,
                "callerLocaleResolver must not be null");
    }

    public record Preview(String kind, @Nullable String cron, @Nullable Instant runAt, String timezone, String summary,
            Instant nextFireAt) {
    }

    public record RunPage(List<RunView> items, int page, int size, int total, int totalPages) {
    }

    public record RunView(String runId, String scheduleId, Instant scheduledFor, Instant firedAt, String outcome,
            @Nullable String reportId, @Nullable String reportStatus, @Nullable String errorCode,
            @Nullable String errorMessage) {
    }

    public record Page(List<ScheduleRows.StoredSchedule> items, @Nullable String nextCursor, int page, int size,
            int total, int totalPages) {
    }

    public record NotificationsWrite(@Nullable Boolean emailEnabled, @Nullable List<String> events,
            @Nullable String emailAddress, @Nullable String notifyLocale) {
        public NotificationsWrite(@Nullable Boolean emailEnabled, @Nullable List<String> events,
                @Nullable String emailAddress) {
            this(emailEnabled, events, emailAddress, null);
        }
    }

    /**
     * Create and patch body. A null field on patch keeps the stored value. A non-blank {@code cron} on a recurring body
     * is advanced mode. {@code runAt} is a local date-time with no offset.
     */
    public record Write(@Nullable String name, @Nullable Boolean enabled, @Nullable String format,
            @Nullable String kind, @Nullable String timezone, @Nullable String preset, @Nullable String time,
            @Nullable List<String> daysOfWeek, @Nullable Integer dayOfMonth, @Nullable String cron,
            @Nullable String runAt, @Nullable NotificationsWrite notifications) {

        public Write(@Nullable String name, @Nullable Boolean enabled, @Nullable String format, @Nullable String kind,
                @Nullable String timezone, @Nullable String preset, @Nullable String time,
                @Nullable List<String> daysOfWeek, @Nullable Integer dayOfMonth, @Nullable String cron,
                @Nullable String runAt) {
            this(name, enabled, format, kind, timezone, preset, time, daysOfWeek, dayOfMonth, cron, runAt, null);
        }
    }

    public Preview preview(Write write, HttpServletRequest servletRequest) {
        requireAuthenticated(servletRequest);
        return previewClock(write, Instant.now());
    }

    public ScheduleRows.StoredSchedule create(String savedQueryId, Write write, HttpServletRequest servletRequest) {
        CallerScope caller = requireAuthenticated(servletRequest);
        SavedQueryRecord favorite = findFavorite(caller, savedQueryId);
        requireCreator(favorite, caller);
        if (write.name() == null || write.name().isBlank()) {
            throw new NabehException("INVALID_NAME", "Name must be 1-" + MAX_NAME + " characters");
        }
        if (write.kind() == null || write.kind().isBlank()) {
            throw new NabehException("INVALID_SCHEDULE", "Choose once or recurring");
        }
        if (write.format() == null || write.format().isBlank()) {
            throw new NabehException("UNSUPPORTED_FORMAT", "Choose a file format");
        }
        String name = normalizeName(write.name());
        ReportFormat format = requireFormat(write.format());
        boolean enabled = write.enabled() == null || write.enabled();
        Clock clock = compile(write, Instant.now());
        NotificationService.ScheduleNotificationSettings notif = resolveNotificationsForCreate(servletRequest, caller,
                write.notifications());
        if (schedules.countBySavedQuery(savedQueryId) >= maxPerQuery()) {
            throw new NabehException("SCHEDULE_LIMIT", "This saved query already has the maximum number of schedules");
        }
        if (schedules.nameTaken(savedQueryId, name, null)) {
            throw new NabehException("SCHEDULE_NAME_TAKEN", "A schedule with this name already exists");
        }
        String key = definitionKey(clock, format);
        if (schedules.definitionTaken(savedQueryId, key, null)) {
            throw new NabehException("SCHEDULE_DUPLICATE", "An identical schedule already exists");
        }
        Instant now = Instant.now();
        SavedQuery query = favorite.query();
        ScheduleRows.StoredSchedule row = new ScheduleRows.StoredSchedule("sch-" + UUID.randomUUID(), savedQueryId,
                query.tenantId() == null ? "" : query.tenantId(), query.actorId(), name, format, clock.kind(),
                clock.cron(), clock.runAt(), key, clock.timezone(), enabled, enabled ? clock.nextFireAt() : null, 0,
                null, null, null, null, now, now, notif.emailEnabled(), notif.notifyEvents(), notif.emailAddress(),
                notif.notifyLocale());
        schedules.insert(row);
        return row;
    }

    public ScheduleRows.StoredSchedule patch(String scheduleId, Write write, HttpServletRequest servletRequest) {
        CallerScope caller = requireAuthenticated(servletRequest);
        ScheduleRows.StoredSchedule current = requireOwned(caller, scheduleId);
        NotificationService.ScheduleNotificationSettings currentNotif = new NotificationService.ScheduleNotificationSettings(
                current.notifyEmailEnabled(), current.notifyEvents(), current.notifyEmailAddress(),
                current.notifyLocale());
        NotificationService.ScheduleNotificationSettings resolvedNotif = resolveNotificationsForPatch(servletRequest,
                caller, currentNotif, write.notifications());
        boolean nameOnly = !hasClock(write) && write.format() == null && write.enabled() == null
                && write.kind() == null;
        if (nameOnly) {
            String name = current.name();
            if (write.name() != null) {
                name = normalizeName(write.name());
                if (!name.equals(current.name())
                        && schedules.nameTaken(current.savedQueryId(), name, current.scheduleId())) {
                    throw new NabehException("SCHEDULE_NAME_TAKEN", "A schedule with this name already exists");
                }
            }
            if (name.equals(current.name()) && resolvedNotif.equals(currentNotif)) {
                return current;
            }
            ScheduleRows.StoredSchedule renamed = copy(current, name, current.format(), current.kind(), current.cron(),
                    current.runAt(), current.definitionKey(), current.timezone(), current.enabled(),
                    current.nextFireAt(), current.consecutiveFailures(), current.pausedReason(), resolvedNotif);
            schedules.replace(renamed);
            return schedules.findById(scheduleId).orElse(renamed);
        }

        String name = write.name() == null || write.name().isBlank() ? current.name() : normalizeName(write.name());
        if (!name.equals(current.name()) && schedules.nameTaken(current.savedQueryId(), name, current.scheduleId())) {
            throw new NabehException("SCHEDULE_NAME_TAKEN", "A schedule with this name already exists");
        }
        ReportFormat format = write.format() == null || write.format().isBlank() ? current.format()
                : requireFormat(write.format());
        boolean enabled = write.enabled() == null ? current.enabled() : write.enabled();
        Clock clock = hasClock(write) || (write.kind() != null && !write.kind().isBlank())
                ? compile(merged(current, write), Instant.now())
                : storedClock(current);
        if (enabled && clock.kind() == ScheduleKind.ONCE && !clock.runAt().isAfter(Instant.now())
                && !clock.runAt().equals(current.runAt())) {
            throw new NabehException("INVALID_SCHEDULE", "Pick a time in the future");
        }
        if (enabled && clock.kind() == ScheduleKind.ONCE && current.lastOutcome() != null
                && "ADMITTED".equals(current.lastOutcome()) && !current.enabled()
                && (write.runAt() == null || write.runAt().isBlank())
                && Objects.equals(clock.runAt(), current.runAt())) {
            throw new NabehException("INVALID_SCHEDULE", "Pick a time in the future");
        }
        if (enabled && clock.kind() == ScheduleKind.ONCE && !clock.nextFireAt().isAfter(Instant.now())
                && (current.runAt() == null || !current.runAt().equals(clock.runAt()) || !current.enabled())) {
            throw new NabehException("INVALID_SCHEDULE", "Pick a time in the future");
        }
        String key = definitionKey(clock, format);
        if (schedules.definitionTaken(current.savedQueryId(), key, current.scheduleId())) {
            throw new NabehException("SCHEDULE_DUPLICATE", "An identical schedule already exists");
        }
        int failures = enabled ? 0 : current.consecutiveFailures();
        String paused = enabled ? null : current.pausedReason();
        if (!enabled && write.enabled() != null && !write.enabled()) {
            paused = null;
        }
        Instant next = enabled ? clock.nextFireAt() : null;
        ScheduleRows.StoredSchedule updated = copy(current, name, format, clock.kind(), clock.cron(), clock.runAt(),
                key, clock.timezone(), enabled, next, failures, paused, resolvedNotif);
        schedules.replace(updated);
        return schedules.findById(scheduleId).orElse(updated);
    }

    public void delete(String scheduleId, HttpServletRequest servletRequest) {
        CallerScope caller = requireAuthenticated(servletRequest);
        requireOwned(caller, scheduleId);
        schedules.delete(scheduleId);
    }

    public Page list(@Nullable String q, @Nullable String savedQueryId, int page, int size, @Nullable String cursor,
            HttpServletRequest servletRequest) {
        CallerScope caller = callerResolver.resolveCaller(servletRequest);
        int effective = size <= 0 ? 20 : Math.min(Math.max(size, 1), 100);
        int pageIndex = Math.max(page, 0);
        Instant cursorAt = null;
        String cursorId = null;
        if (cursor != null && !cursor.isBlank()) {
            int separator = cursor.lastIndexOf('|');
            if (separator <= 0 || separator == cursor.length() - 1) {
                throw new NabehException("INVALID_CURSOR", "The pagination cursor is invalid");
            }
            try {
                cursorAt = Instant.parse(cursor.substring(0, separator));
                cursorId = cursor.substring(separator + 1);
            } catch (RuntimeException e) {
                throw new NabehException("INVALID_CURSOR", "The pagination cursor is invalid");
            }
        }
        String needle = q == null || q.isBlank() ? null : q.trim().toLowerCase(Locale.ROOT);
        List<ScheduleRows.StoredSchedule> matched = new ArrayList<>();
        for (ScheduleRows.StoredSchedule row : schedules.list(caller.tenantId(), savedQueryId)) {
            if (needle == null || matches(row, needle)) {
                matched.add(row);
            }
        }
        int total = matched.size();
        List<ScheduleRows.StoredSchedule> window;
        String next = null;
        if (cursorAt != null && cursorId != null) {
            window = new ArrayList<>();
            for (ScheduleRows.StoredSchedule row : matched) {
                int created = row.createdAt().compareTo(cursorAt);
                if (created > 0 || (created == 0 && row.scheduleId().compareTo(cursorId) >= 0)) {
                    continue;
                }
                window.add(row);
                if (window.size() > effective) {
                    break;
                }
            }
            if (window.size() > effective) {
                ScheduleRows.StoredSchedule last = window.get(effective - 1);
                next = last.createdAt() + "|" + last.scheduleId();
                window = window.subList(0, effective);
            }
        } else {
            int from = Math.min(pageIndex * effective, total);
            int to = Math.min(from + effective, total);
            window = matched.subList(from, to);
            if (to < total && !window.isEmpty()) {
                ScheduleRows.StoredSchedule last = window.get(window.size() - 1);
                next = last.createdAt() + "|" + last.scheduleId();
            }
        }
        int totalPages = total == 0 ? 0 : (total + effective - 1) / effective;
        return new Page(List.copyOf(window), next, pageIndex, effective, total, totalPages);
    }

    public RunPage history(String scheduleId, int page, int size, HttpServletRequest servletRequest) {
        CallerScope caller = requireAuthenticated(servletRequest);
        requireOwned(caller, scheduleId);
        int effective = size <= 0 ? 20 : Math.min(size, 100);
        int pageIndex = Math.max(page, 0);
        int total = schedules.countRuns(scheduleId);
        List<RunView> views = new ArrayList<>();
        if (pageIndex * effective < total) {
            for (ScheduleRows.ScheduleRunRow run : schedules.listRuns(scheduleId, pageIndex * effective, effective)) {
                String reportId = visibleReport(caller, run.reportId());
                String reportStatus = null;
                if (reportId != null) {
                    reportStatus = reports.findById(reportId).map(r -> r.status().name()).orElse(null);
                }
                views.add(new RunView(run.runId(), run.scheduleId(), run.scheduledFor(), run.firedAt(), run.outcome(),
                        reportId, reportStatus, run.errorCode(), run.errorMessage()));
            }
        }
        int totalPages = total == 0 ? 0 : (total + effective - 1) / effective;
        return new RunPage(List.copyOf(views), pageIndex, effective, total, totalPages);
    }

    public ReportRecord runNow(String scheduleId, HttpServletRequest servletRequest) {
        CallerScope caller = requireAuthenticated(servletRequest);
        ScheduleRows.StoredSchedule schedule = requireOwned(caller, scheduleId);
        String key = idempotencyKey(servletRequest);
        SavedQuery query = reloadFavorite(schedule.savedQueryId());
        Instant now = Instant.now();
        try {
            ReportRecord admitted = admit(query, schedule, key, callerFrom(query), false);
            recordManual(schedule, query, now, "ADMITTED", admitted.reportId(), null, null);
            return admitted;
        } catch (GuardRejectedException e) {
            recordManual(schedule, query, now, "REJECTED", null, "QUERY_REJECTED",
                    SavedQueryService.sanitiseViolations(e.getViolations()));
            throw e;
        } catch (NabehException e) {
            String outcome = switch (e.getErrorCode()) {
                case "TOO_MANY_ACTIVE_REPORTS" -> "SKIPPED_CAP";
                case "QUEUE_FULL", "QUEUE_UNAVAILABLE" -> "SKIPPED_QUEUE";
                default -> "REJECTED";
            };
            recordManual(schedule, query, now, outcome, null, e.getErrorCode(), null);
            throw e;
        }
    }

    public @Nullable String savedQueryName(String savedQueryId) {
        return schedules.savedQueryName(savedQueryId);
    }

    public int countFor(String savedQueryId) {
        return schedules.countBySavedQuery(savedQueryId);
    }

    public @Nullable String visibleLastReport(CallerScope caller, ScheduleRows.StoredSchedule schedule) {
        if (!caller.actorId().equals(schedule.actorId())) {
            return null;
        }
        return visibleReport(caller, schedule.lastReportId());
    }

    public String summary(ScheduleRows.StoredSchedule schedule) {
        if (schedule.kind() == ScheduleKind.ONCE && schedule.runAt() != null) {
            return compiler.onceSummary(schedule.runAt(), schedule.timezone(), schedule.notifyLocale());
        }
        return compiler.summarize(schedule.cron(), schedule.notifyLocale());
    }

    public void tick(Instant now) {
        Report report = properties.getReport();
        if (!report.isEnabled() || !report.getSchedule().isEnabled()) {
            return;
        }
        Timer.Sample sample = meterRegistry == null ? null : Timer.start(meterRegistry);
        Observation tickObservation = Observation.createNotStarted(NabehObservationKeys.SCHEDULE, observationRegistry)
                .lowCardinalityKeyValue("outcome", "success").start();
        try (Observation.Scope ignored = tickObservation.openScope()) {
            try {
                ScheduleRows.ScheduleClaim claim = schedules.claimDue(now, report.getSchedule().getMaxDuePerTick());
                count("claimed", claim.claimed().size());
                count("lost_claim", claim.lostClaims());
                count("INVALID_CRON", claim.invalidCronPauses());
                if (claim.invalidCronPauses() > 0) {
                    paused(claim.invalidCronPauses());
                    for (ScheduleRows.PausedSchedule pausedSchedule : claim.pausedSchedules()) {
                        if (pausedSchedule != null) {
                            notifyInvalidCronPaused(pausedSchedule, now);
                        }
                    }
                }
                for (ScheduleRows.DueSchedule due : claim.claimed()) {
                    try {
                        fire(due, now);
                    } catch (RuntimeException e) {
                        log.warn("Schedule fire failed for {} ({}): {}", due.scheduleId(), e.getClass().getSimpleName(),
                                e.getMessage());
                    }
                }
            } catch (RuntimeException ex) {
                tickObservation.lowCardinalityKeyValue("outcome", "error");
                tickObservation.lowCardinalityKeyValue("error", ex.getClass().getSimpleName());
                tickObservation.error(ex);
                throw ex;
            } finally {
                if (sample != null && meterRegistry != null) {
                    sample.stop(meterRegistry.timer("nabeh.schedule.tick"));
                }
            }
        } finally {
            tickObservation.stop();
        }
    }

    public void fire(ScheduleRows.DueSchedule due, Instant now) {
        Optional<SavedQueryRecord> reloaded = favorites.findInTenant(due.tenantId().isEmpty() ? null : due.tenantId(),
                due.savedQueryId());
        if (reloaded.isEmpty()) {
            schedules.delete(due.scheduleId());
            return;
        }
        SavedQuery favorite = reloaded.get().query();
        Optional<ScheduleRows.StoredSchedule> live = schedules.findById(due.scheduleId());
        if (live.isEmpty()) {
            return;
        }
        String tenant = favorite.tenantId() == null ? "" : favorite.tenantId();
        CallerScope caller = callerFrom(favorite);
        String key = ScheduleCompiler.slotKey(due.scheduleId(), due.claimedSlot());

        if (reports.countActiveScheduled(tenant, favorite.actorId(), due.scheduleId()) > 0) {
            insert(due, favorite, now, "SKIPPED_OVERLAP", null, null, null);
            if (due.kind() == ScheduleKind.ONCE) {
                schedules.restoreOnce(due.scheduleId(), due.claimedSlot());
            }
            return;
        }

        String sql = Objects.requireNonNull(favorite.sql(), "stored SQL must not be null");
        ScheduleRows.StoredSchedule scheduleSnapshot = live.get();
        try {
            planner.validate(sql, QueryMode.REPORT, QueryCancellation.noop());
        } catch (GuardRejectedException e) {
            String safeMessage = SavedQueryService.sanitiseViolations(e.getViolations());
            String runId = insert(due, favorite, now, "REJECTED", null, "QUERY_REJECTED", safeMessage);
            boolean pausedNow = bumpFailure(due, "QUERY_REJECTED");
            notifyAdmissionFailureOrPause(scheduleSnapshot, favorite.name(), runId, now, "QUERY_REJECTED", safeMessage,
                    pausedNow);
            return;
        }

        try {
            ReportRecord admitted = reportService.admitSavedQuery(
                    new ReportGenerationService.SavedQuerySnapshot(favorite.savedQueryId(), favorite.name(), sql),
                    due.format(), due.timezone(), key, caller, ReportOrigin.SCHEDULE);
            insert(due, favorite, now, "ADMITTED", admitted.reportId(), null, null);
        } catch (NabehException e) {
            switch (e.getErrorCode()) {
                case "TOO_MANY_ACTIVE_REPORTS" -> {
                    insert(due, favorite, now, "SKIPPED_CAP", null, e.getErrorCode(), null);
                    if (due.kind() == ScheduleKind.ONCE) {
                        schedules.restoreOnce(due.scheduleId(), due.claimedSlot());
                    }
                }
                case "QUEUE_FULL", "QUEUE_UNAVAILABLE" -> {
                    insert(due, favorite, now, "SKIPPED_QUEUE", null, e.getErrorCode(), null);
                    if (due.kind() == ScheduleKind.ONCE) {
                        schedules.restoreOnce(due.scheduleId(), due.claimedSlot());
                    }
                }
                case "UNSUPPORTED_FORMAT" -> {
                    String safeMessage = "Report format not available: " + due.format().id();
                    String runId = insert(due, favorite, now, "REJECTED", null, "UNSUPPORTED_FORMAT", safeMessage);
                    boolean pausedNow = bumpFailure(due, "UNSUPPORTED_FORMAT");
                    notifyAdmissionFailureOrPause(scheduleSnapshot, favorite.name(), runId, now, "UNSUPPORTED_FORMAT",
                            safeMessage, pausedNow);
                }
                default -> {
                    String runId = insert(due, favorite, now, "REJECTED", null, e.getErrorCode(), null);
                    notifyAdmissionFailureOrPause(scheduleSnapshot, favorite.name(), runId, now, e.getErrorCode(), null,
                            false);
                }
            }
        }
    }

    @Override
    public void onTerminal(String savedQueryId, String reportId, @Nullable ReportOrigin origin, ReportStatus status,
            @Nullable String errorCode) {
        if (origin != ReportOrigin.SCHEDULE) {
            return;
        }
        Optional<ScheduleRows.ScheduleRunRow> run = schedules.findRunByReportId(reportId);
        if (run.isEmpty()) {
            return;
        }
        Optional<ScheduleRows.StoredSchedule> row = schedules.findById(run.get().scheduleId());
        if (row.isEmpty()) {
            return;
        }
        ScheduleRows.StoredSchedule schedule = row.get();
        @Nullable
        ReportRecord reportRecord = reports.findById(reportId).orElse(null);
        @Nullable
        String savedQueryName = schedules.savedQueryName(schedule.savedQueryId());

        if (status == ReportStatus.READY) {
            if (schedule.kind() == ScheduleKind.RECURRING) {
                schedules.clearFailures(schedule.scheduleId());
            }
            notifyReady(schedule, savedQueryName, reportId, reportRecord);
            return;
        }
        if (status == ReportStatus.FAILED) {
            boolean pausedNow = false;
            if (("QUERY_REJECTED".equals(errorCode) || "SQL_SCHEMA_MISMATCH".equals(errorCode))
                    && schedule.kind() == ScheduleKind.RECURRING && schedule.enabled()) {
                pausedNow = applyFailure(schedule, errorCode);
            }
            String safeMessage = reportRecord != null ? reportRecord.errorMessage() : null;
            notifyTerminalFailureOrPause(schedule, savedQueryName, run.get().runId(), reportId, reportRecord, errorCode,
                    safeMessage, pausedNow);
        }
    }

    private ReportRecord admit(SavedQuery query, ScheduleRows.StoredSchedule schedule, @Nullable String key,
            CallerScope caller, boolean scheduled) {
        String sql = Objects.requireNonNull(query.sql(), "stored SQL must not be null");
        planner.validate(sql, QueryMode.REPORT, QueryCancellation.noop());
        return reportService.admitSavedQuery(
                new ReportGenerationService.SavedQuerySnapshot(query.savedQueryId(), query.name(), sql),
                schedule.format(), schedule.timezone(), key, caller,
                scheduled ? ReportOrigin.SCHEDULE : ReportOrigin.SAVED);
    }

    private boolean bumpFailure(ScheduleRows.DueSchedule due, String errorCode) {
        return schedules.findById(due.scheduleId()).map(row -> applyFailure(row, errorCode)).orElse(false);
    }

    private boolean applyFailure(ScheduleRows.StoredSchedule schedule, String errorCode) {
        boolean once = schedule.kind() == ScheduleKind.ONCE;
        int next = schedule.consecutiveFailures() + 1;
        boolean pause = once || next >= properties.getReport().getSchedule().getFailurePauseThreshold();
        boolean alreadyPaused = schedule.paused();
        schedules.recordFailure(schedule.scheduleId(), next, pause);
        boolean flippedToPaused = pause && !alreadyPaused;
        if (flippedToPaused) {
            paused(1);
        }
        log.info("Scheduled slot scheduleId={} outcome=REJECTED errorCode={}", schedule.scheduleId(), errorCode);
        return flippedToPaused;
    }

    private void recordManual(ScheduleRows.StoredSchedule schedule, SavedQuery query, Instant now, String outcome,
            @Nullable String reportId, @Nullable String errorCode, @Nullable String errorMessage) {
        String tenant = query.tenantId() == null ? "" : query.tenantId();
        schedules.insertRun(new ScheduleRows.ScheduleRunRow("sr-" + UUID.randomUUID(), schedule.scheduleId(),
                query.savedQueryId(), tenant, query.actorId(), now, now, outcome, reportId, errorCode, errorMessage));
        schedules.trimRuns(schedule.scheduleId(), properties.getReport().getSchedule().getHistorySize());
        schedules.noteRun(schedule.scheduleId(), now, outcome, reportId);
        count(outcome, 1);
    }

    private String insert(ScheduleRows.DueSchedule due, SavedQuery favorite, Instant firedAt, String outcome,
            @Nullable String reportId, @Nullable String errorCode, @Nullable String errorMessage) {
        String runId = "sr-" + UUID.randomUUID();
        String tenant = favorite.tenantId() == null ? "" : favorite.tenantId();
        schedules.insertRun(new ScheduleRows.ScheduleRunRow(runId, due.scheduleId(), favorite.savedQueryId(), tenant,
                favorite.actorId(), due.claimedSlot(), firedAt, outcome, reportId, errorCode, errorMessage));
        schedules.trimRuns(due.scheduleId(), properties.getReport().getSchedule().getHistorySize());
        schedules.noteRun(due.scheduleId(), firedAt, outcome, reportId);
        count(outcome, 1);
        return runId;
    }

    private Preview previewClock(Write write, Instant now) {
        Clock clock = compile(write, now);
        return new Preview(clock.kind().name(), clock.cron(), clock.runAt(), clock.timezone(), clock.summary(),
                clock.nextFireAt());
    }

    private Clock compile(Write write, Instant now) {
        ScheduleKind kind = kindOf(write.kind());
        if (kind == ScheduleKind.ONCE) {
            if (notBlank(write.cron()) || notBlank(write.preset()) || notBlank(write.time())
                    || write.dayOfMonth() != null || (write.daysOfWeek() != null && !write.daysOfWeek().isEmpty())) {
                throw new NabehException("INVALID_SCHEDULE", "A one-time schedule does not take a cron");
            }
            ScheduleCompiler.Once once = compiler.compileOnce(write.timezone(), write.runAt(), now);
            return new Clock(ScheduleKind.ONCE, null, once.runAt(), once.timezone(), once.summary(), once.runAt());
        }
        if (notBlank(write.runAt())) {
            throw new NabehException("INVALID_SCHEDULE", "A recurring schedule does not take a single time");
        }
        ScheduleCompiler.Compiled compiled = compiler
                .compile(
                        new ScheduleCompiler.Input(write.timezone(), write.preset(), write.time(), write.daysOfWeek(),
                                write.dayOfMonth(), write.cron()),
                        properties.getReport().getSchedule().getMinInterval(), now);
        return new Clock(ScheduleKind.RECURRING, compiled.cron(), null, compiled.timezone(), compiled.summary(),
                compiled.nextFireAt());
    }

    private Clock storedClock(ScheduleRows.StoredSchedule current) {
        if (current.kind() == ScheduleKind.ONCE) {
            Instant runAt = Objects.requireNonNull(current.runAt());
            return new Clock(ScheduleKind.ONCE, null, runAt, current.timezone(), summary(current), runAt);
        }
        ScheduleCompiler.Compiled compiled = compiler.compile(
                new ScheduleCompiler.Input(current.timezone(), null, null, null, null, current.cron()),
                properties.getReport().getSchedule().getMinInterval(), Instant.now());
        return new Clock(ScheduleKind.RECURRING, compiled.cron(), null, compiled.timezone(), compiled.summary(),
                current.enabled() && current.nextFireAt() != null ? current.nextFireAt() : compiled.nextFireAt());
    }

    private static Write merged(ScheduleRows.StoredSchedule current, Write write) {
        ScheduleKind kind = write.kind() == null || write.kind().isBlank() ? current.kind() : kindOf(write.kind());
        if (kind == ScheduleKind.ONCE && (write.runAt() == null || write.runAt().isBlank())
                && current.runAt() != null) {
            return new Write(write.name(), write.enabled(), write.format(), kind.name(),
                    write.timezone() == null ? current.timezone() : write.timezone(), null, null, null, null, null,
                    current.runAt().atZone(ScheduleCompiler.zone(current.timezone())).toLocalDateTime().toString());
        }
        if (kind == ScheduleKind.RECURRING && !hasClock(write) && current.cron() != null) {
            return new Write(write.name(), write.enabled(), write.format(), kind.name(), current.timezone(), null, null,
                    null, null, current.cron(), null);
        }
        return new Write(write.name(), write.enabled(), write.format(), kind.name(),
                write.timezone() == null ? current.timezone() : write.timezone(), write.preset(), write.time(),
                write.daysOfWeek(), write.dayOfMonth(), write.cron(), write.runAt());
    }

    private boolean matches(ScheduleRows.StoredSchedule row, String needle) {
        if (row.name().toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        String queryName = schedules.savedQueryName(row.savedQueryId());
        if (queryName != null && queryName.toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        return summary(row).toLowerCase(Locale.ROOT).contains(needle);
    }

    private static String definitionKey(Clock clock, ReportFormat format) {
        if (clock.kind() == ScheduleKind.ONCE) {
            return "O|" + clock.runAt().toEpochMilli() + "|" + format.id();
        }
        return "R|" + clock.cron() + "|" + clock.timezone() + "|" + format.id();
    }

    private ReportFormat requireFormat(String format) {
        ReportFormat parsed;
        try {
            parsed = ReportFormat.fromId(format);
        } catch (IllegalArgumentException e) {
            throw new NabehException("UNSUPPORTED_FORMAT", e.getMessage());
        }
        if (!reportService.capabilities().formats.contains(parsed.id())) {
            throw new NabehException("UNSUPPORTED_FORMAT", "Report format not available: " + parsed.id());
        }
        return parsed;
    }

    private static String normalizeName(String name) {
        String trimmed = name.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_NAME) {
            throw new NabehException("INVALID_NAME", "Name must be 1-" + MAX_NAME + " characters");
        }
        return trimmed;
    }

    private static ScheduleKind kindOf(@Nullable String kind) {
        try {
            return ScheduleKind.fromId(kind);
        } catch (IllegalArgumentException e) {
            throw new NabehException("INVALID_SCHEDULE", e.getMessage());
        }
    }

    private static boolean hasClock(Write write) {
        return notBlank(write.cron()) || notBlank(write.preset()) || notBlank(write.time()) || notBlank(write.runAt())
                || write.dayOfMonth() != null || (write.daysOfWeek() != null && !write.daysOfWeek().isEmpty());
    }

    private @Nullable String visibleReport(CallerScope caller, @Nullable String reportId) {
        if (reportId == null) {
            return null;
        }
        Optional<ReportRecord> report = reports.findById(reportId);
        if (report.isEmpty()) {
            return null;
        }
        ReportRecord row = report.get();
        if (!caller.actorId().equals(row.actorId()) || !tenantEquals(caller, row)
                || row.status() == ReportStatus.DELETED || !row.expiresAt().isAfter(Instant.now())) {
            return null;
        }
        return reportId;
    }

    private @Nullable String idempotencyKey(HttpServletRequest servletRequest) {
        String key = servletRequest.getHeader("Idempotency-Key");
        if (key == null || key.isBlank()) {
            return null;
        }
        if (key.regionMatches(true, 0, "sched:", 0, 6)) {
            throw new NabehException("RESERVED_IDEMPOTENCY_KEY", "Idempotency-Key prefix sched: is reserved");
        }
        return key.trim();
    }

    private SavedQuery reloadFavorite(String savedQueryId) {
        return favorites.findById(savedQueryId).map(SavedQueryRecord::query)
                .orElseThrow(() -> new NabehException("SAVED_QUERY_NOT_FOUND", "Saved query not found"));
    }

    private ScheduleRows.StoredSchedule requireOwned(CallerScope caller, String scheduleId) {
        if (scheduleId == null || !scheduleId.matches("^[A-Za-z0-9_-]{1,64}$")) {
            throw new NabehException("SCHEDULE_NOT_FOUND", "Schedule not found");
        }
        ScheduleRows.StoredSchedule row = schedules.findById(scheduleId)
                .orElseThrow(() -> new NabehException("SCHEDULE_NOT_FOUND", "Schedule not found"));
        String tenant = caller.tenantId() == null ? "" : caller.tenantId();
        if (!tenant.equals(row.tenantId() == null ? "" : row.tenantId())) {
            throw new NabehException("SCHEDULE_NOT_FOUND", "Schedule not found");
        }
        if (!caller.actorId().equals(row.actorId())) {
            throw new NabehException("SAVED_QUERY_FORBIDDEN", "Only the creator can change this schedule");
        }
        return row;
    }

    private SavedQueryRecord findFavorite(CallerScope caller, String id) {
        if (id == null || !id.matches("^[A-Za-z0-9_-]{1,64}$")) {
            throw new NabehException("SAVED_QUERY_NOT_FOUND", "Saved query not found");
        }
        return favorites.findInTenant(caller.tenantId(), id)
                .orElseThrow(() -> new NabehException("SAVED_QUERY_NOT_FOUND", "Saved query not found"));
    }

    private CallerScope requireAuthenticated(HttpServletRequest servletRequest) {
        CallerScope caller = callerResolver.resolveCaller(servletRequest);
        if (CallerScope.ANONYMOUS.equals(caller)) {
            throw new NabehException("SCHEDULE_REQUIRES_AUTH", "Scheduling a query requires an authenticated caller");
        }
        return caller;
    }

    private static void requireCreator(SavedQueryRecord row, CallerScope caller) {
        if (!row.query().actorId().equals(caller.actorId())) {
            throw new NabehException("SAVED_QUERY_FORBIDDEN", "Only the creator can change this saved query");
        }
    }

    private static CallerScope callerFrom(SavedQuery query) {
        return new CallerScope(query.actorId(), query.tenantId());
    }

    private static boolean tenantEquals(CallerScope caller, ReportRecord report) {
        String left = caller.tenantId() == null ? "" : caller.tenantId();
        String right = report.tenantId() == null ? "" : report.tenantId();
        return left.equals(right);
    }

    private static boolean notBlank(@Nullable String value) {
        return value != null && !value.isBlank();
    }

    private int maxPerQuery() {
        return properties.getReport().getSchedule().getMaxPerQuery();
    }

    private void count(String outcome, int times) {
        if (meterRegistry == null || times <= 0) {
            return;
        }
        meterRegistry.counter("nabeh.schedule.slots", "outcome", outcome).increment(times);
    }

    private void paused(int times) {
        if (meterRegistry == null || times <= 0) {
            return;
        }
        meterRegistry.counter("nabeh.schedule.paused").increment(times);
    }

    private static ScheduleRows.StoredSchedule copy(ScheduleRows.StoredSchedule current, String name,
            ReportFormat format, ScheduleKind kind, @Nullable String cron, @Nullable Instant runAt,
            String definitionKey, String timezone, boolean enabled, @Nullable Instant nextFireAt, int failures,
            @Nullable String pausedReason, NotificationService.ScheduleNotificationSettings notif) {
        return new ScheduleRows.StoredSchedule(current.scheduleId(), current.savedQueryId(), current.tenantId(),
                current.actorId(), name, format, kind, cron, runAt, definitionKey, timezone, enabled, nextFireAt,
                failures, pausedReason, current.lastRunAt(), current.lastReportId(), current.lastOutcome(),
                current.createdAt(), Instant.now(), notif.emailEnabled(), notif.notifyEvents(), notif.emailAddress(),
                notif.notifyLocale());
    }

    private NotificationService.ScheduleNotificationSettings resolveNotificationsForCreate(HttpServletRequest request,
            CallerScope caller, @Nullable NotificationsWrite write) {
        return resolveNotifications(request, caller, true, null, write);
    }

    private NotificationService.ScheduleNotificationSettings resolveNotificationsForPatch(HttpServletRequest request,
            CallerScope caller, NotificationService.ScheduleNotificationSettings current,
            @Nullable NotificationsWrite write) {
        return resolveNotifications(request, caller, false, current, write);
    }

    private NotificationService.ScheduleNotificationSettings resolveNotifications(HttpServletRequest request,
            CallerScope caller, boolean isCreate, NotificationService.@Nullable ScheduleNotificationSettings current,
            @Nullable NotificationsWrite write) {
        Boolean emailEnabled = write == null ? null : write.emailEnabled();
        List<String> events = write == null ? null : write.events();
        String emailAddress = write == null ? null : write.emailAddress();
        String notifyLocale = write == null ? null : write.notifyLocale();
        NotificationService service = notifications == null ? null : notifications.getIfAvailable();
        if (service != null) {
            return service.resolveScheduleNotifications(request, caller, isCreate, current, emailEnabled, events,
                    emailAddress, notifyLocale);
        }
        String resolvedLocale = NotificationService.resolveNotifyLocale(request, caller, isCreate, current,
                notifyLocale, localeRegistry, callerLocaleResolver);
        return NotificationService.resolveScheduleNotifications(properties.getNotification().getEmail(), null, isCreate,
                current, emailEnabled, events, emailAddress, resolvedLocale);
    }

    private void notifyReady(ScheduleRows.StoredSchedule schedule, @Nullable String savedQueryName, String reportId,
            @Nullable ReportRecord reportRecord) {
        NotificationService.ScheduleNotificationSettings settings = settingsOf(schedule);
        Instant occurredAt = reportRecord != null ? reportRecord.updatedAt() : Instant.now();
        ScheduleNotificationEvent event = ScheduleNotificationEvent.reportReady("sched-ready:" + reportId,
                schedule.tenantId(), schedule.actorId(), schedule.scheduleId(), schedule.savedQueryId(),
                schedule.name(), savedQueryName, reportId,
                reportRecord != null ? reportRecord.format() : schedule.format(),
                reportRecord != null ? reportRecord.rowCount() : null,
                reportRecord != null ? reportRecord.byteSize() : null, schedule.timezone(), occurredAt,
                reportRecord != null ? reportRecord.expiresAt() : null, schedule.notifyLocale());
        notifyBestEffort(settings, event);
    }

    private void notifyTerminalFailureOrPause(ScheduleRows.StoredSchedule schedule, @Nullable String savedQueryName,
            String runId, String reportId, @Nullable ReportRecord reportRecord, @Nullable String errorCode,
            @Nullable String safeErrorMessage, boolean pausedNow) {
        NotificationService.ScheduleNotificationSettings settings = settingsOf(schedule);
        Instant occurredAt = reportRecord != null ? reportRecord.updatedAt() : Instant.now();
        ReportFormat format = reportRecord != null ? reportRecord.format() : schedule.format();
        ScheduleNotificationEvent failedEvent = ScheduleNotificationEvent.reportFailed("sched-failed:" + reportId,
                schedule.tenantId(), schedule.actorId(), schedule.scheduleId(), schedule.savedQueryId(),
                schedule.name(), savedQueryName, reportId, format, schedule.timezone(), occurredAt, errorCode,
                safeErrorMessage, schedule.notifyLocale());
        if (pausedNow) {
            ScheduleNotificationEvent pausedEvent = ScheduleNotificationEvent.schedulePaused(
                    "sched-paused:" + schedule.scheduleId() + ":CONSECUTIVE_FAILURES:" + runId, schedule.tenantId(),
                    schedule.actorId(), schedule.scheduleId(), schedule.savedQueryId(), schedule.name(), savedQueryName,
                    reportId, format, schedule.timezone(), occurredAt, errorCode, safeErrorMessage,
                    "CONSECUTIVE_FAILURES", schedule.notifyLocale());
            notifyBestEffort(settings, pausedEvent, failedEvent);
            return;
        }
        notifyBestEffort(settings, failedEvent);
    }

    private void notifyAdmissionFailureOrPause(ScheduleRows.StoredSchedule schedule, @Nullable String savedQueryName,
            String runId, Instant occurredAt, @Nullable String errorCode, @Nullable String safeErrorMessage,
            boolean pausedNow) {
        NotificationService.ScheduleNotificationSettings settings = settingsOf(schedule);
        ScheduleNotificationEvent failedEvent = ScheduleNotificationEvent.reportFailed("sched-rejected:" + runId,
                schedule.tenantId(), schedule.actorId(), schedule.scheduleId(), schedule.savedQueryId(),
                schedule.name(), savedQueryName, null, schedule.format(), schedule.timezone(), occurredAt, errorCode,
                safeErrorMessage, schedule.notifyLocale());
        if (pausedNow) {
            ScheduleNotificationEvent pausedEvent = ScheduleNotificationEvent.schedulePaused(
                    "sched-paused:" + schedule.scheduleId() + ":CONSECUTIVE_FAILURES:" + runId, schedule.tenantId(),
                    schedule.actorId(), schedule.scheduleId(), schedule.savedQueryId(), schedule.name(), savedQueryName,
                    null, schedule.format(), schedule.timezone(), occurredAt, errorCode, safeErrorMessage,
                    "CONSECUTIVE_FAILURES", schedule.notifyLocale());
            notifyBestEffort(settings, pausedEvent, failedEvent);
            return;
        }
        notifyBestEffort(settings, failedEvent);
    }

    private void notifyInvalidCronPaused(ScheduleRows.PausedSchedule pausedSchedule, Instant occurredAt) {
        NotificationService.ScheduleNotificationSettings settings = new NotificationService.ScheduleNotificationSettings(
                pausedSchedule.notifyEmailEnabled(), pausedSchedule.notifyEvents(), pausedSchedule.notifyEmailAddress(),
                pausedSchedule.notifyLocale());
        String savedQueryName = schedules.savedQueryName(pausedSchedule.savedQueryId());
        ScheduleNotificationEvent event = ScheduleNotificationEvent.schedulePaused(
                "sched-paused:" + pausedSchedule.scheduleId() + ":" + pausedSchedule.pausedReason() + ":"
                        + pausedSchedule.runId(),
                pausedSchedule.tenantId(), pausedSchedule.actorId(), pausedSchedule.scheduleId(),
                pausedSchedule.savedQueryId(), pausedSchedule.name(), savedQueryName, null, null,
                pausedSchedule.timezone(), occurredAt, pausedSchedule.pausedReason(),
                "The stored cron expression or timezone is no longer valid", pausedSchedule.pausedReason(),
                pausedSchedule.notifyLocale());
        notifyBestEffort(settings, event);
    }

    private void notifyBestEffort(NotificationService.ScheduleNotificationSettings settings,
            ScheduleNotificationEvent event) {
        notifyBestEffort(settings, event, null);
    }

    private void notifyBestEffort(NotificationService.ScheduleNotificationSettings settings,
            ScheduleNotificationEvent event, @Nullable ScheduleNotificationEvent emailFallbackEvent) {
        NotificationService service = notifications == null ? null : notifications.getIfAvailable();
        if (service == null) {
            return;
        }
        try {
            service.onScheduleEvent(settings, event, emailFallbackEvent);
        } catch (RuntimeException e) {
            service.recordEnqueueFailure(event.eventType(), e);
        }
    }

    private static NotificationService.ScheduleNotificationSettings settingsOf(ScheduleRows.StoredSchedule schedule) {
        return new NotificationService.ScheduleNotificationSettings(schedule.notifyEmailEnabled(),
                schedule.notifyEvents(), schedule.notifyEmailAddress(), schedule.notifyLocale());
    }

    private record Clock(ScheduleKind kind, @Nullable String cron, @Nullable Instant runAt, String timezone,
            String summary, Instant nextFireAt) {
    }
}
