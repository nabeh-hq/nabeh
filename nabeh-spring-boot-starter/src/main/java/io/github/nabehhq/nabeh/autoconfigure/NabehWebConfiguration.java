package io.github.nabehhq.nabeh.autoconfigure;

import java.util.concurrent.ExecutorService;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.core.feedback.NabehFeedbackRepository;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.pipeline.CachedSqlEviction;
import io.github.nabehhq.nabeh.pipeline.ContinuationService;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.web.DefaultNabehCallerResolver;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.github.nabehhq.nabeh.web.NabehChatController;
import io.github.nabehhq.nabeh.web.NabehChatControllerAdvice;
import io.github.nabehhq.nabeh.web.NabehWebMvcConfigurer;
import io.github.nabehhq.nabeh.web.SanitizedSchemaFactory;
import io.micrometer.observation.ObservationRegistry;

/**
 * Web concerns: caller resolution, controller, advice and MVC configuration.
 */
@Configuration(proxyBeanMethods = false)
class NabehWebConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public NabehCallerResolver nabehCallerResolver(NabehProperties properties) {
        return new DefaultNabehCallerResolver(properties.getSecurity().isAllowAnonymous());
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnMissingBean
    public NabehChatControllerAdvice nabehChatControllerAdvice() {
        return new NabehChatControllerAdvice();
    }

    @Bean
    @ConditionalOnMissingBean
    public SanitizedSchemaFactory sanitizedSchemaFactory() {
        return new SanitizedSchemaFactory();
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(prefix = "nabeh.web", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnMissingBean
    public NabehChatController nabehChatController(NabehService nabehService, SemanticModel semanticModel,
            ObjectProvider<NabehFeedbackRepository> feedbackRepositoryProvider,
            ObjectProvider<NabehConversationMemory> conversationMemoryProvider, NabehCallerResolver callerResolver,
            @Qualifier("nabehTaskExecutor") ObjectProvider<ExecutorService> taskExecutorProvider,
            ObjectProvider<ObservationRegistry> observationRegistryProvider,
            ObjectProvider<ContinuationService> continuationServiceProvider) {
        return new NabehChatController(nabehService, semanticModel, feedbackRepositoryProvider.getIfAvailable(),
                conversationMemoryProvider.getIfAvailable(), callerResolver, taskExecutorProvider.getIfAvailable(),
                nabehService instanceof CachedSqlEviction eviction ? eviction : null,
                observationRegistryProvider.getIfAvailable(), continuationServiceProvider.getIfAvailable());
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(prefix = "nabeh.web", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnMissingBean
    public NabehWebMvcConfigurer nabehWebMvcConfigurer(NabehProperties properties) {
        return new NabehWebMvcConfigurer(properties);
    }
}
