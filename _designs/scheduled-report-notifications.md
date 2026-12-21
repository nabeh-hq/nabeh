# Scheduled report notifications: Email delivery link, In-App center, and outbox

| | |
|---|---|
| **Status** | Proposed |
| **Version** | 0.8 |
| **Date** | 2026-12-14 |
| **Audience** | Implementers of `ScheduleService` notifications, the starter notification outbox & SMTP mailer, `NabehSecurityConfig` saved-request matching, Helm/local-user config, and the Angular notification bell / `?download=` dialog hook |
| **Supersedes** | [`scheduled-reports.md`](scheduled-reports.md) NG1 & D7 and [`many-schedules.md`](many-schedules.md) NG3 (where email/notification channels were deferred out of scope) |
| **Does not supersede** | [`report-generation.md`](report-generation.md) (`ReportStorage`, 500k/128 MiB caps, `nabeh.report.ttl`), [`scheduled-reports.md`](scheduled-reports.md) (`ScheduleTicker` CAS/coalesce, `SqlGuard`, `CallerScope`), [`many-schedules.md`](many-schedules.md) (many named schedules, creator-owned report authorization), or [`auth-layer.md`](auth-layer.md) (server-side session model) |

### Revision History

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-12-10 | Initial design. Email (SMTP) primary channel with authenticated download link, In-App Notification Center, transactional outbox, public SPI in `nabeh-api`, `nabeh_user_contacts` cache, SPA `/reports/{id}/download` landing route, and test-email endpoint. |
| 0.2 | 2026-12-12 | Architecture simplification: trigger directly from `ScheduleService`; keep `NotificationChannel` and `CallerEmailResolver` internal to starter; drop `nabeh_user_contacts`, login sync handler, test-email endpoint, and per-run delivery badge; use `/?download={reportId}` with narrow `RequestCache`. |
| 0.3 | 2026-12-13 | **Code-grounded review fixes.** Hoist shell-level `<nabeh-schedule-report-dialog>` into `app.html`; replace `window.location.href` with non-navigating one-shot `<a download>` and bounded polling; rewrite FR6 to honest at-least-once SMTP dispatch (increment `attempts` on claim, explicit best-effort enqueue); collapse `ONCE`/pause double notifications and fix pause key (`sched-paused:{scheduleId}:{pausedReason}:{runId}`); refresh `notify_email_address` on save + wire Helm `localUser.email`; prevent In-App backfill on existing schedules; cap daily transient failure emails; fix Liquibase types (`${boolean.type}`, `${text.medium.type}`, `TIMESTAMP`), `tenant_id` outbox key, SMTP `552` retry vs `550/551/553` permanent codes, HPP-safe `RequestCache` matcher, embedded host security rules, and restore `nabeh.notification.dead` gauge. |
| 0.4 | 2026-12-13 | **All config under `nabeh.*`.** Move SMTP host, port, credentials, TLS, and timeouts under `nabeh.notification.email.smtp.*` (`NABEH_NOTIFICATION_EMAIL_SMTP_*` env vars) instead of `spring.mail.*`; construct a dedicated `JavaMailSenderImpl` inside `NabehNotificationAutoConfiguration` (avoiding collisions with host `spring.mail.*` beans) and validate `smtp.host` / `smtp.username` / `JavaMailSenderImpl` availability at startup. |
| 0.5 | 2026-12-13 | **FreeMarker MIME emails & schema lifecycle fixes.** Render email bodies from hardened FreeMarker templates (`.ftlh` HTML + `.txt.ftl` plain text) using bare `org.freemarker:freemarker` and direct `MimeMultipart("alternative")` (`text/plain` + `text/html`, UTF-8, `Auto-Submitted: auto-generated`); explicitly prohibit foreign keys on notification tables; preserve inbox history on schedule delete while cancelling `PENDING` outbox rows in application delete; align `uq_nabeh_notif_deliv_idemp` to `(tenant_id, actor_id, event_key, channel_id)` and document the tenant+actor uniqueness invariant. |
| 0.6 | 2026-12-13 | **Docker Compose Mailpit integration.** Document adding a `mailpit` service behind Traefik (`http://localhost/mailpit`) in `docker/compose/compose.yaml` and wiring `nabeh-server` to it via `NABEH_NOTIFICATION_*` and `NABEH_SECURITY_AUTH_LOCAL_USERS_0_EMAIL` in `docker/compose/.env`. |
| 0.7 | 2026-12-13 | **Final code-grounded blocker & polish fixes.** Add `Accept: application/json` download negotiation (`PRE_SIGNED` via `window.open` / hidden S3 iframe vs same-origin `STREAM` via `<a download>`) and remove duplicate `<nabeh-schedule-report-dialog>` from `schedules-page.component.html`; specify `ScheduleRows.PausedSchedule` + `ScheduleClaim` return values (covering invalid cron & invalid timezone); cancel `PENDING` outbox mail in both `ScheduleRepository.delete` and `deleteBySavedQuery`; clarify `DEAD` lease-exhaustion arrow in state diagram; count all statuses in daily failure cap; fix Helm-to-Spring `local.users[0].email` path; construct FreeMarker `href` from validated `appBaseUrl` + `reportId`. |
| 0.8 | 2026-12-14 | **Platform-wide In-App Bell & Email-only per-schedule settings.** Remove per-schedule In-App toggle (`notify_in_app_enabled` / `inAppEnabled`); In-App Bell is always enabled at the platform level (`nabeh.notification.in-app.enabled=true`) and records all scheduled lifecycle events (`REPORT_READY`, `REPORT_FAILED`, `SCHEDULE_PAUSED` with pause collapse), while per-schedule notification settings (`emailEnabled`, `events`, `emailAddress`) configure Email notifications only. |

### Changes from v0.2 (code-grounded review fixes)

| v0.2 issue | v0.3 resolution |
|---|---|
| `ScheduleReportDialogComponent` is only mounted inside `schedules-page` (`layout.view() === 'scheduled'`), not `app.html` (default view `'chat'`) | Hoist a shell-level `<nabeh-schedule-report-dialog>` into [`app.html`](../nabeh-spring-boot-starter/src/main/webapp/src/app/app.html) so both `/?download={reportId}` on boot and navbar bell clicks from any view open it reliably. |
| `ReportService.download()` sets `window.location.href`, unloading the SPA (especially on S3 `302` redirects), and `effect()` could re-trigger | Add a non-navigating one-shot download (`<a href="..." download>` synthetic click) + non-reactive `autoDownloadedReportId` guard in `ScheduleReportDialogComponent` + bounded 3s visibility-aware polling for active reports. |
| FR6 claimed no duplicate emails while expired `SENDING` lease recovery re-sends and never incremented `attempts`; enqueue failures were silent | State explicitly: **idempotent enqueue** (unique key stops duplicate inserts), **at-least-once SMTP dispatch** (`attempts = attempts + 1` on CAS claim; expired leases past `max_attempts` move to `DEAD`), and **best-effort enqueue** (`try/catch` + `nabeh.notification.enqueue.failed` counter). |
| `ONCE` guard rejection emitted both `REPORT_FAILED` and `SCHEDULE_PAUSED`; `epochSec` pause key risked same-second resume/pause collision | Collapse to one notification per failed run (`SCHEDULE_PAUSED` supersedes `REPORT_FAILED` when pausing, unless `PAUSED` is unchecked); key pauses with `sched-paused:{scheduleId}:{pausedReason}:{runId}`. |
| Email snapshot went stale on IdP changes; `LocalUser` lacked Helm wiring; existing schedules got In-App backfilled (`DEFAULT TRUE`); recurring transient failures emailed forever | Refresh `notify_email_address` from `CallerEmailResolver` on every save when `allow-custom-recipient=false`; wire `localUser.email` into [`values.yaml`](../helm/nabeh/values.yaml) / Helm deployment; migrate existing schedules with both flags `FALSE` (new schedules default `inApp=true`); cap recurring failure emails per schedule per day (`default 3`). |
| DDL used raw `BOOLEAN`/`TEXT`/`TIMESTAMP(6)`, dropped `tenant_id` from outbox unique key, kept redundant `action_url`, classified SMTP `552` as permanent, omitted `public-base-url` suffix check, and dropped DLQ gauge | Use `${boolean.type}`, `${text.medium.type}`, plain `TIMESTAMP`; drop `action_url`; include `tenant_id` in `uq_nabeh_notif_deliv_idemp`; classify `550/551/553/554` permanent and `552`/4xx retryable; reject `public-base-url` ending with `web.path`; restore `nabeh.notification.dead` gauge + HPP-safe `RequestCache` rules + embedded host requirements. |

---

## 1. Summary

Today, scheduled reports complete silently in the background (`ReportGenerationService.notifyFinished` → `ScheduleService.onTerminal`), leaving the creator to poll or manually open the Schedules or Reports view to discover whether a run succeeded, failed, or auto-paused.

This design adds **scheduled report notifications** as one focused subsystem built on top of `ScheduleService` with two built-in channels:

1. **Email (SMTP) — Primary external channel.** Sends a multipart (`text/html` + `text/plain`) notification containing an **authenticated direct download link** (`{publicBaseUrl}{webPath}/?download={reportId}`). If the creator is already signed in, a shell-mounted `ScheduleReportDialogComponent` opens over the current view and triggers a non-navigating attachment download immediately; if signed out, Spring Security authenticates via form login or OIDC/SSO and resumes `/?download={reportId}` automatically. No file bytes are attached to email, and no raw S3 pre-signed URLs ever leave the trust boundary.
2. **In-App Notification Center — Zero-config built-in channel.** Adds a notification bell with an unread badge to the Nabeh navbar (`nabeh-navbar`) backed by `nabeh_notifications`. Works out of the box with no SMTP server or external secrets.
3. **Small Transactional Outbox (`nabeh_notification_deliveries`).** Email deliveries are enqueued off the report worker thread and dispatched asynchronously by one daemon thread (`nabeh-notify-dispatch`) with atomic CAS claims, bounded retries, and `DEAD` terminal tracking so SMTP outages never block report execution.

```mermaid
flowchart LR
  Schedule["ScheduleService<br/>(onTerminal · fire · applyFailure · tick)"] --> Service["NotificationService"]
  Service --> Inbox[("nabeh_notifications<br/>In-App inbox")]
  Service --> Outbox[("nabeh_notification_deliveries<br/>Email outbox")]
  Outbox --> Dispatch["NotificationDispatcher<br/>(nabeh-notify-dispatch)"]
  Dispatch --> Channel["NotificationChannel<br/>(SmtpEmailNotificationChannel)"]
  Channel --> Mail["Creator Email Client"]
  Mail -->|"GET /nabeh/?download=reportId"| Auth["NabehSecurityConfig<br/>(Session / OIDC + ?download RequestCache)"]
  Auth --> SPA["Nabeh App (?download param)"]
  SPA --> Dialog["Shell ScheduleReportDialogComponent<br/>(autoDownload = true, non-navigating)"]
  Dialog --> API["GET /api/reports/{reportId}/download<br/>(requireOwned -> local stream or 5m S3 presign)"]
```

---

## 2. Problem & Enterprise Channel Comparison

### 2.1 Capability Gap

| Capability | Today | This Design |
|---|---|---|
| **Ready-report discovery** | User must manually open **Schedules** or **Reports** to notice a new scheduled file | Immediate **Email** with direct download link + **In-App** bell alert |
| **Failure & pause awareness** | Failures and `CONSECUTIVE_FAILURES` / `INVALID_CRON` pauses sit passively in `nabeh_schedule_runs` | Configurable alerts on `FAILED` / `REJECTED` runs and schedule auto-`PAUSED` events |
| **Download link security** | Authenticated `/api/reports/{id}/download` only inside the SPA session | Authenticated `{publicBaseUrl}{webPath}/?download={id}` with SSO/login-then-resume; valid for full `nabeh.report.ttl`; never leaks S3 pre-signed URLs |
| **Delivery reliability** | N/A | Persistent outbox (`nabeh_notification_deliveries`) with CAS claim, `attempts` tracking, bounded retries, and `DEAD` status + gauge |
| **Mail dependency isolation** | N/A | `spring-boot-starter-mail` and `org.freemarker:freemarker` optional in starter, bundled in `nabeh-server`; In-App works with zero SMTP config |

