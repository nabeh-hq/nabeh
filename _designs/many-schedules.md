# Many schedules per saved query

| | |
|---|---|
| **Status** | Proposed |
| **Version** | 0.3 |
| **Date** | 2026-11-06 |
| **Audience** | Implementers of the schedule store, the ticker, and the Angular schedule page |
| **Supersedes** | In [`scheduled-reports.md`](scheduled-reports.md): D1 (schedule columns on the favorite), the format half of FR2, NG7 (no second navigation entry), `PATCH /{id}/schedule` as the only write, and §9 (chip, drawer, read-only format line, "Open" jumps to the Reports list) |
| **Does not supersede** | The rest of [`scheduled-reports.md`](scheduled-reports.md) (ticker, misfire coalesce, pause, reserved `sched:` prefix, creator identity, TTL), [`saved-queries.md`](saved-queries.md) D14 for **manual** runs, [`report-generation.md`](report-generation.md), `SqlGuard`, `CallerScope` |

### Revision History

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-11-06 | Initial design. Grounded in `ScheduleService.fire`, `nabeh_saved_queries.schedule_*`, `nabeh_schedule_runs`, and the Scheduled rail panel. |
| 0.2 | 2026-11-06 | Each schedule has an editable name. The single-schedule columns, API, and UI are removed with no data copy. |
| 0.3 | 2026-11-06 | A schedule is either one run at an absolute time or a recurring cron. |

---

## 1. Summary

A saved query stays one named SQL statement. It can carry **many schedules**. Each schedule has its own name, its own file format, and one of two clocks: **once**, at an absolute time, or **recurring**, on a cron. The morning CSV, the Monday workbook, and a single year-end export are three rows, not three copies of the SQL.

The Scheduled rail item opens a **full-screen page**, the same kind of main view as Catalog. The page is a table of schedules. Selecting a row shows that schedule's runs. A run that produced a file opens a **dialog for that one report**: its facts and a Download button. The dialog does not list other reports.

Manual **Run** on a saved query is unchanged. It still uses the format stored on the favorite ([`saved-queries.md`](saved-queries.md) D14) and the run dialog. The clock never reads that field.

```mermaid
flowchart LR
  Page[Schedule page<br/>table] --> Sch[(nabeh_schedules<br/>name · once or cron · format)]
  Sch --> Query[(nabeh_saved_queries<br/>name · sql)]
  Tick[nabeh-schedule-tick] --> Sch
  Tick --> Admit[admitSavedQuery<br/>schedule.format]
  Admit --> File[(One report)]
  Page --> Runs[nabeh_schedule_runs]
  Runs --> Dialog[Report dialog<br/>this file only · Download]
  Page --> Saved[Saved panel<br/>pinned query]
```

---

## 2. Problem

| Capability | Today | This design |
|---|---|---|
| How many clocks | One. `schedule_cron` and the other `schedule_*` columns sit on `nabeh_saved_queries`. `PATCH /{id}/schedule` replaces that definition | Many. A child row per clock. The columns, that route, and the card UI are deleted. Existing clocks are not copied |
| Name | The saved query's name is the only label | Each schedule has its own name, edited in the schedule dialog |
| When it runs | A five-field cron only. The compiler rejects an expression that fires once | **Once** at an absolute time, or **recurring** on a cron |
| File format of a scheduled run | `ScheduleService.fire` passes `favorite.format()` | `schedule.format`. Editing the favorite's format leaves existing schedules alone |
| Where schedules are shown | A side panel of saved-query cards, one card per query that has a cron | A full-screen table of schedules |
| Last run | A line on the card. The link opens the Reports list and highlights the file | A cell in the table, and a run row, both opening one report dialog |
| Runs | Last 10 inside the schedule dialog, keyed only by `saved_query_id` | A runs table for the selected schedule |
| Saved query | The card *is* the query | The schedule row links to the saved query |

---

## 3. Goals and non-goals

### 3.1 Goals

