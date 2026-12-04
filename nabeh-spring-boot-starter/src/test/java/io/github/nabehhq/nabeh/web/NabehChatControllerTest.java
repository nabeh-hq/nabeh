package io.github.nabehhq.nabeh.web;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerKeys;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.ColumnMeta;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.InvalidSqlException;
import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.QuestionRejectedException;
import io.github.nabehhq.nabeh.api.ResultTooLargeException;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.api.StageEventType;
import io.github.nabehhq.nabeh.api.TooManyConcurrentQueriesException;
import io.github.nabehhq.nabeh.core.feedback.FeedbackEntry;
import io.github.nabehhq.nabeh.core.feedback.InMemoryNabehFeedbackRepository;
import io.github.nabehhq.nabeh.core.memory.ConversationTurn;
import io.github.nabehhq.nabeh.core.memory.InMemoryNabehConversationMemory;
import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.SemanticVerifiedQuery;
import io.github.nabehhq.nabeh.pipeline.CachedSqlEviction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class NabehChatControllerTest {

    @Mock
    private NabehService nabehService;

    private MockMvc mockMvc;
    private SemanticModel semanticModel;
    private InMemoryNabehFeedbackRepository feedbackRepository;
    private InMemoryNabehConversationMemory conversationMemory;

    @BeforeEach
    void setUp() {
        SemanticTable table = new SemanticTable("customers", "Customer accounts", List.of("عملاء", "users"),
                List.of("password_hash"), // Denied column
                List.of(new SemanticColumn("id", "integer", true, "Primary key", null, null, null),
                        new SemanticColumn("name", "varchar", false, "Full name", null, null, null),
                        new SemanticColumn("password_hash", "varchar", false, "Secret hash", null, null, null)),
                List.of());

        semanticModel = new SemanticModel(1, "demo", "H2", List.of(table),
                List.of(new SemanticVerifiedQuery("Show all customers", "SELECT id, name FROM customers")),
                List.of(new SemanticBusinessTerm("vip", List.of("premium"), "High-value customers")),
                new SemanticSettings(100, 1000));

        feedbackRepository = new InMemoryNabehFeedbackRepository(100);
        conversationMemory = new InMemoryNabehConversationMemory(5, Duration.ofMinutes(30));

        NabehChatController controller = new NabehChatController(nabehService, semanticModel, feedbackRepository,
                conversationMemory, new DefaultNabehCallerResolver(true), null);
        this.mockMvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new NabehChatControllerAdvice())
                .build();
    }

    @Test
    void ask_returnsQueryResult() throws Exception {
        QueryResult queryResult = new QueryResult("SELECT id, name FROM customers", "Reasoning",
                "Here is the customer: Ahmed", "en",
                List.of(new ColumnMeta("id", "integer", 10, false), new ColumnMeta("name", "varchar", 50, true)),
                List.of(Map.of("id", 1, "name", "Ahmed")), 1, Map.of(Stage.EXECUTE, 25L), List.of());

        when(nabehService.ask(any(AskRequest.class), any(CallerScope.class), any(), any(), any()))
                .thenReturn(queryResult);

        mockMvc.perform(post("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON).content("""
                {"question": "Show customer 1", "fastMode": true}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.sql").value("SELECT id, name FROM customers"))
                .andExpect(jsonPath("$.rowCount").value(1))
                .andExpect(jsonPath("$.answer").value("Here is the customer: Ahmed"));
    }

    @Test
    void ask_concurrencyLimit_returns429() throws Exception {
        when(nabehService.ask(any(AskRequest.class), any(CallerScope.class), any(), any(), any()))
                .thenThrow(new TooManyConcurrentQueriesException("Max concurrent queries reached: 10", 10));

        mockMvc.perform(post("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON).content("""
                {"question": "Show customer 1"}
                """)).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_CONCURRENT_QUERIES"));
    }

    @Test
    void ask_byteLimit_keepsTooManyRowsCode() throws Exception {
        when(nabehService.ask(any(AskRequest.class), any(CallerScope.class), any(), any(), any()))
                .thenThrow(new ResultTooLargeException("Result set exceeded byte limit of 1024 bytes", 2048, 1024));

        mockMvc.perform(post("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON).content("""
                {"question": "Show customer 1"}
                """)).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("TOO_MANY_ROWS"))
                .andExpect(jsonPath("$.title").value("TOO_MANY_ROWS"))
                .andExpect(jsonPath("$.message").value("The query produced more rows than permitted"));
    }

    @Test
    void ask_mutativeIntent_returnsReadOnlyMessage() throws Exception {
        when(nabehService.ask(any(AskRequest.class), any(CallerScope.class), any(), any(), any()))
                .thenThrow(new QuestionRejectedException(QuestionRejectedException.MUTATIVE_INTENT_MESSAGE,
                        QuestionRejectedException.MUTATIVE_INTENT));

        mockMvc.perform(post("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON).content("""
                {"question": "delete Ahmed Hassan from customers"}
                """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MUTATIVE_INTENT"))
                .andExpect(jsonPath("$.message").value(QuestionRejectedException.MUTATIVE_INTENT_MESSAGE));
    }

    @Test
    void ask_questionTooLong_keepsLengthMessage() throws Exception {
        when(nabehService.ask(any(AskRequest.class), any(CallerScope.class), any(), any(), any()))
                .thenThrow(new QuestionRejectedException("too long", 80, 20));

        mockMvc.perform(post("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON).content("""
                {"question": "show customers"}
                """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("QUESTION_REJECTED"))
                .andExpect(jsonPath("$.message").value("The question exceeds the maximum permitted length"));
    }

    @Test
    void ask_invalidSql_returns422WithProblemDetail() throws Exception {
        when(nabehService.ask(any(AskRequest.class), any(CallerScope.class), any(), any(), any()))
                .thenThrow(new InvalidSqlException("Table 'unknown' not found in schema", "SELECT * FROM unknown"));

        mockMvc.perform(post("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON).content("""
                {"question": "Show unknown"}
                """)).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("INVALID_SQL"))
                .andExpect(jsonPath("$.title").value("INVALID_SQL"))
                .andExpect(jsonPath("$.message").value("The generated SQL could not be executed"));
    }

    @Test
    void schema_filtersOutDeniedColumnsAndIncludesGlossary() throws Exception {
        mockMvc.perform(get("/nabeh/api/schema")).andExpect(status().isOk())
                .andExpect(jsonPath("$.catalog").value("demo")).andExpect(jsonPath("$.dialect").value("h2"))
                .andExpect(jsonPath("$.tables[0].name").value("customers"))
                .andExpect(jsonPath("$.tables[0].columns.length()").value(2))
                .andExpect(jsonPath("$.tables[0].columns[0].name").value("id"))
                .andExpect(jsonPath("$.tables[0].columns[1].name").value("name"))
                .andExpect(jsonPath("$.verifiedQueries[0].question").value("Show all customers"))
                .andExpect(jsonPath("$.businessTerms[0].term").value("vip"));
    }

    @Test
    void stream_emitsSseStagesAndResult() throws Exception {
        QueryResult queryResult = new QueryResult("SELECT id FROM customers", null, "Done", "en",
                List.of(new ColumnMeta("id", "integer", 10, false)), List.of(Map.of("id", 1)), 1,
                Map.of(Stage.EXECUTE, 10L), List.of());

        doAnswer(invocation -> {
            Consumer<StageEvent> listener = invocation.getArgument(2);
            listener.accept(new StageEvent(Stage.PLAN, StageEventType.STARTED, "Planning...", null, null));
            listener.accept(new StageEvent(Stage.PLAN, StageEventType.COMPLETED, "Plan complete", null, null));
            return queryResult;
        }).when(nabehService).ask(any(AskRequest.class), any(CallerScope.class), any(), any(), any());

        MvcResult mvcResult = mockMvc
                .perform(post("/nabeh/api/ask/stream").contentType(MediaType.APPLICATION_JSON).content("""
                        {"question": "Stream customer 1"}
                        """)).andExpect(request().asyncStarted()).andReturn();

        mockMvc.perform(asyncDispatch(mvcResult)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM));

        String content = mvcResult.getResponse().getContentAsString();
        assertThat(content).contains("event:stage");
        assertThat(content).contains("Planning...");
        assertThat(content).contains("event:result");
        assertThat(content).contains("SELECT id FROM customers");
    }

    @Test
    void stream_whenServiceThrowsNabehException_emitsErrorSseEvent() throws Exception {
        when(nabehService.ask(any(AskRequest.class), any(CallerScope.class), any(), any(), any()))
                .thenThrow(new GuardRejectedException("Security validation failed", "SELECT secret",
                        List.of(new SqlViolation("DENIED", "Access denied", "secret"))));

        MvcResult mvcResult = mockMvc
                .perform(post("/nabeh/api/ask/stream").contentType(MediaType.APPLICATION_JSON).content("""
                        {"question": "Stream forbidden"}
                        """)).andExpect(request().asyncStarted()).andReturn();

        mockMvc.perform(asyncDispatch(mvcResult)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM));

        String content = mvcResult.getResponse().getContentAsString();
        assertThat(content).contains("event:error");
        assertThat(content).contains("GUARD_REJECTED");
        assertThat(content).contains("The generated query violated security policies");
        assertThat(content).doesNotContain("SELECT secret");
    }

    @Test
    void stream_whenQuestionIsMutative_emitsReadOnlyError() throws Exception {
        when(nabehService.ask(any(AskRequest.class), any(CallerScope.class), any(), any(), any()))
                .thenThrow(new QuestionRejectedException(QuestionRejectedException.MUTATIVE_INTENT_MESSAGE,
                        QuestionRejectedException.MUTATIVE_INTENT));

        MvcResult mvcResult = mockMvc
                .perform(post("/nabeh/api/ask/stream").contentType(MediaType.APPLICATION_JSON).content("""
                        {"question": "delete Ahmed Hassan from customers"}
                        """)).andExpect(request().asyncStarted()).andReturn();

        mockMvc.perform(asyncDispatch(mvcResult)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM));

        String body = mvcResult.getResponse().getContentAsString();
        assertThat(body).contains("event:error");
        assertThat(body).contains("MUTATIVE_INTENT");
        assertThat(body).contains("read-only queries");
        assertThat(body).doesNotContain("maximum permitted length");
    }

    @Test
    void stream_byteLimit_keepsTooManyRowsCode() throws Exception {
        when(nabehService.ask(any(AskRequest.class), any(CallerScope.class), any(), any(), any()))
                .thenThrow(new ResultTooLargeException("Result set exceeded byte limit of 1024 bytes", 2048, 1024));

        MvcResult mvcResult = mockMvc
                .perform(post("/nabeh/api/ask/stream").contentType(MediaType.APPLICATION_JSON).content("""
                        {"question": "Stream oversized"}
                        """)).andExpect(request().asyncStarted()).andReturn();

        mockMvc.perform(asyncDispatch(mvcResult)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM));

        String content = mvcResult.getResponse().getContentAsString();
        assertThat(content).contains("event:error");
        assertThat(content).contains("TOO_MANY_ROWS");
        assertThat(content).doesNotContain("RESULT_TOO_LARGE");
    }

    @Test
    void stream_whenServiceThrowsGenericException_emitsInternalErrorSseEvent() throws Exception {
        when(nabehService.ask(any(AskRequest.class), any(CallerScope.class), any(), any(), any()))
                .thenThrow(new IllegalStateException("Unexpected crash"));

        MvcResult mvcResult = mockMvc
                .perform(post("/nabeh/api/ask/stream").contentType(MediaType.APPLICATION_JSON).content("""
                        {"question": "Stream crash"}
                        """)).andExpect(request().asyncStarted()).andReturn();

        mockMvc.perform(asyncDispatch(mvcResult)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM));

        String content = mvcResult.getResponse().getContentAsString();
        assertThat(content).contains("event:error");
        assertThat(content).contains("INTERNAL_ERROR");
        assertThat(content).contains("An unexpected error occurred");
        assertThat(content).doesNotContain("Unexpected crash");
    }

    @Test
    void submitFeedback_savesPositiveFeedbackWithActor() throws Exception {
        mockMvc.perform(post("/nabeh/api/feedback").contentType(MediaType.APPLICATION_JSON).content("""
                {
                  "question": "What is revenue?",
                  "sql": "SELECT SUM(total) FROM orders",
                  "rating": "POSITIVE",
                  "userComment": "Great job"
                }
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("recorded"))
                .andExpect(jsonPath("$.rating").value("POSITIVE"));

        assertThat(feedbackRepository.count()).isEqualTo(1);
        FeedbackEntry entry = feedbackRepository.findAll().get(0);
        assertThat(entry.question()).isEqualTo("What is revenue?");
        assertThat(entry.actorId()).isEqualTo("anonymous");
    }

    @Test
    void negativeFeedback_evictsTheCachedSql() throws Exception {
        AtomicReference<String> evicted = new AtomicReference<>();
        MockMvc evictionMvc = feedbackMvc((scope, question, sql) -> evicted.set(question + "|" + sql));

        evictionMvc.perform(post("/nabeh/api/feedback").contentType(MediaType.APPLICATION_JSON).content("""
                {
                  "question": "What is revenue?",
                  "sql": "SELECT SUM(total) FROM orders",
                  "rating": "NEGATIVE"
                }
                """)).andExpect(status().isOk());

        assertThat(evicted).hasValue("What is revenue?|SELECT SUM(total) FROM orders");
    }

    @Test
    void positiveFeedback_doesNotEvictTheCachedSql() throws Exception {
        AtomicInteger evictions = new AtomicInteger();
        MockMvc evictionMvc = feedbackMvc((scope, question, sql) -> evictions.incrementAndGet());

        evictionMvc.perform(post("/nabeh/api/feedback").contentType(MediaType.APPLICATION_JSON).content("""
                {
                  "question": "What is revenue?",
                  "sql": "SELECT SUM(total) FROM orders",
                  "rating": "POSITIVE"
                }
                """)).andExpect(status().isOk());

        assertThat(evictions).hasValue(0);
    }

    private MockMvc feedbackMvc(CachedSqlEviction eviction) {
        NabehChatController controller = new NabehChatController(nabehService, semanticModel, feedbackRepository,
                conversationMemory, new DefaultNabehCallerResolver(true), null, eviction, null);
        return MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new NabehChatControllerAdvice()).build();
    }

    @Test
    void submitFeedback_rejectsInvalidRating() throws Exception {
        mockMvc.perform(post("/nabeh/api/feedback").contentType(MediaType.APPLICATION_JSON).content("""
                {
                  "question": "What is revenue?",
                  "sql": "SELECT SUM(total) FROM orders",
                  "rating": "AWESOME"
                }
                """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value("error"));
    }

    @Test
    void listFeedback_isRemoved_returnsMethodNotAllowedOrNotFound() throws Exception {
        mockMvc.perform(get("/nabeh/api/feedback")).andExpect(status().isMethodNotAllowed());
    }

    @Test
    void clearMemory_clearsSessionHistory() throws Exception {
        String key = CallerKeys.conversation(CallerScope.ANONYMOUS, "session-1");
        conversationMemory.addTurn(key, new ConversationTurn("Show orders", "SELECT * FROM orders", "explanation",
                "answer", System.currentTimeMillis()));
        assertThat(conversationMemory.getHistory(key)).hasSize(1);

        mockMvc.perform(delete("/nabeh/api/memory/session-1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("cleared"))
                .andExpect(jsonPath("$.conversationId").value("session-1"));

        assertThat(conversationMemory.getHistory(key)).isEmpty();
    }

    @Test
    void unauthenticatedCall_whenAnonymousNotAllowed_returns401() throws Exception {
        NabehChatController authController = new NabehChatController(nabehService, semanticModel, feedbackRepository,
                conversationMemory, new DefaultNabehCallerResolver(false), null);
        MockMvc secureMvc = MockMvcBuilders.standaloneSetup(authController)
                .setControllerAdvice(new NabehChatControllerAdvice()).build();

        secureMvc.perform(post("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON).content("""
                {"question": "Show customer 1"}
                """)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.title").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").value("Authentication is required to access this resource"));
    }
}
