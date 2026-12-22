# Scheduled Report Notifications

Nabeh notifies schedule creators when automated scheduled report runs finish, fail, or pause. It ships with an enabled-by-default **In-App Notification Center** (bell icon, unread badge, popover feed) and an optional **SMTP Email** delivery channel powered by a durable transactional outbox and hardened FreeMarker HTML + plain-text templates.

---

## 1. Scope & Architecture

Notifications are scoped strictly to **scheduled runs** (`ReportOrigin.SCHEDULE`) and target only the schedule creator:

- Manual runs (`Run now`), ad-hoc chat exports, and MCP runs never trigger notifications.
- `nabeh-api` and `ReportGenerationService` are unchanged — notifications are driven purely from `ScheduleService` lifecycle callbacks (`tick`, `fire`, `onTerminal`).
- **Auto-enablement**: When `nabeh.report.enabled=true`, `NabehNotificationAutoConfiguration` activates automatically with the In-App center on by default and Email off until configured.
- **No extra dependencies for In-App**: `spring-boot-starter-mail` and bare `org.freemarker:freemarker` (`2.3.34`) are `<optional>true</optional>` in `nabeh-spring-boot-starter` and included in `nabeh-server`. *(Avoid `spring-boot-starter-freemarker` so Spring Boot's MVC `FreeMarkerAutoConfiguration` does not collide with `nabeh-server`'s Thymeleaf login templates.)*

```mermaid
flowchart LR
    Tick["ScheduleService<br/>tick / fire / onTerminal"] -->|"best-effort enqueue"| Svc["NotificationService"]
    Svc -->|"nabeh.notification.in-app.enabled<br/>(always on, all events)"| Inbox[("nabeh_notifications<br/>In-App Inbox")]
    Svc -->|"emailEnabled + events<br/>daily failure cap"| Outbox[("nabeh_notification_deliveries<br/>Transactional Outbox")]
    Outbox -->|"2m CAS lease<br/>1m / 5m / 15m / 1h backoff"| Disp["NotificationDispatcher<br/>(nabeh-notify-dispatch)"]
    Disp -->|"multipart/alternative<br/>Auto-Submitted: auto-generated"| SMTP["SmtpEmailNotificationChannel<br/>FreeMarker + isolated JavaMailSender"]
    SMTP -->|"https://{host}{webPath}/?download={id}"| Link["Browser Deep-Link"]
    Link -->|"logged in or login resume"| Dialog["Shell ScheduleReportDialog<br/>in-place download"]
```

![In-App Notification Center popover showing ready, failed, and auto-paused alerts with unread indicators](assets/screenshots/notifications-center.png)

---

## 2. Events & Pause Collapse

Three event types exist, with per-schedule event filters (`READY`, `FAILED`, `PAUSED`) controlling Email delivery (while the In-App Bell always records all three whenever enabled platform-wide):

| Event (`NotificationEventType`) | Schedule Token | Trigger | Inbox & Email Content |
|---|---|---|---|
| `REPORT_READY` | `READY` | Scheduled report reaches `READY` (`ONCE` or `RECURRING`) | Schedule name, format, row count, byte size, expiry date, and **Download** action / deep-link |
| `REPORT_FAILED` | `FAILED` | Admission rejection (`QUERY_REJECTED`, `UNSUPPORTED_FORMAT`, `TOO_MANY_ACTIVE_REPORTS`, `QUEUE_FULL`, `QUEUE_UNAVAILABLE`, `INTERNAL`), invalid cron/timezone, or worker failure (`FAILED`) — unless collapsed into `SCHEDULE_PAUSED` | Error code and sanitized failure summary (never raw SQL or denied-column names) |
| `SCHEDULE_PAUSED` | `PAUSED` | Recurring schedule reaches `failure-pause-threshold`, `ONCE` schedule hits a fatal guard/schema/format failure, or invalid cron/timezone pauses the schedule | Pause reason, error code, sanitized message, and link/action to review Schedules |

- **Pause-collapse rule**: When the same slot both fails and auto-pauses the schedule, In-App always records **`SCHEDULE_PAUSED` alone**; for Email, Nabeh sends **`SCHEDULE_PAUSED`** when `PAUSED` is subscribed or falls back to **`REPORT_FAILED`** when `PAUSED` is unchecked while `FAILED` is checked.
- **Deterministic idempotency keys**:
  - `sched-ready:{reportId}`
  - `sched-failed:{reportId}` (or `sched-failed:{scheduleId}:{runId}` when rejected prior to report admission)
  - `sched-paused:{scheduleId}:{runId}` (or slot timestamp; unique even if resumed and re-paused within the same second)

