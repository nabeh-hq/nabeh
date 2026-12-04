# OpenTelemetry export, with an OpenObserve Compose sample

| | |
|---|---|
| **Status** | Proposed |
| **Version** | 0.12 |
| **Date** | 2026-11-13 |
| **Audience** | Implementers of `nabeh-server`, the Compose stack, and the ask pipeline |
| **Supersedes** | — |
| **Does not supersede** | Micrometer meters already emitted by the starter (`nabeh.asks`, `nabeh.stage.{stage}`, `nabeh.cache.*`, `nabeh.guard.violations`, `nabeh.reports.*`, `nabeh.saved-queries.*`, `nabeh.mcp.*`). Ask audit ([`ask-audit.md`](ask-audit.md)). MCP audit (`nabeh.mcp.audit.*`). `/actuator/health/nabeh`. |

### Revision

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-11-13 | Initial design. OpenTelemetry is off unless the server turns it on. Compose runs OpenObserve and points the server at it for traces, logs, and metrics. |
| 0.2 | 2026-11-13 | Stage spans follow the code: `DefaultSqlPlanner` owns INTERPRET–VALIDATE, `DefaultNabehService` owns EXECUTE and ANSWER, and each repair attempt is its own span. Export is all-or-nothing. Existing `nabeh.stage.*` timers stay. OTLP logs need the Logback appender. |
| 0.3 | 2026-11-13 | The server exports standard OTLP and names no backend. Endpoint URLs and headers stay out of `application.properties`. OpenObserve is only the Compose sample. |
| 0.4 | 2026-11-13 | Operators set `nabeh.otel.*` only. The server maps endpoint, host, port, path, and Authorization onto Boot's OTLP properties. |
| 0.5 | 2026-11-13 | §2.2 spells out the hops that never share a trace id: one ask, a report worker, a schedule tick, and an MCP call. |
| 0.6 | 2026-11-13 | Review fixes. D15 drops the five observation meter names by exact match through a `MeterFilter`, not by prefix, so `nabeh.asks`, `nabeh.stage.*`, `nabeh.mcp.*`, and `nabeh.schedule.*` stay. D14, §6 and §11: on a cache hit only `INTERPRET`, `PLAN`, and `GENERATE` are placeholders. `VALIDATE`, `EXECUTE`, and `ANSWER` are spans. |
| 0.7 | 2026-11-13 | §2.2 corrected against the code: the GENERATE timer covers the first plan only, validation repair falls under VALIDATE, the EXECUTE timer includes the JDBC re-plan, cache-hit timings are listed, and the ask `auditId` and MCP `requestId` are named as ids that are not trace ids. |
| 0.8 | 2026-11-13 | Redaction made production-grade (§7). The question and the SQL are first-class trace data: `nabeh.question` and `nabeh.sql` appear on the ask and on `GENERATE`, `VALIDATE`, and `EXECUTE` spans when `include-statement=true`, which Compose turns on, with a length cap and a startup warning. Exception class, message, and stack trace are kept on the span `exception` event and in OTLP logs, with a length cap and masking of quoted literals from data-bearing exceptions. Redaction is an allowlist enforced at the observation filter and again at the export boundary, for spans and for logs. Actor and tenant ids are never meter tags. New D18–D21, a sentinel-leak test, and a production note. |
| 0.9 | 2026-11-13 | `nabeh.otel.transport=grpc` applies to traces and logs only. Micrometer posts metrics over HTTP, so the gRPC base is never written to `management.otlp.metrics.export.url`. HTTP mode still builds `{base}/v1/metrics`. gRPC mode uses `nabeh.otel.metrics-endpoint` for that HTTP URL, or leaves OTLP metrics off. |
| 0.10 | 2026-11-13 | The `EXPLAIN` dry-run and its syntax/schema repair attempts get their own `nabeh.stage` spans with `stage=EXPLAIN`, opened by `DefaultSqlPlanner` as children of `nabeh.ask`. Repair model calls and the `EXPLAIN` JDBC span attach to them. This version had no `nabeh.stage.explain` timer; 0.11 adds it. D14, §6 and §11 updated. |
| 0.11 | 2026-11-13 | `EXPLAIN` gets its own timer. `Stage` in `nabeh-api` gains `EXPLAIN` (between `VALIDATE` and `EXECUTE`), and `DefaultSqlPlanner` records one `stageTimings` entry for the whole dry-run, repair attempts included. The existing loop in `DefaultNabehService` then registers `nabeh.stage.explain`. A cache hit, and a run with the EXPLAIN check off, record no `EXPLAIN` entry and no timer. D14, §2.1, §2.2, §6 and §11 updated. |
| 0.12 | 2026-11-13 | Review fixes. `nabeh-api` lists the new `Stage.EXPLAIN` constant. `validateAndExplain` (the report dry-run) opens one `EXPLAIN` span under `nabeh.report` and one timing, which the report worker records. The inner `validateSql` loop during an `EXPLAIN` repair stays on that span and does not reopen `VALIDATE`. With `include-statement=false`, every OTLP log body is masked even when no throwable is attached, and a body that still contains a SQL statement is replaced with `[redacted]`. |

## 1. Summary

Nabeh already counts asks and stage timings in Micrometer, and it writes an ask audit row to its own database. It does not emit a trace. A slow ask is a timer with no parent, so an operator cannot see that one request spent its time in schema linking, the chat model, JDBC, or answer synthesis, or tie a log line to that request.

This design adds **W3C traces through OpenTelemetry**, exported as **OTLP**. The SDK stays off the starter classpath. `nabeh-server` ships `spring-boot-starter-opentelemetry` (Spring Boot 4.0) and exports traces, logs, and metrics only when `nabeh.otel.enabled=true`. The operator supplies `nabeh.otel.*`: an endpoint, or a host and port, plus an optional path and Authorization value. The server turns that into the OTLP URLs. Traces and logs follow `nabeh.otel.transport`. Metrics stay HTTP: the same base when transport is `http`, or `nabeh.otel.metrics-endpoint` when transport is `grpc`. A missing target fails startup. The jar does not name a vendor. Any receiver that accepts OTLP works: an OpenTelemetry Collector, Tempo, Jaeger, Grafana, Honeycomb, Datadog's OTLP endpoint, OpenObserve, or another. The Compose stack is one sample. It turns the switch on and runs **OpenObserve**.

```mermaid
flowchart LR
    Browser["Browser / MCP client"] --> Traefik
    Traefik --> Server["nabeh-server<br/>OTLP"]
    Server -->|"OTLP<br/>operator URLs"| Receiver["Any OTLP receiver"]
    Traefik -->|"Compose sample only"| OO["OpenObserve"]
    Server -.-> OO
```

OpenObserve is a Compose sample, not a server dependency. Helm does not run it. A cluster sets `nabeh.otel.*` at the receiver the company already has, or leaves the switch off. Operators do not set `management.*` export properties.

## 2. Problem

### 2.1 What exists today

| Signal | Where it lives | What an operator can see |
|---|---|---|
| Stage timings | Micrometer timers `nabeh.stage.{stage}` (`interpret`, `plan`, `generate`, `validate`, `execute`, `answer`), recorded from `stageTimings` after the ask, plus `nabeh.asks`. `Stage` has no `EXPLAIN` value today, so the dry-run has no timer. D14 adds `explain`. | Aggregates on `/actuator/metrics`. No per-request tree. |
| Health | `/actuator/health/nabeh` | Datasource and schema-linking status. |
| Ask record | `nabeh_ask_audit` | Question, SQL, explanation, answer. Not a latency breakdown. |
| MCP audit | Structured log, off by default | One event per tool call. SQL is a hash unless `include-sql=true`. |
| Process logs | stdout of the `nabeh-server` container | Not correlated with a request id. |

`nabeh-api` and `nabeh-core` have no Micrometer or OpenTelemetry types. The starter records meters only when a `MeterRegistry` is present. That split stays.

### 2.2 What is missing

