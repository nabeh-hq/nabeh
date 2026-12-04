# Shared SQL cache

| | |
|---|---|
| **Status** | Implemented. |
| **Version** | 0.1 |
| **Date** | 2026-10-24 |
| **Roadmap** | Compose may point conversation memory and the schema index at Redis now. The SQL cache stays in-process until this design is implemented. |
| **Audience** | Implementers of `nabeh-spring-boot-starter` |
| **Supersedes** | Q1 in [`persistent-memory-and-vector-store.md`](persistent-memory-and-vector-store.md). That note assumed a cached `QueryResult` with rows. The cache now stores [`CachedSql`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/cache/CachedSql.java) only. |
| **Does not supersede** | `NabehQueryCache`, `QueryCacheKey`, the degraded/healthy tier, `useCache`, thumbs-down eviction, or the read-only `nabehDataSource` |

### Revision

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-10-24 | Initial proposal. Redis strings for L1. A separate RediSearch index `nabeh-cache` for L2. No shared-hit claim before this ships. |
| 0.2 | 2026-10-24 | `nabeh.cache.store=jdbc` persists the same SQL cache in PostgreSQL: an exact table for L1 and a separate pgvector table for L2. |

## 1. Summary

L1 exact lookup and L2 semantic lookup both live in `SemanticNabehQueryCache`, which is a map inside one JVM. A second replica misses, calls the model, and stores its own copy. Restarting the process drops every entry. `nabeh.cache.expire-after` and `nabeh.cache.max-size` apply only inside that process.

Compose can already use Redis for conversation memory (`nabeh:memory:`) and for the schema index (RediSearch index `nabeh-schema`, prefix `nabeh:schema:`). That does not make cache hits shared. Docs, compose comments, and health text must keep saying the SQL cache is per process until this design is implemented.

This design adds two shared stores on the connections the persistence design already resolves. `jdbc` means PostgreSQL pgvector, the same rule as `nabeh.schema-linking.store=jdbc`.

- **`store=redis`**. L1 is a Redis string. The key is the existing SHA-256 from `QueryCacheKey`. The value is JSON for `CachedSql`. TTL is `nabeh.cache.expire-after`. L2 is a second RediSearch index named `nabeh-cache`, prefix `nabeh:cache:`. It is not `nabeh-schema`.
- **`store=jdbc`**. L1 is a row in `nabeh_sql_cache_entry` on the writable datasource. L2 is a `PgVectorStore` table `nabeh_sql_cache`. It is not `nabeh_schema_index`.

A semantic hit still returns SQL only. The ask path re-executes that SQL, as it does today.

Default remains `nabeh.cache.store=memory`. Two replicas share hits only when both use the same `store=redis` or the same `store=jdbc`.

## 2. Problem

### 2.1 What is process-local today

| State | Type | What a second replica does |
|---|---|---|
| L1 exact SQL | Hash map inside `SemanticNabehQueryCache` or `InMemoryNabehQueryCache` | Miss. Another model call. |
| L2 semantic SQL | Same map, cosine computed in the JVM | Miss. The other pod's vectors are invisible. |
| Thumbs-down eviction | `invalidate` / `invalidateMatching` on that map | Drops the SQL on the pod that handled the feedback. The other pod keeps serving it. |

The pipeline already isolates entries. `QueryCacheKey` folds catalog, dialect, timezone, fast mode, caller partition, degraded/healthy tier, semantic fingerprint, and model id into the key and into the L2 partition string. A shared store must keep that string opaque. It must not re-derive the caller.

A hit does not return rows. `DefaultNabehService.replayCachedSql` validates the cached statement and runs it on `nabehDataSource`. Sharing the cache shares SQL, not a snapshot of the table.

### 2.2 Why this is not the schema index

`nabeh-schema` holds table, column, term, and verified-query fragments. Linking filters on `nabeh_namespace`, `nabeh_catalog`, and `nabeh_fingerprint`. Putting questions into that index would let a cache document satisfy a schema search, and a schema delete-by-fingerprint would wipe the cache.

