# Scheduled reports: run a saved query on a clock

| | |
|---|---|
| **Status** | Planned — no scheduler code yet |
| **Version** | 0.2 |
| **Date** | 2026-10-30 |
| **Audience** | Implementers of the schedule ticker, the saved-query schedule API, and the Angular schedule dialog |
| **Supersedes** | — |
| **Does not supersede** | [`saved-queries.md`](saved-queries.md), [`report-generation.md`](report-generation.md), the `SqlGuard` contract, `CallerScope`, `denyColumns`, or the `/api/ask` contract |
| **Answers** | The five open questions in [`saved-queries.md`](saved-queries.md) §16 |
| **Superseded in part** | One schedule per favorite, format taken from the favorite, and the schedule drawer in §9 are replaced by [`many-schedules.md`](many-schedules.md). The ticker, pause, misfire, and security rules in this document still apply. |

### Revision History

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-10-30 | Initial design. Grounded in `SavedQueryService.run`, `ReportGenerationService.admitSavedQuery`, the reserved `schedule_*` columns, and the Saved / Reports drawers. |
| 0.2 | 2026-10-30 | Review fixes: timezone id rule, reload-before-fire, pause codes include `UNSUPPORTED_FORMAT`, startup refuses schedules when orphan recovery is off, `INVALID_CRON` run row, `lost_claim` metric, listener ordering, preview cron shape. |

---

## 1. Summary

A saved query is a named SQL statement that already replays to a CSV/XLSX report with no LLM call. This design runs that same path on a clock.

The user attaches a schedule to a favorite they already own. A plain-language dialog (every day, weekdays, weekly, monthly, or a collapsed cron field) stores a five-field cron expression and an IANA timezone on the favorite. Once a minute a ticker claims due favorites and admits each one through `ReportGenerationService.admitSavedQuery` **as the creator**. The file shows up in that person's Reports drawer, under the existing *from «name»* line, tagged **Scheduled**.

The ticker never streams rows and never calls the planner. Streaming, guard re-validation, EXPLAIN, caps, TTL, and storage stay on the report worker that already exists.

```mermaid
flowchart LR
  Dialog[Schedule dialog] --> Row[nabeh_saved_queries<br/>cron · zone · next_fire_at]
  Tick[nabeh-schedule-tick<br/>fixed delay 1m] --> Due[Claim due rows]
  Due --> Skip{Previous scheduled run<br/>still QUEUED or GENERATING?}
  Skip -- yes --> Hist[nabeh_schedule_runs<br/>SKIPPED_OVERLAP]
  Skip -- no --> Admit[admitSavedQuery<br/>as the creator]
  Admit --> Queue[Existing report queue]
  Queue --> Worker[validateAndExplain · stream]
  Worker --> Drawer[Creator's Reports drawer]
  Admit --> Hist
```

---

## 2. Problem

| Capability | Today | This design |
|---|---|---|
| Repeat a known export | Manual **Run** in the Saved drawer | The same run, fired by the clock |
| Stable SQL | `SavedQueryService.run` replays `sql_text`; the worker calls `validateAndExplain`, not `plan` | Unchanged. A schedule never re-asks the LLM |
| Who owns the file | The caller of `POST /{id}/run` | The favorite's creator, reconstructed as a `CallerScope` |
| History | `last_report_id` is one pointer, and a later manual run overwrites it | `nabeh_schedule_runs` keeps the last 30 slots |
| Overlap | N/A | Skip the slot. Do not queue a second scheduled run behind the first |
| Delivery | Reports drawer + download | Same. Email and webhooks are out of scope |

---

## 3. Goals and Non-goals

### 3.1 Goals

- **FR1 — Schedule a favorite.** The creator turns a schedule on or off, picks a human frequency or a five-field cron, and a timezone. Off keeps the definition.
- **FR2 — Same execution path.** A due slot calls `admitSavedQuery` with the stored SQL, the favorite's format, and the schedule timezone. No new renderer, queue, or worker.
- **FR3 — One slot, one file.** Idempotency key `sched:{savedQueryId}:{slot}` where `{slot}` is the claimed `next_fire_at` in UTC, truncated to seconds. A double tick or a restart cannot create two reports for one slot.
- **FR4 — Coalesce misfires.** After downtime, fire at most the latest missed slot, then jump `next_fire_at` to the next future occurrence. Do not replay every missed day.
- **FR5 — Skip on overlap.** If that creator already has a `SCHEDULE` report for this favorite in `QUEUED` or `GENERATING`, record `SKIPPED_OVERLAP` and do not admit.
- **FR6 — Pause a broken favorite.** Five consecutive `QUERY_REJECTED`, `SQL_SCHEMA_MISMATCH`, or `UNSUPPORTED_FORMAT` outcomes auto-disable the schedule. `QUEUE_FULL`, the active-report cap, overlap skips, row/byte caps, timeouts, and `WORKER_RESTARTED` do not count.
- **FR7 — Visible in the drawers that already exist.** A chip on the Saved card, a schedule dialog, the last 10 slots inside it, and a **Scheduled** tag on the report card.
- **FR8 — Operator switch.** `nabeh.report.schedule.enabled=false` stops firing and leaves every definition in place.

### 3.2 Non-goals

- **NG1** Email, Slack, webhooks, or distribution lists. `nabeh_schedule_runs` is the hook a later delivery design would read.
- **NG2** Fan-out. The file is the creator's. Colleagues who can see the favorite can still **Run** it themselves.
- **NG3** Scheduling a chat question. Re-planning on a timer would make "the monthly report" a different statement each month.
- **NG4** Parameters, bind variables, or tokens such as "first day of last month" inside the SQL. Favorites stay literal SQL ([`saved-queries.md`](saved-queries.md) NG5).
- **NG5** A retention longer than `nabeh.report.ttl`. The dialog states the real TTL.
- **NG6** Multi-pod report workers. The claim in §6.2 is safe if two processes tick; the worker remains single-node ([`report-generation.md`](report-generation.md) NG5).
- **NG7** A schedule on anything other than a saved query, and a second navigation entry for schedules.
- **NG8** Sub-hour schedules. The default minimum gap is one hour.

---

## 4. Decisions

