# Saved Queries (Favorites)

Named, durable SQL favorites that replay straight to a report — no LLM call.
A user answers a question once, saves the generated SQL from its card, and can
then run that statement any time against live data, in one click, from the
**Saved** drawer.

A saved query is *not* a data snapshot: every run executes the stored SQL
against the current database and current row-level permissions, so the numbers
can move between runs. That is stated in the run dialog and the save dialog so
nobody mistakes a favorite for a report copy.

---

## 1. Enablement

Saved queries have **no properties of their own**. They follow report
generation exactly:

```properties
nabeh.report.enabled=true
```

The REST endpoints are registered only when reports are enabled, and the store
follows `nabeh.report.metadata.store` (`auto` | `memory` | `jdbc`):

- **`auto`** — JDBC when a writable persistence DataSource exists, else memory.
- **`memory`** — favorites are per-process and lost on restart. Startup logs:
  > `nabeh.saved-queries: using the in-memory store; favorites are per-process and
  > are lost on restart. Schedules fire only inside this process and are lost on
  > restart. Set nabeh.report.metadata.store=jdbc (or configure
  > nabeh.persistence.*) to share them.`
- **`jdbc`** — tables `nabeh_saved_queries`, `nabeh_schedules`,
  `nabeh_schedule_runs`, `nabeh_notifications`, and `nabeh_notification_deliveries`
  are created via `nabeh.liquibase.enabled=true` (context `report-jdbc`, changelogs
  `005`, `007`, and `011`) or manually from `classpath:db/sql/005-saved-queries.sql`,
  `007-schedules.sql`, and `011-notifications.sql`.

On startup, `nabehReportStartupRunner` runs `recoverStale → sweepExpired`, and
`nabehSavedQueryStartupRunner` follows with `reconcileLastRuns` so stale
`QUEUED`/`GENERATING` favorite runs and dangling report backlinks are reconciled
with `nabeh_reports`.

---

## 2. API

Base path: `${nabeh.web.path:/nabeh}/api/saved-queries`

| Method & path | Purpose | Success |
|---|---|---|
| `GET /capabilities` | `{enabled, canSave, canRun, anonymous, scope, formats, scheduling, reportTtlDays}` | `200` |
| `GET /` | List: `limit` (default 50, clamped 1–100), `cursor`, `q`, `id` | `200 {items, nextCursor}` |
| `POST /` | Save `{name, sql, stripTrailingLimit}` | `201` new · `200` exact-SQL dedupe |
| `GET /{id}` | Read one favorite (id format `[A-Za-z0-9_-]{1,64}`) | `200` / `404` |
| `PATCH /{id}` | Edit `{name?, sql?, format?, stripTrailingLimit?}` (creator only) | `200` |
| `DELETE /{id}` | Delete (creator only; idempotent) | `204` |
| `POST /{id}/run` | Run: `{format?, timezone?}` + optional `Idempotency-Key` header | `202` + report `StatusResponse` |

### List

Items are ordered `last_used_at DESC, saved_query_id DESC` and paged with an
`instant|id` cursor that matches that sort key. `q` performs a
case-insensitive, wildcard-escaped match over the **name and creator only** —
never `sql_text`, so a redacted statement cannot be probed for a denied column
name. `id` pins the response to one favorite (used by the Reports backlink) and
is independent of `q` and the cursor.

### Save / edit

- `name`: trimmed, non-blank, ≤ 120 characters (`INVALID_NAME`).
- `sql`: trimmed, one trailing `;` dropped, ≤ 16 MiB (`SQL_TOO_LARGE`). Blank SQL
  fails AST validation with `422 INVALID_SQL` containing violation `EMPTY_SQL`.
  Whitespace inside the statement is preserved as-is — the exact stored bytes
  are what deduplicate.
- `stripTrailingLimit` (optional, default `false`): when the statement ends in
  a plain top-level `LIMIT n` (no `OFFSET`), it is removed so the favorite
  exports *all* rows. `LIMIT … OFFSET …` and subquery limits are never touched.
- **Deduplication** is per creator on the exact stored SQL (SHA-256 of the
  post-normalisation statement): saving the same SQL again returns the existing
  favorite with `200` instead of creating a twin. Editing to a SQL another
  favorite of yours already stores is `409 DUPLICATE_SAVED_QUERY`.
- A SQL change re-validates, re-hashes, and **clears the last-run state** in
  the same statement (the previous result belongs to the old SQL). A rename or
  format-only edit keeps it.

### Run

