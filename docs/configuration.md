# Nabeh Configuration Reference

All Nabeh behavior is configurable via standard Spring Boot configuration properties (prefixed with `nabeh.*`), application YAML/properties files, environment variables, or CLI arguments.

---

## 1. Complete Property Reference

### General & Semantic Layer

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.enabled` | `true` | Boolean | Master switch enabling or disabling the Nabeh Text-to-SQL starter. |
| `nabeh.semantic.files` | `classpath:nabeh/semantic.yaml` | String | Location pattern for the semantic layer YAML file. |

### Internationalization & Language Packs (`nabeh.i18n.*`)

Centralizes locale metadata, shared ICU message catalogs, continuation/DML YAML packs, and prompt rules. See [Internationalization & Language Packs](i18n.md) for overlay semantics, locale resolution, and how to add a language.

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.i18n.default-locale` | `en` | String | Default BCP 47 locale tag registered in `locales.json`. |
| `nabeh.i18n.enabled-locales` | `[]` | `List<String>` | Exposed UI/API locale allow-list (empty = all registered locales). Disabled locales remain loaded internally for subtag fallback and DML/continuation packs. |
| `nabeh.i18n.data-language` | `en` | String | Language of stored database literals referenced in `SchemaPromptRenderer`. |
| `nabeh.i18n.locations` | `["classpath:nabeh/i18n/"]` | `List<String>` | Ordered `classpath:` or `file:` locations providing `locales.json`, `messages/{tag}.json`, and `packs/{tag}/...`. |
| `nabeh.i18n.cache-ttl` | `1h` | Duration | Private `Cache-Control: max-age` TTL for `/api/i18n/*` (`0` sends `no-cache`). |

### Dedicated Read-Only DataSource

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.datasource.url` | *(none)* | String | JDBC URL for the dedicated read-only reader connection pool. |
| `nabeh.datasource.username` | *(none)* | String | Database username for the read-only user. |
| `nabeh.datasource.password` | *(none)* | String | Database password for the read-only user. |
| `nabeh.datasource.driver-class-name` | *(inferred)* | String | Optional JDBC driver class name (inferred from URL if omitted). |
| `nabeh.datasource.maximum-pool-size` | *(available processor count)* | Integer | Hikari connection pool size for the reader pool. Defaults to `Runtime.availableProcessors()`; set this property to override it. |
| `nabeh.datasource.connection-timeout` | `30s` | Duration | Connection acquisition timeout from the reader pool. |
| `nabeh.datasource.require-read-only` | `true` | Boolean | Probes connectivity and database privileges at startup; reports `/actuator/health/nabeh` as `OUT_OF_SERVICE` when `true` and `readOnlyEnforced` is `false`, and logs / surfaces `securityWarning` when write privileges are detected or inconclusive. |

### AI Model Resolution

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.ai.chat-model-bean-name` | *(none)* | String | Bean name of the target Spring AI `ChatModel` when multiple exist in the application context. (Alternatively, annotate bean with `@NabehChatModel`). |
| `nabeh.ai.request-timeout` | `30s` | Duration | Hard timeout for Spring AI ChatModel calls before aborting with `LLM_UNAVAILABLE`. |

### Embeddings-Based Schema Linking (`SchemaLinking`)

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.schema-linking.enabled` | `true` | Boolean | Master switch for schema linking. When no `EmbeddingModel` bean exists, falls back to keyword/full prompt path. |
| `nabeh.schema-linking.mode` | `auto` | String | Schema linking mode: `auto` (links only when table count exceeds `full-render-max-tables`), `always` (links on every query), or `never` (full schema prompt without vector search). |
| `nabeh.schema-linking.top-k` | `24` | Integer | Number of dense vector hits retrieved before fusion. |
| `nabeh.schema-linking.similarity-threshold` | `0.0` | Double | Minimum cosine similarity passed to `SearchRequest` filter (range 0.0 - 1.0; 0.0 accepts all top-K). |
| `nabeh.schema-linking.max-tables` | `8` | Integer | Maximum number of value tables selected (excluding structural bridge tables). |
| `nabeh.schema-linking.max-bridge-tables` | `4` | Integer | Maximum number of structural bridge tables selected via join-closure BFS. |
| `nabeh.schema-linking.max-columns-per-table` | `20` | Integer | Maximum columns rendered per selected table (prioritizes dense hits, PKs, and join keys). |
| `nabeh.schema-linking.max-business-terms` | `6` | Integer | Maximum business glossary terms rendered in the prompt. |
| `nabeh.schema-linking.max-verified-queries` | `3` | Integer | Maximum verified golden queries rendered with SQL bodies. |
| `nabeh.schema-linking.max-verified-query-pulls` | `2` | Integer | Number of top verified query hits allowed to force-include their referenced tables. |
| `nabeh.schema-linking.max-tables-per-verified-query` | `4` | Integer | Maximum tables that a single verified query can force-include. |
| `nabeh.schema-linking.join-hops` | `1` | Integer | Maximum BFS join-closure depth (`0` disables closure, max `2`). |
| `nabeh.schema-linking.full-render-max-tables` | `12` | Integer | Table count threshold under which `auto` mode renders the full schema without embedder calls. The Compose `freight_ops` dataset has 28 tables, so `auto` links. |
| `nabeh.schema-linking.max-prompt-chars` | `16000` | Integer | Maximum character budget for the rendered schema prompt before deterministic priority trimming is applied (minimum `1000`). Note: `NabehPipelineConfiguration` currently instantiates `SchemaPromptRenderer` with the `16000` default ceiling while `PlannerOptions` carries this property. |
| `nabeh.schema-linking.index-samples` | `true` | Boolean | Whether column sample literals are included in vector embedding text for bilingual alignment. |
| `nabeh.schema-linking.include-catalog-index` | `true` | Boolean | Whether unexpanded tables are summarized in a lightweight catalog index (`### 4b. OTHER TABLES`). |
| `nabeh.schema-linking.catalog-index-max-tables` | `40` | Integer | Maximum unexpanded table entries listed in the catalog index before truncation. |
| `nabeh.schema-linking.embed-timeout` | `2s` | Duration | Hard timeout for ask-path vector embedding before degrading to `COMPACT` mode. |
| `nabeh.schema-linking.embed-batch-size` | `32` | Integer | Batch size for embedding schema fragments during startup indexing. |
| `nabeh.schema-linking.index-on-startup` | `true` | Boolean | Whether the schema vector store is indexed immediately on startup. |
| `nabeh.schema-linking.cache-file` | *(none)* | String | Optional filesystem path to serialize/deserialize `SimpleVectorStore` state. Ignored when using an external `VectorStore`. |