- **FR1 — Many schedules.** The creator of a saved query can add, edit, and delete more than one schedule on it. Each has its own name, timezone, enabled/paused state, format, and kind: once or recurring.
- **FR2 — Format belongs to the schedule.** A due slot calls `admitSavedQuery` with `schedule.format` and `schedule.timezone`. The favorite's `format` is not read.
- **FR2a — Once.** The creator picks a date and time in a timezone. The schedule fires that instant once, then turns off. The row stays so its run and file remain.
- **FR2b — Recurring.** The creator picks a preset or a five-field cron, as today. The minimum gap and misfire coalesce apply only to this kind.
- **FR3 — Full-screen schedule page.** The Scheduled rail item opens a main view, not the side panel. The view is a table of schedules the caller can see.
- **FR4 — Runs for one schedule.** Clicking the schedule name opens a dialog of that schedule's history, paged like the schedule list. Outcomes stay the words already used (Ready, Running, Skipped, Failed).
- **FR5 — Link to the saved query.** The query name in the table opens the Saved panel with that query pinned.
- **FR6 — One-report dialog.** A run with a visible `reportId` opens a dialog that shows only that report and offers Download. It does not open the Reports list.
- **FR7 — Single-schedule path is gone.** Favorite schedule columns, `SavedQuery.schedule`, `PATCH /{id}/schedule`, `GET /{id}/schedule/runs`, `scheduled=true`, and the Scheduled card list are deleted in the same change. Nothing reads or writes them.

### 3.2 Non-goals

- **NG1** A second SQL statement per schedule. Every schedule of a query runs that query's current `sql_text`.
- **NG2** Changing manual Run. The run dialog and `SavedQuery.format` stay the path for a person clicking Run.
- **NG3** Email, Slack, or webhooks. Unchanged from [`scheduled-reports.md`](scheduled-reports.md) NG1.
- **NG4** Scheduling a chat question that has not been saved.
- **NG5** Parameters inside the SQL.
- **NG6** A schedule owned by someone other than the saved query's creator.
- **NG7** Replacing the Reports drawer. It still lists every file the caller owns. This dialog is an additional, single-file view.
- **NG8** Keeping clocks that were stored on the favorite. There is no copy from `schedule_cron` into `nabeh_schedules`, and old `nabeh_schedule_runs` rows are dropped.

---

## 4. Decisions

| # | Decision | Rejected | Why |
|---|---|---|---|
| D1 | A new `nabeh_schedules` table, many rows per `saved_query_id` | Keep the columns and add `schedule_2`; a JSON array on the favorite | The ticker, the pause streak, and the history already want one identity per clock. Columns cannot grow. |
| D2 | Format is a column on `nabeh_schedules` | Keep using `favorite.format()`; a format override only in the dialog that is not stored | Two clocks on one query exist so one can be CSV and another XLSX. A later edit of the favorite must not retarget both. |
| D3 | Creating a schedule **seeds** the format control from the favorite's format when that format is still available, otherwise from `nabeh.report.default-format` | Force the user to pick with no default; always copy and then keep them linked | The first schedule should match what Run would have used. After save, the two values diverge. |
| D4 | Overlap is per schedule | Keep today's rule: skip when any `SCHEDULE` report for the favorite is still active | CSV and XLSX of the same SQL are allowed to run together. A second slot of the *same* schedule still skips. |
| D5 | Idempotency key `sched:{scheduleId}:{slot}` | Keep `sched:{savedQueryId}:{slot}` | Two schedules can share a `next_fire_at`. The saved-query id would make the second admission return the first report. |
| D6 | The schedule page is a main view, like Catalog (`layout.view() === 'scheduled'`) | Keep the side panel of cards; a wide drawer | The user asked for a full-screen window with a table and a runs list. A 320px panel cannot hold both. |
| D7 | "Open" on a run shows one report in a dialog and downloads from there | Keep opening the Reports drawer and highlighting a card | The drawer is a paged list of every file. The run needs its own file and a download, with no other rows. |
| D8 | Cap `nabeh.report.schedule.max-per-query`, default 20 | No cap, matching saved-queries D15 | A favorite is a row. A schedule admits a report. Twenty schedules on one statement is the bound; operators can raise it. |
| D9 | Duplicate definition is rejected: recurring is `(saved_query_id, cron, timezone, format)`; once is `(saved_query_id, run_at, format)` | One unique index on nullable `cron`; allow two identical clocks | Two identical rows would admit the same file twice. A different format, time, or cron is a different schedule. Nullable cron cannot be the unique key: MySQL treats each NULL as distinct. |
| D10 | For **recurring**, pause, misfire coalesce, and the minimum interval stay as in [`scheduled-reports.md`](scheduled-reports.md), per schedule. Creator identity stays for both kinds | Apply the one-hour gap to a single fire; replay a missed once | A once has no second occurrence to measure. A missed once still runs one time when the ticker returns. |
| D11 | Delete the single-schedule mechanism. Drop `schedule_cron`, `schedule_enabled`, `schedule_timezone`, `next_fire_at`, `consecutive_failures`, and `paused_reason` from `nabeh_saved_queries`, drop `idx_nabeh_saved_queries_due`, and recreate `nabeh_schedule_runs` with `schedule_id`. No data copy | Leave the columns in place; copy each cron into one schedule row | The product is many named schedules. A compatibility path would keep a second model alive. Existing clocks and run history are discarded |
| D12 | Deleting a saved query deletes its schedules and their run rows. Reports already generated stay until TTL | Keep orphan schedules; delete the report files immediately | An orphan schedule would fire SQL that no longer exists. The file the user already downloaded follows the normal report TTL |
| D13 | Name is required, 1–120 characters after trim, unique per saved query, and editable without changing the clock | Derive the label only from the cron summary; share the saved query's name | Two schedules on one query need labels a person chooses ("Morning CSV", "Year-end"). Renaming must not reset the pause streak or move `next_fire_at` |
| D14 | Kind is `ONCE` or `RECURRING` on the row. Once stores `run_at` (UTC) and a null cron. Recurring stores a five-field cron and a null `run_at`. The ticker claims both through `next_fire_at` | A second table for one-shot jobs; encode once as a cron that never repeats | One claim query, one page, one dialog. Cron cannot express "at this instant and then stop" without a follow-up write, which is what once does explicitly |
| D15 | Once turns off when a report is **admitted**. Overlap, cap, and queue skips put `next_fire_at` back so the same instant is tried again. The first `QUERY_REJECTED`, `SQL_SCHEMA_MISMATCH`, or `UNSUPPORTED_FORMAT` pauses a once immediately | Wait for the report to become READY before turning off; use the five-failure streak for a single fire | A second tick after admission would create a second file. A guard failure will not succeed a minute later. Transient pressure should not consume the only slot |

