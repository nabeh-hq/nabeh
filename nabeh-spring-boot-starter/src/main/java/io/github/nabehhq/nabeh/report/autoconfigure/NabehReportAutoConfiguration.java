package io.github.nabehhq.nabeh.report.autoconfigure;

import java.io.IOException;
import java.net.URI;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;
import io.github.nabehhq.nabeh.core.executor.Dialect;
import io.github.nabehhq.nabeh.core.executor.DialectNotSupportedException;
import io.github.nabehhq.nabeh.core.executor.JdbcStreamingQueryExecutor;
import io.github.nabehhq.nabeh.core.executor.StreamingQueryExecutor;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.Report;
import io.github.nabehhq.nabeh.report.ReportGenerationService;
import io.github.nabehhq.nabeh.report.ReportQueue;
import io.github.nabehhq.nabeh.report.SavedQueryRunTracker;
import io.github.nabehhq.nabeh.report.render.CsvReportRenderer;
import io.github.nabehhq.nabeh.report.render.ReportFormatRenderer;
import io.github.nabehhq.nabeh.report.render.XlsxReportRenderer;
import io.github.nabehhq.nabeh.report.repository.InMemoryReportMetadataRepository;
import io.github.nabehhq.nabeh.report.repository.JdbcReportMetadataRepository;
import io.github.nabehhq.nabeh.report.repository.ReportMetadataRepository;
import io.github.nabehhq.nabeh.report.storage.LocalReportStorage;
import io.github.nabehhq.nabeh.report.storage.ReportStorage;
import io.github.nabehhq.nabeh.report.storage.S3ReportStorage;
import io.github.nabehhq.nabeh.report.web.NabehReportController;
import io.github.nabehhq.nabeh.report.web.NabehReportControllerAdvice;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleRunListener;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Auto-configuration for Nabeh report generation. Active only when {@code nabeh.report.enabled=true}. Depends on the
 * base Nabeh auto-configuration for the shared {@link SqlPlanner}, caller resolver, and reader DataSource.
 * <p>
 * The AWS SDK is optional. All S3 types are confined to a nested configuration class guarded by
 * {@link ConditionalOnClass} so an application without the SDK on its classpath never loads them.
 */
