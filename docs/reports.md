# Report Generation (Async CSV/XLSX Export)

Nabeh can export a chat result set as a full report instead of returning the bounded
`/api/ask` rows. Reports are generated asynchronously by a background worker, streamed
row-by-row with bounded memory, stored through a pluggable backend, and downloaded after
the job reaches `READY`.

Report generation is **disabled by default**.

---

## 1. Enablement

```yaml
nabeh:
  report:
    enabled: true
    local:
      path: data/reports
```

When enabled, the starter registers:

- `GET  ${nabeh.web.path}/api/reports/capabilities`
- `POST ${nabeh.web.path}/api/reports`
- `GET  ${nabeh.web.path}/api/reports`
- `GET  ${nabeh.web.path}/api/reports/{reportId}`
- `GET  ${nabeh.web.path}/api/reports/{reportId}/download`
- `POST ${nabeh.web.path}/api/reports/{reportId}/cancel`
- `DELETE ${nabeh.web.path}/api/reports/{reportId}`

A startup runner validates the configuration and probes the reader dialect. The
application **fails to start** when S3 is selected without a bucket/SDK/region, when
the default format is unavailable, when the storage path is unwritable, or when a
numeric property is out of range.

H2 is the exception: H2 is the default test/demo database, so the dialect probe only
logs a warning and startup continues. Reports are not available for H2 in v1: H2 has
no server-side streaming cursor, so a large report would materialize in memory. A
report submitted against H2 is accepted (`202`) and then fails during execution with
`errorCode=DIALECT_NOT_SUPPORTED`. Use PostgreSQL, MySQL, or MariaDB for report
execution.

---

## 2. Configuration

| Property | Default | Meaning |
|---|---|---|
| `nabeh.report.enabled` | `false` | Master switch for endpoints, queue, sweep, and UI capabilities. |
| `nabeh.report.startup-fail-orphans` | `true` | Enables stale/orphan report recovery (`recoverStale`) on startup and every heartbeat tick. Must be `true` when `nabeh.report.schedule.enabled=true`. |
| `nabeh.report.max-rows` | `500000` | `1..5,000,000`; no `-1`. |
| `nabeh.report.max-bytes` | `134217728` (128 MiB) | `5,242,880..2 GiB`. The sink aborts before crossing the cap. |
| `nabeh.report.statement-timeout` | `300s` | `1s..1h`; passed to `Statement.setQueryTimeout`. |
| `nabeh.report.job-timeout` | `15m` | `1s..24h`; must exceed `statement-timeout`; enforced by the row loop. |
| `nabeh.report.heartbeat` | `15s` | `5s..60s`; how often this process refreshes `heartbeat_at` on its `QUEUED` and `GENERATING` reports. |
| `nabeh.report.heartbeat-grace` | `60s` | `20s..5m`; silence after which another server may claim the report and run it again. Must be at least four heartbeats. |
| `nabeh.report.recovery-attempts` | `3` | `1..10`; how many times a quiet report is started again. The next quiet period marks it `FAILED/WORKER_RESTARTED`. |
| `nabeh.report.fetch-size` | `1000` | `100..10,000`; PostgreSQL only (MySQL/MariaDB stream row-by-row). |
| `nabeh.report.max-concurrent-reports` | `2` | `1..64`; worker pool size. |
| `nabeh.report.queue-capacity` | `50` | `0..10,000`; admission slots beyond running workers. |
| `nabeh.report.max-active-per-actor` | `3` | `1..(max-concurrent-reports + queue-capacity)`. |
| `nabeh.report.max-estimated-rows` | `2000000` | EXPLAIN runaway guard. |
| `nabeh.report.ttl` | `7d` | `1h..365d`; drives `expiresAt` and the sweep. |
| `nabeh.report.default-format` | `csv` | `csv` always; `xlsx` requires Apache POI on the classpath. |
| `nabeh.report.allow-anonymous` | `false` | When false, an `ANONYMOUS` caller gets `403`. |
| `nabeh.report.max-question-length` | `4000` | `1..10,000` characters. |
| `nabeh.report.storage.type` | `auto` | `auto` (S3 when a bucket is set, else local), `local`, `s3`. |
| `nabeh.report.s3.bucket` | `""` | Required for S3. |
| `nabeh.report.s3.prefix` | `reports/` | Object key prefix. |
| `nabeh.report.s3.region` | `""` | Required for S3 unless `AWS_REGION` is set; local endpoints default to `us-east-1`. |
| `nabeh.report.s3.endpoint` | `""` | Optional LocalStack/MinIO endpoint. |
| `nabeh.report.s3.presign-endpoint` | `""` | Endpoint embedded in presigned download URLs; defaults to `endpoint`. Set it when the server reaches S3 through an internal hostname that browsers cannot resolve. |
| `nabeh.report.s3.path-style-access` | `false` | Set true for LocalStack/MinIO. |
| `nabeh.report.s3.sse` | `AES256` | `AES256` or `none`. |
| `nabeh.report.s3.presigned-download` | `true` | Return a `302` to a presigned URL when supported. |
| `nabeh.report.s3.presigned-ttl` | `5m` | `1m..1h`. |
| `nabeh.report.local.path` | `data/reports` | Directory; must be writable and is traversal-checked. |
| `nabeh.report.metadata.store` | `auto` | `auto`, `memory`, `jdbc`. `auto` uses JDBC when `nabeh.persistence.jdbc.url` or a writable DataSource is available, else memory. Table `nabeh_reports` is created via `nabeh.liquibase.enabled=true` (context `report-jdbc`) or `classpath:db/sql/006-reports.sql`. |

