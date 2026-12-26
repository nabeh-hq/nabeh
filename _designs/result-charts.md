# Deterministic Result Charts: Zero-LLM Inline Visualization in the Result Card

| | |
|---|---|
| **Status** | Approved — ready for implementation |
| **Version** | 0.6 |
| **Date** | 2026-12-25 |
| **Audience** | Implementers of the Angular 20 SPA (`nabeh-spring-boot-starter/src/main/webapp`) and the shared i18n message catalogs (`nabeh-core/src/main/resources/nabeh/i18n/messages/`) |
| **Supersedes** | — |
| **Does not supersede** | [`multilingual-i18n.md`](multilingual-i18n.md) (shared ICU catalogs & `nu-latn` digit policy), [`conversational-continuation.md`](conversational-continuation.md) (zero-LLM cursor pagination & `explicitRowLimit`), [`chat-history.md`](chat-history.md) (`preview_json` storage contract), [`report-generation.md`](report-generation.md), or the `SqlGuard` / `QueryResult` contract |

### Revision History

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-12-24 | Initial design grounded in `QueryResult`, `ColumnMeta`, `ReadOnlyQueryExecutor`, `DefaultNabehService`, `NabehChatHistory`, `AssistantMessageComponent`, `DataTableComponent`, `SchemaService`, `LayoutService`, and `ThemeService`. |
| 0.2 | 2026-12-24 | Switched renderer (D2) to **PrimeNG `ChartModule` (`p-chart`) + `chart.js` v4**, lazy-loaded via Angular `@defer` to protect initial bundle size; grounded in installed `primeng@20.4.0` `UIChart` (`primeng-chart.mjs`) behavior (`type` change remounting, `ThemeService.currentTheme()` CSS-token resolution, native Chart.js v4 RTL axis/tooltip/legend config, `spanGaps: false`, and solid-background PNG export); locked D3 (high-confidence auto-activation). |
| 0.3 | 2026-12-24 | Locked NG4 (skip 1-row KPI stat boxes in v1; keep charts strictly for `rows.length >= 2`); marked spec ready for implementation. |
| 0.4 | 2026-12-24 | Design-review correctness pass: fixed G3 (formerly G4) to use `hasSqlAggregation`; added §6.6 invariants (`unplottedCols`, Duplicate-Dimension Stop Gate, additive-only Donut & pivoted-only Stacked Bar, dimension switching, `chart.allMeasures`); unified PK matching and `SQL_AGGREGATE_CALL_RE`; split percent `0_to_1` vs `0_to_100` (excluding bare `rate`) and removed `minVal / maxVal` division-by-zero; replaced `>500` drop with `POINTS_CAPPED`; added month-name & 1-digit week probes; fixed `isPartial` (`offset > 0`, non-sticky preview); aligned notices, i18n keys, `@defer` `ChartExportHandle`, expand resize, RTL `isTemporalDimension`, scatter D10, ≥ 4:1 light palette, and Phase 2 spec placement. |
| 0.5 | 2026-12-25 | **Schema-agnostic pass (shape & SQL first, zero domain-word gating):** Removed `code`, `sku`, `zip`, `zipcode`, `postal`, `postal_code`, `port`, and `version` from identifier regexes so domains like `freight_ops` (`hub_code`, `iso_code`, `bin_code`, `sku`) classify as categories naturally; added aggregated unique-key promotion (`hasSqlAggregation` promotes unique non-measure keys to `category`); drove `isAdditiveMeasure` from SQL aggregate function (`SUM` / non-distinct `COUNT` → additive, `COUNT(DISTINCT)` / `AVG` / `MIN` / `MAX` → non-additive) with generic non-domain fallback only when SQL parse bails; replaced retail word-list ranking in `pickActiveMeasures` with schema-agnostic priority (resolved unit → `SUM` → decimal → column order); made `schema === null` / zero-metadata schemas a first-class invariant; expanded §6.5, §11, and Phase 4 with `freight_ops`, schema-less, and Arabic-aliased fixtures. |
| 0.6 | 2026-12-25 | Final honesty & guard hardening: extended G3 to reject 3-column raw temporal listings (`identifiers >= 1 && (columns >= 4 \|\| temporals >= 1)`); scoped `hasSqlAggregation` strictly to outer-query `GROUP BY` and outer `SELECT` aggregate calls (excluding `WHERE` subqueries and `OVER(...)` window functions); changed R1 >200 time-series cap to keep the **latest** 200 points (`slice(-200)`) with `TIME_POINTS_CAPPED`; narrowed aggregated unique-key promotion strictly to a sole non-measure identifier column (`temporals === 0 && categories === 0 && identifiers === 1`) so `GROUP BY customer_id, status` never promotes `customer_id`; gave active pagination notices precedence over `STORED_PREVIEW`; documented direct non-barrel `@defer` import and `DeferBlockBehavior` in TestBed. |

---

## 1. Summary