### Pipeline & Concurrency

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.pipeline.fast-mode` | `true` | Boolean | When `true`, folds Stage 1 (INTERPRET) into Stage 3 (GENERATE), requiring only 1 LLM call to produce SQL. |
| `nabeh.query.timezone` | `UTC` | String | Timezone ID injected into prompt temporal headers for relative date math (`last month`, `yesterday`). |
| `nabeh.query.max-question-chars` | `2000` | Integer | Hard upper limit on natural-language question length before rejecting with `QUESTION_REJECTED`. |
| `nabeh.query.default-limit` | `100` | Integer | Default row limit injected when candidate SQL lacks a `LIMIT` clause. |
| `nabeh.query.max-rows` | `1000` | Integer | Hard upper limit on returned rows enforced by `Statement.setMaxRows`. |
| `nabeh.query.max-repair-attempts` | `3` | Integer | Maximum self-repair iterations for AST validation errors and JDBC syntax errors. |
| `nabeh.query.statement-timeout` | `5s` | Duration | Hard execution timeout enforced via `Statement.setQueryTimeout`. |
| `nabeh.query.max-bytes` | `2097152` (~2 MB) | Long | Maximum allowable byte size of the returned tabular result set. Exceeding it fails instead of silently dropping rows; MCP reports `RESULT_TOO_LARGE`. |
| `nabeh.query.max-concurrent-queries` | `10` | Integer | In-flight query limit guarded by a non-blocking `Semaphore`. Overflows return HTTP `429`. |
| `nabeh.query.count-on-truncate` | `true` | Boolean | When a result hits the applied row limit (and `hasMore` is `true` under Turn 1 `LIMIT (N + 1)` probing), executes `SELECT COUNT(*)` over the unlimited query to populate `QueryResult.totalRowCount` and add a `"Showing X of Y rows."` warning. Skipped automatically when `hasMore` is `false`. |
| `nabeh.query.deny-functions` | `[]` | List<String> | Additional SQL function names to deny beyond built-in catalog, sleep, and file-access functions. |
| `nabeh.query.explain-check-enabled` | `true` | Boolean | Pre-flight `EXPLAIN` query inspection to reject expensive full-table scans. During interactive planning, `EXPLAIN` syntax/schema errors (e.g., SQLState `42*`) trigger LLM self-repair within `max-repair-attempts` before failing closed with `EXPLAIN_UNAVAILABLE`. |
| `nabeh.query.max-estimated-rows` | `100000` | Long | Maximum estimated rows from `EXPLAIN` plan before query is rejected. |

### Caller-authored SQL (`run-sql`)

These properties govern the MCP `run-sql` tool. Existing pipeline and saved-query
execution keep their clamp behavior; only caller-authored SQL uses a hard rejection
contract.

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.run-sql.enabled` | `true` | Boolean | Master switch. When `false`, the `run-sql` tool is not registered and any in-process call fails with `RUN_SQL_DISABLED`. |
| `nabeh.run-sql.max-rows` | `1000` | Integer | Hard row budget, at least 1. Effective cap is `min(this, nabeh.query.max-rows)`. A query that would return more rows fails with `TOO_MANY_ROWS`; rows are never truncated. |
| `nabeh.run-sql.count-check` | `auto` | Enum (`auto`, `always`) | `auto` fuses the cap probe into execution with a server-side `LIMIT cap+1`. `always` runs an exact `SELECT COUNT(*)` first; a count-probe failure is `COUNT_FAILED`. |
| `nabeh.run-sql.max-sql-chars` | `4000` | Integer | Maximum SQL text length; longer input fails with `SQL_TOO_LONG`. `0` disables the text-length check. |

### Natural Language Synthesis (`Answer`)

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.answer.enabled` | `true` | Boolean | Global answer kill switch. When `true`, callers may synthesize a bilingual conversational summary; when `false`, no answer is generated and an MCP caller explicitly asking `synthesizeAnswer=true` gets `ANSWER_FORCED_OFF`. |
| `nabeh.answer.max-chars` | `600` | Integer | Maximum character budget for the synthesized answer. |
| `nabeh.answer.fast-scalar` | `true` | Boolean | Skips Stage 6 LLM synthesis for single-row, single-column scalar results and formats the value deterministically (with semantic column `unit` when defined) in English or Arabic. |
| `nabeh.answer.sample-rows` | `3` | Integer | Maximum number of result rows included in the Stage 6 LLM synthesis prompt (minimum `1`). |

### Query Cache (`Cache`)

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.cache.enabled` | `true` | Boolean | Enables L1 exact and L2 semantic caching of generated SQL. Hits re-execute the SQL. The chat UI can skip a lookup with `useCache: false`. |
| `nabeh.cache.store` | `memory` | `memory\|redis\|jdbc` | Where cached SQL lives. `memory` is per JVM only. `redis` and `jdbc` share hits across replicas using the persistence connections (`nabeh.persistence.*`). Requires matching classes on classpath. |
| `nabeh.cache.max-size` | `1000` | Integer | Maximum number of cached SQL entries in memory before LRU eviction. Applies only to `memory`. |
| `nabeh.cache.expire-after` | `1h` | Duration | Time-to-live (TTL) for cached SQL. For shared stores TTL is enforced on keys/rows. |
| `nabeh.cache.redis.index` | `nabeh-cache` | String | RedisSearch index name for L2 semantic cache (`store=redis`). Must differ from schema index. |
| `nabeh.cache.redis.prefix` | `nabeh:cache:` | String | Key prefix for Redis cache entries. L1 uses `...:l1:` segment. |
| `nabeh.cache.jdbc.table` | `nabeh_sql_cache` | String | pgvector table for L2 semantic cache (`store=jdbc`). Must differ from schema table. |
| `nabeh.cache.jdbc.entry-table` | `nabeh_sql_cache_entry` | String | Table for L1 exact cache entries on writable datasource. |
| `nabeh.cache.jdbc.initialize-schema` | `true` | Boolean | Create cache tables/indexes on startup when using `store=jdbc`. |
| `nabeh.cache.semantic.enabled` | `true` | Boolean | Enables L2 semantic vector similarity lookup (requires Spring AI `EmbeddingModel` bean). |
| `nabeh.cache.semantic.similarity-threshold` | `0.95` | Double | Minimum cosine similarity required to consider a semantic cache hit (range: 0.0 - 1.0). |

### Conversation Memory & Schema Index Stores

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.memory.enabled` | `true` | Boolean | Enables multi-turn conversation memory. |
| `nabeh.memory.store` | `memory` | Enum (`memory`, `jdbc`, `redis`) | Backing store for conversation history. `memory` is the in-memory map. |
| `nabeh.memory.max-turns` | `5` | Integer | Maximum prior turns retained and injected per conversation. |
| `nabeh.memory.expire-after` | `2h` | Duration | TTL for stored conversation turns. |
| `nabeh.schema-linking.store` | `memory` | Enum (`memory`, `jdbc`, `redis`) | Backing store for the schema vector index. `memory` uses `SimpleVectorStore`. |
| `nabeh.persistence.jdbc.url` | *(none)* | String | Writable JDBC URL shared by features that select `jdbc`. Never the read-only `nabeh.datasource` pool. |
| `nabeh.persistence.jdbc.username` | *(none)* | String | Username for the shared writable JDBC pool. |
| `nabeh.persistence.jdbc.password` | *(none)* | String | Password for the shared writable JDBC pool. |
| `nabeh.persistence.jdbc.driver-class-name` | *(inferred)* | String | Optional driver class name for the shared writable JDBC pool. |
| `nabeh.persistence.jdbc.maximum-pool-size` | `2` | Integer | Hikari pool size for short writes (shared by JDBC persistence features when used). |
| `nabeh.persistence.redis.host` | `localhost` | String | Redis host when no `RedisConnectionFactory` exists. |
| `nabeh.persistence.redis.port` | `6379` | Integer | Redis port when no `RedisConnectionFactory` exists. |
| `nabeh.persistence.redis.password` | *(none)* | String | Redis password when building a connection factory. |
| `nabeh.persistence.redis.database` | `0` | Integer | Redis database index when building a connection factory. |
| `nabeh.persistence.redis.ssl` | `false` | Boolean | Enable SSL when building a Redis connection factory. |
| `nabeh.schema-linking.initialize-schema` | `true` | Boolean | Initialize the pgvector or RediSearch schema index when `nabeh.schema-linking.store=jdbc\|redis`. |
| `nabeh.schema-linking.jdbc.table` | `nabeh_schema_index` | String | pgvector table name for the schema index. |
| `nabeh.schema-linking.redis.index` | `nabeh-schema` | String | RediSearch index name for the schema index. |
| `nabeh.schema-linking.redis.prefix` | `nabeh:schema:` | String | Key prefix for schema index documents in Redis. |

When `store=jdbc` or `store=redis`, add the provider artifacts (`spring-ai-pgvector-store`, `spring-ai-redis-store`, or `spring-boot-starter-data-redis`). Nabeh builds the named `nabehSchemaVectorStore` itself and uses a generation marker on shared stores to avoid re-embedding on every replica boot. The `nabeh-server` distribution bundles the Redis artifacts while keeping in-memory defaults; its Compose stack runs the schema index, query cache, and conversation memory on the bundled Redis Stack.

### Conversational Continuation & Pagination (`nabeh.continuation.*`)

Controls deterministic, zero-LLM conversational continuation (`"more"`, `"continue"`, `"next 50"`, `"previous"`, `"page 3"`, `"show all"`, `"المزيد"`, `"كمل"`, `"التالي"`, `"السابق"`, `"عرض الكل"`) and opaque capability cursor pagination (`POST /api/ask/page`, MCP `ask(cursor=...)`, and cursor-based `POST /api/reports`). See [Caching, Memory & Feedback](caching-and-memory.md#conversational-continuation--pagination-cursors-nabehcontinuation).

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.continuation.enabled` | `true` | Boolean | Master switch for conversational continuation routing, Turn 1 `(N + 1)` sentinel probing, and `PaginationCursorStore` persistence. When `false`, `POST /api/ask/page` fails with `CONTINUATION_DISABLED`. |
| `nabeh.continuation.store` | `auto` | `auto\|memory\|jdbc\|redis` | Backing store for `PaginationCursorStore`. `auto` mirrors `nabeh.memory.store`. `jdbc` uses table `nabeh_continuation_cursor` on `nabehPersistenceDataSource`; `redis` uses Redis hashes under `nabeh:cont:{scopeKey}:*` with atomic Lua updates. |
| `nabeh.continuation.max-offset` | `10000` | Integer | Interactive row-offset ceiling (`0` disables the ceiling). At or beyond this offset, `PageInfo.capReached=true` and `reportRecommended=true` when reports are enabled on a non-H2 dialect. |
| `nabeh.continuation.max-entries` | `2000` | Integer | Maximum cached cursors for `store=memory` before LRU eviction (minimum `1`). |
| `nabeh.continuation.ttl` | *(unset)* | Duration | Idle cursor expiration duration. When unset, inherits `nabeh.memory.expire-after` (`2h` default), falling back to `30m`. |
| `nabeh.continuation.sweep-interval` | `1h` | Duration | Interval for the `nabeh-continuation-retention` daemon thread purging expired cursors in non-Redis stores (Redis uses native `PEXPIRE`). |
| `nabeh.continuation.stabilize-order` | `true` | Boolean | Appends deterministic `[PK]` tie-breaker `ORDER BY` columns on eligible single-table `PlainSelect` queries in `QueryMode.INSIGHT` inside `DefaultSqlPlanner` before `EXPLAIN`. |
| `nabeh.continuation.synthesize-answer` | `false` | Boolean | When `false`, continuation pages use instant zero-LLM bilingual range summaries (`ContinuationAnswerFormatter`). Set `true` (or pass `synthesizeAnswer=true` on `PageRequest`) to invoke Stage 6 LLM synthesis on non-empty continuation pages. |