---

## 5. Data model

### 5.1 `nabeh_schedules`

```sql
CREATE TABLE IF NOT EXISTS nabeh_schedules (
    schedule_id           VARCHAR(64)  PRIMARY KEY,          -- sch-{uuid}
    saved_query_id        VARCHAR(64)  NOT NULL,
    tenant_id             VARCHAR(64)  NOT NULL DEFAULT '',
    actor_id              VARCHAR(255) NOT NULL,             -- copied from the favorite's creator
    name                  VARCHAR(120) NOT NULL,             -- edited by the creator
    format                VARCHAR(16)  NOT NULL,             -- csv | xlsx
    kind                  VARCHAR(16)  NOT NULL,             -- ONCE | RECURRING
    cron                  VARCHAR(64)  NULL,                 -- five-field; NULL when ONCE
    run_at                TIMESTAMP    NULL,                 -- UTC instant; NULL when RECURRING
    definition_key        VARCHAR(200) NOT NULL,             -- duplicate identity, §5.1
    timezone              VARCHAR(64)  NOT NULL,             -- IANA id
    enabled               BOOLEAN      NOT NULL,
    next_fire_at          TIMESTAMP    NULL,                 -- UTC; NULL when off or paused
    consecutive_failures  INTEGER      NOT NULL DEFAULT 0,
    paused_reason         VARCHAR(32)  NULL,                 -- CONSECUTIVE_FAILURES | INVALID_CRON
    last_run_at           TIMESTAMP    NULL,
    last_report_id        VARCHAR(64)  NULL,
    last_outcome          VARCHAR(32)  NULL,
    created_at            TIMESTAMP    NOT NULL,
    updated_at            TIMESTAMP    NOT NULL
);
```

`TIMESTAMP` is `TIMESTAMP(6)` on MySQL/MariaDB, matching `nabeh_saved_queries`.

Indexes, created the same way as `idx_nabeh_saved_queries_due` (inline on MySQL, `CREATE INDEX IF NOT EXISTS` elsewhere):

```sql
CREATE INDEX IF NOT EXISTS idx_nabeh_schedules_due
    ON nabeh_schedules (enabled, next_fire_at);

CREATE INDEX IF NOT EXISTS idx_nabeh_schedules_query
    ON nabeh_schedules (saved_query_id, created_at, schedule_id);

CREATE UNIQUE INDEX IF NOT EXISTS uq_nabeh_schedules_definition
    ON nabeh_schedules (saved_query_id, definition_key);

CREATE UNIQUE INDEX IF NOT EXISTS uq_nabeh_schedules_name
    ON nabeh_schedules (saved_query_id, name);
```

`definition_key` is written by the service, not by the client:

- Recurring: `R|{cron}|{timezone}|{format}`
- Once: `O|{run_at epoch millis}|{format}`

A check constraint rejects a row that sets both clocks or neither:

```sql
CHECK (
    (kind = 'RECURRING' AND cron IS NOT NULL AND run_at IS NULL)
    OR (kind = 'ONCE' AND cron IS NULL AND run_at IS NOT NULL)
)
```