| # | Decision | Rejected | Why |
|---|---|---|---|
| D1 | The schedule is columns on `nabeh_saved_queries`, not a new aggregate | A `nabeh_schedules` table | The unit of work is already the favorite. Format, SQL, and creator are there. §16 of the saved-query design reserved the first three columns for this |
| D2 | Run as `new CallerScope(creatorActor, creatorTenant)` | A service account | The file must appear in the creator's Reports drawer and consume `max-active-per-actor`. A service account hides the file and bypasses the cap |
| D3 | Skip when a previous **scheduled** run is still active | Queue behind it; cancel the old one | A second 500k-row export of the same SQL only burns a queue slot. Manual **Run** is independent and may proceed |
| D4 | Coalesce misfires to one catch-up slot | Replay every missed fire; skip catch-up entirely | A weekend outage must not enqueue 48 daily jobs, and the user should still get the export they missed |
| D5 | Human presets compile to five-field cron. Advanced cron is the same storage | Store a preset enum only; show a raw cron box as the primary UI | Presets stay easy. One evaluator (`CronExpression`) runs both the preview and the ticker, so they cannot disagree |
| D6 | Spring `org.springframework.scheduling.support.CronExpression` (six fields, seconds fixed at `0`) | A cron library; `ScheduledExecutorService` per favorite | Already on the classpath. No per-favorite threads |
| D7 | Delivery is the existing report artifact | SMTP in v1 | Download, TTL, presign, and the drawer already work. Mail is a different product |
| D8 | `origin` column on `nabeh_reports` (`QUESTION`, `SAVED`, `SCHEDULE`) | Infer "scheduled" from the idempotency-key prefix | A client can send any `Idempotency-Key`. Origin is set only by server code |
| D9 | Client keys that start with `sched:` are rejected | Trust the prefix | Stops a manual run from occupying a slot the ticker will need |
| D10 | Auto-pause on `QUERY_REJECTED`, `SQL_SCHEMA_MISMATCH`, and `UNSUPPORTED_FORMAT` | Pause on any failure | Guard and schema failures mean the SQL must be edited ([`saved-queries.md`](saved-queries.md) §6.5). `UNSUPPORTED_FORMAT` means the favorite's format is no longer renderable (POI removed while the row is still `xlsx`); the creator must change the format. A timeout, a full queue, an overlap skip, or `WORKER_RESTARTED` is transient and does not count |
| D11 | JDBC claim is compare-and-set on `next_fire_at` | `SELECT … FOR UPDATE`, a lease table | One `UPDATE … WHERE next_fire_at = ?` is enough for two tickers. The memory store is single-threaded |
| D12 | Fixed **delay** of one minute on its own thread, `nabeh-schedule-tick` | Share `nabeh-report-sweep`; fixed-rate | The sweep thread must stay a TTL janitor. Fixed-rate piles a second tick on top of a slow one; one thread plus fixed delay cannot overlap itself |
| D13 | Enabled iff reports are enabled, then `nabeh.report.schedule.enabled` (default `true`) | A schedule that runs with reports off | There is nothing to admit |
| D14 | Monthly presets allow day 1–28 only | Day 31, "last day of month" | Day 31 does not exist in February, so the preset would silently skip months. Advanced cron may still name day 31; that is the caller's choice |

### Answers to saved-queries §16

| Question | Answer |
|---|---|
| Identity | The creator. See D2 |
| History | `nabeh_schedule_runs`, 30 rows. `last_report_id` stays the latest-attempt cache and is still overwritten by manual runs |
| Overlap | Skip. Five consecutive `QUERY_REJECTED`, `SQL_SCHEMA_MISMATCH`, or `UNSUPPORTED_FORMAT` outcomes pause the schedule. Overlap skips do not. No notification channel in v1; the chip and the dialog are the notice |
| Delivery | Reports drawer and the existing download |
| Retention | `nabeh.report.ttl` (default 7 days). The dialog says so |

---

## 5. Data model

### 5.1 Columns added to `nabeh_saved_queries`

Already present and unused (written by nobody, absent from `SavedQuery`):

```text
schedule_cron      VARCHAR(64)  NULL   -- five-field cron, seconds omitted
schedule_enabled   BOOLEAN      NULL   -- NULL and FALSE are off
schedule_timezone  VARCHAR(64)  NULL   -- IANA id, e.g. Africa/Cairo
```

New:

```text
next_fire_at          TIMESTAMP    NULL  -- UTC; NULL when the schedule is off
consecutive_failures  INTEGER      NOT NULL DEFAULT 0
paused_reason         VARCHAR(32)  NULL  -- CONSECUTIVE_FAILURES | INVALID_CRON
```

`TIMESTAMP` is `TIMESTAMP(6)` on MySQL/MariaDB, matching the other instant columns on this table.

Semantics:

- No schedule: `schedule_cron` is NULL. The other schedule columns are NULL and `consecutive_failures` is 0. The card shows no chip.
- On: `schedule_enabled = TRUE`, `paused_reason` is NULL, `schedule_cron` and `schedule_timezone` are set, `next_fire_at` is the next future fire.
- Off (the user disabled it): `schedule_enabled = FALSE`, `paused_reason` is NULL, cron and timezone are kept, `next_fire_at` is NULL. Chip: **Off**.
- Paused: `schedule_enabled = FALSE`, `paused_reason` is set, cron and timezone are kept, `next_fire_at` is NULL. Chip: **Paused**.

`CREATE TABLE` in `JdbcSavedQueryRepository` gains the three new columns so a fresh install is born complete. An existing table does not: `CREATE TABLE IF NOT EXISTS` will not alter it. `initializeSchema()` calls `JdbcSchemaSupport.addColumnIfAbsent` for `next_fire_at`, `consecutive_failures`, and `paused_reason` after creating the table. `REQUIRED_COLUMNS` / `verifySchema()` grow to include them. When `nabeh.report.metadata.initialize-schema=false`, `verifySchema()` fails fast with the three `ALTER TABLE … ADD COLUMN` statements, same contract as `verifyReportColumns()`.

Index, created the same way as `idx_nabeh_saved_queries_listing` (inline on MySQL, `CREATE INDEX IF NOT EXISTS` elsewhere):

```sql
CREATE INDEX IF NOT EXISTS idx_nabeh_saved_queries_due
    ON nabeh_saved_queries (schedule_enabled, next_fire_at);
```

The due query is `schedule_enabled = TRUE AND next_fire_at <= ?`. Paused and off rows have `next_fire_at` NULL, so they are not due.

### 5.2 `nabeh_schedule_runs`

```sql
CREATE TABLE IF NOT EXISTS nabeh_schedule_runs (
    run_id           VARCHAR(64)  PRIMARY KEY,          -- sr-{uuid}
    saved_query_id   VARCHAR(64)  NOT NULL,
    tenant_id        VARCHAR(64)  NOT NULL DEFAULT '',
    actor_id         VARCHAR(255) NOT NULL,             -- creator, copied at fire time
    scheduled_for    TIMESTAMP    NOT NULL,             -- the claimed slot, UTC
    fired_at         TIMESTAMP    NOT NULL,
    outcome          VARCHAR(32)  NOT NULL,             -- see §6.4
    report_id        VARCHAR(64)  NULL,                 -- set only for ADMITTED
    error_code       VARCHAR(32)  NULL,
    error_message    TEXT         NULL                  -- sanitised, same rules as last_error_message
);
CREATE INDEX IF NOT EXISTS idx_nabeh_schedule_runs_history
    ON nabeh_schedule_runs (saved_query_id, scheduled_for, run_id);
```