### Liquibase Migrations (`nabeh.liquibase.*`)

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.liquibase.enabled` | `false` | Boolean | Runs Nabeh's bundled Liquibase changelog (`classpath:db/changelog/db.changelog-master.yaml`) on `nabehPersistenceDataSource` using per-feature context filtering (`feedback-jdbc`, `memory-jdbc`, `schema-jdbc`, `audit-jdbc`, `report-jdbc`, `chat-jdbc`, `continuation-jdbc`, `session-jdbc`). Requires Liquibase on the classpath and `nabeh.persistence.jdbc.url`. Default `false` in the starter to avoid conflicts with host migration tools; `nabeh-server` sets `true`. |

Hosts that manage database migrations with their own tool should leave `nabeh.liquibase.enabled=false` and apply the bundled reference DDL scripts under `classpath:db/sql/001-feedback.sql` through `012-schedule-locale.sql`.

### Human-in-the-Loop Feedback (`Feedback`)

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.feedback.enabled` | `true` | Boolean | Enables recording user satisfaction ratings (`POSITIVE`/`NEGATIVE`) and corrections. |
| `nabeh.feedback.store` | `memory` | Enum (`memory`, `jdbc`, `redis`) | Where ratings live. `memory` is per JVM and lost on restart. `jdbc` (table `nabeh_feedback`) and `redis` (list `nabeh:feedback`) persist them and share them across replicas, using `nabeh.persistence.*`. |
| `nabeh.feedback.max-entries` | `1000` | Integer | Retention cap. The oldest entries are dropped once the store holds more than this, in every store type. |

### Ask audit (`Audit`)

Each `ask` appends one row to `nabeh_ask_audit`: the question, the generated SQL, explanation, and answer, and the client `conversationId` as `session_id`. Result cells are not stored. Clearing conversation memory does not delete these rows. A failed audit write does not fail the ask.

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.audit.enabled` | `true` | Boolean | When `false`, or when `nabeh.enabled=false`, asks are not recorded and the retention sweep does not start. |
| `nabeh.audit.store` | `auto` | Enum (`auto`, `jdbc`, `memory`) | `auto` and `jdbc` use the shared persistence datasource when one exists. With no writable datasource, the application still starts and asks are saved in memory with a warning. When a datasource exists, an unsupported database product fails startup for both; other JDBC initialization errors fail startup when `store=jdbc` and fall back to memory when `store=auto`. Memory does not survive a restart. |
| `nabeh.audit.retention` | `90d` | Duration | Delete rows older than this. `0` keeps every row and starts no sweep. |
| `nabeh.audit.sweep-interval` | `1h` | Duration | How often the `nabeh-audit-retention` thread runs. It does not share the report scheduler. |
| `nabeh.chat-history.enabled` | `false` | Boolean | When `false`, or when `nabeh.enabled=false`, chats are not stored and `/api/chats` is absent. `nabeh-server` sets this to `true`. Deleting a chat does not delete `nabeh_ask_audit`, and the audit sweep does not delete `nabeh_chat`. |
| `nabeh.chat-history.store` | `auto` | Enum (`auto`, `jdbc`, `memory`) | Same datasource rule as `nabeh.audit.store`: when no writable datasource exists, both `auto` and `jdbc` save in memory with a warning; when a datasource exists, `store=jdbc` fails startup on JDBC setup errors while `store=auto` falls back to memory. |
| `nabeh.chat-history.retention` | `0` | Duration | `0` keeps every chat. A positive duration deletes chats whose `updated_at` is older and clears their prompt cache/conversation memory. |
| `nabeh.chat-history.sweep-interval` | `1h` | Duration | Interval for the `nabeh-chat-history-retention` cleanup thread when `retention` is positive. |
| `nabeh.chat-history.preview-rows` | `20` | Integer | Maximum result rows stored in each chat turn preview (`1..100`; `nabeh-server` sets `100`). |
| `nabeh.chat-history.preview-bytes` | `32768` (32 KiB) | Integer | Maximum serialized byte budget for a chat turn preview (`>= 1`; `nabeh-server` sets `262144`). |
| `nabeh.chat-history.title.enabled` | `true` | Boolean | After the first stored turn, a short model call replaces the question placeholder unless the caller renamed the chat. |
| `nabeh.chat-history.title.timeout` | `8s` | Duration | Bound for that title call. A timeout leaves the placeholder. |

### Web Interface & REST Endpoints (`Web`)

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.web.enabled` | `true` | Boolean | When `true`, enables the embedded Angular UI, REST API, and SSE endpoints. |
| `nabeh.web.path` | `/nabeh` | String | Context path for the Angular chat UI. REST API mounted under `${nabeh.web.path}/api`. |

### Async Reports (`nabeh.report.*`)