`enabled`, `paused_reason`, and `next_fire_at` keep the three states from [`scheduled-reports.md`](scheduled-reports.md) §5.1 (on, off, paused). A once that has been admitted adds a fourth display state, **Ran**: `kind = ONCE`, `enabled` false, `paused_reason` null, and `last_outcome = ADMITTED`. That state is derived. It is not a stored enum.

`last_report_id` is the latest admitted file for **this schedule**. It is cleared when that report is deleted or expires, the same way a favorite hides `lastReportId` from a caller who cannot open the file. It is not overwritten by a manual Run of the saved query.

`name` uses the same trim and length rule as a saved query name (`INVALID_NAME` when empty or longer than 120). Uniqueness is per saved query, after trim. "Morning CSV" on two different queries is allowed. Two schedules of one query cannot share a name.

`SavedQuery.schedule` and `ScheduleSummary` are deleted. The saved-query list payload carries `scheduleCount` instead. `GET /api/saved-queries?scheduled=true` is removed.

### 5.2 `nabeh_schedule_runs`

The table is recreated. Old rows are not kept. `schedule_id` is `NOT NULL` from the first statement:

```sql
CREATE TABLE nabeh_schedule_runs (
    run_id          VARCHAR(64)  PRIMARY KEY,
    schedule_id     VARCHAR(64)  NOT NULL,
    saved_query_id  VARCHAR(64)  NOT NULL,
    tenant_id       VARCHAR(64)  NOT NULL DEFAULT '',
    actor_id        VARCHAR(255) NOT NULL,
    scheduled_for   TIMESTAMP    NOT NULL,
    fired_at        TIMESTAMP    NOT NULL,
    outcome         VARCHAR(32)  NOT NULL,
    report_id       VARCHAR(64)  NULL,
    error_code      VARCHAR(32)  NULL,
    error_message   TEXT         NULL
);

CREATE INDEX idx_nabeh_schedule_runs_history
    ON nabeh_schedule_runs (schedule_id, scheduled_for, run_id);
```

History queries filter on `schedule_id`. `saved_query_id` is stored so deleting a saved query can delete the runs of every one of its schedules in one statement. Retention stays `nabeh.report.schedule.history-size` (30) **per schedule**.

### 5.3 Columns removed from `nabeh_saved_queries`

`CREATE TABLE` and `REQUIRED_COLUMNS` no longer include:

```text
schedule_cron, schedule_enabled, schedule_timezone,
next_fire_at, consecutive_failures, paused_reason
```

`idx_nabeh_saved_queries_due` is dropped with them. `format` stays on the favorite for manual Run and the Edit dialog.

When `initialize-schema` is true, startup drops those columns and that index if they exist, drops `nabeh_schedule_runs` if it exists without `schedule_id`, then creates §5.1 and §5.2. It does not insert schedule rows from the old columns. When `initialize-schema` is false, `verifySchema()` fails fast and prints the `ALTER TABLE … DROP COLUMN` statements plus the new `CREATE TABLE`. A database that still has the old columns does not pass verification.

---

## 6. Lifecycle

### 6.1 Fire

`ScheduleTicker` is unchanged: one thread, fixed delay, `ScheduleService.tick`. The claim query reads `nabeh_schedules` where `enabled` is true and `next_fire_at <= now`. Both kinds use that predicate.

**Recurring claim.** Compare-and-set replaces `next_fire_at` with the next cron occurrence, as today's claim does. Misfire coalesce still keeps at most one catch-up slot, then jumps to the next future occurrence. The minimum interval was already enforced at save time.

**Once claim.** Compare-and-set sets `enabled = false` and `next_fire_at = NULL` where `schedule_id` and `next_fire_at` still match. There is no following occurrence. If the process then skips for overlap, cap, or a full queue, it writes `enabled = true` and the same `next_fire_at` back before returning. A crash in that window leaves the once off; the creator turns it on with a new future time. A once whose `next_fire_at` is already in the past, because the process was down, fires that one slot and then turns off. It does not look for a later cron occurrence.

For each claimed row, reload the saved query. If the query is gone, delete the schedule and return. If the schedule is gone or no longer the claimed slot, return. Then:

1. Overlap: if this **schedule** already has a `SCHEDULE` report in `QUEUED` or `GENERATING`, insert `SKIPPED_OVERLAP` and do not admit. Another schedule of the same query does not count. A skipped once is restored as above.
2. Guard-validate the favorite's current SQL, as today.
3. `admitSavedQuery` with `schedule.format`, `schedule.timezone`, idempotency key `sched:{scheduleId}:{slot}`, and `ReportOrigin.SCHEDULE`. The slot is the claimed `next_fire_at`. The snapshot still carries `savedQueryId`, the saved query's name, and `sql`.
4. Recurring pause rules are unchanged ([`scheduled-reports.md`](scheduled-reports.md) FR6). A once pauses on the first `QUERY_REJECTED`, `SQL_SCHEMA_MISMATCH`, or `UNSUPPORTED_FORMAT`, and its `next_fire_at` stays null. Sibling schedules are left on.

