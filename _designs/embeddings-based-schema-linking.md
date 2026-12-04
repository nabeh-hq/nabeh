# Embeddings-based Schema Linking (v2)

| | |
|---|---|
| **Status** | Proposed |
| **Version** | 0.2 |
| **Date** | 2026-10-22 |
| **Roadmap** | #1 in [`_plans/nabeh-text2sql-starter-plan.md`](../_plans/nabeh-text2sql-starter-plan.md) §13 |
| **Audience** | Implementers of `nabeh-core` and `nabeh-spring-boot-starter` |
| **Supersedes** | Stage 2 keyword-only planning as the sole schema-selection mechanism |
| **Does not supersede** | `SqlGuard`, the semantic-layer allow-list, or `denyColumns` enforcement |

### Revision

| Version | Date | Change |
|---|---|---|
| 0.2 | 2026-10-22 | Recall bias. A linking miss becomes wrong-but-valid SQL, so selection prefers showing a documented column over saving its tokens. Verified queries may pull a bounded table set. Catalog index is on by default. A multilingual embedder is a production requirement. Degraded linking is not cached. The in-memory store is single-node only. |
| 0.1 | 2026-10-22 | Initial proposal. |

## 1. Summary

Enterprise semantic layers do not fit in the generation prompt. v1 always renders every non-denied table, column, join, business term, and verified query into the system prompt (`SchemaPromptRenderer.render`). On a catalog of dozens of tables and hundreds of columns that prompt exceeds the context window of local models, or it crowds out the question and the dialect rules and generation quality drops.

v2 indexes table, column, business-term, and verified-query metadata into a **dedicated** Spring AI `VectorStore`, using the host's `EmbeddingModel`. At Stage 2 (PLAN), Nabeh retrieves the top-K fragments for the question, expands them along the join graph, and passes a `SchemaPromptSelection` into `SchemaPromptRenderer`. The renderer keeps the environment, language, and safety sections intact and emits only the selected schema.

Schema linking is a **prompt optimization**. It is not a security control. `SqlGuard` continues to validate against the full `SemanticModel`. Denied columns are never indexed, never retrieved, and never rendered. If embeddings are unavailable, the ask still succeeds.

A linking miss is not a guard error. It is wrong-but-valid SQL: the table is still allowed, the query runs, and the user gets a confident wrong number. Selection is therefore **recall-biased**. Once a table is shown, its documented columns are shown. A high-scoring verified query may pull its tables in. Unexpanded tables stay visible as a name and a one-line description. Token savings come from not expanding irrelevant tables, not from hiding columns on tables the model is expected to use.

The 7-table retail demo stays on the v1 full render under the default `auto` mode, so existing golden prompts and evals do not move. Wide-schema accuracy is not claimed until the live multilingual embedder is measured (§11.4). The mock-vector fixture proves plumbing only.

## 2. Problem

### 2.1 What fails today

`DefaultNabehService` Stage 3 builds the system prompt with:

```java
String systemPrompt = promptRenderer.render(semanticModel, request.timezone());
```

`SchemaPromptRenderer` walks `model.tables()`, `model.businessTerms()`, and `model.verifiedQueries()` unconditionally (denied columns are skipped per column, which is correct and must remain). Stage 2 (`buildPlanHints`) only substring-matches table names, synonyms, and business terms, and appends those hits as a hint in the **user** prompt. It does not reduce the system prompt.

Consequences, in the order they show up in production:

1. **Context overflow.** A catalog of 80 tables × ~15 documented columns, with descriptions, enums, samples, and joins, is on the order of 50–100 KB of markdown before verified queries. Models with 8k–32k context reject the call or silently truncate the safety rules.
2. **Accuracy decay.** Even when the prompt fits, irrelevant tables compete with the question. The model joins a look-alike table, or it copies a verified query for a different grain.
3. **Cost and latency.** Every ask pays input tokens for the whole catalog, including the repair loop, which resends the same system prompt on each attempt (`buildValidationRepairPrompt` / `buildJdbcRepairPrompt` reuse `systemPrompt`).
4. **Keyword brittleness.** Arabic questions match only when the author listed that exact synonym. "إجمالي الإيرادات في القاهرة" hits `revenue` via the synonym `إيرادات` and misses `customers.city`, because "القاهرة" is not a substring of the sample `Cairo`. The keyword channel cannot see sample values. Only a multilingual embedding model closes that gap. Synonym lists remain the precision backstop, not a substitute for that model.

The plan already reserved this slot: Stage 2 is specified as "v1: keyword + bilingual synonym matching; v2: embeddings retrieval".

### 2.2 What this design does not try to fix