### 2.2 Industry Standard Channel Comparison (Enterprise BI Benchmark)

Enterprise BI platforms (Looker, Apache Superset, Metabase, Power BI, Tableau) separate **human-facing readiness alerts** from **bulk data pipelines**:

| Channel | Industry Pattern (Looker / Superset / Power BI / Metabase) | Payload & Size Reality | Security & Governance Profile | Decision for Nabeh v1 |
|---|---|---|---|---|
| **Email with Authenticated Link** | Universal primary channel when files exceed mail caps or contain governed data | Metadata + link only (Nabeh exports reach 500k rows / 128 MiB; SMTP relays reject 10–25 MB attachments) | **High** when session/OIDC-gated: enforces creator ownership, fails closed on forwarding, blocks unauthenticated scanner prefetching, preserves download audit logs | **Selected (Primary)** |
| **Email with Raw Attachment / Raw S3 URL** | Legacy BI exports (small CSV/PDF) or short-lived links | Breaks above ~10 MB; raw S3 URLs bypass `ReportGenerationService.requireOwned` and expire in `<= 1h` | **Low/Medium**: forwarded emails leak data; raw S3 URLs bypass app audit logs and cannot be revoked | **Rejected (NG1, NG2)** |
| **In-App Notification Center (Bell)** | Standard SaaS workspace pattern (Power BI / modern data apps) | Compact summary + one-click download / open-schedule action | **Highest**: data stays inside the Nabeh perimeter; zero SMTP secrets or external egress | **Selected (Built-in)** |
| **Outbound Webhooks (Signed HTTP POST)** | Automation triggers (Looker, Superset, Metabase → Zapier / Workato / Power Automate) | Small JSON metadata | **Medium/High**: requires HMAC-SHA256 signing, replay timestamps, and SSRF/DNS-rebinding defenses | **Future (§12)** |
| **Slack / Microsoft Teams** | Team collaboration cards (Superset, Looker, Metabase) | Block Kit / Adaptive Cards | **Medium**: Nabeh reports are strictly creator-owned (`tenant_id + actor_id`); posting links into shared channels causes 404/403 friction for colleagues | **Future (§12)** |
| **S3 / GCS / SFTP Push** | B2B warehouse drops (Looker Action Hub, Power BI Paginated) | Full binary file push | Requires per-destination credentials, key rotation, and data-egress governance | **Future Delivery Target (Out of Scope)** |

---

## 3. Goals and Non-Goals

### 3.1 Goals

