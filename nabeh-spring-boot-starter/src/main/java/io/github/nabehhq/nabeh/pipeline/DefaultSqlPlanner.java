package io.github.nabehhq.nabeh.pipeline;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;

import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerKeys;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.LlmUnavailableException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QuestionRejectedException;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.cache.CacheIdentity;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.core.cache.CachedSql;
import io.github.nabehhq.nabeh.core.cache.CanonicalQuestionNormalizer;
import io.github.nabehhq.nabeh.core.cache.NabehQueryCache;
import io.github.nabehhq.nabeh.core.cache.QueryCacheKey;
import io.github.nabehhq.nabeh.core.continuation.SqlOrderStabilizer;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.guard.DmlIntentGuard;
import io.github.nabehhq.nabeh.core.guard.ExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.GuardLimits;
import io.github.nabehhq.nabeh.core.guard.SqlGuard;
import io.github.nabehhq.nabeh.core.guard.SqlGuardResult;
import io.github.nabehhq.nabeh.core.guard.SqlLimits;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.memory.ConversationTurn;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import io.github.nabehhq.nabeh.core.semantic.SchemaPromptRenderer;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.linking.KeywordSchemaLinker;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkMode;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkRequest;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkResult;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinker;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaPromptSelection;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaSelectionPlanner;
import io.github.nabehhq.nabeh.core.semantic.linking.SelectionMode;
import io.github.nabehhq.nabeh.linking.VectorSchemaLinker;
import io.github.nabehhq.nabeh.observe.NabehObservations;
import io.github.nabehhq.nabeh.observe.NabehObservations.StageSpan;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

/**
 * Stages 0-4 of the text-to-sql pipeline: (optional) cache lookup, DML guard, interpret, schema link, generate,
 * validate/repair, and EXPLAIN.
 * <p>
 * Extracted from {@link DefaultNabehService} so report mode can reuse schema linking, generation, and AST checks
 * without the interactive row/byte limits or Stage 6 (answer synthesis). No row materialization happens here; the only
 * database interaction is the EXPLAIN dry-run on a dedicated connection.
 */
public class DefaultSqlPlanner implements SqlPlanner {

    private static final Logger log = LoggerFactory.getLogger(DefaultSqlPlanner.class);

    private final ChatClient chatClient;
    private final SemanticModel semanticModel;
    private final SchemaPromptRenderer promptRenderer;
    private final SqlGuard sqlGuard;
    private final ReadOnlyQueryExecutor executor;
    private final NabehProperties properties;
    private final SqlCandidateExtractor extractor;
    private final @Nullable MeterRegistry meterRegistry;
    private @Nullable CacheMetrics cacheMetrics;
    private final @Nullable NabehQueryCache queryCache;
    private final @Nullable NabehConversationMemory conversationMemory;
    private final @Nullable ExplainPlanAnalyzer explainPlanAnalyzer;
    private final CacheIdentity cacheIdentity;
    private final ExecutorService chatExecutor;
    private final SchemaLinker schemaLinker;
    private final DmlIntentGuard dmlIntentGuard;
    private final LanguagePacks languagePacks;
    private final CanonicalQuestionNormalizer questionNormalizer;
    private final ObservationRegistry observationRegistry;

    public DefaultSqlPlanner(ChatModel chatModel, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties) {
        this(ChatClient.builder(chatModel).build(), semanticModel, promptRenderer, sqlGuard, executor, properties,
                new SqlCandidateExtractor(), null, null, null, null, CacheIdentity.DEFAULT, null, null,
                ObservationRegistry.NOOP);
    }

    public DefaultSqlPlanner(ChatClient chatClient, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor, @Nullable SchemaLinker schemaLinker) {
        this(chatClient, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry,
                queryCache, conversationMemory, explainPlanAnalyzer, cacheIdentity, chatExecutor, schemaLinker,
                ObservationRegistry.NOOP);
    }

    public DefaultSqlPlanner(ChatClient chatClient, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor, @Nullable SchemaLinker schemaLinker,
            @Nullable ObservationRegistry observationRegistry) {
        this(chatClient, semanticModel, promptRenderer, sqlGuard, executor, properties, extractor, meterRegistry,
                queryCache, conversationMemory, explainPlanAnalyzer, cacheIdentity, chatExecutor, schemaLinker,
                observationRegistry, LanguagePacks.loadDefault(), null);
    }