@AutoConfiguration(after = NabehAutoConfiguration.class)
@ConditionalOnProperty(prefix = "nabeh.report", name = "enabled", havingValue = "true", matchIfMissing = false)
@EnableConfigurationProperties(NabehProperties.class)
public class NabehReportAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(NabehReportAutoConfiguration.class);

    private static final String S3_CLIENT_CLASS = "software.amazon.awssdk.services.s3.S3Client";

    @Bean
    @ConditionalOnMissingBean(ReportMetadataRepository.class)
    public ReportMetadataRepository nabehReportMetadataRepository(NabehProperties properties,
            NabehPersistenceDataSources persistenceDataSources) {
        Report report = properties.getReport();
        String store = report.getMetadata().getStore();
        if ("auto".equals(store)) {
            store = persistenceDataSources.shared() != null ? "jdbc" : "memory";
        }
        if ("jdbc".equals(store)) {
            DataSource ds = persistenceDataSources.shared();
            if (ds == null) {
                throw new IllegalStateException(
                        "nabeh.report.metadata.store=jdbc but no writable DataSource is resolvable");
            }
            return new JdbcReportMetadataRepository(ds);
        }
        return new InMemoryReportMetadataRepository();
    }

    @Bean
    @ConditionalOnMissingBean(CsvReportRenderer.class)
    public ReportFormatRenderer nabehReportCsvRenderer() {
        return new CsvReportRenderer();
    }

    @Bean
    @ConditionalOnClass(name = "org.apache.poi.xssf.usermodel.XSSFWorkbook")
    @ConditionalOnMissingBean(XlsxReportRenderer.class)
    public ReportFormatRenderer nabehReportXlsxRenderer() {
        return new XlsxReportRenderer();
    }

    @Bean
    @ConditionalOnMissingBean(StreamingQueryExecutor.class)
    public StreamingQueryExecutor nabehReportStreamingExecutor() {
        return new JdbcStreamingQueryExecutor();
    }

    @Bean
    @ConditionalOnMissingBean(ReportQueue.class)
    public ReportQueue nabehReportQueue(NabehProperties properties) {
        return new ReportQueue(properties.getReport());
    }

    @Bean
    @ConditionalOnMissingBean(ReportGenerationService.class)
    public ReportGenerationService nabehReportGenerationService(ReportMetadataRepository repository,
            ReportStorage storage, List<ReportFormatRenderer> rendererList, SqlPlanner planner,
            StreamingQueryExecutor streamingExecutor, @Qualifier("nabehDataSource") DataSource readerDataSource,
            NabehProperties properties, ReportQueue queue, NabehCallerResolver callerResolver,
            ObjectProvider<SavedQueryRunTracker> savedQueryRunTracker,
            ObjectProvider<ScheduleRunListener> scheduleRunListener, ObjectProvider<MeterRegistry> meterRegistry,
            ObjectProvider<ObservationRegistry> observationRegistry,
            ObjectProvider<PaginationCursorStore> paginationCursorStore, ObjectProvider<LanguagePacks> languagePacks) {
        Map<ReportFormat, ReportFormatRenderer> renderers = new EnumMap<>(ReportFormat.class);
        for (ReportFormatRenderer renderer : rendererList) {
            renderers.put(renderer.format(), renderer);
        }
        return new ReportGenerationService(repository, storage, renderers, planner, streamingExecutor, readerDataSource,
                properties, queue, callerResolver, savedQueryRunTracker, scheduleRunListener, Clock.systemUTC(),
                meterRegistry.getIfAvailable(), observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP),
                paginationCursorStore.getIfAvailable(), languagePacks.getIfAvailable());
    }

    @Bean(destroyMethod = "shutdownNow")
    public ScheduledExecutorService nabehReportScheduler() {
        return Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "nabeh-report-sweep");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Bean
    public ApplicationRunner nabehReportStartupRunner(NabehProperties properties,
            @Qualifier("nabehDataSource") DataSource readerDataSource, ReportStorage storage,
            ReportGenerationService service, @Qualifier("nabehReportScheduler") ScheduledExecutorService scheduler) {
        return args -> {
            Report report = properties.getReport();

            validateConfiguration(report);

            ReportGenerationService.Capabilities capabilities = service.capabilities();
            if (!capabilities.formats.contains(report.getDefaultFormat())) {
                throw new IllegalStateException("nabeh.report.default-format=" + report.getDefaultFormat()
                        + " is not available on this classpath; available formats: " + capabilities.formats);
            }

            // Dialect probe: streaming cursors need a server-side cursor. H2 is
            // explicitly rejected by the design and by Dialect.of. Log a warning
            // instead of failing startup so H2 environments that don't use reports
            // can still boot; report execution on H2 fails at request time.
            Dialect probeDialect = null;
            try (Connection connection = readerDataSource.getConnection()) {
                probeDialect = Dialect.of(connection);
            } catch (DialectNotSupportedException e) {
                log.warn("nabeh.report.enabled=true but dialect does not support report streaming: {}", e.getMessage());
            } catch (SQLException e) {
                log.warn("nabeh.report.enabled=true could not open a reader connection for the dialect probe", e);
            }
            if (probeDialect == Dialect.POSTGRESQL) {
                log.warn("PostgreSQL detected for report streaming: long-running exports hold an open read "
                        + "transaction for the full stream duration. Set idle_in_transaction_session_timeout=0 "
                        + "on the report reader DataSource or increase it to avoid mid-stream termination.");
            }

            try {
                if (storage instanceof LocalReportStorage local) {
                    local.verifyWritable();
                }
                storage.cleanupOrphans();
            } catch (IOException e) {
                throw new IllegalStateException("Report storage is not writable: " + e.getMessage(), e);
            }

            int poolSize = properties.getDatasource().getMaximumPoolSize();
            if (poolSize < report.getMaxConcurrentReports() + 4) {
                log.warn("Nabeh report pool margin thin: maximumPoolSize {} < max-concurrent-reports {} + 4", poolSize,
                        report.getMaxConcurrentReports());
            }
            if ((long) report.getMaxRows() * 200L > report.getMaxBytes()) {
                log.warn("Nabeh report caps may bind on bytes before rows: max-rows {} x ~200 B > max-bytes {}",
                        report.getMaxRows(), report.getMaxBytes());
            }

            if (report.isStartupFailOrphans()) {
                service.recoverStale(Instant.now());
            } else {
                log.info("Nabeh report startup orphan recovery disabled (nabeh.report.startup-fail-orphans=false)");
            }

            try {
                service.sweepExpired(Instant.now());
            } catch (Exception e) {
                log.warn("Nabeh report startup TTL sweep failed: {}", e.getMessage(), e);
            }

            scheduler.scheduleAtFixedRate(() -> {
                try {
                    service.sweepExpired(Instant.now());
                } catch (Exception e) {
                    log.warn("Nabeh report TTL sweep failed: {}", e.getMessage(), e);
                }
            }, 1, 1, TimeUnit.HOURS);

            long beatMillis = report.getHeartbeat().toMillis();
            scheduler.scheduleWithFixedDelay(() -> {
                try {
                    service.heartbeat(Instant.now());
                    if (report.isStartupFailOrphans()) {
                        service.recoverStale(Instant.now());
                    }
                } catch (Exception e) {
                    log.warn("Nabeh report heartbeat sweep failed: {}", e.getMessage(), e);
                }
            }, beatMillis, beatMillis, TimeUnit.MILLISECONDS);
        };
    }

    private static void validateConfiguration(Report report) {
        if (report.getMaxConcurrentReports() < 1) {
            throw new IllegalStateException("nabeh.report.max-concurrent-reports must be at least 1");
        }
        if (report.getQueueCapacity() < 0) {
            throw new IllegalStateException("nabeh.report.queue-capacity must not be negative");
        }
        int slots = report.getMaxConcurrentReports() + report.getQueueCapacity();
        if (report.getMaxActivePerActor() < 1 || report.getMaxActivePerActor() > slots) {
            throw new IllegalStateException(
                    "nabeh.report.max-active-per-actor must be between 1 and max-concurrent-reports + queue-capacity ("
                            + slots + ")");
        }
        if (report.getMaxRows() < 1 || report.getMaxBytes() < 1 || report.getMaxEstimatedRows() < 1) {
            throw new IllegalStateException("nabeh.report row, byte, and estimated-row caps must be positive");
        }
        if (report.getFetchSize() < 1) {
            throw new IllegalStateException("nabeh.report.fetch-size must be at least 1");
        }
        if (report.getTtl() == null || report.getTtl().isZero() || report.getTtl().isNegative()) {
            throw new IllegalStateException("nabeh.report.ttl must be positive");
        }
        if (report.getJobTimeout().compareTo(report.getStatementTimeout()) <= 0) {
            throw new IllegalStateException("nabeh.report.job-timeout must exceed nabeh.report.statement-timeout");
        }
        if (report.getHeartbeatGrace().compareTo(report.getHeartbeat().multipliedBy(4)) < 0) {
            throw new IllegalStateException(
                    "nabeh.report.heartbeat-grace must be at least four times nabeh.report.heartbeat");
        }
        if (report.getSchedule().isEnabled() && !report.isStartupFailOrphans()) {
            throw new IllegalStateException(
                    "nabeh.report.schedule.enabled=true requires nabeh.report.startup-fail-orphans=true;"
                            + " a SCHEDULE row left QUEUED or GENERATING would skip every later slot");
        }
        try {
            ReportFormat.fromId(report.getDefaultFormat());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("nabeh.report.default-format is not available: " + e.getMessage(), e);
        }
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "nabeh.web", name = "enabled", havingValue = "true", matchIfMissing = true)
    public NabehReportController nabehReportController(ReportGenerationService service, NabehProperties properties) {
        return new NabehReportController(service, properties.getWeb().getPath());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "nabeh.web", name = "enabled", havingValue = "true", matchIfMissing = true)
    public NabehReportControllerAdvice nabehReportControllerAdvice() {
        return new NabehReportControllerAdvice();
    }

    // ---------- Storage selection without loading optional S3 types ----------

    @Bean
    @Conditional(LocalStorageCondition.class)
    @ConditionalOnMissingBean(ReportStorage.class)
    public ReportStorage nabehReportLocalStorage(NabehProperties properties) {
        return new LocalReportStorage(properties.getReport().getLocal().getPath());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = S3_CLIENT_CLASS)
    @Conditional(S3RequestedCondition.class)
    static class S3StorageConfiguration {

        @Bean
        @ConditionalOnMissingBean(ReportStorage.class)
        ReportStorage nabehReportS3Storage(NabehProperties properties, ObjectProvider<S3Client> clientProvider,
                ObjectProvider<S3Presigner> presignerProvider) {
            Report report = properties.getReport();
            Report.S3 s3 = report.getS3();
            if (s3.getBucket() == null || s3.getBucket().isBlank()) {
                throw new IllegalStateException("nabeh.report.storage.type=s3 requires nabeh.report.s3.bucket");
            }
            S3Client client = clientProvider.getIfAvailable(() -> buildClient(report));
            S3Presigner presigner = s3.isPresignedDownload()
                    ? presignerProvider.getIfAvailable(() -> buildPresigner(report))
                    : null;
            return new S3ReportStorage(client, presigner, s3.getBucket(), s3.getPrefix(), s3.isPresignedDownload(),
                    s3.getSse(), s3.getPresignedTtl());
        }

        private static S3Client buildClient(Report report) {
            S3ClientBuilder builder = S3Client.builder();
            applyEndpoint(builder, report);
            try {
                return builder.build();
            } catch (RuntimeException e) {
                throw new IllegalStateException("Failed to build an S3 client for nabeh.report: " + e.getMessage(), e);
            }
        }

        private static S3Presigner buildPresigner(Report report) {
            S3Presigner.Builder builder = S3Presigner.builder();
            String region = resolveRegion(report);
            if (region != null) {
                builder.region(Region.of(region));
            }
            String presignEndpoint = report.getS3().getPresignEndpoint();
            String presignTarget = presignEndpoint != null && !presignEndpoint.isBlank() ? presignEndpoint
                    : report.getS3().getEndpoint();
            if (presignTarget != null && !presignTarget.isBlank()) {
                builder.endpointOverride(URI.create(presignTarget));
            }
            if (report.getS3().isPathStyleAccess()) {
                builder.serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build());
            }
            try {
                return builder.build();
            } catch (RuntimeException e) {
                throw new IllegalStateException("Failed to build an S3 presigner for nabeh.report: " + e.getMessage(),
                        e);
            }
        }

        private static void applyEndpoint(S3ClientBuilder builder, Report report) {
            String region = resolveRegion(report);
            if (region != null) {
                builder.region(Region.of(region));
            }
            if (report.getS3().getEndpoint() != null && !report.getS3().getEndpoint().isBlank()) {
                builder.endpointOverride(URI.create(report.getS3().getEndpoint()));
            }
            if (report.getS3().isPathStyleAccess()) {
                builder.serviceConfiguration(configuration -> configuration.pathStyleAccessEnabled(true));
            }
        }

        private static String resolveRegion(Report report) {
            String region = report.getS3().getRegion();
            if (region != null && !region.isBlank()) {
                return region;
            }
            String envRegion = System.getenv("AWS_REGION");
            if (envRegion != null && !envRegion.isBlank()) {
                return envRegion;
            }
            // MinIO and most local S3-compatible endpoints ignore the region but require one.
            if (hasEndpoint(report)) {
                return "us-east-1";
            }
            return null;
        }

        private static boolean hasEndpoint(Report report) {
            String endpoint = report.getS3().getEndpoint();
            if (endpoint != null && !endpoint.isBlank()) {
                return true;
            }
            String presignEndpoint = report.getS3().getPresignEndpoint();
            return presignEndpoint != null && !presignEndpoint.isBlank();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingClass(S3_CLIENT_CLASS)
    @Conditional(S3RequestedCondition.class)
    static class MissingS3SdkConfiguration {

        @Bean
        @ConditionalOnMissingBean(ReportStorage.class)
        ReportStorage nabehReportMissingS3Sdk() {
            throw new IllegalStateException("nabeh.report.storage.type=s3 requires the AWS SDK v2 S3 dependency "
                    + "(software.amazon.awssdk:s3) on the runtime classpath");
        }
    }

    /**
     * True when the configuration selects S3 either explicitly or through {@code storage-type=auto} with a bucket
     * configured.
     */
    static final class S3RequestedCondition implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Environment environment = context.getEnvironment();
            String type = environment.getProperty("nabeh.report.storage.type", "auto");
            String bucket = environment.getProperty("nabeh.report.s3.bucket", "");
            return "s3".equalsIgnoreCase(type)
                    || ("auto".equalsIgnoreCase(type) && bucket != null && !bucket.isBlank());
        }
    }

    /**
     * The local backend is the default and is active whenever S3 is not requested.
     */
    static final class LocalStorageCondition implements Condition {
        private final S3RequestedCondition s3 = new S3RequestedCondition();

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return !s3.matches(context, metadata);
        }
    }
}
