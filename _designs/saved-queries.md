# Saved queries: durable SQL favorites for fresh-data reports

| | |
|---|---|
| **Status** | Planned — no code yet |
| **Version** | 0.2 |
| **Date** | 2026-10-27 |
| **Audience** | Implementers of the saved-query store, the report direct-SQL path, and the Angular drawer |
| **Supersedes** | — |
| **Does not supersede** | [`report-generation.md`](report-generation.md), [`shared-sql-cache.md`](shared-sql-cache.md), the `SqlGuard` contract, `CallerScope`, `denyColumns`, or the `/api/ask` contract |

### Revision History

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-10-27 | Initial design. Decisions taken in a planning session; grounded in the current `ReportGenerationService`, `DefaultSqlPlanner`, `JdbcReportMetadataRepository`, and Angular drawer code. |
| 0.2 | 2026-10-27 | Address the design review: complete last-run coverage (`DELETED`, cancel, startup reconciliation, admission rejections), `SQL_SCHEMA_MISMATCH`, denied-column read redaction, exact-SQL dedupe hash, `last_used_at` cursor/index, creator-only UI actions, always-on column verification, a single admission owner, per-caller last-run visibility, and MySQL DDL coverage. |

---

## 1. Summary

Nabeh can already turn a question into a bounded chat preview (`QueryMode.INSIGHT`) or a durable CSV/XLSX export (`QueryMode.REPORT`). What it cannot do is keep a *good answer* and repeat it next week.

Every report is regenerated from its question: `ReportGenerationService.generate()` persists only `question`, and `worker()` calls `planner.plan(...)` (`ReportGenerationService.java:382-421`). There is no path that executes a supplied SQL string in report mode, and `ReportRecord` has nowhere to store one. The SQL the user sees in the UI is the executed insight SQL (`QueryResult.sql`), which carries the preview `LIMIT` injected by `SqlGuard` (`DefaultSqlPlanner.validateSql`, `GuardLimits(defaultLimit, maxLimit)`), so replaying it naively would export 100 rows and call it a report.

This design adds a **saved-query library**:

- Save the SQL of any answered question, under a name, as a **favorite**.
- Re-run it on live data to produce a CSV/XLSX report **without an LLM call**, after re-validating it with `SqlGuard`.
- Rename, repair (edit SQL), copy, and delete it — with clear ownership in a shared library.
- Link the reports it produces back to it.
- Reserve the data-model space for scheduled reports, which run the same stored SQL.

```mermaid
flowchart LR
    Ask[Answer in chat<br/>QueryResult.sql] --> Save{Save dialog<br/>name + limit checkbox}
    Save --> SQ[(nabeh_saved_queries<br/>name · sql · format)]
    SQ --> Drawer[Saved drawer<br/>filter · Run · Edit · Delete]
    Drawer -- Run --> RunDlg[Format dialog]
    RunDlg -- 202 --> Rep[Report worker<br/>guard · EXPLAIN · stream]
    Rep --> Art[(CSV / XLSX artifact)]
    Rep -. savedQueryId .-> Reps[Reports drawer<br/>from «name»]
    Rep -. last run status .-> SQ
```

---

## 2. Problem & Architectural Gaps

| Capability | Today | Gap this design closes |
|---|---|---|
| Reuse a good answer | Must re-ask the question; the LLM may produce a different SQL | A stored SQL string is replayed verbatim (validated, not regenerated) |
| Runs on fresh data | Question-based reports re-plan, so "same query" is not guaranteed | The favorite *is* the query; only the rows are fresh |
| Preview vs export limit | `QueryResult.sql` includes the insight `LIMIT` (semantic `defaultLimit`, 100 by default) | An explicit save-time strip, with consent, so the export is not truncated |
| Schema drift | A stale plan simply fails a report | A favorite carries a last-run state and a "Needs attention" badge you can repair |
| Team reuse | Reports are strictly per-actor (`findOwned(tenant, actor, id)`) | A tenant-scoped library with creator-only mutation |
| Traceability | Reports are indistinguishable once the list grows | `savedQueryId` on report metadata, "from «name»" in the drawer |
| Scheduling | No stored unit to schedule | Favorites plus reserved schedule columns |

---

## 3. Goals and Non-goals

### 3.1 Goals

- **FR1 — Save:** from any answered SQL, create a named favorite in one dialog (name prefilled from the answer explanation).
- **FR2 — Replay:** run a favorite as an async report using the stored SQL; no LLM, no re-planning, no repair loop.
- **FR3 — Guard at every boundary:** validate at save, at edit, and at run, using the report profile (`GuardLimits(null, report.maxRows)`).
- **FR4 — Honest limits:** never silently strip a `LIMIT`; the save dialog asks, checked by default only when a strippable trailing `LIMIT` exists.
- **FR5 — Manage:** run, rename, edit SQL, copy, delete, all reachable in one place, with delete confirmed.
- **FR6 — Ownership:** shared within tenant; creator-only mutation; anonymous read+run only where reports already allow it.
- **FR7 — Durability:** JDBC when a writable persistence DataSource exists, memory otherwise, with a startup warning.
- **FR8 — Traceability:** a report produced by a favorite carries `savedQueryId`; the favorite shows its last run outcome.
- **FR9 — Foundation for scheduling:** the row model, format, timezone, and schedule columns are in place; no scheduler is built here.

### 3.2 Non-goals

- **NG1** A cron scheduler, run history table, notifications, or overlap policy (see §16).
- **NG2** Sharing beyond the tenant (public links, per-user ACLs, cross-tenant copies).
- **NG3** Editing SQL in a syntax-highlighting editor; a monospace textarea and guard validation are enough.
- **NG4** Re-planning from the original question when the SQL drifts. That question is not stored.
- **NG5** Parameterised favorites / bind variables. Favorites are literal SQL.
- **NG6** Per-tenant or per-user item caps (explicitly declined; see §12).
- **NG7** Changes to the insight pipeline, the SQL cache, or `QueryMode.INSIGHT`.

---

## 4. Decisions

