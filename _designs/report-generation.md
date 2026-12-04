# Two-mode data interaction: Insight mode & Report mode

| | |
|---|---|
| **Status** | Implemented ([`docs/reports.md`](../docs/reports.md) is the authoritative operator contract) |
| **Version** | 0.5 |
| **Date** | 2026-10-25 |
| **Roadmap** | Delivered as part of the report-generation feature; the operator contract is [`docs/reports.md`](../docs/reports.md). |
| **Audience** | Implementers of the two interaction paths, streaming execution, storage, download, and Angular UI changes |
| **Supersedes** | v0.1, v0.2, v0.3, and v0.4 of `_designs/report-generation.md`. |
| **Does not supersede** | `SqlGuard` AST verification (only an additive mode profile), the read-only `nabehDataSource`, `CallerScope`, `denyColumns`, conversation memory, the `/api/ask` contract, or [`shared-sql-cache.md`](shared-sql-cache.md). |

### Revision History

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-10-24 | Initial report-only design: full data to in-memory file, S3, synchronous download. |
| 0.2 | 2026-10-25 | Two modes: Insight (bounded conversational) and Report (full-data file export). Two APIs. UI mode toggle. |
| 0.3 | 2026-10-25 | Performance concepts draft: initial streaming DB read and S3 multipart ideas. (Retained contradictory in-memory buffers.) |
| 0.4 | 2026-10-25 | Adversarial hardening: streaming executor, `202` + polling, isolated semaphore, dialect cursors, persistent metadata, S3 multipart, POI cleanup, PDF ceiling, formula defense, UI export. |
| 0.5 | 2026-10-25 | **Code-grounded correction.** Hybrid admission (sync shape/format/DML, async plan + stream); fixed 500,000-row / 128 MiB contract with no silent truncation; CSV + XLSX only (PDF and Data sheet removed); single-node first with optional JDBC restart recovery (multi-pod deferred); reports do not use the SQL cache and `QueryCacheKey` is untouched; tenant-aware metadata and storage keys; corrected memory arithmetic, DDL, read-only enforcement, dialect handling, and API/status contracts. |

### Changes from v0.4 (review outcomes)

| v0.4 problem | v0.5 resolution |
|---|---|
| `202` in 50 ms while Stages 1–4 ran nowhere | Hybrid admission: POST validates shape/format/DML only and enqueues; the worker plans and streams. No LLM or SQL in the request path. |
| `-1 = uncapped` contradicted `SqlGuard`'s `maxRows > 0` clamp | No uncapped mode. A finite cap (`nabeh.report.max-rows`, default 500,000; configurable 1..5,000,000) is enforced by the guard (explicit limits) and the executor (overflow detection). |
| 500k, 5M, 10M, and 50 MB all promised at once | One contract: default 500,000 rows at ~150 B/row, 128 MiB default byte cap, 2M estimated-scan guard. Exceeding a cap fails; it never truncates. The cap is configurable, so the "500k" figures assume default settings. |
| Cluster claims with `metadata.store=memory` and local files | v1 is explicitly single-node. JDBC metadata + startup orphan recovery are supported; multi-pod is future work. |
| Formula escaping on XLSX, unsafe CSV quoting, vulnerable client export | Sanitizer applies to string cells in CSV only; RFC 4180 quoting is library-owned; XLSX never calls `setCellFormula`; the client `CsvExportService` gets the same string-cell sanitizer. |
| Report mode lost the read-only session statement and misdetected MariaDB/H2 | Shared `ReadOnlySession`; explicit dialect matrix (PostgreSQL, MySQL, MariaDB); H2 fails startup when reports are enabled. |
| `QueryCacheKey` change contradicted a frozen sibling design | Reports never read or write the SQL cache; `QueryCacheKey` is unchanged. |
| `ReportMetadata`/`ReportStatus`/DDL did not match the API or each other | Separate API record and internal `ReportRecord`; `DELETED` added; `progressStage` added; valid dialect-switched DDL with `tenant_id`/`updated_at`. |

---

## 1. Summary

Nabeh provides high-assurance Natural Language Text-to-SQL for enterprise data. Today it has one interaction path: ask a question, get a capped `QueryResult` as JSON (max 1,000 rows, 2 MB). There is no distinction between *"give me a quick conversational insight"* and *"export this result set to a file"*.

This design formalizes two explicit modes:

| Mode | Name | Execution Model | Memory Profile | Result Shape | Primary Output |
|---|---|---|---|---|---|
| `insight` | **Insight** | Synchronous / SSE. Capped at `nabeh.query.max-rows` (1,000) and `max-bytes` (2 MB). | Bounded in JVM heap, `O(max-rows)`. | In-memory `QueryResult` (rows + metadata). | Inline answer in chat + sample table. |
| `report` | **Report** | Asynchronous (`202 Accepted` + polling). Capped at `nabeh.report.max-rows` (500,000) and `nabeh.report.max-bytes` (128 MiB). | Bounded heap: `fetch-size × row width + 5 MiB sink buffer (S3) + 100-row POI window`. | Stored file artifact (CSV or XLSX) + metadata. | Durable download (presigned S3 or proxied stream). |

Both modes share the Text-to-SQL intelligence (semantic model, keyword/vector schema linking, chat-model generation, AST validation, `denyColumns` behavior), but diverge at admission, row/byte limits, execution, concurrency, and rendering.

**Report mode is capped, not uncapped.** It is a deliberate, durable export of a result set up to 500,000 rows. If the query produces more, the report **fails** with `ROW_LIMIT_EXCEEDED`; it never silently truncates. The same applies to the byte cap.

```mermaid
flowchart TD
    Q[User Question / Context] --> P[Shared Pipeline Core<br/>Stages 1-4: Interpret • Plan • Generate • Validate]
    P --> V{Mode?}

    V -- Insight --> G_IN[SqlGuard: default LIMIT 100, max 1,000]
    G_IN --> EXP_IN[EXPLAIN: max 100k estimated scan rows]
    EXP_IN --> EX_IN[ReadOnlyQueryExecutor<br/>in-memory rows + 2 MB cap]
    EX_IN --> ST6[Stage 6: ANSWER]
    ST6 --> RES_IN[QueryResult JSON / SSE]

    V -- Report --> G_REP[SqlGuard: no default LIMIT, clamp > 500k]
    G_REP --> EXP_REP[EXPLAIN: max 2M estimated scan rows]
    EXP_REP --> STR_EX[StreamingQueryExecutor<br/>one reader connection]
    STR_EX --> STR_FMT[CSV: true stream<br/>XLSX: SXSSF temp files]
    STR_FMT --> STR_STG[ReportSink: local FileChannel or S3 multipart ≥ 5 MiB]
    STR_STG --> META[ReportRecord: READY + row/byte counts]
    META --> DL[Poll + download]
```

---

## 2. Problem & Architectural Gaps

| Capability | Current State | Gap Addressed in v0.5 |
|---|---|---|
| **Conversational insights** | `/api/ask` returns at most 1,000 rows, but the UI does not say the result is sampled or offer a next step. | Result cards show "showing N of up to 1,000" and a one-click **Export this result set**. |
| **Large exports** | Non-existent. A large query either trips `TooManyRowsException` or materializes millions of `LinkedHashMap`s. | A bounded, streaming export path with explicit row/byte ceilings and a durable artifact. |
| **Safety limits** | Interactive limits (guard limit injection, 100k EXPLAIN ceiling, 5 s statement timeout) are tuned for chat. | Mode-specific guard profile, 2M EXPLAIN ceiling, 300 s statement timeout, 15 min job deadline. |
| **Concurrency** | One semaphore (`nabeh.query.max-concurrent-queries`, default 10) counts whole asks, including LLM time. | A dedicated report executor and admission control; documented reader-pool arithmetic. |
| **Spreadsheet security** | The UI exports the in-memory table to CSV with no formula defense (CWE-1236). | Type-aware string-cell neutralization, correct RFC 4180 quoting, and the same defense in the client sample export. |
| **Restart safety** | Report state does not exist. | Optional JDBC metadata plus startup orphan recovery; multi-pod distribution is explicitly out of scope for v1. |

---

## 3. Goals and Non-goals

### 3.1 Goals