Report generation is disabled by default and has its own caps/timeouts, separate from
`nabeh.query.*`. See [`reports.md`](reports.md) for the API, storage backends, security
model, and operations. Saved-query favorites have no properties of their own: they are
enabled with reports and share `nabeh.report.enabled` and `nabeh.report.metadata.store`
— see [`saved-queries.md`](saved-queries.md).

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.report.enabled` | `false` | Boolean | Master switch for report endpoints, queue, restart recovery, sweep, and UI capabilities. Logs a warning (does not fail startup) on H2; jobs fail with `DIALECT_NOT_SUPPORTED`. |
| `nabeh.report.startup-fail-orphans` | `true` | Boolean | Enables stale/orphan report recovery (`recoverStale`) on startup and every heartbeat tick. Must be `true` when `nabeh.report.schedule.enabled=true` (startup rejects the opposite combination). |
| `nabeh.report.max-rows` | `500000` | Integer | `1..5,000,000`; the row consumer aborts with `ROW_LIMIT_EXCEEDED` above this. |
| `nabeh.report.max-bytes` | `134217728` (128 MiB) | Long | `5,242,880..2 GiB`; the sink aborts with `BYTE_LIMIT_EXCEEDED` before crossing the cap. |
| `nabeh.report.statement-timeout` | `300s` | Duration | `1s..1h`; passed to `Statement.setQueryTimeout`. |
| `nabeh.report.job-timeout` | `15m` | Duration | Whole-job deadline (`1s..24h`); must exceed `statement-timeout`. |
| `nabeh.report.heartbeat` | `15s` | Duration | Refresh interval for in-progress report leases (`5s..60s`). |
| `nabeh.report.heartbeat-grace` | `60s` | Duration | Silence after which another server may claim an in-progress report and run it again (`20s..5m`; at least `4 × heartbeat`). |
| `nabeh.report.recovery-attempts` | `3` | Integer | Restarts of a quiet report before it is marked `FAILED/WORKER_RESTARTED` (`1..10`). |
| `nabeh.report.fetch-size` | `1000` | Integer | `100..10,000`; PostgreSQL cursor fetch size (MySQL/MariaDB stream row-by-row). |
| `nabeh.report.max-concurrent-reports` | `2` | Integer | `1..64`; worker pool size. |
| `nabeh.report.queue-capacity` | `50` | Integer | `0..10,000`; queued admissions beyond running workers. |
| `nabeh.report.max-active-per-actor` | `3` | Integer | Per tenant/actor active limit; overflows return `429 TOO_MANY_ACTIVE_REPORTS`. |
| `nabeh.report.max-estimated-rows` | `2000000` | Long | Reject an `EXPLAIN` estimate above this before streaming. |
| `nabeh.report.ttl` | `7d` | Duration | `1h..365d`; sets `expiresAt` and drives the deletion sweep. |
| `nabeh.report.default-format` | `csv` | String | `csv`; `xlsx` requires Apache POI on the classpath. |
| `nabeh.report.allow-anonymous` | `false` | Boolean | When false, an anonymous caller is rejected with `403 REPORTS_REQUIRE_AUTH`. |
| `nabeh.report.max-question-length` | `4000` | Integer | `1..10,000` characters. |
| `nabeh.report.storage.type` | `auto` | String | `auto` (S3 when configured, else local), `local`, or `s3`. |
| `nabeh.report.s3.bucket` | *(none)* | String | Required when S3 is selected. |
| `nabeh.report.s3.prefix` | `reports/` | String | Object key prefix. |
| `nabeh.report.s3.region` | *(none)* | String | Required for S3 unless `AWS_REGION` is set; local endpoints default to `us-east-1`. |
| `nabeh.report.s3.endpoint` | *(none)* | String | Optional S3-compatible endpoint (LocalStack/MinIO). |
| `nabeh.report.s3.presign-endpoint` | *(none)* | String | Endpoint embedded in presigned URLs; defaults to `endpoint`. |
| `nabeh.report.s3.path-style-access` | `false` | Boolean | Set true for LocalStack/MinIO. |
| `nabeh.report.s3.sse` | `AES256` | String | `AES256` or `none`. |
| `nabeh.report.s3.presigned-download` | `true` | Boolean | Redirect to a presigned URL when the backend supports it. |
| `nabeh.report.s3.presigned-ttl` | `5m` | Duration | `1m..1h`. |
| `nabeh.report.local.path` | `data/reports` | String | Writable report directory; resolved paths must stay under this root. |
| `nabeh.report.metadata.store` | `auto` | String | `auto`, `memory`, or `jdbc`. `auto` uses JDBC when a writable persistence DataSource exists. Tables (`nabeh_reports`, `nabeh_saved_queries`, `nabeh_schedules`, `nabeh_schedule_runs`, `nabeh_notifications`, `nabeh_notification_deliveries`) are created via `nabeh.liquibase.enabled=true` (context `report-jdbc`) or `classpath:db/sql/005-saved-queries.sql`..`007-schedules.sql`, `011-notifications.sql`, and `012-schedule-locale.sql`. |
| `nabeh.report.schedule.enabled` | `true` | Boolean | Admit due saved-query schedules. `false` stops new fires and keeps the definitions. Requires `nabeh.report.startup-fail-orphans=true`. |
| `nabeh.report.schedule.tick` | `1m` | Duration | `15s..5m`. Delay between due sweeps. Nothing fires during startup. |
| `nabeh.report.schedule.max-due-per-tick` | `10` | Integer | `1..100`. How many due favorites one sweep will claim. |
| `nabeh.report.schedule.min-interval` | `1h` | Duration | `15m..24h`. Consecutive fires of one schedule must be at least this far apart. |
| `nabeh.report.schedule.failure-pause-threshold` | `5` | Integer | `1..100`. Guard, schema, and unsupported-format failures in a row pause the schedule. |
| `nabeh.report.schedule.history-size` | `30` | Integer | `1..200`. Schedule-run rows kept per schedule. |
| `nabeh.report.schedule.max-per-query` | `20` | Integer | `1..100`. How many schedules one saved query may have. Enforced on create. |

### Scheduled Report Notifications (`nabeh.notification.*`)

Notifications activate automatically when `nabeh.report.enabled=true`, with the In-App center on and SMTP email delivery off until configured. See [Scheduled Report Notifications](notifications.md) for architecture, FreeMarker email delivery, deep-link flow, and API details.

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.notification.enabled` | `true` | Boolean | Master switch for scheduled report notifications. |
| `nabeh.notification.public-base-url` | `""` | String | Public origin + optional proxy prefix embedded in email download links (`https://` required unless `allow-insecure-base-url=true`; must not end with `nabeh.web.path`). |
| `nabeh.notification.allow-insecure-base-url` | `false` | Boolean | Allows `http://` base URLs for local dev / Docker Compose. |
| `nabeh.notification.dispatch-interval` | `10s` | Duration | Poll interval for `nabeh-notify-dispatch` (`2s..5m`). |
| `nabeh.notification.outbox-retention` | `14d` | Duration | Retention window for completed (`SENT` / `DEAD`) outbox rows (`1d..90d`). |
| `nabeh.notification.in-app.enabled` | `true` | Boolean | Enables `/api/notifications` and the navbar notification bell. |
| `nabeh.notification.in-app.retention` | `30d` | Duration | Inbox item TTL (`1d..365d`). |
| `nabeh.notification.in-app.max-per-actor` | `200` | Integer | Max inbox items retained per `(tenant, actor)` (`20..2000`). |
| `nabeh.notification.email.enabled` | `false` | Boolean | Enables transactional outbox email dispatch (requires optional `spring-boot-starter-mail` and bare `freemarker` on classpath). |
| `nabeh.notification.email.from` | `""` | String | Sender email address (required when `email.enabled=true`). |
| `nabeh.notification.email.from-name` | `"Nabeh Reports"` | String | Sender display name (no CR/LF). |
| `nabeh.notification.email.reply-to` | `""` | String | Optional `Reply-To` address. |
| `nabeh.notification.email.subject-prefix` | `"[Nabeh]"` | String | Email subject prefix (no CR/LF). |
| `nabeh.notification.email.allow-custom-recipient` | `false` | Boolean | When `false`, emails only target the creator's resolved email; custom addresses return `403`. |
| `nabeh.notification.email.allowed-domains` | `[]` | List<String> | Optional lowercase domain allow-list for recipient addresses. |
| `nabeh.notification.email.max-failure-emails-per-schedule-per-day` | `3` | Integer | Daily cap on `REPORT_FAILED` emails per schedule across all outbox statuses (`1..50`). |
| `nabeh.notification.email.smtp.host` | `""` | String | Dedicated SMTP host (isolated from host `spring.mail.*`). |
| `nabeh.notification.email.smtp.port` | `587` | Integer | SMTP port (`1..65535`). |
| `nabeh.notification.email.smtp.auth` | `true` | Boolean | Enable SMTP authentication (requires non-blank `username`). |
| `nabeh.notification.email.smtp.username` | `""` | String | SMTP username. |
| `nabeh.notification.email.smtp.password` | `""` | String | SMTP password. |
| `nabeh.notification.email.smtp.starttls-enabled` | `true` | Boolean | Enable STARTTLS. |
| `nabeh.notification.email.smtp.starttls-required` | `true` | Boolean | Require STARTTLS. |
| `nabeh.notification.email.smtp.ssl-enabled` | `false` | Boolean | Enable implicit SMTPS/TLS. |
| `nabeh.notification.email.smtp.ssl-check-server-identity` | `true` | Boolean | Enforce TLS hostname verification. |
| `nabeh.notification.email.smtp.connection-timeout` | `5s` | Duration | SMTP connect timeout (`1s..60s`). |
| `nabeh.notification.email.smtp.timeout` | `10s` | Duration | SMTP socket read timeout (`1s..60s`). |
| `nabeh.notification.email.smtp.write-timeout` | `10s` | Duration | SMTP socket write timeout (`1s..60s`). |

