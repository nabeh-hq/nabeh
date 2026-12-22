package io.github.nabehhq.nabeh.savedquery.autoconfigure;

import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.i18n.CallerLocaleResolver;
import io.github.nabehhq.nabeh.i18n.MessageCatalog;
import io.github.nabehhq.nabeh.notification.NotificationService;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRepository;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.Report;
import io.github.nabehhq.nabeh.report.ReportGenerationService;
import io.github.nabehhq.nabeh.report.autoconfigure.NabehReportAutoConfiguration;
import io.github.nabehhq.nabeh.report.repository.ReportMetadataRepository;
import io.github.nabehhq.nabeh.savedquery.NabehSavedQueryController;
import io.github.nabehhq.nabeh.savedquery.NabehSavedQueryControllerAdvice;
import io.github.nabehhq.nabeh.savedquery.NabehScheduleController;
import io.github.nabehhq.nabeh.savedquery.SavedQueryService;
import io.github.nabehhq.nabeh.savedquery.repository.InMemorySavedQueryRepository;
import io.github.nabehhq.nabeh.savedquery.repository.InMemoryScheduleRepository;
import io.github.nabehhq.nabeh.savedquery.repository.JdbcSavedQueryRepository;
import io.github.nabehhq.nabeh.savedquery.repository.JdbcScheduleRepository;
import io.github.nabehhq.nabeh.savedquery.repository.SavedQueryRepository;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRepository;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleCompiler;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleService;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleTicker;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;

/**
 * Auto-configuration for saved-query favorites. Active only when {@code nabeh.report.enabled=true} and ordered after
 * the report configuration, so the report service, its metadata store, and the caller resolver all exist before the
 * favorite service is built.
 * <p>
 * The tracker wiring is lazy on purpose: {@code ReportGenerationService} receives an
 * {@code ObjectProvider<SavedQueryRunTracker>} and resolves the {@link SavedQueryService} only when a run reaches a
 * terminal state, which is what makes the bean-order cycle (service → report service → tracker) safe.
 */