Optional dependencies:

```xml
<dependency>
  <groupId>org.apache.poi</groupId>
  <artifactId>poi-ooxml</artifactId>
</dependency>
<dependency>
  <groupId>software.amazon.awssdk</groupId>
  <artifactId>s3</artifactId>
</dependency>
<dependency>
  <groupId>software.amazon.awssdk</groupId>
  <artifactId>url-connection-client</artifactId>
</dependency>
```

Without POI, `xlsx` disappears from capabilities and the UI hides that menu item.
Without the AWS SDK, selecting S3 fails startup with an actionable message.

---

## 3. API

### Capabilities

```http
GET /nabeh/api/reports/capabilities
```

```json
{
  "enabled": true,
  "formats": ["csv", "xlsx"],
  "maxRows": 500000,
  "maxBytes": 134217728,
  "anonymousAllowed": false,
  "callerAllowed": true
}
```

The bundled UI calls this at startup. When `enabled` is false (or the endpoint is
absent), or when `callerAllowed` is false (the current caller is anonymous and
`nabeh.report.allow-anonymous=false`), the export menu and reports button are hidden.
`callerAllowed` is evaluated for the caller that makes the capabilities request.

### Create

```http
POST /nabeh/api/reports
Content-Type: application/json
Idempotency-Key: 5b1d...            # optional, <=128 chars

{
  "question": "Show all customer orders shipped to Germany in 2025",
  "format": "csv",                  # csv | xlsx; omitted -> default-format
  "conversationId": "conv-48291",   # optional context
  "timezone": "Europe/Berlin"       # optional; UTC default
}
```

Or admit directly from an active pagination cursor (`pagination.reportCursor` or `nextCursor` from `QueryResult`, populated from Turn 1 onward when reports are enabled and the reader dialect is not H2) with **zero LLM calls**:

```json
{
  "cursor": "v1.a8F9kLm2...",       # mutually exclusive with question
  "format": "xlsx",
  "timezone": "Europe/Berlin"
}
```

Passing both `question` and `cursor` fails with `400 INVALID_REQUEST`; passing neither fails with `400 INVALID_QUESTION`. When `cursor` is provided, admission resolves the caller-scoped `PaginationCursorRecord` (`400 INVALID_CURSOR` if malformed, `410 CURSOR_EXPIRED` if expired or owned by another caller) and snapshots `rootSql` when `explicitRowLimit=true` (preserving explicit `"Top N"` limits) or `baseSql` otherwise. The worker skips LLM planning and validates the SQL live through `SqlGuard` (`QueryMode.REPORT`) and `EXPLAIN` before streaming.

`202 Accepted` (active) or `200 OK` (idempotent replay of a terminal report):