| # | Decision | Rejected alternatives | Why |
|---|---|---|---|
| D1 | A favorite stores **name + SQL**, and a run executes that SQL | SQL+question with LLM fallback; question-only | Deterministic, model-free replay; the point of "favorite SQL" is that the SQL does not change |
| D2 | Guard-validate on save, edit, and run | Trust the stored SQL | The SQL arrives from a client; `SqlGuard` is the security boundary, and `denyColumns` can change later |
| D3 | Strip a trailing preview `LIMIT` only via an explicit checkbox | Silent strip; never strip | The client cannot distinguish an injected `LIMIT 100` from a deliberate one; the user decides, and the default is "export everything" |
| D4 | Save action on the SQL card + a **Saved drawer** in the navbar | A routed page; drawer + page | Matches the Reports drawer, keeps the chat in place, and re-run/delete stay one click away |
| D5 | Library + run-now only; **reserve schedule columns** | Scheduler now; stub schedule UI | `JdbcReportMetadataRepository` only does `CREATE TABLE IF NOT EXISTS` — there is no `ALTER` path — so reserving columns avoids a migration and shipping dead controls |
| D6 | Shared within tenant, **blank tenant included** | Private per actor; tenant-only with private fallback | Team library; the built-in `DefaultNabehCallerResolver` never sets a tenant, so a strict rule would make sharing unusable today |
| D7 | **Creator only** may rename/edit/delete; everyone in scope may run and copy | Anyone in tenant; creator + per-user hide | One person cannot silently break a query colleagues depend on |
| D8 | Failed replay → "Needs attention" + **Edit SQL** | Fail the report only; delete and re-save | SQL-only cannot self-heal after schema drift; editing preserves the name and provenance |
| D9 | Storage **auto**: JDBC if a persistence DataSource exists, memory otherwise + WARN | Require JDBC; memory default | One behaviour to learn; the Compose stack opts into JDBC, a bare jar still boots |
| D10 | Anonymous may list and run, never save or edit (when `nabeh.report.allow-anonymous=true`) | No anonymous access; full anonymous access | Keeps the demo usable; anonymous is one actor, so creator-only rights would make the whole library editable by any visitor |
| D11 | Reports generated from a favorite carry `savedQueryId` | Carry only SQL; no link | "Which export is this?" disappears, and last-run state can be shown without a join |
| D12 | **Dedupe per creator** on the exact stored-SQL hash | Dedupe per tenant; allow duplicates | Different creators need independently manageable copies; the creator-only rule makes tenant-wide dedupe a trap |
| D13 | Name **prefilled from `QueryResult.explanation`**, editable | AST heuristic; a fresh LLM titling call | Zero extra model calls, no mechanical titles, and Arabic works naturally |
| D14 | **Format stored per favorite**, defaulting to `nabeh.report.default-format`; run dialog preselects it | Global default only; choose at save | "This favorite is my monthly XLSX" without re-deciding every run, and without a second field in the one-click save dialog |
| D15 | **No caps**; only DB column limits | Configurable caps; per-creator caps | Explicit product decision; page size still bounds reads (see §12) |
| D16 | Server distribution: `metadata.store=auto`; Compose sets `NABEH_REPORT_METADATA_STORE=jdbc`; anonymous stays enabled with a visible warning | Leave memory; require JDBC | A library that vanishes on restart contradicts the feature; the Compose stack already provisions a writable DB |
| D17 | The library is enabled iff `nabeh.report.enabled=true` | A separate `nabeh.saved-queries.enabled` | Running a favorite *is* creating a report; without reports there is nothing to run |
| D18 | Saved-query storage follows `nabeh.report.metadata.store` | A second store selector | One storage story for the two sibling tables |

---

## 5. Data Model

### 5.1 New table

```sql
CREATE TABLE IF NOT EXISTS nabeh_saved_queries (
    saved_query_id     VARCHAR(64) PRIMARY KEY,
    tenant_id          VARCHAR(64)  NOT NULL DEFAULT '',
    actor_id           VARCHAR(255) NOT NULL,          -- creator
    name               VARCHAR(120) NOT NULL,
    sql_text           MEDIUMTEXT   NOT NULL,          -- TEXT on non-MySQL dialects
    sql_hash           CHAR(64)     NOT NULL,          -- SHA-256 of the exact stored SQL
    format             VARCHAR(16)  NOT NULL,          -- csv | xlsx
    created_at         TIMESTAMP    NOT NULL,
    updated_at         TIMESTAMP    NOT NULL,
    last_used_at       TIMESTAMP    NOT NULL,          -- insert + every run attempt; sort key
    last_run_at        TIMESTAMP    NULL,
    last_report_id     VARCHAR(64)  NULL,
    last_run_by        VARCHAR(255) NULL,
    last_run_status    VARCHAR(16)  NULL,              -- ReportStatus
    last_error_code    VARCHAR(32)  NULL,
    last_error_message TEXT         NULL,
    -- Reserved for scheduled reports. No runner exists yet.
    schedule_cron      VARCHAR(64)  NULL,
    schedule_enabled   BOOLEAN      NULL,
    schedule_timezone  VARCHAR(64)  NULL
);
```

`MEDIUMTEXT` is the MySQL/MariaDB type (16 MiB); H2/PostgreSQL use `TEXT`. `TIMESTAMP` becomes `TIMESTAMP(6)` on MySQL, matching the report table, so the cursor and relative times keep sub-second precision. `sql_hash` is SHA-256 of the **exact stored statement** after trimming and dropping one trailing `;` — never a whitespace-collapsed form, because whitespace inside string literals is significant and collapsing it would let two different queries collide.

Indexes, following `JdbcReportMetadataRepository`:

- `UNIQUE (tenant_id, actor_id, sql_hash)` — dedupe per creator and the race-safe upsert target.
- `(tenant_id, last_used_at, saved_query_id)` — serves both the listing order and the `(last_used_at, id)` cursor. No `(tenant_id, updated_at)` index: it cannot serve the sort and would be dead weight.

