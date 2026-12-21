# Nabeh Security Architecture & Hardening Guide

Nabeh is engineered with a **defense-in-depth** security architecture. Because LLM-generated SQL can be unpredictable, malicious, or vulnerable to indirect prompt injection, Nabeh does **not** rely on prompt engineering alone. Security is enforced through multiple independent layers spanning the AST parser, pre-flight explain plan analysis, JDBC runtime, concurrency controls, session memory isolation, and database user privileges.

---

## 1. Defense-in-Depth Model

```mermaid
flowchart TD
    subgraph Layer 1: Prompt & Semantic Boundary
        A[User Question] --> B[Dense Schema Prompt<br/>denyColumns Excluded &bull; Temporal Fencing &bull; History Isolation]
        B --> C[LLM Generation]
    end

    subgraph Layer 2: AST SQL Guard
        C --> D[SqlGuard JSqlParser 5.4]
        D --> D1{Single SELECT?}
        D1 -- No --> REJ1[Reject / Self-Repair]
        D1 -- Yes --> D2{Allowed Tables & CTEs?}
        D2 -- No --> REJ2[Reject / Self-Repair]
        D2 -- Yes --> D3{denyColumns & Denied Functions?}
        D3 -- Violation --> REJ3[Reject / Self-Repair]
        D3 -- Clean --> D4[Inject / Clamp LIMIT]
    end

    subgraph Layer 2.5: Pre-Flight Query Plan Guard
        D4 --> EXP{Explain Check Enabled?}
        EXP -- Yes --> EXP_ANALYZER[ExplainPlanAnalyzer<br/>Run EXPLAIN & parse estimated rows/cost]
        EXP_ANALYZER -- Exceeds maxEstimatedRows --> REJ_EXP[Reject with GuardRejectedException]
        EXP_ANALYZER -- Safe Plan --> E
        EXP -- No --> E
    end

    subgraph Layer 3: JDBC Runtime Sandbox
        E[ReadOnlyQueryExecutor]
        E --> E1[conn.setReadOnly true]
        E --> E2[Statement Timeout e.g. 5s]
        E --> E3[Max Rows e.g. 1000 & 2MB Byte Cap]
        E --> E4[Semaphore Concurrency Gate]
    end

    subgraph Layer 4: Database Engine Privileges
        E --> F[(Database Server<br/>Read-Only User GRANT SELECT ONLY)]
    end
```

Even if an attacker crafts a prompt injection that bypasses the LLM instructions, the AST SQL Guard blocks harmful syntax. The DML Intent Guard rejects mutative natural-language questions (English/Arabic) before any LLM call. Even if a syntactically valid query attempts a malicious full-table scan or accidental Cartesian product, the Pre-Flight Explain Plan Guard halts execution before database I/O is saturated. And even if the connection parameters were altered, the database engine enforces read-only permissions at the user role level.

---

## 2. Database-Level Read-Only User Configuration

> [!IMPORTANT]
> **Mandatory Prerequisite**: Always configure Nabeh's DataSource with a dedicated read-only database user. Nabeh's startup probe checks whether the configured user has write/DDL privileges and outputs a high-visibility warning in both logs and the `/actuator/health/nabeh` health indicator.

### PostgreSQL (15, 16, 17)

```sql
-- 1. Create a dedicated read-only role
CREATE ROLE nabeh_reader WITH LOGIN PASSWORD 'ChangeThisStrongPassword123!';

-- 2. Grant connection rights to target database
GRANT CONNECT ON DATABASE retail TO nabeh_reader;

-- 3. Grant schema usage
GRANT USAGE ON SCHEMA public TO nabeh_reader;

-- 4. Grant SELECT on all existing tables
GRANT SELECT ON ALL TABLES IN SCHEMA public TO nabeh_reader;

-- 5. Ensure future tables also grant SELECT
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT ON TABLES TO nabeh_reader;

-- 6. Ensure role cannot create new objects or execute administrative routines
REVOKE CREATE ON SCHEMA public FROM nabeh_reader;
```

### MySQL (8.x, 9.x) / MariaDB

```sql
-- 1. Create dedicated user
CREATE USER 'nabeh_reader'@'%' IDENTIFIED BY 'ChangeThisStrongPassword123!';

-- 2. Grant SELECT only on the target database
GRANT SELECT ON retail.* TO 'nabeh_reader'@'%';

-- 3. Flush privileges
FLUSH PRIVILEGES;
```

### H2 Database (File or In-Memory)

