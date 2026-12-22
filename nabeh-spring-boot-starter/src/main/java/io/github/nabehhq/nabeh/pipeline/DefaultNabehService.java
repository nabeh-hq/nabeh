package io.github.nabehhq.nabeh.pipeline;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLNonTransientException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;

import io.github.nabehhq.nabeh.api.AskOrigin;
import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerKeys;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.CursorExpiredException;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.InvalidCursorException;
import io.github.nabehhq.nabeh.api.InvalidSqlException;
import io.github.nabehhq.nabeh.api.LlmUnavailableException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.api.PageRequest;
import io.github.nabehhq.nabeh.api.PaginationBudgetExceededException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QueryExecutionFailedException;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.SqlRunRequest;
import io.github.nabehhq.nabeh.api.SqlRunResult;
import io.github.nabehhq.nabeh.api.SqlRunnerService;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.api.TooManyConcurrentQueriesException;
import io.github.nabehhq.nabeh.audit.AskAudit;
import io.github.nabehhq.nabeh.audit.AuditDraft;
import io.github.nabehhq.nabeh.cache.CacheIdentity;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.core.cache.CachedSql;
import io.github.nabehhq.nabeh.core.cache.CanonicalQuestionNormalizer;
import io.github.nabehhq.nabeh.core.cache.NabehQueryCache;
import io.github.nabehhq.nabeh.core.cache.QueryCacheKey;
import io.github.nabehhq.nabeh.core.executor.ExecutionResult;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.guard.ExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.GuardLimits;
import io.github.nabehhq.nabeh.core.guard.LimitPolicy;
import io.github.nabehhq.nabeh.core.guard.SqlGuard;
import io.github.nabehhq.nabeh.core.guard.SqlGuardResult;
import io.github.nabehhq.nabeh.core.guard.SqlLimits;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.i18n.LocaleDefinition;
import io.github.nabehhq.nabeh.core.memory.ConversationTurn;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import io.github.nabehhq.nabeh.core.semantic.SchemaPromptRenderer;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.linking.KeywordSchemaLinker;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkMode;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinker;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaPromptSelection;
import io.github.nabehhq.nabeh.history.ChatHistorySignals;
import io.github.nabehhq.nabeh.history.NabehChatHistory;
import io.github.nabehhq.nabeh.i18n.MessageCatalog;
import io.github.nabehhq.nabeh.linking.VectorSchemaLinker;
import io.github.nabehhq.nabeh.observe.NabehObservationKeys;
import io.github.nabehhq.nabeh.observe.NabehObservations;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner.PlanFeedback;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner.PlannedSql;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.RunSql;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

/**
 * Production implementation of {@link NabehService} orchestrating: - In-flight concurrency limits - Optional Stage 1
 * (INTERPRET) or default Fast Mode - Stage 2 (PLAN) with synonym matching - Stage 3 (GENERATE) with dense schema
 * markdown - Stage 4 (VALIDATE) with AST checks and LLM self-repair loop - Stage 5 (EXECUTE) with read-only JDBC
 * executor and JDBC syntax error repair bridge - Stage 6 (ANSWER) with natural-language bilingual synthesis
 */
public class DefaultNabehService implements NabehService, SqlRunnerService, CachedSqlEviction {

    private static final Logger log = LoggerFactory.getLogger(DefaultNabehService.class);

    private final ChatClient chatClient;
    private final SemanticModel semanticModel;
    private final SchemaPromptRenderer promptRenderer;
    private final SqlGuard sqlGuard;
    private final ReadOnlyQueryExecutor executor;
    private final NabehProperties properties;
    private final SqlCandidateExtractor extractor;
    private final Semaphore concurrencyLimiter;
    private final @Nullable MeterRegistry meterRegistry;
    private final @Nullable NabehQueryCache queryCache;
    private final @Nullable NabehConversationMemory conversationMemory;
    private final @Nullable ExplainPlanAnalyzer explainPlanAnalyzer;
    private final CacheIdentity cacheIdentity;
    private final ExecutorService chatExecutor;
    private final SchemaLinker schemaLinker;
    private final SqlPlanner planner;
    private final @Nullable AskAudit askAudit;
    private final @Nullable NabehChatHistory chatHistory;
    private final ObservationRegistry observationRegistry;
    private final @Nullable ContinuationService continuationService;
    private final MessageCatalog messageCatalog;
    private final LanguagePacks languagePacks;
    private final CanonicalQuestionNormalizer questionNormalizer;

    public DefaultNabehService(ChatModel chatModel, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties) {
        this(chatModel, semanticModel, promptRenderer, sqlGuard, executor, properties, new SqlCandidateExtractor(),
                null, null, null, null);
    }

    public DefaultNabehService(ChatModel chatModel, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            @Nullable MeterRegistry meterRegistry) {
        this(chatModel, semanticModel, promptRenderer, sqlGuard, executor, properties, new SqlCandidateExtractor(),
                meterRegistry, null, null, null);
    }

    public DefaultNabehService(ChatModel chatModel, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry) {
        this(chatModel, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry, null,
                null, null);
    }

    public DefaultNabehService(ChatModel chatModel, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer) {
        this(chatModel, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry,
                queryCache, conversationMemory, explainPlanAnalyzer, CacheIdentity.DEFAULT, null);
    }

    public DefaultNabehService(ChatModel chatModel, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor) {
        this(chatModel, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry,
                queryCache, conversationMemory, explainPlanAnalyzer, cacheIdentity, chatExecutor, null);
    }

    public DefaultNabehService(ChatModel chatModel, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor, @Nullable SchemaLinker schemaLinker) {
        this(ChatClient.builder(chatModel).build(), semanticModel, promptRenderer, sqlGuard, executor, properties,
                extractor, meterRegistry, queryCache, conversationMemory, explainPlanAnalyzer, cacheIdentity,
                chatExecutor, schemaLinker);
    }

    public DefaultNabehService(ChatModel chatModel, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor, @Nullable SchemaLinker schemaLinker, @Nullable SqlPlanner planner) {
        this(chatModel, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry,
                queryCache, conversationMemory, explainPlanAnalyzer, cacheIdentity, chatExecutor, schemaLinker, planner,
                null);
    }

    public DefaultNabehService(ChatModel chatModel, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor, @Nullable SchemaLinker schemaLinker, @Nullable SqlPlanner planner,
            @Nullable AskAudit askAudit) {
        this(ChatClient.builder(chatModel).build(), semanticModel, promptRenderer, sqlGuard, executor, properties,
                extractor, meterRegistry, queryCache, conversationMemory, explainPlanAnalyzer, cacheIdentity,
                chatExecutor, schemaLinker, planner, askAudit, null);
    }

    public DefaultNabehService(ChatModel chatModel, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor, @Nullable SchemaLinker schemaLinker, @Nullable SqlPlanner planner,
            @Nullable AskAudit askAudit, @Nullable NabehChatHistory chatHistory) {
        this(chatModel, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry,
                queryCache, conversationMemory, explainPlanAnalyzer, cacheIdentity, chatExecutor, schemaLinker, planner,
                askAudit, chatHistory, ObservationRegistry.NOOP);
    }

    public DefaultNabehService(ChatModel chatModel, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor, @Nullable SchemaLinker schemaLinker, @Nullable SqlPlanner planner,
            @Nullable AskAudit askAudit, @Nullable NabehChatHistory chatHistory,
            @Nullable ObservationRegistry observationRegistry) {
        this(ChatClient.builder(chatModel).build(), semanticModel, promptRenderer, sqlGuard, executor, properties,
                extractor, meterRegistry, queryCache, conversationMemory, explainPlanAnalyzer, cacheIdentity,
                chatExecutor, schemaLinker, planner, askAudit, chatHistory, observationRegistry);
    }

    public DefaultNabehService(ChatClient.Builder chatClientBuilder, ChatModel chatModel, SemanticModel semanticModel,
            SchemaPromptRenderer promptRenderer, SqlGuard sqlGuard, ReadOnlyQueryExecutor executor,
            NabehProperties properties) {
        this(chatClientBuilder, chatModel, semanticModel, promptRenderer, sqlGuard, executor, properties,
                new SqlCandidateExtractor(), null, null, null, null);
    }

