package io.github.nabehhq.nabeh.mcp;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;

import io.github.nabehhq.nabeh.api.AskOrigin;
import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.api.PageInfo;
import io.github.nabehhq.nabeh.api.PageRequest;
import io.github.nabehhq.nabeh.api.PaginationBudgetExceededException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.SqlRunRequest;
import io.github.nabehhq.nabeh.api.SqlRunResult;
import io.github.nabehhq.nabeh.api.SqlRunnerService;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.core.continuation.CursorTokenCodec;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;
import io.github.nabehhq.nabeh.core.guard.SqlLimits;
import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.SemanticVerifiedQuery;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkMode;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkRequest;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinker;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaPromptSelection;
import io.github.nabehhq.nabeh.mcp.ExplainSchemaResult.TableIndex;
import io.github.nabehhq.nabeh.mcp.ExplainSchemaResult.TermIndex;
import io.github.nabehhq.nabeh.mcp.SearchSchemaResult.Match;
import io.github.nabehhq.nabeh.observe.NabehObservationKeys;
import io.github.nabehhq.nabeh.observe.NabehObservations;
import io.github.nabehhq.nabeh.pipeline.DefaultNabehService;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.web.SanitizedSchemaFactory;
import io.github.nabehhq.nabeh.web.SanitizedSchemaResponse;
import io.github.nabehhq.nabeh.web.SanitizedTableDto;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Shared implementation and helpers behind the MCP tools. The annotated tool beans ({@link NabehAskTool},
 * {@link NabehSchemaTools}, {@link NabehRunSqlTool}) delegate here so the pipeline-facing behavior stays in one place
 * and can be exercised directly.
 */
public class NabehMcpTools {

    private static final Logger log = LoggerFactory.getLogger(NabehMcpTools.class);

    private final NabehService nabehService;
    private final @Nullable SqlRunnerService sqlRunnerService;
    private final SemanticModel semanticModel;
    private final SanitizedSchemaFactory schemaFactory;
    private final McpCallerResolver callerResolver;
    private final NabehMcpProperties properties;
    private final @Nullable NabehProperties nabehProperties;
    private final @Nullable MeterRegistry meterRegistry;
    private final @Nullable SchemaLinker schemaLinker;
    private final McpToolAuthorizer authorizer;
    private final McpRateLimiter rateLimiter;
    private final McpAudit audit;
    private final ObservationRegistry observationRegistry;
    private final @Nullable PaginationCursorStore cursorStore;

    /**
     * Historical convenience constructor. Schema and ask tools work; caller-authored SQL needs
     * {@link #NabehMcpTools(NabehService, SqlRunnerService, SemanticModel, SanitizedSchemaFactory, McpCallerResolver, NabehMcpProperties, NabehProperties, MeterRegistry, SchemaLinker, McpToolAuthorizer, McpRateLimiter, McpAudit)}.
     */
    public NabehMcpTools(NabehService nabehService, SemanticModel semanticModel, SanitizedSchemaFactory schemaFactory,
            McpCallerResolver callerResolver, NabehMcpProperties properties, @Nullable NabehProperties nabehProperties,
            @Nullable MeterRegistry meterRegistry) {
        this(nabehService, null, semanticModel, schemaFactory, callerResolver, properties, nabehProperties,
                meterRegistry, null, null, null, null);
    }

    public NabehMcpTools(NabehService nabehService, @Nullable SqlRunnerService sqlRunnerService,
            SemanticModel semanticModel, SanitizedSchemaFactory schemaFactory, McpCallerResolver callerResolver,
            NabehMcpProperties properties, @Nullable NabehProperties nabehProperties,
            @Nullable MeterRegistry meterRegistry, @Nullable SchemaLinker schemaLinker,
            @Nullable McpToolAuthorizer authorizer, @Nullable McpRateLimiter rateLimiter, @Nullable McpAudit audit) {
        this(nabehService, sqlRunnerService, semanticModel, schemaFactory, callerResolver, properties, nabehProperties,
                meterRegistry, schemaLinker, authorizer, rateLimiter, audit, ObservationRegistry.NOOP);
    }

