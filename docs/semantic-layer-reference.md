# Nabeh Semantic Layer Reference

The Nabeh Semantic Layer bridges natural language (both Arabic and English) and physical relational databases. It grounds LLM prompt synthesis with accurate schema metadata, business definitions, bilingual synonyms, sample data literals, and verified golden queries, while enforcing strict column-level security restrictions.

---

## 1. Top-Level Specification

A valid `semantic.yaml` file must specify the schema version, catalog name, target dialect, table definitions, and optional settings:

```yaml
nabeh-semantic-layer-version: 1
catalog: retail_demo
dialect: postgres # Dialect identifier: 'postgres', 'h2', 'mysql', etc.

settings:
  defaultLimit: 50  # Automatically injected if query omits LIMIT
  maxLimit: 500     # Maximum allowable LIMIT clause value

tables: [...]
verifiedQueries: [...]
businessTerms: [...]
```

### Top-Level Fields

| Field | Type | Required | Description |
|---|---|---|---|
| `nabeh-semantic-layer-version` | Integer | Yes | Version of semantic layer specification (currently `1`). |
| `catalog` | String | Yes | Logical business domain name (e.g., `ecommerce`, `billing`). Must not contain single quotes (`'`) when schema linking is enabled. |
| `dialect` | String | No | Target SQL dialect identifier (defaults to `h2` if omitted; must be non-blank if explicitly set). Built-in prompt cheat sheets support `postgres`/`postgresql`, `mysql`/`mariadb`, `sqlserver`/`mssql`, `oracle`, and `h2`/ANSI fallback. |
| `settings` | Object | No | Prompt-rendered pagination bounds (`defaultLimit`: `100`, `maxLimit`: `1000` when omitted). If declared, `defaultLimit` must be `> 0` and `maxLimit >= defaultLimit`. Spring Boot auto-configuration wires `SqlGuard` limits from `nabeh.query.default-limit` and `nabeh.query.max-rows`. |
| `tables` | Array | Yes | List of exposed table entities (must contain at least one table). |
| `verifiedQueries` | Array | No | Golden verified queries used for few-shot prompt hints and UI chips. |
| `businessTerms` | Array | No | Glossary of business metrics and enterprise domain definitions. |

---

## 2. Table Definitions (`tables`)

Each table represents an accessible entity. Tables omitted from this list cannot be queried by generated SQL (enforced by `SqlGuard`).

```yaml
tables:
  - name: customers
    description: "Registered retail shoppers and account profiles"
    synonyms: ["عملاء", "زبائن", "مشترين", "buyers", "clients", "users"]
    denyColumns:
      - password_hash
      - ssn
    columns: [...]
    joins: [...]
```

### Table Properties

- **`name`** *(String, required)*: Database table name (unique case-insensitively across `tables`).
- **`description`** *(String, optional)*: Human-readable purpose of this table (defaults to `""`).
- **`synonyms`** *(List of String)*: Synonyms in both Arabic and English. Stage 2 (PLAN) searches these to resolve relevant tables, and `ContinuationIntentClassifier` indexes table, column, business-term, and synonym identifiers as whole-token disqualifiers so domain queries (e.g., `"show all items"`) always route to the Text-to-SQL LLM rather than the pagination fast-path.
- **`denyColumns`** *(List of String)*: Sensitive columns that must **never** be exposed in prompts, generated queries, or schema metadata APIs. If SQL references a denied column, `SqlGuard` immediately rejects it.
- **`columns`** *(List of Column, required)*: Documented table columns (at least one column is required per table).
- **`joins`** *(List of Join)*: Documented relationships to other tables.

> **Column Strictness vs. Table Allow-Listing**:
> Nabeh enforces a **strict table allow-list** (only declared tables can be queried). For tables without `denyColumns`, unlisted database columns are permitted in SELECT clauses, enabling `SELECT *` and flexible queries without demanding exhaustive schema duplication. However, if a table declares `denyColumns`, wildcard projections (`SELECT *`, `SELECT table.*`, or `SELECT alias.*`) referencing that table are strictly rejected with `STAR_SELECT_DENIED` to prevent inadvertent data exposure.

