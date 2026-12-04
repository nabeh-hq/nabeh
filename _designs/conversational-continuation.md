# Conversational continuation and result pagination

| | |
|---|---|
| **Status** | Implemented |
| **Version** | 0.4 |
| **Date** | 2026-11-26 |
| **Audience** | Implementers of `nabeh-api`, `nabeh-core`, `nabeh-spring-boot-starter`, `nabeh-mcp`, and the Angular studio |
| **Supersedes** | — |
| **Does not supersede** | Conversation memory ([`docs/caching-and-memory.md`](../docs/caching-and-memory.md)), chat history ([`chat-history.md`](chat-history.md)), shared SQL cache ([`shared-sql-cache.md`](shared-sql-cache.md)), DML intent guard ([`dml-intent-guard.md`](dml-intent-guard.md)), report generation ([`report-generation.md`](report-generation.md)), `SqlGuard`, `CallerScope` |

### Revision History

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-11-25 | Initial design. Bilingual continuation intent router (English & Arabic), deterministic AST SQL paginator, caller-scoped opaque cursor store, cache-poisoning prevention, anti-eviction memory preservation, MCP cursor contract, and inline Angular studio pagination UX. |
| 0.2 | 2026-11-25 | Review fixes across all layers: keep `AskRequest.question` `@NonNull` and add `PageRequest` + `NabehService.fetchPage(...)`; allow `@Nullable conversationId` on `PaginationCursorRecord` for stateless MCP/REST callers; apply `LIMIT (N+1)` non-materialized sentinel probing on Turn 1 as well as Page 2+; consolidate all `Limit`/`Fetch`/`Offset`/`Top` AST rewriting into `SqlLimits` (fixing `SetOperationList` and MySQL `OFFSET`-without-`LIMIT`); move `SqlOrderStabilizer` inside `DefaultSqlPlanner` before `EXPLAIN` (restricted to single-table `PlainSelect`s); add `SemanticModel`-aware schema disqualifier and tighten lexicon grammar; replace cluster-fragile ephemeral HMAC secrets with stateless 128-bit capability cursor tokens (`v1`); remove `semanticFingerprint` contradiction in favor of live `SqlGuard` (`422`); add atomic Redis Hash (`HINCRBY`) and JDBC updates, `${text.medium.type}` columns, cursor TTL sweeper, Liquibase `continuation-jdbc` context, and `nabeh_chat_message` migration (`is_continuation`, `pagination_json`); add zero-LLM cursor-based Report admission gated on `report.enabled && dialect != H2`; guard MCP byte-cap `shown == 0` loops; preserve `baseSql`/`rootQuestion` on UI Save/Schedule/Export, use CDK virtual scroll, handle reopened 20-row history previews cleanly, and introduce `ContinuationService` + `DefaultNabehService.Builder` + Java 25 sealed outcomes. |
| 0.3 | 2026-11-25 | Second-pass review fixes: overwrite active conversation cursor on every successful stateful non-continuation ask (even when `hasMore=false`, recording `scalarAggregate`) to prevent stale Turn 1 bleed-through; replace `PageInfo.baseSql` with `rootSql` + `explicitRowLimit` so `"Top N"` Save/Schedule preserves `LIMIT N`, thumbs-down evicts `NabehQueryCache`, and `admitFromCursor` respects explicit top-N limits; populate `reportCursor` starting on Turn 1 whenever reports are enabled & non-H2; add `ChatHistoryStore.latestInContextTurn` (JDBC & In-Memory) + `StoredTurn` fields so reopening a chat restores the latest page offset instead of Turn 1; align §6.3 EBNF 1-to-1 with YAML keys (`polite-tails`, `PAGE_NOUN \| RESULT_NOUN`) and restrict `schemaEntityTokens` to whole tokens excluding core navigation words; preserve `pageInfo.limit()` stride on MCP byte-capping and sync `shown` rows on stateful MCP calls; specify PrimeNG 20 `[scrollable]`/`[scrollHeight]`/`[virtualScrollItemSize]`, memoized `numericColumns`/`sortedRows`, and `startOffset` for `#` row numbers; validate `displaySql` before deriving `(long) targetLimit + 1L` `probeSql`; wire `NabehChatController.clearMemory`; emit `continuation=false` on normal OTel spans and skip `nabeh.asks` increments on zero-DB `BoundaryNotice` turns. |
| 0.4 | 2026-11-26 | Implemented across `nabeh-api`, `nabeh-core`, `nabeh-spring-boot-starter`, `nabeh-mcp`, and Angular studio UI, incorporating all final review guardrails (`next_n_cmd` requiring at least one `NEXT_KEYWORD`, `NabehReportControllerAdvice` cursor/budget exception mappings, and full `StoredCursorSnapshot` persistence in `nabeh_chat_message.pagination_json` for lossless `continueChat` cursor restoration), H2 unbounded primary-key scan detection in `DefaultExplainPlanAnalyzer`, and full automated test coverage. |

---

## 1. Summary

When an interactive insight query hits its row limit (`nabeh.query.default-limit`, default `100`, or an explicit top-N like `"Top 10 customers"`), Nabeh detects truncation via `count-on-truncate` and reports `QueryResult.totalRowCount` (e.g., `Showing 100 of 487 rows`). Today, however, typing **"continue"**, **"more"**, **"next 50"**, **"المزيد"**, **"كمل"**, or **"باقي النتائج"** sends that elliptical utterance straight through the full Text-to-SQL pipeline — triggering L1/L2 cache collisions across unrelated queries, burning embedding and LLM round-trips, risking filter mutation or offset hallucination, and evicting the original question from the 5-turn conversation memory window.

This design adds **conversational continuation and result pagination** across every Nabeh surface (Chat REST/SSE, Angular Studio, Report handoff, and MCP agent tools), adopting the industry-standard three-tier architecture used across modern AI assistants (Claude, ChatGPT, Gemini) and enterprise conversational BI platforms:

1. **Tier 1 — Deterministic Continuation Fast-Path (0 LLM calls, ~20–80 ms):** Pure continuation utterances (`continue`, `more`, `next`, `next 50`, `previous`, `page 3`, `show all`, `المزيد`, `كمل`, `أكمل`, `التالي`, `الـ 50 التالية`, `السابق`, `الصفحة 3`, `باقي النتائج`, `عرض الكل`, …) and explicit `PageRequest` cursor fetches bypass L1/L2 query caching, schema linking, and LLM SQL generation. A dedicated `ContinuationService` rewrites the active query's pagination window deterministically via JSqlParser 5.4 AST, re-validates through `SqlGuard` (live `SemanticModel`) and `EXPLAIN`, executes on the read-only pool with `LIMIT (pageSize + 1)` non-materialized sentinel probing, and returns a deterministic bilingual summary plus opaque `nextCursor` / `prevCursor` capability tokens.
2. **Tier 2 — Analytical & Qualified Follow-Up Pass-Through:** Utterances that modify intent, filters, projections, or name schema entities (`"more details about Cairo"`, `"more than 50 orders"`, `"show all items"`, `"show more columns"`, `"المزيد من التفاصيل"`, `"أكثر من 100 طلب"`) are cleanly rejected by a **schema-aware zero-residual-token grammar** and routed to the existing Text-to-SQL LLM planner with an unpolluted `NabehConversationMemory`.
3. **Tier 3 — Zero-LLM Streaming Report Export Handoff:** When reports are enabled and supported by the target dialect (PostgreSQL, MySQL, MariaDB — not H2), requests exceeding the interactive pagination ceiling (`nabeh.continuation.max-offset`, default `10,000` rows) or `"show all"` on large datasets recommend and expose one-click cursor-based handoff to Nabeh's streaming Report subsystem (`POST /api/reports` with `cursor`, streaming `baseSql` directly with 0 LLM calls, up to 500,000 rows in CSV/XLSX).

```mermaid
flowchart TD
    REQ["Incoming Request<br/>(Chat /api/ask · /api/ask/stream · /api/ask/page · MCP ask)"] --> ROUTE{"Explicit PageRequest cursor<br/>OR Pure Continuation Intent?<br/>(Schema-Aware Zero-Residual Grammar)"}

    ROUTE -->|"No (Normal or Qualified Follow-up)"| PLAN["Stage 0b: L1/L2 Cache + Stage 0.5: DML Guard +<br/>Stages 1-4: Plan, SqlGuard, SqlOrderStabilizer, EXPLAIN"]
    PLAN --> EXEC1["Stage 5: Execute with LIMIT (N+1) Sentinel Probe<br/>+ Optional COUNT(*) only when hasMore=true"]
    EXEC1 --> SAVE_CUR["Save PaginationCursorRecord<br/>(rootSql, baseSql, rootQuestion, scalarAggregate, hasMore)<br/>(always active for stateful chats; on hasMore/report for stateless)"] --> RESP["QueryResult + PageInfo<br/>(hasMore, nextCursor, prevCursor, rootQuestion, rootSql, reportCursor)"]

    ROUTE -->|"Yes (Pure Continuation / Cursor)"| BYPASS["ContinuationService Fast-Path<br/>Bypass L1/L2 Cache, Schema Linking & LLM SQL Gen"]
    BYPASS --> STATE["Resolve PaginationCursorRecord<br/>(CallerScope + active conversationId OR cursorId)"]

    STATE -->|"No active query / Invalid or Expired cursor"| R_BOUND["BoundaryNotice (chat: 200 bilingual notice)<br/>or InvalidCursorException (400) / CursorExpiredException (410)"]
    STATE -->|"Already exhausted"| R_DONE["Deterministic Bilingual Exhausted Notice<br/>(0 DB / 0 LLM)"]
    STATE -->|"Ceiling / MCP budget hit"| R_CAP["Bounded Result / Ceiling Notice<br/>+ Zero-LLM Report Handoff (if enabled & non-H2)"]
    STATE -->|"Valid next/prev/page"| AST["SqlLimits / SqlPaginator (JSqlParser AST)<br/>Rewrite LIMIT (N+1) OFFSET M"]

    AST --> GUARD["SqlGuard.validate (live SemanticModel)<br/>+ ExplainPlanAnalyzer"]
    GUARD --> EXEC2["ReadOnlyQueryExecutor (JDBC)<br/>Check (N+1)th row via rs.next() without materializing"]
    EXEC2 --> SYNTH["Deterministic Bilingual Summary<br/>(0 LLM calls; preserves language)"]
    SYNTH --> UPD["Atomic Cursor Update (SQL / Redis Hash HINCRBY)<br/>(Do NOT push into ConversationMemory)"] --> RESP
```

---

## 2. Problem

### 2.1 What happens today when a user says `"more"`, `"continue"`, or `"المزيد"`

Tracing `DefaultNabehService.ask` and `DefaultSqlPlanner.plan` against the current codebase exposes six concrete defects:

| Defect | Where in the codebase | Real-world failure |
|---|---|---|
| **1. Cross-query & same-chat cache poisoning** | `DefaultSqlPlanner.java` (`QueryCacheKey.of(request.question(), ...)`) & `CanonicalQuestionNormalizer.java` | `QueryCacheKey` hashes the normalized question without `conversationId` or active query context. Caching `"more"` or `"المزيد"` binds it globally (within the caller partition) to one specific `SELECT ... OFFSET 100`. Typing `"more"` for Page 3 hits L1 cache and replays Page 2 forever; typing `"more"` in a different chat returns shipments when the user asked about customers. L2 semantic cache (`similarity >= 0.95`) further collides `"more"`, `"continue"`, `"next"`, and `"show more"`. |
| **2. Zero schema-linking signal** | `DefaultSqlPlanner.java` Stage 2 (`VectorSchemaLinker` / `KeywordSchemaLinker`) | `"المزيد"` or `"continue"` contains zero table/column tokens. Embedding it retrieves noisy unrelated schema fragments; `historySql` drags in tables from all 5 prior turns rather than only the active query. |
| **3. Expensive, non-deterministic LLM re-planning** | `DefaultSqlPlanner.java` Stages 3–4 | Every `"more"` pays full LLM latency (2–10 s, especially on local Ollama models like `qwen3:4b`), holds a concurrency semaphore permit throughout generation, and risks **filter-forgetting** (dropping `WHERE` clauses), **offset miscalculation** (repeating Page 1 or jumping offsets), or `SqlGuard` self-repair loops. |
| **4. Context-less Stage 6 answer synthesis** | `DefaultNabehService.synthesizeAnswer` | Stage 6 passes `Question: more` with a 3-row sample and zero awareness of Turn 1's question or page range, burning another LLM call to produce generic or confused prose. |
| **5. Conversation memory eviction** | `NabehConversationMemory` (`nabeh.memory.max-turns = 5`) | Clicking or typing `"more"` 5 times fills all 5 slots of `nabeh_conversation_turn` / Redis list with `"more"` turns, **evicting Turn 1's original question** before the user asks a real analytical follow-up (`"now filter those by status DELIVERED"`). |
| **6. Nondeterministic paging & missing UX/MCP contract** | `SqlGuard.java`, `SqlLimits.java`, `QueryResult.java`, `AskToolResult.java`, `assistant-message.component.html` | Queries lacking a unique `ORDER BY` silently duplicate or skip rows across `OFFSET` pages. Turn 1 relies on `count-on-truncate` (which returns `null` when disabled or timed out) instead of an exact `(N+1)` probe. `QueryResult` and MCP `AskToolResult` carry no `hasMore` / `nextCursor` / `offset` fields, and the Angular table footer offers only `"Run full report"` with no inline `"Load more"` or quick follow-up chips. |

### 2.2 Why naive solutions fail

