# Ask audit: persist each question and its generated response

| | |
|---|---|
| **Status** | Implemented |
| **Version** | 0.2 |
| **Date** | 2026-11-07 |
| **Audience** | Implementers of the ask pipeline, the persistence store, and anyone querying the audit for later analysis |
| **Supersedes** | — |
| **Does not supersede** | Conversation memory ([`docs/caching-and-memory.md`](../docs/caching-and-memory.md)), feedback, [`report-generation.md`](report-generation.md), or the `/api/ask` request contract |

### Revision History

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-11-07 | Initial design. Grounded in `AskRequest.conversationId`, `QueryResult`, `DefaultNabehService.ask`, `CallerKeys.conversation`, and the studio `ChatService` session id. |
| 0.2 | 2026-11-07 | Keep the last SQL on a failed ask. Dialect-specific retention deletes on a dedicated sweep. Session queries include the tenant. Record origin and request flags. Document access, erasure, persistence wiring, and the feedback join. |

---

## 1. Summary

Every successful ask already produces a question and a generated response: SQL, an explanation, and a natural-language answer (`QueryResult`). That pair is the raw material for later analysis — which questions people ask, which SQL the model wrote, which answers came back, and which follow-ups belong together.

Today the only copy of that pair is conversation memory. Memory is a prompt cache, not a record:

- `nabeh.memory.max-turns` keeps **5** turns.
- `nabeh.memory.expire-after` drops them after **2 hours**.
- `DELETE /api/memory/{conversationId}` (New chat, Reset memory) deletes them on purpose.
- A memory write failure is logged and the answer is still returned (`DefaultNabehService` around the `addTurn` call).
- Failed asks never reach `addTurn`.

This design adds an **append-only ask audit**. Each ask writes one row: the question, the generated response, and the **session id** already used to keep a chat together. Rows for one chat share that id, so a later analysis can reconstruct the thread in order. Clearing memory does not delete the audit.

```mermaid
flowchart LR
    Ask["POST /api/ask<br/>question + conversationId"] --> Pipe[DefaultNabehService.ask]
    Pipe --> Mem[Conversation memory<br/>last 5 turns, 2h TTL]
    Pipe --> Audit[(nabeh_ask_audit<br/>session_id · question · response)]
    Pipe --> User[QueryResult]
    Mem -. cleared by New chat .-> Gone[Forgotten]
    Audit --> Analysis[Later analysis<br/>tenant, actor, session, created_at]
```

---

## 2. Problem

| Need | Today | Gap |
|---|---|---|
| Keep the question | Held in memory for at most 5 turns / 2 hours | Nothing durable remains after expiry, restart (memory store), or New chat |
| Keep the generated response | Same memory turn: SQL, explanation, answer | Same loss. Feedback stores a question and SQL only when a person rates the turn |
| Link follow-ups | `conversationId` is sent on each ask and used only as a memory key | The key disappears with the memory row, so a week later the thread cannot be rebuilt |
| Include failures | Errors increment `nabeh.asks{outcome=error}` and are thrown | The question and the error text are not stored |
| Analyse later | Metrics are counters and timers | No row a person can select, group by session, or join to feedback |

---

## 3. Goals and non-goals

### 3.1 Goals

- **FR1 — Record the ask.** While `nabeh.audit.enabled` is true, every call to `NabehService.ask` writes the question text. While it is false, `ask` writes nothing.
- **FR2 — Record the generated response.** A successful ask stores the SQL, the explanation, and the natural-language answer. A failed ask stores the error and the last SQL, explanation, and stage timings the pipeline had already produced. Those three stay empty only when planning never produced SQL.
- **FR3 — Session id.** The row stores the ask's `conversationId` as `session_id`. Asks that share a session id are one conversation and are ordered by `created_at`.
- **FR4 — Survive memory.** The audit ignores `max-turns`, `expire-after`, and `DELETE /api/memory/{conversationId}`.
- **FR5 — Do not break the ask.** A failed audit write is logged. The user still receives the answer or the original error.
- **FR6 — Queryable store.** When a writable persistence datasource exists, rows live in JDBC so an analysis can `SELECT` them. A process with no such datasource keeps an in-memory log and warns at startup.
- **FR7 — Who asked.** Each row stores `actor_id` and `tenant_id` from `CallerScope`, so two people who reuse the same client id do not look like one thread.

### 3.2 Non-goals

