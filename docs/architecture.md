# Nabeh Architecture & Pipeline Design

Nabeh is designed around a strict separation of concerns, high-assurance security boundaries, enterprise caching, multi-turn conversational memory, deterministic result pagination, zero-leakage multi-tenancy, and four distinct execution profiles:
1. Bounded conversational **insight** and zero-LLM **continuation / pagination** (`AskRequest`, `PageRequest`, `/api/ask`, `/api/ask/stream`, `/api/ask/page`)
2. Asynchronous full-data **report** export, including zero-LLM cursor handoff (`ReportRequest`, `/api/reports`)
3. Named, durable **saved queries** (favorites) and automated cron **scheduled reports** (`/api/saved-queries`, `ScheduleService`)
4. Guarded direct SQL execution and Model Context Protocol (**MCP**) agent tools (`SqlRunnerService`, `run-sql`, `/mcp`)

---

## 1. Multi-Module Reactor Overview

```mermaid
graph TD
    API["nabeh-api<br/>(Pure Java 25 &bull; Records &bull; JSpecify &bull; Zero Deps)"]
    CORE["nabeh-core<br/>(Semantic Loader &bull; AST SqlGuard &bull; JDBC Executor &bull; Zero Spring)"]
    STARTER["nabeh-spring-boot-starter<br/>(AutoConfiguration &bull; SqlPlanner &bull; Cache &bull; Memory &bull; Reports &bull; Saved Queries &bull; Web/SSE &bull; Actuator)"]
    SERVER["nabeh-server<br/>(Runnable distribution &bull; Form Login &bull; OIDC &bull; Reports &bull; MCP &bull; Compose stack)"]
    MCP["nabeh-mcp<br/>(Agent tools: ask, schema, run-sql &bull; STDIO &bull; Streamable HTTP)"]
    DEMO["nabeh-demo<br/>(Retail Starter Example &bull; MySQL + Liquibase)"]

    API --> CORE
    CORE --> STARTER
    STARTER --> SERVER
    STARTER --> DEMO
    STARTER --> MCP
    SERVER --> MCP
```

### Module Responsibilities

1. **`nabeh-api`**:
   - Public SPI and API contracts: `NabehService` (`ask(...)` and deterministic `fetchPage(...)`), `QueryResult` (including optional `PageInfo pagination`), `PageRequest`, `PageInfo` (including `BoundaryCode`), `ColumnMeta`, `AskRequest` (including `useCache`, `synthesizeAnswer`, and validated `locale`), `AskOrigin` (`REST`, `MCP`, `INTERNAL`), `QueryCancellation`, `StageEvent`, `Stage`, `StageEventType`, `SqlViolation`.
   - Report contracts: `ReportRequest` (accepting either `question` or `cursor` for zero-LLM full-data streaming export), `ReportFormat`, `ReportMetadata`, `ReportStatus`, `ReportStage`, `ReportOrigin` (`QUESTION`, `SAVED`, `SCHEDULE`), and report row/byte-limit exceptions. `ReportMetadata` never exposes internal storage keys.
   - Saved query and scheduling contracts: `SavedQuery`, `ScheduleKind` (`ONCE`, `RECURRING`).
   - Direct SQL execution contracts: `SqlRunnerService`, `SqlRunRequest`, `SqlRunResult`.
   - Caller identity and multi-tenant security: `CallerScope` (`HOST`, `ANONYMOUS`, `USER`), `CallerKeys` (prefixed namespacing), `UnauthenticatedException`.
   - Domain exception taxonomy: `GuardRejectedException`, `InvalidSqlException`, `QuestionRejectedException`, `LlmUnavailableException`, `QueryExecutionFailedException`, `TooManyConcurrentQueriesException`, `SemanticLayerException`, `ResultTooLargeException`, `ExecutionTimeoutException`, `TooManyRowsException`, `InvalidCursorException`, `CursorExpiredException`, `PaginationBudgetExceededException`.
   - Annotated with JSpecify `@NullMarked` across all public interfaces and records.
   - Pure Java 25 records with zero framework dependencies.

2. **`nabeh-core`**:
   - `io.github.nabehhq.nabeh.core.QueryMode`: `INSIGHT` and `REPORT`, the switch that selects mode-specific guard and execution behavior.
   - `io.github.nabehhq.nabeh.core.semantic`: Jackson 3 YAML loader, strict join and table validation, and dual prompt rendering. `SchemaPromptRenderer.render(semanticModel, selection)` renders the invariant schema system prompt preserving LLM prefix KV cache across requests (including deterministic `ORDER BY` tie-breaker guidance for list queries), while `SchemaPromptRenderer.renderTemporalContext(timezone)` renders dynamic date/time instructions injected exclusively into the user prompt.
   - `io.github.nabehhq.nabeh.core.semantic.linking`: Schema fragmentation (`SchemaFragment`, `SchemaFragmentFactory`), `SchemaSelectionPlanner` (vector/keyword/history fusion, join closure BFS, recall-biased column selection, catalog index), `SchemaPromptSelection`, and `KeywordSchemaLinker`.
   - `io.github.nabehhq.nabeh.core.i18n`: File-based internationalization metadata and NLP packs (zero ICU4J, zero Spring): `LocaleRegistry`, `LocaleDefinition`, `TextDirection`, `I18nResources`, `MessageRef` (key + named args), `LanguagePacks`, `LanguagePack`, and `ScriptDetector`. Built-in catalogs (`messages/en.json`, `messages/ar.json`) and YAML packs (`packs/{_common,en,ar}/...`) live under `nabeh-core/src/main/resources/nabeh/i18n/`.
   - `io.github.nabehhq.nabeh.core.guard`: AST-level query inspector powered by JSqlParser 5.4, `SqlLimits` (unified top-level `Limit`/`Fetch`/`Offset`/`Top` inspection, stripping, pagination rewriting across `PlainSelect`/`ParenthesedSelect`/`SetOperationList`, and scalar-aggregate detection), `LimitPolicy` (`CLAMP` for insight/reports vs `REJECT` for caller SQL), `GuardLimits` for mode-specific limit policies, `DmlIntentGuard` (backed by `LanguagePacks` and always loaded for all registered locales even when disabled in the UI), and `ExplainPlanAnalyzer` / `DefaultExplainPlanAnalyzer` for pre-flight query cost, full-scan warnings (including H2 unbounded primary-key scans), and runaway row estimation. Validates queries against the complete `SemanticModel` regardless of prompt selection.
   - `io.github.nabehhq.nabeh.core.continuation`: Deterministic conversational continuation and pagination engine: `ContinuationIntentClassifier` (schema-aware zero-residual-token multilingual grammar backed by `LanguagePacks` and `packs/{tag}/continuation-lexicon.yaml`), `ContinuationLexicon`, `ContinuationTextNormalizer` (symbol shortcuts and pack-declared digit folding), `ContinuationAnswerFormatter` (returns `MessageRef` records formatted at the starter edge), `SqlOrderStabilizer` (PK tie-breaker injection on single-table `PlainSelect`s), `CursorTokenCodec` (opaque 128-bit `v1` capability tokens), `PaginationCursorRecord`, `PaginationCursorStore`, and `InMemoryPaginationCursorStore`.
   - `io.github.nabehhq.nabeh.core.cache`: `NabehQueryCache`, `InMemoryNabehQueryCache` (L1 exact cache), `SemanticNabehQueryCache` (L2 vector similarity cache with cosine distance matching), and `CanonicalQuestionNormalizer`.
   - `io.github.nabehhq.nabeh.core.memory`: `NabehConversationMemory`, `ConversationTurn`, and `InMemoryNabehConversationMemory` for multi-turn conversational context.
   - `io.github.nabehhq.nabeh.core.feedback`: `NabehFeedbackRepository`, `InMemoryNabehFeedbackRepository`, and `FeedbackEntry` for human-in-the-loop quality signals. The starter adds `JdbcNabehFeedbackRepository` and `RedisNabehFeedbackRepository`, selected with `nabeh.feedback.store`.
   - `io.github.nabehhq.nabeh.core.executor`: Read-only JDBC execution sandbox and report streaming cursors. `ReadOnlyQueryExecutor` enforces `conn.setReadOnly(true)`, query timeout, row caps, byte limits, and optional `probeHasMore` (`LIMIT (N + 1)` non-materialized sentinel probing via `rs.next()`). `StreamingQueryExecutor` / `JdbcStreamingQueryExecutor`, `RowStream`, `JdbcRowStream`, `StreamLimits`, `ReadOnlySession`, and `JdbcQueryCancellation` provide bounded, cancellable report cursors (`Dialect`: PostgreSQL server-side fetch; MySQL/MariaDB row-by-row; H2 rejected for streaming).
   - Zero Spring framework dependencies (cleanly testable in plain JUnit without Spring overhead).