No foreign key. Nabeh does not use them on `nabeh_reports` either, and a deleted favorite must not block the delete. `SavedQueryRepository.delete` also deletes that favorite's run rows (runs first, then the favorite). A crash between the two leaves orphan run rows; they are unreachable because history is loaded by `saved_query_id` from a favorite the caller can see. Do not sweep them in v1.

After each insert, if that favorite has more than `nabeh.report.schedule.history-size` rows (default 30), delete the oldest by `(scheduled_for, run_id)`. Do this in Java (select ids, delete the tail) so the statement does not need a dialect-specific `DELETE … LIMIT` subquery.

### 5.3 `origin` on `nabeh_reports`

```text
origin VARCHAR(16) NULL
```

| Writer | Value |
|---|---|
| Existing rows | NULL. The UI treats NULL like `QUESTION` for the tag (no **Scheduled** chip) |
| `ReportGenerationService.generate` | `QUESTION` |
| `admitSavedQuery` from `SavedQueryService.run` | `SAVED` |
| `admitSavedQuery` from the ticker | `SCHEDULE` |

`ReportMetadata` gains `@Nullable String origin` with a compatibility constructor that passes `null`, the same pattern as `savedQueryId`. `ReportRecord`, both repositories, `ReportDtos.StatusResponse`, and the INSERT/SELECT gain the column. `initializeSchema()` uses `addColumnIfAbsent(..., "origin", "VARCHAR(16)")`. `verifyReportColumns()` requires it when schema init is off.

`admitSavedQuery` grows a `ReportOrigin origin` argument. The HTTP run path passes `SAVED`. There is no request field a client can set to `SCHEDULE`.

Index (optional at this volume, still cheap and used by the overlap probe):

```sql
CREATE INDEX IF NOT EXISTS idx_nabeh_reports_schedule_active
    ON nabeh_reports (tenant_id, actor_id, saved_query_id, origin, status);
```

### 5.4 Public read model

Add to `SavedQuery` (compatibility constructor leaves it null so current fixtures compile):

```java
@Nullable ScheduleSummary schedule
```

```java
record ScheduleSummary(
    boolean enabled,
    boolean paused,
    @Nullable String pausedReason,   // CONSECUTIVE_FAILURES | INVALID_CRON
    @Nullable String cron,           // five-field; null when never configured
    @Nullable String timezone,
    @Nullable String summary,        // "Weekdays at 08:00"
    @Nullable Instant nextFireAt,
    int consecutiveFailures
) {}
```

`schedule` is null when `schedule_cron` is null. Cron is not secret — it describes when a shared favorite runs — so every reader in the tenant receives it. `sql` redaction is unchanged.

Invariants when `schedule` is non-null:

- `paused` is true only when `pausedReason` is non-null, and then `enabled` is false.
- `enabled` true implies `paused` false, `pausedReason` null, and `nextFireAt` non-null.
- Otherwise (`enabled` false and `paused` false) the chip is **Off**: the definition is kept and `nextFireAt` is null.
- Turning a paused schedule back on clears `pausedReason` and `consecutiveFailures` even if the SQL was not edited. The next fire re-validates; a still-broken statement starts a new streak.

`ScheduleSummary` lives in `nabeh-api` next to `SavedQuery`. It has no Jackson annotations; `SavedQueryDtos` maps it.

### 5.5 Idempotency key

```text
sched:{savedQueryId}:{yyyy-MM-dd'T'HH:mm:ss'Z'}
```

`savedQueryId` matches `^[A-Za-z0-9_-]{1,64}$` (the existing id rule). The instant is `next_fire_at` truncated to seconds, ISO-8601 in UTC. Worst case is `6 + 64 + 1 + 20 = 91` characters, inside `idempotency_key VARCHAR(128)`.

`ReportGenerationService.extractIdempotencyKey` and `SavedQueryService.extractIdempotencyKey` reject a header that starts with `sched:` with `400 RESERVED_IDEMPOTENCY_KEY` instead of ignoring an over-long key. The ticker does not go through those extractors; it passes the key into `admitSavedQuery`.

---

## 6. Lifecycle

### 6.1 Save and edit a schedule

Creator only. Anonymous receives `403 SCHEDULE_REQUIRES_AUTH` (do not reuse `SAVED_QUERIES_REQUIRE_AUTH`; saving SQL and scheduling it are different actions). A non-creator receives the existing `403 SAVED_QUERY_FORBIDDEN`.

`PATCH /api/saved-queries/{id}/schedule`

```json
{
  "enabled": true,
  "timezone": "Africa/Cairo",
  "preset": "WEEKDAYS",
  "time": "08:00",
  "daysOfWeek": ["MON", "TUE", "WED", "THU", "FRI"],
  "dayOfMonth": null,
  "cron": null
}
```

Compilation, in order:

1. If `cron` is non-blank, it is advanced mode: trim, reject if longer than 64, reject if it contains a seconds field (five fields only). Ignore `preset`, `time`, `daysOfWeek`, and `dayOfMonth`.
2. Otherwise compile the preset:

| Preset | Five-field result |
|---|---|
| `DAILY` | `{minute} {hour} * * *` |
| `WEEKDAYS` | `{minute} {hour} * * MON-FRI` |
| `WEEKLY` | `{minute} {hour} * * MON,WED` — `daysOfWeek` required, at least one, subset of `MON`…`SUN`, no duplicates |
| `MONTHLY` | `{minute} {hour} {dom} * *` — `dayOfMonth` is 1..28 |

`time` is `HH:mm`, 24-hour, zero-padded. Hour `0..23`, minute `0..59`.

3. Timezone: trim, then `ZoneId.of`. Reject a blank timezone when `enabled` is true or when any definition field is present. `INVALID_TIMEZONE` when `ZoneId.of` throws (abbreviations such as `EST`). Also reject a `ZoneOffset` (`Z`, `+02:00`) and any zone whose `normalized()` is a `ZoneOffset` unless the id is exactly `UTC` (the UI fallback) — this drops `GMT`, `GMT+2`, and `Etc/GMT+2`. Persist **`zone.getId()`**. Java does not rewrite links: `US/Eastern` is stored as `US/Eastern`, not `America/New_York`. Preview and the ticker both read that stored id, so they still agree.
4. Parse with `CronExpression.parse("0 " + fiveField)`. A parse failure is `400 INVALID_SCHEDULE`.
5. Minimum gap. From `ZonedDateTime.now(zone)`, take the next 48 occurrences and require each consecutive gap to be `>= nabeh.report.schedule.min-interval` (default 1 hour). Fewer than two occurrences (a cron that never fires) is `INVALID_SCHEDULE`. This is the same function the preview endpoint uses.
6. Persist. Enabling sets `schedule_enabled = TRUE`, clears `paused_reason`, sets `consecutive_failures = 0`, and sets `next_fire_at` to `expression.next(ZonedDateTime.now(zone))` converted to an `Instant`. Disabling (`enabled: false`) sets `schedule_enabled = FALSE`, clears `paused_reason` and `next_fire_at`, and leaves `consecutive_failures` as it is. A disable-only body does not require timezone or cron; the stored definition stays.
7. Changing cron or timezone while already enabled recomputes `next_fire_at` from now and resets `consecutive_failures`. It does not fire immediately.