MySQL/MariaDB declare keys inline in `CREATE TABLE`; other dialects use `CREATE INDEX IF NOT EXISTS` / `CREATE UNIQUE INDEX IF NOT EXISTS`, exactly as the report repository does today.

### 5.2 Report table additions

```sql
ALTER TABLE nabeh_reports ADD COLUMN sql_text       MEDIUMTEXT  NULL;
ALTER TABLE nabeh_reports ADD COLUMN saved_query_id VARCHAR(64) NULL;
```

`sql_text` is `MEDIUMTEXT` on MySQL/MariaDB and `TEXT` elsewhere, mirroring §5.1.

`ReportRecord` gains `@Nullable String sql` and `@Nullable String savedQueryId`; `ReportMetadata` gains `@Nullable String savedQueryId`. Keep the existing `ReportRecord` convenience constructors so current callers compile. `ReportMetadata` has no convenience constructor today, so add an overload when its canonical constructor gains `savedQueryId`.

**Migration is mandatory, not optional.** `initializeSchema()` currently runs `CREATE TABLE IF NOT EXISTS` and returns; it will not add columns to a table that already exists. Implement a small helper that reads `DatabaseMetaData.getColumns(...)` and issues `ALTER TABLE ... ADD COLUMN` only when the column is absent. This is the first real migration in the module and needs its own test (§13).

**The column check also runs when schema init is disabled.** `NabehReportAutoConfiguration` calls `initializeSchema()` only when `nabeh.report.metadata.initialize-schema=true`. With init off, an old table would boot cleanly and every report insert would fail at runtime with "unknown column `sql_text`". Add an always-on `verifyReportColumns()` — invoked before the worker starts, regardless of the init flag — that checks for `sql_text` and `saved_query_id` and fails fast with the exact `ALTER TABLE` statements. Apply the same check to `nabeh_saved_queries` (the whole table is required). This is a startup guard, not a migration: managed/read-only schemas get an actionable error instead of a 500 on the first report.

### 5.3 Public read model (`nabeh-api`)

```java
record SavedQuery(
    String savedQueryId,
    @Nullable String tenantId,
    String actorId,                 // creator
    String name,
    @Nullable String sql,           // null when redacted for non-creators (§10)
    ReportFormat format,
    Instant createdAt,
    Instant updatedAt,
    Instant lastUsedAt,             // insert + every run attempt; list sort key
    @Nullable Instant lastRunAt,
    @Nullable String lastReportId,  // only when the caller is that report's actor
    @Nullable String lastRunBy,
    @Nullable ReportStatus lastRunStatus,
    @Nullable String lastErrorCode,
    @Nullable String lastErrorMessage,
    boolean sqlRedacted
) {}
```

Schedule fields stay out of the public model until the scheduler exists; they are schema-only reservations.

---

## 6. Lifecycle

### 6.1 Save

1. `POST /api/saved-queries` with `{name, sql, stripTrailingLimit}`.
2. Resolve caller; anonymous → `403 SAVED_QUERIES_REQUIRE_AUTH`.
3. Reject input above the store's hard ceiling (16 MiB on MySQL) with `400 SQL_TOO_LARGE`. This is a database guard rail, not a product cap.
4. If `stripTrailingLimit` and the *outermost (top-level)* `SELECT` has a plain `LIMIT` with **no `OFFSET`** (a LIMIT belonging to a subquery/CTE is never touched), remove only that top-level LIMIT via JSqlParser; otherwise store verbatim.
5. Validate with the report profile. Violations → `422 INVALID_SQL` with the violation list in the ProblemDetail; for `COLUMN_DENIED`/`STAR_SELECT_DENIED`, the response carries the code and a generic message, never the column token (any tenant user may run a favorite, so the error body must not publish it).
6. Store `planned.sql()` — the guard-sanitised statement — so the hashed, previewed, and executed text are identical. Normalize by trimming and dropping one trailing `;` only; **never collapse whitespace** (see §5.1). Hash that exact text into `sql_hash`.
7. A unique-key conflict on `(tenant, actor, hash)` returns the existing row with `200` instead of `201`. Set `last_used_at = created_at`.

Name rules: trimmed, non-blank, ≤ 120 chars (`INVALID_NAME` otherwise). No uniqueness constraint.

### 6.2 Edit

`PATCH /{id}` accepts `name?`, `sql?`, `format?`, `stripTrailingLimit?`. Creator only. Any SQL change is re-validated and stored as `planned.sql()`; the hash is recomputed from the exact stored text. **When the SQL changes, `last_run_*` is cleared**, because the previous result belongs to the old SQL; the card returns to "not run yet". Renaming or changing the format alone does not touch run state. If the new hash duplicates another favorite of the same creator, return `409 DUPLICATE_SAVED_QUERY` (unlike save, silently returning a different row would be confusing). `stripTrailingLimit` is only meaningful when `sql` is present; otherwise it is a `400`.

### 6.3 Run

```mermaid
sequenceDiagram
    participant U as User
    participant D as Saved drawer
    participant C as SavedQueryController
    participant Q as SavedQueryService
    participant S as ReportGenerationService
    participant W as Report worker
    U->>D: Run → choose format
    D->>C: POST /{id}/run {format, timezone} + Idempotency-Key
    C->>Q: run(id, format, timezone, key)
    Q->>Q: load in tenant · guard validate
    alt guard rejects
        Q->>Q: tracker.rejected() → last_error_* · 422
    else valid
        Q->>S: admitSavedQuery(snapshot, format, timezone, key)
        S->>S: idempotency · active cap · queue.tryAcquire · persist QUEUED
        S->>S: tracker.queued() after queue.submit succeeds
        S-->>C: 202 StatusResponse
        C-->>D: 202
    end
    D->>D: adopt into ReportService poll loop · open Reports
    W->>W: validateAndExplain(sql) · stream · render
    W-->>S: READY | FAILED | CANCELLED | DELETED
    S->>S: tracker.finished() → last_run_* (conditional)
```