### Guard

| Property | Default | Type | Description |
|----------|---------|------|-------------|
| `nabeh.guard.dml-intent-check-enabled` | `true` | Boolean | Reject mutative questions before any LLM call. Lexicons and extra phrases are configured via overlay `packs/{tag}/dml-intent-lexicon.yaml` files under `nabeh.i18n.locations` (see [i18n.md](i18n.md)). |

### Security (`Security`)

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.security.allow-anonymous` | `false` | Boolean | Whether unauthenticated web requests are permitted. When `false`, anonymous requests are rejected with HTTP 401 (`UNAUTHENTICATED`). When `true`, requests without credentials are assigned `CallerScope.ANONYMOUS` (intended for local demos only). |

### Server authentication (`nabeh-server` only)

These properties belong to the runnable `nabeh-server` distribution, which ships the
`NabehSecurityConfig` filter chain (form login + optional OIDC). The starter itself stays
authentication-agnostic. See [Security & Hardening Guide](security.md#server-distribution-built-in-authentication).

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.security.auth.local.users[]` | `[]` | List | In-memory users for local form login at `/nabeh/login`. Each entry takes `username`, `password`, and `roles`. |
| `nabeh.security.auth.local.users[].username` | — | String | Login username for the local user entry. |
| `nabeh.security.auth.local.users[].email` | — | String | Optional email address resolved by `ServerCallerEmailResolver` for scheduled report notifications. |
| `nabeh.security.auth.local.users[].password` | — | String | `DelegatingPasswordEncoder` format: `{bcrypt}$2a$...`, `{argon2}$...`, or `{noop}...` for tests. Never commit a production password; override with `NABEH_SECURITY_AUTH_LOCAL_USERS_0_PASSWORD`. |
| `nabeh.security.auth.local.users[].roles` | `NABEH_USER` | List | Spring roles without the `ROLE_` prefix. `NABEH_USER` grants access to `/nabeh/**`; `NABEH_ADMIN` additionally sees actuator health details; `NABEH_MCP` opens only `/mcp` (machine account). MCP tool roles (`NABEH_MCP_ASK`, `NABEH_MCP_SCHEMA`, `NABEH_MCP_SQL`) are checked separately by the tool authorizer. |
| `nabeh.security.auth.oidc.enabled` | `false` | Boolean | Enables Spring Security OAuth2 login. The `keycloak` profile (`application-keycloak.properties`) turns it on. |
| `nabeh.security.auth.oidc.username-attribute` | `preferred_username` | String | OIDC claim used as the display name in the navbar (falls back to full name, email, then subject). |
| `nabeh.security.auth.oidc.roles-attribute` | `realm_access.roles` | String | Dot-separated ID-token claim path holding the roles mapped to `ROLE_*` authorities by `NabehOidcRoleGranter`. |
| `nabeh.session.store` | `memory` | Enum (`memory`, `jdbc`, `redis`) | Where `nabeh-server` stores HTTP login sessions. `jdbc` stores sessions in the writable persistence database (`nabeh.persistence.jdbc.*`, tables `SPRING_SESSION` / `SPRING_SESSION_ATTRIBUTES`, Liquibase context `session-jdbc`) with no Redis required. `redis` enables Spring Session (`nabeh:session` namespace) on `spring.data.redis.*`. Both allow sessions and OIDC flows to work across multiple replicas. |

### OpenTelemetry export (`nabeh.otel`)

