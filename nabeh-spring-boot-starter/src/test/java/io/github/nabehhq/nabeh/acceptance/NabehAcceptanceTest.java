package io.github.nabehhq.nabeh.acceptance;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.client.RestClient;

import io.github.nabehhq.nabeh.api.CallerKeys;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.SqlRunRequest;
import io.github.nabehhq.nabeh.api.SqlRunResult;
import io.github.nabehhq.nabeh.api.SqlRunnerService;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.feedback.FeedbackRating;
import io.github.nabehhq.nabeh.core.feedback.NabehFeedbackRepository;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import io.github.nabehhq.nabeh.web.NabehChatController;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * High-level acceptance tests for {@code nabeh-spring-boot-starter}.
 * <p>
 * Consolidated into 4 isolated Spring contexts (Core, ConcurrencyCap, SlowMode, Disabled) so tests run quickly while
 * exercising the full Spring Boot auto-configuration, HTTP/SSE endpoints, Actuator, feedback, memory, and JDBC
 * execution against seeded H2 databases without external LLM or API keys.
 */
class NabehAcceptanceTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration(excludeName = { "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration",
            "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration",
            "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
            "org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration",
            "org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration" })
    public static class TestApplication {
    }

    static final String CORE_H2_URL = "jdbc:h2:mem:acceptance_core;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE";
    static final String CONCURRENCY_H2_URL = "jdbc:h2:mem:acceptance_concurrency;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE";
    static final String SLOW_H2_URL = "jdbc:h2:mem:acceptance_slow;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE";
    static final String DISABLED_H2_URL = "jdbc:h2:mem:acceptance_disabled;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE";

    static void doSeed(String h2Url) throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(h2Url);
        ds.setUser("sa");
        ds.setPassword("");
        try (Connection conn = ds.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute("DROP ALL OBJECTS");
            stmt.execute("""
                    CREATE TABLE orders (
                      order_id      INT PRIMARY KEY,
                      status        VARCHAR(20),
                      total_amount  DECIMAL(10,2),
                      shipping_city VARCHAR(50)
                    )""");
            stmt.execute("INSERT INTO orders VALUES (1, 'PAID',   150.00, 'Cairo')");
            stmt.execute("INSERT INTO orders VALUES (2, 'PAID',   250.00, 'Alexandria')");
            stmt.execute("INSERT INTO orders VALUES (3, 'NEW',     50.00, 'Cairo')");
        }
    }

    // =========================================================================
    // Configuration classes
    // =========================================================================

    @Configuration(proxyBeanMethods = false)
    static class MutableChatModelCfg {

        static final AtomicReference<Function<Prompt, ChatResponse>> HANDLER = new AtomicReference<>(
                prompt -> response("SELECT 1"));

        static void reset() {
            HANDLER.set(prompt -> response("SELECT 1"));
        }

        @Bean
        @Primary
        ChatModel chatModel() {
            return prompt -> HANDLER.get().apply(prompt);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ConcurrencyCapCfg {

        static final AtomicBoolean FIRST_REQUEST = new AtomicBoolean(true);
        static final AtomicReference<CountDownLatch> FIRST_ENTERED = new AtomicReference<>(new CountDownLatch(1));
        static final AtomicReference<CountDownLatch> RELEASE_FIRST = new AtomicReference<>(new CountDownLatch(1));

        static void reset() {
            FIRST_REQUEST.set(true);
            FIRST_ENTERED.set(new CountDownLatch(1));
            RELEASE_FIRST.set(new CountDownLatch(1));
        }

        @Bean
        @Primary
        ChatModel chatModel() {
            return prompt -> {
                if (FIRST_REQUEST.compareAndSet(true, false)) {
                    FIRST_ENTERED.get().countDown();
                    try {
                        RELEASE_FIRST.get().await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
                return response("""
                        ```json
                        {"sql":"SELECT order_id FROM orders","explanation":"ok"}
                        ```""");
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class SlowModeCfg {

        static final AtomicInteger CALL_COUNT = new AtomicInteger();

        @Bean
        @Primary
        ChatModel chatModel() {
            return prompt -> {
                CALL_COUNT.incrementAndGet();
                String msg = lastUserMsg(prompt);
                if (msg.contains("Normalize")) {
                    return response("Show paid orders in Cairo");
                }
                return response(
                        """
                                ```json
                                {
                                  "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID' AND shipping_city = 'Cairo'",
                                  "explanation": "Paid orders in Cairo"
                                }
                                ```""");
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class DisabledCfg {

        @Bean
        @Primary
        ChatModel chatModel() {
            return prompt -> response("SELECT 1");
        }
    }

    // =========================================================================
    // Core context: Scenarios 1, 2, 3, 4, 5, 9, 10, 11, 12, 13, 14
    // =========================================================================

    @Nested
    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, classes = { TestApplication.class,
            MutableChatModelCfg.class })
    @TestPropertySource(properties = { "nabeh.datasource.url=" + CORE_H2_URL, "nabeh.datasource.username=sa",
            "nabeh.datasource.password=", "nabeh.semantic.files=classpath:acceptance-semantic.yaml",
            "nabeh.security.allow-anonymous=true", "nabeh.answer.enabled=true", "nabeh.query.max-repair-attempts=3",
            "nabeh.query.explain-check-enabled=false", "nabeh.cache.enabled=false", "nabeh.memory.enabled=true",
            "nabeh.feedback.enabled=true", "nabeh.run-sql.enabled=true", "nabeh.run-sql.max-rows=100",
            "nabeh.query.max-concurrent-queries=10", "management.endpoints.web.exposure.include=health",
            "management.endpoint.health.show-details=always", "management.health.redis.enabled=false" })
    class CoreAcceptanceTest {

        @LocalServerPort
        int port;

        @Autowired
        NabehService nabehService;

        @Autowired
        NabehFeedbackRepository feedbackRepository;

        @Autowired
        NabehConversationMemory conversationMemory;

        RestClient client;
        RestClient clientAny;

        @BeforeAll
        static void initDb() throws Exception {
            doSeed(CORE_H2_URL);
        }

        @BeforeEach
        void setUp() throws Exception {
            doSeed(CORE_H2_URL);
            MutableChatModelCfg.reset();
            conversationMemory.clear(CallerKeys.conversation(CallerScope.ANONYMOUS, "test-conv-123"));
            client = RestClient.create("http://localhost:" + port);
            clientAny = RestClient.builder().baseUrl("http://localhost:" + port)
                    .defaultStatusHandler(status -> true, (req, res) -> {
                    }).build();
        }

        private SqlRunnerService runnerService() {
            return (SqlRunnerService) nabehService;
        }

        // Scenario 1 – English question full pipeline (REST endpoint)
        @Test
        @SuppressWarnings("unchecked")
        void ask_englishQuestion_returnsSqlRowsAnswerAndStageTimings() {
            MutableChatModelCfg.HANDLER.set(prompt -> {
                if (lastUserMsg(prompt).contains("Summarize")) {
                    return response("There is 1 paid order in Cairo for 150.00 EGP.");
                }
                return response(
                        """
                                ```json
                                {
                                  "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID' AND shipping_city = 'Cairo'",
                                  "explanation": "Paid orders in Cairo"
                                }
                                ```""");
            });

            ResponseEntity<Map> resp = client.post().uri("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON)
                    .body("{\"question\": \"Show paid orders in Cairo\"}").retrieve().toEntity(Map.class);

            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
            Map<String, Object> body = (Map<String, Object>) resp.getBody();
            assertThat(body.get("sql")).asString().containsIgnoringCase("SELECT").containsIgnoringCase("orders");
            assertThat(body.get("rowCount")).isEqualTo(1);
            assertThat(body.get("answer")).asString().contains("150.00");
            assertThat(body.get("language")).isEqualTo("en");
            assertThat((List<?>) body.get("warnings")).isEmpty();

            Map<?, ?> timings = (Map<?, ?>) body.get("stageTimings");
            assertThat(timings).isNotNull();
            assertThat((Map<String, ?>) timings).containsKeys("GENERATE", "VALIDATE", "EXECUTE");
        }

        // Scenario 2 – Arabic question full pipeline
        @Test
        @SuppressWarnings("unchecked")
        void ask_arabicQuestion_returnsArabicAnswer() {
            MutableChatModelCfg.HANDLER.set(prompt -> {
                if (lastUserMsg(prompt).contains("Summarize")) {
                    return response("يوجد طلبان مدفوعان.");
                }
                return response("""
                        ```json
                        {
                          "sql": "SELECT order_id, total_amount, shipping_city FROM orders WHERE status = 'PAID'",
                          "explanation": "طلبات مدفوعة"
                        }
                        ```""");
            });

            ResponseEntity<Map> resp = client.post().uri("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON)
                    .body("{\"question\": \"ما هي الطلبات المدفوعة؟\"}").retrieve().toEntity(Map.class);

            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
            Map<?, ?> body = (Map<?, ?>) resp.getBody();
            assertThat(body.get("language")).isEqualTo("ar");
            assertThat(body.get("rowCount")).isEqualTo(2);
            assertThat(body.get("answer")).asString().contains("يوجد طلبان مدفوعان");
        }

        // Scenario 3 – Schema endpoint returns sanitized model (denyColumns hidden)
        @Test
        @SuppressWarnings("unchecked")
        void schema_excludesDeniedColumnsAndExposesVerifiedQueries() {
            ResponseEntity<Map> resp = client.get().uri("/nabeh/api/schema").retrieve().toEntity(Map.class);

            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
            Map<?, ?> body = (Map<?, ?>) resp.getBody();
            assertThat(body.get("catalog")).isEqualTo("test_retail");

            List<Map<String, Object>> tables = (List<Map<String, Object>>) body.get("tables");
            assertThat(tables).hasSize(1);
            Map<String, Object> table = tables.get(0);
            assertThat(table.get("name")).isEqualTo("orders");

            List<Map<String, Object>> columns = (List<Map<String, Object>>) table.get("columns");
            List<Object> colNames = columns.stream().map(c -> c.get("name")).toList();
            assertThat(colNames).contains("order_id", "status", "total_amount").doesNotContain("internal_token");

            assertThat((List<?>) body.get("verifiedQueries")).isNotEmpty();
            assertThat((List<?>) body.get("businessTerms")).isNotEmpty();
        }

        // Scenario 4 – Self-repair loop (guard violation -> repair -> success)
        @Test
        @SuppressWarnings("unchecked")
        void ask_firstCallGuardViolation_repairSucceeds() {
            AtomicInteger sqlCalls = new AtomicInteger();
            MutableChatModelCfg.HANDLER.set(prompt -> {
                if (lastUserMsg(prompt).contains("Summarize")) {
                    return response("All 3 orders returned.");
                }
                if (sqlCalls.incrementAndGet() == 1) {
                    return response("```sql\nSELECT * FROM forbidden_table\n```");
                }
                return response("""
                        ```json
                        {
                          "sql": "SELECT order_id, status, total_amount FROM orders",
                          "explanation": "All orders repaired"
                        }
                        ```""");
            });

            ResponseEntity<Map> resp = client.post().uri("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON)
                    .body("{\"question\": \"Show all orders\"}").retrieve().toEntity(Map.class);

            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(sqlCalls.get()).isEqualTo(2);
            Map<?, ?> body = (Map<?, ?>) resp.getBody();
            assertThat(body.get("rowCount")).isEqualTo(3);
            assertThat(body.get("sql")).asString().containsIgnoringCase("orders")
                    .doesNotContainIgnoringCase("forbidden_table");
        }

        // Scenario 5 – JDBC repair bridge (DB syntax error -> repair -> success)
        @Test
        @SuppressWarnings("unchecked")
        void ask_dbSyntaxError_repairBridgeProducesValidResult() {
            AtomicInteger sqlCalls = new AtomicInteger();
            MutableChatModelCfg.HANDLER.set(prompt -> {
                if (lastUserMsg(prompt).contains("Summarize")) {
                    return response("All 3 orders returned.");
                }
                if (sqlCalls.incrementAndGet() == 1) {
                    return response("""
                            ```json
                            {
                              "sql": "SELECT order_id, non_existent_column FROM orders",
                              "explanation": "Bad column"
                            }
                            ```""");
                }
                return response("""
                        ```json
                        {
                          "sql": "SELECT order_id, status, total_amount FROM orders",
                          "explanation": "Corrected"
                        }
                        ```""");
            });

            ResponseEntity<Map> resp = client.post().uri("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON)
                    .body("{\"question\": \"Show all orders\"}").retrieve().toEntity(Map.class);

            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(sqlCalls.get()).isEqualTo(2);
            Map<?, ?> body = (Map<?, ?>) resp.getBody();
            assertThat(body.get("rowCount")).isEqualTo(3);
            assertThat(body.get("sql")).asString().containsIgnoringCase("orders")
                    .doesNotContainIgnoringCase("non_existent_column");
        }

        // Scenario 9 – Guard rejection returns HTTP 422 with GUARD_REJECTED code
        @Test
        @SuppressWarnings("unchecked")
        void ask_llmReturnsDmlStatement_guardRejectsAndReturns422() {
            MutableChatModelCfg.HANDLER.set(prompt -> response("""
                    ```json
                    {
                      "sql": "DELETE FROM orders",
                      "explanation": "Deletes all orders"
                    }
                    ```"""));

            ResponseEntity<Map> resp = clientAny.post().uri("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON)
                    .body("{\"question\": \"Show all orders\"}").retrieve().toEntity(Map.class);

            assertThat(resp.getStatusCode().value()).isEqualTo(422);
            assertThat(((Map<?, ?>) resp.getBody()).get("code")).isEqualTo("GUARD_REJECTED");
        }

        // Scenario 10 – SSE stream contract (stage + result events)
        @Test
        void stream_emitsStageEventsFollowedByResultEvent() {
            MutableChatModelCfg.HANDLER.set(prompt -> {
                if (lastUserMsg(prompt).contains("Summarize")) {
                    return response("All 3 orders returned.");
                }
                return response("""
                        ```json
                        {
                          "sql": "SELECT order_id, status FROM orders",
                          "explanation": "All orders"
                        }
                        ```""");
            });

            String body = client.post().uri("/nabeh/api/ask/stream").contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.TEXT_EVENT_STREAM).body("{\"question\": \"Show all orders\"}").retrieve()
                    .body(String.class);

            assertThat(body).isNotBlank();
            int stageIdx = body.indexOf("event:stage");
            int resultIdx = body.indexOf("event:result");
            assertThat(stageIdx).isNotNegative();
            assertThat(resultIdx).isGreaterThan(stageIdx);
            assertThat(body).containsIgnoringCase("orders");
        }

        // Scenario 11 – Feedback endpoint records rating
        @Test
        @SuppressWarnings("unchecked")
        void feedback_positiveFeedback_returns200AndPersistsEntry() {
            long beforeCount = feedbackRepository.count();

            ResponseEntity<Map> resp = client.post().uri("/nabeh/api/feedback").contentType(MediaType.APPLICATION_JSON)
                    .body("""
                            {
                              "question": "Show paid orders",
                              "sql":      "SELECT * FROM orders WHERE status = 'PAID'",
                              "rating":   "POSITIVE",
                              "userComment": "Perfect"
                            }""").retrieve().toEntity(Map.class);

            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(((Map<?, ?>) resp.getBody()).get("status")).isEqualTo("recorded");
            assertThat(((Map<?, ?>) resp.getBody()).get("rating")).isEqualTo("POSITIVE");
            assertThat(feedbackRepository.count()).isEqualTo(beforeCount + 1);
            assertThat(feedbackRepository.findAll(10)).anyMatch(e -> "Show paid orders".equals(e.question())
                    && e.rating() == FeedbackRating.POSITIVE && "Perfect".equals(e.comment()));
        }

        @Test
        @SuppressWarnings("unchecked")
        void feedback_invalidRating_returns400() {
            ResponseEntity<Map> resp = clientAny.post().uri("/nabeh/api/feedback")
                    .contentType(MediaType.APPLICATION_JSON).body("""
                            {
                              "question": "Show paid orders",
                              "sql":      "SELECT * FROM orders WHERE status = 'PAID'",
                              "rating":   "AMAZING"
                            }""").retrieve().toEntity(Map.class);

            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        }

        // Scenario 12 – Actuator health endpoint reflects Nabeh as UP
        @Test
        @SuppressWarnings("unchecked")
        void actuator_health_nabehIndicatorIsUp() {
            ResponseEntity<Map> resp = client.get().uri("/actuator/health").retrieve().toEntity(Map.class);

            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
            Map<String, Object> components = (Map<String, Object>) ((Map<?, ?>) resp.getBody()).get("components");
            assertThat(components).containsKey("nabeh");
            Map<?, ?> nabeh = (Map<?, ?>) components.get("nabeh");
            assertThat(nabeh.get("status")).isEqualTo("UP");
        }

        // Scenario 13 – Memory clear endpoint removes session history
        @Test
        @SuppressWarnings("unchecked")
        void clearMemory_removesPopulatedConversationHistory() {
            MutableChatModelCfg.HANDLER.set(prompt -> {
                if (lastUserMsg(prompt).contains("Summarize")) {
                    return response("All 3 orders returned.");
                }
                return response("""
                        ```json
                        {
                          "sql": "SELECT order_id, status FROM orders",
                          "explanation": "All orders"
                        }
                        ```""");
            });

            client.post().uri("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON)
                    .body("{\"question\": \"Show all orders\", \"conversationId\": \"test-conv-123\"}").retrieve()
                    .toEntity(Map.class);

            String convKey = CallerKeys.conversation(CallerScope.ANONYMOUS, "test-conv-123");
            assertThat(conversationMemory.getHistory(convKey)).isNotEmpty();

            ResponseEntity<Map> resp = client.delete().uri("/nabeh/api/memory/test-conv-123").retrieve()
                    .toEntity(Map.class);

            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(((Map<?, ?>) resp.getBody()).get("status")).isEqualTo("cleared");
            assertThat(((Map<?, ?>) resp.getBody()).get("conversationId")).isEqualTo("test-conv-123");
            assertThat(conversationMemory.getHistory(convKey)).isEmpty();
        }

        // Scenario 14 – Run-SQL service contract validates and executes caller SQL
        @Test
        void runSql_validSelectQuery_returnsRows() {
            SqlRunResult result = runnerService().runSql("SELECT order_id, status FROM orders WHERE status = 'PAID'");

            assertThat(result.rowCount()).isEqualTo(2);
            assertThat(result.dryRun()).isFalse();
            assertThat(result.rows()).hasSize(2);
        }

        @Test
        void runSql_dmlStatement_guardRejects() {
            assertThatThrownBy(() -> runnerService().runSql("DELETE FROM orders")).isInstanceOf(NabehException.class)
                    .hasFieldOrPropertyWithValue("errorCode", "GUARD_REJECTED");
        }

        @Test
        void runSql_dryRun_returnsEmptyRows() {
            SqlRunResult result = runnerService().runSql(new SqlRunRequest("SELECT order_id FROM orders", true),
                    CallerScope.HOST, event -> {
                    }, QueryCancellation.noop());

            assertThat(result.dryRun()).isTrue();
            assertThat(result.rows()).isEmpty();
        }
    }

    // =========================================================================
    // Scenario 6 – Concurrency cap returns HTTP 429
    // =========================================================================

    @Nested
    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, classes = { TestApplication.class,
            ConcurrencyCapCfg.class })
    @TestPropertySource(properties = { "nabeh.datasource.url=" + CONCURRENCY_H2_URL, "nabeh.datasource.username=sa",
            "nabeh.datasource.password=", "nabeh.semantic.files=classpath:acceptance-semantic.yaml",
            "nabeh.security.allow-anonymous=true", "nabeh.answer.enabled=false", "nabeh.query.max-concurrent-queries=1",
            "nabeh.query.explain-check-enabled=false", "nabeh.cache.enabled=false", "nabeh.memory.enabled=false",
            "nabeh.feedback.enabled=false" })
    class ConcurrencyCapTest {

        @LocalServerPort
        int port;
        RestClient client;

        @BeforeEach
        void initClient() throws Exception {
            doSeed(CONCURRENCY_H2_URL);
            ConcurrencyCapCfg.reset();
            client = RestClient.builder().baseUrl("http://localhost:" + port)
                    .defaultStatusHandler(status -> true, (req, res) -> {
                    }).build();
        }

        @Test
        @SuppressWarnings("unchecked")
        void ask_concurrentRequestsAboveCap_secondRequestReturns429AndFirstSucceeds() throws Exception {
            String reqBody = "{\"question\": \"Show all orders\"}";

            ExecutorService exec = Executors.newSingleThreadExecutor();
            try {
                Future<ResponseEntity<Map>> firstFuture = exec.submit(() -> client.post().uri("/nabeh/api/ask")
                        .contentType(MediaType.APPLICATION_JSON).body(reqBody).retrieve().toEntity(Map.class));

                assertThat(ConcurrencyCapCfg.FIRST_ENTERED.get().await(5, TimeUnit.SECONDS)).isTrue();

                ResponseEntity<Map> secondResp;
                try {
                    secondResp = client.post().uri("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON)
                            .body(reqBody).retrieve().toEntity(Map.class);
                } finally {
                    ConcurrencyCapCfg.RELEASE_FIRST.get().countDown();
                }

                assertThat(secondResp.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                assertThat(secondResp.getBody().get("code")).isEqualTo("TOO_MANY_CONCURRENT_QUERIES");

                ResponseEntity<Map> firstResp = firstFuture.get(5, TimeUnit.SECONDS);
                assertThat(firstResp.getStatusCode()).isEqualTo(HttpStatus.OK);
            } finally {
                ConcurrencyCapCfg.RELEASE_FIRST.get().countDown();
                exec.shutdownNow();
            }
        }
    }

    // =========================================================================
    // Scenario 8 – Fast-mode disabled (INTERPRET stage fires)
    // =========================================================================

    @Nested
    @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, classes = { TestApplication.class, SlowModeCfg.class })
    @TestPropertySource(properties = { "nabeh.datasource.url=" + SLOW_H2_URL, "nabeh.datasource.username=sa",
            "nabeh.datasource.password=", "nabeh.semantic.files=classpath:acceptance-semantic.yaml",
            "nabeh.security.allow-anonymous=true", "nabeh.pipeline.fast-mode=false", "nabeh.answer.enabled=false",
            "nabeh.query.explain-check-enabled=false", "nabeh.cache.enabled=false", "nabeh.memory.enabled=false",
            "nabeh.feedback.enabled=false" })
    class SlowModeTest {

        @LocalServerPort
        int port;
        RestClient client;

        @BeforeEach
        void initClient() throws Exception {
            doSeed(SLOW_H2_URL);
            SlowModeCfg.CALL_COUNT.set(0);
            client = RestClient.create("http://localhost:" + port);
        }

        @Test
        @SuppressWarnings("unchecked")
        void ask_withFastModeDisabled_interpretationStageInvoked() {
            ResponseEntity<Map> resp = client.post().uri("/nabeh/api/ask").contentType(MediaType.APPLICATION_JSON)
                    .body("{\"question\": \"طلبات مدفوعة بالقاهرة\"}").retrieve().toEntity(Map.class);

            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
            Map<?, ?> body = (Map<?, ?>) resp.getBody();
            assertThat((Integer) body.get("rowCount")).isGreaterThanOrEqualTo(1);
            assertThat(body.get("sql")).asString().containsIgnoringCase("orders");
            assertThat(SlowModeCfg.CALL_COUNT.get()).isEqualTo(2);
            assertThat((Map<String, ?>) body.get("stageTimings")).containsKey("INTERPRET");
        }
    }

    // =========================================================================
    // Scenario 7 – nabeh.enabled=false disables all beans
    // =========================================================================

    @Nested
    @SpringBootTest(webEnvironment = WebEnvironment.NONE, classes = { TestApplication.class, DisabledCfg.class })
    @TestPropertySource(properties = { "nabeh.enabled=false", "nabeh.datasource.url=" + DISABLED_H2_URL,
            "nabeh.semantic.files=classpath:acceptance-semantic.yaml" })
    class DisabledStarterTest {

        @Autowired
        ApplicationContext context;

        @Test
        void whenDisabled_nabehBeansAreAbsent() {
            assertThat(context.getBeansOfType(NabehService.class)).isEmpty();
            assertThat(context.getBeansOfType(NabehChatController.class)).isEmpty();
            assertThat(context.getBeansOfType(ReadOnlyQueryExecutor.class)).isEmpty();
        }
    }

    // =========================================================================
    // Shared helpers
    // =========================================================================

    private static String lastUserMsg(Prompt prompt) {
        var msgs = prompt.getInstructions();
        for (int i = msgs.size() - 1; i >= 0; i--) {
            var msg = msgs.get(i);
            if (msg instanceof UserMessage um) {
                return um.getText();
            }
        }
        return "";
    }

    private static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }
}
