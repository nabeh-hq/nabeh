# MCP agent tool surface: `run-sql`, `get-schema`, lean `ask`

| | |
|---|---|
| **Status** | Proposed |
| **Version** | 0.4 |
| **Date** | 2026-10-29 |
| **Audience** | Implementers extending `nabeh-mcp`, `nabeh-api`, and the starter pipeline |
| **Supersedes** | NG2 of [`mcp-server.md`](mcp-server.md) ("A tool that accepts SQL"). Amends FR1 and FR5 of that design and its closing sentence "An MCP client is another caller of the product, not a new way to run SQL": `run-sql` makes the client a caller *through the product's guard*, never around it. |
| **Does not supersede** | `SqlGuard`, the read-only datasource, `CallerScope`, `denyColumns`, `explain-schema`, or the transport/ security decisions (D2/D3) of `mcp-server.md`. |

### Revision

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-10-29 | Initial proposal. `get-schema` and `run-sql` tools, per-request `synthesizeAnswer` (MCP + HTTP + chat UI), tool annotations, output schemas, code-prefixed tool errors. |
| 0.5 | 2026-10-30 | Post-review error-contract fixes: transient `run-sql` execution failures use `QUERY_EXECUTION_FAILED` with retryability derived from the standard JDBC exception hierarchy (`SQLTransientException` / `SQLRecoverableException`), not vendor SQLState/error-code tables (cancellation maps to `QUERY_CANCELLED`), and the REST ask path keeps `TOO_MANY_ROWS` for byte overflow while MCP reports `RESULT_TOO_LARGE`. |
| 0.4 | 2026-10-29 | `nabeh.run-sql.count-check` is a two-valued enum — `auto` (default: server-side `LIMIT cap+1` probe fused with the execution, plus EXPLAIN-estimate fast-reject) and `always` (exact `COUNT(*)` first, observed total in the error); the `off` value is removed — the `cap+1` backstop is unconditional (D4/D6/FR11–FR12, §7.2, §8.3, §8.5–§8.6, T6, §15.5). |
| 0.3 | 2026-10-29 | `nabeh.run-sql.enabled` defaults to **`true`** (D5 rewritten; FR1/FR5/G5, §8.6, §9, §12–§15 updated; upgrade-notes and kill-switch guidance adjusted accordingly). |
| 0.2 | 2026-10-29 | Fused review. `LimitPolicy.REJECT` replaces the `Integer.MAX_VALUE` guard sentinel (D4/D11); structured JSON error envelope with `retryable`/`hint` (D13); `ANSWER_FORCED_OFF` explicit rejection (D14); `search-schema` + closest-name suggestions + `schemaVersion` checksum (§8.2); `LIMIT_EXCEEDS_CAP` and byte-cap errors; enterprise hardening section (per-tool enablement, RBAC, rate limits, audit, cancellation, OAuth 2.1) (§8.7); "why not `validateAndExplain`" reconciliation (D12); "Generate explanation" UI action; quick-wins phase 0 in rollout. |

## 1. Summary

Three additions to the shipped `nabeh-mcp` surface (v0.1: `ask`, `explain-schema`), plus the ergonomics changes enterprise MCP clients expect:

- **Lean `ask`** — callers of the MCP `ask` tool are agents that own an LLM. The tool stops paying for Nabeh's second LLM call (the `ANSWER` stage that synthesizes prose) by default: `ask` returns `sql`, `explanation`, `columns`, `rows` and `answer: null`. A per-request `synthesizeAnswer` flag flows through `AskRequest`, so the same switch is available on `POST /api/ask` and as a chat-UI toggle for users who want faster replies. One property (`nabeh.mcp.synthesize-answer`, default `true` in the web path, `false` for the MCP tool argument default) restores the old behavior.
- **`get-schema`** — one tool call returning exactly what `GET ${nabeh.web.path}/api/schema` returns (`SanitizedSchemaResponse`: catalog, dialect, tables with columns/samples/joins/synonyms, verified queries, business terms), with an optional `tables` filter. Today an agent must make N+1 `explain-schema` calls to reach the same fidelity, and the `explain-schema` index omits column types and samples.
- **`run-sql`** — a tool that accepts caller-written SQL and runs it through the *same* validation pipeline the generated SQL uses: `SqlGuard` → `ExplainPlanAnalyzer` dry-run → over-cap probe → read-only executor. If the result would exceed a configurable production cap, the tool **fails with an actionable error** telling the caller to narrow the query; it never silently `LIMIT`s. The probe is a server-side `LIMIT cap+1` by default (`count-check=auto`, one round trip, stops early) or an exact `COUNT(*)` first (`count-check=always`, observed total in the error). **Enabled by default** behind `nabeh.run-sql.enabled`; operators who must not expose raw SQL set it to `false` and the tool disappears from `tools/list`.

Every tool gains MCP tool annotations (`readOnlyHint`, `destructiveHint`, `idempotentHint`, `openWorldHint`), generated output schemas (`generateOutputSchema=true`), and a structured JSON error envelope carrying the machine-readable Nabeh error code, `retryable`, and an actionable `hint`, so agents can self-correct (`{"code":"TOO_MANY_ROWS","retryable":false,"hint":"add a WHERE clause or LIMIT ≤ 500 …"}`).

The pipeline stays one pipeline. `run-sql` does not grow a second executor, a second guard, or a second concurrency limiter: it is a new method on the starter's service, called from the MCP layer exactly as `ask` is. A companion `search-schema` tool and closest-name recovery on `UNKNOWN_TABLE` keep schema discovery workable on catalogs far larger than the freight demo, and §8.7/§9 define the opt-in enterprise layer (per-tool RBAC, rate limits, structured audit, disconnect cancellation, OAuth 2.1) that a production rollout turns on.

## 2. Problem

### 2.1 Every MCP `ask` pays for a second LLM call nobody reads

`DefaultNabehService.ask` runs `ANSWER` (`DefaultNabehService.java` stage 6): it re-serializes the question, language, and executed rows into a prompt and calls the LLM to synthesize a prose answer. In the default `fastMode=true` configuration that makes two LLM round-trips per question (`GENERATE` with `INTERPRET` folded in, then `ANSWER`); the `ANSWER` prompt's input grows with the row preview, so the cost scales with result size.

The result's `answer` field is consumed by humans in the chat UI. An MCP caller is an agent that will render its own prose from `sql`, `explanation`, and `rows` — and today it has no way to ask Nabeh to skip the call. `nabeh.answer.enabled` exists but is a global, process-wide switch: turning it off silences the web UI's answers for everyone.

The chat UI would benefit from the same control: a user asking "show me today's shipments" wants the table, not a paragraph, and would trade the paragraph for a faster reply.

### 2.2 Schema retrieval over MCP is N+1 and lossy

`GET /api/schema` returns the full sanitized catalog in one response: column **types**, descriptions, samples, synonyms, joins, verified queries, business terms, dialect. The MCP surface offers only `explain-schema`, whose index mode returns *names only* (no types, no samples) and whose detail mode returns **one table per call**. An agent facing the freight demo's 28 tables that wants type-aware SQL generation must either walk the catalog 28 times or generate against an index that hides the information the LLM needs most (types and samples).

There is no MCP tool equivalent to the REST schema endpoint, even though both surfaces share `SanitizedSchemaFactory` and the same denied-column filter (D4 of `mcp-server.md`).

### 2.3 Agents that already wrote SQL cannot run it

`mcp-server.md` NG2 excluded a SQL-accepting tool from v1. Three shipped capabilities make it safe to open now:

1. **`SqlGuard` validates any SQL**, not just LLM SQL: statement type (`STATEMENT_TYPE_DISALLOWED`), single statement (`MULTIPLE_STATEMENTS`), table allow-list (`TABLE_NOT_ALLOWED`), denied columns (`COLUMN_DENIED`), forbidden functions, system catalogs, locking clauses, `SELECT INTO` — a fixed rule set independent of who authored the text.
2. **The datasource is the read-only pool** and `ReadOnlySession.enforce` re-checks read-only at JDBC level.
3. **`ExplainPlanAnalyzer`** rejects runaway scans *before* execution, and the statement timeout / `maxBytes` caps bound every run.

What the pipeline does *not* have is the size contract the caller asked for: the guard's default behavior **injects** a `LIMIT` and the executor **silently truncates** at `maxRows`. Both are right for LLM-generated SQL (a bad `LIMIT` is the model's mistake; the tool must still return something) and wrong for caller-authored SQL, where the caller is a program that will parse the result and must never mistake 1 000 truncated rows for the full answer. The caller asked for a decision: *if the result is too big, tell me, and I will narrow the query.*

### 2.4 The tool surface is not agent-grade yet

Spring AI 2.0.1's `@McpTool` supports tool annotations and generated output schemas; none are set. Consequences for enterprise clients:

- Approval UX: clients (Claude Desktop, Cursor, enterprise gateways) use `readOnlyHint`/`destructiveHint` to decide whether a tool can run without prompting. Nabeh's tools are all read-only but declare nothing (defaults: `readOnlyHint=false`, `openWorldHint=true`), so every call looks mutating and open-world.
- Parsing: without `outputSchema`, agents guess the result shape from the prose description.
- Self-correction: a `GuardRejectedException` reaches the client as prose ("Generated SQL failed security/semantic validation: …") without a stable code an agent can branch on.

### 2.5 Secondary findings from the review

Smaller gaps that the phases below pick up; none blocks the three features:

| # | Finding | Consequence |
|---|---|---|
| S1 | `include-sql=false` blanks `sql` to `""`, not `null` (NabehMcpTools.toPreview). | An empty string is indistinguishable from a genuinely empty statement; move to `null` in a documented minor release. |
| S2 | The unknown-table error is a dead end: `UNKNOWN_TABLE: Unknown table: X` with no candidates. | Agents retry blindly; §8.2 adds up-to-3 closest-name suggestions (edit distance + synonym hits). |
| S3 | Tool metrics are counters only (`nabeh.mcp.calls`); no latency per tool. | No p50/p95 visibility for the tool surface; §10 adds a timer. |
| S4 | The smoke script `scripts/test-mcp.py` pins protocol `2025-03-26`. | The bundled SDK supports up to `2025-11-25`; newer capabilities go unexercised. Bump in phase 0. |
| S5 | `explain-schema` detail matches verified SQL by word-boundary regex over the raw SQL text. | A table name inside a string literal can include a query; acceptable today, documented here. |
| S6 | `nabeh.answer.enabled` is the only answer control — a process-wide kill switch. | Turning it off silences the web UI for everyone; per-request control is FR2–FR6. |

## 3. Goals and non-goals

### 3.1 Goals

| ID | Goal |
|---|---|
| G1 | MCP `ask` skips the `ANSWER` LLM call by default; a per-request flag re-enables it, and the same flag is available on the HTTP API and the chat UI. |
| G2 | `get-schema` returns, in one call, the same payload as `GET ${nabeh.web.path}/api/schema`, with an optional table filter. |
| G3 | `run-sql` executes caller-written SQL only through `SqlGuard`, the EXPLAIN dry-run guard, the read-only executor, the statement timeout, and the shared concurrency limiter. |
| G4 | `run-sql` never silently limits, clamps, or truncates: an oversized result is an error with remediation — and, under `count-check=always`, the observed count — never 1 000 rows. |
| G5 | `run-sql` is on by default; `nabeh.run-sql.enabled=false` is the operator's kill switch (tool absent from `tools/list`, service throws). The safety story is the guard + EXPLAIN + read-only pool + size contract, not a hidden tool. |
| G6 | Every tool declares truthful annotations, an output schema, and a structured JSON error envelope with a machine-readable code, `retryable`, and a remediation hint. |
| G7 | `nabeh-api` and `nabeh-core` gain no Spring AI MCP types (mcp-server.md G6); `nabeh-mcp` gains no second validation or execution path. |
| G8 | Hosts that do not add `nabeh-mcp`, and MCP hosts that enable nothing new, see no behavior change. |
| G9 | Schema discovery scales: one-call REST parity (`get-schema`), linker-backed search (`search-schema`), drift detection (`schemaVersion`), and recovery hints on unknown names — without leaking denied columns. |
| G10 | Enterprise deployments can govern the surface — per-tool enablement and RBAC, per-caller rate limits, structured audit, disconnect cancellation, and an OAuth 2.1 recipe — each opt-in, none changing defaults. |

