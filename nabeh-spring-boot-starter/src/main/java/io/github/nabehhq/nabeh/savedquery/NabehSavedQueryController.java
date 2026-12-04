package io.github.nabehhq.nabeh.savedquery;

import java.util.List;
import java.util.Map;
import java.util.Objects;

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
import io.github.nabehhq.nabeh.api.SavedQuery;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;
import io.github.nabehhq.nabeh.report.web.ReportDtos;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleService;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.github.nabehhq.nabeh.web.NabehRequestParams;
import jakarta.servlet.http.HttpServletRequest;

/**
 * REST controller for saved-query favorites (§7). Registered only when {@code nabeh.report.enabled=true}; the service
 * owns every rule (dedupe, creator-only mutation, redaction) and this class only shapes the wire.
 */
@RestController
@RequestMapping("${nabeh.web.path:/nabeh}/api/saved-queries")
public class NabehSavedQueryController {

    private final SavedQueryService service;
    private final ScheduleService schedules;
    private final NabehCallerResolver callerResolver;
    private final String basePath;

    public NabehSavedQueryController(SavedQueryService service, ScheduleService schedules,
            NabehCallerResolver callerResolver, String basePath) {
        this.service = Objects.requireNonNull(service, "service must not be null");
        this.schedules = Objects.requireNonNull(schedules, "schedules must not be null");
        this.callerResolver = Objects.requireNonNull(callerResolver, "callerResolver must not be null");
        this.basePath = normalizeBasePath(basePath);
    }

    @GetMapping(path = "/capabilities", produces = MediaType.APPLICATION_JSON_VALUE)
    public SavedQueryDtos.CapabilitiesResponse capabilities(HttpServletRequest servletRequest) {
        return SavedQueryDtos.CapabilitiesResponse.from(service.capabilities(servletRequest));
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SavedQueryDtos.ListResponse> list(@RequestParam(defaultValue = "0") int page,
            @RequestParam(required = false) Integer size, @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String cursor, @RequestParam(required = false) String q,
            @RequestParam(required = false) String id, @RequestParam(required = false) String createdFrom,
            @RequestParam(required = false) String createdTo, @RequestParam(required = false) String updatedFrom,
            @RequestParam(required = false) String updatedTo, @RequestParam(required = false) String lastRunFrom,
            @RequestParam(required = false) String lastRunTo, @RequestParam(required = false) String format,
            @RequestParam(required = false) String creator, @RequestParam(required = false) Boolean mine,
            @RequestParam(required = false) Boolean scheduled, @RequestParam(required = false) String lastRunStatus,
            @RequestParam(required = false) Boolean needsAttention, @RequestParam(required = false) Boolean sqlRedacted,
            @RequestParam(required = false) String sort, HttpServletRequest servletRequest) {
        int effectiveSize = size != null ? size : limit;
        SavedQueryService.ListQuery query = new SavedQueryService.ListQuery(page, effectiveSize, cursor, q, id,
                NabehRequestParams.parseInstant("createdFrom", createdFrom),
                NabehRequestParams.parseInstant("createdTo", createdTo),
                NabehRequestParams.parseInstant("updatedFrom", updatedFrom),
                NabehRequestParams.parseInstant("updatedTo", updatedTo),
                NabehRequestParams.parseInstant("lastRunFrom", lastRunFrom),
                NabehRequestParams.parseInstant("lastRunTo", lastRunTo), format, creator, mine, scheduled,
                lastRunStatus, needsAttention, sqlRedacted, sort);
        SavedQueryService.ListResult result = service.list(query, servletRequest);
        CallerScope caller = callerResolver.resolveCaller(servletRequest);
        Map<String, Integer> scheduleCounts = result.scheduleCounts();
        List<SavedQueryDtos.Item> items = result.items().stream().map(row -> {
            int scheduleCount = scheduleCounts != null ? scheduleCounts.getOrDefault(row.savedQueryId(), 0)
                    : schedules.countFor(row.savedQueryId());
            return SavedQueryDtos.Item.from(row, isMine(row, caller), isRunner(row, caller), scheduleCount);
        }).toList();
        return ResponseEntity.ok(new SavedQueryDtos.ListResponse(items, result.nextCursor(), result.page(),
                result.size(), result.total(), result.totalPages(), result.creators(), result.attentionCount()));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SavedQueryDtos.Item> save(@RequestBody SavedQueryDtos.SaveRequest requestBody,
            HttpServletRequest servletRequest) {
        SavedQueryService.SaveResult result = service.save(requestBody.name(), requestBody.sql(),
                Boolean.TRUE.equals(requestBody.stripTrailingLimit()), servletRequest);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(item(result.query(), servletRequest));
    }

    @GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SavedQueryDtos.Item> get(@PathVariable("id") String id, HttpServletRequest servletRequest) {
        return ResponseEntity.ok(item(service.get(id, servletRequest), servletRequest));
    }

    @PatchMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public SavedQueryDtos.Item edit(@PathVariable("id") String id, @RequestBody SavedQueryDtos.PatchRequest requestBody,
            HttpServletRequest servletRequest) {
        SavedQuery updated = service.edit(id, requestBody.name(), requestBody.sql(), requestBody.format(),
                Boolean.TRUE.equals(requestBody.stripTrailingLimit()), servletRequest);
        return item(updated, servletRequest);
    }

    @DeleteMapping(path = "/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") String id, HttpServletRequest servletRequest) {
        service.delete(id, servletRequest);
        return ResponseEntity.noContent().build();
    }

    /**
     * Admits the favorite through the report queue and answers with the full status body so the UI can adopt the report
     * without a second request. The body is optional: without it the favorite's stored format applies.
     */
    @PostMapping(path = "/{id}/run", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ReportDtos.StatusResponse> run(@PathVariable("id") String id,
            @RequestBody(required = false) SavedQueryDtos.RunRequest requestBody, HttpServletRequest servletRequest) {
        SavedQueryDtos.RunRequest request = requestBody == null ? new SavedQueryDtos.RunRequest(null, null)
                : requestBody;
        ReportRecord record = service.run(id, request.format(), request.timezone(), servletRequest);
        HttpStatus status = isActive(record.status()) ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(status).body(ReportDtos.StatusResponse.from(record, basePath));
    }

    private SavedQueryDtos.Item item(SavedQuery query, HttpServletRequest servletRequest) {
        CallerScope caller = callerResolver.resolveCaller(servletRequest);
        return SavedQueryDtos.Item.from(query, isMine(query, caller), isRunner(query, caller),
                schedules.countFor(query.savedQueryId()));
    }

    private static boolean isMine(SavedQuery query, CallerScope caller) {
        return query.actorId().equals(caller.actorId());
    }

    private static boolean isRunner(SavedQuery query, CallerScope caller) {
        return query.lastRunBy() != null && query.lastRunBy().equals(caller.actorId());
    }

    private static boolean isActive(ReportStatus status) {
        return status == ReportStatus.QUEUED || status == ReportStatus.GENERATING;
    }

    private static String normalizeBasePath(String basePath) {
        if (basePath == null || basePath.isBlank() || "/".equals(basePath)) {
            return "";
        }
        String normalized = basePath.startsWith("/") ? basePath : "/" + basePath;
        return normalized.endsWith("/") ? normalized.substring(0, normalized.length() - 1) : normalized;
    }
}