    public DefaultNabehService(ChatClient.Builder chatClientBuilder, ChatModel chatModel, SemanticModel semanticModel,
            SchemaPromptRenderer promptRenderer, SqlGuard sqlGuard, ReadOnlyQueryExecutor executor,
            NabehProperties properties, @Nullable MeterRegistry meterRegistry) {
        this(chatClientBuilder, chatModel, semanticModel, promptRenderer, sqlGuard, executor, properties,
                new SqlCandidateExtractor(), meterRegistry, null, null, null);
    }

    public DefaultNabehService(ChatClient.Builder chatClientBuilder, ChatModel chatModel, SemanticModel semanticModel,
            SchemaPromptRenderer promptRenderer, SqlGuard sqlGuard, ReadOnlyQueryExecutor executor,
            NabehProperties properties, SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry) {
        this(chatClientBuilder, chatModel, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor,
                meterRegistry, null, null, null);
    }

    public DefaultNabehService(ChatClient.Builder chatClientBuilder, ChatModel chatModel, SemanticModel semanticModel,
            SchemaPromptRenderer promptRenderer, SqlGuard sqlGuard, ReadOnlyQueryExecutor executor,
            NabehProperties properties, SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer) {
        this(Objects.requireNonNull(chatClientBuilder, "chatClientBuilder must not be null").build(), semanticModel,
                promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry, queryCache,
                conversationMemory, explainPlanAnalyzer);
    }

    public DefaultNabehService(ChatClient chatClient, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties) {
        this(chatClient, semanticModel, promptRenderer, sqlGuard, executor, properties, new SqlCandidateExtractor(),
                null, null, null, null);
    }

    public DefaultNabehService(ChatClient chatClient, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry) {
        this(chatClient, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry, null,
                null, null);
    }

    public DefaultNabehService(ChatClient chatClient, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer) {
        this(chatClient, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry,
                queryCache, conversationMemory, explainPlanAnalyzer, CacheIdentity.DEFAULT, null);
    }

    public DefaultNabehService(ChatClient chatClient, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor) {
        this(chatClient, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry,
                queryCache, conversationMemory, explainPlanAnalyzer, cacheIdentity, chatExecutor, null);
    }

    public DefaultNabehService(ChatClient chatClient, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor, @Nullable SchemaLinker schemaLinker) {
        this(chatClient, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry,
                queryCache, conversationMemory, explainPlanAnalyzer, cacheIdentity, chatExecutor, schemaLinker, null);
    }

    /**
     * Full constructor. A shared {@link SqlPlanner} may be supplied so insight and report modes run the exact same
     * Stages 0-4 implementation; when {@code null} one is built from the other dependencies (the historical constructor
     * path).
     */
    public DefaultNabehService(ChatClient chatClient, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor, @Nullable SchemaLinker schemaLinker, @Nullable SqlPlanner planner) {
        this(chatClient, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry,
                queryCache, conversationMemory, explainPlanAnalyzer, cacheIdentity, chatExecutor, schemaLinker, planner,
                null, null);
    }

    /**
     * Full constructor. {@code askAudit} may be null when the audit is disabled or the caller is a unit test that does
     * not record asks.
     */
    public DefaultNabehService(ChatClient chatClient, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor, @Nullable SchemaLinker schemaLinker, @Nullable SqlPlanner planner,
            @Nullable AskAudit askAudit) {
        this(chatClient, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry,
                queryCache, conversationMemory, explainPlanAnalyzer, cacheIdentity, chatExecutor, schemaLinker, planner,
                askAudit, null, ObservationRegistry.NOOP);
    }

    /**
     * Full constructor. {@code chatHistory} is null when chat history is disabled.
     */
    public DefaultNabehService(ChatClient chatClient, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor, @Nullable SchemaLinker schemaLinker, @Nullable SqlPlanner planner,
            @Nullable AskAudit askAudit, @Nullable NabehChatHistory chatHistory) {
        this(chatClient, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry,
                queryCache, conversationMemory, explainPlanAnalyzer, cacheIdentity, chatExecutor, schemaLinker, planner,
                askAudit, chatHistory, ObservationRegistry.NOOP);
    }

    /**
     * Full constructor. {@code observationRegistry} is the no-op registry when the host has no tracing bridge.
     */
    public DefaultNabehService(ChatClient chatClient, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor, @Nullable SchemaLinker schemaLinker, @Nullable SqlPlanner planner,
            @Nullable AskAudit askAudit, @Nullable NabehChatHistory chatHistory,
            @Nullable ObservationRegistry observationRegistry) {
        this(builder(chatClient, semanticModel, promptRenderer, sqlGuard, executor, properties).extractor(extractor)
                .meterRegistry(meterRegistry).queryCache(queryCache).conversationMemory(conversationMemory)
                .explainPlanAnalyzer(explainPlanAnalyzer).cacheIdentity(cacheIdentity).chatExecutor(chatExecutor)
                .schemaLinker(schemaLinker).planner(planner).askAudit(askAudit).chatHistory(chatHistory)
                .observationRegistry(observationRegistry));
    }

    private DefaultNabehService(Builder builder) {
        this.chatClient = Objects.requireNonNull(builder.chatClient, "chatClient must not be null");
        this.semanticModel = Objects.requireNonNull(builder.semanticModel, "semanticModel must not be null");
        this.promptRenderer = Objects.requireNonNull(builder.promptRenderer, "promptRenderer must not be null");
        this.sqlGuard = Objects.requireNonNull(builder.sqlGuard, "sqlGuard must not be null");
        this.executor = Objects.requireNonNull(builder.executor, "executor must not be null");
        this.properties = Objects.requireNonNull(builder.properties, "properties must not be null");
        this.extractor = builder.extractor != null ? builder.extractor : new SqlCandidateExtractor();
        this.concurrencyLimiter = new Semaphore(properties.getQuery().getMaxConcurrentQueries());
        this.meterRegistry = builder.meterRegistry;
        this.queryCache = builder.queryCache;
        this.conversationMemory = builder.conversationMemory;
        this.explainPlanAnalyzer = builder.explainPlanAnalyzer;
        this.cacheIdentity = builder.cacheIdentity != null ? builder.cacheIdentity : CacheIdentity.DEFAULT;
        this.chatExecutor = builder.chatExecutor != null ? builder.chatExecutor
                : Executors.newVirtualThreadPerTaskExecutor();
        this.schemaLinker = builder.schemaLinker != null ? builder.schemaLinker
                : new KeywordSchemaLinker(properties.getSchemaLinking().toPlannerOptions());
        this.observationRegistry = NabehObservations.registry(builder.observationRegistry);
        this.messageCatalog = builder.messageCatalog != null ? builder.messageCatalog : MessageCatalog.loadDefault();
        this.languagePacks = builder.languagePacks != null ? builder.languagePacks : LanguagePacks.loadDefault();
        this.questionNormalizer = builder.questionNormalizer != null ? builder.questionNormalizer
                : new CanonicalQuestionNormalizer(this.languagePacks);
        this.planner = builder.planner != null ? builder.planner
                : new DefaultSqlPlanner(this.chatClient, this.semanticModel, this.promptRenderer, this.sqlGuard,
                        this.executor, this.properties, this.extractor, this.meterRegistry, this.queryCache,
                        this.conversationMemory, this.explainPlanAnalyzer, this.cacheIdentity, this.chatExecutor,
                        this.schemaLinker, this.observationRegistry, this.languagePacks, this.questionNormalizer);
        this.askAudit = builder.askAudit;
        this.chatHistory = builder.chatHistory;
        this.continuationService = builder.continuationService;
    }

    public static Builder builder(ChatClient chatClient, SemanticModel semanticModel,
            SchemaPromptRenderer promptRenderer, SqlGuard sqlGuard, ReadOnlyQueryExecutor executor,
            NabehProperties properties) {
        return new Builder(chatClient, semanticModel, promptRenderer, sqlGuard, executor, properties);
    }

    public static Builder builder(ChatModel chatModel, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties) {
        return new Builder(ChatClient.builder(chatModel).build(), semanticModel, promptRenderer, sqlGuard, executor,
                properties);
    }

