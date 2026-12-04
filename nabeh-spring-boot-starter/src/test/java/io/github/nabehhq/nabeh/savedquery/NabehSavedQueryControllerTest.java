package io.github.nabehhq.nabeh.savedquery;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.api.SavedQuery;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;
import io.github.nabehhq.nabeh.report.support.ReportFixtures;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleService;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Wire-level coverage for design §7: status codes (201/200/204/400/403/404/409/422), the run 202 payload, anonymous vs
 * authenticated capabilities, and the redacted item body.
 */
class NabehSavedQueryControllerTest {

    private final SavedQueryService service = mock(SavedQueryService.class);
    private final ScheduleService schedules = mock(ScheduleService.class);
    private final NabehCallerResolver resolver = mock(NabehCallerResolver.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        when(resolver.resolveCaller(any())).thenReturn(new CallerScope("alice", null));
        NabehSavedQueryController controller = new NabehSavedQueryController(service, schedules, resolver, "/nabeh");
        NabehScheduleController scheduleController = new NabehScheduleController(schedules, resolver, "/nabeh");
        mockMvc = MockMvcBuilders.standaloneSetup(controller, scheduleController)
                .setControllerAdvice(new NabehSavedQueryControllerAdvice()).build();
    }

    @Test
    void saveAnswers201ForNewAnd200ForExactSqlDedupe() throws Exception {
        SavedQuery existing = query("sq-1", "alice", "Revenue");
        when(service.save(eq("Revenue"), eq("SELECT 1"), eq(true), any()))
                .thenReturn(new SavedQueryService.SaveResult(existing, true));

        mockMvc.perform(post("/nabeh/api/saved-queries").contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"Revenue","sql":"SELECT 1","stripTrailingLimit":true}
                """)).andExpect(status().isCreated()).andExpect(jsonPath("$.savedQueryId").value("sq-1"))
                .andExpect(jsonPath("$.name").value("Revenue")).andExpect(jsonPath("$.format").value("csv"))
                .andExpect(jsonPath("$.mine").value(true));
        verify(service).save(eq("Revenue"), eq("SELECT 1"), eq(true), any());

        when(service.save(eq("Revenue"), eq("SELECT 1"), eq(true), any()))
                .thenReturn(new SavedQueryService.SaveResult(existing, false));

        mockMvc.perform(post("/nabeh/api/saved-queries").contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"Revenue","sql":"SELECT 1","stripTrailingLimit":true}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.savedQueryId").value("sq-1"));
    }

    @Test
    void invalidNameIs400() throws Exception {
        when(service.save(any(), any(), anyBoolean(), any()))
                .thenThrow(new NabehException("INVALID_NAME", "name must not be blank"));

        mockMvc.perform(post("/nabeh/api/saved-queries").contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"   ","sql":"SELECT 1"}
                """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_NAME"));
    }