    public NabehMcpTools(NabehService nabehService, @Nullable SqlRunnerService sqlRunnerService,
            SemanticModel semanticModel, SanitizedSchemaFactory schemaFactory, McpCallerResolver callerResolver,
            NabehMcpProperties properties, @Nullable NabehProperties nabehProperties,
            @Nullable MeterRegistry meterRegistry, @Nullable SchemaLinker schemaLinker,
            @Nullable McpToolAuthorizer authorizer, @Nullable McpRateLimiter rateLimiter, @Nullable McpAudit audit,
            @Nullable ObservationRegistry observationRegistry) {
        this(nabehService, sqlRunnerService, semanticModel, schemaFactory, callerResolver, properties, nabehProperties,
                meterRegistry, schemaLinker, authorizer, rateLimiter, audit, observationRegistry, null);
    }

    public NabehMcpTools(NabehService nabehService, @Nullable SqlRunnerService sqlRunnerService,
            SemanticModel semanticModel, SanitizedSchemaFactory schemaFactory, McpCallerResolver callerResolver,
            NabehMcpProperties properties, @Nullable NabehProperties nabehProperties,
            @Nullable MeterRegistry meterRegistry, @Nullable SchemaLinker schemaLinker,
            @Nullable McpToolAuthorizer authorizer, @Nullable McpRateLimiter rateLimiter, @Nullable McpAudit audit,
            @Nullable ObservationRegistry observationRegistry, @Nullable PaginationCursorStore cursorStore) {
        this.nabehService = Objects.requireNonNull(nabehService, "nabehService must not be null");
        this.sqlRunnerService = sqlRunnerService;
        this.semanticModel = Objects.requireNonNull(semanticModel, "semanticModel must not be null");
        this.schemaFactory = Objects.requireNonNull(schemaFactory, "schemaFactory must not be null");
        this.callerResolver = Objects.requireNonNull(callerResolver, "callerResolver must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.nabehProperties = nabehProperties;
        this.meterRegistry = meterRegistry;
        this.schemaLinker = schemaLinker;
        this.authorizer = authorizer != null ? authorizer : McpToolAuthorizer.allowAll();
        this.rateLimiter = rateLimiter != null ? rateLimiter : new McpRateLimiter(properties);
        this.audit = audit != null ? audit : new McpAudit(properties, null, meterRegistry);
        this.observationRegistry = NabehObservations.registry(observationRegistry);
        this.cursorStore = cursorStore;
    }

    // ------------------------------------------------------------------ ask

    public AskToolResult ask(String question, @Nullable String timezone, @Nullable String conversationId,
            @Nullable Integer maxRows, @Nullable McpSyncRequestContext requestContext) {
        return ask(question, null, timezone, conversationId, maxRows, null, requestContext);
    }

    public AskToolResult ask(String question, @Nullable String timezone, @Nullable String conversationId,
            @Nullable Integer maxRows, @Nullable String synthesizeAnswer,
            @Nullable McpSyncRequestContext requestContext) {
        return ask(question, null, timezone, conversationId, maxRows, synthesizeAnswer, requestContext);
    }

    public AskToolResult ask(@Nullable String question, @Nullable String cursor, @Nullable String timezone,
            @Nullable String conversationId, @Nullable Integer maxRows, @Nullable String synthesizeAnswer,
            @Nullable McpSyncRequestContext requestContext) {
        return ask(question, cursor, timezone, conversationId, maxRows, synthesizeAnswer, null, requestContext);
    }

    public AskToolResult ask(@Nullable String question, @Nullable String cursor, @Nullable String timezone,
            @Nullable String conversationId, @Nullable Integer maxRows, @Nullable String synthesizeAnswer,
            @Nullable String locale, @Nullable McpSyncRequestContext requestContext) {
        CallerScope scope = callerResolver.resolve(requestContext);
        Boolean synthBoolean = synthesizeAnswer != null ? "true".equalsIgnoreCase(synthesizeAnswer) : null;
        Boolean effective = synthBoolean != null ? synthBoolean : properties.isSynthesizeAnswer();
        boolean hasCursor = cursor != null && !cursor.isBlank();
        String auditQuestion = hasCursor ? "[cursor]" : question;
        return guarded("ask", authorityAsk(), scope, null, auditQuestion, requestContext, () -> {
            boolean hasQuestion = question != null && !question.isBlank();
            if (hasQuestion && hasCursor) {
                throw new NabehException("INVALID_REQUEST", "Provide either question or cursor, not both.");
            }
            if (!hasQuestion && !hasCursor) {
                throw new NabehException("INVALID_REQUEST", "Provide either question or cursor.");
            }
            if (Boolean.TRUE.equals(synthBoolean) && nabehProperties != null
                    && !nabehProperties.getAnswer().isEnabled()) {
                throw new NabehException("ANSWER_FORCED_OFF",
                        "Answer synthesis was requested but the operator disabled it (nabeh.answer.enabled=false)",
                        Map.of("property", "nabeh.answer.enabled"));
            }
            if (Boolean.FALSE.equals(effective)) {
                increment("nabeh.answer.skipped", "channel", "mcp");
            }
            if (hasCursor) {
                int maxPages = properties.getPagination().getMaxConsecutivePages();
                Integer budget = maxPages > 0 ? maxPages : null;
                Integer pageSize = maxRows != null ? properties.previewRows(
                        nabehProperties == null ? Integer.MAX_VALUE : nabehProperties.getQuery().getMaxRows(), maxRows)
                        : null;
                String cleanCursor = cursor.trim();
                if (budget != null && cursorStore != null && !(nabehService instanceof DefaultNabehService)) {
                    CursorTokenCodec.DecodedCursor decoded = CursorTokenCodec.decode(cleanCursor);
                    PaginationCursorRecord existing = cursorStore
                            .findById(CursorTokenCodec.scopeKey(scope), decoded.cursorId()).orElse(null);
                    if (existing != null && existing.consecutivePages() >= budget) {
                        throw new PaginationBudgetExceededException("Maximum consecutive pagination calls (" + budget
                                + ") reached; summarize results or ask the user before fetching more.", budget);
                    }
                }
                PageRequest pageRequest = new PageRequest(cleanCursor, pageSize, effective);
                QueryResult result = nabehService instanceof DefaultNabehService dns
                        ? dns.fetchPage(pageRequest, scope, progressConsumer(requestContext, null),
                                cancellation(requestContext), AskOrigin.MCP, budget)
                        : nabehService.fetchPage(pageRequest, scope, progressConsumer(requestContext, null),
                                cancellation(requestContext), AskOrigin.MCP);
                return toPreview(result, maxRows, scope);
            }
            int queryMaxRows = nabehProperties == null ? Integer.MAX_VALUE : nabehProperties.getQuery().getMaxRows();
            int previewCap = properties.previewRows(queryMaxRows, maxRows);
            AskRequest request = new AskRequest(Objects.requireNonNull(question), blankToNull(timezone),
                    blankToNull(conversationId), true, effective, blankToNull(locale));
            log.debug("MCP ask actor={} conversationPresent={} synthesize={}", scope.actorId(),
                    request.conversationId() != null, effective);
            QueryResult result = nabehService instanceof DefaultNabehService dns
                    ? dns.ask(request, scope, progressConsumer(requestContext, null), cancellation(requestContext),
                            AskOrigin.MCP, previewCap)
                    : nabehService.ask(request, scope, progressConsumer(requestContext, null),
                            cancellation(requestContext), AskOrigin.MCP);
            return toPreview(result, maxRows, scope);
        });
    }

    // ---------------------------------------------------------- schema tools

    public ExplainSchemaResult explainSchema(@Nullable String table, @Nullable McpSyncRequestContext requestContext) {
        CallerScope scope = callerResolver.resolve(requestContext);
        return guarded("explain-schema", authoritySchema(), scope, null, null, requestContext, () -> {
            log.debug("MCP explain-schema actor={} tablePresent={}", scope.actorId(),
                    table != null && !table.isBlank());
            SanitizedSchemaResponse full = schemaFactory.build(semanticModel);
            return (table == null || table.isBlank()) ? index(full) : detail(full, table.trim());
        });
    }

    public SanitizedSchemaResponse getSchema(@Nullable String tables, @Nullable McpSyncRequestContext requestContext) {
        CallerScope scope = callerResolver.resolve(requestContext);
        return guarded("get-schema", authoritySchema(), scope, null, null, requestContext, () -> {
            SanitizedSchemaResponse full = schemaFactory.build(semanticModel);
            if (tables == null || tables.isBlank()) {
                return full;
            }
            Set<String> selected = new LinkedHashSet<>();
            for (String requested : tables.split(",")) {
                String name = requested.trim();
                if (name.isEmpty()) {
                    continue;
                }
                SanitizedTableDto match = findTable(full, name);
                if (match == null) {
                    throw unknownTable(name, full);
                }
                selected.add(match.name());
            }
            List<SanitizedTableDto> filteredTables = full.tables().stream()
                    .filter(table -> selected.contains(table.name())).toList();
            List<SemanticVerifiedQuery> filteredQueries = full.verifiedQueries().stream()
                    .filter(query -> selected.stream().anyMatch(table -> mentions(query.sql(), table)))
                    .filter(query -> selected.stream().noneMatch(table -> mentionsDeniedColumn(query.sql(), table)))
                    .toList();
            return new SanitizedSchemaResponse(full.catalog(), full.dialect(), filteredTables, filteredQueries,
                    full.businessTerms(), full.schemaVersion());
        });
    }

    public SearchSchemaResult searchSchema(String query, @Nullable Integer topK,
            @Nullable McpSyncRequestContext requestContext) {
        CallerScope scope = callerResolver.resolve(requestContext);
        return guarded("search-schema", authoritySchema(), scope, null, query, requestContext, () -> {
            SanitizedSchemaResponse full = schemaFactory.build(semanticModel);
            int limit = properties.getSchema().getSearch().getMaxResults();
            if (topK != null && topK > 0) {
                limit = Math.min(limit, topK);
            }
            List<Match> matches = null;
            List<String> warnings = new ArrayList<>();
            if (schemaLinker != null) {
                try {
                    SchemaPromptSelection selection = schemaLinker
                            .link(new SchemaLinkRequest(query, "", List.of(), semanticModel, SchemaLinkMode.ALWAYS))
                            .selection();
                    matches = matchesFromSelection(full, selection, limit);
                } catch (RuntimeException ex) {
                    warnings.add("Schema linker unavailable; used keyword fallback.");
                    log.debug("MCP search-schema linker failed: {}", ex.getMessage());
                }
            }
            if (matches == null || matches.isEmpty()) {
                matches = keywordMatches(full, query, limit);
            }
            return new SearchSchemaResult(full.schemaVersion(), query, matches, warnings);
        });
    }

    // ----------------------------------------------------------------- run-sql

    public RunSqlToolResult runSql(String sql, @Nullable String dryRun, @Nullable Integer maxRows,
            @Nullable McpSyncRequestContext requestContext) {
        CallerScope scope = callerResolver.resolve(requestContext);
        // Convert string "true"/"false" to boolean; null means not a dry run
        boolean isDryRun;
        if (dryRun != null) {
            isDryRun = "true".equalsIgnoreCase(dryRun);
        } else {
            isDryRun = false;
        }
        SqlRunnerService runner = sqlRunnerService;
        return guarded("run-sql", authoritySql(), scope, sql, null, requestContext, () -> {
            if (runner == null) {
                throw new NabehException("RUN_SQL_DISABLED", "run-sql is disabled (nabeh.run-sql.enabled=false)",
                        Map.of("property", "nabeh.run-sql.enabled"));
            }
            SqlRunResult result = runner.runSql(new SqlRunRequest(sql, isDryRun), scope,
                    progressConsumer(requestContext, null), cancellation(requestContext));
            return toRunSqlPreview(result, maxRows);
        });
    }

    // --------------------------------------------------------------- preview

    private AskToolResult toPreview(QueryResult result, @Nullable Integer requestedRows, CallerScope scope) {
        int queryMaxRows = nabehProperties == null ? Integer.MAX_VALUE : nabehProperties.getQuery().getMaxRows();
        int cap = properties.previewRows(queryMaxRows, requestedRows);
        int shown = Math.min(cap, result.rows().size());
        List<String> warnings = new ArrayList<>(result.warnings());
        boolean truncated = shown < result.rowCount();
        if (truncated) {
            warnings.add("Showing " + shown + " of " + result.rowCount() + " rows.");
        }
        int byteCapped = capRowsByBytes(result.rows(), shown, warnings);
        if (byteCapped < shown) {
            shown = byteCapped;
            truncated = true;
        }

        PageInfo p = result.pagination();
        Integer offset = null;
        Integer limit = null;
        Boolean hasMore = null;
        String nextCursor = null;
        String prevCursor = null;
        String continuationHint = null;
        if (p != null) {
            offset = p.offset();
            limit = p.limit();
            hasMore = p.hasMore();
            nextCursor = p.nextCursor();
            prevCursor = p.prevCursor();
            if (shown == 0 && result.rowCount() > 0) {
                hasMore = false;
                nextCursor = null;
                continuationHint = "First row exceeded max-result-bytes; select fewer or narrower columns rather than paginating.";
            }
        }
        if (shown > 0 && shown < result.rowCount()) {
            int baseOffset = p != null ? p.offset() : 0;
            int nextOffset = baseOffset + shown;
            String cursorId = p != null ? extractCursorId(p) : null;
            boolean minted = false;
            if (cursorId == null && cursorStore != null
                    && (nabehProperties == null || nabehProperties.getContinuation().isEnabled())
                    && result.sql() != null && !result.sql().isBlank()) {
                String baseSql = SqlLimits.withoutTopLevelPagination(result.sql());
                if (baseSql != null && !baseSql.isBlank()) {
                    String newId = CursorTokenCodec.generateCursorId();
                    String lang = result.language() != null && !result.language().isBlank() ? result.language() : "en";
                    Duration ttl = effectiveContinuationTtl();
                    long now = System.currentTimeMillis();
                    PaginationCursorRecord rec = new PaginationCursorRecord(newId, CursorTokenCodec.scopeKey(scope),
                            null, p != null && p.rootQuestion() != null ? p.rootQuestion() : "[preview]", result.sql(),
                            baseSql, result.explanation(), lang, Math.max(1, shown), baseOffset, shown,
                            result.totalRowCount(), true, SqlLimits.isScalarAggregate(result.sql()),
                            p != null && p.explicitRowLimit(), true, 0, now, now + ttl.toMillis());
                    cursorStore.save(rec, false);
                    cursorId = newId;
                    minted = true;
                }
            }
            if (cursorId != null) {
                int pageStride = p != null ? Math.max(1, p.limit()) : Math.max(1, shown);
                if (offset == null) {
                    offset = baseOffset;
                    limit = pageStride;
                }
                nextCursor = CursorTokenCodec.encode(cursorId, nextOffset, pageStride);
                hasMore = true;
                if (!minted) {
                    if (nabehService instanceof DefaultNabehService dns) {
                        dns.syncServedRows(scope, cursorId, baseOffset, shown);
                    } else if (cursorStore != null) {
                        cursorStore.syncServedRows(CursorTokenCodec.scopeKey(scope), cursorId, baseOffset, shown);
                    }
                }
            }
        }
        if (Boolean.TRUE.equals(hasMore) && nextCursor != null && continuationHint == null) {
            int effectiveOffset = offset != null ? offset : 0;
            long start = (long) effectiveOffset + 1L;
            long end = (long) effectiveOffset + shown;
            String total = result.totalRowCount() != null ? " of " + result.totalRowCount() : "";
            continuationHint = "Rows " + start + "-" + end + total + " returned. Call ask with cursor=\"" + nextCursor
                    + "\" (omit question) to fetch the next page.";
        }

        return new AskToolResult(result.answer(), properties.isIncludeSql() ? result.sql() : null, result.explanation(),
                result.language(), result.columns(), result.rows().subList(0, shown), result.rowCount(),
                result.totalRowCount(), truncated, offset, limit, hasMore, nextCursor, prevCursor, continuationHint,
                warnings);
    }

    private static @Nullable String extractCursorId(PageInfo p) {
        for (String token : new @Nullable String[] { p.nextCursor(), p.prevCursor(), p.reportCursor() }) {
            if (token != null && !token.isBlank()) {
                try {
                    return CursorTokenCodec.decode(token).cursorId();
                } catch (RuntimeException ignored) {
                }
            }
        }
        return null;
    }

    private Duration effectiveContinuationTtl() {
        if (nabehProperties != null) {
            Duration configured = nabehProperties.getContinuation().getTtl();
            if (configured != null && configured.isPositive()) {
                return configured;
            }
            Duration mem = nabehProperties.getMemory().getExpireAfter();
            if (mem != null && mem.isPositive()) {
                return mem;
            }
        }
        return Duration.ofMinutes(30);
    }

    private RunSqlToolResult toRunSqlPreview(SqlRunResult result, @Nullable Integer requestedRows) {
        int queryMaxRows = nabehProperties == null ? Integer.MAX_VALUE : nabehProperties.getQuery().getMaxRows();
        int cap = properties.previewRows(queryMaxRows, requestedRows);
        int shown = Math.min(cap, result.rows().size());
        List<String> warnings = new ArrayList<>(result.warnings());
        boolean truncated = shown < result.rowCount();
        if (truncated) {
            warnings.add("Showing " + shown + " of " + result.rowCount() + " rows.");
        }
        int byteCapped = capRowsByBytes(result.rows(), shown, warnings);
        if (byteCapped < shown) {
            shown = byteCapped;
            truncated = true;
        }
        return new RunSqlToolResult(result.sql(), result.dryRun(), result.estimatedRows(), result.columns(),
                result.rows().subList(0, shown), result.rowCount(), truncated, warnings);
    }

    private int capRowsByBytes(List<Map<String, Object>> rows, int requested, List<String> warnings) {
        int budget = properties.getMaxResultBytes();
        if (budget <= 0 || requested <= 0) {
            return requested;
        }
        long bytes = 0;
        int accepted = 0;
        while (accepted < requested) {
            long rowBytes = Json.write(rows.get(accepted)).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + rowBytes > budget) {
                warnings.add(accepted == 0
                        ? "Result preview omitted: the first row alone exceeds nabeh.mcp.max-result-bytes (" + budget
                                + " bytes)."
                        : "Result preview truncated to fit nabeh.mcp.max-result-bytes (" + budget + " bytes).");
                break;
            }
            bytes += rowBytes;
            accepted++;
        }
        return accepted;
    }