    /** Builder for {@link DefaultNabehService} supporting optional continuation and persistence components. */
    public static final class Builder {
        private final ChatClient chatClient;
        private final SemanticModel semanticModel;
        private final SchemaPromptRenderer promptRenderer;
        private final SqlGuard sqlGuard;
        private final ReadOnlyQueryExecutor executor;
        private final NabehProperties properties;
        private @Nullable SqlCandidateExtractor extractor;
        private @Nullable MeterRegistry meterRegistry;
        private @Nullable NabehQueryCache queryCache;
        private @Nullable NabehConversationMemory conversationMemory;
        private @Nullable ExplainPlanAnalyzer explainPlanAnalyzer;
        private @Nullable CacheIdentity cacheIdentity;
        private @Nullable ExecutorService chatExecutor;
        private @Nullable SchemaLinker schemaLinker;
        private @Nullable SqlPlanner planner;
        private @Nullable AskAudit askAudit;
        private @Nullable NabehChatHistory chatHistory;
        private @Nullable ObservationRegistry observationRegistry;
        private @Nullable ContinuationService continuationService;
        private @Nullable MessageCatalog messageCatalog;
        private @Nullable LanguagePacks languagePacks;
        private @Nullable CanonicalQuestionNormalizer questionNormalizer;

        private Builder(ChatClient chatClient, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
                SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties) {
            this.chatClient = chatClient;
            this.semanticModel = semanticModel;
            this.promptRenderer = promptRenderer;
            this.sqlGuard = sqlGuard;
            this.executor = executor;
            this.properties = properties;
        }

        public Builder extractor(@Nullable SqlCandidateExtractor extractor) {
            this.extractor = extractor;
            return this;
        }

        public Builder meterRegistry(@Nullable MeterRegistry meterRegistry) {
            this.meterRegistry = meterRegistry;
            return this;
        }

        public Builder queryCache(@Nullable NabehQueryCache queryCache) {
            this.queryCache = queryCache;
            return this;
        }

        public Builder conversationMemory(@Nullable NabehConversationMemory conversationMemory) {
            this.conversationMemory = conversationMemory;
            return this;
        }

        public Builder explainPlanAnalyzer(@Nullable ExplainPlanAnalyzer explainPlanAnalyzer) {
            this.explainPlanAnalyzer = explainPlanAnalyzer;
            return this;
        }

        public Builder cacheIdentity(@Nullable CacheIdentity cacheIdentity) {
            this.cacheIdentity = cacheIdentity;
            return this;
        }

        public Builder chatExecutor(@Nullable ExecutorService chatExecutor) {
            this.chatExecutor = chatExecutor;
            return this;
        }

        public Builder schemaLinker(@Nullable SchemaLinker schemaLinker) {
            this.schemaLinker = schemaLinker;
            return this;
        }

        public Builder planner(@Nullable SqlPlanner planner) {
            this.planner = planner;
            return this;
        }

        public Builder askAudit(@Nullable AskAudit askAudit) {
            this.askAudit = askAudit;
            return this;
        }

        public Builder chatHistory(@Nullable NabehChatHistory chatHistory) {
            this.chatHistory = chatHistory;
            return this;
        }

        public Builder observationRegistry(@Nullable ObservationRegistry observationRegistry) {
            this.observationRegistry = observationRegistry;
            return this;
        }

        public Builder continuationService(@Nullable ContinuationService continuationService) {
            this.continuationService = continuationService;
            return this;
        }

        public Builder messageCatalog(@Nullable MessageCatalog messageCatalog) {
            this.messageCatalog = messageCatalog;
            return this;
        }

        public Builder languagePacks(@Nullable LanguagePacks languagePacks) {
            this.languagePacks = languagePacks;
            return this;
        }

        public Builder questionNormalizer(@Nullable CanonicalQuestionNormalizer questionNormalizer) {
            this.questionNormalizer = questionNormalizer;
            return this;
        }

        public DefaultNabehService build() {
            return new DefaultNabehService(this);
        }
    }

    @Override
    public QueryResult ask(AskRequest request) {
        return ask(request, CallerScope.HOST, event -> {
        }, QueryCancellation.noop());
    }

    @Override
    public QueryResult ask(AskRequest request, Consumer<StageEvent> eventConsumer) {
        return ask(request, CallerScope.HOST, eventConsumer, QueryCancellation.noop());
    }

    @Override
    public QueryResult ask(AskRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
            QueryCancellation cancellation) {
        return ask(request, scope, eventConsumer, cancellation, AskOrigin.INTERNAL);
    }

    @Override
    public QueryResult ask(AskRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
            QueryCancellation cancellation, AskOrigin origin) {
        return ask(request, scope, eventConsumer, cancellation, origin, null);
    }