`SavedQueryService.update` (the SQL/name/format PATCH) does not accept schedule fields. When the **SQL** changes, also set `consecutive_failures = 0` and clear `paused_reason`. If the row was auto-paused it stays off (`schedule_enabled` remains false) until the creator enables it again — the streak is gone, so the chip changes from **Paused** to **Off**. A rename or format-only edit does not touch schedule columns. Format keeps being the favorite's format; the schedule dialog shows it and does not write it.

Deleting the favorite deletes run history and the schedule with the row (§5.2). An in-flight report is not cancelled (saved-queries §6.4).

### 6.2 Tick

`ScheduleTicker` is a `ScheduledExecutorService` of one daemon thread named `nabeh-schedule-tick`. The report startup runner, after the existing sweep registration, schedules `scheduleService.tick(Instant.now())` with `scheduleWithFixedDelay(initial = tick, delay = tick)`. Default tick is 1 minute (`15s..5m`).

`tick` returns immediately when `nabeh.report.schedule.enabled` is false or reports are disabled (the bean is not created in the latter case).

One tick:

```text
due = repository.claimDue(now, maxDuePerTick)   // only slots this process CAS-won
for (row : due) {
    try {
        fire(row, now)
    } catch (RuntimeException e) {
        log the saved-query id and the exception class; continue
    }
}
```

`claimDue` returns only rows whose next-fire CAS updated one row. Invalid-cron pauses and `lost_claim` are handled inside `claimDue` and are not passed to `fire`.

`claimDue` is the mutual exclusion:

1. Read up to `maxDuePerTick` rows with `schedule_enabled = TRUE AND next_fire_at <= now`, ordered by `next_fire_at`, then `saved_query_id`.
2. For each candidate, parse the stored cron. If it no longer parses, CAS-disable it (`paused_reason = INVALID_CRON`, `schedule_enabled = FALSE`, `next_fire_at = NULL`, `consecutive_failures` unchanged). When that update changes a row, insert `nabeh_schedule_runs` with outcome `INVALID_CRON`, `error_code = INVALID_CRON`, and no `report_id`, so the dialog can show why the chip flipped to **Paused**. Do not increment `consecutive_failures` — the pause reason is `INVALID_CRON`, not `CONSECUTIVE_FAILURES`. A corrupt row must not stay due forever. When the disable CAS updates 0 rows, increment `lost_claim` and continue.
3. Otherwise compute `newNext = expression.next(now in the row's zone)` and compare-and-set:

```sql
UPDATE nabeh_saved_queries
   SET next_fire_at = ?
 WHERE saved_query_id = ?
   AND schedule_enabled = TRUE
   AND next_fire_at = ?          -- the instant just read
```

`rows updated = 0` means another ticker claimed it, or the user disabled it between the select and the update. Increment `nabeh.schedule.slots` with `outcome=lost_claim`, do not call `fire`, and do not insert a run. `rows updated = 1` means this process owns that slot. The idempotency key still uses this claimed `next_fire_at` (the old value), not `newNext`.

The in-memory repository does the same check-and-set inside one synchronized block. It cannot be correct across processes; the existing memory-store warning already says favorites die on restart. Extend that warning with one sentence: schedules fire only in this process and are lost on restart.

`newNext` is computed from **now**, not from the old `next_fire_at`. That is the coalesce: one missed slot is claimed, every slot between it and now is skipped, and the following fire is in the future. The idempotency key uses the **old** `next_fire_at` (the slot being fired), so a retry of the same claim — which cannot happen after a successful CAS — would still dedupe.

Do this CAS **before** admission. A `QUEUE_FULL` after the CAS does not roll `next_fire_at` back; the next period tries again. Rolling back would turn a full queue into a retry every minute.

### 6.3 Fire one claimed slot

`ScheduleService.fire` reconstructs the caller as `new CallerScope(actorId, tenant.isEmpty() ? null : tenant)` so `ReportGenerationService.tenantId` stores `""` for a blank tenant, matching an interactive request.

The claim snapshot is only enough to parse cron, compute `newNext`, and build the idempotency key from the claimed instant. Before overlap, guard, or admit, **reload the favorite by id** and use that row:

- **Missing.** The creator deleted it. Do not admit and do not insert a run (`delete` already removes history). Log the id and return. The slot is not retried.
- **`schedule_enabled` is not TRUE.** The creator turned it off, or a pause landed after the claim. Do not admit and do not insert a run. Log and return. Leave `next_fire_at` as the disabler set it (NULL when they turned it off).
- **Otherwise** take name, SQL, format, timezone, and `consecutive_failures` from the reloaded row. An edit that committed after the claim is what runs. The idempotency key stays `sched:{id}:{claimed slot}`.

Then, in order:

1. **Overlap.** `reportRepository.countActiveScheduled(tenant, actor, savedQueryId)` — `origin = 'SCHEDULE' AND status IN ('QUEUED','GENERATING')`. If non-zero, insert `SKIPPED_OVERLAP` and return. Do not call `admitSavedQuery`. Manual runs (`origin = SAVED`) do not trip this. Repeated overlap skips do not increment `consecutive_failures` and do not pause the schedule; the chip stays **On** and the dialog lists the skips. A long export can therefore miss later slots until that report leaves `QUEUED`/`GENERATING`.
2. **Guard.** `planner.validate(sql, QueryMode.REPORT, QueryCancellation.noop())`, the same call `SavedQueryService.run` makes. On `GuardRejectedException`, insert `REJECTED` with code `QUERY_REJECTED` and the sanitised message `SavedQueryService` already builds (no denied-column token). Increment `consecutive_failures`. If the new value is `>= failure-pause-threshold` (default 5), pause (§6.5). Return. No report row.
3. **Admit.** `reports.admitSavedQuery(snapshot, favorite.format(), scheduleTimezone, idempotencyKey, caller, ReportOrigin.SCHEDULE)`.
   - Success (`QUEUED`, or an idempotent replay of an existing row): insert `ADMITTED` with that `reportId`. The idempotent replay happens if the CAS succeeded, the process died after insert, and a later bug re-submitted the same key — the repository returns the winner and no second job starts. Do not increment failures.
   - `TOO_MANY_ACTIVE_REPORTS`: insert `SKIPPED_CAP`. Do not increment failures.
   - `QUEUE_FULL` or `QUEUE_UNAVAILABLE`: insert `SKIPPED_QUEUE`. Do not increment failures.
   - `UNSUPPORTED_FORMAT` (POI removed while the favorite is still `xlsx`): insert `REJECTED` with that code and increment failures. The creator must change the format. This counts toward auto-pause, same threshold as `QUERY_REJECTED` (D10).