```json
{
  "reportId": "rep-7f8a1c92-3e4b",
  "question": "Show all customer orders shipped to Germany in 2025",
  "format": "csv",
  "status": "QUEUED",
  "progressStage": "QUEUED",
  "rowCount": 0,
  "byteSize": 0,
  "estimatedScanRows": 0,
  "createdAt": "2026-10-25T12:00:00Z",
  "updatedAt": "2026-10-25T12:00:00Z",
  "expiresAt": "2026-11-01T12:00:00Z",
  "errorCode": null,
  "errorMessage": null,
  "statusUrl": "/nabeh/api/reports/rep-7f8a1c92-3e4b",
  "downloadUrl": null,
  "savedQueryId": null,
  "origin": "QUESTION"
}
```

Admission performs **no LLM call and no SQL execution**. `downloadUrl` is present only
for `READY`.

The same `Idempotency-Key` for the same tenant/actor returns the existing report and
does not start another job. The key is scoped by tenant and actor; a concurrent
duplicate loses the unique insert and receives the winner's status. Keys starting with
`sched:` (case-insensitive) are reserved for the scheduler and rejected with
`400 RESERVED_IDEMPOTENCY_KEY`.

### Status

```http
GET /nabeh/api/reports/{reportId}
```

`status` is one of `QUEUED`, `GENERATING`, `READY`, `FAILED`, `CANCELLED`, `DELETED`.
`progressStage` is one of `QUEUED`, `PLANNING`, `VALIDATING`, `STREAMING`,
`FINALIZING`, `DONE`. `estimatedScanRows` is an EXPLAIN estimate after planning, never
the exact result count.

### List

```http
GET /nabeh/api/reports?limit=20&cursor=2026-10-25T12:00:00Z%7Crep-7f8a1c92-3e4b
```

```json
{
  "items": [ { "...": "status response" } ],
  "nextCursor": "2026-10-25T12:00:00Z|rep-7f8a1c92-3e4b"
}
```

Newest first by `created_at DESC, report_id DESC`. `limit` is clamped to `1..100`.
`DELETED` reports are excluded. An invalid cursor returns `400 INVALID_CURSOR`.

### Download

```http
GET /nabeh/api/reports/{reportId}/download
```

- `200` with `Content-Type: text/csv; charset=utf-8` or the XLSX media type and
  `Content-Disposition: attachment; filename="report-{id}.csv|xlsx"`.
- `302` to a presigned S3 URL when S3 presigning is enabled.
- **JSON download target negotiation (`Accept: application/json`)**: used by the Angular shell dialog and `?download=` deep links (see [`notifications.md`](notifications.md)) to start downloads without navigating away from the active page — returns `200 { "type": "STREAM" | "PRE_SIGNED", "url": "..." }`.
- `409 REPORT_NOT_READY` for `QUEUED`/`GENERATING`; `404 REPORT_NOT_FOUND` for failed,
  cancelled, deleted, or another owner's report.

### Cancel / delete

```http
POST   /nabeh/api/reports/{reportId}/cancel   -> 204
DELETE /nabeh/api/reports/{reportId}         -> 204
```

Cancel is cooperative: the worker observes the token between rows and stops; a late
worker cannot overwrite a terminal status. Delete removes the stored object first,
cancels the active worker, then marks the row `DELETED`. A storage failure returns `500`
and leaves the report downloadable.

### Errors

Errors are RFC 7807 `ProblemDetail` bodies with a stable `code` and a safe `message`.
SQL text, table names, storage keys, and stack traces are never returned. Common codes:

| HTTP | Codes |
|---|---|
| `400` | `INVALID_QUESTION`, `INVALID_REQUEST`, `QUESTION_REJECTED`, `MUTATIVE_INTENT`, `UNSUPPORTED_FORMAT`, `INVALID_CURSOR`, `RESERVED_IDEMPOTENCY_KEY` |
| `401` | `UNAUTHENTICATED` |
| `403` | `REPORTS_REQUIRE_AUTH` |
| `404` | `REPORT_NOT_FOUND` |
| `409` | `REPORT_NOT_READY` |
| `410` | `CURSOR_EXPIRED` |
| `429` | `TOO_MANY_ACTIVE_REPORTS`, `QUEUE_FULL`, `PAGINATION_BUDGET_EXCEEDED` |
| `503` | `QUEUE_UNAVAILABLE` (with `Retry-After`) |
| `500` | `STORAGE_ERROR`, `INTERNAL`, `INTERNAL_ERROR` |

---

## 4. User interface