```
curl -i -X POST http://localhost:8080/nabeh/api/saved-queries/sq-7f8a/run \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: 2b6f1a5e-6a4c-4f0f-9c0f-71a3' \
  -d '{"format":"csv","timezone":"Africa/Cairo"}'
```

- Guard validation (AST-only) happens **synchronously at admission**: a drifted
  favorite fails with `422 INVALID_SQL` and a reason instead of a doomed queued
  job. The rejection is also recorded on the favorite so the *Needs attention*
  badge appears (§4).
- On success the response is a normal report `StatusResponse` (`202`, or `200`
  when an idempotency key replays an already finished report) and the UI hands
  it to the Reports drawer for polling and download. No separate status channel
  exists for saved queries.
- EXPLAIN still runs in the worker: an underestimated scan fails the *report*
  with `ROW_LIMIT_EXCEEDED` — visible on the report card, not as a favorite
  error.
- Anonymous callers may run when `nabeh.report.allow-anonymous=true`
  (`canRun`), but saving always requires an authenticated caller
  (`SAVED_QUERIES_REQUIRE_AUTH`).
- `Idempotency-Key` values starting with `sched:` (case-insensitive) are
  reserved for the scheduler and rejected with `400 RESERVED_IDEMPOTENCY_KEY`.

### Schedules (`NabehScheduleController`)

Base path: `${nabeh.web.path:/nabeh}/api`

| Method & path | Purpose | Success |
|---|---|---|
| `GET /schedules` | List schedules (`q`, `savedQueryId`, `page`, `size` or `limit`, `cursor`) | `200 Page` |
| `POST /saved-queries/{id}/schedules` | Create named `ONCE` or `RECURRING` schedule with optional `notifications` preferences (creator only) | `201 Item` |
| `PATCH /schedules/{scheduleId}` | Edit schedule metadata, cadence, timezone, `enabled`, or `notifications` (creator only) | `200 Item` |
| `DELETE /schedules/{scheduleId}` | Delete schedule (creator only) | `204` |
| `POST /schedules/{scheduleId}/run` | Run schedule immediately; supports optional `Idempotency-Key` | `202` / `200 StatusResponse` |
| `GET /schedules/{scheduleId}/runs` | Paginated run history (`page`, `size` or `limit`) | `200 Runs` |
| `POST /saved-queries/schedule/preview` | Preview summary and next fire instant for candidate schedule input | `200 Preview` |

### Errors

RFC 7807 `ProblemDetail`, `code` in the body:

| Code | HTTP | Notes |
|---|---|---|
| `SAVED_QUERY_NOT_FOUND` | 404 | Unknown id (also malformed ids) |
| `SCHEDULE_NOT_FOUND` | 404 | Unknown schedule id |
| `SAVED_QUERY_FORBIDDEN` | 403 | Non-creator tried to edit/delete favorite or schedule |
| `SAVED_QUERIES_REQUIRE_AUTH` | 403 | Anonymous save attempt |
| `SCHEDULE_REQUIRES_AUTH` | 403 | Anonymous schedule create/mutate/manual-run attempt |
| `REPORTS_REQUIRE_AUTH` | 403 | Anonymous run attempt when `allow-anonymous=false` |
| `INVALID_SQL` | 422 | Carries `violations[]`; denied-column tokens are never included (§5) |
| `INVALID_NAME` | 400 | Blank or > 120 characters |
| `INVALID_REQUEST` | 400 | Missing/invalid schedule `kind`, missing payload, or missing id |
| `INVALID_SCHEDULE` | 400 | Invalid cron (e.g., 6-field), invalid preset, or violates `min-interval` / past `runAt` |
| `INVALID_TIMEZONE` | 400 | Not a supported IANA region or `UTC` |
| `SQL_TOO_LARGE` | 400 | Over 16 MiB |
| `RESERVED_IDEMPOTENCY_KEY` | 400 | `Idempotency-Key` starts with `sched:` |
| `DUPLICATE_SAVED_QUERY` | 409 | Edit collides with another favorite of yours |
| `SCHEDULE_DUPLICATE` | 409 | Identical schedule definition already exists on this saved query |
| `SCHEDULE_NAME_TAKEN` | 409 | Schedule name already exists on this saved query |
| `SCHEDULE_LIMIT` | 409 | Saved query reached `nabeh.report.schedule.max-per-query` |
| `INVALID_CURSOR` | 400 | Malformed pagination cursor |
| `INVALID_NOTIFICATION_EMAIL` | 400 | Missing email when enabling email notifications, invalid syntax, CR/LF, or disallowed domain |
| `INVALID_NOTIFICATION_EVENT` | 400 | Unknown schedule notification event (allowed: `READY`, `FAILED`, `PAUSED`) |
| `CUSTOM_RECIPIENT_NOT_ALLOWED` | 403 | Custom recipient email submitted when `nabeh.notification.email.allow-custom-recipient=false` |
| `UNSUPPORTED_FORMAT` | 400 | e.g. `xlsx` without POI |
| `TOO_MANY_ACTIVE_REPORTS` / `QUEUE_FULL` | 429 | Report admission limits |
| `QUEUE_UNAVAILABLE` | 503 | `Retry-After: 5` |