---

## 3. Column Definitions (`columns`)

```yaml
columns:
  - name: status
    type: varchar
    pk: false
    description: "Current lifecycle status of the transaction"
    enum: ["COMPLETED", "PENDING", "CANCELLED", "REFUNDED"]
    samples: ["COMPLETED", "PENDING"]
    unit: null
```

### Column Properties

- **`name`** *(String, required)*: Physical column name in the database (unique case-insensitively within a table).
- **`type`** *(String, optional)*: Logical data type (`integer`, `varchar`, `decimal`, `timestamp`, `date`, `boolean`; defaults to `""`).
- **`pk`** *(Boolean)*: `true` if this column constitutes the primary key. Also used by `SqlOrderStabilizer` (when `nabeh.continuation.stabilize-order=true` and no PK column is in `denyColumns`) to append deterministic `ORDER BY` tie-breakers on eligible single-table insight queries for stable `OFFSET` pagination, and as an optional identifier-disambiguation hint for inline result charts (never required for charting).
- **`description`** *(String)*: Explanation of the column values.
- **`enum`** *(List of String)*: Exhaustive set of allowed discrete values.
- **`samples`** *(List of String)*: Representative sample literals (critical for Arabic-to-English translation prompts where the user asks in Arabic but database literals are stored in English).
- **`unit`** *(String)*: Measurement unit (e.g., `USD`, `EGP`, `kg`, `meters`, `seconds`). Also appended by the deterministic fast-scalar answer formatter when matching the returned column name, and optionally enriches inline result charts (axis/tooltip unit formatting and multi-metric scale-compatibility checks) without being required for charting.

---

## 4. Join Relationships (`joins`)

```yaml
joins:
  - to: stores
    type: many-to-one
    on: "orders.store_id = stores.store_id"
```

- **`to`** *(String, required)*: Target table name (validated case-insensitively against declared `tables`).
- **`type`** *(String, optional)*: Cardinality (`many-to-one`, `one-to-many`, `one-to-one`; defaults to `many-to-one`).
- **`on`** *(String, required)*: Exact join predicate formula.

---

## 5. Verified Queries (`verifiedQueries`)

Verified queries represent curated "gold standard" pairs of natural language questions and expert-approved SQL statements (`question` and `sql`).

```yaml
verifiedQueries:
  - question: "Who are the top 5 customers by spending?"
    sql: "SELECT c.customer_id, c.full_name, SUM(o.total_amount) AS total_spent FROM customers c JOIN orders o ON c.customer_id = o.customer_id WHERE o.status = 'COMPLETED' GROUP BY c.customer_id, c.full_name ORDER BY total_spent DESC LIMIT 5"

  - question: "ما هو إجمالي الإيرادات في مدينة القاهرة؟"
    sql: "SELECT SUM(o.total_amount) AS total_revenue FROM orders o JOIN customers c ON o.customer_id = c.customer_id WHERE c.city = 'Cairo' AND o.status = 'COMPLETED'"
```

- Injected into prompt instructions as few-shot exemplars.
- Displayed as one-click sample query chips in the `/nabeh` web interface.
- Fully supports bilingual questions (Arabic and English).

---

## 6. Business Glossary (`businessTerms`)

Business metrics frequently differ from simple column names (e.g., "Revenue" means completed orders excluding refunded ones).

```yaml
businessTerms:
  - term: "revenue"
    definition: "Gross sales value from completed orders: SUM(total_amount) WHERE status = 'COMPLETED'"
    synonyms: ["إيرادات", "مبيعات", "دخل", "sales", "turnover"]
  - term: "active_customer"
    definition: "A registered customer who has placed at least one completed order within the past 12 months"
    synonyms: ["عميل نشط", "عملاء نشطون"]
```

During Stage 2 (PLAN), Nabeh matches questions against business terms and their synonyms, injecting exact metric definitions into the generation prompt. At startup, `SchemaIndexCoordinator` logs a warning if a term's `definition` does not mention any declared table name.
