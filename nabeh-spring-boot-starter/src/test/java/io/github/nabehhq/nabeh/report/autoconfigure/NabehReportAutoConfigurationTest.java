package io.github.nabehhq.nabeh.report.autoconfigure;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.time.Duration;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.report.ReportGenerationService;
import io.github.nabehhq.nabeh.report.repository.InMemoryReportMetadataRepository;
import io.github.nabehhq.nabeh.report.storage.LocalReportStorage;
import io.github.nabehhq.nabeh.report.storage.ReportStorage;
import io.github.nabehhq.nabeh.report.storage.S3ReportStorage;
import io.github.nabehhq.nabeh.report.web.NabehReportController;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NabehReportAutoConfigurationTest {

    @TempDir
    Path storageRoot;

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(NabehReportAutoConfiguration.class));

    @Test
    void disabledByDefault() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(ReportGenerationService.class);
            assertThat(context).doesNotHaveBean(NabehReportController.class);
        });
    }

    @Test
    void enabledOnH2StartsWithWarningInsteadOfFailing() {
        runner.withUserConfiguration(CommonBeans.class, H2Reader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.local.path=" + storageRoot)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ReportGenerationService.class);
                    // The dialect probe logs a warning rather than failing startup so
                    // H2-backed tests and demos can boot. Report jobs still fail at
                    // execution time with DIALECT_NOT_SUPPORTED.
                    ApplicationRunner startup = context.getBean(ApplicationRunner.class);
                    assertThatCode(() -> startup.run(null)).doesNotThrowAnyException();
                });
    }

    @Test
    void invalidDefaultFormatFailsStartup() {
        runner.withUserConfiguration(CommonBeans.class, H2Reader.class).withPropertyValues("nabeh.report.enabled=true",
                "nabeh.report.local.path=" + storageRoot, "nabeh.report.default-format=pdf").run(context -> {
                    ApplicationRunner startup = context.getBean(ApplicationRunner.class);
                    assertThatThrownBy(() -> startup.run(null)).isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("default-format").hasMessageContaining("pdf");
                });
    }

    @Test
    void jobTimeoutMustExceedStatementTimeout() {
        runner.withUserConfiguration(CommonBeans.class, H2Reader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.local.path=" + storageRoot,
                        "nabeh.report.statement-timeout=20m", "nabeh.report.job-timeout=15m")
                .run(context -> {
                    ApplicationRunner startup = context.getBean(ApplicationRunner.class);
                    assertThatThrownBy(() -> startup.run(null)).isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("job-timeout").hasMessageContaining("statement-timeout");
                });
    }

    @Test
    void s3WithoutBucketFailsContextCreation() {
        runner.withUserConfiguration(CommonBeans.class, PostgresReader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.storage.type=s3").run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause()
                            .hasMessageContaining("requires nabeh.report.s3.bucket");
                });
    }

    @Test
    void s3PathStyleClientBuilds() {
        // Guards the AWS SDK constraint that path-style access must be configured
        // in exactly one place; setting it both globally and via S3Configuration
        // fails client construction.
        runner.withUserConfiguration(CommonBeans.class, PostgresReader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.storage.type=s3",
                        "nabeh.report.s3.bucket=test-bucket", "nabeh.report.s3.endpoint=http://127.0.0.1:3900",
                        "nabeh.report.s3.path-style-access=true", "nabeh.report.metadata.store=memory")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ReportStorage.class)).isInstanceOf(S3ReportStorage.class);
                });
    }

    @Test
    void s3PresignEndpointIsUsedForPresignedUrls() {
        withAwsCredentials(() -> runner.withUserConfiguration(CommonBeans.class, PostgresReader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.storage.type=s3",
                        "nabeh.report.s3.bucket=test-bucket", "nabeh.report.s3.endpoint=http://garage:3900",
                        "nabeh.report.s3.presign-endpoint=http://localhost:3900",
                        "nabeh.report.s3.path-style-access=true", "nabeh.report.s3.presigned-download=true",
                        "nabeh.report.metadata.store=memory")
                .run(context -> {
                    ReportStorage storage = context.getBean(ReportStorage.class);
                    assertThat(storage.supportsPresignedUrls()).isTrue();
                    assertThat(storage.presignedGetUrl("reports/probe.csv", Duration.ofMinutes(5), "probe.csv"))
                            .hasValueSatisfying(url -> assertThat(url)
                                    .startsWith("http://localhost:3900/test-bucket/reports/reports/probe.csv"));
                }));
    }

    @Test
    void s3PresignEndpointFallsBackToDataEndpoint() {
        withAwsCredentials(() -> runner.withUserConfiguration(CommonBeans.class, PostgresReader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.storage.type=s3",
                        "nabeh.report.s3.bucket=test-bucket", "nabeh.report.s3.endpoint=http://garage:3900",
                        "nabeh.report.s3.path-style-access=true", "nabeh.report.s3.presigned-download=true",
                        "nabeh.report.metadata.store=memory")
                .run(context -> {
                    ReportStorage storage = context.getBean(ReportStorage.class);
                    assertThat(storage.presignedGetUrl("reports/probe.csv", Duration.ofMinutes(5), "probe.csv"))
                            .hasValueSatisfying(url -> assertThat(url)
                                    .startsWith("http://garage:3900/test-bucket/reports/reports/probe.csv"));
                }));
    }

    private static void withAwsCredentials(Runnable action) {
        String accessKey = System.getProperty("aws.accessKeyId");
        String secretKey = System.getProperty("aws.secretAccessKey");
        System.setProperty("aws.accessKeyId", "test-access-key");
        System.setProperty("aws.secretAccessKey", "test-secret-key");
        try {
            action.run();
        } finally {
            restoreProperty("aws.accessKeyId", accessKey);
            restoreProperty("aws.secretAccessKey", secretKey);
        }
    }

    private static void restoreProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }

    @Test
    void validConfigurationWiresStorageServiceControllerAndRunner() {
        runner.withUserConfiguration(CommonBeans.class, PostgresReader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.local.path=" + storageRoot,
                        "nabeh.report.metadata.store=memory")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ReportGenerationService.class);
                    assertThat(context).hasSingleBean(NabehReportController.class);
                    assertThat(context).hasSingleBean(InMemoryReportMetadataRepository.class);
                    ReportStorage storage = context.getBean(ReportStorage.class);
                    assertThat(storage).isInstanceOf(LocalReportStorage.class);

                    ApplicationRunner startup = context.getBean(ApplicationRunner.class);
                    startup.run(null);

                    NabehProperties properties = context.getBean(NabehProperties.class);
                    assertThat(properties.getReport().isEnabled()).isTrue();
                });
    }

    @Test
    void webDisabledKeepsTheWorkerButSkipsTheEndpoints() {
        runner.withUserConfiguration(CommonBeans.class, PostgresReader.class)
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.report.local.path=" + storageRoot,
                        "nabeh.report.metadata.store=memory", "nabeh.web.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ReportGenerationService.class);
                    assertThat(context).doesNotHaveBean(NabehReportController.class);
                });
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
        NabehPersistenceDataSources persistenceDataSources() {
            NabehPersistenceDataSources dataSources = mock(NabehPersistenceDataSources.class);
            when(dataSources.shared()).thenReturn(null);
            return dataSources;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class H2Reader {

        @Bean(name = "nabehDataSource")
        DataSource nabehDataSource() {
            JdbcDataSource dataSource = new JdbcDataSource();
            dataSource.setURL("jdbc:h2:mem:report-autoconfig");
            return dataSource;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class PostgresReader {

        @Bean(name = "nabehDataSource")
        DataSource nabehDataSource() throws SQLException {
            DataSource dataSource = mock(DataSource.class);
            Connection connection = mock(Connection.class);
            DatabaseMetaData metadata = mock(DatabaseMetaData.class);
            when(dataSource.getConnection()).thenReturn(connection);
            when(connection.getMetaData()).thenReturn(metadata);
            when(metadata.getDatabaseProductName()).thenReturn("PostgreSQL");
            when(metadata.getURL()).thenReturn("jdbc:postgresql://localhost/nabeh");
            return dataSource;
        }
    }
}
