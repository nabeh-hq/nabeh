package io.github.nabehhq.nabeh.autoconfigure;

import java.io.InputStream;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.task.TaskExecutor;

import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.audit.AskAudit;
import io.github.nabehhq.nabeh.cache.CacheIdentity;
import io.github.nabehhq.nabeh.cache.CachingEmbeddingModel;
import io.github.nabehhq.nabeh.cache.SpringAiQuestionEmbedder;
import io.github.nabehhq.nabeh.core.cache.CanonicalQuestionNormalizer;
import io.github.nabehhq.nabeh.core.cache.NabehQueryCache;
import io.github.nabehhq.nabeh.core.cache.QuestionEmbedder;
import io.github.nabehhq.nabeh.core.cache.SemanticNabehQueryCache;
import io.github.nabehhq.nabeh.core.continuation.ContinuationIntentClassifier;
import io.github.nabehhq.nabeh.core.continuation.InMemoryPaginationCursorStore;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.feedback.InMemoryNabehFeedbackRepository;
import io.github.nabehhq.nabeh.core.feedback.NabehFeedbackRepository;
import io.github.nabehhq.nabeh.core.guard.DefaultExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.ExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.SqlGuard;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.core.memory.InMemoryNabehConversationMemory;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import io.github.nabehhq.nabeh.core.semantic.SchemaPromptRenderer;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.linking.KeywordSchemaLinker;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinker;
import io.github.nabehhq.nabeh.history.NabehChatHistory;
import io.github.nabehhq.nabeh.i18n.MessageCatalog;
import io.github.nabehhq.nabeh.linking.SchemaIndexCoordinator;
import io.github.nabehhq.nabeh.linking.VectorSchemaLinker;
import io.github.nabehhq.nabeh.persistence.ContinuationCursorRetention;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.persistence.SchemaGenerationMarker;
import io.github.nabehhq.nabeh.pipeline.ContinuationService;
import io.github.nabehhq.nabeh.pipeline.DefaultNabehService;
import io.github.nabehhq.nabeh.pipeline.DefaultSqlPlanner;
import io.github.nabehhq.nabeh.pipeline.SqlCandidateExtractor;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;

/**
 * Pipeline concerns: guard, caches, memory, schema linking, planner and service.
 */
@Configuration(proxyBeanMethods = false)
class NabehPipelineConfiguration {

    private static final Logger log = LoggerFactory.getLogger(NabehPipelineConfiguration.class);

    private final Map<EmbeddingModel, CachingEmbeddingModel> cachingEmbeddingModels = new ConcurrentHashMap<>();