### 3.2 Non-goals

| ID | Non-goal |
|---|---|
| NG1 | A REST endpoint for run-sql (`POST /api/sql`). The service port exists so it can be added later; this design ships the MCP tool only. |
| NG2 | MCP resources or prompts in this iteration. `get-schema`/`search-schema` are *tools* (clients handle tools uniformly); the `nabeh://*` resource and prompt ideas stay open as Q5 below. |
| NG3 | DML/DDL execution. `run-sql` inherits the guard's SELECT-only rule; a write path would be a separate design with its own audit story. |
| NG4 | Cursor/pagination over large results. The cap error tells the caller to narrow the query; a `cursor` parameter is Q1 below. |
| NG5 | Per-caller row limits or role-based ACLs (roadmap #7). One cap for every caller, as `nabeh.query.max-rows` has today. |
| NG6 | Removing `nabeh.answer.enabled` or the `ANSWER` stage. The global switch stays; this design only adds a per-request layer above it. |
| NG7 | Caching `run-sql` results, or writing them into conversation memory. Raw SQL has no question key and no conversation binding. |
| NG8 | Streaming stage tokens as MCP partial results (mcp-server.md NG3). Cancellation on disconnect is *in scope* for STREAMABLE as of this revision (§8.7), closing v1 Q2; STDIO aborts remain unobservable. |

## 4. Context

### 4.1 What ships today

| Surface | Shape | Gap this design closes |
|---|---|---|
| `ask` tool | question → full pipeline → `AskToolResult{answer, sql, explanation, language, columns, rows, rowCount, truncated, warnings}` | always runs `ANSWER`; no skip flag at any layer |
| `explain-schema` tool | index (names) or one table (columns/samples/joins/queries) | no full-catalog, type-aware payload in one call |
| `GET /api/schema` | `SanitizedSchemaResponse{catalog, dialect, tables, verifiedQueries, businessTerms}` | not reachable over MCP |
| REST `POST /api/ask` | `AskHttpRequest{question, timezone, conversationId, useCache}` | no per-request answer control |
| Chat UI | navbar `Fast Mode` (client-only flag, ignored server-side) and `Use cache` toggles | no toggle for answer synthesis |

### 4.2 The `ANSWER` stage

```java
// DefaultNabehService, stage 6
if (properties.getAnswer().isEnabled() && executionResult.rowCount() > 0) {
    answer = synthesizeAnswer(question, current.detectedLanguage(), executionResult);
} else {
    eventConsumer.accept(StageEvent.info(Stage.ANSWER, "Answer generation skipped (0 rows or disabled)"));
}
```

`nabeh.answer.enabled` (default `true`) is the only control. `AskRequest` carries `question, timezone, conversationId, useCache` — no answer flag. `QueryResult.answer` and `ConversationTurn.answer` are already `@Nullable`, and the planner already renders memory turns conditionally (`if (turn.answer() != null)`), so a skipped answer flows through cache, memory, SSE, and the chat template without null-handling surprises (`assistant-message.component.html` guards with `@if (res.answer)`).

### 4.3 The guard, the guards-within-guards, and the executor

| Piece | Behavior relevant to `run-sql` |
|---|---|
| `SqlGuard.validate(sql, GuardLimits)` | Parses (JSqlParser): rejects non-SELECT, multi-statement, non-model tables, denied columns, forbidden functions, system catalogs, locking clauses, `SELECT INTO`. `GuardLimits(null, maxRows)` injects **no** default LIMIT; `enforceLimit` clamps an explicit LIMIT above `maxRows` (this doc extends `GuardLimits` with a `REJECT` policy — D11 — so caller-authored SQL is rejected instead of clamped). |
| `ExplainPlanAnalyzer` | Runs `EXPLAIN` before execution when `nabeh.query.explain-check-enabled=true` (default); rejects `EXPLAIN_RUNAWAY_SCAN` above `nabeh.query.max-estimated-rows` (default 100 000) and `EXPLAIN_UNAVAILABLE` on failure. The planner also uses it to bridge JDBC repair — `run-sql` has no LLM to bridge to, so a failure is a tool error. |
| `ReadOnlyQueryExecutor.execute(sql, timeout, maxRows, maxBytes, cancellation)` | Read-only session enforcement, statement timeout (default 5 s), `stmt.setMaxRows`, byte cap (`TooManyRowsException` on `maxBytes`, default 2 MB). Row overflow at `maxRows` currently **breaks the loop silently** — the truncation semantics `run-sql` must not inherit. |
| Concurrency limiter | `DefaultNabehService` holds one `Semaphore(maxConcurrentQueries)` (default 10), acquired lazily around the DB-touching stages; full → `TooManyConcurrentQueriesException`. Must be shared, not duplicated (two limiters would double the DB concurrency). |
| `DmlIntentGuard` | Question-text based (mutative intent lexicon over the *natural-language question*); not applicable to raw SQL — the guard's `STATEMENT_TYPE_DISALLOWED` is the equivalent control. |

Beans are all reachable: `NabehAutoConfiguration` exposes `SqlGuard`, `ReadOnlyQueryExecutor`, `ExplainPlanAnalyzer`, and `NabehProperties` (`nabeh.query.*`: `max-rows=1000`, `default-limit=100`, `statement-timeout=5s`, `max-bytes=2MB`, `max-concurrent-queries=10`, `explain-check-enabled=true`, `max-estimated-rows=100000`).

### 4.4 Spring AI 2.0.1 capabilities used

Verified against the 2.0.1 jars on the local repository:

| Capability | API | Use here |
|---|---|---|
| Tool annotations | `@McpTool(annotations = @McpAnnotations(readOnlyHint, destructiveHint, idempotentHint, openWorldHint, title))` | §8.4 |
| Output schema | `@McpTool(generateOutputSchema = true)` | §8.4 |
| Server instructions | `McpServerProperties.instructions` (`spring.ai.mcp.server.instructions`) | §8.6 (documentation only) |
| Resources/prompts | `@McpResource`, `@McpPrompt` exist | not used (NG2) |

Defaults when unset: `readOnlyHint=false`, `destructiveHint=true`, `idempotentHint=false`, `openWorldHint=true` — i.e., today Nabeh's tools present themselves as *mutating, open-world*, which is both wrong and unflattering.

### 4.5 Schema parity source

`NabehChatController.schema` and `explain-schema` both call `SanitizedSchemaFactory.build(semanticModel)`, which drops `isColumnDenied` columns (mcp-server.md D4). `get-schema` reuses that factory; there is no third filter to drift.

## 5. Requirements

| ID | Requirement |
|---|---|
| FR1 | With `nabeh.mcp.enabled=true`, the server lists `ask`, `explain-schema`, `get-schema`, `search-schema`, and `run-sql` (subject to the per-tool flags of FR24; `run-sql` additionally gated by `nabeh.run-sql.enabled`, default `true`). |
| FR2 | `ask` accepts an optional `synthesizeAnswer` argument. When the argument is absent, the tool resolves it from `nabeh.mcp.synthesize-answer` (default `false`). When resolved false, `Answer` is not invoked: the result's `answer` is `null`, `sql`, `explanation`, `language`, `columns`, `rows` are unchanged, and an `ANSWER` stage info event ("skipped by caller request") is emitted. |
| FR3 | In the service, synthesis runs iff `nabeh.answer.enabled && request.synthesizeAnswer() != FALSE`. The global switch remains a kill switch: `nabeh.answer.enabled=false` skips even when a caller asks for an answer. `synthesizeAnswer=null` (absent) preserves today's behavior for every existing caller. |
| FR4 | `AskRequest` gains a fifth component `@Nullable Boolean synthesizeAnswer`; the existing convenience constructors are kept and pass `null`. |
| FR5 | `AskHttpRequest` gains `@Nullable Boolean synthesizeAnswer`, passed through to `AskRequest`. An absent field behaves exactly as today. |
| FR6 | The chat UI exposes a toggle (navbar, beside `Fast Mode`) bound to `synthesizeAnswer`; it defaults to **on** (synthesis, current behavior). When off, requests send `synthesizeAnswer:false`; the assistant card renders SQL and table without the prose block (existing `@if (res.answer)` guard) and shows a muted "answer skipped" hint when `answer` is null and rows exist. |
| FR7 | `get-schema` returns a payload serializable identically to `GET ${nabeh.web.path}/api/schema` (same `SanitizedSchemaFactory`, same DTOs); it never contains a `denyColumns` entry. Optional `tables` (comma-separated names) filters tables and verified queries; an unknown name fails with `UNKNOWN_TABLE`. |
| FR8 | `run-sql` requires non-blank `sql` of at most `nabeh.run-sql.max-sql-chars` (default 4000); blank/oversized → `INVALID_SQL` / `SQL_TOO_LONG` tool errors. |
| FR9 | Before any execution, `run-sql` validates with `SqlGuard.validate(sql, new GuardLimits(null, cap, LimitPolicy.REJECT))`: no default LIMIT injected; an explicit `LIMIT`/`FETCH` above the cap fails with `LIMIT_EXCEEDS_CAP` (D11). Any other violation fails the tool with `GUARD_REJECTED` and the violation list. |
| FR10 | When `nabeh.query.explain-check-enabled=true`, `run-sql` runs the EXPLAIN dry-run guard before counting or executing. `EXPLAIN_RUNAWAY_SCAN` / `EXPLAIN_UNAVAILABLE` fail the tool; there is no LLM repair bridge on this path. |
| FR11 | Size contract: (a) if the validated SQL carries an explicit top-level `LIMIT`/`FETCH` ≤ `nabeh.run-sql.max-rows`, no detector runs (the query is provably bounded); (b) `nabeh.run-sql.count-check=auto` (default) — the execution itself is the probe: the SQL is sent with a **server-side `LIMIT cap+1`** that halts the database at `cap+1` rows, and an EXPLAIN estimate above the cap rejects even earlier (hint offers the explicit-LIMIT override); `cap+1` rows back → `TOO_MANY_ROWS` naming the cap; (c) `nabeh.run-sql.count-check=always` — an exact `SELECT COUNT(*)` probe runs first, and count > cap → `TOO_MANY_ROWS` naming the observed count, the cap, and the remediation, with **no rows fetched**; (d) either mode, under cap → the returned rows are exact — the probe never alters results. |
| FR12 | Execution uses `ReadOnlyQueryExecutor.execute(sql, timeout, cap + 1, maxBytes, cancellation)`; more than `cap` rows back is always `TOO_MANY_ROWS`, never a truncated set — under `auto` this *is* the probe (server-side `LIMIT cap+1`); under `always` it is the count→execute race backstop (concurrent inserts between count and execute). The byte cap and statement timeout apply unchanged. |
| FR13 | `run-sql` acquires the existing `maxConcurrentQueries` semaphore before touching the database and releases it in `finally`; when full, `TooManyConcurrentQueriesException` is the tool error. One `run-sql` call holds one slot across probe + execute. |
| FR14 | `dryRun=true` performs FR9 and FR10 only — no probe, no execution — and returns the guard-sanitized SQL (plus the EXPLAIN estimate when available) so an agent can lint SQL cheaply. |
| FR15 | The tool result caps preview rows at `nabeh.mcp.max-preview-rows` exactly like `ask` (`truncated` flag + warning); `rowCount` is the executed row count, never the preview size. |
| FR16 | Scope resolution, authentication, and metrics follow mcp-server.md D2/FR12: no identity arguments; `UnauthenticatedException` propagates; `nabeh.mcp.calls{tool, outcome}` increments for `run-sql`, `get-schema`, and `search-schema`. |
| FR17 | With `nabeh.run-sql.enabled=false`, the tool is absent from `tools/list` **and** `SqlRunnerService.runSql` throws `RUN_SQL_DISABLED` (defense in depth if a host wires the port directly). |
| FR18 | Every registered tool declares `@McpAnnotations` per §8.4 and `generateOutputSchema=true`; if schema generation fails for a record, that tool ships without an output schema rather than failing startup. |
| FR19 | Every `NabehException` surfaced by a tool is rewritten into the D13 JSON error envelope: `code` = the Nabeh error code, `retryable` (false for guard/size/policy errors, true for timeout/rate-limit and standard JDBC `SQLTransientException`/`SQLRecoverableException` failures), `details` (violation list, counts, caps, driver-supplied SQLState), and an actionable `hint` where one exists. No stack traces (mcp-server.md FR11 unchanged). |
| FR20 | `SqlRunRequest`, `SqlRunResult`, and `SqlRunnerService` live in `nabeh-api` with no Spring AI types (G7). The `run-sql` algorithm lives in the starter service, not in `nabeh-mcp`. |
| FR21 | `get-schema` responses carry `schemaVersion`, a content hash of the sanitized catalog + dialect; it is stable until the semantic model or sanitizer output changes, so a client can detect drift and refetch. |
| FR22 | An `UNKNOWN_TABLE` error from any schema tool includes up to 3 closest-name candidates (case-insensitive edit distance over table names, plus synonym hits), turning a dead end into a one-turn recovery. |
| FR23 | A `search-schema` tool ranks tables/columns/terms for a natural-language query using the existing `SchemaLinker` when a linker bean is present, with a keyword fallback; results are sanitized exactly like the catalog and capped by `nabeh.mcp.schema.search.max-results`. |
| FR24 | Per-tool enablement: `nabeh.mcp.tools.ask`, `.schema`, `.sql` independently register their tool beans; a disabled tool is absent from `tools/list`, not merely rejecting at call time. |
| FR25 | Optional per-tool authorization (default off): when `nabeh.mcp.security.enabled=true`, each tool group requires its configured Spring authority and fails `FORBIDDEN` before any service call. |
| FR26 | Optional per-caller rate limit and concurrency caps (default off) return `RATE_LIMITED` with `retryAfterSeconds`; `run-sql` and its `dryRun` mode share one bucket so a looping agent cannot spin EXPLAINs. |
| FR27 | Optional structured audit (default off): one append-only event per tool call with actor, tenant, tool, outcome, duration, row/byte counts, SQL hash; raw SQL/question text opt-in. |
| FR28 | The tool result payload is bounded by `nabeh.mcp.max-result-bytes` (default 256 KiB) in addition to row caps; exceeding it truncates the preview with the same `truncated` + warning mechanism, never the row cap contract of `run-sql` (which errors instead). |

## 6. Decisions

| ID | Decision | Why | Rejected |
|---|---|---|---|
| D1 | Per-request `@Nullable Boolean synthesizeAnswer` on `AskRequest`; service semantics `enabled && (request == null \|\| request)`; MCP argument default from `nabeh.mcp.synthesize-answer=false`. | One flag serves MCP, REST, and UI; `null` keeps every existing caller's behavior; the global switch stays authoritative. | A second tool `ask-raw` (tool-list sprawl, duplicated auth/metrics); flipping only `nabeh.answer.enabled` (kills web answers too); defaulting the MCP argument to `true` (the whole point is dropping the call — the agent owns an LLM). |
| D2 | `get-schema` returns the `SanitizedSchemaResponse` DTOs directly (via a tool-local record mirroring them), filtered by the shared factory. | Byte-level parity with REST means one sanitizer, one drift surface, and agents can reuse REST docs/SDK types. | Returning `explain-schema` detail concatenated (still N+1 per table, differs from REST); a new "full" mode on `explain-schema` (overloads one tool with two shapes); re-implementing filtering in `nabeh-mcp` (violates D4). |
| D3 | `run-sql` is a new port `SqlRunnerService` in `nabeh-api`, implemented by `DefaultNabehService` alongside `NabehService`; `nabeh-mcp` only maps tool arguments to it. | Reuses the *same* `SqlGuard`, `ReadOnlyQueryExecutor`, `ExplainPlanAnalyzer`, semaphore, and `MeterRegistry` instances — no second limiter (would double DB concurrency), no second guard config to drift. A separate port (rather than a method on `NabehService`) keeps the NL-question interface honest and lets hosts wire/exclude it independently; `DefaultNabehService` already holds every dependency the algorithm needs. | Putting the algorithm in `nabeh-mcp` (G7 break: MCP module would own execution policy, and the semaphore is private to the service); a method on `NabehService` (every in-process NL caller would see a SQL-execution method on the "ask questions" interface); calling `ReadOnlyQueryExecutor` after `SqlGuard` in the tool class (bypasses the semaphore entirely). |
| D4 | Size contract = **detect over cap before returning, never silent LIMIT**; the detector is chosen by the two-valued `nabeh.run-sql.count-check`: **`auto` (default)** — guard runs under `LimitPolicy.REJECT` (D11), the EXPLAIN estimate fast-rejects when it already exceeds the cap, and otherwise the execution itself probes via a server-side `LIMIT cap+1` that errors on overflow; **`always`** — an exact `COUNT(*)` probe decides first (still gated behind EXPLAIN), and the executor's `cap + 1` remains the race backstop in both modes. | The contract needs a *reliable over-cap detector*, not an exact count — the probe that costs O(cap) delivers the same guarantee as the one that costs a second full scan. Guard injection would make any probe tautological and would return a result the caller never asked for; `cap + 1` closes the count→execute race without a second round trip. `always` keeps your original semantics (observed total in the error) for deployments that want the evidence. | Guard's default `CLAMP` policy (silently rewrites caller intent); executor truncation at `maxRows` (silent, indistinguishable from a full result — the default ask path keeps this because LLM SQL is disposable); count with `LIMIT` stripped but no EXPLAIN gate (a count over a 100 M-row scan is the same DoS); `COUNT(*)` as the *only* detector (double materialization, no early stop, and the derived-table wrap fails on dialects that reject `ORDER BY` in a subquery); a `count-check=off` value (the cap+1 backstop is unconditional — an `off` would be a lie); executor-side row cap alone (client breaks don't reliably cancel server-side work — the `cap+1` must be in the SQL). |
| D5 | `run-sql` is **enabled by default**; `nabeh.run-sql.enabled` (starter property) is the kill switch, and it still gates both the tool-bean registration and the service method. | The tool's safety is the pipeline, not its visibility: same `SqlGuard`, same EXPLAIN gate, same read-only pool, same over-cap size error — a caller cannot do more through it than the guard already permits, so hiding it behind a property by default buys little and costs the headline feature being silently absent on every deployment. One property, two enforcement points; an operator who cannot accept raw SQL at all flips one flag and the surface is provably gone (absent from `tools/list`, service throws). | Default `false` (the feature is effectively undiscoverable and unshipped everywhere; the kill switch preserves the operator's choice the other way round); gating only at the MCP layer (a host wiring `SqlRunnerService` directly would bypass policy); a `nabeh.mcp.*` property (the service gate lives in the starter — the property belongs with `nabeh.query`/`nabeh.report` feature flags). |
| D6 | Probe semantics, by mode: explicit top-level `LIMIT`/`FETCH` ≤ cap skips every probe (provably bounded). Under `always`, count failures fail closed with `COUNT_FAILED` and the remediation "add an explicit LIMIT ≤ cap"; under `auto` there is no separate count to fail — the `cap+1` probe is the execution, and the EXPLAIN-estimate fast-reject offers the explicit-LIMIT override in its hint (estimates can be stale). | Bounded queries are the common agent pattern; skipping saves a DB round trip on every well-formed call. Fail-closed preserves the never-silent guarantee. A third `off` value was rejected: the `cap+1` backstop is unconditional inside the executor call, so `off` would name a state that does not exist. | Always `COUNT(*)` (taxes every unbounded call with a second full scan and no early stop); degrade to execution on probe failure (a transient error would silently disable the size guarantee); a three-valued `auto`/`always`/`off` enum (see Why — `off` is unreachable). |
| D7 | Tool annotations per §8.4; `ask` is `openWorldHint=true` (LLM in the loop), the others `false`. | Truthful hints are what client approval policies key on; `ask` genuinely makes an external, non-deterministic call. | Marking everything read-only/open-world uniformly (annotations exist to differentiate; a wrong hint is worse than none for gateways that auto-approve `readOnly=true`). |
| D8 | Error contract: message = `CODE: human text`, guard violations appended line-wise, remediation on size/policy errors. *(Superseded in this revision by D13: the code prefix proved too weak for agent self-correction, so errors became a structured JSON envelope; `code` remains the same Nabeh error code.)* | MCP tool errors are plain text; the code prefix is the only machine-readable channel. Agents branch on it to self-correct (`TOO_MANY_ROWS` → narrow and retry; `GUARD_REJECTED` → read violation, fix SQL). | Throwing the exceptions unchanged (code invisible or buried in prose); structured JSON error payloads (MCP `CallToolResult` errors are text; clients render text). |
| D9 | `run-sql` shares the ask concurrency semaphore and logs an INFO audit line per execution (actor, duration, rows, outcome; SQL text at DEBUG only). | One limiter protects one database (FR13); enterprises auditing raw-SQL execution need "who ran what outcome when" without SQL text leaking into access logs (same log-hygiene rule as questions, mcp-server.md §10). | A second `run-sql` semaphore (splits the budget, doubles peak DB load); DEBUG-only audit (insufficient for compliance); INFO with SQL text (log exfiltration channel — questions are deliberately not logged at INFO today). |
| D10 | The web/chat default stays "synthesize on"; only the MCP default is "off". | Chat users read prose; agent callers do not. The frontend toggle (user's idea 1b) targets users who want speed, not the silent majority. | Flipping the web default too (changes the product's primary UX without being asked). |
| D11 | `GuardLimits` gains a third component `LimitPolicy limitPolicy` (`CLAMP` default, `REJECT` for caller-authored SQL) with a two-arg compatibility constructor; `run-sql` (including `dryRun=true`) uses `REJECT` so an explicit `LIMIT` above the cap fails with `LIMIT_EXCEEDS_CAP` at validation time, before any database round trip. | The pre-1.0 record change is the same class of change `AskRequest` already takes (§12), and it turns a deferred, ambiguous failure (`TOO_MANY_ROWS` discovered late) into a precise validation error naming `limit` and `maxRows`. `ask` and report replay keep `CLAMP` — their behaviour is unchanged. | Passing `GuardLimits(null, Integer.MAX_VALUE)` to disable clamping: no core change, but an oversized `LIMIT 5000` then sails through validation and only fails later at the detector with a misleading `TOO_MANY_ROWS`. |
| D12 | `run-sql` builds on the same guard + EXPLAIN components, **not** on `SqlPlanner.validateAndExplain(sql, mode, cancellation)` verbatim. | `validateAndExplain` is the right *shape* (saved-query replay uses it: guard, no repair loop, EXPLAIN gate, hard rejection), but in `INSIGHT` mode it calls `sqlGuard.validate(sql)` with the guard's configured defaults — which injects the default `LIMIT` and clamps explicit limits, exactly what FR9 forbids — and it is wired to `QueryMode`-specific limit profiles, not to a per-call row budget. `run-sql` therefore composes the same `SqlGuard`/`ExplainPlanAnalyzer` beans with `LimitPolicy.REJECT` and a caller-budget `GuardLimits` in the new service method, reusing every component while owning its own size contract. A future refactor that parameterizes `validateAndExplain` with `GuardLimits`/`LimitPolicy` could collapse the two paths; the design does not depend on it. | Calling `validateAndExplain(INSIGHT)` directly from the tool (silent LIMIT injection/clamping survives — the exact bug the strict contract exists to prevent); re-implementing guard/EXPLAIN logic in `nabeh-mcp` (G7 break). |
| D13 | Tool errors carry a structured JSON envelope as the error text: `{"code","message","retryable","details","hint"}`; guard rejections append one entry per violation; `requestId` correlates to the audit line. | MCP `CallToolResult` errors are text, so the text itself must be machine-readable; a bare `CODE:` prefix (v0.1 style) forces fragile string matching and cannot express `retryable` or remediation. Agents branch on `code`, retry only when `retryable=true`, and surface `hint` to the user. | Bare code-prefixed prose (no `retryable`, no structured `details`); relying on `structuredContent` for errors (clients render error text, not structured payloads). |
| D14 | When the operator forces answer synthesis off (`nabeh.answer.enabled=false`), an MCP caller passing `synthesizeAnswer=true` is rejected with `ANSWER_FORCED_OFF` rather than silently receiving `answer=null`. | Silent divergence between requested and delivered behavior is the class of bug agents cannot self-correct: the agent would assume a transport fault and retry. An explicit, named error with the remediation ("the operator disabled answer synthesis") lets it adapt in one turn. The global kill switch still wins; only the *reporting* of the conflict changes. | Silently honoring the property and returning null (agent retries blindly); letting the caller override the operator kill switch (policy bypass). |

## 7. Architecture

### 7.1 Module wiring

```mermaid
graph LR
    subgraph mcp ["nabeh-mcp"]
        TOOLS[NabehMcpTools<br/>ask · explain-schema · get-schema · search-schema]
        RUNTOOL[NabehRunSqlTool<br/>run-sql · conditional bean]
    end
    subgraph starter ["nabeh-spring-boot-starter"]
        SVC[DefaultNabehService<br/>implements NabehService<br/>implements SqlRunnerService]
        GUARD[SqlGuard]
        EXPLAIN[ExplainPlanAnalyzer]
        EXEC[ReadOnlyQueryExecutor]
        SEM[Semaphore max-concurrent-queries]
        FACT[SanitizedSchemaFactory]
    end
    subgraph api ["nabeh-api"]
        ASK[AskRequest<br/>+ synthesizeAnswer]
        PORT[SqlRunnerService<br/>SqlRunRequest · SqlRunResult]
    end
    TOOLS --> SVC
    TOOLS --> FACT
    RUNTOOL --> PORT
    PORT --> SVC
    SVC --> GUARD
    SVC --> EXPLAIN
    SVC --> EXEC
    SVC --> SEM
    ASK --> SVC
```

`nabeh-mcp` depends on the starter (unchanged from mcp-server.md §4.1). `NabehMcpAutoConfiguration` gains one conditional bean: `NabehRunSqlTool`, registered unless `nabeh.run-sql.enabled=false` (default on, D5).

### 7.2 `run-sql` execution sequence

```mermaid
sequenceDiagram
    participant Agent
    participant Tool as NabehRunSqlTool
    participant Svc as SqlRunnerService<br/>(DefaultNabehService)
    participant Guard as SqlGuard
    participant EX as ExplainPlanAnalyzer
    participant Exec as ReadOnlyQueryExecutor

    Agent->>Tool: run-sql(sql, dryRun)
    Tool->>Tool: resolve CallerScope (transport, D2)
    Tool->>Svc: runSql(request, scope, events, noop)
    Svc->>Svc: length check (max-sql-chars)
    Svc->>Guard: validate(sql, GuardLimits(null, cap, REJECT))
    alt violation (incl. LIMIT above cap)
        Guard-->>Agent: GUARD_REJECTED / LIMIT_EXCEEDS_CAP (JSON envelope)
    end
    Svc->>EX: analyze(sanitizedSql)
    alt runaway / unavailable
        EX-->>Agent: EXPLAIN_RUNAWAY_SCAN
    end
    opt dryRun
        Svc-->>Agent: sanitized SQL + estimate (no execution)
    end
    Svc->>Svc: acquire semaphore (one slot)
    alt explicit LIMIT/FETCH present (≤ cap, enforced by REJECT)
        Svc->>Exec: execute(sanitized, timeout, cap+1, maxBytes)
    else unbounded, count-check=always
        Svc->>Exec: execute(COUNT(*) wrapped, timeout, ...)
        alt count > cap
            Exec-->>Agent: TOO_MANY_ROWS: would return 48213 rows > 1000. Narrow the query.
        end
        Svc->>Exec: execute(sanitized, timeout, cap+1, maxBytes)
    else unbounded, count-check=auto (default)
        opt estimate > cap (EXPLAIN already ran)
            Svc-->>Agent: TOO_MANY_ROWS: plan estimates 48213 rows > 1000 (hint: add explicit LIMIT to force)
        end
        Svc->>Exec: execute(sanitized + " LIMIT 1001", timeout, cap+1, maxBytes)
        alt rowCount > cap
            Exec-->>Agent: TOO_MANY_ROWS: exceeds 1000 rows. Narrow the query.
        end
    end
    alt always-mode race (result grew past count)
        Exec-->>Agent: TOO_MANY_ROWS (backstop)
    end
    Svc-->>Tool: SqlRunResult
    Tool-->>Agent: RunSqlToolResult (preview-capped)
```

## 8. Detailed design

### 8.1 Lean `ask`: `synthesizeAnswer` end to end

**`nabeh-api` — `AskRequest` gains one component:**

```java
public record AskRequest(
    String question,
    @Nullable String timezone,
    @Nullable String conversationId,
    boolean useCache,
    @Nullable Boolean synthesizeAnswer   // null = use nabeh.answer.enabled
) {
    public AskRequest(String question) { this(question, null, null, true, null); }
    public AskRequest(String question, @Nullable String timezone) { this(question, timezone, null, true, null); }
    public AskRequest(String question, @Nullable String timezone, @Nullable String conversationId) {
        this(question, timezone, conversationId, true, null);
    }
    public AskRequest(String question, @Nullable String timezone, @Nullable String conversationId, boolean useCache) {
        this(question, timezone, conversationId, useCache, null);
    }
}
```

**Service — stage 6 gate:**

```java
boolean synthesize = properties.getAnswer().isEnabled()
    && !Boolean.FALSE.equals(request.synthesizeAnswer());
if (synthesize && executionResult.rowCount() > 0) {
    answer = synthesizeAnswer(question, current.detectedLanguage(), executionResult);
    eventConsumer.accept(StageEvent.completed(Stage.ANSWER, "Answer synthesized", answer));
} else {
    eventConsumer.accept(StageEvent.info(Stage.ANSWER,
        Boolean.FALSE.equals(request.synthesizeAnswer())
            ? "Answer synthesis skipped (caller request)"       // new branch
            : "Answer generation skipped (0 rows or disabled)"));
}
```

Cache and memory need no change: `QueryResult.answer` and `ConversationTurn.answer` are `@Nullable`, the memory renderer already guards null, and a skipped answer is simply stored as null.

**MCP — `ask` gains one argument:**

```java
@McpTool(name = "ask", description = "… Returns a short answer (unless synthesizeAnswer is false), the SQL that ran, and a preview of the rows.")
public AskToolResult ask(
    …,
    @McpToolParam(description = "Synthesize the prose answer with a server-side LLM call "
        + "(extra latency, one more LLM round-trip). Default: server policy "
        + "(nabeh.mcp.synthesize-answer, false). Set true to receive an answer string.",
        required = false) @Nullable Boolean synthesizeAnswer,
    …)
```

Resolution order: explicit argument → `nabeh.mcp.synthesize-answer` (default `false`) → `AskRequest`. The `nabeh.answer.enabled` kill switch still wins inside the service (FR3) — but per D14, when it forces synthesis off and the caller explicitly asked `synthesizeAnswer=true`, the MCP tool rejects with `ANSWER_FORCED_OFF` (remediation in the error hint) instead of silently returning `answer=null`. The HTTP path keeps silent precedence (absent field = today's behavior; `true` against a disabled operator switch is documented as yielding null) so no existing REST client breaks.

**HTTP — `AskHttpRequest`:**

```java
public record AskHttpRequest(
    String question,
    @Nullable String timezone,
    @Nullable String conversationId,
    @Nullable Boolean useCache,
    @Nullable Boolean synthesizeAnswer          // absent = server default (today's behavior)
) {
    public AskRequest toAskRequest() {
        return new AskRequest(question, timezone, conversationId,
            useCache == null || useCache, synthesizeAnswer);
    }
}
```

`@JsonIgnoreProperties(ignoreUnknown = true)` keeps old clients (which send `fastMode`, ignored) working.

**Chat UI:**

| File | Change |
|---|---|
| `chat.service.ts` | `readonly synthesizeAnswer = signal(true);` + setter; include `synthesizeAnswer: this.synthesizeAnswer()` in the stream body (the field is now server-recognized — the comment about ignored client flags still applies to `fastMode`). |
| `navbar.component.{ts,html}` | Toggle "Skip AI summary" (or "Fast reply") beside `Fast Mode`, bound to the signal — same ngModel pattern as `useCache`. |
| `assistant-message.component.html` | When `res.answer` is null and `res.rowCount > 0`, render a muted hint (e.g. "Answer skipped — enable *AI summary* for a prose summary") above the SQL block, so a skipped answer reads as a choice, not a failure. The hint carries a **"Generate explanation"** action that re-issues the same question with `synthesizeAnswer:true` and the same `conversationId` — on a warm SQL cache this pays only the answer LLM call, so the table appears instantly and the prose is a cheap follow-up. |
| `nabeh.models.ts` | `synthesizeAnswer?: boolean` on the ask request interface; `answer` already optional on `QueryResult`. |

### 8.2 `get-schema`

```java
@McpTool(name = "get-schema",
    description = "Return the full sanitized schema in one call — the same payload as the "
        + "REST GET /api/schema: tables with column types, descriptions and samples, joins, "
        + "synonyms, verified queries, business terms, dialect. Call once per session, then "
        + "cache. Use explain-schema only for a compact index or one table.")
public SanitizedSchemaResult getSchema(
    @McpToolParam(description = "Optional comma-separated table names to include. Omit for all tables.",
        required = false) @Nullable String tables,
    @Nullable McpSyncRequestContext requestContext)
```

- Implementation: `schemaFactory.build(semanticModel)` (the D4 shared factory) → filter when `tables` is present → return `SanitizedSchemaResponse` itself (D2). It is already a public record of immutable lists, already serializes to the REST payload, and `nabeh-mcp` already imports it (`ExplainSchemaResult` embeds its DTOs); a mirroring tool-local record would be pure duplication.
- Filter semantics: split on `,`, trim, match case-insensitively like `explain-schema` detail; unknown name → `UNKNOWN_TABLE` error **including up to 3 closest-name candidates** (FR22: case-insensitive edit distance over sanitized table names, plus synonym hits — e.g. `Unknown table: inovices. Did you mean: invoices, invoice_items?`). Verified queries are filtered to those referencing a selected table (same `mentions()` helper as `explain-schema`).
- `denyColumns` never appear — the factory filtered them before we touch the payload (FR7), and a test asserts a known denied name is absent from the serialized JSON.
- `schemaVersion` (FR21): a SHA-256 over the serialized sanitized catalog + dialect, computed once per `SanitizedSchemaFactory.build` result (memoized on the build, not on a TTL — the model file is the cache key). Echoed by `get-schema` and `search-schema`; a client holding an older version knows to refetch after a mid-session model change.
- Preview/size: no row data inside; the whole catalog for the freight demo is tens of KB — acceptable for one session-setup call. If an operator's catalog is huge, the `tables` filter is the escape hatch (documented), and the byte budget FR28 applies.

**Companion tools** (same bean, same sanitization, same scope gate):

```java
@McpTool(name = "search-schema",
    description = "Find relevant tables, columns, and business terms for a natural-language "
        + "topic (e.g. 'revenue by city'). Use when the catalog is too large for get-schema, "
        + "or to discover which tables a metric lives in before writing SQL.")
public SearchSchemaResult searchSchema(
    @McpToolParam(description = "Natural-language topic or keyword", required = true) String query,
    @McpToolParam(description = "Max results. Omit for the server default.", required = false) @Nullable Integer topK,
    @Nullable McpSyncRequestContext requestContext)
```

- Ranking (FR23): reuse the pipeline's own `SchemaLinker` bean when present (`VectorSchemaLinker` or `KeywordSchemaLinker`) via a `SchemaLinkRequest` in `ALWAYS` mode — the agent sees the same relevance the planner would pick; fall back to keyword scoring over names/descriptions/synonyms/terms when no linker bean exists. This adds no new embedding index (both linkers already exist in `nabeh-core`/the starter).
- Results carry `schemaVersion` and per-match `table`, `score`, `matchedColumns`, `matchedTerms`; denied columns never appear in match details.
- `explain-schema` stays untouched as the compatibility alias (see FR1/§12) — `get-schema` and `search-schema` are additive.

### 8.3 `run-sql`

**`nabeh-api` — the port (no Spring AI types):**

```java
public record SqlRunRequest(String sql, boolean dryRun) {
    public SqlRunRequest(String sql) { this(sql, false); }
    // compact ctor: sql non-blank
}

public record SqlRunResult(
    String sql,                     // guard-sanitized SQL that ran (or would run)
    boolean dryRun,
    @Nullable Long estimatedRows,   // EXPLAIN estimate when available, else null
    List<ColumnMeta> columns,
    List<Map<String, Object>> rows, // full executed rows; MCP layer caps preview
    int rowCount,
    List<String> warnings
) { /* List.copyOf in compact ctor */ }

public interface SqlRunnerService {
    default SqlRunResult runSql(String sql) {
        return runSql(new SqlRunRequest(sql), CallerScope.HOST, e -> {}, QueryCancellation.noop());
    }
    SqlRunResult runSql(SqlRunRequest request, CallerScope scope,
                        Consumer<StageEvent> events, QueryCancellation cancellation);
}
```

**Starter — `DefaultNabehService implements SqlRunnerService`; algorithm:**

```
runSql(request, scope, events, cancellation):
  1. if (!properties.getRunSql().isEnabled())
         throw NabehException("RUN_SQL_DISABLED", "run-sql is disabled (nabeh.run-sql.enabled=false)")
  2. if (sql.length() > maxSqlChars)  throw NabehException("SQL_TOO_LONG", "… ≤ max-sql-chars (4000)")
  3. guard = sqlGuard.validate(sql, new GuardLimits(null, cap, LimitPolicy.REJECT))  // D11
         // no default LIMIT injected; an explicit LIMIT/FETCH > cap fails here with
         // LIMIT_EXCEEDS_CAP before any database round trip (FR9)
     if (!guard.valid())  throw GuardRejectedException("…", sql, guard.violations())
     sanitized = guard.sanitizedSql()
  4. events(VALIDATE started) 
     if (explainCheckEnabled && explainPlanAnalyzer != null):
         analysis = explainPlanAnalyzer.analyze(conn, sanitized, semanticModel.dialect(), maxEstimatedRows)
         if (analysis.failed())    throw GuardRejectedException(EXPLAIN_UNAVAILABLE, …)
         if (analysis.runaway())   throw GuardRejectedException(EXPLAIN_RUNAWAY_SCAN, …)
         estimatedRows = analysis.estimatedRows()
     events(VALIDATE completed)
  5. if (request.dryRun())  return SqlRunResult(sanitized, true, estimatedRows, [], [], 0, warnings)
  6. semaphore.acquire()  // existing limiter; full → TooManyConcurrentQueriesException
     try:
       6a. if (explicitTopLevelLimit(sanitized) present)   // JSqlParser: PlainSelect/Fetch;
                bounded = true                            // REJECT already guaranteed it is ≤ cap
           else if (countCheck == ALWAYS):
               countSql = "SELECT COUNT(*) AS nabeh_count FROM (" + sanitized + ") AS nabeh_count_sub"
               countResult = executor.execute(countSql, timeoutSeconds, 2, 1KB, cancellation)
               count = first row, first column (Long)
               if (count > cap)
                   throw TooManyRowsException(
                     "TOO_MANY_ROWS: this query would return " + count + " rows, above the "
                   + "run-sql limit of " + cap + ". Add a WHERE clause, aggregate the data, "
                   + "or add LIMIT " + cap + " (or less), then call run-sql again.", cap)
           else:  // AUTO (default) — fast-reject on the estimate the EXPLAIN step already computed
               bounded = false
               if (estimatedRows != null && estimatedRows > cap)
                   throw TooManyRowsException(
                     "TOO_MANY_ROWS: the query plan estimates " + estimatedRows + " rows, above the "
                   + "run-sql limit of " + cap + ". Add a WHERE clause or aggregate the data; add "
                   + "an explicit LIMIT " + cap + " (or less) to run it anyway.", cap)
               probeSql = sanitized + " LIMIT " + (cap + 1)
                   // appended to the sanitized AST (JSqlParser PlainSelect), not string-concat —
                   // caller-supplied LIMIT was already REJECTed in 3, so this cannot collide;
                   // server-side, so the DB halts at cap+1 rows (an executor-side row cap alone
                   // does not reliably cancel server work)
       6b. if (bounded || countCheck == ALWAYS):
               result = executor.execute(sanitized, timeoutSeconds, cap + 1, maxBytes, cancellation)
           else:
               result = executor.execute(probeSql,  timeoutSeconds, cap + 1, maxBytes, cancellation)
           if (result.rowCount() > cap)
               throw TooManyRowsException("TOO_MANY_ROWS: this query exceeds the run-sql limit of "
                   + cap + " rows. Add a WHERE clause, aggregate the data, or add LIMIT " + cap
                   + " (or less), then call run-sql again.", cap)
               // auto: the injected LIMIT bound — the query genuinely has more than cap rows
               // always: the count→execute race (concurrent inserts); never return a silently cut set
       6c. if (auto injected the probe): warnings += "executed with probe LIMIT " + (cap + 1)
       6d. return SqlRunResult(sqlEchoed = probeSql ?: sanitized,   // what actually ran, per the field's contract
                               false, estimatedRows,
                               result.columns(), result.rows(), result.rowCount(), warnings)
     finally: semaphore.release()
```

Notes:

- **`always`-mode count failures fail closed** (D6): a `SQLException` from step 6a becomes `NabehException("COUNT_FAILED", "… probe failed: <safe msg>. Add an explicit LIMIT ≤ cap to skip the probe, or count-check=auto.")` — no fallback to uncounted execution. `auto` has no count to fail: its probe is the execution.
- **The auto probe never truncates:** the injected `LIMIT cap+1` either binds — in which case the tool errors (step 6b) — or does not bind, in which case the returned rows are exactly the caller's unbounded result. There is no state in which the caller receives silently reduced data; the `warnings` entry and the echoed `sql` make the injection visible. A caller who wants to run an unbounded query that genuinely exceeds the cap adds an explicit `LIMIT` (any value ≤ cap) — the estimate fast-reject's hint says exactly that.
- **Where the cap comes from:** `nabeh.run-sql.max-rows` (default 1000), clamped at read time to `nabeh.query.max-rows` if higher (same clamp pattern as `max-preview-rows`), so one ceiling still governs the pool.
- **Byte cap:** `executor.execute`'s existing `maxBytes` (TooManyRowsException) maps to `RESULT_TOO_LARGE` with `bytes`/`maxBytes` details — rows alone do not bound agent context (FR28).
- **Events:** only `VALIDATE` and `EXECUTE` stage events are emitted; the MCP `progressConsumer` (existing §8.5 of `mcp-server.md`) forwards them as progress notifications unchanged.
- **No cache, no memory** (NG7): raw SQL has no question key; nothing is written to `nabeh_sql_cache` or conversation turns.
- **Cancellation:** `QueryCancellation.noop()` from the MCP layer, as `ask` does today; the §8.7 disconnect wiring (STREAMABLE aborts, closing v1 Q2) flips this token in place for `run-sql` without changing the port.
- **Why `LimitPolicy.REJECT` with the cap, not `Integer.MAX_VALUE` (D11):** passing the cap under the old `CLAMP` policy would let `enforceLimit` silently rewrite a caller's `LIMIT 5000` to `LIMIT 1000` — the exact silent-scope-reduction G4 forbids — while passing `MAX_VALUE` let an oversized `LIMIT` slip through validation and surface later as a misleading `TOO_MANY_ROWS`. `REJECT` fails fast with `LIMIT_EXCEEDS_CAP`, naming `limit` and `maxRows`, before touching the database.

**MCP — conditional tool bean:**

```java
@McpTool(name = "run-sql",
    description = "Execute SQL you wrote yourself against the read-only database, through Nabeh's "
        + "validation pipeline (SELECT only, single statement, schema allow-list, EXPLAIN guard). "
        + "Returns raw rows. If the result would exceed the server's row limit the call FAILS with "
        + "TOO_MANY_ROWS instead of truncating — narrow the query with WHERE or LIMIT. "
        + "Set dryRun=true to validate without executing.")
public RunSqlToolResult runSql(
    @McpToolParam(description = "A single SELECT statement, max 4000 chars", required = true) String sql,
    @McpToolParam(description = "Validate and EXPLAIN only; execute nothing.", required = false) Boolean dryRun,
    @McpToolParam(description = "Max preview rows in the response. Does not change the row limit.", required = false) Integer maxRows,
    @Nullable McpSyncRequestContext requestContext,
    @McpProgressToken @Nullable String progressToken)
```

Registered in `NabehMcpAutoConfiguration` as:

```java
@Bean
@ConditionalOnProperty(prefix = "nabeh.run-sql", name = "enabled", havingValue = "true")
@ConditionalOnMissingBean
public NabehRunSqlTool nabehRunSqlTool(SqlRunnerService sqlRunnerService, …) { … }
```

`RunSqlToolResult(sql, dryRun, estimatedRows, columns, rows, rowCount, truncated, warnings)` — same preview-capping helper as `ask` (`properties.previewRows(...)`), same `nabeh.mcp.include-sql=false` suppression of `sql` if that property is extended (default: `run-sql` always returns the sanitized SQL — it is caller-authored, so `include-sql`'s "don't leak model SQL" rationale does not apply; noted in configuration docs).

### 8.4 Annotations and output schemas

| Tool | `readOnlyHint` | `destructiveHint` | `idempotentHint` | `openWorldHint` | `generateOutputSchema` |
|---|---|---|---|---|---|
| `ask` | `true` | `false` | `false` (LLM in the loop, answer varies) | `true` (external LLM call) | `true` |
| `explain-schema` | `true` | `false` | `true` | `false` | `true` |
| `get-schema` | `true` | `false` | `true` | `false` | `true` |
| `search-schema` | `true` | `false` | `true` | `false` (ranking uses local metadata/linker; `openWorldHint=true` only if a vector linker calls an external embedding API — declare per deployment) | `true` |
| `run-sql` | `true` | `false` | `false` (live data — rows may differ between calls) | `false` | `true` |

Rationale in D7. `ask`'s `readOnlyHint=true` is truthful: it writes only cache/memory bookkeeping, never user-visible data; clients that gate on it get the right UX. If `generateOutputSchema` fails for a record at startup, that tool ships without it (FR18) — verified by a `tools/list` integration test.

Generated schemas mark nullable fields optional but still typed (`string`, `array`), so an explicit JSON `null` fails the server's own output validation. Result records therefore use `@JsonInclude(NON_NULL)`: a lean `ask` has no `answer` member, an `explain-schema` index has no `table`/`columns` members, and an optional `SemanticColumn.description`/`unit` is absent. Clients must treat an absent member as null; this is the JSON-schema-valid form of the contract.

### 8.5 Error contract

Every tool error's text is the D13 JSON envelope — the only machine-readable channel MCP text errors leave us:

```json
{
  "code": "TOO_MANY_ROWS",
  "message": "This query would return 48213 rows, above the run-sql limit of 1000.",
  "retryable": false,
  "details": {"countedRows": 48213, "maxRows": 1000, "requestId": "req-7f8a"},
  "hint": "Add a WHERE clause, aggregate the data, or add LIMIT 1000 (or less), then call run-sql again."
}
```

(`always`-mode example; `auto`-mode errors carry `maxRows` alone, or `estimatedRows` when the plan estimate triggered the rejection.)

| Condition | `code` | `retryable` | Notable `details` / `hint` |
|---|---|---|---|
| Blank / oversized SQL | `INVALID_SQL` / `SQL_TOO_LONG` | false | limit values |
| Guard violation | `GUARD_REJECTED` | false | `violations: [{code, message, offendingToken}]` |
| Explicit `LIMIT` above cap | `LIMIT_EXCEEDS_CAP` | false | `limit`, `maxRows`; hint: lower the LIMIT |
| EXPLAIN runaway / failure | `EXPLAIN_RUNAWAY_SCAN` / `EXPLAIN_UNAVAILABLE` | false | `estimatedRows`, remediation hint |
| Over cap (`always` count) | `TOO_MANY_ROWS` | false | `countedRows`, `maxRows`, hint (above) |
| Over cap (`auto` probe) | `TOO_MANY_ROWS` | false | `maxRows`, hint (above) |
| Over cap (`auto` estimate) | `TOO_MANY_ROWS` | false | `estimatedRows` (plan estimate), `maxRows`, hint: add explicit `LIMIT` to run anyway |
| Race backstop | `TOO_MANY_ROWS` | false | `rowCount`, `maxRows` |
| Byte cap | `RESULT_TOO_LARGE` | false | `bytes`, `maxBytes` |
| Execution failure after validation | `QUERY_EXECUTION_FAILED` | false; true for standard JDBC `SQLTransientException`/`SQLRecoverableException` (including subclasses) | `sqlState` when the driver supplies it; hint: retry after backoff when transient, otherwise inspect schema |
| Client cancellation | `QUERY_CANCELLED` | true | cancelled by disconnect; retry if desired |
| Count probe failure (`always` only) | `COUNT_FAILED` | false | hint: add explicit `LIMIT ≤ cap`, or use `count-check=auto` |
| Feature off | `RUN_SQL_DISABLED` | false | hint: `nabeh.run-sql.enabled` |
| Operator forced synthesis off vs `true` | `ANSWER_FORCED_OFF` | false | hint: `nabeh.answer.enabled` (D14) |
| Concurrency full | `TOO_MANY_CONCURRENT_QUERIES` | true | retry after backoff |
| Timeout | `EXECUTION_TIMEOUT` | true | hint: narrower query |
| Rate limit | `RATE_LIMITED` | true | `retryAfterSeconds` |
| Not authenticated | `UNAUTHENTICATED` | false | — |
| Missing authority | `FORBIDDEN` | false | `requiredAuthority` |

Mechanics: one shared error mapper in `nabeh-mcp` catches `NabehException` (and its subclasses, e.g. `GuardRejectedException` → `GUARD_REJECTED` with the violation list) and emits the envelope as the tool error text, preserving `cause` for DEBUG logs (FR19). Errors raised inside the service (`TOO_MANY_ROWS`, `RUN_SQL_DISABLED`, `ANSWER_FORCED_OFF`) carry structured fields via a small `details` map on `NabehException` — additive, null-safe, absent for existing callers.

### 8.6 Configuration and server instructions

| Property | Default | Meaning |
|---|---|---|
| `nabeh.mcp.enabled` | `true` | Master switch (unchanged from v0.1). |
| `nabeh.mcp.synthesize-answer` | `false` | Default for the MCP `ask` `synthesizeAnswer` argument when the client omits it. Does not affect HTTP or in-process callers. |
| `nabeh.mcp.tools.ask` | `true` | Register `ask` (FR24). |
| `nabeh.mcp.tools.schema` | `true` | Register `explain-schema`, `get-schema`, `search-schema` (FR24). |
| `nabeh.mcp.max-result-bytes` | `262144` (256 KiB) | Serialized preview payload budget before truncation warnings apply (FR28). |
| `nabeh.mcp.schema.search.max-results` | `10` | `search-schema` top-K cap (FR23). |
| `nabeh.run-sql.enabled` | `true` | Kill switch for the `run-sql` tool **and** `SqlRunnerService.runSql`. `false` ⇒ tool absent from `tools/list`, service throws `RUN_SQL_DISABLED` (D5). |
| `nabeh.run-sql.max-rows` | `1000` | The size cap: count-probe threshold and executor backstop (`cap + 1`). Clamped to `nabeh.query.max-rows` if set higher. |
| `nabeh.run-sql.count-check` | `auto` | Overflow detector for unbounded queries. **`auto`** — the execution is the probe: a server-side `LIMIT cap+1` halts the database at `cap+1` rows (one round trip, cost O(cap)); over cap → `TOO_MANY_ROWS` naming the cap. **`always`** — an exact `SELECT COUNT(*)` probe runs first (two round trips, no early stop); over cap → `TOO_MANY_ROWS` naming the observed total. There is no `off`: explicit-`LIMIT` queries skip every probe, and the `cap+1` backstop is unconditional. |
| `nabeh.run-sql.max-sql-chars` | `4000` | Input length cap (FR8). `0` disables the check. |
| `nabeh.mcp.security.enabled` | `false` | Per-tool authority gate (FR25); see §8.7. |
| `nabeh.mcp.rate-limit.enabled` | `false` | Per-caller token bucket (FR26); see §8.7. |
| `nabeh.mcp.audit.enabled` | `false` | Structured audit events (FR27); see §8.7. |
| `nabeh.mcp.cancellation.enabled` | `true` | Wire STREAMABLE request aborts to `QueryCancellation` (§8.7). |

`nabeh.run-sql.*` lives in the starter's `NabehProperties` (feature-flag style, beside `nabeh.report.*`) because the gate belongs to the service, not the transport (D5); `nabeh.mcp.*` stays in `NabehMcpProperties` because it configures the transport-adapter layer.

Documentation addition (docs/configuration.md, MCP section): a recommended `spring.ai.mcp.server.instructions` block so clients learn the workflow without trial and error:

```
Nabeh exposes a read-only SQL semantic layer over the connected database.
- Call get-schema once at session start for the full catalog (tables, types, samples, verified queries);
  use search-schema when the catalog is large.
- Use ask for natural-language questions; set synthesizeAnswer=true if you want a server-written prose answer.
- Use run-sql when you already have SQL; it is validated read-only and fails with TOO_MANY_ROWS
  if the result is too large — narrow the query rather than expecting truncation.
- All tools are read-only. Tool errors are JSON: {"code","message","retryable","details","hint"}.
```

### 8.7 Enterprise hardening (all opt-in, default off)

These controls exist so an enterprise deployment can turn the MCP surface into a governed service without forking it. Every one is a property-flip addition to the same beans; none changes default behavior (FR24–FR27).

**Per-tool enablement (FR24).** Split `NabehMcpTools`' registration into per-group beans (`NabehAskTool`, `NabehSchemaTools`, `NabehRunSqlTool`) behind `@ConditionalOnProperty` on `nabeh.mcp.tools.*` (the `run-sql` gate already does this). A disabled tool must be absent from `tools/list`, not merely rejecting at call time — the difference between reducing the attack surface and pretending to. Keep `NabehMcpTools` as the facade class holding the shared helpers so tests and hosts that reference it do not break.

**Per-tool authorization (FR25).** When `nabeh.mcp.security.enabled=true`, each tool group requires its configured Spring authority, checked right after scope resolution and before any service call, failing `FORBIDDEN` with `requiredAuthority` in the envelope:

| Group | Property | Default authority |
|---|---|---|
| `ask` | `nabeh.mcp.security.authority.ask` | `NABEH_MCP_ASK` |
| schema tools | `nabeh.mcp.security.authority.schema` | `NABEH_MCP_SCHEMA` |
| `run-sql` | `nabeh.mcp.security.authority.sql` | `NABEH_MCP_SQL` |

For OAuth 2.1 deployments the host's `JwtAuthenticationConverter` maps token `scope`/`scp` claims onto these authorities; Nabeh never implements the authorization server. Default off keeps the v0.1 contract: authenticated caller may use enabled tools.

**Rate limiting and quotas (FR26).** Per-actor token bucket keyed `actorId + tenantId` (`nabeh.mcp.rate-limit.requests-per-minute`, default 60; `concurrent-per-caller`, default 2) applied in the shared tool-invocation wrapper before the scope gate. `run-sql` and its dry-run mode share one bucket so a looping agent cannot spin EXPLAINs. Over-limit → `RATE_LIMITED` with `retryAfterSeconds` (HTTP 429 where the transport surfaces it). The global `max-concurrent-queries` semaphore remains the database-level authority (FR13); the bucket only stops one caller from starving others of *tool slots* before they reach the pool.

**Structured audit (FR27).** One append-only event per tool call, emitted best-effort on a dedicated logger (`NABEH_MCP_AUDIT` marker) plus an `ApplicationEvent` hosts can sink to JDBC:

```
ts, requestId, actorId, tenantId, tool, outcome, errorCode, durationMs,
rowCount, bytes, sqlHash, questionHash, remoteAddress, protocolVersion
```

Raw `sql`/`question` text are opt-in (`nabeh.mcp.audit.include-sql|include-question`, default false — hash first; the PII/secret risk is the operator's conscious choice). Audit sink failure never fails the tool call (`nabeh.mcp.audit.dropped` counter). This answers the audit gap the counter-only v0.1 leaves: "who ran what outcome, when, at what cost."

**Cancellation on disconnect (closes v1 open point Q2/NG6).** For the STREAMABLE transport, the same `TransportContextExtractor` customizer that captures the `HttpServletRequest` (mcp-server.md §8.4) registers a completion callback; when the request aborts before the tool returns, it flips a real `QueryCancellation` token so the JDBC statement is cancelled rather than running to timeout. Gated by `nabeh.mcp.cancellation.enabled` (default true — it is a pure improvement). STDIO cannot observe client aborts; documented, not fixed. The report worker's existing `JdbcQueryCancellation` shows the pattern.

**OAuth 2.1 (for public/streamable deployments).** MCP's 2025-06-18 authorization spec standardizes on OAuth 2.1 with the server as a resource server; Spring AI ships an MCP security module for it. The recipe: host configures the module (PKCE authorization-code flow, `WWW-Authenticate` challenges, RFC 9728 protected-resource metadata, audience validation against confused-deputy access), then maps token claims (subject, tenant claim, client id) into the same `CallerScope` shape `DefaultNabehCallerResolver` builds for the web UI — so conversation partitions, saved-query visibility, and audit identity behave identically for humans and agents. Anonymous mode (`nabeh.security.allow-anonymous=true`) stays the explicit local-dev escape hatch, never the default. STDIO is unchanged: the OS user that spawned the process is the trust boundary. Nabeh still does not implement an authorization server.

## 9. Security and privacy

| Threat | Control |
|---|---|
| `run-sql` becomes a DML/DDL or multi-statement vector | FR9: same `SqlGuard` as generated SQL (`STATEMENT_TYPE_DISALLOWED`, `MULTIPLE_STATEMENTS`), plus the read-only pool and `ReadOnlySession.enforce` at JDBC level (defense in depth). NG3 keeps writes out of scope. |
| Schema probing through `run-sql` (system catalogs, denied columns, non-model tables) | `SYSTEM_CATALOG_FORBIDDEN`, `COLUMN_DENIED`, `TABLE_NOT_ALLOWED`, `STAR_SELECT_DENIED` — identical rules and identical `denyColumns` source as the ask path. |
| Count/EXPLAIN probe as a DoS (wrap a huge scan, stall the pool) | EXPLAIN gate before the probe (default `max-estimated-rows=100000`), statement timeout on the probe, one shared semaphore slot (FR13), `max-sql-chars` input cap; `run-sql` is default-on (D5) with `nabeh.run-sql.enabled=false` as the kill switch. |
| `run-sql` on by default widens the surface of an unauthenticated `/mcp` | The guard/EXPLAIN/read-only-pool pipeline is the control and applies to every call; `nabeh.run-sql.enabled=false` restores the four-tool surface; §8.7 authority gate and rate limits apply when enabled. Documented in the upgrade notes as the one new default surface (§12). |
| Silent data misrepresentation (caller thinks 1 000 rows is the answer) | G4/FR11/FR12: error, never truncation, on this path only — deliberate divergence from the ask path's LLM-facing contract. |
| Privilege escalation via tool arguments | Unchanged D2: no identity parameters on any tool; `CallerScope` resolved from transport; `UnauthenticatedException` propagates (FR16). |
| `get-schema` leaking denied columns | FR7: shared `SanitizedSchemaFactory` (mcp-server.md D4) + regression test with a known denied name. |
| Open `POST /mcp` exposing the new tools | Same as mcp-server.md §9: Spring does not authenticate the endpoint. `run-sql` ships enabled (D5), so now **one** deliberate choice matters: secure `/mcp` (§8.7 authority gate / OAuth 2.1 / rate limits) — or flip `nabeh.run-sql.enabled=false` if raw SQL must not be reachable at all. Upgrade notes state this explicitly. |
| SQL text in logs / audit | D9/§8.7: audit lines carry actor/duration/rows/outcome and hashes by default; raw SQL/question text is opt-in; SQL text at DEBUG, matching the existing rule that questions never hit INFO. |
| Answer synthesis leaking rows to the LLM provider | Only reduced by this design: skipping `ANSWER` sends strictly fewer rows out. No new exposure. |
| Tenant isolation assumed but not enforced in rows | `CallerScope.tenantId` partitions cache and memory; it does **not** filter rows inside a `SELECT`. Multi-tenant row isolation requires database RLS or a per-tenant read-only role/datasource — document this prominently wherever `run-sql` is advertised; a `RowFilterPolicy` SPI (inject/reject predicates in the AST) is reserved for a later design, not implemented here. |

## 10. Observability

| Signal | Content |
|---|---|
| `nabeh.mcp.calls{tool, outcome}` | `get-schema`, `search-schema`, and `run-sql` join the existing counter (FR16); `ask` outcome tags unchanged. |
| `nabeh.mcp.latency` (timer) | Per-tool end-to-end latency, tagged `tool` — v0.1 has counters only (S3); percentiles are what capacity planning needs. |
| New counter `nabeh.runsql{outcome}` | `success`, `guard_rejected`, `too_many_rows`, `count_failed`, `dry_run`, `disabled`, `error` — lets operators alert on callers repeatedly exceeding the cap. |
| New counter `nabeh.answer.skipped{channel}` | `channel=mcp\|web\|api` — synthesis skip rate per surface; the tag family is new, `nabeh.asks` stays unsplit (same rule as v0.1 §10). |
| Stage events | `run-sql` emits `VALIDATE`/`EXECUTE` started/completed/failed → MCP progress notifications (existing mechanism) and SSE-shaped `StageEvent` semantics for any future REST use. |
| Skipped-answer visibility | `ANSWER` stage info event ("skipped by caller request") + stage timing recorded as ~0, so dashboards show synthesis skip rate without a new metric. |
| Audit | §8.7: one structured append-only event per tool call when `nabeh.mcp.audit.enabled=true`; the plain INFO line stays as the always-on minimum. |

## 11. Testing

| # | Test | Level |
|---|---|---|
| T1 | `AskRequest` fifth component: old constructors compile and pass `null`; service skips `ANSWER` iff `enabled && request != FALSE`; kill switch wins over `true` at the service level. | unit (service, mock ChatClient — verify **one** invocation when skipped, two when not) |
| T2 | `AskHttpRequest.toAskRequest` maps absent/true/false; JSON with old field set still deserializes. | unit (web) |
| T3 | MCP `ask`: omitted argument + default property ⇒ `answer == null` and one LLM call; argument `true` ⇒ answer; property `true` restores v0.1 default; `nabeh.answer.enabled=false` + `true` ⇒ **`ANSWER_FORCED_OFF` tool error** (D14), not a silent null. | unit (`NabehMcpToolsTest`) |
| T4 | `get-schema` JSON equals `GET /api/schema` for the demo model (golden comparison); denied column absent; `tables` filter; `UNKNOWN_TABLE` carries closest-name suggestions (FR22); `schemaVersion` stable across calls and changes when the model does (FR21). | unit + web parity test |
| T5 | `run-sql` guard rejections: multi-statement, INSERT, denied column, non-model table, system catalog → `GUARD_REJECTED` with violations in `details`; executor never called. `LIMIT 5000` above cap → `LIMIT_EXCEEDS_CAP` at validation, no DB round trip (D11); `ask` path still clamps the same SQL (CLAMP unchanged). | unit |
| T6 | Size contract, both modes: `auto` (default) — unbounded query executes with the injected server-side `LIMIT cap+1`; over-cap → `TOO_MANY_ROWS` naming the cap (assert the executed SQL carried the probe LIMIT); under-cap → exact rows + probe warning; estimate-over-cap → `TOO_MANY_ROWS` with `estimatedRows` and no execution; `always` — `COUNT(*)` runs first, over-cap errors naming the observed total with main-execute **not** called; explicit `LIMIT 500` → no probe in either mode (bounded skip); race (always-mode execute returns cap+1) → error not truncation; byte cap → `RESULT_TOO_LARGE` with bytes/maxBytes. | unit (mock executor) |
| T7 | EXPLAIN runaway rejects before count; `explain-check-enabled=false` skips EXPLAIN; `dryRun` executes nothing and returns sanitized SQL + estimate. | unit |
| T8 | Default install: `run-sql` **is listed** (D5). `nabeh.run-sql.enabled=false` → tool absent from `tools/list`, service throws `RUN_SQL_DISABLED`. `nabeh.mcp.tools.schema=false` → all three schema tools absent (FR24). | integration + `scripts/test-mcp.py` |
| T9 | Semaphore: saturate `max-concurrent-queries`, assert `run-sql` rejects with `TOO_MANY_CONCURRENT_QUERIES` and the slot is released after success *and* after failure (leak test: N+1 sequential calls all succeed). | unit/integration |
| T10 | Annotations and output schemas present per §8.4 in `tools/list`. | integration (`test-mcp.py`) |
| T11 | Every thrown tool error is the D13 JSON envelope: parseable, `code` matches the §8.5 table, `retryable` correct, no stack traces (parametrized over the table). | unit |
| T12 | Chat UI: toggle sends `synthesizeAnswer:false`; assistant card shows the skip hint with a working "Generate explanation" action and still renders SQL/table when `answer` is null. | component test / manual checklist |
| T13 | Regression: with `nabeh.run-sql` unset and no new properties, the `ask` HTTP contract matches v0.1 and existing suites stay green (`AskRequest` binary/source compat); tool list = the five default tools (D5). With `nabeh.run-sql.enabled=false` it matches v0.1's three tools. | full `mvn verify` |
| T14 | `search-schema`: "revenue" query ranks `invoices` with the linker bean present and with the keyword fallback; denied columns absent from matches; `topK` capped (FR23). | unit |
| T15 | Enterprise layer: authority missing → `FORBIDDEN` before any service call; bucket exhausted → `RATE_LIMITED` with `retryAfterSeconds`; audit event emitted with hashes, raw text absent by default, sink failure does not fail the tool (FR25–FR27). | unit |
| T16 | Cancellation: STREAMABLE request abort flips the token and the JDBC statement is cancelled (integration with a slow query); `nabeh.mcp.cancellation.enabled=false` restores noop behavior. | integration |

## 12. Compatibility and rollout

| Concern | Handling |
|---|---|
| MCP `ask` behavior change (answer now null by default) | Intentional (user's idea 1); documented in `docs/configuration.md` and the tool description; `nabeh.mcp.synthesize-answer=true` restores v0.1 for hosts whose clients depend on `answer`. The tool's `answer` field was always nullable in the schema. |
| `AskRequest` record gains a component | Source-compatible (all four convenience constructors kept); binary compatibility of the canonical constructor changes — acceptable pre-1.0, called out in the revision table. |
| HTTP API | Purely additive optional field; old clients unaffected (`ignoreUnknown` still on). |
| Chat UI | New toggle defaults to today's behavior; no visual change until the user flips it. |
| Tool list growth | `get-schema`, `search-schema`, **and `run-sql`** appear on upgrade with `nabeh.mcp.enabled` — `run-sql` is on by default per D5 (deliberate: the guard pipeline, not a hidden tool, is the safety story). Deployments that must not expose it set `nabeh.run-sql.enabled=false` and get the v0.1 three-tool list back. Per-tool flags (FR24) let an operator trim further. Upgrade notes call out the new default explicitly. |
| `GuardLimits` gains a component | Source-compatible via the two-arg constructor delegating with `LimitPolicy.CLAMP`; canonical-constructor binary change is acceptable pre-1.0, same class as `AskRequest`'s, called out here. `ask` and report replay behaviour is unchanged (CLAMP). |
| Error format changes from prose to JSON envelope | Tool errors were free text; the envelope keeps a human-readable `message` and adds `code`/`retryable`/`hint`. Documented in the tool description and release notes (D13). |
| Hosts without `nabeh-mcp` | Unchanged: the flag lives in the starter's properties but the algorithm is a service method no one calls; no new beans unless wired. |
| Enterprise toggles | All default off; enabling any is additive and per-control revertible (`...enabled=false`). |
| Rollout order | (0) annotations + protocol bump (no behavior change), (1) ship api/service/UI changes (backward compatible), (2) ship MCP tools — `run-sql` present by default; operators who need it off flip one flag (upgrade notes lead with this), (3) enterprise toggles per deployment need. |

## 13. Implementation plan

| Step | Change | Files (primary) |
|---|---|---|
| 0 | **Quick wins:** correct `@McpAnnotations` on the two existing tools (one line each — today they present as destructive/open-world to approval-gating clients); bump `scripts/test-mcp.py` to protocol `2025-11-25` (S4); docs note. | `NabehMcpTools.java`, `scripts/test-mcp.py`, `docs/configuration.md` |
| 1 | `synthesizeAnswer` in api + service gate | `nabeh-api/.../AskRequest.java`, `nabeh-spring-boot-starter/.../DefaultNabehService.java` (stage 6), tests |
| 2 | HTTP passthrough + chat UI toggle ("Generate explanation" action) | `web/AskHttpRequest.java`, `chat.service.ts`, `navbar.component.*`, `assistant-message.component.html`, `nabeh.models.ts` |
| 3 | MCP `ask` argument + property + `ANSWER_FORCED_OFF` | `nabeh-mcp/.../NabehMcpTools.java`, `NabehMcpProperties.java`, `NabehMcpToolsTest` |
| 4 | `get-schema` + `search-schema` tools, `schemaVersion`, closest-name suggestions | `NabehMcpTools.java` (+ filter/linker helpers), tests incl. REST parity |
| 5 | `LimitPolicy` on `GuardLimits`; `SqlRunnerService` port + service algorithm | `nabeh-core/.../GuardLimits.java`, `SqlGuard.java` (REJECT branch), `nabeh-api/.../SqlRunnerService.java`, `SqlRunRequest.java`, `SqlRunResult.java`, `DefaultNabehService.java` (runSql), `NabehProperties` (`RunSql` group) |
| 6 | `run-sql` tool + conditional registration | `nabeh-mcp/.../NabehRunSqlTool.java`, `RunSqlToolResult.java`, `NabehMcpAutoConfiguration.java` |
| 7 | Annotations, output schemas, JSON error envelope + mapper | `NabehMcpTools.java`, `NabehRunSqlTool.java`, shared `McpErrorMapper` |
| 8 | Enterprise layer: per-tool beans, RBAC, rate limit, audit, cancellation wiring, latency timer (each behind its own property, default off) | `NabehMcpAutoConfiguration.java`, `NabehMcpProperties.java`, new `McpRateLimiter`/`McpAudit`/transport customizer |
| 9 | Docs + smoke script | `docs/configuration.md` (properties table, `spring.ai.mcp.server.instructions` sample, OAuth recipe), `scripts/test-mcp.py` (get-schema, search-schema, run-sql, annotations, envelope) |
| 10 | Forward pointers in the old design | `_designs/mcp-server.md` revision row + NG2/FR5 notes → this file |

Steps 0–3 ship the user's idea 1 end to end (0 alone fixes the highest-severity review finding); 4 is idea 2; 5–6 are idea 3; 7 is the agent ergonomics layer; 8 is the enterprise layer. Each step leaves `mvn verify` green; 8 is splittable per control.

## 14. Risks

| Risk | Likelihood | Mitigation |
|---|---|---|
| Agents relied on `ask.answer` prose | Medium | Tool description states the default; property restores it; `answer` always nullable in the schema (T3). |
| The MCP default flip (`answer=null`) surprises a deployed client | Medium | `nabeh.mcp.synthesize-answer=true` restores v0.1 verbatim; documented as the one deliberate behavior change in §12. |
| `run-sql` on by default surprises an operator who assumed no raw-SQL surface | Medium | Kill switch removes it entirely (absent from `tools/list`, service throws — T8); guard/EXPLAIN/read-only-pool bound every call in the meantime; upgrade notes and the §9 threat table lead with this change. |
| Probe cost on mid-size tables (under EXPLAIN threshold, over cap) | Low (`auto` default) / Medium (`always`) | `auto` has no second round trip and stops at `cap+1`; `always`'s count runs under the statement timeout and is the operator's explicit choice; bounded queries skip every probe (D6); `TOO_MANY_ROWS` fires before any meaningful row transfer. |
| JSqlParser cannot parse a dialect extension the DB accepts | Low (guard already rejects these today) | Same parser, same behavior as the ask path — no new exposure; `PARSE_ERROR` message unchanged. |
| Derived-table `COUNT(*)` wrap fails on an exotic dialect (e.g. `ORDER BY` in subquery restrictions) | Low | Fail-closed `COUNT_FAILED` with the `LIMIT`-skip remediation (D6); supported dialects (PG/MySQL/MariaDB/H2) all accept the wrap. |
| `LimitPolicy` record change breaks a compiled caller of `GuardLimits` | Low (pre-1.0) | Two-arg compatibility constructor keeps source compat; the canonical-constructor change is called out in §12 next to `AskRequest`'s. |
| Semaphore held across count+execute reduces ask throughput under load | Low | One slot per call, same budget as today; count is skipped for bounded queries; `max-concurrent-queries` remains the single knob. |
| `generateOutputSchema` chokes on `Map<String,Object>` rows | Medium | FR18: degrade to no output schema for that tool instead of failing startup; asserted in T10. |
| Conditional tool bean not picked up by the annotation scanner | Low | T8 covers `tools/list` presence/absence on both sides of the flag. |
| Frontend renders an empty-looking answer card | Low | FR6 skip hint with the "Generate explanation" action; `@if (res.answer)` already prevents blank prose blocks. |
| JSON error envelope surprises clients parsing prose | Low | Errors were free text before — any parser was already guessing; envelope keeps `message` human-readable; documented in the tool description. |
| Enterprise toggles left off in production ("installed but ungoverned") | Medium | Docs recommend enabling audit + rate limits whenever `run-sql` is on; §9 threat table makes the pairing explicit. |

## 15. Acceptance criteria

1. `mvn verify` green with all tests T1–T16.
2. MCP `ask` with defaults makes exactly one LLM call (`GENERATE`), returns `answer: null`, and `nabeh.mcp.synthesize-answer=true` (or the per-call argument) restores the two-call behavior — verified by ChatClient mock counts.
3. The chat UI toggle flips requests to `synthesizeAnswer:false`, the assistant card shows the skip hint with SQL/table intact, and "Generate explanation" re-asks with synthesis on.
4. `get-schema` output byte-matches `GET /api/schema` for the demo model and contains no `denyColumns` name; `UNKNOWN_TABLE` carries suggestions; `schemaVersion` is stable.
5. With defaults (`run-sql` on, `count-check=auto`): a query whose plan estimates above cap fails `TOO_MANY_ROWS` before execution, and an unbounded query whose probe hits `cap+1` fails naming the cap and **transfers no capped data as success**; with `count-check=always` the same query fails naming the observed total with main-execute never called; the same query with `LIMIT 500` succeeds in both modes; `LIMIT 5000` fails `LIMIT_EXCEEDS_CAP` before any DB call; `dryRun` never reaches the executor (asserted).
6. By default (`nabeh.run-sql.enabled` untouched): `tools/list` includes `run-sql`; with `nabeh.run-sql.enabled=false` the list drops to four tools and a direct `SqlRunnerService.runSql` call throws `RUN_SQL_DISABLED`.
7. `tools/list` shows the §8.4 annotations and an `outputSchema` for each registered tool.
8. Every tool error is a parseable D13 JSON envelope with the right `code`/`retryable`.
9. The REST contract is unchanged (T13); the default tool list is the five tools (D5), and `nabeh.run-sql.enabled=false` restores the v0.1 three-tool list — both asserted in T8/T13.
10. With the enterprise toggles on: missing authority → `FORBIDDEN` before any service call; rate-limit breach → `RATE_LIMITED`; an audit event exists per call with raw text absent by default.

## 16. Open points

| ID | Question | Default | Trigger |
|---|---|---|---|
| Q1 | Should `run-sql` results get a `cursor`/`page` parameter instead of erroring at the cap (mcp-server.md Q1 for resources stays separate)? | Error-at-cap (G4) | A legitimate need for full large extracts — better served by the report pipeline than by MCP. A future `export-report` tool (agents launch/poll/download the existing async CSV/XLSX jobs) is the principled escape hatch for "the result is genuinely bigger than the cap"; it reuses `ReportGenerationService` admission/ownership semantics unchanged and is the recommended direction over raising the row budget. |
| Q2 | Promote `synthesizeAnswer` to a user-persisted preference (localStorage) beside `fastMode`? | Per-session toggle | Users flipping it every session. |
| Q3 | `run-sql` dry-run metadata: return the full `SqlViolation` list on success (rule-by-rule confirmation) instead of just sanitized SQL? | Sanitized SQL only | Agents using dryRun as a linter. |
| Q4 | Should `get-schema` gain an `includeSamples=false` switch for very large catalogs? | `tables` filter only | A host whose full catalog exceeds comfortable tool-payload size. |
| Q5 | MCP resources (`nabeh://catalog`, `nabeh://schema/{table}`, `nabeh://capabilities`) and prompts (`nabeh-sql-authoring`, `nabeh-result-summary`)? | Tools only | A client that caches tools poorly re-fetches schema every turn, or operators want to ship SQL-authoring guardrails as a prompt template. Resources share `SanitizedSchemaFactory` with the tools — no second filter to drift. |
| Q6 | Parameterized SQL on `run-sql` (`?` placeholders + `params` array bound via `PreparedStatement`)? | Literal SQL only | An agent repeatedly hits quoting/type issues; binds values instead of concatenating — the enterprise-preferred form, but a migration path, not a v1 requirement. |
| Q7 | Per-caller rate limiting beyond the shared semaphore is specified in §8.7 — keep it in `nabeh-mcp` or lift it into the starter for REST parity? | `nabeh-mcp` | The REST surface gets its own agent traffic. |
| Q8 | Tenant row isolation via a `RowFilterPolicy` SPI (AST predicate injection or rejection)? | Database RLS / per-tenant datasource (documented requirement) | A multi-tenant SaaS deployment adopts Nabeh and needs row scoping inside `run-sql`. |

## 17. Traceability

| Requirement | Primary code anchor |
|---|---|
| FR1, FR16, FR18, FR24 | `nabeh-mcp/.../NabehMcpTools.java`, `NabehMcpAutoConfiguration.java` |
| FR2, FR3 | `nabeh-spring-boot-starter/.../DefaultNabehService.java` (stage 6) |
| FR4, FR5 | `nabeh-api/.../AskRequest.java`, `web/AskHttpRequest.java` |
| FR6 | `webapp/.../chat.service.ts`, `navbar.component.*`, `assistant-message.component.html` |
| FR7, FR21, FR22, FR23 | `web/SanitizedSchemaFactory.java`, `NabehMcpTools.getSchema`/`searchSchema`, `core/semantic/linking/KeywordSchemaLinker.java`, starter `VectorSchemaLinker` |
| FR8–FR14, FR17, FR20 | `nabeh-api/.../SqlRunnerService.java`, `DefaultNabehService.runSql`, `core/guard/SqlGuard.java` (+ `LimitPolicy`), `core/guard/ExplainPlanAnalyzer.java`, `core/executor/ReadOnlyQueryExecutor.java` |
| FR15 | `nabeh-mcp/.../NabehMcpProperties.previewRows`, FR28 byte budget |
| FR19 | MCP error mapper (new, `nabeh-mcp`), `nabeh-api/.../NabehException.java` (details map) |
| FR25, FR26, FR27 | §8.7 wrappers: authority gate, `McpRateLimiter`, `McpAudit` in `nabeh-mcp` |

## 18. References

- [`_designs/mcp-server.md`](mcp-server.md) — the v0.1 design this extends (tools, transport, D2 scope, D4 sanitizer, security §9).
- [`_designs/report-generation.md`](report-generation.md) — the async report pipeline Q1 points to as the large-extract escape hatch.
- MCP specification — tool annotations (`readOnlyHint`, `destructiveHint`, `idempotentHint`, `openWorldHint`), `outputSchema`, server `instructions`; [authorization spec, 2025-06-18](https://modelcontextprotocol.io/specification/2025-06-18/basic/authorization) (OAuth 2.1, PKCE, RFC 9728 protected-resource metadata).
- Spring AI 2.0.1 — `org.springframework.ai.mcp.annotation.McpTool`, `McpAnnotations`, `generateOutputSchema` (verified by `javap` against the 2.0.1 jars); MCP server security module for the OAuth recipe.
- `docs/configuration.md` — property tables to extend (step 9).
- `scripts/test-mcp.py` — smoke script to extend (step 9).