3. **`nabeh-spring-boot-starter`**:
   - `NabehI18nAutoConfiguration`: Registers `LocaleRegistry`, `IcuMessageFormatter` (single authoritative ICU4J formatter with `DOUBLE_OPTIONAL` apostrophe mode, Latin digits `nu-latn`, region preservation on matching languages, and thread-safe prototype cloning), `MessageCatalog` (pre-computed JSON payloads and SHA-256 ETags), `LanguagePacks`, `CanonicalQuestionNormalizer`, `CallerLocaleResolver`, and `NabehI18nController` (`/api/i18n/locales`, `/api/i18n/messages/{tag}`). Core beans are not gated on `nabehDataSource` or `nabeh.web.enabled=true` (so Docker Leyden AOT builds succeed without a database), and no Spring `MessageSource` bean is registered. See [i18n.md](i18n.md).
   - `NabehAutoConfiguration`: Registers dedicated `nabehDataSource` Hikari pool, prompt renderer, schema linker (`VectorSchemaLinker` / `KeywordSchemaLinker`), `nabehSchemaVectorStore`, SQL guard, executor, `SqlPlanner`, query cache, conversation memory, feedback repository, continuation classifier/cursor store/service (`ContinuationService`), and pipeline service (`DefaultNabehService.Builder`).
   - `CachingEmbeddingModel`: In-memory thread-safe LRU vector cache (default capacity 512) wrapping Spring AI's `EmbeddingModel` to eliminate duplicate embedding requests across semantic cache lookup and schema linking within the same request lifecycle or across identical queries.
   - `NabehPersistenceAutoConfiguration` & `NabehLiquibaseAutoConfiguration`: Resolves shared writable DataSources/Redis, registers JDBC/Redis conversation memory, feedback repositories, and continuation cursor stores (`JdbcPaginationCursorStore` / `RedisPaginationCursorStore` via `NabehRedisContinuationAutoConfiguration` with `ContinuationCursorRetention`) when selected, provides the JDBC schema generation marker, and optionally runs context-filtered Liquibase migrations (`nabeh.liquibase.enabled=true`) for Nabeh's internal tables. `NabehPgVectorSchemaStoreAutoConfiguration` and `NabehRedisSchemaStoreAutoConfiguration` build `nabehSchemaVectorStore`; `NabehPgVectorQueryCacheAutoConfiguration` and `NabehRedisQueryCacheAutoConfiguration` provide shared SQL caches; `NabehRedisMemoryAutoConfiguration` and `NabehRedisFeedbackAutoConfiguration` provide Redis stores.
   - `NabehAuditAutoConfiguration` & `NabehChatHistoryAutoConfiguration`: Provide `AskAudit` (`InMemoryAskAudit` / `JdbcAskAudit` with `AskAuditRetention`) and optional persistent `NabehChatHistory` (`InMemoryChatHistoryStore` / `JdbcChatHistoryStore` with async title naming, `ChatHistoryRetention`, continuation turn tracking via `is_continuation` and `pagination_json`, and active cursor restoration on `continueChat`, disabled by default in the starter).
   - `SqlPlanner` / `DefaultSqlPlanner`: Shared Stages 0–4 planning (optional cache lookup, DML guard, interpret, schema link, generate, validate/repair, single-table `SqlOrderStabilizer` tie-breaker injection in `QueryMode.INSIGHT`, EXPLAIN), plus AST-only `validate(sql)` and `validateAndExplain(sql, ...)` used by saved queries and direct SQL runners.
   - `DefaultNabehService` & `ContinuationService`: Orchestrates the interactive insight Text-to-SQL pipeline and Stage 0a deterministic continuation fast-path (`ContinuationOutcome` sealed hierarchy) with concurrency limits, cache short-circuiting, DML intent guard, conversation history injection, explain plan validation, self-repair loops, Turn 1 `LIMIT (N + 1)` sentinel probing, `count-on-truncate` (`QueryResult.totalRowCount`), cursor pagination (`fetchPage`), and Stage 6 answer synthesis.
     - **Conversational Continuation & Cursor Pagination**: Pure bilingual continuation utterances (`more`, `continue`, `next 50`, `previous`, `page 3`, `show all`, `المزيد`, `كمل`, `التالي`, `السابق`, `عرض الكل`) and `PageRequest` cursor fetches bypass LLM planning, `NabehQueryCache`, and `NabehConversationMemory`, rewriting `LIMIT`/`OFFSET` deterministically via `SqlLimits`, re-validating against the live `SemanticModel` (`SqlGuard`) and `EXPLAIN`, and formatting instant bilingual summaries (`ContinuationAnswerFormatter`).
     - **Deterministic Fast-Scalar Path**: For single-row, single-column scalar results when `nabeh.answer.fast-scalar=true`, skips LLM answer generation completely, formatting the value deterministically with column-name heuristics (`count`, `sum`, `avg`, `max`, `min`) and optional semantic `unit` metadata in both English and Arabic.
     - **Configurable Synthesis**: Configurable synthesis sample rows (`nabeh.answer.sample-rows`, default 3) and per-request `synthesizeAnswer` toggle (`AskRequest.synthesizeAnswer`).
     - **Direct SQL Execution**: Implements `SqlRunnerService` providing guarded execution with AST validation, EXPLAIN cost checking, read-only session enforcement, and standard JDBC exception classification (`run-sql`).
   - `NabehSavedQueryAutoConfiguration` & `SavedQueryService`:
     - Durable per-creator SQL favorites with validation against the live semantic model.
     - Storage options: `InMemorySavedQueryRepository` / `InMemoryScheduleRepository` or `JdbcSavedQueryRepository` / `JdbcScheduleRepository` with schema managed via `nabeh.liquibase.enabled=true` (or bundled `classpath:db/sql/` scripts) and deduplication via SHA-256 hash.
     - Direct report replay (`admitSavedQuery`): bypasses LLM planning and re-runs saved queries directly through the asynchronous report streaming engine.
     - `ScheduleService`, `ScheduleCompiler`, `ScheduleTicker`, `NabehScheduleController`: One-time (`ONCE`) and recurring (`RECURRING`: `DAILY`, `WEEKDAYS`, `WEEKLY`, `MONTHLY`, or custom 5-field cron) automated report runs executed on behalf of the creator without LLM re-planning; skip-on-overlap protection and execution tracking via `SavedQueryRunTracker` and `ScheduleRunListener`.
   - `NabehReportAutoConfiguration` & `ReportGenerationService`: Registers the report subsystem only when `nabeh.report.enabled=true`. Owns admission (including zero-LLM `cursor` handoff from paginated chat results), the worker state machine, cancellation, deletion, heartbeat lease recovery (`recoverStale`), and the hourly TTL sweep. Provides streaming CSV and XLSX renderers (with type-aware formula defense), local and S3 storage sinks, and memory/JDBC metadata repositories.
   - Web & REST Controllers: `NabehChatController` (including `POST /api/ask/page`), `NabehReportController`, `NabehSavedQueryController`, `NabehScheduleController`, `ChatHistoryController`, `NabehWebMvcConfigurer`, and `DefaultNabehCallerResolver` (resolving `CallerScope.HOST` outside HTTP requests, `actorId` from Spring Security `Authentication`, or `CallerScope.ANONYMOUS` when allowed; hosts needing custom tenant headers or JWT claims register a custom `NabehCallerResolver` bean).
   - **Angular Web UI** (`src/main/webapp/`): Standalone Angular 20 application built with PrimeNG 20 (Aura theme). Features a left navigation rail (`Ask`, `Catalog`, `Saved`, `Scheduled`, `Reports`, `Setup`), collapsible context sidebar (schema/chat history), `⌘K` command palette, Catalog, Saved Queries, Schedules, Reports, and Setup pages, lazy-loaded deterministic inline result charts (`@defer` + PrimeNG `p-chart` / `chart.js`) with PNG export, inline result-table pagination with CDK virtual scrolling and dynamic follow-up chips, SQL card Save Query modal, and user account menu. Compiled by `frontend-maven-plugin` and served from `META-INF/resources/nabeh/`.
   - `NabehActuatorAutoConfiguration`: Health checks (`/actuator/health/nabeh`) and Micrometer metrics (`nabeh.asks`, `nabeh.stage.{stage}`, `nabeh.continuation.requests`, `nabeh.cache.*`, `nabeh.runsql`, `nabeh.schema.linking.*`, `nabeh.schedule.*`, `nabeh.mcp.*`, `nabeh.answer.skipped`).

4. **`nabeh-server`**:
   - Runnable Spring Boot distribution of the starter with production dependencies: MySQL driver, Redis/Spring AI artifacts, Apache POI, AWS S3 SDK, Liquibase, Spring Security, and Thymeleaf.
   - Enables `nabeh.liquibase.enabled=true` and `nabeh.chat-history.enabled=true` by default, and supports `nabeh.session.store=jdbc` (`NabehJdbcSessionConfig`) and `nabeh.session.store=redis` (`NabehRedisSessionConfig`) for multi-replica HTTP sessions.
   - **Complete Server-Side Authentication Layer**:
     - Form login at `/nabeh/login` (with `/nabeh/login-error`) using a dark-themed Thymeleaf UI.
     - Local in-memory users with BCrypt password encoding (`nabeh.security.auth.local.users`).
     - Enterprise OIDC / OAuth2 login integration with Keycloak/IdP ID-token claim role mapping via `NabehOidcRoleGranter`.
     - Session security: HttpOnly session cookies, SameSite=Lax, concurrent session control (`maximumSessions`), `HttpSessionEventPublisher`, POST-only `/nabeh/logout`.
     - CSRF token management: `CookieCsrfTokenRepository` with custom `CsrfCookieFilter` ensuring cookie re-issuance after session rotation for SPA requests.
     - Identity endpoint: `GET /nabeh/api/me` returning caller display name and authorities without token exposure.
   - Bundles `nabeh-mcp` with the WebMVC streamable HTTP transport at `/mcp`. A dedicated stateless filter chain uses HTTP Basic, no CSRF, and role-gated access (`NABEH_USER`, `NABEH_ADMIN`, `NABEH_MCP`); per-tool authorities gate `ask`, schema, and `run-sql`.
   - Report generation and saved queries enabled by default; the Compose stack mounts persistent volumes for report files and uses Redis Stack for caching, memory, and schema linking.
   - Optional OpenTelemetry export (`nabeh.otel.enabled`, off in the jar). When the switch is on, the server writes W3C traces, logs, and metrics as OTLP to whatever receiver the operator names. Span names are `nabeh.ask`, `nabeh.stage`, `nabeh.report`, `nabeh.schedule`, `nabeh.mcp`, and `nabeh.chat.title`. The Compose file runs OpenObserve as a sample receiver; the chart does not.

5. **`nabeh-mcp`** (optional for other hosts, bundled by `nabeh-server`):
   - Agent tool surface implementing Model Context Protocol: `ask` (lean, optional answer, plus zero-LLM `cursor` pagination), `get-schema`, `search-schema`, `explain-schema`, and guarded `run-sql`.
   - Supports STDIO transport (`CallerScope.HOST`) and WebMVC Streamable HTTP transport at `/mcp`.
   - Agent-grade governance: tool annotations (`readOnlyHint`, `destructiveHint`, `idempotentHint`, `openWorldHint`), generated output schemas, structured JSON error envelopes with retryability classification and hints, per-tool RBAC (`McpToolAuthorizer`), per-caller token-bucket and concurrency rate limiting (`McpRateLimiter`), atomic consecutive-page budgets (`nabeh.mcp.pagination.max-consecutive-pages`), structured audit logging (`McpAudit`), request cancellation (`McpRequestCancellation`), and lenient boolean string parsing.