When using H2 for local testing or demo environments, append `;ACCESS_MODE_DATA=r` to the JDBC connection URL to lock the file at the storage engine level:

```properties
nabeh.datasource.url=jdbc:h2:file:./data/demo_retail;ACCESS_MODE_DATA=r
nabeh.datasource.username=reader
nabeh.datasource.password=reader
```

---

## 3. AST SQL Guard (`SqlGuard`)

Before any query is dispatched to JDBC, `SqlGuard` parses the SQL string into an Abstract Syntax Tree (AST) using **JSqlParser 5.4** and executes verification rules:

### A. Single-Statement SELECT Only
- Queries with multiple statements (separated by `;`) are immediately rejected.
- Only pure `SELECT` statements are permitted. DDL (`CREATE`, `ALTER`, `DROP`, `TRUNCATE`) and DML (`INSERT`, `UPDATE`, `DELETE`, `MERGE`, `CALL`, `EXECUTE`) statements are rejected with specific security violation codes.
- `SELECT INTO` and `CREATE TABLE AS SELECT` clauses are rejected.

### B. Locking Clause Rejection
Queries containing locking clauses such as `FOR UPDATE`, `FOR SHARE`, `FOR NO KEY UPDATE`, or `FOR KEY SHARE` are rejected to prevent concurrency contention or deadlocks on the production database.

### C. CTE (Common Table Expression) Isolation
Attackers often attempt to disguise subqueries or tables using CTEs (`WITH ... AS (...)`). Nabeh's `SqlGuard` tracks CTE names in an explicit CTE scope stack:
- CTE names are permitted in subsequent FROM/JOIN clauses of the query.
- The inner query of every CTE is recursively inspected: any underlying table referenced inside the CTE must exist in the semantic allow-list.

### D. Table Allow-List & Alias Tracking
- Every base table referenced in `FROM` or `JOIN` must be declared in the active `semantic.yaml`.
- Table aliases (e.g. `FROM orders o JOIN customers c ON ...`) are resolved and mapped back to the base table to prevent alias spoofing.
- Schema-qualified references to system schemas (`information_schema`, `pg_catalog`, `sys`, `mysql`, `performance_schema`) are rejected with `SYSTEM_CATALOG_FORBIDDEN`; unqualified system tables (such as `pg_shadow`, `pg_user`, or `sqlite_master`) are rejected by the semantic table allow-list (`TABLE_NOT_ALLOWED`).

### E. Sensitive Column Protection (`denyColumns`)
Columns flagged as sensitive (e.g., `password_hash`, `ssn`, `tax_id`, `credit_card`) can be declared in `semantic.yaml`:
```yaml
tables:
  - name: customers
    denyColumns:
      - password_hash
      - ssn
```
`SqlGuard` enforces this across the entire AST:
- `denyColumns` cannot appear in `SELECT` output projections.
- `denyColumns` cannot be referenced in `WHERE`, `JOIN ... ON`, `GROUP BY`, `ORDER BY`, `HAVING`, or subquery expressions.
- **Fail-Closed Wildcard Protection**: Any wildcard projection (`SELECT *`, `SELECT alias.*`, or `SELECT table.*`) referencing a table that declares `denyColumns` is strictly rejected (`STAR_SELECT_DENIED`). This eliminates accidental or adversarial exfiltration of denied columns through unqualified star expansion. Tables without `denyColumns` continue to allow wildcard projections.
- Furthermore, `denyColumns` are filtered out of the prompt schema generated by `SchemaPromptRenderer` so the LLM never even learns of their existence.

### F. Dangerous Function Deny-List
`SqlGuard` inspects all `Function` and `TableFunction` nodes (including schema/package-qualified segments) and rejects functions associated with remote execution, filesystem access, privilege inspection, dynamic SQL, or timing attacks (`FORBIDDEN_FUNCTION`):
- **Sleep & DoS**: `pg_sleep`, `sleep`, `waitfor`, `benchmark`, `pg_sleep_for`, `pg_sleep_until`.
- **File / OS / Remote Loading / H2 Exploits**: `readfile`, `lo_import`, `lo_export`, `utl_file`, `xp_cmdshell`, `csvread`, `file_read`, `link_schema`, `load_file`, `sys_eval`, `sys_exec`, `shell`, `runscript`, `pg_read_file`.
- **Privilege & Role Manipulation**: `set_config`, `pg_switch_user`, `pg_has_role`, `pg_is_in_role`, `pg_get_userbyid`.
- **Dynamic SQL & Remote Data Sources / Extensions**: `sys_executesql`, `sp_executesql`, `load_extension`, `openquery`, `openrowset`, `opendatasource`.
- **Package Prefixes**: Any dot-separated identifier segment starting with `dbms_`, `utl_`, or `xp_` (e.g. `SYS.DBMS_SYSTEM.SET_EV`).
- **File Export Clauses**: `SELECT INTO`, `INTO OUTFILE`, and `INTO DUMPFILE` are rejected via `SELECT_INTO_DISALLOWED`.
- Users can append custom dialect functions to the deny-list via:
  ```properties
  nabeh.query.deny-functions=CUSTOM_SLEEP,EXPORT_DATA
  ```

