# Persistent conversation memory and schema vector store

| | |
|---|---|
| **Status** | Proposed |
| **Version** | 0.1 |
| **Date** | 2026-10-23 |
| **Roadmap** | Extends §13 items 1 and 2 in [`_plans/nabeh-text2sql-starter-plan.md`](../_plans/nabeh-text2sql-starter-plan.md): follow-up memory and the schema index survive restarts and are shared by replicas |
| **Audience** | Implementers of `nabeh-spring-boot-starter` |
| **Supersedes** | The assumption that `InMemoryNabehConversationMemory` and `SimpleVectorStore` are the only stores Nabeh will wire |
| **Does not supersede** | `NabehConversationMemory`, the named bean `nabehSchemaVectorStore`, `SqlGuard`, the read-only `nabehDataSource`, or caller partitioning via `CallerKeys` |

### Revision

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-10-23 | Initial proposal. JDBC and Redis for conversation turns. PostgreSQL pgvector and Redis for the schema index. Any other backend stays a host bean. |

## 1. Summary

A follow-up question and the schema index both live in the JVM today. Restarting the process drops every conversation. A second replica embeds its own copy of the catalog and cannot see the first replica's turns. Hosts can already replace `NabehConversationMemory` and can already declare a `VectorStore` named `nabehSchemaVectorStore`, but that is a coding task, and the schema coordinator still re-embeds on every startup when the store is not a `SimpleVectorStore`.

This design adds two store selectors:

- `nabeh.memory.store` = `memory` (default) | `jdbc` | `redis`
- `nabeh.schema-linking.store` = `memory` (default) | `jdbc` | `redis`

`jdbc` for turns is a table on a **writable** datasource. `jdbc` for the schema index is Spring AI's `PgVectorStore` (PostgreSQL with the `vector` extension), on that same kind of datasource, never on `nabehDataSource`. `redis` for turns is a Redis list under `nabeh:memory:`. `redis` for the schema index is Spring AI's `RedisVectorStore` on a RediSearch-capable Redis, index name `nabeh-schema`.

Anything else — Qdrant, Milvus, OpenSearch, Mongo, Cassandra, a custom memory table — stays the existing extension point: a `NabehConversationMemory` bean, or a `VectorStore` bean named `nabehSchemaVectorStore`. Nabeh does not take a dependency on those servers, and it does not adopt Spring AI `ChatMemoryRepository`. A turn is a question, a guarded SQL string, an explanation, and an answer. It is not a chat `Message`.

The query cache and the feedback repository stay in memory. They store different payloads and are called out as follow-ups in §16.

## 2. Problem

### 2.1 What is process-local today

| State | Type | Default | What a restart or a second pod does |
|---|---|---|---|
| Conversation turns | `InMemoryNabehConversationMemory` | On | History is empty. "And last month?" has no previous SQL. `max-turns` and `expire-after` apply only inside one JVM. The in-memory map also caps conversations at 500, which is not a property. |
| Schema index | `SimpleVectorStore` named `nabehSchemaVectorStore` | On when linking is active | Each pod embeds the catalog again. `nabeh.schema-linking.cache-file` reloads one pod from a local file. Pods can disagree until each finishes. [`embeddings-based-schema-linking.md`](embeddings-based-schema-linking.md) D15 already says a shared store is required for more than one replica. |
| L2 query cache | `SemanticNabehQueryCache` | On | Per pod. Out of scope here (§3.2). |
| Feedback | `InMemoryNabehFeedbackRepository` | On | Per pod. Out of scope here. |

`docs/configuration.md` already lists the two bean overrides. Hosts who need durability still write the repository, the vector-store builder, the schema DDL, and a startup path that does not call the embedding API on every boot.

### 2.2 Why the read-only pool cannot be the target

`nabehDataSource` is the reader pool. `nabeh.datasource.require-read-only=true` reports health `OUT_OF_SERVICE` when that user can write. Conversation rows and vector rows are writes. Pointing either store at `nabeh.datasource.url` would fight the privilege probe and would put prompts and SQL on the account that is supposed to only `SELECT`.

### 2.3 Why this is not Spring AI chat memory

Spring AI 2.0.1 ships `JdbcChatMemoryRepository` and a Redis chat-memory repository (`spring.ai.chat.memory.repository.*`). Those types store `Message` lists for a `ChatClient` advisor. `DefaultNabehService` calls `NabehConversationMemory.getHistory` / `addTurn` / `clear` with a `ConversationTurn` and a key from `CallerKeys.conversation(scope, conversationId)`. Mapping a turn onto a user message plus an assistant message would drop the SQL-versus-answer split the prompt fence relies on, or it would hide that structure inside message text.

The schema index is the opposite case. It already speaks `VectorStore` (`add`, `delete(Filter.Expression)`, `similaritySearch`). Nabeh should construct Spring AI's pgvector and Redis implementations and keep the named bean. It should not reimplement cosine search.

### 2.4 What this design does not try to fix

