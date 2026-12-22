package io.github.nabehhq.nabeh.pipeline;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.nabehhq.nabeh.api.AskOrigin;
import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.BoundaryCode;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.CursorExpiredException;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.InvalidCursorException;
import io.github.nabehhq.nabeh.api.InvalidSqlException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.PageInfo;
import io.github.nabehhq.nabeh.api.PageRequest;
import io.github.nabehhq.nabeh.api.PaginationBudgetExceededException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.core.continuation.ContinuationAction;
import io.github.nabehhq.nabeh.core.continuation.ContinuationAnswerFormatter;
import io.github.nabehhq.nabeh.core.continuation.ContinuationIntent;
import io.github.nabehhq.nabeh.core.continuation.ContinuationIntentClassifier;
import io.github.nabehhq.nabeh.core.continuation.CursorTokenCodec;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;
import io.github.nabehhq.nabeh.core.executor.ExecutionResult;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.guard.ExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.GuardLimits;
import io.github.nabehhq.nabeh.core.guard.LimitPolicy;
import io.github.nabehhq.nabeh.core.guard.SqlGuard;
import io.github.nabehhq.nabeh.core.guard.SqlGuardResult;
import io.github.nabehhq.nabeh.core.guard.SqlLimits;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.i18n.MessageRef;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.i18n.MessageCatalog;
import io.github.nabehhq.nabeh.observe.NabehObservations;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner.PlannedSql;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import tools.jackson.databind.json.JsonMapper;

/**
 * Deterministic, zero-LLM conversational continuation and cursor-pagination engine (Tier 1).
 */
public class ContinuationService {

    private static final Logger log = LoggerFactory.getLogger(ContinuationService.class);
    private static final int DEFAULT_FALLBACK_MAX_ROWS = 1000;
    private static final Duration DEFAULT_TTL = Duration.ofMinutes(30);

    @FunctionalInterface
    public interface AnswerSynthesizer {
        @Nullable
        String synthesize(String question, @Nullable String language, ExecutionResult result,
                @Nullable Long totalRowCount);
    }

    public record InitialPageState(PageInfo pageInfo, PaginationCursorRecord record, StoredCursorSnapshot snapshot,
            @Nullable String snapshotJson) {
    }

    public record CursorFetchResult(QueryResult result, PaginationCursorRecord record, String action,
            String outcomeTag) {
    }

    private final ContinuationIntentClassifier classifier;
    private final PaginationCursorStore cursorStore;
    private final SqlGuard sqlGuard;
    private final @Nullable ExplainPlanAnalyzer explainPlanAnalyzer;
    private final ReadOnlyQueryExecutor executor;
    private final SemanticModel semanticModel;
    private final NabehProperties properties;
    private final @Nullable MeterRegistry meterRegistry;
    private final ObservationRegistry observationRegistry;
    private final @Nullable AnswerSynthesizer defaultAnswerSynthesizer;
    private final Clock clock;
    private final MessageCatalog messageCatalog;
    private final LanguagePacks languagePacks;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    public ContinuationService(ContinuationIntentClassifier classifier, PaginationCursorStore cursorStore,
            SqlGuard sqlGuard, @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, ReadOnlyQueryExecutor executor,
            SemanticModel semanticModel, NabehProperties properties, @Nullable MeterRegistry meterRegistry,
            Clock clock) {
        this(classifier, cursorStore, sqlGuard, explainPlanAnalyzer, executor, semanticModel, properties, meterRegistry,
                ObservationRegistry.NOOP, null, clock, MessageCatalog.loadDefault());
    }

    public ContinuationService(ContinuationIntentClassifier classifier, PaginationCursorStore cursorStore,
            SqlGuard sqlGuard, @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, ReadOnlyQueryExecutor executor,
            SemanticModel semanticModel, NabehProperties properties, @Nullable MeterRegistry meterRegistry,
            @Nullable ObservationRegistry observationRegistry, @Nullable AnswerSynthesizer answerSynthesizer,
            Clock clock) {
        this(classifier, cursorStore, sqlGuard, explainPlanAnalyzer, executor, semanticModel, properties, meterRegistry,
                observationRegistry, answerSynthesizer, clock, MessageCatalog.loadDefault());
    }

    public ContinuationService(ContinuationIntentClassifier classifier, PaginationCursorStore cursorStore,
            SqlGuard sqlGuard, @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, ReadOnlyQueryExecutor executor,
            SemanticModel semanticModel, NabehProperties properties, @Nullable MeterRegistry meterRegistry,
            @Nullable ObservationRegistry observationRegistry, @Nullable AnswerSynthesizer answerSynthesizer,
            Clock clock, MessageCatalog messageCatalog) {
        this(classifier, cursorStore, sqlGuard, explainPlanAnalyzer, executor, semanticModel, properties, meterRegistry,
                observationRegistry, answerSynthesizer, clock, messageCatalog, LanguagePacks.loadDefault());
    }