§2.1 already answers "how often" and "what SQL was stored." It does not answer "why was this request slow" or "which log line belongs to it." Nothing in the process assigns a trace id, and nothing propagates one across the hops below. A log line cannot be joined to a timer, and a timer cannot be joined to one ask.

**One ask.** `POST /nabeh/api/ask` and the SSE stream stay open until the pipeline finishes, so the HTTP duration is the sum of every stage. Inside that request the work is still separate:

| Hop | Where it runs | What an operator cannot see |
|---|---|---|
| Cache lookup | L1 map, or Redis / JDBC for L2 | Whether this ask was a hit, and how long the lookup took, as a child of the request. `nabeh.cache.*` is a counter. |
| Cache hit | The planner returns early, before `INTERPRET`, `PLAN`, `GENERATE`, and `EXPLAIN` | The planner records `0` for `INTERPRET`, `PLAN`, and `GENERATE`, so those timers look like fast stages. The real `VALIDATE` runs, then the service runs `EXECUTE` and `ANSWER`. |
| Schema linking | Embedding call, then Redis or pgvector | The embedding time and the vector search are inside `nabeh.stage.plan`. The timer does not split them. |
| Generate | Chat model, first plan | The `nabeh.stage.generate` timer covers the first generation only. A validation-repair model call is counted in `nabeh.stage.validate`. A JDBC repair re-plan is not merged into the stage timers, so the timers show the first plan. |
| Validate and EXPLAIN | `SqlGuard`, then `EXPLAIN` on the reader pool | The guard repair calls the model inside `nabeh.stage.validate`. The `EXPLAIN` dry-run and its syntax/schema repair run after the validate timer is recorded, and `Stage` has no `EXPLAIN` value, so no stage timer covers them today. D14 adds `Stage.EXPLAIN` and a `nabeh.stage.explain` timer. The EXPLAIN failure warning has no request id. |
| Execute | JDBC on `nabehDataSource` | The `nabeh.stage.execute` timer starts before the repair block, so it includes the JDBC re-plan time. The second execution is not visible as its own span or timer. |
| Answer | A second chat model call, unless skipped or fast-scalar | The `answer` timer mixes "skipped" and "the model was slow." |
| After the answer | Memory write, ask audit, chat history | A failure is `log.warn` and the ask still returns. The warning is not tied to the request that produced it. |

No hop carries a trace id. Several asks in flight, on virtual threads, interleave the warning lines of the ask path, and those lines carry no id, so no `docker logs` filter can pick out one ask. The ask `auditId` on `AskAuditRecord` is stored in the ask audit row and is not written to any log line in the ask path.

**A report.** Admission returns `202` on the HTTP thread while the report is still active (`NabehReportController`). `ReportQueue` runs the worker later, possibly after a restart (`WORKER_RESTARTED`). The worker log `Report {} failed` carries a report id and no trace id, so it cannot be opened next to the request that queued it. A schedule tick has no HTTP parent at all. An `ApplicationRunner` schedules a fixed-delay task on the `nabeh-schedule-tick` daemon thread, and that task calls `ScheduleTicker.tick`, which calls `ScheduleService.tick`.

**MCP and `run-sql`.** A tool call at `/mcp` enters the same pipeline or `SqlRunnerService`. The MCP audit event already carries `requestId` (`req-` plus 8 hex characters) and `durationMs`, and it is written as a JSON line on the `NABEH_MCP_AUDIT` logger when audit is enabled. The `run-sql` info log carries `actor`, `outcome`, `rows`, and `durationMs`, with no request id. Neither records a trace id, and the MCP call is not a child of the HTTP span that carried it, because no such span exists today. The gap is the trace id, not the id itself.

**What this section is not claiming.** Metrics, health, and the ask audit stay. They are aggregates or a stored row. The missing piece is one id shared by the HTTP request, the stage hops, the worker that runs later, and the log lines those hops emit.

### 2.3 What this design does not try to fix

- Scraping stdout from MySQL, Redis, Garage, or Traefik. Only `nabeh-server` exports logs.
- Replacing the ask audit or the MCP audit. Those remain the durable record of question and SQL.
- Shipping a vendor backend, an OTel Collector sidecar, or a Java agent. The Boot starter is the SDK. A collector is a valid receiver when the operator points the OTLP URLs at one.
- Changing `nabeh-demo`. The demo stays free of the OpenTelemetry starter.

## 3. Goals and non-goals

### 3.1 Goals

| ID | Goal |
|---|---|
| G1 | A host that depends only on `nabeh-spring-boot-starter` does not pull the OpenTelemetry SDK or an exporter. |
| G2 | `nabeh-server` exports traces, logs, and metrics as OTLP. The operator configures that export only through `nabeh.otel.*`. The same properties work against any OTLP receiver. The Compose sample points them at OpenObserve. |
| G3 | With `nabeh.otel.enabled=false` (the jar default) the server does not open a connection to a receiver and does not log export failures. |
| G4 | An ask, an MCP tool call, a report run, and a schedule run each produce a span tree whose children are the pipeline stages. |
| G5 | A down OTLP receiver never fails an ask, a report, or startup. |
| G6 | Spans and exported logs never contain result cells, sample rows, prompts, completions, JDBC URLs, or passwords. The question and the generated SQL are exported only when `nabeh.otel.include-statement=true`, which the Compose sample turns on. Exception class, message, and stack trace are always exported, with length caps. Redaction is an allowlist, enforced twice and covered by a leak test (§7, §11). |
| G7 | The browser UI for OpenObserve is `http://localhost/openobserve`, on the same Traefik `:80` entrypoint as the rest of the stack. |

### 3.2 Non-goals

| ID | Non-goal |
|---|---|
| N1 | Tracing inside `nabeh-core`. Stages are observed from the starter, which already owns `DefaultNabehService` and `DefaultSqlPlanner`. |
| N2 | A second metrics API. Existing Micrometer meters are the metrics. OTLP is only the export path. |
| N3 | Tail sampling, exemplars, or Nabeh shipping a collector processor chain. §7.4 recommends a collector-side `redaction` or `attributes` processor as a second layer in production, but the server does not depend on one. |
| N4 | Bundling OpenObserve in the Helm chart. |
| N5 | Authenticating the OpenObserve UI with Nabeh's session. It has its own login, same as Garage and Redis Insight. |
| N6 | A supported way to set `management.opentelemetry.*` or `management.otlp.*`. Those keys are an implementation detail the post-processor writes. |

## 4. Decisions

