# Caching, Conversation Memory & Feedback Guide

Nabeh provides production-grade caching, multi-turn conversational context, and human-in-the-loop feedback mechanisms designed to maximize query throughput, reduce LLM API costs, and continuously improve query accuracy.

---

## 1. Hybrid L1 / L2 Query Caching

Generating SQL and executing queries repeatedly for identical or semantically equivalent questions introduces unnecessary LLM token cost and database latency. Nabeh solves this with a **two-tier hybrid query cache**:

```mermaid
flowchart TD
    Q[User Question] --> L1{L1 Exact Cache Hit?<br/>Normalized string match}
    L1 -- Yes --> R[Re-execute cached SQL]
    L1 -- No --> EMB{Spring AI EmbeddingModel<br/>Configured?}
    
    EMB -- No --> MISS[Cache Miss &rarr; Proceed to Pipeline]
    EMB -- Yes --> VEC[Compute Vector Embedding]
    VEC --> L2{L2 Semantic Cache Hit?<br/>Cosine Similarity &ge; Threshold}
    L2 -- Yes (&ge; 0.95) --> R
    L2 -- No --> MISS
    
    MISS --> PIPELINE[Nabeh Pipeline Execution]
    PIPELINE --> STORE[Store in L1 & L2 with TTL & LRU]
```

By default both tiers live in the application process. A second replica does not see the first replica's hits, even when Compose runs Redis for conversation memory and the schema index. A shared SQL cache can be enabled with `nabeh.cache.store=redis` or `nabeh.cache.store=jdbc` (see [Configuration](configuration.md#query-cache-cache)). A hit returns the generated SQL, which is always re-validated by `SqlGuard` and executed again so the rows are current.

When `EmbeddingModel` is present, `CachingEmbeddingModel` wraps it with an in-memory thread-safe LRU cache (default capacity `512`) shared across L2 semantic cache lookups and Stage 2 schema linking. On wide catalogs (`> full-render-max-tables`) whose schema index is not ready, queries are isolated on a degraded cache tier (`tier=degraded` vs `tier=healthy`) so compact/degraded SQL never pollutes the healthy tier. Pure conversational continuations (`"more"`, `"continue"`, `"المزيد"`) and `POST /api/ask/page` cursor fetches bypass `NabehQueryCache` on both read and write so elliptical follow-ups never cause cross-query or multi-page cache poisoning. Submitting `NEGATIVE` user feedback automatically evicts the matching SQL from the caller's cache partitions (paginated UI cards submit `rootQuestion` and `rootSql` so eviction always matches the cached Turn 1 statement).

### L1 Exact Query Cache (`InMemoryNabehQueryCache`)
- Normalizes question text (case-folding, whitespace trimming).
- Looks up the generated SQL in memory.
- Bounded by maximum size (`nabeh.cache.max-size`) with Least-Recently-Used (LRU) eviction and configurable TTL (`nabeh.cache.expire-after`).