Every answered question in Nabeh currently renders prose, a read-only verification pill, and a tabbed card with **`Table`**, **`SQL`**, and **`Trace`** ([`assistant-message.component.html`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/assistant-message/assistant-message.component.html#L57-L95)). Even obvious aggregate questions across any domain—*"Shipments by hub code"*, *"Monthly fuel liters dispensed"*, *"Total revenue by city"*, *"Top 10 products"*—render exclusively as rows in a table.

This design adds **deterministic, zero-LLM inline charts** inside the existing result card:

- **Schema-agnostic & zero-LLM.** A pure TypeScript inference engine inspects `QueryResult` (`columns`, `rows`, `sql`, `pagination`, `totalRowCount`) in `< 2 ms` using result shape, JDBC types, runtime values, and SQL aggregation structure—with zero domain word lists gating chartability. Semantic metadata from `SchemaService.schema()` (`unit`, `pk`) enriches formatting when loaded, but is never required (`schema() === null` and bare schemas with no `pk`/`unit` work identically).
- **Honest visualization rules.** SQL, the table, and `SqlGuard` remain the single source of truth. The engine never invents client-side `GROUP BY` aggregations, never plots surrogate keys as numeric measures, never truncates bar-chart zero baselines, restricts Donut/Stacked Bar to additive `SUM` / non-distinct `COUNT` measures, and explicitly labels partial/paginated slices, truncated chat-history previews, and display caps.
- **PrimeNG-native rendering (`p-chart` + `chart.js` v4), lazy-loaded.** Uses PrimeNG 20's [`ChartModule` / `UIChart`](../nabeh-spring-boot-starter/src/main/webapp/node_modules/primeng/chart/index.d.ts#L50-L127) wrapped in a focused `ResultChartComponent` and deferred with Angular `@defer`, keeping `chart.js` completely out of the initial JS bundle while giving polished hover tooltips, smooth resizing, native RTL options, and consistent Aura/Indigo theming.
- **Confidence-tiered auto-activation.** High-confidence complete aggregate results open on the **`Chart`** tab automatically; partial, paginated, or ambiguous results default to **`Table`** with the **`Chart`** tab one click away; non-visualizable results (raw record dumps, duplicate unpivoted categories, scalars, 0 measures) omit the **`Chart`** tab completely.
- **One-click PNG export & accessibility.** Adds client-side **Chart image (PNG)** download (with solid light/dark background) to the existing Export menu plus ARIA summaries and accessible table fallback.

```mermaid
flowchart LR
  subgraph Inputs["Existing Client Data (Zero New API Calls)"]
    QR["QueryResult<br/>columns · rows · sql · pagination · totalRowCount"]
    Schema["SchemaService.schema() (optional)<br/>SemanticColumn.pk · unit"]
    Prefs["LayoutService & ThemeService<br/>locale · dir · formatLocale · currentTheme"]
  end

  subgraph Engine["Pure TS Engine (webapp/src/app/core/charts/)"]
    Classify["1. Column Classifier<br/>JDBC type · values · SQL agg fn · narrow surrogate keys"]
    Unit["2. Unit & SQL Projection Resolver<br/>conservative SELECT scan · safe ISO-4217"]
    Infer["3. ChartSpec Inferrer<br/>G1..G3 guards · R1..R5 · stop gate · scale-ratio"]
    Adapter["4. Chart.js Config Builder<br/>data · options · RTL scales · nu-latn · theme tokens"]
  end

  subgraph UI["Existing Result Card (AssistantMessageComponent)"]
    Tabs["Segmented Tabs<br/>[Chart] | Table N | SQL | Trace"]
    View["@defer ResultChartComponent<br/>PrimeNG p-chart · type switcher · measure picker"]
    Export["Export Menu<br/>Visible CSV · Chart PNG · Full Report"]
  end

  QR --> Classify
  Schema -. "optional enrichment" .-> Classify
  Schema -. "optional enrichment" .-> Unit
  QR --> Unit
  Classify --> Infer
  Unit --> Infer
  Infer -->|"ChartSpec | null"| Tabs
  Infer --> Adapter
  Prefs --> Adapter
  Adapter --> View
  Tabs --> View
  View --> Export
```

---

## 2. Problem & Codebase Audit

An audit of the current codebase (including **both** shipped catalogs—[`docker/compose/config/semantic.yaml`](../docker/compose/config/semantic.yaml) (`freight_ops`) and [`nabeh-demo/src/main/resources/nabeh/retail-semantic.yaml`](../nabeh-demo/src/main/resources/nabeh/retail-semantic.yaml) (`retail_demo`)—plus arbitrary embedder databases) surfaces six Nabeh-specific realities that shape the design:

| Area | Current State in Repo | Design Consequence |
|---|---|---|
| **Arbitrary database schemas** | Nabeh embeds against any JDBC schema: `freight_ops` has `hub_code`, `iso_code`, `bin_code`, `sku`, `liters`, `odometer_km`, `period_year`, `COUNT(DISTINCT s.shipment_id)`; embedder catalogs may omit `pk` and `unit` entirely, use Arabic/non-English column aliases, or return results before `SchemaService.schema()` finishes loading. | Classification and additivity must be driven by **result shape, JDBC `typeName`, runtime values, and SQL aggregate functions** (`SUM`, `COUNT`, `COUNT(DISTINCT)`, `AVG`)—never by domain-specific English dictionaries. Semantic schema metadata enriches units and PKs when present and degrades cleanly when `null`. |
| **Result card tabs** | [`assistant-message.component.html`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/assistant-message/assistant-message.component.html#L57-L95) renders `Table`, `SQL`, and `Trace` (with hardcoded English tab labels and `pi-chart-line` on `Trace`). | Add conditional `Chart` tab (`pi-chart-bar`) before `Table`, move `Trace` icon to `<nabeh-icon name="pulse">` so icons do not collide, and localize all four tab labels in `en.json` / `ar.json`. |
| **Column metadata (`ColumnMeta`)** | [`ColumnMeta.java`](../nabeh-api/src/main/java/io/github/nabehhq/nabeh/api/ColumnMeta.java#L15) carries `(name, typeName, displaySize, nullable)` only — **no `unit` field**. [`ReadOnlyQueryExecutor.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/executor/ReadOnlyQueryExecutor.java#L124-L127) populates it from JDBC `ResultSetMetaData` and converts Java temporal types to ISO-8601 strings (`toJsonSafeValue`, [L322-L347](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/executor/ReadOnlyQueryExecutor.java#L322-L347)). | Column classification must handle vendor `typeName` variations across Postgres, MySQL/MariaDB, SQL Server, Oracle, and H2, **plus** ISO/period/month-name value probing. |
| **Semantic `unit` & `pk`** | `unit` and `pk` live on `SemanticColumn`, fetched asynchronously by [`SchemaService`](../nabeh-spring-boot-starter/src/main/webapp/src/app/core/services/schema.service.ts#L37) via `GET /nabeh/api/schema`. Real schemas use ISO codes (`unit: EGP` in [`acceptance-semantic.yaml`](../nabeh-spring-boot-starter/src/test/resources/acceptance-semantic.yaml#L21)), generic labels (`unit: "currency"`), or omit `unit` entirely (e.g., `fuel_logs.liters`, `vehicle_maintenance.odometer_km`). | Frontend projection scanning conservatively resolves both the SQL aggregate function (`sqlAggFn`) and optional semantic `unit`, defaults safely to `{ kind: 'none' }` on any SQL ambiguity or missing schema, and validates ISO 4217 currency codes before calling `Intl.NumberFormat`. |
| **Pagination & chat history previews** | [`QueryResult`](../nabeh-api/src/main/java/io/github/nabehhq/nabeh/api/QueryResult.java#L37-L40) carries `totalRowCount` and `pagination` (`hasMore`, `explicitRowLimit`, `offset`). [`ChatService.loadPage`](../nabeh-spring-boot-starter/src/main/webapp/src/app/core/services/chat.service.ts#L520-L575) appends on `Load next`, prepends on contiguous `Previous`, replaces `rows` on non-contiguous jumps, and overwrites `rowCount = mergedRows.length`. [`NabehChatHistory.preview`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/history/NabehChatHistory.java#L375-L377) persists `columns` with `{ name, typeName }` and sets `previewTruncated`. | Charts work identically on live SSE results, paginated slices, and restored chat history—**zero DB migration**. Partial detection checks `offset > 0`, `hasMore`, `totalRowCount`, and effective `previewTruncated` without ever comparing `rows.length` against live `rowCount`. |
| **PrimeNG 20 `p-chart` internals & budgets** | Installed `primeng@20.4.0` ships [`ChartModule` / `UIChart`](../nabeh-spring-boot-starter/src/main/webapp/node_modules/primeng/fesm2022/primeng-chart.mjs#L48-L216), which statically imports `chart.js/auto` (peer `chart.js` not yet in [`package.json`](../nabeh-spring-boot-starter/src/main/webapp/package.json#L20-L35)). `UIChart` calls `reinit()` on `data` and `options` setters, **not** on `type`, `plugins`, or `height` changes. [`angular.json`](../nabeh-spring-boot-starter/src/main/webapp/angular.json#L58-L67) warns at `16 kB` per component stylesheet and `2 MB` initial bundle. | Add `chart.js` (`^4.4.0`), lazy-load `ResultChartComponent` via `@defer` (zero runtime TS class ref in parent), remount `<p-chart>` when `primeChartType` changes, call `chart.resize()` on expand/collapse, resolve `--nb-*` tokens via `ThemeService.currentTheme()`, and isolate styles in `result-chart.component.scss`. |

---

## 3. Goals and Non-Goals

### 3.1 Goals

- **FR1 — Schema-agnostic, deterministic, zero-LLM chart inference.** Infer chart eligibility, chart type, axes, series, units, and confidence purely from `QueryResult` (and optional `SanitizedSchemaResponse`) in `< 2 ms`, working across any domain, any column language/naming convention, and when `SchemaService.schema()` is `null` or lacks `pk`/`unit` annotations.
- **FR2 — Focused analytical chart types via PrimeNG `p-chart`.** Support **Vertical Bar** (single & grouped), **Horizontal Bar** (single & grouped), **Stacked Bar** (additive non-negative pivoted series), **Line / Area** (single & multi-series time/ordered plots), **Donut** (additive positive part-of-whole shares, 2–7 slices), and **Scatter** (2-measure correlation).
- **FR3 — Smart default tab without stealing user focus.** Auto-select `Chart` only on high-confidence, complete (or `explicitRowLimit` Top-N) results; default to `Table` on medium-confidence or partial results; omit `Chart` entirely when non-visualizable; never override a tab the user has manually clicked on that message.
- **FR4 — Multi-measure scale hygiene.** Automatically detect scale/unit mismatch across numeric columns (e.g., `shipment_count` vs `weight_kg`, or `order_count` vs `total_revenue`) so small-magnitude columns are never crushed into invisible slivers—plot compatible measures together (up to 4) or plot the primary measure with a 1-click Measure switcher when scales or units diverge.
- **FR5 — First-class RTL, Arabic, `nu-latn`, and Light/Dark theming.** Mirror categorical bar/horizontal-bar geometry under `dir="rtl"`, preserve chronological left-to-right ordering on time series (whether rendered as line, area, or bar), format all numeric ticks and tooltips with `LayoutService.formatLocale()` + `numberingSystem: 'latn'`, and re-resolve `--nb-*` theme tokens automatically whenever `ThemeService.currentTheme()` changes.
- **FR6 — Honest handling of limits, pagination, and history.** Surface clear, concise notices when plotting partial/paginated slices, truncated history previews, category/point display caps, or chronologically re-sorted time series; never silently aggregate duplicate rows in the browser, and never drop the `Chart` tab when `Load next` adds more rows.
- **FR7 — Seamless card integration & PNG export.** Adapt responsively to card width and the existing Expand/Collapse toggle, integrate **Chart image (PNG)** download into the existing Export menu, and react smoothly to pagination updates.
- **FR8 — Accessibility & security.** Accessible `<canvas role="img">` labels (`ariaLabel` / `ariaLabelledBy`), WCAG ≥ 4:1 series contrast in both light and dark themes, `prefers-reduced-motion` support (`animation: false`), and zero HTML injection of database values (Chart.js canvas text rendering).

### 3.2 Non-Goals

- **NG1 — Dashboard builder, pinned multi-chart boards, or cross-filtering.** Nabeh is a conversational query engine, not a second BI product. Charts live inside individual answer cards.
- **NG2 — LLM-generated chart specifications or Vega-Lite/Plotly JSON prompting.** Adding an LLM round-trip or widening Stage 3/6 prompts adds latency, cost, and hallucinated specs. Deterministic rules cover ~90% of SQL aggregate shapes cleanly; revisit LLM hints only if real telemetry proves a gap (§13).
- **NG3 — Client-side `GROUP BY` / `SUM` / binning / pivot transforms.** Transforming unaggregated rows client-side violates the table-as-source-of-truth contract and produces wrong numbers on paginated results.
- **NG4 — 1-row scalar / KPI stat cards (`rows.length === 1`) *(confirmed)*.** Single-row scalar queries (`SELECT SUM(...)`) already synthesize prose via [`DefaultNabehService.synthesizeScalarAnswer`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/DefaultNabehService.java#L1477-L1513). Rendering a 1-bar chart is noise, and 1-row multi-metric KPI stat boxes are deferred to §13 so v1 stays strictly focused on charts for 2+ rows.
- **NG5 — Dual Y-axes, 3D charts, maps, boxplots, or zoom/pan plugins.** Dual Y-axes frequently mislead readers; Nabeh interactive results are bounded, so clean 2D charts with a Measure switcher are clearer and safer.
- **NG6 — Changes to `nabeh-api`, `nabeh-core` Java code, `nabeh-mcp`, SQL cache, or database schemas.** v1 ships purely in the Angular SPA plus canonical `en.json`/`ar.json` message keys.
- **NG7 — Vector SVG export or scheduled-report email chart attachments.** Because Chart.js renders to HTML5 `<canvas>`, export is crisp PNG only (no bitmap-wrapped pseudo-SVG). Scheduled reports remain CSV/XLSX artifacts ([`scheduled-report-notifications.md`](scheduled-report-notifications.md)).

---

## 4. Architectural Decisions & Trade-Offs

| # | Decision | Rejected Alternatives | Why |
|---|---|---|---|
| **D1** | **Pure TypeScript inference in the Angular SPA (`core/charts/`)** | Computing `ChartSpec` in `nabeh-core` / adding a field to `QueryResult` in `nabeh-api` | Zero breaking changes to `nabeh-api`, SQL cache, or `nabeh_chat_message.preview_json`; works immediately on existing chat history; re-computes reactively on `/api/page` updates and user measure/type switches without server round-trips. |
| **D2** | **PrimeNG `ChartModule` (`p-chart`) + `chart.js` v4, lazy-loaded with `@defer`** *(confirmed)* | Custom hand-rolled SVG renderer; Apache ECharts; Plotly.js | Matches Nabeh's existing PrimeNG 20 stack with battle-tested tooltips, hit detection, legend toggling, responsive canvas layout, and minimal custom rendering code. Wrapping `ResultChartComponent` in Angular `@defer` (with zero runtime class reference in parent TS) puts `chart.js/auto` (~65 KB gz) into an on-demand chunk with zero initial-load penalty. |
| **D3** | **Confidence-tiered auto-activation inside existing segmented tabs (`[Chart] [Table] [SQL] [Trace]`)** *(confirmed)* | Always default to `Table`; always default to `Chart` when non-null; split-view (Chart stacked above Table) | Auto-activating ONLY on `confidence === 'high'` + complete (or `explicitRowLimit`) results gives immediate visual impact on demos while defaulting to `Table` on partial/ambiguous results so users are never misled. |
| **D4** | **Duplicate-key stop gate: never silently aggregate duplicate rows in JS** | Client-side `GROUP BY` summing duplicate categories; falling through to scatter | Summing page 1 of a 500-row unaggregated result fabricates false totals that contradict the table and SQL. If a temporal/category dimension has duplicate keys and no legal pivot, inference stops and returns `null`. |
| **D5** | **Shape & SQL first; narrow surrogate-key exclusion; `schema()` strictly optional** | Broad English word lists (`code`, `sku`, `zip`, `port`, `revenue`, `orders`) gating roles or additivity | Domain columns like `hub_code`, `iso_code`, `bin_code`, `port`, `sku`, `zip`, `weight_kg`, `liters`, or Arabic aliases fail retail word lists. Narrowing surrogate-key regexes to `id`/`*_id`/`pk`/`fk`/`uuid`/`guid`/`ssn`/`iban` (+ PII value probes), promoting unique non-measure keys on aggregated queries, and reading `SUM`/`COUNT` directly from SQL makes every rule work on any schema—even with `schema() === null`. |
| **D6** | **Scale-ratio compatibility check (`ratio <= 10` & compatible unit) + schema-agnostic primary-measure ranking + compact Measure selector** | Always plotting all numeric columns on one Y-axis; dual Y-axes; retail keyword ranking | Text-to-SQL routinely returns mixed-scale metrics (`shipment_count` vs `weight_kg`, `order_count` vs `total_revenue`). Compatible measures plot together (with `"All metrics"` in the picker); incompatible measures plot the primary measure (ranked by resolved unit → `SUM` → decimal → SQL order) with single-metric switching. |
| **D7** | **Conservative frontend SQL projection scan (extracting both `sqlAggFn` and optional `unit`) + safe ISO-4217 validation + strict percent ratio split** | Ignoring `unit` until backend adds `ColumnMeta.unit`; full SQL parser; blind `rate` → `%` | One tiny balanced-paren top-level `SELECT` scan extracts both `sqlAggFn` (for domain-free additivity, distinguishing `COUNT` vs `COUNT(DISTINCT)`) and source column `unit` when schema is present. Any complex/ambiguous SQL expression fails safe to `sqlAggFn = null` / `{ kind: 'none' }`; ISO validation prevents `RangeError`; `0_to_1` vs `0_to_100` percent handling prevents `0.15` rendering as `0.15%`. |
| **D8** | **Chart always reflects the visible `res.rows`; `tableFilter` stays scoped to `Table`** | Re-inferring chart from filtered table rows | Filtering the table down to 1 row would abruptly hide the `Chart` tab or mutate chart axes. Keeping `tableFilter` scoped to `Table` preserves stable chart state and honest query-level visuals. |
| **D9** | **Remount `<p-chart>` when Chart.js base type changes (`bar` / `line` / `doughnut` / `scatter`), trigger `resize()` on expand/collapse, and resolve CSS tokens via `ThemeService.currentTheme()`** | Binding `[type]` dynamically on a single `<p-chart>` instance; hardcoding Chart.js hex colors | In `primeng@20.4.0` ([`primeng-chart.mjs:57-77`](../nabeh-spring-boot-starter/src/main/webapp/node_modules/primeng/fesm2022/primeng-chart.mjs#L57-L77)), `type`, `plugins`, and `height` are plain fields and do not call `reinit()`. Tracking by `primeChartType` guarantees fresh controllers/plugins; explicit `chart.resize()` keeps expand/collapse crisp; `ThemeService.currentTheme()` keeps canvas colors synced with `--nb-*` tokens. |
| **D10** | **RTL geometry mirrors categorical axes/bars, keeps time-series chronological left-to-right, and keeps Cartesian scatter LTR** | Reversing time axes in RTL; ignoring RTL in Chart.js options | Matches Arabic financial/BI conventions and W3C RTL data-visualization guidance: time always progresses left → right (whether line, area, or temporal bar); Y-axes move to the right margin in RTL on bar and time-series charts; categorical bars align inline-start (right); Cartesian scatter stays standard left-to-right / left-Y in both directions. |

---

## 5. Column Classification & Semantic Enrichment

All inference logic lives in pure, framework-free TypeScript under `nabeh-spring-boot-starter/src/main/webapp/src/app/core/charts/` so it can run identically in Karma unit tests and in production with zero DOM or Chart.js coupling.

**Core invariant:** `SchemaService.schema()` is **optional enrichment**, never a prerequisite. Passing `schema = null` (or a schema with zero `pk` and zero `unit` fields) MUST classify every column accurately from JDBC `typeName`, runtime values, and `result.sql`.

### 5.1 Shared Patterns & Data Model

```typescript
/** Single authoritative pattern for SQL aggregate function calls (shared by §5.2 Step 2, Step 5, and §6.2 G3). */
export const SQL_AGGREGATE_CALL_RE =
  /^(count|sum|avg|average|min|max|median|stddev|variance)\s*\(/i;

export type SqlAggFn =
  | 'SUM'
  | 'COUNT'
  | 'COUNT_DISTINCT'
  | 'AVG'
  | 'MIN'
  | 'MAX'
  | 'MEDIAN'
  | 'STDDEV'
  | 'VARIANCE';

export type ColumnRole =
  | 'temporal'
  | 'measure'
  | 'identifier'
  | 'category'
  | 'long_text'
  | 'empty';

export type TemporalGranularity =
  | 'year'
  | 'quarter'
  | 'month'         // YYYY-MM
  | 'month_of_year' // 1..12 or Jan..Dec / يناير..ديسمبر
  | 'week'          // YYYY-Www or YYYY-Ww
  | 'day'           // YYYY-MM-DD
  | 'datetime';     // ISO timestamp

export type UnitKind =
  | { kind: 'iso_currency'; code: string }                 // Validated ISO 4217, e.g. 'EGP', 'USD', 'SAR'
  | { kind: 'generic_currency' }                           // Semantic unit === 'currency' / 'money' (no fake '$')
  | { kind: 'percent'; scale: '0_to_100' | '0_to_1' }      // 0_to_100 -> '15%'; 0_to_1 -> 0.15 * 100 = '15%'
  | { kind: 'suffix'; label: string }                      // 'days', 'ms', 'kg', 'items'
  | { kind: 'none' };

export interface ClassifiedColumn {
  name: string;
  label: string;                     // Display label (verbatim column label)
  typeName: string;
  role: ColumnRole;
  isAggregateCall: boolean;          // Column label itself matches SQL_AGGREGATE_CALL_RE (e.g., COUNT(order_id))
  sqlAggFn: SqlAggFn | null;         // Extracted conservatively from SELECT projection or unaliased call (§5.3)
  isAdditiveMeasure: boolean;        // Eligible for Donut & Stacked Bar (§6.6.3)
  temporalGranularity?: TemporalGranularity;
  unit: UnitKind;
  distinctCount: number;
  nonNullCount: number;
  maxLabelLength: number;
  minNumber?: number;
  maxNumber?: number;
  allIntegers?: boolean;
  hasNegative?: boolean;
}

/** Lightweight handle exposed by ResultChartComponent so parent never imports the class at runtime (§8.1). */
export interface ChartExportHandle {
  exportPng(): void;
}
```

### 5.2 Deterministic Classification Pipeline (Per Column)

Sample at most the first `100` rows for type probing (matching [`DataTableComponent.numericColumns`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/data-table/data-table.component.ts#L76-L95)) and scan all visible rows (up to `1,000` rows) for `distinctCount`, `minNumber`, `maxNumber`, and `maxLabelLength`. Cell lookup uses the same case fallback as `DataTableComponent.raw` (`row[col.name] ?? row[col.name.toUpperCase()]`).

Evaluate each column strictly in this order:

1. **`empty`**: `nonNullCount === 0` (all values `null`, `undefined`, or blank string).
2. **Aggregate-call detection (`isAggregateCall` & `sqlAggFn`)**:
   - `isAggregateCall = SQL_AGGREGATE_CALL_RE.test(col.name.trim())`.
   - Extract `sqlAggFn` via §5.3 Step 2 (from unaliased column label OR conservative `SELECT` projection match on `result.sql`). Distinguishes `COUNT(...)` vs `COUNT(DISTINCT ...)` → `'COUNT_DISTINCT'`.
3. **`temporal`**:
   - **SQL `typeName` check** (normalized lowercase, stripping length/precision like `timestamp(6)`): matches `date`, `datetime`, `datetime2`, `smalldatetime`, `datetimeoffset`, `timestamp`, `timestamptz`, `timestamp with time zone`, `timestamp without time zone`, `year`.
   - **ISO / period string probe** (if ≥ 80% of non-null values match one pattern):
     - `^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}` → `datetime`
     - `^\d{4}-\d{2}-\d{2}$` → `day`
     - `^\d{4}-(0[1-9]|1[0-2])$` → `month`
     - `^(\d{4}[- ]?Q[1-4]|Q[1-4][- ]?\d{4})$` (case-insensitive) → `quarter`
     - `^\d{4}-W(0?[1-9]|[1-4]\d|5[0-3])$` (case-insensitive; accepts both `2026-W1` and `2026-W01`) → `week`
   - **Month-name probe** (if ≥ 90% of non-null string values match the canonical 12 English full/3-letter month names `jan..dec` / `january..december` OR standard Arabic month names `يناير..ديسمبر`): → `temporal` (`granularity: 'month_of_year'`, ranked `1..12` chronologically).
   - **Calendar-integer probe** (prevents `YEAR(...)`, `period_year`, `MONTH(...)`, or `QUARTER(...)` from becoming a scatter measure):
     - Name matches `/(^|_)(year|yr|fiscal_year|calendar_year|period_year)$|^(السنة|عام)$/i` AND ≥ 90% values are integers in `[1900, 2199]` → `temporal` (`granularity: 'year'`).
     - Name matches `/(^|_)(month|month_num|month_number|month_no)$|^(الشهر)$/i` AND ≥ 90% values are integers in `[1, 12]` → `temporal` (`granularity: 'month_of_year'`).
     - Name matches `/(^|_)(quarter|qtr)$|^(الربع)$/i` AND ≥ 90% values are integers in `[1, 4]` → `temporal` (`granularity: 'quarter'`).
4. **Boolean → `category`**:
   - `typeName` matches `bool`, `boolean`, `bit`, `tinyint(1)` OR ≥ 90% non-null values have `typeof v === 'boolean'` → `category`.
5. **Numeric probe (`measure` vs `identifier`)**:
   - Strict numeric parsing:
     - `typeof v === 'number'` and `Number.isFinite(v)` → numeric.
     - `typeof v === 'string'`: trim; **reject** leading `+` (phone numbers) and leading-zero multi-digit integers `/^-?0\d+$/` (postal codes, leading-zero codes, phone numbers); accept `/^-?\d+(\.\d+)?([eE][+-]?\d+)?$/` whose `Number(...)` is finite.
   - A column is numeric-candidate if `typeName` matches a numeric SQL type (`int`, `int2`, `int4`, `int8`, `integer`, `bigint`, `smallint`, `tinyint`, `mediumint`, `decimal`, `numeric`, `number`, `float`, `float4`, `float8`, `double`, `double precision`, `real`, `money`, `smallmoney`, plus `unsigned` variants) **OR** ≥ 80% of non-null values parse as strict numbers.
   - If numeric-candidate:
     - If `isAggregateCall === true || sqlAggFn !== null` → **`measure`** (exempt from ID demotion so `COUNT(order_id)`, `COUNT(DISTINCT s.shipment_id)`, or `MEDIAN(order_id)` stays a measure).
     - Else if **Narrow surrogate-key exclusion** triggers → **`identifier`**:
       - `unambiguousPkNames.has(col.name.toLowerCase())` (optional §5.3 semantic PK index; empty when `schema === null`); **OR**
       - Column name matches narrow surrogate-key pattern: `/(^id$|_id$|^id_|(^|_)(pk|fk|uuid|guid|ssn|iban|row_num|rownum)$)/i`. *(Deliberately excludes domain nouns like `code`, `sku`, `zip`, `postal_code`, `port`, and `version` — D5.)*
     - Else → **`measure`**.
6. **Non-numeric strings (`identifier` vs `long_text` vs `category`)**:
   - **Narrow identifier check** (PII / opaque technical tokens only):
     - Value probe: UUID (`/^[0-9a-f]{8}-[0-9a-f]{4}-/i`), email (`@` in ≥ 70% of rows), URL (`^https?://`), or phone-like (`^\+?\d[\d\s\-()]{6,}$` in ≥ 70% of rows); **OR**
     - Narrow surrogate/PII name pattern: `/(^id$|_id$|^id_|(^|_)(pk|fk|uuid|guid|ssn|iban|email|phone|mobile|tel)$)/i`. *(Does NOT match `hub_code`, `iso_code`, `bin_code`, `sku`, `zip`, `postal_code`, `port`, `version`, `plate_number`, or `asset_tag` — all classify naturally as `category`.)*
   - Median string length `> 50` chars OR max string length `> 90` chars (e.g., `description`, `notes`, `address`) → **`long_text`**.
   - Otherwise → **`category`**.

**Post-classification shape promotion for aggregated queries (D5):**
After classifying all columns and computing `hasSqlAggregation(result.sql, classified)`:
- Promote a non-measure `identifier` column to **`category`** **ONLY IF ALL of the following hold**:
  1. `hasSqlAggregation === true`,
  2. `temporals.length === 0 && categories.length === 0` (no other temporal or category dimension exists),
  3. `identifiers.length === 1` (the identifier is the **sole** non-measure / non-empty dimension column, e.g., `SELECT origin_hub_id, COUNT(*) AS shipments FROM shipments GROUP BY origin_hub_id`), and
  4. `isUniqueKey(rows, [identifiers[0]]) === true`.
- If any `category` or `temporal` column is already present (e.g., `SELECT customer_id, status, SUM(amount) FROM orders GROUP BY customer_id, status`), the identifier MUST NOT be promoted—preventing raw-entity customer-ID charts when another category column exists. Surrogate keys are **never** promoted to `measure`.

### 5.3 Optional Semantic Index, Conservative SQL Projection Scan & Safe Unit Normalization

Because [`ColumnMeta`](../nabeh-api/src/main/java/io/github/nabehhq/nabeh/api/ColumnMeta.java#L15) does not yet carry `unit`, the frontend builds a memoized `SemanticIndex` from `SchemaService.schema()` (returning empty sets/maps when `schema === null`):

1. **Optional semantic index (`buildSemanticIndex(schema | null)`):**
   - `unambiguousPkNames: Set<string>` — column names (lowercase) present in ≥ 1 table where **every** table defining that column name has `pk === true`. Empty when `schema === null`.
   - `tableColUnits: Map<string, string>` — `"table.column"` → non-blank `unit`.
   - `unambiguousColUnits: Map<string, string>` — `"column"` → `unit` ONLY when all tables defining a unit for that column name agree on the same unit string.
2. **Conservative SQL-level helpers (strict failure-safe contract):**
   - First produce `sanitizedSql`: replace single-quoted string literals (`'...'`, handling `''`), `-- ...` line comments, and `/* ... */` block comments with single spaces so keywords inside string literals (e.g. `'FROM Cairo'`) never trigger false matches.
   - **`hasSqlAggregation(sql, columns)`** (used by G3 and aggregated unique-key promotion): returns `true` iff ANY of:
     1. The **outer query** (paren-depth `0` in `sanitizedSql`, outside all subqueries) contains `/\bGROUP\s+BY\b/i`, OR
     2. Any expression in the **outermost `SELECT ... FROM` projection list** contains a non-window aggregate call (`/\b(COUNT|SUM|AVG|MIN|MAX|MEDIAN|STDDEV|VARIANCE)\s*\(/i` NOT followed by `OVER\s*\(`), OR
     3. Any column label itself matches `SQL_AGGREGATE_CALL_RE`.
     *(Aggregate calls inside `WHERE` / `HAVING` / `JOIN` subqueries such as `WHERE ordered_at >= (SELECT MAX(ordered_at) ...)` are at paren-depth `>= 1` outside the outer `SELECT` list and MUST NOT make `hasSqlAggregation` return `true`.)*
   - **Top-level `SELECT` projection scan (`extractSqlProjections(sanitizedSql)`):**
     - **Bail out cleanly** (return empty map — never guess) if `sanitizedSql` is empty or contains top-level `UNION` / `INTERSECT` / `EXCEPT`.
     - Split the outermost `SELECT ... FROM` projection list by top-level commas (balanced parentheses). For each projection item targeting `<aliasOrColName>`:
       - Recognize `COUNT(\s*\*\s*)` → `{ sqlAggFn: 'COUNT', sourceRef: null }`.
       - Recognize `COUNT(\s*DISTINCT\s+...)` → `{ sqlAggFn: 'COUNT_DISTINCT', sourceRef: null }`.
       - Recognize simple single-column expression `^(?:(SUM|COUNT|AVG|MIN|MAX|MEDIAN|STDDEV|VARIANCE)\s*\(\s*(?:DISTINCT\s+)?)?(?:([a-zA-Z_][\w]*)\.)?([a-zA-Z_][\w]*)\s*\)?$` (rejecting `CASE`, `OVER`, arithmetic `+ - * /`, nested `SELECT`, or multi-column expressions) → `{ sqlAggFn, sourceRef: { tableAlias?, colName } }` (noting `COUNT` + `DISTINCT` maps to `'COUNT_DISTINCT'`).
       - For any `CASE`, `OVER`, arithmetic, subquery, or unparseable expression → record `{ sqlAggFn: null, sourceRef: null, complex: true }`.
     - If a column label itself matches `SQL_AGGREGATE_CALL_RE` (unaliased `SUM(weight_kg)`, `COUNT(*)`), extract `sqlAggFn` directly from the label even if `result.sql` is absent.
   - **Unit resolution per `measure` column (priority order; works seamlessly when `SemanticIndex` is empty):**
     - **Step A — Projection `sourceRef` lookup:**
       - If `sqlAggFn === 'COUNT' || sqlAggFn === 'COUNT_DISTINCT'` → return **`{ kind: 'none' }`** immediately (counts are dimensionless; never inherit currency/unit from `COUNT(total_amount)`).
       - If `projection?.complex === true` → skip directly to Step D (never guess currency on computed formulas like `revenue / orders`).
       - If `projection?.sourceRef` exists → resolve `(tableAlias, colName)` against `tableColUnits` (using single-query `FROM`/`JOIN` table aliases, skipping unresolved CTE aliases) or `unambiguousColUnits`.
     - **Step B — Exact column name match** in `unambiguousColUnits` (skipped if `col.name` matches count naming `/(^|_)(count|cnt)$|^num_/i`).
     - **Step C — Token match** mirroring [`DefaultNabehService.findColumnUnit`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/DefaultNabehService.java#L1515-L1530) ONLY when a single unambiguous unit matches across all tokens (skipped for count naming and skipped when `projection?.complex === true`).
     - **Step D — Strict percent heuristic fallback** (only when Steps A–C returned none):
       - Name matches `/(^|_)(pct|percent|percentage|share)(_|$)|%/i` (**explicitly excluding bare `rate`** so `conversion_rate`, `exchange_rate`, and `interest_rate` are never mislabeled unless `semantic.yaml` declares `unit: "%"`):
         - If `minNumber >= 0 && maxNumber > 0 && maxNumber <= 1 && !allIntegers` → `{ kind: 'percent', scale: '0_to_1' }` (`0.15` formats as `15%`).
         - Else if `minNumber >= 0 && maxNumber <= 100` → `{ kind: 'percent', scale: '0_to_100' }` (`15` formats as `15%`).
3. **Normalize raw semantic `unit` string to `UnitKind`:**
   - Blank / null → `{ kind: 'none' }`.
   - `"%"` | `"percent"` | `"pct"` (case-insensitive):
     - If `minNumber >= 0 && maxNumber > 0 && maxNumber <= 1 && !allIntegers` → `{ kind: 'percent', scale: '0_to_1' }`.
     - Else → `{ kind: 'percent', scale: '0_to_100' }`.
   - `"currency"` | `"money"` | `"monetary"` (case-insensitive) → `{ kind: 'generic_currency' }`.
   - 3-letter ASCII code (`/^[A-Za-z]{3}$/`): probe `new Intl.NumberFormat('en', { style: 'currency', currency: upper })` inside `try/catch` (cached in a module-level `Map<string, boolean>`). If valid ISO 4217 (e.g., `EGP`, `USD`, `SAR`, `EUR`, `AED`) → `{ kind: 'iso_currency', code: upper }`.
   - Any other non-blank string (e.g., `"days"`, `"ms"`, `"kg"`, `"liters"`, `"teu"`) → `{ kind: 'suffix', label: raw.trim() }`.

---

## 6. Deterministic Chart Inference Engine (`ChartSpec`)

### 6.1 Output Contract

```typescript
export type ChartType =
  | 'bar'
  | 'horizontal-bar'
  | 'stacked-bar'
  | 'line'
  | 'area'
  | 'donut'
  | 'scatter';

export type PrimeChartType = 'bar' | 'line' | 'doughnut' | 'scatter';

export type ChartConfidence = 'high' | 'medium';

export type ChartNoticeCode =
  | 'PARTIAL_PAGINATED'    // params: { shown } (no totalRowCount known)
  | 'PARTIAL_WITH_TOTAL'   // params: { start, end, total }
  | 'STORED_PREVIEW'       // params: { shown, total }
  | 'CATEGORY_CAPPED'      // params: { shown, total }
  | 'TIME_POINTS_CAPPED'   // params: { shown, total } (time series > 200 points; keeps latest 200)
  | 'POINTS_CAPPED'        // params: { shown, total } (scatter > 200 points; keeps first 200)
  | 'CHRONOLOGICAL_SORT';  // params: {}

export interface ChartNotice {
  code: ChartNoticeCode;
  params: Record<string, number | string>;
}

export interface ChartSpec {
  defaultType: ChartType;
  allowedTypes: ChartType[];    // Non-empty; controls chart-type pill switcher
  confidence: ChartConfidence;
  autoActivate: boolean;        // True iff Chart tab should open by default

  dimensionCol: ClassifiedColumn | null;      // X-axis / category column (null for scatter)
  seriesPivotCol: ClassifiedColumn | null;    // Optional 2nd category (long-form pivot)
  candidateDimensions: ClassifiedColumn[];    // Pre-validated legal dimensions (>1 enables picker)

  activeMeasures: ClassifiedColumn[];         // Measures plotted by default (1..4)
  candidateMeasures: ClassifiedColumn[];      // All numeric measure columns (powers Measure picker)
  scaleCompatibleAll: boolean;                // True iff all candidateMeasures (2..4) share scale & unit

  maxPlottedItems: number;                    // 20 (vertical/grouped), 25 (horizontal), 200 (line/scatter)
  chronologicallySorted: boolean;             // True if time-series order was reversed/sorted asc
  notices: ChartNotice[];                     // Honest context banners
}
```

### 6.2 Pre-Flight Rejection Guards (Return `null`)

Return `null` (omit `Chart` tab completely) if ANY guard triggers:

| Guard | Condition | Rationale |
|---|---|---|
| **G1 — Empty / scalar** | `!columns.length` OR `rows.length < 2` | Nothing to compare; boundary notices (`0` cols / `0` rows) and 1-row scalars (`NG4`) are cleanly excluded. |
| **G2 — No plottable measure** | Zero columns classified as `measure`, OR every `measure` has `< 2` finite non-null numeric values | Cannot plot a metric without numeric data. *(High row counts are capped honestly via `CATEGORY_CAPPED` / `POINTS_CAPPED` rather than dropping the Chart tab.)* |
| **G3 — Raw entity dump** | `!hasSqlAggregation(result.sql, classified)` AND `identifiers.length >= 1` AND (`columns.length >= 4` OR `temporals.length >= 1`) | Reliably rejects unaggregated listings across any schema—both wide tables (`orders`, `invoices`, `shipments`, `fuel_logs`, `products`) AND 3-column "latest N" timestamp listings (`SELECT order_id, total_amount, ordered_at FROM orders ORDER BY ordered_at DESC LIMIT 50`)—even when a `WHERE` subquery uses `MAX(...)` and even when `schema() === null`. Narrow 2-column Top-N queries without a timestamp (`SELECT order_id, total_amount ... LIMIT 10`) pass cleanly to R4. |

### 6.3 Partial-Data Detection (`isPartial`)

Compute `isPartial` honestly from the currently visible slice without relying on stale history flags or overwritten `rowCount`:

```typescript
const offset = result.pagination?.offset ?? 0;
const hasMore = Boolean(result.pagination?.hasMore);
const total = result.totalRowCount ?? null;
const explicitRowLimit = Boolean(result.pagination?.explicitRowLimit);
const visibleCount = result.rows.length;

// previewTruncated applies ONLY while visible rows are actually fewer than the stored total/rowCount
const effectivePreviewTruncated =
  Boolean(fromHistory && previewTruncated) &&
  (total != null ? visibleCount < total : visibleCount < result.rowCount);

const missingPrefix = offset > 0;
const missingSuffix =
  hasMore || (total != null && total > offset + visibleCount && !explicitRowLimit);

const isPartial = effectivePreviewTruncated || missingPrefix || missingSuffix;
```

Notice mapping when `isPartial === true` (active pagination takes precedence over static history preview):
- If `(hasMore || missingPrefix)` and `total != null` → emit `PARTIAL_WITH_TOTAL` (`{ start: offset + 1, end: offset + visibleCount, total }`).
- Else if `(hasMore || missingPrefix)` → emit `PARTIAL_PAGINATED` (`{ shown: visibleCount }`).
- Else if `effectivePreviewTruncated` → emit `STORED_PREVIEW` (`{ shown: visibleCount, total: total ?? result.rowCount }`).
- Else if `total != null` → emit `PARTIAL_WITH_TOTAL` (`{ start: offset + 1, end: offset + visibleCount, total }`).

### 6.4 Uniqueness, Stop Gate & Shape Matching Rules (First Match Wins)

Define helper `isUniqueKey(rows, cols)`: returns `true` iff every row has a distinct tuple of stringified values across `cols` (treating `null` as a single sentinel bucket `"\0NULL"` so at most one `null` group is valid, matching SQL `GROUP BY`).

Also define schema-agnostic `pickActiveMeasures(measures)`:
- Rank candidate measures strictly by structural signals (zero domain word lists):
  1. Has an explicit semantic unit (`unit.kind !== 'none'`),
  2. `sqlAggFn === 'SUM'` ahead of `COUNT` / `COUNT_DISTINCT` / `AVG` / `MIN` / `MAX` / `null`,
  3. Non-integer continuous values (`!allIntegers`) ahead of integer counts,
  4. Original SQL column order (stable tie-break).
- Check pairwise compatibility across `measures` when `2 <= measures.length <= 4`:
  - Compatible units: both `unit.kind === 'none'`, OR identical `UnitKind` (same `kind`, same `code`/`scale`/`label`).
  - Compatible magnitude: let `maxAbs(m) = max(|minNumber|, |maxNumber|)`; if all `maxAbs > 0`, require `max(maxAbs) / min(maxAbs) <= 10`.
- If compatible → **`activeMeasures = measures.slice(0, 4)`**, `scaleCompatibleAll = true` (all 2–4 compatible measures plot together by default; Measure picker offers `"All metrics"` + individual focus options).
- Otherwise → **`activeMeasures = [rankedMeasures[0]]`**, `scaleCompatibleAll = false` (Measure picker offers single-metric selection only; `"All metrics"` is omitted, honoring D6).

Now evaluate rules strictly in order **R1 → R2 → R3 → Duplicate-Dimension Stop Gate → R4 → R5**:

#### **R1 — Time Series (`temporal` + `measure(s)`)**
- **Condition:** At least one `temporal` column `T` where either:
  - **(R1a — Wide / Single or Multi-Measure):** `isUniqueKey(rows, [T]) === true`; OR
  - **(R1b — Long-form Pivoted Series):** There exists a `category` column `S` with `2 <= S.distinctCount <= 6` and `isUniqueKey(rows, [T, S]) === true` and `measures.length >= 1` (`activeMeasures = [rankedMeasures[0]]`, `seriesPivotCol = S`, `scaleCompatibleAll = false`).
- **Default type:**
  - `'line'` when unique time points `>= 4`.
  - `'bar'` when unique time points `<= 3` (bars compare 2–3 periods more clearly than a sparse 2-point line).
- **Allowed types:**
  - `R1a`: `['line', 'area', 'bar']` (omit `'area'` if multi-series AND any value `< 0` to avoid overlapping negative fills).
  - `R1b`: `['line', 'bar']` + (`'stacked-bar'` iff `activeMeasures[0].isAdditiveMeasure && !activeMeasures[0].hasNegative`).
- **Sorting & point cap:** Sort unique time points chronologically ascending by parsed epoch / period rank (`year`, `YYYY-Q#`, `YYYY-MM`, `YYYY-W#`, `month_of_year 1..12`, ISO timestamp). If input order changed, set `chronologicallySorted = true` and emit `CHRONOLOGICAL_SORT`. If unique time points `> 200`, keep the **latest 200 chronological points** (`sorted.slice(-200)`) so recent periods are preserved, and emit `TIME_POINTS_CAPPED` (`{ shown: 200, total: uniqueTimePoints }`).
- **Confidence:** `'high'` if `unplottedCols === 0 && !isPartial && uniqueTimePoints <= 200`; else `'medium'`.

#### **R2 — Grouped / Pivoted Category (`category` + `seriesCategory` + `measure`)**
- **Condition:** No `R1` match; at least two `category` columns `D` and `S` where `isUniqueKey(rows, [D, S]) === true`, `isUniqueKey(rows, [D]) === false`, `2 <= S.distinctCount <= 6`, `2 <= D.distinctCount <= 25`, and `measures.length >= 1` (`activeMeasures = [rankedMeasures[0]]`, `scaleCompatibleAll = false`).
  - Choose the **higher-cardinality** column as primary dimension `D` and the **lower-cardinality** (2–6) column as series pivot `S` (tie-break: first SQL column is `D`, second is `S`).
- **Default type:** `'horizontal-bar'` if `D.distinctCount > 8 || D.maxLabelLength > 16`; else `'bar'`.
- **Allowed types:** `['bar', 'horizontal-bar']` + (`'stacked-bar'` iff `activeMeasures[0].isAdditiveMeasure && !activeMeasures[0].hasNegative`).
- **Confidence:** `'high'` if `D.distinctCount <= 15 && unplottedCols === 0 && !isPartial`; else `'medium'`.

#### **R3 — Category × Measure(s)**
- **Condition:** At least one `category` column `D` with `isUniqueKey(rows, [D]) === true`.
- **Default type:**
  - `'horizontal-bar'` if ANY of: `rows.length > 8`, `D.maxLabelLength > 16`, or primary measure values are strictly monotonic descending/ascending (ranked Top-N look).
  - `'bar'` otherwise.
- **Allowed types:**
  - Always `['bar', 'horizontal-bar']` (R3 multi-measure is **grouped bar only** — never `'stacked-bar'`, §6.6.3).
  - Add `'donut'` iff `activeMeasures.length === 1 && rows.length >= 2 && rows.length <= 7 && activeMeasures[0].isAdditiveMeasure && !activeMeasures[0].hasNegative && sum > 0`.
- **Display cap:** If `rows.length > maxPlottedItems` (`20` for vertical/grouped bar, `25` for horizontal bar), plot the first `maxPlottedItems` rows in their query order and attach `CATEGORY_CAPPED` (`{ shown: maxPlottedItems, total: rows.length }`).
- **Confidence:** `'high'` if `rows.length <= 25 && unplottedCols === 0 && !isPartial`; else `'medium'`.

#### **Duplicate-Dimension Stop Gate (Explicit — Mandatory Before R4/R5)**
- **Condition:** `temporals.length > 0 || categories.length > 0` (at least one temporal or category column exists, yet none of R1, R2, or R3 matched—i.e., keys repeat without a legal 2–6-cardinality pivot).
- **Result:** **Return `null` immediately.** Never silently aggregate (D4) and never fall through to R4 or R5.

#### **R4 — Ranked Identifier × Measure**
- **Condition:** `temporals.length === 0 && categories.length === 0`; exactly one unique `identifier` column `I` (`isUniqueKey(rows, [I]) === true`) with `2 <= rows.length <= 25` and `measures.length >= 1` (e.g., unaggregated Top-N `SELECT order_id, total_amount ... LIMIT 10`).
- **Default type:** `'horizontal-bar'`.
- **Allowed types:** `['horizontal-bar', 'bar']`.
- **Confidence:** `'high'` if `explicitRowLimit && unplottedCols === 0 && !isPartial`; else `'medium'`.

#### **R5 — Two-Measure Correlation (`scatter`)**
- **Condition:** `temporals.length === 0 && categories.length === 0`; `measures.length >= 2` with `rows.length >= 3`; first two measures both have non-zero variance (`min !== max`). If `rows.length > 200`, plot the first `200` points and emit `POINTS_CAPPED`.
- **Default type:** `'scatter'`.
- **Allowed types:** `['scatter']`.
- **Confidence:** `'medium'` (opens on `Table`, `Chart` tab available in 1 click).

#### **Auto-Activation Rule (`autoActivate`)**
```typescript
const autoActivate = spec.confidence === 'high' && !isPartial;
```

### 6.5 Worked Truth Table (Multi-Schema: `freight_ops`, `retail_demo`, Schema-less & Arabic)

| Schema / Context | Question / SQL Shape | Columns & Rows | Rule Hit & Inferred `ChartSpec` | Auto-open `Chart`? |
|---|---|---|---|---|
| `freight_ops` **or** `schema=null` | *"Shipments by hub code"* (`SELECT h.hub_code, COUNT(*) AS shipments ... GROUP BY h.hub_code`, 30 hubs) | `[hub_code, shipments]` · 30 rows | `hub_code` is `category`, `sqlAggFn='COUNT'` (additive) → `R3` · `horizontal-bar`, `CATEGORY_CAPPED(25/30)` | **No** (`medium`: 30 > 25) |
| `freight_ops` **or** `schema=null` | *"Paid freight gross by country ISO code"* (`SELECT c.iso_code, SUM(i.total_amount) AS gross ... GROUP BY c.iso_code`) | `[iso_code, gross]` · 3 rows | `iso_code` is `category` (not ID), `sqlAggFn='SUM'` (additive) → `R3` · `bar`, allowed: `[bar, horizontal-bar, donut]` | **Yes** (`high`) |
| Any / `schema=null` | *"Weight shipped by hub"* (`SELECT h.hub_code, SUM(s.weight_kg) AS weight_kg ... GROUP BY h.hub_code`) | `[hub_code, weight_kg]` · 5 rows | `sqlAggFn='SUM'` → `isAdditiveMeasure=true` (zero retail words, no schema!) → `R3`, allowed includes `'donut'` | **Yes** (`high`) |
| `schema=null` (bare JDBC) | *"Shipments per city"* (`[city_name, shipment_count]`, no `schema()`, no `unit`, no `pk`) | `[city_name, shipment_count]` · 5 rows | Classifies purely from JDBC `typeName` + values → `R3` · `bar`/`horizontal-bar` | **Yes** (`high`) |
| `freight_ops` (verified query #3) | *"Which hubs handled delivered shipments?"* (`SELECT h.hub_name, COUNT(DISTINCT s.shipment_id) AS shipment_count ... GROUP BY h.hub_name ORDER BY shipment_count DESC`) | `[hub_name, shipment_count]` · 6 rows | `sqlAggFn='COUNT_DISTINCT'` → `isAdditiveMeasure=false` (prevents double-counting multi-leg shipments) → `R3` · `horizontal-bar`, allowed: `[bar, horizontal-bar]` (**no donut**) | **Yes** (`high`) |
| `freight_ops` | *"Annual depreciation by period year"* (`SELECT period_year, SUM(amount) AS total_dep ... GROUP BY period_year`) | `[period_year, total_dep]` · 3 rows | `period_year` is `temporal('year')` → `R1a` · `bar` (≤ 3 points, chronological even in RTL!), allowed: `[line, area, bar]` | **Yes** (`high`) |
| `freight_ops` **or** `schema=null` | *"Latest 50 fuel logs"* (`SELECT fuel_log_id, vehicle_id, liters, logged_on FROM fuel_logs LIMIT 50`) | `[fuel_log_id, vehicle_id, liters, logged_on]` · 50 rows | `G3` → `null` (`hasSqlAggregation=false`, `identifiers=2`, `columns=4 >= 4`) | No (`Chart` tab hidden) |
| `retail_demo` | *"What is total completed revenue in Cairo?"* (`1×1`) | `[total_revenue]` · 1 row | `G1` → `null` (scalar) | No (`Chart` tab hidden) |
| `retail_demo` | *"Total completed revenue by city"* (`GROUP BY c.city ORDER BY total_revenue DESC`) | `[city, total_revenue]` · 4 rows | `R3` · `horizontal-bar`, unit=`generic_currency`, `sqlAggFn='SUM'`, allowed: `[bar, horizontal-bar, donut]` | **Yes** (`high`) |
| `retail_demo` | *"Monthly completed revenue for 2026"* (`GROUP BY month ORDER BY month DESC`) | `[month, revenue]` · 12 rows | `R1a` · `line` (sorted asc + `CHRONOLOGICAL_SORT`), allowed: `[line, area, bar]` | **Yes** (`high`) |
| `retail_demo` | *"Revenue by city and order status"* (`GROUP BY c.city, o.status`) | `[city, status, revenue]` · 12 rows | `R2` · grouped `bar`, `D=city`, `S=status`, allowed: `[bar, horizontal-bar, stacked-bar]` | **Yes** (`high`) |
| `retail_demo` | *"Orders and revenue by category"* (`GROUP BY p.category`) | `[category, order_count, revenue]` · 3 rows | `R3` · `bar`, `activeMeasures=[revenue]` (unit + `SUM` outrank `COUNT`, `scaleCompatibleAll=false`), picker=`[revenue, order_count]` | **Yes** (`high`, `unplottedCols=0`) |
| `retail_demo` | *"Average unit price by category"* (`SELECT p.category, AVG(p.unit_price) AS avg_price ... GROUP BY p.category`) | `[category, avg_price]` · 3 rows | `sqlAggFn='AVG'` → `isAdditiveMeasure=false` → `R3` · `bar`, allowed: `[bar, horizontal-bar]` (**no donut**) | **Yes** (`high`) |
| `retail_demo` | *"Top 10 products with SKU and revenue"* (`SELECT sku, product_name, SUM(...) GROUP BY sku, product_name LIMIT 10`) | `[sku, product_name, revenue]` · 10 rows | Both `sku` and `product_name` are `category`; `unplottedCols=1` (unused 2nd category), Group-by picker lets user swap `sku`/`product_name` | **No** (`medium`, opens on `Table`) |
| `retail_demo` | *"Show the latest 50 orders"* (`SELECT order_id, customer_id, status, total_amount, ordered_at FROM orders LIMIT 50`) | `[order_id, customer_id, status, total_amount, ordered_at]` · 50 rows | `G3` → `null` (`hasSqlAggregation=false`, `identifiers=2`, `columns=5 >= 4`) | No (`Chart` tab hidden) |
| Any schema | *"Latest 50 orders (3-col)"* (`SELECT order_id, total_amount, ordered_at FROM orders ORDER BY ordered_at DESC LIMIT 50`, with or without `WHERE ordered_at >= (SELECT MAX(...) ...)`) | `[order_id, total_amount, ordered_at]` · 50 rows | `G3` → `null` (outer `hasSqlAggregation=false`, `identifiers=1`, `temporals=1`) | No (`Chart` tab hidden) |
| Any schema | *"Amount by customer_id and status"* (`SELECT customer_id, status, SUM(amount) FROM orders GROUP BY customer_id, status`) | `[customer_id, status, amount]` · 40 rows | `status` exists (`categories=1`), so `customer_id` is **not** promoted; `status` repeats → **Stop Gate** → `null` | No (`Chart` tab hidden) |
| `freight_ops` **or** `schema=null` | *"Shipments by origin_hub_id"* (`SELECT origin_hub_id, COUNT(*) AS shipments FROM shipments GROUP BY origin_hub_id`, 30 hubs) | `[origin_hub_id, shipments]` · 30 rows | Sole non-measure unique ID on aggregated query → promoted to `category` → `R3` · `horizontal-bar`, `CATEGORY_CAPPED(25/30)` | **No** (`medium`: 30 > 25) |
| Any schema | *Long time series (>200 days)* (`SELECT day, SUM(amount) ... GROUP BY day`, 365 rows) | `[day, amount]` · 365 rows | `R1a` · `line`, sorted asc, plots `slice(-200)` (latest 200 days) + `TIME_POINTS_CAPPED(200/365)` | **No** (`medium`: 365 > 200) |
| Any schema | *Duplicate category rows without pivot* (`[city, metric]`, two `"Cairo"` rows) | `[city, metric]` · 5 rows | **Stop Gate** → `null` (R1–R3 miss, blocked before R4/R5) | No (`Chart` tab hidden) |
| Any schema | *"Top 10 largest orders"* (`SELECT order_id, total_amount FROM orders ORDER BY total_amount DESC LIMIT 10`, `explicitRowLimit=true`) | `[order_id, total_amount]` · 10 rows | `R4` · `horizontal-bar` (`columns=2 < 4` passes G3, `explicitRowLimit=true`) | **Yes** (`high`) |
| Arabic-aliased SQL | `SELECT الدولة, SUM(الوزن) AS الوزن FROM الشحنات GROUP BY الدولة` (4 rows, `schema=null`) | `[الدولة, الوزن]` · 4 rows | `الدولة` is `category`, `sqlAggFn='SUM'` → `isAdditiveMeasure=true` → `R3` · `bar`/`horizontal-bar`, allowed includes `'donut'` | **Yes** (`high`) |

### 6.6 Normative Invariants & Edge-Case Specifications

To keep golden fixtures (§11) unambiguous, every inference edge case follows these five exact formulas:

1. **`unplottedCols` formula:**
   ```typescript
   const accounted = new Set<string>([
     ...(dimensionCol ? [dimensionCol.name] : []),
     ...(seriesPivotCol ? [seriesPivotCol.name] : []),
     ...candidateMeasures.slice(0, 4).map(m => m.name)
   ]);
   const unplottedCols = classified.filter(
     c => c.role !== 'empty' && !accounted.has(c.name)
   ).length;
   ```
   - Empty columns do not penalize confidence.
   - Measures selectable via the Measure picker (up to 4) are accounted for (so `(category, order_count, revenue)` has `unplottedCols === 0`).
   - Extra `identifier`, extra `long_text`, an extra unpivoted `category` (e.g., `sku` alongside `product_name`), or 5th+ measures count in `unplottedCols` → `confidence = 'medium'` (opens on `Table` so user-requested columns remain immediately visible, with `Chart` 1 click away).
2. **Duplicate-Dimension Stop Gate:** Any result with `temporals.length > 0 || categories.length > 0` that fails R1, R2, and R3 MUST return `null` without trying R4 or R5.
3. **Additive-Measure Eligibility (`isAdditiveMeasure`, SQL-first — gates Donut and Stacked Bar):**
   - **Rule 1 (Hard exclusion):** If `col.unit.kind === 'percent'` → **`false`**.
   - **Rule 2 (Authoritative SQL aggregate function — domain- & language-agnostic):**
     - If `col.sqlAggFn === 'SUM' || col.sqlAggFn === 'COUNT'` → **`true`** (works for `SUM(weight_kg) AS weight_kg`, `SUM(liters) AS liters`, `COUNT(*) AS shipments`, `SUM(الوزن) AS الوزن`).
     - If `col.sqlAggFn !== null` (`'COUNT_DISTINCT'`, `'AVG'`, `'MIN'`, `'MAX'`, `'MEDIAN'`, `'STDDEV'`, `'VARIANCE'`) → **`false`** (never sums distinct counts across overlapping groups or sums averages/min/max).
   - **Rule 3 (Fallback ONLY when `col.sqlAggFn === null` — e.g., SQL parse bailed on CTE/CASE or SQL unavailable):**
     - `false` if `col.name` matches non-additive patterns: `/(^|_)(avg|average|mean|median|min|max|rate|ratio|pct|percent|percentage|score|rating|price|unit_price|stddev|variance)(_|$)/i`.
     - `true` iff `col.name` matches generic aggregate-noun patterns: `/(^|_)(sum|total|count|cnt|qty|quantity|volume)(_|$)/i`.
   - Stacked Bar is ONLY offered on R1b / R2 pivoted series (`seriesPivotCol !== null`) when `isAdditiveMeasure && !hasNegative`. R3 multi-measure offers grouped bar only.
4. **Dimension Switching (`candidateDimensions`):**
   - `candidateDimensions` is pre-filtered during inference to ONLY include `temporal` or `category` columns that individually satisfy `isUniqueKey(rows, [col]) === true` (or form a legal R1b/R2 pair with the active `seriesPivotCol`).
   - When multiple unique categories exist (e.g., `[sku, product_name]`), pick the first SQL column by default (or non-code/longer-label? Keep deterministic SQL column order — zero name heuristics!) and populate `candidateDimensions` so the user can switch in one click.
   - When the user picks a different dimension from the dropdown, re-run R1–R3 with that pinned dimension. If a subsequent `Load next` update makes the overridden dimension non-unique, clear the override and fall back cleanly to the freshly inferred `spec.dimensionCol` (never falling through to R5 scatter).
5. **Measure Switching & `"All metrics"` (`chart.allMeasures`):**
   - When `candidateMeasures.length > 1` and `seriesPivotCol === null`:
     - If `scaleCompatibleAll === true`: Measure picker options are `["All metrics", ...candidateMeasures.slice(0, 4)]` (default `"All metrics"`). Selecting an individual metric focuses the chart on that single series (and dynamically recalculates Donut eligibility for that metric).
     - If `scaleCompatibleAll === false`: Measure picker omits `"All metrics"` completely and offers single-metric selection across `candidateMeasures` (default `activeMeasures[0]`).

---

## 7. PrimeNG `p-chart` & Chart.js Visual, Interaction & RTL Specification

### 7.1 Dependency & Bundle Budget

Add `chart.js` (`^4.4.0`, matching PrimeNG 20's `chart.js/auto` import in [`primeng-chart.mjs:4`](../nabeh-spring-boot-starter/src/main/webapp/node_modules/primeng/fesm2022/primeng-chart.mjs#L4)) to [`package.json`](../nabeh-spring-boot-starter/src/main/webapp/package.json):

```json
"chart.js": "^4.4.0"
```

- **No date adapter (`chartjs-adapter-date-fns` / `luxon`) required:** Nabeh formats temporal buckets (`day`, `month`, `quarter`, `year`, `week`, `month_of_year`, `datetime`) deterministically via `LayoutService.formatDateTime` into clean localized labels, keeping bundle weight down and guaranteeing consistent `nu-latn` Arabic/English formatting.
- **Zero initial-bundle impact:** `AssistantMessageComponent` mounts `<nabeh-result-chart>` strictly inside Angular 20's `@defer (when tab() === 'chart')` and never references `ResultChartComponent` in TypeScript class code (§8.1), placing `ResultChartComponent`, `ChartModule`, and `chart.js/auto` (~65 KB gzipped) into a separate lazy chunk loaded only when a chart is rendered.

### 7.2 Chart Type → PrimeNG `p-chart` Mapping

| `ChartType` | `<p-chart [type]>` | Key Chart.js `options` / `dataset` settings |
|---|---|---|
| `'bar'` | `'bar'` | `indexAxis: 'x'`, `scales.y.beginAtZero: true`, `borderRadius: 6`, `maxBarThickness: 44` |
| `'horizontal-bar'` | `'bar'` | `indexAxis: 'y'`, `scales.x.beginAtZero: true`, `borderRadius: 6`, `maxBarThickness: 28` |
| `'stacked-bar'` | `'bar'` | `indexAxis: 'x'`, `scales.x.stacked: true`, `scales.y.stacked: true`, `scales.y.beginAtZero: true` |
| `'line'` | `'line'` | `fill: false`, `tension: 0.25`, `spanGaps: false`, `borderWidth: 2`, `pointRadius: rows <= 24 ? 3.5 : 0`, `pointHoverRadius: 5.5` |
| `'area'` | `'line'` | `fill: 'origin'`, `tension: 0.25`, `spanGaps: false`, `borderWidth: 2`, translucent `backgroundColor` (alpha `0.15`), `scales.y.beginAtZero: true` |
| `'donut'` | `'doughnut'` | `cutout: '64%'`, `borderWidth: 2`, `borderColor: surfaceColor`, center-total inline plugin (§7.4) |
| `'scatter'` | `'scatter'` | `data: [{ x, y, _label }]`, `pointRadius: 4.5`, `pointHoverRadius: 6.5`, linear `x` and `y` scales |

**`UIChart` remount & resize rules (D9):**
- Because PrimeNG 20's `UIChart.type` and `UIChart.plugins` inputs do not call `reinit()`, key `<p-chart>` by `primeChartType()`:

```html
<div class="chart-canvas-wrap" [style.height]="chartHeight()">
  @for (pt of [primeChartType()]; track pt) {
    <p-chart
      #primeChart
      [type]="pt"
      [data]="chartView().data"
      [options]="chartView().options"
      [plugins]="chartPlugins()"
      height="100%"
      [responsive]="true"
      [ariaLabel]="ariaSummary()"
      [ariaLabelledBy]="captionId">
    </p-chart>
  }
</div>
```

- Placing the dynamic height on `.chart-canvas-wrap` while setting `height="100%"` + `maintainAspectRatio: false` lets Chart.js's internal `ResizeObserver` track height/width changes smoothly, AND an `effect()` on `expanded()` schedules `primeChart()?.chart?.resize()` after layout settle (`requestAnimationFrame` + `220 ms` post-CSS-transition) so Expand/Collapse never leaves a clipped canvas.

### 7.3 Theme Tokens & Reactive Canvas Palette

Define an 8-color, WCAG ≥ 4:1 contrast (verified against `#ffffff` in light mode and `#111827` in dark mode) series palette in [`styles.scss`](../nabeh-spring-boot-starter/src/main/webapp/src/styles.scss#L140-L220) alongside existing `--nb-*` tokens:

```scss
:root {
  --nb-chart-1: #4f46e5; // Indigo 600 (6.3:1 on #fff, matches --nb-primary)
  --nb-chart-2: #0f766e; // Teal 700   (5.5:1 on #fff)
  --nb-chart-3: #b45309; // Amber 700  (5.0:1 on #fff, matches --nb-warn)
  --nb-chart-4: #be123c; // Rose 700   (6.5:1 on #fff)
  --nb-chart-5: #0369a1; // Sky 700    (5.9:1 on #fff)
  --nb-chart-6: #6d28d9; // Violet 700 (7.5:1 on #fff)
  --nb-chart-7: #15803d; // Green 700  (5.0:1 on #fff, matches --nb-ok)
  --nb-chart-8: #475569; // Slate 600  (7.6:1 on #fff)
  --nb-chart-grid: #e2e8f0;
  --nb-chart-axis: #cbd5e1;
  --nb-chart-neg: #b91c1c; // Red 700  (6.5:1 on #fff, matches --nb-err)
}

[data-bs-theme="dark"], .app-dark {
  --nb-chart-1: #818cf8; // Indigo 400 (6.4:1 on #111827, matches dark --nb-primary)
  --nb-chart-2: #2dd4bf; // Teal 400   (10.5:1 on #111827)
  --nb-chart-3: #fbbf24; // Amber 400  (11.3:1 on #111827)
  --nb-chart-4: #fb7185; // Rose 400   (6.7:1 on #111827)
  --nb-chart-5: #38bdf8; // Sky 400    (9.4:1 on #111827)
  --nb-chart-6: #a78bfa; // Violet 400 (6.6:1 on #111827)
  --nb-chart-7: #4ade80; // Green 400  (10.7:1 on #111827)
  --nb-chart-8: #94a3b8; // Slate 400  (6.5:1 on #111827)
  --nb-chart-grid: #253047;
  --nb-chart-axis: #384664;
  --nb-chart-neg: #f87171; // Red 400  (6.7:1 on #111827)
}
```

**Resolving tokens for Canvas 2D:** `chart-config-builder.ts` reads concrete hex/rgb strings via `readChartPalette()` (`getComputedStyle(document.documentElement)`) inside a `computed()` that explicitly tracks `this.themeService.currentTheme()` ([`theme.service.ts:10`](../nabeh-spring-boot-starter/src/main/webapp/src/app/core/services/theme.service.ts#L10)). Toggling Light ↔ Dark mode immediately recomputes `data` and `options` with resolved colors, repainting every visible chart in one frame.

### 7.4 Card Chrome, Compact Sub-Toolbar & Chart.js Plugins

Inside `.result` ([`assistant-message.component.html`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/assistant-message/assistant-message.component.html#L57-L137)):

```text
┌────────────────────────────────────────────────────────────────────────────┐
│ [ 📊 Chart ] [ ⊞ Table 4 ] [ </> SQL MYSQL ] [ ∿ Trace 142ms ]   [↓ Export ▾] [⤢] │
├────────────────────────────────────────────────────────────────────────────┤
│  (Bar | H-Bar | Donut)                             [ total_revenue ▾ ]     │  ← 36px sub-toolbar (omitted if all single-option)
│  ℹ Showing first 20 of 50 categories — switch to Table to view all.        │  ← Optional 1-line notice strip
│                                                                            │
│   <p-chart> (Chart.js canvas: responsive, crisp retina DPR, interactive    │
│              hover tooltip, clickable legend, RTL-aware scales)            │
│                                                                            │
├────────────────────────────────────────────────────────────────────────────┤
│ 4 of 4 rows                                               [ Run full report ] │
└────────────────────────────────────────────────────────────────────────────┘
```

- **Sub-toolbar minimalism:** Hide the chart-type segmented toggle (`.nb-seg`, [`styles.scss:382`](../nabeh-spring-boot-starter/src/main/webapp/src/styles.scss#L382)) if `allowedTypes.length <= 1`. Hide the Measure dropdown if `candidateMeasures.length <= 1`. Hide the Dimension dropdown if `candidateDimensions.length <= 1`. If all three are single-option, omit the sub-toolbar completely.
- **Responsive height on `.chart-canvas-wrap`:**
  - Compact card (`expanded() === false`): `'300px'` for vertical bar / line / area / donut / scatter; dynamic `clamp(200px, rows * 32 + 64px, 420px)` for horizontal bar.
  - Expanded card (`expanded() === true`): `'440px'` (up to `'560px'` for 20+ horizontal bars).
- **Zero-baseline & negative values (division-by-zero safe):**
  - `bar`, `horizontal-bar`, `stacked-bar`, `area`: `beginAtZero: true`. Single-series negative bars use `--nb-chart-neg`; zero gridline renders thicker (`lineWidth: ctx => ctx.tick?.value === 0 ? 1.5 : 1`, `color: ctx => ctx.tick?.value === 0 ? palette.axis : palette.grid`).
  - `line`:
    ```typescript
    const beginAtZero =
      (minVal >= 0 && (maxVal === 0 || minVal < maxVal * 0.65)) ||
      (maxVal <= 0 && (minVal === 0 || Math.abs(maxVal) < Math.abs(minVal) * 0.65));
    ```
  - `line` / `area` null handling: keep `null` values verbatim in `dataset.data` with `spanGaps: false` so Chart.js breaks the line honestly instead of plotting `0`.
- **Donut center-total inline plugin (~18 LOC):** Passed via `[plugins]` ONLY when `effectiveType() === 'donut'`. In `afterDraw(chart)`, sums only visible slices (`chart.getDataVisibility(i)`), draws the compact formatted total (`nu-latn`, bold `--nb-text`) and localized `"Total"` / unit subtitle (`--nb-muted`) centered inside the doughnut cutout.
- **Reduced motion:** When `window.matchMedia('(prefers-reduced-motion: reduce)').matches` is true, set `options.animation = false`; otherwise `options.animation = { duration: 220 }`.

### 7.5 Formatting & Label Rules

- **Numbers:** Every `scales.*.ticks.callback` and `plugins.tooltip.callbacks.label` formats values via `LayoutService.formatLocale()` with `numberingSystem: 'latn'` (enforcing [`multilingual-i18n.md`](multilingual-i18n.md) FR4):
  - **Axis ticks:** `Intl.NumberFormat(formatLocale, { notation: 'compact', maximumFractionDigits: 1, numberingSystem: 'latn' })` (e.g., `12.5K`, `1.4M`). For `{ kind: 'percent', scale: '0_to_1' }`, multiply by `100` and append `%` (or use `style: 'percent'`); for `{ kind: 'percent', scale: '0_to_100' }`, append `%`. Display ISO currency code or suffix once in the value-axis title (`scales.y.title.text` / `scales.x.title.text`) rather than repeating on every tick.
  - **Tooltips & Donut center:** Full precision grouping (`1,245,678.50`), ISO currency via `style: 'currency'` when `{ kind: 'iso_currency' }`, 2 fraction digits for `{ kind: 'generic_currency' }` (no fake `$`), `{ kind: 'percent', scale: '0_to_1' }` formatted via `style: 'percent', maximumFractionDigits: 1`, `{ kind: 'percent', scale: '0_to_100' }` formatted with `%` suffix, space + suffix for `{ kind: 'suffix' }`. Donut and Stacked Bar tooltips also append percentage share (`34.2%`).
  - **Long category tick truncation:** Truncate rendered axis labels past 18 chars (`label.slice(0, 17) + '…'`) while `tooltip.callbacks.title` always returns the full untruncated database value.
- **Temporal labels:** Format `day` / `datetime` via `LayoutService.formatDateTime` (`month: 'short', day: 'numeric'` within one year, adding `year: 'numeric'` across years; `HH:mm` when span ≤ 48h). Format `YYYY-MM` via localized short month + year (`Jan 2026` / `يناير 2026`).
- **Tooltip interaction mode:** `interaction: { mode: 'index', intersect: false }` for `line`/`area`; `{ mode: 'nearest', intersect: true }` for `bar`/`horizontal-bar`/`donut`/`scatter`.

### 7.6 RTL (`dir="rtl"`) Configuration in Chart.js v4

All RTL behavior is driven reactively from `isRtl = layout.direction() === 'rtl'` and **`isTemporalDimension = spec.dimensionCol?.role === 'temporal'`** (branching on dimension role, NOT chart type, so 2–3 point temporal bar charts stay chronological!):

| Chart Shape | LTR (`dir="ltr"`) | RTL (`dir="rtl"`) |
|---|---|---|
| **Horizontal Bar** (`indexAxis: 'y'`) | `scales.y.position: 'left'`, `scales.x.reverse: false` (labels on left, bars grow left → right). | `scales.y.position: 'right'`, `scales.x.reverse: true` (labels on **right**, bars grow **right → left**). |
| **Categorical Vertical Bar / Grouped / Stacked** (`!isTemporalDimension`) | `scales.y.position: 'left'`, `scales.x.reverse: false` (rank #1 on left). | `scales.y.position: 'right'`, `scales.x.reverse: true` (Y-axis on **right**, rank #1 on **right**). |
| **Time Series (`isTemporalDimension` — line, area, OR temporal bar/stacked)** | `scales.y.position: 'left'`, `scales.x.reverse: false` (chronological left → right). | `scales.y.position: 'right'`, `scales.x.reverse: false` (time stays chronological **left → right**; Y-axis on **right**, next to the latest point). |
| **Donut** (`type: 'doughnut'`) | Legend `position: 'right'` (desktop) / `'bottom'` (mobile), `rtl: false`. | Legend `position: 'left'` (desktop) / `'bottom'` (mobile), `rtl: true`, `textDirection: 'rtl'`. |
| **Scatter** | `scales.y.position: 'left'`, `scales.x.reverse: false`. | `scales.y.position: 'left'`, `scales.x.reverse: false` (standard Cartesian convention; D10). |
| **Tooltips & Legend** | `rtl: false`, `textDirection: 'ltr'`. | `rtl: true`, `textDirection: 'rtl'`, font `var(--nabeh-font-sans)`. |

---

## 8. Integration with `AssistantMessageComponent`, Pagination, Filtering & History

### 8.1 `AssistantMessageComponent` Changes & `@defer` Chunk-Split Guard

In [`assistant-message.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/assistant-message/assistant-message.component.ts):

1. Widen `type ResultTab = 'chart' | 'table' | 'sql' | 'trace';`.
2. **Strict `@defer` code-split rule:**
   - Import standalone `ResultChartComponent` directly from its own module file (`'../result-chart/result-chart.component'`, **never** via a barrel `index.ts` re-export) and include it in `@Component({ imports: [..., ResultChartComponent] })` (required by Angular's template compiler).
   - Reference `<nabeh-result-chart #resultChart>` **ONLY** inside `@defer (when tab() === 'chart')` in `assistant-message.component.html`.
   - **NEVER** reference `ResultChartComponent` in TypeScript class code (e.g., **do NOT write `@ViewChild(ResultChartComponent)`**, which creates a runtime ES module import that defeats `@defer` chunking!). Instead query via template ref typed against the zero-dependency interface in `chart.models.ts`:
     ```typescript
     @ViewChild('resultChart') resultChart?: ChartExportHandle;
     ```
3. Add signals/computeds:
   - `readonly chartSpec = computed<ChartSpec | null>(...)` deriving purely from `this._message()` and `this.schemaService.schema()` (gracefully accepting `schema() === null` and re-enriching units/PKs when the schema arrives).
   - Track `private userPickedTab = false;` and `private activeMessageId: string | null = null;` inside the `message` input setter (resetting `userPickedTab = false` and per-message chart overrides only when `value.id !== this.activeMessageId` so pagination updates on the *same* message preserve user selections!).
   - Lift optional user override signals (`chartTypeOverride`, `chartMeasureOverride`, `chartDimensionOverride`) onto `AssistantMessageComponent` so switching `Chart → SQL → Chart` retains user choices.
   - Sync default tab when `!userPickedTab`: if `chartSpec()?.autoActivate` → `this.tab.set('chart')`; if `this.tab() === 'chart' && !chartSpec()` → fall back to `'table'`.
   - Clicking any segmented tab button calls `selectTab(next: ResultTab)` which sets `this.userPickedTab = true; this.tab.set(next);`.
4. **Header & Template (`assistant-message.component.html`)**:
   - Render the `Chart` tab button inside `.segmented-tabs` wrapped in `@if (chartSpec())` BEFORE `Table`.
   - Replace hardcoded `"Table"`, `"SQL"`, `"Trace"` text with Transloco keys (`common.tabChart`, `common.tabTable`, `common.tabSql`, `common.tabTrace`).
   - Change `Trace` icon from `<i class="pi pi-chart-line">` to `<nabeh-icon name="pulse"></nabeh-icon>` ([`icon.component.ts:34`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/icon/icon.component.ts#L34)) and use `<i class="pi pi-chart-bar">` on `Chart`.
   - Mount `<nabeh-result-chart #resultChart>` inside `<div role="tabpanel" [hidden]="tab() !== 'chart'">` using `@defer (when tab() === 'chart')` with a matching-height loading placeholder while the lazy chunk loads on first visit.

### 8.2 Lifecycle Matrix

| Lifecycle Event | Behavior |
|---|---|
| **Live SSE `result` arrives (before or after `schema()` loads)** | `chartSpec()` runs synchronously (`< 2 ms`) whether `schema()` is loaded or `null`. High-confidence complete result opens on `Chart`; if `schema()` resolves later, units/PKs re-enrich reactively without stealing the user's chosen tab. |
| **Streaming in progress** | Result card does not exist yet; zero chart work runs during `STARTING`/`PLAN`/`EXECUTE`. |
| **Pagination (`Load next` / `Previous` / jump)** (`ChatService.loadPage`) | `ChatService.loadPage` appends on `Load next`, prepends on contiguous `Previous`, and replaces `rows` on non-contiguous jumps. `message.id` is unchanged; `chartSpec()` re-infers against the currently visible `result.rows` slice. User's active tab is preserved; if visible points exceed `maxPlottedItems`, the chart caps plotted points with `CATEGORY_CAPPED` / `POINTS_CAPPED` rather than dropping the `Chart` tab. |
| **Table search filter (`tableFilter`)** | Scoped to `Table` tab only (D8). `search-wrap` button continues to show only when `tab() === 'table'`. |
| **Opening stored chat history** (`ChatService.openChat`) | `ChatHistoryController` returns stored `columns` (with `typeName`) and `rows`. Works identically; when `effectivePreviewTruncated` is true, `isPartial` is `true`, so card opens on `Table` and `Chart` shows `STORED_PREVIEW`. |
| **Expand / Collapse card** (`expanded()`) | `.chart-canvas-wrap` height updates (`300px` ↔ `440px`) and `ResultChartComponent` invokes `chart.resize()` after layout/CSS transition settles. |
| **Switch Theme or Language** | `ThemeService.currentTheme()` / `LayoutService.direction()` / `formatLocale()` signals trigger `chartView` recomputation → `p-chart` `reinit()` repaints immediately. |
| **Regenerate / Generate explanation** | `regenerateAnswer` updates the message with a fresh `QueryResult`; `chartSpec()` recomputes cleanly from the refreshed result. |

---

## 9. Export (PNG) & Accessibility

### 9.1 Client-Side Chart PNG Export (`ChartExportService`)

Extend `exportItems` in [`assistant-message.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/assistant-message/assistant-message.component.ts#L455-L485): when `chartSpec()` is non-null and `tab() === 'chart'`, add:

- **`Chart image (PNG)`** (`pi pi-image`) → invokes `this.resultChart?.exportPng()`.

**Export pipeline (honest, crisp in both light & dark modes):**
1. Obtain the live `<canvas>` element from `ResultChartComponent` (`primeChart.getCanvas()`).
2. Create an offscreen `<canvas>` of the exact backing pixel dimensions (`src.width + 2 * pad`, `src.height + 2 * pad` — already scaled to `window.devicePixelRatio` by Chart.js, with a 16 px logical padding margin scaled by DPR).
3. Fill the offscreen canvas with the resolved `--nb-surface` background color (`#ffffff` in light mode, `#111827` in dark mode) — avoiding the classic Chart.js transparent-PNG trap where dark-mode light labels vanish on white viewers.
4. `ctx.drawImage(src, pad, pad)` → `offscreen.toBlob(..., 'image/png')` → download as `nabeh-chart-YYYYMMDD-HHmmss.png` and revoke the object URL in `finally`.

### 9.2 Accessibility (WCAG 2.1 AA)

- Wrap `<p-chart>` in `<figure class="nb-chart-figure">` with `<figcaption [id]="captionId" class="nb-sr-only">` summarizing chart type, axes, point count, and optional unit (via `chart.ariaSummary` / `chart.ariaSummaryWithUnit`).
- Bind PrimeNG `UIChart`'s `[ariaLabel]="ariaSummary()"` and `[ariaLabelledBy]="captionId"` directly onto the rendered `<canvas role="img">` ([`primeng-chart.mjs:184-187`](../nabeh-spring-boot-starter/src/main/webapp/node_modules/primeng/fesm2022/primeng-chart.mjs#L184-L187)).
- All chart-type toggle buttons and Measure/Dimension selectors are native focusable controls with localized `aria-label` / `aria-pressed` attributes.
- Respect `prefers-reduced-motion: reduce` by setting `options.animation = false`.
- The sibling **`Table`** tab is always one click away as the full keyboard-navigable tabular equivalent.

---

## 10. i18n Keys & Localization

Following [`multilingual-i18n.md`](multilingual-i18n.md), all new user-facing strings live in the canonical shared catalogs ([`en.json`](../nabeh-core/src/main/resources/nabeh/i18n/messages/en.json) and [`ar.json`](../nabeh-core/src/main/resources/nabeh/i18n/messages/ar.json)) using ICU MessageFormat 1. Every `ChartNoticeCode` in §6.1 maps 1-to-1 to a catalog key below:

| Key | English (`en.json`) | Arabic (`ar.json`) |
|---|---|---|
| `common.tabChart` | `Chart` | `رسم بياني` |
| `common.tabTable` | `Table` | `جدول` |
| `common.tabSql` | `SQL` | `SQL` |
| `common.tabTrace` | `Trace` | `تتبّع` |
| `common.downloadChartPng` | `Chart image (PNG)` | `صورة الرسم البياني (PNG)` |
| `chart.typeBar` | `Bar` | `أعمدة` |
| `chart.typeHorizontalBar` | `Horizontal` | `أفقي` |
| `chart.typeStackedBar` | `Stacked` | `مكدّس` |
| `chart.typeLine` | `Line` | `خطي` |
| `chart.typeArea` | `Area` | `مساحي` |
| `chart.typeDonut` | `Donut` | `دائري` |
| `chart.typeScatter` | `Scatter` | `نقطي` |
| `chart.measureLabel` | `Metric` | `المقياس` |
| `chart.allMeasures` | `All metrics` | `كل المقاييس` |
| `chart.dimensionLabel` | `Group by` | `تجميع حسب` |
| `chart.total` | `Total` | `الإجمالي` |
| `chart.nullLabel` | `(empty)` | `(فارغ)` |
| `chart.noticePartialPaginated` | `Plotted from {shown, plural, one {# loaded row} other {# loaded rows}} (more rows available) — run a full report or narrow the query for complete totals.` | `مرسوم من {shown, plural, zero {لا صفوف محمّلة} one {صف واحد محمّل} two {صفّين محمّلين} few {# صفوف محمّلة} many {# صفاً محمّلاً} other {# صف محمّل}} (توجد صفوف إضافية) — شغّل تقريراً كاملاً أو ضيّق الاستعلام لإجماليات كاملة.` |
| `chart.noticePartialWithTotal` | `Plotted from rows {start}–{end} of {total}.` | `مرسوم من الصفوف {start}–{end} من أصل {total}.` |
| `chart.noticeStoredPreview` | `Plotted from stored preview ({shown} of {total} rows).` | `مرسوم من المعاينة المحفوظة ({shown} من أصل {total} صف).` |
| `chart.noticeCategoryCapped` | `Showing first {shown} of {total} categories — switch to Table to view all.` | `عرض أول {shown} من أصل {total} فئة — انتقل إلى الجدول لعرض الكل.` |
| `chart.noticeTimePointsCapped` | `Showing latest {shown} of {total} points — switch to Table to view all.` | `عرض أحدث {shown} من أصل {total} نقطة — انتقل إلى الجدول لعرض الكل.` |
| `chart.noticePointsCapped` | `Showing first {shown} of {total} points — switch to Table to view all.` | `عرض أول {shown} من أصل {total} نقطة — انتقل إلى الجدول لعرض الكل.` |
| `chart.noticeChronologicalSort` | `Sorted chronologically for display.` | `مرتّب زمنياً للعرض.` |
| `chart.ariaSummary` | `{type} chart of {measures} by {dimension}, {count, plural, one {# point} other {# points}}.` | `رسم بياني ({type}) لـ {measures} حسب {dimension}، {count, plural, zero {لا نقاط} one {نقطة واحدة} two {نقطتان} few {# نقاط} many {# نقطة} other {# نقطة}}.` |
| `chart.ariaSummaryWithUnit` | `{type} chart of {measures} by {dimension}, {count, plural, one {# point} other {# points}}, in {unit}.` | `رسم بياني ({type}) لـ {measures} حسب {dimension}، {count, plural, zero {لا نقاط} one {نقطة واحدة} two {نقطتان} few {# نقاط} many {# نقطة} other {# نقطة}}، بوحدة {unit}.` |
| `chart.ariaScatterSummary` | `Scatter chart of {yMeasure} versus {xMeasure}, {count, plural, one {# point} other {# points}}.` | `رسم نقطي لـ {yMeasure} مقابل {xMeasure}، {count, plural, zero {لا نقاط} one {نقطة واحدة} two {نقطتان} few {# نقاط} many {# نقطة} other {# نقطة}}.` |
| `chart.chartViewAria` | `Chart view` | `عرض الرسم البياني` |

*(Exact ICU plural forms in `ar.json` satisfy CLDR's 6 Arabic categories: `zero`, `one`, `two`, `few`, `many`, `other`, consistent with `common.rowsCount`.)*

---

## 11. Testing Strategy & Multi-Schema Golden Fixtures

Add focused unit and component specs covering **multiple schemas (`freight_ops`, `retail_demo`, `schema === null`, and Arabic-aliased SQL)**, every rule in §5–§6.6, Chart.js config generation, and `AssistantMessageComponent` lifecycle transitions:

- **Column classification (`column-classifier.spec.ts`):**
  - Vendor SQL `typeName` variations: Postgres (`int4`, `numeric`, `timestamptz`, `bool`), MySQL (`DECIMAL UNSIGNED`, `BIGINT`, `DATETIME`, `TINYINT(1)`), Oracle (`NUMBER`, `VARCHAR2`), SQL Server (`MONEY`, `DATETIME2`, `BIT`), H2 (`BIGINT`, `TIMESTAMP`).
  - **Schema-agnostic dimensions:** `hub_code`, `iso_code`, `bin_code`, `sku`, `port`, `zip`, `postal_code`, `plate_number`, `version` classify as **`category`**, NOT `identifier` (both with `freight_ops` schema and with `schema === null`).
  - **Narrow surrogate-key & PII exclusion:** unambiguous `pk: true` rule (column marked PK in one table and non-PK in another is NOT demoted), `order_id`, `shipment_id`, `uuid`, `ssn`, `iban`, email/phone/URL value probes, leading-zero strings `"00421"`, `"+201012345678"`.
  - **Aggregated unique-key promotion:** `SELECT origin_hub_id, COUNT(*) AS shipments FROM shipments GROUP BY origin_hub_id` (30 rows) promotes `origin_hub_id` to `category` (sole non-measure col) so R3 charts it with `CATEGORY_CAPPED(25/30)`; whereas `SELECT customer_id, status, SUM(amount) FROM orders GROUP BY customer_id, status` does **not** promote `customer_id` (another `category` exists) and returns `null` via the Stop Gate.
  - **Outer-only `hasSqlAggregation`:** `SELECT order_id, total_amount, ordered_at FROM orders WHERE ordered_at >= (SELECT MAX(ordered_at) FROM orders) LIMIT 50` returns `hasSqlAggregation = false` (ignoring `MAX(` in the `WHERE` subquery) and rejects via G3; window functions (`SUM(amount) OVER (...)`) also return `hasSqlAggregation = false`.
  - **SQL-first additivity (`isAdditiveMeasure`):**
    - `SUM(weight_kg) AS weight_kg` (no retail word, `schema === null`) → `sqlAggFn = 'SUM'` → `isAdditiveMeasure = true`.
    - `SUM(الوزن) AS الوزن` (Arabic alias, `schema === null`) → `sqlAggFn = 'SUM'` → `isAdditiveMeasure = true`.
    - `COUNT(*) AS shipments` → `sqlAggFn = 'COUNT'` → `isAdditiveMeasure = true`.
    - `COUNT(DISTINCT s.shipment_id) AS shipment_count` → `sqlAggFn = 'COUNT_DISTINCT'` → `isAdditiveMeasure = false`.
    - `AVG(unit_price) AS unit_price` → `sqlAggFn = 'AVG'` → `isAdditiveMeasure = false`.
  - Temporal probes: ISO date/datetime, `YYYY-MM`, `2026-Q1`, `2026-W1` & `2026-W01`, calendar integers (`year`, `period_year`, `month = 1..12`, `quarter = 1..4`), and English/Arabic month names (`Jan..Dec`, `يناير..ديسمبر`).
  - Conservative SQL alias & unit resolution: `SUM(o.total_amount) AS total_revenue` → `generic_currency`; `SUM(amount) AS total_egp` (`unit: EGP`) → `iso_currency('EGP')`; `CASE`, `UNION`, CTE, arithmetic `a / b`, or `'FROM'` inside a string literal safely yields `{ kind: 'none' }`.
  - Percent split: `share` in `[0.15, 0.35]` → `{ kind: 'percent', scale: '0_to_1' }`; `margin_pct` in `[15, 35]` → `{ kind: 'percent', scale: '0_to_100' }`; bare `conversion_rate` in `[0.15, 0.35]` without semantic `%` unit → `{ kind: 'none' }`.
- **Chart inference (`chart-inferrer.spec.ts`):**
  - Every row of §6.5 (all 22 worked cases across `freight_ops`, `retail_demo`, `schema === null`, and Arabic SQL), explicitly asserting:
    - `hub_code` + `COUNT(*)` (30 rows, with and without schema) → `R3` (`horizontal-bar`, `CATEGORY_CAPPED(25/30)`), NOT `null`.
    - `iso_code` + `SUM(amount)` (3 rows) → `R3`, `iso_code` is `category`.
    - `SUM(weight_kg) AS weight_kg` (5 rows, `schema === null`) → `R3`, `'donut'` in `allowedTypes`.
    - `schema === null`, `[city_name, shipment_count]` (5 rows) → `R3`, `high` confidence, `autoActivate = true`.
    - `COUNT(DISTINCT s.shipment_id)` (6 hubs) → `R3`, `'donut'` NOT in `allowedTypes`.
    - Raw `fuel_logs`, 5-col `orders`, and 3-col `SELECT order_id, total_amount, ordered_at` (including with a `WHERE ... (SELECT MAX(...))` subquery) all hit G3 → `null`.
    - `SELECT customer_id, status, SUM(amount) GROUP BY customer_id, status` does NOT promote `customer_id` → Stop Gate → `null`.
    - Duplicate category rows hit Stop Gate → `null` (never falling into R4/R5).
  - R3 multi-measure never offers `stacked-bar`; R2 pivot offers `stacked-bar` only when additive and non-negative.
  - Multi-measure ranking (`pickActiveMeasures`) without retail words: `(hub_code, shipment_count, weight_kg)` with `COUNT(*)` and `SUM(weight_kg)` prefers `weight_kg` (`SUM` > `COUNT`).
  - Partial detection: `offset > 0`, `hasMore = true`, `explicitRowLimit = true`, active pagination taking precedence over `STORED_PREVIEW`, and non-sticky `effectivePreviewTruncated`.
  - High row counts: time series (`> 200` points) sorts ascending and keeps **`slice(-200)`** (latest 200) with `TIME_POINTS_CAPPED`; scatter keeps first 200 with `POINTS_CAPPED`; categories cap in query order with `CATEGORY_CAPPED`.
  - Dimension switching re-runs R1–R3 on the pinned dimension and falls back safely if pagination invalidates uniqueness.
- **Chart.js config builder (`chart-config-builder.spec.ts`):**
  - Maps all 7 `ChartType` values to `PrimeChartType`, `indexAxis`, `stacked`, `fill`, `spanGaps: false`, and division-by-zero-safe `beginAtZero`.
  - Verifies RTL options: horizontal bar sets `scales.y.position = 'right'` & `scales.x.reverse = true`; categorical bar sets `scales.x.reverse = true`; **temporal bar (2–3 years such as `period_year`)** and line/area keep `scales.x.reverse = false` while moving `scales.y.position = 'right'`; scatter stays LTR.
  - Verifies `nu-latn` formatting callbacks for Arabic locale (`formatLocale = 'ar'`), ISO currency (`EGP`), generic `"currency"` (no `$`), `0_to_1` percent (`0.15` → `15%`), `0_to_100` percent (`15` → `15%`), and suffix units (`kg`, `days`).
- **Component & integration specs (`result-chart.component.spec.ts` & `assistant-message.component.spec.ts`):**
  - Configure `TestBed.configureTestingModule({ deferBlockBehavior: DeferBlockBehavior.Playthrough, ... })` (or drive `fixture.getDeferBlocks()`) in `assistant-message.component.spec.ts` so `@defer (when tab() === 'chart')` renders inside Karma/Jasmine tests.
  - Renders chart when `SchemaService.schema()` is `null` and smoothly enriches units when `schema()` later emits.
  - Auto-selects `Chart` tab on high-confidence complete result; defaults to `Table` on paginated/partial result; omits `Chart` tab on 1×1 scalar, duplicate unpivoted categories, or raw listing.
  - User tab choice survives `loadPage` appends, prepends, and replacements (`userPickedTab`), and crossing 500 rows never yanks the `Chart` tab.
  - Switching chart type (`Bar ↔ Horizontal ↔ Donut`) remounts `<p-chart>` cleanly; Measure picker shows `"All metrics"` iff `scaleCompatibleAll === true`.
  - Expand/collapse calls `chart.resize()`; Theme toggle (`ThemeService.setTheme('dark')`) updates resolved dataset/axis colors without error.
  - PNG export composites onto an offscreen canvas filled with `--nb-surface` and triggers blob download without leaking object URLs.
  - Production build (`npm run build`) verifies `chart.js` emits as a lazy chunk outside `main-*.js`, and `mvn test -pl nabeh-core,nabeh-spring-boot-starter` passes i18n catalog parity checks.

---

## 12. Phased Implementation Plan

Every phase is independently verifiable, keeps initial bundle size unchanged (via `@defer`), and requires **zero backend API or database changes**.

### File Inventory

```text
nabeh-core/src/main/resources/nabeh/i18n/messages/
├── en.json                                             # [Phase 3] Add common.tab* + chart.* keys
└── ar.json                                             # [Phase 3] Add Arabic ICU keys

nabeh-spring-boot-starter/src/main/webapp/
├── package.json                                        # [Phase 2] Add "chart.js": "^4.4.0"
└── src/
    ├── styles.scss                                     # [Phase 2] Add --nb-chart-1..8 (≥4:1), grid, axis, neg tokens
    └── app/
        ├── core/charts/
        │   ├── chart.models.ts                         # [Phase 1] ClassifiedColumn, ChartSpec, UnitKind, ChartNotice, ChartExportHandle
        │   ├── column-classifier.ts                    # [Phase 1] Shape/type classifier, optional SemanticIndex, conservative SQL projection scan
        │   ├── chart-inferrer.ts                       # [Phase 1] G1..G3 guards, R1..R5, Stop Gate, schema-agnostic ranking & partial logic
        │   ├── chart-config-builder.ts                 # [Phase 2] Chart.js data/options, RTL scales, nu-latn, donut plugin
        │   ├── chart-export.service.ts                 # [Phase 4] Solid-background PNG export from p-chart canvas
        │   ├── column-classifier.spec.ts               # [Phase 1]
        │   ├── chart-inferrer.spec.ts                  # [Phase 1]
        │   └── chart-config-builder.spec.ts            # [Phase 2]
        └── components/
            ├── result-chart/
            │   ├── result-chart.component.ts           # [Phase 2] Standalone PrimeNG p-chart wrapper, toolbar, notices, resize effect
            │   ├── result-chart.component.html         # [Phase 2]
            │   ├── result-chart.component.scss         # [Phase 2] Dedicated SCSS (<16 kB budget)
            │   └── result-chart.component.spec.ts      # [Phase 2]
            └── assistant-message/
                ├── assistant-message.component.ts      # [Phase 3/4] Chart tab integration, auto-select, ChartExportHandle ref, export items
                ├── assistant-message.component.html    # [Phase 3] Conditional Chart tab + @defer + localized labels
                └── assistant-message.component.spec.ts # [Phase 3/4] Integration specs
```

### Phases

| Phase | Scope | Exit Criteria |
|---|---|---|
| **Phase 1 — Pure Schema-Agnostic Inference Engine** | `chart.models.ts`, `column-classifier.ts`, `chart-inferrer.ts` + full Karma unit test suite covering §6.5 (all 22 multi-schema worked cases: `freight_ops`, `retail_demo`, `schema === null`, Arabic aliases) and §6.6 invariants. | `npm test` green; all golden inference, outer-only `hasSqlAggregation`, SQL-first additivity, latest-200 time capping, unit-resolution, percent-split, and stop-gate cases pass both with and without a loaded schema; zero Angular/Chart.js imports inside `column-classifier.ts` and `chart-inferrer.ts`. |
| **Phase 2 — PrimeNG `p-chart` & Config Builder** | Add `chart.js` (`^4.4.0`), `--nb-chart-*` light/dark CSS tokens (≥ 4:1 contrast) in `styles.scss`, `chart-config-builder.ts` (RTL `isTemporalDimension`, `nu-latn`, safe zero-baseline, units, theme resolution, donut center plugin), and `ResultChartComponent` + `result-chart.component.spec.ts`. | `chart-config-builder.spec.ts` & `result-chart.component.spec.ts` green in LTR/RTL and light/dark modes; switching `bar ↔ doughnut ↔ line` and expand/collapse resize cleanly with zero Chart.js errors. |
| **Phase 3 — Result Card Integration & i18n** | Wire `chartSpec` + confidence-tiered auto-activation + `@defer` lazy loading (using `ChartExportHandle` ref) into `AssistantMessageComponent`; add `Chart` tab, swap `Trace` icon to `pulse`, localize tab & chart keys in `en.json` and `ar.json`, handle `loadPage`, async `schema()` arrival, and chat history previews. | `assistant-message.component.spec.ts` green; `npm run build` emits `chart.js` in a separate lazy chunk (verified outside `main-*.js`) and passes `angular.json` budgets; `mvn test -pl nabeh-core,nabeh-spring-boot-starter` green. |
| **Phase 4 — PNG Export & Multi-Schema Visual Polish** | `ChartExportService`, Export menu integration when `tab() === 'chart'`, mobile (`< 560px`) & RTL visual verification across **both** `freight_ops` (`docker/compose/config/semantic.yaml`) and `retail_demo` (`retail-semantic.yaml`) verified queries plus schema-less cases. | Exported `.png` has solid background in both light and dark themes; zero console warnings across both catalogs. |

---

## 13. Future Work (Explicitly Deferred)

1. **Propagating `unit` and `semanticRole` on `ColumnMeta` (pairs with Calculated Metrics).** Once `semantic.yaml` supports compiled calculated metrics (e.g., `revenue` or `freight_weight` with explicit `unit`), adding an optional `@Nullable String unit` to [`ColumnMeta`](../nabeh-api/src/main/java/io/github/nabehhq/nabeh/api/ColumnMeta.java#L15) replaces frontend SQL-alias scanning cleanly while keeping the `UnitKind` formatter untouched.
2. **1-row multi-metric KPI strip.** Queries returning a single summary row of 2–4 metrics (e.g., `SELECT COUNT(*) AS shipments, SUM(total_amount) AS gross, AVG(total_amount) AS avg_invoice FROM invoices`) can render as big summary stat boxes instead of only a 1-row table.
3. **Optional operator configuration (`nabeh.web.charts.enabled` / `nabeh.web.charts.auto-select`).** If starter embedders request turning off automatic `Chart`-tab selection globally, expose a tiny boolean pair under `Web` properties and `/nabeh/api/chats/capabilities`.
4. **Optional user intent hint (no extra LLM call).** Lightweight keyword cues in the user's question (e.g., *"pie chart"*, *"trend"*, *"مخطط دائري"*) could bias `defaultType` among `allowedTypes` when the shape already permits that type—strictly as a tie-breaker, never overriding data-safety guards.
5. **Embeddable chart spec in REST / MCP responses.** If third-party frontend consumers of `POST /nabeh/api/ask` want headless chart specs, port the identical deterministic rule set (verified by the same golden JSON fixture) into `nabeh-core` as an opt-in helper.