    // ------------------------------------------------------------- schema helpers

    private ExplainSchemaResult index(SanitizedSchemaResponse full) {
        List<TableIndex> tables = full.tables().stream().map(table -> new TableIndex(table.name(), table.description(),
                table.columns().stream().map(column -> column.name()).toList())).toList();
        List<TermIndex> terms = full.businessTerms().stream().map(term -> new TermIndex(term.term(), term.definition()))
                .toList();
        List<String> questions = full.verifiedQueries().stream().map(SemanticVerifiedQuery::question).toList();
        return new ExplainSchemaResult(full.catalog(), full.dialect(), full.schemaVersion(), tables, terms, questions,
                null, null, null, null, null, null);
    }

    private ExplainSchemaResult detail(SanitizedSchemaResponse full, String requested) {
        SanitizedTableDto table = findTable(full, requested);
        if (table == null) {
            throw unknownTable(requested, full);
        }
        List<SemanticVerifiedQuery> queries = full.verifiedQueries().stream()
                .filter(query -> mentions(query.sql(), table.name()))
                .filter(query -> !mentionsDeniedColumn(query.sql(), table.name())).toList();
        return new ExplainSchemaResult(full.catalog(), full.dialect(), full.schemaVersion(), null, null, null,
                table.name(), table.description(), table.synonyms(), table.columns(), table.joins(), queries);
    }