4. The tracker `queued` callback still runs inside `admitSavedQuery` after `queue.submit`, so `last_run_*` moves exactly as it does for a manual run. A skipped slot does **not** call the tracker and does not clobber `last_run_*`.

`question` on the report remains the favorite name. `sql_text` and `saved_query_id` are set by the existing snapshot path. `conversationId` stays null.

### 6.4 Outcomes

| `outcome` | Report row | Counts toward auto-pause |
|---|---|---|
| `ADMITTED` | yes | no, not by itself. The terminal report status does (§6.5) |
| `SKIPPED_OVERLAP` | no | no |
| `SKIPPED_CAP` | no | no |
| `SKIPPED_QUEUE` | no | no |
| `REJECTED` | no | yes (`QUERY_REJECTED`, `UNSUPPORTED_FORMAT`) |
| `INVALID_CRON` | no | no — the row is already paused with `paused_reason = INVALID_CRON` |

`error_message` uses the saved-query sanitiser. Never store SQL text in the run row or in the log. Log `savedQueryId`, `tenant`, `outcome`, and `errorCode` at INFO.

### 6.5 Terminal results and auto-pause

`ReportGenerationService` already calls `SavedQueryRunTracker.finished` on `READY`, `FAILED`, `CANCELLED`, and `DELETED`. Add an `ObjectProvider<ScheduleRunListener>` beside the existing tracker provider so the report service does not construct the schedule service (the schedule service calls `admitSavedQuery`, and an eager cycle would follow). Look the listener up inside `notifyFinished`, not in the constructor.

`notifyFinished` calls both, each in its own try/catch, and neither failure fails the report or skips the other call. Order: the saved-query tracker first (the `last_run_*` cache), then `ScheduleRunListener`. `failOrphans` stays a bulk status update and does not call either listener; `WORKER_RESTARTED` does not change the streak, and the status flip is what clears overlap.

```java
interface ScheduleRunListener {
    void onTerminal(String savedQueryId, String reportId, ReportOrigin origin,
                    ReportStatus status, @Nullable String errorCode);
}
```

`ScheduleService` implements it. Ignore every call whose `origin` is not `SCHEDULE`, so a manual run cannot reset or advance the streak.

| Terminal status and code | Effect |
|---|---|
| `READY` | `consecutive_failures = 0` |
| `FAILED` and code is `QUERY_REJECTED` or `SQL_SCHEMA_MISMATCH` | increment; pause at the threshold |
| `FAILED` with any other code (`ROW_LIMIT_EXCEEDED`, `BYTE_LIMIT_EXCEEDED`, `TIMEOUT`, `STORAGE_ERROR`, `QUERY_FAILED`, `DIALECT_NOT_SUPPORTED`, `WORKER_RESTARTED`) | no change |
| `CANCELLED`, `DELETED` | no change |

Pause means one update: `schedule_enabled = FALSE`, `paused_reason = 'CONSECUTIVE_FAILURES'`, `next_fire_at = NULL`. The definition (cron, timezone) stays. The chip switches to **Paused**. The creator fixes the SQL (which clears the streak and the reason, leaving **Off**) or simply opens the dialog and turns it on (which also clears the streak).

Admission-time `REJECTED` from the ticker applies the same increment, because no report exists and `onTerminal` will not run.

`DIALECT_NOT_SUPPORTED` does not pause: the SQL is fine ([`saved-queries.md`](saved-queries.md) §6.5). The slot fails as a normal report and the next slot tries again.

### 6.6 Startup

Order, after the current report runner (`failOrphans`, `sweepExpired`, saved-query `reconcileLastRuns`):

1. `verifySchema` includes the new saved-query columns and `nabeh_schedule_runs` (table present, or created when init is on).
2. Do not fire inside startup. The first delayed tick claims anything with `next_fire_at <= now`, and §6.2 coalesces that to one slot per favorite.
3. Schedules require orphan recovery. When `nabeh.report.schedule.enabled=true` (the default) and `nabeh.report.startup-fail-orphans=false`, startup fails and names both properties. A `SCHEDULE` row left in `QUEUED` or `GENERATING` forever would make every later slot `SKIPPED_OVERLAP` with the chip still **On**. With orphan recovery on (the default), `recoverStale` runs before the first tick and again on each heartbeat. A row whose `heartbeat_at` is null or older than `nabeh.report.heartbeat-grace` (default 60s) is claimed and run again from the first row, keeping the same report id, so overlap still sees one active run. After `nabeh.report.recovery-attempts` (default 3) the row is `FAILED/WORKER_RESTARTED` and the slot is free. A live worker refreshes `heartbeat_at` every `nabeh.report.heartbeat` (default 15s), so a second server starting does not take the first server's export. The first tick still waits one `tick` (default 1 minute), which lines up with the grace period. `schedule.enabled=false` may still pair with orphan recovery off; nothing is firing.

### 6.7 DST

`CronExpression.next(ZonedDateTime)` is the only clock. A local time that does not exist on a spring-forward day is skipped; the following occurrence is the next fire. The preview endpoint calls the same method, so the sentence under the dialog matches the ticker. Do not hand-roll a DST table.

---

## 7. REST API

Registered only when `nabeh.report.enabled=true`. When `nabeh.report.schedule.enabled=false` the routes still exist (so a definition can be inspected and turned off) but `tick` does not run. `GET /capabilities` gains `scheduling: boolean` — true only when the ticker is enabled. The Schedule menu is hidden when `scheduling` is false.

Base path `${nabeh.web.path:/nabeh}/api/saved-queries`.

| Method | Path | Who | Response |
|---|---|---|---|
| `POST` | `/schedule/preview` | authenticated | `200` preview, no write |
| `PATCH` | `/{id}/schedule` | creator | `200` `SavedQuery` |
| `GET` | `/{id}/schedule/runs?limit=` | creator | `200` `{items}` |

`GET /` gains `scheduled=true`, which keeps only rows with `schedule_cron IS NOT NULL` (on, off, and paused). It composes with `q`, `id`, and the cursor by AND. Default is no schedule filter.

### Preview

```http
POST /nabeh/api/saved-queries/schedule/preview
Content-Type: application/json

{ "preset": "WEEKDAYS", "time": "08:00", "timezone": "Africa/Cairo" }
```

```json
{
  "cron": "0 8 * * MON-FRI",
  "timezone": "Africa/Cairo",
  "summary": "Weekdays at 08:00",
  "nextFireAt": "2026-11-02T06:00:00Z"
}
```

`nextFireAt` is UTC. `cron` is the five-field expression that will be stored (`minute hour day-of-month month day-of-week`). In `0 8 * * MON-FRI` the leading `0` is the minute. Spring's six-field form (`0` + that string) is internal to `CronExpression` and is not returned. `summary` is English, produced by the same formatter as the card chip (§9). Validation failures are `400 INVALID_SCHEDULE` or `400 INVALID_TIMEZONE` with a `detail` a dialog can show under the field (`"Schedules must be at least 1 hour apart"`).

### Runs