### L2 Semantic Vector Cache (`SemanticNabehQueryCache`)
- Computes vector embeddings of incoming questions via `QuestionEmbedder` (bridged to Spring AI's `EmbeddingModel`).
- Performs cosine similarity matching against cached query vectors in the same process:
  $$\text{similarity} = \frac{\mathbf{u} \cdot \mathbf{v}}{\|\mathbf{u}\| \|\mathbf{v}\|}$$
- If similarity exceeds `nabeh.cache.semantic.similarity-threshold` (default `0.95`), reuses the cached SQL.
- Graceful degradation: If the embedding model is unavailable, times out, or fails, Nabeh logs a warning and falls back to L1 exact caching without failing user queries.

### Cache Configuration

```properties
# Enable caching (default: true)
nabeh.cache.enabled=true
nabeh.cache.store=memory  # memory | redis | jdbc
nabeh.cache.max-size=1000
nabeh.cache.expire-after=1h

# Semantic vector cache (requires an EmbeddingModel bean in application context)
nabeh.cache.semantic.enabled=true
nabeh.cache.semantic.similarity-threshold=0.95
```

For shared stores, see [Configuration](configuration.md#query-cache-cache). `nabeh.cache.max-size` applies only to `memory`. `store=redis` uses `nabeh.cache.redis.index`/`nabeh.cache.redis.prefix` and `store=jdbc` uses `nabeh.cache.jdbc.table`/`nabeh.cache.jdbc.entry-table` on the writable persistence datasource. Redis/pgvector classes are required when semantic caching is enabled for those stores.

---

## 2. Multi-Turn Conversation Memory

Business users frequently ask iterative follow-up questions (e.g., *"What is total revenue in Cairo?"* followed by *"And what about Alexandria?"* or *"Show only the top 3"*).

Nabeh's `NabehConversationMemory` preserves conversational context across turns within a session:

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant Controller as NabehChatController
    participant Memory as NabehConversationMemory
    participant Pipeline as DefaultNabehService
    participant LLM as Spring AI ChatModel

    User->>Controller: POST /api/ask {question: "Revenue in Cairo?", conversationId: "sess-1"}
    Controller->>Pipeline: ask(request)
    Pipeline->>Memory: getTurns("sess-1") (empty)
    Pipeline->>LLM: Generate SQL
    LLM-->>Pipeline: SQL & Answer
    Pipeline->>Memory: addTurn("sess-1", question, sql, answer)
    Pipeline-->>User: QueryResult

    User->>Controller: POST /api/ask {question: "What about Alexandria?", conversationId: "sess-1"}
    Controller->>Pipeline: ask(request)
    Pipeline->>Memory: getTurns("sess-1")
    Note over Pipeline,LLM: Injects Turn 1 (Question + SQL) into prompt context
    Pipeline->>LLM: Generate SQL with conversation history
    LLM-->>Pipeline: SQL: WHERE city = 'Alexandria'
    Pipeline->>Memory: addTurn("sess-1", question, sql, answer)
    Pipeline-->>User: QueryResult
```

### Memory REST API

- **Query with Context**: Include `conversationId` in `AskRequest`:
  ```json
  {
    "question": "What about Alexandria?",
    "conversationId": "3fa85f64-5717-4562-b3fc-2c963f66afa6"
  }
  ```
- **Clear Conversation**: Client or UI can reset memory at any time:
  ```http
  DELETE /nabeh/api/memory/{conversationId}
  ```

### Memory Configuration

```properties
# Enable conversation memory (default: true)
nabeh.memory.enabled=true
nabeh.memory.store=memory
nabeh.memory.max-turns=5
nabeh.memory.expire-after=2h
```

For shared replicas use `nabeh.memory.store=jdbc` or `nabeh.memory.store=redis` with `nabeh.persistence.*` (see [Configuration](configuration.md#conversation-memory--schema-index-stores)). On JDBC, `nabeh_conversation_turn` is created via `nabeh.liquibase.enabled=true` (context `memory-jdbc`) or manually from `classpath:db/sql/002-conversation-memory.sql`. If memory read/write fails, the ask still succeeds and the failure is logged.

### Conversational Continuation & Pagination Cursors (`nabeh.continuation.*`)

When `nabeh.continuation.enabled=true` (default), pure pagination follow-ups (`"more"`, `"continue"`, `"next 50"`, `"previous"`, `"page 3"`, `"show all"`, `"المزيد"`, `"كمل"`, `"التالي"`, `"السابق"`, `"عرض الكل"`) and explicit cursor calls (`POST /nabeh/api/ask/page` and MCP `ask(cursor=...)`) are tracked in a dedicated caller-scoped `PaginationCursorStore` rather than `NabehConversationMemory` (see [Configuration](configuration.md#conversational-continuation--pagination-nabehcontinuation)):

- **Anti-Eviction Memory Protection**: Paging through multiple batches does **not** push `"more"` turns into `NabehConversationMemory`, keeping Turn 1's business question and SQL intact inside the `max-turns` prompt window for later analytical follow-ups (e.g., *"now filter those by status DELIVERED"*).
- **No Stale Cursor Bleed-Through**: Every successful stateful non-continuation ask overwrites the conversation's active cursor—even when `hasMore=false` or the query is a scalar aggregate—so a later `"more"` never replays an earlier table query. Stateless calls (`conversationId == null`) also mint opaque 128-bit `v1` capability cursors (`nextCursor` / `prevCursor`) whenever `hasMore=true` or report handoff is available.
- **Shared Backing Stores**: `nabeh.continuation.store` defaults to `auto` (mirroring `nabeh.memory.store`): `memory` (`InMemoryPaginationCursorStore`, bounded LRU), `jdbc` (`JdbcPaginationCursorStore` on table `nabeh_continuation_cursor`, Liquibase context `continuation-jdbc` or `classpath:db/sql/009-continuation-cursors.sql`, swept by `ContinuationCursorRetention`), or `redis` (`RedisPaginationCursorStore` under `nabeh:cont:{scopeKey}:*` with atomic Lua `HINCRBY` updates and native `PEXPIRE`).

### Persistent Chat History (`nabeh.chat-history.*`)

When `nabeh.chat-history.enabled=true` (`false` in the starter; `true` in `nabeh-server`), Nabeh stores durable caller-scoped transcripts (`nabeh_chat`, `nabeh_chat_message`, `nabeh_chat_tombstone`) exposed under `${nabeh.web.path:/nabeh}/api/chats/**` with optional async title generation (`nabeh.chat-history.title.*`) and retention cleanup (`nabeh.chat-history.retention`). `nabeh_chat_message` records `is_continuation` and `pagination_json` (`StoredCursorSnapshot`) on chat turns (while inline `POST /api/ask/page` clicks append rows in place without creating extra chat messages, and typing `"more"` on an empty chat returns a notice with `X-Nabeh-Chat-History: skipped` without creating a chat). Calling `POST /api/chats/{conversationId}/continue` re-seeds `NabehConversationMemory` from stored non-continuation turns (`is_continuation = false`) after `context_cleared_at` and restores the active pagination cursor at its exact latest offset via `latestInContextTurn`, while `DELETE /nabeh/api/memory/{conversationId}` or `POST /api/chats/{conversationId}/clear-context` clears both prompt memory and active continuation cursors without deleting stored chat transcripts or `nabeh_ask_audit` rows.

### Schema Index Stores

`nabeh.schema-linking.store` selects `memory` (`SimpleVectorStore`), `jdbc` (pgvector), or `redis` (RedisVectorStore). On shared stores Nabeh reads/writes a generation marker (`nabeh_schema_generation` via Liquibase context `schema-jdbc` or `classpath:db/sql/003-schema-generation.sql`) and skips embedding when the fingerprint, model id, and dimensions match. Use `nabeh.schema-linking.initialize-schema`, `nabeh.schema-linking.jdbc.table`, `nabeh.schema-linking.redis.index`, and `nabeh.schema-linking.redis.prefix` to configure shared vector stores. `nabeh.schema-linking.cache-file` is only used for `SimpleVectorStore`. See [Configuration](configuration.md#conversation-memory--schema-index-stores) for recipes.

---

## 3. Human-in-the-Loop Feedback

To build a continuous improvement loop for your enterprise semantic model, Nabeh includes built-in feedback collection via `NabehFeedbackRepository`.

### User Feedback Flow

1. Every assistant turn in the embedded UI displays thumbs-up ($\text{👍}$) and thumbs-down ($\text{👎}$) buttons.
2. Submitting feedback dispatches `POST /nabeh/api/feedback` with:
   - The user question
   - The generated SQL
   - Rating (`POSITIVE` or `NEGATIVE`)
   - Optional `userComment` (or `correction` fallback if `userComment` is null)
3. Feedback entries are stored in `NabehFeedbackRepository` (in-memory by default; set `nabeh.feedback.store=jdbc` or `redis` to persist them and share them across replicas). Submitting `NEGATIVE` feedback also evicts matching cached SQL from the caller's `NabehQueryCache` partitions.
4. Teams can review negative ratings to identify missing table synonyms, ambiguous column names, or add new `verifiedQueries` into `semantic.yaml`.

### Feedback REST API

**Submit Feedback:**
```http
POST /nabeh/api/feedback
Content-Type: application/json

{
  "question": "Show total revenue in Cairo",
  "sql": "SELECT SUM(total_amount) FROM orders WHERE city = 'Cairo'",
  "rating": "POSITIVE",
  "userComment": "Accurate and fast!"
}
```

The submission is automatically stamped on the server with the authenticated `actorId` resolved via `NabehCallerResolver`.

**Inspecting Feedback Programmatically:**
To safeguard stored queries and feedback from public exposure, the HTTP `GET /feedback` endpoint is disabled by default. Applications and administrative tools access feedback by injecting the `NabehFeedbackRepository` bean (`findAll()` defaults to 100 entries; `findAll(int limit)`, `findPositive(int limit)`, and `count()` are also available):
```java
@Autowired
private NabehFeedbackRepository feedbackRepository;

public List<FeedbackEntry> getRecentFeedback() {
    return feedbackRepository.findAll();
}
```

### Feedback Configuration

```properties
# Enable feedback collection (default: true)
nabeh.feedback.enabled=true
# memory (default, lost on restart), jdbc (table nabeh_feedback) or redis (list nabeh:feedback)
nabeh.feedback.store=memory
# Retention cap; the oldest entries are dropped beyond this in every store
nabeh.feedback.max-entries=1000
```

`jdbc` and `redis` use the same `nabeh.persistence.*` connections as conversation memory (see [Configuration](configuration.md#conversation-memory--schema-index-stores)). On JDBC, `nabeh_feedback` is created via `nabeh.liquibase.enabled=true` (context `feedback-jdbc`) or `classpath:db/sql/001-feedback.sql`. A comment longer than 4000 characters is truncated in `jdbc`; a question over 4000 or SQL over 8000 characters is rejected.

---

## 4. Modern Embedded Web Interface

The embedded web interface at `/nabeh` is a standalone single-page application built with **Angular 20** and **PrimeNG 20** (Aura theme preset):

- **Navigation Rail & Context Sidebar**: Left primary rail switches between **Ask**, **Catalog**, **Saved**, **Scheduled**, **Reports**, and **Setup** views, paired with a collapsible context panel (chat history and schema quick-ask chips, saved queries, and report history) and a `⌘K` / `Ctrl+K` command palette.
- **Theme Toggle & Account Menu**: Light mode and dark mode toggle inside the top-bar Account menu with persistent user preference in `localStorage`, alongside a **Clear context** button for multi-turn memory resets.
- **Quick-Ask Chips**: Interactive suggestion pills derived automatically from the golden `verifiedQueries` defined in `semantic.yaml`.
- **Streaming Pipeline Status**: Real-time SSE stage events indicating when Nabeh is interpreting, planning, generating, validating, explaining, executing, or answering the query.
- **Bilingual & RTL Support**: Seamless right-to-left layout for Arabic queries using modern Arabic typography (Cairo font).
- **Verbatim Data Rules**: Ensures that numerical figures, dates, and English database codes are never altered or incorrectly translated in Arabic summaries.
- **Deterministic Inline Result Charts**: Turns aggregated results into interactive `Bar`, `Horizontal`, `Stacked`, `Line`, `Area`, `Donut`, or `Scatter` charts client-side with **zero extra LLM calls** — working on both live results and reopened chat-history previews, with Light/Dark theming, RTL mirroring, and solid-background PNG export.
- **Inline Table Pagination & Follow-Up Chips**: Live result tables offer an inline **Load next N** button (`POST /nabeh/api/ask/page`) backed by CDK virtual scrolling (`> 200` rows) and dynamic bilingual follow-up chips beneath the latest turn, while reopened history cards display their stored preview safely without stitching stale rows onto live pages.
- **Developer & Export Features**: One-click SQL copy (preserving `rootSql` across paginated turns, with an optional page-SQL toggle), Save Query favorite modal, inline feedback buttons, CSV table download for the bounded insight sample, and full async CSV/XLSX report exports (including zero-LLM `reportCursor` handoff).

