<div align="center">
  <img src="docs/assets/nabeh-icon.svg" alt="Nabeh" width="96" height="96" />

  <h1>Nabeh (نبيه)</h1>

  <p>
    <strong>Self-Hosted AI Data Insights &amp; Reporting Platform — Standalone Server &amp; Spring Boot 4 Starter</strong>
  </p>

  <p>
    <a href="https://openjdk.org/projects/jdk/25/"><img src="https://img.shields.io/badge/Java-25%20LTS-orange.svg" alt="Java 25" /></a>
    <a href="https://spring.io/projects/spring-boot"><img src="https://img.shields.io/badge/Spring%20Boot-4.0.8-brightgreen.svg" alt="Spring Boot 4" /></a>
    <a href="https://spring.io/projects/spring-ai"><img src="https://img.shields.io/badge/Spring%20AI-2.0.1-blue.svg" alt="Spring AI" /></a>
    <a href="docker/server/Dockerfile"><img src="https://img.shields.io/badge/Docker-Ready-2496ED.svg?logo=docker&logoColor=white" alt="Docker Ready" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-blue.svg" alt="License" /></a>
  </p>
</div>

> Powered by Spring AI 2.0, JSqlParser 5.4, a declarative Semantic Layer, and a multi-layer AST SQL Guard. Deployable as a ready-to-run Docker server (or embedded via Spring Boot), with deterministic inline result charts, saved queries, async & scheduled CSV/XLSX reports, MCP tools, and a multilingual RTL-ready UI (shipping with English and Arabic).

---

## Overview

**Nabeh** (نبيه — Arabic for *intelligent*, *vigilant*, or *perceptive*) is an enterprise-ready, self-hosted **AI data insights and reporting platform**. It ships in two forms:
- **Standalone Server (`nabeh-server`)**: A ready-to-deploy server and Docker image (with Docker Compose, Helm chart, and Kubernetes operator support) featuring built-in authentication (form login or OIDC), persistent chat history, saved queries, async & scheduled reports, observability, and an MCP server.
- **Spring Boot 4 Starter (`nabeh-spring-boot-starter`)**: An embeddable library to add guarded natural-language analytics and reporting directly into your existing Spring Boot applications.

Nabeh turns natural-language questions into safe, optimized SQL queries, executes them against your read-only database, synthesizes answers, and lets teams **visualize, manage, and operationalize data insights** — from deterministic inline charts (and PNG exports) right inside chat to saving verified queries as favorites, streaming full **CSV / XLSX** exports, and running **cron-scheduled reports** with **in-app and SMTP email notifications** on live data with zero LLM calls.

Unlike naive text-to-SQL setups that send full database DDL to an LLM and execute unvetted code, Nabeh enforces **defense-in-depth**:
1. **Semantic Grounding**: Provides high-signal, compact schema context enriched with business terms, synonyms, verified queries, sample values, and explicit join paths.
2. **Multi-Layer AST Guard**: Parses generated SQL with JSqlParser 5.4 to enforce single-statement `SELECT`s, table allow-listing, CTE isolation, sensitive column masking (`denyColumns`), and dangerous function denial.
3. **Self-Repair Loops**: Automatically feeds AST violations and dialect-specific JDBC syntax errors back to the LLM for self-correction.
4. **Multilingual & RTL-Ready**: Transparently handles natural-language queries over relational schemas and responds in the user's language, complete with an RTL-aware web UI (shipping with English and Arabic out of the box and extensible to additional languages).

---

## 🎬 Product Showcase

See Nabeh in action in this **3-minute walkthrough** — from asking business questions in English and Arabic to blocking unsafe queries, exporting scheduled reports, and letting AI assistants query your data safely through MCP. The video includes narration and on-screen captions so you can watch with or without sound.

https://github.com/user-attachments/assets/65ef8900-77cf-45d7-94f4-87ebd386c19d