`limit` defaults to 10 and is clamped to `1..50`. Newest `scheduled_for` first. A non-creator receives `403`, not an empty list — history points at the creator's reports.

```json
{
  "items": [
    {
      "runId": "sr-1c0e",
      "scheduledFor": "2026-11-02T06:00:00Z",
      "firedAt": "2026-11-02T06:00:03Z",
      "outcome": "ADMITTED",
      "reportId": "rep-7f8a",
      "reportStatus": "READY",
      "errorCode": null,
      "errorMessage": null
    }
  ]
}
```

`reportId` is returned only when the caller is that report's actor (always true for the creator, since the ticker runs as the creator). `reportStatus` is a live read of the report; NULL when the report has been deleted or has expired. The dialog then shows the outcome word without a link.

### Errors

RFC 7807 `ProblemDetail`, `code` in the body, same advice class as saved queries.

| Code | HTTP | When |
|---|---|---|
| `SCHEDULE_REQUIRES_AUTH` | 403 | Anonymous preview, patch, or history |
| `SAVED_QUERY_FORBIDDEN` | 403 | Non-creator patch or history |
| `SAVED_QUERY_NOT_FOUND` | 404 | Unknown id |
| `INVALID_SCHEDULE` | 400 | Bad preset, gap under the minimum, cron that does not parse, day outside 1..28, empty weekday set, five-field longer than 64 |
| `INVALID_TIMEZONE` | 400 | Not a `ZoneId` |
| `RESERVED_IDEMPOTENCY_KEY` | 400 | Client `Idempotency-Key` starts with `sched:` on `POST /api/reports` or `POST /{id}/run` |

Admission codes from a **manual** run are unchanged. The ticker swallows `TOO_MANY_ACTIVE_REPORTS`, `QUEUE_FULL`, and `QUEUE_UNAVAILABLE` into run rows; it never surfaces them as HTTP.

---

## 8. Backend components

Package: `io.github.nabehhq.nabeh.savedquery.schedule`.

```text
ScheduleService.java              // preview, patch, fire, onTerminal, history
ScheduleTicker.java               // one thread; not a Spring @Scheduled method
ScheduleCompiler.java             // preset | cron → five-field, gap check, summary
ScheduleRunListener.java          // the interface in §6.5; implemented by ScheduleService
repository methods on the existing SavedQueryRepository
```

Keep the compiler free of JDBC and of `SavedQueryService` so the gap rule has a pure unit test.

### 8.1 Repository methods

On `SavedQueryRepository` (in-memory and JDBC):

```java
List<DueSchedule> claimDue(Instant now, int limit);
boolean compareAndSetNextFire(String savedQueryId, Instant expected, Instant next);
void updateSchedule(String savedQueryId, ScheduleWrite write);
void recordScheduleFailure(String savedQueryId, int failures, boolean pause);
void clearScheduleStreak(String savedQueryId);          // SQL edit
void insertRun(ScheduleRunRow row);
List<ScheduleRunRow> listRuns(String savedQueryId, int limit);
void deleteRuns(String savedQueryId);
void trimRuns(String savedQueryId, int keep);
```

`DueSchedule` is the row the ticker needs: id, tenant, actor, name, sql, format, cron, timezone, `nextFireAt`, `consecutiveFailures`. It is internal. Do not put it on `SavedQuery`.

`ReportMetadataRepository` gains:

```java
int countActiveScheduled(String tenantId, String actorId, String savedQueryId);
```

### 8.2 Wiring

`NabehSavedQueryAutoConfiguration` (already `@AutoConfiguration(after = NabehReportAutoConfiguration.class)` and conditional on `nabeh.report.enabled=true`):

- Always register `ScheduleCompiler` and `ScheduleService` when reports are on, so PATCH still works when the ticker is disabled.
- Register `ScheduleTicker` and the `ApplicationRunner` hook only when `nabeh.report.schedule.enabled=true` (matchIfMissing = true).
- `ReportGenerationService` takes `ObjectProvider<ScheduleRunListener>`. The listener bean is `ScheduleService`. Look it up at `finished()`, not in the constructor.
- `SavedQueryService.update`, on a SQL change, calls `repository.clearScheduleStreak` in the same update that already clears `last_run_*`.

`Report` properties class gains a nested `Schedule` object. Bind `nabeh.report.schedule.*`. Validate in the existing report startup validator:

| Property | Default | Range |
|---|---|---|
| `nabeh.report.schedule.enabled` | `true` | |
| `nabeh.report.schedule.tick` | `1m` | `15s` .. `5m` |
| `nabeh.report.schedule.max-due-per-tick` | `10` | `1` .. `100` |
| `nabeh.report.schedule.min-interval` | `1h` | `15m` .. `24h` |
| `nabeh.report.schedule.failure-pause-threshold` | `5` | `1` .. `100` |
| `nabeh.report.schedule.history-size` | `30` | `1` .. `200` |

Startup fails on a value outside the range, with the property name in the message, matching the other report bounds. It also fails when `nabeh.report.schedule.enabled=true` and `nabeh.report.startup-fail-orphans=false`, naming both properties (§6.6).

### 8.3 Metrics

`@Nullable MeterRegistry`, same style as `nabeh.asks`. Counters:

- `nabeh.schedule.slots` tag `outcome` = each §6.4 value, plus `claimed` (next-fire CAS updated one row, counted before `fire`) and `lost_claim` (a next-fire CAS or an invalid-cron disable CAS updated zero rows). A lost claim does not insert a run and does not call `fire`.
- `nabeh.schedule.paused` incremented once when a row flips to `CONSECUTIVE_FAILURES` or `INVALID_CRON`

Timer: `nabeh.schedule.tick`. No SQL, no favorite name, on the meters.

### 8.4 What does not change

- `SqlPlanner`, the streaming executor, renderers, storage, the report queue, and the TTL sweep.
- The manual run sequence in `SavedQueryService.run`, except the reserved-key check and `ReportOrigin.SAVED`.
- `last_run_*` conditional-update rules.

---

## 9. UI

English chrome, `dir="auto"` on the favorite name, the same drawer accessibility as Saved (labels, `aria-live`, tag text plus colour). No i18n framework; the app does not have one.

### 9.1 Chip and filter

On each Saved card, when `schedule` is non-null:

| State | Chip |
|---|---|
| `enabled` | `{summary} · {city}` where city is the last segment of the timezone (`Africa/Cairo` → `Cairo`), plus a clock icon |
| `paused` | `Paused` with `title` set to the reason ("Paused after repeated failures — edit the SQL, then turn the schedule back on") |
| otherwise | `Off` |

A `Scheduled` toggle above the list sets `scheduled=true` on the list request. It is a filter, not a second drawer.

### 9.2 Dialog

Overflow menu item **Schedule**, creator only, hidden when `capabilities.scheduling` is false. `p-dialog`:

- Toggle **Run on a schedule**. Off saves `{enabled:false}` and leaves the rest of the form visible so the definition is not a mystery.
- Frequency: Daily, Weekdays, Weekly, Monthly. Weekly shows seven day toggles. Monthly shows a day select of 1–28.
- Time (`type="time"`). Timezone select. Seed the timezone from `Intl.DateTimeFormat().resolvedOptions().timeZone`, falling back to `UTC` if that value is not a `ZoneId` the preview accepts.
- Under the controls, one sentence from the preview response: "Next run: Monday, 2 Nov 2026, 08:00 Africa/Cairo." Debounce preview calls by 300 ms. Show the `INVALID_SCHEDULE` detail inline.
- **Advanced** disclosure with the five-field cron. Filling it switches the payload to `{cron, timezone, enabled}` and disables the preset controls until the field is cleared.
- Read-only line: format (`CSV` / `XLSX`) and "Files are kept for {ttl days}." TTL comes from a new `reportTtlDays` on saved-query capabilities (integer days, from `nabeh.report.ttl`), so the dialog does not invent the number.
- Note: "Runs this saved SQL on live data. If the previous scheduled run is still going, that slot is skipped." Overlap skips do not pause the schedule; a long run can produce several Skipped rows while the chip stays on.
- Last 10 runs: scheduled time in the schedule zone, a word (Ready, Running, Skipped, Failed), and a button to the report when `reportId` is present. `INVALID_CRON` and `REJECTED` render as Failed. The button opens the Reports drawer; it does not download.

Saving a valid form calls PATCH and refreshes the card. Server summary wins over anything the client computed locally.

### 9.3 Reports drawer

[`reports-drawer.component.html`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/reports-drawer/reports-drawer.component.html) already prints *from «name»* when `savedQueryId` is set. When `origin === 'SCHEDULE'`, add a `p-tag` **Scheduled** on that line. `SAVED` and `QUESTION` and null get no extra tag.

### 9.4 Files

- `saved-query.models.ts` — `ScheduleSummary`, `scheduled` on the list query, `scheduling` and `reportTtlDays` on capabilities.
- `saved-query.service.ts` — `previewSchedule`, `updateSchedule`, `listScheduleRuns`.
- `schedule-dialog.component.ts/html/scss` — new, opened from the Saved drawer.
- `saved-queries-drawer.component.*` — chip, filter, menu item.
- `report.models.ts` — `origin?: 'QUESTION' | 'SAVED' | 'SCHEDULE' | null`.
- `reports-drawer.component.html` — the tag.

---

## 10. Security

- **Authorization.** Preview requires a non-anonymous caller. Patch and history require the creator, checked with the same `requireCreator` as rename. The UI hiding the menu is not the control.
- **Identity.** The ticker copies `actor_id` and `tenant_id` off the favorite row. It does not accept them from a client and it does not read `SecurityContextHolder` (there is no request).
- **SQL.** Each fire runs the AST guard at admission and `validateAndExplain` in the worker, exactly as a manual run. A `denyColumns` change fails the slot closed and, after the threshold, pauses it.
- **Reserved prefix.** `sched:` is rejected on both report-create entry points (§5.5) so a tenant mate cannot plant an idempotency key that makes the ticker's CAS'd slot return someone else's report. The key is also scoped by `(tenant, actor)` today; the creator is the actor, so another actor's key would not collide. The reserved prefix still matters for the creator's own manual runs.
- **Shared library.** A blank tenant still means the favorite is deployment-wide. Scheduling does not widen that. Only the creator receives the file. State that in the dialog when `scope === "deployment"`: "The file is added to your reports. Other people can see that this query is scheduled."
- **Logging and errors.** Same redaction as saved queries. `paused_reason` is an enum, safe to show.
- **Anonymous run** of a favorite stays allowed when reports allow it. Anonymous schedule management does not.

---

## 11. Configuration and operations

```yaml
nabeh:
  report:
    enabled: true
    schedule:
      enabled: true
      tick: 1m
      max-due-per-tick: 10
      min-interval: 1h
      failure-pause-threshold: 5
      history-size: 30
```

Memory store: extend the current saved-query startup warning with "Schedules fire only inside this process and are lost on restart."

JDBC store: two tickers (a mistaken second pod) can both select the same due row; only one CAS wins. The report worker is still single-node, so the second pod must not be serving report execution. Say that in `docs/saved-queries.md` when this is implemented. Do not document schedules as multi-pod ready.

Capacity: each admitted slot holds one reader connection for the stream, same as a manual report. `max-due-per-tick` only limits how many admissions a single minute will attempt. The existing queue and per-actor cap still reject the rest, and those rejections are `SKIPPED_QUEUE` / `SKIPPED_CAP`, not lost data — the next fire tries again.

Disable the ticker (`schedule.enabled=false`) to stop new fires without dropping definitions. In-flight reports continue. Do not set `startup-fail-orphans=false` while the ticker is enabled; startup refuses that pair (§6.6).

---

## 12. Testing

| Area | Tests |
|---|---|
| `ScheduleCompiler` | Each preset's cron string; monthly rejects 29..31; weekly rejects an empty day set; advanced rejects six fields and a 30-minute gap; a one-hour cron is accepted at the default minimum; summary text for each preset; `UTC` accepted; `Z`, `+02:00`, `EST`, and `GMT+2` rejected; `US/Eastern` stored as `US/Eastern` |
| `ScheduleService` fire | Overlap writes `SKIPPED_OVERLAP` and does not call `admitSavedQuery`; many overlap skips leave the schedule enabled; guard failure writes `REJECTED`, increments, and pauses on the 5th; `UNSUPPORTED_FORMAT` counts the same way; `QUEUE_FULL` writes `SKIPPED_QUEUE` and does not increment; success passes `ReportOrigin.SCHEDULE`, the **reloaded** format, and a key of the claimed slot; a lost CAS increments `lost_claim` and does not admit; a favorite deleted or disabled after the CAS does not admit and does not insert a run; a SQL edit after the CAS is the statement that is guarded |
| Coalesce | `next_fire_at` two days in the past becomes one admission whose key is that old instant, and the stored `next_fire_at` is in the future |
| `onTerminal` | `READY` resets the streak; `SQL_SCHEMA_MISMATCH` increments; `TIMEOUT` does not; `origin=SAVED` does not; tracker and listener are both invoked from `notifyFinished`, tracker first, and a listener exception still leaves the tracker call done |
| Re-enable | Patching `enabled: true` on a paused row clears `paused_reason` and `consecutive_failures` without requiring an SQL edit |
| SQL edit | Clears `consecutive_failures` and `paused_reason`, leaves `schedule_enabled` false when it was paused |
| Stores | JDBC CAS updates one of two racers; in-memory claim is exclusive; `trimRuns` keeps 30 newest; delete removes runs; `scheduled=true` filter; pre-change table gains the three columns via `addColumnIfAbsent`; init disabled fails with the ALTER text; unparseable cron CAS-pauses with `INVALID_CRON` and inserts that run outcome |
| Report origin | `generate` writes `QUESTION`; manual run writes `SAVED`; a client cannot post `origin`; `Idempotency-Key: sched:…` is 400 on both create endpoints |
| Controller | Preview 200/400/403; patch 200 for the creator, 403 for a colleague and for anonymous; runs list 403 for a non-creator |
| Auto-config | Ticker bean absent when `schedule.enabled=false`; present by default when reports are on; absent when reports are off; invalid `min-interval` fails startup; `schedule.enabled=true` with `startup-fail-orphans=false` fails startup |
| UI | Service spec for preview debounce and PATCH body (five-field `cron`, not the six-field Spring form). Manual: chip states, next-run sentence, skipped slot with no report link and the chip still on, **Scheduled** tag, non-creator has no Schedule item, `INVALID_CRON` history shows Failed |

