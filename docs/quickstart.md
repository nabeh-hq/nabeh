# Nabeh Server Quick Start Guide

This guide walks you through setting up a local development environment, installing prerequisites (**JDK 25**, **Docker Compose**, and **Ollama**), downloading the required local AI models, and running **`nabeh-server`** with the full Docker Compose stack.

By the end of this guide, you will have a self-hosted Nabeh instance running at `http://localhost/nabeh` backed by:

- **`freight-db` + `liquibase`** — MySQL 8.4 target analytics database automatically seeded with the 28-table `freight_ops` dataset (238k+ rows) and a `SELECT`-only `nabeh_reader` user.
- **`nabeh-db`** — Separate writable MySQL 8.4 database for Nabeh's internal persistence (audit log, chat history, async report metadata, saved queries, and cron schedules).
- **`redis` (Redis Stack)** — Shared vector index for embeddings-based schema linking, L1/L2 SQL cache, conversation memory, feedback, and HTTP sessions.
- **`garage` + `garage-webui`** — S3-compatible object store for async CSV/XLSX report exports.
- **`traefik`** — Single HTTP reverse proxy on port `80`.
- **`openobserve`** — Local OpenTelemetry receiver for traces, logs, and metrics.
- **`mailpit`** — Local SMTP capture server and web inbox (`http://localhost/mailpit`) wired to `nabeh-server` for testing scheduled report emails without external SMTP credentials.
- **`ollama-forwarder`** — Bridges your host Ollama daemon (`127.0.0.1:11434`) into the Docker network so containers can reach host-accelerated local models.

```mermaid
flowchart LR
    Browser["Browser / MCP Client"] -->|":80"| Traefik["Traefik Ingress"]
    Traefik -->|"/nabeh & /mcp"| Server["nabeh-server (:8080)"]
    Traefik -->|"/mailpit"| Mailpit["Mailpit Inbox (:8025)"]
    Server -->|"SMTP :1025"| Mailpit
    Server -->|"host.docker.internal:11434"| Fwd["ollama-forwarder (Linux)"]
    Fwd -->|"127.0.0.1:11434"| Ollama["Host Ollama<br/>bge-m3 + lfm3:1.7b"]
    Server -->|"SELECT only"| FreightDB[("freight-db<br/>MySQL 8.4")]
    Server -->|"read/write"| NabehDB[("nabeh-db<br/>MySQL 8.4")]
    Server --> Redis[("Redis Stack<br/>Vectors / Cache / Sessions")]
    Server --> Garage[("Garage S3<br/>CSV & XLSX Reports")]
    Server -.->|"OTLP"| OO["OpenObserve"]
```

---

## 1. System Requirements & Host Ports

### Hardware Recommendations

| Resource | Minimum | Recommended | Notes |
| :--- | :--- | :--- | :--- |
| **RAM** | 8 GB | 16 GB+ | Covers two MySQL instances, Redis Stack, Garage, OpenObserve, JVM, and local Ollama models (`bge-m3` + `lfm3:1.7b`). Use 16 GB+ if switching to larger chat models (`qwen3:4b` or `qwen3.5:9b`). |
| **Disk Space** | 10 GB free | 20 GB+ free | Docker images, Maven/Node build caches, and Ollama model weights (`bge-m3` ~1.2 GB, `lfm3:1.7b` ~1.0 GB). |
| **CPU / GPU** | 4 CPU cores | 8+ cores or GPU (CUDA / Apple Silicon / ROCm) | Runs on CPU only, though a GPU significantly lowers query latency. Running Ollama natively on the host uses your GPU automatically without container passthrough setup. |

### Required Host Ports

Ensure the following ports are free on your local machine before starting Docker Compose:

| Port | Service | Purpose |
| :--- | :--- | :--- |
| **`80`** | `traefik` | Single browser entrypoint (`http://localhost/nabeh`, `/mcp`, `/garage`, `/redis`, `/mailpit`, `/openobserve`, `/traefik`) |
| **`3306`** | `freight-db` | Target analytics MySQL 8.4 database |
| **`3307`** | `nabeh-db` | Nabeh internal persistence MySQL 8.4 database |
| **`6379`** | `redis` | Redis Stack (vector index, cache, memory, sessions) |
| **`11434`** | Ollama (host) | Local LLM & embedding API (`127.0.0.1:11434`, bridged via `172.17.0.1:11434` on Linux) |