These are the only export settings. The server maps them onto its own exporter when `nabeh.otel.enabled=true`. Leave the switch false and the jar does not export.

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.otel.enabled` | `false` | Boolean | Export traces, logs, and metrics. `true` requires exactly one target: `endpoint`, or `host` and `port`. |
| `nabeh.otel.include-statement` | `false` | Boolean | Export `nabeh.question` and `nabeh.sql`. Startup logs a warning that names the receiver host. |
| `nabeh.otel.statement-max-length` | `4096` | Integer | Characters kept for `nabeh.question` and `nabeh.sql`, then `…[truncated]`. Must be at least 64. |
| `nabeh.otel.transport` | `http` | String | `http` or `grpc`. `grpc` applies to traces and logs. Metrics stay HTTP. |
| `nabeh.otel.metrics-endpoint` | empty | String | HTTP or HTTPS base used only when `transport=grpc`. The server appends `/v1/metrics`. Blank leaves OTLP metrics off. |
| `nabeh.otel.endpoint` | empty | String | Full base URL, including scheme and any path prefix, with no trailing slash and without `/v1/traces`. |
| `nabeh.otel.scheme` | `http` | String | Used only with `host` and `port`. |
| `nabeh.otel.host` | empty | String | Receiver host when `endpoint` is blank. |
| `nabeh.otel.port` | empty | String | Receiver port when `endpoint` is blank. |
| `nabeh.otel.path` | empty | String | Path prefix on the host/port base. No trailing slash. Not allowed when `transport=grpc`. |
| `nabeh.otel.authorization` | empty | String | Header value, not the word `Authorization`. Blank sends no auth header. |
| `nabeh.otel.sampling-probability` | unset | String | Trace sampling probability. Unset leaves the runtime default of `0.1`. |
| `nabeh.otel.environment` | empty | String | Copied to the resource attribute `deployment.environment` when set. |

`enabled=true` with both `endpoint` and `host`, or with neither, fails startup. An `endpoint`, `path`, or `metrics-endpoint` that already ends in `/v1/traces`, `/v1/logs`, or `/v1/metrics` fails startup. `metrics-endpoint` set while `transport=http` fails startup. `enabled=false` ignores the target and the authorization value.

### MCP tools (`nabeh-mcp`)

These properties exist only when the host adds the `nabeh-mcp` module. Transport settings stay on `spring.ai.mcp.server.*`. `nabeh-server` adds this module and the WebMVC streamable transport by default; the demo does not. The default surface is `ask`, `explain-schema`, `get-schema`, `search-schema`, and `run-sql`; each tool group can be removed independently.

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.mcp.enabled` | `true` | Boolean | Register the MCP tool surface. |
| `nabeh.mcp.tools.ask` | `true` | Boolean | Register `ask`. A disabled tool is absent from `tools/list`. |
| `nabeh.mcp.tools.schema` | `true` | Boolean | Register `explain-schema`, `get-schema`, and `search-schema`. |
| `nabeh.mcp.tools.sql` | `true` | Boolean | Register `run-sql`. Both this flag and `nabeh.run-sql.enabled` must be true. |
| `nabeh.mcp.max-preview-rows` | `100` | Integer | Ceiling for rows copied into an `ask` or `run-sql` result. The tool argument `maxRows` may request fewer. Minimum 1. Values above `nabeh.query.max-rows` are clamped to that cap. |
| `nabeh.mcp.include-sql` | `true` | Boolean | When `false`, the `ask` result's `sql` field is `null` (not an empty string). The pipeline still generates and runs SQL. |
| `nabeh.mcp.synthesize-answer` | `false` | Boolean | Default for the `ask` argument `synthesizeAnswer` when the client omits it. Does not affect HTTP or in-process callers; the HTTP/chat default remains `true`. |
| `nabeh.mcp.max-result-bytes` | `262144` (256 KiB) | Integer | Approximate serialized preview budget. Exceeding it truncates the preview and adds a warning; the executed `rowCount` is unchanged. `run-sql` still fails closed on its row cap. |
| `nabeh.mcp.schema.search.max-results` | `10` | Integer | Top-K cap for `search-schema`; a caller-provided `topK` can only lower it. |
| `nabeh.mcp.security.enabled` | `false` | Boolean | Require a Spring Security authority before each tool group runs. |
| `nabeh.mcp.security.authority.ask` | `NABEH_MCP_ASK` | String | Authority required by `ask`. |
| `nabeh.mcp.security.authority.schema` | `NABEH_MCP_SCHEMA` | String | Authority required by `explain-schema`, `get-schema`, and `search-schema`. |
| `nabeh.mcp.security.authority.sql` | `NABEH_MCP_SQL` | String | Authority required by `run-sql`. |
| `nabeh.mcp.rate-limit.enabled` | `false` | Boolean | Enable a per-caller token bucket and in-flight cap. |
| `nabeh.mcp.rate-limit.requests-per-minute` | `60` | Integer | Per-caller request rate; overflows return `RATE_LIMITED` with `retryAfterSeconds`. |
| `nabeh.mcp.rate-limit.concurrent-per-caller` | `2` | Integer | Per-caller simultaneous tool calls. `run-sql` and its `dryRun` mode share the same bucket. |
| `nabeh.mcp.audit.enabled` | `false` | Boolean | Emit one structured audit event per tool call with actor, tenant, tool, outcome, duration, row count, and SQL hash. |
| `nabeh.mcp.audit.include-sql` | `false` | Boolean | Include raw SQL in audit events. Off keeps only the hash. |
| `nabeh.mcp.audit.include-question` | `false` | Boolean | Include raw `ask` question text in audit events. |
| `nabeh.mcp.cancellation.enabled` | `true` | Boolean | Connect STREAMABLE request aborts to `QueryCancellation`, so a disconnected client cancels the JDBC statement. STDIO cannot observe aborts. |
| `nabeh.mcp.pagination.max-consecutive-pages` | `5` | Integer | Maximum consecutive `ask(cursor=...)` page fetches per cursor before throwing `PAGINATION_BUDGET_EXCEEDED` (`0` = unlimited). Enforced atomically across concurrent calls. |

MCP tool errors are a JSON envelope in the tool-error text:
`{"code":"TOO_MANY_ROWS","message":"...","retryable":false,"details":{...},"hint":"..."}`.
`run-sql` validates before execution; a database failure after validation is `QUERY_EXECUTION_FAILED`. Its `retryable` flag is true when the driver reports a standard JDBC `SQLTransientException` or `SQLRecoverableException` (or a subclass, such as a timeout or transient-connection exception), and false otherwise, including database-side semantic errors such as an unknown column. `sqlState` is included when the driver supplies it. This keeps the policy portable across databases instead of maintaining vendor-specific SQLState/error-code tables. A plain `SQLException` fails safe as non-retryable. A disconnect cancellation is `QUERY_CANCELLED`. The REST ask path keeps `TOO_MANY_ROWS` for byte overflow; MCP reports the more specific `RESULT_TOO_LARGE`.
`ask` accepts mutually exclusive `question` or `cursor` (`INVALID_REQUEST` if both or neither are sent; `INVALID_CURSOR`, `CURSOR_EXPIRED`, and `PAGINATION_BUDGET_EXCEEDED` on cursor errors) and omits `answer` by default (nullable result fields are omitted, not serialized as JSON `null`, so the structured result passes its generated output schema); set `synthesizeAnswer=true` to pay for the second LLM call. See [MCP Server & Agent Tools](mcp.md) for the full contract.

### Bundled `nabeh-server`

`nabeh-server` depends on `nabeh-mcp` and `spring-ai-starter-mcp-server-webmvc`, so the surface is already on: streamable HTTP at `POST /mcp`, named `nabeh`, with the five tools. There is nothing to add to the Docker image or Compose file.

The endpoint has its own stateless security chain in `NabehSecurityConfig`:

- **HTTP Basic**, no form-login redirect and no CSRF token (MCP clients have neither). The same local users as the chat UI work.
- Any of `NABEH_USER`, `NABEH_ADMIN`, or the machine-only `NABEH_MCP` role may connect.
- `nabeh.mcp.security.enabled=true` gates each tool group on `NABEH_MCP_ASK`, `NABEH_MCP_SCHEMA`, and `NABEH_MCP_SQL` (the `ROLE_*` form is accepted too). The default admin user carries all three; an ordinary `NABEH_USER` can chat but cannot call MCP tools until granted.
- `nabeh.run-sql.enabled=true` keeps caller-authored SQL enabled. Set it, or `nabeh.mcp.tools.sql=false`, to `false` to remove `run-sql` from `tools/list`.
- `NABEH_MCP_ENABLED=false` removes every tool but leaves the rest of the server running.

Example client entry (Claude Desktop / Cursor style; the exact key name depends on the client):

```json
{
  "mcpServers": {
    "nabeh": {
      "type": "http",
      "url": "https://nabeh.example.com/mcp",
      "headers": {
        "Authorization": "Basic BASE64(username:password)"
      }
    }
  }
}
```

Basic credentials are only as safe as the transport, so terminate TLS in front of the server outside a localhost demo. In OIDC mode the browser login is still only for humans: keep at least one local machine account for `/mcp`, or add an OAuth2 resource-server chain in your own `SecurityFilterChain` and leave this one for break-glass access. A dedicated machine account is the recommended shape:

```properties
# role NABEH_MCP opens /mcp; the three tool roles grant the capabilities it needs
NABEH_SECURITY_AUTH_LOCAL_USERS_1_USERNAME=nabeh-agent
NABEH_SECURITY_AUTH_LOCAL_USERS_1_PASSWORD={bcrypt}$2a$12$...
NABEH_SECURITY_AUTH_LOCAL_USERS_1_ROLES=NABEH_MCP,NABEH_MCP_ASK,NABEH_MCP_SCHEMA,NABEH_MCP_SQL
```

The equivalent defaults (including the dev admin roles) are in `docker/compose/.env`. `nabeh-mcp/scripts/test-mcp.py` accepts `--username` and `--password` for this endpoint.

---

## 2. Environment Variable Mappings

Spring Boot maps environment variables to configuration properties automatically using standard relaxed binding rules (UPPERCASE with underscores):