- **One admission owner.** `SavedQueryService.run()` is the only place that validates a favorite and decides to admit it. It calls `ReportGenerationService.admitSavedQuery(...)` for the parts that must match `generate()` exactly: idempotency lookup, `countActive`, `queue.tryAcquire`, persistence, submit, and the `queued` tracker event. The controller does not validate, and the report service **does not validate a second time at admission** — one admission decision. The worker still re-validates the stored snapshot with the same guard at execution, because that is the security boundary and the schema may have changed since admission.
- Guard validation happens **synchronously at admission** (AST-only, cheap) so a drifted favorite fails with `422` and a reason instead of a doomed queued job. A rejection is also recorded on the favorite (`last_run_status=FAILED`, `last_error_code`, redacted message, `last_used_at=now`) even though no report row exists — otherwise the "Needs attention" badge would never appear for the common drift case (§6.5). EXPLAIN stays in the worker.
- Admission reuses the existing caps in the same order as `generate()`: `findByIdempotencyKey` **first**, then `countActive(tenant, actor)`, `queue.tryAcquire()`, format availability, and the report TTL. A retry with the same `Idempotency-Key` returns the original payload and consumes no second slot.
- `question` on the report row stores the favorite **name** (the column is `NOT NULL`); it is a display snapshot, never re-planned.
- The worker's direct path calls `planner.validateAndExplain(sql, REPORT, cancellation)` instead of `planner.plan(...)`, then the existing `streamOnce`. There is **no repair loop** — a pre-stream schema/access failure (SQLState class `42`) is classified as `SQL_SCHEMA_MISMATCH`, not the generic `QUERY_FAILED`, so the favorite can distinguish "fix the SQL" from "retry the job" (§6.5).
- Edits and deletes during a run do not affect it: the report row holds the SQL snapshot.

### 6.4 Delete

Creator only, hard delete, `204` (idempotent). Existing reports keep running and keep their `savedQueryId`; the Reports card falls back to the name snapshot, so nothing breaks.

### 6.5 Last-run tracking

The favorite's run fields are a **cache of the latest attempt**, not a history. A nullable
`SavedQueryRunTracker` is injected into `ReportGenerationService` via `ObjectProvider` (the
saved-query service depends on the report service, so eager injection would be a cycle):

```java
void queued(String savedQueryId, String reportId, String actorId, Instant at);
void finished(String savedQueryId, String reportId, ReportStatus status,
              @Nullable String errorCode, @Nullable String errorMessage);
void rejected(String savedQueryId, String actorId, Instant at, String errorCode,
              String errorMessage);
```

Coverage is every terminal path, not just the happy one:

- **`queued` is emitted after `queue.submit` accepts the report**, never before. It writes `last_run_at`, `last_used_at`, `last_run_by`, `last_report_id`, and `last_run_status=QUEUED`. If submission fails (rejected executor, persistence error, idempotency conflict), the favorite is untouched and the caller receives the existing admission error, so there is no transient "Running" state to clean up.
- **`finished` covers `READY`, `FAILED`, `CANCELLED`, and `DELETED`.** `ReportGenerationService.cancel()` notifies after its `→ CANCELLED` CAS, `delete()` after its `→ DELETED` CAS, and the worker's lost-race branch (where a cancel/delete won the `GENERATING → READY` CAS) notifies with the status it lost to. Without these, a user action on the Reports drawer leaves the favorite "Running" forever.
- **`rejected`** is emitted by `SavedQueryService` for admission-time guard failures (§6.3). It writes `last_run_status=FAILED`, `last_run_at=at`, `last_used_at=at`, `last_run_by`, the error code, and a redacted message; `last_report_id` is cleared because the rejected attempt produced no report.
- **Startup reconciliation.** `failOrphans()` is one bulk `UPDATE` of quiet `QUEUED`/`GENERATING` report rows (heartbeat missing or older than the grace period) and cannot call per-report callbacks. After it and `sweepExpired()` run, `SavedQueryService.reconcileLastRuns(now)` copies the linked report's terminal status onto a favorite that is still `QUEUED` or `GENERATING`. A favorite whose report is still in progress is left alone, so a second server booting does not mark a live export failed. A favorite whose report row is gone is `FAILED`/`WORKER_RESTARTED` and `last_report_id` is cleared. Run it only when `nabeh.report.startup-fail-orphans=true`; when orphan recovery is disabled, log a warning that non-terminal favorites may be stale.
- **Conditional terminal updates.** A terminal `updateLastRun` applies only when the row's `last_report_id` still equals the notifying `reportId`, so an older run finishing late cannot overwrite a newer run's state. Admission writes unconditionally.
- **Per-caller visibility.** `last_report_id` is returned only when the caller is that report's actor (reports stay per-actor); `last_run_by` is always returned, so another user sees "last run by alice" without a link that would 404.

For validation/schema failures, `ReportGenerationService` (worker failures) and `SavedQueryService` (admission rejections) build a **sanitised** summary for `errorMessage`. It carries codes plus non-sensitive identifiers such as table names where they help repair, but **never** the name of a denied column: `COLUMN_DENIED` and `STAR_SELECT_DENIED` messages must not persist the identifier, because a favorite saved before `denyColumns` changed would otherwise publish a hidden column to every reader (§10).

"Needs attention" is shown only for SQL-defect outcomes: `QUERY_REJECTED`, `SQL_SCHEMA_MISMATCH`, and admission-time guard rejections. It is **not** shown for `DIALECT_NOT_SUPPORTED` (the SQL is fine; the database is not), for run conditions (`ROW_LIMIT_EXCEEDED`, `BYTE_LIMIT_EXCEEDED`, `TIMEOUT`, `STORAGE_ERROR`), or for EXPLAIN scan-cap failures, which leave the SQL untouched.

---

## 7. REST API

Base path `${nabeh.web.path:/nabeh}/api/saved-queries`; registered only when `nabeh.report.enabled=true`.