    private static @Nullable SanitizedTableDto findTable(SanitizedSchemaResponse full, String requested) {
        for (SanitizedTableDto table : full.tables()) {
            if (table.name().equalsIgnoreCase(requested)) {
                return table;
            }
        }
        return null;
    }

    private NabehException unknownTable(String requested, SanitizedSchemaResponse full) {
        List<String> candidates = closestTableNames(requested, full);
        String message = "Unknown table: " + requested;
        if (!candidates.isEmpty()) {
            message += ". Did you mean: " + String.join(", ", candidates) + "?";
        }
        return new NabehException("UNKNOWN_TABLE", message, Map.of("requested", requested, "candidates", candidates));
    }

    static List<String> closestTableNames(String requested, SanitizedSchemaResponse full) {
        String target = requested.toLowerCase(Locale.ROOT);
        Map<String, Integer> scores = new LinkedHashMap<>();
        for (SanitizedTableDto table : full.tables()) {
            String name = table.name().toLowerCase(Locale.ROOT);
            int distance = levenshtein(target, name);
            for (String synonym : table.synonyms()) {
                String normalized = synonym.toLowerCase(Locale.ROOT).trim();
                if (!normalized.isEmpty()) {
                    if (normalized.equals(target)) {
                        distance = 0;
                    } else if (normalized.contains(target) || target.contains(normalized)) {
                        distance = Math.min(distance, 1);
                    } else {
                        distance = Math.min(distance, levenshtein(target, normalized) + 1);
                    }
                }
            }
            int threshold = Math.max(2, target.length() / 2);
            if (distance <= threshold) {
                scores.put(table.name(), distance);
            }
        }
        return scores.entrySet().stream()
                .sorted(Map.Entry.<String, Integer> comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .limit(3).map(Map.Entry::getKey).toList();
    }

    private static int levenshtein(String left, String right) {
        int[] previous = new int[right.length() + 1];
        int[] current = new int[right.length() + 1];
        for (int j = 0; j <= right.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= left.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                int cost = left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[right.length()];
    }

    private boolean mentionsDeniedColumn(String sql, String tableName) {
        SemanticTable source = semanticModel.findTable(tableName).orElse(null);
        if (source == null) {
            return false;
        }
        for (String denied : source.denyColumns()) {
            if (mentions(sql, denied)) {
                return true;
            }
        }
        return false;
    }

    private static boolean mentions(String sql, String identifier) {
        if (sql == null || identifier == null || identifier.isBlank()) {
            return false;
        }
        return Pattern.compile("\\b" + Pattern.quote(identifier) + "\\b", Pattern.CASE_INSENSITIVE).matcher(sql).find();
    }

    private List<Match> matchesFromSelection(SanitizedSchemaResponse full, SchemaPromptSelection selection, int limit) {
        List<Match> matches = new ArrayList<>();
        for (String tableName : selection.selectedTableNames()) {
            SanitizedTableDto table = findTable(full, tableName);
            if (table == null) {
                continue;
            }
            List<String> columns = selection.selectedColumns(table.name()).stream()
                    .filter(column -> !semanticModel.isColumnDenied(table.name(), column)).toList();
            double score = selection.tableScores().getOrDefault(table.name(), 0.0);
            matches.add(new Match(table.name(), score, columns, selection.selectedTerms()));
        }
        matches.sort(Comparator.comparingDouble(Match::score).reversed());
        return matches.stream().limit(limit).toList();
    }

    /**
     * Keyword-only fallback used when no schema linker bean is wired or the linker returns nothing. It never exposes a
     * denied column.
     */
    private List<Match> keywordMatches(SanitizedSchemaResponse full, String query, int limit) {
        List<String> tokens = tokenize(query);
        List<Match> matches = new ArrayList<>();
        for (SanitizedTableDto table : full.tables()) {
            List<String> matchedColumns = new ArrayList<>();
            double score = 0.0;
            score += keywordScore(tokens, table.name()) * 3.0;
            score += keywordScore(tokens, table.description()) * 2.0;
            for (String synonym : table.synonyms()) {
                score += keywordScore(tokens, synonym) * 2.0;
            }
            for (SemanticColumn column : table.columns()) {
                double columnScore = keywordScore(tokens, column.name())
                        + keywordScore(tokens, column.description()) * 0.5;
                if (columnScore > 0) {
                    matchedColumns.add(column.name());
                    score += columnScore;
                }
            }
            if (score > 0) {
                matches.add(new Match(table.name(), score, matchedColumns, matchedTerms(tokens, full)));
            }
        }
        matches.sort(Comparator.comparingDouble(Match::score).reversed());
        return matches.stream().limit(limit).toList();
    }

    private static List<String> matchedTerms(List<String> tokens, SanitizedSchemaResponse full) {
        List<String> terms = new ArrayList<>();
        for (SemanticBusinessTerm term : full.businessTerms()) {
            double score = keywordScore(tokens, term.term()) + keywordScore(tokens, term.definition()) * 0.5;
            for (String synonym : term.synonyms()) {
                score += keywordScore(tokens, synonym);
            }
            if (score > 0) {
                terms.add(term.term());
            }
        }
        return terms;
    }

    private static double keywordScore(List<String> tokens, @Nullable String text) {
        if (text == null || text.isBlank()) {
            return 0.0;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        double score = 0.0;
        for (String token : tokens) {
            if (lower.contains(token)) {
                score += 1.0;
            }
        }
        return score;
    }

    private static List<String> tokenize(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        for (String token : query.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}_]+")) {
            if (token.length() >= 2) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    // ------------------------------------------------------------- invocation

    private <T> T guarded(String tool, String authority, CallerScope scope, @Nullable String sql,
            @Nullable String question, @Nullable McpSyncRequestContext requestContext, Supplier<T> action) {
        long start = System.nanoTime();
        String requestId = "req-" + UUID.randomUUID().toString().substring(0, 8);
        String outcome = "success";
        String errorCode = null;
        int rowCount = 0;
        long bytes = 0L;
        boolean includeStatement = nabehProperties != null && nabehProperties.getOtel().isIncludeStatement();
        int statementMaxLength = nabehProperties == null ? 4096 : nabehProperties.getOtel().getStatementMaxLength();
        Observation call = Observation.createNotStarted(NabehObservationKeys.MCP, observationRegistry)
                .lowCardinalityKeyValue("tool", tool).start();
        NabehObservations.actor(call, scope.actorId(), scope.tenantId());
        NabehObservations.statement(call, NabehObservationKeys.QUESTION, question, includeStatement,
                statementMaxLength);
        NabehObservations.statement(call, NabehObservationKeys.SQL, sql, includeStatement, statementMaxLength);
        try (Observation.Scope ignored = call.openScope()) {
            try {
                authorizer.require(authority);
                try (McpRateLimiter.Permit ignoredPermit = rateLimiter.acquire(rateKey(scope))) {
                    T result = action.get();
                    rowCount = rowCount(result);
                    bytes = resultBytes(result);
                    call.lowCardinalityKeyValue("outcome", "success");
                    call.highCardinalityKeyValue("rowCount", Integer.toString(rowCount));
                    return result;
                }
            } catch (RuntimeException ex) {
                outcome = "error";
                errorCode = ex instanceof NabehException nabeh ? nabeh.getErrorCode() : ex.getClass().getSimpleName();
                call.lowCardinalityKeyValue("outcome", "error");
                call.lowCardinalityKeyValue("error", ex.getClass().getSimpleName());
                call.error(ex);
                throw ex;
            } finally {
                long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
                record(tool, outcome);
                if (meterRegistry != null) {
                    meterRegistry.timer("nabeh.mcp.latency", "tool", tool).record(Duration.ofMillis(elapsedMs));
                }
                HttpServletRequest request = callerResolver.httpRequest(requestContext);
                audit.record(new McpAudit.AuditRecord(Instant.now(), requestId, scope.actorId(), scope.tenantId(), tool,
                        outcome, errorCode, elapsedMs, rowCount, bytes, sql, question,
                        request != null ? request.getRemoteAddr() : null,
                        request != null ? request.getProtocol() : null));
            }
        } finally {
            call.stop();
        }
    }

    private static long resultBytes(Object result) {
        if (result instanceof AskToolResult ask) {
            return previewBytes(ask.rows());
        }
        if (result instanceof RunSqlToolResult run) {
            return previewBytes(run.rows());
        }
        return 0L;
    }

    private static long previewBytes(List<Map<String, Object>> rows) {
        long bytes = 0L;
        for (Map<String, Object> row : rows) {
            bytes += Json.write(row).getBytes(StandardCharsets.UTF_8).length;
        }
        return bytes;
    }

    private static int rowCount(Object result) {
        if (result instanceof AskToolResult ask) {
            return ask.rowCount();
        }
        if (result instanceof RunSqlToolResult run) {
            return run.rowCount();
        }
        if (result instanceof SanitizedSchemaResponse schema) {
            return schema.tables().size();
        }
        if (result instanceof ExplainSchemaResult explain) {
            return explain.tables() != null ? explain.tables().size()
                    : (explain.columns() != null ? explain.columns().size() : 0);
        }
        if (result instanceof SearchSchemaResult search) {
            return search.matches().size();
        }
        return 0;
    }

    private static String rateKey(CallerScope scope) {
        return scope.actorId() + "|" + (scope.tenantId() == null ? "" : scope.tenantId());
    }

    private String authorityAsk() {
        return properties.getSecurity().getAuthority().getAsk();
    }

    private String authoritySchema() {
        return properties.getSecurity().getAuthority().getSchema();
    }

    private String authoritySql() {
        return properties.getSecurity().getAuthority().getSql();
    }

    private QueryCancellation cancellation(@Nullable McpSyncRequestContext context) {
        if (!properties.getCancellation().isEnabled()) {
            return QueryCancellation.noop();
        }
        return McpRequestCancellation.forRequest(callerResolver.httpRequest(context));
    }

    private Consumer<StageEvent> progressConsumer(@Nullable McpSyncRequestContext context,
            @Nullable String progressToken) {
        if (context == null || progressToken == null || progressToken.isBlank()) {
            return event -> {
            };
        }
        return event -> {
            try {
                context.progress(spec -> spec.message(event.stage().name() + " " + event.message()));
            } catch (RuntimeException ex) {
                log.debug("MCP progress notification dropped: {}", ex.getMessage());
            }
        };
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value;
    }

    private void record(String tool, String outcome) {
        increment("nabeh.mcp.calls", "tool", tool, "outcome", outcome);
    }

    private void increment(String name, String... tags) {
        if (meterRegistry == null) {
            return;
        }
        meterRegistry.counter(name, tags).increment();
    }
}