- Sharing the host's RAG index with the schema index. An unqualified `VectorStore` stays invisible to Nabeh (embeddings design D3).
- Making `SimpleVectorStore` safe for two replicas.
- Persisting result rows. `ConversationTurn` has no row payload, and this design does not add one.
- Encrypting turns in application code. At-rest encryption belongs to the database and to Redis.

## 3. Goals and non-goals

### 3.1 Goals

| ID | Goal |
|---|---|
| G1 | `nabeh.memory.store=memory` keeps today's `InMemoryNabehConversationMemory`. No new host dependency. |
| G2 | `nabeh.memory.store=jdbc` and `=redis` implement the same `getHistory` / `addTurn` / `clear` contract, including `max-turns` and `expire-after`, and they key rows with the existing `CallerKeys` string. |
| G3 | `nabeh.schema-linking.store=memory` keeps `SimpleVectorStore` and `cache-file`. |
| G4 | `nabeh.schema-linking.store=jdbc` registers `PgVectorStore` under the name `nabehSchemaVectorStore`. `=redis` registers `RedisVectorStore` under that same name. |
| G5 | A replica that finds the current semantic fingerprint already stored skips the embedding API. |
| G6 | Neither store writes through `nabehDataSource`. |
| G7 | A host bean of type `NabehConversationMemory`, or a bean named `nabehSchemaVectorStore`, still wins when the matching `store` property is left at `memory`. |
| G8 | `nabeh-core` and `nabeh-api` gain no JDBC, Redis, or Spring AI vector-store provider types. |

### 3.2 Non-goals

| ID | Non-goal |
|---|---|
| NG1 | A Nabeh module per vendor (Qdrant, Milvus, Pinecone, Neo4j, Cassandra, Mongo). Those are host beans (§8.4). |
| NG2 | Adopting `ChatMemoryRepository` or `MessageWindowChatMemory`. |
| NG3 | Persisting `NabehQueryCache` or `NabehFeedbackRepository`. |
| NG4 | Changing `ConversationTurn` fields, the prompt fence, or `DELETE /api/memory/{conversationId}`. |
| NG5 | Cross-region active-active conflict resolution. Two writers appending to one conversation are last-append-wins on ordering (§7.4). |
| NG6 | Probing filter support with a write at startup. The embeddings design already forbids that. |

## 4. Context

```mermaid
graph LR
    subgraph ask [Ask path]
        SVC[DefaultNabehService]
        MEM[NabehConversationMemory]
        LINK[VectorSchemaLinker]
    end
    subgraph stores [Selected by properties]
        IM[memory: JVM]
        JDBC[(jdbc: writable DataSource)]
        RDS[(redis)]
        HOST[host bean]
    end
    SVC --> MEM
    SVC --> LINK
    LINK --> VS[nabehSchemaVectorStore]
    MEM --> IM
    MEM --> JDBC
    MEM --> RDS
    MEM --> HOST
    VS --> IM
    VS --> JDBC
    VS --> RDS
    VS --> HOST
    RO[(nabehDataSource read-only)]
    SVC --> RO
```

The read-only pool stays on the query path only. Memory and the schema index use a different connection.

Caller isolation is already applied before the repository. `DefaultNabehService` and `NabehChatController` pass `CallerKeys.conversation(scope, conversationId)`. JDBC and Redis store that string as an opaque key. They do not parse `tenantId` or `actorId`, and they do not accept a conversation id from configuration.

## 5. Decisions