---

## 3. Configuration (`nabeh.notification.*`)

### Quick SMTP Setup (Starter or `nabeh-server`)

```properties
nabeh.report.enabled=true
nabeh.notification.enabled=true
nabeh.notification.public-base-url=https://nabeh.example.com
nabeh.notification.email.enabled=true
nabeh.notification.email.from=noreply@example.com
nabeh.notification.email.from-name=Nabeh Reports
nabeh.notification.email.smtp.host=smtp.example.com
nabeh.notification.email.smtp.port=587
nabeh.notification.email.smtp.username=smtp-user
nabeh.notification.email.smtp.password=secret
```

### Properties Reference

| Property | Default | Validation / Constraints | Description |
|---|---|---|---|
| `nabeh.notification.enabled` | `true` | Boolean | Master switch for notifications. |
| `nabeh.notification.public-base-url` | `""` | Must be `https://` unless `allow-insecure-base-url=true`; must not end with `nabeh.web.path` | Origin + optional reverse-proxy prefix used in email download links (e.g. `https://nabeh.example.com`). |
| `nabeh.notification.allow-insecure-base-url` | `false` | Boolean | Permit `http://` base URLs for local dev / Docker Compose only. |
| `nabeh.notification.dispatch-interval` | `10s` | `2s..5m` | Poll interval for `nabeh-notify-dispatch`. |
| `nabeh.notification.outbox-retention` | `14d` | `1d..90d` | Age after which completed (`SENT`/`DEAD`) outbox rows are purged by the hourly sweep. |
| `nabeh.notification.in-app.enabled` | `true` | Boolean | Enable the navbar notification bell and `/api/notifications` inbox storage. |
| `nabeh.notification.in-app.retention` | `30d` | `1d..365d` | Inbox item TTL (`expires_at`). |
| `nabeh.notification.in-app.max-per-actor` | `200` | `20..2000` | Maximum inbox rows kept per `(tenant, actor)` during hourly trim. |
| `nabeh.notification.email.enabled` | `false` | Boolean | Fail-fast if `spring-boot-starter-mail` or `freemarker` is absent when `true`. |
| `nabeh.notification.email.from` | `""` | Required when `email.enabled=true`; valid email without CR/LF | Sender address. |
| `nabeh.notification.email.from-name` | `"Nabeh Reports"` | No CR/LF or control chars | Sender display name. |
| `nabeh.notification.email.reply-to` | `""` | Valid email if set; no CR/LF | Optional `Reply-To` address. |
| `nabeh.notification.email.subject-prefix` | `"[Nabeh]"` | No CR/LF or control chars | Prefix added to email subjects. |
| `nabeh.notification.email.allow-custom-recipient` | `false` | Boolean | When `false`, notifications can go only to the creator's resolved email; custom `emailAddress` values from clients return `403`. |
| `nabeh.notification.email.allowed-domains` | `[]` | Lowercase domain list | Optional domain allow-list checked on custom/validated recipient addresses. |
| `nabeh.notification.email.max-failure-emails-per-schedule-per-day` | `3` | `1..50` | Daily per-schedule cap across `REPORT_FAILED` outbox rows of any status (`PENDING`, `SENDING`, `SENT`, `DEAD`). |
| `nabeh.notification.email.smtp.host` | `""` | Non-blank without whitespace/control chars when `email.enabled=true` | Dedicated SMTP host (isolated from host `spring.mail.*`). |
| `nabeh.notification.email.smtp.port` | `587` | `1..65535` | SMTP port. |
| `nabeh.notification.email.smtp.auth` | `true` | Boolean | Enable SMTP authentication. |
| `nabeh.notification.email.smtp.username` | `""` | Required when `smtp.auth=true` | SMTP username. |
| `nabeh.notification.email.smtp.password` | `""` | String | SMTP password. |
| `nabeh.notification.email.smtp.starttls-enabled` | `true` | Boolean | Enable STARTTLS. |
| `nabeh.notification.email.smtp.starttls-required` | `true` | Boolean | Require STARTTLS. |
| `nabeh.notification.email.smtp.ssl-enabled` | `false` | Boolean | Enable implicit SMTPS/TLS. |
| `nabeh.notification.email.smtp.ssl-check-server-identity` | `true` | Boolean | Verify server certificate hostname on TLS/SSL. |
| `nabeh.notification.email.smtp.connection-timeout` | `5s` | `1s..60s` | Socket connect timeout. |
| `nabeh.notification.email.smtp.timeout` | `10s` | `1s..60s` | Socket read timeout. |
| `nabeh.notification.email.smtp.write-timeout` | `10s` | `1s..60s` | Socket write timeout. |