```bash
# Database & Pool
export NABEH_DATASOURCE_URL="jdbc:postgresql://db.prod:5432/retail?sslmode=require"
export NABEH_DATASOURCE_USERNAME="nabeh_reader"
export NABEH_DATASOURCE_PASSWORD="super-secret-password"
export NABEH_DATASOURCE_MAXIMUM_POOL_SIZE="8"

# Semantic Layer, Pipeline & i18n
export NABEH_SEMANTIC_FILES="file:/etc/nabeh/semantic.yaml"
export NABEH_I18N_DEFAULT_LOCALE="en"
export NABEH_I18N_ENABLED_LOCALES="en,ar"
export NABEH_I18N_DATA_LANGUAGE="en"
export NABEH_I18N_LOCATIONS="classpath:nabeh/i18n/,file:/etc/nabeh/i18n/"
export NABEH_I18N_CACHE_TTL="1h"
export NABEH_PIPELINE_FAST_MODE="true"
export NABEH_QUERY_MAX_CONCURRENT_QUERIES="20"
export NABEH_QUERY_COUNT_ON_TRUNCATE="true"
export NABEH_QUERY_EXPLAIN_CHECK_ENABLED="true"
export NABEH_QUERY_MAX_ESTIMATED_ROWS="50000"
export NABEH_ANSWER_FAST_SCALAR="true"
export NABEH_ANSWER_SAMPLE_ROWS="3"

# Schema Linking
export NABEH_SCHEMA_LINKING_ENABLED="true"
export NABEH_SCHEMA_LINKING_MODE="auto"
export NABEH_SCHEMA_LINKING_TOP_K="24"
export NABEH_SCHEMA_LINKING_MAX_TABLES="8"
export NABEH_SCHEMA_LINKING_MAX_COLUMNS_PER_TABLE="20"
export NABEH_SCHEMA_LINKING_FULL_RENDER_MAX_TABLES="12"
export NABEH_SCHEMA_LINKING_MAX_PROMPT_CHARS="16000"

# Caching, Memory & Continuation
export NABEH_CACHE_ENABLED="true"
export NABEH_CACHE_MAX_SIZE="2000"
export NABEH_CACHE_EXPIRE_AFTER="2h"
export NABEH_CACHE_SEMANTIC_SIMILARITY_THRESHOLD="0.92"
export NABEH_MEMORY_ENABLED="true"
export NABEH_MEMORY_STORE="jdbc"
export NABEH_MEMORY_MAX_TURNS="10"
export NABEH_MEMORY_EXPIRE_AFTER="4h"
export NABEH_CONTINUATION_ENABLED="true"
export NABEH_CONTINUATION_STORE="auto"
export NABEH_CONTINUATION_MAX_OFFSET="10000"
export NABEH_PERSISTENCE_JDBC_URL="jdbc:postgresql://db:5432/app"
export NABEH_PERSISTENCE_JDBC_USERNAME="nabeh_store"
export NABEH_PERSISTENCE_JDBC_PASSWORD="secret"
export NABEH_SCHEMA_LINKING_STORE="jdbc"
export NABEH_SCHEMA_LINKING_JDBC_TABLE="nabeh_schema_index"
export NABEH_LIQUIBASE_ENABLED="true"

# Feedback, Audit, Chat History & Web
export NABEH_FEEDBACK_ENABLED="true"
export NABEH_FEEDBACK_STORE="jdbc"
export NABEH_CHAT_HISTORY_ENABLED="true"
export NABEH_WEB_PATH="/nabeh"
export NABEH_SESSION_STORE="redis"

# Async reports
export NABEH_REPORT_ENABLED="true"
export NABEH_REPORT_DEFAULT_FORMAT="csv"
export NABEH_REPORT_STORAGE_TYPE="local"
export NABEH_REPORT_LOCAL_PATH="/var/lib/nabeh/reports"
export NABEH_REPORT_METADATA_STORE="jdbc"
export NABEH_REPORT_MAX_CONCURRENT_REPORTS="2"

# Scheduled report notifications
export NABEH_NOTIFICATION_ENABLED="true"
export NABEH_NOTIFICATION_IN_APP_ENABLED="true"
export NABEH_NOTIFICATION_PUBLIC_BASE_URL="https://nabeh.example.com"
export NABEH_NOTIFICATION_EMAIL_ENABLED="true"
export NABEH_NOTIFICATION_EMAIL_FROM="noreply@example.com"
export NABEH_NOTIFICATION_EMAIL_SMTP_HOST="smtp.example.com"
export NABEH_NOTIFICATION_EMAIL_SMTP_PORT="587"
export NABEH_NOTIFICATION_EMAIL_SMTP_USERNAME="smtp-user"
export NABEH_NOTIFICATION_EMAIL_SMTP_PASSWORD="secret"

# MCP tools (only when nabeh-mcp is on the classpath)
export NABEH_MCP_ENABLED="true"
export NABEH_MCP_MAX_PREVIEW_ROWS="100"
export NABEH_MCP_INCLUDE_SQL="true"
export NABEH_MCP_SYNTHESIZE_ANSWER="false"
export NABEH_MCP_MAX_RESULT_BYTES="262144"
export NABEH_MCP_TOOLS_ASK="true"
export NABEH_MCP_TOOLS_SCHEMA="true"
export NABEH_MCP_TOOLS_SQL="true"
export NABEH_MCP_CANCELLATION_ENABLED="true"
export NABEH_MCP_PAGINATION_MAX_CONSECUTIVE_PAGES="5"

# Caller-authored SQL (run-sql)
export NABEH_RUN_SQL_ENABLED="true"
export NABEH_RUN_SQL_MAX_ROWS="1000"
export NABEH_RUN_SQL_COUNT_CHECK="auto"
export NABEH_RUN_SQL_MAX_SQL_CHARS="4000"

# Optional MCP enterprise layer (defaults off)
export NABEH_MCP_SECURITY_ENABLED="false"
export NABEH_MCP_RATE_LIMIT_ENABLED="false"
export NABEH_MCP_AUDIT_ENABLED="false"
```

---

## 3. Customizing & Swapping Beans

Every core component in Nabeh is registered with `@ConditionalOnMissingBean`, allowing host applications to seamlessly substitute custom implementations by simply declaring their own `@Bean`:

| Component | Default Implementation | Extension Point / Replacement |
|---|---|---|
| `NabehService` | `DefaultNabehService` | Implement `io.github.nabehhq.nabeh.api.NabehService` |
| `SqlPlanner` | `DefaultSqlPlanner` | Implement `io.github.nabehhq.nabeh.pipeline.SqlPlanner` |
| `SqlGuard` | `SqlGuard` (JSqlParser 5.4 AST) | Declare custom `SqlGuard` bean |
| `ReadOnlyQueryExecutor` | `ReadOnlyQueryExecutor` (JDBC) | Declare custom `ReadOnlyQueryExecutor` bean |
| `ExplainPlanAnalyzer` | `DefaultExplainPlanAnalyzer` | Implement custom plan parsing (e.g. Oracle or Snowflake) |
| `NabehQueryCache` | `SemanticNabehQueryCache` (memory), `RedisNabehQueryCache`, or `PgVectorNabehQueryCache` | Declare a custom `NabehQueryCache` bean |
| `NabehConversationMemory` | `InMemoryNabehConversationMemory`, `JdbcNabehConversationMemory`, or `RedisNabehConversationMemory` | Declare a bean and leave `nabeh.memory.store=memory` |
| `PaginationCursorStore` | `InMemoryPaginationCursorStore`, `JdbcPaginationCursorStore`, or `RedisPaginationCursorStore` | Declare a bean and leave `nabeh.continuation.store=memory` (or `auto` with `nabeh.memory.store=memory`) |
| `ContinuationIntentClassifier` | `ContinuationIntentClassifier` (`LanguagePacks` + `SemanticModel`) | Declare custom `ContinuationIntentClassifier` bean (or extend phrases via `nabeh.i18n.locations` `packs/{tag}/continuation-lexicon.yaml`) |
| `ContinuationService` | `ContinuationService` | Declare custom `ContinuationService` bean |
| `LocaleRegistry` | `LocaleRegistry` (`nabeh.i18n.locations`) | Declare custom `LocaleRegistry` bean |
| `IcuMessageFormatter` | `IcuMessageFormatter` (`DOUBLE_OPTIONAL`, `nu-latn`) | Declare custom `IcuMessageFormatter` bean |
| `MessageCatalog` | `MessageCatalog` (`messages/{tag}.json`) | Declare custom `MessageCatalog` bean |
| `LanguagePacks` | `LanguagePacks` (`packs/{tag}/...`) | Declare custom `LanguagePacks` bean |
| `CallerLocaleResolver` | No-op in starter; `ServerCallerLocaleResolver` in `nabeh-server` | Declare a `CallerLocaleResolver` bean to supply `preferredLocale` on `/api/me` and fallback `notifyLocale` on schedules |
| `nabehSchemaVectorStore` | `SimpleVectorStore` (memory) or `PgVectorStore`/`RedisVectorStore` when `nabeh.schema-linking.store=jdbc\|redis` | Declare a `VectorStore` bean named `nabehSchemaVectorStore` and leave `nabeh.schema-linking.store=memory` |
| `NabehFeedbackRepository` | `InMemoryNabehFeedbackRepository`, `JdbcNabehFeedbackRepository`, or `RedisNabehFeedbackRepository` | Declare a bean and leave `nabeh.feedback.store=memory` |
| `NabehCallerResolver` | `DefaultNabehCallerResolver` | Implement `NabehCallerResolver` (e.g., to extract multi-tenant `tenantId` claims or headers) |
| `AskAudit` | `InMemoryAskAudit` or `JdbcAskAudit` | Implement `AskAudit` |
| `NabehChatHistory` | `NabehChatHistory` (`InMemoryChatHistoryStore` / `JdbcChatHistoryStore`) | Declare custom `ChatHistoryStore` or `NabehChatHistory` bean |
| `SpringLiquibase` | `nabehLiquibase` (when `nabeh.liquibase.enabled=true`) | Declare a custom `SpringLiquibase` bean or disable `nabeh.liquibase.enabled` |
| `ReportStorage` | `LocalReportStorage` or `S3ReportStorage` | Implement `ReportStorage` |
| `ReportMetadataRepository` | `InMemoryReportMetadataRepository` or `JdbcReportMetadataRepository` | Implement `ReportMetadataRepository` |
| `SavedQueryRepository` | `InMemorySavedQueryRepository` or `JdbcSavedQueryRepository` | Implement `SavedQueryRepository` |
| `ScheduleRepository` | `InMemoryScheduleRepository` or `JdbcScheduleRepository` | Implement `ScheduleRepository` |
| `NotificationRepository` | `InMemoryNotificationRepository` or `JdbcNotificationRepository` | Implement `NotificationRepository` |
| `NotificationDeliveryRepository` | `InMemoryNotificationDeliveryRepository` or `JdbcNotificationDeliveryRepository` | Implement `NotificationDeliveryRepository` |
| `CallerEmailResolver` | No-op in starter; `ServerCallerEmailResolver` in `nabeh-server` | Declare a `CallerEmailResolver` bean to resolve caller emails from your host auth |
| `nabehPersistenceDataSource` | Pool from `nabeh.persistence.jdbc.url`, else the application DataSource (not `nabehDataSource`) | Declare this bean to point writes at a chosen pool. |
| `nabehPersistenceRedisConnectionFactory` | Host `RedisConnectionFactory` or one built from `nabeh.persistence.redis.*` | Declare this bean to select a specific Redis connection. |

### Example 1: Multi-ChatModel Setup

When using multiple LLM providers (e.g. OpenAI for general application chat and local Ollama for SQL generation):

```java
@Configuration
public class MyAiConfig {

    @Bean
    public ChatModel openAiChatModel(...) {
        // General app chat model
        return ...;
    }

    @Bean
    @NabehChatModel // Nabeh explicitly picks this bean
    public ChatModel ollamaSqlModel(...) {
        // Dedicated coder model for SQL generation
        return ...;
    }
}
```

### Example 2: Custom Feedback Repository

Feedback persists to JDBC or Redis out of the box with `nabeh.feedback.store=jdbc|redis`. To store it somewhere else (for example MongoDB), declare your own `@Bean` and leave `nabeh.feedback.store=memory`; combining a custom bean with `store=jdbc|redis` fails startup:

```java
@Configuration
public class EnterpriseNabehConfig {

    @Bean
    public NabehFeedbackRepository customFeedbackRepository(JdbcTemplate jdbcTemplate) {
        return new NabehFeedbackRepository() {
            @Override
            public void save(FeedbackEntry entry) {
                jdbcTemplate.update(
                    "INSERT INTO nabeh_feedback (entry_id, conversation_key, actor_id, question, sql_text, rating, comment_text, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    entry.id(), entry.conversationId(), entry.actorId(), entry.question(), entry.sql(),
                    entry.rating().name(), entry.comment(), entry.timestampMillis()
                );
            }

            @Override
            public List<FeedbackEntry> findAll(int limit) {
                // Query persisted table ordered by newest first, capped at limit
                return ...;
            }

            @Override
            public List<FeedbackEntry> findPositive(int limit) {
                // Query POSITIVE entries ordered by newest first, capped at limit
                return ...;
            }

            @Override
            public long count() {
                Long n = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM nabeh_feedback", Long.class);
                return n != null ? n : 0L;
            }
        };
    }
}
```

---

## 4. MCP host recipes

`nabeh-mcp` is a library. Add it next to `nabeh-spring-boot-starter`, then add exactly one Spring AI 2.0.1 MCP server starter. The default tools are `ask`, `explain-schema`, `get-schema`, `search-schema`, and `run-sql`. `run-sql` accepts caller-authored SQL but never around the product guard: it is SELECT-only, single-statement, schema-allow-listed, EXPLAIN-guarded, and fails with `TOO_MANY_ROWS` instead of truncating. Use the read-only `nabeh.datasource` user. Kill switches: `nabeh.mcp.tools.sql=false` or `nabeh.run-sql.enabled=false` removes `run-sql` entirely. See [MCP Server & Agent Tools](mcp.md) for full tool schemas, error envelopes, RBAC, and rate limiting.

`ask` is lean by default: it returns SQL, columns, and rows, and omits `answer` (nullable fields are omitted from the structured result). An agent that owns its own LLM should leave it that way. Set `synthesizeAnswer=true` per call (or `nabeh.mcp.synthesize-answer=true`) when the client wants Nabeh's prose summary. The chat UI has a **Generate explanation** toggle and a per-result action.

STDIO runs as `CallerScope.HOST`, because the process owner is the caller. HTTP does not. An HTTP call with no authenticated actor is rejected unless `nabeh.security.allow-anonymous=true`, in which case it runs as `ANONYMOUS`. Spring's HTTP MCP endpoint does not authenticate by itself. Put a security filter on `/mcp` before that port is reachable beyond localhost.

### Local agent, STDIO

A separate process from the chat UI. Stdout is the protocol, so logs go to stderr.

```xml
<dependency>
  <groupId>io.github.nabeh-hq</groupId>
  <artifactId>nabeh-mcp</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.ai</groupId>
  <artifactId>spring-ai-starter-mcp-server</artifactId>
</dependency>
```

```properties
spring.ai.mcp.server.stdio=true
spring.main.web-application-type=none
spring.main.banner-mode=off
logging.pattern.console=%d{HH:mm:ss.SSS} %logger - %msg%n
```

Point the console appender at stderr (`logging.pattern` is not enough on every setup; set the encoder's target to `System.err` in `logback-spring.xml` if the agent reports a broken handshake). Reuse the web app's `nabeh.datasource.*` read-only user and `nabeh.semantic.files`. Do not enable STDIO inside the process that serves `/nabeh`.

### Same process as the chat UI, streamable HTTP

```xml
<dependency>
  <groupId>io.github.nabeh-hq</groupId>
  <artifactId>nabeh-mcp</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.ai</groupId>
  <artifactId>spring-ai-starter-mcp-server-webmvc</artifactId>
</dependency>
```

```properties
spring.ai.mcp.server.protocol=STREAMABLE
server.address=127.0.0.1
```

Leave `spring.ai.mcp.server.stdio` unset. `allow-anonymous=true` is only appropriate together with `server.address=127.0.0.1`. A public bind needs a real filter on `/mcp`.