    public ContinuationService(ContinuationIntentClassifier classifier, PaginationCursorStore cursorStore,
            SqlGuard sqlGuard, @Nullable ExplainPlanAnalyzer explainPlanAnalyzer, ReadOnlyQueryExecutor executor,
            SemanticModel semanticModel, NabehProperties properties, @Nullable MeterRegistry meterRegistry,
            @Nullable ObservationRegistry observationRegistry, @Nullable AnswerSynthesizer answerSynthesizer,
            Clock clock, MessageCatalog messageCatalog, LanguagePacks languagePacks) {
        this.classifier = Objects.requireNonNull(classifier, "classifier must not be null");
        this.cursorStore = Objects.requireNonNull(cursorStore, "cursorStore must not be null");
        this.sqlGuard = Objects.requireNonNull(sqlGuard, "sqlGuard must not be null");
        this.explainPlanAnalyzer = explainPlanAnalyzer;
        this.executor = Objects.requireNonNull(executor, "executor must not be null");
        this.semanticModel = Objects.requireNonNull(semanticModel, "semanticModel must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.meterRegistry = meterRegistry;
        this.observationRegistry = NabehObservations.registry(observationRegistry);
        this.defaultAnswerSynthesizer = answerSynthesizer;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.messageCatalog = Objects.requireNonNull(messageCatalog, "messageCatalog must not be null");
        this.languagePacks = Objects.requireNonNull(languagePacks, "languagePacks must not be null");
    }

    public String formatMessage(@Nullable String language, MessageRef ref) {
        return messageCatalog.format(language, ref);
    }

    public ContinuationOutcome tryContinue(AskRequest request, CallerScope scope, Consumer<StageEvent> events,
            QueryCancellation cancellation, Runnable acquireConcurrencySlot) {
        return tryContinue(request, scope, events, cancellation, acquireConcurrencySlot, AskOrigin.INTERNAL, null);
    }

    public ContinuationOutcome tryContinue(AskRequest request, CallerScope scope, Consumer<StageEvent> events,
            QueryCancellation cancellation, Runnable acquireConcurrencySlot, AskOrigin origin,
            @Nullable AnswerSynthesizer synthesizer) {
        String conversationId = request.conversationId();
        if (conversationId == null || conversationId.isBlank()) {
            return ContinuationOutcome.NOT_CONTINUATION;
        }
        ContinuationIntent intent = classifier.classify(request.question(), request.locale());
        if (!intent.isContinuation()) {
            return ContinuationOutcome.NOT_CONTINUATION;
        }

        String actionTag = intent.action().name().toLowerCase(Locale.ROOT);
        String channel = channelTag(origin);
        String fallbackLang = intent.detectedLanguage() != null ? intent.detectedLanguage()
                : languagePacks.detectLanguage(request.question(), request.locale());

        String scopeKey = CursorTokenCodec.scopeKey(scope);
        Optional<PaginationCursorRecord> activeOpt = cursorStore.findActive(scopeKey, conversationId);
        if (activeOpt.isEmpty()) {
            String answer = messageCatalog.format(fallbackLang, ContinuationAnswerFormatter.noActiveQuery());
            PageInfo pageInfo = new PageInfo(0, 0, 1, false, null, null, true, intent.action().name(),
                    request.question(), null, false, null, false, false, true, effectiveMaxOffset(),
                    BoundaryCode.NO_ACTIVE_QUERY);
            QueryResult result = new QueryResult("", null, answer, fallbackLang, List.of(), List.of(), 0, Map.of(),
                    List.of()).withPagination(pageInfo);
            recordMetric(actionTag, "no_context", channel);
            return new ContinuationOutcome.BoundaryNotice(result, actionTag, "no_context", fallbackLang, false, null);
        }

        PaginationCursorRecord record = activeOpt.get();
        String lang = intent.detectedLanguage() != null ? intent.detectedLanguage() : record.language();
        int maxRows = effectiveMaxRows();
        int maxOffset = effectiveMaxOffset();

        if (intent.action() == ContinuationAction.NEXT_N) {
            int requested = intent.requestedCount() != null ? intent.requestedCount() : 0;
            if (requested <= 0) {
                return boundaryNotice(record, lang, intent.action(),
                        messageCatalog.format(lang, ContinuationAnswerFormatter.invalidNumber()), "invalid", channel,
                        false, BoundaryCode.INVALID_NUMBER);
            }
            if (requested > maxRows) {
                return boundaryNotice(record, lang, intent.action(),
                        messageCatalog.format(lang, ContinuationAnswerFormatter.invalidCountTooLarge(maxRows)),
                        "invalid", channel, false, BoundaryCode.COUNT_TOO_LARGE);
            }
        }
        if (intent.action() == ContinuationAction.GOTO_PAGE) {
            int targetPage = intent.targetPage() != null ? intent.targetPage() : 0;
            if (targetPage <= 0) {
                return boundaryNotice(record, lang, intent.action(),
                        messageCatalog.format(lang, ContinuationAnswerFormatter.invalidNumber()), "invalid", channel,
                        false, BoundaryCode.INVALID_NUMBER);
            }
        }

        if (record.scalarAggregate()) {
            return boundaryNotice(record, lang, intent.action(),
                    messageCatalog.format(lang,
                            ContinuationAnswerFormatter.alreadyExhausted(record.totalRowCount(), true)),
                    "exhausted", channel, false, BoundaryCode.EXHAUSTED);
        }

        int targetOffset;
        int targetPageSize;
        boolean showAllTruncatedNote = false;
        switch (intent.action()) {
            case NEXT_PAGE -> {
                if (!record.hasMore()) {
                    return boundaryNotice(record, lang, intent.action(),
                            messageCatalog.format(lang,
                                    ContinuationAnswerFormatter.alreadyExhausted(record.totalRowCount(), false)),
                            "exhausted", channel, false, BoundaryCode.EXHAUSTED);
                }
                targetOffset = record.currentOffset() + record.lastReturnedCount();
                targetPageSize = Math.min(maxRows, Math.max(1, record.defaultPageSize()));
            }
            case NEXT_N -> {
                if (!record.hasMore()) {
                    return boundaryNotice(record, lang, intent.action(),
                            messageCatalog.format(lang,
                                    ContinuationAnswerFormatter.alreadyExhausted(record.totalRowCount(), false)),
                            "exhausted", channel, false, BoundaryCode.EXHAUSTED);
                }
                targetOffset = record.currentOffset() + record.lastReturnedCount();
                targetPageSize = Math.min(maxRows, Math.max(1, Objects.requireNonNull(intent.requestedCount())));
            }
            case PREV_PAGE -> {
                if (record.currentOffset() <= 0) {
                    return boundaryNotice(record, lang, intent.action(),
                            messageCatalog.format(lang,
                                    ContinuationAnswerFormatter.alreadyFirstPage(record.lastReturnedCount())),
                            "boundary", channel, false, BoundaryCode.ALREADY_FIRST_PAGE);
                }
                targetPageSize = Math.min(maxRows, Math.max(1, record.defaultPageSize()));
                targetOffset = Math.max(0, record.currentOffset() - targetPageSize);
            }
            case GOTO_PAGE -> {
                targetPageSize = Math.min(maxRows, Math.max(1, record.defaultPageSize()));
                int targetPage = Objects.requireNonNull(intent.targetPage());
                long rawOffset = (long) (targetPage - 1) * targetPageSize;
                if (rawOffset > 0 && record.totalRowCount() != null && rawOffset >= record.totalRowCount()) {
                    String msg = messageCatalog.format(lang, ContinuationAnswerFormatter.pageOutOfRange(targetPage,
                            record.totalRowCount(), targetPageSize));
                    return boundaryNotice(record, lang, intent.action(), msg, "boundary", channel, false,
                            BoundaryCode.PAGE_OUT_OF_RANGE);
                }
                if (rawOffset >= maxOffset) {
                    String msg = messageCatalog.format(lang,
                            ContinuationAnswerFormatter.capExceeded(maxOffset, canRecommendReport()));
                    return boundaryNotice(record, lang, intent.action(), msg, "cap_reached", channel, true,
                            BoundaryCode.CAP_EXCEEDED);
                }
                targetOffset = (int) rawOffset;
            }
            case SHOW_ALL -> {
                int interactiveCeiling = Math.max(1, Math.min(maxRows, maxOffset));
                if (!record.hasMore() && (record.currentOffset() == 0
                        || (long) record.currentOffset() + record.lastReturnedCount() > interactiveCeiling)) {
                    Long effectiveTotal = record.totalRowCount() != null ? record.totalRowCount()
                            : (record.lastReturnedCount() > 0
                                    ? (Long) ((long) record.currentOffset() + record.lastReturnedCount())
                                    : null);
                    return boundaryNotice(record, lang, intent.action(),
                            messageCatalog.format(lang,
                                    ContinuationAnswerFormatter.alreadyExhausted(effectiveTotal, false)),
                            "exhausted", channel, false, BoundaryCode.EXHAUSTED);
                }
                if (record.currentOffset() == 0 && record.hasMore()
                        && record.lastReturnedCount() >= interactiveCeiling) {
                    boolean ceilingIsCap = interactiveCeiling >= maxOffset;
                    String msg = ceilingIsCap
                            ? messageCatalog.format(lang,
                                    ContinuationAnswerFormatter.capExceeded(maxOffset, canRecommendReport()))
                            : messageCatalog.format(lang, ContinuationAnswerFormatter.showAllCeiling(interactiveCeiling,
                                    maxOffset, canRecommendReport()));
                    return boundaryNotice(record, lang, intent.action(), msg, "cap_reached", channel, ceilingIsCap,
                            canRecommendReport(),
                            ceilingIsCap ? BoundaryCode.CAP_EXCEEDED : BoundaryCode.SHOW_ALL_CEILING);
                }
                targetOffset = 0;
                targetPageSize = interactiveCeiling;
                showAllTruncatedNote = true;
            }
            default -> {
                return ContinuationOutcome.NOT_CONTINUATION;
            }
        }

        if (targetOffset >= maxOffset) {
            String msg = messageCatalog.format(lang,
                    ContinuationAnswerFormatter.capExceeded(maxOffset, canRecommendReport()));
            return boundaryNotice(record, lang, intent.action(), msg, "cap_reached", channel, true,
                    BoundaryCode.CAP_EXCEEDED);
        }
        targetPageSize = Math.min(targetPageSize, Math.max(1, maxOffset - targetOffset));

        try {
            PageExecutionResult executed = executePage(record, targetOffset, targetPageSize, events, cancellation,
                    acquireConcurrencySlot);

            // If GOTO_PAGE landed past end of table, keep active cursor intact and emit friendly boundary notice
            if (intent.action() == ContinuationAction.GOTO_PAGE && executed.execution().rowCount() == 0
                    && targetOffset > 0) {
                String msg = messageCatalog.format(lang, ContinuationAnswerFormatter.pageOutOfRange(intent.targetPage(),
                        record.totalRowCount(), targetPageSize));
                return boundaryNotice(record, lang, intent.action(), msg, "boundary", channel, false,
                        BoundaryCode.PAGE_OUT_OF_RANGE);
            }

            int returned = executed.execution().rowCount();
            boolean hasMore = executed.execution().hasMore();
            Long totalRowCount = reconcileTotal(record.totalRowCount(), targetOffset, returned, hasMore);
            // Keep defaultPageSize immutable across one-off NEXT_N / SHOW_ALL commands
            int updatedPageSize = Math.min(maxRows, Math.max(1, record.defaultPageSize()));
            long newExpiresAt = clock.millis() + effectiveTtl().toMillis();

            // Every data-producing turn owns a unique cursor; earlier cards' cursors stay fetchable by id until TTL.
            PaginationCursorRecord updatedRecord = new PaginationCursorRecord(CursorTokenCodec.generateCursorId(),
                    record.scopeKey(), record.conversationId(), record.rootQuestion(), record.rootSql(),
                    record.baseSql(), record.baseExplanation(), lang, updatedPageSize, targetOffset, returned,
                    totalRowCount, hasMore, record.scalarAggregate(), record.explicitRowLimit(),
                    record.orderDeterministic(), Math.max(0, record.consecutivePages() + 1), clock.millis(),
                    newExpiresAt);
            cursorStore.save(updatedRecord, record.conversationId() != null);

            boolean showAllTruncated = showAllTruncatedNote && hasMore;
            boolean capReached = hasMore && (targetOffset + returned >= maxOffset || showAllTruncated);
            boolean reportRecommended = hasMore && canRecommendReport() && (capReached || showAllTruncated);
            boolean nextCapReached = hasMore && (targetOffset + returned >= maxOffset);

            Map<Stage, Long> timings = new EnumMap<>(executed.timings());
            AnswerSynthesizer effectiveSynthesizer = synthesizer != null ? synthesizer : defaultAnswerSynthesizer;
            AnswerResult answerResult = prepareAnswer(record.rootQuestion(), lang, targetOffset, executed.execution(),
                    totalRowCount, hasMore, nextCapReached, showAllTruncated, maxRows, maxOffset,
                    request.synthesizeAnswer(), false, effectiveSynthesizer, events, timings);

            List<String> warnings = new ArrayList<>(executed.warnings());
            if (!record.orderDeterministic()) {
                warnings.add("Original query had no explicit sort order; row order between pages may vary.");
            }

            PageInfo pageInfo = buildPageInfo(updatedRecord, targetOffset, targetPageSize, updatedPageSize, returned,
                    hasMore, true, intent.action().name(), nextCapReached, reportRecommended,
                    answerResult.deterministicSummary());
            QueryResult result = new QueryResult(executed.displaySql(), record.baseExplanation(), answerResult.answer(),
                    lang, executed.execution().columns(), executed.execution().rows(), returned, timings, warnings)
                            .withCached(false).withTotalRowCount(totalRowCount).withPagination(pageInfo);

            StoredCursorSnapshot snapshot = StoredCursorSnapshot.from(updatedRecord, pageInfo);
            String outcomeTag = nextCapReached ? "cap_reached" : "success";
            recordMetric(actionTag, outcomeTag, channel);

            return new ContinuationOutcome.PageServed(result, updatedRecord, snapshot, actionTag, outcomeTag,
                    executed.displaySql(), record.baseExplanation(), lang, returned, timings);
        } catch (RuntimeException ex) {
            recordMetric(actionTag, "error", channel);
            throw ex;
        }
    }

    public CursorFetchResult fetchPage(PageRequest request, CallerScope scope, Consumer<StageEvent> events,
            QueryCancellation cancellation, Runnable acquireConcurrencySlot, @Nullable Integer maxConsecutivePages) {
        return fetchPage(request, scope, events, cancellation, acquireConcurrencySlot, maxConsecutivePages,
                AskOrigin.INTERNAL, null);
    }

    public CursorFetchResult fetchPage(PageRequest request, CallerScope scope, Consumer<StageEvent> events,
            QueryCancellation cancellation, Runnable acquireConcurrencySlot, @Nullable Integer maxConsecutivePages,
            AskOrigin origin, @Nullable AnswerSynthesizer synthesizer) {
        String channel = channelTag(origin);
        try {
            CursorTokenCodec.DecodedCursor decoded = CursorTokenCodec.decode(request.cursor());
            String scopeKey = CursorTokenCodec.scopeKey(scope);
            PaginationCursorRecord record = cursorStore.findById(scopeKey, decoded.cursorId()).orElseThrow(
                    () -> new CursorExpiredException("Pagination cursor has expired or is no longer available"));

            int requestedLimit = request.pageSize() != null ? request.pageSize() : decoded.limit();
            int maxRows = effectiveMaxRows();
            if (requestedLimit <= 0 || requestedLimit > maxRows) {
                requestedLimit = Math.min(maxRows, Math.max(1, decoded.limit()));
            }
            int maxOffset = effectiveMaxOffset();
            int targetOffset = decoded.offset();
            if (targetOffset >= maxOffset) {
                throw new NabehException("OFFSET_CAP_EXCEEDED",
                        "Requested offset exceeds maximum interactive offset (" + maxOffset + ")");
            }
            requestedLimit = Math.min(requestedLimit, Math.max(1, maxOffset - targetOffset));

            // Enforce consecutive page budget BEFORE executing expensive DB work when possible
            if (maxConsecutivePages != null && maxConsecutivePages > 0
                    && record.consecutivePages() >= maxConsecutivePages) {
                throw new PaginationBudgetExceededException(
                        "Maximum consecutive pagination calls (" + maxConsecutivePages
                                + ") reached; summarize, refine filters, or ask the user before fetching more.",
                        maxConsecutivePages);
            }

            PageExecutionResult executed = executePage(record, targetOffset, requestedLimit, events, cancellation,
                    acquireConcurrencySlot);

            int returned = executed.execution().rowCount();
            boolean hasMore = executed.execution().hasMore();
            Long totalRowCount = reconcileTotal(record.totalRowCount(), targetOffset, returned, hasMore);
            long newExpiresAt = clock.millis() + effectiveTtl().toMillis();

            PaginationCursorRecord updated = cursorStore
                    .advanceAndGet(scopeKey, record.cursorId(), targetOffset, returned, requestedLimit, totalRowCount,
                            hasMore, false, newExpiresAt)
                    .orElseThrow(() -> new CursorExpiredException("Pagination cursor expired while advancing page"));
            if (maxConsecutivePages != null && maxConsecutivePages > 0
                    && updated.consecutivePages() > maxConsecutivePages) {
                throw new PaginationBudgetExceededException(
                        "Maximum consecutive pagination calls (" + maxConsecutivePages
                                + ") reached; summarize, refine filters, or ask the user before fetching more.",
                        maxConsecutivePages);
            }

            boolean capReached = hasMore && (targetOffset + returned >= maxOffset);
            boolean reportRecommended = capReached && canRecommendReport();

            Map<Stage, Long> timings = new EnumMap<>(executed.timings());
            AnswerSynthesizer effectiveSynthesizer = synthesizer != null ? synthesizer : defaultAnswerSynthesizer;
            AnswerResult answerResult = prepareAnswer(record.rootQuestion(), record.language(), targetOffset,
                    executed.execution(), totalRowCount, hasMore, capReached, false, maxRows, maxOffset,
                    request.synthesizeAnswer(), true, effectiveSynthesizer, events, timings);

            List<String> warnings = new ArrayList<>(executed.warnings());
            if (!record.orderDeterministic()) {
                warnings.add("Original query had no explicit sort order; row order between pages may vary.");
            }

            PageInfo pageInfo = buildPageInfo(updated, targetOffset, requestedLimit, returned, hasMore, true, "CURSOR",
                    capReached, reportRecommended, answerResult.deterministicSummary());
            QueryResult result = new QueryResult(executed.displaySql(), record.baseExplanation(), answerResult.answer(),
                    record.language(), executed.execution().columns(), executed.execution().rows(), returned, timings,
                    warnings).withCached(false).withTotalRowCount(totalRowCount).withPagination(pageInfo);
            String outcomeTag = capReached ? "cap_reached" : "success";
            recordMetric("page_fetch", outcomeTag, channel);
            return new CursorFetchResult(result, updated, "page_fetch", outcomeTag);
        } catch (CursorExpiredException e) {
            recordMetric("page_fetch", "expired", channel);
            throw e;
        } catch (InvalidCursorException e) {
            recordMetric("page_fetch", "invalid", channel);
            throw e;
        } catch (PaginationBudgetExceededException e) {
            recordMetric("page_fetch", "budget_exceeded", channel);
            throw e;
        } catch (NabehException e) {
            recordMetric("page_fetch", "OFFSET_CAP_EXCEEDED".equals(e.getErrorCode()) ? "cap_reached" : "error",
                    channel);
            throw e;
        } catch (RuntimeException e) {
            recordMetric("page_fetch", "error", channel);
            throw e;
        }
    }

    public @Nullable InitialPageState recordInitialPage(AskRequest request, CallerScope scope, PlannedSql planned,
            ExecutionResult execution, @Nullable Long totalRowCount, boolean explicitRowLimit, int appliedPageSize) {
        return recordInitialPage(request, scope, planned, execution, totalRowCount, explicitRowLimit, appliedPageSize,
                0);
    }

    public @Nullable InitialPageState recordInitialPage(AskRequest request, CallerScope scope, PlannedSql planned,
            ExecutionResult execution, @Nullable Long totalRowCount, boolean explicitRowLimit, int appliedPageSize,
            int initialOffset) {
        if (!properties.getContinuation().isEnabled()) {
            return null;
        }
        String conversationId = request.conversationId();
        boolean isStateful = conversationId != null && !conversationId.isBlank();
        boolean scalarAggregate = SqlLimits.isScalarAggregate(planned.sql());
        int safeOffset = Math.max(0, initialOffset);
        boolean hasMore = execution.hasMore()
                || (totalRowCount != null && totalRowCount > (long) safeOffset + execution.rowCount());
        boolean canReport = canRecommendReport();

        // Stateless asks only save when further paging OR zero-LLM report export needs a cursor.
        if (!isStateful && !hasMore && !canReport) {
            return null;
        }

        String rootSql = planned.sql();
        String baseSql = SqlLimits.withoutTopLevelPagination(rootSql);
        if (baseSql == null || baseSql.isBlank()) {
            baseSql = rootSql;
        }
        String language = planned.detectedLanguage() != null && !planned.detectedLanguage().isBlank()
                ? planned.detectedLanguage()
                : languagePacks.detectLanguage(request.question(), request.locale());

        long now = clock.millis();
        long expiresAt = now + effectiveTtl().toMillis();
        String cursorId = CursorTokenCodec.generateCursorId();
        String scopeKey = CursorTokenCodec.scopeKey(scope);

        PaginationCursorRecord record = new PaginationCursorRecord(cursorId, scopeKey,
                isStateful ? conversationId : null, request.question(), rootSql, baseSql, planned.explanation(),
                language, Math.max(1, appliedPageSize), safeOffset, execution.rowCount(), totalRowCount, hasMore,
                scalarAggregate, explicitRowLimit, planned.orderDeterministic(), 0, now, expiresAt);

        cursorStore.save(record, isStateful);

        int maxOffset = effectiveMaxOffset();
        boolean capReached = hasMore && ((long) safeOffset + execution.rowCount() >= maxOffset);
        boolean reportRecommended = capReached && canReport;
        PageInfo pageInfo = buildPageInfo(record, safeOffset, Math.max(1, appliedPageSize), execution.rowCount(),
                hasMore, false, null, capReached, reportRecommended, null);
        StoredCursorSnapshot snapshot = StoredCursorSnapshot.from(record, pageInfo);
        String snapshotJson = isStateful ? serializeSnapshot(snapshot) : null;
        return new InitialPageState(pageInfo, record, snapshot, snapshotJson);
    }

    public @Nullable String serializeSnapshot(@Nullable StoredCursorSnapshot snapshot) {
        if (snapshot == null) {
            return null;
        }
        try {
            return jsonMapper.writeValueAsString(snapshot);
        } catch (Exception e) {
            log.warn("Failed to serialize cursor snapshot: {}", e.getMessage());
            return null;
        }
    }

    public @Nullable StoredCursorSnapshot deserializeSnapshot(@Nullable String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readValue(json, StoredCursorSnapshot.class);
        } catch (Exception e) {
            log.warn("Could not deserialize pagination snapshot from chat history: {}", e.getMessage());
            return null;
        }
    }