---

## 4. Recipient Resolution & Update Semantics

- **`CallerEmailResolver`**: Optional SPI bean resolving the caller's verified email address for schedule notifications:
  - In `nabeh-server`, `ServerCallerEmailResolver` resolves `OidcUser.getEmail()` (provided `email_verified` is absent or `true`; `false` returns empty) or the matching `nabeh.security.auth.local.users[].email`.
  - When no `CallerEmailResolver` bean is declared by a host app, the default resolver returns empty ( hosts provide a bean or enable `allow-custom-recipient=true`).
- **Default preferences**:
  - **In-App Bell** is always on platform-wide (`nabeh.notification.in-app.enabled=true`) and records all scheduled lifecycle events (`REPORT_READY`, `REPORT_FAILED`, `SCHEDULE_PAUSED`) with no per-schedule switch.
  - Per-schedule settings configure **Email notifications only**: new schedules default to Email **off** (`emailEnabled=false`) and all email events (`READY,FAILED,PAUSED`).
  - Existing schedules prior to schema upgrade `011-notifications` migrate with `notify_email_enabled=FALSE` so upgrading never sends unexpected emails onto legacy schedules while future runs appear cleanly in the In-App Bell without backfilling past runs.
- **Preserving stored email on non-email patches**:
  - When `allow-custom-recipient=false` and a later edit (such as renaming a schedule) runs from a session whose `CallerEmailResolver` returns empty (e.g., an IdP claim omitted email), Nabeh preserves the previously stored `notify_email_address` rather than wiping it or failing the rename.
  - Turning email notifications **on** or changing the email address still requires a valid resolved/allowed email (`400 INVALID_NOTIFICATION_EMAIL`).

![Edit schedule dialog showing Email Notification, resolved recipient email, and event filters](assets/screenshots/schedule-notifications-dialog.png)

---

## 5. Outbox Delivery, Retries & Cleanup

- **Transactional outbox**: Failed SMTP sends never block the schedule ticker or report worker. `SmtpEmailNotificationChannel` sends UTF-8 `multipart/alternative` (`text/plain` + `text/html`) emails with `Auto-Submitted: auto-generated` over Nabeh's own `JavaMailSenderImpl` (never consuming host `spring.mail.*`).
- **Atomic leasing & backoff**: `NotificationDispatcher` claims up to 20 candidates per cycle using a compare-and-set 2-minute lease (`attempts = attempts + 1`). Each candidate is isolated in its own error boundary so one failing row does not abort the rest of the batch.
  - Retryable failures (SMTP `4xx`, `552` quota, connection/read timeouts) retry with delays of **1m → 5m → 15m → 1h** up to 5 attempts before moving to `DEAD`.
  - Permanent failures (`501`, `550`, `551`, `553`, `554`, malformed recipient address) transition immediately to `DEAD`.
  - Expired `SENDING` leases with `attempts >= max_attempts` transition to `DEAD` with `LEASE_EXHAUSTED`.
- **Expired inbox visibility & sweep**:
  - Inbox queries (`list`, `count`, `countUnread`, `markRead`, `markAllRead`) exclude rows where `expires_at <= now`, so expired notifications disappear immediately even before cleanup runs.
  - `NabehNotificationAutoConfiguration` registers `nabehNotifySweepExecutor` (`nabeh-notify-sweep`) to call `NotificationService.sweep` hourly: deletes expired inbox rows, trims per-actor inbox excess above `in-app.max-per-actor`, purges completed outbox rows older than `outbox-retention`, and refreshes `nabeh.notification.dead`.
- **Cascade-safe deletion**: Deleting a schedule or parent saved query cancels remaining `PENDING` outbox rows while leaving historical `SENT`/`DEAD` rows and existing `nabeh_notifications` inbox entries readable (`nabeh_notifications` and `nabeh_notification_deliveries` intentionally declare no foreign keys).

---

## 6. Deep-Link Download Flow