    public QueryResult ask(AskRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
            QueryCancellation cancellation, AskOrigin origin, @Nullable Integer pageSizeOverride) {
        Objects.requireNonNull(request, "request must not be null");
        Objects.requireNonNull(scope, "scope must not be null");
        Objects.requireNonNull(eventConsumer, "eventConsumer must not be null");
        Objects.requireNonNull(cancellation, "cancellation must not be null");
        AskOrigin effectiveOrigin = origin == null ? AskOrigin.INTERNAL : origin;
        ChatHistorySignals.begin();
        AuditDraft draft = new AuditDraft(request, scope, effectiveOrigin);
        Instant historyAskedAt = null;
        if (chatHistory != null && properties.getChatHistory().isEnabled()) {
            try {
                historyAskedAt = chatHistory.clock();
            } catch (RuntimeException ex) {
                log.warn("Chat history clock failed; this ask will not be stored: {}", ex.toString());
                ChatHistorySignals.set("failed");
            }
        }
        QueryResult produced = null;

        boolean expectDegraded = expectsDegradedCache();
        String question = request.question();

        // The planner invokes this gate after a cache hit and the DML guard, before
        // the first LLM call. Acquiring lazily keeps the pre-extraction behavior:
        // cache hits and mutative questions never consume a concurrency slot. The
        // guard makes a re-plan invoked by the execution repair bridge reuse the
        // already acquired slot.
        AtomicBoolean acquired = new AtomicBoolean(false);
        Runnable acquireConcurrencySlot = () -> {
            if (acquired.get()) {
                return;
            }
            int maxConcurrent = properties.getQuery().getMaxConcurrentQueries();
            if (maxConcurrent <= 0 || !concurrencyLimiter.tryAcquire()) {
                throw new TooManyConcurrentQueriesException(
                        "Nabeh query rejected: maximum concurrent query limit (" + maxConcurrent + ") reached",
                        maxConcurrent);
            }
            acquired.set(true);
        };

        boolean includeStatement = properties.getOtel().isIncludeStatement();
        int statementMaxLength = properties.getOtel().getStatementMaxLength();
        String dialect = semanticModel.dialect() == null || semanticModel.dialect().isBlank() ? "unknown"
                : semanticModel.dialect();
        Observation askObservation = Observation.createNotStarted(NabehObservationKeys.ASK, observationRegistry)
                .lowCardinalityKeyValue("fastMode", String.valueOf(properties.getPipeline().isFastMode()))
                .lowCardinalityKeyValue("dialect", dialect).start();
        NabehObservations.actor(askObservation, scope.actorId(), scope.tenantId());
        NabehObservations.statement(askObservation, NabehObservationKeys.QUESTION, question, includeStatement,
                statementMaxLength);
        try (Observation.Scope askScope = askObservation.openScope()) {
            try {
                // Stage 0a: Conversational continuation & pagination fast path (0 LLM calls, no cache, no memory)
                if (continuationService != null && properties.getContinuation().isEnabled()
                        && request.conversationId() != null && !request.conversationId().isBlank()) {
                    ContinuationOutcome cont = continuationService.tryContinue(request, scope, eventConsumer,
                            cancellation, acquireConcurrencySlot, effectiveOrigin, this::synthesizeAnswer);
                    if (cont instanceof ContinuationOutcome.PageServed served) {
                        askObservation.lowCardinalityKeyValue("continuation", "true");
                        askObservation.lowCardinalityKeyValue("continuation.action", served.action());
                        askObservation.lowCardinalityKeyValue("continuation.outcome", served.outcomeTag());
                        askObservation.lowCardinalityKeyValue("outcome", "success");
                        askObservation.lowCardinalityKeyValue("cache", "bypass");
                        NabehObservations.statement(askObservation, NabehObservationKeys.SQL, served.sql(),
                                includeStatement, statementMaxLength);
                        if (meterRegistry != null) {
                            meterRegistry.counter("nabeh.asks", "outcome", "success", "fastMode",
                                    String.valueOf(properties.getPipeline().isFastMode()), "language",
                                    served.language()).increment();
                        }
                        draft.noteContinuation(served.sql(), served.explanation(), served.language(), served.rowCount(),
                                served.result().answer(), served.stageTimings(), served.result().warnings(),
                                continuationService.serializeSnapshot(served.snapshot()));
                        draft.noteCursorId(served.updatedRecord().cursorId());
                        produced = served.result();
                        return served.result();
                    }
                    if (cont instanceof ContinuationOutcome.BoundaryNotice notice) {
                        askObservation.lowCardinalityKeyValue("continuation", "true");
                        askObservation.lowCardinalityKeyValue("continuation.action", notice.action());
                        askObservation.lowCardinalityKeyValue("continuation.outcome", notice.outcomeTag());
                        askObservation.lowCardinalityKeyValue("outcome", "boundary");
                        askObservation.lowCardinalityKeyValue("cache", "bypass");
                        draft.noteBoundaryNotice(null, null, notice.language(), notice.result().answer(),
                                notice.createHistoryChat(), continuationService.serializeSnapshot(notice.snapshot()));
                        produced = notice.result();
                        return notice.result();
                    }
                }
                askObservation.lowCardinalityKeyValue("continuation", "false");

                // Stages 0-4: cache lookup, DML guard, interpret, schema link, generate,
                // validate/repair, and EXPLAIN. Shared with report mode.
                PlannedSql planned = planner.plan(request, scope, QueryMode.INSIGHT, null, eventConsumer, cancellation,
                        acquireConcurrencySlot);
                draft.notePlanned(planned);
                Map<Stage, Long> stageTimings = new EnumMap<>(planned.stageTimings());
                List<String> warnings = new ArrayList<>(planned.warnings());

                // Stage 5: EXECUTE & JDBC ERROR SELF-REPAIR BRIDGE
                long t5Start = System.currentTimeMillis();
                eventConsumer.accept(StageEvent.started(Stage.EXECUTE, "Executing query on read-only database"));
                ExecutionResult executionResult = null;
                PlannedSql current = planned;
                int repairAttempts = 0;
                int maxRepairAttempts = properties.getQuery().getMaxRepairAttempts();
                int timeoutSeconds = (int) properties.getQuery().getStatementTimeout().toSeconds();
                int configuredMaxRows = properties.getQuery().getMaxRows();
                int baseMaxRows = configuredMaxRows > 0 ? configuredMaxRows : executor.getDefaultMaxRows();
                int effectiveMaxRows = pageSizeOverride != null && pageSizeOverride > 0
                        ? Math.min(baseMaxRows, pageSizeOverride)
                        : baseMaxRows;
                long maxBytes = properties.getQuery().getMaxBytes();
                boolean explicitRowLimit = SqlLimits.hasExplicitRowLimit(question, languagePacks);
                boolean probeEligible = continuationService != null && properties.getContinuation().isEnabled();
                int turn1PageSize = effectiveMaxRows;
                int turn1Offset = 0;
                boolean activeProbe = false;

                int executeAttempt = 1;
                NabehObservations.StageSpan execute = NabehObservations.stage(observationRegistry, Stage.EXECUTE,
                        executeAttempt);
                try {
                    while (executionResult == null) {
                        if (cancellation.isCancelled()) {
                            throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client");
                        }
                        boolean repair = false;
                        SQLException sqlFailure = null;
                        try (Observation.Scope ignored = execute.open()) {
                            try {
                                activeProbe = false;
                                OptionalLong applied = SqlLimits.explicitTopLevelLimit(current.sql());
                                OptionalLong explicitOffset = SqlLimits.explicitTopLevelOffset(current.sql());
                                turn1PageSize = applied.isPresent()
                                        ? (int) Math.min(effectiveMaxRows, Math.max(1L, applied.getAsLong()))
                                        : effectiveMaxRows;
                                turn1Offset = (int) Math.min(Integer.MAX_VALUE,
                                        Math.max(0L, explicitOffset.orElse(0L)));
                                String execSql = current.sql();
                                if (probeEligible && !SqlLimits.isScalarAggregate(current.sql())) {
                                    String baseSql = SqlLimits.withoutTopLevelPagination(current.sql());
                                    if (baseSql != null && !baseSql.isBlank()) {
                                        execSql = SqlLimits.withPagination(baseSql, (long) turn1PageSize + 1L,
                                                turn1Offset);
                                        activeProbe = true;
                                    }
                                }
                                executionResult = activeProbe
                                        ? executor.execute(execSql, timeoutSeconds, turn1PageSize, maxBytes, true,
                                                cancellation)
                                        : executor.execute(execSql, timeoutSeconds, effectiveMaxRows, maxBytes,
                                                cancellation);
                                execute.sql(current.sql(), includeStatement, statementMaxLength);
                                NabehObservations.statement(askObservation, NabehObservationKeys.SQL, current.sql(),
                                        includeStatement, statementMaxLength);
                                execute.rowCount(executionResult.rowCount());
                            } catch (SQLException e) {
                                String sqlState = e.getSQLState();
                                boolean isSyntaxOrSchemaError = sqlState != null && sqlState.startsWith("42");
                                if (isSyntaxOrSchemaError && repairAttempts < maxRepairAttempts) {
                                    repair = true;
                                    sqlFailure = e;
                                    execute.sql(current.sql(), includeStatement, statementMaxLength);
                                    execute.errorClass(e.getClass().getSimpleName());
                                    execute.stop();
                                } else {
                                    eventConsumer.accept(
                                            StageEvent.failed(Stage.EXECUTE, "Execution failed: " + e.getMessage()));
                                    InvalidSqlException failed = new InvalidSqlException(
                                            "Database query execution failed: " + e.getMessage(), current.sql(), e);
                                    execute.fail(failed);
                                    throw failed;
                                }
                            }
                        }
                        if (!repair) {
                            continue;
                        }
                        repairAttempts++;
                        eventConsumer.accept(StageEvent.info(Stage.EXECUTE,
                                "Database execution syntax/schema error (repair attempt " + repairAttempts + "): "
                                        + sqlFailure.getMessage() + ". Triggering repair bridge."));
                        try {
                            current = planner.plan(request, scope, QueryMode.INSIGHT,
                                    new SqlPlanner.PlanFeedback(current.sql(), sqlFailure.getMessage()), eventConsumer,
                                    cancellation, acquireConcurrencySlot);
                            draft.notePlanned(current);
                        } catch (GuardRejectedException guardRejected) {
                            // The planner reports the validation failure on VALIDATE; the
                            // execution stage that triggered the repair also fails.
                            eventConsumer.accept(StageEvent.failed(Stage.EXECUTE, guardRejected.getMessage()));
                            throw guardRejected;
                        }
                        warnings.addAll(current.warnings());
                        execute = NabehObservations.stage(observationRegistry, Stage.EXECUTE, ++executeAttempt);
                    }
                } catch (RuntimeException ex) {
                    execute.fail(ex);
                    throw ex;
                } finally {
                    execute.stop();
                }

                eventConsumer.accept(StageEvent.completed(Stage.EXECUTE,
                        "Query returned " + executionResult.rowCount() + " rows", executionResult));
                draft.noteRowCount(executionResult.rowCount());
                stageTimings.put(Stage.EXECUTE, System.currentTimeMillis() - t5Start);

                if (cancellation.isCancelled()) {
                    throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client");
                }

                Long totalRowCount = (activeProbe && !executionResult.hasMore()) ? null
                        : resolveTotalRowCount(current.sql(), executionResult, timeoutSeconds, cancellation, warnings,
                                turn1PageSize, turn1Offset, current.detectedLanguage());

                // Stage 6: ANSWER
                long t6Start = System.currentTimeMillis();
                String answer = null;
                boolean callerSkipped = Boolean.FALSE.equals(request.synthesizeAnswer());
                boolean synthesize = properties.getAnswer().isEnabled() && !callerSkipped;
                NabehObservations.StageSpan answerSpan = NabehObservations.stage(observationRegistry, Stage.ANSWER, 1);
                try (Observation.Scope ignored = answerSpan.open()) {
                    if (synthesize && executionResult.rowCount() > 0) {
                        eventConsumer.accept(StageEvent.started(Stage.ANSWER, "Synthesizing conversational response"));
                        answer = synthesizeAnswer(question, current.detectedLanguage(), executionResult, totalRowCount);
                        eventConsumer.accept(StageEvent.completed(Stage.ANSWER, "Answer synthesized", answer));
                    } else {
                        eventConsumer.accept(StageEvent.info(Stage.ANSWER,
                                callerSkipped ? "Answer synthesis skipped (caller request)"
                                        : "Answer generation skipped (0 rows or disabled)"));
                    }
                } catch (RuntimeException ex) {
                    answerSpan.fail(ex);
                    throw ex;
                } finally {
                    answerSpan.stop();
                }
                stageTimings.put(Stage.ANSWER, System.currentTimeMillis() - t6Start);

                if (meterRegistry != null) {
                    meterRegistry
                            .counter("nabeh.asks", "outcome", "success", "fastMode",
                                    String.valueOf(properties.getPipeline().isFastMode()), "language",
                                    current.detectedLanguage() != null ? current.detectedLanguage() : "unknown")
                            .increment();

                    for (Map.Entry<Stage, Long> entry : stageTimings.entrySet()) {
                        meterRegistry.timer("nabeh.stage." + entry.getKey().name().toLowerCase())
                                .record(Duration.ofMillis(entry.getValue()));
                    }
                }

                QueryResult finalResult = new QueryResult(current.sql(), current.explanation(), answer,
                        current.detectedLanguage(), executionResult.columns(), executionResult.rows(),
                        executionResult.rowCount(), stageTimings, warnings).withCached(planned.cached())
                                .withTotalRowCount(totalRowCount);

                if (continuationService != null && properties.getContinuation().isEnabled()) {
                    var initial = continuationService.recordInitialPage(request, scope, current, executionResult,
                            totalRowCount, explicitRowLimit, turn1PageSize, turn1Offset);
                    if (initial != null) {
                        finalResult = finalResult.withPagination(initial.pageInfo());
                        draft.notePaginationJson(initial.snapshotJson());
                        if (initial.snapshotJson() != null) {
                            draft.noteCursorId(initial.record().cursorId());
                        }
                    }
                }

                // Store on the same tier this ask looked up. A compact or timed-out
                // answer is kept only while linking is expected to stay degraded.
                if (!planned.cached() && current.degraded() == expectDegraded && current.cacheKey() != null
                        && properties.getCache().isEnabled() && queryCache != null) {
                    queryCache.put(current.cacheKey(), question, current.cachePartition(),
                            new CachedSql(current.sql(), current.explanation(), current.detectedLanguage(), warnings));
                }

                // Append to conversation memory
                if (properties.getMemory().isEnabled() && conversationMemory != null
                        && request.conversationId() != null) {
                    String conversationKey = CallerKeys.conversation(scope, request.conversationId());
                    try {
                        conversationMemory.addTurn(conversationKey, new ConversationTurn(question, current.sql(),
                                current.explanation(), answer, System.currentTimeMillis()));
                    } catch (Exception e) {
                        log.warn("Conversation memory write failed; the answer is still returned: {}", e.getMessage());
                    }
                }

                draft.succeed(answer, stageTimings, warnings, planned.cached());
                produced = finalResult;
                askObservation.lowCardinalityKeyValue("outcome", "success");
                askObservation.lowCardinalityKeyValue("cache", planned.cached() ? "hit" : "miss");
                return finalResult;
            } catch (Exception e) {
                draft.fail(e);
                askObservation.lowCardinalityKeyValue("outcome", "error");
                askObservation.lowCardinalityKeyValue("error", e.getClass().getSimpleName());
                askObservation.error(e);
                if (meterRegistry != null) {
                    meterRegistry.counter("nabeh.asks", "outcome", "error", "error", e.getClass().getSimpleName(),
                            "fastMode", String.valueOf(properties.getPipeline().isFastMode())).increment();
                }
                throw e;
            } finally {
                if (acquired.get()) {
                    concurrencyLimiter.release();
                }
                recordAudit(draft);
                recordChatHistory(draft, produced, historyAskedAt);
            }
        } finally {
            askObservation.stop();
        }
    }

