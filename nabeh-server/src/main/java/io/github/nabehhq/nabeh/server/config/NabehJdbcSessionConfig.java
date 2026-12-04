package io.github.nabehhq.nabeh.server.config;

import java.sql.DatabaseMetaData;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.support.GenericConversionService;
import org.springframework.core.serializer.support.DeserializingConverter;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.jdbc.support.MetaDataAccessException;
import org.springframework.jdbc.support.SQLErrorCodeSQLExceptionTranslator;
import org.springframework.jdbc.support.lob.DefaultLobHandler;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.session.config.SessionRepositoryCustomizer;
import org.springframework.session.config.annotation.web.http.EnableSpringHttpSession;
import org.springframework.session.jdbc.Db2JdbcIndexedSessionRepositoryCustomizer;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.session.jdbc.MySqlJdbcIndexedSessionRepositoryCustomizer;
import org.springframework.session.jdbc.OracleJdbcIndexedSessionRepositoryCustomizer;
import org.springframework.session.jdbc.PostgreSqlJdbcIndexedSessionRepositoryCustomizer;
import org.springframework.session.jdbc.SqlServerJdbcIndexedSessionRepositoryCustomizer;
import org.springframework.session.security.SpringSessionBackedSessionRegistry;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.persistence.NabehStoreConfigurationException;
import liquibase.integration.spring.SpringLiquibase;