- **NG1** A review UI, an export screen, or a public read API. v1 is the table. A later admin API can read it.
- **NG2** Storing result **rows**. They are the customer's data, they can be large, and an analysis of the generated response needs `row_count`, not the cells.
- **NG3** Replacing conversation memory, the SQL cache, or feedback. Those keep their jobs. v1 does not add `audit_id` to feedback (see §5.2).
- **NG4** Auditing `runSql`, saved-query replay, or the report worker. Those paths do not generate a chat response from an ask. A report that re-plans a question through `ask` is in scope, because it is an ask.
- **NG5** Changing the studio. It already mints one id per chat (`conv-` + UUID in `ChatService.generateConversationId`) and sends it until New chat or Reset memory.
- **NG6** Redacting or classifying question text. The audit holds the same text the model saw. Access and retention are the controls (see §8).
- **NG7** Exactly-once delivery. A client retry can insert a second row. Analyses dedupe on `(actor_id, session_id, question, created_at)` when that matters.

---

## 4. Decisions

| # | Decision | Rejected | Why |
|---|---|---|---|
| D1 | `session_id` **is** `AskRequest.conversationId` | A new server session id; the memory partition key (`actor:conversationId`) | The studio, MCP, and report export already pass this id to mean "same chat". A second id would not match what the client sends. The partition key is an internal memory lookup, not the id an analysis should group on |
| D2 | A missing `conversationId` is stored as **NULL** | Mint an id and require the client to echo it | A server-only id never comes back on the next ask, so it cannot link anything. NULL means "this ask stands alone". The studio always sends an id |
| D3 | Group by **`(tenant_id, actor_id, session_id)`** | Group by `session_id` alone | The id is chosen by the client. Two actors can both send `conv-1`. The session is the thread only inside one caller |
| D4 | Append-only; **New chat does not delete rows** | Delete the audit when memory is cleared | The point of the log is that it outlives the chat. Reset memory still forgets prompt context |
| D5 | Store **SQL, explanation, and answer**. Do not store rows | Store the full `QueryResult`, including rows | That is the generated response. Row payloads duplicate the database and dominate the table |
| D6 | **Failures are rows** with `outcome = ERROR`, keeping the last SQL when one exists | Success only; wipe SQL on any error | An analysis of "what people asked" is wrong if it drops failed asks. An analysis of bad SQL is wrong if the row forgets the statement that failed |
| D7 | One **draft**, filled as the pipeline advances, written **once** from `finally` inside `DefaultNabehService.ask` | A servlet filter; a write only in `catch`; a decorator only on the REST controller | REST, SSE, and MCP all enter through `ask`. The existing `catch` only counts the error and rethrows, so it does not by itself know the SQL. One exit cannot write twice |
| D8 | Audit failure is **non-fatal**, same as a memory write failure | Fail the ask | The user asked a question. The log is for later |
| D9 | Store **`auto`**: JDBC when the writable persistence datasource exists and can be initialized. No datasource, or a connection or schema failure, saves in memory and still boots. An unsupported database product fails startup. `store=jdbc` with no datasource saves in memory; `store=jdbc` with a datasource that cannot be opened or initialized fails startup | Always JDBC; fail startup when no datasource exists; Redis | Analysis is a SQL query. Redis would need another reader. A bare jar and the memory tests still boot. An explicit JDBC store must not look healthy while the rows are only in memory |
| D10 | Retention **90 days**, `nabeh.audit.retention`, `0` keeps rows | Forever by default; tie to memory TTL | A log of questions is sensitive. Ninety days is enough to study a release. Operators who need longer set the duration |
| D11 | No read API in v1. Disable with `nabeh.audit.enabled=false`. An operator purges one caller with SQL (see §8.1) | `GET /api/audit`; cascade-delete when memory is cleared | Questions and SQL are visible to whoever can read the database. A read API waits for an admin boundary. New chat must not erase the analysis trail |
| D12 | Order a session by **`created_at`**, then `audit_id` | A `turn_no` counter | Two asks in one chat are sequential in practice. A counter needs a lock and races if they overlap. `created_at` is the order the analysis wants |

---

## 5. What one row contains

One ask, one row. The session id is how rows of one chat find each other.

