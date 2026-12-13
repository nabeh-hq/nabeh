package io.github.nabehhq.nabeh.report.web;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportMetadata;
import io.github.nabehhq.nabeh.api.ReportRequest;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.report.ReportGenerationService;
import io.github.nabehhq.nabeh.report.ReportGenerationService.Capabilities;
import io.github.nabehhq.nabeh.report.ReportGenerationService.DownloadResult;
import io.github.nabehhq.nabeh.report.ReportGenerationService.ListResult;
import io.github.nabehhq.nabeh.report.repository.ReportMetadataRepository;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;
import io.github.nabehhq.nabeh.report.support.ReportFixtures;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class NabehReportControllerTest {

    private final ReportGenerationService service = mock(ReportGenerationService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        NabehReportController controller = new NabehReportController(service, "/nabeh");
        mockMvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new NabehReportControllerAdvice())
                .build();
    }

    @Test
    void capabilitiesExposeFormatsAndCaps() throws Exception {
        when(service.capabilities(any()))
                .thenReturn(new Capabilities(true, List.of("csv", "xlsx"), 500_000, 134_217_728L, false, true));

        mockMvc.perform(get("/nabeh/api/reports/capabilities")).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true)).andExpect(jsonPath("$.formats[0]").value("csv"))
                .andExpect(jsonPath("$.formats[1]").value("xlsx")).andExpect(jsonPath("$.maxRows").value(500_000))
                .andExpect(jsonPath("$.maxBytes").value(134_217_728L))
                .andExpect(jsonPath("$.anonymousAllowed").value(false))
                .andExpect(jsonPath("$.callerAllowed").value(true));
    }

    @Test
    void generateReturnsFullBodyWith202ForActiveStatus() throws Exception {
        when(service.generate(any(ReportRequest.class), any())).thenReturn(record(ReportStatus.QUEUED));

        mockMvc.perform(post("/nabeh/api/reports").contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "abc").content("""
                        {"question":"show customers","format":"csv","timezone":"UTC"}
                        """)).andExpect(status().isAccepted()).andExpect(jsonPath("$.reportId").value("rep-1"))
                .andExpect(jsonPath("$.status").value("QUEUED")).andExpect(jsonPath("$.progressStage").value("QUEUED"))
                .andExpect(jsonPath("$.statusUrl").value("/nabeh/api/reports/rep-1"))
                .andExpect(jsonPath("$.downloadUrl").doesNotExist());

        verify(service).generate(eq(new ReportRequest("show customers", "csv", null, "UTC")), any());
    }

    @Test
    void generateReturns200ForTerminalStatus() throws Exception {
        when(service.generate(any(ReportRequest.class), any())).thenReturn(record(ReportStatus.READY));

        mockMvc.perform(post("/nabeh/api/reports").contentType(MediaType.APPLICATION_JSON).content("""
                {"question":"show customers"}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.downloadUrl").value("/nabeh/api/reports/rep-1/download"));
    }

    @Test
    void getReturnsStatusAndDownloadUrlOnlyWhenReady() throws Exception {
        when(service.getReport(eq("rep-1"), any())).thenReturn(record(ReportStatus.READY));

        mockMvc.perform(get("/nabeh/api/reports/rep-1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.reportId").value("rep-1")).andExpect(jsonPath("$.format").value("csv"))
                .andExpect(jsonPath("$.rowCount").value(2)).andExpect(jsonPath("$.byteSize").value(42))
                .andExpect(jsonPath("$.downloadUrl").value("/nabeh/api/reports/rep-1/download"));
    }

    @Test
    void downloadStreamsBytesWithAttachmentHeaders() throws Exception {
        DownloadResult.InputStreamResult stream = new DownloadResult.InputStreamResult();
        stream.inputStream = new ByteArrayInputStream("\uFEFFa,b\r\n".getBytes(StandardCharsets.UTF_8));
        stream.contentType = "text/csv; charset=utf-8";
        stream.contentLength = 8;
        stream.filename = "report-rep-1.csv";
        when(service.download(eq("rep-1"), any()))
                .thenReturn(new DownloadResult(DownloadResult.Type.STREAM, null, stream));

        mockMvc.perform(get("/nabeh/api/reports/rep-1/download")).andExpect(status().isOk())
                .andExpect(
                        header().string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"report-rep-1.csv\""))
                .andExpect(content().contentTypeCompatibleWith("text/csv"))
                .andExpect(content().bytes("\uFEFFa,b\r\n".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void downloadPresignedRedirectsToStorageUrl() throws Exception {
        when(service.download(eq("rep-1"), any())).thenReturn(new DownloadResult(DownloadResult.Type.PRE_SIGNED,
                "https://bucket.s3.example/reports/rep-1.csv?X-Amz-Signature=x", null));

        mockMvc.perform(get("/nabeh/api/reports/rep-1/download")).andExpect(status().isFound()).andExpect(
                header().string(HttpHeaders.LOCATION, "https://bucket.s3.example/reports/rep-1.csv?X-Amz-Signature=x"));
    }

    @Test
    void downloadNegotiatesJsonForPresignedAndStreamWhileDefaultRemainsRedirectOrStream() throws Exception {
        when(service.download(eq("rep-1"), any())).thenReturn(new DownloadResult(DownloadResult.Type.PRE_SIGNED,
                "https://bucket.s3.example/reports/rep-1.csv?X-Amz-Signature=x", null));

        mockMvc.perform(get("/nabeh/api/reports/rep-1/download").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk()).andExpect(jsonPath("$.type").value("PRE_SIGNED"))
                .andExpect(jsonPath("$.url").value("https://bucket.s3.example/reports/rep-1.csv?X-Amz-Signature=x"));

        DownloadResult.InputStreamResult stream = new DownloadResult.InputStreamResult();
        java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean(false);
        stream.inputStream = new ByteArrayInputStream("a,b\n".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public void close() throws java.io.IOException {
                closed.set(true);
                super.close();
            }
        };
        stream.contentType = "text/csv; charset=utf-8";
        stream.contentLength = 4;
        stream.filename = "report-rep-2.csv";
        when(service.download(eq("rep-2"), any()))
                .thenReturn(new DownloadResult(DownloadResult.Type.STREAM, null, stream));

        mockMvc.perform(get("/nabeh/api/reports/rep-2/download").accept(MediaType.APPLICATION_JSON, MediaType.ALL))
                .andExpect(status().isOk()).andExpect(jsonPath("$.type").value("STREAM"))
                .andExpect(jsonPath("$.url").value("/nabeh/api/reports/rep-2/download"));
        org.assertj.core.api.Assertions.assertThat(closed.get()).isTrue();
    }

    @Test
    void listReturnsItemsCursorAndSummary() throws Exception {
        ReportMetadataRepository.Summary summary = new ReportMetadataRepository.Summary(4, 1, 2, 2048L, 1, 1);
        ReportGenerationService.ReportListQuery expected = new ReportGenerationService.ReportListQuery(0, 2, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null);
        when(service.listOwned(any(), eq(expected))).thenReturn(
                new ListResult(List.of(record(ReportStatus.READY)), "2026-10-25T12:00:00Z|rep-1", 0, 2, 4, 2, summary));

        mockMvc.perform(get("/nabeh/api/reports").param("limit", "2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].reportId").value("rep-1"))
                .andExpect(jsonPath("$.nextCursor").value("2026-10-25T12:00:00Z|rep-1"))
                .andExpect(jsonPath("$.total").value(4)).andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.summary.activeCount").value(1))
                .andExpect(jsonPath("$.summary.readyCount").value(2))
                .andExpect(jsonPath("$.summary.readyBytes").value(2048))
                .andExpect(jsonPath("$.summary.expiringSoonCount").value(1))
                .andExpect(jsonPath("$.summary.failedCount").value(1));
    }

    @Test
    void listForwardsFiltersAndMapsInvalidParamsTo400() throws Exception {
        ReportGenerationService.ReportListQuery expected = new ReportGenerationService.ReportListQuery(1, 10, null,
                "cairo", "sq-1", Instant.parse("2026-10-24T00:00:00Z"), null, "READY", "SAVED", "xlsx", "soon", 100L,
                5000L, 1024L, 1048576L, "byteSize:desc");
        when(service.listOwned(any(), eq(expected)))
                .thenReturn(new ListResult(List.of(), null, 1, 10, 0, 0, ReportMetadataRepository.Summary.empty()));

        mockMvc.perform(get("/nabeh/api/reports").param("page", "1").param("size", "10").param("q", "cairo")
                .param("savedQueryId", "sq-1").param("createdFrom", "2026-10-24T00:00:00Z").param("status", "READY")
                .param("origin", "SAVED").param("format", "xlsx").param("expiry", "soon").param("minRows", "100")
                .param("maxRows", "5000").param("minBytes", "1024").param("maxBytes", "1048576")
                .param("sort", "byteSize:desc")).andExpect(status().isOk()).andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(10));

        mockMvc.perform(get("/nabeh/api/reports?createdTo=not-an-instant")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void cancelAndDeleteReturn204() throws Exception {
        mockMvc.perform(post("/nabeh/api/reports/rep-1/cancel")).andExpect(status().isNoContent());
        mockMvc.perform(delete("/nabeh/api/reports/rep-1")).andExpect(status().isNoContent());

        verify(service).cancel(eq("rep-1"), any());
        verify(service).delete(eq("rep-1"), any());
    }

    @Test
    void nabehExceptionMapsToProblemDetail() throws Exception {
        when(service.getReport(eq("missing"), any())).thenThrow(new NabehException("REPORT_NOT_FOUND", "not found"));

        mockMvc.perform(get("/nabeh/api/reports/missing")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REPORT_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Report not found"))
                .andExpect(jsonPath("$.detail").value("Report not found"));
    }

    @Test
    void queueFullMapsTo429() throws Exception {
        when(service.generate(any(ReportRequest.class), any())).thenThrow(new NabehException("QUEUE_FULL", "full"));

        mockMvc.perform(post("/nabeh/api/reports").contentType(MediaType.APPLICATION_JSON).content("""
                {"question":"show customers"}
                """)).andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("QUEUE_FULL"))
                .andExpect(jsonPath("$.message").value("The report queue is full"));
    }

    @Test
    void statusCarriesSavedQueryLinkForFavoriteReports() throws Exception {
        ReportRecord fromFavorite = ReportFixtures.fromSavedQuery("rep-1", "", "alice", "sq-1",
                "SELECT id FROM customers", ReportStatus.QUEUED, ReportStage.QUEUED,
                Instant.parse("2026-10-25T12:00:00Z"));
        when(service.getReport(eq("rep-1"), any())).thenReturn(fromFavorite);

        mockMvc.perform(get("/nabeh/api/reports/rep-1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.reportId").value("rep-1")).andExpect(jsonPath("$.savedQueryId").value("sq-1"));
    }

    private static ReportRecord record(ReportStatus status) {
        ReportStage stage = status == ReportStatus.QUEUED ? ReportStage.QUEUED : ReportStage.DONE;
        Instant created = Instant.parse("2026-10-25T12:00:00Z");
        ReportMetadata metadata = new ReportMetadata("rep-1", "", "alice", "show customers", ReportFormat.CSV, status,
                stage, 2, 42, 0, created, created, created.plusSeconds(86_400), null, null);
        return new ReportRecord(metadata, "hashed/rep-1.csv", null, "UTC", null);
    }
}
