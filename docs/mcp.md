# MCP Server & Agent Tools (`nabeh-mcp`)

The `nabeh-mcp` module exposes Nabeh's guarded, read-only SQL analytics pipeline over the **Model Context Protocol (MCP)** so external AI agents (such as Claude Desktop, Cursor, or custom agent frameworks) can discover the catalog, ask natural-language questions, paginate results with zero LLM calls, and execute validated `SELECT` statements.

Every MCP tool runs through the same security boundaries as the REST API: the dedicated read-only `nabeh.datasource`, `SqlGuard` AST validation, `ExplainPlanAnalyzer`, `denyColumns` sanitization, row/byte caps, and statement timeouts.

---

## 1. Architecture & Transports

`nabeh-mcp` is a Spring Boot library built on Spring AI MCP annotations (`spring-ai-mcp-annotations`). Host applications add `nabeh-mcp` alongside `nabeh-spring-boot-starter` and **one** Spring AI MCP server transport starter:

| Transport | Spring AI Starter | Endpoint / Channel | Caller Identity (`McpCallerResolver`) |
| :--- | :--- | :--- | :--- |
| **Streamable HTTP** | `spring-ai-starter-mcp-server-webmvc` | `POST /mcp` (configurable via `spring.ai.mcp.server.streamable-http.mcp-endpoint`) | Resolved from the `HttpServletRequest` via `NabehCallerResolver` (`NabehMcpWebMvcTransportConfiguration` attaches `NabehMcpHttp::extract`). Unauthenticated calls fail with `UNAUTHENTICATED` unless `nabeh.security.allow-anonymous=true`. |
| **STDIO** | `spring-ai-starter-mcp-server` | Process `stdin` / `stdout` (`spring.ai.mcp.server.stdio=true`) | Runs as `CallerScope.HOST` (the local process owner). Logs must be directed to `stderr`. |

`NabehMcpAutoConfiguration` activates automatically when `McpTool` and a `NabehService` bean are present and `nabeh.mcp.enabled=true` (the default).

---

## 2. Tool Surface

`nabeh-mcp` registers five tools across three independently toggleable tool beans. Disabling a tool group omits its tools from `tools/list` completely.

All tools declare MCP annotations (`readOnlyHint`, `destructiveHint`, `idempotentHint`, `openWorldHint`), enable typed JSON output schemas (`generateOutputSchema = true`), and serialize with `@JsonInclude(NON_NULL)` so omitted optional fields pass output-schema validation.

| Tool | Bean / Toggle | Annotations | Purpose |
| :--- | :--- | :--- | :--- |
| `ask` | `NabehAskTool` (`nabeh.mcp.tools.ask`) | `readOnly=true`, `destructive=false`, `idempotent=false`, `openWorld=true` | Natural-language Q&A (English/Arabic) or zero-LLM cursor pagination over a prior result set. |
| `get-schema` | `NabehSchemaTools` (`nabeh.mcp.tools.schema`) | `readOnly=true`, `destructive=false`, `idempotent=true`, `openWorld=false` | Full sanitized schema in one call (same payload as `GET /api/schema`), with optional table filter. |
| `search-schema` | `NabehSchemaTools` (`nabeh.mcp.tools.schema`) | `readOnly=true`, `destructive=false`, `idempotent=true`, `openWorld=false` | Ranked schema search via `SchemaLinker` (vector/hybrid) with keyword fallback. |
| `explain-schema` | `NabehSchemaTools` (`nabeh.mcp.tools.schema`) | `readOnly=true`, `destructive=false`, `idempotent=true`, `openWorld=false` | Compact catalog index (no `table` arg) or single-table column/join/example detail. |
| `run-sql` | `NabehRunSqlTool` (`nabeh.mcp.tools.sql` **and** `nabeh.run-sql.enabled`) | `readOnly=true`, `destructive=false`, `idempotent=false`, `openWorld=false` | Execute caller-authored `SELECT` SQL with fail-closed row cap enforcement and optional `dryRun`. |