6. **`nabeh-demo`**:
   - Minimal 5-table retail example (`retail_demo`: `customers`, `products`, `orders`, `order_items`, `app_users`) on MySQL 8.4, migrated and seeded by Liquibase YAML (`demo-changelog-master.yaml`), queried as `nabeh_reader`.
   - Demonstrates embedding `nabeh-spring-boot-starter` in a standalone Spring Boot app with Ollama (`qwen3:4b` for chat, `bge-m3` for embeddings) or OpenAI (`-Dspring-boot.run.profiles=openai`). Reports stay disabled unless enabled explicitly.
   - The full 28-table freight logistics showcase (`freight_ops`) lives in `docker/compose/` for standalone `nabeh-server` deployments.

---

## 2. Insight Pipeline Execution Stages

Every insight query processed by `NabehService` progresses through deterministic stages with zero-LLM continuation routing, intelligent caching, multi-turn memory augmentation, and pre-flight execution safety:

```mermaid
flowchart TD
    Q["User Question or PageRequest Cursor<br/>Arabic or English + Optional Conversation ID"] --> CONT{"Stage 0a: Continuation / Cursor?<br/>Schema-Aware Zero-Residual Grammar"}
    CONT -->|"Pure Continuation / Cursor"| CONT_SVC["ContinuationService Fast-Path<br/>Bypass Cache, Linker & LLM<br/>SqlLimits AST Rewrite &bull; Live SqlGuard + EXPLAIN<br/>ReadOnlyQueryExecutor (N+1) Probe &bull; Bilingual Summary"]
    CONT_SVC --> CUR_UPD["Atomic Cursor Update<br/>(Memory & Cache Untouched)"] --> RES["Return QueryResult + PageInfo"]

    CONT -->|"Analytical Query"| C1{"Query Cache Hit?<br/>L1 Exact / L2 Semantic"}
    C1 -->|Cache Hit| ST5
    C1 -->|Cache Miss| DML{"DML Intent Guard<br/>nabeh.guard.dml-intent-check-enabled"}
    DML -->|Mutative| REJ["QuestionRejectedException<br/>MUTATIVE_INTENT"]
    DML -->|Read Intent| S1{"Fast Mode?"}
    
    S1 -->|False| ST1["Stage 1: INTERPRET<br/>Translate literals & normalize"]
    S1 -->|True| ST2["Stage 2: PLAN<br/>CachingEmbeddingModel Vector & Keyword Schema Linking<br/>Join-Closure BFS & Budget Trim"]
    ST1 --> ST2
    
    ST2 --> MEM["Memory Augmentation<br/>Inject prior turns & history SQL"]
    MEM --> ST3["Stage 3: GENERATE<br/>Render invariant schema system prompt KV-Cache<br/>+ Dynamic temporal context in user prompt & invoke ChatModel"]
    
    ST3 --> ST4["Stage 4: VALIDATE<br/>SqlGuard AST verification against full SemanticModel<br/>+ SqlOrderStabilizer PK tie-breaker"]
    ST4 -->|Violation Detected| R1{"Repair Attempts &lt; Max?"}
    R1 -->|Yes| EXP_SEL["Inspect Missing Entities<br/>Expand selection & re-render or add allow-list"] --> REPAIR1["LLM Self-Repair Prompt"] --> ST4
    R1 -->|No| REJECT["Throw GuardRejectedException"]
    
    ST4 -->|Valid AST| EXP{"Explain Check Enabled?"}
    EXP -->|Yes| EXP_RUN["Stage 4.5: EXPLAIN<br/>ExplainPlanAnalyzer<br/>Run EXPLAIN & check maxEstimatedRows"]
    EXP_RUN -->|"SQLState 42* / Syntax Error"| R1
    EXP_RUN -->|"Runaway / Unavailable"| REJECT_EXP["Throw GuardRejectedException"]
    EXP_RUN -->|Cost Safe| ST5
    EXP -->|No| ST5["Stage 5: EXECUTE<br/>ReadOnlyQueryExecutor JDBC<br/>LIMIT (N+1) Sentinel Probe + StageEvent"]
    
    ST5 -->|"SQLException 42*"| R2{"Repair Attempts &lt; Max?"}
    R2 -->|Yes| EXP_SEL
    ST5 -->|Fatal DB Error| DB_FAIL["Throw InvalidSqlException"]
    
    ST5 -->|Success| ANS_CHK{"Answer Requested?<br/>nabeh.answer.enabled & synthesizeAnswer != false"}
    ANS_CHK -->|False| POST
    ANS_CHK -->|True| SCALAR_CHK{"Scalar Result 1x1?<br/>nabeh.answer.fast-scalar"}
    SCALAR_CHK -->|Yes| FAST_SCALAR["Deterministic Fast-Scalar Path<br/>Bypass LLM & format number with units"] --> POST
    SCALAR_CHK -->|No| ST6["Stage 6: ANSWER<br/>LLM bilingual synthesis on sampleRows<br/>Verbatim Data Values"] --> POST
    
    POST{"Store in Cache?<br/>Degraded answers use their own tier"}
    POST -->|Yes| C_STORE["Save Cursor, Cache & Memory"] --> RES
    POST -->|No| M_STORE["Save Cursor & Memory Only"] --> RES
```

### Stage Details

1. **Stage 0a (CONVERSATIONAL CONTINUATION & CURSOR PAGINATION FAST-PATH)**:
   - **Schema-Aware Zero-Residual Routing**: When `nabeh.continuation.enabled=true` (default), `ContinuationIntentClassifier` checks stateful chat utterances against `LanguagePacks` (`packs/_common/continuation-symbols.yaml` and `packs/{tag}/continuation-lexicon.yaml`: `NEXT_PAGE`, `NEXT_N`, `PREV_PAGE`, `GOTO_PAGE`, `SHOW_ALL`, symbol shortcuts `...`/`>>`/`<<`, and pack-declared non-ASCII digits such as `٠–٩`). Any token matching a declared `SemanticModel` table, column, business term, or synonym (except protected core navigation words like `page` or `more`), or a hard disqualifier (`than`, `details`, `columns`, temporal nouns), immediately yields `NONE` and passes through to normal Text-to-SQL planning.
   - **Deterministic AST Rewriting & Live Guarding**: Pure continuations and explicit `NabehService.fetchPage(PageRequest, ...)` calls (`POST /api/ask/page` and MCP `ask(cursor=...)`, stateful or stateless) bypass `NabehQueryCache` (read and write), schema linking, and LLM SQL generation. `ContinuationService` resolves the caller-scoped `PaginationCursorRecord` via `PaginationCursorStore`, rewrites `baseSql` using `SqlLimits.withPagination`, re-validates `displaySql` against the **live** `SemanticModel` (`SqlGuard`), runs `ExplainPlanAnalyzer` on `probeSql` (`LIMIT (N + 1)`), and executes on the read-only pool.
   - **Memory Anti-Eviction & Boundary Handling**: Continuation turns never append to `NabehConversationMemory`, preserving Turn 1's business question and SQL across arbitrary paging. Zero-DB boundary conditions (`no_context`, `exhausted`, already at Page 1, or exceeding `nabeh.continuation.max-offset`, default `10,000`) return deterministic bilingual notices (`ContinuationAnswerFormatter`) without acquiring a concurrency slot; when `capReached` or `SHOW_ALL` overflows on a report-capable dialect (`nabeh.report.enabled=true` and non-H2), `PageInfo.reportRecommended` and `reportCursor` enable one-click zero-LLM report export.

2. **Pre-Pipeline (QUERY CACHE LOOKUP, DML GUARD & CONCURRENCY GATE)**:
   - **L1 Exact Cache**: Normalized query string lookup for the generated SQL (followed by AST re-validation via `SqlGuard`). The database is still queried so the rows are current.
   - **L2 Semantic Cache**: When configured with an `EmbeddingModel`, computes cosine similarity against historical embeddings. If similarity $\ge$ `similarity-threshold` (default `0.95`), reuses the cached SQL without calling the generation model. The statement is re-validated by `SqlGuard` and executed again so the rows are current, and the answer is synthesized from those rows when answer generation is enabled.
   - **`CachingEmbeddingModel`**: Question embeddings computed during L2 cache lookup are cached in an in-memory thread-safe LRU buffer (default capacity 512), ensuring that a cache miss pays zero extra embedding calls when passing to Stage 2 vector schema linking.
   - **DML Intent Guard & Concurrency Semaphore**: Runs `DmlIntentGuard` after cache lookup, and acquires a `Semaphore(nabeh.query.max-concurrent-queries)` permit lazily *after* cache hits and DML checks, right before the first LLM call.

3. **Stage 1 (INTERPRET)**:
   - Evaluates whether the question contains Arabic literals or complex idioms.
   - Normalizes search intents into English entity literals corresponding to database values.
   - *Fast Mode*: By default (`nabeh.pipeline.fast-mode=true`), Stage 1 is folded directly into Stage 3, cutting an entire LLM network round-trip for responsive performance on local models.

4. **Stage 2 (PLAN — Embeddings-Based Schema Linking & Pruning)**:
   - **Vector Similarity Search**: Queries the dedicated `nabehSchemaVectorStore` using Spring AI's `SearchRequest` filtered by `catalog` and schema `fingerprint` (12-char hex). Schema fragments (tables, columns with sample values, business terms, verified queries) are indexed at startup by `SchemaIndexCoordinator`.
   - **Hybrid Fusion**: Blends dense vector hits with keyword/synonym matches (Arabic and English) and tables extracted from conversation memory (`historySql` tables are force-included with structural priority).
   - **Verified Query Pulls**: Top-matching verified queries force-include their referenced tables into the candidate set (`max-verified-query-pulls`, default `2`).
   - **Graph Join-Closure BFS**: Traverses declared semantic join relationships up to `join-hops` (default `1`, max `2`) to automatically pull intermediate bridge tables, ensuring the LLM receives complete join paths without human intervention.
   - **Recall-Biased Column Selection**: For every selected table (value or bridge), retains dense column hits, primary keys, join keys on both ends of rendered joins, and remaining non-denied columns up to `max-columns-per-table` (default `20`).
   - **Catalog Index**: Appends a compact listing of unexpanded tables (`### 4b. OTHER TABLES`) with one-line descriptions (capped at `catalog-index-max-tables`, default `40`) so the model is aware of the broader catalog without bloating token context.
   - **Budget Trim**: If the generated prompt exceeds `max-prompt-chars` (default `16,000`), applies deterministic priority-based shedding while protecting essential safety rules, primary keys, and join keys.
   - **Selection Modes & Degraded Fallback**:
     - `FULL`: Used when `mode=never`, or `mode=auto` when table count $\le$ `full-render-max-tables` (default `12`, so small schemas incur zero embedding overhead; the 28-table freight demo exceeds this threshold and links automatically).
     - `LINKED`: Standard bounded render when schema exceeds threshold and the vector index is healthy.
     - `COMPACT`: Degraded fallback when the embedder times out, errors, or the index is not ready on schemas larger than `full-render-max-tables`. Renders full columns only for keyword, history, verified-query, and business-term-matched tables while other expanded/bridge tables render primary keys only, and still includes matched verified queries. Degraded responses set health to `DEGRADED`. A steady compact answer is cached on the degraded tier.