1. Every `REPORT_READY` email links to `{publicBaseUrl}{webPath}/?download={reportId}` (no bearer token or presigned S3 secret is embedded in email).
2. In `nabeh-server`, `NabehSecurityConfig` uses a narrow `HttpSessionRequestCache` matcher accepting only unauthenticated `GET` requests to `${webPath}` or `${webPath}/` with a single `download` query parameter matching `^[A-Za-z0-9_-]{1,64}$` (rejecting HPP duplicate parameters and ignoring API/asset paths). Signing in via form login or OIDC resumes directly to `/?download={reportId}`.
3. On startup, the Angular shell consumes `?download={reportId}`, strips the parameter via `history.replaceState`, and opens the shell-mounted `ScheduleReportDialogComponent` with `autoDownload=true` while polling active status and triggering a non-navigating in-place download via `GET /nabeh/api/reports/{reportId}/download` with `Accept: application/json` (`STREAM` uses `<a download>`; `PRE_SIGNED` auto-download uses a hidden `<iframe>` / user-click opens a new tab).

---

## 7. REST API & Persistence Schema

### Inbox & Capabilities (`/nabeh/api/notifications`)

| Method & Path | Purpose | Success |
|---|---|---|
| `GET /capabilities` | `{enabled, inAppEnabled, emailEnabled, allowCustomRecipient, resolvedEmail}` | `200` |
| `GET /` | Paginated inbox (`unreadOnly=false`, `page=0`, `size=20`): `{page, size, total, totalPages, unreadCount, items}` | `200` |
| `GET /unread-count` | `{unreadCount}` | `200` |
| `POST /{notificationId}/read` | Mark single notification read (creator-owned, non-expired) | `204` |
| `POST /read-all` | Mark all unread non-expired notifications read: `{updated}` | `200` |
| `DELETE /{notificationId}` | Dismiss/delete single notification | `204` |

### Schedule Notification Payload

`POST /nabeh/api/saved-queries/{id}/schedules` and `PATCH /nabeh/api/schedules/{scheduleId}` accept an optional `notifications` object and return it on schedule views:

```json
{
  "notifications": {
    "emailEnabled": true,
    "events": ["READY", "FAILED", "PAUSED"],
    "emailAddress": "alice@example.com"
  }
}
```

### Error Codes (RFC 7807 `ProblemDetail`)

| Code | HTTP | Cause |
|---|---|---|
| `NOTIFICATION_REQUIRES_AUTH` | `403` | Anonymous call to `/api/notifications/*` |
| `CUSTOM_RECIPIENT_NOT_ALLOWED` | `403` | Client supplied custom `emailAddress` when `allow-custom-recipient=false` |
| `NOTIFICATION_NOT_FOUND` | `404` | Unknown, expired, or non-owned `notificationId` |
| `INVALID_NOTIFICATION_EMAIL` | `400` | Missing email when enabling email notifications, invalid syntax, CR/LF, or disallowed domain |
| `INVALID_NOTIFICATION_EVENT` | `400` | Event token outside `READY`, `FAILED`, `PAUSED` |

### Database Tables (`011-notifications`)

- Included in Liquibase context `report-jdbc` ([`011-notifications.yaml`](../nabeh-spring-boot-starter/src/main/resources/db/changelog/011-notifications.yaml)) and manual SQL ([`011-notifications.sql`](../nabeh-spring-boot-starter/src/main/resources/db/sql/011-notifications.sql)).
- Adds `notify_email_enabled`, `notify_events`, `notify_email_address` to `nabeh_schedules` (and [`012-schedule-locale.yaml`](../nabeh-spring-boot-starter/src/main/resources/db/changelog/012-schedule-locale.yaml) / [`012-schedule-locale.sql`](../nabeh-spring-boot-starter/src/main/resources/db/sql/012-schedule-locale.sql) adds nullable `notify_locale VARCHAR(16)` so background email rendering uses the schedule's locale, falling back to `CallerLocaleResolver` on create; see [i18n.md](i18n.md)).
- Creates `nabeh_notifications` and `nabeh_notification_deliveries` (with unique idempotency indexes `uq_nabeh_notifications_event` and `uq_nabeh_notif_deliv_idemp`).

---

## 8. Local Compose & Helm Deployment

- **Docker Compose**: [`docker/compose/compose.yaml`](../docker/compose/compose.yaml) includes **Mailpit** (`http://localhost/mailpit`) and pre-wires `nabeh-server` (`host=mailpit`, `port=1025`, `auth=false`, `public-base-url=http://localhost`, `allow-insecure-base-url=true`, `localUser.email=admin@nabeh.local`) so scheduled emails work immediately out of the box.
- **Helm**: [`helm/nabeh/values.yaml`](../helm/nabeh/values.yaml) exposes `nabeh.security.auth.localUser.email` and `nabeh.notification.*` (storing `nabeh.notification.email.smtp.password` in the Kubernetes `Secret` as `notification-smtp-password`).

![Rendered HTML report-ready notification email captured in Mailpit with one-click Download Report link](assets/screenshots/notifications-mailpit.png)