> ▶️ **[Watch in full HD on YouTube (3:27)](https://youtu.be/7K9aonT0zpQ)** — or play directly above.

<details>
<summary><strong>What's inside the video</strong></summary>

| Time | Section | Highlights |
| :--- | :--- | :--- |
| [**0:00**](https://youtu.be/7K9aonT0zpQ?t=0) | **Introduction** | How Nabeh deploys (standalone server or Spring Boot starter) and keeps your database protected |
| [**0:23**](https://youtu.be/7K9aonT0zpQ?t=23) | **Asking Questions & Exploring Data** | Signing in, browsing business tables and relationships, asking in plain English, and inspecting the generated SQL |
| [**0:58**](https://youtu.be/7K9aonT0zpQ?t=58) | **Follow-Ups & Arabic Support** | Asking follow-up questions with conversation memory and switching live to a full Arabic right-to-left workspace |
| [**1:21**](https://youtu.be/7K9aonT0zpQ?t=81) | **Built-In Safety Controls** | Automatically blocking destructive requests and protecting sensitive columns like password hashes |
| [**1:43**](https://youtu.be/7K9aonT0zpQ?t=103) | **Browsing Large Result Sets** | Paging through thousands of rows with one click or by typing `"next 50"` — instantly, without re-running the AI model |
| [**2:05**](https://youtu.be/7K9aonT0zpQ?t=125) | **Reports, Saved Queries & Schedules** | Exporting full datasets to Excel/CSV, saving verified queries for the team, and scheduling recurring reports |
| [**2:30**](https://youtu.be/7K9aonT0zpQ?t=150) | **Connecting AI Assistants (MCP)** | Letting AI tools like Claude or Cursor discover schemas and query data under the exact same read-only guardrails |
| [**3:04**](https://youtu.be/7K9aonT0zpQ?t=184) | **Monitoring & Deployment** | Checking system health, viewing live observability traces, and launching the full stack in two commands |

</details>

---

## 🖼️ Product Tour

Nabeh Server ships with a unified, RTL-ready web workspace covering natural-language analytics, auditable SQL inspection, safety guardrails, schema discovery, saved queries, scheduled deliveries, and async CSV/XLSX exports.

### 💬 AI Analytics Workspace & Interactive Results

Ask business questions in plain English or Arabic against your read-only database. Nabeh grounds every prompt in your semantic layer, synthesizes an answer, and renders sortable, filterable results with `Verified · read-only` badges, hybrid L1/L2 cache indicators, persistent chat history, and one-click actions to export, save, or schedule.

![Nabeh AI Analytics Workspace with interactive data table and chat history](docs/assets/screenshots/ask-workspace.png)

### 📊 Deterministic Inline Result Charts

Visualize query results directly inside the chat result card with **zero extra LLM calls**. Nabeh inspects the returned rows, JDBC column types, and outer SQL aggregation purely client-side — working on **any database schema** (and on reopened chat history previews) without modifying the backend contract.

High-confidence aggregations auto-open the **Chart** tab (`Bar`, `Horizontal`, `Stacked`, `Line`, `Area`, `Donut`, `Scatter`), while scalars, raw row listings, and partial paginated slices stay safely on **Table** (displaying explicit partial-slice and category-cap notices when charted). Switch chart types, metrics, or dimensions on the fly (mixed-unit combinations are prevented), enjoy full **Light/Dark** contrast and **Arabic RTL** mirroring with Latin digits (`nu-latn`), and export crisp solid-background images via **Export → Chart image (PNG)**. [Read more →](docs/architecture.md#72-embedded-modern-web-ui)

![Deterministic horizontal bar chart automatically inferred for "Total completed revenue by city"](docs/assets/screenshots/result-charts.png)

![Switching the same query result to a multi-color Donut chart with centered total](docs/assets/screenshots/result-charts-donut.png)

### 🔍 Auditable SQL & Read-Only AST Guard

Every answer is transparent and verifiable. Switch to the **SQL** tab on any result card to inspect syntax-highlighted SQL validated by the JSqlParser AST guard (`Guard passed`), copy the statement, or promote it straight to a saved favorite or full export.

![Generated SQL inspector showing syntax-highlighted guarded SQL](docs/assets/screenshots/sql-inspector.png)

### ⏱️ Pipeline Trace, Pre-Flight EXPLAIN & Human-in-the-Loop Feedback

Inspect per-stage execution timings (`Interpret → Plan → Generate → Validate → Explain → Execute → Answer`), surface pre-flight `EXPLAIN` plan warnings, page through large result sets with zero-LLM **Load next N** cursor pagination, and submit 👍 / 👎 SQL feedback. [Read more →](docs/architecture.md)

![Pipeline stage timings, EXPLAIN warnings, cursor pagination, and SQL feedback](docs/assets/screenshots/pipeline-trace.png)

### 🌍 Bilingual Arabic & Full RTL Workspace

Switch live between English and Arabic (`العربية`) with a mirrored right-to-left (`dir="rtl"`) interface. Nabeh resolves multilingual business terms, retains multi-turn conversation memory across follow-up questions, and responds in the user's language while preserving verbatim database values.

![Arabic right-to-left workspace with multi-turn conversation memory](docs/assets/screenshots/arabic-rtl.png)

### 🛡️ Defense-in-Depth Safety & Sensitive Column Masking

Zero-trust protection is enforced before SQL ever touches your database: destructive or mutative requests (`DELETE`, `UPDATE`, `INSERT`, `DROP`) are blocked immediately (`MUTATIVE_INTENT`), and sensitive columns listed under `denyColumns` (such as `national_id` and `password_hash`) are scrubbed from LLM prompts and rejected by the AST guard. [Read more →](docs/security.md)

![Safety guardrails blocking mutative queries and masking denied columns](docs/assets/screenshots/safety-guardrails.png)

### 🗂️ Semantic Schema Catalog & Relationships

Explore every table declared in `semantic.yaml` — complete with business descriptions, multilingual synonyms (*Also called*), primary keys, column types, allowed enum values, sample data, and an interactive table relationship diagram with one-click **Ask about this table**. [Read more →](docs/semantic-layer-reference.md)

![Semantic schema catalog showing shipments table columns, synonyms, enums, and relationships](docs/assets/screenshots/catalog.png)

### ⭐ Saved Queries Workbench

Save verified SQL from any chat card into a shared team library with Workbench and Gallery views. Inspect guarded SQL, replay favorites directly against live data as CSV/XLSX exports with **zero LLM calls**, attach schedules, and access linked report runs. [Read more →](docs/saved-queries.md)

![Saved queries workbench with SQL inspector, linked schedules, and generated reports](docs/assets/screenshots/saved-queries.png)

### 🗓️ Scheduled Reports

Automate recurring (`Daily`, `Weekdays`, `Weekly`, `Monthly`) and one-time (`Once`) report deliveries from any saved query in CSV or Excel format, with enable/disable states, optional per-schedule email alerts, customizable columns, run history, and instant manual triggers. [Read more →](docs/saved-queries.md)

![Scheduled reports table with recurring and one-time CSV and XLSX jobs](docs/assets/screenshots/schedules.png)

### 🔔 Scheduled Report Notifications (In-App & Email)

Stay informed when scheduled reports succeed, fail, or auto-pause. The **In-App Notification Center** is enabled automatically across the workspace (navbar bell icon with unread count, mark-read/dismiss actions, and instant dialog preview), alongside optional per-schedule **SMTP Email** alerts (`multipart/alternative` HTML + plain text via a durable transactional outbox with exponential retries, daily failure caps, and email event filters). Ready emails deep-link straight back to `/?download={reportId}` with login resumption and non-navigating download negotiation. [Read more →](docs/notifications.md)

![In-App Notification Center popover showing ready, failed, and auto-paused alerts with unread indicators](docs/assets/screenshots/notifications-center.png)

![Edit schedule dialog showing Email Notification, resolved recipient email, and event filters](docs/assets/screenshots/schedule-notifications-dialog.png)

![Rendered HTML report-ready notification email captured in Mailpit with one-click Download Report link](docs/assets/screenshots/notifications-mailpit.png)

### 📤 Async Reports Center (CSV & XLSX)

Track and download durable full-data exports streamed through read-only database cursors to S3 (Garage) or local storage. Monitor live KPI cards, filter by status, origin (`Chat`, `Saved query`, `Scheduled`), date, or row count, and download artifacts with automatic TTL cleanup. [Read more →](docs/reports.md)

![Async reports center with KPI overview, filters, and downloadable CSV and XLSX artifacts](docs/assets/screenshots/reports.png)

### 🌙 Dark Mode

Switch between Light, Dark, and System themes from the account menu or command palette — designed for crisp contrast across tables, SQL syntax highlighting, KPI cards, and status badges.

![Nabeh Reports center rendered in Dark Mode](docs/assets/screenshots/dark-mode-reports.png)

### ⌨️ Command Palette (`⌘K`)

Press `⌘K` (or `Ctrl+K`) anywhere in Nabeh to search across workspace actions, theme toggles, saved queries, schedules, reports, all connected database tables, and verified questions without leaving the keyboard.

![Command palette overlay for keyboard navigation across actions and schema tables](docs/assets/screenshots/command-palette-dark.png)

### 🔐 Built-In Server Authentication

`nabeh-server` ships ready-to-deploy server-side authentication supporting local form login and OIDC SSO (Keycloak, Entra ID, Okta), keeping credentials and sessions strictly server-side with CSRF protection and role-based access control. [Read more →](docs/security.md#server-distribution-built-in-authentication)

![Nabeh Server built-in Sign In page](docs/assets/screenshots/login.png)

---

## 🏗️ Architecture

Nabeh sits cleanly between your users (or AI assistants) and your database — translating plain-language questions into verified, read-only queries without ever giving an AI model direct database access.

```mermaid
flowchart LR
    subgraph Clients["Users & AI Clients"]
        UI["Web Workspace<br/>English &amp; Arabic (RTL)"]
        Agents["AI Assistants &amp; Agents<br/>MCP &amp; REST API"]
    end

    subgraph Nabeh["Nabeh Platform (Self-Hosted)"]
        Auth["Authentication &amp; Access Control<br/>SSO / OIDC &bull; Role-Based Access"]
        Engine["AI Query Engine &amp; Semantic Layer<br/>Business Glossary &bull; Memory &bull; Caching"]
        Guard["Safety &amp; Governance Layer<br/>Read-Only SQL Guard &bull; Column Masking &bull; Cost Limits"]
        Reports["Reports &amp; Automation<br/>CSV / Excel Exports &bull; Saved Queries &bull; Schedules"]
    end

    subgraph Infra["Your Infrastructure"]
        LLM["AI Model<br/>Local (Ollama) or Cloud LLM"]
        ReadDB[("Analytics Database<br/>Read-Only SQL Database (JDBC)")]
        Store[("App Storage &amp; Monitoring<br/>Metadata &bull; Cache &bull; S3 / Local Files &bull; OpenTelemetry")]
    end

    UI --> Auth
    Agents --> Auth
    Auth --> Engine
    Auth --> Reports
    Engine <--> LLM
    Engine --> Guard
    Reports --> Guard
    Guard --> ReadDB
    Reports --> Store
    Engine -.-> Store
```

For the full multi-stage pipeline and technical internals, see [docs/architecture.md](docs/architecture.md).

---

## ✨ Key Features

- **🔗 Embeddings-Based Schema Linking & Pruning**: Scales to wide enterprise schemas (hundreds of tables) via vector similarity search, hybrid fusion with keywords and conversation history, graph join-closure BFS, recall-biased column selection, catalog indexing of unexpanded tables, and autonomous self-repair selection expansion.
- **🛡️ Multi-Layer AST Guard (`SqlGuard`)**: Enforces single-statement `SELECT`, CTE allow-list checking, alias tracking, locking clause rejection (`FOR UPDATE`), dangerous function deny-lists, system catalog masking, and automatic `LIMIT` clamping. Evaluates the full semantic model for zero security compromises.
- **🔍 Pre-Flight Explain Plan Guard**: Executes `EXPLAIN <sql>` to prevent runaway queries and full table scans exceeding configurable row thresholds (`nabeh.query.max-estimated-rows`).
- **🔒 Column Protection (`denyColumns`)**: Prevents sensitive columns (e.g. `password_hash`, `ssn`) from appearing in `SELECT`, `WHERE`, `JOIN`, or `ORDER BY`, and scrubs them from LLM prompts entirely.
- **⚡ Hybrid L1 / L2 Query Cache**: Instant L1 exact string cache and L2 semantic vector similarity search via Spring AI's `EmbeddingModel` with cosine matching, TTL, and LRU eviction.
- **📊 Async CSV / XLSX Report Exports**: Promote any result set to a durable full-data report. Admission returns `202`, a dedicated worker re-plans and streams up to **500,000 rows / 128 MiB** through a read-only cursor without materializing the result in memory, and the UI polls a Reports workspace until the download is ready. Local filesystem or S3 storage, optional JDBC metadata, restart recovery, TTL cleanup, and formula-injection defenses are built in.
- **⭐ Saved Queries & Scheduled Reports**: Save generated SQL from any result card as a named favorite, replay it directly to a live-data CSV/XLSX report with zero LLM calls, and attach cron schedules to generate recurring reports automatically. See [docs/saved-queries.md](docs/saved-queries.md).
- **🔔 Scheduled Report Notifications (In-App & Email)**: Notify schedule creators via the navbar **In-App Notification Center** (enabled by default with reports) and optional **SMTP HTML + plain-text emails** backed by a transactional outbox, 2-minute atomic lease retries, daily failure caps, and login-resumed `?download={reportId}` deep links. See [docs/notifications.md](docs/notifications.md).
- **💬 Multi-Turn Conversation Memory & Persistent Chat History**: Preserves context across follow-up questions with automated prompt augmentation, optional JDBC/Redis persistence for shared replicas, and a browsable chat history API/UI to revisit, rename, or continue past sessions.
- **⏩ Zero-LLM Conversational Continuation & Pagination**: Schema-aware multilingual continuation routing (`"more"`, `"continue"`, `"next 50"`, `"previous"`, `"page 3"`, `"show all"`, `"المزيد"`, `"كمل"`, `"التالي"`, `"السابق"`, `"عرض الكل"`) and caller-scoped opaque `v1` capability cursors (`POST /nabeh/api/ask/page`, MCP `ask(cursor=...)`, and zero-LLM report handoff). Rewrites `LIMIT`/`OFFSET` deterministically via AST, re-validates live through `SqlGuard` + `EXPLAIN`, probes `LIMIT (N + 1)` without materializing row `N + 1`, bypasses the query cache, and keeps conversation memory free of `"more"` eviction. See [Caching, Memory & Feedback Guide](docs/caching-and-memory.md#conversational-continuation--pagination-cursors-nabehcontinuation).
- **👍 Human-in-the-Loop Feedback**: Collects positive/negative user ratings and corrections to continuously refine semantic models.
- **🧠 Declarative Semantic Layer (`semantic.yaml`)**: Defines table descriptions, multilingual synonyms, verified golden queries (few-shot), column sample values, and trusted joins.
- **🌍 Multilingual & RTL-Ready Support**: Translates natural-language concepts into matching database literals while preserving database schema integrity; answers questions in the user's language with verbatim data preservation. Ships with English and Arabic out of the box and is designed to support additional languages.
- **⚡ Fast Mode Pipeline**: Optionally folds interpretation directly into generation (`nabeh.pipeline.fast-mode=true`), slashing round-trip latency on local models.
- **🔄 Automated Self-Repair**: Feeds exact parser violations or database syntax errors back to the LLM to autonomously correct queries without user intervention.
- **📈 Deterministic Inline Result Charts**: Infers `Bar`, `Horizontal`, `Stacked`, `Line`, `Area`, `Donut`, and `Scatter` charts client-side from returned rows, JDBC types, and outer SQL aggregation with **zero extra LLM calls**. Schema-agnostic (works with optional `pk`/`unit` enrichment and on reopened chat history), lazy-loaded via Angular `@defer` + PrimeNG `p-chart` (`chart.js`), with chart-type/metric/dimension controls, Light/Dark WCAG tokens, Arabic RTL mirroring (`nu-latn` digits), and solid-background **PNG export**.
- **🖥️ Modern Angular 20 + PrimeNG 20 Web Interface**: Standalone Angular SPA with PrimeNG Aura theme, responsive CSS Grid layout, dark/light theme toggle, quick-ask suggestion chips, SSE streaming progress, RTL support, deterministic inline result charts with PNG export, interactive data table with inline **Load next N** pagination, CDK virtual scrolling, dynamic follow-up chips, server-side CSV/XLSX export actions, Chat History, Saved Queries, Scheduled Reports, and polling Reports workspaces, plus SQL cards with clipboard copy and inline feedback.
- **🐳 Standalone Deployable Server & Cloud-Native Packaging**: `nabeh-server` ships as a ready-to-run server and Docker image (`docker/server/Dockerfile`) alongside a full Docker Compose stack (`docker/compose/compose.yaml`), Helm chart (`helm/nabeh`), and Kubernetes operator (`operator/`).
- **🔐 Server-Side Authentication**: `nabeh-server` ships a login page with local form login or OIDC (Keycloak, Entra, Okta) and keeps every credential server-side — the browser only ever holds a `JSESSIONID` and the CSRF cookie, never a token. The starter itself stays authentication-agnostic. See [Security & Hardening Guide](docs/security.md#server-distribution-built-in-authentication).
- **📊 Production Observability & Health**: Dedicated `/actuator/health/nabeh` health indicator, Micrometer metrics (`nabeh.asks`, `nabeh.stage.*`, `nabeh.continuation.requests`, `nabeh.cache.*`), and custom `FailureAnalyzer`s for actionable startup diagnostics. Optional OTLP export is off until `nabeh.otel.enabled=true`. The Compose stack serves a sample receiver at `http://localhost/openobserve`.
- **🔌 MCP tools** (`nabeh-mcp`): `ask` (including zero-LLM `cursor` pagination), `explain-schema`, `get-schema`, `search-schema`, and guarded `run-sql` for MCP clients. The `nabeh-server` distribution ships the streamable HTTP endpoint at `/mcp`, behind HTTP Basic and per-tool authorities; other hosts add the module plus one Spring AI server starter. See [MCP Server & Agent Tools](docs/mcp.md).

---

## 📤 Report Mode: Async CSV & XLSX Exports

Chat returns a bounded preview. Report mode turns the same question into a durable, full-data export without materializing the result set in memory. It is a separate execution profile and endpoint, not a browser-side dump of the visible table.

```mermaid
flowchart LR
    Ask["Question or Cursor + conversationId"] --> Create["POST /api/reports"]
    Create -->|202 Accepted| Queued[("QUEUED<br/>statusUrl")]
    Queued --> Worker["Report worker<br/>plan &rarr; validate &rarr; stream"]
    Worker --> Render{"Format"}
    Render -->|CSV stream| Store[("Local or S3<br/>artifact")]
    Render -->|XLSX SXSSF| Store
    Store --> Ready["READY"]
    Ready --> Download["GET /api/reports/{id}/download"]
    Queued -. poll status .-> Worker
```

- **Async by design**: admission validates the caller, question (or active pagination `cursor`), timezone, and format, runs the DML guard, enforces per-actor and queue caps, persists the job, and returns `202` with a `statusUrl`. A dedicated worker plans the question in `QueryMode.REPORT`—or skips LLM planning altogether when admitted from a `pagination.reportCursor`—and streams the result from one read-only connection.
- **Bounded, never silently truncated**: the defaults are **500,000 rows / 128 MiB**. Crossing either limit fails the report with `ROW_LIMIT_EXCEEDED` or `BYTE_LIMIT_EXCEEDED`. CSV streams row by row; XLSX uses Apache POI's `SXSSFWorkbook` with a 100-row window and disk spooling.
- **Poll, then download**: `GET /api/reports/{id}` exposes status, progress stage, rows, bytes, and the EXPLAIN estimate. `GET /api/reports/{id}/download` streams the file or redirects to a short-lived presigned S3 URL.
- **Durable where configured**: local filesystem or S3 storage, optional JDBC metadata for restart recovery, and a 7-day default TTL with automatic cleanup.
- **Built into the UI**: a result card offers **Export this result set** with CSV/XLSX choices; the navbar **Reports** drawer tracks progress and supports download, cancel, and delete. Both are hidden when reports are disabled or the current anonymous caller is not allowed.
- **Dialect support**: PostgreSQL server-side cursors, MySQL/MariaDB row-by-row streaming. H2 has no supported streaming cursor, so reports fail there with `DIALECT_NOT_SUPPORTED`.
- **Saved queries (favorites)**: save the generated SQL from a result card as a named favorite and replay it straight to a report — no LLM call, live data every run. The navbar **Saved** drawer filters, runs, renames, edits, schedules, and deletes; creators get an overflow menu, everyone else sees a `created by` label and a redaction notice for denied columns. A schedule admits the stored SQL on a cron as the creator. Runs admit through the same queue, report, and storage path above, and reports link back with *from «name»*. Enabled and stored with reports — see [docs/saved-queries.md](docs/saved-queries.md).

```bash
# 1. Admit the report (202 Accepted, or 200 for an idempotent terminal replay)
curl -i -X POST http://localhost:8080/nabeh/api/reports \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: revenue-cairo-001" \
  -d '{"question": "What is total revenue in Cairo?", "conversationId": "sess-1", "format": "csv"}'

# 2. Poll the returned statusUrl
curl http://localhost:8080/nabeh/api/reports/rep-7f8a1c92-3e4b

# 3. Download once READY (-L follows a presigned S3 redirect)
curl -L -OJ http://localhost:8080/nabeh/api/reports/rep-7f8a1c92-3e4b/download
```

Reports are **disabled by default** in the starter. Enable them with:

```properties
nabeh.report.enabled=true
nabeh.report.storage.type=local       # local | s3 | auto
nabeh.report.local.path=./data/reports
nabeh.report.metadata.store=auto      # memory | jdbc | auto
```

XLSX requires `poi-ooxml` on the classpath; CSV works without it. The `nabeh-server` distribution and Compose stack enable reports by default. Each active report holds one reader connection, so keep `nabeh.datasource.maximum-pool-size` at least `max-concurrent-reports + 4` (default workers: 2). See [docs/reports.md](docs/reports.md) for the full API, limits, S3 settings, failure codes, and security model, and [docs/saved-queries.md](docs/saved-queries.md) for replaying saved SQL straight to a report.

---

## 🚀 Quickstart

### Option A: Deploy Standalone Server (Docker / GHCR)

Run `nabeh-server` (`ghcr.io/nabeh-hq/nabeh-server`) as a ready-to-deploy standalone platform backed by two isolated MySQL 8.4 databases (`freight-db` seeded automatically via Liquibase for read-only queries, and `nabeh-db` for Nabeh's own persistence), Redis Stack, Garage (S3-compatible report storage), Traefik, and OpenObserve:

```bash
# Option 1: Pull the published GHCR image (no JDK required)
docker compose -f docker/compose/compose.yaml up -d

# Option 2: Build locally from source (requires JDK 25)
./mvnw -pl nabeh-server -am -DskipTests package
docker compose -f docker/compose/compose.yaml up -d --build
```

The server image bundles MySQL, PostgreSQL, and MariaDB JDBC drivers out of the box; mount any additional JDBC driver JARs into `/app/drivers` at runtime.

Once running, open **`http://localhost/nabeh`** and sign in with the default dev credentials (`admin` / `nabeh-admin`). For full local environment setup (JDK 25, Docker, Ollama installation, local models, and troubleshooting), see the [Quick Start Guide](docs/quickstart.md), or jump to [Explore Nabeh with Docker Compose](#-explore-nabeh-with-docker-compose) below for all service URLs and a hands-on feature walkthrough.  
For Kubernetes deployments, see [`helm/nabeh`](helm/nabeh) and [`operator/`](operator/).

### Option B: Embed as a Spring Boot Starter

#### 1. Add the Starter Dependency

```xml
<dependency>
    <groupId>io.github.nabeh-hq</groupId>
    <artifactId>nabeh-spring-boot-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

#### 2. Configure `application.properties`

```properties
nabeh.enabled=true
nabeh.semantic.files=classpath:nabeh/semantic.yaml

# Dedicated read-only DataSource for Nabeh queries
nabeh.datasource.url=jdbc:postgresql://localhost:5432/retail
nabeh.datasource.username=nabeh_reader
nabeh.datasource.password=ChangeThisStrongPassword123!
nabeh.datasource.maximum-pool-size=4

# Query safety limits
nabeh.query.default-limit=50
nabeh.query.max-rows=500
nabeh.query.statement-timeout=5s
nabeh.query.explain-check-enabled=true

# Hybrid query cache & multi-turn memory
nabeh.cache.enabled=true
nabeh.cache.semantic.enabled=true
nabeh.memory.enabled=true
nabeh.feedback.enabled=true

# Async CSV/XLSX reports (optional; disabled by default)
# nabeh.report.enabled=true
# nabeh.report.storage.type=local
# nabeh.report.local.path=./data/reports
# nabeh.report.metadata.store=auto

# Embeddings-based schema linking (auto-activates for > 12 tables)
nabeh.schema-linking.enabled=true
nabeh.schema-linking.mode=auto

# Spring AI Model (e.g. Ollama or OpenAI)
spring.ai.ollama.base-url=http://localhost:11434
spring.ai.ollama.chat.options.model=qwen3.5:9b
```

> Reports are opt-in for the starter. Add `poi-ooxml` for XLSX; CSV needs no extra dependency. Report streaming requires PostgreSQL, MySQL, or MariaDB. The `nabeh-server` distribution and Compose stack enable reports by default.

#### 3. Create your `semantic.yaml`

Place `semantic.yaml` under `src/main/resources/nabeh/semantic.yaml`:

```yaml
nabeh-semantic-layer-version: 1
catalog: retail_demo
dialect: postgresql

tables:
  - name: customers
    description: "Registered retail customers and store accounts"
    synonyms: ["عملاء", "مستخدمين", "buyers", "clients"]
    columns:
      - name: customer_id
        type: integer
        pk: true
      - name: email
        type: varchar
      - name: city
        type: varchar
        samples: ["Cairo", "Riyadh", "Dubai"]
    denyColumns:
      - password_hash

  - name: orders
    description: "Customer purchasing transactions and status"
    synonyms: ["طلبات", "مبيعات", "purchases", "invoices"]
    columns:
      - name: order_id
        type: integer
        pk: true
      - name: customer_id
        type: integer
      - name: total_amount
        type: decimal
      - name: status
        type: varchar
        samples: ["COMPLETED", "PENDING", "CANCELLED"]
      - name: created_at
        type: timestamp
    joins:
      - to: customers
        type: many-to-one
        on: "orders.customer_id = customers.customer_id"

businessTerms:
  - term: "revenue"
    definition: "SUM(orders.total_amount) WHERE orders.status = 'COMPLETED'"
    synonyms: ["إيرادات", "دخل", "sales volume"]

verifiedQueries:
  - question: "Total completed revenue by city"
    sql: "SELECT c.city, SUM(o.total_amount) AS revenue FROM orders o JOIN customers c ON o.customer_id = c.customer_id WHERE o.status = 'COMPLETED' GROUP BY c.city ORDER BY revenue DESC"
```

For full syntax reference, see [docs/semantic-layer-reference.md](docs/semantic-layer-reference.md).

---

## 🏃 Explore Nabeh with Docker Compose

The standalone Compose stack in [`docker/compose/compose.yaml`](docker/compose/compose.yaml) boots the complete Nabeh platform with a realistic 28-table freight logistics dataset (`freight_ops`, 238k+ rows) so you can exercise every feature out of the box:

- **`freight-db` + `liquibase`**: Provisions MySQL 8.4 and automatically runs the mounted Liquibase changelogs in [`docker/compose/db/`](docker/compose/db) to create and seed the 28-table `freight_ops` schema, granting `SELECT`-only privileges to `nabeh_reader`.
- **`nabeh-db`**: A separate writable MySQL 8.4 instance dedicated to Nabeh's own persistence tables (audit log, chat history, async report metadata, saved queries, and cron schedules).
- **`redis` (Redis Stack)**: Shared vector index for embeddings-based schema linking, L1/L2 SQL cache, conversation memory, feedback, and HTTP sessions.
- **`garage` + `garage-webui`**: S3-compatible object store for async CSV/XLSX reports with presigned download URLs.
- **`mailpit`**: Local SMTP server and web inbox (`http://localhost/mailpit`) pre-wired to `nabeh-server` to capture scheduled report emails during local testing.
- **`traefik` & `openobserve`**: Single ingress on port `80` plus OpenTelemetry logs, metrics, and traces.

### 1. Prerequisites & Models

Install **JDK 25**, **Docker Compose**, and **Ollama** on your host (Compose includes `ollama-forwarder` to bridge host `127.0.0.1:11434` into the container network). Pull the embedding model and chat model configured in [`docker/compose/.env`](docker/compose/.env):

```bash
# Multilingual embedder (do not use nomic-embed-text: it will not align Arabic queries like "القاهرة" to "Cairo")
ollama pull bge-m3

# Chat model (matches SPRING_AI_OLLAMA_CHAT_MODEL in docker/compose/.env; change it there to use e.g. qwen3:4b)
ollama pull lfm3:1.7b
```

### 2. Build & Start the Stack

```bash
# 1. Build the nabeh-server jar (includes the compiled Angular web UI)
./mvnw -pl nabeh-server -am -DskipTests package

# 2. Build images (nabeh-server + nabeh-liquibase) and start all services
docker compose -f docker/compose/compose.yaml up -d --build
```

The `liquibase` container runs once against `freight-db`, seeds all 28 tables, and exits (`0`) before `nabeh-server` starts. To wipe all volumes and re-seed from scratch at any time:

```bash
docker compose -f docker/compose/compose.yaml down -v
```

### 3. Access the Platform & Supporting UIs

All browser-facing services are routed through Traefik on `http://localhost`:

| Service | URL | Dev Credentials / Purpose |
| :--- | :--- | :--- |
| **Nabeh Web UI & REST API** | [`http://localhost/nabeh`](http://localhost/nabeh) | Form login: `admin` / `nabeh-admin` (UI, admin health, and MCP roles) |
| **MCP Streamable HTTP** | `http://localhost/mcp` | HTTP Basic: `admin` / `nabeh-admin` (`ask`, schema tools, `run-sql`) |
| **Garage Admin UI (S3)** | [`http://localhost/garage`](http://localhost/garage) | Browse exported CSV/XLSX artifacts in the `nabeh-reports` bucket |
| **Mailpit (SMTP Inbox)** | [`http://localhost/mailpit`](http://localhost/mailpit) | Inspect scheduled report emails sent to `admin@nabeh.local` |
| **Redis Insight** | [`http://localhost/redis`](http://localhost/redis) | Inspect the schema vector index, SQL cache, memory, and sessions |
| **OpenObserve (OTel)** | [`http://localhost/openobserve`](http://localhost/openobserve) | Login: `root@example.com` / `Nabeh-0bserve!` (traces, logs, metrics) |
| **Traefik Dashboard** | [`http://localhost/traefik`](http://localhost/traefik) | Inspect active HTTP routes and backend health |

### 4. Hands-On Feature Walkthrough

Sign in at **`http://localhost/nabeh`** (`admin` / `nabeh-admin`) and try the following workflows:

1. **Embeddings Schema Linking, Bilingual Q&A & Conversation Memory**:

   | Language | Query | What to Observe |
   | :--- | :--- | :--- |
   | **English** | What is total freight revenue in Cairo? | Stage 2 shows `mode=LINKED` with a pruned subset of the 28 tables; SQL joins `invoices`, `customers`, `cities` |
   | **English** | Which hubs handled delivered shipments? | Multi-table join across `hubs` and `shipments` |
   | **English** | And what about Alexandria? | **Follow-up (Conversation Memory)** reuses prior context automatically |
   | **العربية** | ما هو إجمالي إيرادات الشحن في القاهرة؟ | Bilingual synthesis & RTL UI; plan links `invoices`, not `vehicle_maintenance` |
   | **العربية** | من هم العملاء النشطون؟ | Resolves semantic glossary term `active_shipper` |

2. **Deterministic Inline Charts & Zero-LLM Continuation**:
   Ask an aggregated question such as *"Which hubs handled delivered shipments?"* or *"Show total paid invoice amount by country iso_code"* to explore the **Chart** tab (switch between chart types and download **Export → Chart image (PNG)** with zero extra LLM calls). For larger result sets, click **Load next N** in the data table or send `"next 50"` / `"المزيد"` in chat — Nabeh rewrites `LIMIT`/`OFFSET` deterministically via AST without invoking the LLM.
3. **Async CSV & XLSX Reports (Garage S3)**:
   Reports and Apache POI (XLSX) are enabled out of the box. On any result card, choose **Export this result set → CSV** or **XLSX**, track execution in the **Reports** page until `READY`, download via presigned S3 redirect, and view the stored file in [`http://localhost/garage`](http://localhost/garage).
4. **Saved Queries, Schedules & Notifications**:
   Save generated SQL from any result card, replay it from **Saved Queries** straight to a live CSV/XLSX report with zero LLM calls, attach a cron schedule with In-App and Email notifications enabled, and inspect the resulting in-app alert in the navbar bell popover and HTML email in [`http://localhost/mailpit`](http://localhost/mailpit).
5. **Persistent Chat History & Feedback**:
   Browse, rename, continue, or delete past sessions from **Chat History** (persisted in `nabeh-db`), and submit positive/negative ratings on SQL cards (persisted in Redis).
6. **Health Diagnostics, MCP Tools & OpenTelemetry**:
   - Check `/actuator/health/nabeh` while signed in as `admin` to verify `schemaLinking=UP` and `readOnlyEnforced=true`.
   - Test MCP tools over `http://localhost/mcp` (see `nabeh-mcp/scripts/test-mcp.py` with `--username admin --password nabeh-admin`).
   - Open [`http://localhost/openobserve`](http://localhost/openobserve) to inspect distributed traces and structured logs for every pipeline stage.

---

## 🌐 REST & Streaming Endpoints

Nabeh automatically mounts standard JSON REST and Server-Sent Events (SSE) endpoints under `${nabeh.web.path}/api`:

| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/nabeh/api/ask` | Synchronous bounded insight execution (and zero-LLM conversational continuations) returning `QueryResult` + `pagination`. |
| `POST` | `/nabeh/api/ask/page` | Deterministic cursor pagination (`cursor`, `pageSize`, `synthesizeAnswer`) returning `QueryResult` without LLM calls or chat-history spam. |
| `POST` | `/nabeh/api/ask/stream` | Server-Sent Events streaming stage progress (`INTERPRET` &rarr; `PLAN` &rarr; `GENERATE` &rarr; `VALIDATE` &rarr; `EXECUTE` &rarr; `ANSWER`). |
| `GET` | `/nabeh/api/schema` | Returns sanitized catalog, tables, verified queries, and business terms (`denyColumns` scrubbed). |
| `POST` | `/nabeh/api/feedback` | Captures user quality rating (`POSITIVE` / `NEGATIVE`) and corrections. |
| `DELETE` | `/nabeh/api/memory/{conversationId}` | Purges session turns from conversation memory and clears active continuation cursors. |
| `GET` | `/nabeh/api/reports/capabilities` | Report availability, supported formats, limits, and whether the caller is allowed. |
| `POST` | `/nabeh/api/reports` | Admits an async report (`question` or zero-LLM `cursor`): `202` while active, `200` for an idempotent terminal replay; honors `Idempotency-Key`. |
| `GET` | `/nabeh/api/reports` | Cursor-paginated report history for the current tenant/actor. |
| `GET` | `/nabeh/api/reports/{reportId}` | Status, progress stage, row count, byte size, and EXPLAIN estimate. |
| `GET` | `/nabeh/api/reports/{reportId}/download` | Downloads the CSV/XLSX, returns a `302` to a presigned S3 URL, or returns JSON download target metadata when `Accept: application/json` is sent. |
| `POST` | `/nabeh/api/reports/{reportId}/cancel` | Cancels a queued or generating report; returns `204`. |
| `DELETE` | `/nabeh/api/reports/{reportId}` | Deletes the stored artifact and marks the report `DELETED`; returns `204`. |
| `GET/POST/PATCH/DELETE` | `/nabeh/api/saved-queries` (`/{id}`, `/{id}/run`) | Manage saved SQL favorites and replay them directly to live-data reports with zero LLM calls. |
| `GET/POST/PATCH/DELETE` | `/nabeh/api/schedules` (`/{scheduleId}/run`, `/{scheduleId}/runs`) | Manage cron-scheduled report runs, per-schedule notification settings, manual runs, and run history. |
| `GET/POST/DELETE` | `/nabeh/api/notifications` (`/capabilities`, `/unread-count`, `/{id}/read`, `/read-all`, `/{id}`) | Retrieve notification capabilities, paginated inbox feed, unread badge count, mark-read state, and dismiss items. |
| `GET/PATCH/POST/DELETE` | `/nabeh/api/chats` (`/{conversationId}`, `/continue`, `/clear-context`) | Browse, rename, continue, clear context, or delete persistent chat sessions. |

> **Embedded UI**: The `GET /nabeh` endpoint serves a compiled Angular 20 + PrimeNG 20 single-page application. The UI communicates exclusively with the REST/SSE endpoints above.

> **Report endpoints** are registered only when `nabeh.report.enabled=true`. Cross-owner access returns `404`, not `403`. The complete request/response contract is in [docs/reports.md](docs/reports.md).

#### Example: Synchronous Query Request
```bash
curl -X POST http://localhost:8080/nabeh/api/ask \
  -H "Content-Type: application/json" \
  -d '{"question": "What is total revenue in Cairo?", "conversationId": "sess-1"}'
```

#### Example: Follow-up Query Request
```bash
curl -X POST http://localhost:8080/nabeh/api/ask \
  -H "Content-Type: application/json" \
  -d '{"question": "And what about Alexandria?", "conversationId": "sess-1"}'
```

#### Example: Zero-LLM Continuation / Cursor Page Request
```bash
# Conversational continuation in chat ("more", "next 50", "المزيد", "كمل")
curl -X POST http://localhost:8080/nabeh/api/ask \
  -H "Content-Type: application/json" \
  -d '{"question": "next 50", "conversationId": "sess-1"}'

# Or explicit opaque cursor fetch (no conversationId required)
curl -X POST http://localhost:8080/nabeh/api/ask/page \
  -H "Content-Type: application/json" \
  -d '{"cursor": "v1.a8F9kLm2..."}'
```

---

## 📚 Documentation

- [Quick Start Guide](docs/quickstart.md) — Local environment setup, prerequisites (JDK 25, Docker Compose, Ollama), pulling required local models, running `nabeh-server`, and troubleshooting.
- [Semantic Layer Reference](docs/semantic-layer-reference.md) — YAML schema specification, joins, business glossary, and verified queries.
- [Configuration Reference](docs/configuration.md) — All `nabeh.*` properties, multi-ChatModel disambiguation, and custom bean overrides.
- [Internationalization & Language Packs](docs/i18n.md) — Shared ICU message catalog, `nabeh.i18n.*` configuration, locale resolution, `nu-latn` digit rules, and adding new language packs.
- [Architecture & Pipeline](docs/architecture.md) — Insight, deterministic continuation, and asynchronous report execution flows, fast mode, AST validation, and UI structure.
- [Report Generation](docs/reports.md) — Async CSV/XLSX exports, zero-LLM cursor handoff, admission and queueing, streaming limits, storage backends, and security model.
- [Saved Queries (Favorites)](docs/saved-queries.md) — Durable SQL favorites, direct report replay, and cron-scheduled report runs.
- [Scheduled Report Notifications](docs/notifications.md) — In-App Notification Center, transactional-outbox SMTP email delivery, FreeMarker templates, deep-link downloads, and Mailpit/Helm configuration.
- [Caching, Memory & Feedback Guide](docs/caching-and-memory.md) — Hybrid L1/L2 query cache, multi-turn conversation memory, continuation cursors, chat history, and feedback loops.
- [Observability](docs/observability.md) — Health indicator, Micrometer metrics, OpenTelemetry traces/logs export, and redaction rules.
- [Security & Hardening Guide](docs/security.md) — Read-only database user setup (PostgreSQL, MySQL, H2), explain plan pre-flight guards, capability cursor isolation, CSRF, and Spring Security configurations.
- [MCP Server & Agent Tools](docs/mcp.md) — Streamable HTTP & STDIO transports, `ask` (with zero-LLM cursor pagination), schema discovery, guarded `run-sql`, per-tool RBAC, error contracts, and host recipes.

---

## 🛠️ Repository & Multi-Module Layout

```
nabeh/
├── nabeh-api/                  # Public SPI: AskRequest, PageRequest, QueryResult, ReportRequest (Zero dependencies)
├── nabeh-core/                 # Semantic Loader, AST SqlGuard, Continuation engine, JDBC & streaming executors (Zero Spring)
├── nabeh-spring-boot-starter/  # AutoConfiguration, SqlPlanner, ContinuationService, cache, memory, reports, saved queries, Web/SSE, Actuator
│   └── src/main/webapp/        # Angular 20 + PrimeNG 20 SPA (chat, inline charts, history, inline pagination, Reports, Saved Queries & Schedules)
├── nabeh-server/               # Ready-to-deploy standalone server distribution (auth, reports, schedules, MCP)
├── nabeh-mcp/                  # MCP tools (ask + cursor pagination, schema tools, run-sql); bundled by nabeh-server
├── nabeh-demo/                 # Simple 5-table retail_demo starter example (MySQL + Liquibase)
├── docker/                     # Server, Liquibase, and Ollama Dockerfiles, plus standalone Docker Compose stack
├── helm/nabeh/                 # Helm chart for Kubernetes deployments
└── operator/                   # Kubernetes operator & CRDs
```

To build and run tests across all modules:
```bash
./mvnw clean test
```

---

## 📄 License

Licensed under the [Apache License, Version 2.0](LICENSE).

