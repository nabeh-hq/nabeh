package io.github.nabehhq.nabeh.server;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Two independent Nabeh servers behind one (simulated) load balancer must share the login session over JDBC without
 * Redis: a user who logs in on server A is authenticated on server B, and logging out on B ends the session on A. Uses
 * a shared in-memory H2 persistence database with Liquibase ({@code session-jdbc} context), so it runs without Docker.
 */
class NabehJdbcSharedSessionTests {

    static String jdbcUrl;
    static String jdbcUsername;
    static String jdbcPassword;
    static ConfigurableApplicationContext serverA;
    static ConfigurableApplicationContext serverB;

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @BeforeAll
    static void start() {
        String externalUrl = System.getProperty("nabeh.test.session.jdbc.url");
        if (externalUrl != null && !externalUrl.isBlank()) {
            jdbcUrl = externalUrl;
            jdbcUsername = System.getProperty("nabeh.test.session.jdbc.username", "nabeh");
            jdbcPassword = System.getProperty("nabeh.test.session.jdbc.password", "nabeh");
        } else {
            String dbName = "nabeh_shared_session_" + UUID.randomUUID().toString().replace("-", "");
            jdbcUrl = "jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1";
            jdbcUsername = "sa";
            jdbcPassword = "";
        }
        serverA = boot();
        serverB = boot();
    }

    @AfterAll
    static void stop() {
        if (serverB != null)
            serverB.close();
        if (serverA != null)
            serverA.close();
    }

    private static String[] args(String... props) {
        String[] out = new String[props.length];
        for (int i = 0; i < props.length; i++) {
            out[i] = "--" + props[i];
        }
        return out;
    }

    private static ConfigurableApplicationContext boot() {
        return new SpringApplicationBuilder(NabehServerApplication.class).run(args("server.port=0",
                "spring.main.banner-mode=off", "nabeh.enabled=true", "nabeh.report.enabled=false",
                "nabeh.chat-history.enabled=false", "nabeh.audit.enabled=false", "nabeh.liquibase.enabled=true",
                "nabeh.session.store=jdbc", "nabeh.persistence.jdbc.url=" + jdbcUrl,
                "nabeh.persistence.jdbc.username=" + jdbcUsername, "nabeh.persistence.jdbc.password=" + jdbcPassword,
                "nabeh.security.auth.local.users[0].username=alice",
                "nabeh.security.auth.local.users[0].password={noop}secret",
                "nabeh.security.auth.local.users[0].roles=NABEH_USER",
                "spring.autoconfigure.exclude=io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.autoconfigure.NabehRedisMemoryAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.autoconfigure.NabehRedisFeedbackAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.autoconfigure.NabehPgVectorSchemaStoreAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.autoconfigure.NabehRedisSchemaStoreAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.autoconfigure.NabehRedisQueryCacheAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.autoconfigure.NabehPgVectorQueryCacheAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.audit.NabehAuditAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.history.NabehChatHistoryAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.history.NabehChatHistoryWebAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.report.autoconfigure.NabehReportAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.savedquery.autoconfigure.NabehSavedQueryAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.actuator.NabehActuatorAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.observe.NabehObservationAutoConfiguration,"
                        + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                        + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
                        + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,"
                        + "org.springframework.boot.data.jdbc.autoconfigure.DataJdbcAutoConfiguration,"
                        + "org.springframework.boot.liquibase.autoconfigure.LiquibaseAutoConfiguration,"
                        + "org.springframework.boot.health.autoconfigure.contributor.DataSourceHealthContributorAutoConfiguration"));
    }

    private static String base(ConfigurableApplicationContext ctx) {
        Environment env = ctx.getEnvironment();
        return "http://localhost:" + env.getProperty("local.server.port");
    }

    /** Minimal cookie jar shared by both servers, like a browser talking to one hostname. */
    private final Map<String, String> jar = new LinkedHashMap<>();

    private HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
        if (!jar.isEmpty()) {
            List<String> pairs = new ArrayList<>();
            jar.forEach((k, v) -> pairs.add(k + "=" + v));
            builder.header("Cookie", String.join("; ", pairs));
        }
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        for (String header : response.headers().allValues("Set-Cookie")) {
            String pair = header.split(";", 2)[0];
            int eq = pair.indexOf('=');
            String name = pair.substring(0, eq);
            String value = pair.substring(eq + 1);
            if (value.isEmpty() || header.toLowerCase().contains("max-age=0")) {
                jar.remove(name);
            } else {
                jar.put(name, value);
            }
        }
        return response;
    }

    private HttpResponse<String> get(ConfigurableApplicationContext server, String path) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(base(server) + path)).GET());
    }

    private HttpResponse<String> post(ConfigurableApplicationContext server, String path, String form)
            throws Exception {
        return send(HttpRequest.newBuilder(URI.create(base(server) + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("X-XSRF-TOKEN", jar.getOrDefault("XSRF-TOKEN", ""))
                .POST(HttpRequest.BodyPublishers.ofString(form)));
    }

    @Test
    void sessionCreatedOnOneServerIsValidOnTheOther() throws Exception {
        verifySharedSessionAcross(serverA, serverB);
    }

    static void verifySharedSessionAcross(ConfigurableApplicationContext a, ConfigurableApplicationContext b)
            throws Exception {
        NabehJdbcSharedSessionTests client = new NabehJdbcSharedSessionTests();
        assertThat(client.get(a, "/nabeh/api/me").statusCode()).isIn(401, 302);

        client.get(a, "/nabeh/login"); // issues XSRF-TOKEN
        HttpResponse<String> login = client.post(a, "/nabeh/login", "username=alice&password=secret");
        assertThat(login.statusCode()).isEqualTo(302);
        assertThat(login.headers().firstValue("Location").orElse("")).endsWith("/nabeh");
        assertThat(login.headers().allValues("Set-Cookie")).anySatisfy(cookie -> {
            assertThat(cookie).startsWith("JSESSIONID=");
            assertThat(cookie).containsIgnoringCase("HttpOnly");
            assertThat(cookie).containsIgnoringCase("SameSite=Lax");
        });
        String sessionId = client.jar.get("JSESSIONID");
        assertThat(sessionId).isNotBlank();

        JdbcTemplate jdbc = new JdbcTemplate(a.getBean("nabehPersistenceDataSource", DataSource.class));
        assertThat(jdbc.queryForObject("SELECT PRINCIPAL_NAME FROM SPRING_SESSION WHERE SESSION_ID = ?", String.class,
                sessionId)).isEqualTo("alice");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM SPRING_SESSION_ATTRIBUTES", Integer.class))
                .isGreaterThan(0);

        // Same cookies, different server: no sticky session.
        HttpResponse<String> onB = client.get(b, "/nabeh/api/me");
        assertThat(onB.statusCode()).isEqualTo(200);
        assertThat(onB.body()).contains("alice").contains("NABEH_USER");

        // Logout on B must cascade-delete session rows and end the session everywhere.
        HttpResponse<String> logout = client.post(b, "/nabeh/logout", "");
        assertThat(logout.statusCode()).isIn(302, 200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM SPRING_SESSION WHERE SESSION_ID = ?", Integer.class,
                sessionId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM SPRING_SESSION_ATTRIBUTES", Integer.class)).isZero();

        // Replaying the original JSESSIONID against A must be rejected.
        client.jar.put("JSESSIONID", sessionId);
        assertThat(client.get(a, "/nabeh/api/me").statusCode()).isIn(401, 302);
    }
}