| Method | Path | Request | Response |
|---|---|---|---|
| `GET` | `/capabilities` | — | `{enabled, canSave, canRun, anonymous, scope, formats}` |
| `GET` | `/` | `?limit&cursor&q&id` | `{items, nextCursor}` |
| `POST` | `/` | `{name, sql, stripTrailingLimit}` | `201` new / `200` dedupe hit |
| `GET` | `/{id}` | — | `200` / `404` |
| `PATCH` | `/{id}` | `{name?, sql?, format?, stripTrailingLimit?}` | `200` |
| `DELETE` | `/{id}` | — | `204` |
| `POST` | `/{id}/run` | `{format, timezone}` + `Idempotency-Key` | `202` `ReportDtos.StatusResponse` |

`scope` is `"tenant"` when the caller resolves a non-blank tenant and `"deployment"` when it resolves blank — the UI shows a persistent warning for the latter. `canSave` is false for anonymous callers; `canRun` follows the report capabilities.

`POST` example:

```bash
curl -i -X POST http://localhost:8080/nabeh/api/saved-queries \
  -H 'Content-Type: application/json' \
  -d '{"name":"Revenue by city","sql":"SELECT city, SUM(amount) FROM orders GROUP BY city LIMIT 100","stripTrailingLimit":true}'
```

`GET /` returns items ordered by `last_used_at DESC, saved_query_id DESC`, paged with an `instant|id` cursor where `instant` is the `last_used_at` of the last item — the cursor matches the sort key and is never `NULL`. `q` matches `name` and `actor_id` with `LIKE` (`%` and `_` escaped); it deliberately does **not** search `sql_text`, so a redacted statement cannot be probed for a denied column name (§10) and the filter does not depend on a text index. `id` pins the response to one favorite (used by the Reports backlink) and is independent of `q` and the cursor.

Read responses apply the AST-only guard to each returned SQL and cache the verdict per `(sql_hash, model_version)`. If the statement now violates `COLUMN_DENIED` or `STAR_SELECT_DENIED`, a **non-creator** receives `sql: null` and `sqlRedacted: true`; the creator still receives the text so Edit SQL can repair it. `lastErrorMessage` never carries the offending identifier for those codes.

Error codes: `SAVED_QUERY_NOT_FOUND` 404, `SAVED_QUERY_FORBIDDEN` 403, `SAVED_QUERIES_REQUIRE_AUTH` 403, `INVALID_SQL` 422 (with violations), `INVALID_NAME` 400, `UNSUPPORTED_FORMAT` 400, `SQL_TOO_LARGE` 400, `DUPLICATE_SAVED_QUERY` 409, plus the existing `TOO_MANY_ACTIVE_REPORTS` / `QUEUE_FULL` / `QUEUE_UNAVAILABLE` on run.

`mine` is computed server-side per item (caller actor equals creator) so the UI can hide creator-only actions without an identity endpoint. `lastReportId` is populated only when the caller is that report's actor; `lastRunBy` is always present, so another user sees who ran it without a link that would 404.

---

## 8. Backend Components

### 8.1 `SqlPlanner.validate`

Add to `SqlPlanner`:

```java
PlannedSql validate(String sql, QueryMode mode, QueryCancellation cancellation);
PlannedSql validateAndExplain(String sql, QueryMode mode, QueryCancellation cancellation);
```

`validate` is AST-only — the existing `validateSql(mode, sql)` guard and limit rules, no database access — so it is cheap enough for the save, edit, and admission paths. `validateAndExplain` runs `validate` and then the existing EXPLAIN block with `reportEstimatedRows(mode)`, throwing `GuardRejectedException` for violations, runaway scans, and EXPLAIN failures. The worker calls `validateAndExplain`; no prompt, no schema linking, no repair. This keeps guard + EXPLAIN in one place rather than duplicating them in the report package. `PlannedSql.sql()` is the guard-sanitised statement and is the string the saved-query service persists, so the hash, the preview, and the executed SQL agree.

### 8.2 Saved-query package

`io.github.nabehhq.nabeh.savedquery`:

```
repository/SavedQueryRepository.java
repository/InMemorySavedQueryRepository.java
repository/JdbcSavedQueryRepository.java
SavedQueryService.java
SavedQueryDtos.java
NabehSavedQueryController.java
NabehSavedQueryControllerAdvice.java
autoconfigure/NabehSavedQueryAutoConfiguration.java
```

Repository surface: `save`, `findInTenant(tenant, id)`, `findByHash(tenant, actor, hash)`, `listInTenant(tenant, limit, cursor, q)`, `update`, `updateLastRun` (conditional on the expected report id), `markStaleRunsFailed(now)`, `delete`.

`SavedQueryService` is the **single admission owner**: it resolves the caller, validates and strips, hashes, dedupes, enforces creator-only mutation, records admission rejections, and calls `ReportGenerationService.admitSavedQuery(...)`. It also implements `SavedQueryRunTracker` and runs startup reconciliation (§6.5). The report service never re-validates at admission.

### 8.3 Report service changes

- New `SavedQueryRunTracker` interface (`queued`, `finished`, `rejected`) in the `report` package, implemented by `SavedQueryService`.
- New `admitSavedQuery(SavedQuery favorite, ReportFormat format, String timezone, @Nullable String idempotencyKey, CallerScope caller)`: idempotency lookup first, then caps, queue, persist, submit — the same sequence as `generate()`, minus planning. The caller is passed in, not re-resolved.
- `worker()` branches on `record.sql() != null` and calls `planner.validateAndExplain(...)` + `streamOnce`; no repair loop.
- `delete()` and the worker's lost-CAS branch notify `finished(..., DELETED)` / the status they lost to.
- `classify()` unwraps to the underlying `SQLException` (including `DataAccessException` causes) and maps SQLState class `42` to `SQL_SCHEMA_MISMATCH`; `safeMessage` and `NabehReportControllerAdvice` get the matching text. Other SQL failures stay `QUERY_FAILED`.
- Constructor gains `@Nullable SavedQueryRunTracker` via `ObjectProvider`, plus a compatibility constructor for tests/manual wiring.
- `ReportDtos.StatusResponse` gains `savedQueryId`.

### 8.4 Auto-configuration

`NabehSavedQueryAutoConfiguration`, `@AutoConfiguration(after = NabehReportAutoConfiguration.class)`, `@ConditionalOnProperty(prefix = "nabeh.report", name = "enabled", havingValue = "true")`, mirroring the report configuration's repository/controller conditional style. Add the class to `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`.

