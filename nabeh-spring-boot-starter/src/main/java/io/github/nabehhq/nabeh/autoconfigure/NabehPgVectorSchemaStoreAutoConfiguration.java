package io.github.nabehhq.nabeh.autoconfigure;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.SchemaLinking;

/**
 * pgvector schema index, selected with {@code nabeh.schema-linking.store=jdbc}.
 * <p>
 * Runs before {@link NabehAutoConfiguration} so the shared-store bean wins over the in-memory default. Column names and
 * id type stay at Spring AI's defaults.
 */
@AutoConfiguration(afterName = { "org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingAutoConfiguration",
        "org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration",
        "org.springframework.ai.model.mistralai.autoconfigure.MistralAiEmbeddingAutoConfiguration",
        "org.springframework.ai.model.transformers.autoconfigure.TransformersEmbeddingModelAutoConfiguration",
        "org.springframework.ai.model.vertexai.autoconfigure.embedding.VertexAiTextEmbeddingAutoConfiguration",
        "org.springframework.ai.model.vertexai.autoconfigure.embedding.VertexAiMultiModalEmbeddingAutoConfiguration",
        "org.springframework.ai.model.bedrock.titan.autoconfigure.BedrockTitanEmbeddingAutoConfiguration",
        "org.springframework.ai.model.bedrock.cohere.autoconfigure.BedrockCohereEmbeddingAutoConfiguration",
        "org.springframework.ai.model.postgresml.autoconfigure.PostgresMlEmbeddingAutoConfiguration",
        "org.springframework.ai.model.google.genai.autoconfigure.embedding.GoogleGenAiTextEmbeddingAutoConfiguration" }, before = NabehAutoConfiguration.class)
@ConditionalOnClass(name = "org.springframework.ai.vectorstore.pgvector.PgVectorStore")
@ConditionalOnProperty(prefix = "nabeh", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.schema-linking", name = "store", havingValue = "jdbc")
@Conditional(OnSchemaLinkingActiveCondition.class)
@EnableConfigurationProperties(NabehProperties.class)
public class NabehPgVectorSchemaStoreAutoConfiguration {

    @Bean(name = "nabehSchemaVectorStore")
    @ConditionalOnMissingBean(name = "nabehSchemaVectorStore")
    @ConditionalOnBean(EmbeddingModel.class)
    public VectorStore nabehSchemaVectorStore(EmbeddingModel embeddingModel, NabehPersistenceDataSources dataSources,
            NabehProperties properties) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSources.shared());
        SchemaLinking schemaLinking = properties.getSchemaLinking();
        return PgVectorStore.builder(jdbcTemplate, embeddingModel).vectorTableName(schemaLinking.getJdbc().getTable())
                .dimensions(embeddingModel.dimensions()).distanceType(PgVectorStore.PgDistanceType.COSINE_DISTANCE)
                .indexType(PgVectorStore.PgIndexType.HNSW).initializeSchema(schemaLinking.isInitializeSchema()).build();
    }
}