    private void recordChatHistory(AuditDraft draft, @Nullable QueryResult produced, @Nullable Instant askedAt) {
        if (chatHistory == null || !properties.getChatHistory().isEnabled()) {
            return;
        }
        if ("failed".equals(ChatHistorySignals.consume())) {
            ChatHistorySignals.set("failed");
            return;
        }
        String header = chatHistory.recordAsk(draft, produced, askedAt);
        if (header != null) {
            ChatHistorySignals.set(header);
        }
    }

    /** Best-effort. A failed write is logged and the ask's result or error is unchanged. */
    private void recordAudit(AuditDraft draft) {
        if (askAudit == null || !properties.getAudit().isEnabled()) {
            return;
        }
        try {
            askAudit.record(draft.toRecord(Instant.now()));
        } catch (Exception ex) {
            log.warn("Ask audit write failed; the answer is still returned: {}", ex.getMessage());
        }
    }

    @Override
    public QueryResult fetchPage(PageRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
            QueryCancellation cancellation, AskOrigin origin) {
        return fetchPage(request, scope, eventConsumer, cancellation, origin, null);
    }

    public QueryResult fetchPage(PageRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
            QueryCancellation cancellation, AskOrigin origin, @Nullable Integer maxConsecutivePages) {
        Objects.requireNonNull(request, "request must not be null");
        Objects.requireNonNull(scope, "scope must not be null");
        Objects.requireNonNull(eventConsumer, "eventConsumer must not be null");
        Objects.requireNonNull(cancellation, "cancellation must not be null");
        if (continuationService == null || !properties.getContinuation().isEnabled()) {
            throw new NabehException("CONTINUATION_DISABLED", "Conversational pagination is disabled");
        }

        AskOrigin effectiveOrigin = origin == null ? AskOrigin.INTERNAL : origin;
        String placeholderQuestion = "[cursor]";
        AuditDraft draft = new AuditDraft(
                new AskRequest(placeholderQuestion, null, null, false, request.synthesizeAnswer(), null), scope,
                effectiveOrigin);
        AtomicBoolean acquired = new AtomicBoolean(false);
        Runnable acquireConcurrencySlot = () -> {
            if (acquired.get()) {
                return;
            }
            int maxConcurrent = properties.getQuery().getMaxConcurrentQueries();
            if (maxConcurrent <= 0 || !concurrencyLimiter.tryAcquire()) {
                throw new TooManyConcurrentQueriesException(
                        "Nabeh query rejected: maximum concurrent query limit (" + maxConcurrent + ") reached",
                        maxConcurrent);
            }
            acquired.set(true);
        };

        boolean includeStatement = properties.getOtel().isIncludeStatement();
        int statementMaxLength = properties.getOtel().getStatementMaxLength();
        String dialect = semanticModel.dialect() == null || semanticModel.dialect().isBlank() ? "unknown"
                : semanticModel.dialect();
        Observation obs = Observation.createNotStarted(NabehObservationKeys.ASK, observationRegistry)
                .lowCardinalityKeyValue("fastMode", String.valueOf(properties.getPipeline().isFastMode()))
                .lowCardinalityKeyValue("dialect", dialect).lowCardinalityKeyValue("continuation", "true")
                .lowCardinalityKeyValue("continuation.action", "page_fetch").lowCardinalityKeyValue("cache", "bypass")
                .start();
        NabehObservations.actor(obs, scope.actorId(), scope.tenantId());
        try (Observation.Scope obsScope = obs.openScope()) {
            try {
                var fetched = continuationService.fetchPage(request, scope, eventConsumer, cancellation,
                        acquireConcurrencySlot, maxConsecutivePages, effectiveOrigin, this::synthesizeAnswer);
                QueryResult result = fetched.result();
                draft = new AuditDraft(
                        new AskRequest(fetched.record().rootQuestion(), null, fetched.record().conversationId(), false,
                                request.synthesizeAnswer(), fetched.record().language()),
                        scope, effectiveOrigin);
                draft.noteContinuation(result.sql() != null ? result.sql() : fetched.record().rootSql(),
                        result.explanation(), result.language(), result.rowCount(), result.answer(),
                        result.stageTimings(), result.warnings(), null);
                if (chatHistory != null && properties.getChatHistory().isEnabled()
                        && fetched.record().conversationId() != null) {
                    chatHistory.recordPageAdvance(scope, fetched.record(), result.pagination(), result.rowCount(),
                            result.totalRowCount());
                }
                NabehObservations.statement(obs, NabehObservationKeys.QUESTION, fetched.record().rootQuestion(),
                        includeStatement, statementMaxLength);
                NabehObservations.statement(obs, NabehObservationKeys.SQL, result.sql(), includeStatement,
                        statementMaxLength);
                obs.lowCardinalityKeyValue("continuation.action", fetched.action());
                obs.lowCardinalityKeyValue("continuation.outcome", fetched.outcomeTag());
                obs.lowCardinalityKeyValue("outcome", "success");
                if (meterRegistry != null) {
                    meterRegistry.counter("nabeh.asks", "outcome", "success", "fastMode",
                            String.valueOf(properties.getPipeline().isFastMode()), "language",
                            result.language() != null ? result.language() : "unknown").increment();
                }
                return result;
            } catch (Exception e) {
                draft.fail(e);
                obs.lowCardinalityKeyValue("continuation.outcome", fetchErrorOutcomeTag(e));
                obs.lowCardinalityKeyValue("outcome", "error");
                obs.lowCardinalityKeyValue("error", e.getClass().getSimpleName());
                obs.error(e);
                if (meterRegistry != null) {
                    meterRegistry.counter("nabeh.asks", "outcome", "error", "error", e.getClass().getSimpleName(),
                            "fastMode", String.valueOf(properties.getPipeline().isFastMode())).increment();
                }
                throw e;
            } finally {
                if (acquired.get()) {
                    concurrencyLimiter.release();
                }
                recordAudit(draft);
            }
        } finally {
            obs.stop();
        }
    }