### 6.2 Run now

`POST /api/schedules/{scheduleId}/run` admits one report with that schedule's format and timezone. It does not take a format in the body. It uses a caller-supplied idempotency key that must not start with `sched:`. It does not move `next_fire_at` and it does not turn a once off. Run now is an extra file, not the scheduled slot. It still writes a history row (`ADMITTED`, or the same skip and reject outcomes as a tick) and updates `last_run_at`, so the runs table shows the click. It does not pause the schedule and it does not clear the failure streak.

### 6.3 Edit and delete

- Editing the saved query's SQL changes what every one of its schedules will run next. Their name, format, kind, and clock stay.
- Editing a schedule's name writes only `name` and `updated_at`. It does not reset `consecutive_failures` and does not move `next_fire_at`.
- Editing the clock recompiles that row. A recurring edit follows today's patch: a new cron, and `consecutive_failures` resets when the row is turned on. A once edit stores the new `run_at` only when that instant is still in the future. Turning a **Ran** once back on requires a new future `run_at`. Switching kind clears the other clock (`cron` or `run_at`) and rebuilds `definition_key`.
- Deleting a schedule deletes its run rows and clears `next_fire_at` so a tick cannot claim it. Reports it already produced stay.
- Deleting a saved query deletes its schedules and their run rows in the same operation as the favorite delete.

### 6.4 Removing the single schedule

The claim path reads `nabeh_schedules` only. `DueSchedule` carries `scheduleId`, `name`, and `format` from that row. `ScheduleCompiler.slotKey` uses `scheduleId`.

Delete with the column drop:

- `ScheduleSummary` and the `schedule` field on `SavedQuery`
- `PATCH /api/saved-queries/{id}/schedule` and `GET /api/saved-queries/{id}/schedule/runs`
- the `scheduled` query parameter on the saved-query list
- `scheduledOnly` and the scheduled card layout in the Saved drawer, including the last-run link that opens the Reports list

The in-memory store drops the schedule fields on its saved-query map and keeps schedules in their own map. It does not copy the old fields across.

---

## 7. REST API

Registered only when `nabeh.report.enabled=true`. When `nabeh.report.schedule.enabled=false` the routes still exist and the page can still edit definitions; `tick` does not run. `scheduling` on capabilities stays the flag that shows the rail item.

`PATCH /api/saved-queries/{id}/schedule` and `GET /api/saved-queries/{id}/schedule/runs` are removed. `POST /api/saved-queries/schedule/preview` stays, and gains `format`.

Base path `${nabeh.web.path:/nabeh}/api`.

| Method | Path | Who | Response |
|---|---|---|---|
| `GET` | `/schedules?q=&savedQueryId=&page=&size=` | anyone who can list saved queries | `200` `{items, page, size, total, totalPages, nextCursor}` |
| `POST` | `/saved-queries/{id}/schedules` | creator | `201` schedule |
| `PATCH` | `/schedules/{scheduleId}` | creator | `200` schedule |
| `DELETE` | `/schedules/{scheduleId}` | creator | `204` |
| `POST` | `/schedules/{scheduleId}/run` | creator | `202` report status |
| `GET` | `/schedules/{scheduleId}/runs?page=&size=` | creator | `200` `{items, page, size, total, totalPages}` |
| `POST` | `/saved-queries/schedule/preview` | authenticated | `200` preview, no write |
| `GET` | `/reports/{reportId}` | report actor | `200` one report, already implemented |

`q` matches the schedule name, the saved query name, and the schedule summary. `savedQueryId` restricts the page to one query (the link from a Saved card). `page` is zero-based and `size` defaults to 20, clamped to `1..100` (`limit` is the same clamp when `size` is omitted). The response includes `total` and `totalPages`. `cursor` is still `(created_at, schedule_id)` and, when present, selects the window after that row.

### Schedule resource

```json
{
  "scheduleId": "sch-7c2a",
  "savedQueryId": "sq-11ab",
  "savedQueryName": "Active shippers",
  "name": "Morning CSV",
  "format": "csv",
  "kind": "RECURRING",
  "enabled": true,
  "paused": false,
  "pausedReason": null,
  "cron": "0 8 * * *",
  "runAt": null,
  "timezone": "Africa/Cairo",
  "summary": "Every day at 08:00",
  "nextFireAt": "2026-11-07T06:00:00Z",
  "consecutiveFailures": 0,
  "lastRunAt": "2026-11-06T06:00:02Z",
  "lastReportId": "rep-534b",
  "lastOutcome": "ADMITTED",
  "mine": true
}
```

