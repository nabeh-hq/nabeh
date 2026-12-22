package io.github.nabehhq.nabeh.web;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import io.github.nabehhq.nabeh.api.AskOrigin;
import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerKeys;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.ColumnMeta;
import io.github.nabehhq.nabeh.api.CursorExpiredException;
import io.github.nabehhq.nabeh.api.InvalidCursorException;
import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.api.PageInfo;
import io.github.nabehhq.nabeh.api.PageRequest;
import io.github.nabehhq.nabeh.api.PaginationBudgetExceededException;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.core.memory.ConversationTurn;
import io.github.nabehhq.nabeh.core.memory.InMemoryNabehConversationMemory;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.pipeline.ContinuationService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class NabehChatControllerContinuationTest {

    @Mock
    private NabehService nabehService;

    @Mock
    private ContinuationService continuationService;

    private InMemoryNabehConversationMemory memory;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        SemanticTable table = new SemanticTable("customers", "Customer accounts", List.of(), List.of(),
                List.of(new SemanticColumn("id", "integer", true, "PK", null, null, null)), List.of());
        SemanticModel model = new SemanticModel(1, "demo", "h2", List.of(table), List.of(), List.of(),
                new SemanticSettings(10, 100));
        memory = new InMemoryNabehConversationMemory(5, Duration.ofMinutes(30));

        NabehChatController controller = new NabehChatController(nabehService, model, null, memory,
                new DefaultNabehCallerResolver(true), null, null, null, continuationService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new NabehChatControllerAdvice())
                .build();
    }

    @Test
    void askPage_returnsPaginatedQueryResult() throws Exception {
        PageInfo page = new PageInfo(10, 10, 2, true, "v1.next", "v1.prev", true, "CURSOR", "Show customers",
                "SELECT id FROM customers LIMIT 10", false, "v1.rep", false, false, true, 100, null);
        QueryResult result = new QueryResult("SELECT id FROM customers LIMIT 10 OFFSET 10", "Customers",
                "Showing rows 11–20", "en", List.of(new ColumnMeta("id", "INT", 10, false)), List.of(Map.of("id", 11)),
                1, Map.of(Stage.EXECUTE, 3L), List.of()).withPagination(page);

        when(nabehService.fetchPage(eq(new PageRequest("v1.cur", 10, false)), any(CallerScope.class), any(), any(),
                eq(AskOrigin.REST))).thenReturn(result);

        mockMvc.perform(post("/nabeh/api/ask/page").contentType(MediaType.APPLICATION_JSON).content("""
                {"cursor":"v1.cur","pageSize":10,"synthesizeAnswer":false}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.pagination.offset").value(10))
                .andExpect(jsonPath("$.pagination.nextCursor").value("v1.next"))
                .andExpect(jsonPath("$.pagination.continuationAction").value("CURSOR"));
    }

    @Test
    void askPage_mapsCursorExceptionsToHttpStatusCodesWithoutLeakingDetails() throws Exception {
        mockMvc.perform(post("/nabeh/api/ask/page").contentType(MediaType.APPLICATION_JSON).content("""
                {"cursor":"   "}
                """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURSOR"));

        doThrow(new InvalidCursorException("secret-internal-reason")).when(nabehService).fetchPage(any(), any(), any(),
                any(), any());
        mockMvc.perform(post("/nabeh/api/ask/page").contentType(MediaType.APPLICATION_JSON).content("""
                {"cursor":"v1.bad"}
                """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURSOR"))
                .andExpect(jsonPath("$.message").value("The pagination cursor is invalid"));

        doThrow(new CursorExpiredException("expired cursor v1.tok")).when(nabehService).fetchPage(any(), any(), any(),
                any(), any());
        mockMvc.perform(post("/nabeh/api/ask/page").contentType(MediaType.APPLICATION_JSON).content("""
                {"cursor":"v1.old"}
                """)).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("CURSOR_EXPIRED"))
                .andExpect(jsonPath("$.message").value("The pagination cursor has expired"));

        doThrow(new PaginationBudgetExceededException("budget reached", 5)).when(nabehService).fetchPage(any(), any(),
                any(), any(), any());
        mockMvc.perform(post("/nabeh/api/ask/page").contentType(MediaType.APPLICATION_JSON).content("""
                {"cursor":"v1.over"}
                """)).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("PAGINATION_BUDGET_EXCEEDED"));
    }

    @Test
    void clearMemory_clearsConversationCursorsAndMemory() throws Exception {
        memory.addTurn(CallerKeys.conversation(CallerScope.ANONYMOUS, "conv-clear"),
                new ConversationTurn("Show customers", "SELECT id FROM customers", null, "Done"));

        mockMvc.perform(delete("/nabeh/api/memory/conv-clear")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("cleared"));

        assertThat(memory.getHistory(CallerKeys.conversation(CallerScope.ANONYMOUS, "conv-clear"))).isEmpty();
        verify(continuationService).clearConversation(CallerScope.ANONYMOUS, "conv-clear");
    }

    @Test
    void stream_mapsCursorExpiredToCleanSseErrorEvent() throws Exception {
        when(nabehService.ask(any(AskRequest.class), any(), any(), any(), any()))
                .thenThrow(new CursorExpiredException("cursor-secret-id expired"));

        MvcResult mvcResult = mockMvc
                .perform(post("/nabeh/api/ask/stream").contentType(MediaType.APPLICATION_JSON).content("""
                        {"question":"more","conversationId":"conv-1"}
                        """)).andExpect(request().asyncStarted()).andReturn();

        mockMvc.perform(asyncDispatch(mvcResult)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM));

        String body = mvcResult.getResponse().getContentAsString();
        assertThat(body).contains("event:error").contains("CURSOR_EXPIRED")
                .contains("The pagination cursor has expired").doesNotContain("cursor-secret-id");
    }
}