- **FR1 (Two modes):** `insight` (bounded conversational Q&A) and `report` (durable file export up to 500,000 rows).
- **FR2 (Bounded memory):** No row maps, `List<Map>`, or whole-file byte arrays in the report worker. CSV streams end-to-end; XLSX is heap-bounded via `SXSSFWorkbook` temp files (disk, not heap). The report's retained heap stays under 16 MiB for the reference workload.
- **FR3 (Asynchronous lifecycle):** `POST /api/reports` performs no LLM call and no SQL execution; it validates shape/format/DML intent, persists `QUEUED`, enqueues, and returns `202` with a `statusUrl`.
- **FR4 (Isolated execution):** Dedicated report executor (`nabeh.report.max-concurrent-reports`, default 2), bounded queue, per-actor active cap, 300 s statement timeout, 15 min job deadline.
- **FR5 (Security):** Tenant + actor ownership on every read/write/download; no anonymous reports by default; no `storageKey` in any response; path-traversal defense; CSV formula neutralization; sanitized error messages.
- **FR6 (Formats):** Streaming CSV and heap-bounded XLSX only. Both honor the 500,000-row cap. PDF and "Data sheet" are not part of v1.
- **FR7 (Storage SPI):** Pluggable `ReportStorage` with local filesystem and S3 implementations. S3 honors the 5 MiB multipart minimum, aborts on failure, and supports presigned downloads.
- **FR8 (Restart-safe metadata):** In-memory and JDBC repositories. With JDBC, a `QUEUED`/`GENERATING` row is marked `FAILED/WORKER_RESTARTED` when its heartbeat is missing or older than the grace period. A live worker's fresh heartbeat is left alone, so a second server can start while the first is still writing the file.
- **FR9 (Contextual UI):** The chat keeps its context. **Export this result set** posts the exact question and `conversationId`, shows a non-blocking toast, and exposes progress in a Reports drawer.
- **FR10 (No silent truncation):** Hitting the row or byte cap fails the report with a machine-readable code and a user-facing message.

### 3.2 Non-goals

- **NG1:** Replacing or modifying the `/api/ask` contract or its cache behavior.
- **NG2:** Scheduled/cron report delivery, email distribution lists, or subscriptions.
- **NG3:** PDF, "Data sheet", custom PDF templating, charts, or dashboards.
- **NG4:** Storing file contents in a relational BLOB.
- **NG5:** Multi-pod clustering (leases, cross-node cancellation, leader-elected sweeps). See §20.
- **NG6:** Reusing the SQL cache for reports, or changing `QueryCacheKey`.
- **NG7:** New `denyColumns` redaction semantics. Reports inherit the current guard; see §14 and §20.
- **NG8:** Exports beyond 500,000 rows or columnar formats (Parquet/NDJSON). See §20.

---

## 4. Context & Module Responsibilities

```
nabeh/
├── nabeh-api/                     # Pure Java 25 contracts, zero deps
│   └── io.github.nabehhq.nabeh.api/
│       ├── ReportFormat.java      # CSV, XLSX (no PDF, no DATASHEET)
│       ├── ReportRequest.java     # question, format, timezone, conversationId
│       ├── ReportStatus.java      # QUEUED, GENERATING, READY, FAILED, CANCELLED, DELETED
│       ├── ReportStage.java       # QUEUED, PLANNING, VALIDATING, STREAMING, FINALIZING, DONE
│       └── ReportMetadata.java    # public read model; no storageKey
│
├── nabeh-core/                    # Zero-Spring core logic & executors
│   └── io.github.nabehhq.nabeh.core/
│       ├── QueryMode.java         # INSIGHT, REPORT
│       ├── guard/
│       │   ├── GuardLimits.java   # nullable defaultLimit + finite maxRows
│       │   └── SqlGuard.java      # additive validate(sql, GuardLimits)
│       └── executor/
│           ├── StreamingQueryExecutor.java
│           ├── JdbcStreamingQueryExecutor.java
│           ├── RowStream.java
│           ├── RowStreamConsumer.java
│           └── ReadOnlySession.java
│
└── nabeh-spring-boot-starter/     # Spring Boot auto-configuration & web
    └── io.github.nabehhq.nabeh/
        ├── pipeline/
        │   ├── SqlPlanner.java               # Stages 1-4 contract
        │   ├── DefaultSqlPlanner.java        # extracted from DefaultNabehService
        │   └── DefaultNabehService.java      # unchanged /api/ask behavior
        ├── report/
        │   ├── ReportGenerationService.java  # admission, worker, cancel, sweep
        │   ├── ReportQueue.java              # bounded executor + admission slots
        │   ├── render/
        │   │   ├── ReportFormatRenderer.java
        │   │   ├── CsvReportRenderer.java
        │   │   ├── XlsxReportRenderer.java
        │   │   └── SpreadsheetSanitizer.java
        │   ├── storage/
        │   │   ├── ReportStorage.java
        │   │   ├── ReportSink.java
        │   │   ├── LocalReportStorage.java
        │   │   └── S3ReportStorage.java
        │   ├── repository/
        │   │   ├── ReportRecord.java          # internal: includes storageKey, idempotencyKey
        │   │   ├── ReportMetadataRepository.java
        │   │   ├── InMemoryReportMetadataRepository.java
        │   │   └── JdbcReportMetadataRepository.java
        │   └── web/
        │       ├── NabehReportController.java
        │       └── ReportDtos.java            # Jackson DTOs live here, not in nabeh-api
        └── autoconfigure/
            └── NabehReportAutoConfiguration.java
        └── src/main/webapp/                   # Angular 20 + PrimeNG UI
```

`nabeh-api` stays dependency-free. JSON binding for `format` (`"csv"`/`"xlsx"`) and response shaping happen in `ReportDtos`, not through Jackson annotations on API records.

---

## 5. Architectural Decisions & Trade-Offs

| ID | Decision | Rationale | Alternatives Rejected |
|---|---|---|---|
| **D1** | Extract Stages 1–4 into `SqlPlanner`. | Report mode reuses schema linking, generation, and AST checks without the interactive limit or Stage 6. | Calling `NabehService.ask(...)` (forces in-memory rows and an LLM summary over 500k rows). |
| **D2** | `202 Accepted` + polling. | Exports take seconds to minutes; polling survives proxies that drop idle connections. | Synchronous 200/201; WebSockets. |
| **D3** | Separate report executor, not the interactive semaphore. | Prevents long exports from consuming all interactive permits. | One shared semaphore. |
| **D4** | 5 MiB minimum S3 part buffer, preallocated. | S3 rejects non-final parts below 5 MiB. Preallocation avoids a 2× growth spike. | 256 KB chunks (fail); whole-file spool. |
| **D5** | Formula neutralization for **CSV string cells only**. | Excel parses CSV values, so `=`/`+`/`-`/`@`/tab/CR are dangerous there. POI string cells are not formulas. | Escaping every cell (corrupts numbers and XLSX); stripping characters (corrupts data). |
| **D6** | 500,000-row cap; fail on overflow. | One honest contract, testable end to end. | `-1 = uncapped` (impossible with the guard); silent truncation (the problem being fixed). |
| **D7** | 128 MiB default byte cap. | 500k × ~150 B ≈ 75 MB; escaping/UTF-8 overhead fits with headroom. | 50 MiB (cannot hold the promised export). |
| **D8** | Reports do **not** use the SQL cache. | `CachedSql` holds SQL only; cross-mode reuse is unsafe; a report is a one-shot action. Keeps `shared-sql-cache.md` frozen. | Mode-partitioned `QueryCacheKey` (breaks a non-goal, cold-starts the cache). |
| **D9** | CSV + XLSX only. | Both are implementable with bounded memory and clear semantics. | PDF (needs a layout tree; fail-fast on actual rows is impossible); `.datasheet` (no consumer). |
| **D10** | Single-node first; JDBC metadata optional. | The current deployment target is one process. Restart recovery is achievable without distributed leases. | Claiming multi-pod with in-memory metadata. |
| **D11** | Tenant + actor ownership in metadata, queries, and storage keys. | `CallerScope` already carries both; omitting the tenant creates a cross-tenant leak. | Actor-only rows. |
| **D12** | Hybrid admission: synchronous shape/format/DML, asynchronous plan + stream. | Rejects bad and mutative questions immediately without paying LLM latency in POST. | Planning in POST (violates the latency goal); validating only asynchronously (late, confusing failures). |
| **D13** | XLSX is disk-spooled, not end-to-end streamed to S3. | `SXSSFWorkbook` writes row XML to temp files and zips at the end; pretending otherwise hides disk usage. | A custom zip writer (out of scope). |

---

## 6. Capacity Model

### 6.1 Contract

| Limit | Default | Enforced by | On breach |
|---|---|---|---|
| Rows | 500,000 | `SqlGuard` clamps explicit `LIMIT`; executor `setMaxRows(maxRows + 1)`; row counter | `FAILED / ROW_LIMIT_EXCEEDED`; sink aborted; no file |
| Bytes | 128 MiB | `ReportSink` counts every write | `FAILED / BYTE_LIMIT_EXCEEDED`; multipart aborted; no file |
| Statement time | 300 s | `Statement.setQueryTimeout` (per driver semantics) | `FAILED / TIMEOUT` where the driver honors it |
| Whole job | 15 min | Deadline checked by `RowStream` and the sink | `FAILED / TIMEOUT`; sink aborted |
| Estimated scan | 2,000,000 | `ExplainPlanAnalyzer` | `QUERY_REJECTED` (message states the estimate) |