The chat page keeps context. A successful result shows **Export this result set** / **Run full report** with
Excel/CSV choices. When `pagination.reportCursor` is present (populated from Turn 1 onward whenever reports are enabled and the dialect is not H2), the UI posts `cursor` to `POST /api/reports` so the server streams the validated base SQL (or `rootSql` when an explicit top-N limit was requested) directly with **zero LLM calls**—even on `"more"` continuation turns—without trusting a browser-side SQL string. When no cursor is available (such as reopened history snapshots), it falls back to posting `rootQuestion` / `question` and the active `conversationId` so the server re-plans in `QueryMode.REPORT` (stripping any injected preview `LIMIT` via `SqlLimits.withoutTopLevelPagination` while honoring explicit top-N limits). Reaching the interactive pagination ceiling (`nabeh.continuation.max-offset`, `capReached && reportRecommended`) promotes **Run full report** inline in the table footer. A non-blocking toast says the export is queued.

The left navigation rail **Reports** button (with active-count badge) opens the Reports
panel in the collapsible context sidebar listing active and historical reports.
It shows `progressStage`, row count, byte size, and the EXPLAIN estimate; the list polls
every 2 seconds while a report is active and stops once every report is terminal. The
panel supports download, cancel, delete, and cursor-based “load older reports”.

A report produced from a saved-query favorite carries `savedQueryId` in its status and
shows *from «name»* under the question; the link opens the **Saved** panel in the context
sidebar pinned to that favorite. Saved queries and scheduled report notifications
reuse this queue, report, and storage path unchanged — see [`saved-queries.md`](saved-queries.md)
and [`notifications.md`](notifications.md).

The in-memory preview still offers **Download CSV** (`CsvExportService`). It uses the
same string-cell sanitizer as the server renderer, but it is not a report and is not
subject to the report byte cap.

The UI hides the export controls when the caller is anonymous and anonymous reports are
disabled, using `callerAllowed` from the capabilities response. The server still returns
`403 REPORTS_REQUIRE_AUTH` regardless.

---

## 5. Security model

| Threat | Control |
|---|---|
| Cross-tenant/actor IDOR | Every owner query filters tenant + actor; cross-owner access is `404`. Storage keys hash of `tenant|actor`. |
| Anonymous reports | `allow-anonymous=false` by default; `403 REPORTS_REQUIRE_AUTH`. |
| Path traversal | `reportId` matches `^[A-Za-z0-9_-]{1,64}$`; storage keys match `^[A-Za-z0-9/_-]+\.(csv|xlsx)$`; resolved local paths must stay under the configured root. |
| CSV formula injection | String cells starting with `=`, `+`, `-`, `@`, tab, or CR get a `'` prefix. Numbers, booleans, and temporals are raw. Headers are sanitized. Quoting is RFC 4180 after sanitization. |
| XLSX formula injection | Strings use `setCellValue(String)`; `setCellFormula` is never called. XLSX values are **not** prefixed. XLSX enforces Excel's `1,048,575` data-row cap and stores integers beyond exact IEEE-754 precision (`2^53`) as strings. |
| Download leakage | Ownership is checked before any redirect. Presigned URLs have a 5-minute default TTL and attachment disposition. `storageKey` never appears in a response. |
| Error leakage | `errorMessage` is a fixed message; raw SQL/exception text stays in server logs keyed by `reportId`. |
| Read-only execution | Report SQL is re-validated by `SqlGuard` in report mode (no injected `LIMIT`; preserves/clamps explicit limits) and runs on the read-only reader pool. |
| Denied columns | Inherited from the current guard: `SELECT *`/`table.*` is rejected for tables with denied columns; explicit denied columns are not rewritten in v1. |

---

## 6. Storage and metadata

### Local

- Files are written to `{local.path}/{sha256(tenant|actor)}/{reportId}.{csv|xlsx}`.
- A `.part` file is written first and atomically moved into place on commit.
- Failed jobs, byte-cap aborts, and cancellations delete the part file; startup
  `cleanupOrphans()` removes stale `.part` files.
- The configured root must be writable; startup fails otherwise.

### S3

- Objects are keyed by `{prefix}{sha256(tenant|actor)}/{reportId}.{ext}`.
- Uploads are buffered: a single PUT below 5 MiB, multipart above it with at least
  5 MiB non-final parts. Failure/cancel aborts the upload.
- SSE defaults to `AES256`; presigned download is enabled by default.
- Presigned URLs use `presign-endpoint` when set, so downloads can go straight
  from the browser to a public S3 address while uploads keep using the internal
  `endpoint`.