The configuration registers an `ApplicationRunner` ordered after the report runner that calls `savedQueryService.reconcileLastRuns(Instant.now())` and always runs `verifyReportColumns()` (a no-op when `initializeSchema()` just created the columns). The `SavedQueryRunTracker` bean is resolved lazily by the report service, so the `after` ordering is safe.

---

## 9. UI/UX

### 9.1 Save action

On the SQL card (`sql-card.component`), next to Copy and the thumbs: a star button. It opens a `p-dialog` with:

- **Name** — prefilled from `QueryResult.explanation` (trimmed to ~60 chars), editable. Save is disabled while blank.
- **"Include all rows — remove LIMIT 100"** — only when the SQL ends with a plain `LIMIT` and no `OFFSET`; checked by default. If the user's own `LIMIT 25` is present, the label shows 25 and unchecking preserves it.
- A short note: *"Saved queries run against live data."*

Hidden entirely when `capabilities.canSave === false` (anonymous, or reports unavailable).

### 9.2 Saved drawer

Mirrors `reports-drawer` (backdrop, `role="dialog"`, `aria-modal`, Esc, focus on open):

- **Header:** title, count, refresh, close.
- **Filter:** instant text input, 250 ms debounce, server-side `q` over name and creator.
- **Sharing banner:** visible when `scope === "deployment"` — *"Saved queries are visible to everyone on this deployment."*
- **Cards:** name (`dir="auto"`), two-line SQL preview (or the redaction notice from §7 when `sqlRedacted`), creator badge (`mine` → "you"), format pill, last-run tag and relative time (`last run by alice` when the caller is not the runner), "Needs attention" tag with the sanitised reason.
- **Actions:** **Run** (primary, always visible), **Copy SQL** (always visible, disabled when `sqlRedacted`), and — **only when `mine` is true** — **Delete** (danger, `p-confirmDialog`) plus the overflow menu for Rename / Edit SQL. Non-creators see a "created by «actor»" label instead of disabled buttons; the server still enforces creator-only mutation.
- **States:** skeleton while loading, empty state ("Ask a question, then save the SQL from its card"), error state with retry, "Load older" cursor button.

### 9.3 Run dialog

`p-select` over `reportService.availableFormats()`, preselected to the favorite's format. Run → `202` → toast "Export queued" → `ReportService.adopt(report)` + open the Reports drawer. No dialog when only one format is available? Keep the dialog: it also states that live data is used.

### 9.4 Edit dialog

Name, format, and a monospace SQL textarea. Saving a changed SQL re-validates server-side; a `422` renders the violations inline under the field ("Table `foo` is not allowed"). On success, refresh the card and clear last-run state.

### 9.5 Reports backlink

Reports whose `savedQueryId` is present show *"from «name»"* under the question. The link to the favorite is server-driven: it is shown only when the caller is the report's actor (the only caller allowed to open the report); for runs by other users, `lastRunBy` explains who ran it. A deleted favorite leaves the snapshot name and no link. The link opens the Saved drawer with an `id` filter (a separate parameter from `q`).

### 9.6 Accessibility and i18n

- Buttons have `aria-label`s; the filter result count is announced in an `aria-live` region.
- Truncated SQL previews expose the full text via `title` and the Copy action.
- User text (name, SQL) uses `dir="auto"`; Arabic names render correctly inside the LTR drawer chrome.
- Colour is never the only status signal (tag text + icon).

---

## 10. Security & Privacy

- **Personal data:** favorites contain SQL, which reveals table and column names but no rows. `denyColumns` protection is re-applied at every save, edit, and run, so a newly denied column invalidates the favorite instead of executing it.
- **Denied columns after a policy change:** a favorite saved before a column was added to `denyColumns` still contains that name in `sql_text`. Read endpoints re-check the statement and, for callers who are not the creator, return `sql = null` + `sqlRedacted = true` when it now violates `COLUMN_DENIED`/`STAR_SELECT_DENIED`; the creator still receives the text to repair it. `last_error_message` stores only a generic reason for those codes, never the identifier, and `q` does not search `sql_text`. Existing reports keep their own historical snapshot.
- **Exposure:** with a blank tenant — the built-in resolver's behaviour — the library is deployment-wide, and anonymous visitors can read and run it when reports allow anonymous. This is accepted deliberately, surfaced in the drawer banner and in `docs/saved-queries.md`.
- **Ownership:** creator-only mutation is enforced server-side from `CallerScope.actorId`, not from the `mine` flag the UI receives.
- **Injection:** the saved SQL is untrusted client input. It passes `SqlGuard` (single statement, allow-listed tables, no DDL/DML, no catalog access, deny-listed functions, limit clamping) before storage and again before execution; `ReadOnlyQueryExecutor`/`StreamingQueryExecutor` remain the last line.
- **Logging:** never log raw SQL at INFO or above; log the saved-query id and error code.
- **Error bodies:** violation messages carry codes; offending tokens only for non-sensitive identifiers such as table names, never for denied columns.

---

## 11. Configuration & Deployment

No new properties. The library is enabled by `nabeh.report.enabled=true` and its store follows `nabeh.report.metadata.store` (`auto` | `memory` | `jdbc`).

Startup warning when the resolved saved-query store is `memory`:

> `nabeh.saved-queries: using the in-memory store; favorites are per-process and are lost on restart. Set nabeh.report.metadata.store=jdbc (or configure nabeh.persistence.*) to share them.`

Reference deployment changes:

- `nabeh-server/src/main/resources/application.properties`: `nabeh.report.metadata.store=auto`.
- `docker/compose/.env.example`: already sets `NABEH_REPORT_METADATA_STORE=jdbc`; keep it. The compose stack supplies the writable persistence database, and `env_file` overrides the server property, so Compose already runs on JDBC.
- Keep `nabeh.report.allow-anonymous=true`; document the exposure and show the banner.