---

### 2.1 `ask`

Executes a natural-language question through the Nabeh pipeline, or fetches another page of a previous `ask` result deterministically with zero LLM calls.

**Parameters**

| Parameter | Type | Required | Description |
| :--- | :--- | :--- | :--- |
| `question` | `string` | Conditional | Natural-language question in English or Arabic. Mutually exclusive with `cursor`. |
| `cursor` | `string` | Conditional | Opaque `nextCursor` or `prevCursor` token from a prior `ask` response. Omit `question` when passing `cursor`. |
| `timezone` | `string` | No | IANA timezone (e.g. `Africa/Cairo`). Defaults to `nabeh.query.timezone`. |
| `conversationId` | `string` | No | Reuse to attach multi-turn conversation memory across follow-up calls. |
| `maxRows` | `integer` | No | Preview row ceiling for this call (`>= 1`). Clamped to `min(nabeh.mcp.max-preview-rows, nabeh.query.max-rows)`. |
| `synthesizeAnswer` | `string` | No | `"true"` or `"false"`. Defaults to `nabeh.mcp.synthesize-answer` (`false`) so agents do not pay for a second LLM call unless requested. Passing `"true"` when `nabeh.answer.enabled=false` returns `ANSWER_FORCED_OFF`. |

Passing both `question` and `cursor`—or neither—fails with `INVALID_REQUEST`.

**Response (`AskToolResult`)**

| Field | Type | Notes |
| :--- | :--- | :--- |
| `answer` | `string` | Omitted by default (`synthesizeAnswer=false`). |
| `sql` | `string` | Executed SQL; omitted when `nabeh.mcp.include-sql=false`. |
| `explanation` | `string` | Planner explanation, when available. |
| `language` | `string` | Detected question language (e.g. `en`, `ar`). |
| `columns` | `ColumnMeta[]` | Column names and JDBC/semantic types. |
| `rows` | `object[]` | Preview rows (capped by `maxRows`, `nabeh.mcp.max-preview-rows`, and `nabeh.mcp.max-result-bytes`). |
| `rowCount` | `integer` | Rows returned by the executed page query before preview byte/row capping. |
| `totalRowCount` | `integer` | Optional total count when `nabeh.query.count-on-truncate=true` and `hasMore=true`. |
| `truncated` | `boolean` | `true` if preview rows were capped by `maxRows` or `nabeh.mcp.max-result-bytes`. |
| `offset` / `limit` | `integer` | Current slice offset and page stride when pagination metadata is present. |
| `hasMore` | `boolean` | `true` when additional rows exist beyond the returned preview. |
| `nextCursor` / `prevCursor` | `string` | Opaque caller-scoped `v1` capability cursors for adjacent pages. |
| `continuationHint` | `string` | Actionable instruction telling the agent which rows were returned and the exact `cursor` to pass next. |
| `warnings` | `string[]` | Truncation, EXPLAIN, or byte-cap warnings. |

**Zero-LLM Cursor Pagination & Safeguards**

- Passing `cursor` invokes `NabehService.fetchPage(...)` directly—rewriting `LIMIT`/`OFFSET` via AST, re-validating through `SqlGuard` + `EXPLAIN`, and skipping the LLM and query cache. Works both with and without `conversationId`.
- **Consecutive page budget**: `nabeh.mcp.pagination.max-consecutive-pages` (default `5`; `0` disables the cap) limits consecutive cursor fetches per cursor atomically across concurrent requests. Exceeding it returns `PAGINATION_BUDGET_EXCEEDED`.
- **Byte-cap alignment**: If `nabeh.mcp.max-result-bytes` truncates a page before `rowCount`, `NabehMcpTools` advances `nextCursor` to `offset + shown` (and syncs stateful cursors via `syncServedRows`) so the next page resumes cleanly without skipping rows. If even the first row exceeds `max-result-bytes` (`shown == 0`), `hasMore` is forced to `false` and `nextCursor` is cleared to prevent an infinite pagination loop.

