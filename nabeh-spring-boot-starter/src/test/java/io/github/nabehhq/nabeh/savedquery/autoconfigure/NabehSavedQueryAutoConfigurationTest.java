package io.github.nabehhq.nabeh.savedquery.autoconfigure;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.i18n.NabehI18nAutoConfiguration;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.report.autoconfigure.NabehReportAutoConfiguration;
import io.github.nabehhq.nabeh.savedquery.NabehSavedQueryController;
import io.github.nabehhq.nabeh.savedquery.SavedQueryService;
import io.github.nabehhq.nabeh.savedquery.repository.InMemorySavedQueryRepository;
import io.github.nabehhq.nabeh.savedquery.repository.JdbcSavedQueryRepository;
import io.github.nabehhq.nabeh.savedquery.repository.SavedQueryRepository;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleTicker;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * §13 auto-config coverage: store selection (memory vs JDBC), the startup warning for the in-memory store, disabling
 * with reports, and the runner ordering that puts reconciliation after report recovery.
 */
class NabehSavedQueryAutoConfigurationTest {

    @TempDir
    Path storageRoot;

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(NabehI18nAutoConfiguration.class,
                    NabehReportAutoConfiguration.class, NabehSavedQueryAutoConfiguration.class));

    @Test
    void disabledWhenReportsAreDisabled() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(SavedQueryRepository.class);
            assertThat(context).doesNotHaveBean(SavedQueryService.class);
            assertThat(context).doesNotHaveBean(NabehSavedQueryController.class);
            assertThat(context).doesNotHaveBean(ScheduleTicker.class);
        });
    }

    @Test
    void memoryStoreIsSelectedAndWarnsAtStartup() {
        Logger logger = (Logger) LoggerFactory.getLogger(NabehSavedQueryAutoConfiguration.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            runner.withUserConfiguration(CommonBeans.class, MemoryShared.class, H2Reader.class)
                    .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.local.path=" + storageRoot,
                            "nabeh.report.metadata.store=memory")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(context).hasSingleBean(SavedQueryService.class);
                        assertThat(context).hasSingleBean(NabehSavedQueryController.class);
                        assertThat(context.getBean(SavedQueryRepository.class))
                                .isInstanceOf(InMemorySavedQueryRepository.class);

                        runAllRunners(context);

                        assertThat(appender.list).anyMatch(event -> event.getFormattedMessage()
                                .contains("nabeh.saved-queries: using the in-memory store")
                                && event.getFormattedMessage()
                                        .contains("Schedules fire only inside this process and are lost on restart."));
                    });
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void jdbcStoreIsSelectedAndSchemasAreVerified() {
        runner.withUserConfiguration(CommonBeans.class, JdbcShared.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.local.path=" + storageRoot,
                        "nabeh.report.metadata.store=jdbc")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(SavedQueryRepository.class))
                            .isInstanceOf(JdbcSavedQueryRepository.class);
                    // reconcile must pass against the schema Liquibase created.
                    assertThatCode(() -> runAllRunners(context)).doesNotThrowAnyException();
                });
    }

    @Test
    void webDisabledKeepsTheServiceButSkipsTheEndpoints() {
        runner.withUserConfiguration(CommonBeans.class, MemoryShared.class, H2Reader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.local.path=" + storageRoot,
                        "nabeh.report.metadata.store=memory", "nabeh.web.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(SavedQueryService.class);
                    assertThat(context).doesNotHaveBean(NabehSavedQueryController.class);
                });
    }

    @Test
    void reconciliationRunnerFollowsTheReportRunner() {
        runner.withUserConfiguration(CommonBeans.class, MemoryShared.class, H2Reader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.local.path=" + storageRoot,
                        "nabeh.report.metadata.store=memory")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    // Both runners are unordered ApplicationRunners, so Spring's
                    // stable sort keeps bean registration order — which the saved-query
                    // auto-config's `after =` guarantees to follow the report one.
                    // That is what makes failOrphans → sweepExpired → reconcile safe.
                    List<String> runnerNames = new ArrayList<>(
                            context.getBeansOfType(ApplicationRunner.class).keySet());
                    assertThat(runnerNames).containsSubsequence("nabehReportStartupRunner",
                            "nabehSavedQueryStartupRunner");

                    assertThatCode(() -> runAllRunners(context)).doesNotThrowAnyException();
                });
    }

    @Test
    void tickerIsPresentByDefaultAndAbsentWhenSchedulingIsOff() {
        runner.withUserConfiguration(CommonBeans.class, MemoryShared.class, H2Reader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.local.path=" + storageRoot,
                        "nabeh.report.metadata.store=memory")
                .run(context -> assertThat(context).hasSingleBean(ScheduleTicker.class));

        runner.withUserConfiguration(CommonBeans.class, MemoryShared.class, H2Reader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.local.path=" + storageRoot,
                        "nabeh.report.metadata.store=memory", "nabeh.report.schedule.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(SavedQueryService.class);
                    assertThat(context).doesNotHaveBean(ScheduleTicker.class);
                });
    }

    @Test
    void invalidMinIntervalFailsStartupWithThePropertyName() {
        runner.withUserConfiguration(CommonBeans.class, MemoryShared.class, H2Reader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.local.path=" + storageRoot,
                        "nabeh.report.metadata.store=memory", "nabeh.report.schedule.min-interval=1m")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("nabeh.report.schedule.min-interval");
                });
    }

    @Test
    void schedulesRequireOrphanRecovery() {
        runner.withUserConfiguration(CommonBeans.class, MemoryShared.class, H2Reader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.local.path=" + storageRoot,
                        "nabeh.report.metadata.store=memory", "nabeh.report.schedule.enabled=true",
                        "nabeh.report.startup-fail-orphans=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ApplicationRunner reportRunner = context.getBean("nabehReportStartupRunner",
                            ApplicationRunner.class);
                    assertThatThrownBy(() -> reportRunner.run(null))
                            .hasMessageContaining("nabeh.report.schedule.enabled")
                            .hasMessageContaining("nabeh.report.startup-fail-orphans");
                });
    }

    private static void runAllRunners(ApplicationContext context) {
        for (ApplicationRunner applicationRunner : context.getBeansOfType(ApplicationRunner.class).values()) {
            assertThatCode(() -> applicationRunner.run(null)).doesNotThrowAnyException();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CommonBeans {

        @Bean
        SqlPlanner planner() {
            return mock(SqlPlanner.class);
        }

        @Bean
        NabehCallerResolver callerResolver() {
            return request -> CallerScope.HOST;
        }

        @Bean
        SemanticModel semanticModel() {
            return new SemanticModel(1, "", "h2", List.of(), List.of(), List.of(), new SemanticSettings());
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class MemoryShared {

        @Bean
        NabehPersistenceDataSources persistenceDataSources() {
            NabehPersistenceDataSources dataSources = mock(NabehPersistenceDataSources.class);
            when(dataSources.shared()).thenReturn(null);
            return dataSources;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class JdbcShared {

        @Bean(name = { NabehPersistenceDataSources.PERSISTENCE_DATASOURCE_BEAN, "nabehDataSource" })
        DataSource persistenceDataSource() {
            JdbcDataSource shared = new JdbcDataSource();
            shared.setURL("jdbc:h2:mem:saved-query-autoconfig-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
            JdbcTemplate jdbc = new JdbcTemplate(shared);
            jdbc.execute("""
                    CREATE TABLE IF NOT EXISTS nabeh_saved_queries (
                        saved_query_id VARCHAR(64) PRIMARY KEY,
                        tenant_id VARCHAR(64) NOT NULL DEFAULT '',
                        actor_id VARCHAR(255) NOT NULL,
                        name VARCHAR(120) NOT NULL,
                        sql_text TEXT NOT NULL,
                        sql_hash CHAR(64) NOT NULL,
                        format VARCHAR(16) NOT NULL,
                        created_at TIMESTAMP NOT NULL,
                        updated_at TIMESTAMP NOT NULL,
                        last_used_at TIMESTAMP NOT NULL,
                        last_run_at TIMESTAMP NULL,
                        last_report_id VARCHAR(64) NULL,
                        last_run_by VARCHAR(255) NULL,
                        last_run_status VARCHAR(16) NULL,
                        last_error_code VARCHAR(32) NULL,
                        last_error_message TEXT NULL
                    )
                    """);
            jdbc.execute("""
                    CREATE TABLE IF NOT EXISTS nabeh_reports (
                        report_id VARCHAR(64) PRIMARY KEY,
                        tenant_id VARCHAR(64) NOT NULL DEFAULT '',
                        actor_id VARCHAR(255) NOT NULL,
                        idempotency_key VARCHAR(128),
                        question TEXT NOT NULL,
                        sql_text TEXT,
                        format VARCHAR(16) NOT NULL,
                        storage_key VARCHAR(512) NOT NULL DEFAULT '',
                        status VARCHAR(16) NOT NULL,
                        progress_stage VARCHAR(24) NOT NULL,
                        row_count BIGINT NOT NULL DEFAULT 0,
                        byte_size BIGINT NOT NULL DEFAULT 0,
                        estimated_scan_rows BIGINT NOT NULL DEFAULT 0,
                        request_timezone VARCHAR(64) NOT NULL DEFAULT 'UTC',
                        conversation_id VARCHAR(255),
                        saved_query_id VARCHAR(64),
                        origin VARCHAR(16),
                        error_code VARCHAR(32),
                        error_message TEXT,
                        created_at TIMESTAMP NOT NULL,
                        updated_at TIMESTAMP NOT NULL,
                        expires_at TIMESTAMP NOT NULL,
                        worker_id VARCHAR(64),
                        heartbeat_at TIMESTAMP,
                        attempts INT NOT NULL DEFAULT 0
                    )
                    """);
            return shared;
        }

        @Bean
        NabehPersistenceDataSources persistenceDataSources(DataSource persistenceDataSource) {
            NabehPersistenceDataSources dataSources = mock(NabehPersistenceDataSources.class);
            when(dataSources.shared()).thenReturn(persistenceDataSource);
            return dataSources;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class H2Reader {

        @Bean(name = "nabehDataSource")
        DataSource nabehDataSource() {
            JdbcDataSource dataSource = new JdbcDataSource();
            dataSource.setURL("jdbc:h2:mem:saved-query-reader-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
            return dataSource;
        }
    }
}