    /**
     * Reconciles cursor and stored-turn state after a caller (such as MCP byte-capping) served fewer rows than were
     * fetched.
     */
    public void syncServedRows(CallerScope scope, String cursorId, int offset, int servedCount) {
        if (continuationService == null) {
            return;
        }
        String conversationId = continuationService.syncServedRows(scope, cursorId, offset, servedCount);
        if (conversationId != null && chatHistory != null && properties.getChatHistory().isEnabled()) {
            chatHistory.recordServedRowsSync(scope, conversationId, cursorId, offset, servedCount);
        }
    }

    @Override
    public SqlRunResult runSql(SqlRunRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
            QueryCancellation cancellation) {
        Objects.requireNonNull(request, "request must not be null");
        Objects.requireNonNull(scope, "scope must not be null");
        Objects.requireNonNull(eventConsumer, "eventConsumer must not be null");
        Objects.requireNonNull(cancellation, "cancellation must not be null");

        RunSql runSql = properties.getRunSql();
        if (!runSql.isEnabled()) {
            recordRunSqlOutcome("disabled");
            throw new NabehException("RUN_SQL_DISABLED", "run-sql is disabled (nabeh.run-sql.enabled=false)",
                    Map.of("property", "nabeh.run-sql.enabled"));
        }

        String sql = request.sql().trim();
        int cap = runSql.getMaxRows();
        int queryMaxRows = properties.getQuery().getMaxRows();
        if (queryMaxRows > 0 && cap > queryMaxRows) {
            cap = queryMaxRows;
        }
        cap = Math.max(1, cap);

        List<String> warnings = new ArrayList<>();
        boolean acquired = false;
        long startedNanos = System.nanoTime();
        int executedRows = 0;
        String sanitized;
        Long estimatedRows = null;
        String outcome = "error";
        try {
            if (sql.isEmpty()) {
                throw new NabehException("INVALID_SQL", "SQL statement must not be blank");
            }
            int maxSqlChars = runSql.getMaxSqlChars();
            if (maxSqlChars > 0 && sql.length() > maxSqlChars) {
                throw new NabehException("SQL_TOO_LONG",
                        "SQL statement is " + sql.length() + " characters, above the maximum of " + maxSqlChars,
                        Map.of("length", sql.length(), "maxSqlChars", maxSqlChars));
            }

            eventConsumer.accept(StageEvent.started(Stage.VALIDATE, "Validating caller-authored SQL"));
            SqlGuardResult guardResult = sqlGuard.validate(sql, new GuardLimits(null, cap, LimitPolicy.REJECT));
            if (!guardResult.valid()) {
                eventConsumer.accept(StageEvent.failed(Stage.VALIDATE, "SQL rejected by the guard"));
                throw guardFailure(guardResult, sql, cap);
            }
            sanitized = Objects.requireNonNull(guardResult.sanitizedSql(), "sanitizedSql must not be null");

            int maxConcurrent = properties.getQuery().getMaxConcurrentQueries();
            if (maxConcurrent <= 0 || !concurrencyLimiter.tryAcquire()) {
                throw new TooManyConcurrentQueriesException(
                        "Nabeh query rejected: maximum concurrent query limit (" + maxConcurrent + ") reached",
                        maxConcurrent);
            }
            acquired = true;

            if (properties.getQuery().isExplainCheckEnabled() && explainPlanAnalyzer != null) {
                try (Connection conn = executor.getDataSource().getConnection()) {
                    ExplainPlanAnalyzer.ExplainAnalysis analysis = explainPlanAnalyzer.analyze(conn, sanitized,
                            semanticModel.dialect(), properties.getQuery().getMaxEstimatedRows());
                    if (analysis.failed()) {
                        throw new NabehException("EXPLAIN_UNAVAILABLE",
                                "Query rejected by EXPLAIN dry-run guard: EXPLAIN analysis failed",
                                Map.of("error", String.join("; ", analysis.warnings())));
                    }
                    if (analysis.runaway()) {
                        throw new NabehException("EXPLAIN_RUNAWAY_SCAN",
                                "Query rejected by EXPLAIN dry-run guard: runaway scan detected",
                                Map.of("estimatedRows", analysis.estimatedRows(), "maxEstimatedRows",
                                        properties.getQuery().getMaxEstimatedRows()));
                    }
                    estimatedRows = analysis.estimatedRows();
                    warnings.addAll(analysis.warnings());
                } catch (SQLException e) {
                    throw new NabehException("EXPLAIN_UNAVAILABLE",
                            "Query rejected by EXPLAIN dry-run guard: database connection error", e,
                            Map.of("error", safeMessage(e)));
                }
            }
            eventConsumer.accept(StageEvent.completed(Stage.VALIDATE, "SQL validated", sanitized));

            if (request.dryRun()) {
                outcome = "dry_run";
                return new SqlRunResult(sanitized, true, estimatedRows, List.of(), List.of(), 0, warnings);
            }

            int timeoutSeconds = (int) properties.getQuery().getStatementTimeout().toSeconds();
            long maxBytes = properties.getQuery().getMaxBytes();
            OptionalLong explicitLimit = SqlLimits.explicitTopLevelLimit(sanitized);
            RunSql.CountCheck countCheck = runSql.getCountCheck();

            eventConsumer
                    .accept(StageEvent.started(Stage.EXECUTE, "Executing caller-authored SQL on read-only database"));
            ExecutionResult executionResult;
            String executedSql = sanitized;
            if (explicitLimit.isPresent()) {
                // Provably bounded; the guard already rejected an explicit limit above the cap.
                executionResult = executor.execute(sanitized, timeoutSeconds, cap + 1, maxBytes, cancellation);
            } else if (countCheck == RunSql.CountCheck.ALWAYS) {
                String countSql = "SELECT COUNT(*) AS nabeh_count FROM (" + sanitized + ") AS nabeh_count_sub";
                ExecutionResult countResult;
                try {
                    countResult = executor.execute(countSql, timeoutSeconds, 2, 1024L, cancellation);
                } catch (SQLException e) {
                    throw new NabehException("COUNT_FAILED",
                            "The row-count probe failed: " + safeMessage(e) + ". Add an explicit LIMIT of " + cap
                                    + " or less to skip the probe, or set count-check=auto.",
                            e, Map.of("maxRows", cap));
                }
                long count = firstColumnAsLong(countResult);
                if (count > cap) {
                    throw tooManyRowsFromCount(count, cap);
                }
                executionResult = executor.execute(sanitized, timeoutSeconds, cap + 1, maxBytes, cancellation);
            } else {
                // AUTO: the execution itself is the probe. Fail fast on a stale-high estimate
                // so a runaway plan is rejected before transferring any rows.
                if (estimatedRows != null && estimatedRows > cap) {
                    throw new NabehException("TOO_MANY_ROWS",
                            "The query plan estimates " + estimatedRows + " rows, above the run-sql limit of " + cap
                                    + ". Add a WHERE clause or aggregate the data; add an explicit LIMIT " + cap
                                    + " (or less) to run it anyway.",
                            Map.of("estimatedRows", estimatedRows, "maxRows", cap));
                }
                String probeSql = SqlLimits.withProbeLimit(sanitized, (long) cap + 1);
                warnings.add("executed with probe LIMIT " + (cap + 1));
                executedSql = probeSql;
                executionResult = executor.execute(probeSql, timeoutSeconds, cap + 1, maxBytes, cancellation);
            }

            if (cancellation.isCancelled()) {
                throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client");
            }
            executedRows = executionResult.rowCount();
            if (executionResult.rowCount() > cap) {
                // AUTO's server-side probe stops at cap+1, so the exact total is unknown.
                // ALWAYS knows the total only up to the count->execute race; report the
                // observed row count as a backstop, not as an exact count.
                throw tooManyRowsOverCap(cap,
                        countCheck == RunSql.CountCheck.ALWAYS ? executionResult.rowCount() : null);
            }
            eventConsumer.accept(
                    StageEvent.completed(Stage.EXECUTE, "Query returned " + executionResult.rowCount() + " rows"));
            outcome = "success";
            return new SqlRunResult(executedSql, false, estimatedRows, executionResult.columns(),
                    executionResult.rows(), executionResult.rowCount(), warnings);
        } catch (NabehException ex) {
            outcome = runSqlOutcome(ex);
            throw ex;
        } catch (SQLException ex) {
            if (cancellation.isCancelled()) {
                throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client", ex);
            }
            throw new QueryExecutionFailedException("Database query execution failed: " + safeMessage(ex), ex,
                    isRetryableSqlFailure(ex), ex.getSQLState());
        } finally {
            long durationMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            log.info("run-sql actor={} outcome={} rows={} durationMs={}", scope.actorId(), outcome, executedRows,
                    durationMs);
            if (log.isDebugEnabled()) {
                log.debug("run-sql actor={} sql={}", scope.actorId(), sql);
            }
            recordRunSqlOutcome(outcome);
            if (acquired) {
                concurrencyLimiter.release();
            }
        }
    }