---

### 2.2 `get-schema`

Returns the complete sanitized catalog (`SanitizedSchemaResponse`)—the same structure exposed by `GET /nabeh/api/schema`. All `denyColumns` are stripped, and any `verifiedQueries` referencing denied columns are filtered out.

**Parameters**

| Parameter | Type | Required | Description |
| :--- | :--- | :--- | :--- |
| `tables` | `string` | No | Comma-separated table names (case-insensitive) to filter the response. Omit to return all tables. |

If a requested table does not exist, returns `UNKNOWN_TABLE` with up to 3 closest table names (ranked by Levenshtein distance and semantic synonyms) in `details.candidates`.

**Response (`SanitizedSchemaResponse`)**

`catalog`, `dialect`, `tables` (columns with types, descriptions, samples, enums, PK flags, and joins), `verifiedQueries`, `businessTerms`, and `schemaVersion` (stable content hash for client-side caching).

---

### 2.3 `search-schema`

Finds relevant tables, columns, and business terms for a natural-language topic without loading the entire catalog.

**Parameters**

| Parameter | Type | Required | Description |
| :--- | :--- | :--- | :--- |
| `query` | `string` | Yes | Natural-language topic or keywords (e.g. `"revenue by city"`). |
| `topK` | `integer` | No | Maximum matches to return. Clamped to `nabeh.mcp.schema.search.max-results` (default `10`). |

Uses `SchemaLinker` in `ALWAYS` mode (dense vector + keyword fusion) when available, and falls back to keyword scoring over sanitized table names, descriptions, synonyms, columns, and business terms if the linker is absent or unavailable (adding a warning in `warnings`). Denied columns are never included.

**Response (`SearchSchemaResult`)**

`schemaVersion`, `query`, `matches` (each containing `table`, `score`, `matchedColumns`, `matchedTerms`), and `warnings`.

---

### 2.4 `explain-schema`

Provides either a compact catalog index or detailed metadata for one table.

**Parameters**

| Parameter | Type | Required | Description |
| :--- | :--- | :--- | :--- |
| `table` | `string` | No | Table name (case-insensitive). Omit for the compact catalog index. |

**Response (`ExplainSchemaResult`)**

- **Index call (`table` omitted)**: `catalog`, `dialect`, `schemaVersion`, `tables` (`name`, `description`, `columnNames`), `businessTerms` (`name`, `description`), `verifiedQuestions`.
- **Detail call (`table` provided)**: `catalog`, `dialect`, `schemaVersion`, `table`, `description`, `synonyms`, `columns`, `joins`, `verifiedQueries` (filtered to the table and excluding denied columns). Unknown tables fail with `UNKNOWN_TABLE` and closest-name candidates.

---

### 2.5 `run-sql`

Executes caller-authored `SELECT` SQL against the read-only database through Nabeh's full validation pipeline. Registered only when **both** `nabeh.run-sql.enabled=true` and `nabeh.mcp.tools.sql=true` (`RunSqlToolCondition`).

**Parameters**

| Parameter | Type | Required | Description |
| :--- | :--- | :--- | :--- |
| `sql` | `string` | Yes | Single `SELECT` statement within `nabeh.run-sql.max-sql-chars` (default `4000`). |
| `dryRun` | `string` | No | `"true"` validates AST and runs `EXPLAIN` without executing the query. |
| `maxRows` | `integer` | No | Preview row ceiling in the response; does **not** raise the execution row cap. |

**Fail-Closed Execution Contract**

Unlike `ask` (which clamps or injects `LIMIT`), `run-sql` enforces `LimitPolicy.REJECT` and **never silently truncates** an oversized query:

1. Rejects blank SQL (`INVALID_SQL`) or SQL longer than `nabeh.run-sql.max-sql-chars` (`SQL_TOO_LONG`).
2. Validates through `SqlGuard` (`SELECT`-only, single statement, allow-listed tables, CTE isolation, `denyColumns`, denied functions, no locking clauses). An explicit `LIMIT` above the effective cap (`min(nabeh.run-sql.max-rows, nabeh.query.max-rows)`) fails with `LIMIT_EXCEEDS_CAP`.
3. Acquires a slot from the global `nabeh.query.max-concurrent-queries` semaphore (`TOO_MANY_CONCURRENT_QUERIES` if saturated) and runs `ExplainPlanAnalyzer` (`EXPLAIN_RUNAWAY_SCAN` / `EXPLAIN_UNAVAILABLE`).
4. When `dryRun=true`, returns immediately with `estimatedRows` and empty `rows`.
5. Otherwise checks the row cap according to `nabeh.run-sql.count-check`:
   - `auto` (default): executes with a server-side `LIMIT cap + 1` probe in a single round-trip; receiving `cap + 1` rows fails with `TOO_MANY_ROWS`.
   - `always`: runs `SELECT COUNT(*)` first (when no explicit `LIMIT <= cap` is present), failing with `TOO_MANY_ROWS` on overflow or `COUNT_FAILED` if the count probe fails.
6. Enforces `nabeh.query.statement-timeout` and `nabeh.query.max-bytes` (`RESULT_TOO_LARGE`).

**Response (`RunSqlToolResult`)**

`sql` (sanitized), `dryRun`, `estimatedRows`, `columns`, `rows` (preview), `rowCount` (actual executed row count, not preview length), `truncated` (whether the response preview was capped by `maxRows` or `max-result-bytes`), and `warnings`.

---

## 3. Governance, Security & Observability

### Per-Tool RBAC (`SpringSecurityMcpToolAuthorizer`)

When Spring Security is on the classpath and `nabeh.mcp.security.enabled=true` (`false` in the starter; `true` in `nabeh-server`), every tool invocation checks the authenticated principal's authorities before running:

| Tool Group | Default Authority | Property |
| :--- | :--- | :--- |
| `ask` | `NABEH_MCP_ASK` | `nabeh.mcp.security.authority.ask` |
| `explain-schema`, `get-schema`, `search-schema` | `NABEH_MCP_SCHEMA` | `nabeh.mcp.security.authority.schema` |
| `run-sql` | `NABEH_MCP_SQL` | `nabeh.mcp.security.authority.sql` |

Both the bare authority (`NABEH_MCP_ASK`) and Spring's role-prefixed form (`ROLE_NABEH_MCP_ASK`) are accepted, so local user roles and OIDC role mappers work seamlessly. Unauthenticated callers receive `UNAUTHENTICATED`; missing authorities return `FORBIDDEN` with `details.requiredAuthority`.

### Per-Caller Rate Limiting (`McpRateLimiter`)

Disabled by default (`nabeh.mcp.rate-limit.enabled=false`). When enabled, keys each caller by `actorId|tenantId` with:

- A token bucket (`nabeh.mcp.rate-limit.requests-per-minute`, default `60`).
- A concurrent in-flight cap (`nabeh.mcp.rate-limit.concurrent-per-caller`, default `2`; `run-sql` and `dryRun` share the same bucket).

Overflows return `RATE_LIMITED` with `retryAfterSeconds` in `details`. The global `nabeh.query.max-concurrent-queries` semaphore continues to protect database concurrency.

### Structured Audit Logging (`McpAudit`)

Disabled by default (`nabeh.mcp.audit.enabled=false`). When enabled, emits one best-effort JSON audit record per tool call to SLF4J logger/marker `NABEH_MCP_AUDIT` and publishes a Spring `McpAudit.AuditRecord` application event:

- Always includes: `ts`, `requestId`, `actorId`, `tenantId`, `tool`, `outcome`, `errorCode`, `durationMs`, `rowCount`, `bytes`, `sqlHash` (SHA-256), `questionHash` (SHA-256), `remoteAddress`, `protocolVersion`.
- Raw `sql` and `question` are **excluded by default** and opt-in via `nabeh.mcp.audit.include-sql=true` and `nabeh.mcp.audit.include-question=true`.
- Sink failures never fail tool execution and increment the `nabeh.mcp.audit.dropped` counter.