- **Naive substring matching (`question.contains("more")`)** breaks real analytical questions: *"customers with more than 10 orders"*, *"more details about hub Cairo"*, *"show more columns"*, *"شحنات أكثر من 50 كيلو"*, *"الشهر القادم"*. Even a schema-blind zero-residual grammar can hijack `"show all items"` if `items` is a table in `SemanticModel`.
- **Holding open JDBC `ResultSet` / server-side database cursors across turns** exhausts `nabehDataSource` Hikari connections while idle users read results, opening a trivial denial-of-service vector.
- **Caching full result sets in JVM heap or Redis** breaks Nabeh's bounded insight memory guarantee (`max-bytes = 2 MB`), causes stale data, and explodes heap/Redis usage under concurrent users.
- **Putting raw SQL inside client-facing cursors** leaks SQL when `nabeh.mcp.include-sql=false`, bloats JSON payloads, and tempts tampering.
- **Signing cursors with an ephemeral per-JVM HMAC secret** causes ~50%+ cursor failures in multi-replica Kubernetes/Compose clusters and breaks every active cursor on rolling restarts.

---

## 3. Industry Practice & Prior Art

Before committing to an architecture, we reviewed how frontier AI chats, agent protocols, and enterprise conversational BI platforms handle continuation and paginated retrieval.

### 3.1 Frontier AI Assistants: Claude, ChatGPT, and Gemini

| Platform | Text / Generation Continuation | Data / Tool-Result Pagination | Key Architectural Lesson for Nabeh |
|---|---|---|---|
| **Anthropic Claude & MCP** | `stop_reason: "max_tokens"` triggers automated harness continuation (assistant prefill / silent resume nudge). | **Model Context Protocol (MCP)** standardizes **opaque cursor contracts** (`cursor` input, `nextCursor` output, explicit `has_more` flag). Anthropic's tool-use guidance warns against **first-page certainty** (assuming page 1 is all data) and **context flooding** (dumping raw arrays into model history), recommending bounded pages (25–100 rows), machine-readable `CURSOR_EXPIRED` recovery, and idempotent read tools. | Expose explicit `hasMore`, `offset`, `limit`, `totalRowCount`, and opaque `nextCursor` / `prevCursor` on both REST `QueryResult` and MCP `AskToolResult` — including for stateless `conversationId == null` tool calls. Keep page sizes small and idempotent. |
| **OpenAI ChatGPT** | Output token limit (`finish_reason: "length"`) displays a **"Continue generating"** button and stitches streamed tokens seamlessly onto the same message bubble with overlap trimming. | **Interactive Tables** (Data Analyst) render scrollable/expandable tables backed by persistent session state so `"show more"` slices existing state rather than regenerating analysis. In agentic tool use, GPT models exhibit strong **action bias** — on bare `"more"`, they frequently fire redundant tool loops or drop prior filters unless cursor state is enforced deterministically by the orchestrator. | Decouple deterministic pagination from LLM generation. Enforce an **agent auto-pagination page budget** (`max-consecutive-pages`) atomically so autonomous clients cannot enter blind pagination loops even under parallel tool calls. |
| **Google Gemini** | Uses long-context multi-turn stitching and proactive **follow-up suggestion chips** in the chat UI. | Resolves short **elliptical follow-ups** (`"more"`, `"continue"`, `"next"`) via contextual intent classification grounded in active dialogue state. Even with 1M+ context windows, Google's **Looker Conversational Analytics** caps interactive browser previews (5k rows) and routes full datasets to asynchronous exports/deliveries to prevent latency spikes and reasoning degradation. | Pair typed natural-language continuation with one-click **inline UI controls and dynamic follow-up chips**; enforce a hard interactive ceiling with smooth handoff to Nabeh's streaming Report export. |

### 3.2 Enterprise Conversational BI (Text-to-SQL)

| Platform | Pagination & Follow-Up Pattern | Gap Nabeh Closes |
|---|---|---|
| **Databricks Genie** | Bounded SQL `LIMIT` preview + `"Download full results"`; `"show next 50"` relies on LLM follow-up SQL generation (`LIMIT`/`OFFSET`), incurring full LLM latency and drift risk. | Nabeh makes pure continuation **deterministic (0 LLM calls, <100 ms)** while reserving the LLM strictly for genuine analytical follow-ups. |
| **Snowflake Cortex Analyst** | API-first SQL generator; delegates cursor state and `"show more"` entirely to custom downstream chat harnesses. | Nabeh ships stateful cursor management, Arabic/English continuation routing, and UI/MCP integration out of the box. |
| **Looker Conversational Analytics** | Multi-turn context + browser row limits; paging past limits requires custom LookML `OFFSET` derived tables or SDK scripting. | Nabeh rewrites any `SqlGuard`-approved `SELECT` AST automatically across PostgreSQL, MySQL, MariaDB, and H2. |

### 3.3 Core Principles Adopted

1. **Decouple intent from data paging:** Never invoke a Text-to-SQL LLM for pure pagination or for cursor-based full-report export.
2. **Explicit truncation contracts from Turn 1:** Determine `hasMore` deterministically on Turn 1 via `(N + 1)` sentinel probing, and declare `hasMore`, `offset`, `limit`, `totalRowCount`, `nextCursor`, `prevCursor`, and `capReached` on every paginated response.
3. **Schema-aware elliptical grammar:** Only pure, zero-residual continuation utterances containing zero `SemanticModel` entities take the fast path; any domain noun, filter, comparison, or projection change passes to the LLM.
4. **Protect conversational memory & saved queries:** Paging through 10 pages never evicts Turn 1's business question from the 5-turn LLM context window and never corrupts **Save / Schedule / Export** with `OFFSET` SQL or `"more"` text.
5. **Security invariants are non-negotiable:** Re-validate every paginated query against the **live** `SemanticModel` (`SqlGuard`) and `ExplainPlanAnalyzer`, scoped strictly to `CallerScope`.

---

## 4. Goals and Non-Goals

### 4.1 Goals

- **FR1 — Bilingual natural-language continuation.** Users typing English or Arabic continuation phrases (`continue`, `more`, `next`, `show more`, `next 50`, `previous`, `page 3`, `show all`, `المزيد`, `كمل`, `أكمل`, `التالي`, `الـ 50 التالية`, `السابق`, `الصفحة ٣`, `باقي النتائج`, `عرض الكل`, including Arabic-Indic digits `٠–٩` and dialectal variants) in chat seamlessly view the next/requested slice of data from the active query.
- **FR2 — Zero LLM SQL generation on pure continuations.** Pure continuations and `PageRequest` cursor fetches bypass `NabehQueryCache` (read & write), `SchemaLinker`, and `ChatModel` SQL generation, executing in sub-100 ms database latency.
- **FR3 — Zero false positives on analytical follow-ups and schema entities.** Questions containing continuation words in analytical contexts (`"customers with more than 10 orders"`, `"more details about Cairo"`, `"show more columns"`, `"next month sales"`, `"المزيد من التفاصيل"`, `"أكثر من 100 طلب"`) or referencing any table/column/synonym in `SemanticModel` (`"show all items"`) always pass through to the normal Text-to-SQL pipeline.
- **FR4 — Cache poisoning immunity.** Pure continuation turns never read from or write to L1 exact or L2 semantic `NabehQueryCache`.
- **FR5 — Anti-eviction conversation memory & clean ChatHistory seeding.** Paginating through pages does not push redundant `"more"` turns into `NabehConversationMemory`'s 5-turn prompt window and `ChatHistory.continueChat` filters out persisted continuation turns when re-seeding prompt memory.
- **FR6 — Deterministic Turn 1 probing & safe row ordering.** Both Turn 1 and Page 2+ use non-materialized `LIMIT (N + 1)` probing for exact `hasMore` (even when `count-on-truncate=false` or `COUNT(*)` times out). Safe single-table `PlainSelect` queries stabilize row order with a PK tie-breaker inside `DefaultSqlPlanner` before `EXPLAIN`.
- **FR7 — Live security enforcement & caller isolation.** Every paginated SQL statement re-runs `SqlGuard` against the live `SemanticModel` and `ExplainPlanAnalyzer`. Cursor state and capability cursor tokens are strictly bound to `CallerScope` `(tenant_id, actor_id)` and work reliably across multi-replica deployments without ephemeral per-JVM secrets.
- **FR8 — Type-safe API, stateless MCP/REST cursors & zero-LLM report handoff.** `AskRequest.question` stays strictly `@NonNull`. `PageRequest` + `NabehService.fetchPage(...)` power `POST /nabeh/api/ask/page` and MCP `ask(cursor=...)` (supporting `conversationId == null` stateless callers as well as stateful conversations). `POST /api/reports` supports optional `cursor` for zero-LLM full-data streaming export when enabled and supported (`!= H2`).
- **FR9 — Studio inline pagination & dynamic follow-up UX.** The Angular table footer displays an inline **"Load next N"** / **"عرض المزيد"** button with properly configured PrimeNG 20 + `@angular/cdk` virtual scrolling and memoized table computations, row range indicator (`1–200 of 487 rows`), offset-aware `#` row numbers (`startOffset`), dynamic bilingual follow-up chips, preserved `rootSql`/`rootQuestion`/`explicitRowLimit` on Save/Schedule/Export/Feedback, clean handling of 20-row reopened history previews, and one-click zero-LLM **"Run full report"** from Turn 1 onward when eligible.
- **FR10 — Pluggable persistence, retention & opt-out.** Cursor storage follows Nabeh's `memory` / `jdbc` / `redis` store model (`nabeh.continuation.store=auto`), uses atomic concurrency-safe updates and scheduled JDBC TTL sweeping, wires Liquibase context `continuation-jdbc` and `NabehPersistenceValidator`, and can be toggled off via `nabeh.continuation.enabled=false`.

### 4.2 Non-Goals

- **NG1 — LLM prose output (`max_tokens`) continuation.** Nabeh's Stage 6 answer is intentionally a brief 1–2 sentence summary (`nabeh.answer.max-chars`); extending truncated long-form prose generation is out of scope for v1.
- **NG2 — Stateful open JDBC cursors or full-dataset result caching.** Nabeh never holds DB connections open between HTTP turns and never buffers unbounded result sets in JVM memory or Redis.
- **NG3 — Snapshot isolation across pages.** Live database mutations between Page 1 and Page 2 may shift rows by a small delta under `OFFSET` pagination; users requiring point-in-time full exports use Report Generation (`POST /api/reports`).
- **NG4 — Keyset (`WHERE (k1, k2) > (?, ?)`) SQL rewriting in v1.** v1 uses bounded `LIMIT (N+1) OFFSET M` for 100% compatibility across all valid SQL shapes (joins, CTEs, `GROUP BY`, `DISTINCT`, `UNION`, expressions). The versioned cursor token (`v1`) reserves room for an internal v2 keyset upgrade on eligible queries with zero API breakage.
- **NG5 — Pagination on direct `run-sql`.** Callers of `run-sql` author their own SQL (`LIMIT`/`OFFSET`/`WHERE`) directly.
- **NG6 — Anonymous cross-session cursors.** Anonymous callers (when `nabeh.security.allow-anonymous=true`) may paginate cursors bound to `CallerScope.ANONYMOUS`, but never access authenticated callers' cursors.

---

## 5. Architectural Decisions