L2 therefore gets its own index. On Redis that is the name `nabeh-cache` and the prefix `nabeh:cache:`. On PostgreSQL that is the table `nabeh_sql_cache`. The schema index stays `nabeh-schema` / `nabeh:schema:` / `nabeh_schema_index`.

### 2.3 Why Compose Redis is not a shared cache

A Compose file may add Redis Stack so `nabeh.memory.store=redis` and `nabeh.schema-linking.store=redis` have a server. `nabeh.cache.store` stays `memory` in that file. Publishing that Compose file does not authorize a sentence such as "replicas share cache hits."

### 2.4 What this design does not try to fix

- Persisting feedback (`NabehFeedbackRepository`).
- Caching rows or the natural-language answer.
- A global LRU across replicas. TTL is the shared cap (§5 D6).
- Encrypting SQL in application code. Disk encryption and the Redis ACL are the controls.

## 3. Goals and non-goals

### 3.1 Goals

| ID | Goal |
|---|---|
| G1 | `nabeh.cache.store=memory` (default) keeps `SemanticNabehQueryCache`. No new host dependency. |
| G2 | `nabeh.cache.store=redis` and `nabeh.cache.store=jdbc` implement `get`, `put`, `invalidate`, `invalidateMatching`, and `invalidateAll` on the existing `NabehQueryCache` port. |
| G3 | L1 is a Redis string, or a row in `nabeh_sql_cache_entry`, keyed by the current SHA-256 and holding a JSON `CachedSql`. |
| G4 | L2 is RediSearch index `nabeh-cache` or pgvector table `nabeh_sql_cache`. Neither writes into the schema index. |
| G5 | A semantic hit is confined to the same partition string the in-memory cache uses today. |
| G6 | A store error becomes a cache miss or a skipped write. The ask still runs. |
| G7 | A host `NabehQueryCache` bean still wins when `store` is left at `memory`. `store=redis` or `store=jdbc` together with a host bean of that type fails startup. |
| G8 | `nabeh-core` and `nabeh-api` gain no JDBC, Redis, or Spring AI vector-store types. |

### 3.2 Non-goals

| ID | Non-goal |
|---|---|
| NG1 | Claiming shared hits in README, Compose, or health while `store=memory`. |
| NG2 | A cache table on `nabehDataSource`, or any vector type other than pgvector for `store=jdbc`. MariaDB and Oracle `VECTOR` stay host beans. |
| NG3 | Storing `rows`, `answer`, or `stageTimings`. |
| NG4 | Changing `QueryCacheKey`, `useCache`, or the degraded tier. |
| NG5 | Cross-region active-active. Last writer for a given SHA-256 key wins. |
| NG6 | Scanning the keyspace with `KEYS`. |

## 4. Context

```mermaid
graph LR
    subgraph ask [Ask path]
        SVC[DefaultNabehService]
        CACHE[NabehQueryCache]
    end
    subgraph memoryStore [store=memory]
        JVM[SemanticNabehQueryCache]
    end
    subgraph redisStore [store=redis]
        L1[("Redis strings nabeh:cache:l1:")]
        L2[("Index nabeh-cache")]
    end
    subgraph jdbcStore [store=jdbc]
        T1[("Table nabeh_sql_cache_entry")]
        T2[("pgvector nabeh_sql_cache")]
    end
    SCHEMA[("Schema index nabeh-schema or nabeh_schema_index")]
    WR[(writable persistence DataSource)]
    SVC --> CACHE
    CACHE --> JVM
    CACHE --> L1
    CACHE --> L2
    CACHE --> T1
    CACHE --> T2
    T1 --> WR
    T2 --> WR
    SVC --> RO[(nabehDataSource)]
```

The schema index is not on the cache path. A cache hit still executes SQL on the read-only pool. `store=jdbc` writes only through the writable datasource from the persistence design.

## 5. Decisions