- Path-style access and a custom endpoint support LocalStack/MinIO/Garage.
- Garage implements no SSE-S3: set `nabeh.report.s3.sse=none` when using it.

### Metadata

| Store | Use |
|---|---|
| `memory` | Development; history is lost on restart. |
| `jdbc` | Production/restart-safe; table `nabeh_reports` on the writable persistence DataSource (schema created via `nabeh.liquibase.enabled=true` or `classpath:db/sql/006-reports.sql`). `auto` selects JDBC when a writable target exists. |

On startup, and again on each heartbeat, a `QUEUED` or `GENERATING` row whose
heartbeat is missing or older than `heartbeat-grace` is claimed and run again from
the first row. The partial file is deleted first. After `recovery-attempts` the row
is marked `FAILED` with `WORKER_RESTARTED`. A fresh heartbeat is left in progress.
An hourly sweep deletes expired rows and their objects. The sweep removes the object
first, then purges the row.

---

## 7. Operational notes

- Reader pool: reports hold one connection per active worker for the whole cursor.
  Keep `nabeh.datasource.maximum-pool-size >= max-concurrent-reports + 4` for
  concurrent `/api/ask` traffic; startup logs a WARN when the margin is thinner.
- Statement timeout applies per JDBC statement; `job-timeout` covers the whole job and
  must be larger (default 300s vs 15m).
- MySQL/MariaDB stream row-by-row (`Integer.MIN_VALUE` fetch size); PostgreSQL uses a
  server-side cursor with `fetch-size`.
- Report logs identify the job by `reportId`; raw questions and SQL are not logged at
  INFO.
- Several servers can share JDBC metadata. Each in-progress report carries a heartbeat.
  After `heartbeat-grace` of silence (default 60s) any server claims the row, deletes the
  partial file, and runs the export again from the first row. A fresh heartbeat is left
  alone. Report files must live in shared storage (S3). After `recovery-attempts` the
  report is marked failed.

---

## 8. Tests

The starter suite includes focused tests for:

- CSV: BOM, CRLF, RFC 4180 quoting, header/string sanitization, numeric `-42` vs string
  `"-42"`, nulls, binary Base64, timezone rendering.
- XLSX: plain string cells (no formula/prefix), typed numbers, temporal cells.
- Local storage: atomic commit, abort cleanup, byte cap, traversal rejection, orphans.
- Repositories: ownership filtering, idempotency conflicts, CAS transitions, cursor
  pagination, orphan recovery, expiry/purge (in-memory and H2).
- Service: admission without planning/SQL, worker success, row/byte caps, pre-stream
  SQLState 42 re-plan, cancellation, delete, download, idempotency, active cap/queue.
- Controller: `202`/`200`, list cursor, stream and `302` downloads, 404/429 mapping.
- Auto-config: disabled default, H2 warning without startup failure, invalid format/timeout, S3 bucket
  validation, and full bean wiring.

```bash
./mvnw -o -pl nabeh-spring-boot-starter -am clean test
```

Always build with `-am`. The React/Java language server (JDT) can write incomplete ECJ
stubs into `target/classes`; stop it before a clean build if you see phantom compile
errors.

---

## 9. Failure codes

| Code | Meaning |
|---|---|
| `ROW_LIMIT_EXCEEDED` | The query produced more than `max-rows`; no file. |
| `BYTE_LIMIT_EXCEEDED` | The renderer crossed `max-bytes`; the sink was aborted. |
| `TIMEOUT` | The job deadline elapsed; no file. |
| `QUERY_REJECTED` | The guard rejected generated or repaired SQL. |
| `SQL_SCHEMA_MISMATCH` | The SQL failed against the live database schema (e.g., missing table or column, SQLState `42*`). |
| `QUERY_FAILED` | The database rejected SQL that could not be repaired. |
| `STORAGE_ERROR` | Local/S3 write, commit, or delete failed. |
| `DIALECT_NOT_SUPPORTED` | The reader database has no streaming cursor (H2); no file. |
| `WORKER_RESTARTED` | The process restarted while the job was active. |
| `QUEUE_UNAVAILABLE` | The executor rejected the task (shutdown/resource exhaustion). |
| `INTERNAL` | Unexpected failure; details are only in the server log. |