    private void recordRunSqlOutcome(String outcome) {
        if (meterRegistry != null) {
            meterRegistry.counter("nabeh.runsql", "outcome", outcome).increment();
        }
    }

    private static String runSqlOutcome(NabehException ex) {
        return switch (ex.getErrorCode()) {
            case "TOO_MANY_ROWS" -> "too_many_rows";
            case "COUNT_FAILED" -> "count_failed";
            case "RUN_SQL_DISABLED" -> "disabled";
            case "INVALID_SQL", "SQL_TOO_LONG", "GUARD_REJECTED", "LIMIT_EXCEEDS_CAP", "EXPLAIN_RUNAWAY_SCAN",
                    "EXPLAIN_UNAVAILABLE" -> "guard_rejected";
            default -> "error";
        };
    }

    /**
     * Classifies retryability from the standard JDBC exception hierarchy only.
     * <p>
     * JDBC drivers for different databases report transient conditions through {@link SQLTransientException} and
     * {@link SQLRecoverableException} (and their subclasses such as {@link java.sql.SQLTimeoutException} and
     * {@link java.sql.SQLTransientConnectionException}). Checking those types avoids a database-specific SQLState or
     * vendor-error-code table, so the same policy works with MySQL, PostgreSQL, SQL Server, Oracle, H2, and others. A
     * plain {@link SQLException} is treated as non-retryable unless a transient/recoverable exception appears in its
     * cause chain; drivers that do not use the JDBC subtypes therefore fail safe (no automatic retry).
     */
    private static boolean isRetryableSqlFailure(SQLException ex) {
        for (Throwable current = ex; current != null; current = current.getCause()) {
            if (current instanceof SQLTransientException || current instanceof SQLRecoverableException) {
                return true;
            }
            if (current instanceof SQLNonTransientException) {
                return false;
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return false;
    }

    private RuntimeException guardFailure(SqlGuardResult guardResult, String sql, int cap) {
        for (SqlViolation violation : guardResult.violations()) {
            if ("LIMIT_EXCEEDS_CAP".equals(violation.code())) {
                return new NabehException("LIMIT_EXCEEDS_CAP", violation.message(), Map.of("maxRows", cap, "limit",
                        violation.offendingToken() == null ? "" : violation.offendingToken()));
            }
        }
        return new GuardRejectedException("SQL failed security/semantic validation: " + guardResult.violations(), sql,
                guardResult.violations());
    }

    private static NabehException tooManyRowsFromCount(long count, int cap) {
        return new NabehException("TOO_MANY_ROWS",
                "This query would return " + count + " rows, above the run-sql limit of " + cap
                        + ". Add a WHERE clause, aggregate the data, or add LIMIT " + cap
                        + " (or less), then call run-sql again.",
                Map.of("countedRows", count, "maxRows", cap));
    }

    private static NabehException tooManyRowsOverCap(int cap, @Nullable Integer observedRowCount) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("maxRows", cap);
        if (observedRowCount != null) {
            details.put("rowCount", observedRowCount);
        }
        return new NabehException("TOO_MANY_ROWS",
                "This query returns more rows than the run-sql limit of " + cap
                        + ". Add a WHERE clause, aggregate the data, or add LIMIT " + cap
                        + " (or less), then call run-sql again.",
                details);
    }

    private static long firstColumnAsLong(ExecutionResult result) {
        if (result.rows().isEmpty()) {
            return 0L;
        }
        Object value = result.rows().get(0).values().stream().findFirst().orElse(0L);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value != null) {
            try {
                return Long.parseLong(value.toString());
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return 0L;
    }

    private static String safeMessage(Exception ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }

    @Override
    public void evictCachedSql(CallerScope scope, String question, String sql) {
        Objects.requireNonNull(scope, "scope must not be null");
        if (queryCache == null || !properties.getCache().isEnabled() || question == null || question.isBlank()
                || sql == null || sql.isBlank()) {
            return;
        }
        for (boolean degraded : new boolean[] { false, true }) {
            String cachePartition = cachePartitionKey(scope.partitionKey(), degraded);
            String partition = QueryCacheKey.partitionOf(semanticModel.catalog(), semanticModel.dialect(), null,
                    properties.getPipeline().isFastMode(), cachePartition, cacheIdentity.semanticFingerprint(),
                    cacheIdentity.modelId());
            String cacheKey = QueryCacheKey.of(question, semanticModel.catalog(), semanticModel.dialect(), null,
                    properties.getPipeline().isFastMode(), cachePartition, cacheIdentity.semanticFingerprint(),
                    cacheIdentity.modelId(), questionNormalizer, Clock.systemUTC());
            queryCache.invalidate(cacheKey);
            queryCache.invalidateMatching(partition, sql);
        }
    }

    /**
     * Wide catalogs stay on the compact prompt until a vector index is ready. Those asks share a cache tier. Small
     * catalogs and a ready index do not.
     */
    private boolean expectsDegradedCache() {
        SchemaLinkMode mode = SchemaLinkMode.fromString(properties.getSchemaLinking().getMode());
        if (mode == SchemaLinkMode.NEVER) {
            return false;
        }
        if (semanticModel.tables().size() <= properties.getSchemaLinking().getFullRenderMaxTables()) {
            return false;
        }
        if (schemaLinker instanceof VectorSchemaLinker vector) {
            return !vector.indexReady();
        }
        return true;
    }

    private static String cachePartitionKey(String partitionKey, boolean degraded) {
        return partitionKey + (degraded ? "|tier=degraded" : "|tier=healthy");
    }

    private String callChatClientWithTimeout(@Nullable String systemPrompt, String userPrompt) {
        Duration timeout = properties.getAi().getRequestTimeout();
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            timeout = Duration.ofSeconds(30);
        }

        try {
            Observation parent = observationRegistry.getCurrentObservation();
            return CompletableFuture.supplyAsync(() -> {
                if (parent == null) {
                    return callModel(systemPrompt, userPrompt);
                }
                try (Observation.Scope scope = parent.openScope()) {
                    return callModel(systemPrompt, userPrompt);
                }
            }, chatExecutor).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException te) {
            throw new LlmUnavailableException("AI language model request timed out after " + timeout.toMillis() + "ms",
                    te);
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
            if (cause instanceof NabehException ne) {
                throw ne;
            }
            throw new LlmUnavailableException("AI language model request failed: " + cause.getMessage(), cause);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new LlmUnavailableException("AI language model request interrupted", ie);
        }
    }

    private String callModel(@Nullable String systemPrompt, String userPrompt) {
        var spec = chatClient.prompt().user(userPrompt);
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            spec = spec.system(systemPrompt);
        }
        return spec.call().content();
    }

