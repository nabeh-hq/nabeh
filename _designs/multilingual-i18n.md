# Multilingual i18n Architecture: Shared ICU Catalogs & File-Based Language Packs

| | |
|---|---|
| **Status** | Proposed |
| **Version** | 0.8 |
| **Date** | 2026-12-22 |
| **Audience** | Implementers of `nabeh-api`, `nabeh-core`, `nabeh-spring-boot-starter`, `nabeh-server`, `nabeh-mcp`, and the Angular 20 SPA (`src/main/webapp`) |
| **Supersedes** | [`scheduled-report-notifications.md`](scheduled-report-notifications.md) NG8 (i18n-framework deferral) and [`scheduled-reports.md`](scheduled-reports.md) §9 English-only chrome assumption |
| **Does not supersede** | [`dml-intent-guard.md`](dml-intent-guard.md) (whole-token guard semantics), [`conversational-continuation.md`](conversational-continuation.md) (deterministic pagination/cursor protocol), [`embeddings-based-schema-linking.md`](embeddings-based-schema-linking.md) (multilingual `EmbeddingModel` requirement), or [`auth-layer.md`](auth-layer.md) (server-side session model) |

### Revision History

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-12-21 | Initial design unifying hardcoded Arabic/English strings into canonical JSON + ICU MessageFormat 1 catalogs, structured continuation metadata, and per-language NLP/prompt packs. |
| 0.2 | 2026-12-21 | Added per-schedule `notify_locale` (`012-schedule-locale.yaml`) and a `?lang=` language switcher on `nabeh-server`'s `login.html` synced via the `nabeh-locale` cookie. |
| 0.3 | 2026-12-22 | Code-grounded review fixes: added `locale` to `AskRequest`/`AskHttpRequest`/`NabehAskTool`; wired `MessageCatalog` directly into FreeMarker; fixed `ChatService.loadPage(...)` merge contract and `StoredCursorSnapshot` + `NabehChatHistory`; fixed `polite-tails` YAML key; replaced `classpath:` globbing with `locales.json`-driven path probing; split `planner-prompt-rules.md` vs `answer-prompt-rules.md`; always load all built-in DML guard packs; wired `CanonicalQuestionNormalizer` into `QueryCacheKey.of(...)`; fixed `/nabeh/login-error`, `ScheduleService.patch` no-op, `VARCHAR(16)`, AOT datasource-less startup, email `{prefix}`/`({format})` + post-ICU header sanitization; mapped assets in `angular.json`; re-ordered §12 into 4 acyclic phases. |
| 0.4 | 2026-12-22 | Added `CallerLocaleResolver` / `ServerCallerLocaleResolver` (OIDC `locale` claim, mirroring `CallerEmailResolver`) and DB/Admin runtime overlay to §13 Future Work. |
| 0.5 | 2026-12-22 | Added shared `normalizeTag(String)` (`_` → `-`, reject blank/`"und"`); exposed `preferredLocale` on `GET /nabeh/api/me`; preserved `detectedLanguage = null` on symbol continuations (`>>`, `<<`); matched `server.servlet.session.cookie.secure` and `normalizedWebPath` in `NabehSecurityConfig`; added missed call sites (`ReportGenerationService`, `DefaultSqlPlanner:920`, `DefaultNabehService:383`, `ScheduleService` bean-less/pause paths, `NabehMcpTools`, `InMemoryChatHistoryStore`, `notification.inbox.*`, `sql-card` LTR caveat). |
| 0.6 | 2026-12-22 | Locked `nu-latn` numbering policy (`#`/data-adjacent numbers stay Latin digits in `ar`) and `ApostropheMode.DOUBLE_OPTIONAL`; completed missing continuation/boundary catalog keys; added shared `page-summary-cases.json` fixture; enumerated all 6 `StoredCursorSnapshot` copy/projection paths; prevented cookie re-shadowing OIDC (`persist = false` on fallbacks); documented distinct `classpath:` override requirement; validated `AskRequest.locale` in `nabeh-core`; fixed `pack.yaml` integer code-point ranges; added `[Phase N]` tags, `primeng.*` keys, and `"New chat"` snapshot note. |
| 0.7 | 2026-12-22 | Dropped backward-compatibility goal (FR9) and its shims (legacy lexicon properties, `english-*`/`arabic-*` YAML schemas, `loadDefault()` / `load(DEFAULT_LOCATION)`, preserved legacy constructor/method overloads, deprecated `containsArabic`). |
| 0.8 | 2026-12-22 | **Simplification pass (single-path, zero duplicate implementations):** Delete `BasicMessageFormatter` and `ServiceLoader<MessageFormatter>` — `nabeh-core` emits `MessageRef(key, args)` (zero ICU4J in core) and `nabeh-spring-boot-starter` formats once with `IcuMessageFormatter` (direct `icu4j`); make `BoundaryCode` an enum in `nabeh-api` and `page-summary-cases.json` the single spec for the 6-row predicate; collapse `showAllCap*` and `showAllCeiling*` matrices using ICU string `select` with full-sentence branches; delete `LanguagePack` SPI, `ServiceLoader`, `TextNormalizer` interface, and `replace: true` in favor of YAML records + fold-strategy `Map<String, UnaryOperator<String>>`; simplify language detection to script-first → validated request locale → default (no stopword/DML token scoring); delete `MessageCatalogMessageSource`, `@Bean("messageSource")`, `CookieLocaleResolver` subclass, and `localStorage` (format `auth.login.*` directly in `NabehLoginController` + tiny login cookie interceptor + single `nabeh-locale` cookie); reuse `NabehException.details` and `QueryResult.warnings` (`List<String>`, formatted server-side); add private `copy(...)` on `StoredCursorSnapshot`; defer `parent` graph, `Bidi`, `locales.{tag}`, `?scope=`, `fail-on-missing-key`, and `locales.json` `enabled` flag. |

---

## 1. Summary