- Wrong-but-valid SQL that uses the right tables. Verified queries, samples, and the guard still own that.
- Role-based column ACLs (roadmap #7). A visibility hook is reserved; enforcement is not in this change.
- Multi-catalog switching (roadmap #9). Documents are keyed by catalog so a later switcher does not require a new index shape.
- Re-ranking with a cross-encoder, or learned schema linkers. Top-K plus hybrid fusion is the v2 bar.

## 3. Goals and non-goals

### 3.1 Goals

| ID | Goal |
|---|---|
| G1 | On a wide schema, the generation prompt contains the dialect/safety header plus a bounded subset of tables, columns, terms, and verified queries, not the whole catalog. |
| G2 | Selection is driven by Spring AI `EmbeddingModel` similarity over owner-authored metadata, fused with the existing bilingual synonym matcher. |
| G3 | Selected tables are closed under declared joins far enough for the model to write a legal `JOIN`. |
| G4 | `denyColumns` never appear in an indexed document or in a rendered prompt. |
| G5 | No `EmbeddingModel`, a failed embedder, or an empty retrieval does not fail the ask. |
| G6 | The retail demo and current `SchemaPromptRendererTest` assertions stay green without retuning. |
| G7 | `nabeh-core` gains no Spring dependency. |
| G8 | A table that is shown contributes its documented columns, up to a cap. Hiding a filter or metric column on a shown table is treated as a defect, not as a saving. |
| G9 | Production linking on a bilingual catalog uses a multilingual `EmbeddingModel`. Without one, linking stays available and is reported as accuracy-degraded. |

### 3.2 Non-goals

| ID | Non-goal |
|---|---|
| NG1 | Replacing `SqlGuard` or shrinking the table allow-list to the retrieved subset. A table omitted from the prompt is still allowed if the model names it; a table absent from `semantic.yaml` is still rejected. |
| NG2 | Indexing live database DDL, statistics, or row samples read from JDBC. The index source is `SemanticModel` only. |
| NG3 | A Nabeh-managed vector database. The default store is in-memory and **single-node**. More than one replica is not a supported production topology until the host supplies a shared `nabehSchemaVectorStore`. |
| NG4 | Sharing the L2 query-cache vectors or the host application's RAG store. |
| NG5 | Per-caller or per-role indexes. |
| NG6 | Changing `GET ${nabeh.web.path}/api/schema`. The UI catalog stays complete and sanitized. |

## 4. Context

### 4.1 Modules that this change touches

```mermaid
graph LR
    subgraph core ["nabeh-core — zero Spring"]
        SM[SemanticModel]
        FF[SchemaFragmentFactory]
        PL[SchemaSelectionPlanner]
        R[SchemaPromptRenderer]
        KL[KeywordSchemaLinker]
        PORT[SchemaLinker]
    end
    subgraph starter ["nabeh-spring-boot-starter"]
        AC[NabehAutoConfiguration]
        IX[SchemaIndexCoordinator]
        VL[VectorSchemaLinker]
        VS[(nabehSchemaVectorStore)]
        EMB[EmbeddingModel]
        SVC[DefaultNabehService]
    end
    SM --> FF
    FF --> IX
    EMB --> IX
    IX --> VS
    VL --> VS
    VL --> PL
    KL --> PL
    PORT --> VL
    PORT --> KL
    SVC --> PORT
    SVC --> R
    PL --> R
```

`nabeh-api` is unchanged. No new pipeline stage enum value: linking runs inside `Stage.PLAN`, which is already "resolving schema entities".

### 4.2 As-is contracts to preserve

| Contract | Where | Constraint |
|---|---|---|
| `SchemaPromptRenderer.render(SemanticModel, String)` | core | Remains the full-schema render. Existing tests call it and assert dialect headers, temporal formatting, and denied-column omission. |
| `SqlGuard` constructed with the full `SemanticModel` | starter | Unchanged. Linking must not build a second, narrower guard. |
| `QuestionEmbedder` / L2 cache | core + `SpringAiQuestionEmbedder` | Unchanged. Schema linking does not write into `SemanticNabehQueryCache`. |
| `CacheIdentity.semanticFingerprint` | starter | SHA-256 of the semantic file bytes. Reused as the index generation id. |
| Stage SSE shape | `Stage.PLAN` | Still a start event plus a completed event whose detail is a short hint string, not the system prompt. |
| Constructor surface of `DefaultNabehService` | starter | Tests construct it directly. Add an overload; do not break the existing overloads. The new collaborator defaults to full-render linking. |

### 4.3 Spring AI 2.0.1 surface this design binds to

Verified against the 2.0.1 jars already resolved in the build (`spring-ai.version` is `2.0.1`):

| Type | Artifact | Use |
|---|---|---|
| `org.springframework.ai.embedding.EmbeddingModel` | `spring-ai-model` | `embed(String)`, `embed(List<String>)`, `dimensions()` |
| `org.springframework.ai.vectorstore.VectorStore` | `spring-ai-vector-store` | `add`, `delete(List<String>)`, `delete(Filter.Expression)`, `similaritySearch(SearchRequest)` |
| `org.springframework.ai.vectorstore.SearchRequest` | same | `builder().query(text).topK(k).similarityThreshold(t).filterExpression(expr)` |
| `org.springframework.ai.vectorstore.SimpleVectorStore` | same | Default in-memory store. `builder(EmbeddingModel)`, `save(File)`, `load(Resource)` |
| `org.springframework.ai.document.Document` | `spring-ai-commons` | `new Document(id, text, metadata)`, `getId()`, `getScore()` |

`SearchRequest` defaults top-K to a small constant (4). Nabeh always sets `topK` explicitly. Similarity scores are **not comparable across embedding models**. The design therefore does not depend on a magic cosine cutoff for correctness (see D6).

The starter does not depend on `spring-ai-vector-store` today (only `spring-ai-client-chat`). This change adds that one artifact. It does not add a PgVector, Redis, or Qdrant starter.

## 5. Requirements

### 5.1 Functional

| ID | Requirement |
|---|---|
| FR1 | Build one index document per non-denied column, per table, per business term, and per verified query. |
| FR2 | Never create a document whose text or metadata contains a `denyColumns` name, for that table or any other. |
| FR3 | Retrieve at most `top-k` documents for the question, filtered to the active catalog and the active semantic fingerprint. |
| FR4 | Fuse dense hits with the current synonym/keyword matcher. An exact synonym or table-name hit is kept even when its dense score is low. |
| FR5 | Expand the table set by up to `join-hops` along declared `SemanticJoin` edges (undirected). |
| FR6 | For every rendered table, value table or join bridge, include every non-denied documented column up to `max-columns-per-table`. Order: dense column hits, primary keys, join keys, then remaining documented columns in YAML order. A bridge does not render as keys-only. |
| FR7 | Render sections 1–3 of the current prompt (environment and dialect, language rules, safety constraints) on every ask, including linked and fallback asks. |
| FR8 | Cap rendered tables, columns per table, business terms, verified queries, and total characters. |
| FR9 | When conversation history is present, force-include tables referenced by prior-turn SQL. |
| FR10 | On a repair attempt whose violation or JDBC message names a table or column that exists in the model, expand the selection to that identifier and re-render the system prompt before the repair call. |
| FR11 | `mode=auto` (default) uses full render when `tables.size() <= full-render-max-tables` (default 12). |
| FR12 | `mode=never` is the v1 path. `mode=always` links even on small schemas (for tests and evals). |
| FR13 | Index rebuild is deterministic: same model bytes and same embedding model id produce the same document ids. |
| FR14 | A host-declared bean named `nabehSchemaVectorStore` replaces the in-memory default. |
| FR15 | A host-declared `SchemaLinker` bean replaces both the vector linker and the keyword linker. |
| FR16 | The top `max-verified-query-pulls` verified-query hits (default 2) may force-include tables named in their SQL, up to `max-tables-per-verified-query` (default 4) each. Those tables count toward `max-tables`. |
| FR17 | A linked prompt includes a catalog index of unexpanded tables: name and one-line description, capped at `catalog-index-max-tables` (default 40), plus a remaining count. |
| FR18 | If the semantic model contains Arabic synonyms and linking can activate, startup logs a WARN that accuracy requires a multilingual `EmbeddingModel`. Startup does not fail. |
| FR19 | After a successful execute, compare tables and columns in the sanitized SQL with the selection. Emit linking recall. A table used in SQL but absent from the expanded selection is a miss. |
| FR20 | A `COMPACT` or embedder-timeout ask is not written to `NabehQueryCache`. A degraded answer must not be served as a later cache hit. |

### 5.2 Non-functional

| ID | Requirement | Target |
|---|---|---|
| NFR1 | Ask-path embedding is one `EmbeddingModel.embed(String)` call, timed inside Stage 2. | p99 under 2 s or the call is abandoned and the fallback path runs. Default timeout `2s`. Timeout sets health `DEGRADED` and is an alert, not a normal answer. |
| NFR2 | Indexing is off the request path. | Application readiness does not wait on the embedder. Health reports `INDEXING` until publish. |
| NFR3 | Failed or timed-out linking never fails the ask and never skips the guard. | Fallback as in §8.6. |
| NFR4 | In-flight searches never observe a half-published generation. | Atomic generation flip; searches filter on the published fingerprint. |
| NFR5 | Demo prompt bytes are unchanged in `auto` mode. | `SchemaPromptRendererTest` plus a pinned retail render test. |
| NFR6 | Wide-schema prompt size. | ≥ 50% fewer characters than full render on the 40-table fixture, with the planted table's documented columns present. Distractor **columns** are absent. Distractor **names** may appear in the catalog index. |
| NFR7 | Heap of the default store. | Document the bound. Do not refuse startup; operators move to an external store past ~5,000 documents. |
| NFR8 | JSpecify `@NullMarked` on new core types. Null inputs rejected with `NullPointerException` and the same message style as `SchemaPromptRenderer` (`"model must not be null"`). |
| NFR9 | Bilingual production linking. | The `EmbeddingModel` must embed Arabic and English in one space. An English-only model leaves city and status literals unmatched. The keyword channel cannot compensate (§2.1). |
| NFR10 | More than one application replica. | Shared `nabehSchemaVectorStore`. The default `SimpleVectorStore` is per process: replicas re-embed on startup and can disagree. |

## 6. Decisions

| ID | Decision | Why | Rejected alternative |
|---|---|---|---|
| D1 | Linking optimizes the prompt. The guard sees the full model. | A retrieved subset used as an allow-list would reject legal repairs and hide tables the model correctly inferred. | Narrow `SqlGuard` to the selection. |
| D2 | Fragment factory, selection planner, renderer, and `SchemaLinker` port live in `nabeh-core`. `VectorStore` adapter lives in the starter. | Core is documented and tested as zero-Spring. The planner is the part that needs golden tests. | Put retrieval policy only in the starter, or add `spring-ai-vector-store` to core. |
| D3 | Dedicated bean `nabehSchemaVectorStore`. It is **not** registered as an unqualified `VectorStore`. | An unqualified bean is eligible for the host's `QuestionAnswerAdvisor` and would inject schema fragments into unrelated chats. It would also mix with L2 cache vectors. | Reuse the host `VectorStore` or the query-cache map. |
| D4 | Hybrid retrieval. Dense search plus the existing substring synonym matcher. | Arabic questions against English column names are only as good as the embedding model. Synonym lists are already the bilingual contract of the semantic layer. | Embeddings only. |
| D5 | `auto` mode full-renders schemas with ≤ 12 tables. | The demo has 7 tables. Linking it would change prompts, evals, and latency for no benefit. | Always link. |
| D6 | Default similarity threshold is `0.0` (accept the top-K). Caps and fusion enforce precision. | Cosine calibration differs between Ollama and OpenAI models. A `0.35` default silently returns nothing on a model whose scores sit lower. | A fixed cosine cutoff as a correctness gate. Hosts may raise the threshold after they calibrate. |
| D7 | Structural truth stays in `SemanticModel`. The vector store returns ids and scores only. The renderer looks columns up on the model and skips denied ones again. | A stale or hostile document cannot introduce a column the model does not have, and cannot reintroduce a denied column. | Render `Document.getText()` directly into the prompt. |
| D8 | Verified queries are indexed by question. The top `max-verified-query-pulls` hits **pull their tables in**, bounded per example. Remaining examples that still need a table outside the closed set are dropped. | A curated example is the author's join path. Dropping it to protect the cap throws away the strongest accuracy signal. Pulling every example would drag the catalog in. | Drop any example whose SQL mentions a table not already selected. Always inject every verified query. |
| D9 | Embed the verified **question**, not the SQL. SQL is metadata for rendering, not for similarity. | `SELECT` / `SUM` tokens dominate similarity and pull unrelated examples. | Embed question + SQL. |
| D10 | Every linked prompt appends a catalog index: unexpanded table name plus one-line description, truncated. Repair still injects a name-only allow-list on `TABLE_NOT_ALLOWED`. | Without names, the model cannot mention a missing table, so repair never expands. A name and a description are cheap next to a wrong answer. Full column expansion of those tables stays off. | Omit unselected tables entirely (`include-catalog-index` defaulted to `false` in 0.1). |
| D11 | No `FailureAnalyzer` when the embedder is absent. | Existing tests and the Ollama demo often have a `ChatModel` and no `EmbeddingModel`. Absence is the v1 path, logged once at INFO. | Fail startup, matching a misconfigured datasource. |
| D12 | Index source is the loaded `SemanticModel`, not a second parse of the YAML. | The model is already validated (duplicate tables, dangling joins). Indexing a parallel parse would drift. | Index raw YAML nodes. |
| D13 | Column selection is recall-biased inside a shown table. Documented columns fill the per-table cap. Dense hits are ordered first; they are not the only columns rendered. Bridge tables use the same rule. | A table entered because one column scored, with the metric column omitted, produces wrong-but-valid SQL. Keys-only bridges hide filter columns such as `customers.city`. Column lines are cheaper than that miss. | Render only dense-hit columns, plus PKs and join keys. Render bridges as keys only. |
| D14 | A multilingual `EmbeddingModel` is a production requirement for bilingual catalogs, not an assumption. Startup warns when Arabic synonyms exist. It does not fail the boot. | Keyword matching cannot align "القاهرة" with the sample `Cairo`. An English-only embedder makes the dense channel miss the same literal. | Treat hybrid keyword search as sufficient for Arabic sample alignment. |
| D15 | `SimpleVectorStore` is the single-node default, not the multi-instance default. | Each replica would embed on startup and serve a private index. Production with more than one replica supplies the named bean. | Register an unqualified shared store, or pretend the in-memory default is durable. |
| D16 | `COMPACT` and embedder timeout are degraded. They are alerted, marked on the Stage 2 event, and **not written to the query cache**. | A timeout falling back to a thin prompt can generate wrong SQL. Caching that SQL serves it after the embedder recovers. | Cache degraded answers the same way as linked answers. Treat `COMPACT` as a normal success. |
| D17 | Business-term definitions must qualify `table.column` when they name a metric. The linker pulls a table from a definition only when the table name appears. Unqualified definitions warn at startup and do not fail it. | `SUM(total_amount)` does not identify `orders`. The linker cannot recover that. Qualifying it is an authoring rule, same as synonym lists. | Infer the table by searching every column name for `total_amount` (ambiguous across a wide schema). |

## 7. Architecture

### 7.1 Runtime flow

```mermaid
sequenceDiagram
    participant Ask as DefaultNabehService
    participant Link as SchemaLinker
    participant VS as nabehSchemaVectorStore
    participant Plan as SchemaSelectionPlanner
    participant Rend as SchemaPromptRenderer
    participant LLM as ChatModel
    participant Guard as SqlGuard

    Ask->>Ask: cache miss, then INTERPRET (unless fast-mode)
    Ask->>Link: link(question, interpreted, history, model)
    alt vector generation published
        Link->>VS: similaritySearch(topK, catalog, fingerprint)
        VS-->>Link: ids + scores
    else not ready or embedder failed
        Link->>Link: keyword hits only, or full selection
    end
    Link->>Plan: fuse(dense, keyword, history tables)
    Plan-->>Link: SchemaPromptSelection
    Ask->>Rend: render(model, selection, timezone)
    Rend-->>Ask: system prompt
    Ask->>LLM: system + fenced user question + plan hint
    LLM-->>Ask: SQL candidate
    Ask->>Guard: validate against full SemanticModel
    alt repair names a known missing table or column
        Ask->>Plan: expand(selection, identifiers)
        Ask->>Rend: re-render
        Ask->>LLM: repair call with expanded prompt
    end
```

### 7.2 Component responsibilities

| Component | Module | Responsibility |
|---|---|---|
| `SchemaFragment` | core | Immutable description of one indexable unit: id, kind, embedding text, table/column/term/question keys. |
| `SchemaFragmentFactory` | core | Pure function of `(SemanticModel, SchemaIndexOptions) → List<SchemaFragment>`. Omits denied columns. |
| `SchemaPromptSelection` | core | What the renderer may emit: mode, table→columns, terms, verified questions, forced join edges, diagnostics. |
| `SchemaSelectionPlanner` | core | Fusion, verified-query table pull, caps, score-ordered join closure, documented-column fill, catalog index, history force-include, repair expansion, budget order. No I/O. |
| `SchemaLinker` | core | Port. `SchemaLinkResult link(SchemaLinkRequest)`. |
| `KeywordSchemaLinker` | core | v1 matcher extracted from `DefaultNabehService.buildPlanHints`, plus full-render when the mode says so. |
| `SchemaPromptRenderer` | core | New overload. Full render delegates to `SchemaPromptSelection.full(model)`. |
| `SchemaIndexCoordinator` | starter | Startup index, generation flip, file cache, health snapshot. |
| `VectorSchemaLinker` | starter | Embeds the retrieval query, searches, maps ids back through the in-memory fragment catalog, calls the planner. |
| `SpringAiSchemaEmbedder` | starter | Adapts `EmbeddingModel` with batching and a hard timeout. |
| `SchemaLinking` properties class | starter | `nabeh.schema-linking.*`. |

`DefaultNabehService.buildPlanHints` is deleted once `KeywordSchemaLinker` covers it. The user-prompt "Plan Hints" block stays; its text comes from `SchemaLinkResult.planHint()`.

### 7.3 Why the planner is not inside the vector store

Join closure, primary keys, repair expansion, and deny-column filtering are graph operations on `SemanticModel`. Doing them with metadata filters would duplicate the model and would be wrong on stores whose filters are a subset of Spring AI's expression language. The store answers "which ids look relevant?". The planner answers "what is safe and sufficient to show?".

## 8. Detailed design

### 8.1 Fragment model

```java
public enum SchemaFragmentKind {
    TABLE, COLUMN, BUSINESS_TERM, VERIFIED_QUERY
}

public record SchemaFragment(
    String id,
    SchemaFragmentKind kind,
    String embeddingText,
    String tableName,
    String columnName,
    String term,
    String verifiedQuestion
) {}
```

Empty string, not null, for inapplicable keys. Same convention as `SemanticTable`.

Document id, stable across rebuilds:

```text
nabeh-schema:{catalog}:{kind}:{table}:{column}:{term-or-question-hash}
```

- `catalog` is `SemanticModel.catalog()`, already trimmed.
- `kind` is the enum name.
- `table` / `column` are the semantic names; `-` when absent.
- Business terms and verified questions use the first 16 hex chars of SHA-256 of the trimmed term or question, so ids stay filter-safe and free of spaces, Arabic characters, and quotes.
- Ids do **not** include the fingerprint. The fingerprint is metadata, so a rebuild can `delete` the previous ids and `add` the new generation without orphaning on a content change that did not change the key. Content changes that keep the same column name overwrite that id.

### 8.2 Embedding text

Text is owner-authored metadata only. The user question is never written into a document.

Templates (English labels, synonym values copied verbatim so Arabic synonyms are in the vector):

```text
TABLE
table {name}
description: {description}
synonyms: {synonyms joined by ", "}
columns: {non-denied column names joined by ", "}

COLUMN
column {table}.{name} ({type})
description: {description}
enum: {enums}
samples: {samples}          # omitted when index-samples=false
unit: {unit}
table: {table description}
table synonyms: {table synonyms}

BUSINESS_TERM
business term: {term}
synonyms: {synonyms}
definition: {definition}

VERIFIED_QUERY
verified question: {question}
```

Rules:

- Skip a column document when `table.isColumnDenied(column.name())`.
- The TABLE document's `columns:` line lists only non-denied names. A denied name must not appear as a neighbor token.
- Skip a fragment whose embedding text would be blank after trimming (unnamed table). `SchemaFragmentFactory` does not emit it.
- Do not embed verified SQL (D9). Store nothing in the vector document that the renderer needs beyond the id. The renderer loads SQL from `SemanticModel.verifiedQueries()` by exact question match.
- `index-samples` defaults to `true`. Samples are how "القاهرة" meets `customers.city` (`Cairo`, and the language rule tells the model to translate). Hosts with sensitive samples turn it off. Samples that should not be shown to the model do not belong in `semantic.yaml` at all; that rule already exists.

### 8.3 Index lifecycle

`SchemaIndexCoordinator` implements `SmartLifecycle` with a phase after the semantic model and `CacheIdentity` beans exist. `start()` submits indexing to `nabehTaskExecutor` and returns. It does not block `ApplicationReadyEvent`.

Publish protocol:

1. Build fragments from the live `SemanticModel` (pure, in memory).
2. Hold an immutable `Map<String, SchemaFragment>` as the **catalog**. This map is the only structure the planner trusts.
3. If `cache-file` is set and the file's stored fingerprint and `embeddingModel.dimensions()` plus a model id match `CacheIdentity`, `SimpleVectorStore.load` and flip to `UP` without calling the embedder. Skip this step for a host-supplied store (the host owns durability).
4. Otherwise embed in batches of `embed-batch-size` (default 32) via `EmbeddingModel.embed(List<String>)`. On a batch exception, retry that batch one document at a time. Documents that still fail are skipped and counted.
5. If the failure ratio exceeds 20%, do **not** publish. Status becomes `DEGRADED`. The linker uses the keyword path until an operator restarts or a rebuild succeeds.
6. Add documents to the store with metadata:

| Key | Value |
|---|---|
| `nabeh_namespace` | `schema-linking` |
| `nabeh_catalog` | catalog |
| `nabeh_fingerprint` | `CacheIdentity.semanticFingerprint()` |
| `nabeh_kind` | `TABLE` / `COLUMN` / `BUSINESS_TERM` / `VERIFIED_QUERY` |
| `nabeh_table` | table name or empty |
| `nabeh_column` | column name or empty |

Flat keys, no dots. Spring AI's filter parser treats dots as path separators.

7. Flip an `AtomicReference<IndexGeneration>` to the new fingerprint **after** `add` returns. Searches use that reference. They never search a fingerprint that has not been published.
8. Best-effort delete of documents with the same namespace and catalog whose fingerprint is not the published one: `delete(filter)`. Failure to delete is a warning, not a correctness bug, because searches filter on the published fingerprint.
9. If `cache-file` is set and the store is the default `SimpleVectorStore`, `save(File)` after publish.

Rebuild is exposed as `SchemaIndex.rebuild()` for a host that swaps `SemanticModel` at runtime. v2 does not watch the YAML file. The model is loaded once at startup today; a future reload calls `rebuild()`.

`SimpleVectorStore` is not a concurrent map we should write while searching. The coordinator holds a write lock across `add` of a generation. Searches take the read lock. The lock is not held across embedder I/O: embeddings are computed into `Document` instances first, then written under the lock. External stores follow the same order. Their own concurrency is the host's problem; the fingerprint filter is the safety net.

### 8.4 Retrieval request

```java
public record SchemaLinkRequest(
    String question,
    String interpretedQuestion,
    List<String> historySql,
    SemanticModel model,
    SchemaLinkMode mode
) {}
```

`interpretedQuestion` is empty in fast mode. The linker embeds **one** string, not two round-trips (NFR1):

```text
{question}
{interpretedQuestion}     # appended only when non-blank and not equal to question
```

Truncated to `nabeh.query.max-question-chars` (already 2000). The user question is the query vector only. It is not logged at INFO. Stage 2 DEBUG may log selected table names and scores, not the question text.

Search:

```java
SearchRequest.builder()
    .query(retrievalText)
    .topK(properties.getTopK())          // default 24
    .similarityThreshold(properties.getSimilarityThreshold()) // default 0.0
    .filterExpression(
        "nabeh_namespace == 'schema-linking' && nabeh_catalog == '" + catalog +
        "' && nabeh_fingerprint == '" + fingerprint + "'")
    .build();
```

Catalog and fingerprint are escaped for single quotes before interpolation (they are owner-controlled, but the loader does not forbid quotes). Reject a catalog containing `'` at index time with a clear `SemanticLayerException` rather than building a broken filter. Today's catalogs (`retail_demo`) are safe; the check belongs in the coordinator, not in the YAML loader, so v1 files without linking keep loading.

Hits whose ids are absent from the in-memory catalog are dropped (stale generation, or a document this process did not write).

### 8.5 Fusion, closure, and caps

`SchemaSelectionPlanner.plan(PlanInput)` is a pure function.

**Keyword channel.** Port the loop in `buildPlanHints` unchanged in matching rules:

- case-insensitive substring of table name or any table synonym → table hit, score `1.0`, source `KEYWORD`
- same for business term and its synonyms → term hit, score `1.0`
- column name substring match is **not** added. Column names like `id`, `name`, and `type` false-positive on ordinary questions. Columns of a shown table are filled by D13. Keyword search does not decide which columns of that table exist.

**Dense channel.** Each returned document becomes a hit at `Document.getScore()` (treat null score as `0.0`), source `DENSE`.

**Fusion.** Per fragment id, keep `max(dense, keyword)`. No reciprocal-rank fusion in v2: the channels are not on a common rank scale, and an exact synonym must win outright (D4).

**Table candidates**, scored by the max of:

- the TABLE fragment score
- any COLUMN fragment score on that table
- any BUSINESS_TERM score whose definition mentions the table (token rule below)
- any VERIFIED_QUERY score whose SQL mentions the table

Planner order is fixed. Later steps must not run before earlier ones:

1. Fuse scores.
2. Seed tables from keyword hits, dense hits, and business-term mentions.
3. Pull tables from the top verified-query hits (FR16), before the cap and before join closure.
4. Apply `max-tables`.
5. Join closure.
6. Fill columns on every rendered table, including bridges (D13).
7. Select terms and the verified queries that now fit.
8. Build the catalog index from everything not expanded (D10).

**Cap priority.** Keyword score `1.0` tables and verified-query pulls are included before dense-only tables, and they count toward `max-tables` (default 8). They are not an unbounded extra set. If keyword hits alone exceed the cap, keep them in model declaration order and do not add dense-only tables. If verified pulls plus keyword hits exceed the cap, keep keyword hits, then verified pulls in score order, and drop dense-only tables first.

**Verified-query pull (FR16).** Rank verified queries by fused score. For the top `max-verified-query-pulls` (default 2), extract table names from the SQL by word-boundary match against `model.tableNames()`. Add up to `max-tables-per-verified-query` (default 4) of those tables, highest existing table score first, then YAML order. A query that names more tables than the per-example cap contributes only that cap; it is still rendered, with its SQL, so the model sees the example even if one distant table was left in the catalog index. Queries ranked below the pull cap do not add tables. If they still need a table outside the closed set after closure, they are dropped rather than rendered with a dangling join. SQL that fails the word-boundary scan is indexed and may still be rendered; it pulls nothing. Do not fail the ask on a quirky example.

**Join closure.** Build an undirected adjacency list from `SemanticJoin.to`. Edges are stored on one side today (`products` declares a join to `categories`; the reverse is not a second object). BFS from each selected table up to `join-hops` (default 1). Bridge tables added only by closure are marked `structural`. They count toward `max-bridge-tables` (default 4), not toward `max-tables`.

When more bridges exist than the ceiling, rank them. Do not take an arbitrary leaf:

1. Bridges that connect two already-selected tables.
2. Bridges that contain a dense column hit, or that a pulled verified query named but the cap deferred.
3. Bridges named by a selected business-term definition.
4. Remaining leaves by max column score, then YAML order.

**Columns (D13)**, for every rendered table, value or bridge, until `max-columns-per-table` (default 20):

1. Dense COLUMN hits for that table, highest score first.
2. Every primary key (`SemanticColumn.pk()`).
3. Every column referenced by a rendered join. Parse `SemanticJoin.on` with `\b([A-Za-z_][\w]*)\.([A-Za-z_][\w]*)\b` and keep tokens whose qualifier is a known table. Do not run JSqlParser on `on`; it is not a statement.
4. Remaining non-denied columns in YAML order: described columns, then columns with enums or samples, then the rest.

There is no keys-only render for bridges. A `customers` bridge must still show `city` if `city` fits the cap, which it will on the demo schema. Denied columns are removed in this step even if a stale id named them (D7). Undocumented columns (no description, enum, sample, and not a PK, join key, or dense hit) are the first to lose the cap. They are not omitted by default when the cap has room.

**Business terms.** Keyword hits, then dense hits, until `max-business-terms` (default 6). Also include a term, under the same cap, when its definition mentions a selected table by name. Mention detection is a word-boundary match against `model.tableNames()` and against `{table}.{column}` tokens. It is not an expression evaluator. A definition that mentions no known table name does not pull a table (D17). The coordinator warns once per such term at startup. The demo term `revenue` (`SUM(total_amount)` with no table qualifier) warns. Do not change that YAML in this feature; the warning is the signal to authors.

**Verified queries rendered.** The pulled examples, plus further dense or keyword hits whose SQL references only tables in the closed set, until `max-verified-queries` (default 3). Pulled examples count toward that cap.

**History force-include (FR9).** For each prior-turn SQL string, word-boundary match table names and add those tables with source `STRUCTURAL` and score `1.0`, subject to `max-tables`, with the same priority as a keyword hit. Follow-ups such as "and last month?" do not repeat the table name; the previous SQL is the only signal. This is the contract with roadmap #2, which already injects history into the user prompt. Columns on those tables follow D13, so "break that down by city" can see `city` if `customers` was in the previous SQL.

**Catalog index (D10, FR17).** Every table not expanded is listed after the schema section:

```text
### 4b. OTHER TABLES (names only — columns not shown)
- `employees`: Warehouse and store staff
- `categories`: Product merchandise categories
- … and 28 more tables not listed
```

Cap at `catalog-index-max-tables` (default 40), YAML order. Description is the first line of `SemanticTable.description()`, trimmed to 120 characters. No synonyms, columns, samples, or joins in this section. Denied column names must not appear. `include-catalog-index=false` is the escape hatch for a host that has measured the tokens and does not want the index. Default is `true`.

**Plan hint.** A short markdown list, same shape as today's `buildPlanHints`, built from the final expanded table set and selected terms. It does not repeat the catalog index. This string is the Stage 2 SSE detail and the "Plan Hints" user-prompt block.

### 8.6 Modes and fallback

| Condition | Selection mode | Prompt |
|---|---|---|
| `mode=never` | `FULL` | Current renderer output. |
| `mode=auto` and `tables.size() <= full-render-max-tables` | `FULL` | Current renderer output. No embedder call. |
| `mode=always`, or `auto` above the table threshold, and a published generation exists | `LINKED` | Bounded render. |
| Linking enabled but generation is `INDEXING` or `DEGRADED`, schema above the threshold | `COMPACT` | Name, description, synonyms, PKs, join `on` clauses, plus the catalog index. No samples, no enums, no verified SQL bodies. Keyword hits and verified-query pulls are expanded to the D13 column render for those tables only. |
| Linking enabled, generation not published, schema at or under the threshold | `FULL` | v1 path. |
| Embedder throws or exceeds `embed-timeout` on the ask path | same as not published | Never fail the ask (NFR3). Increment `nabeh.schema.linking` with `result=timeout` or `error`. Set health `DEGRADED`. Do not cache the answer (D16). |
| `mode=always` and no `EmbeddingModel` bean | keyword + `FULL` or `COMPACT` by the same size rule | INFO log once. No failure analyzer (D11). |

`COMPACT` exists so a 200-table catalog does not fall back to the prompt that this design exists to avoid. It is a degraded mode, not a successful link. The Stage 2 summary says `mode=COMPACT degraded=true`. Health is `DEGRADED`. Operators page on that state and on `result=timeout`. A compact answer is executed and returned; it is not stored in `NabehQueryCache` (FR20). The next ask tries the embedder again. There is no circuit that pins the process to `COMPACT` for a cooldown in v2; if timeout rate is high, the alert is the signal to raise `embed-timeout` or fix the embedder. A cooldown can be added without changing the selection rules.

`SchemaPromptSelection.full(model)` is what `render(model, timezone)` builds internally. Byte-for-byte equality with today's renderer is a test obligation for the demo model and for `SchemaPromptRendererTest`'s fixtures, as long as the rendered size is under `max-prompt-chars`.

### 8.7 Renderer contract

```java
public String render(SemanticModel model, @Nullable String timezone) {
    return render(model, SchemaPromptSelection.full(model), timezone);
}

public String render(SemanticModel model, SchemaPromptSelection selection, @Nullable String timezone)
```

Section rules:

| Section | FULL | LINKED | COMPACT |
|---|---|---|---|
| 1. Environment and dialect cheat sheet | always | always | always |
| 2. Language and English-literal rules | always | always | always |
| 3. Safety and limits | always | always | always |
| 4. Tables, columns, joins | all non-denied | expanded selection, D13 columns, including bridges | names, descriptions, synonyms, PKs, join clauses; D13 columns only for keyword hits and verified pulls |
| 4b. Catalog index | omitted (the full schema is already there) | unexpanded names and one-line descriptions (D10) | same index, so a degraded ask can still name a missing table |
| 5. Business glossary | all | selection only | keyword hits only, definitions included (they are the metric contract) |
| 6. Verified queries | all | pulled examples plus closed-set hits, with SQL | omitted |

Linked section 4 uses the same column line format as today, so the model sees enums and samples for every column that fit the cap, on value tables and on bridges.

Joins render only when **both** ends are in the expanded table set. A join to a catalog-index table is not rendered as a join line. The index is enough for the model to name that table; repair or the next selection expands it.

**Budget trim**, applied after render construction, in this drop order, stopping when `length <= max-prompt-chars` (default 16_000):

1. Catalog-index descriptions (keep the names).
2. Catalog-index entries past the first 20, replaced by a remaining count.
3. Column descriptions on columns that are not dense hits, not primary keys, and not join keys.
4. Samples and enums on columns that are not dense hits.
5. Verified-query SQL bodies past the first pulled example (keep the question line).
6. Lowest-score non-structural tables, whole, moved to the catalog index rather than deleted.
7. Structural bridges that were not named by a pulled verified query, also moved to the catalog index.

Never drop, until the floor itself does not fit:

- sections 1–3
- samples and enums on dense-hit columns (this is the Arabic literal evidence)
- primary keys and join keys of a table that remains
- catalog-index names

Samples on dense-hit columns are the last optional drop, and only after the list above. Dropping them sets `trimmed=true` and logs a warning. If the floor itself exceeds the budget, render the floor anyway and log a warning. A safety header that does not fit is a configuration error (`max-prompt-chars` set below ~2_000); the coordinator logs it at startup. Do not truncate mid-rule.

The default budget moved from 12_000 to 16_000 in 0.2 because D13 and the catalog index spend characters on purpose. The size gate is still a 50% reduction against full render on the wide fixture, not a race to the smallest prompt.

When any drop happens, append one line:

```text
Note: schema context was trimmed to fit the prompt budget. Prefer the tables and columns shown above.
```

The Stage 2 event records `trimmed=true`. The system prompt does not include scores, fragment ids, or the fingerprint.

### 8.8 Pipeline integration

Stage 2 becomes:

```java
SchemaLinkResult linked = schemaLinker.link(request);
eventConsumer.accept(StageEvent.completed(Stage.PLAN, linked.summary(), linked.planHint()));
```

`summary()` is a single line: `linked tables=[orders, customers] terms=[revenue] mode=LINKED`. That is what the SSE client already displays as the plan detail. Do not put the system prompt on the event.

Stage 3 uses:

```java
String systemPrompt = promptRenderer.render(semanticModel, linked.selection(), request.timezone());
```

The repair loop currently reuses `systemPrompt`. Change it to a mutable variable. Before each repair call:

1. Collect identifiers from `SqlViolation.offendingToken()` and from the JDBC exception message.
2. Keep identifiers that `SemanticModel.findTable` or any table's `findColumn` recognizes.
3. If the violation code is `TABLE_NOT_ALLOWED`, the identifier is **not** in the model. Do not expand. Append a name-only allow-list (table names, comma-separated, capped at 80 names plus a remaining count) to the **repair user prompt**, not to the cached system prompt. This is the one place a catalog index is cheap enough to be worth it, and only because the model just invented a table.
4. If any identifier is in the model and not in the selection, `selection = planner.expand(selection, identifiers)` and re-render `systemPrompt`.
5. Cap expansions at one extra render per repair attempt. Do not loop expansion inside a single attempt.

JDBC `SQLState` `42*` already routes into the repair loop. Column-not-found messages are the main expansion trigger. Matching is case-insensitive against semantic names, not a second embedding call. Repair stays inside `max-repair-attempts`.

Cache lookup stays **before** linking. A cache hit must not pay an embedding. Cache storage stays keyed as it is today (`CacheIdentity` fingerprint + model id + question). Linked and full renders of the same question are the same cache entry; the fingerprint already changes when the schema changes.

Do not call `NabehQueryCache.put` when the selection mode is `COMPACT` or the link result is `timeout` or `error` (FR20, D16). A full-render path (`auto` under the table threshold, or `mode=never`) is not degraded and is cached as today. The skip is inside `DefaultNabehService` after Stage 2, next to the existing post-pipeline store. Do not add a new cache key dimension.

`GET /api/schema` and `SanitizedTableDto` are unchanged (NG6).

### 8.9 Configuration

Prefix `nabeh.schema-linking`. Configuration class `SchemaLinking` in the `properties` package.

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.schema-linking.enabled` | `true` | Boolean | Master switch. When no `EmbeddingModel` bean exists, the keyword/full path is used regardless. |
| `nabeh.schema-linking.mode` | `auto` | enum `auto` \| `always` \| `never` | `auto` links only when the schema exceeds `full-render-max-tables`. |
| `nabeh.schema-linking.top-k` | `24` | Integer | Dense hits before fusion. Not the number of tables. |
| `nabeh.schema-linking.similarity-threshold` | `0.0` | Double | Passed to `SearchRequest`. Default accepts the whole top-K (D6). |
| `nabeh.schema-linking.max-tables` | `8` | Integer | Value tables, excluding structural bridges. |
| `nabeh.schema-linking.max-bridge-tables` | `4` | Integer | Join-closure tables. |
| `nabeh.schema-linking.max-columns-per-table` | `20` | Integer | Includes PKs and join keys. |
| `nabeh.schema-linking.max-business-terms` | `6` | Integer | |
| `nabeh.schema-linking.max-verified-queries` | `3` | Integer | Rendered examples, including ones that pulled tables. |
| `nabeh.schema-linking.max-verified-query-pulls` | `2` | Integer | How many top examples may force-include tables (FR16). |
| `nabeh.schema-linking.max-tables-per-verified-query` | `4` | Integer | Table pull cap per example. |
| `nabeh.schema-linking.join-hops` | `1` | Integer | `0` disables closure. Hard max `2` enforced in the setter. |
| `nabeh.schema-linking.full-render-max-tables` | `12` | Integer | `auto` threshold. The demo (7 tables) stays on full render. |
| `nabeh.schema-linking.max-prompt-chars` | `16000` | Integer | Trim budget. Floor is sections 1–3, dense-hit samples, PKs, join keys, and catalog-index names. |
| `nabeh.schema-linking.index-samples` | `true` | Boolean | Include `samples` in column embedding text. Leave on for bilingual literal alignment. |
| `nabeh.schema-linking.include-catalog-index` | `true` | Boolean | Append unexpanded table names and one-line descriptions (D10). |
| `nabeh.schema-linking.catalog-index-max-tables` | `40` | Integer | Index entries before the "and N more" line. |
| `nabeh.schema-linking.embed-timeout` | `2s` | Duration | Ask-path embed timeout. Independent of `nabeh.ai.request-timeout`. Expiry is degraded (D16), not a normal answer. |
| `nabeh.schema-linking.embed-batch-size` | `32` | Integer | Startup `embed(List)` batch. |
| `nabeh.schema-linking.index-on-startup` | `true` | Boolean | When false, the coordinator stays `INDEXING` until `rebuild()` is called. |
| `nabeh.schema-linking.cache-file` | *(none)* | String | Optional `SimpleVectorStore` save/load path. Ignored for a host-supplied store. |

Invalid combinations fail fast in the properties binder or in the coordinator, not on the first ask:

- `top-k < 1`, negative caps, `max-verified-query-pulls < 1`, `join-hops` outside `0..2`, `similarity-threshold` outside `0.0..1.0`, `catalog-index-max-tables < 1` → `IllegalArgumentException` at startup with the property name in the message.
- `mode=never` does not create the vector store bean and does not call the embedder.

### 8.10 Auto-configuration

```java
@Bean(name = "nabehSchemaVectorStore")
@ConditionalOnMissingBean(name = "nabehSchemaVectorStore")
@ConditionalOnProperty(prefix = "nabeh.schema-linking", name = "enabled", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.schema-linking", name = "mode", havingValue = "never", matchIfMissing = false)
@ConditionalOnBean(EmbeddingModel.class)
VectorStore nabehSchemaVectorStore(EmbeddingModel embeddingModel) {
    return SimpleVectorStore.builder(embeddingModel).build();
}
```

The `mode=never` condition is expressed as `havingValue` not equal to `never`, or by a dedicated `@Conditional`. Do not use `@ConditionalOnBean(VectorStore.class)` — that would pick up the host's RAG store (D3).

```java
@Bean
@ConditionalOnMissingBean(SchemaLinker.class)
SchemaLinker nabehSchemaLinker(...)
```

- `EmbeddingModel` present, linking enabled, mode not `never` → `VectorSchemaLinker`.
- Otherwise → `KeywordSchemaLinker`.

Both beans are `@ConditionalOnMissingBean(SchemaLinker.class)`, so a host override wins (FR15). Register the linker even when the datasource condition that gates `SchemaPromptRenderer` is met; do not register it in tests that do not load Nabeh auto-config. Follow the existing `@ConditionalOnBean(name = "nabehDataSource")` pattern used by `nabehSchemaPromptRenderer`.

`DefaultNabehService` gains a constructor overload that accepts `@Nullable SchemaLinker`. Existing constructors delegate with `null`. Null means `KeywordSchemaLinker` in `mode=never` behavior (full render). Auto-config passes the real bean. This keeps `DefaultNabehServiceTest` compiling.

Add `spring-ai-vector-store` to `nabeh-spring-boot-starter/pom.xml`. Scope is compile, not optional: `VectorSchemaLinker` references `VectorStore` in its signature. The jar is small and starts no server.

### 8.11 Extension points

Add these rows to the bean-override table in `docs/configuration.md` when the feature is implemented:

| Component | Default | Replacement |
|---|---|---|
| `SchemaLinker` | `VectorSchemaLinker` or `KeywordSchemaLinker` | Declare a `SchemaLinker` bean |
| `nabehSchemaVectorStore` | `SimpleVectorStore` (single-node only, D15) | Declare a `VectorStore` bean with this name (PgVector, Qdrant, …). Required for more than one replica. |
| `SchemaPromptRenderer` | existing | Still overridable. A replacement must honor `SchemaPromptSelection` or linking has no effect. |

A host store must support `SearchRequest` filter expressions on the metadata keys in §8.3, and `delete(Filter.Expression)`. Stores that ignore filters are not safe to share across catalogs. The coordinator logs the store class at INFO, with the sentence `in-memory schema store is not shared across replicas` when the bean is a `SimpleVectorStore`. It does not probe filter support at startup (that would require a write). Document the requirement next to the property.

Startup also scans synonyms, terms, and descriptions for Arabic script (`\u0600-\u06FF`). If any match and linking can activate (`enabled=true`, mode not `never`), log one WARN: schema linking accuracy requires a multilingual `EmbeddingModel`; keyword matching cannot align Arabic questions to English sample values (D14, FR18). Do not fail startup. Do not try to detect the model from its class name; the warning is the operator contract, and §11.4 is the proof.

### 8.12 Worked example

Question: `ما هو إجمالي الإيرادات في مدينة القاهرة؟`

Demo schema is 7 tables, so `auto` does not link. The example assumes `mode=always` or a wide schema that still contains these objects.

| Signal | Hit |
|---|---|
| Keyword | Business term `revenue` via synonym `إيرادات` (score 1.0). Today's definition is `SUM(total_amount)` with no table qualifier, so the term does **not** pull `orders` (D17). Startup has already warned on that term. |
| Dense | Requires a multilingual model (D14). `customers.city` via samples `Cairo`. Table `orders` via description and synonym `مبيعات`. An English-only embedder misses `القاهرة` → `Cairo`. Hybrid keyword search does not repair that miss. |
| Verified pull | If a verified question about revenue in a city scores in the top 2, its SQL pulls `orders` and `customers` even when the definition did not (FR16). This is why the pull exists. |
| Columns | Whichever of `orders` and `customers` is shown gets documented columns up to the cap, not only the column that scored. `city` is rendered even when `customers` arrived as a bridge (D13). |
| Closure | `orders` joins to `customers`, `order_items`, `stores`. One hop may include them as bridges. They render with documented columns, not keys only. Ranking prefers a bridge that holds a dense hit (`customers` if `city` scored) over an unscored leaf. |
| Catalog index | `employees`, `categories`, `products` appear as name plus one-line description if they were not expanded. Their columns do not. |
| Denied | `customers.password_hash` is absent from every document, from the expanded table, and from the catalog index. |

Plan hint:

```text
- Relevant table: `orders` (...)
- Relevant table: `customers` (...)
- Applicable business term: **revenue**: Gross sales value ...
```

This example is also the shape of the wide-schema fixture's planted question: a synonym hit plus a sample-value hit. An unrelated table's columns must be absent. Its name may appear in the catalog index. The fixture does not prove that a real embedder aligns `القاهرة` with `Cairo`. That is the §11.4 eval.

## 9. Security and privacy

Linking sits in front of the model. The guard sits behind it. Both stay.

| Threat | Control |
|---|---|
| Denied column leaked into the prompt | Factory omits it. TABLE column lists omit it. Planner drops it. Renderer skips `isColumnDenied` again. Test asserts the name is absent from every `Document` text and from the linked prompt. |
| Retrieved subset treated as authorization | Guard allow-list is the full model (D1). Omitting a table from the prompt does not forbid it. Including a table does not permit a table that is not in the model. |
| Prompt injection via the question influencing the index | The question is a search query only. Index writes happen at startup from `SemanticModel`, never from ask traffic. |
| Prompt injection via semantic descriptions | Descriptions are owner-authored, same trust level as today's prompt. No change. |
| Hostile vector store document (shared external store) | Unknown ids dropped. Known ids re-resolved through `SemanticModel`. Document text is not rendered (D7). Filter requires namespace + catalog + fingerprint. |
| Catalog filter injection | Catalog values containing `'` are rejected at index time. |
| User question in logs | Not logged at INFO on the link path. DEBUG logs ids and scores only. |
| Cross-tenant leakage | v2 index is per process and per catalog, not per caller. `CallerScope` does not select documents. Do not put caller data into documents. Roadmap #7 must add a visibility filter before role-denied columns can differ per ask; until then, denied means denied for everyone, which matches v1. |
| Repair allow-list dump | Name-only, only on `TABLE_NOT_ALLOWED`, capped. No column names of unselected tables, so a repair cannot be used to enumerate denied columns. Denied names are already absent from `tableNames()` and from column lists. |

`password_hash` on `customers` in the demo YAML is the regression fixture.

## 10. Observability

### 10.1 Metrics

Register only when a `MeterRegistry` is present, same as `nabeh.asks`.

| Metric | Type | Tags | Meaning |
|---|---|---|---|
| `nabeh.schema.linking` | counter | `mode` (`full`, `linked`, `compact`), `result` (`ok`, `fallback`, `timeout`, `error`) | One per ask that reached Stage 2. |
| `nabeh.schema.linking.tables` | distribution summary | `mode` | Tables in the selection. |
| `nabeh.schema.linking.prompt.chars` | distribution summary | `mode` | System prompt length. |
| `nabeh.schema.linking.embed` | timer | `phase` (`query`, `index`) | Embedder time. |
| `nabeh.schema.linking.index.documents` | gauge | | Published fragment count. `0` when not published. |
| `nabeh.schema.linking.repairs.expanded` | counter | | Repair attempts that widened the selection. |
| `nabeh.schema.linking.recall.tables` | gauge, last value, or distribution | `mode` | Fraction of tables referenced by the executed SQL that were in the expanded selection. `1.0` when the SQL uses no tables. |
| `nabeh.schema.linking.recall.columns` | gauge, last value, or distribution | `mode` | Same fraction for columns, ignoring denied columns (they cannot be a fair miss). |
| `nabeh.schema.linking.miss` | counter | `kind` (`table`, `column`) | Incremented when executed SQL references an identifier that was not in the expanded selection. A table that appeared only in the catalog index is a table miss. This is the tuning signal for `max-tables` and the embedder. |

Compute the sets in `DefaultNabehService` after a successful execute, from the sanitized SQL, by word-boundary match against `model.tableNames()` and each rendered table's column names. Do not fail the ask if the scan finds nothing. Stage 2 duration is already recorded in `stageTimings` under `Stage.PLAN`. Do not add a second stage.

Page on `nabeh.schema.linking` with `result=timeout` or `result=error`, on health `schemaLinking=DEGRADED`, and on a sustained `nabeh.schema.linking.miss` rate. A miss is not a page by itself; it is how operators decide the embedder or the caps are wrong.

### 10.2 Health

`NabehHealthIndicator` gains a detail, not a new indicator, so `/actuator/health/nabeh` stays the single check:

| `schemaLinking` | When |
|---|---|
| `DISABLED` | `enabled=false` or `mode=never` or no `EmbeddingModel` |
| `INDEXING` | Enabled, publish not finished, failure ratio not tripped |
| `UP` | Generation published |
| `DEGRADED` | Index failure ratio > 20%, or the last ask-path embed failed or timed out |

`INDEXING` and `DEGRADED` do not flip the aggregate health to `DOWN`. The database check remains the only hard dependency. Details include `indexedDocuments`, `fingerprint` (first 12 hex chars), `embeddingDimensions`, and `storeScope` (`local` for `SimpleVectorStore`, `shared` otherwise). `storeScope=local` is not `DEGRADED`. It is a deployment fact operators must not ignore once they run a second replica (D15).

### 10.3 Logs

- INFO once at startup: mode, store class, `storeScope`, fragment count, or "no EmbeddingModel; schema linking inactive".
- WARN once when Arabic script is present and linking can activate (FR18), and once per business term whose definition names no known table (D17).
- WARN on degraded index, embed timeout, and budget floor overflow.
- DEBUG for selected tables and scores. Do not log the question.

## 11. Testing

### 11.1 Core unit tests

| Test | Asserts |
|---|---|
| `SchemaFragmentFactoryTest` | Denied column absent from all texts and from the TABLE `columns:` line. Stable ids for a fixed model. Samples omitted when the option is off. Verified embedding text has no SQL keywords from the example body. |
| `SchemaSelectionPlannerTest` | Keyword score beats a higher-ranked unrelated dense hit when caps bind. Join closure is undirected. Bridge ranking prefers a dense-hit leaf over an unscored leaf. A bridge table's documented columns, including a non-key filter column, are in the selection. The top verified query pulls a table the question did not name, and a third example does not. History SQL force-includes a table. Repair `expand` adds a known column's table. `TABLE_NOT_ALLOWED` token is not added. Denied id in the dense hit list is dropped. Catalog index contains an unselected table name and not its denied column. |
| `SchemaPromptRendererTest` (existing) | Still passes with no signature change at the call sites. |
| New renderer tests | `render(model, timezone)` equals `render(model, SchemaPromptSelection.full(model), timezone)`. Linked render contains sections 1–3, lists an unselected table only in the catalog index, includes a non-key column on a bridge, omits a join whose other end is unexpanded, omits `password_hash`. Budget trim drops catalog descriptions and non-hit samples before dense-hit samples. |
| `KeywordSchemaLinkerTest` | Matches today's `buildPlanHints` strings on the retail fixtures (table synonym, Arabic synonym, no match). |

Planner tests use hand-built `ScoredFragment` lists. They do not boot Spring and do not call an embedder.

### 11.2 Starter tests

| Test | Asserts |
|---|---|
| `NabehAutoConfigurationTest` condition matrix | No `EmbeddingModel` → `KeywordSchemaLinker`, no `nabehSchemaVectorStore`. `EmbeddingModel` + default properties → `VectorSchemaLinker` and a store bean named `nabehSchemaVectorStore` only. `mode=never` → no store. A user `SchemaLinker` bean wins. A user `VectorStore` bean with a different name is **not** used as the schema store. |
| `VectorSchemaLinkerTest` | Mock `EmbeddingModel` and `VectorStore`. Search request carries `topK`, threshold, and the fingerprint filter. Unknown ids ignored. Embedder exception returns a non-linked fallback and does not throw. |
| `SchemaIndexCoordinatorTest` | Publish flips the generation only after `add`. A 21% embed failure does not publish. Deterministic ids. Catalog with `'` fails before any embed call. |
| `DefaultNabehServiceTest` | Existing tests pass with the delegating constructor. One new test: a linker that selects a single table still leaves other table names only in the catalog index, and `SqlGuard` still receives the full model (SQL naming an unexpanded but legal table must **pass** the guard). A second test: link result `timeout` does not call `NabehQueryCache.put`. |

### 11.3 Wide-schema fixture

A synthetic `SemanticModel` in starter tests, not in the demo app: 40 tables, 10 columns each, one planted table `invoices` with a synonym and a city sample, one denied column `invoices.card_number`, and 39 distractors. `EmbeddingModel` mock returns a fixed vector for the planted fragment text and an orthogonal vector otherwise. Assert:

- linked prompt contains `invoices` and that table's documented non-denied columns, up to the cap, not only the planted column
- a named distractor's columns and samples are absent
- that distractor's name may appear under the catalog-index heading
- linked prompt does not contain `card_number`
- character count ≤ 50% of `render(model, timezone)` on the same model

This is the NFR6 plumbing gate. It does not call Ollama, and it does not prove retrieval quality.

### 11.4 Eval

The existing 15-question golden eval (10 EN, 5 AR) runs with default `auto` against the demo schema. Expected: full render, no accuracy delta.

A second profile, `evals-wide`, runs the wide schema against the **same multilingual `EmbeddingModel` production will use**. It is not a CI merge blocker. It is the production sign-off for accuracy. Record, per question, SQL correctness and `nabeh.schema.linking.recall.tables` / `.columns`. Do not sign off on the mock-vector fixture. An English-only embedder failing the Arabic questions is a failed sign-off, not a reason to lower the metric.

### 11.5 What is explicitly not a test obligation

- Cosine quality of a particular Ollama model **in CI**. Production sign-off is §11.4, on the model that will serve traffic.
- Filter pushdown of every third-party `VectorStore`. The host store is an extension point with a documented requirement (§8.11).

## 12. Compatibility and rollout

1. Ship the renderer overload and the planner with linking **disabled in effect** for the demo (`auto` + 7 tables). Merge only when existing renderer and service tests pass unchanged.
2. Ship the starter behind `nabeh.schema-linking.enabled=true` and `mode=auto`. Operators of wide schemas set `mode=always` or cross the table threshold naturally.
3. Escape hatches, in order: `mode=never`, then `enabled=false`. Both are runtime properties. No schema YAML migration. No semantic-layer version bump (`nabeh-semantic-layer-version` stays 1).
4. `docs/architecture.md` Stage 2 and Stage 3 paragraphs, `docs/configuration.md` property table, and the bean-override table are updated in the same change. This design doc stays the decision record; those docs stay the operator contract.
5. No REST or SSE contract change. Stage 2 detail string grows a mode token. Clients that display the detail as text keep working.

Rollback is `nabeh.schema-linking.mode=never`. No data migration. A `cache-file` left on disk is ignored when mode is `never`.

Production checklist, before linking is turned on for a bilingual wide schema:

1. `EmbeddingModel` embeds Arabic and English in one space (D14). Confirm with §11.4, not with the mock fixture.
2. More than one replica means a shared `nabehSchemaVectorStore` (D15). `storeScope=local` is a single node.
3. Business-term definitions qualify `table.column` (D17). The startup WARN lists the ones that do not.
4. Alert on health `schemaLinking=DEGRADED` and on `nabeh.schema.linking` `result=timeout`. Those asks are returned and not cached.

## 13. Implementation plan

Estimates are engineering time, not commitments. Each milestone is mergeable.

| Milestone | Work | Exit criteria | Estimate |
|---|---|---|---|
| M1 | Core fragments, planner, renderer overload, `KeywordSchemaLinker`. Move `buildPlanHints` logic. | Core tests in §11.1 green. Full-render bytes unchanged. | 1–1.5 d |
| M2 | Starter store bean, coordinator, `VectorSchemaLinker`, properties, pom dependency. | Condition matrix in §11.2 green. | 1–1.5 d |
| M3 | Wire `DefaultNabehService`: Stage 2, repair expansion, history force-include. Delegating constructors. | Service tests green, including "omitted from prompt, still allowed by guard". | 1 d |
| M4 | Metrics including linking recall and miss, health detail, startup WARN for Arabic synonyms and unqualified terms, wide-schema fixture. | NFR6 assertion green. Health detail covered by `NabehHealthIndicatorTest`. Cache skip on timeout covered. | 1 d |
| M5 | Operator docs (`architecture.md`, `configuration.md`). README roadmap line points at this design. | Docs list every property in §8.9. | 0.5 d |

Suggested PR split: M1 alone, then M2–M4, then M5 with the last PR. Do not put Spring types in the M1 PR.

### 13.1 File map

| Path | Change |
|---|---|
| `nabeh-core/.../semantic/linking/SchemaFragment.java` | new |
| `nabeh-core/.../semantic/linking/SchemaFragmentFactory.java` | new |
| `nabeh-core/.../semantic/linking/SchemaPromptSelection.java` | new |
| `nabeh-core/.../semantic/linking/SchemaSelectionPlanner.java` | new |
| `nabeh-core/.../semantic/linking/SchemaLinker.java` | new |
| `nabeh-core/.../semantic/linking/KeywordSchemaLinker.java` | new |
| `nabeh-core/.../semantic/linking/SchemaLinkResult.java` | new |
| `nabeh-core/.../semantic/SchemaPromptRenderer.java` | overload |
| `nabeh-spring-boot-starter/.../linking/SchemaIndexCoordinator.java` | new |
| `nabeh-spring-boot-starter/.../linking/VectorSchemaLinker.java` | new |
| `nabeh-spring-boot-starter/.../linking/SpringAiSchemaEmbedder.java` | new |
| `nabeh-spring-boot-starter/.../properties/SchemaLinking.java` | properties class |
| `nabeh-spring-boot-starter/.../autoconfigure/NabehAutoConfiguration.java` | beans |
| `nabeh-spring-boot-starter/.../pipeline/DefaultNabehService.java` | Stage 2 and repair |
| `nabeh-spring-boot-starter/.../actuator/NabehHealthIndicator.java` | detail |
| `nabeh-spring-boot-starter/pom.xml` | `spring-ai-vector-store` |
| `docs/architecture.md`, `docs/configuration.md` | operator contract |

Package name `linking` under `core.semantic` keeps the Spring-free boundary visible in the tree. Starter package `io.github.nabehhq.nabeh.linking` matches `cache` and `pipeline`.

## 14. Risks

| Risk | Likelihood | Mitigation |
|---|---|---|
| Embedding model mis-ranks Arabic questions and drops the right table | High on English-only or small local models | D14: do not treat this as mitigated by keyword search. Production sign-off is §11.4 on a multilingual model. Repair expansion and the catalog index recover only misses the model can name. `mode=never` remains the escape hatch. |
| Unqualified business-term definitions hide the fact table | High on the current demo YAML | D17 startup WARN. Authors write `SUM(orders.total_amount)`. Verified-query pull is the backup when an example exists. The linker does not guess the table from a bare column name. |
| Join closure pulls in too many tables on a densely joined ERP schema | Medium | `join-hops` default 1, hard max 2, `max-bridge-tables`, score-ordered. Bridges now carry documented columns, so the cap matters more than it did in 0.1. Lower `max-bridge-tables` before hiding columns. |
| `SimpleVectorStore` rebuilt on every restart against a paid embedding API | Medium | Optional `cache-file` keyed by fingerprint + model id. Default off so a stale file cannot silently win. |
| Two replicas serve different indexes | High if the default store is left in place | D15. Health detail `storeScope=local`. Multi-instance production supplies a shared `nabehSchemaVectorStore`. |
| Host injects an unqualified `VectorStore` and expects Nabeh to use it | Medium | Named bean only (D3). Documented in the override table. Test locks this. |
| Repair loop and linking disagree (prompt lacks a table the guard then rejects as unknown) | Low | `TABLE_NOT_ALLOWED` means it is not in the model. Expansion handles in-model misses. These are different codes and must stay different. |
| Prompt byte-level drift in `auto` mode on the demo | Low | Threshold 12 > 7 tables. Pinned equality test. No embedder call on that path. |
| Filter expressions unsupported on a host store, so searches return another catalog's fragments | Low, high impact | Id catalog is per process. Unknown ids dropped. Fingerprint is process-local. A foreign document with a colliding id still has to match a local fragment id to render, and render re-checks the model. |
| Startup embed of a 10k-column model delays usefulness | Medium | Async publish. Asks use `COMPACT` until `UP`, are not cached (D16), and raise `DEGRADED`. Operators point `nabehSchemaVectorStore` at a persistent store and set `cache-file` only for the default store. |

## 15. Acceptance criteria

v2 is done when all of the following hold:

1. A 40-table fixture ask renders a system prompt at least 50% smaller than full render, containing the planted table's documented columns, not containing a distractor's columns, and not containing the planted denied column. The distractor's name may appear in the catalog index.
2. The retail demo under default properties does not call `EmbeddingModel` during Stage 2, and the system prompt equals the v1 render.
3. With linking forced on, a SQL string that references a legal table present only in the catalog index is accepted by `SqlGuard`. A SQL string that references a denied column is still rejected, and that column name is absent from the prompt and from the index.
4. Stopping the embedder (mock that throws, or timeout) produces a successful ask via fallback, a `timeout` or `error` metric, health `DEGRADED`, no exception of a new type, and no `NabehQueryCache.put`.
5. No new Spring import exists under `nabeh-core`.
6. `nabehSchemaVectorStore` is the only schema store consulted, proven by the auto-config test with a decoy `VectorStore` bean.
7. Operator docs describe every property in §8.9, the extension points in §8.11, the multilingual-embedder requirement, and `storeScope=local` as single-node only.
8. A bridge table's non-key documented column is in the linked prompt. A top verified query pulls a table the question did not name. An unselected table's name is in the catalog index.
9. Executed SQL that uses a table absent from the expanded selection increments `nabeh.schema.linking.miss`.
10. Accuracy sign-off, separate from the merge gate, is §11.4 on the production multilingual embedder. The mock fixture is not that sign-off.

## 16. Open points

These are deliberately unresolved. They are not blockers for M1.

| # | Point | Default if nobody decides | Revisit when |
|---|---|---|---|
| Q1 | Should `cache-file` default to a temp path for the demo? | No. Demo does not link in `auto` mode, so there is nothing to cache. | A wide-schema demo profile is added. |
| Q2 | Cross-encoder rerank of the top-K before caps. | Out of scope. | §11.4 shows systematic near-miss tables inside the top-K but outside `max-tables`, visible as `nabeh.schema.linking.miss`. |
| Q3 | Per-role visibility (roadmap #7). | Index all non-denied columns. Add `SchemaVisibility` as a planner input later; do not add role metadata now. | Role ACLs are designed. The planner's "drop if the model says denied" hook is the extension point. |
| Q4 | Second retrieval pass when the first linked prompt's repair still cannot see the right table. | One expansion per repair attempt, lexical, not a second embed. The catalog index is what makes the model able to name the missing table. | `nabeh.schema.linking.miss` stays high after the catalog index is on. |

## 17. Traceability

| Roadmap / request line | Where it is satisfied |
|---|---|
| Index table and column descriptions into a vector store | §8.1–§8.3, FR1 |
| Index business terms | §8.2 `BUSINESS_TERM`, user request beyond the one-line roadmap |
| Via Spring AI `EmbeddingModel` | §4.3, §8.10, `SpringAiSchemaEmbedder` |
| Retrieve top-K fragments | FR3, `top-k` default 24, D6 |
| Into `SchemaPromptRenderer` | §8.7 overload; Stage 3 call in §8.8 |
| Cheaper prompts, wide-schema support | G1, NFR6. Savings come from not expanding irrelevant tables. Shown tables keep their documented columns (D13). |
| v1 keyword matching remains | D4, `KeywordSchemaLinker`, extracted from `buildPlanHints`. It does not align Arabic literals to English samples (D14). |
| Accurate results on a wide bilingual schema | D8, D10, D13, D14, D16, FR19, §11.4. Not claimed by the mock fixture. |

## 18. References

- [`_plans/nabeh-text2sql-starter-plan.md`](../_plans/nabeh-text2sql-starter-plan.md) §5 Stage 2 and §13 item 1
- [`docs/architecture.md`](../docs/architecture.md) pipeline stages
- [`docs/security.md`](../docs/security.md) §E `denyColumns` — prompt omission is already a control; this design extends it to the index
- `SchemaPromptRenderer`, `DefaultNabehService.buildPlanHints`, `SpringAiQuestionEmbedder`, `CacheIdentity`
- Spring AI 2.0.1: `EmbeddingModel`, `VectorStore`, `SearchRequest`, `SimpleVectorStore`, `Document`