/**
 * Cluster-wide {@code HttpSession} in JDBC, so a login performed on one Nabeh replica is valid on every other one
 * without requiring Redis.
 * <p>
 * Opt-in with {@code nabeh.session.store=jdbc}. Reuses Nabeh's writable persistence {@link DataSource}
 * ({@code nabeh.persistence.jdbc.*} / {@code nabehPersistenceDataSource}) and never touches the read-only analytics
 * {@code nabehDataSource}. When {@code nabeh.liquibase.enabled=true} (the server default), the {@code SPRING_SESSION}
 * and {@code SPRING_SESSION_ATTRIBUTES} tables are created automatically through the {@code session-jdbc} Liquibase
 * context.
 * <p>
 * Uses {@link EnableSpringHttpSession} rather than {@code @EnableJdbcHttpSession} so the session store binds directly
 * to the resolved persistence pool without registering an extra {@link DataSource} or transaction manager bean that
 * would interfere with application auto-configuration.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "nabeh.session.store", havingValue = "jdbc")
@EnableSpringHttpSession
public class NabehJdbcSessionConfig {

    private static final Logger log = LoggerFactory.getLogger(NabehJdbcSessionConfig.class);

    @Bean
    JdbcIndexedSessionRepository nabehSessionRepository(
            ObjectProvider<NabehPersistenceDataSources> persistenceDataSources, ListableBeanFactory beanFactory,
            ObjectProvider<SpringLiquibase> liquibaseProvider,
            ObjectProvider<SessionRepositoryCustomizer<JdbcIndexedSessionRepository>> customizers,
            @Value("${server.servlet.session.timeout:30m}") Duration timeout) {
        DataSource dataSource = resolveDataSource(persistenceDataSources, beanFactory);
        // Ensure Liquibase migrations (context session-jdbc) complete before the repository's cleanup scheduler starts.
        liquibaseProvider.forEach(ignored -> {
        });

        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.setExceptionTranslator(new SQLErrorCodeSQLExceptionTranslator(dataSource));
        jdbcTemplate.afterPropertiesSet();

        DataSourceTransactionManager transactionManager = new DataSourceTransactionManager(dataSource);
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactionTemplate.afterPropertiesSet();

        JdbcIndexedSessionRepository repository = new JdbcIndexedSessionRepository(jdbcTemplate, transactionTemplate);
        repository.setDefaultMaxInactiveInterval(timeout);
        repository.setConversionService(createConversionService(resolveClassLoader(beanFactory)));
        applyDatabaseDefaults(repository, dataSource);
        customizers.orderedStream().forEach(customizer -> customizer.customize(repository));
        return repository;
    }

    @Bean
    CookieSerializer nabehSessionCookieSerializer(
            @Value("${server.servlet.session.cookie.secure:false}") boolean secure) {
        return NabehSessionCookies.defaultSerializer(secure);
    }

    /**
     * Makes {@code maximumSessions} count sessions across the whole cluster instead of per replica.
     */
    @Bean
    SessionRegistry nabehSessionRegistry(JdbcIndexedSessionRepository repository) {
        return new SpringSessionBackedSessionRegistry<>(repository);
    }

    private static DataSource resolveDataSource(ObjectProvider<NabehPersistenceDataSources> persistenceDataSources,
            ListableBeanFactory beanFactory) {
        NabehPersistenceDataSources shared = persistenceDataSources.getIfAvailable();
        if (shared != null) {
            return shared.shared();
        }
        if (beanFactory.containsBean(NabehPersistenceDataSources.PERSISTENCE_DATASOURCE_BEAN)) {
            DataSource declared = beanFactory.getBean(NabehPersistenceDataSources.PERSISTENCE_DATASOURCE_BEAN,
                    DataSource.class);
            verifyNotReadOnlyPool(beanFactory, declared, NabehPersistenceDataSources.PERSISTENCE_DATASOURCE_BEAN);
            return declared;
        }
        List<String> candidates = new ArrayList<>();
        for (String name : beanFactory.getBeanNamesForType(DataSource.class, true, false)) {
            if (!NabehPersistenceDataSources.READ_ONLY_DATASOURCE_BEAN.equals(name)
                    && !NabehPersistenceDataSources.PERSISTENCE_DATASOURCE_BEAN.equals(name)) {
                candidates.add(name);
            }
        }
        if (candidates.isEmpty()) {
            throw new NabehStoreConfigurationException(
                    "nabeh.session.store=jdbc requires a writable persistence DataSource. "
                            + "Set nabeh.persistence.jdbc.url, or declare a writable DataSource bean. "
                            + "The read-only nabehDataSource pool is never used for sessions.");
        }
        String selected = candidates.size() == 1 ? candidates.get(0) : selectPrimaryOrFail(beanFactory, candidates);
        DataSource dataSource = beanFactory.getBean(selected, DataSource.class);
        verifyNotReadOnlyPool(beanFactory, dataSource, selected);
        return dataSource;
    }

    private static String selectPrimaryOrFail(ListableBeanFactory beanFactory, List<String> candidates) {
        if (beanFactory instanceof ConfigurableListableBeanFactory listable) {
            String primary = null;
            for (String candidate : candidates) {
                if (listable.getBeanDefinition(candidate).isPrimary()) {
                    if (primary != null) {
                        throw new NabehStoreConfigurationException(
                                "Multiple @Primary DataSource beans are candidates for nabeh.session.store=jdbc: "
                                        + primary + ", " + candidate + ". Set nabeh.persistence.jdbc.url.");
                    }
                    primary = candidate;
                }
            }
            if (primary != null) {
                return primary;
            }
        }
        throw new NabehStoreConfigurationException(
                "Multiple DataSource beans are candidates for " + "nabeh.session.store=jdbc: "
                        + String.join(", ", candidates) + ". Set nabeh.persistence.jdbc.url or mark one as @Primary.");
    }

    private static void verifyNotReadOnlyPool(ListableBeanFactory beanFactory, DataSource dataSource, String beanName) {
        if (!beanFactory.containsBean(NabehPersistenceDataSources.READ_ONLY_DATASOURCE_BEAN)) {
            return;
        }
        Object readOnly = beanFactory.getBean(NabehPersistenceDataSources.READ_ONLY_DATASOURCE_BEAN);
        if (readOnly == dataSource) {
            throw new NabehStoreConfigurationException("nabeh.session.store=jdbc resolved to the read-only "
                    + NabehPersistenceDataSources.READ_ONLY_DATASOURCE_BEAN + " DataSource (" + beanName
                    + "). Configure a separate writable target.");
        }
    }

    private static ClassLoader resolveClassLoader(ListableBeanFactory beanFactory) {
        if (beanFactory instanceof ConfigurableBeanFactory configurable && configurable.getBeanClassLoader() != null) {
            return configurable.getBeanClassLoader();
        }
        return NabehJdbcSessionConfig.class.getClassLoader();
    }

    private static GenericConversionService createConversionService(ClassLoader classLoader) {
        GenericConversionService conversionService = new GenericConversionService();
        conversionService.addConverter(Object.class, byte[].class, new SerializingConverter());
        conversionService.addConverter(byte[].class, Object.class, new DeserializingConverter(classLoader));
        return conversionService;
    }

    private static void applyDatabaseDefaults(JdbcIndexedSessionRepository repository, DataSource dataSource) {
        String productName;
        try {
            productName = JdbcUtils.extractDatabaseMetaData(dataSource, DatabaseMetaData::getDatabaseProductName);
        } catch (MetaDataAccessException ex) {
            log.debug("Could not detect JDBC session database product name; using generic SQL statements.", ex);
            return;
        }
        if (productName == null || productName.isBlank()) {
            return;
        }
        String common = JdbcUtils.commonDatabaseName(productName);
        String combined = (productName + " " + (common != null ? common : "")).toLowerCase(Locale.ROOT);
        if (combined.contains("mysql") || combined.contains("mariadb")) {
            new MySqlJdbcIndexedSessionRepositoryCustomizer().customize(repository);
        } else if (combined.contains("postgres")) {
            new PostgreSqlJdbcIndexedSessionRepositoryCustomizer().customize(repository);
        } else if (combined.contains("oracle")) {
            DefaultLobHandler lobHandler = new DefaultLobHandler();
            lobHandler.setCreateTemporaryLob(true);
            repository.setLobHandler(lobHandler);
            new OracleJdbcIndexedSessionRepositoryCustomizer().customize(repository);
        } else if (combined.contains("sql server") || combined.contains("ms-sql") || combined.contains("sqlserver")) {
            new SqlServerJdbcIndexedSessionRepositoryCustomizer().customize(repository);
        } else if (combined.contains("db2")) {
            new Db2JdbcIndexedSessionRepositoryCustomizer().customize(repository);
        }
    }
}