| # | Decision | Why | Rejected |
|---|---|---|---|
| D1 | Keep `NabehQueryCache`. Redis and pgvector are two implementations in the starter. | The pipeline, eviction, and tests already use this port. G8 keeps provider types out of core. | A second cache port beside the in-memory one. |
| D2 | Default `nabeh.cache.store=memory`. | The demo and unit tests stay offline. Compose Redis for memory and vectors does not flip this default. | Defaulting the cache to Redis because a Redis service exists. |
| D3 | Reuse the Redis connection and the writable datasource from [`persistent-memory-and-vector-store.md`](persistent-memory-and-vector-store.md) §7.1 and §7.2. | One Redis server for `nabeh:memory:`, `nabeh:schema:`, and `nabeh:cache:`. One writable pool for conversations, the schema index, and the SQL cache. | A second host or URL under `nabeh.cache.redis.*` or `nabeh.cache.jdbc.url`. `nabehDataSource`. |
| D4 | L1 value is JSON `{sql, explanation, language, warnings}` via `StringRedisTemplate`. `SET` with `PX` from `expire-after`. | The value has to survive a starter upgrade. `CachedSql` has no rows. | Java serialization. Caching a `QueryResult`. |
| D5 | Redis L2 defaults to index `nabeh-cache` and prefix `nabeh:cache:`. pgvector L2 defaults to table `nabeh_sql_cache`. Startup fails if a cache index, prefix, or table equals the schema index, prefix, or table. | The memory design already forbids sharing an index name. The same rule applies to the pgvector table. | Writing questions into `nabeh-schema` or `nabeh_schema_index`. |
| D6 | `max-size` applies only to `store=memory`. Shared capacity is `expire-after`: Redis key TTL, or `expires_at` on the PostgreSQL row and in L2 metadata. | A correct cross-replica LRU needs a shared recency structure the ask path should not take. | `SCAN` or a `DELETE` of the oldest rows on every ask. |
| D7 | L2 metadata tags are `nabeh_partition` and `nabeh_sql_sha256`. The embedded text is the question. The document id is the L1 SHA-256. | `invalidateMatching(partition, sql)` must delete paraphrase copies without `KEYS`. The SQL string itself is too large and too punctuation-heavy for a tag. | Cosine search with no partition filter. |
| D8 | On an L2 hit, write the L1 string with the remaining TTL of the vector document, same as today's copy into the exact map. | The next identical ask skips the embedding call. | Leaving every repeat on the vector search. |
| D9 | `get` failure returns empty. `put` and `invalidate*` failure is logged and swallowed. | A down Redis or PostgreSQL cache must not turn into a failed question. Same posture as conversation memory. | Failing the ask when the cache is unreachable. |
| D10 | `store=redis` with semantic caching on requires `RedisVectorStore`. `store=jdbc` with semantic caching on requires `PgVectorStore`. A missing class fails startup and names `spring-ai-redis-store` or `spring-ai-pgvector-store`. It does not fall back to memory. `semantic.enabled=false` stores L1 only and does not create the vector index or table. | A silent L1-only node next to an L2 node splits semantic hits. | Probing RediSearch or pgvector with a write at startup. |
| D11 | `size()` on a shared store is not used on the ask path and is not a capacity signal. Return `-1`. Do not `SCAN` and do not `COUNT(*)` on the ask path. | The interface method exists. TTL expiry will not keep a counter honest. | `DBSIZE`, or a count of the pgvector table on every ask. |
| D12 | Explicit `store=redis` or `store=jdbc` plus a user `NabehQueryCache` bean fails startup. `store=memory` plus that bean keeps `@ConditionalOnMissingBean`. | Same rule as memory D9. | Last bean wins with no log. |
| D13 | `store=jdbc` is PostgreSQL pgvector on the writable pool. The exact table is `nabeh_sql_cache_entry`. The vector table is `nabeh_sql_cache`. Distance is cosine. `initialize-schema` defaults to true. | A JDBC URL without `vector` cannot serve L2. The schema index already uses this meaning of `jdbc`. | A portable `float[]` BLOB scanned in Java. Pointing either table at `nabehDataSource`. |

## 6. Layout

All of this stays in `nabeh-spring-boot-starter`. No new Maven module. `nabeh-core` keeps `NabehQueryCache`, `CachedSql`, `QueryCacheKey`, and `SemanticNabehQueryCache`.