### G. Automatic `LIMIT` & Pagination Bounding
To protect application heap memory from unbounded result sets, `SqlGuard` and `SqlLimits` inspect and rewrite top-level `Limit`, `Fetch`, `Offset`, and `Top` clauses across `PlainSelect`, `ParenthesedSelect`, and `SetOperationList`:
- Under `LimitPolicy.CLAMP` (interactive insight and reports): injects `LIMIT <nabeh.query.default-limit>` in insight mode if missing, clamps any explicit `LIMIT`/`FETCH` (or `LIMIT ALL`) above the mode cap down to `maxRows`, and strips/rewrites top-level pagination cleanly without leaving dangling `OFFSET` clauses.
- Under `LimitPolicy.REJECT` (`run-sql`): rejects `LIMIT ALL`, non-literal `LIMIT`/`FETCH` expressions, or explicit limits exceeding `maxRows` with `LIMIT_EXCEEDS_CAP`.

---

## 4. Pre-Flight Execution Plan Guard (`ExplainPlanAnalyzer`)

Even a syntactically valid `SELECT` statement might trigger an accidental Cartesian product (unbounded `CROSS JOIN`), a full table scan over millions of rows, or an unindexed sort that exhausts database resources.

`ExplainPlanAnalyzer` runs a lightweight `EXPLAIN <sql>` pre-flight check before JDBC execution:
1. **Dialect Plan Inspection**: Parses plan outputs across PostgreSQL (`rows=...`), MySQL (`rows: ...`), and H2 (`scanCount: ...`), flagging full table scans (including H2 unbounded primary-key scans) in warnings. If `EXPLAIN` succeeds without error and emits no matching row-count token, the estimate defaults to `0`.
2. **Row Threshold Enforcement**: If the query optimizer's estimated scanned row count exceeds `nabeh.query.max-estimated-rows` (default `100,000`), the query is rejected immediately with a `GuardRejectedException` (`EXPLAIN_RUNAWAY_SCAN`).
3. **No Execution Overhead**: The database optimizer generates the plan without executing the heavy query, protecting production database I/O and connection pools.
4. **Fail Closed & Interactive Repair**: When `nabeh.query.explain-check-enabled=true`, a failed `EXPLAIN` (`SQLException`, non-`SELECT`, or connection error) rejects the query with `EXPLAIN_UNAVAILABLE` and never executes it. During interactive insight planning, SQLState `42*`/syntax/schema errors from `EXPLAIN` first enter the LLM self-repair loop (within `max-repair-attempts`) before failing closed; `run-sql` and saved-query validation fail closed immediately. `false` is the only off switch; there is no "warn and continue" mode.

---

## 5. Query Executor Safeguards

At the execution level, `ReadOnlyQueryExecutor` applies strict operational boundaries:

1. **Explicit Read-Only Flag**:
   - Calls `connection.setReadOnly(true)` on every checked-out JDBC connection.
2. **Statement Timeout**:
   - Calls `statement.setQueryTimeout(seconds)` (configured via `nabeh.query.statement-timeout=5s`) to abort runaway queries.
3. **Row, Byte, and Non-Materialized Sentinel Probing**:
   - Hard limits on row count (`nabeh.query.max-rows`).
   - Hard streaming byte cap (~2 MB) while traversing `ResultSet`: if data payload exceeds 2 MB, execution terminates immediately.
   - When `probeHasMore=true` (`LIMIT (N + 1)` pagination probing), `ReadOnlyQueryExecutor` materializes at most `N` rows and tests `rs.next()` on row `N + 1` without reading its columns or charging `maxBytes`.
4. **Concurrency Limiter**:
   - A thread-safe `Semaphore` throttles concurrent in-flight pipeline executions to `nabeh.query.max-concurrent-queries=10`.
   - When saturated, the API returns HTTP `429 Too Many Requests`.
