package io.github.nabehhq.nabeh.report.web;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Objects;

import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.report.ReportGenerationService;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;
import io.github.nabehhq.nabeh.web.NabehRequestParams;
import jakarta.servlet.http.HttpServletRequest;

/**
 * REST controller for report generation and download. Registered only when {@code nabeh.report.enabled=true}.
 */
@RestController
@RequestMapping("${nabeh.web.path:/nabeh}/api/reports")
public class NabehReportController {

    private final ReportGenerationService service;
    private final String basePath;

    public NabehReportController(ReportGenerationService service, String basePath) {
        this.service = Objects.requireNonNull(service, "service must not be null");
        this.basePath = normalizeBasePath(basePath);
    }

    @GetMapping(path = "/capabilities", produces = MediaType.APPLICATION_JSON_VALUE)
    public ReportDtos.CapabilitiesResponse capabilities(HttpServletRequest servletRequest) {
        return ReportDtos.CapabilitiesResponse.from(service.capabilities(servletRequest));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ReportDtos.StatusResponse> generate(@RequestBody ReportDtos.CreateRequest requestBody,
            HttpServletRequest servletRequest) {
        ReportRecord record = service.generate(requestBody.toReportRequest(), servletRequest);
        HttpStatus status = isActive(record.status()) ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(status).body(ReportDtos.StatusResponse.from(record, basePath));
    }

    @GetMapping(path = "/{reportId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ReportDtos.StatusResponse> get(@PathVariable("reportId") String reportId,
            HttpServletRequest servletRequest) {
        ReportRecord record = service.getReport(reportId, servletRequest);
        return ResponseEntity.ok(ReportDtos.StatusResponse.from(record, basePath));
    }

    @GetMapping(path = "/{reportId}/download")
    public ResponseEntity<?> download(@PathVariable("reportId") String reportId, HttpServletRequest servletRequest) {
        ReportGenerationService.DownloadResult result = service.download(reportId, servletRequest);
        if (acceptsJson(servletRequest)) {
            if (result.type == ReportGenerationService.DownloadResult.Type.PRE_SIGNED) {
                return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                        .body(new ReportDtos.DownloadTarget("PRE_SIGNED", result.url));
            }
            if (result.stream != null && result.stream.inputStream != null) {
                try {
                    result.stream.inputStream.close();
                } catch (IOException ignored) {
                }
            }
            String streamUrl = basePath + "/api/reports/" + reportId + "/download";
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body(new ReportDtos.DownloadTarget("STREAM", streamUrl));
        }
        if (result.type == ReportGenerationService.DownloadResult.Type.PRE_SIGNED) {
            return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(result.url)).build();
        }
        ReportGenerationService.DownloadResult.InputStreamResult stream = result.stream;
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(stream.contentType)).contentLength(stream.contentLength)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + stream.filename + "\"");
        return builder.body(new InputStreamResource(stream.inputStream));
    }

    private static boolean acceptsJson(HttpServletRequest request) {
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        if (accept == null || accept.isBlank()) {
            return false;
        }
        try {
            for (MediaType mediaType : MediaType.parseMediaTypes(accept)) {
                if (!mediaType.isWildcardType() && !mediaType.isWildcardSubtype()
                        && MediaType.APPLICATION_JSON.isCompatibleWith(mediaType)) {
                    return true;
                }
            }
        } catch (IllegalArgumentException ignored) {
            return false;
        }
        return false;
    }

    @PostMapping(path = "/{id}/cancel")
    public ResponseEntity<Void> cancel(@PathVariable("id") String reportId, HttpServletRequest servletRequest) {
        service.cancel(reportId, servletRequest);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping(path = "/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") String reportId, HttpServletRequest servletRequest) {
        service.delete(reportId, servletRequest);
        return ResponseEntity.noContent().build();
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ReportDtos.ListResponse> list(@RequestParam(defaultValue = "0") int page,
            @RequestParam(required = false) Integer size, @RequestParam(defaultValue = "20") int limit,
            @RequestParam(required = false) String cursor, @RequestParam(required = false) String q,
            @RequestParam(required = false) String savedQueryId, @RequestParam(required = false) String createdFrom,
            @RequestParam(required = false) String createdTo, @RequestParam(required = false) String status,
            @RequestParam(required = false) String origin, @RequestParam(required = false) String format,
            @RequestParam(required = false) String expiry, @RequestParam(required = false) Long minRows,
            @RequestParam(required = false) Long maxRows, @RequestParam(required = false) Long minBytes,
            @RequestParam(required = false) Long maxBytes, @RequestParam(required = false) String sort,
            HttpServletRequest servletRequest) {
        int effectiveSize = size != null ? size : limit;
        ReportGenerationService.ReportListQuery query = new ReportGenerationService.ReportListQuery(page, effectiveSize,
                cursor, q, savedQueryId, NabehRequestParams.parseInstant("createdFrom", createdFrom),
                NabehRequestParams.parseInstant("createdTo", createdTo), status, origin, format, expiry, minRows,
                maxRows, minBytes, maxBytes, sort);
        ReportGenerationService.ListResult result = service.listOwned(servletRequest, query);
        List<ReportDtos.StatusResponse> items = result.items.stream()
                .map(record -> ReportDtos.StatusResponse.from(record, basePath)).toList();
        return ResponseEntity.ok(new ReportDtos.ListResponse(items, result.nextCursor, result.page, result.size,
                result.total, result.totalPages, ReportDtos.Summary.from(result.summary)));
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