| Column | Source | Notes |
|---|---|---|
| `audit_id` | `UUID` at insert | Primary key. Also the tie-break when two rows share `created_at` |
| `session_id` | `AskRequest.conversationId`, trimmed, or NULL | Same value on every ask in that chat. Longer than 128 characters is stored as NULL and the row is still inserted. The write logs the actor and the length |
| `tenant_id` | `CallerScope.tenantId` | NULL when the caller has no tenant |
| `actor_id` | `CallerScope.actorId` | Never null (`anonymous` for the anonymous scope) |
| `question` | `AskRequest.question` | The ask. Required |
| `sql_text` | Last SQL the pipeline produced | On success, `QueryResult.sql`. On error, the last planned or repaired SQL, or NULL when planning never produced one |
| `explanation` | Last explanation the pipeline produced | NULL when the model returned none, or when planning failed first |
| `answer` | `QueryResult.answer` | NULL when synthesis is off, skipped, or the ask failed before an answer |
| `language` | Detected language | `en`, `ar`, or NULL |
| `outcome` | `SUCCESS` or `ERROR` | |
| `cancelled` | `true` when the failure is `QUERY_CANCELLED` | `false` on success and on every other error |
| `error_type` | Exception simple name | NULL on success. A guard rejection after a plan keeps that name and keeps `sql_text` |
| `error_message` | Exception message, truncated to 2000 characters | NULL on success |
| `row_count` | `QueryResult.rowCount` | NULL when execution never returned a count |
| `cached` | `QueryResult.cached` | `false` when the ask failed before a cache decision |
| `use_cache` | `AskRequest.useCache` | The request flag, including on error |
| `answer_requested` | `TRUE`, `FALSE`, or `DEFAULT` | `DEFAULT` when `synthesizeAnswer` is null and the global `nabeh.answer.enabled` applies |
| `origin` | Entry point, not the client | `REST` from `NabehChatController` (including SSE), `MCP` from `NabehMcpTools`, `INTERNAL` from the `ask(AskRequest)` overloads and from a report that re-plans through `ask`. The HTTP body does not grow a field the client can set |
| `warnings_json` | Warnings collected so far, as a JSON array | NULL when none were collected |
| `stage_timings_json` | Stage timings collected so far, as a JSON object of stage name to milliseconds | NULL when no stage finished. An error after EXECUTE keeps the timings recorded up to the failure |
| `timezone` | `AskRequest.timezone` | NULL when omitted |
| `created_at` | Server clock, UTC | Order within a session |

`session_id` is stored as the client sent it, after trim. It is **not** passed through `CallerKeys.conversation`. That helper rewrites `:` and prefixes the actor, which would make the stored id differ from the id in the client and in logs.

### 5.1 Linking a session

```sql
SELECT created_at, question, sql_text, answer, outcome
FROM nabeh_ask_audit
WHERE tenant_id IS NULL
  AND actor_id = 'admin'
  AND session_id = 'conv-3fa85f64-5717-4562-b3fc-2c963f66afa6'
ORDER BY created_at, audit_id;
```

A deployment that sets a tenant filters `tenant_id = ?` instead of `IS NULL`. Two tenants that reuse the same actor id and the same client session id stay separate.

A studio chat keeps one id from the first ask until **New chat** or **Reset memory**, which both call `generateConversationId()` and then send the new id. The old rows stay, under the old `session_id`. The new chat is a new session.

An MCP client links its own thread the same way: pass the same `conversationId` on each `ask`.

### 5.2 Feedback

v1 does not store `audit_id` on a feedback row, and it does not change `POST /api/feedback`. Today `NabehChatController` builds `FeedbackEntry` with a null `conversationId`, and the studio does not send one. A later join on `(actor_id, question)` inside a time window can match the wrong ask when the same question is repeated. Treat that join as a hint, not as the rating for one audit row. An exact link is a later change that stores `audit_id` on the rating.

---

## 6. Write path

```mermaid
sequenceDiagram
    participant Client
    participant Ask as DefaultNabehService.ask
    participant Draft as AuditDraft
    participant Mem as Conversation memory
    participant Audit as AskAudit

    Client->>Ask: question, conversationId, origin
    Ask->>Draft: open(request, scope, origin)
    alt success
        Ask->>Draft: note SQL, timings, result
        Ask->>Mem: addTurn (best effort)
        Ask-->>Client: QueryResult
    else failure
        Ask->>Draft: note last SQL, timings, error
        Ask-->>Client: the original exception
    end
    Ask->>Audit: record once from finally (best effort)
```