### Client Disconnect Cancellation (`McpRequestCancellation`)

Enabled by default (`nabeh.mcp.cancellation.enabled=true`). On Streamable HTTP transports, attaches a Servlet `AsyncListener` (`onComplete`, `onTimeout`, `onError`) to `JdbcQueryCancellation` so an aborted client request calls `Statement.cancel()` instead of waiting for `nabeh.query.statement-timeout`. Cancelled queries report `QUERY_CANCELLED`. STDIO transports cannot observe client disconnects.

### Metrics & OpenTelemetry Observations

- Micrometer observation `nabeh.mcp` (tags: `tool`, `outcome`, `error`, `rowCount`, plus actor/tenant and opt-in statements governed by `nabeh.otel.include-statement`).
- Counter `nabeh.mcp.calls` (tags: `tool`, `outcome`).
- Timer `nabeh.mcp.latency` (tag: `tool`).
- Counter `nabeh.answer.skipped` (tag: `channel=mcp`) when `ask` runs without Stage 6 synthesis.
- Counter `nabeh.mcp.audit.dropped` when an audit sink throws.

---

## 4. Structured Error Contract (`McpErrorMapper`)

Because MCP exposes tool errors as text, `McpErrorMapper` wraps every exception into a deterministic JSON envelope inside the tool error text:

```json
{
  "code": "TOO_MANY_ROWS",
  "message": "Query would return more than 1000 rows",
  "retryable": false,
  "details": {
    "maxRows": 1000
  },
  "hint": "Add a WHERE clause, aggregate the data, or add LIMIT 1000 (or less), then call the tool again."
}
```

| Error Code | Retryable | Trigger / Notes |
| :--- | :---: | :--- |
| `UNAUTHENTICATED` | `false` | Missing or anonymous authentication on HTTP `/mcp` (or when `nabeh.mcp.security.enabled=true`). |
| `FORBIDDEN` | `false` | Caller lacks the required per-tool authority (`details.requiredAuthority`). |
| `RATE_LIMITED` | `true` | Per-caller rate limit or concurrency cap exceeded (`details.retryAfterSeconds`). |
| `INVALID_REQUEST` | `false` | `ask` called with both `question` and `cursor`, or neither. |
| `INVALID_CURSOR` | `false` | Malformed or unauthorized cursor token passed to `ask(cursor=...)`. |
| `CURSOR_EXPIRED` | `false` | Pagination cursor exceeded its TTL. |
| `PAGINATION_BUDGET_EXCEEDED` | `false` | Exceeded `nabeh.mcp.pagination.max-consecutive-pages` (`details.maxPages`). |
| `ANSWER_FORCED_OFF` | `false` | Client requested `synthesizeAnswer=true` while `nabeh.answer.enabled=false`. |
| `UNKNOWN_TABLE` | `false` | Requested table not found in `explain-schema` or `get-schema` (`details.candidates`). |
| `RUN_SQL_DISABLED` | `false` | `run-sql` invoked while `nabeh.run-sql.enabled=false`. |
| `INVALID_SQL` / `SQL_TOO_LONG` | `false` | Blank SQL or SQL exceeding `nabeh.run-sql.max-sql-chars`. |
| `GUARD_REJECTED` | `false` | `SqlGuard` AST violation (`details.violations`). |
| `LIMIT_EXCEEDS_CAP` | `false` | Explicit `LIMIT` in `run-sql` exceeds effective `maxRows` cap. |
| `EXPLAIN_RUNAWAY_SCAN` / `EXPLAIN_UNAVAILABLE` | `false` | Pre-flight `EXPLAIN` rejected a runaway scan or could not produce a plan. |
| `TOO_MANY_ROWS` | `false` | `run-sql` result exceeds `maxRows` cap (`details.maxRows`). |
| `COUNT_FAILED` | `false` | Pre-execution `SELECT COUNT(*)` failed under `nabeh.run-sql.count-check=always`. |
| `RESULT_TOO_LARGE` | `false` | Executed result exceeded `nabeh.query.max-bytes` (`details.bytes`, `details.maxBytes`). |
| `TOO_MANY_CONCURRENT_QUERIES` | `true` | Global database query semaphore (`nabeh.query.max-concurrent-queries`) is full. |
| `EXECUTION_TIMEOUT` | `true` | Statement exceeded `nabeh.query.statement-timeout`. |
| `QUERY_CANCELLED` | `true` | Client disconnected during execution. |
| `QUERY_EXECUTION_FAILED` | *dynamic* | Database error after validation. `retryable` is `true` for standard JDBC `SQLTransientException` / `SQLRecoverableException` subclasses and `false` otherwise (`sqlState` included when supplied). |
| `LLM_UNAVAILABLE` | `true` | Underlying Spring AI `ChatModel` timed out or failed. |
| `INTERNAL_ERROR` | `false` | Unexpected server-side error. |