---

## 3. Data model

Table `nabeh_saved_queries` with a unique key on
`(tenant_id, actor_id, sql_hash)` and a listing index on
`(tenant_id, last_used_at, saved_query_id)`.

Run-state columns are **never** taken from an edit payload: `last_used_at`,
`last_run_at`, `last_report_id`, `last_run_by`, `last_run_status`,
`last_error_code`, `last_error_message` are only written by the runner (queued)
and the tracker (ready / failed / rejected). Deleting or losing a report row
clears `last_report_id`; a stale `QUEUED`/`GENERATING` run is marked
`FAILED / WORKER_RESTARTED` at startup while keeping the link.

A saved query can have many named schedules in `nabeh_schedules`. Each row is
either `ScheduleKind.ONCE` (a local wall time `yyyy-MM-dd'T'HH:mm[:ss]`
interpreted in an IANA timezone, strictly in the future) or
`ScheduleKind.RECURRING` (presets `DAILY`, `WEEKDAYS`, `WEEKLY`, `MONTHLY` days
1–28, or a five-field cron expression; six-field expressions with seconds are
rejected). Each schedule stores its own output format (`csv` or `xlsx`). The
favorite's `format` is only for a manual Run. `nabeh_schedule_runs` records slot
outcomes (`ADMITTED`, `SKIPPED_OVERLAP`, `SKIPPED_CAP`, `SKIPPED_QUEUE`,
`REJECTED`, `INVALID_CRON`) for those rows. `nabeh_reports.origin` is
`QUESTION`, `SAVED`, or `SCHEDULE`.

The creator adds a schedule from the Saved card. The Scheduled page lists
every schedule. The ticker, one thread in the process (`nabeh-schedule-tick`),
claims due rows and admits them as the creator with origin `SCHEDULE`; it never
re-plans with an LLM. Lifecycle events (`REPORT_READY`, `REPORT_FAILED`,
`SCHEDULE_PAUSED`) enqueue in-app notifications (enabled by default) and optional
SMTP outbox emails configured per schedule — see
[notifications.md](notifications.md). Recurring runs keep a
configurable minimum interval (`nabeh.report.schedule.min-interval`, default
1 hour). A `ONCE` schedule runs at its time, including after downtime, and then
turns off (transient `SKIPPED_OVERLAP` / `SKIPPED_CAP` / `SKIPPED_QUEUE` slots
restore `ONCE` so it retries on a later tick).
`nabeh.report.schedule.enabled=false` stops new fires and leaves the rows in
place. Do not set `nabeh.report.startup-fail-orphans=false` while the ticker
is on; startup refuses that pair.

`nabeh.report.schedule.max-per-query` (default 20) caps creates. A recurring
schedule pauses after `nabeh.report.schedule.failure-pause-threshold` (default 5)
guard, schema, or unsupported-format failures in a row. A `ONCE` schedule pauses
on the first of those failures. Editing the saved SQL does not clear a
schedule's failure streak.

With the in-memory metadata store, schedules fire only inside this process and
are lost on restart. With JDBC, `JdbcScheduleRepository.claimDue` uses an
atomic compare-and-set update on `next_fire_at` paired with a deterministic
`sched:<scheduleId>:<slot>` idempotency key so multiple tickers will not
double-fire; full multi-pod report execution requires JDBC metadata plus shared
S3 storage (local report storage remains single-node only).