| # | Decision | Rejected Alternative | Why |
|---|---|---|---|
| **D1** | **Deterministic AST backend pagination** on pure continuations (0 LLM calls) | Let the Text-to-SQL LLM rewrite `OFFSET`/`LIMIT` on `"more"` | Eliminates 2–10 s latency per page, LLM token cost, filter-forgetting, offset hallucinations, and concurrency semaphore contention. Matches industry consensus for conversational BI. |
| **D2** | **Schema-aware zero-residual-token grammar** for `ContinuationIntentClassifier` backed by `nabeh/continuation-lexicon.yaml` | Substring matching; schema-blind grammar; calling an LLM classifier per turn | Zero-residual grammar + `SemanticModel` entity disqualifier prevents false positives on both analytical questions (`"more than 50 orders"`, `"more details"`) and schema-matching requests (`"show all items"`) in <1 ms with zero model calls. |
| **D3** | **Bounded `LIMIT (N+1) OFFSET M`** with **non-materialized sentinel probing on Turn 1 AND Page 2+**, plus `max-offset` ceiling (default `10,000`) | Probing only on Page 2+; keyset only; holding JDBC cursors; caching full rows in Redis | Probing on Turn 1 gives exact `hasMore` even when `count-on-truncate=false` or `COUNT(*)` times out, skips unnecessary `COUNT(*)` on exact-multiple complete results, and checking `rs.next()` without materializing row `N+1` prevents false `ResultTooLargeException`. Bounded `OFFSET` works on 100% of `SqlGuard`-approved `SELECT`s across PostgreSQL, MySQL, MariaDB, and H2. |
| **D4** | **Opaque 128-bit CSPRNG capability cursor token (`v1`)** referencing server-side `PaginationCursorRecord` — **no ephemeral per-JVM HMAC secret** | Base64 raw SQL in cursor; per-JVM ephemeral HMAC secret | `cursorId` carries 128 bits of `SecureRandom` entropy and is authorized server-side by `(scopeKey, cursorId)` in the store; `offset` and `limit` are clamped server-side (`[0, maxOffset]`, `[1, maxRows]`) and re-validated via `SqlGuard` + `EXPLAIN`. Eliminates multi-replica secret drift and rolling-restart failures, preserves `nabeh.mcp.include-sql=false`, allows `NabehMcpTools` to recompute byte-capped offsets cleanly, and gives unambiguous `410 CURSOR_EXPIRED` vs `400 INVALID_CURSOR` semantics. |
| **D5** | **Dedicated `PaginationCursorStore`** (`memory` / `jdbc` / `redis`, `String store = "auto"`) with **`@Nullable conversationId`**, separate from `NabehConversationMemory` | Storing pagination turns inside `NabehConversationMemory`; requiring `conversationId != null` | Prevents 5+ `"more"` turns from evicting Turn 1 from `max-turns = 5`, while allowing stateless MCP/REST callers (`conversationId == null`) to receive and use `nextCursor`. |
| **D6** | **Keep `AskRequest.question` strictly `@NonNull`**; introduce **`PageRequest` + `NabehService.fetchPage(...)`** | Make `AskRequest.question` `@Nullable` | Prevents `NullPointerException` in `DefaultSqlPlanner`, `NOT NULL` constraint failures in `nabeh_ask_audit.question` and `nabeh_chat_message.question`, and ambiguous requests sending both a new `question` and an old `cursor`. Keeps `nabeh-api` free of Jackson annotations. |
| **D7** | **Never read or write `NabehQueryCache`** on continuation intents or `fetchPage` requests | Key cache by `conversationId`; let `"more"` hit L1/L2 cache | Fixes the cross-query and same-chat cache-poisoning bug. Continuation SQL is derived deterministically in <1 ms anyway. |
| **D8** | **Run `SqlOrderStabilizer` inside `DefaultSqlPlanner`** (right after `SqlGuard`, **before** `ExplainPlanAnalyzer`, for `QueryMode.INSIGHT` only), restricted in v1 to **single-base-table `PlainSelect`s** | Stabilize after `DefaultSqlPlanner` (bypassing `EXPLAIN` and cache); auto-inject PKs across joins | Ensures `EXPLAIN` validates any filesort cost, keeps `NabehQueryCache` consistent with executed SQL, guarantees PK uniqueness mathematically without self-join ambiguity, and respects identifier quoting. Joins/CTEs/aggregates rely on the static `SchemaPromptRenderer` instruction. |
| **D9** | **Consolidate all `Limit`/`Fetch`/`Offset`/`Top` AST stripping & rewriting into `SqlLimits`** (deleting `DefaultSqlPlanner.withoutTopLevelRowLimit`) | Separate AST helpers ignoring `Offset` | Fixes `SetOperationList` (`UNION`) trailing limit/offset placement in JSqlParser 5.4 and prevents `withoutTopLevelLimit` from leaving dangling `OFFSET` clauses that are syntax errors in MySQL/MariaDB. |
| **D10** | **Preserve active page stride** from Turn 1 (`"Top 10"` → `"more"` returns ranks 11–20; default query → 101–200) unless the user specifies an explicit count (`"next 50"`) | Always reset stride to `defaultLimit` (100) | Matches human expectation in ChatGPT/Claude/Genie and drives dynamic UI chips (`[ Show next {{ limit }} ]`). |
| **D11** | **Deterministic bilingual summary** on continuation pages (`nabeh.continuation.synthesize-answer=false` by default) | Invoke Stage 6 LLM synthesis on every page | Follows Nabeh's `fast-scalar` philosophy: eliminates a 1–3 s LLM round-trip per page and accurately reports exact row range (`Rows 101–200 of 487`) in the user's language. |
| **D12** | **Dual UI entry points + CDK virtual scroll:** typed `"more"`/`"المزيد"` flows through `/api/ask/stream` (new turn); inline **"Load next N"** calls `POST /api/ask/page` (appends inside the same virtual-scrolled card) | Force button clicks to spam `"more"` chat bubbles; switch from append mode to single-page window mode at 1,000 rows | Matches ChatGPT Interactive Tables UX; `@angular/cdk` is already installed in `webapp/package.json` so virtual scrolling renders smoothly up to `max-offset` without losing loaded rows on `Previous`. |
| **D13** | **Always re-run live `SqlGuard` (`422`) and `EXPLAIN`**; drop `semanticFingerprint` invalidation | Check `semanticFingerprint` for `410 CURSOR_EXPIRED` | Resolves the `410` vs `422` contradiction: policy tightenings (`denyColumns`, table removal) fail closed immediately with `422 GUARD_REJECTED`, while harmless `semantic.yaml` description/synonym edits never disrupt active user cursors. |
| **D14** | **Zero-LLM cursor-based Report handoff** (`POST /api/reports` with optional `cursor`), populating `reportCursor` from **Turn 1** whenever `report.enabled && dialect != H2`, and honoring `explicitRowLimit` (`rootSql` vs `baseSql`) | Send `"more"` to LLM `ReportGenerationService`; populate `reportCursor` only at `capReached`; drop `LIMIT 10` on `"Top 10"` Save/Export | Avoids unnecessary LLM re-planning on Turn 1 **Run full report**, prevents exporting `"more"`, preserves `"Top 10"` intent consistently with `DefaultSqlPlanner`, and never recommends reports on H2 where `Dialect.of` throws `DialectNotSupportedException`. |
| **D15** | **Atomic cursor updates + overwrite active state on `hasMore=false` + JDBC TTL sweeper + `ChatHistoryStore.latestInContextTurn` + `nabeh_chat_message` migration** | Non-atomic Redis JSON RMW; skipping save when `hasMore=false`; restoring cursor from `seedTurns` (`is_continuation=FALSE`) | Prevents stale Turn 1 cursor bleed-through after Turn 2 scalar/short queries, restores exact latest page offset on chat reopen (in both JDBC and In-Memory stores), prevents lost `consecutivePages` under parallel MCP calls, and stops Turn 1 `"more"` (`no_context`) from creating garbage chats. |
| **D16** | **Dedicated `ContinuationService` + `DefaultNabehService.Builder` + Java 25 sealed `ContinuationOutcome`** | Add constructors #25/#26 to `DefaultNabehService` | Stops constructor telescoping on `DefaultNabehService` (already 24 constructors / 1,182 lines), isolates continuation logic for unit testing, and enforces compiler-checked exhaustive handling of outcomes. |
| **D17** | **Enabled by default (`nabeh.continuation.enabled=true`)** with `store=auto` (following `nabeh.memory.store`) | Disabled by default | In-session chat capability aligned with `nabeh.memory.enabled=true`. Setting `enabled=false` cleanly bypasses all continuation routing and cursor persistence. |

---

## 6. Continuation Intent Classifier (`nabeh-core`)

### 6.1 Domain Model

Located in `io.github.nabehhq.nabeh.core.continuation` (zero Spring dependencies, pure Java 25 records, `@NullMarked`):

```java
public enum ContinuationAction {
    NONE,       // Not a pure continuation -> route to normal Text-to-SQL pipeline
    NEXT_PAGE,  // "continue", "more", "next", "المزيد", "كمل", "التالي"
    NEXT_N,     // "next 50", "show 25 more", "الـ 50 التالية", "اعرض ٥٠ أكثر"
    PREV_PAGE,  // "previous", "prev", "back", "السابق", "الصفحة السابقة"
    GOTO_PAGE,  // "page 3", "first page", "الصفحة ٣", "الصفحة الأولى"
    SHOW_ALL    // "show all", "all results", "عرض الكل", "كل النتائج"
}

public record ContinuationIntent(
        ContinuationAction action,
        @Nullable Integer requestedCount,  // populated for NEXT_N
        @Nullable Integer targetPage,      // 1-based, populated for GOTO_PAGE
        @Nullable String detectedLanguage, // "ar", "en", or null for symbol-only ("...", ">>", "+")
        @Nullable String matchedPhrase
) {
    public boolean isContinuation() {
        return action != ContinuationAction.NONE;
    }
}
```

### 6.2 Text Normalization & Separation from `DmlIntentText`

To avoid altering tokenization behavior in `DmlIntentGuard`, share only pure character folding (`BilingualCharacterFolder` — lowercase, Arabic tashkeel/tatweel stripping, and alef/hamza/ta-marbuta/ya folding matching `DmlIntentText`). Keep continuation-specific steps strictly inside `ContinuationTextNormalizer`:

1. Match symbol-only shortcuts *before* punctuation stripping: `"..."`, `"…"`, `">>"`, `">"`, `"+"`, `"→"` → `NEXT_PAGE` (`detectedLanguage = null`, inheriting parent query language); `"<<"`, `"<"`, `"←"` → `PREV_PAGE`.
2. Apply `BilingualCharacterFolder` (trim, lowercase `Locale.ROOT`, strip diacritics `[\u064B-\u065F\u0670\u06D6-\u06ED]` and tatweel `\u0640`, fold `أ إ آ ٱ → ا`, `ى ئ → ي`, `ؤ → و`, `ة → ه`).
3. **Normalize Arabic-Indic digits (`٠–٩` `\u0660-\u0669`) and Extended Arabic-Indic digits (`۰–۹` `\u06F0-\u06F9`) to ASCII `0–9`.**
4. Separate attached Arabic definite prefix only before digits (`ال50` / `الـ50` → `ال` + `50`) and strip a single leading conjunction `و` *only* when the remainder is an exact known command token (e.g., `والمزيد` → `المزيد`).

### 6.3 Schema-Aware Zero-Residual-Token Grammar

`ContinuationIntentClassifier` is constructed with `(ContinuationLexicon, extraPhrases, SemanticModel)`. At construction time it builds a normalized **`schemaEntityTokens`** set from every `SemanticTable` name, table synonym, `SemanticColumn` name, and `SemanticBusinessTerm` term/synonym in `SemanticModel` using two precision rules:
- **Whole-identifier normalization only:** Normalize each identifier/synonym as a whole token (never split snake_case identifiers like `first_name` or `next_run_at` on `_`).
- **Protected core navigation words:** Exclude a small fixed set of core navigation keywords (`more`, `next`, `continue`, `previous`, `prev`, `page`, `المزيد`, `التالي`, `السابق`, `كمل`, `صفحه`) from `schemaEntityTokens` so a schema column named `page` (e.g. in audit logs) never disables `"page 3"`, while domain table/entity names (`items`, `orders`, `records`, `entries`, `data`, `users`, …) remain fully protected.

A candidate utterance is accepted as a continuation **only if ALL four conditions hold**:

1. Total token count $\le$ `max-tokens` (default `10`).
2. **Schema-Entity Disqualifier:** No token in the utterance matches `schemaEntityTokens` (except if an operator explicitly registers a phrase in `extra-phrases`). Example: if the schema has table/synonym `items`, `orders`, `records`, or `data`, `"show all items"` or `"list all records"` immediately yields `NONE` and routes to the Text-to-SQL LLM.
3. **Hard Disqualifier Nouns:** No token appears in `disqualifier-nouns` (`than`, `detail`, `details`, `column`, `columns`, `month`, `week`, `year`, `day`, `quarter`, `تفاصيل`, `اعمده`, `عمود`, `شهر`, `اسبوع`, `سنه`, `يوم`, …).
4. **Zero-Residual Consumption:** Every token is consumed by the finite grammar below, whose non-terminals map **1-to-1** to keys in `continuation-lexicon.yaml`:

```ebnf
utterance       := [PREAMBLE]* command_clause [POLITE_TAIL]*
command_clause  := next_page_cmd
                 | next_n_cmd
                 | prev_page_cmd
                 | goto_page_cmd
                 | show_all_cmd

target_noun     := PAGE_NOUN | RESULT_NOUN

next_page_cmd   := NEXT_MULTIWORD_PHRASE [LINKER]? [target_noun]*
                 | NEXT_KEYWORD [LINKER]? [target_noun]*      -- e.g. "next page", "more results", "المزيد من النتائج"
                 | target_noun NEXT_KEYWORD                   -- e.g. "الصفحة التالية", "النتائج التالية"

next_n_cmd      := [NEXT_KEYWORD] NUMBER [NEXT_KEYWORD]? [target_noun]*   -- e.g. "next 50", "50 more rows", "اعرض ٥٠ أكثر"
                 | [NEXT_KEYWORD] [target_noun]* NUMBER                   -- e.g. "التالي 50"

prev_page_cmd   := PREV_MULTIWORD_PHRASE [target_noun]*
                 | PREV_KEYWORD [target_noun]*                -- e.g. "previous page", "السابق"
                 | target_noun PREV_KEYWORD                   -- e.g. "الصفحة السابقة"

goto_page_cmd   := PAGE_NOUN NUMBER                           -- e.g. "page 3", "الصفحة 3"
                 | FIRST_MODIFIER PAGE_NOUN                   -- e.g. "first page" (PAGE_NOUN REQUIRED)
                 | PAGE_NOUN FIRST_MODIFIER                   -- e.g. "الصفحة الأولى"
                 | FIRST_MULTIWORD_PHRASE                     -- e.g. "start over", "back to start", "من البداية"

show_all_cmd    := ALL_KEYWORD [LINKER]? [RESULT_NOUN]*       -- e.g. "show all", "كل النتائج"
                 | [RESULT_NOUN] ALL_KEYWORD                  -- e.g. "عرض الكل"
```

*(Numeric bounds: `NUMBER` for `NEXT_N` must be `1..100_000` before clamping to `maxRows`; `NUMBER` for `GOTO_PAGE` must be `1..10_000`. Non-positive values like `"page 0"` or `"next 0"` return a friendly boundary notice rather than crashing or falling through.)*

### 6.4 Default Lexicon (`nabeh-core/src/main/resources/nabeh/continuation-lexicon.yaml`)

Overridable via `nabeh.continuation.lexicon` and extensible via `nabeh.continuation.extra-phrases`, mirroring `dml-intent-lexicon.yaml`:

```yaml
# Bilingual continuation lexicon.
# Matching normalizes case, Arabic alef/hamza/ta-marbuta/ya forms, diacritics,
# tatweel, and Arabic-Indic numerals (٠-٩ -> 0-9).

max-tokens: 10

preambles:
  # English
  - please
  - pls
  - plz
  - kindly
  - can
  - could
  - would
  - will
  - you
  - i
  - we
  - want
  - need
  - to
  - me
  - us
  - just
  - now
  - show
  - load
  - view
  - see
  - display
  - fetch
  - get
  - give
  - list
  - bring
  - go
  - keep
  - let
  - lets
  - the
  - a
  - an
  - some
  - and
  # Arabic (normalized forms)
  - من
  - فضلك
  - لو
  - سمحت
  - ارجوك
  - يرجي
  - ممكن
  - هل
  - يمكنك
  - رجاء
  - اعرض
  - عرض
  - اظهر
  - هات
  - اديني
  - وريني
  - جبلي
  - جيب
  - لي
  - ليا
  - لنا
  - اريد
  - عايز
  - ابغي
  - ابي
  - ال
  - اذهب
  - الي

# Trailing polite words/particles allowed after command_clause (e.g. "load more results please", "المزيد من فضلك")
polite-tails:
  - please
  - pls
  - plz
  - kindly
  - thanks
  - thank
  - you
  - now
  - من
  - فضلك
  - لو
  - سمحت
  - رجاء
  - ارجوك
  - شكرا

linkers:
  - of
  - the
  - من
  - في

next-keywords:
  # English
  - continue
  - cont
  - more
  - next
  - proceed
  - onward
  - onwards
  - further
  - following
  - rest
  - remaining
  - leftover
  # Arabic (MSA + Egyptian + Gulf + Levantine)
  - المزيد
  - مزيد
  - كمل
  - اكمل
  - استمر
  - تابع
  - واصل
  - التالي
  - التاليه
  - الباقي
  - باقي
  - البقيه
  - بقيه
  - اكثر
  - زياده
  - كمان
  - تاني
  - تانيين
  - بعده
  - غيرها

next-multiword-phrases:
  - "keep going"
  - "go on"
  - "go ahead"
  - "what else"
  - "and then"
  - "show the rest"
  - "the rest"
  - "اللي بعده"
  - "الي بعده"
  - "كمل عرض"
  - "كمل العرض"
  - "ما التالي"
  - "ايه تاني"
  - "وش بعد"
  - "شو بعد"

prev-keywords:
  - previous
  - prev
  - back
  - prior
  - earlier
  - السابق
  - السابقه
  - ارجع
  - رجوع
  - قبل
  - قبله

prev-multiword-phrases:
  - "go back"
  - "previous page"
  - "اللي قبله"
  - "الي قبله"
  - "الصفحه السابقه"

page-nouns:
  - page
  - pg
  - صفحه
  - الصفحه
  - الدفعه
  - دفعه

first-modifiers:
  - first
  - الاولي
  - اول

first-multiword-phrases:
  - "start over"
  - "back to start"
  - "back to beginning"
  - "from the start"
  - "من البدايه"
  - "ارجع للبدايه"
  - "الصفحه الاولي"

all-keywords:
  - all
  - everything
  - full
  - entire
  - الكل
  - كل
  - جميع
  - كلهم
  - الجميع
  - كامل
  - كامله

# Conservative list — excludes common domain table names ("items", "entries", "table").
# Further filtered dynamically against SemanticModel table/column/synonym names.
result-nouns:
  - result
  - results
  - row
  - rows
  - batch
  - ones
  - them
  - it
  - النتائج
  - نتيجه
  - نتائج
  - الصفوف
  - صف
  - صفوف
  - الدفعه
  - اخري
  - اضافيه
  - اضافي

symbols-next:
  - "..."
  - "…"
  - ">>"
  - ">"
  - "+"
  - "→"

symbols-prev:
  - "<<"
  - "<"
  - "←"

disqualifier-nouns:
  - than
  - detail
  - details
  - info
  - information
  - explanation
  - explain
  - column
  - columns
  - field
  - fields
  - month
  - months
  - week
  - weeks
  - year
  - years
  - day
  - days
  - quarter
  - hour
  - hours
  - تفاصيل
  - التفصيل
  - معلومات
  - شرح
  - اعمده
  - الاعمده
  - عمود
  - حقول
  - حقل
  - شهر
  - اشهر
  - شهور
  - اسبوع
  - اسابيع
  - سنه
  - سنوات
  - عام
  - يوم
  - ايام
  - ربع
```

### 6.5 Classification Truth Table (Must-Pass Test Matrix)

| Input | Classified Intent | Language | Why |
|---|---|---|---|
| `continue` | `NEXT_PAGE` | `en` | Exact command |
| `more` / `show more` / `load more results please` | `NEXT_PAGE` | `en` | Preambles + command + result noun, 0 residual |
| `المزيد` / `كمل` / `أكمل` / `التالي` / `باقي النتائج` / `اللي بعده` | `NEXT_PAGE` | `ar` | Normalized Arabic command, 0 residual |
| `المزيد من النتائج` / `من فضلك اعرض الباقي` | `NEXT_PAGE` | `ar` | Preambles + linker + result noun, 0 residual |
| `next 50` / `show 25 more rows` / `50 more` | `NEXT_N(50 / 25 / 50)` | `en` | Count extracted |
| `اعرض ٥٠ أكثر` / `الـ 50 التالية` / `هات 30 كمان` | `NEXT_N(50 / 50 / 30)` | `ar` | Arabic-Indic digits folded to ASCII |
| `previous` / `go back` / `السابق` / `الصفحة السابقة` | `PREV_PAGE` | `en` / `ar` | Reverse navigation |
| `page 3` / `go to page 4` / `الصفحة ٣` / `first page` / `الصفحة الأولى` | `GOTO_PAGE(3 / 4 / 3 / 1 / 1)` | `en` / `ar` | 1-based page target (`PAGE_NOUN` present) |
| `show all` / `all results` / `عرض الكل` / `كل النتائج` | `SHOW_ALL` | `en` / `ar` | Bulk request (bounded or Report handoff) |
| `...` / `>>` / `+` | `NEXT_PAGE` | `null` (inherits parent) | Symbol shortcut |
| `show all items` / `list all entries` / `اعرض الجدول` | `NONE` | — | Not in `result-nouns` + `SemanticModel` entity disqualifier |
| `top` / `first` / `p 2` | `NONE` | — | Bare modifier / single-letter `p` rejected |
| `customers with more than 10 orders` | `NONE` | — | Disqualifier `than` + residual domain nouns |
| `show more details about Cairo` / `المزيد من التفاصيل عن العميل أحمد` | `NONE` | — | Disqualifier `details` / `تفاصيل` + residual nouns |
| `أكثر من 100 طلب` | `NONE` | — | Residual `طلب` + comparative construction |
| `show more columns` / `اعرض أعمدة أكثر` | `NONE` | — | Disqualifier `columns` / `اعمده` |
| `next month revenue` / `الشهر القادم` | `NONE` | — | Disqualifier `month` / `شهر` |
| `continue with shipments to Alexandria` | `NONE` | — | Residual `shipments`, `alexandria` |
| `غيّر الحالة` | `NONE` | — | Not in continuation lexicon; caught by `DmlIntentGuard` |

---

## 7. Deterministic SQL Pagination Engine (`nabeh-core`)

### 7.1 Unified AST Pagination Helpers (`SqlLimits` & `SqlPaginator`)

Consolidate all top-level pagination AST inspection, stripping, and rewriting into `SqlLimits` (eliminating the duplicate `DefaultSqlPlanner.withoutTopLevelRowLimit` helper):

- **`SqlLimits.explicitTopLevelLimit(String sql)`** (existing) — returns explicit `LIMIT`/`FETCH` literal.
- **`SqlLimits.explicitTopLevelOffset(String sql)`** (new) — extracts top-level `OFFSET` from `Limit.getOffset()` (MySQL/H2 `LIMIT offset, count`), `Select.getOffset()` (`LIMIT n OFFSET m` / `OFFSET m ROWS FETCH NEXT n ROWS ONLY`), or the trailing unparenthesized `PlainSelect` branch of a `SetOperationList` (`A UNION B LIMIT 10 OFFSET 20` attaches both `Limit` and `Offset` to the last branch in JSqlParser 5.4).
- **`SqlLimits.withoutTopLevelPagination(String sql)`** (replaces/extends `withoutTopLevelLimit`) — strips **all** top-level `Limit`, `Fetch`, `Offset`, and `Top` nodes across `PlainSelect`, `ParenthesedSelect`, and `SetOperationList` (including trailing unparenthesized `lastSelect` branches). Eliminates the MySQL/MariaDB syntax error where stripping `LIMIT` left a dangling `OFFSET 20`.
- **`SqlLimits.withPagination(String sql, long limit, long offset)`** (new) — strips existing top-level pagination nodes cleanly (including from the last branch of an unparenthesized `SetOperationList`) and attaches `Limit(rowCount = limit)` and (when `offset > 0`) a plain `Offset(offset = offset)` (without ANSI `ROWS` suffix) on the top-level `Select`, producing `SELECT ... LIMIT <limit> OFFSET <offset>` — valid across PostgreSQL, MySQL 8+, MariaDB 10+, and H2.
- **`SqlLimits.isScalarAggregate(String sql)`** (new) — detects a `PlainSelect` with no `GROUP BY` whose select items are exclusively aggregate functions (`COUNT`, `SUM`, `AVG`, `MIN`, `MAX`), proving at most 1 row can exist (`hasMore = false`).

### 7.2 Order Stabilization Inside `DefaultSqlPlanner` (Before `EXPLAIN` & Cache)

Controlled by `nabeh.continuation.stabilize-order` (default `true`):

1. **Static Prompt Guidance (`SchemaPromptRenderer` Section 3 — preserves LLM Prefix KV-Cache):**
   > `- For multi-row list queries, include a deterministic ORDER BY clause (with a primary key tie-breaker when sorting by non-unique columns such as dates or statuses).`