| Class | Role |
|---|---|
| `RedisNabehQueryCache` | D1. L1 strings and, when semantic caching is on, L2 through a `RedisVectorStore` built for `nabeh-cache` only. |
| `PgVectorNabehQueryCache` | D13. L1 rows in `nabeh_sql_cache_entry` and, when semantic caching is on, L2 through a `PgVectorStore` on `nabeh_sql_cache` only. |
| `NabehRedisQueryCacheAutoConfiguration` | Active when `nabeh.cache.enabled=true` and `nabeh.cache.store=redis`. Depends on the existing Redis connection provider. |
| `NabehPgVectorQueryCacheAutoConfiguration` | Active when `nabeh.cache.enabled=true` and `nabeh.cache.store=jdbc`. Uses the writable datasource from `NabehPersistenceDataSources`. |
| `Cache` properties class | Gains `store` = `memory` (default), `redis`, or `jdbc`. Redis options: `redis.index` (default `nabeh-cache`), `redis.prefix` (default `nabeh:cache:`). JDBC options: `jdbc.table` (default `nabeh_sql_cache`) and `jdbc.entry-table` (default `nabeh_sql_cache_entry`). |

Optional artifacts are the ones the schema store already uses: `spring-ai-redis-store`, `spring-boot-starter-data-redis`, and `spring-ai-pgvector-store`, all `<optional>true</optional>`. The host adds the matching artifact without `<optional>` when `store=redis` or `store=jdbc`. The starter does not re-export them.

The L2 bean is not named `nabehSchemaVectorStore` and is not an unqualified `VectorStore`. It is a private object inside the cache implementation, or a bean named `nabehSqlCacheVectorStore` that no linking code injects.

## 7. Keys and values

### 7.1 L1 string

```text
nabeh:cache:l1:{sha256}
```

`sha256` is `QueryCacheKey.of(...)`, already hex. The prefix is configurable but the `:l1:` segment stays so a prefix change cannot collide with `nabeh:cache:` vector hashes.

Value, UTF-8 JSON:

```json
{"sql":"SELECT ...","explanation":"...","language":"en","warnings":[]}
```

`SET` key value `PX` milliseconds. `GET` of a missing or expired key is a miss. No refresh of TTL on read, matching the in-memory cache, which also expires from insert time.

### 7.2 L2 document

Built with `RedisVectorStore.builder` against the shared `RedisClient`, not against the schema builder:

- `indexName` = `nabeh.cache.redis.index` (default `nabeh-cache`)
- `prefix` = `nabeh.cache.redis.prefix` (default `nabeh:cache:`)
- distance `COSINE`
- metadata tags: `nabeh_partition`, `nabeh_sql_sha256`
- `initializeSchema` true only for this index

Document id is the same SHA-256 as the L1 key. Content is the raw question (the text that is embedded). Metadata also carries `sql`, `explanation`, `language`, and `warnings` as non-filter fields so a hit can rebuild `CachedSql` without a second `GET`. The L1 string is still written so an exact follow-up does not embed (D8).

Search filter is equality on `nabeh_partition` for the partition argument of `get(cacheKey, question, partition)`. Take the best score at or above `nabeh.cache.semantic.similarity-threshold` (default `0.95`). A different partition never matches, including the other cache tier (`|tier=degraded` versus `|tier=healthy` is already inside that string).

Embedding failure on read or write logs a warning and leaves L1 in place. That is the current degrade-to-L1 behavior.

### 7.3 pgvector

`store=jdbc` uses the writable datasource from persistence §7.1. It never uses `nabehDataSource`.

L1 table, created when `nabeh.cache.jdbc.initialize-schema=true` (default):

```sql
CREATE TABLE IF NOT EXISTS nabeh_sql_cache_entry (
    cache_key   VARCHAR(64) PRIMARY KEY,
    payload     TEXT        NOT NULL,
    expires_at  TIMESTAMP   NOT NULL
);
```

`payload` is the same JSON as the Redis string. `get` returns the row only when `expires_at` is still in the future, and deletes the row when it is not. There is no TTL refresh on read.

L2 is `PgVectorStore.builder` on that datasource:

- table `nabeh.cache.jdbc.table` (default `nabeh_sql_cache`)
- distance `COSINE_DISTANCE`, index `HNSW`
- dimensions from `EmbeddingModel.dimensions()`
- `initializeSchema` from `nabeh.cache.jdbc.initialize-schema`
- metadata filter fields `nabeh_partition` and `nabeh_sql_sha256`
- metadata also stores `sql`, `explanation`, `language`, `warnings`, and `nabeh_expires_at` (epoch millis)

Document id, content, and the partition filter match §7.2. A search result whose `nabeh_expires_at` is in the past is a miss and is deleted. An L2 hit upserts the L1 row with that same `expires_at` (D8).

Startup fails when `nabeh_sql_cache` equals `nabeh.schema-linking.store.jdbc.table`, or when `nabeh_sql_cache_entry` equals that schema table. A missing writable datasource fails startup and points at `nabeh.persistence.jdbc.url`, the same analyzer as conversation memory.

### 7.4 Eviction

| Call | Redis | pgvector |
|---|---|---|
| `invalidate(cacheKey)` | `DEL` the L1 string. Delete the L2 document whose id is that SHA-256. | `DELETE` the L1 row. Delete the L2 document whose id is that SHA-256. |
| `invalidateMatching(partition, sql)` | Search `nabeh-cache` for `nabeh_partition` and `nabeh_sql_sha256`. Delete each hit and its L1 string. | Same filter on `nabeh_sql_cache`, then delete those L1 rows. |
| `invalidateAll` | `SCAN` only `nabeh:cache:l1:*` with a count hint of 100, and drop `nabeh-cache` documents under the prefix. Never `KEYS`. | `DELETE` every row in the entry table and delete the vector-table documents for this cache. Off the ask path. |

`CachedSqlEviction` in `DefaultNabehService` already recomputes both tier keys and calls these two methods. It does not change.

Negative feedback on one replica then removes the SQL for every replica that shares that Redis or that PostgreSQL. Positive feedback still does not evict.

## 8. Ask path

Unchanged order in `DefaultNabehService`:

1. If `nabeh.cache.enabled` and `useCache` are both true, `get(cacheKey, question, partition)`.
2. A hit re-executes SQL and, when answer generation is enabled, synthesizes the answer from the new rows. `cached=true`.
3. A miss runs the pipeline. The put still happens when the result tier matches the expected tier, including when this ask was sent with `useCache=false`.
4. Compact, timeout, and error results are still stored only on the degraded tier.

`useCache` is not part of the key.

## 9. Failure and startup

| Situation | Behavior |
|---|---|
| `store=memory` | Today's bean. Compose Redis is irrelevant. |
| `store=redis`, no Redis client on the classpath | Startup failure. The analyzer names `spring-boot-starter-data-redis`. |
| `store=redis`, semantic on, no `RedisVectorStore` class | Startup failure. The analyzer names `spring-ai-redis-store`. |
| `store=jdbc`, no `PgVectorStore` class, semantic on | Startup failure. The analyzer names `spring-ai-pgvector-store`. |
| `store=jdbc` and only `nabehDataSource` is available | Startup failure. The analyzer names `nabeh.persistence.jdbc.url`. |
| Cache index, prefix, or table equals the schema index, prefix, or table | Startup failure. The message names both values. |
| `store=redis` or `store=jdbc` and a user `NabehQueryCache` bean | Startup failure (D12). |
| Redis or the writable database down at ask time | Miss, or a skipped put. Warning log. The question still reaches the model or the executor. |
| Cache store down at thumbs-down | Feedback is still recorded. Eviction failure is logged. The SQL may survive until TTL. |

Health may add `cacheStore=memory|redis|jdbc`. `memory` means hits are not shared. Do not report a shared cache unless `store` is `redis` or `jdbc`. Schema `storeScope=shared` does not imply a shared SQL cache.

## 10. Security

- The value is the guarded SQL plus explanation, language, and warnings. It is the same text already kept in conversation memory. Operators rely on disk encryption for Redis and PostgreSQL, and on a Redis ACL. Nabeh does not add a field cipher.
- The cache key is a SHA-256. Logs at INFO may include the store class and `cacheStore`. They do not log the question, the SQL, or the partition string. The partition contains the caller id.
- Prefix `nabeh:cache:` is not a security boundary. A Redis shared with other applications needs an ACL, the same note as `nabeh:memory:`.
- The writable database user is separate from the read-only user. Cache writes never use `nabehDataSource`.