`name` is the creator's label. `summary` is produced, not stored: the cron sentence for a recurring schedule, or `Once at {local date and time}` for a once. `completed` is not a field; the client treats a once as Ran when `enabled` is false, `paused` is false, and `lastOutcome` is `ADMITTED`. The ticker runs as the creator, so that caller receives `lastReportId`. Any other reader receives null. `mine` is true when the caller is the creator.

A once resource looks the same with `"kind": "ONCE"`, `"cron": null`, and `"runAt": "2026-12-31T06:00:00Z"`. `runAt` in the resource is UTC. `nextFireAt` equals `runAt` while the once is still on.

### Create and patch body

Recurring:

```json
{
  "name": "Monday workbook",
  "enabled": true,
  "format": "xlsx",
  "kind": "RECURRING",
  "timezone": "Africa/Cairo",
  "preset": "WEEKDAYS",
  "time": "08:00",
  "daysOfWeek": ["MON", "TUE", "WED", "THU", "FRI"],
  "dayOfMonth": null,
  "cron": null,
  "runAt": null
}
```

Once:

```json
{
  "name": "Year-end",
  "enabled": true,
  "format": "csv",
  "kind": "ONCE",
  "timezone": "Africa/Cairo",
  "runAt": "2026-12-31T08:00:00",
  "preset": null,
  "cron": null
}
```

`kind` is required on create. A non-blank `cron` on a recurring body is advanced mode and the preset fields are ignored, as today. `runAt` on a once body is a local date-time with no offset, interpreted in `timezone`, then stored as UTC. A recurring body must not include `runAt`. A once body must not include `cron` or a preset. `name` and `format` are required on create. On patch, a missing `name`, `format`, or `kind` keeps the stored value. Allowed formats are the ones `GET /api/reports/capabilities` already advertises (`csv`, and `xlsx` when POI is present).

Preview ignores `name` and takes the same clock fields. Its response returns `kind`, `summary`, and `nextFireAt`. The create dialog uses `summary` to prefill the name until the person edits that field.

### Runs

`page` is zero-based. `size` defaults to 20 and is clamped to `1..100` (`limit` is that size when `size` is omitted). Newest `scheduled_for` first. A non-creator receives `403`.

```json
{
  "page": 0,
  "size": 20,
  "total": 1,
  "totalPages": 1,
  "items": [
    {
      "runId": "sr-1c0e",
      "scheduleId": "sch-7c2a",
      "scheduledFor": "2026-11-06T06:00:00Z",
      "firedAt": "2026-11-06T06:00:03Z",
      "outcome": "ADMITTED",
      "reportId": "rep-534b",
      "reportStatus": "READY",
      "errorCode": null,
      "errorMessage": null
    }
  ]
}
```

`reportId` is present only when the caller owns that report and it is not deleted or expired. `reportStatus` is a live read.

### Errors

RFC 7807, same advice class as saved queries.

| Code | HTTP | When |
|---|---|---|
| `SCHEDULE_REQUIRES_AUTH` | 403 | Anonymous create, patch, delete, run, preview, or history |
| `SAVED_QUERY_FORBIDDEN` | 403 | Non-creator |
| `SAVED_QUERY_NOT_FOUND` | 404 | Unknown saved query |
| `SCHEDULE_NOT_FOUND` | 404 | Unknown schedule |
| `SCHEDULE_LIMIT` | 409 | This query already has `max-per-query` schedules |
| `SCHEDULE_DUPLICATE` | 409 | Same query and the same `definition_key` |
| `SCHEDULE_NAME_TAKEN` | 409 | Same query already has a schedule with that name |
| `INVALID_NAME` | 400 | Name empty or longer than 120 characters |
| `INVALID_SCHEDULE` | 400 | Cron or preset rules, a once time that is not in the future, or a body that mixes both clocks |
| `INVALID_TIMEZONE` | 400 | Not a `ZoneId` |
| `UNSUPPORTED_FORMAT` | 400 | Format missing, unknown, or not on the classpath |
| `RESERVED_IDEMPOTENCY_KEY` | 400 | Client key starts with `sched:` |

---

## 8. UI

English chrome, `dir="auto"` on the schedule name and the saved-query name. The Scheduled rail item stays, shown when `capabilities.scheduling` is true. It sets `layout.view` to `scheduled` and closes the side panel. The scheduled card list is deleted, not hidden.