    @Test
    void sqlTooLargeIs400() throws Exception {
        when(service.save(any(), any(), anyBoolean(), any()))
                .thenThrow(new NabehException("SQL_TOO_LARGE", "sql exceeds 16 MiB"));

        mockMvc.perform(post("/nabeh/api/saved-queries").contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"huge","sql":"SELECT 1"}
                """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SQL_TOO_LARGE"));
    }

    @Test
    void anonymousSaveIs403() throws Exception {
        when(service.save(any(), any(), anyBoolean(), any())).thenThrow(
                new NabehException("SAVED_QUERIES_REQUIRE_AUTH", "Saving a query requires an authenticated caller"));

        mockMvc.perform(post("/nabeh/api/saved-queries").contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"anon","sql":"SELECT 1"}
                """)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SAVED_QUERIES_REQUIRE_AUTH"));
    }

    @Test
    void unknownFavoriteIs404() throws Exception {
        when(service.get(eq("sq-404"), any()))
                .thenThrow(new NabehException("SAVED_QUERY_NOT_FOUND", "no such favorite"));

        mockMvc.perform(get("/nabeh/api/saved-queries/sq-404")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SAVED_QUERY_NOT_FOUND"));
    }

    @Test
    void editDuplicatingAnotherFavoriteIs409() throws Exception {
        when(service.edit(eq("sq-1"), any(), any(), any(), anyBoolean(), any()))
                .thenThrow(new NabehException("DUPLICATE_SAVED_QUERY", "exact SQL already saved"));

        mockMvc.perform(patch("/nabeh/api/saved-queries/sq-1").contentType(MediaType.APPLICATION_JSON).content("""
                {"sql":"SELECT 1"}
                """)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DUPLICATE_SAVED_QUERY"));
    }

    @Test
    void guardRejectionIs422WithViolationsButNeverTheDeniedColumnToken() throws Exception {
        when(service.edit(eq("sq-1"), any(), any(), any(), anyBoolean(), any()))
                .thenThrow(new GuardRejectedException("denied", "SELECT salary FROM employees",
                        List.of(new SqlViolation("COLUMN_DENIED",
                                "Column 'salary' in table 'employees' is denied by policy", "salary"),
                                new SqlViolation("TABLE_DENIED", "Table 'secret_tbl' is not allowed", "secret_tbl"))));

        MvcResult result = mockMvc
                .perform(patch("/nabeh/api/saved-queries/sq-1").contentType(MediaType.APPLICATION_JSON).content("""
                        {"sql":"SELECT salary FROM employees"}
                        """)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INVALID_SQL"))
                .andExpect(jsonPath("$.violations[0].code").value("COLUMN_DENIED"))
                .andExpect(jsonPath("$.violations[0].message").value("A column denied by policy is referenced"))
                .andExpect(jsonPath("$.violations[1].code").value("TABLE_DENIED"))
                .andExpect(jsonPath("$.violations[1].offendingToken").value("secret_tbl")).andReturn();

        // The denied column never appears in the body: any tenant user may run a
        // favorite, so the error must not publish it (§6/§10).
        assertThat(result.getResponse().getContentAsString()).doesNotContain("salary")
                .contains("Table 'secret_tbl' is not allowed");
    }

    @Test
    void runAnswers202WithTheFullReportPayload() throws Exception {
        ReportRecord queued = ReportFixtures.fromSavedQuery("rep-1", null, "alice", "sq-1", "SELECT 1",
                ReportStatus.QUEUED, ReportStage.QUEUED, Instant.now());
        when(service.run(eq("sq-1"), eq("xlsx"), eq("UTC"), any())).thenReturn(queued);

        mockMvc.perform(post("/nabeh/api/saved-queries/sq-1/run").contentType(MediaType.APPLICATION_JSON).content("""
                {"format":"xlsx","timezone":"UTC"}
                """)).andExpect(status().isAccepted()).andExpect(jsonPath("$.reportId").value("rep-1"))
                .andExpect(jsonPath("$.status").value("QUEUED")).andExpect(jsonPath("$.savedQueryId").value("sq-1"))
                .andExpect(jsonPath("$.statusUrl").value("/nabeh/api/reports/rep-1"));

        // No body: the favorite's stored format applies.
        when(service.run(eq("sq-1"), ArgumentMatchers.isNull(), ArgumentMatchers.isNull(), any())).thenReturn(queued);

        mockMvc.perform(post("/nabeh/api/saved-queries/sq-1/run")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.savedQueryId").value("sq-1"));
    }

    @Test
    void capabilitiesDifferForAnonymousAndAuthenticatedCallers() throws Exception {
        when(service.capabilities(any())).thenReturn(
                new SavedQueryService.Capabilities(true, true, true, false, "tenant", List.of("csv", "xlsx"), true, 7));

        mockMvc.perform(get("/nabeh/api/saved-queries/capabilities")).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true)).andExpect(jsonPath("$.canSave").value(true))
                .andExpect(jsonPath("$.canRun").value(true)).andExpect(jsonPath("$.anonymous").value(false))
                .andExpect(jsonPath("$.scope").value("tenant")).andExpect(jsonPath("$.formats[0]").value("csv"));

        when(service.capabilities(any())).thenReturn(
                new SavedQueryService.Capabilities(true, false, true, true, "deployment", List.of("csv"), false, 7));

        mockMvc.perform(get("/nabeh/api/saved-queries/capabilities")).andExpect(status().isOk())
                .andExpect(jsonPath("$.canSave").value(false)).andExpect(jsonPath("$.anonymous").value(true))
                .andExpect(jsonPath("$.scope").value("deployment"));
    }

    @Test
    void redactedItemWithholdsSqlFromNonCreators() throws Exception {
        Instant now = Instant.parse("2026-10-27T09:12:44Z");
        SavedQuery redacted = new SavedQuery("sq-2", null, "bob", "Audit", null, ReportFormat.CSV, now, now, now, null,
                null, null, null, null, null, true);
        when(service.get(eq("sq-2"), any())).thenReturn(redacted);

        mockMvc.perform(get("/nabeh/api/saved-queries/sq-2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.savedQueryId").value("sq-2")).andExpect(jsonPath("$.sqlRedacted").value(true))
                .andExpect(jsonPath("$.mine").value(false)).andExpect(jsonPath("$.createdBy").value("bob"))
                .andExpect(jsonPath("$.sql").value((String) null));

        MvcResult result = mockMvc.perform(get("/nabeh/api/saved-queries/sq-2")).andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).contains("\"sql\":null").doesNotContain("SELECT");
    }

    @Test
    void listMarksCreatorItemsMineAndPassesTheCursor() throws Exception {
        SavedQuery mine = query("sq-1", "alice", "Mine");
        SavedQuery theirs = query("sq-2", "bob", "Theirs");
        when(service.list(any(SavedQueryService.ListQuery.class), any()))
                .thenReturn(new SavedQueryService.ListResult(List.of(mine, theirs), "2026-10-27T09:12:44Z|sq-2", 0, 50,
                        2, 1, List.of("alice", "bob"), 1, Map.of("sq-1", 3, "sq-2", 1)));

        mockMvc.perform(get("/nabeh/api/saved-queries")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].savedQueryId").value("sq-1"))
                .andExpect(jsonPath("$.items[0].mine").value(true))
                .andExpect(jsonPath("$.items[0].createdBy").value("alice"))
                .andExpect(jsonPath("$.items[0].scheduleCount").value(3))
                .andExpect(jsonPath("$.items[0].runnerIsCaller").value(false))
                .andExpect(jsonPath("$.items[1].savedQueryId").value("sq-2"))
                .andExpect(jsonPath("$.items[1].mine").value(false))
                .andExpect(jsonPath("$.items[1].createdBy").value("bob"))
                .andExpect(jsonPath("$.items[1].scheduleCount").value(1))
                .andExpect(jsonPath("$.nextCursor").value("2026-10-27T09:12:44Z|sq-2"))
                .andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.creators[0]").value("alice"))
                .andExpect(jsonPath("$.attentionCount").value(1));
        verify(schedules, never()).countFor(any());

        SavedQueryService.ListQuery expectedFiltered = new SavedQueryService.ListQuery(1, 25, "cursor-x", "rev", null,
                Instant.parse("2026-10-01T00:00:00Z"), null, null, null, null, null, "xlsx", "alice", true, true,
                "READY", false, false, "name:asc");
        when(service.list(eq(expectedFiltered), any()))
                .thenReturn(new SavedQueryService.ListResult(List.of(mine), null, 1, 25, 1, 1, List.of("alice"), 0));
        mockMvc.perform(get("/nabeh/api/saved-queries").param("page", "1").param("limit", "25")
                .param("cursor", "cursor-x").param("q", "rev").param("createdFrom", "2026-10-01T00:00:00Z")
                .param("format", "xlsx").param("creator", "alice").param("mine", "true").param("scheduled", "true")
                .param("lastRunStatus", "READY").param("needsAttention", "false").param("sqlRedacted", "false")
                .param("sort", "name:asc")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].mine").value(true)).andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(25));
    }

    @Test
    void invalidCursorIs400() throws Exception {
        when(service.list(any(SavedQueryService.ListQuery.class), any()))
                .thenThrow(new IllegalArgumentException("bad cursor"));

        mockMvc.perform(get("/nabeh/api/saved-queries?cursor=zzz")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
    }

    @Test
    void invalidTimestampOrFilterParamIs400() throws Exception {
        mockMvc.perform(get("/nabeh/api/saved-queries?createdFrom=not-a-timestamp")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        when(service.list(any(SavedQueryService.ListQuery.class), any()))
                .thenThrow(new NabehException("INVALID_REQUEST", "Unsupported sort"));
        mockMvc.perform(get("/nabeh/api/saved-queries?sort=bogus:asc")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void deleteIs204() throws Exception {
        mockMvc.perform(delete("/nabeh/api/saved-queries/sq-1")).andExpect(status().isNoContent());

        verify(service).delete(eq("sq-1"), any());
    }

    @Test
    void previewReturnsTheCompiledScheduleAndRejectsABadOne() throws Exception {
        when(schedules.preview(any(), any())).thenReturn(new ScheduleService.Preview("RECURRING", "0 8 * * MON-FRI",
                null, "Africa/Cairo", "Weekdays at 08:00", Instant.parse("2026-11-02T06:00:00Z")));

        mockMvc.perform(
                post("/nabeh/api/saved-queries/schedule/preview").contentType(MediaType.APPLICATION_JSON).content("""
                        {"enabled":true,"timezone":"Africa/Cairo","preset":"WEEKDAYS","time":"08:00"}
                        """)).andExpect(status().isOk()).andExpect(jsonPath("$.cron").value("0 8 * * MON-FRI"))
                .andExpect(jsonPath("$.summary").value("Weekdays at 08:00"));

        when(schedules.preview(any(), any()))
                .thenThrow(new NabehException("INVALID_SCHEDULE", "Schedules must be at least 1 hour apart"));
        mockMvc.perform(
                post("/nabeh/api/saved-queries/schedule/preview").contentType(MediaType.APPLICATION_JSON).content("""
                        {"enabled":true,"timezone":"UTC","cron":"*/30 * * * *"}
                        """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_SCHEDULE"))
                .andExpect(jsonPath("$.message").value("Schedules must be at least 1 hour apart"));
    }

    @Test
    void scheduleListReportsTheRequestedPage() throws Exception {
        when(schedules.list(any(), any(), eq(1), eq(10), isNull(), any()))
                .thenReturn(new ScheduleService.Page(List.of(), null, 1, 10, 25, 3));

        mockMvc.perform(get("/nabeh/api/schedules").param("page", "1").param("size", "10")).andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1)).andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.total").value(25)).andExpect(jsonPath("$.totalPages").value(3))
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void anonymousPreviewAndAColleaguePatchOrHistoryAreForbidden() throws Exception {
        when(schedules.preview(any(), any())).thenThrow(new NabehException("SCHEDULE_REQUIRES_AUTH", "auth"));
        mockMvc.perform(
                post("/nabeh/api/saved-queries/schedule/preview").contentType(MediaType.APPLICATION_JSON).content("""
                        {"enabled":true,"timezone":"UTC","preset":"DAILY","time":"08:00"}
                        """)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SCHEDULE_REQUIRES_AUTH"));

        when(schedules.patch(eq("sch-1"), any(), any()))
                .thenThrow(new NabehException("SAVED_QUERY_FORBIDDEN", "not yours"));
        mockMvc.perform(patch("/nabeh/api/schedules/sch-1").contentType(MediaType.APPLICATION_JSON).content("""
                {"enabled":false}
                """)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SAVED_QUERY_FORBIDDEN"));

        when(schedules.history(eq("sch-1"), anyInt(), anyInt(), any()))
                .thenThrow(new NabehException("SAVED_QUERY_FORBIDDEN", "not yours"));
        mockMvc.perform(get("/nabeh/api/schedules/sch-1/runs")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SAVED_QUERY_FORBIDDEN"));
    }

    private static SavedQuery query(String id, String actor, String name) {
        Instant now = Instant.parse("2026-10-27T09:12:44Z");
        return new SavedQuery(id, null, actor, name, "SELECT 1", ReportFormat.CSV, now, now, now, null, null, null,
                null, null, null, false);
    }
}
