package io.github.nabehhq.nabeh.server;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Two independent Nabeh servers behind one (simulated) load balancer must share the login session: a user who logs in
 * on server A is authenticated on server B, and logging out on B ends the session on A. Runs against a real Redis;
 * skipped when Docker is unavailable.
 */
@Testcontainers(disabledWithoutDocker = true)
class NabehSharedSessionTests {

    static GenericContainer<?> redis;
    static ConfigurableApplicationContext serverA;
    static ConfigurableApplicationContext serverB;

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @BeforeAll
    static void start() {
        redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);
        redis.start();
        serverA = boot();
        serverB = boot();
    }

    @AfterAll
    static void stop() {
        if (serverB != null)
            serverB.close();
        if (serverA != null)
            serverA.close();
        if (redis != null)
            redis.stop();
    }

    private static String[] args(String... props) {
        String[] out = new String[props.length];
        for (int i = 0; i < props.length; i++) {
            out[i] = "--" + props[i];
        }
        return out;
    }

    private static ConfigurableApplicationContext boot() {
        return new SpringApplicationBuilder(NabehServerApplication.class).run(args(

                "server.port=0", "spring.main.banner-mode=off", "nabeh.enabled=false", "nabeh.report.enabled=false",
                "nabeh.session.store=redis", "spring.data.redis.host=" + redis.getHost(),
                "spring.data.redis.port=" + redis.getMappedPort(6379),
                "nabeh.security.auth.local.users[0].username=alice",
                "nabeh.security.auth.local.users[0].password={noop}secret",
                "nabeh.security.auth.local.users[0].roles=NABEH_USER",
                "spring.autoconfigure.exclude=io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration,"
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
        assertThat(get(serverA, "/nabeh/api/me").statusCode()).isIn(401, 302);

        get(serverA, "/nabeh/login"); // issues XSRF-TOKEN
        HttpResponse<String> login = post(serverA, "/nabeh/login", "username=alice&password=secret");
        assertThat(login.statusCode()).isEqualTo(302);
        assertThat(login.headers().firstValue("Location").orElse("")).endsWith("/nabeh");
        assertThat(jar).containsKey("JSESSIONID");

        // Same cookies, different server: no sticky session.
        HttpResponse<String> onB = get(serverB, "/nabeh/api/me");
        assertThat(onB.statusCode()).isEqualTo(200);
        assertThat(onB.body()).contains("NABEH_USER");

        // Logout on B must end the session everywhere.
        HttpResponse<String> logout = post(serverB, "/nabeh/logout", "");
        assertThat(logout.statusCode()).isIn(302, 200);
        jar.put("JSESSIONID", "stale"); // the browser may still hold the old cookie
        assertThat(get(serverA, "/nabeh/api/me").statusCode()).isIn(401, 302);
    }
}
