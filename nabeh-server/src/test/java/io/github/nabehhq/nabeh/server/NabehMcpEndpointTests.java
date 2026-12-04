package io.github.nabehhq.nabeh.server;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.ColumnMeta;
import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies that the runnable server wires the nabeh-mcp surface onto its streamable HTTP endpoint: Basic auth is
 * required, and an authenticated client sees the five tools the module registers.
 */
@SpringBootTest
@TestPropertySource(properties = { "nabeh.enabled=false", "nabeh.report.enabled=false", "nabeh.mcp.enabled=true",
        "nabeh.run-sql.enabled=true", "nabeh.security.auth.local.users[0].username=alice",
        "nabeh.security.auth.local.users[0].password={noop}secret",
        "nabeh.security.auth.local.users[0].roles=NABEH_USER", "nabeh.security.auth.local.users[1].username=service",
        "nabeh.security.auth.local.users[1].password={noop}secret",
        "nabeh.security.auth.local.users[1].roles=NABEH_MCP,NABEH_MCP_ASK,NABEH_MCP_SCHEMA",
        "spring.autoconfigure.exclude=io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,"
                + "org.springframework.boot.data.jdbc.autoconfigure.DataJdbcAutoConfiguration,"
                + "org.springframework.boot.liquibase.autoconfigure.LiquibaseAutoConfiguration,"
                + "org.springframework.boot.health.autoconfigure.contributor.DataSourceHealthContributorAutoConfiguration" })
class NabehMcpEndpointTests {

    private static final String INITIALIZE = """
            {"jsonrpc":"2.0","id":1,"method":"initialize","params":{
              "protocolVersion":"2025-03-26","capabilities":{},
              "clientInfo":{"name":"server-test","version":"1"}}}
            """;

    private static final String INITIALIZED = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";

    private static final String LIST_TOOLS = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}";

    @Autowired
    private WebApplicationContext context;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity())
                .build();
    }

    @Test
    void toolsListRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM).content(INITIALIZE))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", Matchers.containsString("Basic")));
    }

    @Test
    void authenticatedClientSeesTheFiveTools() throws Exception {
        String session = openSession("alice", "secret");

        String body = requestAs("alice", "secret", session, LIST_TOOLS);
        assertThat(body).contains("ask").contains("explain-schema").contains("get-schema").contains("search-schema")
                .contains("run-sql");
    }

    @Test
    void toolCallsRequireThePerToolAuthority() throws Exception {
        String schemaCall = toolCall("get-schema", "{}");

        String aliceSession = openSession("alice", "secret");
        String denied = requestAs("alice", "secret", aliceSession, schemaCall);
        assertThat(denied).contains("FORBIDDEN");

        // NABEH_MCP opens /mcp; NABEH_MCP_SCHEMA admits the schema tool.
        String serviceSession = openSession("service", "secret");
        String allowed = requestAs("service", "secret", serviceSession, schemaCall);
        assertThat(allowed).contains("schemaVersion").doesNotContain("FORBIDDEN");
    }

    @Test
    void toolResultsPassTheirGeneratedOutputSchema() throws Exception {
        String session = openSession("service", "secret");

        // Index mode leaves the detail fields null; detail mode leaves tables null.
        // Nulls must be omitted or Spring AI's generated schema rejects the result.
        String index = requestAs("service", "secret", session, toolCall("explain-schema", "{}"));
        assertThat(index).contains("schemaVersion").doesNotContain("\"isError\":true");

        String detail = requestAs("service", "secret", session,
                toolCall("explain-schema", "{\"table\":\"customers\"}"));
        assertThat(detail).contains("customers").doesNotContain("\"isError\":true");

        // Nested optional column fields (description/unit) are null in the stub model.
        String schema = requestAs("service", "secret", session, toolCall("get-schema", "{}"));
        assertThat(schema).contains("customers").doesNotContain("\"isError\":true");

        // ask without synthesis returns answer:null; it must be omitted, not emitted.
        String ask = requestAs("service", "secret", session, toolCall("ask", "{\"question\":\"how many customers\"}"));
        assertThat(ask).contains("SELECT id FROM customers").doesNotContain("\"isError\":true");
    }

    private String openSession(String username, String password) throws Exception {
        MvcResult initialize = mockMvc
                .perform(post("/mcp").with(httpBasic(username, password)).contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM).content(INITIALIZE))
                .andExpect(status().isOk()).andReturn();

        String session = initialize.getResponse().getHeader("Mcp-Session-Id");
        assertThat(session).isNotBlank();

        mockMvc.perform(post("/mcp").with(httpBasic(username, password)).header("Mcp-Session-Id", session)
                .header("MCP-Protocol-Version", "2025-03-26").contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM).content(INITIALIZED))
                .andExpect(status().isAccepted());
        return session;
    }

    private String requestAs(String username, String password, String session, String payload) throws Exception {
        return mockMvc
                .perform(post("/mcp").with(httpBasic(username, password)).header("Mcp-Session-Id", session)
                        .header("MCP-Protocol-Version", "2025-03-26").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM).content(payload))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static String toolCall(String tool, String arguments) {
        return "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{" + "\"name\":\"" + tool
                + "\",\"arguments\":" + arguments + "}}";
    }

    @TestConfiguration
    static class Stubs {

        @Bean
        NabehService nabehService() {
            return new NabehService() {
                @Override
                public QueryResult ask(AskRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
                        QueryCancellation cancellation) {
                    return new QueryResult("SELECT id FROM customers", null, null, "en",
                            List.of(new ColumnMeta("id", "bigint", 20, false)), List.of(Map.of("id", 1L)), 1, Map.of(),
                            List.of());
                }
            };
        }

        @Bean
        SemanticModel semanticModel() {
            SemanticTable customers = new SemanticTable("customers", "Customers", List.of("clients"), List.of(),
                    List.of(new SemanticColumn("id", "bigint", true, "Customer id", null, List.of("1"), null),
                            new SemanticColumn("name", "varchar", false, null, null, List.of("Acme"), null)),
                    List.of());
            return new SemanticModel(1, "demo", "mysql", List.of(customers), List.of(), List.of(),
                    new SemanticSettings(10, 100));
        }

        @Bean
        NabehCallerResolver nabehCallerResolver() {
            return request -> CallerScope.HOST;
        }
    }
}