@AutoConfiguration(after = NabehReportAutoConfiguration.class)
@ConditionalOnProperty(prefix = "nabeh.report", name = "enabled", havingValue = "true", matchIfMissing = false)
@EnableConfigurationProperties(NabehProperties.class)
public class NabehSavedQueryAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(NabehSavedQueryAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean(SavedQueryRepository.class)
    public SavedQueryRepository nabehSavedQueryRepository(NabehProperties properties,
            NabehPersistenceDataSources persistenceDataSources) {
        // Favorites live in the same store as report metadata: one shared schema
        // and one shared availability story.
        Report report = properties.getReport();
        String store = report.getMetadata().getStore();
        if ("auto".equals(store)) {
            store = persistenceDataSources.shared() != null ? "jdbc" : "memory";
        }
        if ("jdbc".equals(store)) {
            DataSource dataSource = persistenceDataSources.shared();
            if (dataSource == null) {
                throw new IllegalStateException(
                        "nabeh.report.metadata.store=jdbc but no writable DataSource is resolvable");
            }
            return new JdbcSavedQueryRepository(dataSource);
        }
        return new InMemorySavedQueryRepository();
    }

    @Bean
    @ConditionalOnMissingBean(ScheduleRepository.class)
    public ScheduleRepository nabehScheduleRepository(SavedQueryRepository favorites, NabehProperties properties,
            NabehPersistenceDataSources persistenceDataSources,
            ObjectProvider<NotificationDeliveryRepository> deliveryRepository) {
        if (favorites instanceof JdbcSavedQueryRepository) {
            return new JdbcScheduleRepository(persistenceDataSources.shared(), deliveryRepository);
        }
        return new InMemoryScheduleRepository(favorites, deliveryRepository);
    }

    @Bean
    @ConditionalOnMissingBean(SavedQueryService.class)
    public SavedQueryService nabehSavedQueryService(SavedQueryRepository repository, SqlPlanner planner,
            ReportGenerationService reportService, NabehProperties properties, NabehCallerResolver callerResolver,
            SemanticModel semanticModel, ScheduleRepository schedules) {
        return new SavedQueryService(repository, planner, reportService, properties, callerResolver, semanticModel,
                schedules);
    }

    /**
     * Startup ordering (§6.5): the report runner marks orphans failed and sweeps expired reports first, then this
     * runner verifies both schemas and reconciles the favorites' run state against the report table —
     * {@code failOrphans → sweepExpired → reconcileLastRuns}.
     * <p>
     * Runs after {@code nabehReportStartupRunner}: both runners are unordered {@link ApplicationRunner}s, so their
     * relative order is the stable bean registration order, which the {@code after =} on this class guarantees to
     * follow the report configuration.
     */
    @Bean
    public ApplicationRunner nabehSavedQueryStartupRunner(ReportMetadataRepository reportRepository,
            SavedQueryRepository savedQueryRepository, ScheduleRepository scheduleRepository,
            SavedQueryService savedQueryService) {
        return args -> {
            if (savedQueryRepository instanceof InMemorySavedQueryRepository) {
                log.warn("nabeh.saved-queries: using the in-memory store; favorites are"
                        + " per-process and are lost on restart. Schedules fire only inside this"
                        + " process and are lost on restart. Set nabeh.report.metadata.store=jdbc"
                        + " (or configure nabeh.persistence.*) to share them.");
            }

            int stale = savedQueryService.reconcileLastRuns(Instant.now());
            if (stale > 0) {
                log.info("Nabeh saved-query startup reconciliation marked {} stale runs FAILED", stale);
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "nabeh.web", name = "enabled", havingValue = "true", matchIfMissing = true)
    public NabehSavedQueryController nabehSavedQueryController(SavedQueryService service, ScheduleService schedules,
            NabehCallerResolver callerResolver, NabehProperties properties) {
        return new NabehSavedQueryController(service, schedules, callerResolver, properties.getWeb().getPath());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "nabeh.web", name = "enabled", havingValue = "true", matchIfMissing = true)
    public NabehScheduleController nabehScheduleController(ScheduleService schedules,
            NabehCallerResolver callerResolver, NabehProperties properties) {
        return new NabehScheduleController(schedules, callerResolver, properties.getWeb().getPath());
    }

    @Bean
    @ConditionalOnMissingBean(ScheduleCompiler.class)
    public ScheduleCompiler nabehScheduleCompiler(MessageCatalog messageCatalog) {
        return new ScheduleCompiler(messageCatalog);
    }

    @Bean
    @ConditionalOnMissingBean(ScheduleService.class)
    public ScheduleService nabehScheduleService(ScheduleRepository schedules, SavedQueryRepository repository,
            ReportMetadataRepository reportRepository, ReportGenerationService reportService, SqlPlanner planner,
            ScheduleCompiler compiler, NabehProperties properties, NabehCallerResolver callerResolver,
            ObjectProvider<MeterRegistry> meterRegistry, ObjectProvider<ObservationRegistry> observationRegistry,
            ObjectProvider<NotificationService> notifications, LocaleRegistry localeRegistry,
            CallerLocaleResolver callerLocaleResolver) {
        return new ScheduleService(schedules, repository, reportRepository, reportService, planner, compiler,
                properties, callerResolver, meterRegistry.getIfAvailable(),
                observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP), notifications, localeRegistry,
                callerLocaleResolver);
    }

    @Bean
    @ConditionalOnMissingBean(ScheduleTicker.class)
    @ConditionalOnProperty(prefix = "nabeh.report.schedule", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ScheduleTicker nabehScheduleTicker(ScheduleService scheduleService) {
        return new ScheduleTicker(scheduleService);
    }

    @Bean(destroyMethod = "shutdownNow")
    @ConditionalOnProperty(prefix = "nabeh.report.schedule", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ScheduledExecutorService nabehScheduleTickExecutor() {
        return Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "nabeh-schedule-tick");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Fixed delay after the report sweep is already registered. The first fire waits one tick so startup itself never
     * admits a slot.
     */
    @Bean
    @ConditionalOnProperty(prefix = "nabeh.report.schedule", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ApplicationRunner nabehScheduleTickRunner(ScheduleTicker ticker,
            ScheduledExecutorService nabehScheduleTickExecutor, NabehProperties properties) {
        return args -> {
            long delay = properties.getReport().getSchedule().getTick().toMillis();
            nabehScheduleTickExecutor.scheduleWithFixedDelay(() -> {
                try {
                    ticker.tick();
                } catch (RuntimeException e) {
                    log.warn("Schedule tick failed ({}): {}", e.getClass().getSimpleName(), e.getMessage());
                }
            }, delay, delay, TimeUnit.MILLISECONDS);
        };
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "nabeh.web", name = "enabled", havingValue = "true", matchIfMissing = true)
    public NabehSavedQueryControllerAdvice nabehSavedQueryControllerAdvice() {
        return new NabehSavedQueryControllerAdvice();
    }
}
