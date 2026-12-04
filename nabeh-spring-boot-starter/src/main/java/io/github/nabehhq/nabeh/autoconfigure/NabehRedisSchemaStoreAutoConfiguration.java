package io.github.nabehhq.nabeh.autoconfigure;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.redis.RedisVectorStore;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import io.github.nabehhq.nabeh.persistence.NabehRedisClientHolder;
import io.github.nabehhq.nabeh.persistence.NabehRedisConnectionProvider;
import io.github.nabehhq.nabeh.persistence.RedisSchemaGenerationMarker;
import io.github.nabehhq.nabeh.persistence.SchemaGenerationMarker;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.SchemaLinking;
import redis.clients.jedis.RedisClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Redis schema index, selected with {@code nabeh.schema-linking.store=redis}.
 * <p>
 * The index and marker share {@code nabeh.persistence.redis.*} or a host
 * {@link RedisClient}/{@code RedisConnectionFactory}.
 */
@AutoConfiguration(before = NabehAutoConfiguration.class, afterName = {
        "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration",
        "org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingAutoConfiguration",
        "org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration",
        "org.springframework.ai.model.mistralai.autoconfigure.MistralAiEmbeddingAutoConfiguration",
        "org.springframework.ai.model.transformers.autoconfigure.TransformersEmbeddingModelAutoConfiguration",
        "org.springframework.ai.model.vertexai.autoconfigure.embedding.VertexAiTextEmbeddingAutoConfiguration",
        "org.springframework.ai.model.vertexai.autoconfigure.embedding.VertexAiMultiModalEmbeddingAutoConfiguration",
        "org.springframework.ai.model.bedrock.titan.autoconfigure.BedrockTitanEmbeddingAutoConfiguration",
        "org.springframework.ai.model.bedrock.cohere.autoconfigure.BedrockCohereEmbeddingAutoConfiguration",
        "org.springframework.ai.model.postgresml.autoconfigure.PostgresMlEmbeddingAutoConfiguration",
        "org.springframework.ai.model.google.genai.autoconfigure.embedding.GoogleGenAiTextEmbeddingAutoConfiguration" })
@ConditionalOnClass(name = { "org.springframework.ai.vectorstore.redis.RedisVectorStore",
        "redis.clients.jedis.RedisClient", "org.springframework.data.redis.core.StringRedisTemplate" })
@ConditionalOnProperty(prefix = "nabeh", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.schema-linking", name = "store", havingValue = "redis")
@Conditional(OnSchemaLinkingActiveCondition.class)
@EnableConfigurationProperties(NabehProperties.class)
public class NabehRedisSchemaStoreAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public NabehRedisConnectionProvider nabehRedisConnectionProvider(NabehProperties properties,
            ListableBeanFactory beanFactory) {
        return new NabehRedisConnectionProvider(properties, beanFactory);
    }

    @Bean
    @ConditionalOnMissingBean
    public NabehRedisClientHolder nabehRedisClientHolder(NabehProperties properties,
            ObjectProvider<RedisClient> redisClients, ObjectProvider<RedisConnectionFactory> redisConnectionFactories) {
        return new NabehRedisClientHolder(properties, redisClients.getIfAvailable(),
                redisConnectionFactories.getIfAvailable());
    }

    @Bean(name = "nabehSchemaVectorStore")
    @ConditionalOnMissingBean(name = "nabehSchemaVectorStore")
    @ConditionalOnBean(EmbeddingModel.class)
    public VectorStore nabehSchemaVectorStore(EmbeddingModel embeddingModel, NabehRedisClientHolder redisClientHolder,
            NabehProperties properties) {
        SchemaLinking schemaLinking = properties.getSchemaLinking();
        return RedisVectorStore.builder(redisClientHolder.client(), embeddingModel)
                .indexName(schemaLinking.getRedis().getIndex()).prefix(schemaLinking.getRedis().getPrefix())
                .metadataFields(RedisVectorStore.MetadataField.tag("nabeh_namespace"),
                        RedisVectorStore.MetadataField.tag("nabeh_catalog"),
                        RedisVectorStore.MetadataField.tag("nabeh_fingerprint"))
                .distanceMetric(RedisVectorStore.DistanceMetric.COSINE)
                .initializeSchema(schemaLinking.isInitializeSchema()).build();
    }

    @Bean
    @ConditionalOnMissingBean(SchemaGenerationMarker.class)
    public SchemaGenerationMarker nabehRedisSchemaGenerationMarker(NabehRedisConnectionProvider connectionProvider,
            ObjectProvider<JsonMapper> jsonMapperProvider) {
        JsonMapper jsonMapper = jsonMapperProvider.getIfAvailable(() -> JsonMapper.builder().build());
        return new RedisSchemaGenerationMarker(connectionProvider.template(), jsonMapper);
    }
}
