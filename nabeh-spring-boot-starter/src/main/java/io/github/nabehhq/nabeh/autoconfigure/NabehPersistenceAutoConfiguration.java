package io.github.nabehhq.nabeh.autoconfigure;

import javax.sql.DataSource;

import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationPropertiesBinding;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.convert.converter.Converter;

import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;
import io.github.nabehhq.nabeh.core.feedback.NabehFeedbackRepository;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import io.github.nabehhq.nabeh.persistence.JdbcNabehConversationMemory;
import io.github.nabehhq.nabeh.persistence.JdbcNabehFeedbackRepository;
import io.github.nabehhq.nabeh.persistence.JdbcPaginationCursorStore;
import io.github.nabehhq.nabeh.persistence.JdbcSchemaGenerationMarker;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceValidator;
import io.github.nabehhq.nabeh.persistence.SchemaGenerationMarker;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.NabehStoreType;

/**
 * JDBC persistence for conversation memory, feedback and the schema generation marker.
 * <p>
 * One optional writable DataSource is shared by these features; see {@link NabehPersistenceDataSources} for the
 * resolution order.
 */
@AutoConfiguration(before = NabehAutoConfiguration.class)
@ConditionalOnProperty(prefix = "nabeh", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(NabehProperties.class)
public class NabehPersistenceAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public NabehPersistenceDataSources nabehPersistenceDataSources(NabehProperties properties,
            ListableBeanFactory beanFactory) {
        return new NabehPersistenceDataSources(properties, beanFactory);
    }

    /**
     * The shared writable pool, exposed for hosts and for tests. Only declared when a persistence URL is configured;
     * otherwise the application datasource is used directly.
     */
    @Bean(name = NabehPersistenceDataSources.PERSISTENCE_DATASOURCE_BEAN, destroyMethod = "")
    @ConditionalOnMissingBean(name = NabehPersistenceDataSources.PERSISTENCE_DATASOURCE_BEAN)
    @ConditionalOnProperty(prefix = "nabeh.persistence.jdbc", name = "url")
    public DataSource nabehPersistenceDataSource(NabehPersistenceDataSources dataSources) {
        return dataSources.sharedFromProperties();
    }

    /**
     * Binds store selectors using the documented rules: trimmed, lower-cased, empty means {@code memory}, and an
     * unknown token fails startup.
     */
    @Bean
    @ConfigurationPropertiesBinding
    public Converter<String, NabehStoreType> nabehStoreTypeConverter() {
        return NabehStoreType::from;
    }

    @Bean
    @ConditionalOnMissingBean(NabehConversationMemory.class)
    @ConditionalOnProperty(prefix = "nabeh.memory", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnProperty(prefix = "nabeh.memory", name = "store", havingValue = "jdbc")
    public NabehConversationMemory nabehJdbcConversationMemory(NabehProperties properties,
            NabehPersistenceDataSources dataSources) {
        return new JdbcNabehConversationMemory(dataSources.shared(), properties.getMemory().getMaxTurns(),
                properties.getMemory().getExpireAfter());
    }

    @Bean
    @ConditionalOnMissingBean(NabehFeedbackRepository.class)
    @ConditionalOnProperty(prefix = "nabeh.feedback", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnProperty(prefix = "nabeh.feedback", name = "store", havingValue = "jdbc")
    public NabehFeedbackRepository nabehJdbcFeedbackRepository(NabehProperties properties,
            NabehPersistenceDataSources dataSources) {
        return new JdbcNabehFeedbackRepository(dataSources.shared(), properties.getFeedback().getMaxEntries());
    }

    @Bean
    @ConditionalOnMissingBean(SchemaGenerationMarker.class)
    @ConditionalOnProperty(prefix = "nabeh.schema-linking", name = "store", havingValue = "jdbc")
    @Conditional(OnSchemaLinkingActiveCondition.class)
    public SchemaGenerationMarker nabehJdbcSchemaGenerationMarker(NabehPersistenceDataSources dataSources) {
        return new JdbcSchemaGenerationMarker(dataSources.shared());
    }

    @Bean
    @ConditionalOnMissingBean(PaginationCursorStore.class)
    @ConditionalOnProperty(prefix = "nabeh.continuation", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnExpression("'${nabeh.continuation.store:auto}'.trim().equalsIgnoreCase('jdbc') "
            + "|| ('${nabeh.continuation.store:auto}'.trim().equalsIgnoreCase('auto') "
            + "&& '${nabeh.memory.store:memory}'.trim().equalsIgnoreCase('jdbc'))")
    public PaginationCursorStore nabehJdbcPaginationCursorStore(NabehPersistenceDataSources dataSources) {
        return new JdbcPaginationCursorStore(dataSources.shared());
    }

    @Bean
    public NabehPersistenceValidator nabehPersistenceValidator(ApplicationContext applicationContext,
            NabehProperties properties) {
        return new NabehPersistenceValidator(applicationContext, properties);
    }
}
