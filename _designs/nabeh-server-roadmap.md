# Nabeh Server Roadmap

This document tracks the path to ship `nabeh-server` as a distribution of the current Nabeh Spring Boot Starter. The pipeline, semantic layer, SQL guard, stores, and chat UI stay where they are.

## Recommendation

Three install paths, one configuration model:
- **Compose** for a laptop or a VM
- **Helm** for a cluster
- **Operator** after the chart is stable (renders that chart only)

Ollama is the zero-config model path. A company endpoint is the production default.

## Phases

| Phase | User-visible outcome | Build | Leave in place |
|---|---|---|---|
| **1. Server image** | `docker run` against a read-only database, a semantic file, and an AI endpoint | `nabeh-server` module, Dockerfile, env contract, filesystem `semantic.yaml` mounting | Starter pipeline, guard, executor, Angular chat |
| **2. Compose stack** | One command brings up server, Ollama, models, and Redis Stack | `compose.yaml`, model-pull job, `.env.example`, demo profile | Redis memory, Redis schema vector store, and optional Redis/JDBC SQL cache via `nabeh.cache.store` |
| **3. Helm chart** | Production install on a cluster that already has a database and a model endpoint | Chart, secrets, ingress, probes, optional Redis, values-ollama overlay | Same image and the same property names as Compose |
| **4. Console** | Ask is the home screen. Setup and control stay one click away | Wizard, schema browser, health, guard panel, read-only cluster view | Existing Angular/PrimeNG chat, actuator, schema API |
| **5. Operator** | `kubectl apply` of a `NabehStack`, with status for database, index, and models | CRD, controller that renders the Helm chart, bundled Redis/Ollama off by default | Chart values. No second manifest set |
| **6. Enterprise controls** | Hardened for enterprise use | OIDC/SSO roles, structured audit log (SQL only, never result rows), network policy, air-gapped install, offline model bundles | SqlGuard, read-only probe, Micrometer metrics, caller scope. Shared SQL cache already available via `nabeh.cache.store` |

## Already built vs still missing

| Capability | In repo today | Server work |
|---|---|---|
| Read-only database | `nabeh.datasource` + privilege probe | Secret + startup check. Same pool. |
| Semantic file | Classpath YAML | Mounted file/ConfigMap. Reindex on fingerprint change. |
| Chat memory | `memory`, `jdbc`, `redis` | Redis in the stack. JDBC remains for shops that refuse Redis. |
| Schema vectors | `memory`, `pgvector`, Redis vector store | Redis Stack in Compose. pgvector stays a documented option. |
| SQL cache | **Redis (`nabeh-cache`), JDBC/pgvector (`nabeh_sql_cache`), and in-process `memory` all implemented. Default `memory`.** | Wire to Compose/Helm via `nabeh.cache.store`. Keep default off-shared. Document recipes. Do **not** flip defaults. |
| AI providers | Spring AI properties, demo uses Ollama | Short provider switch, `spring.ai.*` remains the escape hatch. |
| UI | Angular chat at `/nabeh` | Same app + setup/catalog/activity/advanced drawer. |
| Install | Maven modules + MySQL-only demo Compose | `nabeh-server` image, then Compose, then Helm, then operator. |

## Decisions worth locking

- **Install path**: The operator is a convenience over the chart, not a third way to configure Nabeh. If a value exists in Compose, it exists in Helm values and on the `NabehStack` spec under the same name.
- **Console**: First-run editing is for Compose and a VM, where the server can see a config volume. On Kubernetes the console shows effective settings and a copyable values snippet. Git stays the place that changes a production install.
- **Safety**: `require-read-only` stays on. The writable store is Redis or a separate JDBC URL (`nabeh.persistence.*`), never the reader pool. Anonymous access is a demo flag. Audit records the SQL, not the rows.
- **SQL cache honesty**: Default remains `nabeh.cache.store=memory` (per-JVM). `redis`/`jdbc` share hits, but this must only be advertised when configured. SQL cache can be shared via `nabeh.cache.store=redis|jdbc` using the same persistence connections. It remains off by default.
- **Isolation**: The SQL cache must never share the schema index (separate index/prefix/table). This is already enforced.

## What the stack contains

- **nabeh-server**: Executable jar. Chat UI, REST, SSE, actuator, and the MCP tool surface over streamable HTTP at `/mcp` (HTTP Basic, per-tool roles). Reads one semantic file. Talks to a read-only JDBC pool. Depends on `nabeh-spring-boot-starter` and `nabeh-mcp`; STDIO remains a separate process for other hosts.
- **Redis Stack**: Chat memory under `nabeh:memory:`. Schema index under `nabeh:schema:`. SQL cache under `nabeh:cache:` when enabled. Plain Redis cannot serve the schema vector store. pgvector remains the alternative when Postgres is the house standard.
- **Model endpoint**: Compose starts Ollama and pulls `qwen3:4b` plus `bge-m3` into a volume. Helm points at an existing endpoint unless the Ollama overlay is chosen. OpenAI-compatible and Azure settings stay available through the same provider switch.

## Do this later on purpose

A second admin SPA, a bundled customer database, an in-cluster Ollama by default, and making the shared SQL cache the default. Each one makes the first install look larger and the product less honest.

*Spelling in the repo is `nabeh-server`. The module name should match the existing artifacts.*
