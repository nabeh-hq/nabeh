package io.github.nabehhq.nabeh.autoconfigure;

import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.nabehhq.nabeh.actuator.NabehActuatorAutoConfiguration;
import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.core.cache.NabehQueryCache;
import io.github.nabehhq.nabeh.core.cache.SemanticNabehQueryCache;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.feedback.NabehFeedbackRepository;
import io.github.nabehhq.nabeh.core.guard.ExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.SqlGuard;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.linking.KeywordSchemaLinker;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinker;
import io.github.nabehhq.nabeh.i18n.NabehI18nAutoConfiguration;
import io.github.nabehhq.nabeh.linking.VectorSchemaLinker;
import io.github.nabehhq.nabeh.pipeline.SqlCandidateExtractor;
import io.github.nabehhq.nabeh.web.NabehChatController;
import io.github.nabehhq.nabeh.web.NabehWebMvcConfigurer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class NabehAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(NabehI18nAutoConfiguration.class, NabehAutoConfiguration.class,
                    NabehActuatorAutoConfiguration.class));

    @Test
    void disabledWhenPropertyFalse() {
        contextRunner.withPropertyValues("nabeh.enabled=false").run(context -> {
            assertThat(context).doesNotHaveBean(NabehService.class);
            assertThat(context).doesNotHaveBean("nabehDataSource");
        });
    }

    @Test
    void backsOffWhenNoDataSourceUrl() {
        contextRunner.withUserConfiguration(SingleChatModelConfig.class).run(context -> {
            assertThat(context).doesNotHaveBean("nabehDataSource");
            assertThat(context).doesNotHaveBean(NabehService.class);
        });
    }

    @Test
    void activatesWithValidConfig() {
        contextRunner.withUserConfiguration(SingleChatModelConfig.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:autoconf_test;DB_CLOSE_DELAY=-1",
                        "nabeh.datasource.username=sa", "nabeh.datasource.password=",
                        "nabeh.semantic.files=classpath:test-semantic.yaml")
                .run(context -> {
                    assertThat(context).hasSingleBean(DataSource.class);
                    assertThat(context).hasBean("nabehDataSource");
                    assertThat(context).hasSingleBean(SemanticModel.class);
                    assertThat(context).hasSingleBean(SqlGuard.class);
                    assertThat(context).hasSingleBean(ReadOnlyQueryExecutor.class);
                    assertThat(context).hasSingleBean(SqlCandidateExtractor.class);
                    assertThat(context).hasSingleBean(NabehService.class);
                });
    }

    @Test
    void disambiguatesChatModelWithQualifier() {
        contextRunner.withUserConfiguration(MultiChatModelConfigWithQualifier.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:qualifier_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml")
                .run(context -> {
                    assertThat(context).hasSingleBean(NabehService.class);
                });
    }

    @Test
    void disambiguatesChatModelWithBeanName() {
        contextRunner.withUserConfiguration(MultiChatModelConfigWithoutQualifier.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:name_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml",
                        "nabeh.ai.chat-model-bean-name=secondaryModel")
                .run(context -> {
                    assertThat(context).hasSingleBean(NabehService.class);
                });
    }

    @Test
    void failsWhenMultipleChatModelsWithoutDisambiguation() {
        contextRunner.withUserConfiguration(MultiChatModelConfigWithoutQualifier.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:fail_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml")
                .run(context -> {
                    assertThat(context).hasFailed();
                });
    }

    @Test
    void autoConfiguresHealthIndicator() {
        contextRunner.withUserConfiguration(SingleChatModelConfig.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:health_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml")
                .run(context -> {
                    assertThat(context).hasBean("nabehHealthIndicator");
                });
    }

    @Test
    void autoConfiguresWebWhenServletEnvironment() {
        new WebApplicationContextRunner()
                .withConfiguration(
                        AutoConfigurations.of(NabehI18nAutoConfiguration.class, NabehAutoConfiguration.class))
                .withUserConfiguration(SingleChatModelConfig.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:web_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml")
                .run(context -> {
                    assertThat(context).hasSingleBean(NabehChatController.class);
                    assertThat(context).hasSingleBean(NabehWebMvcConfigurer.class);
                });
    }

    @Test
    void webBacksOffWhenPropertyFalse() {
        new WebApplicationContextRunner()
                .withConfiguration(
                        AutoConfigurations.of(NabehI18nAutoConfiguration.class, NabehAutoConfiguration.class))
                .withUserConfiguration(SingleChatModelConfig.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:web_disabled_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml", "nabeh.web.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(NabehChatController.class);
                    assertThat(context).doesNotHaveBean(NabehWebMvcConfigurer.class);
                });
    }

    @Test
    void autoConfiguresV11Components() {
        contextRunner.withUserConfiguration(SingleChatModelConfig.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:v11_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml")
                .run(context -> {
                    assertThat(context).hasSingleBean(NabehQueryCache.class);
                    assertThat(context).hasSingleBean(NabehConversationMemory.class);
                    assertThat(context).hasSingleBean(ExplainPlanAnalyzer.class);
                    assertThat(context).hasSingleBean(NabehFeedbackRepository.class);
                });
    }

    @Test
    void v11ComponentsBackOffWhenDisabled() {
        contextRunner.withUserConfiguration(SingleChatModelConfig.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:v11_disabled_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml", "nabeh.cache.enabled=false",
                        "nabeh.memory.enabled=false", "nabeh.query.explain-check-enabled=false",
                        "nabeh.feedback.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(NabehQueryCache.class);
                    assertThat(context).doesNotHaveBean(NabehConversationMemory.class);
                    assertThat(context).doesNotHaveBean(ExplainPlanAnalyzer.class);
                    assertThat(context).doesNotHaveBean(NabehFeedbackRepository.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class SingleChatModelConfig {
        @Bean
        ChatModel chatModel() {
            return prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1"))));
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class MultiChatModelConfigWithQualifier {
        @Bean
        ChatModel primaryModel() {
            return prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1"))));
        }

        @Bean
        @NabehChatModel
        ChatModel nabehModel() {
            return prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 2"))));
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class MultiChatModelConfigWithoutQualifier {
        @Bean
        ChatModel firstModel() {
            return prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1"))));
        }

        @Bean
        ChatModel secondaryModel() {
            return prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 2"))));
        }
    }

    @Test
    void autoConfiguresSemanticCacheWithEmbeddingModel() {
        contextRunner.withUserConfiguration(WithEmbeddingModelConfig.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:v11_embed_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml")
                .run(context -> {
                    assertThat(context).hasSingleBean(NabehQueryCache.class);
                    assertThat(context.getBean(NabehQueryCache.class)).isInstanceOf(SemanticNabehQueryCache.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class WithEmbeddingModelConfig {
        @Bean
        ChatModel chatModel() {
            return prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1"))));
        }

        @Bean
        EmbeddingModel embeddingModel() {
            return mock(EmbeddingModel.class);
        }
    }

    @Test
    void schemaLinking_noEmbeddingModel_usesKeywordSchemaLinker_andNoVectorStore() {
        contextRunner.withUserConfiguration(SingleChatModelConfig.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:no_embed_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml")
                .run(context -> {
                    assertThat(context).hasSingleBean(SchemaLinker.class);
                    assertThat(context.getBean(SchemaLinker.class)).isInstanceOf(KeywordSchemaLinker.class);
                    assertThat(context).doesNotHaveBean("nabehSchemaVectorStore");
                    assertThat(context).doesNotHaveBean(VectorStore.class);
                });
    }

    @Test
    void schemaLinking_withEmbeddingModel_usesVectorSchemaLinker_andStoreNamedNabehSchemaVectorStoreOnly() {
        contextRunner.withUserConfiguration(WithEmbeddingModelConfig.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:embed_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml")
                .run(context -> {
                    assertThat(context).hasSingleBean(SchemaLinker.class);
                    assertThat(context.getBean(SchemaLinker.class)).isInstanceOf(VectorSchemaLinker.class);
                    assertThat(context).hasBean("nabehSchemaVectorStore");
                    assertThat(context).hasSingleBean(VectorStore.class);
                });
    }

    @Test
    void schemaLinking_modeNever_noStore_andKeywordLinker() {
        contextRunner.withUserConfiguration(WithEmbeddingModelConfig.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:never_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml", "nabeh.schema-linking.mode=never")
                .run(context -> {
                    assertThat(context).hasSingleBean(SchemaLinker.class);
                    assertThat(context.getBean(SchemaLinker.class)).isInstanceOf(KeywordSchemaLinker.class);
                    assertThat(context).doesNotHaveBean("nabehSchemaVectorStore");
                    assertThat(context).doesNotHaveBean(VectorStore.class);
                });
    }

    @Test
    void schemaLinking_userSchemaLinkerBeanWins() {
        contextRunner.withUserConfiguration(WithCustomSchemaLinkerConfig.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:user_linker_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml")
                .run(context -> {
                    assertThat(context).hasSingleBean(SchemaLinker.class);
                    assertThat(context.getBean(SchemaLinker.class)).isSameAs(context.getBean("customSchemaLinker"));
                });
    }

    @Test
    void schemaLinking_userVectorStoreWithDifferentName_notUsedAsSchemaStore() {
        contextRunner.withUserConfiguration(WithDecoyVectorStoreConfig.class)
                .withPropertyValues("nabeh.datasource.url=jdbc:h2:mem:decoy_store_test",
                        "nabeh.semantic.files=classpath:test-semantic.yaml")
                .run(context -> {
                    assertThat(context).hasBean("nabehSchemaVectorStore");
                    assertThat(context).hasBean("decoyVectorStore");
                    VectorSchemaLinker linker = (VectorSchemaLinker) context.getBean(SchemaLinker.class);
                    assertThat(linker.getVectorStore()).isSameAs(context.getBean("nabehSchemaVectorStore"))
                            .isNotSameAs(context.getBean("decoyVectorStore"));
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class WithCustomSchemaLinkerConfig {
        @Bean
        ChatModel chatModel() {
            return prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1"))));
        }

        @Bean
        EmbeddingModel embeddingModel() {
            return mock(EmbeddingModel.class);
        }

        @Bean
        SchemaLinker customSchemaLinker() {
            return mock(SchemaLinker.class);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class WithDecoyVectorStoreConfig {
        @Bean
        ChatModel chatModel() {
            return prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1"))));
        }

        @Bean
        EmbeddingModel embeddingModel() {
            return mock(EmbeddingModel.class);
        }

        @Bean(name = "decoyVectorStore")
        VectorStore decoyVectorStore() {
            return mock(VectorStore.class);
        }
    }
}