[`README.md`](../README.md#L19) (and [L35](../README.md#L35), [L207](../README.md#L207)) states that Nabeh ships with English and Arabic out of the box and is designed to support additional languages. Today, however, language-specific strings, locale tags, formatting rules, script checks, lexicons, and LLM prompt rules are scattered across Java, YAML, HTML/FreeMarker, TypeScript, and SCSS with binary `en`/`ar` assumptions.

This design consolidates all language-dependent assets under one canonical `i18n/` hierarchy while keeping **4 distinct concerns cleanly separated** and avoiding duplicate implementations:

1. **Locale registry (`locales.json`)** — BCP 47 tag, native/English display names, required text direction (`ltr` / `rtl`), and formatting locale.
2. **Shared message catalog (`messages/{lang}.json`)** — UI chrome, follow-up chips, continuation/boundary replies, scalar answers, truncation warnings, notification copy, email templates, and login page strings in **JSON + ICU MessageFormat 1 (MF1)** formatted in one place (`IcuMessageFormatter` in `nabeh-spring-boot-starter`; Transloco + ICU plugin in Angular).
3. **Structured API metadata** — Adds optional language-independent fields to `AskRequest`, `PageInfo` (`BoundaryCode` enum, `deterministicSummary`, `maxOffset`), and `StoredCursorSnapshot` so same-script languages resolve accurately and Angular stops duplicating `ContinuationAnswerFormatter` or regex-/prefix-matching translated prose.
4. **File-based per-language NLP & prompt packs (`packs/{lang}/`)** — Continuation lexicon, DML intent lexicon, normalizer/stop-word config, integer Unicode script ranges, fold strategy id, and separate Stage 3 / Stage 6 LLM prompt rules loaded as plain records by `LanguagePacks`.

```mermaid
flowchart LR
  subgraph SSOT["Canonical Source (i18n/)"]
    Locales["locales.json<br/>(tag, names, dir, formatLocale)"]
    Msgs["messages/{lang}.json<br/>(ICU MessageFormat 1)"]
    Packs["packs/{lang}/<br/>(lexicons, normalizer, planner/answer rules)"]
  end

  subgraph Core["nabeh-core (Zero Spring, Zero ICU4J)"]
    Registry["LocaleRegistry and LanguagePacks<br/>(Jackson 3 YAML/JSON)"]
    Ref["MessageRef<br/>(key + named args)"]
    NLP["Continuation · DML Guard ·<br/>Normalizer · SchemaPromptRenderer"]
  end

  subgraph Starter["nabeh-spring-boot-starter"]
    Catalog["MessageCatalog + IcuMessageFormatter<br/>(ICU4J, DOUBLE_OPTIONAL, nu-latn)"]
    Ctrl["NabehI18nController<br/>(GET /api/i18n/**)"]
    Mail["NotificationEmailRenderer<br/>(bare FreeMarker + MessageCatalog)"]
    Pipeline["DefaultNabehService · ContinuationService ·<br/>SqlPlanner · NabehChatHistory"]
  end

  subgraph Server["nabeh-server"]
    Login["NabehLoginController + Login Interceptor<br/>(th:text=${login.*} + nabeh-locale cookie)"]
    OIDC["ServerCallerLocaleResolver<br/>(GET /api/me preferredLocale)"]
  end

  subgraph SPA["Angular 20 SPA"]
    Transloco["@jsverse/transloco<br/>(Signal API + ICU plugin)"]
    Layout["LayoutService<br/>(nabeh-locale cookie, dir, formatLocale, PrimeNG)"]
  end

  Locales --> Registry
  Packs --> Registry
  Registry --> NLP
  NLP --> Ref
  Ref --> Pipeline
  Msgs --> Catalog
  Registry --> Catalog
  Catalog --> Pipeline
  Catalog --> Mail
  Catalog --> Login
  Catalog --> Ctrl
  Registry --> Ctrl
  OIDC --> Layout
  Login -. "nabeh-locale cookie" .-> Layout
  Ctrl --> Transloco
  Ctrl --> Layout
  SSOT -. "angular.json assets fallback" .-> SPA
```

---

## 2. Problem & Current Hardcoded Inventory

A code audit of `main` (`d47ba0e`) identified five categories of hardcoded English/Arabic coupling:

| Category | Current Locations | Why It Blocks Multi-Language |
|---|---|---|
| **Hardcoded `"en"`/`"ar"` codes & `Locale` constants** | [`ContinuationIntentClassifier.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/continuation/ContinuationIntentClassifier.java#L73), [`ContinuationAnswerFormatter.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/continuation/ContinuationAnswerFormatter.java#L120), [`SqlCandidateExtractor.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/SqlCandidateExtractor.java#L32), [`ContinuationService.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/ContinuationService.java#L142-L143), [`DefaultNabehService.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/DefaultNabehService.java#L1398), [`SchemaPromptRenderer.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/semantic/SchemaPromptRenderer.java#L161-L185), [`ScheduleCompiler.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/savedquery/schedule/ScheduleCompiler.java#L188), [`NotificationService.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/notification/NotificationService.java#L47), [`NotificationEmailRenderer.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/notification/NotificationEmailRenderer.java#L27), [`_layout.ftlh`](../nabeh-spring-boot-starter/src/main/resources/templates/nabeh/notification/_layout.ftlh#L3), [`login.html`](../nabeh-server/src/main/resources/templates/nabeh/login.html#L2), [`index.html`](../nabeh-spring-boot-starter/src/main/webapp/src/index.html#L2), [`layout.service.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/core/services/layout.service.ts#L22), [`date-range.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/shared/utils/date-range.ts#L40), [`schedules-page.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/pages/schedules/schedules-page.component.ts#L153), [`reports-page.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/pages/reports/reports-page.component.ts#L953), [`saved-queries-page.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/pages/saved-queries/saved-queries-page.component.ts#L864), [`schedule-runs-dialog.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/schedule-runs-dialog/schedule-runs-dialog.component.ts#L69), [`schedule-dialog.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/schedule-dialog/schedule-dialog.component.ts#L341) | Adding a third locale requires editing `signal<'en' \| 'ar'>`, binary ternaries, template `lang="en"`, and 6+ `Intl.DateTimeFormat('en-GB')` call sites. |
| **Bilingual user-facing prose, duplicated formatting & missed runtime strings** | [`ContinuationAnswerFormatter.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/continuation/ContinuationAnswerFormatter.java#L23-L117), [`ContinuationService.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/ContinuationService.java#L310), [L400](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/ContinuationService.java#L400), [L607-L835](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/ContinuationService.java#L607-L835), [`NabehChatHistory.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/history/NabehChatHistory.java#L155), [`DefaultNabehService.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/DefaultNabehService.java#L1365-L1384), [L1448-L1500](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/DefaultNabehService.java#L1448-L1500), [`JdbcChatHistoryStore.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/history/JdbcChatHistoryStore.java#L486) (`"New chat"`), `NabehChatController` / `NabehChatControllerAdvice` / `QuestionRejectedException` error text, [`navbar.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/navbar/navbar.component.ts#L33), [`chat-input.component.html`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/chat-input/chat-input.component.html#L15), [`chat-messages.component.html`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/chat-messages/chat-messages.component.html#L10), [`chat.service.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/core/services/chat.service.ts#L56), [L69-L127](../nabeh-spring-boot-starter/src/main/webapp/src/app/core/services/chat.service.ts#L69-L127), [L728-L735](../nabeh-spring-boot-starter/src/main/webapp/src/app/core/services/chat.service.ts#L728-L735), [`assistant-message.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/assistant-message/assistant-message.component.ts#L183-L202), unparameterized `toLocaleDateString()` / `toLocaleString()` and relative-time labels in `notification-popover`, `reports-page`, `saved-queries-page` | [`chat.service.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/core/services/chat.service.ts#L69-L127) duplicates backend summaries and uses `DETERMINISTIC_CONTINUATION_RE` and `extractCapLimit` regexes; [`assistant-message.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/assistant-message/assistant-message.component.ts#L183-L184) checks translated prefix `'يرجى إدخال رقم صفحة'`. Every new language silently breaks these checks. |
| **LLM prompts, MCP docs & startup warning** | [`DefaultNabehService.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/DefaultNabehService.java#L1400-L1423), [`DefaultSqlPlanner.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/DefaultSqlPlanner.java#L860-L862), [`SchemaPromptRenderer.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/semantic/SchemaPromptRenderer.java#L192-L195), [L264](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/semantic/SchemaPromptRenderer.java#L264), [`NabehPipelineConfiguration.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/autoconfigure/NabehPipelineConfiguration.java#L237), `nabeh-mcp` `NabehAskTool.java` (`"Arabic or English"`) | Hardcoded `if (isArabic) ... else English` branches, `"Sample English values:"`, and Arabic-only transliteration examples prevent pluggable language rules. |
| **Embedded NLP rules & mixed bilingual lexicons** | [`continuation-lexicon.yaml`](../nabeh-core/src/main/resources/nabeh/continuation-lexicon.yaml), [`dml-intent-lexicon.yaml`](../nabeh-core/src/main/resources/nabeh/dml-intent-lexicon.yaml), [`DmlIntentLexicon.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/guard/DmlIntentLexicon.java#L84-L150), [`BilingualCharacterFolder.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/guard/BilingualCharacterFolder.java#L12-L38), [`CanonicalQuestionNormalizer.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/cache/CanonicalQuestionNormalizer.java#L30-L47), [`ContinuationTextNormalizer.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/continuation/ContinuationTextNormalizer.java#L19-L73), [`SqlLimits.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/guard/SqlLimits.java#L40-L44), [`ContinuationIntentClassifier.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/continuation/ContinuationIntentClassifier.java#L27-L28), [`SqlCandidateExtractor.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/SqlCandidateExtractor.java#L17), [`SchemaIndexCoordinator.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/linking/SchemaIndexCoordinator.java#L421), [`arabic.directive.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/shared/directives/arabic.directive.ts#L5), `QueryCacheKey` (`static final DEFAULT_NORMALIZER`) | English and Arabic words are interleaved in one YAML file or Java `Set.of(...)` / `Pattern`; `arabic-mutative-verbs` is a language-specific YAML key; Arabic Unicode range `[\u0600-\u06FF]` is copy-pasted across 4 files. |
| **Hardcoded English UI chrome, RTL icons & physical CSS** | Angular templates/components, PrimeNG `<p-datepicker>` / `<p-select>` defaults, `ScheduleCompiler` chip text, email subject/body templates (`_layout.ftlh:19` `align="right"`), `login.html`, `assistant-message.component.html` chevron icons, physical `left`/`right` in `saved-queries-page.component.scss` & `sql-card.component.scss` | Switching `LayoutService.locale` to `'ar'` flips `dir="rtl"` and `lang="ar"` today, but chrome, PrimeNG calendars, pagination chevrons, and email badge alignment stay English/LTR. |

---

## 3. Goals and Non-Goals

### 3.1 Goals

- **FR1 — Single source of truth for user-facing strings.** Store every translatable message in one canonical JSON + ICU MessageFormat 1 catalog (`messages/{lang}.json`) shared across `nabeh-spring-boot-starter`, `nabeh-server`, FreeMarker email templates, and the Angular 20 SPA.
- **FR2 — Zero-code language onboarding for UI, messages & same-script NLP.** Adding a new language (including same-script languages such as `fr`, `es`, `de`, `tr`) requires only adding an entry in `locales.json`, `messages/{lang}.json`, and optional `packs/{lang}/` files—no edits to Java `if` statements or Angular components.
- **FR3 — Instant runtime language switching in the SPA.** Preserve Nabeh's reload-free language toggle ([`layout.service.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/core/services/layout.service.ts#L92-L102)), generalized to any BCP 47 locale registered in `locales.json`, updating `document.documentElement.lang`, `dir` (`ltr`/`rtl`), PrimeNG translations, and date/number formatting locale.
- **FR4 — Accurate pluralization & formatting (CLDR).** Support full CLDR plural rules (including Arabic's `zero`, `one`, `two`, `few`, `many`, `other`) via one formatter (`com.ibm.icu:icu4j` in `nabeh-spring-boot-starter`) on the backend and ICU MessageFormat on the frontend, keeping Latin digits (`nu-latn`) for data-adjacent numbers.
- **FR5 — Eliminate prose parsing across backend/frontend boundaries.** Replace `DETERMINISTIC_CONTINUATION_RE`, `extractCapLimit`, and translated prefix checks in `chat.service.ts` and `assistant-message.component.ts` with structured, locale-independent fields (`BoundaryCode` enum, `deterministicSummary`, `maxOffset`) on `PageInfo` and `StoredCursorSnapshot`.
- **FR6 — File-based per-language NLP & prompt packs.** Isolate lexicons, stop words, temporal patterns, explicit-limit cues, protected navigation words, script ranges, fold strategy selection, and separate Stage 3 / Stage 6 LLM prompt rules into per-language `packs/{lang}/` directories loadable from classpath and external `file:` override locations.
- **FR7 — Respect module dependency boundaries.** Keep `nabeh-api` zero-framework-dependency (`org.jspecify:jspecify` only, `@NullMarked` in [`package-info.java`](../nabeh-api/src/main/java/io/github/nabehhq/nabeh/api/package-info.java#L1-L4)) and `nabeh-core` zero-Spring and zero-ICU4J (using the existing Jackson 3 dependency).
- **FR8 — External override support for starter adopters.** Allow host apps to override individual keys or register new locales via `nabeh.i18n.locations` without rebuilding Nabeh's embedded Angular bundle (`META-INF/resources/nabeh/`).
- **FR9 — CI parity & syntax enforcement.** Fail builds on missing keys, undeclared locale files, mismatched placeholders, invalid ICU syntax, unsafe regexes, or malformed pack YAML.

### 3.2 Non-Goals

- **NG1 — Translating database values or SQL.** Database literals, table/column identifiers, and generated SQL remain verbatim (`dir="ltr"` for SQL blocks), matching Nabeh's data integrity rule.
- **NG2 — Adopting MessageFormat 2 (MF2) in v1.** CLDR 47 stabilized the MF2 spec in 2025, but ICU4J's `com.ibm.icu.message2` API remains Technology Preview and JS ecosystem tooling is still maturing. Revisit in §13.
- **NG3 — Build-time `@angular/localize` multi-bundle builds.** Breaks live runtime toggling and multiplies starter JAR size and CI time per locale.
- **NG4 — Bundling or requiring a Translation Management System (TMS) server.** Git-hosted JSON/YAML works zero-config offline; Weblate/Tolgee integration is optional future workflow (§13).
- **NG5 — Translating developer logs, Actuator internals, or `nabeh-mcp` machine error codes.** Structured error codes (`INVALID_SCHEDULE`, `MUTATIVE_INTENT`, etc.) stay canonical ASCII; logs stay English for ops grepability. UI error cards translate `errors.{code}` interpolating safe `NabehException.details`, with `err.message` fallback.
- **NG6 — Translating user-authored `semantic.yaml` descriptions/synonyms automatically.** Those remain operator-supplied multilingual content in the semantic layer.
- **NG7 — Standalone user-profile locale directory table in v1.** Explicit browser language selection is persisted in a single `nabeh-locale` cookie (`SameSite=Lax`, normalized `Path`, `Secure` on HTTPS, non-`HttpOnly`) shared between `login.html` and the SPA (no `localStorage`); scheduled reports capture `notify_locale` directly on `nabeh_schedules` (mirroring `notify_email_address` in [`scheduled-report-notifications.md`](scheduled-report-notifications.md) D6).
- **NG8 — Retroactively re-translating persisted snapshots.** Stored `nabeh_notifications` (`title`, `message` in [`011-notifications.yaml`](../nabeh-spring-boot-starter/src/main/resources/db/changelog/011-notifications.yaml#L66-L75)), `nabeh_chat_message.answer`, server-formatted truncation strings in `QueryResult.warnings`, and `JdbcChatHistoryStore`'s persisted `"New chat"` conversation-title sentinel are snapshot-rendered when written; toggling UI language does not retroactively rewrite historical rows (`dir="auto"` handles mixed direction, and `common.newChat` applies only to newly created/client-mapped empty titles).

---

## 4. Architectural Decisions & Trade-Offs

| # | Decision | Rejected | Why |
|---|---|---|---|
| **D1** | **JSON + ICU MessageFormat 1 (`messages/{lang}.json`) as the single canonical catalog** | Separate Java `.properties` + Angular JSON; compile-time XLIFF (`@angular/localize`) | One format eliminates drift between backend and frontend, handles Arabic's 6 CLDR plural forms natively, works cleanly with Jackson 3, and integrates with Weblate/Tolgee if adopted later. |
| **D2** | **Separate 4 concerns: `locales.json`, `messages/`, `packs/`, and `Locale.ROOT` code** | Dumping lexicons, stopwords, and prompt rules into `messages/*.json` | Translators edit `messages/*.json`; NLP/domain engineers edit `packs/{lang}/`; `Locale.ROOT` remains hardcoded for SQL/enum/protocol casing. Mixing them breaks TMS workflows and invites security regressions in DML guards. |
| **D3** | **`MessageRef(key, args)` in `nabeh-core` (zero ICU4J) + single `IcuMessageFormatter` (`com.ibm.icu:icu4j` direct dependency) in `nabeh-spring-boot-starter`** | Optional `icu4j` + hand-rolled `BasicMessageFormatter` fallback; `ServiceLoader<MessageFormatter>`; `java.text.MessageFormat` | A partial regex/brace fallback that warns and emits wrong Arabic `two`/`few`/`many` plurals is a second product that can drift on apostrophes and `#`. Returning `MessageRef` from `nabeh-core` keeps core completely ICU-free while giving the starter/server one authoritative ICU4J formatter with `DOUBLE_OPTIONAL` apostrophes and `nu-latn` digits hidden inside. |
| **D4** | **`@jsverse/transloco` (+ MessageFormat plugin) in Angular 20** | `@angular/localize`; `@ngx-translate/core` v17 or older; hand-rolled Angular dictionary | Transloco supports Angular 20, standalone providers, Signal APIs, ICU MessageFormat, and `@jsverse/transloco-keys-manager` CLI. `@angular/localize` removes instant switching; `ngx-translate` v17 is EOL. |
| **D5** | **Serve merged catalog & locale registry from `GET /nabeh/api/i18n/*` + map canonical JSON in `angular.json` `assets`** | Bundle-only static JSON; `sync-i18n` copy scripts missing `ng serve`/`watch`; DB-only runtime translations | Serving merged `classpath:` + `nabeh.i18n.locations` overrides lets starter consumers add languages or fix copy without rebuilding Angular, while mapping canonical files directly in `angular.json` `assets` keeps `ng serve`, `ng build --watch`, `ng test`, and `copy-dist.js` working with zero copy drift. |
| **D6** | **Structured continuation/boundary metadata (`BoundaryCode` enum, `deterministicSummary`, `maxOffset`) on `PageInfo` & `StoredCursorSnapshot`; no `summaryKey` on `PageInfo`** | Regex/prefix parsing (`DETERMINISTIC_CONTINUATION_RE`, `extractCapLimit`, `startsWith(...)`); sending `summaryKey` on `PageInfo` | The server already sends the rendered `answer`; Angular only recomputes a summary key when merging rows, so `summaryKey` on the wire wouldn't remove the client predicate. `BoundaryCode` enum + `deterministicSummary` + `maxOffset` + one shared `page-summary-cases.json` fixture keep server and client in lockstep. |
| **D7** | **File-based `packs/{lang}/` records + `Map<String, UnaryOperator<String>>` fold strategies; ALWAYS load all built-in DML guard packs; additive merge only** | `LanguagePack` 8-method SPI + `ServiceLoader`; unified `TextNormalizer` interface; `replace: true` flag; gating DML packs on `enabled-locales` | Files are already the extension point. Built-in `"default"` and `"arabic"` fold strategies live in code (extensible via a Spring bean later, e.g., `"turkish"`), keeping `ContinuationTextNormalizer` cleanly separate from DML folding. Dropping `replace: true` removes a branch that could empty `mutative-verbs`. Always loading built-in DML packs ensures an Arabic-only UI still blocks English `delete`/`drop`/`truncate`. |
| **D8** | **Split Stage 3 `planner-prompt-rules.md` from Stage 6 `answer-prompt-rules.md` + `nabeh.i18n.data-language`** | Single `prompt-rules.md` shared by planner and answer synthesis; hardcoded `if (isArabic)` blocks | Stage 3 SQL planning needs literal translation (`'القاهرة'` → `'Cairo'`) when `questionLang != dataLanguage`, whereas Stage 6 answer synthesis needs the opposite rule (keep returned DB values verbatim + bidi formatting). |
| **D9** | **Format `auth.login.*` directly in `NabehLoginController` (`th:text="${login.*}"`) + tiny login cookie interceptor on `/login` and `/login-error`** | Spring `MessageCatalogMessageSource` + `@Bean("messageSource")`; subclassing `CookieLocaleResolver`; exposing `/api/i18n/**` unauthenticated | `MessageSource` cannot pass named ICU arguments (`Object[]` only) and `CookieLocaleResolver` requires fighting static `Secure`, fallback `Set-Cookie`, and `parseLocaleValue`. Formatting the ~10 login strings via `MessageCatalog` into the Thymeleaf model and handling `?lang=` / `nabeh-locale` in a ~30-line interceptor keeps both starter and server dead simple and non-invasive. |
| **D10** | **Keep `en-CA` machine date helper separate from user-facing `formatLocale`** | Replacing every `Intl.DateTimeFormat(...)` blindly with active UI locale | [`schedule-dialog.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/schedule-dialog/schedule-dialog.component.ts#L341) uses `'en-CA'` purely to extract `YYYY-MM-DD` parts in a target timezone (document as machine format), whereas `'en-GB'` display formatters, `toLocale*`, and relative-time strings use `LayoutService.formatLocale()`. |
| **D11** | **Capture `notify_locale` on `nabeh_schedules` (`012-schedule-locale.yaml`)** | Deferring scheduled email locale; always sending in `default-locale` | Background ticks lack an HTTP request. Storing `notify_locale VARCHAR(16) NULL` (matching `004-audit.yaml` & `009-continuation-cursors.yaml`) alongside `notify_email_address` follows [`scheduled-report-notifications.md`](scheduled-report-notifications.md) D6. |
| **D12** | **Script-first detection, then validated caller locale (`AskRequest.locale` → `defaultLocale`)** | Stopword/DML token scoring; Unicode-script-only without `AskRequest.locale` | Token-scoring against stopwords and the DML lexicon can misclassify a French prompt containing `"delete"` or `"ok"` and unnecessarily couples detection to the security lexicon. Checking for a single unambiguous non-default script handles Arabic typed in an English UI; same-script languages (`fr`, `es`, `de`, `tr`) use the validated `AskRequest.locale` already sent by the UI/caller. |
| **D13** | **Single `nabeh-locale` cookie (no `localStorage`), `CallerLocaleResolver` for `/api/me` & schedules only, required `direction`, simple subtag fallback** | `localStorage` + cookie dual storage; running full login precedence on every `/ask`; `parent` graph, `java.text.Bidi`, `locales.{tag}`, `?scope=` in v1 | One cookie prevents `localStorage` from diverging and re-shadowing OIDC `preferredLocale`. Login and SPA startup walk `nabeh-locale` cookie → `me.preferredLocale` → `Accept-Language` → `defaultLocale` → `en`; `/ask` simply validates `AskRequest.locale`. Required `direction` and ~10-line subtag fallback (`ar-EG` → `ar` → `defaultLocale` → `en`) defer graph/Bidi/scope machinery to §13. |

---

## 5. Canonical Directory Layout & Schemas

Place canonical resources inside `nabeh-core/src/main/resources/nabeh/i18n/` (so `nabeh-core`, `nabeh-spring-boot-starter`, and `nabeh-server` all inherit them on the classpath with zero duplication). `angular.json` maps `locales.json` and `messages/*.json` directly into `assets` for both `build` and `test` (§6.4).

```text
nabeh-core/src/main/resources/nabeh/i18n/
├── locales.json                       # Canonical registry of built-in locales (probed first)
├── messages/
│   ├── en.json                        # Source-of-truth message catalog (ICU MF1)
│   └── ar.json                        # Arabic catalog (ICU MF1 with CLDR plural forms)
└── packs/
    ├── _common/
    │   └── continuation-symbols.yaml  # Shared language-neutral symbols-next / symbols-prev
    ├── en/
    │   ├── pack.yaml                  # Pack metadata + script/fold config
    │   ├── continuation-lexicon.yaml  # English continuation words/phrases
    │   ├── dml-intent-lexicon.yaml    # mutative-verbs, ambiguous-verbs, preambles, nouns
    │   ├── normalizer.yaml            # stop-words, temporal-patterns, explicit-row-limit-patterns, protected-navigation-words
    │   ├── planner-prompt-rules.md    # Optional Stage 3 SQL literal-translation rules
    │   └── answer-prompt-rules.md     # Optional Stage 6 answer/formatting rules
    └── ar/
        ├── pack.yaml
        ├── continuation-lexicon.yaml
        ├── dml-intent-lexicon.yaml
        ├── normalizer.yaml
        ├── planner-prompt-rules.md    # e.g., translate Arabic entity literals to data-language values
        └── answer-prompt-rules.md     # e.g., bidi formatting & keep DB values verbatim
```

*(External override directories configured via `nabeh.i18n.locations=classpath:nabeh/i18n/,file:/etc/nabeh/i18n/` mirror this exact layout; overrides merge at key level for `messages/*.json`, per-field by `tag` for `locales.json`, and additively by `tag` for `packs/{lang}/`.)*

> **No `classpath:` directory globbing:** Because zero-Spring `nabeh-core` cannot list directory entries inside Spring Boot nested fat JARs (`jar:nested:...`), `LocaleRegistry` reads `{location}/locales.json` first across configured locations to build the deterministic list of locale `tag`s, and `MessageCatalog` / `LanguagePacks` then probe exact resource paths (`{location}/messages/{tag}.json`, `{location}/packs/{tag}/pack.yaml`, etc.) via `ClassLoader.getResourceAsStream` / `Files.exists`. A CI test scans `src/main/resources/nabeh/i18n/` on disk to catch any undeclared file missing from `locales.json`.

### 5.1 `locales.json`

```json
{
  "defaultLocale": "en",
  "locales": [
    {
      "tag": "en",
      "englishName": "English",
      "nativeName": "English",
      "direction": "ltr",
      "formatLocale": "en-GB"
    },
    {
      "tag": "ar",
      "englishName": "Arabic",
      "nativeName": "العربية",
      "direction": "rtl",
      "formatLocale": "ar"
    }
  ]
}
```

- `tag`: Canonical BCP 47 tag normalized by a shared **`normalizeTag(String raw)`** helper: `raw.trim().replace('_', '-')`, reject blank or `"und"`, then `Locale.forLanguageTag(...)`. *(Required because `Locale.forLanguageTag("en_US")` / `"ar_EG"` silently return `"und"` in Java.)* Length capped at `<= 16` chars to match `nabeh_ask_audit.language` ([`004-audit.yaml`](../nabeh-spring-boot-starter/src/main/resources/db/changelog/004-audit.yaml#L42-L43)) and `nabeh_continuation_cursor.language` ([`009-continuation-cursors.yaml`](../nabeh-spring-boot-starter/src/main/resources/db/changelog/009-continuation-cursors.yaml#L47-L48)).
- `nativeName`: Authoritative display label used in UI switchers and `GET /api/i18n/locales`.
- `direction`: **Required** (`"ltr"` or `"rtl"`). Drives `<html dir>`, `<body dir>`, email layout, and `popover-dialog.ts`. An override entry that omits `direction` copies the existing locale's `direction`; a brand-new locale missing `direction` fails fast at startup.
- `formatLocale`: Default formatting locale passed to `Intl.DateTimeFormat`, `Intl.NumberFormat`, `Intl.RelativeTimeFormat`, and ICU4J (normalized via `normalizeTag`; preserves Nabeh's `en-GB` date style for `en`).
- **Exposure & fallback:** `nabeh.i18n.enabled-locales` is the single exposure switch (empty = all locales in `locales.json` are exposed). Unknown or regional tags fall back by simple BCP 47 subtag reduction (`ar-EG` → `ar` → `defaultLocale` → `en`).

### 5.2 `messages/{lang}.json` (ICU MessageFormat 1)

Use shallowly nested semantic keys grouped by domain:

```json
{
  "common": {
    "language": "Language · {nativeName}",
    "signOut": "Sign out",
    "newChat": "New chat",
    "nextPage": "Next page",
    "exportFullReport": "Export full report",
    "rowsCount": "{count, plural, =0 {No rows} one {# row} other {# rows}}"
  },
  "chat": {
    "welcome": "Ask in any supported language. Nabeh answers from the database you connect.",
    "inputPlaceholder": "Ask about your data — {languages}",
    "scalar": {
      "null": "No value returned (NULL).",
      "count": "Total count is {value}.",
      "sum": "Total sum is {value}.",
      "avg": "Average is {value}.",
      "max": "Maximum value is {value}.",
      "min": "Minimum value is {value}.",
      "result": "The result is {value}."
    }
  },
  "continuation": {
    "pageSummary": {
      "all": "Showing all {returnedCount, plural, one {# matching row} other {# matching rows}}.",
      "final": "Showing the final {returnedCount} rows ({start}–{end}).",
      "finalWithTotal": "Showing the final {returnedCount} rows ({start}–{end} of {total}).",
      "more": "Showing rows {start}–{end} (more rows available). Say \"more\" or \"next\" to continue.",
      "moreWithTotal": "Showing rows {start}–{end} of {total}. Say \"more\" or \"next\" to view the next batch.",
      "capReachedReport": "Showing rows {start}–{end}. Interactive chat is capped at {maxOffset} rows — run a full report (CSV/XLSX) to export all rows.",
      "capReachedReportWithTotal": "Showing rows {start}–{end} of {total}. Interactive chat is capped at {maxOffset} rows — run a full report (CSV/XLSX) to export all rows.",
      "capReachedNarrow": "Showing rows {start}–{end}. Interactive chat is capped at {maxOffset} rows — narrow your filters or aggregate the query to inspect more data.",
      "capReachedNarrowWithTotal": "Showing rows {start}–{end} of {total}. Interactive chat is capped at {maxOffset} rows — narrow your filters or aggregate the query to inspect more data.",
      "showAllCap": "{variant, select, narrow {Showing rows {start}–{end} ({maxRows}-row per-request limit). Click \"Load next\" or say \"more\" to keep browsing, or narrow your filters.} narrowWithCap {Showing rows {start}–{end} ({maxRows}-row per-request limit). Click \"Load next\" or say \"more\" to keep browsing (up to {maxOffset} rows), or narrow your filters.} report {Showing rows {start}–{end} ({maxRows}-row per-request limit). Click \"Load next\" or say \"more\" to keep browsing, or run a full report (CSV/XLSX) to export all rows.} other {Showing rows {start}–{end} ({maxRows}-row per-request limit). Click \"Load next\" or say \"more\" to keep browsing (up to {maxOffset} rows), or run a full report (CSV/XLSX) to export all rows.}}",
      "showAllCapWithTotal": "{variant, select, narrow {Showing rows {start}–{end} of {total} ({maxRows}-row per-request limit). Click \"Load next\" or say \"more\" to keep browsing, or narrow your filters.} narrowWithCap {Showing rows {start}–{end} of {total} ({maxRows}-row per-request limit). Click \"Load next\" or say \"more\" to keep browsing (up to {maxOffset} rows), or narrow your filters.} report {Showing rows {start}–{end} of {total} ({maxRows}-row per-request limit). Click \"Load next\" or say \"more\" to keep browsing, or run a full report (CSV/XLSX) to export all rows.} other {Showing rows {start}–{end} of {total} ({maxRows}-row per-request limit). Click \"Load next\" or say \"more\" to keep browsing (up to {maxOffset} rows), or run a full report (CSV/XLSX) to export all rows.}}"
    },
    "exhausted": {
      "scalar": "The previous query returned a single summary value; there are no additional rows to display.",
      "rows": "All matching rows have already been displayed.",
      "rowsWithTotal": "All {total, plural, one {# matching row} other {# matching rows}} have already been displayed."
    },
    "boundary": {
      "noActiveQuery": "There is no active query result in this conversation to continue. Ask a question first.",
      "invalidNumber": "Please specify a valid page number or row count greater than zero.",
      "countTooLarge": "Requested row count exceeds the permitted limit ({maxLimit}).",
      "pageOutOfRange": "No results found on page {targetPage}.",
      "pageOutOfRangeWithTotal": "No results found on page {targetPage} ({totalPages, plural, one {# page} other {# pages}} available for {total, plural, one {# row} other {# rows}}).",
      "alreadyFirstPage": "You are already on the first page (rows 1–{end}).",
      "showAllCeiling": "{variant, select, narrow {Rows 1–{ceiling} are already shown ({ceiling}-row per-request limit). Say \"more\" to keep browsing.} narrowWithCap {Rows 1–{ceiling} are already shown ({ceiling}-row per-request limit). Say \"more\" to keep browsing (up to {maxOffset} rows).} report {Rows 1–{ceiling} are already shown ({ceiling}-row per-request limit). Say \"more\" to keep browsing, or run a full report (CSV/XLSX) to export all rows.} other {Rows 1–{ceiling} are already shown ({ceiling}-row per-request limit). Say \"more\" to keep browsing (up to {maxOffset} rows), or run a full report (CSV/XLSX) to export all rows.}}",
      "capExceeded": "{report, select, yes {Interactive chat is capped at {maxOffset} rows — run a full report (CSV/XLSX) to export all rows.} other {Interactive chat is capped at {maxOffset} rows — narrow your filters or aggregate the query to inspect more data.}}"
    }
  },
  "warnings": {
    "resultLimited": "Result limited to {rowCount} rows; more rows may exist.",
    "partialTotalShown": "Showing {rowCount} of {total} rows."
  },
  "primeng": {
    "today": "Today",
    "clear": "Clear",
    "emptyMessage": "No results found",
    "emptyFilterMessage": "No results found"
  },
  "errors": {
    "MUTATIVE_INTENT": "This request appears to modify data. Nabeh only supports read-only queries."
  },
  "auth": {
    "login": {
      "title": "Nabeh — Sign In"
    }
  },
  "notification": {
    "email": {
      "title": "Nabeh Scheduled Report",
      "reportReadySubject": "{prefix} Report ready: {name} ({format})",
      "reportFailedSubject": "{prefix} Scheduled report failed: {name}",
      "schedulePausedSubject": "{prefix} Schedule paused: {name}"
    },
    "inbox": {
      "readyTitle": "{name} is ready",
      "readyMessage": "Generated {rowCount} rows ({size}). Expires {expiresAt}.",
      "failedTitle": "{name} failed",
      "pausedTitle": "{name} paused"
    }
  }
}
```

And in `messages/ar.json`, Arabic uses full CLDR 6-category plural rules (and bakes its own localized continuation hint directly into `more` / `moreWithTotal`):

```json
{
  "common": {
    "rowsCount": "{count, plural, zero {لا توجد صفوف} one {صف واحد} two {صفان} few {# صفوف} many {# صفاً} other {# صف}}"
  },
  "chat": {
    "scalar": {
      "null": "لا توجد نتيجة (NULL).",
      "count": "العدد الإجمالي هو {value}."
    }
  },
  "continuation": {
    "pageSummary": {
      "moreWithTotal": "عرض الصفوف {start}–{end} من أصل {total}. اكتب «المزيد» أو «التالي» لعرض الدفعة التالية."
    }
  }
}
```

> **Numbering system policy (`nu-latn`):** Because Nabeh is a data product whose Arabic replies emit Latin digits (`7`, `11–12`), **data-adjacent numbers and `#` plural placeholders stay Western Arabic / Latin digits (`nu-latn`)** across row ranges, counts, email subjects, and inbox copy. `IcuMessageFormatter` encapsulates `ULocale.forLanguageTag(formatLocale + "-u-nu-latn")` (callers never concatenate `-u-nu-latn`); CLDR plural *category selection* uses the message `tag` (`ar` → `zero`/`one`/`two`/`few`/`many`/`other`), while dates, month/weekday names, and relative-time labels use `formatLocale`.
>
> **ICU4J `select` discipline:** Never pass Java `Boolean` directly to ICU4J `{flag, select, ...}` — pass explicit string discriminators (`"yes"`/`"no"` or `variant` tags `narrow` / `narrowWithCap` / `report` / `reportWithCap`) with **complete sentences in each branch** so translators never stitch English word-order fragments. As defense-in-depth, `IcuMessageFormatter` also coerces any `Boolean` arg to `"true"`/`"false"`.
>
> **Flattening:** Nested JSON objects flatten deterministically to dot-delimited keys (`common.rowsCount`) inside `MessageCatalog`, matching Transloco dot keys identically.

**`BoundaryCode` → catalog key mapping** (single exhaustive `switch` in Java):

| `BoundaryCode` | Catalog key(s) |
|---|---|
| `NO_ACTIVE_QUERY` | `continuation.boundary.noActiveQuery` |
| `INVALID_NUMBER` | `continuation.boundary.invalidNumber` |
| `COUNT_TOO_LARGE` | `continuation.boundary.countTooLarge` (`maxLimit`) |
| `EXHAUSTED` | `continuation.exhausted.{scalar \| rowsWithTotal \| rows}` |
| `PAGE_OUT_OF_RANGE` | `continuation.boundary.{pageOutOfRangeWithTotal \| pageOutOfRange}` |
| `ALREADY_FIRST_PAGE` | `continuation.boundary.alreadyFirstPage` (`end = Math.max(1, firstPageSize)`) |
| `SHOW_ALL_CEILING` | `continuation.boundary.showAllCeiling` (`variant` ∈ `narrow`, `narrowWithCap`, `report`, `reportWithCap`) |
| `CAP_EXCEEDED` | `continuation.boundary.capExceeded` (`report` ∈ `yes`, `no`) |

**Shared page-summary predicate spec:** `nabeh-core/src/test/resources/i18n/page-summary-cases.json` is the **single normative spec** for the 6-branch `continuation.pageSummary.*` key selection (`returnedCount == 0` → `exhausted.*`; `capReached && reportRecommended` → `capReachedReport*`; `capReached && !reportRecommended` → `capReachedNarrow*`; `!hasMore && offset == 0` → `all`; `!hasMore && offset > 0` → `final*`; `hasMore` → `more*`). Both `ContinuationAnswerFormatterTest` (Java) and `chat.service.spec.ts` (Angular) execute this fixture. The server-only `showAllCap` / `showAllCapWithTotal` keys stay private inside `ContinuationService` and do not enter the shared predicate.

### 5.3 Per-Language Pack (`packs/{lang}/`)

`pack.yaml`:

```yaml
tag: ar
script: Arab                         # ISO 15924 script code (e.g., Latn, Arab, Cyrl, Deva)
unicode-blocks:                      # Integer code-point ranges (avoids YAML literal "\\u0600" escaping pitfalls)
  - { start: 0x0600, end: 0x06FF }
digit-zero-codepoints: [0x0660, 0x06F0] # Optional localized decimal digit '0' code points folded to ASCII '0'
fold-strategy: arabic                # Built-in fold strategy id: "default" | "arabic" (extensible via Spring bean)
fallback-prompt-name: "Arabic (العربية)"
```

`dml-intent-lexicon.yaml` (language-neutral keys; omitted keys default to empty collections; external overlays merge additively):

```yaml
lookahead-tokens: 6
mutative-verbs:
  - احذف
  - امسح
  - عدّل
ambiguous-verbs: []
preambles:
  - من
  - فضلك
read-intent-nouns: []
data-object-nouns: []
```

`continuation-lexicon.yaml` keeps the exact JSON property names from [`ContinuationLexicon.Raw`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/continuation/ContinuationLexicon.java#L278-L292): `max-tokens`, `preambles`, **`polite-tails`**, `linkers`, `next-keywords`, `next-multiword-phrases`, `prev-keywords`, `prev-multiword-phrases`, `page-nouns`, `first-modifiers`, `first-multiword-phrases`, `all-keywords`, `result-nouns`, `symbols-next`, `symbols-prev`, `disqualifier-nouns`. Omitted sections default to empty collections. Shared symbol shortcuts (`>>`, `<<`, `...`, `+`) live in `packs/_common/continuation-symbols.yaml`.

`normalizer.yaml` (all `stop-words` and pattern literals are folded via the pack's fold strategy at load time, and `CanonicalQuestionNormalizer` folds input before matching `temporal-patterns`):

```yaml
stop-words:
  - من
  - فضلك
  - لو
temporal-patterns:
  - "اليوم"
  - "امس"
  - "الاسبوع\\s+الماضي"
explicit-row-limit-patterns:
  - "(?:أعلى|أول|أفضل|آخر|حد)\\s+\\d+"
protected-navigation-words:
  - المزيد
  - التالي
  - السابق
  - كمل
  - صفحه
```

`planner-prompt-rules.md` (Stage 3 SQL planning — injected when `questionLanguage != dataLanguage`, max `2048` chars):

```markdown
- When the user asks in Arabic, translate entity literals, status names, and locations into their exact database-language equivalents (e.g. translate 'القاهرة' to `'Cairo'`, 'جديدة' to `'NEW'`) using the `samples` and `enum` hints listed in the schema below.
```

`answer-prompt-rules.md` (Stage 6 answer synthesis — injected when summarizing results in `tag`, max `2048` chars):

```markdown
- Only formulate conversational and explanatory sentences in Arabic.
- To avoid bidirectional rendering issues with numbers, present each item cleanly (e.g., on separate lines or with colons) and do not enclose database-language words in parentheses directly adjacent to numbers.
- Do not translate or transliterate database values (for example, keep `'Cairo'`, `'Dubai'`, `'Electronics'` verbatim).
```

---

## 6. Module-by-Module Design

### Core Types Summary

| Type | Module | Responsibility |
|---|---|---|
| `BoundaryCode` | `nabeh-api` | Enum of canonical continuation boundary codes (`NO_ACTIVE_QUERY`, `INVALID_NUMBER`, …) |
| `LocaleRegistry` | `nabeh-core` | Load `locales.json`, per-field merge, `normalizeTag`, required `direction`, subtag fallback, `enabledTags()` |
| `MessageRef` | `nabeh-core` | `(String key, Map<String, Object> args)` — core's only i18n output |
| `LanguagePacks` | `nabeh-core` | Load YAML pack records, merge DML lexicons, script-first detection, fold by strategy id |
| `IcuMessageFormatter` | `nabeh-spring-boot-starter` | Single backend formatter (ICU4J, `DOUBLE_OPTIONAL`, `nu-latn`, `Boolean` coercion hidden inside) |
| `MessageCatalog` | `nabeh-spring-boot-starter` | Flatten, subtag/default fallback, format `(tag, key, args)` / `(tag, MessageRef)`, pre-computed JSON + `ETag` |
| Login interceptor | `nabeh-server` | ~30-line `HandlerInterceptor` on `/login` & `/login-error` reading/writing one `nabeh-locale` cookie |

### 6.1 `nabeh-api` `[Phase 1]` (Zero Framework Dependencies — `@NullMarked`)

`nabeh-api` depends only on `org.jspecify:jspecify` and is `@NullMarked` ([`package-info.java`](../nabeh-api/src/main/java/io/github/nabehhq/nabeh/api/package-info.java#L1-L4)), so every new optional record component must be annotated `@Nullable`:

- **`BoundaryCode`** enum: `NO_ACTIVE_QUERY`, `INVALID_NUMBER`, `COUNT_TOO_LARGE`, `EXHAUSTED`, `PAGE_OUT_OF_RANGE`, `ALREADY_FIRST_PAGE`, `SHOW_ALL_CEILING`, `CAP_EXCEEDED`. Serializes as canonical enum name strings in JSON.
- **`AskRequest`** ([`AskRequest.java`](../nabeh-api/src/main/java/io/github/nabehhq/nabeh/api/AskRequest.java#L21-L45)):
  - Add `@Nullable String locale` (optional BCP 47 UI/caller hint, e.g., `"fr"`, `"ar"`) directly to the canonical record and update call sites. Update Javadoc (`"in English or Arabic"` → `"natural-language question"`).
- **`QueryResult`** ([`QueryResult.java`](../nabeh-api/src/main/java/io/github/nabehhq/nabeh/api/QueryResult.java#L18-L19)):
  - Update Javadoc (`"en" or "ar"` → `"BCP 47 language tag, e.g. en, ar, fr"`). Keep `warnings` as `List<String>`.
- **`PageInfo`** ([`PageInfo.java`](../nabeh-api/src/main/java/io/github/nabehhq/nabeh/api/PageInfo.java#L38-L41)):
  - Add three `@Nullable` trailing components directly to the canonical record (do **not** add `summaryKey`) and update call sites:
    - `@Nullable Boolean deterministicSummary` — `Boolean.TRUE` when `answer` is a deterministic continuation summary eligible for client re-formatting during `ChatService.loadPage(...)` merges (never `true` for LLM-synthesized answers).
    - `@Nullable Integer maxOffset` — interactive offset ceiling (eliminates `extractCapLimit` regex).
    - `@Nullable BoundaryCode boundaryCode` — replaces translated prefix checks in [`assistant-message.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/assistant-message/assistant-message.component.ts#L183-L184).

### 6.2 `nabeh-core` `[Phase 1 + Phase 4]` (Zero Spring, Zero ICU4J)

New package: `io.github.nabehhq.nabeh.core.i18n`:

- **`[Phase 1]` `LocaleDefinition`** record: `(String tag, String englishName, String nativeName, TextDirection direction, String formatLocale)` + `enum TextDirection { LTR, RTL }`.
- **`[Phase 1]` `LocaleRegistry`**: Loads `{location}/locales.json` across configured locations via Jackson 3 (`tools.jackson.databind.json.JsonMapper`). Later locations may override `defaultLocale` and deep-merge duplicate `tag` entries per field (later non-null field wins). Normalizes `tag` and `formatLocale` via shared `normalizeTag(String)` (`_` → `-`, rejecting blank/`"und"`), enforces `tag.length() <= 16`, requires `direction` (copying existing value on override, failing fast on new locales without `direction`), filters exposed tags by `nabeh.i18n.enabled-locales` (`enabledLocales()` / `enabledTags()` while retaining all registered locales internally for subtag/default fallback), exposes `normalizeEnabledTag(@Nullable String raw)` (validating `AskRequest.locale` before it reaches `VARCHAR(16)` columns or prompts), and resolves fallback chains by simple BCP 47 subtag reduction (`ar-EG` → `ar` → `defaultLocale` → `en`).
- **`[Phase 1]` `MessageRef`** record: `(String key, Map<String, Object> args)` — pure immutable data so `nabeh-core` never formats user-facing strings or pulls in `icu4j`.
- **`[Phase 4]` `ScriptDetector`**: Replaces the 4 duplicated `[\u0600-\u06FF]` checks. Matches text against registered `LanguagePack` integer Unicode code-point ranges (`start..end`), and detects whether a semantic model contains any script differing from `dataLanguage` (generalizing `SchemaIndexCoordinator.containsArabicScript`).
- **`[Phase 4]` `LanguagePack`** record & **`LanguagePacks`** registry:
  - Plain data record built from `packs/{lang}/` YAML/Markdown files (`tag`, `script`, `unicodeBlocks`, `digitZeroCodepoints`, `foldStrategyId`, `fallbackPromptName`, `continuationLexicon`, `dmlIntentLexicon`, `normalizerRules`, `plannerPromptRules`, `answerPromptRules`).
  - Deterministic additive merge order: built-in `classpath:nabeh/i18n/packs/` → subsequent `nabeh.i18n.locations` entries in order (no `ServiceLoader`, no `replace: true`).
  - Fold strategies live in a `Map<String, UnaryOperator<String>>` with built-in `"default"` (Unicode trim + `Locale.ROOT` lowercase + optional diacritic strip) and `"arabic"` (existing [`BilingualCharacterFolder.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/guard/BilingualCharacterFolder.java#L12-L38) logic), extensible via a Spring bean map in starter when a third script/orthography (e.g., `"turkish"`) is needed. [`ContinuationTextNormalizer.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/continuation/ContinuationTextNormalizer.java#L19-L73) remains a separate continuation tokenizer so DML tokenization is never accidentally altered.
  - Always loads **all built-in `packs/{lang}/`** (including `en`!) into **`mergedDmlIntentLexicon()`** regardless of `nabeh.i18n.enabled-locales` so hiding a UI locale never weakens DML guard safety. Merges `lookahead-tokens` and `max-tokens` via `Math.max(...)`.
  - Exposes **`detectLanguage(String text, @Nullable String requestedLocale)`** (simple, deterministic, D12):
    1. Validate `requestedLocale` via `LocaleRegistry.normalizeEnabledTag(...)`.
    2. Check registered non-default script blocks (`ScriptDetector`). If **exactly one** non-default script matches (e.g., Arabic script typed while UI is English), return that pack's tag.
    3. Otherwise return the validated `requestedLocale` if present, else `defaultLocale`.
  - Exposes `mergedContinuationLexicon()`, `mergedDmlIntentLexicon()`, `mergedStopWords()`, `mergedTemporalPatterns()`, `mergedExplicitRowLimitPatterns()`.

Refactored `nabeh-core` classes:
- **`[Phase 1]` `ContinuationAnswerFormatter`**: Pure key/arg resolver returning `MessageRef` (no string formatting in core). Evaluates the 6-row page-summary predicate matching `page-summary-cases.json` and the exhaustive `BoundaryCode` switch.
- **`[Phase 4]` `ContinuationIntentClassifier`**: Accepts optional `@Nullable String requestedLocale`, calls `LanguagePacks.detectLanguage(trimmed, requestedLocale)` for lexical continuations, and **preserves `detectedLanguage = null` on symbol shortcuts (`>>`, `<<`)** ([`ContinuationIntentClassifier.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/continuation/ContinuationIntentClassifier.java#L67-L71)) so `ContinuationService` keeps an active query's `record.language()` intact. Merges `protectedNavigationWords` from active packs.
- **`[Phase 4]` `ContinuationLexicon` & `DmlIntentLexicon`**: Use the language-neutral per-pack YAML schema exclusively and load through `LanguagePacks`; delete `classpath:nabeh/{continuation,dml-intent}-lexicon.yaml`, legacy `english-*`/`arabic-*` keys, and `loadDefault()` / `load(DEFAULT_LOCATION)`.
- **`[Phase 4]` `CanonicalQuestionNormalizer`**: Folds input via active pack fold strategies **before** matching folded `temporal-patterns` and folded `stop-words` from `LanguagePacks`.
- **`[Phase 4]` `SqlLimits`**: Builds `EXPLICIT_ROW_LIMIT` by joining validated patterns from active packs (compiled once at startup).
- **`[Phase 4]` `SchemaPromptRenderer`**:
  - Keeps `Locale.ROOT` / `Locale.ENGLISH` on `renderTemporalContext` ([`SchemaPromptRenderer.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/semantic/SchemaPromptRenderer.java#L161-L162)) and dialect headers ([L182, L185](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/semantic/SchemaPromptRenderer.java#L182-L185)) so SQL prompt timestamps remain ISO-ASCII digits.
  - Updates `render(SemanticModel, SchemaPromptSelection, @Nullable String questionLanguage)` directly (updating existing call sites).
  - Renders language rules dynamically from `LocaleRegistry`, `dataLanguage`, and **`planner-prompt-rules.md`** (never `answer-prompt-rules.md`), and generalizes `" | Sample English values: ["` ([`SchemaPromptRenderer.java`](../nabeh-core/src/main/java/io/github/nabehhq/nabeh/core/semantic/SchemaPromptRenderer.java#L264)) to `" | Sample values (" + dataLanguageName + "): ["`.

### 6.3 `nabeh-spring-boot-starter` & `nabeh-mcp` `[Phase 2; LanguagePacks wiring in Phase 4]`

- **Dependencies:** Add `com.ibm.icu:icu4j` as a direct dependency in `nabeh-spring-boot-starter` (version managed via `<icu4j.version>` in root `pom.xml`, inherited transitively by `nabeh-server`).
- **`[Phase 2]` `NabehI18nProperties`** (registered on [`NabehProperties.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/properties/NabehProperties.java)): see §7.
- **`[Phase 2]` `IcuMessageFormatter`**: Single backend formatter wrapping `com.ibm.icu.text.MessageFormat`. Encapsulates:
  - Explicit `MessagePattern.ApostropheMode.DOUBLE_OPTIONAL` (never relying on ICU4J defaults).
  - `ULocale.forLanguageTag(formatLocale + "-u-nu-latn")` (keeping Latin digits for `#` and counts while preserving `pluralLocale` CLDR plural rules — callers never append `-u-nu-latn`).
  - Defense-in-depth `Boolean` → `"true"`/`"false"` coercion.
- **`[Phase 2]` `MessageCatalog`**: Probes exact `{location}/messages/{tag}.json` paths for all tags registered in `LocaleRegistry` (never globbing `classpath:`, and loading base/default catalogs even if hidden by `enabled-locales`), flattens nested objects to dot keys, merges override layers, caches compiled ICU patterns per `(tag, key)`, formats `(tag, key, args)` and `(tag, MessageRef)` via `IcuMessageFormatter` with fallback `requested → base subtag → defaultLocale → en → key`, and pre-computes merged UTF-8 JSON bytes + SHA-256 `ETag` per enabled `tag` at startup for `NabehI18nController`.
- **`[Phase 2]` `NabehI18nAutoConfiguration`** (registered in `AutoConfiguration.imports`):
  - Annotated `@AutoConfiguration(before = { NabehAutoConfiguration.class, NabehChatHistoryAutoConfiguration.class, NabehSavedQueryAutoConfiguration.class, NabehNotificationAutoConfiguration.class })`.
  - **Docker Leyden AOT safety:** `LocaleRegistry`, `MessageCatalog`, `IcuMessageFormatter`, `LanguagePacks` `[Phase 4]` (collecting optional custom fold-strategy Spring beans), and `CanonicalQuestionNormalizer` `[Phase 4]` **must not** be gated on `@ConditionalOnBean(name = "nabehDataSource")` or `nabeh.web.enabled=true` so [`docker/server/Dockerfile`](../docker/server/Dockerfile#L46-L54)'s datasource-less AOT run succeeds.
  - Only `NabehI18nController` carries `@ConditionalOnWebApplication(type = SERVLET)` and `@ConditionalOnProperty(prefix = "nabeh.web", name = "enabled", havingValue = "true", matchIfMissing = true)`.
  - Never registers a Spring `MessageSource` bean.
- **`[Phase 2]` `CallerLocaleResolver`** (optional `@FunctionalInterface`, mirroring [`CallerEmailResolver.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/notification/CallerEmailResolver.java)): `Optional<String> resolveLocale(@Nullable HttpServletRequest request, CallerScope caller)`. Used **only** to populate `preferredLocale` on `GET /nabeh/api/me` and as a fallback when creating a schedule without an explicit `notifyLocale` — not on every `/ask`.
- **`[Phase 2]` `StoredCursorSnapshot` & `NabehChatHistory`**:
  - Already annotated `@JsonIgnoreProperties(ignoreUnknown = true)`. Add `@Nullable Boolean deterministicSummary`, `@Nullable Integer maxOffset`, and `@Nullable BoundaryCode boundaryCode` directly to the canonical `StoredCursorSnapshot` constructor (existing persisted `pagination_json` rows lacking `deterministicSummary` deserialize as `null` and are **not** treated as deterministic).
  - Add one private **`copy(...)`** helper on [`StoredCursorSnapshot.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/StoredCursorSnapshot.java) so `withCursorAdvance` (both branches) and `withSyncedServedRows` never drop the new fields; update `from`, both `forBoundaryNotice` overloads, and `toPublicPageMap()` to include all three fields.
  - Update `NabehChatHistory.recordPageAdvance` ([`NabehChatHistory.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/history/NabehChatHistory.java#L155)) to format `ContinuationAnswerFormatter.formatPageSummary(...)`'s `MessageRef` through `MessageCatalog`.
- **Pipeline, report & controller updates:**
  - `[Phase 2]` `AskHttpRequest` & `NabehChatController` ([`NabehChatController.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/web/NabehChatController.java#L161), [L179](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/web/NabehChatController.java#L179)): Add `@Nullable String locale` and pass it straight into `AskRequest` (no full login-chain resolution on every ask; `nabeh-core` validates `AskRequest.locale` via `LocaleRegistry.normalizeEnabledTag` so HTTP, MCP, report replay, and programmatic callers share one rule).
  - `[Phase 2]` `NabehChatControllerAdvice`: Keep RFC 7807 `ProblemDetail` (`code`, `message`) without leaking raw SQL or schema internals; attach `ex.getDetails()` as `"details"` when non-empty (reusing `NabehException.getDetails()` instead of introducing `err.args`).
  - `[Phase 4]` `QueryCacheKey`: Inject the `LanguagePacks`-backed `CanonicalQuestionNormalizer` bean into `DefaultSqlPlanner` and `DefaultNabehService` (including `DefaultNabehService.Builder` for its fallback `new DefaultSqlPlanner(...)` at `DefaultNabehService.java:383`), passing it to `QueryCacheKey.of(..., normalizer, clock)`.
  - `[Phase 4]` `ReportGenerationService` ([`ReportGenerationService.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/report/ReportGenerationService.java#L217)): Construct `DmlIntentGuard` directly from `LanguagePacks.mergedDmlIntentLexicon()`.
  - `[Phase 4]` `SqlCandidateExtractor`: Replace static `containsArabic` with `detectLanguage(String, @Nullable String requestedLocale)` delegating to `LanguagePacks`, updating call sites directly.
  - `[Phase 2; prompt split Phase 4]` `DefaultNabehService`:
    - `[Phase 4]` `synthesizeAnswer`: Uses `LocaleRegistry.resolve(language)` + **`answer-prompt-rules.md`**. **Preserve the leading prefix** `"Summarize the following data into a clear, concise natural language response in "` ([`DefaultNabehService.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/DefaultNabehService.java#L1409), [L1418](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/pipeline/DefaultNabehService.java#L1418)) so `DemoApplicationTest` and `DefaultNabehServiceTest` keep passing.
    - `[Phase 2]` `synthesizeScalarAnswer`: Uses `MessageCatalog` keys (`chat.scalar.*`).
    - `[Phase 2]` Format the two user-facing truncation warnings at `DefaultNabehService.java:1365-1384` server-side via `MessageCatalog` (`warnings.resultLimited`, `warnings.partialTotalShown`) in the turn language, keeping `QueryResult.warnings` as `List<String>` across cache, MCP, and explain plans (snapshot-rendered like `answer` under NG8).
  - `[Phase 4]` `DefaultSqlPlanner`: Pass `questionLanguage` into **both** `SchemaPromptRenderer.render(...)` call sites (`DefaultSqlPlanner.java:374` and `maybeExpandSelection` at `:920`); parameterize `interpretQuestion` (`L860-L862`) dynamically using `LocaleRegistry` + `dataLanguage`.
  - `[Phase 2; classifier Phase 4]` `ContinuationService`: Formats `ContinuationAnswerFormatter`'s `MessageRef` through `MessageCatalog`; formats server-only `continuation.pageSummary.showAllCap` / `showAllCapWithTotal` and `continuation.boundary.showAllCeiling` / `capExceeded` via a private helper; populates `deterministicSummary`, `maxOffset`, and `BoundaryCode` on `PageInfo`; passes validated `request.locale()` into `ContinuationIntentClassifier` `[Phase 4]`; keeps `record.language()` on symbol continuations where `intent.detectedLanguage() == null` (`ContinuationService.java:159`).
  - `[Phase 4]` `SchemaIndexCoordinator`: Uses `LanguagePacks.containsNonDataLanguageScript(model, dataLanguage)` so the multilingual `EmbeddingModel` warning generalizes beyond Arabic.
  - `[Phase 2]` `JdbcChatHistoryStore.java:486` / `InMemoryChatHistoryStore.java:411`: Keep persisted `"New chat"` sentinel as-is for old rows (NG8 snapshot rule; client-side `common.newChat` applies to newly created/empty titles).
  - `[Phase 2]` `ScheduleCompiler`: Replace static English `summarize(...)` / `onceSummary(...)` methods with locale-aware instance methods backed by `MessageCatalog` + `LocaleDefinition.formatLocale()`, updating call sites and `ScheduleCompilerTest`.
  - `[Phase 2]` `NotificationService` & `NotificationEmailRenderer`:
    - Inject **`MessageCatalog` + `LocaleRegistry` directly** into `NotificationEmailRenderer` (it constructs a private `freemarker.template.Configuration(Configuration.VERSION_2_3_34)`).
    - Subject templates preserve `{prefix}` (`nabeh.notification.email.subject-prefix`), `({format})`, and `"Scheduled report failed"` wording; run `NotificationEmailRenderer.sanitizeHeaderText(...)` **after** ICU interpolation to neutralize any CR/LF in external overrides.
    - FreeMarker [`_layout.ftlh`](../nabeh-spring-boot-starter/src/main/resources/templates/nabeh/notification/_layout.ftlh#L3): Bind `<html lang="${locale}" dir="${direction}">`, flip status-badge `<td align="${direction == 'rtl' ? 'left' : 'right'}">`, and render labels via template vars (forbidding `?no_esc`).
    - `NotificationService` uses `event.locale()` (falling back to `nabeh.i18n.default-locale`), `LocaleDefinition.formatLocale()`, and `notification.inbox.*` keys when snapshot-rendering `nabeh_notifications.title`/`message` and row/byte counts.
- **`[Phase 2]` Per-schedule notification locale (`012-schedule-locale.yaml` + `db/sql/012-schedule-locale.sql`):**
  - Add `notify_locale VARCHAR(16) NULL` to `nabeh_schedules` (`context: report-jdbc`, included in [`db.changelog-master.yaml`](../nabeh-spring-boot-starter/src/main/resources/db/changelog/db.changelog-master.yaml#L76-L78)). Existing rows migrate as `NULL` and fall back to `nabeh.i18n.default-locale`.
  - Add `db/sql/012-schedule-locale.sql` to `JdbcScheduleRepositoryTest` (and update `docs/configuration.md`, `docs/saved-queries.md`, `docs/notifications.md`).
  - Add `@Nullable String notifyLocale` directly to canonical records and update call sites:
    - [`ScheduleRows.StoredSchedule`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/savedquery/repository/ScheduleRows.java#L18-L33) (24-arg).
    - [`ScheduleRows.PausedSchedule`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/savedquery/repository/ScheduleRows.java#L53-L56) (12-arg; `JdbcScheduleRepository.java:191,316` and `InMemoryScheduleRepository.java:304,317` pass `row.notifyLocale()`).
    - `NotificationService.ScheduleNotificationSettings` (4-arg). **Required** so [`ScheduleService.patch`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/savedquery/schedule/ScheduleService.java#L187-L205)'s `nameOnly` short-circuit (`resolvedNotif.equals(currentNotif)`) does not silently drop `notifyLocale`-only updates. Inject `LocaleRegistry` + optional `CallerLocaleResolver` directly into `ScheduleService` (handling `ScheduleService.java:834` when `NotificationService` bean is absent, plus `:176`, `:807`, `:896` `notifyInvalidCronPaused` passing `pausedSchedule.notifyLocale()`, and `:929`). (`definitionKey` does not hash `notifyLocale`.)
    - [`NabehScheduleController.NotificationsBody`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/savedquery/NabehScheduleController.java#L46-L54) and `NotificationsView` (and `ScheduleService.NotificationsWrite`). Validate explicit values strictly via `LocaleRegistry.normalizeEnabledTag` (`400 INVALID_LOCALE` otherwise); on `create` when omitted, fall back to `nabeh-locale` cookie → `CallerLocaleResolver` → `Accept-Language` → `defaultLocale`; on `patch`, keep existing `notify_locale` unless explicitly supplied. `NotificationsView.notifyLocale` is non-PII and safe to display even when `!mine`.
    - [`ScheduleNotificationEvent`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/notification/ScheduleNotificationEvent.java#L13-L44) — annotate with `@JsonIgnoreProperties(ignoreUnknown = true)` and add `@Nullable String locale` directly to the canonical 19-arg record and `reportReady` / `reportFailed` / `schedulePaused` factories. *(Rolling-upgrade note: Jackson 3's default `ObjectMapper` disables `FAIL_ON_UNKNOWN_PROPERTIES`, so `@JsonIgnoreProperties(ignoreUnknown = true)` mainly protects strict-mode hosts/deserializers; in a strict-mode mixed cluster, older pods reading `payload_json` written by new pods still fail on `locale` — ship the annotation in a prior release or perform a full restart.)*
- **`[Phase 2]` `nabeh-mcp`:** Add optional `@Nullable String locale` parameter to `NabehAskTool` (wired into `NabehMcpTools.java:207-208`); rely on `LocaleRegistry.normalizeEnabledTag` in `nabeh-core`; change `"Arabic or English"` in `@McpTool` / `@McpToolParam` descriptions to language-neutral wording.

### 6.4 Angular 20 SPA `[Phase 3]` (`nabeh-spring-boot-starter/src/main/webapp`)

- **Dependencies:** Add `@jsverse/transloco` and `@jsverse/transloco-messageformat` (ICU MF1 support). Optionally add `@jsverse/transloco-keys-manager` as a devDependency. *(Note: if strict CSP without `'unsafe-eval'` is adopted later, verify the MessageFormat plugin avoids `new Function(...)` or use AST-interpreted `@formatjs/intl-messageformat`.)*
- **Asset mapping (`angular.json`):** Map canonical JSON files directly in `assets` for **both** `build` ([`angular.json`](../nabeh-spring-boot-starter/src/main/webapp/angular.json#L26-L31)) and `test` ([`angular.json`](../nabeh-spring-boot-starter/src/main/webapp/angular.json#L85-L90)) so `ng serve`, `ng build --watch`, `ng test`, and `copy-dist.js` always carry the canonical files with zero copy drift:
  ```json
  { "glob": "locales.json", "input": "../../../../nabeh-core/src/main/resources/nabeh/i18n", "output": "i18n" },
  { "glob": "*.json", "input": "../../../../nabeh-core/src/main/resources/nabeh/i18n/messages", "output": "i18n" }
  ```
- **Bootstrap (`app.config.ts`):** Register `provideTransloco(...)` with a `TranslocoLoader` fetching `${api.basePath}/api/i18n/messages/${lang}` and falling back to `./i18n/${lang}.json` (offline/tests). Load `locales.json` via `provideAppInitializer` before first paint alongside `AuthService.loadCurrentUser()`.
- **`LayoutService` (single `nabeh-locale` cookie — drop `localStorage`):**
  - Generalize `locale` from `signal<'en' | 'ar'>('en')` to `signal<string>('en')` validated against `availableLocales: Signal<LocaleDefinition[]>`.
  - Add computed `direction` and `formatLocale` signals.
  - On `applyLocale(tag, { persist = false } = {})`: validate `tag` against `availableLocales()` **and** `/^[A-Za-z0-9-]{2,16}$/`; call `transloco.setActiveLang(tag)`; call `primeNg.setTranslation(...)` (deriving month/day names via `Intl.DateTimeFormat(formatLocale, ...)` **plus** `today`, `clear`, `emptyMessage`, and `emptyFilterMessage` from `primeng.*` catalog keys); set `document.documentElement.lang` and `dir`. **Only when `persist === true`** (explicit user choice via navbar), write the `nabeh-locale` cookie using normalized `Path` matching the server (`api.basePath` normalized, `; SameSite=Lax; Max-Age=31536000`, adding `; Secure` when `window.location.protocol === 'https:'`) — **never** persist inferred fallback locales (prevents re-shadowing OIDC `preferredLocale`).
  - Startup precedence (**resolved once, after both `locales.json` and `AuthService.loadCurrentUser()` (`/api/me`) settle**): valid `nabeh-locale` cookie → `me.preferredLocale` (from `GET /nabeh/api/me`) → `navigator.language` matched against enabled locales → `defaultLocale` → `en`, calling `applyLocale(resolved, { persist: false })`.
  - Provide `setLocale(tag)` (calling `applyLocale(tag, { persist: true })`) and keep `toggleLocale()` cycling across enabled locales with `persist: true`.
- **`NavbarComponent`:** Replace `'Language · العربية' : 'Language · English'` ([`navbar.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/navbar/navbar.component.ts#L33)) with dynamic menu items built from `layout.availableLocales()` (`nativeName`).
- **`ChatService` & `AssistantMessageComponent`:**
  - Pass `locale: this.layout.locale()` in `ChatService.sendQuestion(...)` body (`AskHttpRequest`).
  - Delete `DETERMINISTIC_CONTINUATION_RE`, `extractCapLimit`, and hardcoded `formatContinuationSummary` prose from [`chat.service.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/core/services/chat.service.ts#L69-L127).
  - Inside **`async loadPage(messageId, cursor, append)`** (both `loadNextPage` and `loadPreviousPage`), when `prevPag?.continuation && prevPag.deterministicSummary && mergedRows.length > 0`, evaluate the 6-row `continuation.pageSummary.*` predicate (verified against `page-summary-cases.json`) on `(mergedOffset, mergedRows.length, mergedTotalRowCount, mergedHasMore, mergedCapReached, mergedReportRecommended)` and format via `await firstValueFrom(this.transloco.selectTranslate(key, args, prevRes.language || this.layout.locale()))`.
  - Translate `contextNote()` (`msg.role === 'note'`) in `chat-messages.component.html` via Transloco key rather than storing English prose on `msg.text`.
  - Update [`assistant-message.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/assistant-message/assistant-message.component.ts#L183-L202) to check `p.boundaryCode === 'INVALID_NUMBER'` instead of prose prefixes, and use chip action IDs (`{ action: 'NEXT_PAGE' | 'EXPORT_REPORT', label }`) instead of comparing rendered text (`chip === 'التالي'`).
  - Map error cards via `errors.{err.code}` interpolating `err.details` (reusing `NabehException.details`), falling back to `err.message` when the key is absent (NG5). Render server-formatted `QueryResult.warnings` strings directly (`dir="auto"`).
- **Dates, relative time, RTL icons & CSS:**
  - Replace all 5 hardcoded `'en-GB'` `Intl.DateTimeFormat` calls and unparameterized `toLocaleDateString()`/`toLocaleString()` calls (`notification-popover`, `reports-page`, `saved-queries-page`) with `layout.formatLocale()`.
  - Replace hardcoded relative-time strings (`just now`, `${mins}m ago`) with `Intl.RelativeTimeFormat(layout.formatLocale(), { numeric: 'auto' })`.
  - Keep [`schedule-dialog.component.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/schedule-dialog/schedule-dialog.component.ts#L341) `'en-CA'` (documented as machine `YYYY-MM-DD` extraction).
  - Flip `pi-chevron-left` / `pi-chevron-right` pagination icons under `[dir="rtl"]` in `assistant-message.component.html`.
  - Migrate physical `left`/`right` layout properties in `saved-queries-page.component.scss` (9 `text-align: left`/`right` → `start`/`end`) and `sql-card.component.scss:43` (`margin-left: auto` → `margin-inline-start: auto`) to CSS logical properties. **Keep `sql-card.component.scss:7,128` (`text-align: left`)** untouched because SQL code blocks stay `dir="ltr"` (NG1).
  - Replace `isArabic(text)` UI usages with locale/script-aware `directionForText(text)` (or `dir="auto"` on user-supplied names/titles); keep `dir="ltr"` on SQL/code/numeric IDs.
- **Schedule dialog:** Add optional Notification Language selector populated from `layout.availableLocales()` bound to `notifications.notifyLocale`.
- **Template extraction:** Extract remaining hardcoded English UI chrome across components/dialogs into `messages/{en,ar}.json` (never using `[innerHTML]` on translated output).

### 6.5 `nabeh-server` `[Phase 2]`

- **Dependencies:** Inherits `com.ibm.icu:icu4j` transitively from `nabeh-spring-boot-starter`.
- **`ServerCallerLocaleResolver` (`@Component`):** Mirrors [`ServerCallerEmailResolver.java`](../nabeh-server/src/main/java/io/github/nabehhq/nabeh/server/security/ServerCallerEmailResolver.java#L33-L39) (`SecurityContextHolder.getContext()`, fallback to `request.getUserPrincipal() instanceof Authentication`, rejecting `!auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken`) by implementing `CallerLocaleResolver` from `OidcUser.getLocale()` validated via `LocaleRegistry.normalizeEnabledTag` (returning `Optional.empty()` on blank/`"und"`/unknown/disabled tags). Add optional `@Nullable String preferredLocale` to `GET /nabeh/api/me` (`NabehLoginController.MeResponse`) so first OIDC logins adopt the user's IdP locale. *(Operational note: `application-keycloak.properties:21` already requests `scope=openid,profile,email`; Keycloak emits the `locale` claim only when the user has a `locale` attribute and the `locale` protocol mapper is enabled inside `profile`.)*
- **Thymeleaf `login.html`, `/login-error` & lightweight login cookie interceptor (no `MessageSource`, no `CookieLocaleResolver`):**
  - Align hardcoded `"/nabeh/login"`, `"/nabeh/login-error"`, and `"/nabeh/logout"` paths in [`NabehSecurityConfig.java`](../nabeh-server/src/main/java/io/github/nabehhq/nabeh/server/security/NabehSecurityConfig.java#L91-L102) (`:93-101,124`) to `normalizedWebPath` so cookie `Path` and switcher links stay consistent if `nabeh.web.path` is customized.
  - Attach a ~30-line `HandlerInterceptor` on `${webPath}/login` and `${webPath}/login-error`:
    1. If `?lang=` is present and passes `LocaleRegistry.normalizeEnabledTag`, set the `nabeh-locale` cookie (`Path = (contextPath + normalizedWebPath) || "/"`, `SameSite=Lax`, `Secure` matching `server.servlet.session.cookie.secure` or `request.isSecure()`, non-`HttpOnly`, `Max-Age = 31536000`) and store that tag as a request attribute. Ignore invalid/disabled `?lang=` tags.
    2. Otherwise read the `nabeh-locale` cookie (validated via `normalizeEnabledTag`) → `Accept-Language` (with subtag reduction) → `defaultLocale` → `en`, **without emitting `Set-Cookie`**.
  - `NabehLoginController` formats the ~10 `auth.login.*` keys directly via `MessageCatalog` into a `login` model map alongside `lang`, `dir`, and `locales`. `login.html` renders `th:text="${login.title}"` (forbidding `th:utext`), `<html th:lang="${lang}" th:dir="${dir}">`, and plain `<a th:href>` switcher links targeting only the fixed server path (`loginError ? webPath + '/login-error' : webPath + '/login'`) with `?lang={tag}` (never forwarding `request.getRequestURI()` or arbitrary query params).
- **Security:** Keep `/nabeh/api/i18n/**` behind the normal authenticated chain (`login.html` renders server-side and needs no public JSON endpoint).

---

## 7. Configuration Properties (`nabeh.i18n.*`)

| Property | Default | Description |
|---|---|---|
| `nabeh.i18n.default-locale` | `en` | Fallback BCP 47 tag when no request/user/pack locale matches. Must be an enabled locale in `LocaleRegistry`. |
| `nabeh.i18n.enabled-locales` | `[]` (all in `locales.json`) | Single exposure allow-list restricting which registered locales are exposed in UI/API/cookies (e.g., `en,ar,fr`). **Does not** disable built-in DML guard packs (D7), and base/default catalogs still load internally for subtag fallback. |
| `nabeh.i18n.data-language` | `en` | Language in which text values are stored in the analytics DB (used by `SchemaPromptRenderer` and `SchemaIndexCoordinator` multilingual-embedder checks). |
| `nabeh.i18n.locations` | `["classpath:nabeh/i18n/"]` | Ordered list of `classpath:` or `file:` directories containing `locales.json`, `messages/{tag}.json`, and/or `packs/{tag}/`. Later entries override earlier entries at key/field level and merge additively for packs. **Classpath caveat:** `ClassLoader.getResource(...)` returns only the first match for an identical path, so host JAR overrides must use a **distinct classpath prefix** (e.g., `classpath:custom-i18n/`) or `file:/...`, not another JAR at `classpath:nabeh/i18n/`. |
| `nabeh.i18n.cache-ttl` | `PT1H` | Cache duration for merged JSON API responses (`Cache-Control` + `ETag`). `PT0S` disables caching during development. |

---

## 8. HTTP API Contract

Mounted under `${nabeh.web.path}/api/i18n` by `NabehI18nController` (only when servlet web app & `nabeh.web.enabled=true`):

| Method & Path | Response | Notes |
|---|---|---|
| `GET /nabeh/api/i18n/locales` | `200 OK` `{ "defaultLocale": "en", "locales": [ ... ] }` | Enabled locales only, ordered as configured. Serves pre-computed `ETag` (`304 Not Modified` on `If-None-Match`) + `Cache-Control: private, max-age=...`. |
| `GET /nabeh/api/i18n/messages/{tag}` | `200 OK` nested JSON object matching `messages/{lang}.json` (merged with base subtag + default fallback) | Strict lookup against `LocaleRegistry.enabledTags()` (`404` otherwise). Serves pre-computed UTF-8 bytes & `ETag` (`304` on match) with zero per-request serialization. |

*(In `nabeh-spring-boot-starter`, if a host app leaves Nabeh anonymous/unauthenticated, these endpoints inherit the host's security rules identically to `/api/schema`.)*

---

## 9. Adding a New Language (Contributor Checklist)

Example: adding French (`fr`) or Turkish (`tr`):

1. Add an entry to `locales.json` (`tag` `<= 16` chars, `englishName`, `nativeName`, required `direction`, `formatLocale`).
2. Add `messages/fr.json` translated from `messages/en.json` using ICU MF1 syntax.
3. Add `packs/fr/` (`pack.yaml`, `continuation-lexicon.yaml`, `dml-intent-lexicon.yaml`, `normalizer.yaml`, optional `planner-prompt-rules.md` and `answer-prompt-rules.md`).
4. If the language needs custom orthographic folding beyond `"default"` / `"arabic"` (e.g., Turkish `İ/ı` dotless-I folding), register a `UnaryOperator<String>` under `"turkish"` in the fold-strategy map (via a Spring bean in starter/host) and set `fold-strategy: turkish` in `pack.yaml`.
5. Run `./mvnw test` — parity, ICU syntax, regex safety, and undeclared-file CI checks validate everything. Zero Java `if` statements or Angular component edits are required.

---

## 10. Security & Safety

- **No path traversal on `/api/i18n/messages/{tag}`:** Lookups resolve exclusively against pre-built in-memory maps keyed by `LocaleRegistry.enabledTags()`; `{tag}` is never concatenated onto filesystem or classpath paths.
- **ReDoS mitigation for external `normalizer.yaml`:** Cap pattern count (`<= 64`) and length (`<= 256` chars), compile once at startup, reject obvious nested-quantifier constructs, and execute a startup linear-time smoke match against a synthetic 2,000-char non-matching string.
- **Prompt budget protection:** Cap `planner-prompt-rules.md` and `answer-prompt-rules.md` at `<= 2048` chars each so external overrides cannot exhaust `SchemaPromptRenderer`'s `16_000`-char `maxPromptChars` and trigger silent table/column drops.
- **Trust boundary for prompt rules:** Only operators control `nabeh.i18n.locations`; prompt rule files are never loaded from user requests or database rows.
- **XSS & HTML injection safety:** Forbid `?no_esc` in FreeMarker `.ftlh` templates, `th:utext` in `login.html`, and `[innerHTML]` on Transloco outputs.
- **Header / CR-LF sanitization:** Call `NotificationEmailRenderer.sanitizeHeaderText(...)` **after** ICU subject formatting so even an external `file:` message override containing `\r`/`\n` cannot inject SMTP headers.
- **Cookie hardening:** Single `nabeh-locale` cookie with normalized `Path`, `SameSite=Lax`, `Secure` on HTTPS, non-`HttpOnly`, written **only** on explicit user selection (`?lang=` or navbar), and validated strictly against `LocaleRegistry.enabledTags()` (`/^[A-Za-z0-9-]{2,16}$/`).
- **Login switcher open-redirect safety:** `<a th:href>` targets only fixed server paths (`${webPath}/login` or `${webPath}/login-error`), never `request.getRequestURI()` or forwarded query params.
- **DML guard integrity:** Always load all built-in DML packs regardless of `enabled-locales`; overlays merge additively only (cannot empty `mutative-verbs`).
- **Fallback chain:** `requested (e.g., ar-EG) → base subtag (ar) → defaultLocale (en) → en → key literal` (missing built-in keys fail CI via `MessageCatalogParityTest`).

---

## 11. Testing Strategy & CI Guardrails

- **`nabeh-core` unit tests:**
  - `LocaleRegistry`: `normalizeTag` (`"en_US"`, `"ar_EG"`, `"zh_Hans_CN"`, rejecting blank/`"und"`/`>16` chars), per-field deep merge across locations, required `direction` check (override inherits existing; brand-new without `direction` fails), `normalizeEnabledTag` rejecting unknown/disabled `AskRequest.locale`, and subtag fallback (`ar-EG` → `ar` → `defaultLocale` → `en`).
  - `ContinuationAnswerFormatterTest`: asserts returned `MessageRef` (`key` + `args`) against the shared `nabeh-core/src/test/resources/i18n/page-summary-cases.json` fixture and all 8 `BoundaryCode` enum values.
  - `LanguagePacks`: `enabled-locales=ar` still blocks English `DELETE`/`DROP`/`TRUNCATE` prompts via `DmlIntentGuard`; `ContinuationIntentClassifier` keeps `detectedLanguage = null` on `>>` / `<<`; `detectLanguage(text, requestedLocale)` selects unambiguous non-default script (Arabic in `en` UI), keeps validated `requestedLocale` for same-script (`fr` vs `en`) and mixed-script inputs, and falls back to `defaultLocale` when invalid/absent; `QueryCacheKey.of(..., normalizer, clock)` uses pack `stop-words` and folded `temporal-patterns`; `pack.yaml` integer code-point ranges parse accurately; ReDoS & prompt-size caps reject pathological external files.
- **`nabeh-spring-boot-starter` tests:**
  - `MessageCatalogParityTest`: scans `nabeh-core/src/main/resources/nabeh/i18n/{messages,packs}` on disk for undeclared files outside `locales.json`; verifies every `messages/*.json` parses cleanly, flattens without collisions, matches `messages/en.json` keys and ICU placeholder names/types, and compiles cleanly under ICU4J `MessageFormat`.
  - `IcuMessageFormatter` & `MessageCatalog`: tests `count = 0, 1, 2, 3, 10, 11, 99, 100, 101` against `ar.json`, explicitly asserting **`ar` + `count=11` contains `"11"`, NOT `"١١"`** (`nu-latn`); asserts `DOUBLE_OPTIONAL` apostrophes on French strings (`L'utilisateur`, `d'afficher`, doubled `''`); asserts `showAllCeiling`, `capExceeded`, and `showAllCap*` string `select` variants; verifies `enabled-locales=fr-CA` still loads `fr` and `en` catalogs for fallback; verifies Arabic continuation summaries end-to-end.
  - `StoredCursorSnapshot`: verifies `copy(...)`, `from`, both `forBoundaryNotice`, both `withCursorAdvance` branches, `withSyncedServedRows`, and `toPublicPageMap` preserve `deterministicSummary`, `maxOffset`, and `BoundaryCode`, and existing `pagination_json` without `deterministicSummary` deserializes as `null` (not deterministic).
  - Schedule locale, email, warnings & AOT: verifies `012-schedule-locale.yaml` + `db/sql/012-schedule-locale.sql` (`JdbcScheduleRepositoryTest`), `ScheduleService.patch` changing *only* `notifyLocale`, `400 INVALID_LOCALE`, `ScheduleNotificationEvent` unknown-property JSON deserialization, server-formatted `warnings.resultLimited` / `warnings.partialTotalShown` in `QueryResult.warnings`, email `{prefix}`/`({format})` + post-ICU header sanitization, `ar` (`rtl`) vs `en` (`ltr`) rendering, and datasource-less AOT startup (`nabeh.web.enabled=false`). Updates `ScheduleCompilerTest`, `StoredCursorSnapshotTest`, and `NabehChatHistoryContinuationTest` to the new canonical signatures.
  - `NabehI18nController`: verifies `GET /nabeh/api/i18n/locales` & `/messages/ar`, `ETag` `304`, `404` for unknown/disabled/traversal tags (`..%2Far`), and external `file:` + distinct-prefix `classpath:custom-i18n/` overrides.
- **`nabeh-server` tests:**
  - Verifies `ServerCallerLocaleResolver` OIDC `locale` claim precedence (valid vs unknown tag) on `GET /nabeh/api/me` (`preferredLocale`) and AOT datasource-less startup.
  - Verifies `GET /nabeh/login?lang=ar` and `GET /nabeh/login-error?lang=ar` set the `nabeh-locale` cookie, render `lang="ar" dir="rtl"` and localized `login.*` text, preserve `loginError`, emit **no `Set-Cookie`** for fallback locales, and reject tampered cookies (`Cookie: nabeh-locale=ja`) and unknown `?lang=xx`.
- **Angular tests:**
  - `LayoutService` with 3 mock locales (LTR + RTL + single post-`/me` resolution + cookie-only persistence with `persist: false` preventing OIDC shadowing + `primeng.*` sync + cookie validation).
  - `NavbarComponent` dynamic menu, `ChatService.loadPage` (both `append=true` and `append=false` merges, executing the shared `page-summary-cases.json` fixture + `selectTranslate` when turn language differs from UI locale), and `AssistantMessageComponent` (`boundaryCode` + `errors.{code}` with `details` + RTL chevrons).
  - Transloco keys check in CI ensuring Angular templates reference only keys existing in `messages/en.json`.

---

## 12. Phased Rollout Plan (Acyclic)

| Phase | Scope | Exit Criteria |
|---|---|---|
| **Phase 1 — `nabeh-api` & `nabeh-core` Registry & `MessageRef` Foundation** | Add `BoundaryCode` enum and additive `@Nullable` fields on `AskRequest` (`locale`) and `PageInfo` (`deterministicSummary`, `maxOffset`, `boundaryCode`) directly to canonical records and update call sites; add `nabeh.core.i18n` (`LocaleDefinition`, `LocaleRegistry` with per-field deep merge, required `direction`, subtag fallback, `normalizeEnabledTag`, `MessageRef`, `locales.json`, complete `messages/{en,ar}.json` keys with string-`select` `showAllCeiling` / `capExceeded` / `showAllCap*`); refactor `ContinuationAnswerFormatter` to return `MessageRef`; add shared `page-summary-cases.json` fixture and `nabeh-core` unit tests. | `nabeh-api` & `nabeh-core` build green with zero ICU4J dependency; `LocaleRegistry` and `ContinuationAnswerFormatterTest` pass against `page-summary-cases.json`. |
| **Phase 2 — Starter & Server Backend + ICU Formatting + Schedule Locale** | Add `<icu4j.version>` in root `pom.xml` and direct `com.ibm.icu:icu4j` dependency in `nabeh-spring-boot-starter`; add `IcuMessageFormatter` (`DOUBLE_OPTIONAL`, `nu-latn`), `MessageCatalog`, `NabehI18nProperties`, AOT-safe `NabehI18nAutoConfiguration`, `CallerLocaleResolver`, `NabehI18nController`; add `ServerCallerLocaleResolver` + `GET /nabeh/api/me` `preferredLocale` in `nabeh-server`; migrate `AskHttpRequest` & `NabehChatController`, `NabehChatControllerAdvice` (`details`), `ContinuationService`, `StoredCursorSnapshot` (private `copy(...)` + all 6 paths, canonical constructor), `NabehChatHistory`, `DefaultNabehService` scalar answers & server-formatted truncation warnings (preserving synthesis prompt prefix), `ScheduleCompiler` (instance methods + update `ScheduleCompilerTest`), `NotificationService` (`notification.inbox.*`) & `NotificationEmailRenderer` + FreeMarker templates (`_layout.ftlh`, `*.ftlh`, `*.txt.ftl`); add `012-schedule-locale.yaml` / `.sql` (`notify_locale VARCHAR(16) NULL` + canonical `ScheduleNotificationSettings` 4-arg + `ScheduleService` bean-less/pause paths + `Jdbc`/`InMemoryScheduleRepository` + canonical `ScheduleNotificationEvent` 19-arg); update `nabeh-server` `NabehLoginController` (`th:text="${login.*}"`), `login.html` switcher, ~30-line login cookie interceptor (no fallback `Set-Cookie`), and `NabehSecurityConfig` `normalizedWebPath`; update `NabehAskTool` + `NabehMcpTools` (`nabeh-mcp`). | `MessageCatalogParityTest`, `IcuMessageFormatter` (Arabic CLDR 6 forms, `nu-latn` `"11"`, French apostrophes, `select` variants), `StoredCursorSnapshot`, AOT datasource-less startup, `/api/i18n/*`, `ServerCallerLocaleResolver` + `/api/me`, schedule-locale persistence/patch/email rendering, and `/login` + `/login-error?lang=ar` (no fallback cookie) tests all pass. |
| **Phase 3 — Angular 20 SPA (`@jsverse/transloco`) & Continuation Decoupling** | Map `locales.json` & `messages/*.json` in `angular.json` `assets` (`build` & `test`); add `@jsverse/transloco` + `@jsverse/transloco-messageformat`; generalize `LayoutService` (single post-`/me` resolution, `nabeh-locale` cookie only, `persist = false` on fallbacks, `primeng.*` sync) & `NavbarComponent`; pass `locale` from `ChatService.sendQuestion`; refactor `ChatService.loadPage` (shared `page-summary-cases.json` fixture + `selectTranslate`) & `AssistantMessageComponent` (remove regexes, prefixes, duplicate summaries; use `boundaryCode` & action IDs); map `errors.{code}` (`details`) & `contextNote()`; migrate `'en-GB'` `Intl.DateTimeFormat`, `toLocale*`, and relative-time labels; add schedule dialog locale selector; fix RTL chevrons & physical SCSS properties; extract remaining English UI chrome. | Full UI switches cleanly between English (LTR) and Arabic (RTL) including PrimeNG calendars, dates, chevrons, errors, and dialogs; single cookie carries seamlessly between `login.html` and SPA without re-shadowing OIDC; synthetic 3rd locale UI test passes. |
| **Phase 4 — File-Based `LanguagePacks` & NLP/Prompt Split** | Add `LanguagePack` record, `LanguagePacks` registry (additive merge + `Map<String, UnaryOperator<String>>` fold strategies), `ScriptDetector`, and `packs/{_common,en,ar}/` (with `polite-tails`, `temporal-patterns`, `planner-prompt-rules.md`, `answer-prompt-rules.md`); wire script-first → validated request locale `detectLanguage`; always load all built-in DML packs; wire `CanonicalQuestionNormalizer` bean into `DefaultSqlPlanner` & `DefaultNabehService` (including `Builder` fallback planner at `:383`) (`QueryCacheKey.of(..., normalizer, clock)`) and `ReportGenerationService` (`DmlIntentGuard` at `:217`); update `SqlLimits`, `ContinuationIntentClassifier` (preserving `null` on symbol shortcuts), `DmlIntentGuard`, `SchemaPromptRenderer` (3-arg `render`, `L264`, keeping `Locale.ROOT`/`Locale.ENGLISH` on temporal/dialect headers), `DefaultSqlPlanner` (`:374` & `:920`), `DefaultNabehService`, `SchemaIndexCoordinator`; delete legacy `nabeh.guard.lexicon`, `nabeh.guard.dml-intent-extra-phrases`, `nabeh.continuation.lexicon`, `nabeh.continuation.extra-phrases`, `classpath:nabeh/{continuation,dml-intent}-lexicon.yaml`, `loadDefault()` / `load(DEFAULT_LOCATION)`, legacy `english-*`/`arabic-*` schemas, and `SqlCandidateExtractor.containsArabic`. | All guard, continuation, normalizer, cache, prompt, and acceptance tests pass; `enabled-locales=ar` still blocks English DML; synthetic file-based `fr` pack resolves French questions end-to-end with zero Java/TS edits. |

---

## 13. Future Work

- **Unicode MessageFormat 2 (MF2):** Re-evaluate migrating `messages/*.json` from MF1 to MF2 once ICU4J's `com.ibm.icu.message2` exits Technology Preview and Angular/Transloco gain first-class MF2 support.
- **TMS Integration (Weblate / Tolgee):** Connect Git repository directly to self-hosted Weblate (PR-based Git sync) or Tolgee (in-context screenshot editing) once external translators join; both natively consume JSON + ICU MF1.
- **Explicit `parent` locale/pack inheritance & `locales.{tag}` overrides:** Add explicit multi-tier `parent` pointers (with cycle checks) or per-message self-label overrides if regional variants beyond simple BCP 47 subtag reduction (`ar-EG` → `ar`) are needed.
- **Catalog namespace scopes (`?scope={ns}`):** Split `GET /nabeh/api/i18n/messages/{tag}` into lazy-loaded Transloco scopes if the catalog grows large enough to affect first-paint latency.
- **User-level default locale preference:** While `nabeh_schedules.notify_locale` already covers scheduled reports and emails in v1, a broader user-profile preference could propagate across devices and browser sessions without relying on cookies.
- **DB / Admin runtime localization overlay (Keycloak Realm Localization API equivalent):** Optional JDBC-backed key overrides editable by `nabeh-server` admins at runtime (sitting *above* `file:` overrides) without mounting volumes or restarting.
- **Wider BCP 47 column lengths:** If region/script subtags exceeding 16 characters are ever needed, widen `nabeh_ask_audit.language`, `nabeh_continuation_cursor.language`, and `nabeh_schedules.notify_locale` together via context-matched Liquibase changesets.
- **Localized `semantic.yaml` metadata:** Allow optional per-locale `descriptions` / `labels` maps inside `semantic.yaml` for multi-language catalog browsing alongside multilingual `synonyms`.