---

## 13. Implementation order

Each step leaves `./mvnw -pl nabeh-api,nabeh-spring-boot-starter -am test` green. The Angular build is last.

1. **API model.** `ScheduleSummary` on `SavedQuery` with a compatibility constructor. `ReportMetadata.origin` with a compatibility constructor. `ReportOrigin` enum in `nabeh-api` (`QUESTION`, `SAVED`, `SCHEDULE`).
2. **Report plumbing.** `origin` column, INSERT/SELECT, both repositories, `countActiveScheduled`, `verifyReportColumns`, DTO field. `generate` writes `QUESTION`. `admitSavedQuery` takes `ReportOrigin` and the manual caller passes `SAVED`. Reserved idempotency prefix on both HTTP extractors.
3. **Saved-query schema.** New columns in `CREATE TABLE`, `addColumnIfAbsent`, `verifySchema` text, due index, `nabeh_schedule_runs`, repository methods, in-memory equivalents. SQL-edit path clears the streak.
4. **Compiler and service.** `ScheduleCompiler`, `ScheduleService` (preview, patch, fire, history, listener), pure tests with a fake repository and a mock `ReportGenerationService`.
5. **Ticker and properties.** Nested `Schedule` properties, startup validation, thread lifecycle (`destroyMethod = shutdownNow`), fixed-delay registration after the sweep, memory-store warning sentence. `ObjectProvider<ScheduleRunListener>` lookup in `finished()`.
6. **Web.** DTOs, controller methods, advice codes, capabilities (`scheduling`, `reportTtlDays`), MockMvc tests. Register `POST /schedule/preview` so it is not captured by a `/{id}` mapping.
7. **UI.** Models, service, dialog, card chip, filter, reports tag.
8. **Docs.** `docs/saved-queries.md` operator section (enablement, the chip, pause, the memory warning). One README clause under saved queries. Configuration table rows. Do not claim email delivery.

---

## 14. Acceptance criteria

1. A creator sets "Weekdays at 08:00" in `Africa/Cairo` and sees the same next-run sentence the ticker will use.
2. When that slot is due, one report is admitted with no LLM call, `origin=SCHEDULE`, and the favorite's format. It appears in the creator's Reports drawer with *from «name»* and **Scheduled**.
3. A second ticker pass in the same slot does not create a second report.
4. A `next_fire_at` that is three days overdue produces one report, not three, and the following `next_fire_at` is in the future.
5. If that report is still `GENERATING` at the next slot, the slot is `SKIPPED_OVERLAP` and the queue depth does not change.
6. A manual **Run** while a scheduled run is active still admits, subject to the existing caps.
7. Five `QUERY_REJECTED`, `SQL_SCHEMA_MISMATCH`, or `UNSUPPORTED_FORMAT` outcomes in a row set the chip to **Paused** and stop further fires. A `QUEUE_FULL` or `SKIPPED_OVERLAP` between them does not count. **Ready** resets the count. Turning the schedule back on clears the streak even if the SQL was not edited.
8. Editing the SQL of a paused favorite clears the pause reason and leaves the schedule off until the creator turns it on. A fire that lost the race to that edit runs the new SQL. A delete or disable that lands after the claim does not admit a report.
9. A non-creator sees the chip and cannot PATCH or read history (`403`). Anonymous cannot preview (`403`).
10. `Idempotency-Key` beginning with `sched:` is `400` on report create and on manual run.
11. `nabeh.report.schedule.enabled=false` leaves the definition readable and creates no further reports. `schedule.enabled=true` together with `nabeh.report.startup-fail-orphans=false` fails startup.
12. With JDBC, a schedule survives a restart and the missed slot coalesces. With memory, the startup warning mentions schedules.
13. An existing `nabeh_saved_queries` / `nabeh_reports` database gains the new columns on startup when schema init is on, and fails fast with the ALTER text when it is off.
14. The dialog states the configured report TTL and refuses a cron that fires more often than `min-interval`.

---

## 15. Known risks

| Risk | Impact | Mitigation |
|---|---|---|
| Creator account removed while the schedule is on | Slots keep admitting as that actor id; files accumulate for a person who cannot log in | Accepted in v1. A later auth design can pause schedules whose actor no longer resolves. Do not invent a user directory here |
| Blank tenant | Everyone sees that the query is scheduled | Dialog copy in §10. The file stays on the creator |
| `QUEUE_FULL` every slot | A schedule silently produces nothing but skip rows | The dialog lists `SKIPPED_QUEUE`. The chip stays on. Raising the cap is the operator's move; do not add a private queue |
| Previous scheduled run still active | Later slots are `SKIPPED_OVERLAP` until that report finishes; the chip stays on | Dialog copy and history. Overlap does not auto-pause. `startup-fail-orphans=true` is required while the ticker is enabled. A quiet heartbeat (default 60s) fails the row; a live heartbeat on another server does not |
| CAS then crash before insert | The slot is consumed and no run row exists | Coalesce prefers a missed file over a double file. The next occurrence fires. The idempotency key would have deduped a replay of the same slot, but the CAS will not offer that slot again |
| Clock skew between pods | Two ticks can disagree about "now" by seconds | The CAS is on the stored instant, not on the wall clock. A skew smaller than the minimum interval cannot double-fire |
| `TIMESTAMP` without zone | A driver that shifts instants | Store and read with the same UTC conversion the report repository already uses (`toTimestamp` / the existing instant mapper) |
| Monthly cron in advanced mode set to day 31 | Skips February | Presets forbid it. Advanced mode is allowed to; the next-run sentence makes the skip visible |
| History join to an expired report | `reportId` 404s | Return `reportStatus: null` and render the outcome without a link |
| Schedule enabled on H2 | Every slot fails `DIALECT_NOT_SUPPORTED` | Does not auto-pause (§6.5). The report card shows the existing dialect error |

---

## 16. Later

- Delivery to an address or a webhook, reading `nabeh_schedule_runs` where `outcome = ADMITTED` and the report is `READY`.
- "Also share this file with the tenant," which would break the per-actor report rule and needs its own design.
- A longer TTL for scheduled artifacts only.
- Pausing a schedule when the creator is disabled, once the auth layer exposes that fact.