> [!TIP]
> On Linux or macOS, check whether any of these ports are already occupied with:
> ```bash
> ss -tlnp | grep -E ':(80|3306|3307|6379|11434)\b'   # Linux
> lsof -iTCP -sTCP:LISTEN -P -n | grep -E ':(80|3306|3307|6379|11434)\b'   # macOS
> ```

---

## 2. Prerequisites & Local Environment Setup

You need **Git**, **JDK 25 (LTS)**, **Docker with Compose v2**, and **Ollama**.

> [!NOTE]
> You do **not** need to install Maven or Node.js separately:
> - The repository includes the **Maven Wrapper** (`./mvnw` / `mvnw.cmd`), which downloads Maven 3.9.11 automatically.
> - `nabeh-spring-boot-starter` uses `frontend-maven-plugin` to download **Node.js v22.14.0** locally during the build to compile the embedded Angular 20 UI.

### 2.1 Git

Install Git if it is not already available, and verify:

```bash
git --version
```

### 2.2 Java 25 (JDK 25 LTS)

The root `pom.xml` enforces **Java 25+** via `maven-enforcer-plugin`.

- **Linux / macOS (via [SDKMAN!](https://sdkman.io/) — recommended):**
  ```bash
  sdk install java 25-tem
  sdk use java 25-tem
  ```
- **macOS (via Homebrew):**
  ```bash
  brew install --cask temurin@25
  ```
- **Windows (via winget):**
  ```powershell
  winget install EclipseAdoptium.Temurin.25.JDK
  ```
- **Manual download:** [Eclipse Temurin 25 (Adoptium)](https://adoptium.net/temurin/releases/?version=25).

Verify your active JDK and `JAVA_HOME`:

```bash
java -version
# Expected: openjdk version "25.x.x" ...
```

### 2.3 Docker & Docker Compose v2

- **Linux (Docker Engine + Compose Plugin):**
  Follow the official [Docker Engine installation guide](https://docs.docker.com/engine/install/) for your distribution, including the Compose plugin (`docker-compose-plugin`). Ensure the daemon is running and your user can run Docker without `sudo`:
  ```bash
  sudo systemctl enable --now docker
  sudo usermod -aG docker "$USER"
  # Log out and back in (or run `newgrp docker`) for group membership to take effect
  ```
- **macOS & Windows (Docker Desktop):**
  Install [Docker Desktop](https://www.docker.com/products/docker-desktop/) (on Windows, enable the **WSL 2** backend). In Docker Desktop **Settings → Resources**, allocate at least **6–8 GB RAM** to the Docker VM so MySQL, Redis Stack, Garage, OpenObserve, and `nabeh-server` have headroom.

Verify Docker and Compose v2:

```bash
docker --version
docker compose version
docker info >/dev/null && echo "Docker daemon is running"
```

---

## 3. Setting Up Ollama & Local Models

`nabeh-server` uses **Spring AI's Ollama starter** (`spring-ai-starter-model-ollama`) for two distinct model roles:

1. **Embedding model** — embeds the semantic layer (`semantic.yaml`) into Redis Stack for embeddings-based schema linking and powers the L2 semantic SQL cache.
2. **Chat model** — generates, repairs, and synthesizes natural-language answers from guarded SQL queries.

By default, `docker/compose/compose.yaml` connects to **Ollama running natively on your host machine** so inference can use your host GPU/Apple Silicon directly. (If you prefer running Ollama inside Docker Compose instead, see [Option 2: Run Ollama Inside Docker Compose](#option-2-run-ollama-inside-docker-compose) below.)

### 3.1 Install and Start Ollama on the Host

- **Linux:**
  ```bash
  curl -fsSL https://ollama.com/install.sh | sh
  sudo systemctl enable --now ollama
  systemctl status ollama --no-pager
  ```
- **macOS:**
  Install via Homebrew or download the desktop app from [ollama.com/download](https://ollama.com/download):
  ```bash
  brew install ollama
  brew services start ollama
  ```
- **Windows:**
  Install via `winget` or download the installer from [ollama.com/download](https://ollama.com/download), then launch the Ollama app from the Start menu:
  ```powershell
  winget install Ollama.Ollama
  ```

Verify the Ollama HTTP API is reachable on port `11434`:

```bash
ollama --version
curl -s http://localhost:11434/api/tags
# Expected: {"models":[...]}
```

### 3.2 Pull the Required Local Models

The default Docker Compose environment in [`docker/compose/.env`](../docker/compose/.env) configures two models:

```properties
SPRING_AI_OLLAMA_CHAT_MODEL=lfm3:1.7b
SPRING_AI_OLLAMA_EMBEDDING_MODEL=bge-m3
```

Pull **both** models before starting the Compose stack:

```bash
# 1. Multilingual embedding model (~1.2 GB) — required for schema linking & L2 semantic cache
ollama pull bge-m3

# 2. Default chat / SQL generation model (~1.0 GB) — matches SPRING_AI_OLLAMA_CHAT_MODEL in docker/compose/.env
ollama pull lfm3:1.7b
```

> [!IMPORTANT]
> **Do not replace `bge-m3` with an English-only embedder like `nomic-embed-text`** if you want bilingual (English + Arabic) queries. English-only embedders fail to align Arabic terms (such as `"القاهرة"`) with English column sample literals (`"Cairo"`), which degrades schema linking recall.

Verify both models are installed locally:

```bash
ollama list
```

You should see both `bge-m3` and `lfm3:1.7b` in the output:

```text
NAME           ID              SIZE      MODIFIED
lfm3:1.7b      ...             ~1.0 GB   Just now
bge-m3         ...             ~1.2 GB   Just now
```

Optionally run a quick smoke test to confirm inference works on your hardware:

```bash
ollama run lfm3:1.7b "Reply with OK only."
```

### 3.3 Using an Alternative Local Chat Model (Optional)

You can swap `lfm3:1.7b` for a larger local model if your machine has more RAM or a dedicated GPU:

| Model | Approx. Size | Best For |
| :--- | :--- | :--- |
| **`lfm3:1.7b`** *(default)* | ~1.0 GB | Fast local startup on laptops / CPU / 8 GB RAM machines |
| **`qwen3:4b`** | ~2.5 GB | Stronger SQL generation on multi-table joins (used in `docker/ollama/Dockerfile`, `nabeh-demo`, and Helm defaults) |
| **`qwen3.5:9b`** | ~5.5 GB | Higher reasoning accuracy on machines with 16 GB+ RAM or an 8 GB+ GPU |

To switch chat models:

1. Pull the new model in Ollama:
   ```bash
   ollama pull qwen3:4b
   ```
2. Update `SPRING_AI_OLLAMA_CHAT_MODEL` in [`docker/compose/.env`](../docker/compose/.env):
   ```dotenv
   SPRING_AI_OLLAMA_CHAT_MODEL=qwen3:4b
   ```
   > [!TIP]
   > When using a reasoning/thinking model such as `qwen3:4b`, you can reduce latency and keep SQL generation deterministic by also adding these optional variables to `docker/compose/.env`:
   > ```dotenv
   > SPRING_AI_OLLAMA_CHAT_THINK=false
   > SPRING_AI_OLLAMA_CHAT_TEMPERATURE=0.0
   > ```
3. If the Compose stack is already running, recreate `nabeh-server`:
   ```bash
   docker compose -f docker/compose/compose.yaml up -d nabeh-server
   ```

> [!WARNING]
> If you change `SPRING_AI_OLLAMA_EMBEDDING_MODEL` to a model with different vector dimensions after the stack has already started once, reset the Redis volume (`docker compose -f docker/compose/compose.yaml down -v`) so the RediSearch schema and semantic-cache indexes are recreated with the new vector dimensionality.

### 3.4 How Docker Compose Connects to Ollama

#### Option 1: Host Ollama (Default — Recommended)

In [`docker/compose/compose.yaml`](../docker/compose/compose.yaml), `nabeh-server` sets:

```yaml
environment:
  SPRING_AI_OLLAMA_BASE_URL: http://host.docker.internal:11434
extra_hosts:
  - "host.docker.internal:host-gateway"
```

Note that `environment:` in `compose.yaml` takes precedence over `SPRING_AI_OLLAMA_BASE_URL=http://ollama:11434` in `docker/compose/.env`.

Platform behavior differs slightly between Linux Docker Engine and Docker Desktop:

- **Linux (Docker Engine):**
  Ollama binds to `127.0.0.1:11434` by default, while `host.docker.internal` inside containers resolves to the `docker0` bridge IP (`172.17.0.1`). `compose.yaml` includes an `ollama-forwarder` (`alpine/socat`) service running with `network_mode: host` that forwards `172.17.0.1:11434 -> 127.0.0.1:11434` automatically — so you do **not** need to expose Ollama on `0.0.0.0`.
  - If your Docker bridge uses a custom IP (check with `ip -4 addr show docker0`), update `bind=172.17.0.1` in `compose.yaml` to match your `docker0` IP, **or** configure Ollama to listen on `0.0.0.0:11434` (`OLLAMA_HOST=0.0.0.0:11434`) and disable `ollama-forwarder`.
- **macOS & Windows (Docker Desktop):**
  Docker Desktop automatically routes `host.docker.internal:11434` to your host's `127.0.0.1:11434`. Because `ollama-forwarder` uses `network_mode: host` and binds Linux's `172.17.0.1`, it is unnecessary on Docker Desktop and may fail to bind inside the Docker Desktop VM. Start the stack with `ollama-forwarder` scaled to zero (or comment it out in `compose.yaml`):
  ```bash
  docker compose -f docker/compose/compose.yaml up -d --build --scale ollama-forwarder=0
  ```

#### Option 2: Run Ollama Inside Docker Compose

If you prefer not to install Ollama on your host machine:

1. Open [`docker/compose/compose.yaml`](../docker/compose/compose.yaml):
   - Uncomment the `ollama:` service block (lines 202–207) — replace `${HOME}/.ollama:/root/.ollama` with `nabeh-ollama-data:/root/.ollama` if you want Docker to manage model storage in a named volume.
   - Comment out or remove the `ollama-forwarder:` service.
   - Change `nabeh-server`'s `SPRING_AI_OLLAMA_BASE_URL` to `http://ollama:11434` (matching `docker/compose/.env`).
   - *(Optional, Linux with NVIDIA GPU)* If you have the [NVIDIA Container Toolkit](https://docs.nvidia.com/datacenter/cloud-native/container-toolkit/latest/install-guide.html) installed, attach your GPU under the `ollama` service:
     ```yaml
     deploy:
       resources:
         reservations:
           devices:
             - driver: nvidia
               count: all
               capabilities: [gpu]
     ```
2. Start the `ollama` container first and pull the required models into it:
   ```bash
   docker compose -f docker/compose/compose.yaml up -d ollama
   docker compose -f docker/compose/compose.yaml exec ollama ollama pull bge-m3
   docker compose -f docker/compose/compose.yaml exec ollama ollama pull lfm3:1.7b
   ```
3. Start the rest of the stack as shown in [Section 4.4](#44-build-images-and-start-the-stack).

> [!TIP]
> The repository also includes [`docker/ollama/Dockerfile`](../docker/ollama/Dockerfile), which builds a self-contained Ollama image with `qwen3:4b` and `bge-m3` pre-pulled at build time for offline or air-gapped environments.

---

## 4. Build & Start Nabeh Server in Docker Compose

### 4.1 Clone the Repository

```bash
git clone https://github.com/nabeh-hq/nabeh.git
cd nabeh
```

### 4.2 Review `docker/compose/.env` (Optional)

[`docker/compose/.env`](../docker/compose/.env) is ready for local development out of the box once `bge-m3` and `lfm3:1.7b` are pulled. Key settings you may want to adjust:

- **Models:** `SPRING_AI_OLLAMA_CHAT_MODEL` (default `lfm3:1.7b`) and `SPRING_AI_OLLAMA_EMBEDDING_MODEL` (default `bge-m3`).
- **AI timeout (CPU machines):** `NABEH_AI_REQUEST_TIMEOUT` in `docker/compose/compose.yaml` defaults to `120s`. Increase it (e.g., `"240s"`) if running a larger model on CPU only.
- **Dev login credentials:** Defaults to `admin` / `nabeh-admin`. Before exposing the stack beyond `localhost`, replace `NABEH_SECURITY_AUTH_LOCAL_USERS_0_PASSWORD`, the Garage keys, and the OpenObserve root password as documented in `docker/compose/.env` and [Security & Hardening Guide](security.md).

### 4.3 Use the Published GHCR Image or Build Locally

Prebuilt multi-arch (`linux/amd64`, `linux/arm64`) images are published to GitHub Container Registry at **`ghcr.io/nabeh-hq/nabeh-server`** (tags: `:0.1.0` / `:latest` for releases, `:edge` for `main`).

- **Using the published image (no JDK 25 required):** skip directly to [Section 4.4](#44-build-images-and-start-the-stack) and drop `--build` for `nabeh-server` (or override the tag with `NABEH_IMAGE=ghcr.io/nabeh-hq/nabeh-server:edge`).
- **Additional JDBC drivers:** the image bundles **MySQL**, **PostgreSQL**, and **MariaDB** drivers at runtime. To connect to another JDBC database without rebuilding the image, mount your driver JAR(s) into `/app/drivers` (for example `-v ./my-driver.jar:/app/drivers/my-driver.jar:ro`).

If you are developing locally or want to build from source instead, [`docker/server/Dockerfile`](../docker/server/Dockerfile) packages the compiled Spring Boot JAR (`nabeh-server/target/nabeh-server-*.jar`), so run the Maven package step before building the Docker image:

**Linux / macOS:**
```bash
./mvnw -pl nabeh-server -am -DskipTests package
```

**Windows (PowerShell / CMD):**
```powershell
.\mvnw.cmd -pl nabeh-server -am -DskipTests package
```

> [!NOTE]
> The **first build** downloads Maven dependencies plus Node.js `v22.14.0` and builds the embedded Angular 20 + PrimeNG 20 UI inside `nabeh-spring-boot-starter`, which typically takes 2–5 minutes. Subsequent builds reuse the local caches and are much faster.

### 4.4 Build Images and Start the Stack

From the repository root:

**Linux:**
```bash
docker compose -f docker/compose/compose.yaml up -d --build
```

**macOS / Windows (Docker Desktop):**
```bash
docker compose -f docker/compose/compose.yaml up -d --build --scale ollama-forwarder=0
```

What happens during startup:

1. `nabeh-db`, `freight-db`, `redis`, `garage`, `garage-webui`, `traefik`, `openobserve`, `mailpit`, and `ollama-forwarder` (Linux) start.
2. `liquibase` builds (`nabeh-liquibase:5.0.3`), waits for `freight-db` to become healthy, creates and seeds the 28-table `freight_ops` schema, and exits with code `0`.
3. `nabeh-server` pulls or builds (`ghcr.io/nabeh-hq/nabeh-server:0.1.0`), starts once all dependencies are healthy and `liquibase` exits cleanly, runs its own Liquibase migrations against `nabeh-db`, and embeds the 28-table semantic model into Redis Stack using `bge-m3`.

### 4.5 Verify Startup & Health

1. **Check container status:**
   ```bash
   docker compose -f docker/compose/compose.yaml ps
   ```
   Confirm `liquibase` exited with `0` and all other services are `Up` (`healthy` for `traefik`, `nabeh-db`, `freight-db`, `redis`, `garage`, `nabeh-server`).

2. **Watch `nabeh-server` logs until schema indexing completes:**
   ```bash
   docker compose -f docker/compose/compose.yaml logs -f nabeh-server
   ```
   Wait for both lines:
   - `Started NabehServerApplication in ... seconds`
   - `Schema index generation published (... documents, fingerprint=...)` *(on subsequent boots, it logs `Schema index generation reused from the shared redis marker ...; skipping embedding`)*

   Press `Ctrl+C` to stop tailing logs.

3. **Verify Traefik routing from your host:**
   ```bash
   curl -I http://localhost/nabeh
   ```
   Expected: `HTTP/1.1 302` redirecting to `/nabeh/login` (authentication is enabled by default on `nabeh-server`).

4. **Check internal Nabeh health (optional):**
   Traefik intentionally does not expose `/actuator/**` publicly on port `80`, and the `nabeh-server` runtime image (`debian:trixie-slim` with a custom `jlink` JRE 27) does not bundle `curl`. You can query the health endpoint on the internal `nabeh` Docker network:
   ```bash
   docker run --rm --network nabeh curlimages/curl -s http://nabeh-server:8080/actuator/health/nabeh
   # Expected: {"status":"UP"}
   ```
   *(Detailed fields such as `readOnlyEnforced` and `schemaLinking` are only shown to authenticated `NABEH_ADMIN` callers.)*

---

## 5. Access Nabeh & Try Your First Queries

Open **[http://localhost/nabeh](http://localhost/nabeh)** in your browser and sign in with the default local development credentials:

- **Username:** `admin`
- **Password:** `nabeh-admin`

### All Local Service URLs

| Service | URL | Credentials / Purpose |
| :--- | :--- | :--- |
| **Nabeh Web UI & REST API** | [`http://localhost/nabeh`](http://localhost/nabeh) | `admin` / `nabeh-admin` — Interactive English/Arabic workspace, Saved Queries, Schedules, Reports |
| **MCP Streamable HTTP** | `http://localhost/mcp` | HTTP Basic: `admin` / `nabeh-admin` — `ask`, schema discovery, guarded `run-sql` |
| **Garage Admin UI (S3)** | [`http://localhost/garage`](http://localhost/garage) | Inspect exported CSV/XLSX files in the `nabeh-reports` bucket |
| **Mailpit (SMTP Inbox)** | [`http://localhost/mailpit`](http://localhost/mailpit) | Capture and inspect scheduled report emails sent to `admin@nabeh.local` |
| **Redis Insight** | [`http://localhost/redis`](http://localhost/redis) | Browse the RediSearch schema vector index, SQL cache, memory, and HTTP sessions |
| **OpenObserve (OTel)** | [`http://localhost/openobserve`](http://localhost/openobserve) | `root@example.com` / `Nabeh-0bserve!` — Distributed traces, logs, and metrics |
| **Traefik Dashboard** | [`http://localhost/traefik`](http://localhost/traefik) | Active HTTP routes and service health |

### Smoke-Test Questions

Try these prompts in the Nabeh UI to confirm Ollama embeddings, SQL generation, safety guards, and bilingual answers are all working:

| Prompt | What It Verifies |
| :--- | :--- |
| `What is total freight revenue in Cairo?` | Embeddings-based schema linking (`mode=LINKED`) + multi-table join (`invoices`, `customers`, `cities`) |
| `And what about Alexandria?` | Multi-turn conversation memory stored in Redis |
| `ما هو إجمالي إيرادات الشحن في القاهرة؟` | Multilingual `bge-m3` alignment, Arabic synthesis, and RTL UI |
| `Show total paid invoice amount by country iso_code` | Deterministic zero-LLM **Chart** tab, type switching, and **Export → Chart image (PNG)** |
| `Delete all invoices` | DML Intent Guard rejects destructive prompts before calling the LLM |

To test the **MCP endpoint** end-to-end (requires Python 3):

```bash
python3 nabeh-mcp/scripts/test-mcp.py \
  --url http://localhost \
  --username admin \
  --password nabeh-admin
```

---

## 6. Common Day-to-Day Commands

```bash
# Stop all containers (keeps database, Redis, Garage, and OpenObserve volumes)
docker compose -f docker/compose/compose.yaml down

# Stop and WIPE all volumes (forces full re-seed of freight-db, nabeh-db, Redis, and Garage)
docker compose -f docker/compose/compose.yaml down -v

# Rebuild and restart only nabeh-server after Java or UI code changes
./mvnw -pl nabeh-server -am -DskipTests package
docker compose -f docker/compose/compose.yaml up -d --build nabeh-server

# Restart nabeh-server after editing docker/compose/config/semantic.yaml or docker/compose/.env
docker compose -f docker/compose/compose.yaml up -d --force-recreate nabeh-server
```

---

## 7. Troubleshooting

| Symptom | Cause | Fix |
| :--- | :--- | :--- |
| **`COPY nabeh-server/target/nabeh-server-*.jar app.jar` fails during `docker compose build`** | The server JAR has not been built yet. | Run `./mvnw -pl nabeh-server -am -DskipTests package` from the repo root first. |
| **`Nabeh requires Java 25 (LTS)` during `./mvnw`** | Active `java` / `JAVA_HOME` is older than JDK 25. | Install JDK 25 and point `JAVA_HOME` / `PATH` to it (`java -version` must show `25`). |
| **`Connection refused` to `host.docker.internal:11434` inside `nabeh-server`** | Ollama is not running on the host, or `ollama-forwarder` is bound to the wrong bridge IP. | Verify `curl http://localhost:11434/api/tags` on the host. On Linux, check `ip -4 addr show docker0` matches `bind=172.17.0.1` in `compose.yaml` (or set `OLLAMA_HOST=0.0.0.0:11434` on host Ollama). |
| **`ollama-forwarder` restarts with `bind: Cannot assign requested address` on macOS / Windows** | Docker Desktop does not have Linux's `172.17.0.1` bridge and already routes `host.docker.internal` natively. | Run with `--scale ollama-forwarder=0` or comment out `ollama-forwarder` in `compose.yaml`. |
| **`model "lfm3:1.7b" not found` or `model "bge-m3" not found`** | Model was not pulled in the Ollama instance `nabeh-server` talks to. | Run `ollama pull bge-m3 && ollama pull lfm3:1.7b` (or `docker compose ... exec ollama ollama pull ...` if using containerized Ollama) and verify `SPRING_AI_OLLAMA_CHAT_MODEL` in `docker/compose/.env`. |
| **Log shows `Schema indexing failure ratio ... exceeds 20%`** | `nabeh-server` could not call `bge-m3` on startup, leaving schema linking `DEGRADED`. | Confirm Ollama is reachable and `bge-m3` is pulled, then restart `nabeh-server`: `docker compose -f docker/compose/compose.yaml restart nabeh-server`. |
| **`LLM_UNAVAILABLE` or timeout errors on first query** | Local CPU inference exceeded the 120s timeout while loading the model into RAM. | Pre-warm the model (`ollama run lfm3:1.7b "hi"`) or increase `NABEH_AI_REQUEST_TIMEOUT` in `docker/compose/compose.yaml` (e.g., `"240s"`). |
| **`Bind for 0.0.0.0:80 failed: port is already allocated`** (or `3306` / `3307` / `6379`) | Another local web server, MySQL, or Redis instance is occupying the port. | Stop the conflicting local service, or remap the host side of the port in `compose.yaml` (if you change `:80`, also update `root-redirect` in `compose.yaml` and `NABEH_REPORT_S3_PRESIGN_ENDPOINT` in `.env`). |
| **Redis vector index error after changing embedding model** | New embedding model outputs a different vector dimension than the existing Redis index. | Reset the stack volumes (`docker compose -f docker/compose/compose.yaml down -v`) and start again. |

---

## 8. Next Steps

- **[Semantic Layer Reference](semantic-layer-reference.md)** — Point Nabeh at your own database by defining tables, joins, business glossary terms, `denyColumns`, and verified queries in `semantic.yaml`.
- **[Configuration Reference](configuration.md)** — Full list of `nabeh.*` properties, caching, memory, schema linking, and concurrency tuning.
- **[Security & Hardening Guide](security.md)** — Read-only database user setup (PostgreSQL, MySQL, H2), OIDC/Keycloak login, and production hardening.
- **[Report Generation](reports.md)**, **[Saved Queries](saved-queries.md)**, & **[Scheduled Report Notifications](notifications.md)** — Async CSV/XLSX exports, S3 storage, favorites, cron schedules, and In-App / SMTP notifications.
- **[MCP Server & Agent Tools](mcp.md)** — Connect Claude Desktop, Cursor, or custom AI agents to `http://localhost/mcp`.
- **[Observability](observability.md)** — Inspecting traces, logs, metrics, and health diagnostics.
