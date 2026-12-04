package io.github.nabehhq.nabeh.audit;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.nabehhq.nabeh.api.AskOrigin;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.persistence.NabehStoreConfigurationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NabehAuditAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(NabehAuditAutoConfiguration.class));

    @Test
    void autoWithoutADatasourceUsesMemoryAndStillStartsRetention() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(InMemoryAskAudit.class);
            assertThat(context).hasSingleBean(AskAuditRetention.class);
            assertThat(context).doesNotHaveBean("nabehReportScheduler");
        });
    }

    @Test
    void disabledSkipsTheStoreAndTheSweep() {
        runner.withPropertyValues("nabeh.audit.enabled=false").run(context -> {
            assertThat(context).doesNotHaveBean(AskAudit.class);
            assertThat(context).doesNotHaveBean(AskAuditRetention.class);
        });
    }

    @Test
    void nabehDisabledSkipsTheStoreAndTheSweep() {
        runner.withPropertyValues("nabeh.enabled=false").run(context -> {
            assertThat(context).doesNotHaveBean(AskAudit.class);
            assertThat(context).doesNotHaveBean(AskAuditRetention.class);
        });
    }

    @Test
    void jdbcWithoutADatasourceStartsAndSavesInMemory() {
        runner.withPropertyValues("nabeh.audit.store=jdbc").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(InMemoryAskAudit.class);
            context.getBean(AskAudit.class).record(sample());
            assertThat(context.getBean(AskAudit.class).list()).hasSize(1);
        });
    }

    @Test
    void jdbcUsesTheSharedDatasource() {
        runner.withUserConfiguration(Persistence.class).withPropertyValues("nabeh.audit.store=jdbc").run(context -> {
            assertThat(context).hasSingleBean(JdbcAskAudit.class);
            assertThat(context.getBean(AskAudit.class).list()).isEmpty();
        });
    }

    @Test
    void jdbcSetupFailureFailsStartup() {
        runner.withUserConfiguration(Unreachable.class).withPropertyValues("nabeh.audit.store=jdbc").run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure())).contains("JDBC setup failed");
        });
    }

    @Test
    void autoSetupFailureSavesInMemory() {
        runner.withUserConfiguration(Unreachable.class).withPropertyValues("nabeh.audit.store=auto").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(InMemoryAskAudit.class);
        });
    }

    @Test
    void unsupportedDialectFailsStartup() {
        runner.withUserConfiguration(Oracle.class).withPropertyValues("nabeh.audit.store=auto").run(context -> {
            assertThat(context).hasFailed();
            assertThat(messages(context.getStartupFailure())).contains("Unsupported JDBC dialect");
        });
    }

    @Test
    void aReadOnlyDatasourceAloneDoesNotBlockStartup() {
        runner.withUserConfiguration(ReadOnlyOnly.class).withPropertyValues("nabeh.audit.store=auto").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(InMemoryAskAudit.class);
        });
    }

    private static AskAuditRecord sample() {
        return new AskAuditRecord("audit-1", "conv-1", null, "admin", "question", "SELECT 1", null, "one", "en",
                AskAuditOutcome.SUCCESS, false, null, null, 1, false, true, AnswerRequested.DEFAULT, AskOrigin.INTERNAL,
                null, null, null, Instant.parse("2026-11-07T00:00:00Z"));
    }

    private static String messages(Throwable failure) {
        StringBuilder text = new StringBuilder();
        Throwable cursor = failure;
        while (cursor != null) {
            if (cursor.getMessage() != null) {
                text.append(cursor.getMessage()).append('\n');
            }
            cursor = cursor.getCause();
        }
        return text.toString();
    }

    @Configuration
    static class Unreachable {
        @Bean
        NabehPersistenceDataSources nabehPersistenceDataSources() throws SQLException {
            DataSource dataSource = mock(DataSource.class);
            when(dataSource.getConnection()).thenThrow(new SQLException("connection refused"));
            NabehPersistenceDataSources sources = mock(NabehPersistenceDataSources.class);
            when(sources.shared()).thenReturn(dataSource);
            return sources;
        }
    }

    @Configuration
    static class Oracle {
        @Bean
        NabehPersistenceDataSources nabehPersistenceDataSources() throws SQLException {
            DatabaseMetaData metaData = mock(DatabaseMetaData.class);
            when(metaData.getDatabaseProductName()).thenReturn("Oracle");
            Connection connection = mock(Connection.class);
            when(connection.getMetaData()).thenReturn(metaData);
            DataSource dataSource = mock(DataSource.class);
            when(dataSource.getConnection()).thenReturn(connection);
            NabehPersistenceDataSources sources = mock(NabehPersistenceDataSources.class);
            when(sources.shared()).thenReturn(dataSource);
            return sources;
        }
    }

    @Configuration
    static class ReadOnlyOnly {
        @Bean
        NabehPersistenceDataSources nabehPersistenceDataSources() {
            NabehPersistenceDataSources sources = mock(NabehPersistenceDataSources.class);
            when(sources.shared())
                    .thenThrow(new NabehStoreConfigurationException("No writable JDBC target is available for Nabeh."));
            return sources;
        }
    }

    @Configuration
    static class Persistence {
        @Bean
        DataSource auditDataSource() {
            JdbcDataSource dataSource = new JdbcDataSource();
            dataSource.setURL("jdbc:h2:mem:audit-auto-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
            new JdbcTemplate(dataSource).execute("""
                    CREATE TABLE IF NOT EXISTS nabeh_ask_audit (
                        audit_id VARCHAR(64) NOT NULL PRIMARY KEY,
                        session_id VARCHAR(128),
                        tenant_id VARCHAR(256),
                        actor_id VARCHAR(512) NOT NULL,
                        question TEXT NOT NULL,
                        sql_text TEXT,
                        explanation TEXT,
                        answer TEXT,
                        language VARCHAR(16),
                        outcome VARCHAR(16) NOT NULL,
                        cancelled BOOLEAN NOT NULL,
                        error_type VARCHAR(128),
                        error_message VARCHAR(2000),
                        row_count INT,
                        cached BOOLEAN NOT NULL,
                        use_cache BOOLEAN NOT NULL,
                        answer_requested VARCHAR(8) NOT NULL,
                        origin VARCHAR(16) NOT NULL,
                        warnings_json TEXT,
                        stage_timings_json TEXT,
                        timezone VARCHAR(64),
                        created_at TIMESTAMP NOT NULL
                    )
                    """);
            return dataSource;
        }

        @Bean
        NabehPersistenceDataSources nabehPersistenceDataSources(DataSource auditDataSource) {
            NabehPersistenceDataSources sources = mock(NabehPersistenceDataSources.class);
            when(sources.shared()).thenReturn(auditDataSource);
            return sources;
        }
    }
}