`ExplainAnalysis.estimatedRows` from `EXPLAIN` is an **estimated scan**, not a promise about result rows. The API exposes it as `estimatedScanRows` for diagnostics; the UI must not present it as an exact row count.

An explicit `LIMIT n` with `n <= max-rows` is honored as the caller's own limit; the system does not try to detect rows beyond it. Overflow detection applies to queries without an explicit limit (or with a limit that was clamped).

### 6.2 Memory arithmetic

At any instant, the report worker holds:

```
Memory ≈ fetchSize × maxRowWidth      (JDBC fetch buffer)
       + 5 MiB                        (preallocated S3 part buffer)
       + 100 × maxRowWidth            (SXSSF window, XLSX only)
       + zip/IO buffers (~256 KiB)
```

With `fetch-size=1000`:

- 150 B rows: 0.15 MB + 5 MB + 0.015 MB ≈ 5.2 MB.
- 4 KB rows: 4 MB + 5 MB + 0.4 MB ≈ 9.4 MB.

The reference acceptance workload (500k × 150 B) stays well under the 16 MiB budget. The bound is **data-width dependent**; a 4 KB row test is part of the suite. There is no claim of "6 MB regardless of data".

### 6.3 Format-specific streaming reality

- **CSV** is true end-to-end streaming: `ResultSet → renderer → sink → S3 multipart / local FileChannel`.
- **XLSX** is heap-bounded but not network-streamed: POI writes row XML to `java.io.tmpdir` through a 100-row window, then the workbook zip is written to the sink at the end. Expect roughly 1–3× the output size in temp disk for large exports. Size the container's `java.io.tmpdir` (or an `emptyDir`) accordingly; `setCompressTempFiles(true)` reduces disk at the cost of CPU.

### 6.4 Connections

A report holds **one reader connection** for the duration of the cursor, including the final XLSX zip write. The report executor runs at most `max-concurrent-reports` jobs, so the worst case is that many reader connections held for the job duration.

Guidance, not a hard failure: keep

```
nabeh.datasource.maximum-pool-size ≥ nabeh.report.max-concurrent-reports + 4
```

so up to four interactive asks can still acquire a connection. With the defaults (report 2, pool 4) there are two spare connections; the application logs a startup WARN when the margin is thinner than four. The interactive semaphore (`max-concurrent-queries=10`) limits *asks*, not connections, and is not a pool reservation.

`setQueryTimeout` is not a wall-clock bound on a PostgreSQL portal: it applies per fetch. The job deadline (§8) is the real bound.

---

## 7. Pipeline Decoupling

### 7.1 `SqlPlanner`

```java
public interface SqlPlanner {
    /**
     * Stages 0-4 for INSIGHT: cache lookup, DML guard, interpret, link, generate,
     * validate/repair, EXPLAIN. For REPORT: no cache lookup; DML guard is normally
     * already done at admission, but is repeated as defense in depth.
     */
    PlannedSql plan(
        AskRequest request,
        CallerScope scope,
        QueryMode mode,
        @Nullable PlanFeedback feedback,
        Consumer<StageEvent> events,
        QueryCancellation cancellation
    );
}

public record PlanFeedback(String previousSql, String databaseError) {}

public record PlannedSql(
    String sql,
    String question,
    @Nullable String detectedLanguage,
    List<String> warnings,
    long estimatedScanRows,
    Map<Stage, Long> stageTimings,
    boolean cached,
    @Nullable String cacheKey,
    @Nullable String cachePartition
) {}
```

`DefaultSqlPlanner` injects the `SqlGuard`, `ExplainPlanAnalyzer`, `ChatClient`, `SchemaLinker`, and the reader `DataSource` it needs for `EXPLAIN`. The `plan` signature does not take a `DataSource`; the EXPLAIN connection is an implementation detail.

### 7.2 Stage ownership

| Stage | Insight | Report |
|---|---|---|
| 0 cache | planner reads; service writes after a successful answer | skipped |
| 0.5 DML intent | planner | admission (controller); planner repeats |
| 1 interpret (incl. conversation history) | planner | planner (loads history from `conversationId`) |
| 2 schema link | planner | planner |
| 3 generate | planner | planner |
| 4 validate + EXPLAIN + repair | planner | planner (2M scan ceiling) |
| 5 execute | `ReadOnlyQueryExecutor` (in-memory) | `StreamingQueryExecutor` |
| 6 answer | `synthesizeAnswer` | skipped |
| cache put | service, after answer | never |
| conversation turn | service, after answer | never (the chat turn already exists) |

Skipping Stage 6 does not remove the cache put or the conversation-turn write by accident: both are explicit service steps in v0.5, outside the answer stage.

### 7.3 Repair policy

- **EXPLAIN syntax/schema errors** are repaired inside `plan()` (it has the selection and prompt).
- **A pre-stream execution error** (SQLState `42` from `executeQuery()`, before any row is consumed) may trigger **one** re-plan with `PlanFeedback(previousSql, dbError)`. The report worker does this before opening the sink; the insight service does it during Stage 5.
- If the CAS to `READY` loses to `CANCELLED`/`DELETED` during commit, the worker deletes the just-committed object; a failed delete leaves an orphaned object under a non-READY terminal status, which the TTL sweep backstops.
- **An error after the first row has been rendered** fails the report. There is no mid-stream re-plan: the file would contain a mix of two queries.

This is deliberately different from v0.4, which implied the full Stage 5 repair loop survived the planner extraction.

### 7.4 `SqlGuard` mode profile

`SqlGuard` keeps its existing constructor and `validate(String)` for all current callers and tests. Add:

```java
public record GuardLimits(@Nullable Integer defaultLimit, int maxRows) {}

public SqlGuardResult validate(String sql, GuardLimits limits)
```

- **Insight:** `new GuardLimits(100, 1000)` — unchanged behavior.
- **Report:** `new GuardLimits(null, 500_000)` — `null` means **do not inject** a default `LIMIT`; an explicit `LIMIT` above 500,000 is clamped to 500,000.
- Not injecting is what lets the executor detect overflow: `setMaxRows(500_001)`, and the row counter throws when it sees row 500,001.
- `enforceLimit` still only rewrites `PlainSelect`. For a `UNION`, `Statement.setMaxRows` and the row counter are the hard bound. Document this; do not claim the guard injects into set operations.

The `SqlGuard` bean remains a singleton. The mode profile is passed per validation; no second bean and no `@Qualifier` surgery.

---

## 8. Asynchronous Lifecycle & Admission

### 8.1 Request path (no LLM, no SQL)

`POST /api/reports` does exactly this:

1. Resolve `CallerScope`. If the caller is `CallerScope.ANONYMOUS` and `nabeh.report.allow-anonymous=false` (default), return `403`.
2. Validate the question (non-blank, length ≤ `max-question-length`), the timezone (`ZoneId.of`), and the format (known + available).
3. Run the cheap `DmlIntentGuard`. A mutative question returns `400 MUTATIVE_INTENT`, matching `/api/ask`.
4. Check `countActive(tenant, actor) < max-active-per-actor`; otherwise `429 TOO_MANY_ACTIVE_REPORTS`.
5. Acquire an admission slot (semaphore sized `max-concurrent-reports + queue-capacity`); otherwise `429 QUEUE_FULL`.
6. Insert a `QUEUED` row (idempotency key honored).
7. Submit to the report executor.
8. Return `202` with `{reportId, status:"QUEUED", statusUrl, createdAt}`.

If any step after acquiring the slot fails, release it. If step 7 throws (`RejectedExecutionException`, executor shutdown), mark the row `FAILED/QUEUE_UNAVAILABLE` and return `503` with `Retry-After`. The row remains for audit.

### 8.2 Worker

```mermaid
stateDiagram-v2
    [*] --> QUEUED
    QUEUED --> GENERATING: CAS claim
    QUEUED --> CANCELLED: cancel
    QUEUED --> DELETED: delete
    GENERATING --> READY: sink.committed
    GENERATING --> FAILED: error / cap / timeout
    GENERATING --> CANCELLED: cancel
    GENERATING --> DELETED: delete
    READY --> DELETED: delete
    FAILED --> DELETED: delete
    CANCELLED --> DELETED: delete
    DELETED --> [*]: TTL purge
```