- **FR1 — Email primary channel with direct authenticated download link.** Notify the schedule creator via SMTP when a scheduled report reaches `READY`, `FAILED`, or auto-`PAUSED`, linking to `{publicBaseUrl}{webPath}/?download={reportId}`.
- **FR2 — Zero-config platform-wide In-App Notification Center.** Persist all scheduled lifecycle notifications (`REPORT_READY`, `REPORT_FAILED`, `SCHEDULE_PAUSED` with pause collapse) in `nabeh_notifications` whenever `nabeh.notification.in-app.enabled=true` (no per-schedule bell toggle), expose unread count and paginated feed endpoints, and render a bell icon + unread badge + popover in `nabeh-navbar`.
- **FR3 — Per-schedule email notification configuration.** Creators configure optional Email notification (`emailEnabled`, default `false`), optional email override (when operator-enabled), and subscribed email events (`READY`, `FAILED`, `PAUSED`) per schedule without triggering surprise emails on legacy schedules during upgrade.
- **FR4 — Seamless login-then-resume & non-navigating download UX.** Clicking an email download link while authenticated opens the single shell-mounted `ScheduleReportDialogComponent` over any view and starts downloading without unloading the SPA (both local streams and cross-origin S3 pre-signed URLs); clicking while unauthenticated redirects to `/nabeh/login` (local or OIDC SSO) and resumes `/?download={reportId}` immediately after authentication.
- **FR5 — Off-thread outbox with honest delivery guarantees.** Enqueue notifications on a best-effort basis after schedule/report state commits (`try/catch` + `nabeh.notification.enqueue.failed` counter; no backfill on DB write failure). Dispatch emails off-thread via `nabeh-notify-dispatch` with atomic CAS claims, `attempts` tracking, bounded retries (`1m, 5m, 15m, 1h`), and a `DEAD` gauge.
- **FR6 — Idempotent enqueue & at-least-once email dispatch.** Unique constraints on `(tenant_id, actor_id, event_key)` and `(tenant_id, actor_id, event_key, channel_id)` guarantee at most **one** inbox row and **one** outbox row per event/actor/channel even across duplicate `onTerminal` callbacks, worker restarts, or concurrent ticks. Because SMTP relays do not support server-side idempotency keys, email delivery is **at-least-once**: if a process crashes after SMTP accepts a message and before `SENT` commits, an expired 2-minute `SENDING` lease will reclaim and re-send (consuming one of `max_attempts`).
- **FR7 — Creator-only recipient capture.** Match Nabeh's creator-owned report model (`ReportGenerationService.requireOwned`) by resolving and refreshing the creator's email onto `nabeh_schedules.notify_email_address` at schedule save time via `CallerEmailResolver`.
- **FR8 — Strict security & privacy.** Enforce explicit `public-base-url` (HTTPS by default, no trailing `web.path`), validate CR/LF on both config headers and recipient inputs, HTML-escape all user-controlled names, and never store SQL text, schema errors, `storageKey`, or row data in emails or in-app messages.
- **FR9 — Starter-friendly dependency packaging.** Keep `spring-boot-starter-mail` and bare `org.freemarker:freemarker` `<optional>true</optional>` in `nabeh-spring-boot-starter` (activated conditionally via `@ConditionalOnClass`, without triggering Spring Boot's `FreeMarkerViewResolver` autoconfiguration), and bundle both in `nabeh-server`.

### 3.2 Non-Goals

- **NG1 — Raw email attachments.** Reports reach 500,000 rows / 128 MiB; attaching files violates enterprise SMTP limits and prevents revocation or download auditing.
- **NG2 — Raw S3 pre-signed URLs in emails.** Pre-signed URLs are bounded to `<= 1h` (`nabeh.report.s3.presigned-ttl`), do not work on `LocalReportStorage`, and grant bearer access if forwarded.
- **NG3 — Unauthenticated / passwordless bearer download tokens in v1.** Every download requires an authenticated session as the owning actor. *(See §12 for Safe-Links requirements if tokenized links are ever added later.)*
- **NG4 — Multi-recipient distribution lists or report sharing.** Notifications target the schedule creator only (`actor_id` in `tenant_id`), matching [`many-schedules.md`](many-schedules.md) §9.
- **NG5 — Built-in Slack, Teams, Webhook, or HTTP mail API transports in v1, or freezing a public SPI in `nabeh-api`.** Internal `NotificationChannel` stays in `nabeh-spring-boot-starter` until a second channel exists (§12).
- **NG6 — Notifications for interactive chat exports or manual runs.** `ReportOrigin.QUESTION`, `ReportOrigin.SAVED`, and manual `POST /api/schedules/{scheduleId}/run` calls do not trigger email or persistent in-app bell notifications.
- **NG7 — User contact directory table, login sync listener, or test-email endpoint in v1.** Creator email is resolved from the HTTP request when saving the schedule (D6).
- **NG8 — WebSockets/SSE push for the bell, custom HTML template editors, or i18n frameworks.** Use visibility-aware 30s polling and Nabeh's English chrome with `dir="auto"` on user names.

---

## 4. Architectural Decisions & Trade-Offs

| # | Decision | Rejected | Why |
|---|---|---|---|
| **D1** | **Email link `{publicBaseUrl}{webPath}/?download={reportId}`** opening a single shell-mounted `ScheduleReportDialogComponent` (`[autoDownload]="true"`) with content-negotiated download (`STREAM` via `<a download>`, `PRE_SIGNED` via `Accept: application/json` + `window.open` / S3 iframe) | Plain `/nabeh/` link; dedicated `/reports/{id}/download` Angular Router page; `window.location.href`; `<a download>` for S3 `302` redirects; `fetch()` + `Blob` | Preserves true direct download from email while keeping Nabeh's router-free SPA intact (`NabehWebMvcConfigurer` and `ApiService.basePath` stay untouched). Hoisting the single dialog to `app.html` (and removing it from `schedules-page.component.html`) fixes `'chat'` default-view landing and avoids double fetches/downloads. Because browsers ignore `<a download>` on cross-origin S3 `302` redirects and unload the SPA, the client requests `Accept: application/json` from `/api/reports/{id}/download` and handles `PRE_SIGNED` without leaving the SPA (`fetch()`+`Blob` is rejected due to 128 MiB heap spikes and S3 CORS). |
| **D2** | **`NabehSecurityConfig` narrow `HttpSessionRequestCache` + `defaultSuccessUrl("/nabeh", false)`** | `alwaysUse=true` (drops `?download=`); caching arbitrary requests (causes post-login redirect to `/api/me`) | [`NabehSecurityConfig.java`](../nabeh-server/src/main/java/io/github/nabehhq/nabeh/server/security/NabehSecurityConfig.java#L85-L110) currently passes `alwaysUse=true`. Switching to `alwaysUse=false` on `formLogin` and `oauth2Login` with a strict `RequestMatcher` (servlet path `${webPath}` or `${webPath}/`, `GET` only, single `download` param matching `^[A-Za-z0-9_-]{1,64}$`, no extra params) delivers safe login-then-resume. |
| **D3** | **Hook notifications directly in `ScheduleService`** | Second `ScheduleRunListener` on `ReportGenerationService` | `ScheduleService` already implements `ScheduleRunListener.onTerminal`, injects `ReportMetadataRepository`, and owns `fire()`, `applyFailure()`, and `tick()`. `ReportGenerationService` stays untouched. `ScheduleService.onTerminal` must dispatch for **both** `ONCE` and `RECURRING` schedules on all `READY`/`FAILED` outcomes, and collapse failures that trigger auto-pause into a single `SCHEDULE_PAUSED` event. |
| **D4** | **Separate `nabeh_notifications` (In-App inbox) and `nabeh_notification_deliveries` (Email outbox)**; best-effort enqueue | Single table; synchronous `JavaMailSender.send()` in `onTerminal`; `notified_at` sweep backfill on run rows | Inbox items live 30 days with `read_at`; outbox jobs track attempts/lease/dead state and purge after 14 days without erasing inbox history. Enqueue runs in `try/catch` after report/schedule commit; a DB failure during enqueue is logged and counted (`nabeh.notification.enqueue.failed`) rather than failing reports. |
| **D5** | **Three email-notification columns on `nabeh_schedules`**, migrating existing rows with **`notify_email_enabled = FALSE`** and treating In-App as always-on platform-wide | Child `nabeh_schedule_notifications` table; per-schedule `notify_in_app_enabled` column | Strictly 1:1 with the schedule in creator-only v1, deletes with the schedule, and stays decoupled from `definition_key`. Enterprise SaaS systems treat the In-App Bell as an always-on activity feed controlled globally by `nabeh.notification.in-app.enabled` (default `true`), avoiding per-schedule toggle clutter and ensuring future runs appear in the bell while never backfilling historical runs during upgrade; newly created schedules default `emailEnabled = false`. |
| **D6** | **Capture & refresh email at schedule save time via `CallerEmailResolver` + Helm `localUser.email`** | `nabeh_user_contacts` DB table + login handler; leaving snapshot stale forever; relying only on OIDC | Background ticks lack `HttpSession` / `OidcUser`. When `allow-custom-recipient=false`, every authenticated `create`/`patch` refreshes `notify_email_address` from `CallerEmailResolver` (never trusting client input; mid-lifecycle IdP email changes or offboarding take effect on the next schedule edit, accepted for v1). `nabeh-server` implements `CallerEmailResolver` from `OidcUser.getEmail()` (note: [`auth-layer.md`](auth-layer.md) already documents `scope=openid,profile,email`) and from `NabehAuthProperties.LocalUser.email` wired through [`values.yaml`](../helm/nabeh/values.yaml) / Helm deployment. |
| **D7** | **Keep `NotificationChannel` and `ScheduleNotificationEvent` inside `nabeh-spring-boot-starter`** + optional `spring-boot-starter-mail` & bare `org.freemarker:freemarker` | Freezing SPI contracts in `nabeh-api` before a second channel exists; binding global `spring.mail.*` or `spring-boot-starter-freemarker` | Matches `ReportStorage`, `ReportFormatRenderer`, and `ScheduleRunListener`. Keeps `nabeh-api` lean, isolates `JavaMailSenderImpl` + FreeMarker `Configuration` via `@ConditionalOnClass`, keeps all operator config inside `nabeh.*` without hijacking host `spring.mail.*`, and avoids registering a global `FreeMarkerViewResolver` alongside `nabeh-server`'s Thymeleaf login views. |
| **D8** | **Explicit `nabeh.notification.public-base-url`** (HTTPS required unless `allow-insecure-base-url=true`, path must not repeat `web.path`) | Inferring host from `Host` / `X-Forwarded-Host` headers | Scheduled runs have no HTTP request and header inference allows Host Header Poisoning. Startup fails fast on missing/HTTP/mis-pathed URLs when `email.enabled=true`. |
| **D9** | **FreeMarker templates (`.ftlh` HTML + `.txt.ftl` plain text)** loaded by a private hardened `freemarker.template.Configuration` | String-concatenated HTML in Java; adding Thymeleaf to `nabeh-spring-boot-starter` | `.ftlh` files automatically apply HTML output auto-escaping (`HTMLOutputFormat`), keep email layout cleanly maintainable outside Java code, avoid pulling Thymeleaf into starter consumers, and isolate template loading with `ALLOWS_NOTHING_RESOLVER` and `apiBuiltinEnabled=false`. |
| **D10** | **Notify on `SCHEDULE` terminal outcomes and auto-pause + cap daily transient failure attempts** | Notify on skips/manual runs; unlimited emails for hourly transient failures | Overlap/queue/cap skips and manual `Run now` never email. Because `ROW_LIMIT_EXCEEDED`, `BYTE_LIMIT_EXCEEDED`, `TIMEOUT`, and `QUERY_FAILED` never auto-pause recurring schedules, `REPORT_FAILED` outbox inserts are capped at `max-failure-emails-per-schedule-per-day` (default `3`, counting **all** outbox statuses including `DEAD`), while In-App still records every failure. |
| **D11** | **Atomic CAS lease (`attempts = attempts + 1` on claim) + fixed backoff (`1m, 5m, 15m, 1h`) + `DEAD` gauge** | Incrementing `attempts` only on recorded failure; hiding `DEAD` count without a gauge | Incrementing `attempts` on claim ensures crash-reclaimed `SENDING` rows eventually hit `max_attempts` (`5`) and move to `DEAD` rather than looping forever. Exposing `nabeh.notification.dead` gauge alerts operators when mail fails silently. |
| **D12** | **Visibility-aware 30s polling** on `GET /api/notifications/unread-count` + focus refresh | WebSockets / persistent SSE stream per tab | Avoids idle connection overhead alongside chat SSE streams and handles login-redirect expiry cleanly. |
| **D13** | **Full In-Memory + JDBC store parity** (`nabeh.report.metadata.store=auto|memory|jdbc`) | JDBC-only notifications | Preserves Nabeh's zero-DB quickstart/test mode (`InMemoryNotificationRepository`, `InMemoryNotificationDeliveryRepository`). |

---

## 5. Data Model & Liquibase Migration

All schema changes live in `011-notifications.yaml` (added to [`db.changelog-master.yaml`](../nabeh-spring-boot-starter/src/main/resources/db/changelog/db.changelog-master.yaml) under `context: report-jdbc`) and the companion DDL script `nabeh-spring-boot-starter/src/main/resources/db/sql/011-notifications.sql`. Following [`006-reports.yaml`](../nabeh-spring-boot-starter/src/main/resources/db/changelog/006-reports.yaml) and [`007-schedules.yaml`](../nabeh-spring-boot-starter/src/main/resources/db/changelog/007-schedules.yaml), Liquibase uses `${boolean.type}`, `${text.medium.type}` (not `${text.type}`, which is `VARCHAR(4000)` on PostgreSQL/H2 and too small for serialized payloads), plain `TIMESTAMP` (no `(6)` precision), `VARCHAR(64)` for `tenant_id` (`DEFAULT ''`), and `VARCHAR(128)` for `actor_id`.

### 5.1 New Columns on `nabeh_schedules`

```sql
-- Liquibase (011-notifications.yaml): boolean uses ${boolean.type}
ALTER TABLE nabeh_schedules ADD COLUMN notify_email_enabled  ${boolean.type} NOT NULL DEFAULT FALSE;
ALTER TABLE nabeh_schedules ADD COLUMN notify_events         VARCHAR(128)    NOT NULL DEFAULT 'READY,FAILED,PAUSED';
ALTER TABLE nabeh_schedules ADD COLUMN notify_email_address  VARCHAR(320)    NULL;
```
*(In `011-notifications.yaml`, represent `DEFAULT FALSE` via `defaultValueBoolean: false` so Liquibase emits `0`/`FALSE` portably across MySQL/MariaDB and PostgreSQL/H2.)*

- **Upgrade safety:** `notify_email_enabled` migrates as `FALSE` on existing schedules so upgrading never sends unexpected emails onto legacy schedules; In-App notifications apply to future runs automatically without backfilling old runs.
- **New schedules:** When `POST /api/saved-queries/{id}/schedules` omits `notifications`, `ScheduleService` sets `notify_email_enabled = false`, `notify_events = "READY,FAILED,PAUSED"`, and seeds `notify_email_address` from `CallerEmailResolver` if available.
- **Edit semantics:** Updating notification fields updates only those columns and `updated_at`; it does not touch `definition_key`, `next_fire_at`, or `consecutive_failures`. When `allow-custom-recipient=false`, every authenticated `create` or `patch` refreshes `notify_email_address` from `CallerEmailResolver` (and rejects turning email on with `400 INVALID_NOTIFICATION_EMAIL` if no email resolves).

### 5.2 `nabeh_notifications` (In-App Inbox)

```sql
CREATE TABLE IF NOT EXISTS nabeh_notifications (
    notification_id  VARCHAR(64)   PRIMARY KEY,          -- ntf-{uuid}
    event_key        VARCHAR(160)  NOT NULL,             -- idempotency key (§6.1)
    tenant_id        VARCHAR(64)   NOT NULL DEFAULT '',
    actor_id         VARCHAR(128)  NOT NULL,
    event_type       VARCHAR(32)   NOT NULL,             -- REPORT_READY | REPORT_FAILED | SCHEDULE_PAUSED
    schedule_id      VARCHAR(64)   NULL,
    saved_query_id   VARCHAR(64)   NULL,
    report_id        VARCHAR(64)   NULL,
    title            VARCHAR(200)  NOT NULL,             -- e.g. "Monday workbook is ready"
    message          VARCHAR(1000) NOT NULL,             -- safe summary; never SQL or storageKey
    read_at          TIMESTAMP     NULL,
    created_at       TIMESTAMP     NOT NULL,
    expires_at       TIMESTAMP     NOT NULL              -- created_at + in-app.retention (default 30d)
);

CREATE UNIQUE INDEX uq_nabeh_notifications_event
    ON nabeh_notifications (tenant_id, actor_id, event_key);

CREATE INDEX idx_nabeh_notifications_inbox
    ON nabeh_notifications (tenant_id, actor_id, created_at, notification_id);

CREATE INDEX idx_nabeh_notifications_unread
    ON nabeh_notifications (tenant_id, actor_id, read_at);

CREATE INDEX idx_nabeh_notifications_expiry
    ON nabeh_notifications (expires_at);
```

*Note: `action_url` is omitted intentionally — the UI already receives `eventType`, `scheduleId`, and `reportId`, avoiding hardcoded context paths (`nabeh.web.path`) in persisted rows.*

### 5.3 `nabeh_notification_deliveries` (Email Outbox)

```sql
CREATE TABLE IF NOT EXISTS nabeh_notification_deliveries (
    delivery_id         VARCHAR(64)         PRIMARY KEY,   -- ndl-{uuid}
    event_key           VARCHAR(160)        NOT NULL,
    channel_id          VARCHAR(64)         NOT NULL,      -- "email" in v1
    tenant_id           VARCHAR(64)         NOT NULL DEFAULT '',
    actor_id            VARCHAR(128)        NOT NULL,
    recipient           VARCHAR(512)        NOT NULL,      -- target email address
    event_type          VARCHAR(32)         NOT NULL,      -- REPORT_READY | REPORT_FAILED | SCHEDULE_PAUSED
    schedule_id         VARCHAR(64)         NULL,
    report_id           VARCHAR(64)         NULL,
    payload_json        ${text.medium.type} NOT NULL,      -- serialized ScheduleNotificationEvent
    status              VARCHAR(16)         NOT NULL,      -- PENDING | SENDING | SENT | DEAD
    attempts            INTEGER             NOT NULL DEFAULT 0,
    max_attempts        INTEGER             NOT NULL DEFAULT 5,
    next_attempt_at     TIMESTAMP           NOT NULL,
    locked_until        TIMESTAMP           NULL,          -- fixed 2m lease for crash recovery
    sent_at             TIMESTAMP           NULL,
    last_error_code     VARCHAR(64)         NULL,
    last_error_message  VARCHAR(1000)       NULL,          -- sanitized error summary
    created_at          TIMESTAMP           NOT NULL,
    updated_at          TIMESTAMP           NOT NULL
);

CREATE UNIQUE INDEX uq_nabeh_notif_deliv_idemp
    ON nabeh_notification_deliveries (tenant_id, actor_id, event_key, channel_id);

CREATE INDEX idx_nabeh_notif_deliv_due
    ON nabeh_notification_deliveries (status, next_attempt_at, locked_until);

CREATE INDEX idx_nabeh_notif_deliv_schedule_cap
    ON nabeh_notification_deliveries (tenant_id, schedule_id, event_type, created_at);

CREATE INDEX idx_nabeh_notif_deliv_cleanup
    ON nabeh_notification_deliveries (status, updated_at);
```

*Index key sizes stay safely within MySQL/MariaDB InnoDB's 3,072-byte `utf8mb4` limit (`64 + 128 + 160 + 64 = 416` chars = 1,664 bytes on `uq_nabeh_notif_deliv_idemp`).*

```mermaid
stateDiagram-v2
    [*] --> PENDING: Enqueue in outbox (attempts = 0)
    PENDING --> SENDING: CAS claim (attempts = attempts + 1, locked_until = now + 2m)
    SENDING --> SENT: SMTP accepted
    SENDING --> PENDING: Retryable error & attempts < max_attempts
    SENDING --> PENDING: Lease expired & attempts < max_attempts
    SENDING --> DEAD: Permanent error OR attempts >= max_attempts (incl. expired lease)
```

### 5.4 Referential Integrity, Uniqueness Invariants & Deletion Semantics

- **No foreign keys:** Matching `nabeh_reports.saved_query_id` and `nabeh_schedule_runs.schedule_id`, neither `nabeh_notifications` nor `nabeh_notification_deliveries` declares foreign-key constraints on `schedule_id`, `saved_query_id`, or `report_id`. Deleting a schedule, saved query, or expired report must never be blocked by notification history or outbox rows.
- **Uniqueness invariant:** `event_key` embeds a unique identifier (`reportId` or `runId`) and is unique per tenant. Including `actor_id` in **both** `uq_nabeh_notifications_event (tenant_id, actor_id, event_key)` and `uq_nabeh_notif_deliv_idemp (tenant_id, actor_id, event_key, channel_id)` keeps the two tables symmetric and guarantees two actors never collide even if a future feature fans out one event across multiple recipients.
- **Schedule / saved-query deletion rules (application-managed, in both repository delete methods):**
  - [`SavedQueryService.delete`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/savedquery/SavedQueryService.java#L465-L467) calls `ScheduleRepository.deleteBySavedQuery(savedQueryId)` directly without calling `ScheduleService.delete`. Therefore, **both** `ScheduleRepository.delete(scheduleId)` and `ScheduleRepository.deleteBySavedQuery(savedQueryId)` (in both `JdbcScheduleRepository` and `InMemoryScheduleRepository`) must cancel pending outbox rows atomically in the same delete operation before removing `nabeh_schedules`:
    - `delete(scheduleId)`: `DELETE FROM nabeh_notification_deliveries WHERE schedule_id = ? AND status = 'PENDING'`, then delete `nabeh_schedule_runs` and `nabeh_schedules`.
    - `deleteBySavedQuery(savedQueryId)`: `DELETE FROM nabeh_notification_deliveries WHERE status = 'PENDING' AND schedule_id IN (SELECT schedule_id FROM nabeh_schedules WHERE saved_query_id = ?)` (or collected schedule IDs in memory), then delete `nabeh_schedule_runs` and `nabeh_schedules`.
  - **Inbox (`nabeh_notifications`) is preserved:** Neither delete method removes `nabeh_notifications`. Bell notifications are historical user records; clicking a `REPORT_READY` notification still opens the surviving report in `ScheduleReportDialogComponent` until report TTL (and once expired or deleted, the dialog shows *"This file is no longer available."* without depending on the schedule row).
  - Completed (`SENT`, `DEAD`) and in-flight (`SENDING`) outbox rows stay untouched; if an in-flight `SENDING` `REPORT_READY` email delivers, its `/?download={reportId}` link still works because reports outlive schedules.

---

## 6. Lifecycle & End-to-End Flows

### 6.1 Event Triggers in `ScheduleService`

All notification calls originate from [`ScheduleService.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/savedquery/schedule/ScheduleService.java), invoked inside `try/catch` via `@Nullable ObjectProvider<NotificationService>` so a notification write failure never disrupts report state or schedule ticks:

| Call Site in `ScheduleService` | Condition | `NotificationEventType` | Deterministic `event_key` | Schedule Preference Filter |
|---|---|---|---|---|
| `onTerminal(...)` | `origin == SCHEDULE` and `status == READY` (**both** `ONCE` and `RECURRING`) | `REPORT_READY` | `sched-ready:{reportId}` | `READY` |
| `onTerminal(...)` | `origin == SCHEDULE` and `status == FAILED` without pausing schedule (**both** `ONCE` and `RECURRING`) | `REPORT_FAILED` | `sched-failed:{reportId}` | `FAILED` |
| `onTerminal(...)` → `applyFailure` | `RECURRING` `QUERY_REJECTED` / `SQL_SCHEMA_MISMATCH` flips `paused = true` | `SCHEDULE_PAUSED` *(fallback `REPORT_FAILED` if `PAUSED` off & `FAILED` on)* | `sched-paused:{scheduleId}:CONSECUTIVE_FAILURES:{runId}` *(or `sched-failed:{reportId}`)* | `PAUSED` *(or `FAILED`)* |
| `fire(...)` | Admission `REJECTED` (`QUERY_REJECTED` / `UNSUPPORTED_FORMAT`) without pausing schedule | `REPORT_FAILED` | `sched-rejected:{runId}` | `FAILED` |
| `fire(...)` → `applyFailure` | Admission `REJECTED` pauses schedule (`ONCE` 1st failure or `RECURRING` Nth failure) | `SCHEDULE_PAUSED` *(fallback `REPORT_FAILED` if `PAUSED` off & `FAILED` on)* | `sched-paused:{scheduleId}:CONSECUTIVE_FAILURES:{runId}` *(or `sched-rejected:{runId}`)* | `PAUSED` *(or `FAILED`)* |
| `tick(...)` (from `claimDue`) | Stored cron fails to parse or stored timezone is invalid and schedule pauses (`INVALID_CRON`) | `SCHEDULE_PAUSED` | `sched-paused:{scheduleId}:{pausedReason}:{runId}` | `PAUSED` |

**Key rules:**
- **Returning paused rows from `claimDue` (`ScheduleRows.ScheduleClaim`):** Today [`ScheduleRows.ScheduleClaim`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/savedquery/repository/ScheduleRows.java#L40-L41) returns only `(claimed, lostClaims, int invalidCronPauses)`, discarding the `runId` and schedule metadata created during `claimDue` inside [`JdbcScheduleRepository.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/savedquery/repository/JdbcScheduleRepository.java#L152-L169) and `InMemoryScheduleRepository`. Extend `ScheduleRows` with:
  ```java
  public record PausedSchedule(String scheduleId, String runId, String savedQueryId, String tenantId,
          String actorId, String name, String timezone, String pausedReason,
          boolean notifyEmailEnabled, String notifyEvents,
          @Nullable String notifyEmailAddress) {}

  public record ScheduleClaim(List<DueSchedule> claimed, int lostClaims, List<PausedSchedule> pausedSchedules) {
      public ScheduleClaim(List<DueSchedule> claimed, int lostClaims, int invalidCronPauses) { ... }
      public int invalidCronPauses() { return pausedSchedules.size(); }
  }
  ```
  Both `JdbcScheduleRepository.claimDue` and `InMemoryScheduleRepository.claimDue` capture the generated `runId` before calling `insertRun(...)` and append a `PausedSchedule` whenever the `INVALID_CRON` pause CAS updates 1 row—which covers unparseable cron syntax, invalid stored timezones (`zoneOrNull(row.timezone()) == null`), and exhausted crons (`next == null`)—so `ScheduleService.tick` notifies for all of them.
- **No double notification on pause:** When a single failed run causes an auto-pause (such as a `ONCE` hitting `QUERY_REJECTED` or a `RECURRING` hitting its 5th failure), emit **`SCHEDULE_PAUSED` only** (carrying the triggering `errorCode`, `safeErrorMessage`, and `reportId` if present) rather than both `REPORT_FAILED` and `SCHEDULE_PAUSED`: In-App always records the single `SCHEDULE_PAUSED` alert, while Email sends `SCHEDULE_PAUSED` if `PAUSED` is subscribed or falls back to `REPORT_FAILED` if `PAUSED` is unchecked while `FAILED` is enabled.
- **Deterministic pause key:** Using `runId` (created by `claimDue` for `INVALID_CRON`, `fire()` for admission `REJECTED`, and loaded via `findRunByReportId` in `onTerminal`) avoids same-second timestamp collisions if a creator immediately resumes and re-triggers a pause.
- **Both `ONCE` and `RECURRING` in `onTerminal`:** Update [`ScheduleService.onTerminal`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/savedquery/schedule/ScheduleService.java#L458-L481) to load `ReportRecord` from `reports.findById(reportId)` (for `format`, `rowCount`, `byteSize`, `updatedAt`, `expiresAt`, `errorMessage`) and notify on `READY` and `FAILED` regardless of `ScheduleKind`, before running the `RECURRING`-only streak reset/increment.
- **Daily cap on recurring transient failure attempts:** Because `ROW_LIMIT_EXCEEDED`, `BYTE_LIMIT_EXCEEDED`, `TIMEOUT`, and `QUERY_FAILED` never auto-pause recurring schedules, `NotificationService` checks `countDeliveriesSince(scheduleId, REPORT_FAILED, now.minus(24h)) < maxFailureEmailsPerSchedulePerDay` (default `3`) before inserting into `nabeh_notification_deliveries`. This query counts **all** `REPORT_FAILED` outbox rows for that schedule in the last 24 hours regardless of `status` (including `PENDING`, `SENDING`, `SENT`, and `DEAD`)—capping attempts rather than only accepted mail, so a failing SMTP relay cannot keep retrying past the cap. Excess failures still insert In-App rows and increment `nabeh.notification.enqueued{outcome="suppressed_cap"}`.
- **Silent events:** `SKIPPED_OVERLAP`, `SKIPPED_CAP`, `SKIPPED_QUEUE`, `CANCELLED`, `DELETED`, and manual `Run now` (`origin = SAVED`) never emit notifications.

### 6.2 Authenticated Direct Download Flow & Email Scanners

```mermaid
sequenceDiagram
    actor Creator
    participant Mail as Email Client / Scanner
    participant Sec as NabehSecurityConfig
    participant SPA as Nabeh SPA
    participant Dialog as Shell ScheduleReportDialog
    participant API as NabehReportController
    participant Store as ReportStorage

    Note over Mail,Sec: Case 1: Unauthenticated Email Scanner (Defender Safe Links / Proofpoint)
    Mail->>Sec: Unauthenticated GET /nabeh/?download=rep-7f8a
    Sec-->>Mail: 302 -> /nabeh/login (zero file access, zero side effects)

    Note over Creator,Store: Case 2: Creator Already Signed In
    Creator->>Sec: GET /nabeh/?download=rep-7f8a (valid JSESSIONID)
    Sec->>SPA: Forward /nabeh/ -> index.html
    SPA->>Dialog: AppComponent strips query param and opens single shell dialog (autoDownload=true)
    Dialog->>API: GET /nabeh/api/reports/rep-7f8a
    API-->>Dialog: 200 StatusResponse (status: READY, format, rowCount, byteSize, expiresAt)
    Dialog->>API: GET /nabeh/api/reports/rep-7f8a/download (Accept: application/json)
    alt S3 with presigned-download=true
        API-->>Dialog: 200 { type: "PRE_SIGNED", url: "<5m presigned S3 URL>" }
        Dialog->>Store: window.open (click) or hidden S3 <iframe> (autoDownload) saves file; SPA stays open
    else Local storage or proxied stream
        API-->>Dialog: 200 { type: "STREAM", url: "/nabeh/api/reports/rep-7f8a/download" }
        Dialog->>API: Synthetic <a download> GET same-origin stream (SPA stays open)
        API->>Store: openStream(storageKey)
        API-->>Creator: 200 attachment stream
    end

    Note over Creator,Store: Case 3: Creator Signed Out (Login-then-Resume)
    Creator->>Sec: GET /nabeh/?download=rep-7f8a (no session)
    Sec->>Sec: RequestCache saves /nabeh/?download=rep-7f8a (GET + single valid download param only)
    Sec-->>Creator: 302 -> /nabeh/login (or OIDC IdP authorize URL)
    Creator->>Sec: Local login POST or OIDC callback /login/oauth2/code/*
    Sec-->>Creator: 302 -> saved URL /nabeh/?download=rep-7f8a
    Sec->>SPA: Serve index.html -> auto-download runs via Case 2
```

### 6.3 Outbox Dispatch & Retry Mechanics

A single daemon thread (`nabeh-notify-dispatch`, fixed delay `nabeh.notification.dispatch-interval`, default `10s`) runs each cycle:

1. **Select due candidates:**
   ```sql
   SELECT *
     FROM nabeh_notification_deliveries
    WHERE (status = 'PENDING' AND next_attempt_at <= ?)
       OR (status = 'SENDING' AND locked_until <= ?)
    ORDER BY next_attempt_at ASC, delivery_id ASC
    LIMIT ?
   ```
   *(Batch size fixed at `20`. Without `SKIP LOCKED`, two replicas may read overlapping candidates and resolve races cleanly via the CAS `UPDATE` below, incrementing `nabeh.notification.dispatch{outcome="lost_claim"}`.)*
2. **Reclaim exhausted leases or claim atomically (`lockedUntil = now + 2m`):**
   - If a candidate is already `SENDING` with `attempts >= max_attempts`, transition it to `DEAD`:
     ```sql
     UPDATE nabeh_notification_deliveries
        SET status = 'DEAD', locked_until = NULL,
            last_error_code = 'LEASE_EXHAUSTED',
            last_error_message = 'Delivery lease expired after maximum attempts',
            updated_at = ?
      WHERE delivery_id = ? AND status = 'SENDING' AND locked_until <= ?
     ```
   - Otherwise claim and increment `attempts` atomically:
     ```sql
     UPDATE nabeh_notification_deliveries
        SET status = 'SENDING',
            attempts = attempts + 1,
            locked_until = ?,
            updated_at = ?
      WHERE delivery_id = ?
        AND ((status = 'PENDING' AND next_attempt_at <= ?)
          OR (status = 'SENDING' AND locked_until <= ?))
     ```
3. **Send & classify SMTP outcome:**
   - **`SENT`:** Set `status = 'SENT'`, `sent_at = now`, `locked_until = NULL`, clear error fields.
   - **`RETRYABLE_FAILURE`** (`4xx` SMTP responses, **`552`** mailbox full / quota, network/connect timeouts, `MailSendException` without permanent code): If `attempts >= max_attempts` (`5`), set `status = 'DEAD'`; otherwise apply fixed backoff (`1m`, `5m`, `15m`, `1h` for attempts `1..4`), set `status = 'PENDING'`, `locked_until = NULL`.
   - **`PERMANENT_FAILURE`** (`AddressException`, missing channel bean, `SMTPSendFailedException` with `getReturnCode()` in `{501, 550, 551, 553, 554}`): Transition directly to `status = 'DEAD'`, `locked_until = NULL`.

### 6.4 Email Content, FreeMarker Templates & Multipart MIME Structure

Email bodies are rendered from dual **FreeMarker** templates (HTML `.ftlh` + plain text `.txt.ftl`) packaged under `nabeh-spring-boot-starter/src/main/resources/templates/nabeh/notification/`:

```text
templates/nabeh/notification/
├── _layout.ftlh            # Shared email-safe HTML wrapper (inline CSS, table CTA layout, RTL-aware dir="auto")
├── report-ready.ftlh       # HTML body for REPORT_READY
├── report-ready.txt.ftl    # Plain-text body for REPORT_READY
├── report-failed.ftlh      # HTML body for REPORT_FAILED
├── report-failed.txt.ftl   # Plain-text body for REPORT_FAILED
├── schedule-paused.ftlh    # HTML body for SCHEDULE_PAUSED
└── schedule-paused.txt.ftl # Plain-text body for SCHEDULE_PAUSED
```

**FreeMarker `Configuration` hardening (`NotificationEmailRenderer`):**
- Instantiate a dedicated private `freemarker.template.Configuration(Configuration.VERSION_2_3_34)` (or BOM-managed FreeMarker version) inside `NotificationEmailRenderer`—do **not** rely on Spring Boot's global MVC `FreeMarkerAutoConfiguration`.
- Configure `setClassLoaderForTemplateLoading(NotificationEmailRenderer.class.getClassLoader(), "templates/nabeh/notification")`, `setDefaultEncoding("UTF-8")`, `setRecognizeStandardFileExtensions(true)` (automatically enables `HTMLOutputFormat` auto-escaping on all `.ftlh` files), `setTemplateExceptionHandler(TemplateExceptionHandler.RETHROW_HANDLER)`, `setLogTemplateExceptions(false)`, `setNewBuiltinClassResolver(TemplateClassResolver.ALLOWS_NOTHING_RESOLVER)`, and `setAPIBuiltinEnabled(false)`.
- Pass an explicit immutable data model map containing only display fields (`scheduleName`, `savedQueryName`, `formatLabel`, `rowCountFormatted`, `byteSizeFormatted`, `generatedAtDisplay`, `expiresAtDisplay`, `timezone`, `errorCode`, `safeErrorMessage`, `pausedReason`, `appBaseUrl`, `reportId`)—never pass raw domain objects, SQL text, or `CallerScope` internals.
- Build links inside `.ftlh` / `.txt.ftl` exclusively by combining startup-validated `appBaseUrl` (scheme/host + `webPath`, no trailing `/`) and regex-validated `reportId` (`^[A-Za-z0-9_-]{1,64}$`): `href="${appBaseUrl}/?download=${reportId}"` and `href="${appBaseUrl}/"`. Never use `?no_esc` or interpolate an opaque pre-built `downloadUrl` into `href`.

**MIME construction (`SmtpEmailNotificationChannel`):**
- Construct a `jakarta.mail.internet.MimeMessage` directly using `new MimeMultipart("alternative")` (do **not** use `new MimeMessageHelper(msg, true)` with default `MULTIPART_MODE_MIXED_RELATED`, which wraps `multipart/alternative` inside an outer `multipart/mixed` and causes some clients to display a false attachment paperclip icon):
  1. **Part 1 (plain text):** `MimeBodyPart` calling `textPart.setText(rendered.textBody(), "UTF-8", "plain")` → `Content-Type: text/plain; charset=UTF-8`.
  2. **Part 2 (HTML, added last per RFC 2046 §5.1.4):** `MimeBodyPart` calling `htmlPart.setText(rendered.htmlBody(), "UTF-8", "html")` → `Content-Type: text/html; charset=UTF-8`.
  3. **Top-level message:** `mimeMessage.setContent(alternativeMultipart)` → top-level `Content-Type: multipart/alternative`, UTF-8 `From` (`new InternetAddress(from, fromName, "UTF-8")`), `To`, optional `Reply-To`, UTF-8 `Subject` (`MimeUtility.encodeText(..., "UTF-8", ...)`), `SentDate`, and `mimeMessage.setHeader("Auto-Submitted", "auto-generated")` (RFC 3834, suppressing corporate out-of-office auto-reply loops).

**Subject lines** (prefix configurable via `nabeh.notification.email.subject-prefix`, default `[Nabeh]`):
- **READY:** `[Nabeh] Report ready: {scheduleName} ({FORMAT})`
- **FAILED:** `[Nabeh] Scheduled report failed: {scheduleName}`
- **PAUSED:** `[Nabeh] Schedule paused: {scheduleName}`

**Email body content (privacy-safe — no SQL, no row samples, no `storageKey`):**
- **Status badge:** Ready, Failed, or Paused.
- **Metadata:** Schedule name (`dir="auto"`), saved query name (`dir="auto"`), format (`CSV` / `XLSX`), row count and human byte size (`READY`), generated time in `schedule.timezone`, and expiry time in `schedule.timezone` (`expiresAt`). For `FAILED`/`PAUSED`, show sanitized `errorCode` / `pausedReason` and safe recovery guidance.
- **Actions:**
  - Primary CTA button (`READY`): **Download Report** → `{publicBaseUrl}{webPath}/?download={reportId}`
  - Plain-text fallback URL printed beneath the button (and in `.txt.ftl`)
  - Secondary link: **Open Nabeh** → `{publicBaseUrl}{webPath}/`
- **Footer:** Notes that sign-in is required to download and reminds the creator when the file expires.

### 6.5 Retention & TTL Sweep

Extend the hourly `nabeh-report-sweep` scheduler in [`NabehReportAutoConfiguration.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/report/autoconfigure/NabehReportAutoConfiguration.java#L226-L232):
- **`nabeh_notifications`:** Delete rows where `expires_at <= now` (default `30d`) and trim oldest rows per `(tenant_id, actor_id)` beyond `in-app.max-per-actor` (default `200`).
- **`nabeh_notification_deliveries`:** Delete `SENT` and `DEAD` rows whose `updated_at` is older than `nabeh.notification.outbox-retention` (default `14d`), and refresh the `nabeh.notification.dead` gauge.

---

## 7. REST API & Capabilities

Base path: `${nabeh.web.path:/nabeh}/api`. All endpoints enforce `CallerScope` authentication and ownership checks.

### 7.1 Endpoints

| Method | Path | Who | Response | Purpose |
|---|---|---|---|---|
| `GET` | `/notifications/capabilities` | authenticated | `200` capabilities | Discover notification enablement, custom recipient rule, and resolved creator email |
| `GET` | `/notifications?unreadOnly=&page=&size=` | authenticated (owner) | `200` paged list | Paginated in-app notification feed, newest first (`size` `1..100`, default `20`) |
| `GET` | `/notifications/unread-count` | authenticated (owner) | `200` `{unreadCount}` | Lightweight navbar badge polling endpoint |
| `POST` | `/notifications/{notificationId}/read` | notification owner | `204` | Mark one in-app notification read (idempotent) |
| `POST` | `/notifications/read-all` | authenticated (owner) | `200` `{updated}` | Mark all unread notifications for the caller read |
| `DELETE` | `/notifications/{notificationId}` | notification owner | `204` | Dismiss/delete one in-app notification |

**Extension to [`NabehReportController.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/report/web/NabehReportController.java#L62-L73):**
- Keep `GET /api/reports/{reportId}/download` (`Accept: */*` / browser / `curl`) unchanged (`302` or attachment stream).
- Add a content-negotiated `@GetMapping(path = "/{reportId}/download", produces = MediaType.APPLICATION_JSON_VALUE)` overload returning `200 OK` `{ "type": "PRE_SIGNED" | "STREAM", "url": "..." }` (where `PRE_SIGNED` carries the fresh 5-minute S3 pre-signed URL and `STREAM` carries `{basePath}/api/reports/{reportId}/download`) so the Angular client handles cross-origin S3 downloads without unloading the SPA.

**Extensions to [`NabehScheduleController.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/savedquery/NabehScheduleController.java) & [`ScheduleService.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/savedquery/schedule/ScheduleService.java):**
- Add `@Nullable NotificationsBody notifications` to `NabehScheduleController.Body` and `@Nullable NotificationsWrite notifications` (`NotificationsWrite(@Nullable Boolean emailEnabled, @Nullable List<String> events, @Nullable String emailAddress)`) to `ScheduleService.Write`.
- **Null-field semantics:** On `POST` create, `null` `notifications` defaults to `emailEnabled=false`, `events=["READY","FAILED","PAUSED"]`, `emailAddress=resolvedEmail`. On `PATCH`, `null` `notifications` (or any `null` sub-field) preserves the currently stored value (except when `allow-custom-recipient=false`, where `emailAddress` refreshes from `CallerEmailResolver` if available and preserves stored address otherwise).
- `NabehScheduleController.Item` includes `NotificationsView notifications`:
  ```json
  {
    "notifications": {
      "emailEnabled": true,
      "events": ["READY", "FAILED", "PAUSED"],
      "emailAddress": "alice@company.com"
    }
  }
  ```

### 7.2 Sample Responses

**`GET /nabeh/api/notifications/capabilities`**
```json
{
  "enabled": true,
  "inAppEnabled": true,
  "emailEnabled": true,
  "allowCustomRecipient": false,
  "resolvedEmail": "alice@company.com"
}
```
*`emailEnabled` is `true` only when `nabeh.notification.email.enabled=true`, `public-base-url` and `nabeh.notification.email.smtp.host` are valid, and `SmtpEmailNotificationChannel` is active.*

**`GET /nabeh/api/notifications?unreadOnly=false&page=0&size=20`**
```json
{
  "page": 0,
  "size": 20,
  "total": 1,
  "totalPages": 1,
  "unreadCount": 1,
  "items": [
    {
      "notificationId": "ntf-91a4",
      "eventType": "REPORT_READY",
      "scheduleId": "sch-7c2a",
      "savedQueryId": "sq-11ab",
      "reportId": "rep-7f8a",
      "title": "Monday workbook is ready",
      "message": "Generated 142,810 rows (18.4 MiB XLSX). Expires 17 Dec 2026.",
      "read": false,
      "readAt": null,
      "createdAt": "2026-12-10T06:02:14Z",
      "expiresAt": "2027-01-09T06:02:14Z"
    }
  ]
}
```

### 7.3 Authentication & Error Semantics

- **Browser session expiry vs. non-browser API callers:** Under [`NabehSecurityConfig.java`](../nabeh-server/src/main/java/io/github/nabehhq/nabeh/server/security/NabehSecurityConfig.java), an expired browser session calling `/nabeh/api/notifications/**` receives `302 -> /nabeh/login` (HTML). Angular's `NotificationService` detects login-page responses (matching the pattern in [`chat.service.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/core/services/chat.service.ts#L378-L384) / `HttpErrorResponse` with `/login` URL or HTML body) and stops polling cleanly without showing error toasts. Non-browser callers or starter hosts returning exceptions hit `NabehNotificationControllerAdvice` with RFC 7807 `ProblemDetail`:

| Code | HTTP | When |
|---|---|---|
| `UNAUTHENTICATED` / `NOTIFICATION_REQUIRES_AUTH` | `401` / `403` | Anonymous caller hits `/api/notifications/**` where host chain permits anonymous requests |
| `NOTIFICATION_NOT_FOUND` | `404` | Unknown `notificationId` or owned by another tenant/actor |
| `INVALID_NOTIFICATION_EMAIL` | `400` | Malformed email address, CR/LF characters, missing creator email when `emailEnabled=true`, or domain outside `allowed-domains` |
| `CUSTOM_RECIPIENT_NOT_ALLOWED` | `403` | Caller supplied an `emailAddress` different from `resolvedEmail` while `allow-custom-recipient=false` |
| `INVALID_NOTIFICATION_EVENT` | `400` | Unknown value in `events` (allowed: `READY`, `FAILED`, `PAUSED`) |

---

## 8. Backend Components & Module Boundaries

`nabeh-api` stays untouched in v1. All notification logic lives inside `nabeh-spring-boot-starter`, with targeted config/security integrations in `nabeh-server` and `helm/nabeh`:

```text
nabeh-spring-boot-starter/
├── io.github.nabehhq.nabeh.properties/
│   └── Notification.java                     # Bound via NabehProperties.getNotification()
├── io.github.nabehhq.nabeh.notification/
│   ├── NotificationEventType.java            # REPORT_READY, REPORT_FAILED, SCHEDULE_PAUSED
│   ├── ScheduleNotificationEvent.java        # Event payload record
│   ├── NotificationChannel.java              # Starter-internal channel interface (channelId, send)
│   ├── CallerEmailResolver.java              # Single-method SPI: Optional<String> resolveEmail(request, caller)
│   ├── NotificationService.java              # Enqueues inbox + outbox rows, cap check, inbox CRUD, capabilities
│   ├── NotificationDispatcher.java           # Single daemon thread (nabeh-notify-dispatch) polling outbox
│   ├── NotificationEmailRenderer.java        # FreeMarker (.ftlh + .txt.ftl) dual-body renderer
│   ├── SmtpEmailNotificationChannel.java     # @ConditionalOnClass(JavaMailSenderImpl.class + freemarker.template.Configuration)
│   ├── repository/
│   │   ├── NotificationRepository.java / Jdbc* / InMemory*
│   │   └── NotificationDeliveryRepository.java / Jdbc* / InMemory*
│   ├── web/
│   │   ├── NabehNotificationController.java
│   │   ├── NabehNotificationControllerAdvice.java
│   │   └── NotificationDtos.java
│   └── autoconfigure/
│       └── NabehNotificationAutoConfiguration.java
└── src/main/resources/templates/nabeh/notification/
    ├── _layout.ftlh
    ├── report-ready.ftlh / report-ready.txt.ftl
    ├── report-failed.ftlh / report-failed.txt.ftl
    └── schedule-paused.ftlh / schedule-paused.txt.ftl

nabeh-server/
├── io.github.nabehhq.nabeh.server.config/
│   └── NabehAuthProperties.java              # LocalUser gains optional @Nullable String email
└── io.github.nabehhq.nabeh.server.security/
    ├── NabehSecurityConfig.java              # defaultSuccessUrl(..., false) + HPP-safe ?download RequestCache matcher
    └── ServerCallerEmailResolver.java        # Reads OidcUser.getEmail() or LocalUser.email
```

### 8.1 Auto-Configuration & Bean Wiring

- `NabehNotificationAutoConfiguration` runs `@AutoConfiguration(after = NabehSavedQueryAutoConfiguration.class)` when `nabeh.report.enabled=true` and `nabeh.notification.enabled=true`.
- `ScheduleService` takes `@Nullable ObjectProvider<NotificationService>` and resolves it inside `onTerminal`, `fire`, `applyFailure`, and `tick`, avoiding circular bean creation and leaving `ReportGenerationService` untouched.
- `SmtpEmailNotificationChannel` sits inside a static nested `@Configuration` guarded by `@ConditionalOnClass(name = { "org.springframework.mail.javamail.JavaMailSenderImpl", "freemarker.template.Configuration" })` and `@ConditionalOnProperty(prefix = "nabeh.notification.email", name = "enabled", havingValue = "true")` (mirroring `S3StorageConfiguration` in [`NabehReportAutoConfiguration.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/report/autoconfigure/NabehReportAutoConfiguration.java#L312-L417), including a `@ConditionalOnMissingClass` fail-fast check when `email.enabled=true`). Rather than binding Boot's global `spring.mail.*`, it instantiates a dedicated `JavaMailSenderImpl` from `nabeh.notification.email.smtp.*` so embedded host applications keep their own `spring.mail.*` untouched. `nabeh-server/pom.xml` adds `org.springframework.boot:spring-boot-starter-mail` and bare `org.freemarker:freemarker` (not `spring-boot-starter-freemarker`) without setting `spring.mail.host`, leaving Boot's `MailSenderAutoConfiguration` and MVC `FreeMarkerAutoConfiguration` dormant.
- `CallerEmailResolver` defaults to `@ConditionalOnMissingBean` returning `Optional.empty()` in the starter. `ServerCallerEmailResolver` in `nabeh-server` resolves:
  1. `OidcUser.getEmail()` when non-blank and `email_verified` is absent or `true` (note: [`auth-layer.md`](auth-layer.md) §6.2 already configures `scope=openid,profile,email`; custom OIDC providers must include the `email` scope).
  2. Matching `NabehAuthProperties.LocalUser.email` by `username`.
- **Helm & local-user wiring:** Helm chart value `nabeh.security.auth.localUser.email` in [`values.yaml`](../helm/nabeh/values.yaml#L69-L76) maps via `NABEH_SECURITY_AUTH_LOCAL_USERS_0_EMAIL` in `helm/nabeh/templates/deployment.yaml` (alongside the existing `_USERNAME`, `_PASSWORD`, and `_ROLES` env vars) directly to Spring Boot property `nabeh.security.auth.local.users[0].email` on `NabehAuthProperties.LocalUser.email`.

---

## 9. UI Changes (Angular 20 + PrimeNG)

Grounded in the existing Angular 20 + PrimeNG 20 (`@primeuix/themes`) SPA under [`nabeh-spring-boot-starter/src/main/webapp/src/app`](../nabeh-spring-boot-starter/src/main/webapp/src/app). No Angular Router migration, no `NabehWebMvcConfigurer` forwarding changes, and no `ApiService.basePath` changes are required.

### 9.1 Shell-Level Report Dialog & Non-Navigating Auto-Download (`app.html` + `app.ts` + `schedule-report-dialog`)

1. **Hoist `<nabeh-schedule-report-dialog>` to [`app.html`](../nabeh-spring-boot-starter/src/main/webapp/src/app/app.html) (single instance):** Mount one shell-level `<nabeh-schedule-report-dialog>` in `app.html` (alongside `<nabeh-command-palette>` and `<p-toast>`), driven by `NotificationService` / `ReportService` signals (`openReportId`, `openReportScheduleName`, `autoDownload`), and **remove** `<nabeh-schedule-report-dialog>` from [`schedules-page.component.html`](../nabeh-spring-boot-starter/src/main/webapp/src/app/pages/schedules/schedules-page.component.html#L226-L231) (`SchedulesPageComponent` opens the same shared shell dialog). Two mounted dialogs would double-fetch and double-download.
2. **Read `?download=` on startup ([`app.ts`](../nabeh-spring-boot-starter/src/main/webapp/src/app/app.ts)):** In `ngOnInit()`, read `new URLSearchParams(window.location.search).get('download')`. If it matches `^[A-Za-z0-9_-]{1,64}$`, strip it via `window.history.replaceState({}, '', window.location.pathname)` and open the shell report dialog with `autoDownload = true`.
3. **Non-navigating download (`ReportService.downloadInPlace(report, fromUserClick)`):** Calls `GET /api/reports/{reportId}/download` with `Accept: application/json`:
   - **`type === 'STREAM'` (same-origin local stream):** Trigger a temporary `<a href="{url}" download>` click appended to `document.body`, clicked once, and immediately removed (`NabehReportController` sets `Content-Disposition: attachment`, so the SPA stays mounted).
   - **`type === 'PRE_SIGNED'` (cross-origin S3 URL, where `<a download>` is ignored by browsers and would navigate away):**
     - On explicit user click (**Download** button): call `window.open(url, '_blank', 'noopener')`. Never `fetch()` the S3 URL (avoids 128 MiB heap spikes and S3 CORS).
     - On `autoDownload` (initial page load without a user gesture, where `window.open` is popup-blocked): append a temporary hidden `<iframe src="{url}">` pointing directly to S3 (not Spring Boot, so Spring Security's `X-Frame-Options: DENY` never applies, and S3 returns `Content-Disposition: attachment`; remove the iframe after 60s). If blocked, the dialog stays visible with the explicit **Download** button.
4. **One-shot guard & bounded polling in [`ScheduleReportDialogComponent`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/schedule-report-dialog/schedule-report-dialog.component.ts):**
   - Track `private autoDownloadedId: string | null = null` (non-reactive field, reset when `visible` becomes `false`) so Angular `effect()` re-evaluations never trigger duplicate downloads.
   - If the fetched report is `QUEUED` or `GENERATING`, poll `GET /api/reports/{reportId}` every `3s` (pausing while `document.visibilityState === 'hidden'`, stopping on close, terminal state, or after `15m` matching `nabeh.report.job-timeout`).
   - On `404` / expired, [`schedule-report-dialog.component.html`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/schedule-report-dialog/schedule-report-dialog.component.html) already renders *"This file is no longer available."* (Hide the `Schedule` `<dt>` row when `scheduleName()` is blank.)

### 9.2 Navbar Bell & Notification Popover (`nabeh-navbar`)

In [`navbar.component.html`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/navbar/navbar.component.html#L41-L42), add a Bell icon button next to `.account-btn` using PrimeNG `ButtonModule`, `OverlayBadgeModule` / `BadgeModule`, and `PopoverModule`:
- Polls `GET /api/notifications/unread-count` every 30s while `document.visibilityState === 'visible'` and refreshes on `window` `focus`. Halts polling silently if a login-page redirect or `401`/`403` is detected.
- Displays unread count badge (`99+` cap) when `unreadCount() > 0`.
- Clicking toggles `nabeh-notification-popover`:
  - Header: **Notifications** + **Mark all read** button.
  - Scrollable feed (latest 20 items) with `Ready` / `Failed` / `Paused` severity icon, `dir="auto"` title & summary, relative time, unread dot, and dismiss (`×`) action:
    - Clicking a `REPORT_READY` item marks it read and opens the shell `<nabeh-schedule-report-dialog>` with `autoDownload = true` (derived directly from `item.reportId`).
    - Clicking a `REPORT_FAILED` or `SCHEDULE_PAUSED` item marks it read and switches to **Schedules** (`layout.showSchedules()`).
  - Empty state: *"No notifications yet."*

### 9.3 Schedule Dialog & Table (`schedule-dialog.component.*`, `schedules-page.component.html`)

- Extend [`schedule-dialog.component.html`](../nabeh-spring-boot-starter/src/main/webapp/src/app/components/schedule-dialog/schedule-dialog.component.html) with an **Email notifications** fieldset below the TTL note:
  - **Email Notification** (`p-toggleswitch`, always defaults to `false`, disabled with hint when `capabilities.emailEnabled === false`)
    - Shows resolved creator email (read-only chip when `allowCustomRecipient === false`; editable `input[type=email]` pre-filled with `resolvedEmail` when `true`).
    - Helper hint when no email is available: *"No email address on file for your account. Sign in with OIDC email scope or configure a local user email."*
  - **Email me when** checkboxes (`CheckboxModule`, revealed when Email is turned on): `Ready to download`, `Run fails`, `Schedule auto-pauses`.
- Envelope indicator + tooltip in [`schedules-page.component.html`](../nabeh-spring-boot-starter/src/main/webapp/src/app/pages/schedules/schedules-page.component.html) when `row.notifications?.emailEnabled` is true (In-App Bell is always on platform-wide, so rows need no per-row bell icon).

---

## 10. Security, Privacy & Enterprise Hardening

| Threat / Risk | Mitigation in This Design |
|---|---|
| **Forwarded email / leaked link** | Email link points to `{publicBaseUrl}{webPath}/?download={reportId}` behind `NabehSecurityConfig`. Downloading calls `GET /api/reports/{id}/download` → `ReportGenerationService.requireOwned()`, enforcing session auth + matching `(tenantId, actorId)`. A forwarded link fails closed with login/`404`. |
| **Email security scanners (Defender Safe Links, Proofpoint)** | Unauthenticated prefetch `GET` requests hit `NabehSecurityConfig`, receive `302 /nabeh/login`, and perform zero state changes or downloads. *(Note: this stops **unauthenticated** scanners; an authenticated enterprise proxy replaying the user's own session cookie would still be authorized as that user.)* |
| **Open redirect / HPP / `RequestCache` hijacking** | `NabehSecurityConfig` attaches a custom `RequestMatcher` to `HttpSessionRequestCache` verifying: (1) `GET` method, (2) path after context path equals `${webPath}` or `${webPath}/`, (3) `getParameterMap().size() == 1` and `getParameterValues("download").length == 1` (blocks HTTP Parameter Pollution like `?download=rep-1&download=evil`), and (4) value matches `^[A-Za-z0-9_-]{1,64}$`. Note that cross-replica OIDC/login resume requires `nabeh.session.store=jdbc|redis` as documented in [`auth-layer.md`](auth-layer.md). |
| **Embedded starter host security** | `NabehSecurityConfig` lives in `nabeh-server`. Applications embedding `nabeh-spring-boot-starter` directly **must** keep `nabeh.report.allow-anonymous=false` and enforce authentication on `${nabeh.web.path}` and `/api/reports/**` so `?download=` never triggers downloads for anonymous callers. |
| **Host header poisoning in email links** | URLs are built strictly from administrator-configured `nabeh.notification.public-base-url` (startup-validated), never from `Host` or `X-Forwarded-Host`. |
| **SMTP CRLF header injection** | Validate CR/LF and control characters both on request email inputs (`400 INVALID_NOTIFICATION_EMAIL`) **and** at startup on config properties `email.from`, `email.from-name`, `email.reply-to`, and `email.subject-prefix`. |
| **HTML injection / XSS / template injection in emails** | `.ftlh` templates enforce FreeMarker `HTMLOutputFormat` auto-escaping on every interpolated variable (`scheduleName`, `savedQueryName`, `safeErrorMessage`, `pausedReason`); `ALLOWS_NOTHING_RESOLVER` and `apiBuiltinEnabled=false` block SSTI; links are built strictly from startup-validated `appBaseUrl` + regex-validated `reportId` (`^[A-Za-z0-9_-]{1,64}$`) without `?no_esc` or unvalidated `href` interpolation. |
| **SQL, schema, or row data leakage** | Emails and `nabeh_notifications` store metadata only (names, counts, format, timestamps, sanitized `errorCode`). Raw SQL (`sql_text`), `storage_key`, `EXPLAIN` output, denied columns, and result rows are never persisted in notifications or outbox payloads. |
| **Outbox flooding / duplicate mail** | Unique index `uq_nabeh_notif_deliv_idemp (tenant_id, actor_id, event_key, channel_id)` prevents duplicate inserts; daily failure cap (`max-failure-emails-per-schedule-per-day`, default `3`) prevents recurring transient-failure storms. |
| **SMTP transport security & spoofing** | Production config defaults enforce STARTTLS (`nabeh.notification.email.smtp.starttls-enabled=true`, `starttls-required=true`, `ssl-check-server-identity=true`) and bounded timeouts (`connection-timeout=5s`, `timeout=10s`, `write-timeout=10s`). Operators configure SPF, DKIM, and DMARC on the `from` domain. |
| **Credential & log hygiene** | `nabeh.notification.email.smtp.password` lives in env/secrets (`NABEH_NOTIFICATION_EMAIL_SMTP_PASSWORD`); OTel/Logback never log credentials, recipient email addresses, or `payload_json` at INFO/WARN (`deliveryId`, `scheduleId`, `errorCode` only). |

---

## 11. Configuration, Observability & Operations

### 11.1 Configuration Properties (`nabeh.notification.*`)

Bound in `Notification.java` on `NabehProperties`, validated at startup in `NabehNotificationAutoConfiguration`:

```yaml
nabeh:
  notification:
    enabled: true
    public-base-url: https://nabeh.company.com    # scheme+host+optional reverse-proxy base; do NOT repeat web.path
    allow-insecure-base-url: false                # set true only for local http://localhost dev
    dispatch-interval: 10s                        # 2s .. 5m
    outbox-retention: 14d                         # 1d .. 90d
    in-app:
      enabled: true
      retention: 30d                              # 1d .. 365d
      max-per-actor: 200                          # 20 .. 2000
    email:
      enabled: false                              # explicit opt-in; requires SMTP + public-base-url
      from: noreply@company.com
      from-name: Nabeh Reports
      reply-to: ""
      subject-prefix: "[Nabeh]"
      allow-custom-recipient: false               # false = strict creator email only
      allowed-domains: []                         # optional domain allowlist when custom recipients enabled
      max-failure-emails-per-schedule-per-day: 3  # 1 .. 50; caps recurring failure email storms
      smtp:
        host: ""                             # required when email.enabled=true (NABEH_NOTIFICATION_EMAIL_SMTP_HOST)
        port: 587                            # 1 .. 65535 (NABEH_NOTIFICATION_EMAIL_SMTP_PORT)
        username: ""                         # required when smtp.auth=true (NABEH_NOTIFICATION_EMAIL_SMTP_USERNAME)
        password: ""                         # secret / env NABEH_NOTIFICATION_EMAIL_SMTP_PASSWORD
        auth: true                           # mail.smtp.auth (set false for unauthenticated internal relays)
        starttls-enabled: true               # mail.smtp.starttls.enable
        starttls-required: true              # mail.smtp.starttls.required
        ssl-enabled: false                   # true for implicit SMTPS (e.g. port 465)
        ssl-check-server-identity: true      # mail.smtp.ssl.checkserveridentity
        connection-timeout: 5s               # 1s .. 60s
        timeout: 10s                         # 1s .. 60s
        write-timeout: 10s                   # 1s .. 60s
```

**Startup fail-fast validation when `nabeh.notification.email.enabled=true`:**
- `public-base-url` must be non-blank, parse as an absolute HTTP/HTTPS URI with no query string, fragment, or userinfo, and use `https` unless `allow-insecure-base-url=true`. Strip any trailing `/` and fail startup if its path already ends with `nabeh.web.path` (preventing `/nabeh/nabeh/?download=...`).
- `email.from` must be a valid RFC 5322 address; `email.from`, `email.from-name`, `email.reply-to`, and `email.subject-prefix` must contain no CR/LF or control characters.
- `email.smtp.host` must be non-blank (and contain no whitespace or CR/LF), `email.smtp.port` in `1..65535`, timeouts in `1s..60s`, and when `email.smtp.auth=true`, `email.smtp.username` must be non-blank.
- `org.springframework.mail.javamail.JavaMailSenderImpl` and `freemarker.template.Configuration` must be on the classpath (fails startup naming `spring-boot-starter-mail` / `org.freemarker:freemarker` if missing), and `NotificationEmailRenderer` pre-loads all 6 event templates (plus `_layout.ftlh`) at startup so missing or malformed templates fail fast rather than at scheduled fire time.

### 11.2 Observability & Operator DLQ Inspection

Aligned with [`NabehObservationKeys.java`](../nabeh-spring-boot-starter/src/main/java/io/github/nabehhq/nabeh/observe/NabehObservationKeys.java):

- Add `public static final String NOTIFICATION = "nabeh.notification";` to `NabehObservationKeys` and allowlist low-cardinality tags `channel` and `eventType` alongside `outcome` and `error`. **Never** attach email addresses, recipient strings, schedule names, or SQL to spans or metrics.
- **Metrics:**
  - `nabeh.notification.enqueued` (counter, tags: `channel`, `eventType`, `outcome=ok|suppressed_cap`)
  - `nabeh.notification.enqueue.failed` (counter, tags: `eventType`)
  - `nabeh.notification.dispatch` (counter, tags: `channel`, `eventType`, `outcome=sent|retry|dead|lost_claim`)
  - `nabeh.notification.dispatch.duration` (timer, tag: `channel`)
  - `nabeh.notification.dead` (gauge, current count of `DEAD` rows in `nabeh_notification_deliveries`, refreshed on dispatch/sweep)
- **Operator DLQ inspection:**
  ```sql
  SELECT delivery_id, tenant_id, channel_id, event_type, schedule_id, report_id,
         attempts, last_error_code, last_error_message, updated_at
    FROM nabeh_notification_deliveries
   WHERE status = 'DEAD'
   ORDER BY updated_at DESC;
  ```

### 11.3 Local Development Stack (Docker Compose + Mailpit)

The local Docker Compose stack ([`docker/compose/compose.yaml`](../docker/compose/compose.yaml) and [`docker/compose/.env`](../docker/compose/.env)) routes all browser UIs behind Traefik on `:80`. Add a `mailpit` service (`axllent/mailpit`) on the shared `nabeh` network and wire `nabeh-server` to it strictly through `NABEH_*` environment variables:

1. **Add `mailpit` to [`docker/compose/compose.yaml`](../docker/compose/compose.yaml)** (and add `nabeh-mailpit-data:` under top-level `volumes:` plus `http://localhost/mailpit` in the ingress header comments):

```yaml
  # Local SMTP capture + web inbox (http://localhost/mailpit).
  # SMTP (:1025) stays internal on the nabeh network; only the UI (:8025) is routed via Traefik.
  mailpit:
    image: axllent/mailpit:v1.24
    container_name: nabeh-mailpit
    environment:
      MP_WEBROOT: /mailpit
      MP_DATABASE: /data/mailpit.db
    labels:
      - traefik.enable=true
      - traefik.http.routers.mailpit.rule=Path(`/mailpit`) || PathPrefix(`/mailpit/`)
      - traefik.http.routers.mailpit.entrypoints=web
      - traefik.http.services.mailpit.loadbalancer.server.port=8025
    volumes:
      - nabeh-mailpit-data:/data
    healthcheck:
      test: ["CMD", "/mailpit", "readyz"]
      interval: 15s
      timeout: 5s
      retries: 3
      start_period: 10s
```

*Note: Like `openobserve`, `nabeh-server` does not add `mailpit` to `depends_on`; the transactional outbox retries cleanly if Mailpit restarts.*

2. **Configure `nabeh-server` in [`docker/compose/.env`](../docker/compose/.env)** (`nabeh-server` loads `.env` via `env_file`, and also add `http://localhost/mailpit` to the header comment):

```dotenv
# Local admin email (Helm: nabeh.security.auth.localUser.email -> env -> Spring: nabeh.security.auth.local.users[0].email)
NABEH_SECURITY_AUTH_LOCAL_USERS_0_EMAIL=admin@nabeh.local

# Scheduled report notifications -> local Mailpit (http://localhost/mailpit)
NABEH_NOTIFICATION_ENABLED=true
NABEH_NOTIFICATION_PUBLIC_BASE_URL=http://localhost
NABEH_NOTIFICATION_ALLOW_INSECURE_BASE_URL=true
NABEH_NOTIFICATION_EMAIL_ENABLED=true
NABEH_NOTIFICATION_EMAIL_FROM=noreply@nabeh.local
NABEH_NOTIFICATION_EMAIL_FROM_NAME=Nabeh Reports
NABEH_NOTIFICATION_EMAIL_SMTP_HOST=mailpit
NABEH_NOTIFICATION_EMAIL_SMTP_PORT=1025
NABEH_NOTIFICATION_EMAIL_SMTP_AUTH=false
NABEH_NOTIFICATION_EMAIL_SMTP_STARTTLS_ENABLED=false
NABEH_NOTIFICATION_EMAIL_SMTP_STARTTLS_REQUIRED=false
```

*`NABEH_NOTIFICATION_PUBLIC_BASE_URL=http://localhost` omits `/nabeh` (matching `NABEH_REPORT_S3_PRESIGN_ENDPOINT=http://localhost`), so download buttons in captured Mailpit emails point to `http://localhost/nabeh/?download={reportId}` through Traefik.*

---

## 12. Future Extensions (Post-v1)

Once v1 ships and a second integration or delivery requirement arrives, `NotificationChannel` and `ScheduleNotificationEvent` can be promoted cleanly to `nabeh-api` without altering `ScheduleService` or the core outbox:

- **Outbound Webhooks:** Sign JSON payloads with `HMAC-SHA256` (`X-Nabeh-Signature-256` + `X-Nabeh-Timestamp`) and enforce strict SSRF protection (HTTPS only, reject RFC 1918/loopback/link-local `169.254.169.254`/IPv6 ULA, pin resolved `InetAddress` to stop DNS rebinding, disable redirects).
- **Slack / Microsoft Teams:** Block Kit / Adaptive Card delivery targeting **creator DMs** (not shared channels, which would fail `requireOwned` with 404 for other readers until report sharing exists).
- **HTTP Mail API Providers (AWS SES v2, SendGrid, Microsoft Graph):** Swap `SmtpEmailNotificationChannel` behind `channelId() = "email"` for clusters blocking outbound SMTP ports.
- **Test-Email Action & Admin Requeue:** Add a rate-limited `POST /api/schedules/{id}/notifications/test` endpoint and DLQ requeue endpoint if operators request self-service diagnostics.
- **Opt-In Tokenized Downloads:** If passwordless downloads are ever requested, protect against email security prefetchers (Defender Safe Links / Proofpoint) by serving a `GET` confirmation page (`<meta name="robots" content="noindex, nofollow">`) that consumes the hashed single-use token only on an explicit user `POST` handover.

---

## 13. Testing Strategy, Implementation Order & Acceptance Criteria

### 13.1 Testing Strategy

1. **Unit Tests:**
   - `NotificationEmailRenderer`: renders all 6 FreeMarker templates (`.ftlh` HTML + `.txt.ftl` plain text), verifies `HTMLOutputFormat` auto-escaping (`<script>`, quotes, RTL Arabic names), verifies clean text-only `.txt.ftl` output (no HTML markup), and enforces CR/LF rejection and absence of SQL/storage keys.
   - `SmtpEmailNotificationChannel`: verifies constructed `MimeMessage` has top-level `Content-Type: multipart/alternative`, Part 1 `text/plain; charset=UTF-8`, Part 2 `text/html; charset=UTF-8`, UTF-8 `From`/`Subject`, and `Auto-Submitted: auto-generated`.
   - `NotificationDispatcher`: mock `NotificationChannel` for `SENT`, `attempts` increment on claim, `1m/5m/15m/1h` backoff on `RETRYABLE_FAILURE` (including SMTP `552`), immediate `DEAD` on `PERMANENT_FAILURE` (`550/551/553/554`), and expired 2m lease recovery (both re-send when `attempts < max_attempts` and transition to `DEAD` when `attempts >= max_attempts`).
   - Startup validation tests: `http://` `public-base-url` fails unless `allow-insecure-base-url=true`, `public-base-url` ending with `nabeh.web.path` fails, CR/LF in `from-name` or `subject-prefix` fails, blank `nabeh.notification.email.smtp.host` fails, and `smtp.auth=true` with blank `smtp.username` fails at startup.
2. **Integration Tests:**
   - **JDBC + Liquibase:** Testcontainers PostgreSQL and MySQL running `011-notifications.yaml` (`${boolean.type}`, `${text.medium.type}`, `TIMESTAMP`) and `011-notifications.sql`, verifying no FKs block deletes, existing schedules default `notify_email_enabled` to `FALSE`, unique indexes prevent duplicate `onTerminal` inserts, deleting either a schedule (`ScheduleRepository.delete`) or its parent saved query (`SavedQueryService.delete` → `ScheduleRepository.deleteBySavedQuery`) preserves `nabeh_notifications` while cancelling `PENDING` outbox rows (leaving `SENT`/`DEAD` intact), and concurrent CAS claims avoid double-processing.
   - **Schedule Lifecycle & End-to-End SMTP (Mailpit / GreenMail):**
     - Mailpit receives valid `multipart/alternative` emails containing both `text/plain` and `text/html` parts for `REPORT_READY`, `REPORT_FAILED`, and `SCHEDULE_PAUSED`.
     - `claimDue` returns `PausedSchedule` rows for both unparseable cron and invalid timezone (`INVALID_CRON`), emitting `SCHEDULE_PAUSED`.
     - `ONCE` + `QUERY_REJECTED` and `RECURRING` threshold pause emit **one** `SCHEDULE_PAUSED` notification (not two); resume-then-pause in the same second produces two distinct notifications via `runId`.
     - Recurring transient failure cap (`max-failure-emails-per-schedule-per-day`) counts `PENDING`, `SENT`, and `DEAD` rows, suppressing excess emails while writing In-App rows and incrementing `suppressed_cap`.
     - Reclaimed expired `SENDING` row after simulated crash re-sends once and increments `attempts`.
   - **Download Negotiation & Login-then-Resume Security (`MockMvc`):**
     - `GET /nabeh/api/reports/{id}/download` with `Accept: application/json` returns `{ "type": "PRE_SIGNED", "url": "..." }` on S3 and `{ "type": "STREAM", "url": "..." }` on local storage, while default `Accept: */*` keeps returning `302` / stream.
     - Unauthenticated `GET /nabeh/?download=rep-123` → `302 /nabeh/login` → form / mocked OIDC login → `302 /nabeh/?download=rep-123`.
     - Unauthenticated `GET /nabeh/api/me`, `GET /nabeh/` (no `?download=`), and HPP `?download=rep-1&download=evil` are **not** stored in `SPRING_SECURITY_SAVED_REQUEST`.
     - Cross-actor download attempt returns `404`.
3. **Angular UI Tests:**
   - Deep link `?download=rep-123` when initial `layout.view()` is `'chat'` opens the single shell-mounted `ScheduleReportDialogComponent` in `app.html` (with none mounted in `schedules-page.component.html`) and strips `?download` from the URL.
   - Non-navigating download uses `<a download>` for `STREAM` and `window.open` (click) / hidden S3 `<iframe>` (`autoDownload`) for `PRE_SIGNED`, **without** assigning `window.location.href`, fires once per `reportId`, and leaves the dialog mounted in the DOM.
   - `NavbarComponent` & `NotificationPopoverComponent`: badge count, mark read / read all, login-redirect polling stop, and opening the shell dialog on bell click from any view.
   - `ScheduleDialogComponent`: notification toggle defaults `email=false` on create (with no per-schedule In-App toggle), custom-recipient gating, missing-email hint, and email-only event filter visibility.

### 13.2 Implementation Order

1. **Schema & Properties (`011-notifications.yaml` + `Notification.java`):** Add `nabeh_schedules` columns, `nabeh_notifications`, `nabeh_notification_deliveries`, and `NabehProperties.Notification` with startup validation.
2. **Repositories & Core Services:** Implement In-Memory & JDBC repositories, `CallerEmailResolver` (plus `ServerCallerEmailResolver`, `LocalUser.email`, and Helm `values.yaml` / `deployment.yaml` wiring), `NotificationService` (including daily failure cap), `NotificationDispatcher`, `NotificationEmailRenderer`, `SmtpEmailNotificationChannel`, and `NabehNotificationController`.
3. **Wire `ScheduleService` & TTL Sweep:** Call `NotificationService` from `ScheduleService` (`onTerminal` for both `ONCE` and `RECURRING`, `fire`, `applyFailure`, `tick` via enriched `ScheduleClaim`), and register sweep cleanup + `nabeh.notification.dead` gauge refresh on `nabeh-report-sweep`.
4. **Security, Controller & Shell Deep-Link Hook:** Update `NabehSecurityConfig` (`defaultSuccessUrl(..., false)` + HPP-safe `?download=` `HttpSessionRequestCache` matcher), add `Accept: application/json` download negotiation to `NabehReportController.download`, hoist `<nabeh-schedule-report-dialog>` into `app.html` (removing it from `schedules-page.component.html`), implement `downloadInPlace`, and wire `?download=` in `app.ts`.
5. **Angular Bell, Docker Compose & Verification:** Build navbar bell popover and schedule dialog notifications fieldset, add `mailpit` + `NABEH_NOTIFICATION_*` env wiring to [`docker/compose/compose.yaml`](../docker/compose/compose.yaml) / [`docker/compose/.env`](../docker/compose/.env), and run backend (PostgreSQL/MySQL + Mailpit) and Angular test suites.

### 13.3 Acceptance Criteria

- [ ] A scheduled report (`ONCE` or `RECURRING`) reaching `READY` creates one in-app notification and one outbox delivery, sending a FreeMarker-rendered `multipart/alternative` (`text/plain` + `text/html`) email linking to `{publicBaseUrl}{webPath}/?download={reportId}`.
- [ ] Opening the email link while logged in on any default view (`'chat'`) opens the shell-mounted report dialog, starts downloading the CSV/XLSX without unloading the SPA, and leaves the dialog visible.
- [ ] Opening the email link while logged out prompts local or OIDC login and resumes `/?download={reportId}` immediately after authentication.
- [ ] Unauthenticated email scanners issuing `GET` on the email link receive a login redirect and cannot download data or alter server state.
- [ ] Scheduled `FAILED` and auto-`PAUSED` runs always notify In-App (with pause collapse) and send Email according to `emailEnabled` and `notify_events` (respecting the daily failure email cap); overlap/queue/cap skips and manual `Run now` do not notify; upgrading never backfills notifications onto existing schedules or turns Email on unexpectedly.
- [ ] Outbox dispatch handles temporary SMTP downtime (`4xx`/`552`) via bounded retries (`1m, 5m, 15m, 1h`), transitions permanent errors (`550/551/553/554`) and exhausted leases to `DEAD`, and exposes the `nabeh.notification.dead` gauge without blocking report workers.
- [ ] Creators can configure email preferences on schedules (when Email is enabled) and view/mark-read/dismiss always-on In-App notifications from the navbar bell across both In-Memory and JDBC stores.