    private @Nullable EmbeddingModel cacheEmbeddingModel(@Nullable EmbeddingModel raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof CachingEmbeddingModel caching) {
            return caching;
        }
        return cachingEmbeddingModels.computeIfAbsent(raw, CachingEmbeddingModel::new);
    }

    @Bean(name = "nabehTaskExecutor", destroyMethod = "close")
    @ConditionalOnMissingBean(name = "nabehTaskExecutor")
    public ExecutorService nabehTaskExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(name = "nabehDataSource")
    public CacheIdentity nabehCacheIdentity(NabehProperties properties, ResourceLoader resourceLoader,
            ApplicationContext applicationContext) {
        String location = properties.getSemantic().getFiles();
        Resource resource = resourceLoader.getResource(location);
        String fingerprint;
        try (InputStream in = resource.getInputStream()) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                md.update(buffer, 0, read);
            }
            byte[] digest = md.digest();
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            fingerprint = hex.toString();
        } catch (Exception e) {
            log.warn("Failed to compute SHA-256 of semantic model from {}: {}", location, e.getMessage());
            fingerprint = "unknown";
        }

        String modelId = resolveModelId(applicationContext, properties);
        return new CacheIdentity(fingerprint, modelId);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(name = "nabehDataSource")
    public SchemaPromptRenderer nabehSchemaPromptRenderer(LocaleRegistry localeRegistry, LanguagePacks languagePacks,
            NabehProperties properties) {
        return new SchemaPromptRenderer(localeRegistry, languagePacks, properties.getI18n().getDataLanguage(),
                Clock.systemUTC(), 16_000);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(name = "nabehDataSource")
    public SqlGuard nabehSqlGuard(SemanticModel semanticModel, NabehProperties properties) {
        return new SqlGuard(semanticModel, properties.getQuery().getDefaultLimit(), properties.getQuery().getMaxRows(),
                properties.getQuery().getDenyFunctions());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(name = "nabehDataSource")
    public SqlCandidateExtractor nabehSqlCandidateExtractor(LanguagePacks languagePacks) {
        return new SqlCandidateExtractor(languagePacks);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "nabeh.cache", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnProperty(prefix = "nabeh.cache", name = "store", havingValue = "memory", matchIfMissing = true)
    public NabehQueryCache nabehQueryCache(NabehProperties properties,
            ObjectProvider<EmbeddingModel> embeddingModelProvider) {
        EmbeddingModel embeddingModel = cacheEmbeddingModel(embeddingModelProvider.getIfAvailable());
        QuestionEmbedder embedder = null;
        if (embeddingModel != null && properties.getCache().getSemantic().isEnabled()) {
            embedder = new SpringAiQuestionEmbedder(embeddingModel);
        }
        return new SemanticNabehQueryCache(properties.getCache().getMaxSize(), properties.getCache().getExpireAfter(),
                embedder, properties.getCache().getSemantic().getSimilarityThreshold());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "nabeh.memory", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnProperty(prefix = "nabeh.memory", name = "store", havingValue = "memory", matchIfMissing = true)
    public NabehConversationMemory nabehConversationMemory(NabehProperties properties) {
        return new InMemoryNabehConversationMemory(properties.getMemory().getMaxTurns(),
                properties.getMemory().getExpireAfter());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "nabeh.query", name = "explain-check-enabled", havingValue = "true", matchIfMissing = true)
    public ExplainPlanAnalyzer nabehExplainPlanAnalyzer() {
        return new DefaultExplainPlanAnalyzer();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "nabeh.feedback", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnProperty(prefix = "nabeh.feedback", name = "store", havingValue = "memory", matchIfMissing = true)
    public NabehFeedbackRepository nabehFeedbackRepository(NabehProperties properties) {
        return new InMemoryNabehFeedbackRepository(properties.getFeedback().getMaxEntries());
    }

    @Bean(name = "nabehSchemaVectorStore")
    @ConditionalOnMissingBean(name = "nabehSchemaVectorStore")
    @Conditional(OnSchemaLinkingActiveCondition.class)
    @ConditionalOnBean(EmbeddingModel.class)
    public VectorStore nabehSchemaVectorStore(EmbeddingModel embeddingModel) {
        EmbeddingModel cached = cacheEmbeddingModel(embeddingModel);
        return SimpleVectorStore.builder(cached != null ? cached : embeddingModel).build();
    }

    @Bean
    @ConditionalOnMissingBean(SchemaIndexCoordinator.class)
    @Conditional(OnSchemaLinkingActiveCondition.class)
    @ConditionalOnBean(name = "nabehSchemaVectorStore")
    public SchemaIndexCoordinator nabehSchemaIndexCoordinator(SemanticModel semanticModel,
            @Qualifier("nabehSchemaVectorStore") VectorStore schemaVectorStore, EmbeddingModel embeddingModel,
            CacheIdentity cacheIdentity, NabehProperties properties,
            @Nullable @Qualifier("nabehTaskExecutor") TaskExecutor taskExecutor,
            ObjectProvider<SchemaGenerationMarker> schemaGenerationMarkerProvider) {
        EmbeddingModel cached = cacheEmbeddingModel(embeddingModel);
        return new SchemaIndexCoordinator(semanticModel, schemaVectorStore, cached != null ? cached : embeddingModel,
                cacheIdentity, properties, taskExecutor, schemaGenerationMarkerProvider.getIfAvailable(),
                NabehPersistenceDataSources.storeTypeName(schemaVectorStore));
    }

    @Bean
    @ConditionalOnMissingBean(SchemaLinker.class)
    @ConditionalOnBean(name = "nabehDataSource")
    public SchemaLinker nabehSchemaLinker(ObjectProvider<EmbeddingModel> embeddingModelProvider,
            @Qualifier("nabehSchemaVectorStore") ObjectProvider<VectorStore> schemaVectorStoreProvider,
            ObjectProvider<SchemaIndexCoordinator> coordinatorProvider, NabehProperties properties,
            ObjectProvider<MeterRegistry> meterRegistryProvider, SemanticModel semanticModel,
            ObjectProvider<ObservationRegistry> observationRegistryProvider, LanguagePacks languagePacks) {
        EmbeddingModel embeddingModel = embeddingModelProvider.getIfAvailable();
        VectorStore vectorStore = schemaVectorStoreProvider.getIfAvailable();
        SchemaIndexCoordinator coordinator = coordinatorProvider.getIfAvailable();

        boolean linkingActive = properties.getSchemaLinking().isEnabled()
                && !"never".equalsIgnoreCase(properties.getSchemaLinking().getMode());

        if (linkingActive && embeddingModel != null && vectorStore != null && coordinator != null) {
            return new VectorSchemaLinker(vectorStore, coordinator, properties, meterRegistryProvider.getIfAvailable(),
                    Executors.newVirtualThreadPerTaskExecutor(), observationRegistryProvider.getIfAvailable());
        }

        if (linkingActive && embeddingModel == null
                && SchemaIndexCoordinator.containsNonDefaultScript(semanticModel, languagePacks)) {
            log.warn(
                    "Schema linking accuracy requires a multilingual EmbeddingModel; keyword matching cannot align non-default-script questions to database values (D14, FR18)");
        }

        return new KeywordSchemaLinker(properties.getSchemaLinking().toPlannerOptions());
    }

    @Bean
    @ConditionalOnMissingBean(SqlPlanner.class)
    @ConditionalOnBean(name = "nabehDataSource")
    public SqlPlanner nabehSqlPlanner(ApplicationContext applicationContext, SemanticModel semanticModel,
            SchemaPromptRenderer promptRenderer, SqlGuard sqlGuard, ReadOnlyQueryExecutor executor,
            NabehProperties properties, SqlCandidateExtractor extractor,
            ObjectProvider<MeterRegistry> meterRegistryProvider, ObjectProvider<NabehQueryCache> queryCacheProvider,
            ObjectProvider<NabehConversationMemory> conversationMemoryProvider,
            ObjectProvider<ExplainPlanAnalyzer> explainPlanAnalyzerProvider,
            ObjectProvider<CacheIdentity> cacheIdentityProvider,
            @Qualifier("nabehTaskExecutor") ObjectProvider<ExecutorService> taskExecutorProvider,
            ObjectProvider<SchemaLinker> schemaLinkerProvider,
            ObjectProvider<ObservationRegistry> observationRegistryProvider, LanguagePacks languagePacks,
            CanonicalQuestionNormalizer questionNormalizer) {
        ChatModel chatModel = resolveChatModel(applicationContext, properties);
        return new DefaultSqlPlanner(ChatClient.builder(chatModel).build(), semanticModel, promptRenderer, sqlGuard,
                executor, properties, extractor, meterRegistryProvider.getIfAvailable(),
                queryCacheProvider.getIfAvailable(), conversationMemoryProvider.getIfAvailable(),
                explainPlanAnalyzerProvider.getIfAvailable(),
                cacheIdentityProvider.getIfAvailable(() -> CacheIdentity.DEFAULT),
                taskExecutorProvider.getIfAvailable(), schemaLinkerProvider.getIfAvailable(),
                observationRegistryProvider.getIfAvailable(() -> ObservationRegistry.NOOP), languagePacks,
                questionNormalizer);
    }

    @Bean
    @ConditionalOnMissingBean(PaginationCursorStore.class)
    @ConditionalOnProperty(prefix = "nabeh.continuation", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnExpression("'${nabeh.continuation.store:auto}'.trim().isEmpty() "
            + "|| '${nabeh.continuation.store:auto}'.trim().equalsIgnoreCase('memory') "
            + "|| ('${nabeh.continuation.store:auto}'.trim().equalsIgnoreCase('auto') "
            + "&& ('${nabeh.memory.store:memory}'.trim().isEmpty() "
            + "|| '${nabeh.memory.store:memory}'.trim().equalsIgnoreCase('memory')))")
    public PaginationCursorStore nabehInMemoryPaginationCursorStore(NabehProperties properties) {
        return new InMemoryPaginationCursorStore(properties.getContinuation().getMaxEntries(), Clock.systemUTC());
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    @ConditionalOnMissingBean(ContinuationCursorRetention.class)
    @ConditionalOnBean(PaginationCursorStore.class)
    @ConditionalOnProperty(prefix = "nabeh.continuation", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ContinuationCursorRetention nabehContinuationCursorRetention(PaginationCursorStore store,
            NabehProperties properties) {
        return new ContinuationCursorRetention(store, properties.getContinuation().getSweepInterval(),
                Clock.systemUTC());
    }

    @Bean
    @ConditionalOnMissingBean(ContinuationIntentClassifier.class)
    @ConditionalOnBean(name = "nabehDataSource")
    @ConditionalOnProperty(prefix = "nabeh.continuation", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ContinuationIntentClassifier nabehContinuationIntentClassifier(LanguagePacks languagePacks,
            SemanticModel semanticModel) {
        return new ContinuationIntentClassifier(languagePacks, semanticModel);
    }

    @Bean
    @ConditionalOnMissingBean(ContinuationService.class)
    @ConditionalOnBean(name = "nabehDataSource")
    @ConditionalOnProperty(prefix = "nabeh.continuation", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ContinuationService nabehContinuationService(ContinuationIntentClassifier classifier,
            PaginationCursorStore cursorStore, SqlGuard sqlGuard,
            ObjectProvider<ExplainPlanAnalyzer> explainPlanAnalyzerProvider, ReadOnlyQueryExecutor executor,
            SemanticModel semanticModel, NabehProperties properties,
            ObjectProvider<MeterRegistry> meterRegistryProvider,
            ObjectProvider<ObservationRegistry> observationRegistryProvider, MessageCatalog messageCatalog,
            LanguagePacks languagePacks) {
        return new ContinuationService(classifier, cursorStore, sqlGuard, explainPlanAnalyzerProvider.getIfAvailable(),
                executor, semanticModel, properties, meterRegistryProvider.getIfAvailable(),
                observationRegistryProvider.getIfAvailable(() -> ObservationRegistry.NOOP), null, Clock.systemUTC(),
                messageCatalog, languagePacks);
    }

    @Bean
    @ConditionalOnMissingBean(NabehService.class)
    @ConditionalOnBean(name = "nabehDataSource")
    public NabehService nabehService(ApplicationContext applicationContext, SemanticModel semanticModel,
            SchemaPromptRenderer promptRenderer, SqlGuard sqlGuard, ReadOnlyQueryExecutor executor,
            NabehProperties properties, SqlCandidateExtractor extractor,
            ObjectProvider<MeterRegistry> meterRegistryProvider, ObjectProvider<NabehQueryCache> queryCacheProvider,
            ObjectProvider<NabehConversationMemory> conversationMemoryProvider,
            ObjectProvider<ExplainPlanAnalyzer> explainPlanAnalyzerProvider,
            ObjectProvider<CacheIdentity> cacheIdentityProvider,
            @Qualifier("nabehTaskExecutor") ObjectProvider<ExecutorService> taskExecutorProvider,
            ObjectProvider<SchemaLinker> schemaLinkerProvider, ObjectProvider<SqlPlanner> sqlPlannerProvider,
            ObjectProvider<AskAudit> askAuditProvider, ObjectProvider<NabehChatHistory> chatHistoryProvider,
            ObjectProvider<ObservationRegistry> observationRegistryProvider,
            ObjectProvider<ContinuationService> continuationServiceProvider, MessageCatalog messageCatalog,
            LanguagePacks languagePacks, CanonicalQuestionNormalizer questionNormalizer) {
        ChatModel chatModel = resolveChatModel(applicationContext, properties);
        return DefaultNabehService.builder(chatModel, semanticModel, promptRenderer, sqlGuard, executor, properties)
                .extractor(extractor).meterRegistry(meterRegistryProvider.getIfAvailable())
                .queryCache(queryCacheProvider.getIfAvailable())
                .conversationMemory(conversationMemoryProvider.getIfAvailable())
                .explainPlanAnalyzer(explainPlanAnalyzerProvider.getIfAvailable())
                .cacheIdentity(cacheIdentityProvider.getIfAvailable(() -> CacheIdentity.DEFAULT))
                .chatExecutor(taskExecutorProvider.getIfAvailable()).schemaLinker(schemaLinkerProvider.getIfAvailable())
                .planner(sqlPlannerProvider.getIfAvailable()).askAudit(askAuditProvider.getIfAvailable())
                .chatHistory(chatHistoryProvider.getIfAvailable())
                .observationRegistry(observationRegistryProvider.getIfAvailable(() -> ObservationRegistry.NOOP))
                .continuationService(continuationServiceProvider.getIfAvailable()).messageCatalog(messageCatalog)
                .languagePacks(languagePacks).questionNormalizer(questionNormalizer).build();
    }

    private String resolveModelId(ApplicationContext context, NabehProperties properties) {
        try {
            ChatModel chatModel = resolveChatModel(context, properties);
            if (chatModel.getDefaultOptions() != null && chatModel.getDefaultOptions().getModel() != null) {
                return chatModel.getDefaultOptions().getModel();
            }
            String configuredName = properties.getAi().getChatModelBeanName();
            if (configuredName != null && !configuredName.isBlank()) {
                return configuredName;
            }
            String[] beanNames = context.getBeanNamesForType(ChatModel.class);
            if (beanNames.length > 0) {
                return beanNames[0];
            }
        } catch (Exception e) {
            log.debug("Could not determine model id from ChatModel: {}", e.getMessage());
        }
        return "unspecified";
    }

    private ChatModel resolveChatModel(ApplicationContext context, NabehProperties properties) {
        // 1. Check for @NabehChatModel qualified bean
        Map<String, Object> qualifiedBeans = context.getBeansWithAnnotation(NabehChatModel.class);
        for (Object bean : qualifiedBeans.values()) {
            if (bean instanceof ChatModel cm) {
                return cm;
            }
        }

        // 2. Check for configured bean name
        String configuredName = properties.getAi().getChatModelBeanName();
        if (configuredName != null && !configuredName.isBlank()) {
            if (context.containsBean(configuredName)) {
                return context.getBean(configuredName, ChatModel.class);
            }
            throw new NoSuchBeanDefinitionException(ChatModel.class,
                    "No ChatModel bean found matching nabeh.ai.chat-model-bean-name='" + configuredName + "'");
        }

        // 3. Check for single or primary ChatModel bean
        Map<String, ChatModel> chatModels = context.getBeansOfType(ChatModel.class);
        if (chatModels.isEmpty()) {
            throw new NoSuchBeanDefinitionException(ChatModel.class,
                    "No ChatModel bean found in ApplicationContext. Add a Spring AI model provider starter (e.g. spring-ai-starter-model-ollama).");
        }
        if (chatModels.size() == 1) {
            return chatModels.values().iterator().next();
        }

        throw new NoUniqueBeanDefinitionException(ChatModel.class, chatModels.keySet().size(),
                "Multiple ChatModel beans found: " + chatModels.keySet()
                        + ". Disambiguate by annotating the intended bean with @NabehChatModel or setting 'nabeh.ai.chat-model-bean-name'.");
    }
}
