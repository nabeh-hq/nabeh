# Observability

Nabeh records health, metrics, and traces inside the process whether or not anything is exported. OpenTelemetry export is off in the jar. Turn it on with `nabeh.otel.*` when a receiver should collect traces, logs, and metrics. Property names and startup rules are in [Configuration](configuration.md#opentelemetry-export-nabehotel).

The starter (`nabeh-spring-boot-starter`) owns observations and Micrometer meters. It does not depend on OpenTelemetry. The server (`nabeh-server`) is the only module that exports. Embedded hosts that use the starter alone keep the meters and the in-process spans, and they do not send them anywhere.

## What is recorded

```mermaid
flowchart LR
    ask["HTTP /ask or /mcp"] --> pipeline["nabeh.ask"]
    pipeline --> stages["nabeh.stage"]
    pipeline -. span link .-> title["nabeh.chat.title"]
    stages --> jdbc["jdbc.query"]
    stages --> chat["gen_ai chat"]
    admit["Report admission"] -. span link .-> report["nabeh.report"]
    tick["nabeh.schedule"] -. span link .-> report
    report --> stages
```

| Signal | Always on | Exported |
|---|---|---|
| Health at `/actuator/health/nabeh` | When Actuator is on the classpath | Not an OTLP signal. Scrape Actuator. |
| Micrometer meters (`nabeh.asks`, `nabeh.stage.*`, and the rest below) | When a `MeterRegistry` is present | OTLP metrics when `nabeh.otel.enabled=true` and an HTTP metrics URL is configured |
| Stage and ask observations | When an `ObservationRegistry` is present | OTLP traces when export is on |
| Console logs | Yes | OTLP logs when export is on. The OpenTelemetry log appender is always attached, and export is controlled by `nabeh.otel.enabled`, at INFO and above |
| Ask audit rows | When `nabeh.audit.enabled=true` | Stored in Nabeh's own database or memory. Not an OTLP signal |

Export uses one receiver. Set either `nabeh.otel.endpoint` or both `nabeh.otel.host` and `nabeh.otel.port`. The server writes Boot's export keys itself and overwrites any `management.opentelemetry.*` or `management.otlp.*` values. HTTP export sends traces to `{base}/v1/traces`, logs to `{base}/v1/logs`, and metrics to `{base}/v1/metrics`. gRPC export sends traces and logs to the gRPC target. Metrics stay on HTTP: set `nabeh.otel.metrics-endpoint`, or leave it blank and metrics stay on `/actuator/metrics` only. Metrics are exported with cumulative aggregation so a receiver can chart counters with `rate()` and `increase()`.

The Compose stack turns export on and points it at OpenObserve. That is a sample receiver, not part of the application chart. Helm exposes the same `nabeh.otel.*` settings. The authorization value is read from a Secret.

## Traces

Each observation is one span. Children are the work done while that observation's scope is open. A model call runs on the chat executor and reopens the current stage scope on that thread, so the chat span stays under the stage that issued it.

| Span | Where it starts | What it covers |
|---|---|---|
| `nabeh.ask` | `DefaultNabehService.ask` and `fetchPage` | One insight ask, conversational continuation, or cursor page fetch. Children are the stages that actually run. |
| `nabeh.stage` | `DefaultSqlPlanner` for INTERPRET, PLAN, GENERATE, VALIDATE, and EXPLAIN; `ContinuationService` for VALIDATE, EXPLAIN, EXECUTE, and ANSWER on continuations; `DefaultNabehService` for EXECUTE and ANSWER. | One span per attempt. A repair closes the failed attempt and opens the next with `attempt` starting at 1. |
| `jdbc.query` | `NabehObservingDataSource` around `Statement.execute*` on the reader pool | The JDBC call. No statement text is attached. |
| `gen_ai.*` / `spring.ai.*` | Spring AI, while a stage scope is open | The model call. Prompt and completion text are forced off. |
| `http.server.requests` | Spring MVC | The HTTP request. The query string is removed from `uri` and `http.url`. |
| `nabeh.report` | `ReportGenerationService` worker | A root span for the file job. It is not a child of the request that admitted it. |
| `nabeh.schedule` | `ScheduleService.tick` | One root span for a scheduler tick. |
| `nabeh.notification` | `NotificationDispatcher.processCandidate` | One root span per outbox delivery attempt (`channel`, `eventType`, `outcome`, `error`). |
| `nabeh.mcp` | `NabehMcpTools` | One span per tool call. |
| `nabeh.chat.title` | `NabehChatHistory.scheduleTitle` | Root span for async chat title generation, with a span link to the ask trace. |

`nabeh.report` and `nabeh.chat.title` carry a span link back to the trace that initiated the work (for reports, the admitting HTTP request or `nabeh.schedule` span; for chat titles, the `nabeh.ask` span). The initiating span is not held open while the background job runs. If that moment has no W3C trace id, the background span starts with no link. A link is 32 hex characters for the trace id and 16 for the span id. Anything else is ignored.

Low-cardinality keys on Nabeh spans: `stage`, `attempt`, `outcome`, `cache`, `fastMode`, `dialect`, `error`, `tool`, `format`, `origin`, `channel`, `eventType`, `continuation` (`true` or `false` on every `nabeh.ask` span), `continuation.action` (`next_page`, `next_n`, `prev_page`, `goto_page`, `show_all`, `page_fetch`), `continuation.outcome` (`success`, `cap_reached`, `exhausted`, `no_context`, `boundary`, `invalid`, `expired`, `budget_exceeded`, `error`) (`model` is also permitted by the export allowlist, while Spring AI records `gen_ai.request.model` / `gen_ai.response.model`). Continuation and cursor spans record `cache=bypass`, and zero-DB continuation boundary notices record `outcome=boundary`. High-cardinality keys: `nabeh.actor`, `nabeh.tenant`, and `rowCount`. They are never meter tags.

`nabeh.question` and `nabeh.sql` are added only when `nabeh.otel.include-statement=true`. When enabled, `nabeh.question` is recorded on `nabeh.ask` (using `rootQuestion` on `fetchPage`) and `nabeh.mcp`; `nabeh.sql` is recorded on `nabeh.ask` (once execution succeeds), on `nabeh.mcp`, and on the `GENERATE`, `VALIDATE`, and `EXECUTE` stage spans (plus continuation `EXPLAIN` spans; planner `EXPLAIN` spans do not carry SQL). Both values are cut at `nabeh.otel.statement-max-length` (default 4096) and end with `…[truncated]`. The jar default is `false`. Startup logs a warning that names the receiver host when the flag is true.

Stage timers are separate from these spans. See Metrics.

## Metrics

Meters are registered on the application's `MeterRegistry`. Actuator exposes them at `/actuator/metrics` when that endpoint is enabled. The server exposes `health`, `info`, and `metrics`.

Observation names are not meters for the main pipeline spans. `NabehObservationMeterFilter` drops `nabeh.ask`, `nabeh.stage`, `nabeh.mcp`, `nabeh.report`, `nabeh.schedule`, and `nabeh.notification` by exact name so Micrometer does not also publish a timer for each span (`nabeh.chat.title` and `jdbc.query` are not in that filter list). Names that only share a prefix, such as `nabeh.asks` and `nabeh.stage.generate`, stay.

Each `nabeh.stage.{stage}` timer is registered at zero during startup (`interpret`, `plan`, `generate`, `validate`, `explain`, `execute`, `answer`). The first recording is then an increase a chart can see. The report worker records `nabeh.stage.explain` from the dry-run timing when that check ran.

| Meter | Type | Tags | Meaning |
|---|---|---|---|
| `nabeh.asks` | Counter | `outcome` (`success` or `error`), `fastMode`, `language` on success, `error` (exception simple name) on failure | Completed insight asks and DB-executing continuations / `fetchPage` calls (zero-DB continuation boundary notices are excluded). |
| `nabeh.continuation.requests` | Counter | `action` (`next_page`, `next_n`, `prev_page`, `goto_page`, `show_all`, `page_fetch`), `outcome` (`success`, `cap_reached`, `exhausted`, `no_context`, `boundary`, `invalid`, `expired`, `budget_exceeded`, `error`), `channel` (`rest`, `mcp`, `internal`) | Conversational continuation and cursor pagination requests. |
| `nabeh.stage.{stage}` | Timer | none | Wall time of that stage for one ask, including every repair attempt in the same timing. |
| `nabeh.cache.hits` | Counter | none | Exact cache hits during planning. |
| `nabeh.cache.misses` | Counter | none | Exact cache misses during planning. |
| `nabeh.cache.hit.rate` | Gauge | none | Hit rate of the cache metrics object. |
| `nabeh.runsql` | Counter | `outcome` (`success`, `dry_run`, `disabled`, `too_many_rows`, `count_failed`, `guard_rejected`, `error`) | Direct SQL runs. |
| `nabeh.schema.linking` | Counter | `mode`, `result` | Schema-link outcomes. |
| `nabeh.schema.linking.embed` | Timer | `phase=query` | Query embedding time on the vector linker. |
| `nabeh.schema.linking.tables` | Distribution summary | `mode` | Tables selected into the prompt. |
| `nabeh.schema.linking.prompt.chars` | Distribution summary | `mode` | Characters in the schema prompt. |
| `nabeh.schema.linking.recall.tables` | Distribution summary | `mode` | Share of SQL tables that were in the selection. |
| `nabeh.schema.linking.recall.columns` | Distribution summary | `mode` | Share of SQL columns that were in the selection. |
| `nabeh.schema.linking.miss` | Counter | `kind` (`table` or `column`) | A table or column used in SQL that the selection omitted. |
| `nabeh.schema.linking.repairs.expanded` | Counter | none | A repair widened the schema selection. |
| `nabeh.schedule.tick` | Timer | none | One scheduler tick. |
| `nabeh.schedule.slots` | Counter | `outcome` (`claimed`, `lost_claim`, `INVALID_CRON`, `SKIPPED_OVERLAP`, `ADMITTED`, `SKIPPED_CAP`, `SKIPPED_QUEUE`, `REJECTED`) | Slots claimed, lost, skipped, admitted, or rejected on a tick. |
| `nabeh.schedule.paused` | Counter | none | Schedules paused because the cron is invalid or failures crossed the threshold. |
| `nabeh.notification.enqueued` | Counter | `channel`, `eventType`, `outcome` (`ok`, `suppressed_cap`) | Notification inbox inserts and email outbox enqueues (or daily cap suppressions). |
| `nabeh.notification.enqueue.failed` | Counter | `eventType` | Best-effort notification enqueue failures caught in schedule lifecycle hooks. |
| `nabeh.notification.dispatch` | Counter | `channel`, `eventType`, `outcome` (`sent`, `retry`, `dead`, `lost_claim`) | Outbox dispatch claim and channel send outcomes. |
| `nabeh.notification.dispatch.duration` | Timer | `channel` | Duration of each claimed outbox dispatch attempt. |
| `nabeh.notification.dead` | Gauge | none | Current count of `DEAD` rows in `nabeh_notification_deliveries`. |
| `nabeh.mcp.calls` | Counter | `tool`, `outcome` | MCP tool calls. |
| `nabeh.mcp.latency` | Timer | `tool` | MCP tool latency. |
| `nabeh.mcp.audit.dropped` | Counter | none | MCP audit events that could not be written. |
| `nabeh.answer.skipped` | Counter | `channel` (`mcp`) | MCP `ask` calls that skipped Stage 6 answer synthesis. |

## Logs

The server console uses Spring Boot's default Logback console. The server always attaches an OpenTelemetry log appender at INFO, and log export is controlled by `nabeh.otel.enabled`. DEBUG lines stay on the console and are not exported. The appender does not copy MDC or key-value pairs.

`NabehRequestLoggingFilter` writes one INFO line per HTTP request: method, path, status, and elapsed milliseconds. The query string is not included. Actuator paths and static files (`.js`, `.css`, `.html`, `.map`, images, and fonts) are not logged. API paths such as `/nabeh/api/ask`, `/nabeh/login`, and `/mcp` are logged, and those lines are exported when OTLP logs are on.

The ask audit (`nabeh_ask_audit`, including conversational continuations and `/api/ask/page` cursor fetches) and chat history (`nabeh_chat`) live in their own DB or in-memory stores; they are not log lines and they are not OTLP records. See [Configuration](configuration.md) for `nabeh.audit` and `nabeh.chat-history`. By contrast, when `nabeh.mcp.audit.enabled=true`, `McpAudit` writes JSON audit events to the SLF4J logger `NABEH_MCP_AUDIT` at `INFO` level (and publishes `AuditRecord` application events), so those lines pass through `NabehRedactingLogRecordExporter` onto the OTLP log stream when OTLP export is enabled.

## Health

`NabehHealthIndicator` is published as `nabeh` when Actuator is present. `GET /actuator/health/nabeh` reports reader connectivity, `readOnlyEnforced` (returning `OUT_OF_SERVICE` when `nabeh.datasource.require-read-only=true` and `readOnlyEnforced=false`), `securityWarning` when write privileges are detected or inconclusive, the semantic catalog (`semanticCatalog`, `tablesCount`, `dialect`), and flat schema-linking keys (`schemaLinking`, `indexedDocuments`, `fingerprint`, `embeddingDimensions`, `storeScope`, `storeType`). On the server, health details are shown only to a caller with `NABEH_ADMIN`. Liveness and readiness still return a status code without credentials.

## What export is allowed to contain

Two layers enforce the same attribute allowlist. `NabehObservationFilter` drops unknown keys before a span is finished. `NabehRedactingSpanExporter` and `NabehRedactingLogRecordExporter` apply the list again at the export boundary. A span or log that cannot be rewritten is dropped. The delegate never receives the original record.

Kept on Nabeh, HTTP, and chat spans: the keys listed under Traces, plus HTTP `method`, `status`, `outcome`, `uri`, `exception`, and `http.url` (no query string), plus Spring AI model, operation, and token-usage keys. JDBC observations keep no keys. Baggage is dropped. Span links are kept; their attributes go through the same list.

Not exported, even when `include-statement=true`:

- Result cells and sample rows
- Spring AI prompt and completion text (`spring.ai.chat.observations.log-prompt` and `log-completion` are forced to `false`)
- Framework JDBC statement keys such as `spring.jdbc.query`
- JDBC URLs and passwords

Exception class, message, and stack trace are kept on the span `exception` event and on log records. The message is capped at 2048 characters and the stack trace at 16384, with the same truncation marker. On span `exception` events when `include-statement=false`, single-quoted literals in `exception.message` are replaced with `?` when the exception type name contains `sqlexception` (case-insensitive) or starts with `java.sql.`, `org.springframework.dao.`, or `org.springframework.ai.`; other span exception messages are exported after the length cap. On log records when `include-statement=false`, both the log body and `exception.message` (for all exception types) get the quoted-literal mask and become `[redacted]` when a SQL statement (`SELECT`, `WITH`, `INSERT`, `UPDATE`, `DELETE`, or `EXPLAIN` followed by a statement) remains. An "EXPLAIN inspection failed" warning is masked, not replaced, because it is not itself a statement.

The span status description is the exception message as the tracing bridge recorded it. The exporter does not rewrite that description, and it does not mask literals inside `exception.stacktrace`. Treat a receiver you do not control as holding those strings when failures include database text. Leave `include-statement=false` in that case, and still limit who can read the receiver.

`nabeh.otel.authorization` is sent as the OTLP `Authorization` header. A non-loopback `http://` target logs a warning that the header is in clear text.

## Turning export on

```properties
nabeh.otel.enabled=true
nabeh.otel.endpoint=https://otel-collector.internal:4318
nabeh.otel.environment=production
nabeh.otel.sampling-probability=0.1
nabeh.otel.include-statement=false
```

`statement-max-length` below 64 fails startup even when export is off. `enabled=true` without exactly one target fails startup. An endpoint or path that already ends in `/v1/traces`, `/v1/logs`, or `/v1/metrics` fails startup, because the server appends those suffixes itself.

Sampling applies to traces. Unset, the runtime default is `0.1`. Metrics and logs are not sampled by that property.