1. CAS `QUEUED → GENERATING`; if the CAS loses (cancelled/deleted), release and return.
2. `plan(..., QueryMode.REPORT, ...)`. Persist `progressStage=PLANNING`, then `VALIDATING`.
3. Open the sink; `progressStage=STREAMING`.
4. Stream rows through the renderer. Update `rowCount`/`byteSize` at most every 2 seconds (not per row).
5. `progressStage=FINALIZING`; commit the sink; then CAS `GENERATING → READY` with counts and `DONE`. If the CAS loses because the job was cancelled or deleted during the commit, delete the just-committed object and do not overwrite the terminal status.
6. Any failure: abort the sink, CAS to `FAILED` with an error code, log the full exception with the report id.

Every transition is a compare-and-set (`UPDATE ... WHERE status = expected`). A cancelled or deleted job cannot be resurrected by a late worker.

### 8.3 Cancellation

- `POST /api/reports/{id}/cancel` CASes `QUEUED|GENERATING → CANCELLED`, calls `QueryCancellation.cancel()` on the registered token, and returns `204`. It does not wait for the worker.
- The worker checks cancellation between chunks; the JDBC `Statement` is cancelled via `JdbcQueryCancellation`.
- The sink is aborted by the worker's `finally`; any partial local file is deleted, and any multipart upload is aborted.
- `POST /api/reports/{id}/cancel` on a `READY` report is idempotent (`204`); it does not delete the stored file (use `DELETE` for that).

### 8.4 Delete

- `DELETE /api/reports/{id}` deletes the stored object first; on success, CASes any non-`DELETED` state to `DELETED` and returns `204`. If object deletion fails, return `500` and leave the status unchanged so the caller can retry; the TTL sweep will retry. Cancels an active job first.
- `GET`/`download` on a deleted report returns `404`.

### 8.5 Queue and admission

- `ThreadPoolTaskExecutor`: core = max = `max-concurrent-reports`, queue capacity = `queue-capacity`, `AbortPolicy`.
- A semaphore of `max-concurrent-reports + queue-capacity` provides the clean `429` before a row is written; it is released in the worker's `finally`.
- Per-actor active cap: `QUEUED + GENERATING` rows for that tenant/actor.
- This bounds both memory and the number of `QUEUED` rows; there is no unbounded `CompletableFuture` pile.

### 8.6 Restart recovery and TTL

- **Startup and every heartbeat:** this process refreshes `heartbeat_at` on the in-progress rows it owns (`nabeh.report.heartbeat`, default 15s). A `QUEUED` or `GENERATING` row whose heartbeat is missing or older than `nabeh.report.heartbeat-grace` (default 60s) is claimed by compare-and-set: `worker_id` becomes the claiming process, `status` returns to `QUEUED`, the partial object is deleted, and `worker(reportId)` runs the export again from the first row. `attempts` increments on each claim. After `nabeh.report.recovery-attempts` (default 3) the same sweep marks the row `FAILED/WORKER_RESTARTED`. A fresh heartbeat is left alone, so one server starting does not take a file another server is still writing. The file store must be shared (S3) when more than one server runs.
- **TTL sweep:** a feature-owned `ScheduledExecutorService` (started only when reports are enabled, shut down with the context) finds rows with `expires_at <= now`, deletes the stored object, then purges the row. `DELETED` rows are purged the same way.
- S3 lifecycle rules are still recommended: abort incomplete multipart uploads after 1 day and expire the `reports/` prefix after `ttl + 1 day`, as a backstop for process death.

---

## 9. Streaming Execution

### 9.1 Dialect matrix

| Database | Cursor strategy | Notes |
|---|---|---|
| PostgreSQL | `autoCommit=false`, `setFetchSize(n)`, forward-only/read-only | Server-side cursor; commit at the end; rollback on failure. |
| MySQL | `setFetchSize(Integer.MIN_VALUE)` | Row-by-row streaming; the connection is dedicated to the statement while it runs. |
| MariaDB | `setFetchSize(Integer.MIN_VALUE)` | MariaDB Connector/J row-by-row mode. If the deployed driver version does not honor it, fall back to a server-side cursor with a positive fetch size and pin the minimum driver version in the integration test. |
| H2 | **Rejected** | No server-side cursor; `setFetchSize` is a no-op. If `nabeh.report.enabled=true` and the dialect is H2, fail startup with an actionable message. |

Every statement gets `setMaxRows(maxRows + 1)` so a driver that ignores fetch size still cannot return the world.

### 9.2 Read-only enforcement

`ReadOnlyQueryExecutor` already issues an explicit session statement (`SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY`, falling back to `SET SESSION TRANSACTION READ ONLY`) and performs a startup privilege probe. For PostgreSQL the streaming executor holds an open read transaction (`autoCommit=false`) for the job duration; this blocks VACUUM and can exceed `idle_in_transaction_session_timeout`. Operators should raise that timeout for the report pool or accept that very long exports may be killed server-side. The streaming executor must not be weaker:

- Extract the session statement into `ReadOnlySession.enforce(Connection)`, used by both executors.
- Rely on the existing startup privilege probe; do **not** run the create/drop probe per report.
- Hikari's `readOnly(true)` remains the pool-level default, but is not the only defense.

### 9.3 Shape

```java
public interface StreamingQueryExecutor {
    void stream(
        DataSource dataSource,
        String sql,
        StreamLimits limits,          // fetchSize, maxRows, statementTimeout, deadline
        RowStreamConsumer consumer,   // throws SQLException, IOException
        QueryCancellation cancellation
    ) throws SQLException, IOException;
}
```

```java
try (Connection conn = dataSource.getConnection()) {
    ReadOnlySession.enforce(conn);
    Dialect dialect = Dialect.of(conn);        // PG | MYSQL | MARIADB; H2 throws
    boolean pg = dialect == Dialect.POSTGRESQL;
    if (pg) conn.setAutoCommit(false);

    try (PreparedStatement stmt = conn.prepareStatement(
            sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
        stmt.setQueryTimeout((int) limits.statementTimeout().toSeconds());
        stmt.setMaxRows(limits.maxRows() + 1);
        if (dialect == Dialect.POSTGRESQL) {
            stmt.setFetchSize(limits.fetchSize());
        } else {
            stmt.setFetchSize(Integer.MIN_VALUE);
        }
        if (cancellation instanceof JdbcQueryCancellation jqc) jqc.bind(stmt);

        try (ResultSet rs = stmt.executeQuery()) {
            consumer.accept(new JdbcRowStream(rs, limits, cancellation));
        } finally {
            if (cancellation instanceof JdbcQueryCancellation jqc) jqc.unbind();
        }
        if (pg) conn.commit();
    } catch (SQLException | IOException | RuntimeException e) {
        if (pg) { try { conn.rollback(); } catch (SQLException ignored) {} }
        throw e;
    } finally {
        if (pg) { try { conn.setAutoCommit(true); } catch (SQLException ignored) {} }
    }
}
```

`JdbcRowStream.next()` checks the wall-clock deadline and the cancellation flag, and throws `ReportRowLimitExceededException` when the row after `maxRows` is seen. `getObject(i)` is read column-by-column; no `Map` is created.

### 9.4 Timeout and cancellation caveats

- `setQueryTimeout` is a statement timeout, not a total job budget. The 15-minute deadline is checked by the row loop and the sink.
- `Statement.cancel()` is supported by all three drivers but can leave a connection in a driver-specific state. On cancellation the executor rolls back and returns the connection to the pool; Hikari validates or evicts it on return.
- MySQL/MariaDB row-by-row streaming holds the connection for the whole statement; a very slow sink increases server-side connection time, not client memory.

---

## 10. Renderers

### 10.1 `ReportFormatRenderer`

```java
public interface ReportFormatRenderer {
    ReportFormat format();
    String contentType();
    String extension();
    void render(RowStream rows, ReportSink sink, RenderOptions options)
        throws SQLException, IOException;
}
```

`RenderOptions` carries the request timezone, the row cap (for progress), and the column metadata. `ReportSink` enforces the byte cap; the executor enforces the row cap. CSV content type: `text/csv; charset=utf-8`. XLSX content type: `application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`.

### 10.2 CSV

- UTF-8 with a BOM (the current client exporter already emits one; the server must not regress Arabic data).
- CRLF line endings; RFC 4180 quoting: quote fields containing `"`, `,`, `\r`, or `\n`; double embedded quotes.
- Header row uses the same quoting/sanitization as data.
- **Type-aware sanitization:** only values that are actually strings are sanitized. `=`, `+`, `-`, `@`, `\t`, `\r` as the first character → prefix `'`. A numeric `-42` is written as `-42`, not `'-42`. A string column whose value is `"-42"` is sanitized (it is a string, and Excel may parse it).
- Nulls are empty fields (no quotes).
- Binary values are Base64-encoded with a stable prefix (`base64:`), not written raw.
- Flush every 64 KiB; the sink provides backpressure to the cursor.
- The sanitizer runs **before** quoting; it never wraps the field in quotes itself.