`ask` keeps one `AuditDraft` for the call. The planner and the repair loop update it whenever a SQL string, explanation, warning, or stage timing exists, including the SQL that `InvalidSqlException` already carries. `catch` records the exception and sets `cancelled` when the code is `QUERY_CANCELLED`. It still rethrows the original exception. `finally` calls `AskAudit.record` once, after the concurrency permit is released, and never from both `catch` and the success path.

The four-argument `ask` gains an `AskOrigin` with default `INTERNAL`, so existing callers stay internal. `NabehChatController` passes `REST`. `NabehMcpTools` passes `MCP`. The report worker that re-plans through `ask` stays `INTERNAL`. `AskRequest` and the HTTP body do not gain an origin field.

- The audit write is not inside the user's transaction.
- Memory and audit are independent. Memory can fail while the audit succeeds, and the reverse.
- `DELETE /api/memory/{id}` stays a memory delete. It does not touch `nabeh_ask_audit`.
- A `session_id` longer than 128 characters is stored as NULL. The question, the response, and the error are still written. The log line names the actor and the length.

---

## 7. Table

The repository is built like report metadata. `NabehPersistenceDataSources.shared()` is the datasource. `store=auto` and `store=jdbc` select JDBC when that datasource exists and can be initialized. When it does not exist, asks are saved in memory and startup continues, with a warning that the log will not survive a restart. `store=jdbc` fails startup when the datasource exists but cannot be opened or initialized. `store=auto` fails startup on an unsupported database product; a connection or schema failure is logged with the exception and asks are saved in memory. `nabeh.audit.jdbc.initialize-schema` defaults to true and runs `CREATE TABLE IF NOT EXISTS` plus the indexes, with a MySQL/MariaDB variant and a PostgreSQL/H2 variant. The audit beans are absent when `nabeh.enabled=false`.

```sql
CREATE TABLE IF NOT EXISTS nabeh_ask_audit (
    audit_id           VARCHAR(64)  NOT NULL PRIMARY KEY,
    session_id         VARCHAR(128) NULL,
    tenant_id          VARCHAR(256) NULL,
    actor_id           VARCHAR(512) NOT NULL,
    question           TEXT         NOT NULL,
    sql_text           TEXT         NULL,
    explanation        TEXT         NULL,
    answer             TEXT         NULL,
    language           VARCHAR(16)  NULL,
    outcome            VARCHAR(16)  NOT NULL,
    cancelled          BOOLEAN      NOT NULL,
    error_type         VARCHAR(128) NULL,
    error_message      VARCHAR(2000) NULL,
    row_count          INT          NULL,
    cached             BOOLEAN      NOT NULL,
    use_cache          BOOLEAN      NOT NULL,
    answer_requested   VARCHAR(8)   NOT NULL,
    origin             VARCHAR(16)  NOT NULL,
    warnings_json      TEXT         NULL,
    stage_timings_json TEXT         NULL,
    timezone           VARCHAR(64)  NULL,
    created_at         TIMESTAMP(6) NOT NULL
);

CREATE INDEX nabeh_ask_audit_session
    ON nabeh_ask_audit (tenant_id, actor_id, session_id, created_at);

CREATE INDEX nabeh_ask_audit_created
    ON nabeh_ask_audit (created_at);
```

MySQL uses `TIMESTAMP(6) NULL` only where the column is nullable; `created_at` is `TIMESTAMP(6) NOT NULL`. `BOOLEAN` is `TINYINT(1)` on MySQL. The session index supports the thread query in §5.1, including the tenant. On MySQL and MariaDB that index prefixes `tenant_id(64)` and `actor_id(128)` so the key stays under the 3072-byte InnoDB limit with `utf8mb4`. The `created_at` index supports the retention delete.

Text columns are `TEXT` because questions, SQL, and answers already exceed the `VARCHAR(4000)` / `VARCHAR(8000)` caps used by feedback. There is no application-level truncation of those three fields.

---

## 8. Configuration and retention

| Property | Default | Meaning |
|---|---|---|
| `nabeh.audit.enabled` | `true` | When false, `ask` does not write a row and no sweep starts |
| `nabeh.audit.store` | `auto` | `auto` and `jdbc` use JDBC when `NabehPersistenceDataSources.shared()` exists and can be initialized. A missing datasource uses memory and does not stop startup. `jdbc` fails startup when setup fails. `auto` fails startup on an unsupported product and otherwise uses memory after a setup failure. `memory` forces memory |
| `nabeh.audit.jdbc.initialize-schema` | `true` | When the store is JDBC, create the table and indexes at startup |
| `nabeh.audit.retention` | `90d` | Rows older than this are deleted. `0` keeps every row and starts no sweep |
| `nabeh.audit.sweep-interval` | `1h` | How often the retention task runs while retention is greater than zero |