The page title is **Schedules**. A one-line description: "Each row runs one saved query once, or on a repeating clock, and writes one file format."

### 8.1 Table

One row per schedule. Columns:

| Column | Content |
|---|---|
| Name | The schedule's `name` |
| State | On, Off, Paused, or Ran |
| Kind | Once or Recurring |
| When | `summary` (`Every day at 08:00`, or `Once at 31 Dec 2026, 08:00`) |
| Saved query | The query name as a link. Click pins that id and opens the Saved panel |
| Format | `CSV` or `XLSX` |
| Timezone | IANA id |
| Next run | `nextFireAt` in the schedule timezone, or an em dash when off, paused, or already ran |
| Last run | `lastRunAt` plus the outcome word. When `lastReportId` is set, the time is a button that opens the report dialog |
| Actions | **Run now**, **Edit**, **Delete**, creator only |

A filter field matches `q`. Empty: "Nothing is scheduled." and a pointer to add one from a saved query. Loading and error use the same copy pattern as the Saved panel.

The Saved card no longer shows a single schedule chip. It shows `scheduleCount` as "2 schedules" (or "1 schedule"). That text is a link to this page with `savedQueryId` set. **Schedule** on the card opens the create dialog with the query fixed, for the creator only.

### 8.2 Runs

Clicking the schedule name opens a dialog titled with that name. The dialog lists `GET /schedules/{id}/runs` in a table with the same pager as the schedule list (`10`, `20`, `50`):

| Scheduled for | Fired | Outcome | Report |
|---|---|---|---|
| time in the schedule zone | time | Ready, Running, Skipped, Failed | **Open** when `reportId` is set |

A schedule with no runs says "Not run yet." The schedule row does not expand.

### 8.3 Create and edit dialog

The dialog (`schedule-dialog`) is the create and edit form for one schedule row. It no longer patches a favorite.

The first field is **Name**. On create it starts as the preview `summary` and keeps following that summary until the person types in the field. On edit it starts as the stored name and is not rewritten when the clock changes. The format select lists `capabilities.formats`, labels unchanged ("Full CSV (.csv)", "Excel (.xlsx)"). On create it starts on the favorite's format when that value is in the list, otherwise the first available format. On edit it starts on the schedule's format.

Under the name, a choice: **Once** or **Recurring**.

- Once shows a date-and-time field and the timezone. The preview sentence is the absolute local time. The note under it says the row runs at that time and then turns off, and that a downtime still produces one file when the server is back. The one-hour gap is not shown.
- Recurring shows Daily, Weekdays, Weekly, Monthly, time, timezone, and advanced cron, plus the gap sentence and the overlap sentence.

The TTL sentence stays for both. Runs open from the schedule name (§8.2). The dialog does not show the favorite's format as a read-only line.

Save on create calls `POST`. Save on edit calls `PATCH`. Delete confirms, then `DELETE`.

### 8.4 Report dialog

Opened from the last-run cell or from **Open** on a run. It loads `GET /api/reports/{reportId}` and renders that object only:

- Schedule name
- Saved query name (the report's existing "from «name»" source)
- Status
- Format, row count, byte size
- Created and expires
- Origin **Scheduled**
- **Download**, which uses the existing report download URL
- **Close**

There is no list, no other report's actions, and no navigation to the Reports panel. If the GET returns 404, the dialog says the file is no longer available and hides Download. The run row stays.

### 8.5 Files

- `layout.service.ts` — view `'scheduled'`, distinct from the chat panel.
- `app.html` — main slot for the schedule page when the view is scheduled. Remove the scheduled branch of the saved-queries drawer slot.
- `schedules-page.component.*` — new. Table, filter, runs.
- `schedule-dialog.component.*` — name field, format field; create versus edit. It writes a schedule row and does not call the deleted favorite patch.
- `schedule-report-dialog.component.*` — new. One report.
- `saved-query.models.ts` — `Schedule` resource with `name`, `scheduleCount` on `SavedQuery`. Delete the single `schedule` object.
- `schedule.service.ts` — list, create, patch, delete, run, runs.
- `rail.component.ts` — `scheduled()` sets the view instead of `scheduledOnly` on the saved-query list.
- `saved-queries-drawer.component.*` — drop the scheduled-card layout. Keep Run, Schedule (create), Edit, Delete on saved cards. Show the count link.

---

## 9. Security

Authorization is the same as today's patch: preview requires a non-anonymous caller; create, patch, delete, run-now, and history require the creator. Hiding the buttons is not the control.

The ticker still copies `actor_id` and `tenant_id` from the favorite onto the schedule at create time, and fires as `new CallerScope(creatorActor, creatorTenant)`. It does not accept an actor from the client.

List returns schedules for saved queries the caller is already allowed to list. `lastReportId` and run `reportId` are stripped unless the caller is the report actor. A colleague can see that a query is scheduled and can see outcome words. They cannot open or download the creator's file.

`sched:` stays reserved on manual report create and on schedule run-now. The key now contains `scheduleId`, and the reserved-prefix check does not change.

Deleting a schedule the caller does not own is `403`, not `404`, when the row exists in the caller's tenant and the caller is not the creator. An id outside the tenant is `404`.

---

## 10. Configuration

```yaml
nabeh:
  report:
    schedule:
      max-per-query: 20   # new; 1..100
```

`enabled`, `tick`, `max-due-per-tick`, `min-interval`, `failure-pause-threshold`, and `history-size` are unchanged. `min-interval` and `failure-pause-threshold` apply to recurring schedules. A once ignores the gap and pauses on the first pause-worthy failure (§6.1). `max-due-per-tick` still caps how many admissions one minute will attempt, across both kinds.

`max-per-query` is enforced on create. Existing rows are not deleted if an operator lowers the number; further creates fail with `SCHEDULE_LIMIT` until the query is under the cap.

---

## 11. Testing

- Create two schedules on one query with different formats. A tick of both admits two reports. The report formats match the schedules, not a later edit of `favorite.format`.
- Two schedules with the same cron, timezone, and format return `SCHEDULE_DUPLICATE`. The same cron with a different format returns 201. Two once schedules at the same instant and format return `SCHEDULE_DUPLICATE`. The same instant with a different format returns 201.
- A once at a future local time is claimed when that instant passes, admits one report, and then has `enabled` false and `next_fire_at` null. A later tick does not admit a second report. Run now on that row still can.
- A once whose instant passed during downtime fires once on the next tick. A once skipped for overlap is due again at the same instant. A once whose SQL is rejected is paused and is not retried every minute.
- A once time that is not in the future, and a body that sends both `cron` and `runAt`, return `INVALID_SCHEDULE`. Turning a Ran once on without a new future time returns `INVALID_SCHEDULE`.
- Two schedules of one query cannot share a name (`SCHEDULE_NAME_TAKEN`). Renaming one does not change its cron, `next_fire_at`, or failure streak. An empty name returns `INVALID_NAME`.
- The 21st create returns `SCHEDULE_LIMIT` at the default cap.
- Overlap: a generating report for schedule A skips A's next slot and still admits schedule B.
- Idempotency: two ticks of one slot produce one report. Two schedules sharing a `next_fire_at` produce two reports.
- After startup, `nabeh_saved_queries` has none of the dropped schedule columns, and a favorite that previously had `schedule_cron` set has no schedule row. `nabeh_schedule_runs` contains only rows written for `nabeh_schedules`.
- `UNSUPPORTED_FORMAT` pauses that schedule only.
- Deleting the saved query removes its schedules and run rows and leaves an already-generated report in place until TTL.
- UI: the schedule page lists rows by name and kind; the saved-query link opens Saved pinned to that query; Open shows one report and Download hits that report's download URL; a run with no `reportId` has no Open button. Edit can change the name. The dialog can switch a row between Once and Recurring.

---

## 12. Implementation order

1. Drop the favorite schedule columns and recreate `nabeh_schedule_runs`. Add `nabeh_schedules`. Delete the claim, DTO, and routes that read the old columns in the same change, so nothing can fire a dropped column.
2. Claim, fire, overlap, and idempotency key on `scheduleId`, `schedule.format`, and the schedule name.
3. REST: list, create, patch, delete, run, runs, including name, kind, and `runAt`.
4. Schedule page, name, kind, and format on the dialog, report dialog, saved-card count. Delete the scheduled card list.
5. Docs in `docs/saved-queries.md`: one query, many named schedules, once or recurring, format on the schedule, and the statement that old clocks are not imported.

---

## 13. Acceptance

- A saved query the caller owns can have a recurring schedule and a once schedule, with different names and formats. Each fire writes a file in that schedule's format.
- A once runs at the chosen absolute time, including after downtime, and does not run again. A recurring schedule keeps its next fire.
- The creator can rename a schedule without changing when it runs.
- The Scheduled rail item fills the main view with a table. The side panel does not list schedules. No route reads a schedule off the saved query.
- Selecting a row shows its runs. Open shows only that run's report, with the schedule name, status, format, size, expiry, and Download.
- The saved-query name on a row opens that query in Saved.
- A database that had `schedule_cron` set comes up with those columns gone and with no schedule row created from them.