### 10.3 XLSX

- `SXSSFWorkbook(100)` with `setCompressTempFiles(true)`; `dispose()` in a mandatory `finally`.
- Header row styled (bold, frozen pane); column width capped (e.g., 60 characters) so one wide column does not destroy the sheet.
- String cells use `setCellValue(String)`. **`setCellFormula` is never called.** Therefore XLSX needs no `'` prefix; prefixing would corrupt data.
- Numeric, boolean, and temporal cells use native POI types. Temporal values are rendered in the request timezone (default UTC) for both formats.
- The 500,000-row cap is well below Excel's 1,048,576-row limit; the Excel limit remains a backstop, not the product cap.
- Temp files live in `java.io.tmpdir`; document the disk requirement. A killed JVM can leave `poifiles` behind; the TTL/ops story covers it (there is no way to guarantee cleanup after `SIGKILL`).

### 10.4 Removed formats

PDF and `DATASHEET` are removed from `ReportFormat`, the UI, the config, and the tests. PDF requires a layout tree (contradicting bounded streaming), cannot fail fast on *actual* rows, and the library choice raised a licensing question (iText is AGPL). It is future work, not v1.

---

## 11. Storage

### 11.1 SPI

A plain `OutputStream` cannot express "abort" versus "complete", and `delete(key)` cannot abort an in-flight multipart upload. Use a sink:

```java
public interface ReportSink extends Closeable {
    OutputStream out();
    long bytesWritten();
    void commit() throws IOException;   // success path only
    @Override void close() throws IOException; // aborts unless commit() succeeded
}

public interface ReportStorage {
    ReportSink openSink(String key, String contentType, long maxBytes) throws IOException;
    InputStream openStream(String key) throws IOException;
    void delete(String key) throws IOException;
    Optional<String> presignedGetUrl(String key, Duration ttl, String filename);
    boolean supportsPresignedUrls();
}
```

The service uses try-with-resources and calls `commit()` only after the renderer returns. Any exception closes the sink without a commit, which aborts.

### 11.2 Local filesystem

- Root: `Path.of(localPath).toAbsolutePath().normalize()`.
- Key regex: `^[A-Za-z0-9/_-]+\.(csv|xlsx)$`. Resolve the final path and require `resolved.startsWith(root)`; otherwise `SecurityException`.
- Write to `<key>.part`; `commit()` performs an atomic move; `close()` without commit deletes the part file.
- Local storage is single-node only. It does not survive pod rescheduling and is not a cluster story.

### 11.3 S3

- Optional dependency: `software.amazon.awssdk:s3` + `url-connection-client`. If `storage.type=s3` and the SDK is absent, fail startup.
- Region: `nabeh.report.s3.region` (fall back to `AWS_REGION`). Credentials: the AWS default provider chain; no custom key properties.
- Optional `endpoint` and `path-style-access` for LocalStack/MinIO.
- SSE: `AES256` by default (`nabeh.report.s3.sse`), `none` to disable.
- `S3ReportSink` preallocates exactly 5 MiB (5,242,880 bytes). If the stream ends below 5 MiB, a single `PutObject`; otherwise initiate multipart, upload full parts, upload the remainder as the final part, and complete. `close()` without commit calls `AbortMultipartUpload`.
- Prefix `reports/` by default. Key: `reports/<sha256(tenant|actor)>/<reportId>.<ext>`. Raw actor ids never appear in object keys.
- Presigned downloads: 5-minute TTL, `response-content-disposition=attachment; filename="report-<id>.<ext>"` (filename sanitized), `response-content-type` set from the format.
- Recommended bucket lifecycle: abort incomplete multipart uploads after 1 day; expire the prefix after `ttl + 1 day`.

### 11.4 Byte accounting

`ReportSink` tracks bytes and throws `ReportByteLimitExceededException` when a write would cross `maxBytes`, before buffering that chunk. For XLSX, the count is of the compressed zip, which POI writes only at finalization; the byte cap therefore cannot fire until the zip is written (the row cap is the primary bound, and the byte cap is a secondary storage guard that applies late for XLSX). Do not claim the two are equivalent.

---

## 12. Persistence

### 12.1 Writable DataSource

Metadata must never be written to `nabehDataSource` (read-only, `HikariConfig.setReadOnly(true)`). Resolve the writable target using the existing `NabehPersistenceDataSources` order:

1. a host bean named `nabehPersistenceDataSource`;
2. `nabeh.persistence.jdbc.url`;
3. the host's `@Primary` DataSource, if unambiguous.

`metadata.store=auto` selects `jdbc` when one of those exists, otherwise `memory`. `memory` is the development default and loses history on restart; it is not cluster-safe. `jdbc` with the primary DataSource is supported for single-node restart recovery.

### 12.2 Store selection

| Value | Behavior |
|---|---|
| `auto` | `jdbc` if a writable persistence DataSource is resolvable, else `memory`. |
| `memory` | In-process map; startup recovery cannot see prior jobs. |
| `jdbc` | Shared table on the writable DataSource; startup recovery works. |

`redis` is not part of v1.

### 12.3 Schema (PostgreSQL form)

```sql
CREATE TABLE IF NOT EXISTS nabeh_reports (
    report_id       VARCHAR(64) PRIMARY KEY,
    tenant_id       VARCHAR(64) NOT NULL DEFAULT '',
    actor_id        VARCHAR(255) NOT NULL,
    idempotency_key VARCHAR(128),
    question        TEXT NOT NULL,
    format          VARCHAR(16) NOT NULL,
    storage_key     VARCHAR(512) NOT NULL DEFAULT '',
    status          VARCHAR(16) NOT NULL,
    progress_stage  VARCHAR(24) NOT NULL,
    row_count       BIGINT NOT NULL DEFAULT 0,
    byte_size       BIGINT NOT NULL DEFAULT 0,
    error_code      VARCHAR(32),
    error_message   TEXT,
    created_at      TIMESTAMP NOT NULL,
    updated_at      TIMESTAMP NOT NULL,
    expires_at      TIMESTAMP NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_nabeh_reports_owner
    ON nabeh_reports (tenant_id, actor_id, created_at);
CREATE INDEX IF NOT EXISTS idx_nabeh_reports_status
    ON nabeh_reports (status, updated_at);
CREATE INDEX IF NOT EXISTS idx_nabeh_reports_expiry
    ON nabeh_reports (expires_at);
CREATE UNIQUE INDEX IF NOT EXISTS uq_nabeh_reports_idem
    ON nabeh_reports (tenant_id, actor_id, idempotency_key);
```

MySQL/MariaDB use the same columns with `TIMESTAMP` (no time zone), inline `KEY` declarations (MySQL does not support `CREATE INDEX IF NOT EXISTS` on all supported versions), and `TEXT` for `question`/`error_message`. Follow the dialect switch already used by `JdbcNabehConversationMemory`.

H2 supports the same DDL for metadata-repository tests; report **execution** on H2 is still rejected (no streaming cursor).

`TIMESTAMP` stores UTC instants; the repository converts with `Instant`/`Timestamp` explicitly. `CallerScope.tenantId()` is nullable; normalize `null` to the empty string at the repository boundary so `WHERE tenant_id = ?` is uniform. There is no `nabeh_report_settings` table in v1 (no API, no UI, no decision justified it).

Schema initialization is programmatic (`CREATE TABLE IF NOT EXISTS`) behind `nabeh.report.metadata.initialize-schema=true`. The starter does not force Liquibase or Flyway on the host; a host that uses Liquibase can set the flag to `false` and own the changelog. (`nabeh-demo` already has Liquibase, but the library must not assume it.)

### 12.4 Repository

```java
public interface ReportMetadataRepository {
    void save(ReportRecord record);
    Optional<ReportRecord> findOwned(String tenantId, String actorId, String reportId);
    Optional<ReportRecord> findByIdempotencyKey(String tenantId, String actorId, String key);
    boolean transition(String reportId, ReportStatus from, ReportStatus to,
                       @Nullable String errorCode, @Nullable String errorMessage);
    void updateProgress(String reportId, ReportStage stage, long rowCount, long byteSize,
                        long estimatedScanRows);
    List<ReportRecord> listOwned(String tenantId, String actorId, int limit, @Nullable String cursor);
    int countActive(String tenantId, String actorId);
    int failOrphans(Instant now, Duration grace);
    int heartbeat(String workerId, Instant now);
    List<ReportRecord> findExpired(Instant now);
    void purge(String reportId);
}
```