5. **Context Augmentation (CONVERSATION MEMORY)**:
   - When a `conversationId` is provided, retrieves up to `maxTurns` (default `5`) previous turns from `NabehConversationMemory`.
   - Augments the LLM generation prompt with previous user questions and generated SQL queries, enabling follow-up queries (e.g. *"and what about last year?"* or *"filter them by Cairo"*). Tables extracted from prior-turn SQL queries are fed directly into Stage 2 linking.

6. **Stage 3 (GENERATE — Prefix KV-Cache Preservation)**:
   - **Prefix KV-Cache Optimization**: `promptRenderer.render(semanticModel, selection)` renders a strictly deterministic, static schema system prompt (containing no timestamps, current dates, or dynamic temporal markers). Modern inference engines (vLLM, Ollama, OpenAI, Anthropic) can permanently cache and reuse this prefix KV cache across all requests and sessions.
   - **Temporal User Injection**: Dynamic temporal context (`Today is ...`, `Start of current year is ...`) is rendered via `promptRenderer.renderTemporalContext(timezone)` and injected exclusively into the dynamic user prompt.
   - Renders joins only when **both** endpoints are present in the selected table set.
   - Strictly excludes `denyColumns` from all prompt sections and vector store documents.
   - Parses LLM output via `SqlCandidateExtractor` (supporting raw JSON, markdown-fenced JSON, and raw SQL fallback) and derives turn language via `LanguagePacks.detectLanguage(question, requestedLocale)` (switching only when strictly one non-default script matches, otherwise keeping the validated request locale or default enabled locale).

7. **Stage 4 (VALIDATE, ORDER STABILIZATION & AST SELF-REPAIR LOOP)**:
   - `SqlGuard` parses the candidate SQL AST with JSqlParser 5.4.
   - **Full Model Enforcement**: `SqlGuard` **always** validates against the complete `SemanticModel`, never the partial retrieved selection, guaranteeing absolute security and preventing false rejections.
   - Enforces single-statement SELECT only, CTE allow-listing, function deny-listing, and `denyColumns` protection. Automatically injects bounded `LIMIT` clause.
   - **Deterministic Order Stabilization (`SqlOrderStabilizer`)**: In `QueryMode.INSIGHT` when `nabeh.continuation.stabilize-order=true` (default), eligible single-base-table `PlainSelect` queries (without joins, `GROUP BY`, `DISTINCT`, or aggregates/windows) whose `[PK]` columns are not in `denyColumns` automatically receive primary-key tie-breaker `ORDER BY` columns *before* `EXPLAIN` and cache storage so subsequent `OFFSET` pagination cannot duplicate or skip rows.
   - **Self-Repair Selection Expansion**:
     - When violations occur, tokens from `SqlViolation.offendingToken()`, violation messages, and JDBC `42*` error messages are inspected against the full `SemanticModel`.
     - If the model referenced valid tables or columns omitted from the initial prompt selection, `SchemaSelectionPlanner.expand(...)` dynamically expands `SchemaPromptSelection` and re-renders `systemPrompt` before the repair call.
     - If the violation is `TABLE_NOT_ALLOWED` (hallucinated table not in the semantic model), an allow-list of known table names (up to 80 names) is appended directly to the repair prompt.
   - If repair attempts exceed `max-repair-attempts`, rejects with `GuardRejectedException`.

8. **Stage `EXPLAIN` (PRE-FLIGHT PLAN GUARD)**:
   - When `nabeh.query.explain-check-enabled=true` (default `true`), runs `EXPLAIN <sql>` against the database.
   - `ExplainPlanAnalyzer` parses dialect-specific execution plan output (PostgreSQL, MySQL, H2).
   - If `EXPLAIN` fails with a SQLState `42*` / syntax / schema error during interactive planning and repair attempts remain (`max-repair-attempts`), feeds the database error back into the shared LLM self-repair loop (expanding selection if needed) before failing closed with `EXPLAIN_UNAVAILABLE`.
   - Verifies estimated row counts and scan costs against `nabeh.query.max-estimated-rows` (default `100,000`), aborting runaway scans with `GuardRejectedException` (`EXPLAIN_RUNAWAY_SCAN`) before costly table scans can saturate database I/O.

9. **Stage 5 (EXECUTE, `(N+1)` SENTINEL PROBE, TRUNCATE COUNT & JDBC REPAIR BRIDGE)**:
   - Executes query on dedicated read-only Hikari pool with `conn.setReadOnly(true)` and `stmt.setQueryTimeout(...)`.
   - Capped at `max-rows` and ~2 MB byte limit (`nabeh.query.max-bytes`). When continuation is enabled on non-scalar queries, `DefaultNabehService` executes `LIMIT (appliedPageSize + 1)` via `ReadOnlyQueryExecutor` (`probeHasMore=true`), which checks `rs.next()` on row `N + 1` without materializing it or charging `maxBytes` (keeping `QueryResult.sql` clean at `LIMIT <appliedPageSize>`). When `hasMore` is `false`, `SELECT COUNT(*)` is skipped completely; when `hasMore` is `true` and `nabeh.query.count-on-truncate=true` (default), runs a `SELECT COUNT(*)` probe over the unlimited query to populate `QueryResult.totalRowCount`.
   - Emits completion event `StageEvent.completed(Stage.EXECUTE, ..., executionResult)` carrying row counts and column metadata.
   - If a dialect-specific syntax error occurs (SQLState `42*`), routes the JDBC error message back into the Stage 4 self-repair loop.

10. **Stage 6 (ANSWER & DETERMINISTIC FAST-SCALAR PATH)**:
    - Answer synthesis is governed by `nabeh.answer.enabled` and per-request `AskRequest.synthesizeAnswer` (setting `synthesizeAnswer=false` skips synthesis). When disabled or when `0` rows are returned, the pipeline skips LLM synthesis with `answer: null`.
    - **Deterministic Fast-Scalar Path** (`nabeh.answer.fast-scalar=true`): When a query returns a single-row, single-column scalar result, the service skips the LLM call entirely. It formats the value using column-name heuristics (`count`, `sum`, `avg`, `max`, `min`), appends semantic `unit` metadata when defined (e.g. `Total count is 3.`, `Total sum is 400.00 EGP.`, `العدد الإجمالي هو 3.`), and returns in sub-millisecond time.
    - **LLM Synthesis**: For non-scalar results, synthesizes a natural language summary of the returned rows using a capped sample (`nabeh.answer.sample-rows`, default 3) to minimize prompt token overhead.
    - **Verbatim Data Rules**: In Arabic summaries, numerical values, currency figures, status codes, dates, and English database names are preserved exactly verbatim (never transliterated or altered).

11. **Post-Pipeline (CURSOR, CACHE & MEMORY UPDATE)**:
    - When `nabeh.continuation.enabled=true`, records `PaginationCursorRecord` in `PaginationCursorStore` (always overwriting the active conversation cursor on stateful asks, even when `hasMore=false`, to prevent stale cursor bleed-through; recorded for stateless asks whenever `hasMore=true` or reports are eligible) and attaches `PageInfo` (`nextCursor`, `prevCursor`, `rootQuestion`, `rootSql`, `explicitRowLimit`, `reportCursor`) to `QueryResult.pagination`.
    - Stores the validated SQL in `NabehQueryCache`. Rows and the natural-language answer are not stored. A later hit re-executes the SQL and writes a fresh answer.
    - **Cache tiers**: A wide catalog whose index is not ready is cached on a degraded tier. A `COMPACT`, `timeout`, or `error` answer is not written onto the healthy tier.
    - Negative feedback removes that SQL from the caller's cache partitions.
    - Appends user question and generated SQL to `NabehConversationMemory` for the active conversation session.

---

## 3. Report Generation Architecture

Reports use the same Stage 1–4 intelligence as insight but run asynchronously and end in a durable file instead of a JSON row preview. The worker never materializes the result set: it streams rows from one read-only reader connection through a format renderer into a storage sink.

### 3.1 Shared Planner, Mode-Specific Enforcement

`SqlPlanner.plan(..., QueryMode.REPORT, ...)` runs DML intent, interpretation, schema linking, generation, AST validation/repair, and EXPLAIN.

- **Cache**: The planner never reads or writes the SQL cache in report mode.
- **Limit Handling**: `SqlGuard` receives `GuardLimits(null, maxRows)`: no default `LIMIT` is injected, and an explicit `LIMIT` above the configured report cap is clamped to it. When replaying conversation history, any preview `LIMIT` previously injected for insight is stripped unless the user explicitly requested a top-N limit.
- **Overflow Enforcement**: The executor configures `setMaxRows(maxRows + 1)` and uses a row counter to fail on overflow (`ROW_LIMIT_EXCEEDED`) rather than silently truncating.
- **EXPLAIN Ceiling**: EXPLAIN uses `nabeh.report.max-estimated-rows` (default `2,000,000`).

