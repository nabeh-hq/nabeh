package io.github.nabehhq.nabeh.autoconfigure;

import javax.sql.DataSource;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import io.github.nabehhq.nabeh.cache.PgVectorNabehQueryCache;
import io.github.nabehhq.nabeh.core.cache.NabehQueryCache;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.persistence.NabehStoreConfigurationException;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import tools.jackson.databind.ObjectMapper;

@AutoConfiguration(before = NabehAutoConfiguration.class)
@ConditionalOnClass(name = "org.springframework.ai.vectorstore.pgvector.PgVectorStore")
@ConditionalOnProperty(prefix = "nabeh", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.cache", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.cache", name = "store", havingValue = "jdbc")
@EnableConfigurationProperties(NabehProperties.class)
public class NabehPgVectorQueryCacheAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(NabehQueryCache.class)
    public NabehQueryCache nabehPgVectorQueryCache(NabehProperties properties, NabehPersistenceDataSources dataSources,
            ObjectProvider<EmbeddingModel> embeddingModelProvider, ObjectProvider<ObjectMapper> objectMapperProvider) {
        var cacheProps = properties.getCache();
        boolean semanticEnabled = cacheProps.getSemantic() != null && cacheProps.getSemantic().isEnabled();
        EmbeddingModel embeddingModel = embeddingModelProvider.getIfAvailable();
        if (semanticEnabled && embeddingModel == null) {
            throw new NabehStoreConfigurationException(
                    "nabeh.cache.store=jdbc with semantic caching enabled requires an EmbeddingModel. "
                            + "Provide one or set nabeh.cache.semantic.enabled=false");
        }
        if (semanticEnabled) {
            try {
                Class.forName("org.springframework.ai.vectorstore.pgvector.PgVectorStore");
            } catch (ClassNotFoundException ex) {
                throw new NabehStoreConfigurationException(
                        "nabeh.cache.store=jdbc with semantic caching enabled requires spring-ai-pgvector-store on the classpath.",
                        ex);
            }
        }

        DataSource dataSource;
        try {
            dataSource = dataSources.shared();
        } catch (Exception ex) {
            throw new NabehStoreConfigurationException(
                    "nabeh.cache.store=jdbc requires a writable Nabeh persistence DataSource. Set nabeh.persistence.jdbc.url.",
                    ex);
        }

        // Validate against schema index tables if needed
        ObjectMapper objectMapper = objectMapperProvider.getIfAvailable(() -> new ObjectMapper());
        String vectorTable = cacheProps.getJdbc().getTable();
        String entryTable = cacheProps.getJdbc().getEntryTable();

        return new PgVectorNabehQueryCache(dataSource, embeddingModel, vectorTable, entryTable,
                cacheProps.getExpireAfter(), semanticEnabled,
                cacheProps.getSemantic() == null ? 0.95 : cacheProps.getSemantic().getSimilarityThreshold(),
                cacheProps.getJdbc().isInitializeSchema(), objectMapper);
    }
}
