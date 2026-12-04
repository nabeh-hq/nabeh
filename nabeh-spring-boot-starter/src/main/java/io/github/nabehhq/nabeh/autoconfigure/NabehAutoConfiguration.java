package io.github.nabehhq.nabeh.autoconfigure;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Import;

import io.github.nabehhq.nabeh.properties.NabehProperties;

/**
 * Spring Boot 4 Auto-Configuration for Nabeh Text-to-SQL.
 */
// Schema linking uses @ConditionalOnBean(EmbeddingModel.class), so this auto-configuration
// must run after the provider starters that define the embedding model. Without this the
// condition is evaluated first (io.github.* sorts before org.springframework.ai.*) and the
// schema index is never built.
@AutoConfiguration(afterName = { "org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingAutoConfiguration",
        "org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration",
        "org.springframework.ai.model.mistralai.autoconfigure.MistralAiEmbeddingAutoConfiguration",
        "org.springframework.ai.model.transformers.autoconfigure.TransformersEmbeddingModelAutoConfiguration",
        "org.springframework.ai.model.vertexai.autoconfigure.embedding.VertexAiTextEmbeddingAutoConfiguration",
        "org.springframework.ai.model.vertexai.autoconfigure.embedding.VertexAiMultiModalEmbeddingAutoConfiguration",
        "org.springframework.ai.model.bedrock.titan.autoconfigure.BedrockTitanEmbeddingAutoConfiguration",
        "org.springframework.ai.model.bedrock.cohere.autoconfigure.BedrockCohereEmbeddingAutoConfiguration",
        "org.springframework.ai.model.postgresml.autoconfigure.PostgresMlEmbeddingAutoConfiguration",
        "org.springframework.ai.model.google.genai.autoconfigure.embedding.GoogleGenAiTextEmbeddingAutoConfiguration" })
@ConditionalOnProperty(prefix = "nabeh", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(NabehProperties.class)
@Import({ NabehDatasourceConfiguration.class, NabehPipelineConfiguration.class, NabehWebConfiguration.class })
public class NabehAutoConfiguration {
}