The sweep is its own single thread, `nabeh-audit-retention`. It does not share the report scheduler. It runs while audit is enabled and retention is greater than zero, including when `nabeh.report.enabled=false`. Each pass deletes at most 1000 expired rows and repeats until a pass deletes fewer than 1000, so one pass cannot lock the whole history.

The delete is dialect-specific. MySQL and MariaDB:

```sql
DELETE FROM nabeh_ask_audit
WHERE created_at < ?
ORDER BY created_at
LIMIT 1000
```

PostgreSQL and H2:

```sql
DELETE FROM nabeh_ask_audit
WHERE audit_id IN (
    SELECT audit_id FROM (
        SELECT audit_id
        FROM nabeh_ask_audit
        WHERE created_at < ?
        ORDER BY created_at
        LIMIT 1000
    ) expired
)
```

The inner select is required on PostgreSQL, which rejects `LIMIT` directly inside the `IN` subquery of a `DELETE` on the same table. H2 accepts the same form.

The memory store is for a process with no persistence datasource. It is not a durable audit. The sweep removes expired entries in batches of 1000. Each batch holds the list lock, then releases it, so an ask can be recorded between batches. The list does not expire rows as a side effect of a read.

Startup with no shared datasource logs a warning and saves asks in memory. `store=jdbc` with a datasource that cannot be initialized fails startup. `store=auto` does that for an unsupported product, and logs the exception before saving in memory for any other setup failure. Compose already points persistence at MySQL. No new service. The store and the sweep are not created when `nabeh.enabled=false`.

### 8.1 Access and erasure

Whoever can read the persistence database can read every question, SQL statement, answer, and error. v1 has no application read API (D11). A deployment that must not keep that text sets `nabeh.audit.enabled=false`.

New chat, Reset memory, and `DELETE /api/memory/{conversationId}` do not delete audit rows. A future chat-history delete does not cascade here either. An operator removes one caller with:

```sql
DELETE FROM nabeh_ask_audit
WHERE actor_id = ?
  AND ((? IS NULL AND tenant_id IS NULL) OR tenant_id = ?)
```

The two tenant parameters are the same value. Retention remains the ordinary way rows leave the table. A per-caller purge API waits for the same admin boundary as a read API.

---

## 9. Acceptance

1. Two successful asks with the same `conversationId`, actor, and tenant produce two rows with that `session_id`, and `ORDER BY created_at, audit_id` returns them in ask order, including SQL, explanation, and answer.
2. A new id after New chat does not attach new rows to the previous `session_id`. Previous rows remain.
3. `DELETE /api/memory/{conversationId}` leaves the audit rows in place and still clears memory.
4. An ask that fails before any SQL exists writes `outcome = ERROR`, the question, `error_type`, and `error_message`, with NULL `sql_text`. The client still receives the original error.
5. An ask that fails in the guard or during execution after a plan writes `outcome = ERROR` and keeps that SQL, the explanation if one exists, and the stage timings collected so far.
6. A cancelled ask writes `cancelled = true`, `outcome = ERROR`, and `error_type` for `NabehException`. One ask writes one row.
7. An ask with no `conversationId` writes `session_id` NULL. A `conversationId` longer than 128 characters also writes `session_id` NULL and still writes the question.
8. The same `conversationId` from two actors, or from two tenants, produces separate groups.
9. Stopping the persistence database does not fail the ask. The failure is logged once per write.
10. With retention `90d`, a row older than 90 days is removed by the sweep and a newer row remains. The sweep still runs when `nabeh.report.enabled=false`.
11. No result row from `QueryResult.rows` is written.
12. A studio ask is stored with `origin = REST`. An MCP ask is stored with `origin = MCP`. `use_cache` and `answer_requested` match the request.
13. With `nabeh.audit.enabled=false`, `ask` writes no row.
14. With no writable persistence datasource, including `nabeh.audit.store=jdbc`, the application starts and `ask` saves the row in memory.
15. `nabeh.audit.store=jdbc` fails startup when the persistence datasource cannot be opened or initialized. `store=auto` fails startup on an unsupported database product. Any other JDBC setup failure with `store=auto` starts the application, logs the exception, and saves asks in memory.
16. `nabeh.enabled=false` creates no audit store and no retention thread.