    public void restoreFromSnapshot(CallerScope scope, String conversationId, StoredCursorSnapshot snapshot) {
        if (!properties.getContinuation().isEnabled()) {
            return;
        }
        long now = clock.millis();
        PaginationCursorRecord restored = new PaginationCursorRecord(
                snapshot.cursorId() != null && !snapshot.cursorId().isBlank() ? snapshot.cursorId()
                        : CursorTokenCodec.generateCursorId(),
                CursorTokenCodec.scopeKey(scope), conversationId, snapshot.rootQuestion(), snapshot.rootSql(),
                snapshot.baseSql(), snapshot.baseExplanation(), snapshot.language(),
                Math.max(1, snapshot.defaultPageSize()), Math.max(0, snapshot.currentOffset()),
                Math.max(0, snapshot.lastReturnedCount()), snapshot.totalRowCount(), snapshot.hasMore(),
                snapshot.scalarAggregate(), snapshot.explicitRowLimit(), snapshot.orderDeterministic(), 0, now,
                now + effectiveTtl().toMillis());
        cursorStore.save(restored, true);
    }

    /**
     * Reconciles the cursor after a caller served fewer rows than fetched.
     *
     * @return the owning conversation id (null for stateless cursors or when continuation is disabled/expired)
     */
    public @Nullable String syncServedRows(CallerScope scope, String cursorId, int offset, int servedCount) {
        if (!properties.getContinuation().isEnabled()) {
            return null;
        }
        String scopeKey = CursorTokenCodec.scopeKey(scope);
        String conversationId = cursorStore.findById(scopeKey, cursorId).map(PaginationCursorRecord::conversationId)
                .orElse(null);
        cursorStore.syncServedRows(scopeKey, cursorId, offset, servedCount);
        return conversationId;
    }