| Concern | Insight | Report (`question`) | Cursor / Saved Query Replay |
|---|---|---|---|
| Invocation | `POST /api/ask`, SSE, `/api/ask/page` | `POST /api/reports` (`question`) | `POST /api/reports` (`cursor`) or `/api/saved-queries/{id}/run` |
| Origin | Interactive | `ReportOrigin.QUESTION` | `ReportOrigin.QUESTION` (cursor), `SAVED`, or `SCHEDULE` |
| LLM Planning | Turn 1 only (0 LLM on continuations) | Stages 1–4 planning | Bypassed (0 LLM calls; live `SqlGuard` + `EXPLAIN`) |
| Cache | L1/L2 read and write (bypassed on continuations) | Never read or written | Never read or written |
| Default LIMIT | Injected by interactive guard | None injected | None injected (`rootSql` kept if `explicitRowLimit`) |
| Row cap | `nabeh.query.max-rows` (1,000) | `nabeh.report.max-rows` (500,000) | `nabeh.report.max-rows` (500,000) |
| Byte cap | `nabeh.query.max-bytes` (2 MB) | `nabeh.report.max-bytes` (128 MiB) | `nabeh.report.max-bytes` (128 MiB) |
| EXPLAIN ceiling | `100,000` rows | `2,000,000` rows | `2,000,000` rows |
| Execution | In-memory `QueryResult` | Streaming `RowStream` | Streaming `RowStream` |
| Answer | Stage 6 / Fast-Scalar / Continuation summary | Not generated | Not generated |
| Concurrency | Interactive query semaphore | Dedicated report worker pool | Shared report worker pool |

### 3.2 Asynchronous Admission and Lifecycle

```mermaid
flowchart TD
    POST[POST /api/reports or Saved Query Run] --> ADM{Admission<br/>caller &bull; question &bull; format &bull; timezone<br/>DML intent guard<br/>per-actor cap &bull; admission slot}
    ADM -- Reject --> ERR[400 / 401 / 403 / 422 / 429 / 503<br/>ProblemDetail]
    ADM -- Accept --> SAVE[(nabeh_reports<br/>QUEUED)]
    SAVE --> A202[202 Accepted<br/>statusUrl]
    SAVE --> WORKER[Report worker pool]
    WORKER --> CLAIM{CAS QUEUED &rarr; GENERATING}
    CLAIM -- lost --> STOP[Cancelled or deleted<br/>release slot]
    CLAIM -- won --> ORIGIN{Origin?}
    ORIGIN -- QUESTION --> PLAN[QueryMode.REPORT<br/>Stages 1-4 planning]
    ORIGIN -- SAVED / SCHEDULE --> DIRECT[Direct Execution<br/>Pre-validated SQL]
    PLAN --> STREAM[Stream rows<br/>STREAMING]
    DIRECT --> STREAM
    STREAM -- pre-stream SQLState 42 --> REPLAN[One re-plan with feedback] --> STREAM
    STREAM -- rows complete --> FINAL[FINALIZING<br/>commit sink]
    FINAL --> CASREADY{CAS GENERATING &rarr; READY}
    CASREADY -- won --> READY[READY + download]
    CASREADY -- lost --> ORPHAN[Delete committed object]
    STREAM -- cap / timeout / cancel / error --> FAIL[Abort sink<br/>FAILED or CANCELLED]
    READY --> TTL[TTL sweep]
    FAIL --> TTL
```

- **Admission**: Validates caller, question length, timezone, and format availability, runs the cheap DML intent guard, enforces the per-actor active-report cap (`max-active-per-actor`, default 3), acquires an admission slot, persists `QUEUED` (honoring `Idempotency-Key`), submits the task, and returns `202 Accepted`.
- **Worker Lifecycle**: CAS `QUEUED → GENERATING`, plan (or execute direct SQL), stream rows, commit sink (`FINALIZING`), then CAS `GENERATING → READY`. Progress stages: `PLANNING → VALIDATING → STREAMING → FINALIZING → DONE`.
- **Cooperative Cancellation**: CASes status to `CANCELLED`, signals `JdbcQueryCancellation`, and aborts the sink, leaving zero partial objects in storage.
- **Restart & Lease Recovery**: Active jobs refresh a `heartbeat_at` lease (`nabeh.report.heartbeat`, default `15s`). On startup and every heartbeat tick (when `nabeh.report.startup-fail-orphans=true`), `recoverStale` claims quiet `QUEUED`/`GENERATING` jobs whose heartbeat is older than `heartbeat-grace` (default `60s`), deletes partial objects, and re-queues them up to `recovery-attempts` (default `3`) before marking exhausted jobs `FAILED/WORKER_RESTARTED`. Startup also cleans stale `.part` files and runs an hourly TTL sweep.

### 3.3 Streaming Execution & Cursor Strategies

Each active report consumes one reader connection from `nabehDataSource` for the duration of the stream:

| Database | Cursor Strategy | Notes |
|---|---|---|
| PostgreSQL | `autoCommit=false`, positive `fetch-size`, forward-only | Server-side cursor. Closed and committed at end of stream. |
| MySQL | `setFetchSize(Integer.MIN_VALUE)` | Row-by-row streaming connection. |
| MariaDB | `setFetchSize(Integer.MIN_VALUE)` | Connector row-by-row mode. |
| H2 | Rejected | No server-side cursor support; reports fail with `DIALECT_NOT_SUPPORTED`. |

`JdbcRowStream` checks job deadlines and cancellation tokens between row iterations. Crossing the row cap triggers `ReportRowLimitExceededException` immediately.

### 3.4 Renderers & Storage Sinks