5. **Disconnect Cancellation**:
   - `JdbcQueryCancellation` binds the live `Statement`, and an SSE disconnect (`onCompletion`/`onTimeout`/`onError`) calls `Statement.cancel()`. The pipeline stops between stages and never caches a cancelled result.
6. **Privilege Probe vs Health**:
   - `probeConnectivity()` (`SELECT 1` + `setReadOnly(true)`) is the only probe health may run; it executes no DDL.
   - `probePrivileges()` runs once at startup and caches its verdict. With `nabeh.datasource.require-read-only=true` (default), `/actuator/health/nabeh` reports `OUT_OF_SERVICE` when `readOnlyEnforced=false`; when the startup probe detects write privileges or an inconclusive dialect, it logs a warning and attaches `securityWarning` to `/actuator/health/nabeh`. Startup does not abort.
   - `ReadOnlySession.enforce(conn)` executes `SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY` (PostgreSQL) or `SET SESSION TRANSACTION READ ONLY` (MySQL/MariaDB), propagating `SQLException` on failure, and calls `conn.setReadOnly(true)` on other dialects; it does not replace a `GRANT SELECT` user.

---

## 6. Multi-Turn Session Memory, Continuation Cursors & Prompt Security

1. **Caller-Scoped Memory**:
   - The caller is derived on the server (`CallerScope`), never from the JSON body.
   - Memory, cache, and feedback keys are prefixed with `CallerKeys.conversation(scope, conversationId)`, i.e. the caller partition (`tenantId:actorId` or `actorId`) plus the client's conversation id.
   - A second caller cannot read, continue, or delete the first caller's conversation, even if it reuses the same `conversationId`.
   - An explicit deletion endpoint (`DELETE ${nabeh.web.path:/nabeh}/api/memory/{conversationId}`) purges only the resolved caller's session memory and active continuation cursors. The prefixed id is never returned to the client.
2. **Caller-Scoped Opaque Capability Cursors (`v1`)**:
   - Pagination cursors (`nextCursor`, `prevCursor`, `reportCursor`) encode only `v1.<base64url(cursorId|targetOffset|targetLimit)>` using a 128-bit `SecureRandom` `cursorId`—never SQL text, table names, column names, or filter literals (preserving `nabeh.mcp.include-sql=false` and working across multi-replica deployments without per-JVM HMAC secrets).
   - Server-side `PaginationCursorRecord` lookups and atomic updates always filter on `scope_key = sha256(tenant_id + \0 + actor_id)`. A valid `v1` token presented by another caller—or after TTL expiry, LRU eviction, or `clear-context`—returns `410 CURSOR_EXPIRED`, leaking zero cross-tenant existence signals, while malformed or out-of-bounds tokens return `400 INVALID_CURSOR`.
   - Every continuation turn, `POST /nabeh/api/ask/page` fetch, and cursor-admitted report re-validates SQL against the **live** `SemanticModel` (`SqlGuard`, returning `422 GUARD_REJECTED` immediately if `denyColumns` or table allow-lists tightened) and `ExplainPlanAnalyzer`, bypasses `NabehQueryCache`, and enforces MCP consecutive-page budgets (`nabeh.mcp.pagination.max-consecutive-pages`).
3. **History Prompt Fencing**:
   - Previous conversation turns injected into the LLM prompt are clearly separated and marked as read-only historical context to prevent prompt injection carry-over across turns.
4. **Verbatim Data Integrity**:
   - Natural language synthesis instructions explicitly demand that data values, codes, IDs, currencies, and timestamps from the database rows be reported verbatim.
   - In bilingual Arabic responses, English literals and raw numbers are never translated or modified, preventing data corruption and hallucinations.
5. **Trusted Semantic Locations**:
   - `nabeh.semantic.files` is resolved via Spring's `ResourceLoader`. Always configure trusted `classpath:` or local `file:` locations and never bind untrusted external input to `nabeh.semantic.files`.

---

## 7. Caller Identity, Anonymous Access & Error Contract

### Caller resolution
`NabehCallerResolver` decides who is calling, in this order:

1. No HTTP request (in-process, tests, MCP STDIO): `CallerScope.HOST`.
2. HTTP with an authenticated, non-anonymous Spring Security authentication: `actorId = authentication.getName()`. The integration is optional (`spring-boot-starter-security` is an optional dependency); Nabeh does **not** declare a `SecurityFilterChain` and leaves that to the host.
3. Otherwise, if `nabeh.security.allow-anonymous=true`: `CallerScope.ANONYMOUS`.
4. Otherwise: `UnauthenticatedException`, answered with HTTP **401** `UNAUTHENTICATED` before the pipeline runs.

