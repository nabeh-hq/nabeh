package io.github.nabehhq.nabeh.autoconfigure;

import java.io.InputStream;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import io.github.nabehhq.nabeh.actuator.DatabasePrivilegeHolder;
import io.github.nabehhq.nabeh.api.SemanticLayerException;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.executor.StartupProbeResult;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticModelLoader;
import io.github.nabehhq.nabeh.observe.NabehObservingDataSource;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.micrometer.observation.ObservationRegistry;

/**
 * Datasource concerns: read-only pool, semantic model, query executor and startup probe.
 */
@Configuration(proxyBeanMethods = false)
class NabehDatasourceConfiguration {

    private static final Logger log = LoggerFactory.getLogger(NabehDatasourceConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public DatabasePrivilegeHolder databasePrivilegeHolder() {
        return new DatabasePrivilegeHolder();
    }

    @Bean(name = "nabehDataSource", destroyMethod = "close")
    @ConditionalOnMissingBean(name = "nabehDataSource")
    @ConditionalOnProperty(prefix = "nabeh.datasource", name = "url")
    public DataSource nabehDataSource(NabehProperties properties,
            ObjectProvider<ObservationRegistry> observationRegistry) {
        var dsProps = properties.getDatasource();
        HikariConfig config = new HikariConfig();
        config.setPoolName("nabeh-reader-pool");
        config.setJdbcUrl(dsProps.getUrl());
        if (dsProps.getUsername() != null) {
            config.setUsername(dsProps.getUsername());
        }
        if (dsProps.getPassword() != null) {
            config.setPassword(dsProps.getPassword());
        }
        if (dsProps.getDriverClassName() != null && !dsProps.getDriverClassName().isBlank()) {
            config.setDriverClassName(dsProps.getDriverClassName());
        }
        config.setMaximumPoolSize(dsProps.getMaximumPoolSize());
        config.setConnectionTimeout(dsProps.getConnectionTimeout().toMillis());
        config.setReadOnly(true);

        return new NabehObservingDataSource(new HikariDataSource(config), observationRegistry);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(name = "nabehDataSource")
    public SemanticModel nabehSemanticModel(NabehProperties properties, ResourceLoader resourceLoader) {
        String location = properties.getSemantic().getFiles();
        Resource resource = resourceLoader.getResource(location);
        if (!resource.exists()) {
            throw new SemanticLayerException("Configured semantic layer file does not exist at location: " + location);
        }

        try (InputStream in = resource.getInputStream()) {
            return new SemanticModelLoader().load(in);
        } catch (Exception e) {
            throw new SemanticLayerException("Failed to load semantic layer from: " + location + " - " + e.getMessage(),
                    e);
        }
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(name = "nabehDataSource")
    public ReadOnlyQueryExecutor nabehReadOnlyQueryExecutor(@Qualifier("nabehDataSource") DataSource nabehDataSource,
            NabehProperties properties) {
        return new ReadOnlyQueryExecutor(nabehDataSource, (int) properties.getQuery().getStatementTimeout().toSeconds(),
                properties.getQuery().getMaxRows(), properties.getQuery().getMaxBytes());
    }

    @Bean
    @ConditionalOnBean(ReadOnlyQueryExecutor.class)
    public ApplicationRunner nabehStartupProbeRunner(ReadOnlyQueryExecutor executor, SemanticModel semanticModel,
            DatabasePrivilegeHolder privilegeHolder) {
        return args -> {
            StartupProbeResult connProbe = executor.probeConnectivity();
            if (connProbe.connected()) {
                StartupProbeResult privProbe = executor.probePrivileges(semanticModel.dialect());
                privilegeHolder.set(privProbe);
                log.info("Nabeh connected to database (readOnlyEnforced={})", privProbe.readOnlyEnforced());
                if (privProbe.warning() != null) {
                    log.warn("Nabeh Security Notice: {}", privProbe.warning());
                }
            } else {
                privilegeHolder.set(connProbe);
                log.warn("Nabeh startup database connectivity check failed: {}", connProbe.warning());
            }
        };
    }
}