    public DefaultSqlPlanner(ChatClient chatClient, SemanticModel semanticModel, SchemaPromptRenderer promptRenderer,
            SqlGuard sqlGuard, ReadOnlyQueryExecutor executor, NabehProperties properties,
            SqlCandidateExtractor extractor, @Nullable MeterRegistry meterRegistry,
            @Nullable NabehQueryCache queryCache, @Nullable NabehConversationMemory conversationMemory,
            @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, @Nullable CacheIdentity cacheIdentity,
            @Nullable ExecutorService chatExecutor, @Nullable SchemaLinker schemaLinker,
            @Nullable ObservationRegistry observationRegistry, LanguagePacks languagePacks,
            @Nullable CanonicalQuestionNormalizer questionNormalizer) {
        this.chatClient = Objects.requireNonNull(chatClient, "chatClient must not be null");
        this.semanticModel = Objects.requireNonNull(semanticModel, "semanticModel must not be null");
        this.promptRenderer = Objects.requireNonNull(promptRenderer, "promptRenderer must not be null");
        this.sqlGuard = Objects.requireNonNull(sqlGuard, "sqlGuard must not be null");
        this.executor = Objects.requireNonNull(executor, "executor must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.extractor = Objects.requireNonNull(extractor, "extractor must not be null");
        this.meterRegistry = meterRegistry;
        this.cacheMetrics = null;
        this.queryCache = queryCache;
        if (meterRegistry != null) {
            registerCacheMetrics(meterRegistry);
        }
        this.conversationMemory = conversationMemory;
        this.explainPlanAnalyzer = explainPlanAnalyzer;
        this.cacheIdentity = cacheIdentity != null ? cacheIdentity : CacheIdentity.DEFAULT;
        this.chatExecutor = chatExecutor != null ? chatExecutor : Executors.newVirtualThreadPerTaskExecutor();
        this.schemaLinker = schemaLinker != null ? schemaLinker
                : new KeywordSchemaLinker(properties.getSchemaLinking().toPlannerOptions());
        this.languagePacks = Objects.requireNonNull(languagePacks, "languagePacks must not be null");
        this.questionNormalizer = questionNormalizer != null ? questionNormalizer
                : new CanonicalQuestionNormalizer(this.languagePacks);
        this.dmlIntentGuard = new DmlIntentGuard(this.languagePacks);
        this.observationRegistry = NabehObservations.registry(observationRegistry);
    }

    private boolean includeStatement() {
        return properties.getOtel().isIncludeStatement();
    }

    private int statementMaxLength() {
        return properties.getOtel().getStatementMaxLength();
    }

    private StageSpan openStage(Stage stage, int attempt) {
        return NabehObservations.stage(observationRegistry, stage, attempt);
    }

    @Override
    public PlannedSql plan(AskRequest request, CallerScope scope, QueryMode mode, @Nullable PlanFeedback feedback,
            Consumer<StageEvent> events, QueryCancellation cancellation) {
        return plan(request, scope, mode, feedback, events, cancellation, () -> {
        });
    }

    @Override
    public PlannedSql plan(AskRequest request, CallerScope scope, QueryMode mode, @Nullable PlanFeedback feedback,
            Consumer<StageEvent> events, QueryCancellation cancellation, Runnable beforeExpensiveStages) {
        Objects.requireNonNull(request, "request must not be null");
        Objects.requireNonNull(scope, "scope must not be null");
        Objects.requireNonNull(events, "events must not be null");
        Objects.requireNonNull(cancellation, "cancellation must not be null");
        Objects.requireNonNull(beforeExpensiveStages, "beforeExpensiveStages must not be null");

        int maxQuestionChars = properties.getQuery().getMaxQuestionChars();
        if (maxQuestionChars > 0 && request.question().length() > maxQuestionChars) {
            throw new QuestionRejectedException("Question length (" + request.question().length()
                    + " chars) exceeds maximum allowed (" + maxQuestionChars + ")", request.question().length(),
                    maxQuestionChars);
        }

        Map<Stage, Long> stageTimings = new EnumMap<>(Stage.class);
        List<String> warnings = new ArrayList<>();
        String question = request.question();

        String cacheKey = null;
        String partition = null;
        boolean cached = false;
        boolean expectDegraded = expectsDegradedCache();

        // Stage 0: Cache Check (insight only; reports never touch the cache). A repair
        // attempt must not be served the same statement again, so only the read is
        // gated on feedback. The key/partition are still computed so a successful
        // repair can replace the failed cache entry.
        if (mode == QueryMode.INSIGHT && properties.getCache().isEnabled() && queryCache != null) {
            String cachePartition = cachePartitionKey(scope.partitionKey(), expectDegraded);
            partition = QueryCacheKey.partitionOf(semanticModel.catalog(), semanticModel.dialect(), request.timezone(),
                    properties.getPipeline().isFastMode(), cachePartition, cacheIdentity.semanticFingerprint(),
                    cacheIdentity.modelId());
            cacheKey = QueryCacheKey.of(request.question(), semanticModel.catalog(), semanticModel.dialect(),
                    request.timezone(), properties.getPipeline().isFastMode(), cachePartition,
                    cacheIdentity.semanticFingerprint(), cacheIdentity.modelId(), questionNormalizer,
                    Clock.systemUTC());
            if (feedback == null && request.useCache()) {
                Optional<CachedSql> cachedSql = queryCache.get(cacheKey, request.question(), partition);
                if (cachedSql.isPresent()) {
                    events.accept(StageEvent.info(Stage.INTERPRET, "Serving SQL from cache"));
                    if (cacheMetrics != null) {
                        cacheMetrics.hit();
                    }
                    if (meterRegistry != null) {
                        meterRegistry.counter("nabeh.cache.hits").increment();
                    }
                    String cachedStatement = Objects.requireNonNull(cachedSql.get().sql(),
                            "sanitizedSql must not be null");
                    long cachedValidateStart = System.currentTimeMillis();
                    StageSpan cachedValidate = openStage(Stage.VALIDATE, 1);
                    String sanitizedCachedSql;
                    try (Observation.Scope ignored = cachedValidate.open()) {
                        events.accept(StageEvent.started(Stage.VALIDATE, "Validating cached SQL"));
                        SqlGuardResult cachedGuard = validateSql(mode, cachedStatement);
                        if (!cachedGuard.valid() || cachedGuard.sanitizedSql() == null) {
                            events.accept(StageEvent.failed(Stage.VALIDATE, "Cached SQL failed security validation"));
                            GuardRejectedException rejected = new GuardRejectedException(
                                    "Cached SQL failed security validation: " + cachedGuard.violations(),
                                    cachedStatement, cachedGuard.violations());
                            cachedValidate.fail(rejected);
                            throw rejected;
                        }
                        sanitizedCachedSql = cachedGuard.sanitizedSql();
                        cachedValidate.sql(sanitizedCachedSql, includeStatement(), statementMaxLength());
                        events.accept(StageEvent.completed(Stage.VALIDATE, "Cached SQL validated", sanitizedCachedSql));
                    } finally {
                        cachedValidate.stop();
                    }
                    boolean orderDeterministic = false;
                    if (mode == QueryMode.INSIGHT && properties.getContinuation().isEnabled()
                            && properties.getContinuation().isStabilizeOrder()) {
                        var stabilized = SqlOrderStabilizer.stabilize(sanitizedCachedSql, semanticModel);
                        orderDeterministic = stabilized.orderDeterministic();
                        if (stabilized.stabilized()) {
                            sanitizedCachedSql = stabilized.sql();
                        }
                    }
                    Map<Stage, Long> timings = new EnumMap<>(Stage.class);
                    timings.put(Stage.INTERPRET, 0L);
                    timings.put(Stage.PLAN, 0L);
                    timings.put(Stage.GENERATE, 0L);
                    timings.put(Stage.VALIDATE, System.currentTimeMillis() - cachedValidateStart);
                    timings.put(Stage.EXECUTE, 0L);
                    return new PlannedSql(sanitizedCachedSql, request.question(), cachedSql.get().language(),
                            cachedSql.get().warnings(), 0, timings, cachedSql.get().explanation(), expectDegraded, true,
                            cacheKey, partition, orderDeterministic);
                }
                if (cacheMetrics != null) {
                    cacheMetrics.miss();
                }
                if (meterRegistry != null) {
                    meterRegistry.counter("nabeh.cache.misses").increment();
                }
            }
        }

        // Stage 0.5: DML Intent Guard
        if (properties.getGuard() != null && properties.getGuard().isDmlIntentCheckEnabled()) {
            DmlIntentGuard.DmlIntentResult intentResult = dmlIntentGuard.check(request.question());
            if (intentResult.mutative()) {
                events.accept(StageEvent.failed(Stage.INTERPRET,
                        "Mutative intent detected: '" + intentResult.matchedPhrase() + "'"));
                throw new QuestionRejectedException(QuestionRejectedException.MUTATIVE_INTENT_MESSAGE,
                        QuestionRejectedException.MUTATIVE_INTENT);
            }
        }

        // Insight mode acquires its query concurrency slot here, exactly where the
        // pre-extraction pipeline did: after a cache hit or DML rejection, before
        // any LLM call. Report mode passes a no-op hook.
        beforeExpensiveStages.run();

        if (cancellation.isCancelled()) {
            throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client");
        }

        // Stage 1: INTERPRET
        long t1Start = System.currentTimeMillis();
        String normalizedQuestion = question;
        StageSpan interpret = openStage(Stage.INTERPRET, 1);
        try (Observation.Scope ignored = interpret.open()) {
            if (!properties.getPipeline().isFastMode()) {
                events.accept(StageEvent.started(Stage.INTERPRET, "Interpreting question and entity literals"));
                normalizedQuestion = interpretQuestion(question);
                events.accept(StageEvent.completed(Stage.INTERPRET, "Interpreted question", normalizedQuestion));
            } else {
                events.accept(
                        StageEvent.info(Stage.INTERPRET, "Fast Mode enabled: folding interpretation into generation"));
            }
        } catch (RuntimeException ex) {
            interpret.fail(ex);
            throw ex;
        } finally {
            interpret.stop();
        }
        stageTimings.put(Stage.INTERPRET, System.currentTimeMillis() - t1Start);

        if (cancellation.isCancelled()) {
            throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client");
        }

        // Retrieve conversation history early for schema linking
        List<ConversationTurn> history = List.of();
        if (properties.getMemory().isEnabled() && conversationMemory != null && request.conversationId() != null) {
            String conversationKey = CallerKeys.conversation(scope, request.conversationId());
            try {
                history = conversationMemory.getHistory(conversationKey);
            } catch (Exception e) {
                log.warn("Conversation memory read failed; continuing without history: {}", e.getMessage());
            }
        }
        List<String> historySql = history.stream().map(ConversationTurn::sql).filter(Objects::nonNull).toList();

        // Stage 2: PLAN
        long t2Start = System.currentTimeMillis();
        SchemaLinkResult linked;
        SchemaPromptSelection selection;
        String planHint;
        StageSpan plan = openStage(Stage.PLAN, 1);
        try (Observation.Scope ignored = plan.open()) {
            events.accept(StageEvent.started(Stage.PLAN, "Resolving schema entities and business glossary"));

            SchemaLinkMode linkMode = SchemaLinkMode.fromString(properties.getSchemaLinking().getMode());
            SchemaLinkRequest linkRequest = new SchemaLinkRequest(question, normalizedQuestion, historySql,
                    semanticModel, linkMode);
            linked = schemaLinker.link(linkRequest);
            selection = linked.selection();
            planHint = linked.planHint();

            events.accept(StageEvent.completed(Stage.PLAN, linked.summary(), planHint));
        } catch (RuntimeException ex) {
            plan.fail(ex);
            throw ex;
        } finally {
            plan.stop();
        }
        stageTimings.put(Stage.PLAN, System.currentTimeMillis() - t2Start);

        if (!(schemaLinker instanceof VectorSchemaLinker) && meterRegistry != null) {
            String modeTag = selection.mode().name().toLowerCase(Locale.ROOT);
            meterRegistry.counter("nabeh.schema.linking", "mode", modeTag, "result", linked.resultStatus()).increment();
        }

        if (cancellation.isCancelled()) {
            throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client");
        }

        // Stage 3: GENERATE
        long t3Start = System.currentTimeMillis();
        StageSpan generate = openStage(Stage.GENERATE, 1);
        String systemPrompt;
        SqlCandidate candidate;
        try (Observation.Scope ignored = generate.open()) {
            events.accept(StageEvent.started(Stage.GENERATE, "Synthesizing candidate SQL statement"));
            String questionLanguage = languagePacks.detectLanguage(question, request.locale());
            systemPrompt = withModeDirective(mode, promptRenderer.render(semanticModel, selection, questionLanguage));
            // A pre-stream execution failure can name a column or table the initial schema
            // link omitted. Widen the selection from the database error before re-planning,
            // exactly as the validation-repair loop does for guard violations.
            if (feedback != null) {
                ExpansionResult expansion = maybeExpandSelection(selection, List.of(), feedback.databaseError(),
                        systemPrompt, request.timezone());
                if (expansion.expanded()) {
                    selection = expansion.newSelection();
                    systemPrompt = withModeDirective(mode, expansion.newSystemPrompt());
                }
            }
            String generationPrompt = feedback != null
                    ? buildJdbcRepairPrompt(feedback.previousSql(), feedback.databaseError(), request.timezone())
                    : buildGenerationUserPrompt(normalizedQuestion, planHint, history, mode, request.timezone());

            String generationRaw = callChatClientWithTimeout(systemPrompt, generationPrompt);

            candidate = extractor.extract(generationRaw, question, request.locale());
            generate.sql(candidate.sql(), includeStatement(), statementMaxLength());
            events.accept(StageEvent.completed(Stage.GENERATE, "Candidate SQL synthesized", candidate.sql()));
        } catch (RuntimeException ex) {
            generate.fail(ex);
            throw ex;
        } finally {
            generate.stop();
        }
        stageTimings.put(Stage.GENERATE, System.currentTimeMillis() - t3Start);

        if (cancellation.isCancelled()) {
            throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client");
        }

        // Stage 4: VALIDATE & SELF-REPAIR LOOP
        long t4Start = System.currentTimeMillis();
        int maxRepairAttempts = properties.getQuery().getMaxRepairAttempts();
        int repairAttempts = 0;
        // maxRepairAttempts is a global budget shared across all repair paths:
        // initial validation repair, EXPLAIN syntax/schema repair, and the inline
        // validation repair inside EXPLAIN repair. Exhausting it in an earlier path
        // starves later paths.
        int validateAttempt = 1;
        StageSpan validate = openStage(Stage.VALIDATE, validateAttempt);
        SqlGuardResult guardResult;
        String sanitizedSql;
        try {
            try (Observation.Scope ignored = validate.open()) {
                events.accept(StageEvent.started(Stage.VALIDATE, "Validating candidate SQL against security rules"));
                guardResult = validateSql(mode, candidate.sql());
                validate.sql(candidate.sql(), includeStatement(), statementMaxLength());
                // A pre-stream execution failure is re-planned with the database error. If the
                // model that comes back is still rejected, fail immediately: the caller's
                // repair budget is consumed by the execution retry, not by a second guard loop.
                if (!guardResult.valid() && feedback != null) {
                    events.accept(StageEvent.failed(Stage.VALIDATE,
                            "Repaired SQL failed security validation: " + guardResult.violations()));
                    GuardRejectedException rejected = new GuardRejectedException(
                            "Repaired SQL failed security validation: " + guardResult.violations(), candidate.sql(),
                            guardResult.violations());
                    validate.fail(rejected);
                    throw rejected;
                }
            }

            while (!guardResult.valid() && repairAttempts < maxRepairAttempts) {
                validate.errorClass("GuardRejectedException");
                validate.stop();
                if (cancellation.isCancelled()) {
                    throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client");
                }
                repairAttempts++;
                validateAttempt++;
                validate = openStage(Stage.VALIDATE, validateAttempt);
                try (Observation.Scope ignored = validate.open()) {
                    events.accept(StageEvent.info(Stage.VALIDATE,
                            "SQL validation violation (attempt " + repairAttempts + "/" + maxRepairAttempts + "): "
                                    + guardResult.violations() + ". Triggering self-repair."));

                    var expansion = maybeExpandSelection(selection, guardResult.violations(), null, systemPrompt,
                            request.timezone());
                    if (expansion.expanded()) {
                        selection = expansion.newSelection();
                        systemPrompt = withModeDirective(mode, expansion.newSystemPrompt());
                    }

                    String repairPrompt = buildValidationRepairPrompt(candidate.sql(), guardResult.violations());
                    String repairedRaw = callChatClientWithTimeout(systemPrompt, repairPrompt);

                    candidate = extractor.extract(repairedRaw, question);
                    validate.sql(candidate.sql(), includeStatement(), statementMaxLength());
                    guardResult = validateSql(mode, candidate.sql());
                }
            }

            if (!guardResult.valid()) {
                events.accept(StageEvent.failed(Stage.VALIDATE,
                        "SQL validation failed after " + repairAttempts + " repair attempts"));
                GuardRejectedException rejected = new GuardRejectedException(
                        "Generated SQL failed security/semantic validation: " + guardResult.violations(),
                        candidate.sql(), guardResult.violations());
                validate.fail(rejected);
                throw rejected;
            }

            sanitizedSql = Objects.requireNonNull(guardResult.sanitizedSql(), "sanitizedSql must not be null");
            validate.sql(sanitizedSql, includeStatement(), statementMaxLength());
            events.accept(StageEvent.completed(Stage.VALIDATE, "SQL validated and sanitized", sanitizedSql));
        } catch (RuntimeException ex) {
            validate.fail(ex);
            throw ex;
        } finally {
            validate.stop();
        }
        stageTimings.put(Stage.VALIDATE, System.currentTimeMillis() - t4Start);

        boolean orderDeterministic = false;
        if (mode == QueryMode.INSIGHT && properties.getContinuation().isEnabled()
                && properties.getContinuation().isStabilizeOrder()) {
            var stabilized = SqlOrderStabilizer.stabilize(sanitizedSql, semanticModel);
            orderDeterministic = stabilized.orderDeterministic();
            if (stabilized.stabilized()) {
                sanitizedSql = stabilized.sql();
            }
        }

        if (cancellation.isCancelled()) {
            throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client");
        }

        // EXPLAIN Dry-Run Guard Check. The VALIDATE span is already closed. Each dry-run and its
        // syntax/schema repair is an EXPLAIN span. The inner guard loop emits VALIDATE events and
        // does not open another VALIDATE span. One stageTimings entry covers every attempt.
        long maxEstimatedRows = reportEstimatedRows(mode);
        long estimatedScanRows = 0;
        if (properties.getQuery().isExplainCheckEnabled() && explainPlanAnalyzer != null) {
            long explainStart = System.currentTimeMillis();
            int explainAttempt = 1;
            StageSpan explain = openStage(Stage.EXPLAIN, explainAttempt);
            try {
                boolean explainPassed = false;
                while (!explainPassed) {
                    if (cancellation.isCancelled()) {
                        throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client");
                    }
                    boolean repair = false;
                    String failureReason = null;
                    try (Observation.Scope ignored = explain.open()) {
                        try (Connection conn = executor.getDataSource().getConnection()) {
                            var analysis = explainPlanAnalyzer.analyze(conn, sanitizedSql, semanticModel.dialect(),
                                    maxEstimatedRows);
                            if (analysis.failed()) {
                                failureReason = String.join("; ", analysis.warnings());
                                if (analysis.isSyntaxOrSchemaError() && repairAttempts < maxRepairAttempts) {
                                    repair = true;
                                    explain.errorClass("SQLException");
                                    explain.stop();
                                } else {
                                    events.accept(StageEvent.failed(Stage.VALIDATE,
                                            "Query rejected by EXPLAIN dry-run guard: EXPLAIN analysis failed"));
                                    throw new GuardRejectedException(
                                            "Query rejected by EXPLAIN dry-run guard: EXPLAIN analysis failed",
                                            sanitizedSql,
                                            List.of(new SqlViolation("EXPLAIN_UNAVAILABLE", failureReason, null)));
                                }
                            } else if (analysis.runaway()) {
                                events.accept(StageEvent.failed(Stage.VALIDATE,
                                        "Query rejected by EXPLAIN dry-run guard: runaway scan detected"));
                                throw new GuardRejectedException(
                                        "Query rejected by EXPLAIN dry-run guard: runaway scan detected ("
                                                + analysis.warnings() + ")",
                                        sanitizedSql, List.of(new SqlViolation("EXPLAIN_RUNAWAY_SCAN",
                                                String.join("; ", analysis.warnings()), null)));
                            } else {
                                estimatedScanRows = analysis.estimatedRows();
                                warnings.addAll(analysis.warnings());
                                explainPassed = true;
                            }
                        } catch (SQLException e) {
                            log.warn("EXPLAIN inspection failed or unsupported: {}", e.getMessage());
                            events.accept(StageEvent.failed(Stage.VALIDATE,
                                    "Query rejected by EXPLAIN dry-run guard: connection failed"));
                            throw new GuardRejectedException(
                                    "Query rejected by EXPLAIN dry-run guard: database connection error during EXPLAIN",
                                    sanitizedSql,
                                    List.of(new SqlViolation("EXPLAIN_UNAVAILABLE", e.getMessage(), null)));
                        }
                    }
                    if (!repair) {
                        continue;
                    }
                    // The failed dry-run span is closed. The repair model call, the inner
                    // validateSql loop, and the next dry-run run under a new EXPLAIN span.
                    explainAttempt++;
                    explain = openStage(Stage.EXPLAIN, explainAttempt);
                    try (Observation.Scope ignored = explain.open()) {
                        repairAttempts++;
                        events.accept(StageEvent.info(Stage.VALIDATE,
                                "Database EXPLAIN syntax/schema error (repair attempt " + repairAttempts + "/"
                                        + maxRepairAttempts + "): " + failureReason + ". Triggering repair bridge."));

                        var expansion = maybeExpandSelection(selection, List.of(), failureReason, systemPrompt,
                                request.timezone());
                        if (expansion.expanded()) {
                            selection = expansion.newSelection();
                            systemPrompt = withModeDirective(mode, expansion.newSystemPrompt());
                        }

                        String jdbcRepairPrompt = buildJdbcRepairPrompt(sanitizedSql, failureReason,
                                request.timezone());
                        String repairedRaw = callChatClientWithTimeout(systemPrompt, jdbcRepairPrompt);

                        candidate = extractor.extract(repairedRaw, question);
                        guardResult = validateSql(mode, candidate.sql());
                        while (!guardResult.valid() && repairAttempts < maxRepairAttempts) {
                            repairAttempts++;
                            events.accept(StageEvent.info(Stage.VALIDATE,
                                    "SQL validation violation (attempt " + repairAttempts + "/" + maxRepairAttempts
                                            + "): " + guardResult.violations() + ". Triggering self-repair."));
                            var guardExpansion = maybeExpandSelection(selection, guardResult.violations(), null,
                                    systemPrompt, request.timezone());
                            if (guardExpansion.expanded()) {
                                selection = guardExpansion.newSelection();
                                systemPrompt = withModeDirective(mode, guardExpansion.newSystemPrompt());
                            }
                            String repairPrompt = buildValidationRepairPrompt(candidate.sql(),
                                    guardResult.violations());
                            String repairedViaGuard = callChatClientWithTimeout(systemPrompt, repairPrompt);
                            candidate = extractor.extract(repairedViaGuard, question);
                            guardResult = validateSql(mode, candidate.sql());
                        }
                        if (!guardResult.valid()) {
                            events.accept(StageEvent.failed(Stage.VALIDATE,
                                    "SQL validation failed after " + repairAttempts + " repair attempts"));
                            throw new GuardRejectedException(
                                    "Generated SQL failed security/semantic validation: " + guardResult.violations(),
                                    candidate.sql(), guardResult.violations());
                        }
                        sanitizedSql = Objects.requireNonNull(guardResult.sanitizedSql());
                        if (mode == QueryMode.INSIGHT && properties.getContinuation().isEnabled()
                                && properties.getContinuation().isStabilizeOrder()) {
                            var stabilized = SqlOrderStabilizer.stabilize(sanitizedSql, semanticModel);
                            orderDeterministic = stabilized.orderDeterministic();
                            if (stabilized.stabilized()) {
                                sanitizedSql = stabilized.sql();
                            }
                        }
                    }
                }
            } catch (RuntimeException ex) {
                explain.fail(ex);
                throw ex;
            } finally {
                explain.stop();
            }
            stageTimings.put(Stage.EXPLAIN, System.currentTimeMillis() - explainStart);
        }

        boolean degraded = selection.mode() == SelectionMode.COMPACT || "timeout".equals(linked.resultStatus())
                || "error".equals(linked.resultStatus());

        recordLinkingMetrics(selection, systemPrompt, sanitizedSql);

        return new PlannedSql(sanitizedSql, question, candidate.detectedLanguage(), warnings, estimatedScanRows,
                stageTimings, candidate.explanation(), degraded, cached, cacheKey, partition, orderDeterministic);
    }

    /**
     * AST-only validation for the saved-query save, edit, and admission paths. Runs the same guard and limit rules as
     * {@link #plan} but never touches the database and never calls the model, so it is cheap enough to run
     * synchronously on a request.
     */
    @Override
    public PlannedSql validate(String sql, QueryMode mode, QueryCancellation cancellation) {
        Objects.requireNonNull(sql, "sql must not be null");
        Objects.requireNonNull(mode, "mode must not be null");
        Objects.requireNonNull(cancellation, "cancellation must not be null");

        SqlGuardResult guardResult = validateSql(mode, sql);
        if (!guardResult.valid() || guardResult.sanitizedSql() == null) {
            throw new GuardRejectedException("SQL failed security validation: " + guardResult.violations(), sql,
                    guardResult.violations());
        }
        Map<Stage, Long> timings = new EnumMap<>(Stage.class);
        timings.put(Stage.VALIDATE, 0L);
        return new PlannedSql(guardResult.sanitizedSql(), "", null, List.of(), 0, timings, null, false, false, null,
                null);
    }

    /**
     * {@link #validate} followed by the EXPLAIN dry-run guard, with no repair loop: a saved query is replayed verbatim,
     * so a runaway scan or an EXPLAIN failure is a rejection for the caller to repair, not a prompt for the model.
     */
    @Override
    public PlannedSql validateAndExplain(String sql, QueryMode mode, QueryCancellation cancellation) {
        PlannedSql validated = validate(sql, mode, cancellation);
        List<String> warnings = new ArrayList<>();
        long estimatedScanRows = 0;

        Map<Stage, Long> timings = new EnumMap<>(validated.stageTimings());
        if (properties.getQuery().isExplainCheckEnabled() && explainPlanAnalyzer != null) {
            if (cancellation.isCancelled()) {
                throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client");
            }
            long explainStart = System.currentTimeMillis();
            StageSpan explain = openStage(Stage.EXPLAIN, 1);
            try (Observation.Scope ignored = explain.open()) {
                try (Connection conn = executor.getDataSource().getConnection()) {
                    var analysis = explainPlanAnalyzer.analyze(conn, validated.sql(), semanticModel.dialect(),
                            reportEstimatedRows(mode));
                    if (analysis.failed()) {
                        throw new GuardRejectedException(
                                "Query rejected by EXPLAIN dry-run guard: EXPLAIN analysis failed", validated.sql(),
                                List.of(new SqlViolation("EXPLAIN_UNAVAILABLE", String.join("; ", analysis.warnings()),
                                        null)));
                    }
                    if (analysis.runaway()) {
                        throw new GuardRejectedException(
                                "Query rejected by EXPLAIN dry-run guard: runaway scan detected (" + analysis.warnings()
                                        + ")",
                                validated.sql(), List.of(new SqlViolation("EXPLAIN_RUNAWAY_SCAN",
                                        String.join("; ", analysis.warnings()), null)));
                    }
                    estimatedScanRows = analysis.estimatedRows();
                    warnings.addAll(analysis.warnings());
                } catch (SQLException e) {
                    log.warn("EXPLAIN inspection failed or unsupported: {}", e.getMessage());
                    throw new GuardRejectedException(
                            "Query rejected by EXPLAIN dry-run guard: database connection error during EXPLAIN",
                            validated.sql(), List.of(new SqlViolation("EXPLAIN_UNAVAILABLE", e.getMessage(), null)));
                }
            } catch (RuntimeException ex) {
                explain.fail(ex);
                throw ex;
            } finally {
                explain.stop();
            }
            timings.put(Stage.EXPLAIN, System.currentTimeMillis() - explainStart);
        }

        return new PlannedSql(validated.sql(), "", null, warnings, estimatedScanRows, timings, null, false, false, null,
                null);
    }

    private void recordLinkingMetrics(SchemaPromptSelection selection, String systemPrompt, String sanitizedSql) {
        if (meterRegistry == null) {
            return;
        }

        String modeTag = selection.mode().name().toLowerCase(Locale.ROOT);

        DistributionSummary.builder("nabeh.schema.linking.tables").tag("mode", modeTag).register(meterRegistry)
                .record(selection.selectedTableNames().size());

        DistributionSummary.builder("nabeh.schema.linking.prompt.chars").tag("mode", modeTag).register(meterRegistry)
                .record(systemPrompt.length());

        Set<String> sqlTables = new HashSet<>();
        for (String tblName : semanticModel.tableNames()) {
            if (matchesWord(sanitizedSql, tblName)) {
                sqlTables.add(tblName);
            }
        }

        double tableRecall = 1.0;
        if (!sqlTables.isEmpty()) {
            int hits = 0;
            for (String tbl : sqlTables) {
                if (selection.selectedTableNames().contains(tbl)) {
                    hits++;
                } else {
                    meterRegistry.counter("nabeh.schema.linking.miss", "kind", "table").increment();
                }
            }
            tableRecall = (double) hits / sqlTables.size();
        }

        DistributionSummary.builder("nabeh.schema.linking.recall.tables").tag("mode", modeTag).register(meterRegistry)
                .record(tableRecall);

        Set<String> sqlColumns = new HashSet<>();
        int columnHits = 0;
        for (SemanticTable table : semanticModel.tables()) {
            for (SemanticColumn col : table.columns()) {
                if (semanticModel.isColumnDenied(table.name(), col.name())) {
                    continue;
                }
                if (matchesWord(sanitizedSql, col.name())) {
                    String colKey = table.name() + "." + col.name();
                    sqlColumns.add(colKey);
                    List<String> renderedCols = selection.selectedColumns(table.name());
                    if (renderedCols.contains(col.name())) {
                        columnHits++;
                    } else {
                        meterRegistry.counter("nabeh.schema.linking.miss", "kind", "column").increment();
                    }
                }
            }
        }

        double columnRecall = sqlColumns.isEmpty() ? 1.0 : (double) columnHits / sqlColumns.size();

        DistributionSummary.builder("nabeh.schema.linking.recall.columns").tag("mode", modeTag).register(meterRegistry)
                .record(columnRecall);
    }

    private static boolean matchesWord(String text, String word) {
        Pattern p = Pattern.compile("\\b" + Pattern.quote(word) + "\\b", Pattern.CASE_INSENSITIVE);
        return p.matcher(text).find();
    }

    /**
     * Insight mode keeps the guard's own configured default/max limits, exactly as the pre-extraction pipeline did.
     * Report mode injects no default limit and clamps explicit limits only at the report row cap.
     */
    private SqlGuardResult validateSql(QueryMode mode, String sql) {
        if (mode == QueryMode.REPORT) {
            return sqlGuard.validate(sql, new GuardLimits(null, properties.getReport().getMaxRows()));
        }
        return sqlGuard.validate(sql);
    }

    private long reportEstimatedRows(QueryMode mode) {
        if (mode == QueryMode.REPORT) {
            return properties.getReport().getMaxEstimatedRows();
        }
        return properties.getQuery().getMaxEstimatedRows();
    }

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

    private String interpretQuestion(String question) {
        String prompt = "Normalize the following natural-language question for SQL generation. "
                + "If in Arabic, preserve the user intent while identifying relevant English entity literals: "
                + question;
        return callChatClientWithTimeout(null, prompt);
    }

    private record ExpansionResult(boolean expanded, SchemaPromptSelection newSelection, String newSystemPrompt) {
    }

    private ExpansionResult maybeExpandSelection(SchemaPromptSelection currentSelection, List<SqlViolation> violations,
            @Nullable String errorMessage, String currentSystemPrompt, @Nullable String timezone) {
        Set<String> candidateTokens = new HashSet<>();
        for (SqlViolation v : violations) {
            if ("TABLE_NOT_ALLOWED".equals(v.code())) {
                continue;
            }
            if (v.offendingToken() != null && !v.offendingToken().isBlank()) {
                candidateTokens.add(v.offendingToken());
            }
            extractWordTokens(v.message(), candidateTokens);
        }

        if (errorMessage != null) {
            extractWordTokens(errorMessage, candidateTokens);
        }

        Set<String> missingIdentifiers = new HashSet<>();
        for (String token : candidateTokens) {
            Optional<SemanticTable> optTable = semanticModel.findTable(token);
            if (optTable.isPresent()) {
                if (!currentSelection.selectedTableNames().contains(optTable.get().name())) {
                    missingIdentifiers.add(optTable.get().name());
                }
            } else {
                for (SemanticTable t : semanticModel.tables()) {
                    if (t.findColumn(token).isPresent() && !semanticModel.isColumnDenied(t.name(), token)) {
                        List<String> selectedCols = currentSelection.selectedColumns(t.name());
                        if (!selectedCols.contains(token)) {
                            missingIdentifiers.add(token);
                        }
                    }
                }
            }
        }

        if (missingIdentifiers.isEmpty()) {
            return new ExpansionResult(false, currentSelection, currentSystemPrompt);
        }

        SchemaPromptSelection expanded = SchemaSelectionPlanner.expand(currentSelection, missingIdentifiers,
                semanticModel, properties.getSchemaLinking().toPlannerOptions());

        if (expanded.equals(currentSelection)) {
            return new ExpansionResult(false, currentSelection, currentSystemPrompt);
        }

        if (meterRegistry != null) {
            meterRegistry.counter("nabeh.schema.linking.repairs.expanded").increment();
        }

        String reRenderedPrompt = promptRenderer.render(semanticModel, expanded);
        return new ExpansionResult(true, expanded, reRenderedPrompt);
    }

    private static void extractWordTokens(String text, Set<String> target) {
        if (text == null)
            return;
        Matcher m = Pattern.compile("\\b[A-Za-z_][\\w]*\\b").matcher(text);
        while (m.find()) {
            target.add(m.group());
        }
    }

    private String buildGenerationUserPrompt(String question, String planHint, List<ConversationTurn> history,
            QueryMode mode, @Nullable String timezone) {
        StringBuilder sb = new StringBuilder();
        if (history != null && !history.isEmpty()) {
            sb.append("<conversation_history>\n");
            for (ConversationTurn turn : history) {
                sb.append("User: ").append(turn.question()).append("\n");
                String turnSql = turn.sql();
                if (turnSql != null) {
                    // Insight mode injects the default LIMIT into the stored SQL. A report
                    // must re-plan the full result set, so never hand that preview limit to
                    // the model as history. A limit the user explicitly asked for is kept.
                    boolean stripLimit = mode == QueryMode.REPORT
                            && !SqlLimits.hasExplicitRowLimit(turn.question(), languagePacks);
                    String stripped = stripLimit ? SqlLimits.withoutTopLevelPagination(turnSql) : turnSql;
                    sb.append("SQL: ").append(stripped != null ? stripped : turnSql).append("\n");
                }
                if (turn.answer() != null) {
                    sb.append("Answer: ").append(turn.answer()).append("\n");
                }
                sb.append("\n");
            }
            sb.append("</conversation_history>\n\n");
        }
        String temporalContext = promptRenderer.renderTemporalContext(timezone);
        if (temporalContext != null && !temporalContext.isBlank()) {
            sb.append("<temporal_context>\n").append(temporalContext).append("\n").append("</temporal_context>\n\n");
        }
        sb.append("<user_question>\n").append(question).append("\n").append("</user_question>\n\n");
        if (!planHint.isBlank()) {
            sb.append("Plan Hints:\n").append(planHint).append("\n\n");
        }
        sb.append("Generate a single SELECT SQL query to answer the question above.\n");
        if (mode == QueryMode.REPORT) {
            sb.append("This is a full-data report export: return every matching row. ")
                    .append("If the user explicitly requests a row count (for example \"top 10\" or \"limit 100\"), ")
                    .append("honor that limit. Otherwise do not add a LIMIT clause, and never copy the preview ")
                    .append("LIMIT from conversation history.\n");
        }
        sb.append("Respond strictly in JSON format:\n").append("```json\n").append("{\n")
                .append("  \"sql\": \"SELECT ...\",\n").append("  \"explanation\": \"Brief explanation\"\n")
                .append("}\n").append("```");
        return sb.toString();
    }

    private static String withModeDirective(QueryMode mode, String systemPrompt) {
        if (mode != QueryMode.REPORT) {
            return systemPrompt;
        }
        return systemPrompt + "\n\n### REPORT EXPORT MODE\n"
                + "This query generates a full-data report. Ignore the default result limit above and return every "
                + "matching row. Honor a row count the user explicitly requested (for example \"top 10\"); otherwise "
                + "do not add a LIMIT clause and never copy a preview LIMIT from conversation history.\n";
    }

    private String buildValidationRepairPrompt(String failedSql, List<SqlViolation> violations) {
        String violationList = violations.stream()
                .map(v -> "- [" + v.code() + "] " + v.message()
                        + (v.offendingToken() != null ? " (token: " + v.offendingToken() + ")" : ""))
                .collect(Collectors.joining("\n"));

        StringBuilder sb = new StringBuilder();
        sb.append("The previously generated SQL statement failed validation:\n");
        sb.append("Failed SQL: ").append(failedSql).append("\n");
        sb.append("Violations:\n").append(violationList).append("\n\n");

        boolean hasTableNotAllowed = violations.stream().anyMatch(v -> "TABLE_NOT_ALLOWED".equals(v.code()));
        if (hasTableNotAllowed) {
            sb.append("Allowed tables: ").append(buildTableAllowList()).append("\n\n");
        }

        sb.append("Please fix the violations and output a corrected SELECT query in JSON format:\n");
        sb.append("```json\n");
        sb.append("{\n");
        sb.append("  \"sql\": \"<corrected SQL>\",\n");
        sb.append("  \"explanation\": \"Fix explanation\"\n");
        sb.append("}\n");
        sb.append("```");
        return sb.toString();
    }

    private String buildJdbcRepairPrompt(String failedSql, String errorMessage) {
        return buildJdbcRepairPrompt(failedSql, errorMessage, null);
    }

    private String buildJdbcRepairPrompt(String failedSql, String errorMessage, @Nullable String timezone) {
        StringBuilder sb = new StringBuilder();
        String temporalContext = promptRenderer.renderTemporalContext(timezone);
        if (temporalContext != null && !temporalContext.isBlank()) {
            sb.append("<temporal_context>\n").append(temporalContext).append("\n").append("</temporal_context>\n\n");
        }
        sb.append("The previously generated SQL statement failed during database execution:\n").append("Executed SQL: ")
                .append(failedSql).append("\n").append("Database Error: ").append(errorMessage).append("\n\n")
                .append("Please correct the query syntax or column/table references according to the database schema, ")
                .append("and output the corrected SELECT query in JSON format.");
        return sb.toString();
    }

    private String buildTableAllowList() {
        List<String> names = new ArrayList<>(semanticModel.tableNames());
        int cap = 80;
        if (names.size() <= cap) {
            return String.join(", ", names);
        }
        String shown = String.join(", ", names.subList(0, cap));
        int remaining = names.size() - cap;
        return shown + " (and " + remaining + " more)";
    }

    private synchronized void registerCacheMetrics(MeterRegistry meterRegistry) {
        if (cacheMetrics == null) {
            cacheMetrics = new CacheMetrics();
        }
        Gauge.builder("nabeh.cache.hit.rate", cacheMetrics, CacheMetrics::hitRate)
                .description("Cache hit rate (hits / (hits + misses))").register(meterRegistry);
    }
}