```java
public record ReportMetadata(
    String reportId,
    @Nullable String tenantId,
    String actorId,
    String question,
    ReportFormat format,
    ReportStatus status,
    ReportStage stage,
    long rowCount,
    long byteSize,
    long estimatedScanRows,   // 0 = unknown
    Instant createdAt,
    Instant updatedAt,
    Instant expiresAt,
    @Nullable String errorCode,
    @Nullable String errorMessage
) {}

record ReportRecord(ReportMetadata metadata,
                    String storageKey,
                    @Nullable String idempotencyKey) {}
```

`ReportRecord` is internal and wraps `ReportMetadata` with `storageKey` and `idempotencyKey`. `ReportMetadata` (API) never exposes `storageKey`. The web DTO may omit `tenantId`/`actorId`; the record keeps them for ownership checks and debugging. `transition` sets `updated_at=now`; `updateProgress` only applies while the status is `GENERATING`, so a cancelled job cannot be revived by a late progress write.

### 12.5 Recovery and sweeps

- **Lease:** each admitted row stores `worker_id` (a random id for this process), `heartbeat_at` (set at insert, then refreshed for every in-progress row of that worker), and `attempts` (0 on the first admit). The refresh interval is `nabeh.report.heartbeat`, default 15s. `recoverStale` runs at startup and on that same interval. It claims a `QUEUED` or `GENERATING` row only when `heartbeat_at` is null or at least `nabeh.report.heartbeat-grace` old (default 60s, four missed beats). The claim sets this process as the worker, resets the row to `QUEUED`, increments `attempts`, deletes the partial object, and submits `worker(reportId)`. The saved SQL is replayed; a question report is planned again. The report id does not change. A fresh heartbeat is left alone. When `attempts` has already reached `nabeh.report.recovery-attempts` (default 3), the sweep marks the row `FAILED/WORKER_RESTARTED` instead of claiming it. Startup still requires `startup-fail-orphans=true` while the schedule ticker is on, so a quiet row cannot block overlap forever: it is either running again or failed.
- **TTL:** every hour (and on startup), `findExpired(now)` → delete the object → `purge`. `DELETED` rows are purged on the next sweep.
- **No leader election, no cross-node cancel.** The lease is the multi-server claim. Cancelling a job still runs on the process that owns the JDBC statement.

---

## 13. REST API

All paths are under `${nabeh.web.path}` (default `/nabeh`). Endpoints exist only when `nabeh.report.enabled=true`.

### 13.1 Capabilities

`GET /api/reports/capabilities`

```json
{
  "enabled": true,
  "formats": ["csv", "xlsx"],
  "maxRows": 500000,
  "maxBytes": 134217728,
  "anonymousAllowed": false
}
```

The UI uses this to hide the export menu. `formats` reflects what is actually available on the classpath (XLSX requires POI).

### 13.2 Generate

`POST /api/reports`

```json
{
  "question": "Show all customer orders shipped to Germany in 2025",
  "format": "csv",
  "conversationId": "sess-48291",
  "timezone": "UTC"
}
```

`202 Accepted`:

```json
{
  "reportId": "rep-7f8a1c92-3e4b",
  "status": "QUEUED",
  "statusUrl": "/nabeh/api/reports/rep-7f8a1c92-3e4b",
  "createdAt": "2026-10-25T12:00:00Z"
}
```

Optional `Idempotency-Key` header (≤128 characters): a second POST with the same key for the same tenant/actor returns the existing report's current status response (`202` while active, `200` when terminal) instead of starting a duplicate job. Concurrent POSTs with the same key: one wins the `QUEUED` insert; the loser receives the same `202`/`200` status response for the existing report (the unique index makes the race safe; a `NULL` or blank key is treated as no key and never dedupes).

Errors: `400 INVALID_QUESTION | UNSUPPORTED_FORMAT | MUTATIVE_INTENT`; `401`; `403 REPORTS_REQUIRE_AUTH`; `429 TOO_MANY_ACTIVE_REPORTS | QUEUE_FULL`; `503 QUEUE_UNAVAILABLE`.

Persisted `errorCode` values (column `error_code`): `QUERY_REJECTED`, `QUERY_FAILED`, `ROW_LIMIT_EXCEEDED`, `BYTE_LIMIT_EXCEEDED`, `TIMEOUT`, `STORAGE_ERROR`, `WORKER_RESTARTED`, `QUEUE_UNAVAILABLE`, `INTERNAL`. Admission errors (`INVALID_QUESTION`, `UNSUPPORTED_FORMAT`, `MUTATIVE_INTENT`, `REPORTS_REQUIRE_AUTH`, `TOO_MANY_ACTIVE_REPORTS`, `QUEUE_FULL`) are HTTP responses and do not create a row. `CANCELLED` and `DELETED` are statuses, not error codes.

### 13.3 Poll

`GET /api/reports/{reportId}`

```json
{
  "reportId": "rep-7f8a1c92-3e4b",
  "format": "csv",
  "status": "GENERATING",
  "progressStage": "STREAMING",
  "rowCount": 42000,
  "byteSize": 2840192,
  "estimatedScanRows": 158204,
  "createdAt": "2026-10-25T12:00:00Z",
  "updatedAt": "2026-10-25T12:00:07Z",
  "expiresAt": "2026-11-01T12:00:00Z"
}
```

When ready, add `"status":"READY"`, `"progressStage":"DONE"`, and `"downloadUrl":"/nabeh/api/reports/{id}/download"`. For XLSX, `byteSize` stays 0 until `FINALIZING` (POI writes the zip at the end).

On `FAILED`, include `errorCode` and a sanitized `errorMessage`; on `CANCELLED`, no error code.

Cross-tenant or cross-actor access returns `404`, not `403`, to avoid leaking existence. `DELETED` rows and TTL-purged rows also return `404`.

### 13.4 Download

`GET /api/reports/{reportId}/download`

- `READY` + presigned enabled: `302 Found` with a presigned S3 `Location`.
- `READY` + local/proxy: `200 OK`, `Content-Type` from the format, `Content-Length` from metadata, `Content-Disposition: attachment; filename="report-<id>.<ext>"`.
- `QUEUED`/`GENERATING`: `409 REPORT_NOT_READY`.
- `FAILED`/`CANCELLED`/`DELETED`: `404`.

### 13.5 Cancel, delete, list

- `POST /api/reports/{id}/cancel` → `204`; idempotent; terminal reports are a no-op.
- `DELETE /api/reports/{id}` → `204`; idempotent; deletes the object; a storage failure returns `500` and leaves the previous status.
- `GET /api/reports?limit=20&cursor=<opaque>` → `{ "items": [...], "nextCursor": "..." }`. The cursor encodes `created_at|report_id` so equal timestamps paginate deterministically. Order is `created_at DESC, report_id DESC`. `limit` is capped at 100. `DELETED` rows are excluded.

### 13.6 DTO boundaries

API records (`ReportRequest`, `ReportMetadata`) carry no Jackson annotations. `ReportDtos` in the starter maps:

- `format` string ↔ `ReportFormat.id` (`csv`, `xlsx`), so the response is `"format":"xlsx"`, never `"XLSX"`.
- derived `statusUrl`/`downloadUrl`.
- `progressStage` as a string.
- `estimatedScanRows` naming (not "estimated result rows").

---

## 14. Security & Privacy

| Threat | Control |
|---|---|
| **Cross-tenant / cross-actor IDOR** | Every owner-facing query filters `tenant_id` + `actor_id`; every download authorizes ownership before redirecting; cross-owner access returns `404`. Storage keys hash `tenant|actor`. |
| **Anonymous reports** | `allow-anonymous=false` by default; an `ANONYMOUS` caller gets `403`. There is no new session-cookie mechanism in this design. A host that wants anonymous reports must supply a `NabehCallerResolver` that returns a unique actor (documented hook). |
| **Path traversal** | `reportId` matches `^[A-Za-z0-9_-]{1,64}$`; storage keys match `^[A-Za-z0-9/_-]+\.(csv|xlsx)$`; the resolved local path must start with the configured root. The actor id is **not** used as a path segment; it is hashed. |
| **CSV formula injection (CWE-1236)** | String cells starting with `=`, `+`, `-`, `@`, tab, or CR are prefixed with `'`. Numeric/boolean/temporal cells are written raw. Headers are sanitized too. Quoting is RFC 4180 and happens after sanitization. |
| **XLSX formula injection** | String cells use `setCellValue(String)`; `setCellFormula` is never called. No `'` prefix, no data corruption. |
| **Client sample export** | `CsvExportService` gets the same string-cell sanitizer (numbers are not prefixed); it keeps the UTF-8 BOM. |
| **Presigned URL misuse** | 302 only after an ownership check; 5-minute TTL; `response-content-disposition=attachment` with a sanitized filename and an explicit content type. The app never returns `storageKey`. |
| **Error leakage** | `errorMessage` is a fixed, user-facing message. SQL text, table names, connection strings, and stack traces stay in the server log keyed by `reportId`. |
| **Rate abuse** | Per-actor active cap, bounded queue (`429`), report executor size. No per-actor hourly quota in v1 (see §20). |
| **`denyColumns`** | Reports inherit the current guard: `SELECT *`/`table.*` is rejected for tables that define denied columns; explicit column references are not rewritten, so an explicit `SELECT <denied_col>` is not blocked. v1 adds **no** redaction. Do not claim otherwise; see §20 for the follow-up. |
| **CSRF** | Reports use the host's existing authentication. No new cookie is introduced; if the host authenticates with cookies, its CSRF policy applies to these endpoints. |
| **SQL injection** | Unchanged: every report SQL passes `SqlGuard` (mode profile) before execution. |