| ID | Decision | Rejected | Why |
|---|---|---|---|
| D1 | Optional means the SDK is not on the starter classpath. The server adds `spring-boot-starter-opentelemetry`. | A `nabeh.otel.enabled` flag in the starter that still ships the SDK | The starter's other optional integrations (Redis, S3, Liquibase, actuator) stay off the consumer classpath until the host asks for them. An unused exporter that dials `localhost:4318` fails that rule. Boot 4's OTLP metrics registry defaults its URL to `http://localhost:4318/v1/metrics` when the starter is present and the URL is unset. |
| D2 | One switch, `nabeh.otel.enabled`, default `false` in `nabeh-server`. Compose sets `NABEH_OTEL_ENABLED=true`. | Export on in every `java -jar` run | Tests and a laptop run without a collector must stay quiet. The supported "server with telemetry" path is Compose, which sets the switch and the endpoints together. |
| D3 | A server `EnvironmentPostProcessor` is the only writer of the Boot export keys. When `nabeh.otel.enabled=false` it forces `management.tracing.export.enabled=false`, `management.tracing.export.zipkin.enabled=false`, and the three OTLP `enabled` flags false, and it ignores `nabeh.otel.endpoint`, host, port, `metrics-endpoint`, and authorization. When the switch is true it requires a target (§8.1), builds the trace and log URLs, builds the metrics URL per D4, copies `nabeh.otel.transport` onto traces and logs only, copies `nabeh.otel.authorization` onto every signal that is enabled, sets the trace and log OTLP `enabled` flags true, and sets the metrics OTLP `enabled` flag only when an HTTP metrics URL was built. Any `management.opentelemetry.*` or `management.otlp.*` value an operator set is overwritten. Register it from `nabeh-server` in `META-INF/spring/org.springframework.boot.env.EnvironmentPostProcessor`. | Operators setting Boot export properties, or a silent no-op when the target is missing | Boot's property names move between releases. One Nabeh namespace stays stable. The metrics registry otherwise defaults to `http://localhost:4318/v1/metrics`, and Zipkin defaults to `http://localhost:9411`. |
| D4 | The server speaks OTLP and nothing else. `nabeh.otel.transport` is `http` (default, protobuf) or `grpc`, and it applies to traces and logs only. The post-processor copies that value onto Boot's trace and log transport properties. Metrics stay on HTTP. Micrometer writes them with an HTTP POST to `management.otlp.metrics.export.url`, which has no gRPC transport. `transport=grpc` does not point that URL at the gRPC base and does not turn metrics into gRPC. With `transport=http`, the metrics URL is `{base}/v1/metrics` and metrics export is enabled. With `transport=grpc`, traces and logs use `{base}` with no `/v1` suffix. Metrics then use `nabeh.otel.metrics-endpoint` when it is set: an `http` or `https` base with no trailing slash, and the server appends `/v1/metrics`. When it is blank, the post-processor sets `management.otlp.metrics.export.enabled=false` and logs one INFO that OTLP metrics are off and `/actuator/metrics` still serves the meters. `metrics-endpoint` set while `transport=http` fails startup. A `metrics-endpoint` that is not `http` or `https`, or that already ends in `/v1/metrics`, fails startup. | Sending metrics at the gRPC port, or a separate transport property per signal | A collector on port 4317 accepts gRPC traces and logs. It does not accept Micrometer's HTTP metrics POST. The HTTP metrics port is a different URL, so it is its own property and only used when the operator wants OTLP metrics beside gRPC traces. |
| D5 | The operator target is `nabeh.otel.endpoint`, or `nabeh.otel.scheme` + `host` + `port` with an optional `path`. `nabeh.otel.authorization` is the `Authorization` header value for every signal that is enabled, or blank for none. The jar defaults every one of these to empty except `scheme=http` and `transport=http`. Compose writes the OpenObserve host, port, path, and Basic value only in `.env.example`. | Three vendor URLs, or a generic header map as the supported interface | One base works for a collector (`http://otel:4318`) and for OpenObserve (`http://openobserve:5080/api/default`). The server appends `/v1/traces`, `/v1/logs`, and `/v1/metrics` for HTTP. On gRPC, traces and logs use the base with no suffix, and the metrics URL follows D4. Authorization is the header receivers actually use; a different header name would be a later `nabeh.otel.*` property, not a Boot key. |
| D6 | `nabeh-server` does not `depends_on` the Compose sample. | Startup blocked until OpenObserve is healthy | G5. Export is batched and asynchronous. A missing receiver drops spans after the queue fills. |
| D7 | Sampling is `nabeh.otel.sampling-probability`. Unset leaves Boot's default `0.1`. Compose sets `1.0`. The post-processor copies a set value onto `management.tracing.sampling.probability`. | Always sample everything, or documenting the Boot key as the switch | A local stack should show the one ask the developer just sent. Production does not need every request. The operator still only sees a `nabeh.otel.*` name. |
| D8 | Nabeh span keys are low-cardinality: stage name, `attempt`, outcome, cache hit or miss, `fastMode`, dialect, error class, row count, model id. The question and the SQL are the exception, because a trace without them cannot explain a slow or wrong ask. With `nabeh.otel.include-statement=true` the high-cardinality keys `nabeh.question` (on `nabeh.ask`) and `nabeh.sql` (on `nabeh.ask` and on the `GENERATE`, `VALIDATE`, and `EXECUTE` stage spans, one per attempt) are added, each truncated to `nabeh.otel.statement-max-length` (default 4096 characters, marker `…[truncated]`). The jar default is `false`. The Compose sample sets `true`. When the flag is on, startup logs one WARN naming the receiver host. | Hide both everywhere by default and in Compose, or put them on every span without a cap | The question and the SQL are what an operator reads first when an ask is slow or wrong, and a repair is invisible without the SQL of each attempt. The OTLP receiver is a different store from the ask audit, with its own login, retention, and readers, so the jar and a bare `java -jar` stay `false`. Compose is a local receiver the developer owns, so it is `true`. A production install opts in knowingly, and the startup warning makes that visible. |
| D9 | Redaction is an allowlist, not a list of banned names. An `ObservationFilter` in the starter keeps only approved keys and removes every other key from `nabeh.*` observations and from the framework observations Nabeh depends on. Approved keys: Nabeh's own low-cardinality keys (D8), `nabeh.question` and `nabeh.sql` when `include-statement=true`, and a fixed list for framework spans (HTTP method, status, outcome, and URI template with no query string; Spring AI model, operation, and token usage; JDBC none). Framework statement keys (`spring.jdbc.query`) and Spring AI prompt and completion keys are never on the list, whatever `include-statement` says. Nabeh's own `nabeh.sql` is the only SQL carrier. Spring AI prompt and completion logging is also set off explicitly: `spring.ai.chat.observations.log-prompt=false` and `spring.ai.chat.observations.log-completion=false`. A second, independent allowlist runs at the export boundary (D19). | A denylist of known key names, or trusting the framework defaults | A denylist re-opens the leak whenever Spring Boot, Spring AI, or Micrometer adds or renames a key. The answer stage sends sample rows to the model, and those rows must not become span attributes after a dependency upgrade. Approved framework key names are confirmed against the pinned versions at implementation time and pinned by the filter test. |
| D10 | A report or schedule does not keep the admitting span open until the file is written. Admission records a span link. The worker starts its own root span `nabeh.report` or `nabeh.schedule` and copies the W3C trace id onto the link. | One span held across the queue | A span open for minutes hides the real work and breaks exporters that time out a batch. |
| D11 | OpenObserve UI is served at `/openobserve` with `ZO_BASE_URI=/openobserve` and `ZO_WEB_URL=http://localhost/openobserve`. Traefik does not strip the prefix. The ingestion path is not assumed: it is chosen by the §9.1 ingestion gate, since `ZO_BASE_URI` may also move the API under `/openobserve`. | `StripPrefix`, or publishing `:5080` | Garage and Redis Insight are already path-mounted on `:80`. StripPrefix breaks an app that expects its own base path. The known OpenObserve UI bug that still requests `/config` at the site root (openobserve/openobserve#11599) is an implementation gate: if the pinned image still does that, fall back to publishing `127.0.0.1:5080:5080` and drop the Traefik route, and record that in this table. |
| D12 | No `-javaagent`. | The OpenTelemetry Java agent beside the Boot starter | Two SDKs double-instrument the same HTTP and JDBC calls. |
| D13 | Propagation stays W3C (`traceparent`). An inbound header on `/nabeh/api/**` or `/mcp` is the parent. | A Nabeh-specific correlation header | OTLP receivers and clients already understand W3C. |
| D14 | One `nabeh.stage` span per stage execution. `DefaultSqlPlanner` opens `INTERPRET`, `PLAN`, `GENERATE`, `VALIDATE`, and `EXPLAIN`. `DefaultNabehService` opens `EXECUTE` and `ANSWER`. `EXPLAIN` has a span and a timer. It covers the dry-run on the reader pool and each of its syntax/schema repair attempts, which run after the VALIDATE timer is recorded. `Stage` in `nabeh-api` gains an `EXPLAIN` value between `VALIDATE` and `EXECUTE`. `DefaultSqlPlanner` puts one `stageTimings` entry for `EXPLAIN`, measured from the first dry-run to the last, repairs included, and only when the EXPLAIN check actually runs. The existing loop in `DefaultNabehService` then records `nabeh.stage.explain` with no new timer code (D15). The entry also shows up wherever `stageTimings` is already exposed (`QueryResult`, the ask audit `stageTimingsJson`), so those consumers see one new key. No new `StageEvent` is added for it. A guard repair that runs before `stageTimings` records `VALIDATE`, or a JDBC repair that calls `plan` again, closes the failed span and opens a new one with `attempt` counted from 1. An `EXPLAIN` syntax or schema failure does the same for the `EXPLAIN` span: the failed span closes, and the repair model call, the inner `validateSql` loop, and the next dry-run run under a new `EXPLAIN` span with `attempt` one higher. That inner loop still emits `Stage.VALIDATE` events. It does not open a `VALIDATE` span, because `VALIDATE` is already closed. The `EXPLAIN` JDBC call is a child of the `EXPLAIN` span that was current, never of `VALIDATE` or `EXECUTE`. `validateAndExplain` is the report path (`ReportGenerationService.validateDirect`). It runs the dry-run once, with no repair. When the check runs it opens one `EXPLAIN` span with `attempt=1` and puts one `EXPLAIN` timing on the returned plan. The span's parent is `nabeh.report`. The report worker records `nabeh.stage.explain` from that entry, because this path does not go through `DefaultNabehService`. `EXPLAIN` does not run on a cache hit, so it records no timing and no span there. It records none either when the EXPLAIN check is disabled or no analyzer is configured. On a cache hit, `INTERPRET`, `PLAN`, and `GENERATE` record a `0` timing and open no span. `VALIDATE`, `EXECUTE`, and `ANSWER` are real spans. | One span per stage name for the whole ask, reopened on repair | The planner and the service already split those stages, and a repair runs some of them again. |
| D15 | Keep recording `nabeh.stage.{stage}` and `nabeh.asks` from the existing `stageTimings` and counter code. The observations `nabeh.ask`, `nabeh.stage`, `nabeh.mcp`, `nabeh.report`, and `nabeh.schedule` feed tracing. A `MeterFilter` bean in the starter denies exactly those five meter names, by exact match, whether or not tracing is on. The rule does not use `management.metrics.enable.*`, because that key is a name prefix and would also remove `nabeh.asks`, `nabeh.stage.*`, `nabeh.mcp.*`, and `nabeh.schedule.*`. | Replace the timers with observation meters, or record both | N2. Exact names leave the counter `nabeh.asks`, every `nabeh.stage.<stage>` timer, and the `nabeh.mcp.*` and `nabeh.schedule.*` meters registered. |
| D16 | OTLP logs use Boot's exporter plus `io.opentelemetry.instrumentation:opentelemetry-logback-appender-1.0` on `nabeh-server` only. `logback-spring.xml` declares `OpenTelemetryAppender`. A server configuration calls `OpenTelemetryAppender.install` only when `nabeh.otel.enabled=true`. | Setting the logs endpoint and expecting Logback to export | Boot 4 configures the OTLP log exporter. It does not attach that exporter to Logback. Without the appender, the receiver gets traces and metrics and no log lines. |
| D17 | `application.properties` sets `nabeh.otel.enabled=false`, `nabeh.otel.include-statement=false`, and `nabeh.otel.statement-max-length=4096` only. It contains no URL, host, port, path, Authorization value, and no `management.*` key. | Compose's OpenObserve values copied into the jar, or publishing Boot export keys as the configuration guide | A hardcoded target would make every install talk to that sample. A Boot key in the guide would have to be rewritten on the next Spring release. |
| D18 | Exception class, message, and stack trace are kept. They are exported on the span `exception` event and on OTLP log records, because a log line such as "JDBC execute failed" cannot be debugged without them. They are never a span key or a meter tag. The message is capped at 2048 characters and the stack trace at 16384 characters, each with a truncation marker. When the exception is data-bearing (an `SQLException`, a Spring `DataAccessException`, or a Spring AI model client error, matched anywhere in the cause chain) and `include-statement=false`, single-quoted literals in the message are replaced with `?`. With `include-statement=true` the message is exported as is, after the cap. That exception rule does not cover a log body that has no throwable. D19 does. Stack frames are class names and line numbers and are not masked. | Drop the message and the stack trace, or export them with no limit | Dropping them removes the main debugging signal. Exporting them blind leaks database values: a duplicate-key error carries the literal (`Duplicate entry 'x@y.com'`), and a model error can echo a prompt fragment. Masking only the data-bearing sources keeps NPEs, timeouts, config errors, and Nabeh's own exceptions fully readable. |
| D19 | The server installs a redacting exporter pair, a `SpanExporter` and a `LogRecordExporter`, around Boot's OTLP exporters, only when `nabeh.otel.enabled=true`. `SpanProcessor.onEnd` receives read-only data and cannot rewrite it, so the redaction wraps the exporters. For spans the wrapper drops every attribute whose key is not on the D9 allowlist, drops baggage, and applies D18 to `exception` events. For logs it drops every attribute except `code.*`, `thread.*`, `exception.*`, `trace_id`, and `span_id`. When `include-statement=false` it then rewrites the body, and `exception.message` if present, whether or not a throwable is attached. First it replaces single-quoted literals with `?` (the same replacement as D18). If the text still contains a SQL statement, the whole body is replaced with `[redacted]`. A statement is text whose first SQL keyword, at the start or after whitespace or a semicolon, is one of WITH, SELECT, EXPLAIN, INSERT, UPDATE, or DELETE, case-insensitive. This covers `log.warn("EXPLAIN inspection failed or unsupported: {}", e.getMessage())`, where the database text is interpolated and the throwable is not passed, and a third-party `WARN` that prints the statement. When `include-statement=true` the body is exported after the 2048 cap, including SQL a logger interpolated. The cap applies after rewriting. The OTLP logback appender is set to export `INFO` and above, with `captureMdcAttributes`, `captureKeyValuePairAttributes`, and `captureExperimentalAttributes` all off. Nabeh code does not put the question, the SQL, or a cell value into a log message above `DEBUG`. | One filter at the observation level only, or a logger allowlist | The observation filter cannot see logs, and third-party loggers at `WARN` or `ERROR` also reach the appender. One exporter boundary covers every signal and every library, including ones added later. The two layers fail independently. |
| D20 | Actor id and tenant id are allowed as high-cardinality span keys and as log fields. They are never a meter tag and never a low-cardinality observation key, so they cannot multiply series. The ask audit already stores them, but the audit is Nabeh's own database with Nabeh's access control. The OTLP receiver is a separate store, so the same rule as D8 applies: an operator who cannot let the receiver hold user identifiers leaves them off the receiver by running a receiver-side processor (§7.4). | Treat "already on the audit" as the reason to export them everywhere | Identifiers can be emails or user names, which are personal data in a third-party store. As a meter tag they would also blow up cardinality. |
| D21 | Transport safety. If `nabeh.otel.authorization` is set and the effective scheme is `http` and the host is not loopback, startup logs one WARN that the credential travels in clear text. It does not fail, because the Compose sample uses a plain-HTTP Docker network. The Authorization value is never logged, and `/actuator/env` and `/actuator/configprops` do not show it, because the server leaves Boot's `management.endpoint.env.show-values` and `configprops.show-values` at their default `NEVER`. Inbound `traceparent` is honoured as the parent (D13), including its sampled flag. A public deployment strips `traceparent` at the edge (Traefik) from untrusted callers. | Fail startup on plain HTTP, or leave transport and actuator exposure unspecified | A hard failure would break the local sample. The risk is real in a cluster, so it is made loud and testable instead of silent. |

## 5. Module split

| Module | Change |
|---|---|
| `nabeh-api` | `Stage` gains `EXPLAIN` between `VALIDATE` and `EXECUTE`. `nabeh-core` is unchanged. |
| `nabeh-spring-boot-starter` | Observations in `DefaultSqlPlanner` (`plan` and `validateAndExplain`) and `DefaultNabehService` (D14). No OpenTelemetry dependency. A missing `ObservationRegistry` uses the no-op registry. The statement filter and `nabeh.otel.include-statement` live here. The existing `nabeh.stage.{stage}` timer recording stays, the report worker records `nabeh.stage.explain` from the `validateAndExplain` timing, and a `MeterFilter` drops the five observation meter names by exact match (D15). |
| `nabeh-mcp` | One observation around each tool call, same registry rule. No new dependency. |
| `nabeh-server` | `spring-boot-starter-opentelemetry` and the Logback appender (D16). `nabeh.otel.enabled=false`. The post-processor from D3. The redacting `SpanExporter` and `LogRecordExporter` and the exception masking from D18 and D19. The startup warnings from D8 and D21. |
| `nabeh-demo` | None. |
| `docker/compose` | OpenObserve service, Traefik route, volume, `.env.example` entries. |
| Helm | Document the same env vars. Do not add an OpenObserve subchart. `nabeh.otel.enabled` stays false in `values.yaml`. |

`Observation` is already the API Spring MVC, JDBC, and Spring AI use. Spans appear only when the server's tracing bridge is active. With the bridge absent, a Nabeh observation records no span. With the bridge present, the existing timers are still recorded by the current code. In both cases the `MeterFilter` drops the five observation meter names by exact match, so the existing timers are unchanged (D15).

## 6. Span tree

Names below are the observation names. Low-cardinality keys are in parentheses.

```mermaid
flowchart TD
    HTTP["http server span<br/>MVC, automatic"] --> Ask["nabeh.ask<br/>outcome, fastMode, cache"]
    Ask --> S1["nabeh.stage stage=INTERPRET"]
    Ask --> S2["nabeh.stage stage=PLAN"]
    Ask --> S3["nabeh.stage stage=GENERATE"]
    Ask --> S4["nabeh.stage stage=VALIDATE"]
    Ask --> SE["nabeh.stage stage=EXPLAIN<br/>attempt, timer nabeh.stage.explain"]
    Ask --> S5["nabeh.stage stage=EXECUTE"]
    Ask --> S6["nabeh.stage stage=ANSWER"]
    S5 --> JDBC["jdbc span, automatic<br/>no statement text, EXECUTE carries nabeh.sql"]
    SE --> JDBCE["jdbc span, automatic<br/>EXPLAIN dry-run"]
    SE --> LLMR["Spring AI chat span, automatic<br/>EXPLAIN repair call"]
    S3 --> LLM["Spring AI chat span, automatic<br/>prompt stripped"]
    S4 --> LLMV["Spring AI chat span, automatic<br/>guard repair call"]
```

| Observation | Started from | Notes |
|---|---|---|
| HTTP server | Spring MVC, already automatic once tracing is on | Parent of a synchronous ask and of an SSE ask. The SSE span stays open until the stream closes; stage children close when the stage finishes. |
| `nabeh.ask` | `DefaultNabehService` | One per `ask` / streamed ask. Children are the stage spans that actually run. With `include-statement=true` it carries `nabeh.question` and the final `nabeh.sql` (D8). Actor and tenant ids are high-cardinality keys here (D20). |
| `nabeh.stage` | `DefaultSqlPlanner` for `INTERPRET`, `PLAN`, `GENERATE`, `VALIDATE`, `EXPLAIN`. `DefaultNabehService` for `EXECUTE` and `ANSWER`. | One span per execution, not one span per enum for the ask. Low-cardinality keys: `stage`, `attempt` (from 1), error class. The exception message and stack trace are on the span `exception` event, not on a key (D18). With `include-statement=true`, `GENERATE`, `VALIDATE`, and `EXECUTE` also carry `nabeh.sql` for that attempt (D8). `EXPLAIN` carries no `nabeh.sql`. Its timer `nabeh.stage.explain` covers the dry-run and all repair attempts together, while the spans split them per attempt. |
| `nabeh.mcp` | `NabehMcpTools` | Key `tool` is `ask`, `get-schema`, `search-schema`, `explain-schema`, or `run-sql`. The `ask` tool's `nabeh.ask` span is a child. |
| `nabeh.report` | Report worker | Root span. Link to the admission span. Keys: `format`, `origin` (`QUESTION`, `SAVED`, `SCHEDULE`), `outcome`. When `validateAndExplain` runs the dry-run, its `EXPLAIN` span is a child, `attempt=1`, with no repair sibling. |
| `nabeh.schedule` | `ScheduleService` tick | Root span. Child is the report span via a link, not a parent that lives until the file is stored. |

Repair and cache hits follow D14. A guard repair inside `DefaultSqlPlanner`, or a JDBC repair that calls `plan` again from `DefaultNabehService`, closes the failed stage span before the next attempt starts. The next attempt is a sibling under `nabeh.ask`, with `attempt` one higher. `EXECUTE` does not stay open across that re-plan. On a cache hit the planner records `0` for `INTERPRET`, `PLAN`, and `GENERATE`; those placeholders are not spans. The cached SQL then runs the real `VALIDATE` span, followed by the service's `EXECUTE` and `ANSWER` spans, so the tree is `VALIDATE`, `EXECUTE`, `ANSWER`.

The `EXPLAIN` dry-run and its repair loop are not under `VALIDATE`: the VALIDATE timer and span are already closed when they start. `DefaultSqlPlanner` opens a `nabeh.stage` span with `stage=EXPLAIN` for the first dry-run, as a child of `nabeh.ask`. If the dry-run fails on syntax or schema, that span closes with the error class, the repair model call runs under a new `EXPLAIN` span with `attempt` one higher, and the dry-run repeats. The Spring AI chat spans of those repair calls, including the inner `validateSql` loop, and the automatic JDBC span for the `EXPLAIN` statement are children of the `EXPLAIN` span that was current when they ran. That inner loop keeps emitting `Stage.VALIDATE` events and does not open a `VALIDATE` span. The `EXPLAIN` failure warning is logged inside that span, so it can carry the trace id (§2.2). The timer is separate from the spans: `DefaultSqlPlanner.plan` puts one `Stage.EXPLAIN` entry in `stageTimings`, from the first dry-run to the last, so `nabeh.stage.explain` records one value per ask that ran the check, while the spans show each attempt. `validateAndExplain` puts its own single `EXPLAIN` timing when the check runs, and the report worker records `nabeh.stage.explain` from it. The span is a child of `nabeh.report`.

JDBC on `nabehDataSource` must show up as a child of `EXECUTE` for the query and of `EXPLAIN` for the dry-run. Boot instruments `DataSource` beans when the tracing starter is present. The implementation checks the reader pool specifically, because it is not the primary application datasource. If Boot only wraps the primary, add the observation proxy to `nabehDataSource` and leave the persistence pool to Boot's default.

Virtual threads are on (`spring.threads.virtual.enabled=true`). The OpenTelemetry starter brings Micrometer context propagation, which covers MVC and Boot's virtual-thread executor. Nabeh-owned executors (report worker, schedule ticker, retention sweeps) restore the captured observation at the start of the task. Sweeps do not need a span unless they already log a failure; a failure log is enough.

## 7. Redaction

Redaction is an allowlist with two enforcement points (D9, D19). The jar default is `nabeh.otel.include-statement=false`. The Compose sample sets it to `true`.

### 7.1 Rules

| Data | In a span or OTLP log |
|---|---|
| Result cells, sample rows, prompts, completions | Never. Not on the allowlist, so both layers remove them even if `include-statement=true`. |
| Question text | Only when `include-statement=true`: `nabeh.question` on `nabeh.ask`. Truncated to `statement-max-length`. |
| Generated SQL | Only when `include-statement=true`: `nabeh.sql` on `nabeh.ask` and on the `GENERATE`, `VALIDATE`, and `EXECUTE` stage spans, one per attempt, so a repair shows what changed. Truncated to `statement-max-length`. |
| Framework statement keys (`spring.jdbc.query`) | Never. `nabeh.sql` is the only SQL carrier. |
| JDBC URL, username, password | Never. |
| Semantic YAML, system prompt | Never. |
| Exception class | Allowed, as a low-cardinality key. |
| Exception message, stack trace | Allowed on the span `exception` event and on OTLP log records. Never a span key or meter tag. Capped (D18). Quoted literals in the message of a data-bearing exception are masked unless `include-statement=true`. A log body with no throwable gets the same quoted-literal mask, and a body that still contains a SQL statement becomes `[redacted]` (D19). |
| Actor id, tenant id | Allowed as high-cardinality span keys and log fields. Never a meter tag (D20). |
| Table and column names | Allowed. They appear in SQL and in database error text. They are schema, not data. A deployment whose schema names are sensitive must treat the receiver as holding them, whatever `include-statement` says. |
| Row count, column count, duration, outcome | Allowed. |
| Model id (`qwen3:4b`, `bge-m3`, …) | Allowed. Low cardinality. |

`include-statement=true` does not turn prompt or completion logging back on.

### 7.2 Enforcement

1. **Observation level (starter).** The `ObservationFilter` from D9 keeps only approved keys. A new framework key is dropped until someone adds it to the list on purpose.
2. **Export boundary (server).** The redacting `SpanExporter` and `LogRecordExporter` from D19 apply the same allowlist to every span and every log record that leaves the process, including records from third-party loggers, and apply the exception rule below. Baggage is not propagated and is dropped from exported data.

The layers are independent: a bug in one still leaves the other.

### 7.3 Exception text

| Signal | Class | Message | Stack trace |
|---|---|---|---|
| OTLP log record | Keep | Keep, capped at 2048 characters. With `include-statement=false`, quoted literals are masked and a body that still contains a SQL statement becomes `[redacted]`, throwable or not (D19). | Keep, capped at 16384 characters |
| Span `exception` event | Keep | Keep, capped, masked per D18 | Keep, capped |
| Span key, low-cardinality | Keep (`error`) | Never | Never |
| Meter tag | Class only | Never | Never |

On a span `exception` event, quoted-literal masking applies only when a data-bearing exception is in the cause chain and `include-statement=false`. NPEs, timeouts, config errors, receiver errors, and Nabeh's own exceptions are exported unmasked, because they are what an operator needs to debug. A log body is different: with `include-statement=false` the exporter masks it even when no throwable is attached (D19).

### 7.4 Production note

The server's redaction is the guarantee. These are extra layers an operator adds:

- Run an OpenTelemetry Collector between the server and the store, and enable its `redaction` or `attributes` processor. Use it to drop `nabeh.actor` and `nabeh.tenant`, or to hash them, when the store may not hold identifiers.
- Treat the receiver as holding what `include-statement` allows. Give it access control, a retention period, and encryption in transit, as for the ask audit.
- Leave `include-statement=false` on a receiver you do not control. The startup warning (D8) is the reminder.
- Use `https` for the target, or a loopback or private-network collector, whenever `authorization` is set (D21).

Export errors are logged by the SDK without the request body.

## 8. Configuration

### 8.1 Nabeh properties

These are the only export settings an operator sets. Environment variables use relaxed binding (`NABEH_OTEL_HOST`, and so on).

| Property | Default | Compose sample |
|---|---|---|
| `nabeh.otel.enabled` | `false` | `true` |
| `nabeh.otel.include-statement` | `false` | `true`. Exports `nabeh.question` and `nabeh.sql` (§7.1). Startup logs a WARN naming the receiver host. |
| `nabeh.otel.statement-max-length` | `4096` | Leave unset. Characters kept for `nabeh.question` and `nabeh.sql`, then `…[truncated]`. Must be at least `64`, otherwise startup fails. |
| `nabeh.otel.transport` | `http` | Leave unset. `grpc` switches traces and logs to gRPC. Metrics stay HTTP (D4). |
| `nabeh.otel.metrics-endpoint` | empty | Leave unset. Used only with `transport=grpc`. An HTTP or HTTPS base for Micrometer's metrics POST. The server appends `/v1/metrics`. Blank leaves OTLP metrics off. |
| `nabeh.otel.endpoint` | empty | Leave unset in the sample. A full base URL, including scheme and any path prefix, with no trailing slash and without `/v1/traces`. |
| `nabeh.otel.scheme` | `http` | Leave unset. Used only with host and port. |
| `nabeh.otel.host` | empty | `openobserve` |
| `nabeh.otel.port` | empty | `5080` |
| `nabeh.otel.path` | empty | `/api/default`, adjusted by the §9.1 gate. No trailing slash. |
| `nabeh.otel.authorization` | empty | `Basic …` for this sample. The header value, not the word `Authorization`. Blank sends no auth header. |
| `nabeh.otel.sampling-probability` | unset (Boot's `0.1`) | `1.0` |
| `nabeh.otel.environment` | empty | `compose`. Copied to the resource attribute `deployment.environment` when set. |

`nabeh.otel.enabled=true` needs exactly one target:

- `endpoint` set, and `host` blank, or
- `host` and `port` set, and `endpoint` blank.

Both, or neither, fails startup. `path` on `transport=grpc` fails startup. An `endpoint`, `path`, or `metrics-endpoint` that already ends in `/v1/traces`, `/v1/logs`, or `/v1/metrics` fails startup, because the server appends those suffixes for HTTP. `metrics-endpoint` set while `transport=http` fails startup. `enabled=false` ignores the target, `metrics-endpoint`, and the authorization value and disables OTLP and Zipkin export.

The HTTP base is `endpoint`, or `scheme://host:port` plus `path`. The server then exports:

| Signal | `transport=http` | `transport=grpc` |
|---|---|---|
| Traces | `{base}/v1/traces` | `{base}`, gRPC, no `/v1` suffix |
| Logs | `{base}/v1/logs` | `{base}`, gRPC, no `/v1` suffix |
| Metrics | `{base}/v1/metrics`, HTTP | `{metrics-endpoint}/v1/metrics`, HTTP, when `metrics-endpoint` is set. Otherwise OTLP metrics are disabled. |

`transport=grpc` never writes `{base}` into `management.otlp.metrics.export.url`. A gRPC collector that also accepts HTTP metrics is `nabeh.otel.endpoint=http://otel-collector:4317`, `nabeh.otel.transport=grpc`, and `nabeh.otel.metrics-endpoint=http://otel-collector:4318`. An HTTP collector is `nabeh.otel.endpoint=http://otel-collector:4318` with `metrics-endpoint` left empty. OpenObserve is host `openobserve`, port `5080`, path `/api/default`, transport left at `http`.

### 8.2 What the jar contains, and what the server writes

`application.properties` gains only:

```properties
nabeh.otel.enabled=false
nabeh.otel.include-statement=false
nabeh.otel.statement-max-length=4096
```

The post-processor (D3) writes the Boot keys. Operators do not set them, and `docs/configuration.md` does not list them as configuration. On the Boot 4.0 line the mapping is:

| From | To |
|---|---|
| built traces URL | `management.opentelemetry.tracing.export.otlp.endpoint` |
| built logs URL | `management.opentelemetry.logging.export.otlp.endpoint` |
| built metrics URL | `management.otlp.metrics.export.url` |
| `nabeh.otel.transport` | `management.opentelemetry.tracing.export.otlp.transport` and `management.opentelemetry.logging.export.otlp.transport`. Not copied onto metrics. |
| `nabeh.otel.authorization`, when non-blank | header `Authorization` on the trace and log header maps, and on the metrics header map when metrics export is enabled |
| `nabeh.otel.sampling-probability`, when set | `management.tracing.sampling.probability` |
| `nabeh.otel.environment`, when non-blank | `management.opentelemetry.resource-attributes.deployment.environment` |

Resource name stays `spring.application.name=nabeh-server`, already set. Log export still needs the appender in D16. The OTLP log line and the trace must share `traceId`.

### 8.3 Helm

`values.yaml` gains:

```yaml
nabeh:
  otel:
    enabled: false
    includeStatement: false
    statementMaxLength: 4096
    transport: http
    metricsEndpoint: ""
    endpoint: ""
    scheme: http
    host: ""
    port: ""
    path: ""
    authorization: ""
    samplingProbability: ""
    environment: ""
```

The chart emits only `NABEH_OTEL_*` environment variables. It does not emit `MANAGEMENT_*` export variables and it does not default the target to OpenObserve. `enabled: true` without a target fails startup (D3). `authorization` comes from the existing secret pattern. No OpenObserve templates.

### 8.4 Logs

`spring-boot-starter-opentelemetry` exports logs only after a Logback appender is installed (D16).

`nabeh-server` adds `io.opentelemetry.instrumentation:opentelemetry-logback-appender-1.0`. `src/main/resources/logback-spring.xml` keeps the Boot console appender and adds:

```xml
<appender name="OTEL" class="io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender"/>
```

Add a `ThresholdFilter` at `INFO` to the `OTEL` appender, and set `captureMdcAttributes`, `captureKeyValuePairAttributes`, and `captureExperimentalAttributes` to off (D19). Reference `OTEL` from the root logger next to the console appender. An uninstalled appender drops events, so the default `nabeh.otel.enabled=false` path does not export. Every record the appender produces passes through the redacting `LogRecordExporter` (D19) before it leaves the process, with the exception rule from §7.3.

A server `@Configuration` active only when `nabeh.otel.enabled=true` calls `OpenTelemetryAppender.install(openTelemetry)` with the auto-configured `OpenTelemetry` bean. Do not install it when the switch is false.

If Boot 4.0.8's console pattern does not already print `%X{traceId}` and `%X{spanId}`, set `logging.pattern.correlation` to include them. Do not replace the console appender to get that.

## 9. Compose service

Add the service to `docker/compose/compose.yaml`. Pin the image tag at implementation time to a release of `public.ecr.aws/zinclabs/openobserve`. Do not use `latest`. Record the chosen tag next to the other pinned images (`traefik:v3.7.17`, `dxflrs/garage:v2.5.0`).

```yaml
openobserve:
  image: public.ecr.aws/zinclabs/openobserve:<pinned>
  container_name: nabeh-openobserve
  environment:
    ZO_ROOT_USER_EMAIL: ${ZO_ROOT_USER_EMAIL}
    ZO_ROOT_USER_PASSWORD: ${ZO_ROOT_USER_PASSWORD}
    ZO_LOCAL_MODE: "true"
    ZO_LOCAL_MODE_STORAGE: disk
    ZO_DATA_DIR: /data
    ZO_BASE_URI: /openobserve
    ZO_WEB_URL: http://localhost/openobserve
  labels:
    - traefik.enable=true
    - traefik.http.routers.openobserve.rule=Path(`/openobserve`) || PathPrefix(`/openobserve/`)
    - traefik.http.routers.openobserve.entrypoints=web
    - traefik.http.services.openobserve.loadbalancer.server.port=5080
  volumes:
    - nabeh-openobserve-data:/data
  healthcheck:
    # Confirm the path on the pinned tag. /healthz is the documented probe.
    test: ["CMD", "wget", "-q", "--spider", "http://127.0.0.1:5080/healthz"]
    interval: 30s
    timeout: 5s
    retries: 5
    start_period: 20s
```

The image may not contain `wget`. If the probe binary is missing, use whatever HTTP client the pinned image actually ships, and keep the check inside the container. Do not add a sidecar just to run `curl`.

Header comment at the top of `compose.yaml` and `.env.example` gains:

```text
#   http://localhost/openobserve    OpenObserve (logs, metrics, traces)
```

`.env.example` gains the dev credentials and the export switch. The password is a local default, in the same file as the other dev passwords, with a comment to replace it before the port is reachable beyond the laptop. Root user is created only on first boot against an empty volume; changing the env later does not rotate it.

```text
ZO_ROOT_USER_EMAIL=root@example.com
ZO_ROOT_USER_PASSWORD=nabeh-observe
NABEH_OTEL_ENABLED=true
# Show the question and the SQL on spans. Local receiver only. Leave unset
# (false) for any receiver you do not control.
NABEH_OTEL_INCLUDE_STATEMENT=true
NABEH_OTEL_HOST=openobserve
NABEH_OTEL_PORT=5080
# Provisional until the §9.1 gate. A collector sample leaves PATH empty and
# uses port 4318. Regenerate the Basic value if the email or password changes:
#   echo -n 'root@example.com:nabeh-observe' | base64
NABEH_OTEL_PATH=/api/default
NABEH_OTEL_AUTHORIZATION=Basic cm9vdEBleGFtcGxlLmNvbTpuYWJlaC1vYnNlcnZl
NABEH_OTEL_SAMPLING_PROBABILITY=1.0
NABEH_OTEL_ENVIRONMENT=compose
```

The base64 value above is the encoding of those two dev strings. Implementation must regenerate it rather than trust this comment if the password changes. If the ingestion gate selects the `/openobserve/api/default` prefix, change `NABEH_OTEL_PATH` only. Do not copy these values into `application.properties`, and do not add `MANAGEMENT_*` variables.

`nabeh-server` reads `NABEH_OTEL_*` from `.env.example`. It does not list OpenObserve under `depends_on`. Another Compose file can point the same variables at a collector or any other OTLP receiver without changing the server image.

Volume `nabeh-openobserve-data` joins the existing `volumes:` block. gRPC `5081` is not published. OpenObserve's own phone-home, if the pinned image still has one, is turned off with the variable that image documents; do not invent a name.

### 9.1 UI gate

Before merging the Traefik route, open `http://localhost/openobserve/` and confirm the UI loads its config from `/openobserve/config` rather than `/config`. If the pinned image still calls the site root, use D11's fallback (loopback `:5080`, no Traefik route) and say so in the Compose header.

Ingestion does not use the UI path. A trace can succeed while the UI gate fails, and the other way around. Check both.

Ingestion gate (required for this sample): with `ZO_BASE_URI=/openobserve` set on the pinned image, POST a minimal OTLP/HTTP protobuf payload from inside the Compose network to both `http://openobserve:5080/api/default/v1/traces` and `http://openobserve:5080/openobserve/api/default/v1/traces`. Record which returns 2xx. Set `NABEH_OTEL_PATH` to `/api/default` or `/openobserve/api/default` so the server's `{base}/v1/traces` matches that 2xx URL. If neither works, stop and pick a different base-URI strategy before merging. The gate does not change `application.properties`.

## 10. Failure behavior

| Failure | Result |
|---|---|
| OTLP receiver down, switch on | Asks succeed. The SDK logs an export error and drops data after `management.opentelemetry.tracing.export.max-queue-size` (Boot default 2048). |
| Switch off, endpoints set | Post-processor disables OTLP and Zipkin. Endpoints are ignored. The Logback appender is not installed. |
| Switch on, no endpoint and no host/port | Startup fails. Setting both `endpoint` and `host` also fails. |
| `transport=grpc`, `metrics-endpoint` blank | Traces and logs export over gRPC. OTLP metrics stay off. Startup logs one INFO. `/actuator/metrics` still serves the meters. |
| `transport=grpc`, `metrics-endpoint` set | Traces and logs use the gRPC base. Metrics POST to `{metrics-endpoint}/v1/metrics` over HTTP. |
| `transport=http` with `metrics-endpoint` set | Startup fails. HTTP mode already builds the metrics URL from the one target. |
| Switch on, bad `nabeh.otel.authorization` | Export fails the same way as a down backend. Startup still succeeds. The acceptance test is what catches a wrong value. |
| `include-statement=true` | Question and SQL are visible to anyone who can read the OTLP receiver, and so are the table and column names in them. Startup logs one WARN naming the receiver host. The OpenObserve dev password in `.env.example` is not a production control. |
| `statement-max-length` below `64` | Startup fails. |
| `authorization` set, scheme `http`, non-loopback host | Startup succeeds and logs one WARN that the credential travels in clear text (D21). |
| A framework or library adds a new span key or log attribute | Dropped by the allowlist at both layers until it is added on purpose (D9, D19). |
| The redacting exporter throws while rewriting a record | The record is dropped, never exported unredacted. The ask is unaffected (G5). |

## 11. Tests

| Test | Asserts |
|---|---|
| Server context test, export on | `nabeh.otel.enabled=true`, `host=openobserve`, `port=5080`, `path=/api/default`, and an authorization value. The mapped trace URL is `http://openobserve:5080/api/default/v1/traces`, and logs and metrics use the same base with `/v1/logs` and `/v1/metrics`. Each signal's `Authorization` header equals `nabeh.otel.authorization`. A pre-set `management.otlp.metrics.export.url` was overwritten. The `MeterFilter` drops the `nabeh.stage` observation meter by exact name, while `nabeh.stage.generate` and `nabeh.asks` stay registered. |
| Server context test, endpoint form | `nabeh.otel.endpoint=http://otel-collector:4318` maps to `http://otel-collector:4318/v1/traces` and the two sibling signal URLs, all HTTP. `transport=grpc` with `endpoint=http://otel-collector:4317` and no `metrics-endpoint` maps traces and logs to that base with transport `grpc` and does not append `/v1/traces`. `management.otlp.metrics.export.url` is not that base, and `management.otlp.metrics.export.enabled` is false. The same gRPC endpoint plus `metrics-endpoint=http://otel-collector:4318` sets the metrics URL to `http://otel-collector:4318/v1/metrics` and leaves the metrics transport unset. `metrics-endpoint` with `transport=http` fails startup. |
| Server context test, export on, no target | `nabeh.otel.enabled=true` with endpoint, host, and port blank fails startup. Endpoint and host both set fails startup. |
| Starter unit test with a capturing `ObservationRegistry` | `INTERPRET` through `VALIDATE`, and `EXPLAIN`, start in `DefaultSqlPlanner`. `EXECUTE` and `ANSWER` start in `DefaultNabehService`. A repair opens a second span with `attempt=2` and does not leave the first span open. A forced `EXPLAIN` syntax/schema failure opens `EXPLAIN` `attempt=1`, then `attempt=2` for the repair, each a child of `nabeh.ask` and a sibling of the closed `VALIDATE`. A model call and a JDBC call made during `EXPLAIN`, including the inner `validateSql` loop, have the current `EXPLAIN` span as parent, not `VALIDATE` and not `EXECUTE`. That loop emits `Stage.VALIDATE` events and opens no `VALIDATE` span. `stageTimings` carries one `EXPLAIN` entry, and the `nabeh.stage.explain` timer is registered once for the ask with a duration that covers both attempts. `validateAndExplain` opens one `EXPLAIN` span with `attempt=1` and one timing when the check runs, and neither when the check is off. With the EXPLAIN check off on `plan`, no `EXPLAIN` entry and no timer exist. A cache hit opens `VALIDATE`, `EXECUTE`, and `ANSWER` only, with no `EXPLAIN` span, no `EXPLAIN` entry, and no `nabeh.stage.explain` timer. The `0` placeholders for `INTERPRET`, `PLAN`, and `GENERATE` open no span. Keys do not contain the question, the SQL, or a cell value when `include-statement=false`. The `nabeh.stage.generate` timer is still recorded from `stageTimings`. |
| Meter filter unit test | `nabeh.ask`, `nabeh.stage`, `nabeh.mcp`, `nabeh.report`, and `nabeh.schedule` are denied by exact name. `nabeh.asks`, `nabeh.stage.generate`, `nabeh.stage.explain`, `nabeh.mcp.calls`, and `nabeh.schedule.tick` stay registered. |
| Filter unit test | An unknown key, `spring.jdbc.query`, and a Spring AI prompt key are removed. `include-statement=true` keeps `nabeh.question` and `nabeh.sql` and still removes the framework statement key and the prompt key. An HTTP URL loses its query string. |
| Statement keys unit test | With `include-statement=true`, `nabeh.ask` carries `nabeh.question` and `nabeh.sql`, and `GENERATE`, `VALIDATE`, and `EXECUTE` carry `nabeh.sql` for each attempt. With `false`, none of those keys exist. A value longer than `statement-max-length` ends in `…[truncated]`. Actor and tenant ids are never tags on a meter. |
| Exception redaction unit test | A forced JDBC failure whose message holds `Duplicate entry 'sentinel-literal'`: class and stack trace are exported. The sentinel is masked when `include-statement=false` and present when `true`. An NPE message is unchanged. A message above 2048 characters and a stack trace above 16384 are truncated. |
| Leak test, end to end | Run an ask with sentinel strings in the question, a result cell, and a forced JDBC error. Capture every span attribute, span event, and log record with an in-memory exporter behind the redacting exporters. The cell sentinel, a prompt sentinel, and the JDBC password never appear, for either value of `include-statement`. The question and SQL sentinels appear only when `true`. Repeat for the report, schedule, and MCP `run-sql` paths. A third-party logger at `WARN` that logs the SQL, with the statement interpolated into the message and no throwable attached, exports the body `[redacted]` when `false`. The same line with `include-statement=true` may contain the statement. A log body that is only `EXPLAIN inspection failed or unsupported: Duplicate entry 'sentinel-literal'` masks the quoted literal when `false` and does not have to become `[redacted]`, because it has no statement prefix. |
| Redacting exporter unit test | A span attribute and a log attribute that are not on the allowlist are dropped. A thrown error inside the exporter drops the record and does not propagate. |
| Transport and actuator test | `authorization` with `scheme=http` and a non-loopback host logs the WARN. `/actuator/env` and `/actuator/configprops`, when exposed, do not contain the authorization value. |
| Server context test, default properties | `nabeh.otel.enabled=false`, and `management.tracing.export.enabled`, `management.tracing.export.zipkin.enabled`, and the three OTLP `enabled` flags resolve to false. `application.properties` contains no `http://` or `https://` URL and no `management.` key. Export does not run. The test does not require the exporter classes to be absent, because the starter is on the server classpath. |
| Report worker test | The worker span is a new root with a link, not a child of a span that is still open. The `validateAndExplain` dry-run is an `EXPLAIN` child of `nabeh.report` with `attempt=1`, and `nabeh.stage.explain` is recorded once from that timing. |
| Compose acceptance, manual or a script | `POST` one ask through `http://localhost/nabeh`. Within one export interval (Boot's default schedule delay is 5s), OpenObserve shows a trace named for `nabeh-server` whose tree matches §6, a log line with that `traceId`, and the `nabeh.asks` metric. Repeat with OpenObserve stopped and confirm the ask still returns. |

CI does not pull OpenObserve. The context test and the observation tests cover the regression. The Compose script is the proof that export works.

## 12. Docs to touch when this is implemented

| Doc | Change |
|---|---|
| `docs/architecture.md` | One paragraph under the server module: optional OTLP to any receiver, span names, OpenObserve only as the Compose sample. |
| `docs/configuration.md` | The `nabeh.otel.*` table from §8.1. Do not document `management.opentelemetry.*` or `management.otlp.*` as operator settings. |
| `nabeh-server/src/main/resources/logback-spring.xml` | The OpenTelemetry appender from §8.4. |
| `docker/compose/compose.yaml`, `.env.example` | The service and the header comment. |
| `README.md` | The `http://localhost/openobserve` line next to the other stack URLs. |
| `helm/nabeh/values.yaml` | The disabled `nabeh.otel` block from §8.3. |

## 13. Acceptance

1. `./mvnw -pl nabeh-server -am test` passes with no collector running and no export errors in the log.
2. A dependency tree of `nabeh-spring-boot-starter` does not contain `io.opentelemetry`.
3. `docker compose up` brings up OpenObserve. `http://localhost/openobserve` (or the D11 fallback) shows logs, metrics, and traces after one signed-in ask.
4. Stopping OpenObserve and asking again still returns a result.
5. The §9.1 ingestion gate passed on the pinned image, and `NABEH_OTEL_PATH` makes `{base}/v1/traces` match the URL that returned 2xx. `application.properties` still has no OTLP URL and no `management.` key.
6. A captured span from that ask contains no result cell and no SQL, with the jar default flags. With `NABEH_OTEL_INCLUDE_STATEMENT=true` (the Compose default), the trace shows `nabeh.question` on `nabeh.ask` and `nabeh.sql` on `GENERATE`, `VALIDATE`, and `EXECUTE`, and still no result cell and no prompt. A forced database error appears in OpenObserve with its class, message, and stack trace.
7. Starting the server with `nabeh.otel.enabled=true` and no endpoint, host, or port fails before it accepts traffic. `/actuator/metrics` still exposes `nabeh.stage.generate` after a successful ask with export on. A deployment that only sets `management.otlp.metrics.export.url` does not export. The `nabeh.otel.*` target does.
