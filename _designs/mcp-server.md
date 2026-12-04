# MCP server (`nabeh-mcp`)

| | |
|---|---|
| **Status** | Implemented |
| **Version** | 0.1 |
| **Date** | 2026-10-23 |
| **Roadmap** | #6 in [`_plans/nabeh-text2sql-starter-plan.md`](../_plans/nabeh-text2sql-starter-plan.md) §13 |
| **Audience** | Implementers of a new `nabeh-mcp` module, plus the small starter extraction it shares with the web API |
| **Supersedes** | Nothing. REST, SSE, and the embedded chat page stay the primary UI |
| **Does not supersede** | `SqlGuard`, the read-only datasource, `CallerScope`, or `denyColumns` |

### Revision

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-10-23 | Initial proposal. Separate module. Tools `ask` and `explain-schema`. Transport starter is chosen by the host. Implemented in `nabeh-mcp`. |
| 0.1a | 2026-10-29 | Forward pointers to [`mcp-agent-tools.md`](mcp-agent-tools.md) (v2 proposal: lean `ask`, `get-schema`/`search-schema`, `run-sql` enabled by default behind `nabeh.run-sql.enabled`, enterprise controls). NG2 superseded for SQL; FR1/FR5 amended. |

## 1. Summary

Nabeh already answers a natural-language question through `NabehService` and already publishes a sanitized catalog through `GET ${nabeh.web.path}/api/schema`. Agents that speak [MCP](https://modelcontextprotocol.io) (Cursor, Claude Desktop, another Spring AI app) cannot call either of those without a custom HTTP client.

`nabeh-mcp` is a separate Maven module that exposes two MCP tools:

- **`ask`** — one question in, one `NabehService.ask` call, a bounded result out.
- **`explain-schema`** — the sanitized semantic catalog, either as an index or as one table.

The module is a library. It does not embed a second copy of the pipeline, and it does not start a server by itself. The host adds `nabeh-mcp` plus exactly one Spring AI 2.0.1 MCP server starter (`stdio` or WebMVC streamable HTTP). Tool methods call the existing `NabehService` and the same column sanitizer the chat UI uses. `SqlGuard`, the read-only pool, schema linking, the query cache, and conversation memory all stay on that path.

An MCP client is another caller of the product, not a new way to run SQL. *(Amended by [`mcp-agent-tools.md`](mcp-agent-tools.md): `run-sql` lets the client supply the SQL, but only through this product's guard, executor, and limits — never around them.)*

## 2. Problem

### 2.1 What an agent cannot do today

A host that depends on `nabeh-spring-boot-starter` gets:

| Surface | What it does | Who can call it |
|---|---|---|
| `NabehService` | Full pipeline | In-process Java |
| `POST ${nabeh.web.path}/api/ask` and `/api/ask/stream` | Same pipeline over HTTP | Anything that speaks Nabeh's JSON |
| `GET ${nabeh.web.path}/api/schema` | Sanitized catalog | Same |

An MCP client discovers tools from a server that implements the protocol. It does not know Nabeh's REST shape, conversation header, or error JSON. Pointing that client at port 8080 does not make `ask` a tool.

### 2.2 Why this is not folded into the starter

The starter is the artifact every host takes. It already brings the pipeline, JDBC, and the chat UI. An MCP server is a different dependency (`spring-ai-starter-mcp-server` or `spring-ai-starter-mcp-server-webmvc`) and often a different process. STDIO, in particular, owns the process's standard streams. Shipping it inside the starter would put that dependency, and that process shape, on every application that only wants the chat page.

Actuator and security sit inside the starter as optional dependencies because they are small and run in the same application. MCP is large enough, and optional enough, to be its own artifact: add it when an outside agent is a client.

### 2.3 What this design does not try to fix

- Agents that already call the REST API. They can keep doing that.
- Role-based column ACLs (roadmap #7). `denyColumns` stays global.
- Multi-catalog switching (roadmap #9). One `SemanticModel` per process, as today.
- A hosted registry of Nabeh servers, OAuth for MCP, or a Nabeh-branded desktop app.

## 3. Goals and non-goals

### 3.1 Goals

| ID | Goal |
|---|---|
| G1 | A host that adds `nabeh-mcp` and one MCP server starter exposes tools named `ask` and `explain-schema`. |
| G2 | `ask` runs the existing pipeline, including the guard, the read-only pool, schema linking, cache, and memory. |
| G3 | `explain-schema` never returns a `denyColumns` entry. |
| G4 | Tool arguments cannot choose the caller. `CallerScope` comes from the transport. |
| G5 | The freight demo and the starter stay unchanged for hosts that do not add the module. |
| G6 | `nabeh-api` and `nabeh-core` gain no Spring AI MCP types. |
| G7 | A failed ask is a tool error with Nabeh's existing error code and safe message, not a stack trace and not a fake answer. |

### 3.2 Non-goals

| ID | Non-goal |
|---|---|
| NG1 | MCP resources, prompts, or completions. The two tools are the v1 surface. |
| NG2 | A tool that accepts SQL, a datasource URL, or a semantic-file path. *(Superseded for SQL by [`mcp-agent-tools.md`](mcp-agent-tools.md): `run-sql`, enabled by default behind the `nabeh.run-sql.enabled` kill switch, guarded exactly like generated SQL. The datasource-URL and semantic-file exclusions still hold.)* |
| NG3 | Streaming stage tokens as MCP partial results. Progress notifications are optional (§8.5). The tool still returns one final payload. |
| NG4 | Promoting feedback into `verifiedQueries` over MCP. `POST /api/feedback` stays the feedback API. |
| NG5 | Enabling MCP in the default `nabeh-demo` classpath. |
| NG6 | Cancelling an in-flight JDBC statement when the MCP client disconnects. v1 uses `QueryCancellation.noop()`. |

## 4. Context

### 4.1 Modules

```mermaid
graph LR
    subgraph host ["Host application"]
        DEMO["nabeh-demo or any Boot app"]
        TRANSPORT["One of: stdio starter, WebMVC starter"]
    end
    subgraph mcp ["nabeh-mcp"]
        AC[NabehMcpAutoConfiguration]
        TOOLS[NabehMcpTools]
    end
    subgraph starter ["nabeh-spring-boot-starter"]
        SVC[NabehService]
        CAT[SanitizedSchemaFactory]
        RES[NabehCallerResolver]
    end
    DEMO --> mcp
    DEMO --> TRANSPORT
    TRANSPORT --> TOOLS
    AC --> TOOLS
    TOOLS --> SVC
    TOOLS --> CAT
    TOOLS --> RES
```

`nabeh-mcp` depends on `nabeh-spring-boot-starter`. The starter already exposes `nabeh-api` and `nabeh-core`. Consumers who want MCP depend on the starter and on `nabeh-mcp`. Consumers who do not, depend only on the starter, as today.

### 4.2 Call path `ask` must use

`NabehService.ask(String)` and `ask(AskRequest)` default the scope to `CallerScope.HOST`. That default is for trusted in-process Java. MCP tools call the master method:

```java
QueryResult ask(
    AskRequest request,
    CallerScope scope,
    Consumer<StageEvent> eventConsumer,
    QueryCancellation cancellation)
```

`DefaultNabehCallerResolver` returns `HOST` when the `HttpServletRequest` is null. An HTTP MCP request must not be passed as null, and it must not use the no-scope `ask` overloads. See D2.

### 4.3 Schema the tool is allowed to show

`NabehChatController.schema` already drops columns for which `SemanticTable.isColumnDenied` is true, then returns `SanitizedSchemaResponse`. Samples, synonyms, joins, business terms, and verified SQL stay, because the owner put them in `semantic.yaml` for the model to see. `explain-schema` uses that same filter. It does not read the YAML file again and it does not read JDBC metadata.

### 4.4 Spring AI 2.0.1 server starters

The parent BOM is Spring AI `2.0.1`. Relevant starters:

| Transport | Artifact | Property |
|---|---|---|
| STDIO | `spring-ai-starter-mcp-server` | `spring.ai.mcp.server.stdio=true` |
| Streamable HTTP (WebMVC) | `spring-ai-starter-mcp-server-webmvc` | `spring.ai.mcp.server.protocol=STREAMABLE` |
| Stateless HTTP (WebMVC) | same WebMVC starter | `spring.ai.mcp.server.protocol=STATELESS` |

SSE is deprecated in 2.0.0. This design does not use it.

Spring's HTTP transports do not authenticate. The default endpoint is `POST /mcp`, and any client that can reach it can list and call every tool. STDIO is not network-accessible. The OS user who spawned the process is the trust boundary. Nabeh's own rule is layered on top: see D2 and §9.

Tools are methods annotated with `@McpTool` / `@McpToolParam` on a Spring bean. The server starter scans those beans. `NabehMcpAutoConfiguration` registers the bean so the host does not need to component-scan `io.github.nabehhq.nabeh.mcp`.

## 5. Requirements

| ID | Requirement |
|---|---|
| FR1 | With `nabeh.mcp.enabled=true` (the default) and an MCP server starter on the classpath, the server lists `ask` and `explain-schema`. Amended by [`mcp-agent-tools.md`](mcp-agent-tools.md): the list also includes `get-schema`, `search-schema`, and `run-sql` (default on; set `nabeh.run-sql.enabled=false` to remove it). |
| FR2 | With `nabeh.mcp.enabled=false`, those two tools are absent. The pipeline and the web API still start. |
| FR3 | `ask` requires `question`. Blank is rejected before `NabehService` is called. `timezone` and `conversationId` are optional and map onto `AskRequest`. |
| FR4 | `ask` passes the resolved `CallerScope` into `NabehService`. A non-blank `conversationId` therefore hits the same memory partition as the web API (`CallerKeys.conversation`). |
| FR5 | The tool result includes `answer`, `sql`, `explanation`, `language`, `columns`, `rows`, `rowCount`, `truncated`, and `warnings`. It omits `stageTimings`. Amended by [`mcp-agent-tools.md`](mcp-agent-tools.md): `answer` defaults to `null` for MCP callers (skipped synthesis), re-enabled per call or by `nabeh.mcp.synthesize-answer=true`. |
| FR6 | `rows` in the tool result is capped by `nabeh.mcp.max-preview-rows` (default 100). The `ask` argument `maxRows` may request fewer. The pipeline cap `nabeh.query.max-rows` still applies to execution and to answer synthesis. When the cap cuts the list, `truncated=true` and `warnings` says how many rows were omitted. |
| FR7 | `nabeh.mcp.include-sql=false` blanks `sql` in the tool result. The pipeline still generates and executes SQL. The default is `true`. |
| FR8 | `explain-schema` with no `table` returns the catalog index: catalog, dialect, each table's name, description, and column names, each business term's name and description, and verified-query question texts. No column samples. No verified SQL. |
| FR9 | `explain-schema` with a `table` returns that table's sanitized columns (type, description, samples), synonyms, and joins, plus verified queries whose SQL mentions that table name. An unknown table is a tool error. The error does not dump the catalog. |
| FR10 | Denied columns are absent from FR8 and FR9, including samples and descriptions of those columns. |
| FR11 | `NabehException` and `UnauthenticatedException` fail the tool. The client receives the exception message. The cause chain is not serialized. |
| FR12 | No tool parameter selects `actorId`, `tenantId`, a datasource, or a semantic file. |
| FR13 | `nabeh-demo` does not depend on `nabeh-mcp` in the default runtime. |

## 6. Decisions

| ID | Decision | Why | Rejected |
|---|---|---|---|
| D1 | New module `nabeh-mcp`. Artifact `io.github.nabeh-hq:nabeh-mcp`. Package `io.github.nabehhq.nabeh.mcp`. | The host opts in by adding a dependency. The starter's "pipeline + chat UI" contract stays stable. | Tools inside `nabeh-spring-boot-starter` behind `@ConditionalOnClass`. That still compiles MCP into the starter's world and tempts the demo to turn it on. |
| D2 | Caller scope comes from the transport, never from tool arguments. STDIO, and any call with no HTTP request, uses `CallerScope.HOST`. HTTP uses `NabehCallerResolver` against the request that Spring Security has already filtered: an authenticated actor, or `ANONYMOUS` when `nabeh.security.allow-anonymous=true`, otherwise `UnauthenticatedException`. | `HOST` means "this JVM is the caller". That is true for STDIO. It is false for a socket. Spring's HTTP MCP endpoint is open unless the host secures it, so a missing filter must fail the tool, not run as `HOST`. | Calling `ask(request)` (implicit `HOST`) for every transport. Calling `resolveCaller(null)`, which is also `HOST`. Accepting `actorId` as a tool argument. |
| D3 | The host picks the transport starter. `nabeh-mcp` depends on the annotation API and does not pull a transport. Document exactly one of STDIO or WebMVC. | STDIO and a servlet on the same process fight over stdout and over which server starts. Two transports are a deployment choice. | `nabeh-mcp` always embedding `spring-ai-starter-mcp-server`. That makes every MCP host a STDIO process, including a demo that also serves `/nabeh`. |
| D4 | One shared sanitizer in the starter, `SanitizedSchemaFactory`, used by `NabehChatController` and by `explain-schema`. | Two copies of the `isColumnDenied` filter will drift. The web DTO stays the source of truth. | MCP reading `semantic.yaml` itself. MCP depending on controller private logic. |
| D5 | `explain-schema` defaults to an index. A table name expands one table. | The freight catalog has 28 tables. Returning every sample and every verified SQL on each discovery call crowds the agent the same way a full schema prompt crowds generation. | Always returning `SanitizedSchemaResponse` verbatim. |
| D6 | Preview row cap is a presentation cap. It does not change execution. | Answer synthesis has already seen the executed rows. The agent context should see the answer, the SQL, and a short sample. | Re-running the query with a smaller `LIMIT`. |
| D7 | `conversationId` is explicit. The MCP session id is not copied into it. | STATELESS HTTP has no session. Inferring one only for STREAMABLE would make follow-ups depend on the transport. The client that wants memory passes the same id the web UI would pass. | Binding the Streamable HTTP session to `AskRequest.conversationId`. |
| D8 | The demo does not gain the dependency by default. A short docs section shows a local STDIO launch and a localhost STREAMABLE launch. | The demo is a web showcase. STDIO would capture its stdout. STREAMABLE on `0.0.0.0` plus the demo's `allow-anonymous=true` would publish a second unauthenticated query API. | A `mcp` Spring profile switched on in `application.properties`. |

## 7. Architecture

### 7.1 Tool behaviour

```mermaid
sequenceDiagram
    participant Agent
    participant MCP as MCP server starter
    participant Tools as NabehMcpTools
    participant Scope as Caller scope
    participant Svc as NabehService

    Agent->>MCP: tools/call ask
    MCP->>Tools: ask(question, timezone, conversationId)
    Tools->>Scope: resolve from transport
    alt unresolved and anonymous disabled
        Tools-->>Agent: tool error UNAUTHENTICATED
    else scope resolved
        Tools->>Svc: ask(request, scope, events, noop)
        Svc-->>Tools: QueryResult
        Tools-->>Agent: preview payload
    end
```

`explain-schema` uses the same scope gate, then `SanitizedSchemaFactory`. It does not call `NabehService`.

### 7.2 What stays where

| Piece | Module |
|---|---|
| `@McpTool` methods, preview truncation, tool error mapping, `nabeh.mcp.*` properties | `nabeh-mcp` |
| `NabehService`, cache, memory, guard, executor | starter and core, unchanged |
| `SanitizedSchemaFactory` | starter, extracted from the controller |
| `NabehCallerResolver` | starter, reused |
| Transport, `/mcp`, STDIO framing | Spring AI server starter, configured by the host |

## 8. Detailed design

### 8.1 `ask`

```java
@McpTool(name = "ask", description = "Answer a natural-language question about the database. The question may be Arabic or English. Returns a short answer, the SQL that ran, and a preview of the rows.")
public AskToolResult ask(
    @McpToolParam(description = "Question in Arabic or English", required = true) String question,
    @McpToolParam(description = "IANA timezone, for example Africa/Cairo. Omit to use the server default.", required = false) String timezone,
    @McpToolParam(description = "Reuse this id to follow up on an earlier ask. Omit for a single question.", required = false) String conversationId)
```

Steps:

1. Reject a null or blank `question` with `IllegalArgumentException`. `AskRequest` already does this; the tool may rely on it.
2. Resolve `CallerScope` (§8.4).
3. Call `nabehService.ask(new AskRequest(question, timezone, conversationId), scope, eventConsumer, QueryCancellation.noop())`.
4. Map `QueryResult` to `AskToolResult`:
   - `rows` = the first `max-preview-rows` entries. `rowCount` stays the executed count.
   - `truncated` = `rows.size() < rowCount`.
   - When truncated, append one warning: `Showing {shown} of {rowCount} rows.`
   - When `include-sql` is false, `sql` is `""`.
   - `stageTimings` is dropped.
5. On `NabehException` or `UnauthenticatedException`, rethrow. Do not catch them and return an `AskToolResult` with an empty answer. A successful tool result must mean the pipeline finished.

`AskToolResult` is a record in `nabeh-mcp`. Jackson, via the MCP starter, turns it into the tool payload. Fields use the names in FR5 so a client can rely on them.

### 8.2 `explain-schema`

```java
@McpTool(name = "explain-schema", description = "Describe the database catalog Nabeh is allowed to query. Omit table for an index of names. Pass a table name for columns, samples, joins, and verified examples.")
public ExplainSchemaResult explainSchema(
    @McpToolParam(description = "Table name. Omit for the catalog index.", required = false) String table)
```

Steps:

1. Resolve `CallerScope` the same way as `ask`. The scope is not passed into the factory. The check exists so an unauthenticated HTTP client cannot read the catalog either.
2. `SanitizedSchemaResponse full = factory.build(semanticModel)`.
3. If `table` is null or blank, return the index (FR8). Column names are the sanitized column list. Business-term definitions are included because they are how the owner named metrics. Verified SQL is not.
4. If `table` is set, match `SemanticTable.name()` by exact case-insensitive compare against the sanitized tables. Zero matches: `NabehException("UNKNOWN_TABLE", "Unknown table: " + table)`. More than one match cannot happen; names in a model are unique.
5. Verified queries included in the detail view are those whose SQL contains the table name as a word (`\bname\b`, case-insensitive). A query that only mentions the table inside a string literal can be included; that is acceptable for v1. The index path does not include SQL at all.

`ExplainSchemaResult` is one record with optional detail fields left null on the index path, so the tool has a single return type. Index calls leave `columns`, `joins`, and `verifiedQueries` null. Detail calls leave `tables` null.

### 8.3 `SanitizedSchemaFactory`

Move the loop in `NabehChatController.schema` into:

```java
public final class SanitizedSchemaFactory {
    public SanitizedSchemaResponse build(SemanticModel model) { ... }
}
```

Package: `io.github.nabehhq.nabeh.web`, next to `SanitizedSchemaResponse`. The controller method becomes `factory.build(semanticModel)` after `resolveCaller`. Behaviour of `GET /api/schema` does not change. A unit test that currently asserts the controller payload keeps asserting it.

The factory is a `@Bean` in `NabehAutoConfiguration`, or a plain `new` inside both callers. A bean is easier for `nabeh-mcp` to inject. No properties.

### 8.4 Caller resolution

```java
CallerScope resolve(McpSyncRequestContext requestContext)
```

on a small `McpCallerResolver` in `nabeh-mcp`.

| Transport signal | Scope |
|---|---|
| No `McpTransportContext` entry for the HTTP request, and the server is STDIO (`spring.ai.mcp.server.stdio=true`) | `CallerScope.HOST` |
| HTTP request available | `nabehCallerResolver.resolveCaller(request)` |
| HTTP transport configured, request missing | `UnauthenticatedException` |

STDIO detection uses the bound `NabehMcpProperties` plus Spring's `spring.ai.mcp.server.stdio` value, read through the environment. Do not treat "request is null" as STDIO. That is the bug D2 exists to prevent.

HTTP identity needs the servlet request inside the tool. Spring AI leaves `McpTransportContext` empty unless a `TransportContextExtractor` fills it. `NabehMcpAutoConfiguration` registers a WebMVC streamable transport customizer only when the WebMVC transport classes are on the classpath. The extractor stores the current `HttpServletRequest` (from `RequestContextHolder`) under a private context key. If that holder is empty, resolution fails closed.

When the host already has a Spring Security filter on `/mcp`, `DefaultNabehCallerResolver` sees the same `SecurityContextHolder` the web API sees, and the actor id matches. Nabeh does not implement OAuth. Securing the socket is the host's filter, as in the [Spring AI MCP server docs](https://docs.spring.io/spring-ai/reference/api/mcp/mcp-server-boot-starter-docs.html). Nabeh's addition is that an unsecured socket cannot run as `HOST`.

`nabeh.security.allow-anonymous=true` allows HTTP MCP calls to run as `ANONYMOUS`, same as the web API. The freight demo sets that flag for local use. That is why D8 keeps MCP off the demo by default: the flag is already true there.

### 8.5 Progress

`ask` accepts Spring AI's progress-token parameter when the method signature supports it. For each `StageEvent`, if a token is present, send one notification whose message is the stage name plus the event detail (`PLAN`, `GENERATE`, `EXECUTE`, `ANSWER`). If the token is absent, the consumer is a no-op.

Notifications are best-effort. A failure to send one does not fail the ask. v1 does not forward row data in notifications.

If the 2.0.1 annotation cannot both take the token and call the server exchange without a manual `SyncToolSpecification`, ship v1 without progress and record that in the module README. FR1–FR13 do not depend on it.

### 8.6 Auto-configuration

`META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` contains `NabehMcpAutoConfiguration`.

Conditions, all of them:

- `@ConditionalOnClass` of `@McpTool`'s class
- `@ConditionalOnBean(NabehService.class)`
- `@ConditionalOnProperty(prefix = "nabeh.mcp", name = "enabled", havingValue = "true", matchIfMissing = true)`

The configuration registers `NabehMcpTools` and `McpCallerResolver`. It does not register a `ChatModel`, a datasource, or a transport.

Compile dependency of `nabeh-mcp`: the Spring AI artifact that contains `@McpTool` (the MCP annotations module pulled by the server starters; version from the BOM, no hardcoded version). Transport starters are not compile dependencies. Tests bring `spring-ai-starter-mcp-server-webmvc` with test scope so the annotation scanner can be asserted. STDIO is not started in unit tests.

### 8.7 Properties

Prefix `nabeh.mcp`. Transport properties stay on `spring.ai.mcp.server.*`. This module does not wrap them.

| Property | Default | Type | Meaning |
|---|---|---|---|
| `nabeh.mcp.enabled` | `true` | boolean | Register the two tools. |
| `nabeh.mcp.max-preview-rows` | `100` | int | Maximum rows copied into the `ask` tool result. The `ask` argument `maxRows` may request fewer. Minimum 1. Values above `nabeh.query.max-rows` are clamped to that cap. |
| `nabeh.mcp.include-sql` | `true` | boolean | When false, the tool result's `sql` is empty. |

`NabehMcpProperties` lives in `nabeh-mcp`, not in `NabehProperties`. The starter must not grow an MCP section that only exists when another jar is present.

### 8.8 Logging

- INFO once at startup: `Nabeh MCP tools registered (ask, explain-schema)`.
- DEBUG on each call: tool name, actor id, conversation id present or not. Do not log the question at INFO.
- WARN on `UnauthenticatedException`, without the request body.

### 8.9 Host recipes

These are documentation, not new code in the demo.

**Local agent, STDIO.** A small Boot app (or the demo with a dedicated profile the operator turns on) with:

- `nabeh-mcp` and `spring-ai-starter-mcp-server`
- `spring.ai.mcp.server.stdio=true`
- `spring.main.web-application-type=none`
- `spring.main.banner-mode=off`
- logging directed to stderr, because stdout is the protocol
- the same `nabeh.datasource.*` read-only user and `nabeh.semantic.files` as the web app

**Same process as the chat UI, STREAMABLE.** Add `nabeh-mcp` and `spring-ai-starter-mcp-server-webmvc`, set `spring.ai.mcp.server.protocol=STREAMABLE`, leave STDIO unset. Put a security filter on `/mcp` before the port is reachable beyond localhost. `allow-anonymous=true` is only for a bind address of `127.0.0.1`.

## 9. Security and privacy

| Threat | Control |
|---|---|
| HTTP client calls tools as `HOST` and shares the host's conversation partition | D2. HTTP never uses the no-scope `ask` overloads. Missing request fails closed. |
| Model passes `actorId=admin` as a tool argument | FR12. No such parameter. Scope is resolved before the service call. |
| Denied column returned by `explain-schema` | D4, FR10. Factory filter, plus a test with a known denied name. |
| Agent context receives thousands of rows | FR6. Preview cap. Execution cap is unchanged. |
| SQL echoed into a channel the operator did not want | FR7. `include-sql=false`. |
| Stack traces in the tool error | FR11. Rethrow `NabehException`; message is the safe message the pipeline already built. |
| STDIO process uses a write-capable database user | Same rule as the web app: `nabeh.datasource` is the read-only pool. The guard still blocks DML. Document this in the STDIO recipe. |
| Open `POST /mcp` on a public interface | Spring does not authenticate it. D2 stops privilege escalation to `HOST`. It does not stop anonymous use when `allow-anonymous=true`. The recipe says localhost or a real filter. |
| Question text in logs | §8.8. Actor id and tool name only at DEBUG. |
| Prompt injection in the question | Unchanged. The question is a pipeline input. The guard and the read-only user remain the authority. MCP adds no extra execution path. |

`password_hash`, where a semantic model denies it, is the regression fixture, same as the web schema test.

## 10. Observability

### 10.1 Metrics

Register only when a `MeterRegistry` bean is present.

| Metric | Type | Tags | Meaning |
|---|---|---|---|
| `nabeh.mcp.calls` | counter | `tool` (`ask`, `explain-schema`), `outcome` (`success`, `error`, `unauthenticated`) | One per tool invocation. |

`nabeh.asks` continues to count pipeline asks. An MCP `ask` increments both. Do not add a `channel` tag to `nabeh.asks`; that would split the existing series.

`explain-schema` does not increment `nabeh.asks`.

### 10.2 Health

No new health indicator. MCP is up when the process is up and the server starter bound its transport. `/actuator/health/nabeh` stays the database and schema-linking check.

### 10.3 Logs

See §8.8.

## 11. Testing

### 11.1 Tool unit tests

`NabehMcpTools` with a fake `NabehService` and a fake scope resolver. No server, no database.

| Test | Asserts |
|---|---|
| `ask` happy path | Service receives the question, timezone, conversation id, and the resolver's scope. Result rows are truncated to `max-preview-rows`. `truncated` and the warning match. `stageTimings` is absent. |
| `include-sql=false` | Service still called. Result `sql` is empty. |
| Blank question | Service not called. |
| `NabehException` from the service | Propagates. No `AskToolResult`. |
| `explain-schema` index | Denied column name absent. Verified SQL absent. Table name and a non-denied column name present. |
| `explain-schema` detail | Samples of a non-denied column present. Verified SQL that names the table present. Unknown table throws `UNKNOWN_TABLE` and the message does not contain another table's column list. |
| Unauthenticated resolver | Neither service nor factory is called. |

### 11.2 Auto-configuration

`ApplicationContextRunner` with a stub `NabehService` and the MCP annotation classes:

| Case | Asserts |
|---|---|
| Default properties | `NabehMcpTools` bean exists. |
| `nabeh.mcp.enabled=false` | Bean absent. |
| No `NabehService` | Bean absent. |

### 11.3 Schema factory

Move or duplicate the existing controller assertion that a denied column is absent from `GET /api/schema`. Add one direct `SanitizedSchemaFactory` test so the MCP module is not the only guard.

### 11.4 What is not a test obligation

- A live Cursor or Claude Desktop session.
- STDIO framing against a real subprocess in CI. The STDIO recipe is documented and reviewed. Unit tests cover scope selection when the stdio flag is on.
- OAuth.

## 12. Compatibility and rollout

1. Extract `SanitizedSchemaFactory` and switch the controller to it. Merge only when the schema endpoint test is unchanged.
2. Add `nabeh-mcp` with tools and auto-configuration. The demo POM does not change.
3. Document the two host recipes in `docs/configuration.md` and add a short pointer in the README roadmap line. This design stays the decision record.
4. Operator who wants MCP adds the dependency and one server starter. No semantic-layer version bump. No change to `AskRequest` or `QueryResult`.

Rollback is removing the dependency, or setting `nabeh.mcp.enabled=false`. No data migration.

There is no feature flag inside the demo. Absence of the jar is the flag.

## 13. Implementation plan

Estimates are engineering time. Each milestone is mergeable.

| Milestone | Work | Exit criteria | Estimate |
|---|---|---|---|
| M1 | `SanitizedSchemaFactory`. Controller delegates. | Existing schema test green. Denied column still absent. | 0.5 d |
| M2 | `nabeh-mcp` module, properties, tools, caller resolver, auto-config, parent POM module entry. | §11.1 and §11.2 green. | 1–1.5 d |
| M3 | Metrics, configuration docs, README pointer, STDIO and STREAMABLE recipes. | Every property in §8.7 is in `docs/configuration.md`. | 0.5 d |

Suggested PR split: M1 alone, then M2–M3. M1 has no MCP dependency.

### 13.1 File map

| Path | Change |
|---|---|
| `pom.xml` | module `nabeh-mcp`, dependencyManagement entry |
| `nabeh-mcp/pom.xml` | new |
| `nabeh-mcp/.../mcp/NabehMcpAutoConfiguration.java` | new |
| `nabeh-mcp/.../mcp/NabehMcpTools.java` | new |
| `nabeh-mcp/.../mcp/NabehMcpProperties.java` | new |
| `nabeh-mcp/.../mcp/McpCallerResolver.java` | new |
| `nabeh-mcp/.../mcp/AskToolResult.java` | new |
| `nabeh-mcp/.../mcp/ExplainSchemaResult.java` | new |
| `nabeh-mcp/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` | new |
| `nabeh-spring-boot-starter/.../web/SanitizedSchemaFactory.java` | new |
| `nabeh-spring-boot-starter/.../web/NabehChatController.java` | delegate |
| `docs/configuration.md` | `nabeh.mcp.*` and the two recipes |
| `README.md` | one roadmap pointer |

## 14. Risks

| Risk | Likelihood | Mitigation |
|---|---|---|
| STDIO enabled on the demo web process, stdout corrupted, chat UI looks hung | Medium if someone copies half the recipe | D3 and D8. The recipe sets `web-application-type=none` only for the STDIO process. The demo POM does not include the starter. |
| STREAMABLE `/mcp` published on the demo's anonymous port | Medium once the dependency is added | D8. Docs require `127.0.0.1` or a filter. D2 prevents `HOST`. Anonymous is still anonymous. |
| Agent treats a truncated preview as the full population | Medium | `truncated`, `rowCount`, and the warning are in the payload. The `answer` field is computed from the executed set, not from the preview. |
| Follow-up questions lose context because the client omits `conversationId` | High | D7. The tool description tells the client to reuse the id. The web UI keeps working as it does today. |
| `@McpTool` scanner misses a `@Bean` defined in another jar | Low | Auto-config test asserts the bean is present. If the scanner only sees component-scanned types, declare `@Component` and `@Import` it. The test is the contract. |
| HTTP transport customizer replaces a host-defined `WebMvcStreamableServerTransportProvider` | Medium | Register the extractor as a customizer the host can override. A host bean of the same type wins. Document the context key. |
| Preview cap hides a value the agent needed | Low | Raise `nabeh.mcp.max-preview-rows`. The answer text is still the full synthesis. |

## 15. Acceptance criteria

1. A context runner with `NabehService` and the MCP annotations loads `NabehMcpTools`. `nabeh.mcp.enabled=false` loads the service and not the tools.
2. `ask` on a fake service passes `CallerScope` from the resolver and returns at most `max-preview-rows` rows, with `truncated=true` when the pipeline returned more.
3. An HTTP-shaped call with anonymous disabled and no authentication throws `UnauthenticatedException` and does not call `NabehService`.
4. A STDIO-shaped call with no HTTP request uses `CallerScope.HOST`.
5. `explain-schema` for a model that denies `password_hash` does not contain that name in the index or in the table detail. The index does not contain verified SQL. The detail for a named table does.
6. `GET ${nabeh.web.path}/api/schema` returns the same JSON it did before the factory extraction.
7. `nabeh-demo/pom.xml` does not depend on `nabeh-mcp`.
8. No new Spring import exists under `nabeh-api` or `nabeh-core`.
9. Operator docs list §8.7 and both recipes in §8.9, including stderr logging for STDIO and the open-`/mcp` warning for HTTP.

## 16. Open points

These are deliberately unresolved. They are not blockers for M1.

| # | Point | Default if nobody decides | Revisit when |
|---|---|---|---|
| Q1 | MCP resources for `nabeh://schema/{table}` so clients can subscribe instead of calling a tool. | Tools only (NG1). | An agent runtime caches tools poorly and refetches `explain-schema` on every turn. |
| Q2 | Cancel the pipeline when the STREAMABLE request is aborted. | `QueryCancellation.noop()` (NG6). | A local model plus a client timeout leaves enough running statements to matter. The executor already accepts a cancellation token. |
| Q3 | Progress notifications (§8.5) if the annotation needs a manual tool specification. | Ship without progress. | The first real client times out before `ask` returns. |
| Q4 | Per-role schema visibility on `explain-schema` (roadmap #7). | Same sanitized catalog for every caller. | Role ACLs exist. The factory grows a scope argument then. |

## 17. Traceability

| Roadmap / request line | Where it is satisfied |
|---|---|
| MCP server module `nabeh-mcp` | D1, §13.1 |
| Separate module rather than inside the starter | §2.2, D1 |
| Tool `ask` | FR3–FR7, §8.1 |
| Tool `explain-schema` | FR8–FR10, §8.2 |
| Any MCP-capable client | D3. The host selects STDIO or streamable HTTP. The tools do not depend on which one. |
| Existing guard and read-only execution | G2. The tool calls `NabehService`. |
| Do not expose denied columns | D4, FR10, acceptance 5 |

## 18. References

- [`_plans/nabeh-text2sql-starter-plan.md`](../_plans/nabeh-text2sql-starter-plan.md) §13 item 6
- [`docs/configuration.md`](../docs/configuration.md) `nabeh.security.allow-anonymous`
- `NabehService`, `AskRequest`, `QueryResult`, `CallerScope`, `DefaultNabehCallerResolver`, `NabehChatController.schema`
- Spring AI 2.0.1 MCP server starters: [MCP Server Boot Starter](https://docs.spring.io/spring-ai/reference/api/mcp/mcp-server-boot-starter-docs.html)
- Spring AI tool exposure: [`@McpTool`](https://docs.spring.io/spring-ai/reference/api/tools.html)