Upgrade note for existing installs with a JDBC report store: the schema migration adds two nullable columns to `nabeh_reports` automatically at startup when `nabeh.report.metadata.initialize-schema=true` (the default). When schema init is disabled, startup still runs `verifyReportColumns()` and fails fast with the exact `ALTER TABLE ... ADD COLUMN` statements, so the deployment cannot boot into "every report insert fails" — it must either enable init or apply the DDL. Verify both paths with a pre-created old table (§13).

---

## 12. Limits

Per the product decision, there are **no item caps** and no per-tenant ceiling. Only schema-level lengths apply (`name` 120, `format` 16, `sql_hash` 64), and the service validates the name before the database would reject it with a raw integrity error. `sql_text` is `MEDIUMTEXT` on MySQL/MariaDB (16 MiB) and `TEXT` elsewhere; the 16 MiB ceiling is a database guard rail, not a configurable product cap, and input above it is rejected with `400 SQL_TOO_LARGE` before the driver can raise an integrity error.

List reads are still bounded: `limit` defaults to 50 and is clamped to 100, exactly like the report list. That is a page size, not a cap.

---

## 13. Testing Strategy

| Area | Tests |
|---|---|
| `SavedQueryService` | Limit stripping (plain `LIMIT` vs `LIMIT ... OFFSET`), dedupe per creator on the exact stored SQL (distinct literals such as `'a  b'` and `'a b'` must not collide), duplicate edit → `409`, name validation, creator-only update/delete, anonymous save denied while anonymous run allowed, tenant listing incl. blank, SQL edit clears last-run state, run persists `sql` + `savedQueryId`, admission rejection writes `last_error_*`, startup reconciliation |
| Stores | `InMemorySavedQueryRepositoryTest`, `JdbcSavedQueryRepositoryTest` (mirror the report repository tests), unique-key race returns the existing row, conditional `updateLastRun` ignores a stale report id, `markStaleRunsFailed` clears `QUEUED`/`GENERATING` |
| Migration | Create the pre-change `nabeh_reports` table, run `initializeSchema()`, assert both columns exist and an insert with `sql_text` succeeds; run with init disabled and assert `verifyReportColumns()` fails with the `ALTER` text; assert the generated MySQL DDL (`MEDIUMTEXT`, inline keys) or add a Testcontainers MySQL case, since H2 never exercises that branch |
| Report direct path | `ReportGenerationServiceTest`: never calls `planner.plan`; tracker notified on `READY`, `FAILED`, `CANCELLED`, `DELETED`; no `queued` before `queue.submit`; pre-stream `42xxx` fails as `SQL_SCHEMA_MISMATCH` without an LLM call; startup reconciliation after `failOrphans` |
| Read redaction | For a non-creator, a favorite whose SQL now hits `COLUMN_DENIED` is returned with `sql = null`, `sqlRedacted = true`; the creator still receives it; `last_error_message` and `q` never expose the column name |
| Planner | `DefaultSqlPlannerTest`: `validate(REPORT)` injects no default limit, clamps explicit limits to `report.maxRows`, rejects denied columns and never touches the database; `validateAndExplain` surfaces EXPLAIN runaway as `GuardRejectedException` |
| Controller | `NabehSavedQueryControllerTest`: `201`/`200`/`204`/`400`/`403`/`404`/`409`/`422`, `SQL_TOO_LARGE`, run returns `202` + report payload, capabilities differ for anonymous vs authenticated, redacted item payload |
| Auto-config | Memory vs JDBC selection; startup warning; disabled when reports are disabled; reconciliation runner order |
| Frontend | `saved-query.service.spec.ts` with `HttpTestingController`; manual checklist for the drawer, dialogs, RTL names, confirm-delete, non-creator hides Delete/Edit, `last run by`, and the Reports backlink |

---

## 14. Implementation Plan

Ordered; each step leaves the build green.

1. **API model** — `SavedQuery`, `ReportMetadata.savedQueryId` (+ compatibility overload), `ReportRecord.sql/savedQueryId`.
2. **Planner** — `SqlPlanner.validate` (AST-only) and `validateAndExplain`, `DefaultSqlPlanner` implementation, tests.
3. **Saved-query stores** — repository interface, in-memory, JDBC + `initializeSchema`, migration helper, `markStaleRunsFailed`, `verifyReportColumns`, tests.
4. **Report plumbing** — DDL/INSERT/mappers, `ReportDtos`, `ReportFixtures`, migration test, `SQL_SCHEMA_MISMATCH` classification.
5. **Service** — `SavedQueryService` (single admission owner; save/edit/list/delete/run, limit stripping, exact-SQL hash, creator checks, rejection tracking, read-time redaction) + tests.
6. **Report direct path** — `admitSavedQuery`, worker branch, `SavedQueryRunTracker` wiring including `delete()`/lost-CAS, startup reconciliation, tests.
7. **Web** — DTOs, controller, advice, capabilities; MockMvc tests.
8. **Auto-configuration** — bean wiring, store selection, startup warning, `ApplicationRunner` ordering; imports entry; config test.
9. **Frontend models/services** — `saved-query.models.ts`, `saved-query.service.ts`, `ReportService.adopt`, `ApiService` URLs.
10. **Frontend UI** — save dialog on the SQL card; drawer with cards/filter/actions; run and edit dialogs; confirm delete; navbar toggle; Reports backlink.
11. **Deployment defaults** — `nabeh-server` `auto`; Compose already sets `NABEH_REPORT_METADATA_STORE=jdbc` (verify, no change).
12. **Docs** — `docs/saved-queries.md`, README bullet, cross-links from `docs/reports.md` and `docs/configuration.md`.

---

## 15. Acceptance Criteria