`allow-anonymous=true` is a single shared trust domain. Use it for the demo and single-user local deployments only; it is not a multi-user mode.

### Feedback
`POST ${nabeh.web.path:/nabeh}/api/feedback` remains and stamps the resolved actor. There is no public `GET` feedback route; an operator bean can inject `NabehFeedbackRepository` to list entries.

### Error contract
Every Nabeh chat API mapping returns RFC 7807 `ProblemDetail` with a stable `code`, `title`, `detail`, and `message` (saved-query/schedule endpoints also add sanitized `violations[]` on `422 INVALID_SQL`, stripping denied-column tokens). SQL text, offending tokens, and `SQLException` messages stay in server logs at WARN and never reach the HTTP or SSE client.

| Exception | HTTP | code |
|---|---|---|
| `UnauthenticatedException` | 401 | `UNAUTHENTICATED` |
| `QuestionRejectedException` (over-long / blank) | 400 | `QUESTION_REJECTED` |
| `QuestionRejectedException` (DML intent guard) | 400 | `MUTATIVE_INTENT` |
| `InvalidCursorException` | 400 | `INVALID_CURSOR` |
| `CursorExpiredException` | 410 | `CURSOR_EXPIRED` |
| `GuardRejectedException` | 422 | `GUARD_REJECTED` |
| `InvalidSqlException` | 422 | `INVALID_SQL` |
| `ResultTooLargeException` | 422 | `TOO_MANY_ROWS` |
| `TooManyRowsException` | 422 | `TOO_MANY_ROWS` |
| `TooManyConcurrentQueriesException` | 429 | `TOO_MANY_CONCURRENT_QUERIES` |
| `PaginationBudgetExceededException` | 429 | `PAGINATION_BUDGET_EXCEEDED` |
| `ExecutionTimeoutException` | 504 | `EXECUTION_TIMEOUT` |
| `LlmUnavailableException` | 503 | `LLM_UNAVAILABLE` |
| `SemanticLayerException` | 500 | `SEMANTIC_LAYER_ERROR` |
| Generic `NabehException` | 400 | `ex.getErrorCode()` |
| anything else | 500 | `INTERNAL_ERROR` |

SSE `error` events carry `{code, title, message}`.

---

## 8. Spring Security & CSRF Integration

Nabeh's web interface and REST/SSE endpoints integrate with Spring Security.

### CSRF Protection
The bundled Angular UI reads the `XSRF-TOKEN` cookie or the `<meta name="_csrf">` / `<meta name="_csrf_header">` tags and attaches the header to mutating requests (`/nabeh/api/ask`, `/nabeh/api/ask/page`, `/nabeh/api/ask/stream`, `/nabeh/api/feedback`, `/nabeh/api/memory/**`, `/nabeh/api/reports/**`, `/nabeh/api/saved-queries/**`, `/nabeh/api/schedules/**`, `/nabeh/api/notifications/**`, and `/nabeh/api/chats/**`).

### Server distribution: built-in authentication

The starter never declares a filter chain. The runnable `nabeh-server` distribution does: its
`NabehSecurityConfig` guards every path (no `securityMatcher`), serves a Thymeleaf login page at
`/nabeh/login` (with `/nabeh/login-error` on failure and POST-only `/nabeh/logout`), and
optionally wires OIDC (`nabeh.security.auth.oidc.enabled=true`, see `application-keycloak.properties`,
mapping ID-token role claims via `NabehOidcRoleGranter`). Both paths establish the same server-side
session — no access token or JWT is ever handed to the browser, which only holds `JSESSIONID`
(HttpOnly) and `XSRF-TOKEN`. `/nabeh/api/me` returns just the display name and authorities for the
Angular UI.

For email download deep links (`{publicBaseUrl}{webPath}/?download={reportId}`), `NabehSecurityConfig` configures an HPP-safe `HttpSessionRequestCache` matcher that saves **only** unauthenticated `GET` requests to `${webPath}` or `${webPath}/` carrying a single valid `download` parameter matching `^[A-Za-z0-9_-]{1,64}$`, resuming back to `/?download={reportId}` after form or OIDC login while leaving API/asset paths uncached. `ServerCallerEmailResolver` resolves the creator's email from verified OIDC `email` claims (`email_verified` unset or `true`) or `nabeh.security.auth.local.users[].email`.