    public void clearConversation(CallerScope scope, String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return;
        }
        cursorStore.clearConversation(CursorTokenCodec.scopeKey(scope), conversationId);
    }

    public boolean canRecommendReport() {
        if (!properties.getReport().isEnabled()) {
            return false;
        }
        String dialect = semanticModel.dialect();
        return dialect == null || !dialect.toLowerCase(Locale.ROOT).contains("h2");
    }

    private PageInfo buildPageInfo(PaginationCursorRecord record, int offset, int limit, int returned, boolean hasMore,
            boolean continuation, @Nullable String continuationAction, boolean capReached, boolean reportRecommended,
            @Nullable Boolean deterministicSummary) {
        return buildPageInfo(record, offset, limit, limit, returned, hasMore, continuation, continuationAction,
                capReached, reportRecommended, deterministicSummary);
    }

    private PageInfo buildPageInfo(PaginationCursorRecord record, int offset, int appliedLimit, int cursorStride,
            int returned, boolean hasMore, boolean continuation, @Nullable String continuationAction,
            boolean capReached, boolean reportRecommended, @Nullable Boolean deterministicSummary) {
        String nextCursor = hasMore && !capReached
                ? CursorTokenCodec.encode(record.cursorId(), offset + returned, cursorStride)
                : null;
        String prevCursor = offset > 0
                ? CursorTokenCodec.encode(record.cursorId(), Math.max(0, offset - cursorStride), cursorStride)
                : null;
        String reportCursor = canRecommendReport() ? CursorTokenCodec.encode(record.cursorId(), 0, cursorStride) : null;
        int page = appliedLimit > 0 ? (offset / appliedLimit) + 1 : 1;
        return new PageInfo(offset, appliedLimit, page, hasMore, nextCursor, prevCursor, continuation,
                continuationAction, record.rootQuestion(), record.rootSql(), record.explicitRowLimit(), reportCursor,
                capReached, reportRecommended, deterministicSummary, effectiveMaxOffset(), null);
    }

    private ContinuationOutcome.BoundaryNotice boundaryNotice(PaginationCursorRecord record, String lang,
            ContinuationAction action, String message, String outcomeTag, String channel, boolean capReached,
            BoundaryCode boundaryCode) {
        return boundaryNotice(record, lang, action, message, outcomeTag, channel, capReached,
                capReached && canRecommendReport(), boundaryCode);
    }

    private ContinuationOutcome.BoundaryNotice boundaryNotice(PaginationCursorRecord record, String lang,
            ContinuationAction action, String message, String outcomeTag, String channel, boolean capReached,
            boolean reportRecommended, BoundaryCode boundaryCode) {
        String reportCursor = canRecommendReport()
                ? CursorTokenCodec.encode(record.cursorId(), 0, Math.max(1, record.defaultPageSize()))
                : null;
        int limit = Math.max(1, record.defaultPageSize());
        int page = limit > 0 ? (record.currentOffset() / limit) + 1 : 1;
        PageInfo pageInfo = new PageInfo(record.currentOffset(), limit, page, false, null,
                record.currentOffset() > 0
                        ? CursorTokenCodec.encode(record.cursorId(), Math.max(0, record.currentOffset() - limit), limit)
                        : null,
                true, action.name(), record.rootQuestion(), record.rootSql(), record.explicitRowLimit(), reportCursor,
                capReached, reportRecommended, true, effectiveMaxOffset(), boundaryCode);
        QueryResult result = new QueryResult("", record.baseExplanation(), message, lang, List.of(), List.of(), 0,
                Map.of(), List.of()).withPagination(pageInfo);
        recordMetric(action.name().toLowerCase(Locale.ROOT), outcomeTag, channel);
        return new ContinuationOutcome.BoundaryNotice(result, action.name().toLowerCase(Locale.ROOT), outcomeTag, lang,
                true, StoredCursorSnapshot.forBoundaryNotice(record, pageInfo, lang));
    }

    private PageExecutionResult executePage(PaginationCursorRecord record, int targetOffset, int targetPageSize,
            Consumer<StageEvent> events, QueryCancellation cancellation, Runnable acquireConcurrencySlot) {
        Map<Stage, Long> timings = new EnumMap<>(Stage.class);
        List<String> warnings = new ArrayList<>();
        int maxRows = effectiveMaxRows();
        boolean includeStatement = properties.getOtel().isIncludeStatement();
        int statementMaxLength = properties.getOtel().getStatementMaxLength();

        long tValidate = System.currentTimeMillis();
        events.accept(StageEvent.started(Stage.VALIDATE, "Re-validating paginated SQL"));
        String cleanTargetSql = SqlLimits.withPagination(record.baseSql(), targetPageSize, targetOffset);
        String displaySql;
        NabehObservations.StageSpan validateSpan = NabehObservations.stage(observationRegistry, Stage.VALIDATE, 1);
        try (Observation.Scope ignored = validateSpan.open()) {
            SqlGuardResult guardResult = sqlGuard.validate(cleanTargetSql,
                    new GuardLimits(null, maxRows, LimitPolicy.CLAMP));
            if (!guardResult.valid() || guardResult.sanitizedSql() == null) {
                events.accept(StageEvent.failed(Stage.VALIDATE, "Paginated SQL rejected by security guard"));
                GuardRejectedException rejected = new GuardRejectedException(
                        "Paginated SQL failed security validation: " + guardResult.violations(), cleanTargetSql,
                        guardResult.violations());
                validateSpan.fail(rejected);
                throw rejected;
            }
            displaySql = Objects.requireNonNull(guardResult.sanitizedSql());
            validateSpan.sql(displaySql, includeStatement, statementMaxLength);
        } catch (RuntimeException ex) {
            validateSpan.fail(ex);
            throw ex;
        } finally {
            validateSpan.stop();
        }
        events.accept(StageEvent.completed(Stage.VALIDATE, "Paginated SQL validated", displaySql));
        long validateMs = System.currentTimeMillis() - tValidate;
        timings.put(Stage.VALIDATE, validateMs);
        recordStageTiming(Stage.VALIDATE, validateMs);

        if (cancellation.isCancelled()) {
            throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client");
        }

        acquireConcurrencySlot.run();

        String probeSql = SqlLimits.withPagination(displaySql, (long) targetPageSize + 1L, targetOffset);
        if (properties.getQuery().isExplainCheckEnabled() && explainPlanAnalyzer != null) {
            long tExplain = System.currentTimeMillis();
            events.accept(StageEvent.started(Stage.EXPLAIN, "Running EXPLAIN dry-run on paginated query"));
            NabehObservations.StageSpan explainSpan = NabehObservations.stage(observationRegistry, Stage.EXPLAIN, 1);
            try (Observation.Scope ignored = explainSpan.open();
                    Connection conn = executor.getDataSource().getConnection()) {
                explainSpan.sql(probeSql, includeStatement, statementMaxLength);
                var analysis = explainPlanAnalyzer.analyze(conn, probeSql, semanticModel.dialect(),
                        properties.getQuery().getMaxEstimatedRows());
                if (analysis.failed()) {
                    GuardRejectedException failed = new GuardRejectedException("Paginated EXPLAIN analysis failed",
                            displaySql, List.of(new SqlViolation("EXPLAIN_UNAVAILABLE",
                                    String.join("; ", analysis.warnings()), null)));
                    explainSpan.fail(failed);
                    throw failed;
                }
                if (analysis.runaway()) {
                    GuardRejectedException runaway = new GuardRejectedException(
                            "Paginated query rejected by EXPLAIN dry-run guard", displaySql,
                            List.of(new SqlViolation("EXPLAIN_RUNAWAY_SCAN", String.join("; ", analysis.warnings()),
                                    null)));
                    explainSpan.fail(runaway);
                    throw runaway;
                }
                warnings.addAll(analysis.warnings());
            } catch (SQLException e) {
                GuardRejectedException err = new GuardRejectedException("EXPLAIN connection error during continuation",
                        displaySql, List.of(new SqlViolation("EXPLAIN_UNAVAILABLE", e.getMessage(), null)));
                explainSpan.fail(err);
                throw err;
            } catch (RuntimeException ex) {
                explainSpan.fail(ex);
                throw ex;
            } finally {
                explainSpan.stop();
            }
            events.accept(StageEvent.completed(Stage.EXPLAIN, "Paginated EXPLAIN dry-run passed"));
            long explainMs = System.currentTimeMillis() - tExplain;
            timings.put(Stage.EXPLAIN, explainMs);
            recordStageTiming(Stage.EXPLAIN, explainMs);
        }

        if (cancellation.isCancelled()) {
            throw new NabehException("QUERY_CANCELLED", "Query processing was cancelled by client");
        }

        long tExecute = System.currentTimeMillis();
        events.accept(StageEvent.started(Stage.EXECUTE, "Executing next page on read-only database"));
        int timeoutSeconds = (int) properties.getQuery().getStatementTimeout().toSeconds();
        long maxBytes = properties.getQuery().getMaxBytes();
        ExecutionResult execution;
        NabehObservations.StageSpan executeSpan = NabehObservations.stage(observationRegistry, Stage.EXECUTE, 1);
        try (Observation.Scope ignored = executeSpan.open()) {
            execution = executor.execute(probeSql, timeoutSeconds, targetPageSize, maxBytes, true, cancellation);
            executeSpan.sql(displaySql, includeStatement, statementMaxLength);
            executeSpan.rowCount(execution.rowCount());
        } catch (SQLException e) {
            events.accept(StageEvent.failed(Stage.EXECUTE, "Execution failed: " + e.getMessage()));
            InvalidSqlException failed = new InvalidSqlException("Database query execution failed: " + e.getMessage(),
                    displaySql, e);
            executeSpan.fail(failed);
            throw failed;
        } catch (RuntimeException ex) {
            executeSpan.fail(ex);
            throw ex;
        } finally {
            executeSpan.stop();
        }
        long executeMs = System.currentTimeMillis() - tExecute;
        timings.put(Stage.EXECUTE, executeMs);
        recordStageTiming(Stage.EXECUTE, executeMs);
        events.accept(
                StageEvent.completed(Stage.EXECUTE, "Query returned " + execution.rowCount() + " rows", execution));

        return new PageExecutionResult(displaySql, execution, timings, warnings);
    }

    private record AnswerResult(@Nullable String answer, @Nullable Boolean deterministicSummary) {
    }

    private AnswerResult prepareAnswer(String question, String lang, int targetOffset, ExecutionResult execution,
            @Nullable Long totalRowCount, boolean hasMore, boolean capReached, boolean showAllTruncatedNote,
            int maxRows, int maxOffset, @Nullable Boolean requestSynthesizeAnswer, boolean isCursorFetch,
            @Nullable AnswerSynthesizer synthesizer, Consumer<StageEvent> events, Map<Stage, Long> timings) {
        long tStart = System.currentTimeMillis();
        NabehObservations.StageSpan answerSpan = NabehObservations.stage(observationRegistry, Stage.ANSWER, 1);
        String answer = null;
        Boolean deterministicSummary = null;
        boolean callerSkipped = Boolean.FALSE.equals(requestSynthesizeAnswer);
        boolean useLlm = !callerSkipped
                && (properties.getContinuation().isSynthesizeAnswer()
                        || (isCursorFetch && Boolean.TRUE.equals(requestSynthesizeAnswer)))
                && execution.rowCount() > 0 && synthesizer != null;
        try (Observation.Scope ignored = answerSpan.open()) {
            if (useLlm) {
                events.accept(StageEvent.started(Stage.ANSWER, "Synthesizing continuation response"));
                answer = synthesizer.synthesize(question, lang, execution, totalRowCount);
                deterministicSummary = false;
                events.accept(StageEvent.completed(Stage.ANSWER, "Answer synthesized", answer));
            } else if (!callerSkipped && properties.getAnswer().isEnabled()) {
                if (showAllTruncatedNote && hasMore && !capReached) {
                    answer = formatShowAllCapSummary(lang, targetOffset, execution.rowCount(), totalRowCount, maxRows,
                            maxOffset);
                } else {
                    answer = messageCatalog.format(lang, ContinuationAnswerFormatter.pageSummary(targetOffset,
                            execution.rowCount(), totalRowCount, hasMore, capReached, canRecommendReport(), maxOffset));
                }
                deterministicSummary = true;
                events.accept(StageEvent.completed(Stage.ANSWER, "Continuation summary prepared", answer));
            } else {
                events.accept(StageEvent.info(Stage.ANSWER, callerSkipped ? "Answer synthesis skipped (caller request)"
                        : "Answer generation skipped (disabled)"));
            }
        } catch (RuntimeException ex) {
            answerSpan.fail(ex);
            throw ex;
        } finally {
            answerSpan.stop();
            long elapsed = System.currentTimeMillis() - tStart;
            timings.put(Stage.ANSWER, elapsed);
            recordStageTiming(Stage.ANSWER, elapsed);
        }
        return new AnswerResult(answer, deterministicSummary);
    }

    private @Nullable Long reconcileTotal(@Nullable Long cachedTotal, int offset, int returnedCount, boolean hasMore) {
        if (!hasMore) {
            if (offset == 0 && cachedTotal == null) {
                return null;
            }
            return (long) offset + returnedCount;
        }
        if (cachedTotal != null && (long) offset + returnedCount >= cachedTotal) {
            // Live table grew past Turn 1 count; clear stale denominator rather than showing "500 of 487".
            return null;
        }
        return cachedTotal;
    }

    private String formatShowAllCapSummary(String lang, int offset, int returnedCount, @Nullable Long totalRowCount,
            int maxRows, int maxOffset) {
        long start = (long) offset + 1L;
        long end = (long) offset + returnedCount;
        boolean hasCap = maxOffset < Integer.MAX_VALUE;
        String variant = canRecommendReport() ? (hasCap ? "reportWithCap" : "report")
                : (hasCap ? "narrowWithCap" : "narrow");
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("start", start);
        args.put("end", end);
        args.put("maxRows", maxRows);
        args.put("variant", variant);
        if (hasCap) {
            args.put("maxOffset", maxOffset);
        }
        if (totalRowCount != null) {
            args.put("total", totalRowCount);
            return messageCatalog.format(lang, "continuation.pageSummary.showAllCapWithTotal", args);
        }
        return messageCatalog.format(lang, "continuation.pageSummary.showAllCap", args);
    }

    private static String channelTag(@Nullable AskOrigin origin) {
        return (origin != null ? origin : AskOrigin.INTERNAL).name().toLowerCase(Locale.ROOT);
    }

    private Duration effectiveTtl() {
        Duration configured = properties.getContinuation().getTtl();
        if (configured != null && configured.isPositive()) {
            return configured;
        }
        Duration mem = properties.getMemory().getExpireAfter();
        if (mem != null && mem.isPositive()) {
            return mem;
        }
        return DEFAULT_TTL;
    }

    private int effectiveMaxRows() {
        int maxRows = properties.getQuery().getMaxRows();
        return maxRows > 0 ? maxRows : executor.getDefaultMaxRows();
    }

    private int effectiveMaxOffset() {
        int configured = properties.getContinuation().getMaxOffset();
        return configured > 0 ? configured : Integer.MAX_VALUE;
    }

    private void recordMetric(String action, String outcome, String channel) {
        if (meterRegistry != null) {
            meterRegistry
                    .counter("nabeh.continuation.requests", "action", action, "outcome", outcome, "channel", channel)
                    .increment();
        }
    }

    private void recordStageTiming(Stage stage, long elapsedMillis) {
        if (meterRegistry != null) {
            meterRegistry.timer("nabeh.stage." + stage.name().toLowerCase(Locale.ROOT))
                    .record(Duration.ofMillis(elapsedMillis));
        }
    }

    private record PageExecutionResult(String displaySql, ExecutionResult execution, Map<Stage, Long> timings,
            List<String> warnings) {
    }
}