---

## 15. Configuration Reference

| Property | Default | Meaning / validation |
|---|---|---|
| `nabeh.report.enabled` | `false` | Master toggle for endpoints, executor, sweep, and UI capabilities. |
| `nabeh.report.max-rows` | `500000` | 1..5,000,000. No `-1`. |
| `nabeh.report.max-bytes` | `134217728` (128 MiB) | ≥ 5,242,880; ≤ 2 GiB. |
| `nabeh.report.statement-timeout` | `300s` | 1s..1h; passed to `setQueryTimeout`. |
| `nabeh.report.job-timeout` | `15m` | Must exceed `statement-timeout`; enforced by the row loop/sink. |
| `nabeh.report.fetch-size` | `1000` | 100..10,000. PostgreSQL only; MySQL/MariaDB use `Integer.MIN_VALUE`. |
| `nabeh.report.max-concurrent-reports` | `2` | 1..64; report executor size. |
| `nabeh.report.queue-capacity` | `50` | 0..10,000; admission slots beyond the running workers. |
| `nabeh.report.max-active-per-actor` | `3` | 1..(`max-concurrent-reports + queue-capacity`). |
| `nabeh.report.max-estimated-rows` | `2000000` | EXPLAIN runaway guard; must be > 0. |
| `nabeh.report.ttl` | `7d` | 1h..365d; drives `expiresAt` and the TTL sweep. |
| `nabeh.report.default-format` | `csv` | Must be available (`csv` always; `xlsx` requires POI). |
| `nabeh.report.allow-anonymous` | `false` | When false, `ANONYMOUS` callers get `403`. |
| `nabeh.report.max-question-length` | `4000` | 1..10,000 characters. |
| `nabeh.report.storage.type` | `auto` | `auto` (S3 if bucket set, else local), `local`, `s3`. |
| `nabeh.report.s3.bucket` | `""` | Required when `storage.type=s3`. |
| `nabeh.report.s3.prefix` | `reports/` | Key prefix. |
| `nabeh.report.s3.region` | `""` | Required for S3 unless `AWS_REGION` is set. |
| `nabeh.report.s3.endpoint` | `""` | Optional (LocalStack/MinIO). |
| `nabeh.report.s3.path-style-access` | `false` | Set true for LocalStack/MinIO. |
| `nabeh.report.s3.sse` | `AES256` | `AES256` or `none`. |
| `nabeh.report.s3.presigned-download` | `true` | 302 to a presigned URL when supported. |
| `nabeh.report.s3.presigned-ttl` | `5m` | 1m..1h. |
| `nabeh.report.local.path` | `data/reports` | Must be writable; resolved and normalized; traversal rejected. |
| `nabeh.report.metadata.store` | `auto` | `auto`, `memory`, `jdbc`. `redis` is not supported in v1. |
| `nabeh.report.metadata.initialize-schema` | `true` | Programmatic `CREATE TABLE IF NOT EXISTS`; set false if the host owns migrations. |

### 15.1 Startup validation

When `enabled=true`, fail startup with an actionable message if:

- the reader dialect is H2 (no streaming cursor) or unsupported. The dialect is probed at startup by opening a reader connection and calling `Dialect.of(conn)`; if it throws `DialectNotSupportedException` or returns H2, fail before accepting reports;
- `storage.type=s3` but the bucket/region/SDK is missing;
- `metadata.store=jdbc` but no writable DataSource is resolvable;
- `default-format=xlsx` but POI is absent;
- `job-timeout <= statement-timeout`;
- any numeric property is outside its range.

Log a WARN (not a failure) when the reader pool is smaller than `max-concurrent-reports + 4`, and when `max-rows × ~200 B > max-bytes` (the byte cap may bind before the row cap).

### 15.2 Dependencies

| Dependency | Scope | Why |
|---|---|---|
| `org.apache.poi:poi-ooxml` | optional | XLSX only. Absence removes `xlsx` from capabilities. |
| `software.amazon.awssdk:s3` + `url-connection-client` | optional | S3 storage only. Absence fails startup if `storage.type=s3`. |
| Testcontainers (PostgreSQL, MySQL/MariaDB) + LocalStack | test | Integration tests. |

No PDF library, no Liquibase/Flyway requirement, and no Redis client.

---

## 16. UI/UX: Contextual Chat Export

The chat keeps context. There is no separate report tab and no mode toggle that would wipe the conversation.

```
┌────────────────────────────────────────────────────────────────────────┐
│  Nabeh Chat                                              [Reports (2)] │
├────────────────────────────────────────────────────────────────────────┤
│  User: Show top customers in Germany by annual spend                   │
│                                                                        │
│  Assistant: Here are the top customer accounts located in Germany...   │
│  ┌──────────────────────────────────────────────────────────────────┐  │
│  │ Customer Name      │ City       │ Total Spend    │ Orders        │  │
│  ├────────────────────┼────────────┼────────────────┼───────────────┤  │
│  │ Acme Logistics GmbH│ Hamburg    │ €1,420,500     │ 48            │  │
│  │ Berlin Express     │ Berlin     │ €980,200       │ 32            │  │
│  │ ... (showing 20 of up to 1,000)                                  │  │
│  └──────────────────────────────────────────────────────────────────┘  │
│  [Download sample CSV]  [ Export this result set ▾ ]                   │
│                          ├─ Excel (.xlsx)                              │
│                          └─ Full CSV (.csv)                            │
│                                                                        │
└────────────────────────────────────────────────────────────────────────┘
```

### Key workflows

1. **Contextual export:** **Export this result set → Excel/CSV** posts the exact question and the active `conversationId` to `POST /api/reports`. It does not re-type or re-plan the question in the browser.
2. **Non-blocking toast:** *"Export queued. We'll notify you when it's ready."* There is no row estimate at admission (planning has not run). Once polling reaches `PLANNING`/`VALIDATING`, the drawer may show `estimatedScanRows`, labelled as an estimate, never as the exact result count.
3. **Reports drawer:** a navbar button opens a slide-over with active and historical reports, `progressStage`, `rowCount`, `byteSize`, download, cancel, and delete. It polls every 2 s while a report is active, backs off to 10 s, and stops on terminal states.
4. **Disabled state:** when `capabilities.enabled=false` or the caller is anonymous and anonymous reports are disabled, the export menu is hidden.
5. **Sample CSV:** the in-memory table export uses `CsvExportService`, updated with the same string-cell sanitizer; it keeps the BOM and RFC 4180 quoting. It is not a report and is not capped by the report byte limit.

The UI never offers PDF or "Data sheet" in v1.

---

## 17. Testing Strategy

### 17.1 Unit / safety

- **Guard profiles:** insight injects `LIMIT 100` and clamps at 1,000; report injects nothing, preserves `LIMIT 10`, clamps `LIMIT 900000` to 500,000; `UNION` is bounded by `setMaxRows`/row counter.
- **Row cap:** 500,001 rows → `ROW_LIMIT_EXCEEDED`, no file, sink aborted.
- **Byte cap:** a wide-row query exceeding a lowered `max-bytes` → `BYTE_LIMIT_EXCEEDED`, no file, multipart aborted.
- **Deadline:** a slow consumer with a 1 s job deadline → `TIMEOUT`, no file.
- **CSV:** RFC 4180 round-trip for comma/quote/newline; BOM present; `=cmd|' /C calc'!A0` sanitized; `-42` numeric stays `-42`; string `"-42"` becomes `'-42`; header sanitized; nulls empty.
- **XLSX:** string cells are not formulas; `dispose()` runs on success, failure, and cancel; temp `poifiles` are gone (except after simulated `SIGKILL`, which is documented as impossible to guarantee).
- **Sanitizer/quoting order:** sanitize then quote; no double-wrapping.
- **Status machine:** CAS transitions; cancel cannot be overwritten by a late worker; delete during generating; `DELETED` is terminal.
- **Storage keys:** traversal, backslashes, absolute paths, and missing extensions rejected; actor hashed, not embedded.
- **Error sanitization:** `SQLException` text never reaches `errorMessage`.
- **S3 buffer:** <5 MiB → single PUT; >5 MiB → multipart; every non-final part ≥5,242,880; abort on failure.
- **Queue:** admission full → `429` and no row; executor rejection → `FAILED/QUEUE_UNAVAILABLE` and `503`.

