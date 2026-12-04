package io.github.nabehhq.nabeh.actuator;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

import io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.linking.SchemaIndexCoordinator;
import io.github.nabehhq.nabeh.properties.NabehProperties;

/**
 * Auto-configuration for Nabeh Actuator health indicators and monitoring. Runs after {@link NabehAutoConfiguration}
 * when Actuator's HealthIndicator is on the classpath.
 */
@AutoConfiguration(after = NabehAutoConfiguration.class)
@ConditionalOnClass(name = "org.springframework.boot.health.contributor.HealthIndicator")
@ConditionalOnBean(name = "nabehDataSource")
public class NabehActuatorAutoConfiguration {

    @Bean(name = "nabehHealthIndicator")
    @ConditionalOnMissingBean(name = "nabehHealthIndicator")
    public NabehHealthIndicator nabehHealthIndicator(ReadOnlyQueryExecutor executor, SemanticModel semanticModel,
            ObjectProvider<DatabasePrivilegeHolder> privilegeHolderProvider,
            ObjectProvider<SchemaIndexCoordinator> coordinatorProvider, NabehProperties properties) {
        return new NabehHealthIndicator(executor, semanticModel, privilegeHolderProvider.getIfAvailable(),
                properties.getDatasource().isRequireReadOnly(), coordinatorProvider.getIfAvailable());
    }
}