1. Saving an answered SQL creates a favorite visible in the drawer in under one second on the demo dataset.
2. A favorite saved from a `LIMIT 100` answer, with the checkbox left checked, exports the full result set up to the report caps.
3. With the checkbox unchecked, the export is exactly the stated number of rows.
4. Running a favorite performs no LLM call (assert on the planner mock) and returns `202` in well under a second.
5. The resulting report appears in the Reports drawer labelled with the favorite name and links back.
6. A SQL that fails the guard is rejected at save with `422` and a readable violation; nothing is stored.
7. After a column becomes denied (or a table is dropped), the run is rejected at admission with `422` and the favorite shows "Needs attention" with the reason; a worker-side `SQL_SCHEMA_MISMATCH` produces the same badge. Edit SQL repairs it without losing the name.
8. A non-creator can list, run, and copy but sees no Delete/Edit controls; the API returns `403` on rename/edit/delete.
9. Anonymous callers can list and run when anonymous reports are allowed, and receive `403` on save/edit/delete.
10. With a JDBC store, favorites survive a restart; with memory, the startup warning is present.
11. An existing JDBC `nabeh_reports` table is upgraded in place and reports still generate.
12. `./mvnw -pl nabeh-api,nabeh-spring-boot-starter -am test` passes, and the Angular build succeeds.
13. Restarting the server while a favorite is running leaves no favorite stuck in `QUEUED`/`GENERATING`; the badge resolves to `FAILED`/`WORKER_RESTARTED`.
14. A non-creator reading a favorite whose stored SQL references a now-denied column gets `sql: null` + `sqlRedacted: true`; the creator still gets the text to repair it, and searching `q` for the column name does not find it.
15. With `initialize-schema=false` and an old `nabeh_reports` table, startup fails with the exact `ALTER TABLE` message instead of an insert-time 500.

---

## 16. Scheduled Reports

Specified in [`scheduled-reports.md`](scheduled-reports.md). Not implemented. The three reserved columns (`schedule_cron`, `schedule_enabled`, `schedule_timezone`) are the start of that design; it also adds `next_fire_at`, `consecutive_failures`, `paused_reason`, a `nabeh_schedule_runs` history table, and an `origin` column on `nabeh_reports`. Those columns are not on the public `SavedQuery` model until that work lands.

The questions this section used to leave open are answered there:

- **Identity.** The run is the creator's `CallerScope`, so the file lands in their Reports drawer and counts toward `max-active-per-actor`.
- **History.** `nabeh_schedule_runs` keeps the last 30 slots. `last_report_id` stays the latest-attempt cache.
- **Overlap.** Skip the slot when a previous scheduled run is still `QUEUED` or `GENERATING`. Five consecutive `QUERY_REJECTED`, `SQL_SCHEMA_MISMATCH`, or `UNSUPPORTED_FORMAT` outcomes pause the schedule.
- **Delivery.** The Reports drawer and the existing download. No email or webhook in that version.
- **Retention.** The report TTL (default 7 days). The schedule dialog states it.

---

## 17. Known Risks

| Risk | Impact | Mitigation |
|---|---|---|
| Blank tenant makes the library deployment-wide | SQL and identifiers visible to every authenticated user (and anonymous when allowed) | Drawer banner, docs, `scope` in capabilities; tenant-aware resolvers narrow it automatically |
| `nabeh_reports` has no ALTER path today | An upgrade without a migration breaks report inserts | Metadata-driven `ADD COLUMN` in `initializeSchema()` + a pre-existing-table test |
| Last-run state goes stale | A deleted report, a restart, or a submit failure leaves "Running" forever | `DELETED` callback, `queued` only after submit, startup `reconcileLastRuns` (§6.5) |
| A denied column is revealed by an old favorite | Stored SQL or error text exposes an identifier the schema hides | Read-time guard + `sqlRedacted`, no denied-column identifiers in `last_error_message`, no `sql_text` search |
| Shared favorite, per-actor reports | Another user's "View report" link 404s | `lastReportId` only for the report's actor; `lastRunBy` for everyone |
| Schema init disabled on upgrade | Boot succeeds, every report insert fails | Always-on `verifyReportColumns()` fails fast with the DDL |
| `TEXT` vs "no caps" on MySQL | A large SQL fails as an integrity error/500 | `MEDIUMTEXT` (16 MiB) + `400 SQL_TOO_LARGE` at the boundary |
| Limit stripping is ambiguous | A deliberate `LIMIT 100` is lost if the box stays checked | Explicit checkbox with the number shown; no stripping for `OFFSET` queries |
| Any guarded SELECT can be saved, not just planner output | A client can park hand-written SQL in the shared library | Accepted: `SqlGuard` + `EXPLAIN` + read-only executor are the boundary |
| Memory store in a multi-replica install | Divergent, ephemeral libraries | Startup WARN; Compose opts into JDBC |
| Editing/deleting during an active run | Confusing backlink | Report snapshots the SQL and the name; deletion never cancels a report |
| Shared library + queue saturation | Ten users running one favorite can fill the queue | Existing `QUEUE_FULL` surfaces on run; no new throttling in this version |
| Anonymous share one actor for caps | `max-active-per-actor` applies to all anonymous users together | Pre-existing report behaviour; documented |

---

## Appendix A: Save request/response

```http
POST /nabeh/api/saved-queries
Content-Type: application/json

{ "name": "Revenue by city", "sql": "SELECT city, SUM(amount) AS revenue FROM orders GROUP BY city LIMIT 100", "stripTrailingLimit": true }
```

```json
{
  "savedQueryId": "sq-3f1c9a0e",
  "name": "Revenue by city",
  "sql": "SELECT city, SUM(amount) AS revenue FROM orders GROUP BY city",
  "format": "csv",
  "createdAt": "2026-10-27T09:12:44Z",
  "updatedAt": "2026-10-27T09:12:44Z",
  "lastUsedAt": "2026-10-27T09:12:44Z",
  "lastRunAt": null,
  "lastReportId": null,
  "lastRunBy": null,
  "lastRunStatus": null,
  "lastErrorCode": null,
  "lastErrorMessage": null,
  "sqlRedacted": false,
  "mine": true
}
```

## Appendix B: Run response

```http
POST /nabeh/api/saved-queries/sq-3f1c9a0e/run
Idempotency-Key: revenue-cairo-2026-11

{ "format": "xlsx", "timezone": "Africa/Cairo" }
```

`202 Accepted` with the usual `ReportDtos.StatusResponse`, extended by `"savedQueryId": "sq-3f1c9a0e"`.