### 17.2 Integration (Testcontainers)

- **PostgreSQL:** 500,000 rows at ~150 B stream correctly to CSV; `autoCommit=false`; the job stays under the heap budget in a forked `-Xmx64m` run; no `OutOfMemoryError`. XLSX memory behavior is documented separately (§6.3) and is not gated by the CSV heap test.
- **MySQL and MariaDB:** `Integer.MIN_VALUE` streaming; 500,000 rows; MariaDB detection explicitly tested.
- **H2:** `enabled=true` fails startup with the dialect message.
- **LocalStack S3:** single PUT, multipart, presign + download with attachment disposition, abort on forced failure.
- **Restart:** seed `QUEUED`/`GENERATING`, start the context, assert `FAILED/WORKER_RESTARTED` and no orphaned rows.
- **Tenant isolation:** actor A/tenant 1 cannot GET/DELETE/download actor B/tenant 2 (404).
- **Idempotency:** same key twice → same `reportId`, one row, one job.
- **Insight regression:** `/api/ask` still caps at 1,000/100, the cache hit path still works, and `QueryCacheKey` values are unchanged.

### 17.3 Acceptance checks not covered by unit tests

- The POST latency check uses mocks to prove no LLM and no SQL call; timing is measured locally (p95 < 100 ms), not asserted in CI as a microbenchmark.
- The 500k heap check runs in a forked JVM with a small heap; a simple "no OOM" assertion is the gate.
- The S3 part-size check uses LocalStack's received parts, not string matching.

---

## 18. Implementation Plan

| Milestone | Deliverables | Days |
|---|---|---|
| **M0: Contracts, config, schema** | `ReportFormat`/`ReportStatus`/`ReportStage`/`ReportRequest`/`ReportMetadata`; `QueryMode`; `GuardLimits`; `Report` properties class; validation; DDL; optional dependency wiring. | 1.5 |
| **M1: Planner extraction** | `SqlPlanner`/`DefaultSqlPlanner`; move Stages 0–4 out of `DefaultNabehService`; mode-aware guard; `estimatedScanRows`; unify EXPLAIN and pre-stream repair; characterization tests for `/api/ask`. | 2.5 |
| **M2: Streaming executor** | `ReadOnlySession`; PG/MySQL/MariaDB cursors; `setMaxRows(max+1)`; row/deadline limits; cancellation; dialect tests. | 2.0 |
| **M3: Renderers** | CSV (RFC 4180, BOM, type-aware sanitizer); XLSX (SXSSF, dispose, no formulas); unit tests. | 1.5 |
| **M4: Storage** | `ReportSink`/`ReportStorage`; local `.part` + atomic move; S3 multipart/presign; LocalStack tests; traversal tests. | 2.0 |
| **M5: Service & API** | Repositories (memory/JDBC); admission/queue; worker/state machine; controller/DTOs; recovery/sweep; idempotency; integration tests. | 2.5 |
| **M6: UI** | Export menu, client sanitizer, toast, drawer, capabilities, polling. | 1.5 |
| **M7: Hardening** | 500k memory run, slow/negative tests, docs, operational notes. | 1.0 |
| **Total** | | **14.5** |

**Risk note:** M1 is the largest behavioral risk. Extract the planner behind characterization tests that capture current `/api/ask` outputs before changing any call site; do not combine the refactor with behavioral changes.

---

## 19. Acceptance Criteria

1. **Admission:** `POST /api/reports` performs no LLM call and no SQL execution; it returns `202` with `reportId`/`statusUrl`; p95 < 100 ms locally.
2. **Reference export:** a 500,000-row, ~150 B/row query exports successfully to CSV and XLSX; CSV ≤ 128 MiB; the report worker's retained heap is < 16 MiB (forked `-Xmx64m` test).
3. **No silent truncation:** a 500,001-row query fails with `ROW_LIMIT_EXCEEDED`, no downloadable file, and a clear message.
4. **Byte cap:** a query exceeding `max-bytes` fails with `BYTE_LIMIT_EXCEEDED`, no file, and an aborted multipart upload.
5. **Isolation:** with `maximumPoolSize=6` and two active reports, four concurrent `/api/ask` requests complete without connection-pool timeouts; a startup WARN is logged when the pool margin is thinner.
6. **Dialects:** PostgreSQL, MySQL, and MariaDB stream 500,000 rows without `OutOfMemoryError`; H2 with reports enabled fails startup with an actionable message.
7. **Security:** cross-tenant/actor GET/DELETE/download returns `404`; `storageKey` appears in no response; anonymous + `allow-anonymous=false` returns `403`; traversal is rejected; CSV string cells are neutralized; numeric `-42` is preserved; XLSX contains no formulas.
8. **Storage:** files < 5 MiB use a single S3 PUT; larger files use multipart with every non-final part ≥ 5,242,880 bytes; failure aborts; presigned download is a 302 with attachment disposition; local traversal is rejected.
9. **Recovery:** after a restart with JDBC metadata, a `QUEUED`/`GENERATING` row whose heartbeat is missing or older than the grace period is claimed and run again from the first row; a row with a fresh heartbeat is left in progress; a row that has used `recovery-attempts` is `FAILED/WORKER_RESTARTED`; expired rows and files are swept.
10. **API:** `DELETED` is a valid terminal status; `progressStage` is present; formatting is `"csv"`/`"xlsx"`; errors carry a stable `errorCode`.
11. **UI:** the export menu is hidden when disabled; exporting a chat result posts the same question and `conversationId`; the drawer reflects polling; PDF and Data sheet are absent.
12. **Insight unchanged:** `/api/ask` still defaults to 100 and caps at 1,000; the cache key and cache behavior are unchanged; existing tests pass.

---

## 20. Future Work

1. **Cross-node cancel.** A quiet report is already claimed and run again from the first row by whichever server sweeps it. Still open: a cancellation flag so one server can stop a statement that is running on another. Report files require shared storage (S3) when more than one server runs.
2. **Explicit denied-column enforcement.** Today the guard rejects star projections on tables with denied columns but does not reject an explicit `SELECT secret`. Add column-level checks in `SqlGuard` with a migration note; do not silently rewrite projections.
3. **Report cache reuse.** If reports should reuse planned SQL, add a mode component to `QueryCacheKey` and amend `shared-sql-cache.md` in the same change. Not in v1.
4. **Exports beyond 500,000 rows.** A columnar/NDJSON format, a two-phase count-then-export flow, or an external batch job. Do not raise the row cap without revisiting the memory/connection model.
5. **PDF.** A permissive library (OpenPDF/OpenHTMLToPDF) plus an estimate-based cap or explicit truncation; never "fail fast on actual rows".
6. **Per-actor quotas and audit export.** Hourly limits, admin visibility, and retention policy.

---

## Appendix A: Request and worker flow

```mermaid
sequenceDiagram
    participant C as Client
    participant W as Controller
    participant R as Repository
    participant Q as ReportQueue
    participant K as Worker
    participant P as SqlPlanner
    participant E as StreamingQueryExecutor
    participant S as ReportSink

    C->>W: POST /api/reports
    W->>W: shape + format + DML guard
    W->>R: insert QUEUED
    W->>Q: submit
    W-->>C: 202 {reportId, statusUrl}
    Q->>K: run(reportId)
    K->>R: CAS QUEUED -> GENERATING
    K->>P: plan(REPORT)
    P-->>K: PlannedSql
    K->>S: openSink
    K->>E: stream(rows -> renderer)
    E-->>K: EOF / limit / cancel
    K->>S: commit
    K->>R: CAS GENERATING -> READY
    C->>W: GET /api/reports/{id}
    W->>R: findOwned
    W-->>C: status + progress
    C->>W: GET /download
    W-->>C: 302 presigned or 200 stream
```

## Appendix B: Report state machine

```mermaid
stateDiagram-v2
    [*] --> QUEUED
    QUEUED --> GENERATING
    QUEUED --> CANCELLED
    QUEUED --> DELETED
    GENERATING --> READY
    GENERATING --> FAILED
    GENERATING --> CANCELLED
    GENERATING --> DELETED
    READY --> DELETED
    FAILED --> DELETED
    CANCELLED --> DELETED
    DELETED --> [*]
```

`FAILED` always carries an `errorCode`; `CANCELLED` carries none. `DELETED` is terminal for the API; the row is purged by the TTL sweep.