Properties are under `nabeh.report.schedule.*` — see
[configuration.md](configuration.md#async-reports-nabehreport).

---

## 4. User interface

- **Save**: a star next to **Copy** on any generated-SQL card opens a dialog —
  name (prefilled from the answer text, editable), an optional
  *Include all rows — remove LIMIT n* checkbox (shown only for a plain trailing
  `LIMIT`), and the live-data note. On paginated or `"more"` continuation cards,
  the dialog always binds to `pagination.rootSql` and `pagination.rootQuestion`
  (never saving `OFFSET` SQL or `"more"` text) and defaults *Include all rows*
  from `!pagination.explicitRowLimit` so explicit `"Top N"` queries retain
  `LIMIT N` by default. The star is hidden when `canSave` is false.
- **Panel**: the left rail **Saved** button opens the Saved panel in the
  collapsible context sidebar with the server-filtered list (250 ms debounce
  over name and creator), format pill, creator (`you` when yours), last-run tag
  with relative time (`last run by alice` when someone else ran it), and a red
  **Needs attention** tag with the sanitised reason when the latest attempt failed
  on the SQL itself.
- **Scheduled page**: the left rail **Scheduled** button opens the full
  Schedules management page with search, pause/resume toggles, manual **Run now**,
  email notification indicators (envelope icon), create/edit schedule dialogs
  (including the **Email notifications** section for opting in to Email alerts,
  recipient preview/override, and `READY`/`FAILED`/`PAUSED` triggers), the
  run-history modal, and the always-on **Navbar Notification Center** bell popover.
- **Actions**: **Run** (opens a format dialog, preselected to the favorite's
  format, then queues a report and opens the Reports panel), **Copy SQL**
  (disabled with the redaction notice when withheld), and for the creator only
  an overflow menu (**Rename** / **Edit SQL** / **Schedule**) and **Delete** with confirmation.
  Non-creators see a `created by …` label instead of disabled buttons.
- **Edit dialog**: name, format, and a monospace SQL textarea. A `422` renders
  the violations inline under the field.
- **Reports backlink**: a report produced from a favorite shows
  *from «name»* under the question; the link opens the Saved panel pinned to
  that favorite (`?id=`, separate from `q`). If the favorite was deleted, the
  report keeps the snapshot name and the panel shows a notice.
- **Sharing banner**: when the tenant is blank the panel is
  deployment-wide and says so: *Saved queries are visible to everyone on this
  deployment.*

Accessibility: buttons carry `aria-label`s, the result count is announced via
`aria-live`, truncated SQL previews expose the full text through `title`,
user text uses `dir="auto"`, and status colour is always paired with tag text.

---

## 5. Security & privacy

- **Creator-only mutation**: rename, edit, and delete require
  `actor_id = caller`; cross-tenant reads are excluded at the repository.
- **Column redaction**: each read applies the AST-only guard to the stored SQL
  and caches the verdict per `(sql_hash, model_version)`. If the statement now
  violates `COLUMN_DENIED`/`STAR_SELECT_DENIED`, a **non-creator** gets
  `sql = null, sqlRedacted = true` — and any caller running it receives only
  the violation **code** with a generic message, never the column token,
  because any tenant user may run a favorite. The creator always sees their own
  SQL.
- **`q` never searches `sql_text`**, so filtering cannot probe redacted
  statements.
- **`last_error_message`** stores only sanitised violations (`code`, plus a
  parenthesised token for non-sensitive identifiers) — never denied-column
  names.
- **Anonymous exposure**: with a blank tenant the library is deployment-wide,
  and anonymous visitors can read and run favorites when reports allow
  anonymous. This is deliberate and surfaced by the drawer banner.

---

## 6. Operational notes

- **Favorites survive restarts** with the JDBC store; with memory the startup
  warning above is your signal.
- Startup reconciliation (`reconcileLastRuns`) marks orphaned runs failed after
  `recoverStale → sweepExpired`, so the UI never shows a favorite stuck on a
  report that no longer exists.
- List reads are bounded: `limit` defaults to 50 and is clamped to 100 — a page
  size, not a cap.
- Never log raw SQL at INFO or above; log the saved-query id and error code.
- Schedule properties live under `nabeh.report.schedule.*` — see
  [configuration.md](configuration.md#async-reports-nabehreport). The rest of
  the favorite feature has no keys of its own.

---

## 7. Tests

`SavedQueryServiceTest` (dedupe, limits, creator rules, redaction cache,
reconciliation), `NabehSavedQueryControllerTest` (status codes, sanitised
violations, run payload), `NabehSavedQueryAutoConfigurationTest` (store
selection, startup warning, runner order), `ScheduleCompilerTest`,
`ScheduleServiceTest`, `InMemorySavedQueryRepositoryTest`,
`JdbcSavedQueryRepositoryTest`, `InMemoryScheduleRepositoryTest`,
`JdbcScheduleRepositoryTest`, and `saved-query.service.spec.ts` for the
Angular client.