    private record ExpansionResult(boolean expanded, SchemaPromptSelection newSelection, String newSystemPrompt) {
    }

    private static String fetchErrorOutcomeTag(Exception e) {
        if (e instanceof CursorExpiredException) {
            return "expired";
        }
        if (e instanceof InvalidCursorException) {
            return "invalid";
        }
        if (e instanceof PaginationBudgetExceededException) {
            return "budget_exceeded";
        }
        if (e instanceof NabehException ne && "OFFSET_CAP_EXCEEDED".equals(ne.getErrorCode())) {
            return "cap_reached";
        }
        return "error";
    }

    /**
     * When the result filled the applied row limit it may be truncated. Counts the real total over the same query
     * without its top-level LIMIT. Returns {@code null} when the result is complete or the total cannot be determined
     * (the caller is then told the result was capped).
     */
    private @Nullable Long resolveTotalRowCount(String sql, ExecutionResult result, int timeoutSeconds,
            QueryCancellation cancellation, List<String> warnings, long expectedPageSize, long initialOffset,
            @Nullable String language) {
        if (!result.hasMore()) {
            OptionalLong applied = SqlLimits.explicitTopLevelLimit(sql);
            if (applied.isEmpty() || result.rowCount() < Math.min(expectedPageSize, applied.getAsLong())) {
                return null;
            }
        }
        String effectiveLang = language != null && !language.isBlank() ? language : "en";
        if (!properties.getQuery().isCountOnTruncate()) {
            warnings.add(messageCatalog.format(effectiveLang, "warnings.resultLimited",
                    Map.of("rowCount", result.rowCount())));
            return null;
        }
        String unlimited = SqlLimits.withoutTopLevelPagination(sql);
        if (unlimited == null) {
            warnings.add(messageCatalog.format(effectiveLang, "warnings.resultLimited",
                    Map.of("rowCount", result.rowCount())));
            return null;
        }
        try {
            String countSql = "SELECT COUNT(*) AS nabeh_count FROM (" + unlimited + ") AS nabeh_count_sub";
            ExecutionResult countResult = executor.execute(countSql, timeoutSeconds, 2, 1024L, cancellation);
            long total = firstColumnAsLong(countResult);
            if (total <= initialOffset + result.rowCount()) {
                return null;
            }
            warnings.add(messageCatalog.format(effectiveLang, "warnings.partialTotalShown",
                    Map.of("rowCount", result.rowCount(), "total", total)));
            return total;
        } catch (Exception e) {
            log.debug("Total row count probe failed: {}", e.getMessage());
            warnings.add(messageCatalog.format(effectiveLang, "warnings.resultLimited",
                    Map.of("rowCount", result.rowCount())));
            return null;
        }
    }

    private @Nullable String synthesizeAnswer(String question, @Nullable String language, ExecutionResult result,
            @Nullable Long totalRowCount) {
        if (properties.getAnswer().isFastScalar() && isScalarResult(result)) {
            return synthesizeScalarAnswer(question, language, result);
        }

        int sampleLimit = Math.min(result.rowCount(), Math.max(1, properties.getAnswer().getSampleRows()));
        List<Map<String, Object>> sample = result.rows().subList(0, sampleLimit);

        String effectiveLang = languagePacks.detectLanguage(question, language);
        LocaleDefinition langDef = messageCatalog.registry().allLocalesByTag().get(effectiveLang);
        String langName = langDef != null ? langDef.englishName() : effectiveLang;
        String packRules = languagePacks.answerPromptRules(effectiveLang);

        String systemPrompt = "You are Nabeh, an expert database assistant that summarizes query results.\n"
                + "CRITICAL DATA INTEGRITY RULE:\n"
                + "Never translate or transliterate database values (such as customer names, person names, city names, product names, categories, status codes, or IDs).\n"
                + "All database values MUST remain verbatim in their exact original form as they appear in the data sample.\n"
                + "Only formulate the surrounding conversational text, descriptions, and sentences in the requested language.";

        StringBuilder userPrompt = new StringBuilder();
        userPrompt.append("Summarize the following data into a clear, concise natural language response in ")
                .append(langName).append(" (maximum ").append(properties.getAnswer().getMaxChars())
                .append(" characters).\n\n");
        if (!packRules.isBlank()) {
            userPrompt.append(packRules).append("\n\n");
        }
        userPrompt.append("CRITICAL RULES FOR DATA VALUES:\n").append(
                "Keep all database values (names, cities, categories, IDs) exactly as they appear in the data sample verbatim.\n")
                .append("Be concise: provide a direct 1 to 2 sentence summary. Do not enumerate every individual row.\n\n");

        userPrompt.append("Question: ").append(question).append("\n").append(rowCountLine(result, totalRowCount))
                .append("\n").append("Data sample: ").append(sample);

        String rawContent = callChatClientWithTimeout(systemPrompt, userPrompt.toString());

        return cleanAnswer(rawContent);
    }

    private static String rowCountLine(ExecutionResult result, @Nullable Long totalRowCount) {
        if (totalRowCount != null) {
            return "Total rows: " + totalRowCount + " (the data sample is only the first " + result.rowCount()
                    + "; state the total of " + totalRowCount + ", not the sample size)";
        }
        return "Rows returned: " + result.rowCount();
    }

    private static boolean isScalarResult(ExecutionResult result) {
        return result.rowCount() == 1 && result.columns().size() == 1;
    }

    private String synthesizeScalarAnswer(String question, @Nullable String language, ExecutionResult result) {
        String effectiveLang = languagePacks.detectLanguage(question, language);
        Map<String, Object> firstRow = result.rows().get(0);
        if (firstRow.isEmpty()) {
            return messageCatalog.format(effectiveLang, "chat.scalar.null");
        }
        Map.Entry<String, Object> entry = firstRow.entrySet().iterator().next();
        String colName = entry.getKey();
        Object rawVal = entry.getValue();

        if (rawVal == null) {
            return messageCatalog.format(effectiveLang, "chat.scalar.null");
        }

        String formattedValue = String.valueOf(rawVal);
        String unit = findColumnUnit(semanticModel, colName);
        if (unit != null && !unit.isBlank()) {
            formattedValue = formattedValue + " " + unit.trim();
        }

        String lowerCol = colName.toLowerCase(Locale.ROOT);
        String key;
        if (lowerCol.contains("count") || lowerCol.startsWith("num") || lowerCol.equals("cnt")) {
            key = "chat.scalar.count";
        } else if (lowerCol.contains("sum") || lowerCol.contains("total") || lowerCol.equals("tot")) {
            key = "chat.scalar.sum";
        } else if (lowerCol.contains("avg") || lowerCol.contains("average")) {
            key = "chat.scalar.avg";
        } else if (lowerCol.contains("max")) {
            key = "chat.scalar.max";
        } else if (lowerCol.contains("min")) {
            key = "chat.scalar.min";
        } else {
            key = "chat.scalar.result";
        }
        return messageCatalog.format(effectiveLang, key, Map.of("value", formattedValue));
    }

    private static @Nullable String findColumnUnit(SemanticModel model, String colName) {
        String cleanCol = colName.replaceAll("[^a-zA-Z0-9_]", " ").trim();
        for (String token : cleanCol.split("\\s+")) {
            if (token.isBlank()) {
                continue;
            }
            for (SemanticTable table : model.tables()) {
                for (SemanticColumn column : table.columns()) {
                    if (column.name().equalsIgnoreCase(token) && column.unit() != null && !column.unit().isBlank()) {
                        return column.unit();
                    }
                }
            }
        }
        return null;
    }

    private @Nullable String cleanAnswer(@Nullable String rawAnswer) {
        if (rawAnswer == null) {
            return null;
        }
        return rawAnswer.replaceAll("(?s)<think>.*?</think>", "").trim();
    }
}