- **CSV (`CsvReportRenderer`)**: True end-to-end streaming with UTF-8 BOM, CRLF line endings, RFC 4180 quoting, nulls as empty fields, and binary data as `base64:`. **Formula Injection Defense**: type-aware escaping prefixes string cells starting with `=`, `+`, `-`, `@`, tab, or CR with a single quote (`'`), while leaving numeric negative numbers (`-42`) unescaped.
- **XLSX (`XlsxReportRenderer`)**: Heap-bounded disk-spooled export using Apache POI `SXSSFWorkbook` (100-row window, enforcing Excel's `1,048,575` data-row limit and stringifying integers beyond exact IEEE-754 precision `2^53`). Strings use `setCellValue(String)` (never `setCellFormula`), guaranteeing formula safety without quotes.
- **Storage Sinks**:
  - `LocalReportStorage`: Writes to `{local.path}/{sha256(tenant|actor)}/{reportId}.{ext}.part`, atomically moved upon `commit()`. Uncommitted sinks delete the part file on close.
  - `S3ReportStorage`: Direct `PutObject` for streams $< 5$ MiB; multi-part uploads with 5 MiB parts for larger streams. Aborts upload on failure or cancellation.

---

## 4. Saved Queries (Favorites) & Scheduled Reports

Saved queries provide named, durable SQL favorites that replay straight to a report without LLM invocation. Scheduled reports enable cron-driven automated report execution for these saved queries.

### 4.1 Concept & Direct Report Replay

A user asks a question once, inspects the generated SQL in the chat turn, and saves it as a favorite. Saved queries:
- **Execute against live data**: A saved query is not a data snapshot; every run queries the database with the current caller's permissions.
- **Bypass LLM Planning**: Running a saved query reuses the pre-validated SQL statement directly via `ReportGenerationService.admitSavedQuery`, avoiding LLM latency, cost, and potential prompt non-determinism.
- **Automatic Limit Stripping**: The save dialog provides an optional *Include all rows — remove LIMIT n* toggle that cleanly removes top-level preview limits (`stripTrailingLimit=true`).

### 4.2 Data Model & Persistence

The subsystem is enabled when `nabeh.report.enabled=true` and follows `nabeh.report.metadata.store`:
- **`InMemorySavedQueryRepository` / `InMemoryScheduleRepository`**: In-memory storage for development.
- **`JdbcSavedQueryRepository` / `JdbcScheduleRepository`**: Production persistence using `nabeh_saved_queries`, `nabeh_schedules`, and `nabeh_schedule_runs` tables (created via `nabeh.liquibase.enabled=true` or `classpath:db/sql/005-saved-queries.sql` & `007-schedules.sql`).
  - Unique constraint on `(tenant_id, actor_id, sql_hash)` for automatic exact-SQL deduplication.
  - Index on `(tenant_id, last_used_at, saved_query_id)` for cursor-based pagination (`instant|id`).
  - Run-tracking columns: `last_run_at`, `last_report_id`, `last_run_status`, `last_error_code`, `last_error_message`, and `last_run_by`.

### 4.3 AST Validation, Drift Detection & Column Redaction

- **Synchronous Admission Validation**: At save time and before execution, `DefaultSqlPlanner.validate(sql)` runs the AST-level `SqlGuard` against the live `SemanticModel`. A drifted query (e.g. table renamed in semantic model) fails immediately with `422 INVALID_SQL` and is marked with a **Needs attention** badge in the UI.
- **Non-Creator Column Redaction**: If the semantic model introduces new `denyColumns`, non-creators viewing the query receive `sql = null` and `sqlRedacted = true`. When run, rejections yield generic codes without leaking denied column tokens. The original creator always sees their own authored SQL.
- **Search Protection**: Search filtering (`q`) only operates over query names and creator names—never `sql_text`—preventing information disclosure through search probing.

### 4.4 Scheduled Reports Engine

Automated execution is driven by an in-process daemon ticker (`ScheduleService` and `ScheduleTicker`) running every `nabeh.report.schedule.tick` (default `1m`):
- **Schedule Configuration**: Each saved query supports up to `nabeh.report.schedule.max-per-query` (default `20`) named schedules, each with its own output format (`csv` or `xlsx`), IANA timezone (e.g. `Africa/Cairo`, `UTC`), and active toggle. Schedules are either `ScheduleKind.ONCE` (local wall time `yyyy-MM-dd'T'HH:mm[:ss]` in the schedule timezone) or `ScheduleKind.RECURRING` (presets `DAILY`, `WEEKDAYS`, `WEEKLY`, `MONTHLY` days 1–28, or a 5-field cron expression; 6-field expressions are rejected).
- **`ScheduleCompiler`**: Validates cron expressions and wall times, computes next fire instants using `CronExpression`, and enforces minimum intervals (`nabeh.report.schedule.min-interval`, default `1h`).
- **Concurrency & Skip-on-Overlap**: The ticker queries due schedules and claims rows using atomic compare-and-set updates on `next_fire_at` plus deterministic slot idempotency keys (`sched:<scheduleId>:<slot>`). If a previous report execution for the same schedule is still active (`QUEUED` or `GENERATING`), the due slot is skipped (`SKIPPED_OVERLAP`), preventing cascading database load. Other recorded slot outcomes in `nabeh_schedule_runs` include `ADMITTED`, `SKIPPED_CAP`, `SKIPPED_QUEUE`, `REJECTED`, and `INVALID_CRON`. Transient skips on `ONCE` schedules restore the slot so it can fire on a later tick.
- **Failure Defense & Auto-Pause**: Consecutive guard, schema, or unsupported-format failures increment `consecutive_failures`. `RECURRING` schedules pause automatically (`CONSECUTIVE_FAILURES`) when failures reach `nabeh.report.schedule.failure-pause-threshold` (default `5`); `ONCE` schedules pause on the first such failure.
- **Origin Tracking**: Reports spawned by schedules carry `ReportOrigin.SCHEDULE`.

---

## 5. Server-Side Authentication & Session Architecture

The runnable `nabeh-server` distribution provides a complete server-side authentication layer protecting all web, API, and MCP entry points. (The `nabeh-spring-boot-starter` remains authentication-agnostic, resolving caller identity from whatever `Authentication` the host configures).

```mermaid
flowchart TD
    subgraph Browser Clients
        U[Web Browser / Angular UI] -->|Form Login /nabeh/login| SEC1[NabehSecurityConfig]
        U -->|OIDC / OAuth2 Redirect| OIDC_IDP[Identity Provider<br/>Keycloak / Okta / Entra]
    end

    subgraph MCP Clients
        MCP_CLI[MCP Client<br/>Claude Desktop / Cursor / Python] -->|HTTP Basic Auth| SEC2[NabehSecurityConfig @Order 40]
    end

    SEC1 -->|Session Cookie JSESSIONID| SESS[Stateful Session Management<br/>Concurrent Session Control &bull; HttpOnly &bull; SameSite=Lax]
    SEC1 -->|XSRF-TOKEN Cookie| CSRF[CsrfCookieFilter + CookieCsrfTokenRepository]
    OIDC_IDP -->|OAuth2 Code Exchange| GRANTER[NabehOidcRoleGranter<br/>Map realm/client roles to ROLE_*]
    GRANTER --> SESS

    SEC2 -->|Stateless Basic| MCP_AUTH[McpToolAuthorizer<br/>NABEH_MCP_ASK &bull; NABEH_MCP_SCHEMA &bull; NABEH_MCP_SQL]

    SESS --> API_GATED[Web UI & REST API<br/>ROLE_NABEH_USER &bull; ROLE_NABEH_ADMIN]
    MCP_AUTH --> MCP_GATED[MCP Endpoint /mcp<br/>ROLE_NABEH_MCP &bull; ROLE_NABEH_ADMIN]
```

### 5.1 Dual-Tier Security Architecture

1. **Starter Layer**: Resolves caller context through `NabehCallerResolver`:
   - Inspects `SecurityContextHolder.getContext().getAuthentication()`.
   - In non-HTTP environments (in-process, unit tests, MCP STDIO), resolves to `CallerScope.HOST`.
   - If unauthenticated and `nabeh.security.allow-anonymous=true`, resolves to `CallerScope.ANONYMOUS`.
   - Otherwise throws `UnauthenticatedException` (HTTP 401 `UNAUTHENTICATED`).
2. **Server Distribution (`nabeh-server`)**:
   - `NabehSecurityConfig` establishes dedicated security filter chains for browser sessions and MCP clients.
   - Enforces role-based access control (`ROLE_NABEH_USER`, `ROLE_NABEH_ADMIN`, `ROLE_NABEH_MCP`).

### 5.2 Browser Authentication: Form Login & OIDC

- **Local Form Login**: Hosted at `/nabeh/login` (and `/nabeh/login-error`) with dark-mode styling matching the Angular UI; POST-only logout at `/nabeh/logout`. Configured via `nabeh.security.auth.local.users[]` with passwords encoded via Spring's `DelegatingPasswordEncoder` (`{bcrypt}`, `{argon2}`, etc.).
- **Enterprise OIDC / OAuth2 Login**: Enabled via `nabeh.security.auth.oidc.enabled=true`. Directs through authorization code flow. `NabehOidcRoleGranter` maps ID-token claims (e.g. `realm_access.roles`) to Spring authorities.
- **Zero Token Leakage**: The browser never receives an access token, ID token, or raw principal. Only standard `JSESSIONID` and `XSRF-TOKEN` cookies are issued.
- **Identity Introspection & Login Locale**: `GET /nabeh/api/me` returns caller display name, granted authorities, and optional `preferredLocale` (from `ServerCallerLocaleResolver` reading validated OIDC `locale` claims) without exposing sensitive attributes. `LoginLocaleInterceptor` resolves `/nabeh/login` and `/nabeh/login-error` locale from `?lang=`, cookie `nabeh-locale`, `Accept-Language`, or default, persisting `nabeh-locale` only on an explicit `?lang=` choice.

### 5.3 Session & CSRF Governance

- **Session Controls**: Cookies set `HttpOnly=true`, `SameSite=Lax`, and `Secure=true` in production (`nabeh.session.store=jdbc` stores `HttpSession` in `nabehPersistenceDataSource` via `NabehJdbcSessionConfig`, and `nabeh.session.store=redis` stores it in Redis under `nabeh:session` via `NabehRedisSessionConfig` for multi-replica deployments). Concurrent session control limits simultaneous logins (`maximumSessions=10`, `maxSessionsPreventsLogin=false`), coordinated via `HttpSessionEventPublisher`.
- **SPA CSRF Token Synchronization**:
  - Uses `CookieCsrfTokenRepository.withHttpOnlyFalse()` with `CsrfTokenRequestAttributeHandler` to ensure the Angular app can read the raw cookie and echo it in the `X-XSRF-TOKEN` header.
  - Includes a custom `CsrfCookieFilter` (`OncePerRequestFilter`) after authentication that forces deferred CSRF tokens to resolve, guaranteeing that static page reloads after session rotation always receive fresh tokens.

---

## 6. Model Context Protocol (MCP) Architecture

Nabeh implements an agent-grade Model Context Protocol server (`nabeh-mcp`), allowing external AI agents (such as Claude Desktop, Cursor, or autonomous agent frameworks) to interact directly with the database through Nabeh's secure pipeline.

### 6.1 Transports

1. **STDIO Transport**: For local agents running Nabeh as a subprocess. Operates as `CallerScope.HOST`.
2. **Streamable HTTP Transport**: Hosted at `/mcp` (configured via Spring AI `spring.ai.mcp.server.streamable-http.mcp-endpoint`). Uses a stateless HTTP Basic security chain (`@Order(40)`) requiring `NABEH_MCP`, `NABEH_USER`, or `NABEH_ADMIN`. Does not redirect to form login or require CSRF tokens.

### 6.2 Agent Tool Surface

All tools declare MCP tool annotations (`readOnlyHint`, `destructiveHint`, `idempotentHint`, `openWorldHint`) and generate typed JSON output schemas:

1. **`ask` (Lean Text-to-SQL & Zero-LLM Cursor Pagination)**:
   - Accepts mutually exclusive `question` or `cursor` (`nextCursor` / `prevCursor`), plus `timezone`, `conversationId`, `maxRows`, and `synthesizeAnswer`.
   - By default (`synthesizeAnswer=false` in MCP), omits Stage 6 natural language synthesis, returning `sql`, `explanation`, `columns`, `rows`, `rowCount`, `totalRowCount`, `truncated`, `offset`, `limit`, `hasMore`, `nextCursor`, `prevCursor`, and `continuationHint`. Passing `cursor` fetches the target slice deterministically via `NabehService.fetchPage` with zero LLM calls (working both with and without `conversationId`), preserves the active page stride on `maxResultBytes` truncation (guarding against `shown == 0` loops and syncing stateful offsets via `syncServedRows`), and enforces an atomic per-cursor consecutive-page budget (`nabeh.mcp.pagination.max-consecutive-pages`, default `5`).
2. **`get-schema`**:
   - Returns the complete sanitized schema (`SanitizedSchemaResponse`): catalog, dialect, tables, column types, descriptions, sample values, semantic joins, verified queries, and business terms.
   - Accepts an optional comma-separated `tables` filter to retrieve specific table subsets.
3. **`search-schema`**:
   - Accepts required `query` and optional `topK` (capped at `nabeh.mcp.schema.search.max-results`, default `10`). Runs `SchemaLinker` in `ALWAYS` mode (hybrid vector/keyword search, with keyword fallback) over tables, columns, business terms, and verified queries.
4. **`explain-schema`**:
   - Accepts an optional `table` parameter. When omitted, returns a compact catalog overview; when provided, returns the table's description, synonyms, columns, and joins (throwing `UNKNOWN_TABLE` with closest-name suggestions if not found).
5. **`run-sql` (Guarded Direct SQL Execution)**:
   - Accepts required `sql` and optional `dryRun` and `maxRows`. Allows agents to execute caller-authored SQL queries.
   - Passes SQL through the exact same security barriers as generated queries: `SqlGuard` AST validation, `ExplainPlanAnalyzer` pre-flight plan inspection, read-only pool execution, and statement timeouts.
   - **Fail-Closed Limit Policy (`LimitPolicy.REJECT`)**: Unlike conversational insight (which clamps or injects `LIMIT`), `run-sql` never silently truncates rows. If a query would exceed the configured budget (`nabeh.run-sql.max-rows`), it rejects execution with `TOO_MANY_ROWS` and an actionable hint directing the agent to add a filter or limit.
   - **Cap Probe**: `nabeh.run-sql.count-check=auto` executes a server-side `LIMIT cap+1` probe to detect overflow in a single round-trip.

### 6.3 Governance, Safety & Error Contracts

- **Per-Tool RBAC (`McpToolAuthorizer`)**: When `nabeh.mcp.security.enabled=true`, `SpringSecurityMcpToolAuthorizer` requires specific authorities: `NABEH_MCP_ASK`, `NABEH_MCP_SCHEMA`, and `NABEH_MCP_SQL` (accepting either the exact authority or its `ROLE_*`-prefixed form).
- **Token-Bucket & Concurrency Rate Limiting (`McpRateLimiter`)**: Per-caller token bucket (`requests-per-minute`, default `60`) and atomic concurrent in-flight cap (`concurrent-per-caller`, default `2`).
- **Structured Audit Logging (`McpAudit`)**: Emits structured JSON audit events to SLF4J logger/marker `NABEH_MCP_AUDIT` and publishes `McpAudit.AuditRecord` application events capturing caller actor, tenant, tool, outcome, execution duration, row count, bytes, and SHA-256 hashes (`sqlHash`, `questionHash`; raw SQL/question are opt-in).
- **Client Disconnect Cancellation (`McpRequestCancellation`)**: Streamable HTTP aborts automatically propagate to `QueryCancellation`, terminating long-running JDBC queries upon client disconnect.
- **Structured Error Envelopes (`McpErrorMapper`)**: All exceptions map to a machine-readable JSON error envelope in the tool error string:
  ```json
  {
    "code": "TOO_MANY_ROWS",
    "message": "Query would return more than 1000 rows",
    "retryable": false,
    "details": { "maxRows": 1000 },
    "hint": "Add a WHERE clause, aggregate the data, or add LIMIT 1000 (or less), then call the tool again."
  }
  ```
- **Retryability Classification**: `run-sql` execution errors derive `retryable` directly from the standard JDBC hierarchy (`SQLTransientException`, `SQLRecoverableException`), providing database-portable retry decisions without fragile vendor SQLState tables.

---

## 7. Web & REST API Architecture

Nabeh exposes programmatic REST/SSE endpoints and a modern embedded Angular single-page application:

### 7.1 Endpoints Inventory

Base path: `${nabeh.web.path}` (default `/nabeh`)

| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/api/ask` | Synchronous insight query returning `QueryResult` (including `pagination`). Routes pure bilingual continuations through `ContinuationService` with 0 LLM calls. Supports `synthesizeAnswer` and `useCache` flags. |
| `POST` | `/api/ask/page` | Deterministic cursor pagination (`PageHttpRequest`: `cursor`, `pageSize`, `synthesizeAnswer`) returning `QueryResult` without appending a chat history message; records `AskAudit`. |
| `POST` | `/api/ask/stream` | Server-Sent Events (SSE) streaming live stage events (`INTERPRET`, `PLAN`, `GENERATE`, `VALIDATE`, `EXPLAIN`, `EXECUTE`, `ANSWER`). Supports statement cancellation on disconnect and deterministic continuation turns. |
| `GET` | `/api/schema` | Sanitized catalog and table definitions (sensitive `denyColumns` completely scrubbed). |
| `POST` | `/api/feedback` | Records user satisfaction rating (`POSITIVE` / `NEGATIVE`) and optional comments for the active caller. Negative feedback also evicts matching SQL from the caller's query cache. |
| `DELETE`| `/api/memory/{conversationId}` | Clears conversation memory for the specified session ID scoped to the authenticated caller. |
| `GET` | `/api/chats/capabilities` | Chat history availability and conversation memory status (registered when `nabeh.chat-history.enabled=true`). |
| `GET` | `/api/chats` | Cursor-paginated caller chat list with optional `q` search (`nabeh.chat-history.enabled=true`). |
| `GET` | `/api/chats/{conversationId}` | Stored chat header and message transcript (`nabeh.chat-history.enabled=true`). |
| `PATCH` | `/api/chats/{conversationId}` | Renames or pins/unpins a chat (`nabeh.chat-history.enabled=true`). |
| `POST` | `/api/chats/{conversationId}/continue` | Re-seeds `NabehConversationMemory` from stored transcript turns (`nabeh.chat-history.enabled=true`). |
| `POST` | `/api/chats/{conversationId}/clear-context` | Marks context cleared for subsequent questions without deleting the stored transcript (`nabeh.chat-history.enabled=true`). |
| `DELETE`| `/api/chats/{conversationId}` | Deletes a chat and records a tombstone (`nabeh.chat-history.enabled=true`). |
| `GET` | `/api/reports/capabilities` | Report capabilities, available formats (CSV, XLSX), limits, and caller permission. |
| `POST` | `/api/reports` | Asynchronous report admission (`question` or zero-LLM `cursor`); returns `202 Accepted` or `200 OK` (idempotent replay). |
| `GET` | `/api/reports` | Cursor-paginated report history for current tenant and actor. |
| `GET` | `/api/reports/{reportId}` | Report status, progress stage, row/byte counts, and EXPLAIN estimate. |
| `GET` | `/api/reports/{reportId}/download` | Streams completed report artifact or redirects to presigned S3 download URL. |
| `POST` | `/api/reports/{id}/cancel` | Cooperative cancellation of running report; returns `204 No Content`. |
| `DELETE`| `/api/reports/{id}` | Deletes stored report file and marks metadata `DELETED`; returns `204 No Content`. |
| `GET` | `/api/saved-queries/capabilities` | Saved query capabilities, creator permissions, scheduling flag, and formats. |
| `GET` | `/api/saved-queries` | List saved query favorites with cursor pagination, search query (`q`), and optional `id` lookup. |
| `POST` | `/api/saved-queries` | Save SQL favorite with deduplication; accepts `name`, `sql`, `stripTrailingLimit`. |
| `GET` | `/api/saved-queries/{id}` | Retrieve single saved query favorite (applies column redaction for non-creators). |
| `PATCH` | `/api/saved-queries/{id}` | Edit favorite name, SQL, format, or `stripTrailingLimit` (creator only). |
| `DELETE`| `/api/saved-queries/{id}` | Delete favorite (creator only; idempotent). |
| `POST` | `/api/saved-queries/{id}/run` | Run saved query directly to report queue without LLM call; returns report `StatusResponse`. |
| `GET` | `/api/schedules` | List schedules across saved queries with `q`, `savedQueryId`, `page`, `size`/`limit`, and `cursor`. |
| `POST` | `/api/saved-queries/{id}/schedules` | Create a named `ONCE` or `RECURRING` schedule on a saved query (creator only). |
| `PATCH` | `/api/schedules/{scheduleId}` | Edit schedule name, format, kind/cron/`runAt`, timezone, or enabled state (creator only). |
| `DELETE`| `/api/schedules/{scheduleId}` | Delete a schedule (creator only). |
| `POST` | `/api/schedules/{scheduleId}/run` | Trigger an immediate manual run for a schedule; returns report `StatusResponse`. |
| `GET` | `/api/schedules/{scheduleId}/runs` | Retrieve paginated execution run history for a schedule. |
| `POST` | `/api/saved-queries/schedule/preview` | Previews resolved schedule summary and next fire instant for a candidate configuration. |
| `GET` | `/api/i18n/locales` | Enabled locale registry (`defaultLocale`, `tag`, `englishName`, `nativeName`, `direction`, `formatLocale`) with `ETag` and `Cache-Control: private`. |
| `GET` | `/api/i18n/messages/{tag}` | Pre-computed merged ICU JSON catalog for an enabled locale with `ETag` and `304 Not Modified` support (`404` for unknown or disabled tags). |
| `GET` | `/api/me` | Session identity endpoint returning display name, authorities, and optional `preferredLocale` (`nabeh-server`). |
| `GET` | `/login` | Dark-themed server form login page (`nabeh-server`). |
| `GET` | `/login-error` | Login view rendered with authentication failure state (`nabeh-server`). |
| `POST` | `/logout` | CSRF-protected logout endpoint invalidating the HTTP session (`nabeh-server`). |
| `GET` | `/` | Serves the embedded Angular 20 SPA. |

Root-mounted MCP endpoint (outside `${nabeh.web.path}`):
- `POST /mcp` — Streamable HTTP endpoint for Model Context Protocol agents (`nabeh-server` / hosts with `nabeh-mcp` + WebMVC transport; protected by stateless HTTP Basic Auth in `nabeh-server`).

> [!NOTE]
> Public HTTP `GET /feedback` is removed to prevent unauthorized exposure of user queries and feedback. Operators and administrative tools can inspect feedback by injecting the `NabehFeedbackRepository` bean. Report, saved query, and schedule endpoints are present only when `nabeh.report.enabled=true`; chat history endpoints are present only when `nabeh.chat-history.enabled=true`. Cross-owner access returns `404 Not Found`.

### 7.2 Embedded Modern Web UI

The chat interface is a standalone **Angular 20** single-page application built with the **PrimeNG 20** component library (Aura theme preset). It is compiled at build time by `frontend-maven-plugin` and served statically from `META-INF/resources/nabeh/`.

#### Frontend Stack

| Technology | Version | Role |
|---|---|---|
| Angular | 20.1.x (standalone components) | Application framework, reactive signals, SSE stream consumption |
| Transloco + messageformat | 8.4.x | Runtime ICU catalog loading from `/api/i18n/*`, plurals, live locale switching |
| PrimeNG | 20.4.x | UI component library (buttons, tables, charts, drawers, dialogs, tags, spinners) |
| Chart.js | 4.4.x | Lazy-loaded charting engine paired with PrimeNG `p-chart` inside `@defer` `ResultChartComponent` |
| `@primeuix/themes` / Aura | 3.0.x | CSS custom property design token theming |
| PrimeIcons | 8.0.x | Icon library |
| SCSS | — | Modern scoped styling with CSS Grid and flexbox layouts |
| Node.js | 22.14.0 | Managed build toolchain |

#### Angular Project Structure

```
nabeh-spring-boot-starter/src/main/webapp/
├── src/
│   ├── app/
│   │   ├── app.ts                            # Root AppComponent (rail, context panel, main workspace)
│   │   ├── app.html                          # Shell: rail + collapsible context panel + signal-switched views
│   │   ├── app.scss                          # Application layout & responsive shell styles
│   │   ├── app.routes.ts                     # Route definitions (view switching managed via LayoutService)
│   │   ├── app.config.ts                     # provideAnimationsAsync, provideHttpClient, providePrimeNG, auth init
│   │   ├── nabeh-theme.ts                    # PrimeNG Aura theme preset customization
│   │   ├── core/
│   │   │   ├── models/
│   │   │   │   ├── nabeh.models.ts           # QueryResult, ChatMessage, ChatSummary, stage/status models
│   │   │   │   ├── report.models.ts          # Report capabilities, status, list, format types
│   │   │   │   └── saved-query.models.ts     # Saved query, schedule item/preview/runs models
│   │   │   ├── services/
│   │   │   │   ├── api.service.ts            # Base URL resolution from window.location
│   │   │   │   ├── auth.service.ts           # Identity /api/me check, currentUser signal, logout
│   │   │   │   ├── chat.service.ts           # SSE streaming via fetch + ReadableStream; chat history & signals
│   │   │   │   ├── schema.service.ts         # HTTP GET /api/schema; reactive filter via signals
│   │   │   │   ├── report.service.ts         # Capabilities, create/list/poll/cancel/delete/download
│   │   │   │   ├── saved-query.service.ts    # Saved query CRUD, direct run
│   │   │   │   ├── schedule.service.ts       # Schedule CRUD, manual run, preview, run history
│   │   │   │   ├── layout.service.ts         # Active view, locale switching (`nabeh-locale` cookie), nu-latn formatters, PrimeNG translations
│   │   │   │   ├── i18n-loader.service.ts    # Transloco HTTP loader backed by `/api/i18n/messages/{tag}`
│   │   │   │   ├── page-summary.ts           # Deterministic page-summary key predicate shared via `page-summary-cases.json`
│   │   │   │   ├── theme.service.ts          # Light/dark toggle; localStorage + data-bs-theme attribute
│   │   │   │   ├── csrf.service.ts           # Reads XSRF-TOKEN cookie or <meta name="_csrf">
│   │   │   │   └── csv-export.service.ts     # UTF-8 CSV with BOM download for the insight sample
│   │   │   ├── charts/
│   │   │   │   ├── chart.models.ts           # ChartSpec, ChartType, notice, and handle types
│   │   │   │   ├── column-classifier.ts      # Schema-agnostic role, unit, and temporal classifier
│   │   │   │   ├── chart-inferrer.ts         # Deterministic R1–R5 inference engine (zero LLM)
│   │   │   │   ├── chart-config-builder.ts   # Chart.js config, RTL mirroring, nu-latn formatters, DOM CSS-var resolver
│   │   │   │   └── chart-export.service.ts   # Solid-background 2× DPR PNG canvas export
│   │   │   └── interceptors/
│   │   │       └── csrf.interceptor.ts       # Functional HTTP interceptor for mutating requests
│   │   ├── shared/
│   │   │   ├── directives/
│   │   │   │   └── arabic.directive.ts       # [arabicDir] directive + isArabic() helper
│   │   │   └── utils/
│   │   │       ├── date-range.ts             # Preset cutoffs and local datetime ISO conversion
│   │   │       ├── popover-dialog.ts         # Progressive enhancement helpers for Popover API & <dialog>
│   │   │       └── sql-highlight.ts          # Shared SQL syntax tokenizer
│   │   ├── pages/
│   │   │   ├── catalog/                      # Interactive schema catalog explorer view
│   │   │   ├── reports/                      # Full Reports workspace: KPI strip, spotlight, filters, inspector
│   │   │   ├── saved-queries/                # Full Saved Queries workbench & gallery view
│   │   │   ├── schedules/                    # Full schedules list, controls, and run history view
│   │   │   ├── setup/                        # Integration & configuration status view
│   │   │   ├── activity/                     # Standalone activity view definition (not mounted in shell)
│   │   │   └── health/                       # Standalone health view definition (not mounted in shell)
│   │   └── components/
│   │       ├── rail/                         # Left primary navigation rail (Ask, Catalog, Saved, Scheduled, Reports, Setup)
│   │       ├── navbar/                       # Top bar: sidebar toggle, catalog chip, title, Clear context, ⌘K Search, Account menu
│   │       ├── sidebar/                      # Chat history list & schema quick-ask chips in Ask panel
│   │       ├── chat-messages/                # Scrollable message list; auto-scroll via ViewChild + effect()
│   │       ├── user-message/                 # Right-aligned RTL-aware user bubble
│   │       ├── assistant-message/            # Turn display: Chart/Table/SQL/Trace tabs, PNG/CSV export menu, inline Load next pagination, follow-up chips, timings
│   │       ├── result-chart/                 # Lazy-loaded (@defer) PrimeNG p-chart wrapper with type/metric/dimension controls & notices
│   │       ├── sql-card/                     # Dark code block, rootSql/pageSql toggle, clipboard copy, thumbs feedback, Save Query modal
│   │       ├── data-table/                   # p-table scrollable + CDK virtual scroll (>200 rows), memoized sort, startOffset #, CSV sample export
│   │       ├── chat-input/                   # Auto-resize textarea, Enter-to-send, p-button send
│   │       ├── command-palette/              # ⌘K / Ctrl+K quick navigation and search modal
│   │       ├── schedule-dialog/              # Schedule creation/edit modal (Once, Daily, Weekdays, Weekly, Monthly, Cron)
│   │       ├── schedule-report-dialog/       # Quick report scheduling dialog
│   │       ├── schedule-runs-dialog/         # Execution history table modal for a schedule
│   │       ├── pipeline-status/              # p-progressspinner + stage badge (only while streaming)
│   │       └── icon/                         # Inline SVG icon helper component
│   ├── index.html                            # base href="/nabeh/", Google Fonts (Inter, Cairo, JetBrains Mono)
│   ├── main.ts                               # bootstrapApplication(AppComponent, appConfig)
│   └── styles.scss                           # Global CSS: custom properties, host element sizing, dark mode
├── angular.json                              # Build configuration
├── package.json                              # npm scripts and build pipeline
├── copy-dist.js                              # Copies dist/nabeh-ui/browser/ → META-INF/resources/nabeh/
└── .npmrc                                    # legacy-peer-deps=true
```

#### Layout Architecture

The root shell uses a fixed left navigation rail (`<nabeh-rail>`), a collapsible context panel (`<aside class="context-panel">`), and a **CSS Grid** main workspace (`.chat-main-area`) keeping `<nabeh-navbar>` and `<nabeh-chat-input>` pinned while messages scroll:

```
nabeh-root
└── .nabeh-shell
    ├── nabeh-rail              [Ask | Catalog | Saved | Scheduled | Reports | Setup]
    ├── aside.context-panel     [Ask sidebar]
    └── main.chat-main-area     (display:grid)
        ├── nabeh-navbar        [panel toggle, catalog/dialect chip, title, Clear context, ⌘K Search, Account menu]
        └── [view switcher]
            ├── chat            → nabeh-chat-messages + nabeh-pipeline-status + nabeh-chat-input
            ├── catalog         → app-catalog
            ├── saved           → nabeh-saved-queries-page
            ├── scheduled       → nabeh-schedules-page
            ├── reports         → nabeh-reports-page
            └── setup           → app-setup
```

#### Key Frontend Capabilities

- **Auth Integration**: Account menu in the top bar displays the active user display name and authorities (`ADMIN`, `USER`) plus theme toggle and logout. On session expiry or 401 response, `ChatService` and `AuthService` redirect seamlessly to `/nabeh/login`.
- **Saved Queries, Schedules & Reports Workspaces**: Rail **Saved** opens the full Saved Queries Workbench/Gallery view with multi-faceted filtering, sorting, syntax-highlighted SQL inspection, direct **Run** report export, and creator actions (**Edit**, **Schedule**, **Delete**). Rail **Scheduled** opens the dedicated Schedules page with pause/resume, manual run-now, and execution-history inspection. Rail **Reports** opens the Reports workspace with KPI summary strip, live active jobs spotlight, filters, and slide-over export inspector.
- **Visual Schedule Dialog**: Allows creators to configure `Once` (date/time) or recurring schedules using presets (`Daily`, `Weekdays`, `Weekly`, `Monthly`) or custom 5-field cron expressions, accompanied by IANA timezone selection and a real-time next-fire preview.
- **SQL Card Save Action**: Every generated SQL card features a **Save Query** button that opens a prefilled modal with an *Include all rows — remove LIMIT n* toggle.
- **SSE Streaming**: Uses `fetch + ReadableStream` (supporting POST payload) to stream individual pipeline stages (`INTERPRET → PLAN → GENERATE → VALIDATE → EXPLAIN → EXECUTE → ANSWER`) with live status feedback.
- **Multilingual UI & RTL**: Loads enabled locales and ICU message catalogs from `/api/i18n/*` via Transloco + `@jsverse/transloco-messageformat`, persists `nabeh-locale` only on explicit selection (after `/api/me` settles), keeps SQL blocks `direction: ltr`, formats numbers/dates with Latin digits (`nu-latn`), and applies `dir="rtl"` with logical CSS and Cairo typography for RTL locales.
- **Deterministic Inline Result Charts**: Pure TypeScript inference (`core/charts/`) turns tabular results into `Bar`, `Horizontal`, `Stacked`, `Line`, `Area`, `Donut`, or `Scatter` charts with **zero extra LLM calls** using result shape, JDBC types, runtime values, and outer SQL aggregation (`SchemaService.schema()` `pk`/`unit` metadata is strictly optional enrichment). High-confidence aggregations auto-open the **Chart** tab while scalars, raw row listings, and partial paginated slices default to **Table** (with explicit partial-slice and category-cap notices when viewed as a chart). The `ResultChartComponent` (`p-chart` + `chart.js`) loads lazily inside Angular `@defer (when tab() === 'chart')`, resolves Light/Dark `--nb-chart-*` CSS tokens into Canvas-safe colors, mirrors axes/legends in RTL locales while keeping temporal charts chronological and digits Latin (`nu-latn`), and works on reopened chat-history previews.
- **Inline Result Pagination & Dynamic Follow-Up Chips**: Live result tables display an inline **Load next N** action (`POST /api/ask/page`) that appends rows into a PrimeNG 20 + CDK virtual-scrolled viewport (`> 200` rows) with offset-aware `#` row numbering, dynamic bilingual follow-up chips beneath the latest message, expired-cursor retry recovery (`410 CURSOR_EXPIRED`), and stored-preview protection on reopened chat-history cards (`fromHistory`). Save Query, Schedule, Feedback, and Export actions always bind to `rootSql` and `rootQuestion` (never `OFFSET` SQL or `"more"`).
- **Sample Export vs Full Report**: Result cards offer client-side **Visible rows (CSV)** and solid-background **Chart image (PNG)** downloads (available even when server-side reports are disabled), while **Export this result set** / **Run full report** triggers durable, asynchronous server-side report generation (passing `pagination.reportCursor` from Turn 1 onward for zero-LLM full-data streaming when reports are enabled on PostgreSQL/MySQL/MariaDB).