```properties
nabeh.security.auth.local.users[0].username=admin
nabeh.security.auth.local.users[0].email=admin@nabeh.local
nabeh.security.auth.local.users[0].password={bcrypt}$2a$12$...
nabeh.security.auth.local.users[0].roles=NABEH_ADMIN,NABEH_USER,NABEH_MCP_ASK,NABEH_MCP_SCHEMA,NABEH_MCP_SQL
server.servlet.session.cookie.http-only=true
server.servlet.session.cookie.secure=true
server.servlet.session.cookie.same-site=lax
```

#### Running more than one replica

By default the login session lives in the memory of the server that created it, so a second
replica does not know about it: form login bounces back to `/nabeh/login`, and an OIDC callback
that reaches a different replica than the one that started the flow fails with
`authorization_request_not_found`. For multi-replica deployments, choose one of two shared
session stores (`NABEH_SESSION_STORE`; Helm: `nabeh.security.sessionStore`):

- **`nabeh.session.store=jdbc`** — keeps `HttpSession` in Nabeh's writable persistence database
  (`nabeh.persistence.jdbc.*` / `nabehPersistenceDataSource`; never the read-only analytics
  `nabehDataSource`), requiring no Redis. When `nabeh.liquibase.enabled=true` (the server
  default), Liquibase creates `SPRING_SESSION` and `SPRING_SESSION_ATTRIBUTES` via the
  `session-jdbc` context; otherwise apply `classpath:db/sql/010-sessions.sql`. Expired sessions
  are cleaned up automatically every minute by `JdbcIndexedSessionRepository`.
- **`nabeh.session.store=redis`** — keeps `HttpSession` in Redis under the `nabeh:session`
  namespace, using the same `spring.data.redis.*` connection as the cache and memory stores.
  Sessions expire through Redis TTLs (`server.servlet.session.timeout`). Nabeh does not issue
  `CONFIG SET notify-keyspace-events`, since managed Redis rejects it; enable `Egx` yourself if
  you need session-expired application events.

With either shared store, any replica accepts the session cookie, logout on one ends the session
everywhere, and `maximumSessions` counts across the cluster (for OIDC users the per-user count
is best-effort, because the registry looks sessions up by principal name). The cookie keeps the
`JSESSIONID` name, HttpOnly, and `SameSite=Lax`; `server.servlet.session.cookie.secure` is
honoured.

### MCP endpoint (`/mcp`)

The same distribution also serves the MCP tool surface over streamable HTTP. MCP clients are not
browsers, so `/mcp` has a separate `@Order(40)` chain instead of the form-login chain:

- HTTP Basic authentication against the same `UserDetailsService`; no login redirect, no session,
  and no CSRF token.
- Role gate: `NABEH_USER`, `NABEH_ADMIN`, or the machine-only `NABEH_MCP`.
- Per-tool authorities (`NABEH_MCP_ASK`, `NABEH_MCP_SCHEMA`, `NABEH_MCP_SQL`) are enforced by
  `SpringSecurityMcpToolAuthorizer` before any service call. Both an exact authority and its
  `ROLE_*` form are accepted, so local roles and OIDC role claims work.
- The read-only SQL pipeline, `SqlGuard`, EXPLAIN check, row/byte caps, and `run-sql`'s
  fail-closed size contract are unchanged: the endpoint is an authentication boundary, not a
  second execution path.

Basic credentials must travel over TLS outside a localhost demo. A machine account should carry
`NABEH_MCP` plus only the tool roles it needs, and `NABEH_RUN_SQL_ENABLED=false` is the kill
switch for caller-authored SQL.

### Example Spring Security Configuration

```java
package com.example.demo.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;

@Configuration
public class SecurityConfiguration {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests(auth -> auth
                // Protect API and SSE endpoints
                .requestMatchers("/nabeh/api/**").hasRole("ANALYST")
                // Allow static resources for Nabeh UI
                .requestMatchers("/nabeh", "/nabeh/", "/nabeh/**").hasRole("ANALYST")
                // Actuator endpoints
                .requestMatchers("/actuator/health/nabeh").hasRole("OPS")
                .anyRequest().authenticated()
            )
            // Configure cookie-based CSRF token accessible to JavaScript
            .csrf(csrf -> csrf
                .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
            )
            .formLogin(login -> login.defaultSuccessUrl("/nabeh", true));

        return http.build();
    }
}
```