---

## 5. Configuration Reference

### `nabeh.mcp.*`

| Property | Default | Type | Description |
| :--- | :--- | :--- | :--- |
| `nabeh.mcp.enabled` | `true` | Boolean | Master switch for registering the MCP tool surface. |
| `nabeh.mcp.tools.ask` | `true` | Boolean | Register `ask`. |
| `nabeh.mcp.tools.schema` | `true` | Boolean | Register `explain-schema`, `get-schema`, and `search-schema`. |
| `nabeh.mcp.tools.sql` | `true` | Boolean | Register `run-sql` (also requires `nabeh.run-sql.enabled=true`). |
| `nabeh.mcp.max-preview-rows` | `100` | Integer | Maximum preview rows returned by `ask` or `run-sql` (`>= 1`, clamped to `nabeh.query.max-rows`). |
| `nabeh.mcp.include-sql` | `true` | Boolean | Include generated SQL in `ask` responses (`false` omits `sql`). |
| `nabeh.mcp.synthesize-answer` | `false` | Boolean | Default for `ask`'s `synthesizeAnswer` argument when omitted by the client. |
| `nabeh.mcp.max-result-bytes` | `262144` | Integer | Approximate serialized UTF-8 JSON preview budget (256 KiB). |
| `nabeh.mcp.schema.search.max-results` | `10` | Integer | Maximum `topK` results for `search-schema` (`>= 1`). |
| `nabeh.mcp.security.enabled` | `false` | Boolean | Require per-tool Spring Security authorities (`true` in `nabeh-server`). |
| `nabeh.mcp.security.authority.ask` | `NABEH_MCP_ASK` | String | Authority required for `ask`. |
| `nabeh.mcp.security.authority.schema` | `NABEH_MCP_SCHEMA` | String | Authority required for schema tools. |
| `nabeh.mcp.security.authority.sql` | `NABEH_MCP_SQL` | String | Authority required for `run-sql`. |
| `nabeh.mcp.rate-limit.enabled` | `false` | Boolean | Enable per-caller token bucket and concurrency cap. |
| `nabeh.mcp.rate-limit.requests-per-minute` | `60` | Integer | Per-caller token bucket refill rate (`>= 1`). |
| `nabeh.mcp.rate-limit.concurrent-per-caller` | `2` | Integer | Maximum simultaneous MCP tool calls per caller (`>= 1`). |
| `nabeh.mcp.audit.enabled` | `false` | Boolean | Emit structured `NABEH_MCP_AUDIT` log entries and Spring events. |
| `nabeh.mcp.audit.include-sql` | `false` | Boolean | Include raw SQL in MCP audit records (off keeps SHA-256 hash only). |
| `nabeh.mcp.audit.include-question` | `false` | Boolean | Include raw `ask` question text in MCP audit records (off keeps SHA-256 hash only). |
| `nabeh.mcp.cancellation.enabled` | `true` | Boolean | Cancel in-flight JDBC queries when Streamable HTTP clients disconnect. |
| `nabeh.mcp.pagination.max-consecutive-pages` | `5` | Integer | Max consecutive `ask(cursor=...)` page fetches per cursor (`0` = unlimited). |