| # | Decision | Why | Rejected |
|---|---|---|---|
| D1 | Keep `NabehConversationMemory`. JDBC and Redis are two implementations in the starter. | The pipeline, the tests, and the delete API already use this port. G8 keeps provider types out of core. | Spring AI `ChatMemoryRepository`. |
| D2 | Default both selectors to `memory`. | The demo and every current test stay offline. | Defaulting to JDBC because the starter already has `spring-boot-starter-jdbc`. |
| D3 | One optional writable target, shared by whichever features select `jdbc` or `redis`. Properties under `nabeh.persistence.*`. Per-feature overrides exist for the rare split (§9). | Two features should not open two pools to the same database by accident. | Reusing `nabeh.datasource.*`. |
| D4 | `schema-linking.store=jdbc` means PostgreSQL pgvector, table `nabeh_schema_index`. | A JDBC URL without a vector type cannot serve `similaritySearch`. MariaDB and Oracle vector types are host beans (NG1). | A portable BLOB of `float[]` scanned in Java. That is the L2 cache, and it does not belong in the schema store. |
| D5 | Depend on the store jars as Maven `optional`, and put each provider in its own `@AutoConfiguration` guarded by `@ConditionalOnClass`. | The starter jar must compile against `PgVectorStore` and `RedisVectorStore`. Hosts who stay on `memory` must not inherit pgvector, Jedis/Lettuce, or a second auto-configured `VectorStore`. | Adding `spring-ai-starter-vector-store-pgvector` or `spring-ai-starter-vector-store-redis` as a transitive starter. Those starters register an unqualified `VectorStore`, which embeddings D3 refuses to use and which a host `QuestionAnswerAdvisor` might pick up. |
| D6 | Nabeh builds the named bean itself from `nabeh.schema-linking.store.*`. | The index name, table name, and metadata schema stay under Nabeh's filters (`nabeh_namespace`, `nabeh_catalog`, `nabeh_fingerprint`). | `@Autowired VectorStore` from the host starter. |
| D7 | Before embedding, a shared store looks up the generation marker (§8.3). A hit with the same fingerprint, model id, and dimensions skips `publishIndex`'s embed loop and sets status `UP`. | Two replicas otherwise re-embed and then delete each other's in-flight writes. `cache-file` cannot express this; it only loads `SimpleVectorStore`. | Re-embedding into pgvector on every boot because "the host owns durability". That sentence applied when the host supplied the bean. Here Nabeh owns the bean. |
| D8 | `cache-file` is honored only for `SimpleVectorStore`. Any other store logs one INFO line that the property is ignored. | The embeddings design already says the host store owns durability. A file next to a shared index is a split brain. | Loading the file and also writing pgvector. |
| D9 | Explicit `store=jdbc` or `store=redis` together with a user bean of the same role fails startup. `store=memory` (the default) together with a user bean keeps today's `@ConditionalOnMissingBean` override. | An explicit property that is silently ignored is a production incident. The default plus an override is the extension point G7. | Last bean definition wins with no log. |
| D10 | `conversationCount()` on JDBC and Redis counts keys that have not expired, and it may be approximate under concurrency. Nothing in the pipeline calls it. | The interface method exists. Removing it is an API break for no caller. | Scanning Redis with `KEYS`. Use `SCAN`, and on JDBC use `COUNT(DISTINCT conversation_key)` after a bounded expiry delete. |
| D11 | Turns are stored as JSON (Redis) or as columns (JDBC), UTF-8, no Java serialization. | A Redis value has to survive a starter upgrade. | `JdkSerializationRedisSerializer` for the turn list. |

## 6. Layout

All of this stays in `nabeh-spring-boot-starter`. No new Maven module. `nabeh-core` keeps `NabehConversationMemory`, `ConversationTurn`, and `InMemoryNabehConversationMemory` unchanged.

| Class | Role |
|---|---|
| `JdbcNabehConversationMemory` | D1. `JdbcTemplate` against the writable datasource. |
| `RedisNabehConversationMemory` | D1. `StringRedisTemplate`, prefix `nabeh:memory:`. Loaded only when `RedisConnectionFactory` is on the classpath. |
| `NabehPersistenceAutoConfiguration` | Resolves the writable `DataSource` and the `RedisConnectionFactory` (§7.1, §7.2). |
| `NabehPgVectorSchemaStoreAutoConfiguration` | Builds `nabehSchemaVectorStore` when `store=jdbc` and `PgVectorStore` is present. |
| `NabehRedisSchemaStoreAutoConfiguration` | Builds `nabehSchemaVectorStore` when `store=redis` and `RedisVectorStore` is present. |
| `SchemaGenerationMarker` | Read/write the fingerprint marker (§8.3). JDBC table or Redis string, chosen from the same store as the index. |
| `SchemaIndexCoordinator` | Calls the marker before embedding (D7). `storeScope` stays `local` for `SimpleVectorStore` and `shared` otherwise. Add detail `storeType`. |

Optional Maven dependencies, `<optional>true</optional>`, version from `spring-ai.version` (2.0.1):

| Artifact | Used when |
|---|---|
| `org.springframework.ai:spring-ai-pgvector-store` | `nabeh.schema-linking.store=jdbc` |
| `org.springframework.ai:spring-ai-redis-store` | `nabeh.schema-linking.store=redis` |
| `org.springframework.boot:spring-boot-starter-data-redis` | `nabeh.memory.store=redis`, and also when the schema store is Redis if the host has not already brought a `RedisConnectionFactory` |

The host adds the same artifacts without `<optional>`, so they land on the runtime classpath. The starter does not re-export them.

If `store=jdbc` or `store=redis` and `ClassUtils.isPresent` is false for the provider, fail startup with a `FailureAnalyzer` that names the artifact. Do not fall back to `memory`.

## 7. Conversation memory

### 7.1 Writable datasource

Resolution order when `nabeh.memory.store=jdbc` or `nabeh.schema-linking.store=jdbc`:

1. A bean named `nabehPersistenceDataSource`, if the host declared one.
2. A pool built from `nabeh.persistence.jdbc.url` (and username, password, driver, `maximum-pool-size` default 2).
3. The primary application `DataSource` whose bean name is not `nabehDataSource`.
4. Otherwise fail. The analyzer says the read-only Nabeh pool cannot store conversations or vectors, and points at `nabeh.persistence.jdbc.url`.

Step 3 exists so a typical Boot app with one application database and a separate Nabeh reader works with a single URL. If the only `DataSource` in the context is `nabehDataSource`, step 3 does not select it.

All features that select `jdbc` or `redis` share the same writable datasource configured via `nabeh.persistence.*`.