2. **AST Tie-Breaker Injection (`SqlOrderStabilizer`):**
   - Runs **inside `DefaultSqlPlanner.plan`**, strictly for `QueryMode.INSIGHT`, **immediately after `SqlGuard` passes and BEFORE `ExplainPlanAnalyzer`** (so `EXPLAIN` verifies filesort cost, repair can handle any unexpected dialect issue, and `NabehQueryCache` caches the stabilized SQL cleanly).
   - **Conservative single-table eligibility rule (100% SQL-safe in v1):**
     Inject PK tie-breaker **only** when ALL hold:
     1. Top-level statement is a `PlainSelect` (not `SetOperationList` / `UNION`).
     2. `getJoins() == null || getJoins().isEmpty()` (single base table — PK uniqueness is mathematically guaranteed, zero self-join ambiguity).
     3. `getDistinct() == null`, `getGroupBy() == null`, `getHaving() == null`, and no aggregate or window function appears in `selectItems`.
     4. `fromItem` is a base `Table` present in `SemanticModel` (not a CTE or subquery) with one or more declared `[PK]` columns (`SemanticColumn::pk`), none of which are in `denyColumns`.
   - If `ORDER BY` already ends with all PK columns of that table, leave untouched (`orderDeterministic = true`).
   - Otherwise append `<qualifier>.<pkCol> ASC` (quoting identifiers only when non-lowercase or SQL reserved, using dialect quotes `"` for PostgreSQL/H2 or `` ` `` for MySQL/MariaDB) and mark `orderDeterministic = true`.
   - For multi-table joins, CTEs, `GROUP BY`, `DISTINCT`, or `UNION`: leave `ORDER BY` untouched; if an `ORDER BY` exists, `orderDeterministic = true` (best-effort); if absent, `orderDeterministic = false` and continuation turns append an informational warning: `"Original query had no explicit sort order; row order between pages may vary."`

### 7.3 Non-Materialized `(N + 1)` Sentinel Probing on Turn 1 AND Page 2+

Extend `ExecutionResult` in `nabeh-core` with `boolean hasMore` (backward-compatible constructor defaulting `hasMore = false`) and add an overload on `ReadOnlyQueryExecutor`:

```java
public ExecutionResult execute(String sql, int timeoutSeconds, int maxRows, long maxBytes,
        boolean probeHasMore, @Nullable QueryCancellation cancellation) throws SQLException
```

When `probeHasMore = true`:
1. The SQL executed carries `LIMIT (requestedLimit + 1)` (with `stmt.setMaxRows(requestedLimit + 1)`).
2. `ReadOnlyQueryExecutor` reads and materializes at most `requestedLimit` rows (enforcing `maxBytes` strictly on those `requestedLimit` rows).
3. If `rowCount == requestedLimit`, executes one single **`boolean hasMore = rs.next();`** check **without reading columns or charging `maxBytes` for the `(requestedLimit + 1)`th row**, preventing false `ResultTooLargeException` from the internal probe row!

**Impact on Turn 1:**
- `QueryResult.sql` still displays the clean `LIMIT <appliedLimit>` (never `+1`).
- `hasMore` is **100% exact on Turn 1**, even when `nabeh.query.count-on-truncate=false` or `SELECT COUNT(*)` times out!
- **Performance bonus:** When `hasMore == false` (including exact 100-row results matching `LIMIT 100`), `DefaultNabehService.resolveTotalRowCount` skips `SELECT COUNT(*)` completely!

**Impact on Page 2+ (`ContinuationService`):**
1. Clamp `targetLimit` to `[1, maxRows]` and build clean `displaySql = SqlLimits.withPagination(baseSql, targetLimit, targetOffset)`.
2. Run **live** `SqlGuard.validate(displaySql, new GuardLimits(null, maxRows))` against the current `SemanticModel` — validating `displaySql` *first* avoids `maxRows + 1` integer overflow if an embedder configures `maxRows = Integer.MAX_VALUE` and guarantees `sanitizedDisplaySql` is the exact SQL recorded in `QueryResult.sql`, `AskAudit`, and `ChatHistory`.
3. Derive `probeSql = SqlLimits.withPagination(sanitizedDisplaySql, (long) targetLimit + 1L, targetOffset)` (using `long` arithmetic; `stmt.setMaxRows` capped safely at `Math.min((long) targetLimit + 1L, Integer.MAX_VALUE)`).
4. Acquire a `concurrencyLimiter` permit right before `EXPLAIN` + `EXECUTE`, releasing in `finally`.
5. Run `ExplainPlanAnalyzer.analyze(conn, probeSql, dialect, maxEstimatedRows)` when `explain-check-enabled=true`.
6. Execute via `executor.execute(probeSql, timeoutSeconds, targetLimit, maxBytes, true, cancellation)`.
7. **Advisory Total Reconciliation (Zero Extra `COUNT(*)`):**
   - Carry forward Turn 1's `totalRowCount`.
   - When `!hasMore`: exact total is `(long) (targetOffset + returnedCount)`. Update `totalRowCount` (leaving `null` only if `targetOffset == 0` and full result fit on Page 1).
   - When `hasMore` and cached `totalRowCount != null && targetOffset + returnedCount >= totalRowCount` (live inserts grew the table): clear stale `totalRowCount` to `null` rather than reporting an impossible `"500 of 487"`.

### 7.4 Deep-Offset Ceiling & `"Show All"` Policy

- **`nabeh.continuation.max-offset`** (default `10_000`): hard upper bound on `targetOffset`. When `nextOffset >= maxOffset` while `hasMore == true`, set `capReached = true`, `nextCursor = null`, and set `reportRecommended = canRecommendReport()` (true **only** when `properties.getReport().isEnabled()` AND target dialect supports streaming — PostgreSQL, MySQL, MariaDB, **never H2**).
- **Handling `SHOW_ALL` (`"show all"`, `"عرض الكل"`, `"كل النتائج"`):**
  - Let `nextOffset = record.currentOffset + record.lastReturnedCount`, `maxRows = properties.getQuery().getMaxRows()` (default `1000`).
  - If `!record.hasMore` → deterministic exhausted notice (`0 DB`, `0 LLM`).
  - If `record.totalRowCount != null` and remaining `R = record.totalRowCount - nextOffset <= maxRows` and `nextOffset < maxOffset` → fetch all remaining `R` rows in one deterministic query.
  - Otherwise → fetch the next bounded page of `min(maxRows, maxOffset - nextOffset)` rows AND set `reportRecommended = canRecommendReport()`, explaining the interactive chat cap and recommending **Run full report** (when available) or narrower filters (when reports are off or dialect is H2).

---

## 8. Pagination State & Opaque Cursor Store

### 8.1 Data Model (`PaginationCursorRecord`)

Stored server-side per paginated query, strictly isolated by `CallerScope` (no `semanticFingerprint` — live `SqlGuard` handles policy changes directly per D13):

```java
@NullMarked
public record PaginationCursorRecord(
        String cursorId,                 // 128-bit SecureRandom URL-safe token (22 chars)
        String scopeKey,                 // SHA-256 hex of tenant_id + \0 + actor_id
        @Nullable String conversationId, // nullable — supports stateless MCP/REST callers!
        String rootQuestion,             // Original Turn 1 question
        String rootSql,                  // Clean Turn 1 sanitized SQL (preserves explicit LIMIT N; no OFFSET)
        String baseSql,                  // Validated SQL without top-level LIMIT/OFFSET (stabilized if eligible)
        @Nullable String baseExplanation,
        String language,                 // "en" or "ar"
        int defaultPageSize,             // Active stride (e.g. 10 for "Top 10", 100 default)
        int currentOffset,               // Offset of last returned page
        int lastReturnedCount,           // Row count of last returned page
        @Nullable Long totalRowCount,    // Advisory total from Turn 1 (or exact when exhausted)
        boolean hasMore,
        boolean scalarAggregate,         // true when SqlLimits.isScalarAggregate(rootSql)
        boolean explicitRowLimit,        // true when user asked for explicit top-N (e.g. "Top 10")
        boolean orderDeterministic,
        int consecutivePages,            // Atomically incremented for MCP agent budget
        long createdAtMillis,
        long expiresAtMillis
) {}
```

### 8.2 Opaque Capability Cursor Token Format (`v1`)

Clients (Angular Studio, REST callers, MCP agents) receive an opaque base64url string for `nextCursor` / `prevCursor`:

```text
v1.<base64url(cursorId|targetOffset|targetLimit)>
```

- **Why a 128-bit CSPRNG capability token instead of per-JVM HMAC (D4):**
  - `cursorId` has 128 bits of `SecureRandom` entropy (unguessable) and is always resolved via `(scopeKey, cursorId)` in `PaginationCursorStore` — a token belonging to User A can never resolve under User B's `scopeKey`.
  - Contains **zero** SQL, table names, column names, or literals — preserving `nabeh.mcp.include-sql=false`.
  - **Idempotent:** `targetOffset` and `targetLimit` are encoded in the token, so retrying the same `nextCursor` always fetches the same slice.
  - **Server-side bounds & guardrails:** `targetOffset` (`0 <= offset < maxOffset`) and `targetLimit` (`1 <= limit <= maxRows`) are strictly validated server-side; `consecutivePages` is incremented atomically server-side; `SqlGuard` + `EXPLAIN` always run live.
  - **Multi-replica safe with zero secret config:** Works seamlessly across Kubernetes pods and rolling restarts, and allows `NabehMcpTools` to mint an adjusted `nextCursor` at `offset + shown` after `maxResultBytes` truncation without shared secret plumbing.
  - **Clean `400` vs `410` semantics:** Malformed tokens or out-of-bounds offsets/limits throw `InvalidCursorException` (`400 INVALID_CURSOR`). Any syntactically valid `v1` token not found under the caller's `scopeKey` (expired via TTL, evicted via LRU, cleared by `clear-context`, or belonging to another caller) throws `CursorExpiredException` (`410 CURSOR_EXPIRED`), revealing nothing about other callers (matching `chat-history.md` D14).

### 8.3 Store Implementations & Atomic Concurrency (`PaginationCursorStore`)

```java
@NullMarked
public interface PaginationCursorStore {
    void save(PaginationCursorRecord record, boolean markActive);
    Optional<PaginationCursorRecord> findActive(String scopeKey, String conversationId);
    Optional<PaginationCursorRecord> findById(String scopeKey, String cursorId);
    /**
     * Atomically advances position and increments consecutivePages, returning the updated consecutivePages count
     * (or -1 if the cursor expired/was deleted concurrently).
     */
    int advancePosition(String scopeKey, String cursorId, int newOffset, int returnedCount,
                        int pageSize, @Nullable Long totalRowCount, boolean hasMore,
                        boolean updateActivePosition, long newExpiresAtMillis);
    void clearConversation(String scopeKey, String conversationId);
    int deleteExpired(long nowEpochMillis, int batchLimit);
}
```

| `nabeh.continuation.store` (`String`) | Implementation | Behavior & Concurrency |
|---|---|---|
| `auto` (default) | Resolves from `nabeh.memory.store` (`MEMORY` → in-memory, `JDBC` → JDBC, `REDIS` → Redis) | Zero extra config for single-node or Compose/Kubernetes deployments. (`String` property matching `Audit` and `ChatHistory`, since `NabehStoreType` has only `MEMORY, JDBC, REDIS`.) |
| `memory` | `InMemoryPaginationCursorStore` | Bounded `LinkedHashMap` LRU (`max-entries`, default `2000`) guarded by `ReentrantLock` with TTL (`nabeh.continuation.ttl`, defaulting to `nabeh.memory.expire-after` = `2h`). |
| `redis` | `RedisPaginationCursorStore` | Stores each cursor as a **Redis Hash** `nabeh:cursor:id:{scopeKey}:{cursorId}` with TTL. `advancePosition` runs an atomic Lua script (`HINCRBY consecutivePages 1`, `HSET`, `PEXPIRE`), eliminating lost increments under parallel MCP tool calls. Tracks active pointer `nabeh:cursor:active:{scopeKey}:{convHash}` and a **bounded** conversation cursor list `nabeh:cursor:conv:{scopeKey}:{convHash}` (`RPUSH` + `LTRIM -20 -1` + `EXPIRE`) so old keys never accumulate unboundedly. |
| `jdbc` | `JdbcPaginationCursorStore` | Uses `NabehPersistenceDataSources.shared()`. `advancePosition` executes a single atomic `UPDATE ... SET consecutive_pages = consecutive_pages + 1, ... WHERE scope_key = ? AND cursor_id = ? AND expires_at > ?`. Cleaned periodically by `ContinuationCursorRetention` (scheduled hourly daemon sweeping expired rows in batches of 500, mirroring `AskAuditRetention` / `ChatHistoryRetention`). |

**Liquibase & Persistence Validation Integration:**
- Add `009-continuation-cursors.yaml` (context: `continuation-jdbc`) and `010-chat-history-continuation.yaml` (context: `chat-jdbc`) to `db.changelog-master.yaml`, plus matching `classpath:db/sql/` scripts.
- Update `NabehLiquibaseAutoConfiguration.buildContextFilter` to add `continuation-jdbc` when `nabeh.continuation.enabled=true` and resolved store is `jdbc`.
- Update `NabehPersistenceValidator` to require Spring Data Redis / Lettuce classes when resolved store is `redis` and reject conflicting custom `PaginationCursorStore` beans when `store=jdbc` or `store=redis`.

### 8.4 JDBC DDL (`009-continuation-cursors.yaml` & `010-chat-history-continuation.yaml`)

**`nabeh_pagination_cursor` (using `${text.medium.type}` and `${boolean.type}` from `db.changelog-master.yaml` — avoiding InnoDB 65,535-byte row-size limits and wide-CTE truncation):**

```sql
-- PostgreSQL / H2 (MySQL/MariaDB substitutes MEDIUMTEXT and TINYINT(1), ENGINE = InnoDB)
CREATE TABLE IF NOT EXISTS nabeh_pagination_cursor (
    cursor_id           VARCHAR(64)   NOT NULL PRIMARY KEY,
    scope_key           CHAR(64)      NOT NULL,
    conversation_id     VARCHAR(128)  NULL,
    is_active           BOOLEAN       NOT NULL,
    root_question       TEXT          NOT NULL,
    root_sql            TEXT          NOT NULL,
    base_sql            TEXT          NOT NULL,
    base_explanation    TEXT          NULL,
    language            VARCHAR(8)    NOT NULL,
    default_page_size   INT           NOT NULL,
    current_offset      INT           NOT NULL,
    last_returned_count INT           NOT NULL,
    total_row_count     BIGINT        NULL,
    has_more            BOOLEAN       NOT NULL,
    scalar_aggregate    BOOLEAN       NOT NULL DEFAULT FALSE,
    explicit_row_limit  BOOLEAN       NOT NULL DEFAULT FALSE,
    order_deterministic BOOLEAN       NOT NULL,
    consecutive_pages   INT           NOT NULL DEFAULT 0,
    created_at          TIMESTAMP(6)  NOT NULL,
    expires_at          TIMESTAMP(6)  NOT NULL
);

CREATE INDEX IF NOT EXISTS nabeh_pagination_cursor_active
    ON nabeh_pagination_cursor (scope_key, conversation_id, is_active);

CREATE INDEX IF NOT EXISTS nabeh_pagination_cursor_expires
    ON nabeh_pagination_cursor (expires_at);
```

**`nabeh_chat_message` additive migration (`010-chat-history-continuation.yaml`, context `chat-jdbc`):**

```sql
ALTER TABLE nabeh_chat_message
    ADD COLUMN is_continuation BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE nabeh_chat_message
    ADD COLUMN pagination_json TEXT NULL;
```
*(MySQL/MariaDB uses `TINYINT(1) NOT NULL DEFAULT 0` and `MEDIUMTEXT NULL`.)*

### 8.5 Lifecycle Synchronization (Memory, Clear Context, Chat History, Delete)

`ChatRecords.StoredTurn` gains `boolean continuation` and `@Nullable String paginationJson` (preserving a backward-compatible 12-arg constructor). `ChatHistoryStore` adds `Optional<StoredTurn> latestInContextTurn(CallerScope scope, String conversationId)` implemented in **both** `JdbcChatHistoryStore` and `InMemoryChatHistoryStore` (respecting `contextClearedAt` and `outcome = 'SUCCESS'`, **without** filtering out `is_continuation = TRUE`).

| Event | Effect on `NabehConversationMemory` | Effect on `PaginationCursorStore` | Effect on `NabehChatHistory` |
|---|---|---|---|
| **Normal ask succeeds (stateful `conversationId != null`, ANY `hasMore`)** | `addTurn(...)` | **Always** `save(record, markActive = true)` — even when `hasMore == false` or `scalarAggregate == true`! Deactivates any earlier query's active cursor so a subsequent `"more"` never bleeds through Turn 1's table after Turn 2's scalar/short result. | Persists turn (`is_continuation = false`, `pagination_json` populated). |
| **Normal ask succeeds (stateless `conversationId == null`)** | Unchanged | `save(record, markActive = false)` **only** when `hasMore == true` OR `canRecommendReport()` (enabling `nextCursor` and zero-LLM `reportCursor` without storing dead cursors for 1-row stateless scalars). | Not stored (existing rule). |
| **Typed `"more"` / `"المزيد"` with active cursor** | **Unchanged** (no turn pushed — prevents evicting Turn 1!) | `advancePosition(...)` atomically updates `currentOffset`, `hasMore`, `consecutivePages`, TTL. | Persists turn (`is_continuation = true`, `pagination_json` updated with latest `currentOffset` and `hasMore`). |
| **Typed `"more"` with `no_context` on brand-new chat** | Unchanged | Unchanged | **Skipped** (`X-Nabeh-Chat-History: skipped`) — does NOT create a garbage chat titled `"more"` or invoke `ChatTitleNamer`! |
| **Inline UI button (`POST /api/ask/page`)** | **Unchanged** | `advancePosition(...)` (updates `currentOffset` only if `cursorId` is the active cursor; always increments `consecutivePages`). | **Not written** to `nabeh_chat_message` (no chat-bubble spam); **DOES** write `AskAudit`. |
| **Clear context (`POST /api/chats/{id}/clear-context` or `DELETE /nabeh/api/memory/{id}`)** | `memory.clear(key)` | `cursorStore.clearConversation(scopeKey, conversationId)` (wired directly in **both** `NabehChatHistory.clearContext` and `NabehChatController.clearMemory`!). | Sets `context_cleared_at` as today. |
| **Delete chat (`DELETE /api/chats/{id}`)** | `memory.clear(key)` | `cursorStore.clearConversation(scopeKey, conversationId)` | Deletes chat + tombstone as today. |
| **Reopen chat (`POST /api/chats/{id}/continue`)** | `seedTurns` filters **`AND is_continuation = FALSE`** (in both JDBC & In-Memory stores) so Turn 1..5 prompt history is never crowded out by `"more"` turns | Calls **`latestInContextTurn`** (which includes `is_continuation = TRUE` turns!) to restore the active `PaginationCursorRecord` at its **exact latest `currentOffset`** and `hasMore`/`scalarAggregate` state — so reopening after Page 3 and typing `"more"` yields Page 4, not Page 2! | Reopened cards mark `fromHistory = true` (see §11.1). |
| **New analytical follow-up (`"filter by Cairo"`)** | `addTurn(...)` (LLM sees clean Turn 1 SQL!) | `save(newRecord, markActive = true)` marks old cursor `is_active = false` while keeping old `cursorId` valid until TTL for older UI cards. | Persists turn (`is_continuation = false`). |

---

## 9. Public API, REST/SSE, Report Handoff, and MCP Contracts

### 9.1 `nabeh-api` Records & Exceptions (Zero Framework / Zero Jackson Dependencies)

All `nabeh-api` types remain pure Java 25 `@NullMarked` records with zero Jackson or Spring annotations (matching `ReportRequest.java`; JSON annotations stay in starter/MCP DTOs using Jackson 3 `tools.jackson.*`).

#### `AskRequest` — **Unchanged (`question` stays strictly `@NonNull` and non-blank!)**
No nullable `question` relaxation; existing callers, `DefaultSqlPlanner`, `AskAudit`, and `NabehChatHistory` keep their non-null invariant intact.

#### `PageRequest` (new record in `io.github.nabehhq.nabeh.api`)
```java
@NullMarked
public record PageRequest(
        String cursor,
        @Nullable Integer pageSize,
        @Nullable Boolean synthesizeAnswer
) {
    public PageRequest {
        Objects.requireNonNull(cursor, "cursor must not be null");
        if (cursor.isBlank()) {
            throw new IllegalArgumentException("cursor must not be blank");
        }
    }

    public PageRequest(String cursor) {
        this(cursor, null, null);
    }
}
```

#### `PageInfo` (new record in `io.github.nabehhq.nabeh.api`)
```java
@NullMarked
public record PageInfo(
        int offset,                       // 0-based start index of returned rows
        int limit,                        // page size applied
        int page,                         // 1-based page number: (offset / max(1, limit)) + 1
        boolean hasMore,                  // true if at least one more row exists beyond this page
        @Nullable String nextCursor,      // opaque v1 capability token for next page; null when !hasMore or capReached
        @Nullable String prevCursor,      // opaque v1 capability token for previous page; null when offset == 0
        boolean continuation,             // true when served via continuation fast-path or fetchPage
        @Nullable String continuationAction, // "NEXT_PAGE", "NEXT_N", "PREV_PAGE", "GOTO_PAGE", "SHOW_ALL", "CURSOR"
        @Nullable String rootQuestion,    // original Turn 1 question (preserves Save/Schedule/Export/Feedback)
        @Nullable String rootSql,         // clean Turn 1 sanitized SQL (keeps explicit LIMIT N; no OFFSET; matches cache)
        boolean explicitRowLimit,         // true when rootQuestion requested explicit top-N (guides Save checkbox & Report)
        @Nullable String reportCursor,    // opaque v1 cursor for zero-LLM full-report handoff (populated from Turn 1 when eligible)
        boolean capReached,               // true when interactive max-offset ceiling prevents further paging
        boolean reportRecommended         // true ONLY when cap/overflow hit AND report.enabled && dialect != H2
) {}
```

#### `QueryResult` (extended with `@Nullable PageInfo pagination`)
- All existing constructors remain intact and delegate with `pagination = null`.
- Add `withPagination(@Nullable PageInfo pagination)`.

#### `NabehService` (extended with backward-compatible `default` `fetchPage` methods)
```java
default QueryResult fetchPage(PageRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
        QueryCancellation cancellation, AskOrigin origin) {
    throw new UnsupportedOperationException("Cursor pagination is not supported by this NabehService implementation");
}
```
*(Plus convenience overloads matching `ask(...)`.)*

#### Domain Exceptions (`nabeh-api`)
- `InvalidCursorException extends NabehException` (`code = "INVALID_CURSOR"`) — malformed token, invalid bounds, or unsupported version.
- `CursorExpiredException extends NabehException` (`code = "CURSOR_EXPIRED"`) — valid `v1` token not found under caller's `scopeKey` (expired TTL, LRU evicted, cleared context, or wrong caller).
- `PaginationBudgetExceededException extends NabehException` (`code = "PAGINATION_BUDGET_EXCEEDED"`) — MCP consecutive-page budget exceeded.

### 9.2 REST & SSE Endpoints (`NabehChatController` & `NabehReportController`)

| Method | Path | Contract & Behavior |
|---|---|---|
| `POST` | `/nabeh/api/ask` | Unchanged `AskHttpRequest` (`question` required). Typed `"more"` / `"المزيد"` hits `ContinuationService` fast-path and returns `200 OK` with `QueryResult` + `pagination`. |
| `POST` | `/nabeh/api/ask/stream` | Same over SSE (`VALIDATE`, `EXPLAIN`, `EXECUTE`, `ANSWER` stage events + `result` + `chat-history`). |
| `POST` | `/nabeh/api/ask/page` | Dedicated synchronous inline pagination endpoint accepting `PageHttpRequest(String cursor, @Nullable Integer pageSize, @Nullable Boolean synthesizeAnswer)`. Calls `nabehService.fetchPage(..., AskOrigin.REST)`. **Does NOT** append a chat bubble to `nabeh_chat_message`; **DOES** record `AskAudit` (using `record.rootQuestion()`, or `"[cursor]"` if cursor lookup fails before resolution). |
| `POST` | `/nabeh/api/reports` | `ReportDtos.CreateRequest` and `ReportRequest` gain optional `@Nullable String cursor` (accepting `reportCursor` or any valid `v1` cursor, populated starting on **Turn 1** whenever `report.enabled && dialect != H2`). When `cursor` is provided, `ReportGenerationService.admitFromCursor(...)` extracts `cursorId` via `CursorTokenCodec`, resolves `(scopeKey, cursorId)`, selects `record.explicitRowLimit() ? record.rootSql() : record.baseSql()` (matching `DefaultSqlPlanner`'s explicit top-N rule!), validates live via `SqlGuard` (`QueryMode.REPORT`) and `EXPLAIN`, and streams the full report directly with **0 LLM calls** (mirroring `admitSavedQuery`). |

**Explicit Exception Mapping (`NabehChatControllerAdvice`, `NabehChatController` SSE handler, and `McpErrorMapper`):**

| Condition | REST HTTP Status | Error Code | SSE / MCP Handling |
|---|---|---|---|
| `InvalidCursorException` | `400 Bad Request` | `INVALID_CURSOR` | Safe message `"The pagination cursor is invalid"`; MCP `retryable=false` with hint to re-run the question. |
| `CursorExpiredException` | `410 Gone` | `CURSOR_EXPIRED` | Safe message `"This pagination session expired. Re-run the question to browse again."`; MCP `retryable=false` with hint to re-issue `ask` with the original question. |
| `PaginationBudgetExceededException` | `429 Too Many Requests` | `PAGINATION_BUDGET_EXCEEDED` | MCP `retryable=false` with hint to summarize findings, narrow filters/aggregate, or ask the user before continuing. |
| Typed `"more"` when `no_context` / `exhausted` / `already_first_page` | `200 OK` | — | Graceful bilingual conversational `QueryResult` (`rows=[]`, deterministic `answer`), matching ChatGPT/Claude/Gemini UX. |
| Live `SqlGuard` / `EXPLAIN` rejection on paginated SQL | `422 Unprocessable Entity` | `GUARD_REJECTED` / `EXPLAIN_RUNAWAY_SCAN` | Existing guard error mapping. |

### 9.3 MCP Agent Tool Surface (`nabeh-mcp`)

#### Updated `ask` Tool (`NabehAskTool` & `NabehMcpTools`)
- **Parameters:**
  - `question` (`required = false`): `"Question in Arabic or English. Omit when passing cursor to fetch another page; do not pass both. Always paginate using cursor = nextCursor rather than sending 'more'."`
  - `timezone`, `conversationId`, `maxRows`, `synthesizeAnswer` (existing)
  - **`cursor`** (`required = false`): `"Opaque pagination cursor (nextCursor or prevCursor) returned by a prior ask call to fetch the next/previous page without re-planning SQL. Works with or without conversationId."`
- **Dispatch Validation:**
  - Neither `question` nor `cursor` provided → `INVALID_REQUEST` (`"Provide either question or cursor."`).
  - **Both** non-blank `question` and non-blank `cursor` provided → `INVALID_REQUEST` (`"Provide either question or cursor, not both."`) so agents never silently ignore a new question by leaving a stale `cursor` attached.
  - `cursor` provided → invokes `nabehService.fetchPage(new PageRequest(cursor, maxRows, effectiveSynth), scope, ..., AskOrigin.MCP)`.
- **Tool Description Update:** Explicitly instructs external agents (Claude, ChatGPT, Gemini, Cursor):
  > *"When `hasMore` is true, the returned rows are only the current page (`offset`..`offset+rowCount-1`). Never claim a truncated page is the complete dataset. Always pass `cursor = nextCursor` (omitting `question`) to fetch the next page, or narrow/aggregate the query. Do not paginate blindly past a few pages; ask the user before fetching more."*

#### Updated `AskToolResult` (Jackson 3 `@JsonInclude(NON_NULL)` in `nabeh-mcp`)
```java
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AskToolResult(
        @Nullable String answer,
        @Nullable String sql,          // omitted when nabeh.mcp.include-sql=false (rootSql/baseSql are NEVER exposed separately)
        @Nullable String explanation,
        @Nullable String language,
        List<ColumnMeta> columns,
        List<Map<String, Object>> rows,
        int rowCount,
        @Nullable Long totalRowCount,
        boolean truncated,
        @Nullable Integer offset,
        @Nullable Integer limit,
        @Nullable Boolean hasMore,
        @Nullable String nextCursor,
        @Nullable String prevCursor,
        @Nullable String continuationHint,
        List<String> warnings
) {}
```

#### MCP Byte-Cap Alignment, Stride Preservation & Zero-Progress Loop Prevention
In `NabehMcpTools.toPreview(QueryResult result, @Nullable Integer requestedRows)`:
- Let `shown = capRowsByBytes(result.rows(), min(cap, result.rows().size()), warnings)`.
- **Zero-progress guard (`shown == 0 && result.rowCount() > 0`):** Row 0 alone exceeded `nabeh.mcp.max-result-bytes`. Force `hasMore = false`, `nextCursor = null`, and `continuationHint = "First row exceeded max-result-bytes; select fewer or narrower columns rather than paginating."` — **prevents infinite `offset + 0` loops!**
- **Partial byte-cap (`0 < shown < result.rowCount()`):**
  - Re-encode `nextCursor` at **`offset + shown` while preserving the full requested stride `pageInfo.limit()`**: `CursorTokenCodec.encode(cursorId, offset + shown, pageInfo.limit())` (NEVER shrink `targetLimit` down to `shown`, or two oversized rows would permanently shrink Page 2+ to 2 rows/fetch and burn the 5-page budget in 10 rows!). Set `hasMore = true`.
  - If `conversationId != null`, also call `continuationService.syncServedRows(scope, cursorId, offset, shown)` so even if a human client later sends `"more"` on that `conversationId` instead of `cursor`, it resumes at `offset + shown` without skipping rows.
- **MCP Consecutive-Page Budget:** Controlled by `nabeh.mcp.pagination.max-consecutive-pages` (default `5`, `0` = unlimited). Enforced atomically via `advancePosition`'s returned `consecutivePages` counter: page `5` succeeds with a summary `continuationHint`; page `6` throws `PaginationBudgetExceededException`.

---

## 10. Deterministic Bilingual Answer Synthesis

When `nabeh.answer.enabled=true` and `synthesizeAnswer != false` on a continuation turn (`nabeh.continuation.synthesize-answer=false` default), `ContinuationAnswerFormatter` produces instant, zero-LLM summaries in the resolved language (continuation utterance language first, falling back to parent query language for symbol-only inputs or `PageRequest` calls):

| Case | English (`en`) | Arabic (`ar`) |
|---|---|---|
| **Middle page (`hasMore=true`, total known)** | `Showing rows 101–200 of 487. Say "more" or "next" to view the next batch.` | `عرض الصفوف 101–200 من أصل 487. اكتب «المزيد» أو «التالي» لعرض الدفعة التالية.` |
| **Middle page (`hasMore=true`, total unknown)** | `Showing rows 101–200 (more rows available). Say "more" or "next" to continue.` | `عرض الصفوف 101–200 (توجد نتائج إضافية). اكتب «المزيد» أو «التالي» للمتابعة.` |
| **Final page (`hasMore=false`)** | `Showing the final 87 rows (401–487 of 487).` | `عرض آخر 87 صفاً (الصفوف 401–487 من أصل 487).` |
| **Already exhausted** | `All 487 matching rows have already been displayed.` | `تم عرض جميع النتائج المطابقة (487 صفاً) بالفعل.` |
| **Scalar query exhausted** | `The previous query returned a single summary value; there are no additional rows to display.` | `أرجع الاستعلام السابق قيمة ملخصة واحدة؛ لا توجد صفوف إضافية للعرض.` |
| **Already at Page 1 (`PREV_PAGE`)** | `You are already on the first page (rows 1–100).` | `أنت بالفعل في الصفحة الأولى (الصفوف 1–100).` |
| **No active query** | `There is no active query result in this conversation to continue. Ask a question first.` | `لا توجد نتائج استعلام سابقة في هذه المحادثة للمتابعة. اطرح سؤالاً أولاً.` |
| **Ceiling / `SHOW_ALL` overflow (reports enabled & non-H2)** | `Showing rows 9,901–10,000 of 48,320. Interactive chat is capped at 10,000 rows — run a full report (CSV/XLSX) to export all rows.` | `عرض الصفوف 9,901–10,000 من أصل 48,320. الحد الأقصى للعرض التفاعلي هو 10,000 صف — يمكنك تصدير تقرير كامل (CSV/XLSX) للحصول على جميع النتائج.` |
| **Ceiling / `SHOW_ALL` overflow (reports disabled or H2)** | `Showing rows 9,901–10,000 of 48,320. Interactive chat is capped at 10,000 rows — narrow your filters or aggregate the query to inspect more data.` | `عرض الصفوف 9,901–10,000 من أصل 48,320. الحد الأقصى للعرض التفاعلي هو 10,000 صف — يمكنك تضييق شروط البحث أو تجميع النتائج لعرض بيانات أكثر.` |

---

## 11. Studio Web UI / UX (`nabeh-spring-boot-starter/src/main/webapp`)

### 11.1 Inline Table Pagination & Virtual Scrolling (`assistant-message` & `data-table`)

Building directly on the existing `result-foot` bar (`assistant-message.component.html` lines 213–224):

```text
┌────────────────────────────────────────────────────────────────────────────┐
│  [Table 200] [SQL mysql] [Trace 34ms]              🔍  [Export ▾]  [⤢]    │
├────────────────────────────────────────────────────────────────────────────┤
│  #  │ shipment_id │ origin │ destination │ status     │ amount             │
│  1  │ SHP-1001    │ Cairo  │ Dubai       │ DELIVERED  │ 1,450.00           │
│ ... │ ...         │ ...    │ ...         │ ...        │ ...                │
│ 200 │ SHP-1200    │ Cairo  │ Riyadh      │ IN_TRANSIT │ 890.00             │
├────────────────────────────────────────────────────────────────────────────┤
│ Showing 1–200 of 487 rows          [Load next 100]  [Run full report]      │
└────────────────────────────────────────────────────────────────────────────┘
```

- **Inline `Load next {{ res.pagination.limit }}` button** (shown when `!message.fromHistory && res.pagination?.hasMore && !res.pagination?.capReached`):
  - Calls `POST /nabeh/api/ask/page` with `{ cursor: res.pagination.nextCursor }`.
  - Disables button + shows inline spinner (`Loading…`) while in flight (state locking).
  - **Appends** newly fetched rows onto `message.result.rows`, updates `rowCount` (`loadedCount`), and replaces `message.result.pagination` with the returned `PageInfo` — **without overwriting `message.result.sql` for Save/Schedule!**
  - **PrimeNG 20 Virtual Scrolling & Performance (D12):**
    - Configure `<p-table>` with `[scrollable]="true"`, explicit `[scrollHeight]="scrollHeight"` (default `'380px'`, `'60vh'` when expanded), `[virtualScroll]="sortedRows().length > 200"`, and `[virtualScrollItemSize]="38"` (matching the CSS row height so PrimeNG `^20.4.0` never collapses the viewport to `0px`).
    - **Memoize `DataTableComponent` hot paths:** Replace the per-cell `isNumeric(col)` full-array scan (`O(rows * cols)` per cell) and getter-based `sortedRows` with Angular `computed()` signals: `numericColumns` (sampled once on the first 100 rows whenever `columns`/`rows` change) and memoized `sortedRows`.
  - **Accurate `#` Row Numbers on Continuation Bubbles:** Add `@Input() startOffset = 0` on `DataTableComponent` (`0` for Turn 1 / inline-appended cards; `res.pagination?.offset ?? 0` for standalone typed `"more"` bubbles) and render `{{ startOffset + i + 1 }}` so rows `101–200` display `# 101..200`, not `1..100`.
- **Preserving Save, Schedule, Export, Feedback & Regenerate:**
  - `<nabeh-sql-card>` receives `[sql]="res.pagination?.rootSql ?? res.sql"`, `[question]="res.pagination?.rootQuestion ?? message.questionForFeedback"`, and `[explicitRowLimit]="res.pagination?.explicitRowLimit ?? false"`.
    - `SqlCardComponent` keeps its existing *"Include all rows — remove LIMIT n"* toggle, defaulting `includeLimit` to `!explicitRowLimit` (so `"Top 10"` preserves `LIMIT 10` by default while a server-injected preview `LIMIT 100` offers stripping by default), and **NEVER** saves `OFFSET 300` or `"more"`!
    - Thumbs-down negative feedback submits `(rootQuestion, rootSql)`, matching the exact `sanitizedSql` key in `NabehQueryCache` so cache eviction actually works!
    - When `res.sql !== rootSql`, the SQL tab shows a secondary `"Page SQL (LIMIT/OFFSET)"` toggle for full transparency.
  - Clicking **Run full report** (from Turn 1 onward!) passes `res.pagination?.reportCursor` (when present) to `POST /nabeh/api/reports` for zero-LLM full-data streaming, falling back to `rootQuestion` only when no cursor exists.
- **Reopened `ChatHistory` Cards (`message.fromHistory = true`):**
  - Historical cards carry a 20-row stored snapshot (`chat-history.md` NG4) from an earlier session. To avoid silently stitching yesterday's 20 cached rows onto today's live row 21+, **disable inline row appending** on `fromHistory` cards; display a subtle note (`Stored preview`) and allow either typing `"more"` / `"المزيد"` in the composer (using the cursor restored at the exact latest offset by `continueChat` for a clean live continuation card) or clicking **Regenerate** for a fresh live query.
- **Ceiling / Escalation State:**
  - When `capReached && reportRecommended`: replace `Load next` with an info badge (`Interactive limit reached`) and promote **`Run full report`** to primary.
  - When `capReached && !reportRecommended` (reports off or H2): display `Interactive limit reached — narrow filters to see more.`
- **Expired Cursor Recovery (`410 CURSOR_EXPIRED`):**
  - Displays a calm inline hint (`Session expired`) with a **`Re-run query`** button bound to `rootQuestion`.

### 11.2 Dynamic Contextual Follow-Up Chips (Gemini / ChatGPT Pattern)

Directly beneath the **latest** live assistant message (hidden while streaming and removed once the user sends a new message):

- When `hasMore && !capReached` (dynamic stride `N = res.pagination.limit`, honoring D10 — e.g. `10` for `"Top 10"`, `100` for default):
  - English (`language !== 'ar'`): `[ Show next {{ N }} ]` · *(if `canExport`)* `[ Export full report ]`
  - Arabic (`language === 'ar'`, `dir="rtl"`): `[ عرض {{ N }} إضافية ]` · *(if `canExport`)* `[ تصدير تقرير كامل ]`

### 11.3 TypeScript Model Updates (`nabeh.models.ts`)

```typescript
export interface PageInfo {
  offset: number;
  limit: number;
  page: number;
  hasMore: boolean;
  nextCursor?: string | null;
  prevCursor?: string | null;
  continuation: boolean;
  continuationAction?: string | null;
  rootQuestion?: string | null;
  rootSql?: string | null;
  explicitRowLimit?: boolean;
  reportCursor?: string | null;
  capReached: boolean;
  reportRecommended: boolean;
}

export interface QueryResult {
  // ... existing fields unchanged ...
  pagination?: PageInfo | null;
}

export interface ChatMessage {
  // ... existing fields unchanged ...
  fromHistory?: boolean;
}
```

---

## 12. Collaborator Architecture & Java 25 Maintainability

To stop constructor telescoping on `DefaultNabehService` (already 24 constructor overloads / 1,182 lines):

1. **`DefaultNabehService.Builder`:** Add a fluent builder on `DefaultNabehService`; keep all existing constructors delegating to the builder for 100% backward compatibility, and wire new collaborators (`ContinuationService`) exclusively through the builder in `NabehPipelineConfiguration`.
2. **`ContinuationService` (`nabeh-spring-boot-starter`):** Owns Stage 0a intent classification, `PaginationCursorStore` coordination, `SqlLimits`/`SqlPaginator` rewriting, live `SqlGuard` + `EXPLAIN` + `ReadOnlyQueryExecutor` execution, deterministic bilingual `ContinuationAnswerFormatter`, and Turn 1 cursor persistence.
3. **Java 25 Sealed Outcomes:**
   ```java
   public sealed interface ContinuationOutcome
           permits ContinuationOutcome.PageServed,
                   ContinuationOutcome.BoundaryNotice,
                   ContinuationOutcome.PassThroughToPlanner {
       record PageServed(QueryResult result, String rootQuestion, String action) implements ContinuationOutcome {}
       record BoundaryNotice(QueryResult result, String reason, boolean skipHistoryCreation) implements ContinuationOutcome {}
       record PassThroughToPlanner() implements ContinuationOutcome {}
   }
   ```
   Exhaustive pattern-matching `switch` in `DefaultNabehService.ask` guarantees every continuation branch is handled cleanly at compile time.

---

## 13. Configuration Properties

New nested group `Continuation` on `NabehProperties` under prefix `nabeh.continuation`:

| Property | Type | Default | Description |
|---|---|---|---|
| `nabeh.continuation.enabled` | `boolean` | `true` | Master toggle for conversational continuation and cursor pagination. |
| `nabeh.continuation.store` | `String` (`auto \| memory \| jdbc \| redis`) | `auto` | Cursor persistence backend. `auto` mirrors `nabeh.memory.store`. |
| `nabeh.continuation.lexicon` | `String` | `classpath:nabeh/continuation-lexicon.yaml` | Path/resource for bilingual continuation word lists. |
| `nabeh.continuation.extra-phrases` | `List<String>` | `[]` | Additional custom English or Arabic phrases mapped to `NEXT_PAGE`. |
| `nabeh.continuation.max-offset` | `int` | `10000` | Interactive pagination row-offset ceiling; past this, recommend Report Export (when available). |
| `nabeh.continuation.max-entries` | `int` | `2000` | Maximum cached cursors for `store=memory` (LRU eviction). |
| `nabeh.continuation.ttl` | `Duration` | *(defaults to `nabeh.memory.expire-after`, `2h`)* | Idle cursor expiration duration. |
| `nabeh.continuation.sweep-interval` | `Duration` | `1h` | Background TTL cleanup cadence for `store=jdbc`. |
| `nabeh.continuation.stabilize-order` | `boolean` | `true` | Append deterministic PK tie-breaker on eligible single-table `PlainSelect` queries inside `DefaultSqlPlanner`. |
| `nabeh.continuation.synthesize-answer` | `boolean` | `false` | When `false`, use instant deterministic bilingual range summaries instead of LLM Stage 6 synthesis on continuation turns. |
| `nabeh.mcp.pagination.max-consecutive-pages` | `int` | `5` | Consecutive continuation page budget per cursor for MCP agent callers (`0` = unlimited). |

---

## 14. Security, Privacy & Multi-Tenancy

1. **Tenant & Actor Isolation (`CallerScope`):** Every cursor record stores `scope_key = sha256(tenant_id + 0x00 + actor_id)`. Every lookup (`findActive`, `findById`, `advancePosition`) filters on `scope_key`. Cross-user cursor replay returns `410 CURSOR_EXPIRED` — indistinguishable from an expired cursor, preventing cross-tenant probing.
2. **Live `SqlGuard` Re-Validation (`422`):** Every paginated execution and every cursor-based report export re-validates SQL against the **live** `SemanticModel` (`denyColumns`, table allow-list, function deny-list, locking clauses, single-statement SELECT). Policy tightenings take effect immediately.
3. **Live `EXPLAIN` Dry-Run Guard:** Paginated queries with deep offsets still run `ExplainPlanAnalyzer` against `nabeh.query.max-estimated-rows` (default `100,000`), preventing runaway scans.
4. **No SQL Disclosure in Cursors:** Opaque `v1` capability tokens contain only `(cursorId, targetOffset, targetLimit)`. Zero table names, column names, or filter literals appear in the token, preserving `nabeh.mcp.include-sql=false`.
5. **No Cache Pollution:** Continuation requests and `fetchPage` calls never touch `NabehQueryCache` (L1 or L2).
6. **Concurrency & Rate Limiting:** Database-executing continuations acquire `concurrencyLimiter` permits (and MCP continuations count against `McpRateLimiter` and atomic `max-consecutive-pages`), while zero-DB boundary replies (`no_context`, `exhausted`, `already_first_page`) consume no DB slot.
7. **CSRF & Auth:** `POST /nabeh/api/ask/page` lives under `/nabeh/api/**` with full session authentication and `X-XSRF-TOKEN` CSRF protection.

---

## 15. Observability (Metrics, Audit & OpenTelemetry)

### 15.1 Micrometer Metrics

- **`nabeh.continuation.requests`** (Counter):
  - Tags: `action` (`next_page`, `next_n`, `prev_page`, `goto_page`, `show_all`, `cursor`), `outcome` (`success`, `exhausted`, `no_context`, `cap_reached`, `invalid_cursor`, `expired_cursor`, `budget_exceeded`, `error`), `channel` (`rest`, `mcp`, `internal`).
  - *(Never tag with `actorId`, `tenantId`, or `conversationId` — preserves low cardinality per `opentelemetry.md`.)*
- **`nabeh.stage.{validate,explain,execute,answer}`**: Recorded normally for DB-executing continuations (`INTERPRET`, `PLAN`, `GENERATE` remain `0` / skipped, matching cache-hit semantics).
- **`nabeh.asks`**: Existing tags (`outcome`, `fastMode`, `language`) preserved unchanged for DB-executing asks; **do NOT increment `nabeh.asks` (`outcome=success`) on zero-DB `BoundaryNotice` turns** (`no_context`, `exhausted`, `already_first_page`), keeping query SLIs clean since those are already counted in `nabeh.continuation.requests`.

### 15.2 OpenTelemetry Spans

- Every `nabeh.ask` span carries the low-cardinality boolean key **`continuation=true|false`** (explicitly `continuation=false` on normal asks for consistent trace filtering), plus `continuation.action=<action>` and `continuation.outcome=<outcome>` when `continuation=true`.
- Child spans opened only for stages that actually run (`VALIDATE`, `EXPLAIN`, `EXECUTE`, `ANSWER`), with existing `include-statement` redaction rules.

### 15.3 Ask Audit (`nabeh_ask_audit`)

- Every continuation request (both typed chat turns and `POST /api/ask/page`) writes a standard `AskAuditRecord` with a guaranteed non-null `question` (the typed utterance for chat turns; `record.rootQuestion()` or `"[cursor]"` on early token failure for `fetchPage`), executed paginated SQL, row count, stage timings, `origin`, and `conversationId`.

---

## 16. Implementation Roadmap (Phased Delivery)

1. **Phase 1 — Core Contracts & Engine (`nabeh-api` + `nabeh-core`):**
   - Add `PageRequest`, `PageInfo` (with `rootQuestion`, `rootSql`, `explicitRowLimit`, `reportCursor`), `InvalidCursorException`, `CursorExpiredException`, `PaginationBudgetExceededException`, `QueryResult.pagination`, and `NabehService.fetchPage(...)` (zero Jackson annotations in `nabeh-api`).
   - Extract `BilingualCharacterFolder` (shared with `DmlIntentText`, no tokenization change to `DmlIntentGuard`); implement `ContinuationTextNormalizer`, `ContinuationLexicon` (with `polite-tails`), and schema-aware `ContinuationIntentClassifier` (whole-token `schemaEntityTokens` excluding protected core navigation words).
   - Consolidate all `Limit`/`Fetch`/`Offset`/`Top` AST logic into `SqlLimits` (fixing `SetOperationList` and MySQL dangling `OFFSET`), implement `SqlOrderStabilizer` (single-table `PlainSelect`), `CursorTokenCodec` (`v1` capability token), `PaginationCursorStore`, `InMemoryPaginationCursorStore`, and `ReadOnlyQueryExecutor` non-materialized `probeHasMore` sentinel check.
   - Add static `ORDER BY` guidance sentence to `SchemaPromptRenderer`.
2. **Phase 2 — Planner, Pipeline, Persistence & REST (`nabeh-spring-boot-starter`):**
   - Wire `SqlOrderStabilizer` inside `DefaultSqlPlanner` before `EXPLAIN` and delete duplicate `withoutTopLevelRowLimit`.
   - Add `Continuation` properties (`String store = "auto"`), `JdbcPaginationCursorStore` (`009-continuation-cursors.yaml` + `ContinuationCursorRetention`), `RedisPaginationCursorStore` (atomic Redis Hash + Lua `HINCRBY` + bounded list), Liquibase `continuation-jdbc` context, and `NabehPersistenceValidator` checks.
   - Add `010-chat-history-continuation.yaml` (`is_continuation`, `pagination_json` on `nabeh_chat_message`), update `ChatRecords.StoredTurn`, `ChatHistoryStore.latestInContextTurn` + `seedTurns` in **both** `JdbcChatHistoryStore` and `InMemoryChatHistoryStore`, and skip chat creation on Turn 1 `no_context`.
   - Implement `ContinuationService` (validating `displaySql` before deriving `(long) targetLimit + 1L` `probeSql`, always saving active cursor state on stateful `hasMore=false` turns) + `ContinuationOutcome` sealed hierarchy + `DefaultNabehService.Builder`.
   - Add `POST /nabeh/api/ask/page`, wire `continuationService.clearConversation` into `NabehChatController.clearMemory`, add explicit exception mappings in `NabehChatControllerAdvice` and SSE handler, and add zero-LLM `ReportGenerationService.admitFromCursor(...)` (honoring `explicitRowLimit`, gated on `report.enabled && dialect != H2`).
3. **Phase 3 — MCP Agent Surface (`nabeh-mcp`):**
   - Extend `NabehAskTool`, `NabehMcpTools`, `AskToolResult`, and `McpErrorMapper` with `cursor`, mutually exclusive `question`/`cursor` validation, stateless `conversationId == null` support, byte-cap offset adjustment preserving `pageInfo.limit()` stride + `syncServedRows` + `shown == 0` infinite-loop guard, and atomic `max-consecutive-pages` budget enforcement.
4. **Phase 4 — Angular Studio UI (`webapp`):**
   - Update `nabeh.models.ts`, `ChatService`, `DataTableComponent` (PrimeNG 20 `[scrollable]`/`[scrollHeight]`/`[virtualScrollItemSize]`, memoized `numericColumns`/`sortedRows`, `@Input() startOffset`), `SqlCardComponent` (`explicitRowLimit` checkbox default), and `AssistantMessageComponent` with inline `Load next {{ limit }}`, preserved `rootSql`/`rootQuestion` on Save/Schedule/Export/Feedback, Turn 1 `reportCursor`, `fromHistory` snapshot guard, dynamic bilingual/RTL follow-up chips, ceiling escalation, and expired-cursor recovery.

---

## 17. Testing Strategy

### 17.1 Unit Tests (`nabeh-core`, zero Spring)
- **`ContinuationIntentClassifierTest`**: Full bilingual truth table (§6.5) — English, MSA Arabic, Egyptian/Gulf/Levantine variants, trailing `polite-tails` (`"load more results please"`, `"المزيد من فضلك"`), `"next page"` / `"الصفحة التالية"`, hamza/tashkeel/tatweel folding, Arabic-Indic numerals (`٥٠`, `٣`), symbol shortcuts (`...`, `>>`, `<<`), `SemanticModel` whole-token entity disqualifier (`"show all items"` → `NONE`) AND protected-navigation check (a column named `page` does NOT break `"page 3"`), bare modifier rejection (`"top"`, `"first"`, `"p 2"` → `NONE`), analytical negatives (`"more than 50 orders"`, `"more details"`, `"show more columns"`, `"next month"`, `"المزيد من التفاصيل"`, `"أكثر من 100 طلب"`, `"غيّر الحالة"`), plus regression confirmation that `DmlIntentGuardTest` is completely unaffected.
- **`SqlLimitsTest` & `SqlOrderStabilizerTest`**: `PlainSelect`, `ParenthesedSelect`, `SetOperationList` (`UNION` / `UNION ALL` with trailing `LIMIT`/`OFFSET`), CTEs (`WITH ...`), `GROUP BY`, `DISTINCT`, ANSI `FETCH NEXT`, MySQL `OFFSET`-without-`LIMIT` regression check, single-table PK tie-breaker injection with quoted identifiers vs safe-skip on joins/aggregates, `maxRows = Integer.MAX_VALUE` no-overflow probe check, and `ReadOnlyQueryExecutor` non-materialized `(N+1)` probe without false `ResultTooLargeException`.
- **`CursorTokenCodecTest`**: Round-trip encode/decode, malformed/out-of-bounds rejection (`InvalidCursorException`), and opacity check (no SQL leakage).
- **`InMemoryPaginationCursorStoreTest`**: Stateful (including `hasMore=false` overwriting prior active cursor) & stateless (`conversationId == null`) save/lookup, cross-caller `scopeKey` isolation, atomic `advancePosition` counter increments, `clearConversation`, LRU eviction, and `deleteExpired`.

### 17.2 Starter & Integration Tests (`nabeh-spring-boot-starter`)
- **`ContinuationServiceTest` & `DefaultNabehServiceTest`**:
  - Turn 1 (`LIMIT (N+1)` probe with `count-on-truncate=false` AND exact-multiple 100-row result) → `"more"` → `"المزيد"` → `"next 50"` → `"previous"` → `"page 1"` → `"more"` until exhausted, asserting **0 `ChatModel` calls** and **0 `NabehQueryCache` reads/writes** on all continuation turns.
  - **Stale active cursor regression test**: Turn 1 (`customers`, `hasMore=true`) → Turn 2 (`SELECT COUNT(*)`, scalar `hasMore=false`) → Turn 3 (`"more"`) returns `"Scalar query exhausted"` (`0 DB`) and NEVER serves Turn 1's `customers` page 2!
  - **Cache-poisoning regression test**: Chat 1 (`"Show shipments"` → `"more"`) followed by Chat 2 (`"Show customers"` → `"more"`) never cross-serves shipments.
  - **Memory anti-eviction test**: 10 consecutive `"more"` turns followed by `"filter by status DELIVERED"` verifies Turn 1's question and base SQL remain intact in `NabehConversationMemory`.
  - **Stateless `conversationId == null` test**: Turn 1 without `conversationId` still returns `nextCursor`; `fetchPage` advances to Page 2 cleanly.
  - **Live policy drift test**: Adding a column to `denyColumns` between Page 1 and `"more"` rejects Page 2 with `GuardRejectedException` (`422`), while editing a column description keeps the cursor working!
  - **Top-N stride, Save & Report consistency test**: `"Top 5 customers"` sets `explicitRowLimit=true` and `rootSql` with `LIMIT 5`; `"more"` returns ranks 6–10 (`LIMIT 5 OFFSET 5`); `POST /api/reports` with `reportCursor` preserves `LIMIT 5`; unbounded query `POST /api/reports` with Turn 1 `reportCursor` streams `baseSql` with 0 LLM calls.
  - **H2 gating & SLI tests**: `reportRecommended` and `reportCursor` are `false`/`null` when `report.enabled=false` or dialect is H2; `BoundaryNotice` turns do not inflate `nabeh.asks` (`outcome=success`); normal spans carry `continuation=false`.
  - **Audit & ChatHistory integration tests**: `fetchPage` writes valid non-null `question` to `nabeh_ask_audit` (even on `400 INVALID_CURSOR`); Turn 1 `"more"` (`no_context`) creates no chat and triggers no `ChatTitleNamer`; reopening a chat after Page 3 via `continueChat` (tested on **both** `JdbcChatHistoryStore` and `InMemoryChatHistoryStore`) filters `is_continuation = FALSE` for memory seeding while `latestInContextTurn` restores `offset = 200` so `"more"` yields Page 4; `clear-context` and `DELETE /api/memory/{id}` invalidate active cursor.
  - **Persistence & concurrency parity tests**: `JdbcPaginationCursorStoreTest` (H2/PostgreSQL/MySQL DDL, Liquibase `continuation-jdbc`, `ContinuationCursorRetention` sweep, atomic `UPDATE`) and `RedisPaginationCursorStoreTest` (parallel `advancePosition` `HINCRBY` atomicity, bounded list cleanup).
- **`NabehChatControllerTest`**: `/api/ask`, `/api/ask/stream`, `/api/ask/page`, and `DELETE /api/memory/{id}` cursor clearing; `400 INVALID_CURSOR`, `410 CURSOR_EXPIRED`, `429 PAGINATION_BUDGET_EXCEEDED`, cross-caller isolation, and `200` graceful boundary replies.

### 17.3 MCP & Frontend Tests
- **`NabehMcpPaginationTest` (`nabeh-mcp`)**: Stateless `ask` (`conversationId == null`) → `nextCursor` → `ask(cursor=...)`; mutual-exclusion rejection when both `question` and `cursor` are sent; `maxResultBytes` mid-page truncation adjusts `nextCursor` to `offset + shown` **preserving `pageInfo.limit()` stride** AND calls `syncServedRows` for stateful `conversationId`; **`shown == 0` single-oversized-row guard forces `hasMore=false, nextCursor=null`**; `include-sql=false` cursor opacity check; parallel tool calls hitting atomic `PAGINATION_BUDGET_EXCEEDED`.
- **Angular unit specs (`assistant-message.component.spec.ts`, `data-table.component.spec.ts`, `sql-card.component.spec.ts`, `chat.service.spec.ts`)**: Inline `Load next {{ limit }}` appending with configured PrimeNG virtual scroll (`[scrollable]`, `[scrollHeight]`, `[virtualScrollItemSize]`), memoized `numericColumns`/`sortedRows`, accurate `startOffset` `#` row numbering on standalone `"more"` bubbles, Save/Schedule/Feedback/Export using `rootSql` + `rootQuestion` + `explicitRowLimit` (preserving `LIMIT N` on `"Top N"`, never saving `OFFSET` or `"more"`), Turn 1 `reportCursor` handoff, `fromHistory` preview append disabled, dynamic bilingual/RTL follow-up chips, and `410 CURSOR_EXPIRED` retry UX.