### `nabeh.run-sql.*`

| Property | Default | Type | Description |
| :--- | :--- | :--- | :--- |
| `nabeh.run-sql.enabled` | `true` | Boolean | Master kill switch for caller-authored SQL (`run-sql`). |
| `nabeh.run-sql.max-rows` | `1000` | Integer | Hard row budget (`>= 1`, clamped to `nabeh.query.max-rows`). Exceeding it fails with `TOO_MANY_ROWS`. |
| `nabeh.run-sql.count-check` | `auto` | `auto\|always` | `auto` probes `LIMIT cap+1` during execution; `always` runs `SELECT COUNT(*)` first. |
| `nabeh.run-sql.max-sql-chars` | `4000` | Integer | Maximum SQL text length (`0` disables the check). |

---

## 6. Deployment & Host Recipes

### Option A: Bundled `nabeh-server` (Streamable HTTP at `/mcp`)

`nabeh-server` already bundles `nabeh-mcp` and `spring-ai-starter-mcp-server-webmvc` with:

- `spring.ai.mcp.server.name=nabeh` and `spring.ai.mcp.server.protocol=streamable` (exposed at `POST /mcp`, or `http://localhost/mcp` through Traefik in Docker Compose).
- A dedicated `@Order(40)` stateless HTTP Basic `SecurityFilterChain` (`NabehSecurityConfig.nabehMcpFilterChain`) with no CSRF token and no login redirect, accepting roles `NABEH_USER`, `NABEH_ADMIN`, or machine-only `NABEH_MCP`.
- `nabeh.mcp.security.enabled=true` so callers also need the relevant tool roles (`NABEH_MCP_ASK`, `NABEH_MCP_SCHEMA`, `NABEH_MCP_SQL`). The default Compose dev admin account (`admin` / `nabeh-admin`) includes all three.

**Client Configuration Example (Claude Desktop / Cursor)**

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

> [!IMPORTANT]
> HTTP Basic credentials are only as safe as the transport—always terminate TLS in front of `/mcp` outside localhost development. In OIDC mode, keep a dedicated machine account for `/mcp` (or add an OAuth2 resource-server `SecurityFilterChain`):
> ```properties
> NABEH_SECURITY_AUTH_LOCAL_USERS_1_USERNAME=nabeh-agent
> NABEH_SECURITY_AUTH_LOCAL_USERS_1_PASSWORD={bcrypt}$2a$12$...
> NABEH_SECURITY_AUTH_LOCAL_USERS_1_ROLES=NABEH_MCP,NABEH_MCP_ASK,NABEH_MCP_SCHEMA,NABEH_MCP_SQL
> ```

### Option B: Embedded Streamable HTTP in a Custom Spring Boot Host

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

Leave `spring.ai.mcp.server.stdio` unset. Always place a Spring Security filter on `/mcp` before exposing the port beyond `127.0.0.1` (`nabeh.security.allow-anonymous=true` is suitable only for loopback development).

### Option C: Local Agent via STDIO Subprocess

Run STDIO as a separate process from any web UI (`stdout` carries the JSON-RPC protocol, so console logs must go to `stderr`):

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

Configure the Logback console appender target to `System.err` in `logback-spring.xml` if your client reports malformed handshake output.

---

## 7. Testing with `test-mcp.py`

The repository includes an end-to-end smoke test script at `nabeh-mcp/scripts/test-mcp.py` that exercises the MCP handshake, `tools/list`, schema tools, `ask`, cursor pagination, and `run-sql` guard errors:

```bash
# Against the Docker Compose stack (Traefik routes /mcp -> nabeh-server)
python3 nabeh-mcp/scripts/test-mcp.py \
  --url http://localhost \
  --username admin \
  --password nabeh-admin
```