Schema initialization for the turn table runs when `nabeh.persistence.jdbc.initialize-schema=true` (default). The statements are `CREATE TABLE IF NOT EXISTS` and `CREATE INDEX IF NOT EXISTS`. They run on the writable pool at startup, not on `nabehDataSource`, and not from the read-only privilege probe.

### 7.2 Redis connection

Resolution order when either store is `redis`:

1. A bean named `nabehPersistenceRedisConnectionFactory`.
2. An existing `RedisConnectionFactory` (the host's `spring.data.redis.*`).
3. A factory built from `nabeh.persistence.redis.host` (default `localhost`), `port` (6379), `password`, `database` (0), and `ssl`.
4. If the classpath has no Redis client, the analyzer from §6 fires before this list matters.

Nabeh keys always start with `nabeh:memory:` or `nabeh:schema:`. Sharing the host's Redis server is safe. Sharing the host's RediSearch index name is not: the schema index name defaults to `nabeh-schema` and is configurable.

### 7.3 JDBC table

```sql
CREATE TABLE IF NOT EXISTS nabeh_conversation_turn (
    id               BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    conversation_key VARCHAR(512)  NOT NULL,
    question         VARCHAR(4000) NOT NULL,
    sql_text         VARCHAR(8000) NOT NULL,
    explanation      VARCHAR(4000),
    answer           VARCHAR(4000),
    created_at       TIMESTAMP     NOT NULL,
    expires_at       TIMESTAMP     NOT NULL
);
CREATE INDEX IF NOT EXISTS nabeh_conversation_turn_key
    ON nabeh_conversation_turn (conversation_key, id);
CREATE INDEX IF NOT EXISTS nabeh_conversation_turn_expires
    ON nabeh_conversation_turn (expires_at);
```

`conversation_key` is the `CallerKeys` value, at most 512 characters. Longer keys fail the write with `IllegalArgumentException` rather than truncating two callers into one row. `question` is already capped by `nabeh.query.max-question-chars` (default 2000). `sql_text` rejects values longer than 8000 characters at the repository boundary. `answer` is already capped by `nabeh.answer.max-chars`.

Dialect note: identity and `TIMESTAMP` as written target PostgreSQL and H2. The initializer selects the identity clause from `DatabaseMetaData.getDatabaseProductName()` for PostgreSQL, H2, and MySQL (`BIGINT AUTO_INCREMENT` on MySQL). Other products fail initialization with the product name in the message, and the host supplies the table plus `initialize-schema=false`.

### 7.4 Operations

| Method | JDBC | Redis |
|---|---|---|
| `getHistory` | Delete rows for this key with `expires_at <= now`. Return the remaining rows ordered by `id`, at most `max-turns`. | `LRANGE` the list. The key TTL is the idle expiry. |
| `addTurn` | Insert one row with `expires_at = now + expire-after`. In the same transaction, delete that key's rows beyond the newest `max-turns`. Bump `expires_at` on the surviving rows so a new turn refreshes the conversation, matching the in-memory map's last-access touch. | `RPUSH` a JSON object, `LTRIM` to the last `max-turns`, `EXPIRE` the key to `expire-after`. |
| `clear` | `DELETE` where `conversation_key = ?`. | `DEL` the key. |
| `conversationCount` | `SELECT COUNT(DISTINCT conversation_key)` after deleting expired rows. Bound the delete to `expires_at <= now` so it is the same work as housekeeping. | `SCAN` match `nabeh:memory:*`, count keys. Document it as approximate. |

Append races: two asks on the same conversation can insert two rows. Ordering is the identity column, so both turns survive and the older of the window is trimmed. That matches "append under a lock" closely enough for follow-up context. Do not take a lock that spans the LLM call.

A scheduled cleanup is optional. Reads already drop expired JDBC rows for the key they touch. A daily `DELETE FROM nabeh_conversation_turn WHERE expires_at <= ?` can be added later; v1 does the delete on `getHistory` and on `conversationCount` only.

### 7.5 Redis value

One Redis string key per conversation. The value is a JSON array of objects `{question, sql, explanation, answer, timestampMillis}` so `LTRIM` applies to whole turns. Use a list, not a hash. Serializer is Jackson via `StringRedisTemplate`, D11.

`timestampMillis` is the value already on `ConversationTurn`. `getHistory` rebuilds records with that timestamp so a Redis restart does not rewrite history as "now".

## 8. Schema vector store

### 8.1 Selection

| `nabeh.schema-linking.store` | Bean named `nabehSchemaVectorStore` | Marker |
|---|---|---|
| `memory` | `SimpleVectorStore.builder(embeddingModel).build()` | The existing `cache-file` path |
| `jdbc` | `PgVectorStore` on the writable datasource, table `nabeh_schema_index`, `initializeSchema` from `nabeh.schema-linking.store.initialize-schema` (default `true`), dimensions from `EmbeddingModel.dimensions()` | Table `nabeh_schema_generation` on that datasource |
| `redis` | `RedisVectorStore`, index `nabeh-schema`, prefix `nabeh:schema:` | String key `nabeh:schema:generation` |

The existing `@ConditionalOnMissingBean(name = "nabehSchemaVectorStore")` and `@Conditional(OnSchemaLinkingActiveCondition.class)` stay. `mode=never` and a missing `EmbeddingModel` still create no store.

`initialize-schema=true` may run `CREATE EXTENSION vector` and create the pgvector table. The writable user needs that right on first boot. If the DBA pre-creates the extension and the table, set `initialize-schema=false`. A failure here fails the schema-store bean, which fails startup of linking. It does not fail the read-only pool and it does not switch to `SimpleVectorStore`.

Metadata keys written by `SchemaIndexCoordinator` stay `nabeh_namespace`, `nabeh_catalog`, `nabeh_fingerprint`, `nabeh_kind`, `nabeh_table`, `nabeh_column`. Pgvector and Redis implementations in Spring AI 2.0.1 accept `Filter.Expression`. A host bean that ignores filters is still unsafe across catalogs; the embeddings design §8.11 sentence stands.

Distance is cosine, matching `SimpleVectorStore` and the threshold already passed in `SearchRequest`.

### 8.2 What Nabeh passes to the builder

Pgvector:

- `DataSource`: the writable one from §7.1
- `EmbeddingModel`: the same bean linking uses today
- table name `nabeh_schema_index` (property `nabeh.schema-linking.store.jdbc.table`)
- index type `HNSW` when the builder exposes it, else the Spring AI default
- `initializeSchema` as above
- id, content, metadata, and embedding columns left at the Spring AI defaults for that table name, so a later Spring AI upgrade does not fight custom column renames

Redis vector:

- `RedisConnectionFactory` from §7.2
- index name `nabeh.schema-linking.store.redis.index` default `nabeh-schema`
- prefix `nabeh.schema-linking.store.redis.prefix` default `nabeh:schema:`
- metadata fields used in filters registered as tag fields: `nabeh_namespace`, `nabeh_catalog`, `nabeh_fingerprint`. The coordinator's delete filter is an equality filter on those three. If the Redis builder requires an explicit schema for filterable fields, set those three and no others.

Confirm builder method names against the 2.0.1 jars while implementing. The property names in this design are the contract; the Java builder calls are not, if Spring AI renames a method between patches.

### 8.3 Generation marker

The coordinator currently calls the embedder whenever `cache-file` misses. For `jdbc` and `redis`:

1. Read the marker.
2. If `fingerprint`, `modelId`, and `dimensions` equal `CacheIdentity` plus `embeddingModel.dimensions()`, set `IndexGeneration` from the marker's `documentCount` and return `UP` without calling `add`.
3. Otherwise run the existing embed loop.
4. After a successful publish, write the marker and then run the existing best-effort delete of other fingerprints.

Marker columns / JSON fields: `catalog`, `fingerprint`, `modelId`, `dimensions`, `documentCount`, `updatedAt`.

Two replicas that both see an empty marker will both embed. Document ids are the fragment ids, and `VectorStore.add` upserts by id on these two stores. The later writer replaces the same ids. The delete step only removes other fingerprints, so the two writers do not erase the current generation.

A host-supplied bean (`store` left at `memory`, bean name present) does not get a Nabeh marker. The host owns durability, as in the embeddings design. `SchemaIndexCoordinator` may still try one `similaritySearch` with `topK=1` and the current fingerprint filter, and skip embedding on a hit, but only when the bean is not a `SimpleVectorStore`. On a search exception, log a warning and embed, which is today's behavior.

### 8.4 Other vector stores and other memory

| Need | What the host does |
|---|---|
| Qdrant, Milvus, Chroma, OpenSearch, Pinecone, Weaviate, MongoDB Atlas, Oracle, MariaDB | Declare `@Bean(name = "nabehSchemaVectorStore")`. Leave `nabeh.schema-linking.store` at `memory` so D9 does not fire. The store must honor the filter expression in `VectorSchemaLinker` and `delete(Filter.Expression)`. |
| Cassandra, Mongo, DynamoDB, or a corporate memory service | Declare a `NabehConversationMemory` bean. Leave `nabeh.memory.store` at `memory`. |
| Spring AI JDBC or Redis **chat** memory | Unrelated. Those beans are not `NabehConversationMemory` and Nabeh will not pick them up. |

Setting `store=jdbc` while also declaring `nabehSchemaVectorStore` is a startup failure (D9), with both bean names in the message.

## 9. Configuration

New properties. Existing `nabeh.memory.max-turns`, `nabeh.memory.expire-after`, and `nabeh.schema-linking.cache-file` stay.

| Property | Default | Type | Description |
|---|---|---|---|
| `nabeh.memory.store` | `memory` | enum | `memory`, `jdbc`, `redis` |
| `nabeh.schema-linking.store` | `memory` | enum | `memory`, `jdbc`, `redis` |
| `nabeh.persistence.jdbc.url` | *(none)* | String | Writable JDBC URL shared by features that select `jdbc` |
| `nabeh.persistence.jdbc.username` | *(none)* | String | |
| `nabeh.persistence.jdbc.password` | *(none)* | String | |
| `nabeh.persistence.jdbc.driver-class-name` | *(inferred)* | String | |
| `nabeh.persistence.jdbc.maximum-pool-size` | `2` | int | This pool does short writes, not the reader workload |
| `nabeh.persistence.jdbc.initialize-schema` | `true` | boolean | Create `nabeh_conversation_turn` when memory store is `jdbc` |
| `nabeh.persistence.redis.host` | `localhost` | String | Used only when no `RedisConnectionFactory` exists |
| `nabeh.persistence.redis.port` | `6379` | int | |
| `nabeh.persistence.redis.password` | *(none)* | String | |
| `nabeh.persistence.redis.database` | `0` | int | |
| `nabeh.persistence.redis.ssl` | `false` | boolean | |
| `nabeh.schema-linking.store.initialize-schema` | `true` | boolean | Pgvector extension and `nabeh_schema_index` |
| `nabeh.schema-linking.store.jdbc.table` | `nabeh_schema_index` | String | |
| `nabeh.schema-linking.store.redis.index` | `nabeh-schema` | String | RediSearch index name |
| `nabeh.schema-linking.store.redis.prefix` | `nabeh:schema:` | String | |

`store` values are trimmed and lower-cased. Any other token fails startup. Empty is `memory`.

### 9.1 Recipes

Single node, today's behavior. No new properties.

```properties
nabeh.memory.store=memory
nabeh.schema-linking.store=memory
nabeh.schema-linking.cache-file=/var/lib/nabeh/schema-index.json
```

Two replicas, conversations and the schema index in PostgreSQL. The reader stays on `nabeh.datasource`.

```properties
nabeh.datasource.url=jdbc:postgresql://db.internal:5432/freight
nabeh.datasource.username=nabeh_reader
nabeh.datasource.password=${NABEH_READER_PASSWORD}

nabeh.memory.store=jdbc
nabeh.schema-linking.store=jdbc
nabeh.persistence.jdbc.url=jdbc:postgresql://db.internal:5432/freight
nabeh.persistence.jdbc.username=nabeh_store
nabeh.persistence.jdbc.password=${NABEH_STORE_PASSWORD}
```

The `nabeh_store` role can `CREATE` on its schema and can `CREATE EXTENSION` on first boot, or the DBA creates the extension and sets `nabeh.schema-linking.store.initialize-schema=false`. It is not the reader role.

Conversations in Redis, schema index in pgvector, host Redis already configured via `spring.data.redis.*`:

```properties
nabeh.memory.store=redis
nabeh.schema-linking.store=jdbc
nabeh.persistence.jdbc.url=jdbc:postgresql://db.internal:5432/freight
nabeh.persistence.jdbc.username=nabeh_store
nabeh.persistence.jdbc.password=${NABEH_STORE_PASSWORD}
```

Host vector database (Qdrant), Nabeh memory still in Redis:

```java
@Bean(name = "nabehSchemaVectorStore")
VectorStore nabehSchemaVectorStore(EmbeddingModel embeddingModel) {
    return QdrantVectorStore.builder(qdrantClient, embeddingModel)
        .collectionName("nabeh-schema")
        .initializeSchema(true)
        .build();
}
```

```properties
nabeh.memory.store=redis
# schema-linking.store stays memory so the named bean is the override, not a conflict
```

## 10. Security

- The repository stores the question, the guarded SQL, the explanation, and the answer in clear text. Operators enable disk encryption on PostgreSQL and Redis. Nabeh does not add a field cipher in v1.
- Logs at INFO name the store class, `storeType`, and `storeScope`. They do not log the question, the SQL, the Redis key, or the conversation key. The key contains `actorId`.
- `conversation_key` is an opaque string produced by `CallerKeys`. A client that guesses another user's `conversationId` still lands in a different key, because the partition is server-side. JDBC `getHistory` is a bound parameter, not string concatenation.
- The writable user is distinct from `nabeh_reader` in the documented recipe. The privilege probe keeps running against `nabehDataSource` only.
- Redis prefix `nabeh:memory:` is not a security boundary. A shared Redis still needs its own ACL if other applications on that server must not read turns. Document that next to the recipe. Nabeh does not invent a Redis username when the host factory is reused.

## 11. Failure behavior

| Situation | Result |
|---|---|
| `store=jdbc` and the provider jar is missing | Startup failure, analyzer names `spring-ai-pgvector-store` or, for memory, states that JDBC is already in the starter and the failure is the missing writable URL |
| `store=redis` and no Redis client | Startup failure, analyzer names `spring-boot-starter-data-redis` |
| Writable URL missing and the only datasource is `nabehDataSource` | Startup failure, analyzer forbids the reader pool |
| `store=jdbc` and a user `nabehSchemaVectorStore` bean | Startup failure (D9) |
| Pgvector extension denied | Schema store bean fails. Asks that need linking see today's degraded / keyword path only if the coordinator is coded to treat store init failure as `DEGRADED`. **Decision:** store bean creation failure aborts startup when `store` is explicitly `jdbc` or `redis`. An optional index that silently falls back to per-pod memory hides a mis-deployed cluster. |
| Redis down at ask time | `getHistory` throws. `DefaultNabehService` treats memory failure as an empty history and logs a warning, then continues the ask. `addTurn` failure is logged and does not fail the ask. The user loses follow-up context for that turn; they still get SQL. |
| Marker says the fingerprint matches but a search returns nothing | Trust the search. Drop the marker and re-embed. A marker without documents is a crashed publish. |
| `cache-file` set while `store=jdbc` or `redis` | One INFO line, property ignored (D8). |

Health detail `storeType` is `memory`, `jdbc`, or `redis`. `storeScope` remains `local` only for `SimpleVectorStore`. JDBC and Redis report `shared`. `INDEXING` and `DEGRADED` stay off the aggregate `DOWN` path, as they do today.

## 12. Tests

| Test | Asserts |
|---|---|
| `NabehAutoConfigurationTest` existing cases | Still one in-memory memory bean and one `SimpleVectorStore` when linking is on. No persistence pool. |
| New context runner `store=jdbc` with only `nabeh.datasource.url` | Context fails, and the failure text contains `nabeh.persistence.jdbc.url`. |
| New context runner `store=jdbc` plus a second H2 `DataSource` not named `nabehDataSource` | `JdbcNabehConversationMemory` is the memory bean. For the schema store, this runner sets `nabeh.schema-linking.store=memory` so it does not need pgvector. |
| `JdbcNabehConversationMemoryTest` on H2 | Add three turns with `max-turns=2`, history is the last two, `clear` is empty, a turn older than `expire-after` disappears, two conversation keys do not leak, a key of 513 characters is rejected. |
| `RedisNabehConversationMemoryTest` | Same cases against an embedded or Testcontainers Redis. If neither is on the classpath in unit tests, use a `RedisConnectionFactory` mock only for the auto-config presence test, and put the behavioral test behind Testcontainers. |
| D9 context runner | `store=jdbc` and a user `@Bean(name = "nabehSchemaVectorStore")` fails. `store` omitted and the same bean present: Nabeh uses the user bean. |
| Marker unit test | A matching fingerprint skips `vectorStore.add`. A different fingerprint calls `add` and then `delete` with the old-fingerprint filter. |
| Pgvector IT | Testcontainers image `pgvector/pgvector:pg16`, starter test scope. Index two fragments, restart the coordinator in the same JVM against the same database, assert the embedder is not called, then change the fingerprint and assert the old id is deleted. This IT is not part of the demo's default surefire run. |
| Filter regression | `VectorSchemaLinkerTest` stays on a mock `VectorStore`. The IT above is what proves pgvector actually applies `nabeh_fingerprint`. |

`nabeh-demo` does not gain a PostgreSQL or Redis service in its default compose profile. A commented compose snippet in the design's doc update (§13) is enough.

## 13. Docs and bean table

When this is implemented, update:

| Path | Change |
|---|---|
| `docs/configuration.md` | The property rows in §9, and the bean table rows for `NabehConversationMemory` and `nabehSchemaVectorStore` |
| `docs/caching-and-memory.md` | One short section: memory can be JDBC or Redis; the picture in §2 names the interface, not "the JVM" |
| `docs/security.md` | Writable store user is separate from the reader; turns are at rest in that store; Redis ACL note |
| `README.md` | One sentence under multi-instance: set `nabeh.memory.store` and `nabeh.schema-linking.store` |

Bean table additions:

| Component | Default | Replacement |
|---|---|---|
| `NabehConversationMemory` | `InMemoryNabehConversationMemory`, or JDBC/Redis when `nabeh.memory.store` says so | Declare a `NabehConversationMemory` bean and leave `store` at `memory` |
| `nabehSchemaVectorStore` | `SimpleVectorStore`, or pgvector/Redis when `nabeh.schema-linking.store` says so | Declare a `VectorStore` bean with this name and leave `store` at `memory` |
| `nabehPersistenceDataSource` | Pool from `nabeh.persistence.jdbc.url`, else the application datasource | Declare this bean to point writes at a chosen pool |

## 14. Risks

| Risk | Likelihood | Mitigation |
|---|---|---|
| Host points `nabeh.persistence.jdbc.url` at the reader role | Medium | Startup schema init fails with a privilege error. The analyzer text says this URL is the writable store, and the recipe shows two users. The reader probe is unchanged. |
| Unqualified pgvector starter also on the classpath, two indexes, host RAG searches schema fragments | Medium | D5. Nabeh does not import that starter. Docs say to add `spring-ai-pgvector-store`, and to give any host RAG store a different table name. |
| Every pod re-embeds against a paid embedding API | High if D7 is skipped | Marker is part of G5, with a test that a second coordinator does not call `add`. |
| Redis `SCAN` in `conversationCount` on a large shared database | Low | No production caller. The method documents `SCAN` with a count hint of 100. Do not call it from the ask path. |
| MySQL initializer branch drifts | Low | H2 covers the repository tests. MySQL is one `DatabaseMetaData` branch with a Testcontainers test only if the demo's MySQL container is already running in that module. Otherwise the product-name message sends the host to `initialize-schema=false`. |
| Filter metadata not registered on the Redis index, deletes match nothing, old fingerprints accumulate | Medium | §8.2 lists the three tag fields. The pgvector IT has a Redis twin if `redis-stack` is acceptable in CI; if CI cannot run Redis Stack, the IT is local and the field list is still asserted by reading the builder arguments in a unit test with a mock factory. |
| `addTurn` after a successful ask fails and the next follow-up lacks the latest SQL | Medium | §11 logs and continues. The in-memory store can fail the same way only on OOM. Accept it. |

## 15. Acceptance criteria

1. Default properties: memory bean is `InMemoryNabehConversationMemory`, schema bean is `SimpleVectorStore` when an `EmbeddingModel` is present, and no bean named `nabehPersistenceDataSource` exists.
2. `nabeh.memory.store=jdbc` with a writable H2 datasource: a turn written through `CallerKeys.conversation` is visible to `getHistory` for that key and invisible to a second caller key that reused the same client `conversationId`.
3. `max-turns=2` and `expire-after` behave as in `InMemoryNabehConversationMemoryTest` on both JDBC and Redis.
4. `nabeh.memory.store=jdbc` with only `nabehDataSource` in the context fails startup, and the message names `nabeh.persistence.jdbc.url`.
5. `nabeh.schema-linking.store=jdbc` builds a bean named `nabehSchemaVectorStore` whose class is the pgvector store, and does not register an additional unqualified `VectorStore`.
6. A second `SchemaIndexCoordinator` against a marker with the same fingerprint, model id, and dimensions does not call `VectorStore.add`.
7. `nabeh.schema-linking.cache-file` still loads `SimpleVectorStore` and is ignored for pgvector, with one INFO line.
8. A user `NabehConversationMemory` bean with `store` unset is the bean in the context. The same bean with `store=redis` fails startup.
9. `nabeh-core` and `nabeh-api` test-compile with no new provider imports.
10. INFO logs for a memory write do not contain the question text.

## 16. Open points

| # | Point | Default if nobody decides | Revisit when |
|---|---|---|---|
| Q1 | Persist the query cache. | Closed by [`shared-sql-cache.md`](shared-sql-cache.md). The payload is `CachedSql` (no rows). `store=redis` uses Redis strings and index `nabeh-cache`. `store=jdbc` uses `nabeh_sql_cache_entry` and pgvector table `nabeh_sql_cache`. Until that ships, NG3 still holds and replicas do not share hits. | Implementation of that design. |
| Q2 | Persist `NabehFeedbackRepository` to `nabeh.persistence.jdbc`. | Stays in memory. The bean override remains the path. | Feedback is an input to `verifiedQueries` and operators lose it on deploy. |
| Q3 | Expose the in-memory conversation cap (hard-coded 500) as `nabeh.memory.max-conversations`. | Unchanged for `store=memory`. JDBC and Redis have no global cap; TTL is the cap. | An operator hits 500 and thinks memory is broken. |
| Q4 | Application-level encryption of `question` and `sql_text`. | Database and Redis at-rest encryption only (§10). | A deployment standard forbids clear-text questions outside the LLM provider. |
| Q5 | MariaDB `VECTOR` and Oracle `VECTOR` as first-class `store=jdbc` dialects. | Host bean (NG1). `store=jdbc` is pgvector only (D4). | A paying deployment cannot run PostgreSQL. |

## 17. Traceability

| Request | Where |
|---|---|
| Save chat memory in JDBC | D1, §7.3, §7.4, G2 |
| Save chat memory in Redis | D1, §7.5, G2 |
| Save the vector store in JDBC | D4, §8.1, G4. JDBC here is pgvector. |
| Save the vector store in Redis | §8.1, §8.2, G4 |
| Other backends | §8.4, NG1, G7. The named bean and the memory port stay the extension. |
| More than one replica | D7, G5, embeddings design D15 |
| Do not weaken the reader pool | D3, §2.2, §10, acceptance 4 |

## 18. References

- [`_designs/embeddings-based-schema-linking.md`](embeddings-based-schema-linking.md) D3, D15, §8.11
- `NabehConversationMemory`, `ConversationTurn`, `InMemoryNabehConversationMemory`, `CallerKeys`
- `SchemaIndexCoordinator`, `VectorSchemaLinker`, `nabehSchemaVectorStore` in `NabehAutoConfiguration`
- [`docs/caching-and-memory.md`](../docs/caching-and-memory.md), [`docs/security.md`](../docs/security.md) §6
- Spring AI 2.0.1: `PgVectorStore` (`spring-ai-pgvector-store`), `RedisVectorStore` (`spring-ai-redis-store`), [Pgvector](https://docs.spring.io/spring-ai/reference/api/vectordbs/pgvector.html), [Redis vector store](https://docs.spring.io/spring-ai/reference/api/vectordbs/redis.html)