## 11. Tests

| Test | Asserts |
|---|---|
| Default properties | The cache bean is `SemanticNabehQueryCache`. No Redis client is required. |
| `RedisNabehQueryCache` L1 | Put then get returns the same `CachedSql`. A second get after the TTL is empty. |
| Partition | An L2 search with the same vector and a different partition misses. |
| `PgVectorNabehQueryCache` L1 | Put then get returns the same `CachedSql` on H2 or PostgreSQL. A row past `expires_at` is a miss. |
| Index isolation | The Redis builder's index name is `nabeh-cache` and its prefix is `nabeh:cache:`. The pgvector builder's table is `nabeh_sql_cache`. The schema auto-config is unchanged. |
| Eviction | `invalidateMatching` removes the exact key and a paraphrase copy in that partition, and leaves another partition's copy of the same SQL. |
| Degrade | An embedder exception on get still returns an L1 hit. |
| Ask path | Existing `DefaultNabehServiceTest` cache tests stay on the in-memory bean. One test constructs `RedisNabehQueryCache` with a fake Redis or Testcontainers and shows a second service instance hits without a second model call. |
| Startup | `store=redis` without the Redis classes fails. `store=jdbc` without `PgVectorStore` fails when semantic caching is on. Either store plus a user `NabehQueryCache` fails. `store=memory` plus that bean does not. A cache table equal to the schema table fails. |
| Core | `nabeh-core` test-compile has no JDBC, Redis, or pgvector imports. |

If CI cannot run Redis Stack or pgvector, the behavioral L2 test is Testcontainers-gated and the index name, prefix, table name, and metadata fields are still asserted from the builder arguments.

## 12. Documentation that must stay honest until this design is implemented

Ship these wording fixes with this design, before any Compose Redis service:

| Doc | Change |
|---|---|
| [`docs/caching-and-memory.md`](../docs/caching-and-memory.md) | Say the cache stores SQL, not a `QueryResult`, and that both tiers are in-process. A second replica does not share hits. Link here. |
| [`docs/configuration.md`](../docs/configuration.md) | Keep the extension-point row. Do not add `nabeh.cache.store` until the bean exists. |
| Compose | A Redis service may be wired to `nabeh.memory.store` and `nabeh.schema-linking.store`. Leave `nabeh.cache.store` unset. The comment says cache hits stay on that process. |
| Health and README | Do not describe `nabeh.cache.*` as shared across replicas. |

When this design is implemented, add `nabeh.cache.store`, the Redis index and prefix, and the pgvector table names to the configuration table, and only then say that `store=redis` or `store=jdbc` shares hits.

## 13. Acceptance for the implementation

1. Two JVMs with `store=redis` and one Redis, and two JVMs with `store=jdbc` and one PostgreSQL: the second ask of the same question is `cached=true` and does not call the model.
2. Two JVMs with the default `store=memory`, even when Redis or PostgreSQL holds memory and the schema index: the second JVM misses.
3. A document written to `nabeh-cache` or `nabeh_sql_cache` is not returned by a schema-index search, and a schema fingerprint delete does not remove cache keys or cache rows.
4. Thumbs-down on JVM A removes the SQL for JVM B on that same store.
5. Stopping Redis, or stopping the writable database, makes the next ask a miss and still returns rows from the model.
6. No production doc claims shared cache hits while the default remains `memory`.

## 14. Traceability

| Request | Where |
|---|---|
| L1 and L2 are in-process today | §2.1 |
| Compose may use Redis for memory and vectors now | §2.3, §12 |
| Shared SQL cache is a separate Redis or pgvector store | Header, §1, §7.3, §12 |
| L1 is Redis strings or `nabeh_sql_cache_entry` | D4, D13, §7.1, §7.3 |
| L2 is `nabeh-cache` or `nabeh_sql_cache` | D5, D13, §7.2, §7.3 |
| No shared-hit claim before this ships | NG1, §9, §12, acceptance 6 |
