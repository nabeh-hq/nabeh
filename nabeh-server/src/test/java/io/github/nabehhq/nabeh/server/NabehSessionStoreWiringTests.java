package io.github.nabehhq.nabeh.server;

import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.session.SessionRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.session.web.http.CookieSerializer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import io.github.nabehhq.nabeh.persistence.NabehStoreConfigurationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Wiring of {@code nabeh.session.store}. The memory store needs no external dependencies, the JDBC store uses an
 * in-memory H2 persistence database with Liquibase, and the Redis store test uses Testcontainers to provision a Redis
 * instance. The behavioural two-server checks are {@link NabehSharedSessionTests} and
 * {@link NabehJdbcSharedSessionTests}.
 */
class NabehSessionStoreWiringTests {

    private static String[] args(String... props) {
        String[] out = new String[props.length];
        for (int i = 0; i < props.length; i++) {
            out[i] = "--" + props[i];
        }
        return out;
    }

    private static ConfigurableApplicationContext boot(String store, String... extraProps) {
        return boot(store, true, extraProps);
    }

    private static ConfigurableApplicationContext boot(String store, boolean excludePersistence, String... extraProps) {
        return boot(new Class<?>[] { NabehServerApplication.class }, store, excludePersistence, extraProps);
    }

    private static ConfigurableApplicationContext boot(Class<?>[] sources, String store, boolean excludePersistence,
            String... extraProps) {
        String persistenceExcludes = excludePersistence
                ? "io.github.nabehhq.nabeh.autoconfigure.NabehLiquibaseAutoConfiguration,"
                        + "io.github.nabehhq.nabeh.autoconfigure.NabehPersistenceAutoConfiguration,"
                : "";
        String[] base = { "server.port=0", "spring.main.banner-mode=off", "nabeh.enabled=" + (!excludePersistence),
                "nabeh.report.enabled=false", "nabeh.chat-history.enabled=false", "nabeh.audit.enabled=false",
                "nabeh.session.store=" + store,
                "spring.autoconfigure.exclude=" + "io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration,"
                        + persistenceExcludes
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
                        + "org.springframework.boot.health.autoconfigure.contributor.DataSourceHealthContributorAutoConfiguration" };
        String[] all = new String[base.length + extraProps.length];
        System.arraycopy(base, 0, all, 0, base.length);
        System.arraycopy(extraProps, 0, all, base.length, extraProps.length);
        return new SpringApplicationBuilder(sources).run(args(all));
    }

    @Test
    void memoryStoreKeepsContainerSessionsAndNeedsNoRedis() {
        try (ConfigurableApplicationContext ctx = boot("memory")) {
            assertThat(ctx.getBeansOfType(SessionRepository.class)).isEmpty();
            assertThat(ctx.getBeansOfType(SessionRegistry.class)).isEmpty();
        }
    }

    @Test
    void jdbcStoreBacksTheSessionAndTheConcurrencyRegistry() {
        String dbName = "nabeh_session_wiring_" + UUID.randomUUID().toString().replace("-", "");
        try (ConfigurableApplicationContext ctx = boot("jdbc", false,
                "nabeh.persistence.jdbc.url=jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1",
                "nabeh.persistence.jdbc.username=sa", "nabeh.persistence.jdbc.password=",
                "nabeh.liquibase.enabled=true")) {
            assertThat(ctx.getBeansOfType(SessionRepository.class)).hasSize(1);
            assertThat(ctx.getBean(SessionRepository.class)).isInstanceOf(JdbcIndexedSessionRepository.class);
            assertThat(ctx.getBean(SessionRegistry.class)).isNotNull();
            assertThat(ctx.getBean(CookieSerializer.class)).isNotNull();
            assertThat(ctx.containsBean("springSessionRepositoryFilter")).isTrue();
            // Must reuse nabehPersistenceDataSource without registering a second DataSource bean.
            assertThat(ctx.getBeansOfType(DataSource.class)).containsOnlyKeys("nabehPersistenceDataSource");

            JdbcTemplate jdbc = new JdbcTemplate(ctx.getBean("nabehPersistenceDataSource", DataSource.class));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM SPRING_SESSION", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM SPRING_SESSION_ATTRIBUTES", Integer.class)).isZero();
        }
    }

    @Test
    void jdbcStoreWithoutWritableDataSourceFailsStartup() {
        assertThatThrownBy(() -> boot("jdbc")).hasRootCauseInstanceOf(NabehStoreConfigurationException.class);
    }

    @Test
    void jdbcStoreRefusesReadOnlyNabehDataSource() {
        assertThatThrownBy(
                () -> boot(new Class<?>[] { NabehServerApplication.class, ReadOnlyOnlyDataSourceConfig.class }, "jdbc",
                        false)).hasRootCauseInstanceOf(NabehStoreConfigurationException.class)
                                .hasStackTraceContaining("nabehDataSource");
    }

    @Configuration(proxyBeanMethods = false)
    static class ReadOnlyOnlyDataSourceConfig {
        @Bean(name = "nabehDataSource")
        DataSource nabehDataSource() {
            String dbName = "nabeh_ro_only_" + UUID.randomUUID().toString().replace("-", "");
            return new DriverManagerDataSource("jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1", "sa", "");
        }
    }

    @Test
    void unknownSessionStoreFailsStartup() {
        assertThatThrownBy(() -> boot("bogus")).hasRootCauseInstanceOf(NabehStoreConfigurationException.class)
                .hasStackTraceContaining("Unsupported nabeh.session.store");
    }

    @Nested
    @Testcontainers(disabledWithoutDocker = true)
    class RedisStoreWiringTests {

        @Container
        static final GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

        @Test
        void redisStoreBacksTheSessionAndTheConcurrencyRegistry() {
            try (ConfigurableApplicationContext ctx = boot("redis", "spring.data.redis.host=" + redis.getHost(),
                    "spring.data.redis.port=" + redis.getMappedPort(6379))) {
                assertThat(ctx.getBeansOfType(SessionRepository.class)).hasSize(1);
                assertThat(ctx.getBean(SessionRegistry.class)).isNotNull();
                assertThat(ctx.getBean(CookieSerializer.class)).isNotNull();
                assertThat(ctx.containsBean("springSessionRepositoryFilter")).isTrue();
            }
        }
    }
}
