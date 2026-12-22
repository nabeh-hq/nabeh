package io.github.nabehhq.nabeh.notification;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.core.i18n.LocaleDefinition;
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.i18n.CallerLocaleResolver;
import io.github.nabehhq.nabeh.i18n.MessageCatalog;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord.DeliveryStatus;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRepository;
import io.github.nabehhq.nabeh.notification.repository.NotificationRecord;
import io.github.nabehhq.nabeh.notification.repository.NotificationRepository;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.Notification;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.databind.ObjectMapper;

/**
 * Coordinates in-app notification inbox CRUD, per-schedule preference resolution/validation, best-effort outbox enqueue
 * with daily failure capping, and retention sweeps.
 */
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    public static final String DEFAULT_EVENTS = "READY,FAILED,PAUSED";
    private static final Set<String> VALID_EVENTS = Set.of("READY", "FAILED", "PAUSED");
    private static final int DEFAULT_MAX_ATTEMPTS = 5;
    private static final int MAX_TITLE_LENGTH = 200;
    private static final int MAX_MESSAGE_LENGTH = 1000;

    private final NotificationRepository notificationRepository;
    private final NotificationDeliveryRepository deliveryRepository;
    private final CallerEmailResolver callerEmailResolver;
    private final NabehCallerResolver callerResolver;
    private final NabehProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final @Nullable MeterRegistry meterRegistry;
    private final boolean emailChannelActive;
    private final @Nullable NotificationDispatcher dispatcher;
    private final MessageCatalog messageCatalog;
    private final CallerLocaleResolver callerLocaleResolver;

    public NotificationService(NotificationRepository notificationRepository,
            NotificationDeliveryRepository deliveryRepository, CallerEmailResolver callerEmailResolver,
            NabehCallerResolver callerResolver, NabehProperties properties, ObjectMapper objectMapper, Clock clock,
            @Nullable MeterRegistry meterRegistry, boolean emailChannelActive,
            @Nullable NotificationDispatcher dispatcher) {
        this(notificationRepository, deliveryRepository, callerEmailResolver, callerResolver, properties, objectMapper,
                clock, meterRegistry, emailChannelActive, dispatcher, MessageCatalog.loadDefault(),
                CallerLocaleResolver.noop());
    }

    public NotificationService(NotificationRepository notificationRepository,
            NotificationDeliveryRepository deliveryRepository, CallerEmailResolver callerEmailResolver,
            NabehCallerResolver callerResolver, NabehProperties properties, ObjectMapper objectMapper, Clock clock,
            @Nullable MeterRegistry meterRegistry, boolean emailChannelActive,
            @Nullable NotificationDispatcher dispatcher, MessageCatalog messageCatalog,
            CallerLocaleResolver callerLocaleResolver) {
        this.notificationRepository = Objects.requireNonNull(notificationRepository);
        this.deliveryRepository = Objects.requireNonNull(deliveryRepository);
        this.callerEmailResolver = Objects.requireNonNull(callerEmailResolver);
        this.callerResolver = Objects.requireNonNull(callerResolver);
        this.properties = Objects.requireNonNull(properties);
        this.objectMapper = Objects.requireNonNull(objectMapper);
        this.clock = Objects.requireNonNull(clock);
        this.meterRegistry = meterRegistry;
        this.emailChannelActive = emailChannelActive;
        this.dispatcher = dispatcher;
        this.messageCatalog = Objects.requireNonNull(messageCatalog, "messageCatalog must not be null");
        this.callerLocaleResolver = Objects.requireNonNull(callerLocaleResolver,
                "callerLocaleResolver must not be null");
    }

    public record ScheduleNotificationSettings(boolean emailEnabled, String notifyEvents, @Nullable String emailAddress,
            @Nullable String notifyLocale) {

        public boolean subscribesTo(NotificationEventType eventType) {
            return parseEventTokens(notifyEvents).contains(eventType.scheduleEventToken());
        }

        public List<String> eventList() {
            return parseEventTokens(notifyEvents);
        }
    }

    public record Capabilities(boolean enabled, boolean inAppEnabled, boolean emailEnabled,
            boolean allowCustomRecipient, @Nullable String resolvedEmail) {
    }

    public record Page(List<NotificationRecord> items, int page, int size, int total, int totalPages, int unreadCount) {
    }

    public Capabilities capabilities(HttpServletRequest request) {
        CallerScope caller = requireAuthenticated(request);
        Notification cfg = properties.getNotification();
        boolean enabled = cfg.isEnabled();
        boolean inApp = enabled && cfg.getInApp().isEnabled();
        boolean email = enabled && cfg.getEmail().isEnabled() && emailChannelActive;
        boolean allowCustom = cfg.getEmail().isAllowCustomRecipient();
        String resolvedEmail = resolveValidCreatorEmail(request, caller);
        return new Capabilities(enabled, inApp, email, allowCustom, resolvedEmail);
    }

    public Page list(boolean unreadOnly, int page, int size, HttpServletRequest request) {
        CallerScope caller = requireAuthenticated(request);
        int effective = size <= 0 ? 20 : Math.min(size, 100);
        int pageIndex = Math.max(page, 0);
        String tenant = tenant(caller.tenantId());
        Instant now = clock.instant();
        int total = notificationRepository.count(tenant, caller.actorId(), unreadOnly, now);
        int unreadCount = notificationRepository.countUnread(tenant, caller.actorId(), now);
        List<NotificationRecord> items = pageIndex * effective < total
                ? notificationRepository.list(tenant, caller.actorId(), unreadOnly, pageIndex * effective, effective,
                        now)
                : List.of();
        int totalPages = total == 0 ? 0 : (total + effective - 1) / effective;
        return new Page(items, pageIndex, effective, total, totalPages, unreadCount);
    }

    public int unreadCount(HttpServletRequest request) {
        CallerScope caller = requireAuthenticated(request);
        return notificationRepository.countUnread(tenant(caller.tenantId()), caller.actorId(), clock.instant());
    }

    public void markRead(String notificationId, HttpServletRequest request) {
        CallerScope caller = requireAuthenticated(request);
        validateId(notificationId);
        boolean found = notificationRepository.markRead(tenant(caller.tenantId()), caller.actorId(), notificationId,
                clock.instant());
        if (!found) {
            throw new NabehException("NOTIFICATION_NOT_FOUND", "Notification not found");
        }
    }

    public int markAllRead(HttpServletRequest request) {
        CallerScope caller = requireAuthenticated(request);
        return notificationRepository.markAllRead(tenant(caller.tenantId()), caller.actorId(), clock.instant());
    }

    public void delete(String notificationId, HttpServletRequest request) {
        CallerScope caller = requireAuthenticated(request);
        validateId(notificationId);
        boolean removed = notificationRepository.delete(tenant(caller.tenantId()), caller.actorId(), notificationId);
        if (!removed) {
            throw new NabehException("NOTIFICATION_NOT_FOUND", "Notification not found");
        }
    }

    /**
     * Resolves, validates, and refreshes per-schedule email notification settings at create/patch time (§5.1, §7.1,
     * §7.3). In-App notifications are always controlled platform-wide via {@code nabeh.notification.in-app.enabled}.
     */
    public ScheduleNotificationSettings resolveScheduleNotifications(@Nullable HttpServletRequest request,
            CallerScope caller, boolean isCreate, @Nullable ScheduleNotificationSettings current,
            @Nullable Boolean requestedEmailEnabled, @Nullable List<String> requestedEvents,
            @Nullable String requestedEmailAddress, @Nullable String requestedNotifyLocale) {
        String resolvedCreatorEmail = resolveValidCreatorEmail(request, caller);
        String resolvedLocale = resolveNotifyLocale(request, caller, isCreate, current, requestedNotifyLocale,
                messageCatalog.registry(), callerLocaleResolver);
        return resolveScheduleNotifications(properties.getNotification().getEmail(), resolvedCreatorEmail, isCreate,
                current, requestedEmailEnabled, requestedEvents, requestedEmailAddress, resolvedLocale);
    }

    /**
     * Resolves and validates per-schedule email notification settings without requiring a {@link NotificationService}
     * bean, preserving an existing email address on non-enablement patches when custom recipients are disabled and the
     * caller's current session resolves no email.
     */
    public static ScheduleNotificationSettings resolveScheduleNotifications(Notification.Email emailCfg,
            @Nullable String resolvedCreatorEmail, boolean isCreate, @Nullable ScheduleNotificationSettings current,
            @Nullable Boolean requestedEmailEnabled, @Nullable List<String> requestedEvents,
            @Nullable String requestedEmailAddress, @Nullable String resolvedNotifyLocale) {
        boolean emailEnabled = requestedEmailEnabled != null ? requestedEmailEnabled
                : (isCreate || current == null ? false : current.emailEnabled());
        String notifyEvents = requestedEvents != null ? normalizeEvents(requestedEvents)
                : (isCreate || current == null ? DEFAULT_EVENTS : current.notifyEvents());
        boolean turningEmailOn = emailEnabled && (isCreate || current == null || !current.emailEnabled());
        EmailInput emailInput = EmailInput.of(requestedEmailAddress);

        String emailAddress = resolveEmailAddress(emailCfg, resolvedCreatorEmail, isCreate,
                current == null ? null : current.emailAddress(), turningEmailOn, emailInput);
        if (emailEnabled && (emailAddress == null || emailAddress.isBlank())
                && (turningEmailOn || !(emailInput instanceof EmailInput.Absent))) {
            throw new NabehException("INVALID_NOTIFICATION_EMAIL",
                    "A valid email address is required when email notifications are enabled");
        }
        return new ScheduleNotificationSettings(emailEnabled, notifyEvents, emailAddress, resolvedNotifyLocale);
    }

    public static @Nullable String resolveNotifyLocale(@Nullable HttpServletRequest request, CallerScope caller,
            boolean isCreate, @Nullable ScheduleNotificationSettings current, @Nullable String requestedNotifyLocale,
            LocaleRegistry registry, CallerLocaleResolver callerLocaleResolver) {
        if (requestedNotifyLocale != null) {
            if (requestedNotifyLocale.isBlank()) {
                return null;
            }
            String validated = registry.normalizeEnabledTag(requestedNotifyLocale);
            if (validated == null) {
                throw new NabehException("INVALID_LOCALE",
                        "Unsupported notification locale '" + requestedNotifyLocale + "'");
            }
            return validated;
        }
        if (!isCreate && current != null) {
            return current.notifyLocale();
        }
        if (request != null && request.getCookies() != null) {
            for (var cookie : request.getCookies()) {
                if ("nabeh-locale".equals(cookie.getName())) {
                    String tag = registry.normalizeEnabledTag(cookie.getValue());
                    if (tag != null) {
                        return tag;
                    }
                }
            }
        }
        Optional<String> oidcLocale = callerLocaleResolver.resolveLocale(request, caller);
        if (oidcLocale.isPresent()) {
            String tag = registry.normalizeEnabledTag(oidcLocale.get());
            if (tag != null) {
                return tag;
            }
        }
        if (request != null) {
            var locales = request.getLocales();
            while (locales != null && locales.hasMoreElements()) {
                String tag = registry.resolveEnabledTag(locales.nextElement().toLanguageTag());
                if (tag != null) {
                    return tag;
                }
            }
        }
        return registry.defaultLocale();
    }

    private static @Nullable String resolveEmailAddress(Notification.Email emailCfg,
            @Nullable String resolvedCreatorEmail, boolean isCreate, @Nullable String storedEmail,
            boolean turningEmailOn, EmailInput input) {
        List<String> allowedDomains = emailCfg.getAllowedDomains();
        String emailAddress;
        if (!emailCfg.isAllowCustomRecipient()) {
            if (input instanceof EmailInput.Provided(String requested)) {
                String candidate = NotificationEmailValidator.validateSyntaxAndDomain(requested, allowedDomains);
                boolean matchesCreator = resolvedCreatorEmail != null
                        && candidate.equalsIgnoreCase(resolvedCreatorEmail);
                boolean matchesStoredOnNonEnablePatch = !isCreate && resolvedCreatorEmail == null && !turningEmailOn
                        && storedEmail != null && candidate.equalsIgnoreCase(storedEmail);
                if (!matchesCreator && !matchesStoredOnNonEnablePatch) {
                    throw new NabehException("CUSTOM_RECIPIENT_NOT_ALLOWED",
                            "Custom notification email recipients are disabled");
                }
            }
            if (resolvedCreatorEmail != null) {
                emailAddress = resolvedCreatorEmail;
            } else if (!isCreate && !turningEmailOn && !(input instanceof EmailInput.Blank)) {
                emailAddress = storedEmail;
            } else {
                emailAddress = null;
            }
        } else {
            emailAddress = switch (input) {
                case EmailInput.Provided(String requested) ->
                        NotificationEmailValidator.validateSyntaxAndDomain(requested, allowedDomains);
                case EmailInput.Blank() -> null;
                case EmailInput.Absent() -> isCreate ? resolvedCreatorEmail : storedEmail;
            };
        }
        boolean shouldValidate = resolvedCreatorEmail != null || !(input instanceof EmailInput.Absent)
                || turningEmailOn;
        if (emailAddress != null && shouldValidate) {
            return NotificationEmailValidator.validateSyntaxAndDomain(emailAddress, allowedDomains);
        }
        return emailAddress;
    }

    private sealed interface EmailInput permits EmailInput.Absent, EmailInput.Blank, EmailInput.Provided {

        record Absent() implements EmailInput {
        }

        record Blank() implements EmailInput {
        }

        record Provided(String value) implements EmailInput {
        }

        static EmailInput of(@Nullable String raw) {
            if (raw == null) {
                return new Absent();
            }
            return raw.isBlank() ? new Blank() : new Provided(raw);
        }
    }

    /**
     * Best-effort enqueue of always-on in-app inbox and opt-in email outbox records for a schedule lifecycle event.
     */
    public void onScheduleEvent(ScheduleNotificationSettings settings, ScheduleNotificationEvent event) {
        onScheduleEvent(settings, event, null);
    }

    /**
     * Best-effort enqueue of always-on in-app inbox and opt-in email outbox records for a schedule lifecycle event,
     * falling back to {@code emailFallbackEvent} for the email channel when a collapsed pause event is not subscribed.
     */
    public void onScheduleEvent(ScheduleNotificationSettings settings, ScheduleNotificationEvent event,
            @Nullable ScheduleNotificationEvent emailFallbackEvent) {
        Notification cfg = properties.getNotification();
        if (!cfg.isEnabled()) {
            return;
        }

        Instant now = clock.instant();
        if (cfg.getInApp().isEnabled()) {
            NotificationRecord inboxRow = new NotificationRecord("ntf-" + UUID.randomUUID(), event.eventKey(),
                    tenant(event.tenantId()), event.actorId(), event.eventType(), event.scheduleId(),
                    event.savedQueryId(), event.reportId(), buildInboxTitle(event), buildInboxMessage(event), null, now,
                    now.plus(cfg.getInApp().getRetention()));
            if (notificationRepository.insertIgnore(inboxRow)) {
                countEnqueued("in-app", event.eventType(), "ok");
            }
        }

        if (settings.emailEnabled() && cfg.getEmail().isEnabled() && emailChannelActive
                && settings.emailAddress() != null && !settings.emailAddress().isBlank()) {
            ScheduleNotificationEvent emailEvent = settings.subscribesTo(event.eventType()) ? event
                    : (emailFallbackEvent != null && settings.subscribesTo(emailFallbackEvent.eventType())
                            ? emailFallbackEvent
                            : null);
            if (emailEvent == null) {
                return;
            }
            if (emailEvent.eventType() == NotificationEventType.REPORT_FAILED) {
                Instant since = now.minus(Duration.ofHours(24));
                int recent = deliveryRepository.countForScheduleSince(tenant(emailEvent.tenantId()),
                        emailEvent.scheduleId(), NotificationEventType.REPORT_FAILED, since);
                if (recent >= cfg.getEmail().getMaxFailureEmailsPerSchedulePerDay()) {
                    countEnqueued(NotificationChannel.EMAIL_CHANNEL_ID, emailEvent.eventType(), "suppressed_cap");
                    log.info("Suppressed REPORT_FAILED email due to daily cap: scheduleId={}, count={}",
                            emailEvent.scheduleId(), recent);
                    return;
                }
            }
            String payloadJson = objectMapper.writeValueAsString(emailEvent);
            NotificationDeliveryRecord outboxRow = new NotificationDeliveryRecord("ndl-" + UUID.randomUUID(),
                    emailEvent.eventKey(), NotificationChannel.EMAIL_CHANNEL_ID, tenant(emailEvent.tenantId()),
                    emailEvent.actorId(), settings.emailAddress(), emailEvent.eventType(), emailEvent.scheduleId(),
                    emailEvent.reportId(), payloadJson, DeliveryStatus.PENDING, 0, DEFAULT_MAX_ATTEMPTS, now, null,
                    null, null, null, now, now);
            if (deliveryRepository.insertIgnore(outboxRow)) {
                countEnqueued(NotificationChannel.EMAIL_CHANNEL_ID, emailEvent.eventType(), "ok");
            }
        }
    }

    public void recordEnqueueFailure(NotificationEventType eventType, RuntimeException e) {
        log.warn("Best-effort notification enqueue failed: eventType={}, error={} ({})", eventType,
                e.getClass().getSimpleName(), e.getMessage());
        if (meterRegistry != null) {
            meterRegistry.counter("nabeh.notification.enqueue.failed", "eventType", eventType.name()).increment();
        }
    }

    public void sweep(Instant now) {
        Notification cfg = properties.getNotification();
        if (!cfg.isEnabled()) {
            return;
        }
        try {
            int expired = notificationRepository.deleteExpired(now);
            int trimmed = notificationRepository.trimExcessPerActor(cfg.getInApp().getMaxPerActor());
            int outboxDeleted = deliveryRepository.deleteCompletedBefore(now.minus(cfg.getOutboxRetention()));
            if (dispatcher != null) {
                dispatcher.refreshDeadGauge();
            }
            if (expired > 0 || trimmed > 0 || outboxDeleted > 0) {
                log.debug("Notification sweep completed: expiredInbox={}, trimmedInbox={}, purgedOutbox={}", expired,
                        trimmed, outboxDeleted);
            }
        } catch (RuntimeException e) {
            log.warn("Notification retention sweep failed ({}): {}", e.getClass().getSimpleName(), e.getMessage());
        }
    }

    public static List<String> parseEventTokens(@Nullable String notifyEvents) {
        if (notifyEvents == null || notifyEvents.isBlank()) {
            return List.of();
        }
        Set<String> tokens = new LinkedHashSet<>();
        for (String part : notifyEvents.split(",")) {
            String token = part.trim().toUpperCase(Locale.ROOT);
            if (!token.isEmpty() && VALID_EVENTS.contains(token)) {
                tokens.add(token);
            }
        }
        return List.copyOf(tokens);
    }

    private static String normalizeEvents(List<String> requested) {
        Set<String> tokens = new LinkedHashSet<>();
        for (String item : requested) {
            if (item == null || item.isBlank()) {
                throw new NabehException("INVALID_NOTIFICATION_EVENT", "Notification event must not be blank");
            }
            String token = item.trim().toUpperCase(Locale.ROOT);
            if (!VALID_EVENTS.contains(token)) {
                throw new NabehException("INVALID_NOTIFICATION_EVENT",
                        "Invalid notification event '" + token + "'; allowed: READY, FAILED, PAUSED");
            }
            tokens.add(token);
        }
        return String.join(",", tokens);
    }

    private @Nullable String resolveValidCreatorEmail(@Nullable HttpServletRequest request, CallerScope caller) {
        Optional<String> raw = callerEmailResolver.resolveEmail(request, caller);
        if (raw.isEmpty()) {
            return null;
        }
        String candidate = raw.get().trim();
        if (!NotificationEmailValidator.isValidSyntax(candidate)) {
            log.warn("Ignoring invalid resolved email from CallerEmailResolver for actorId={}", caller.actorId());
            return null;
        }
        return candidate;
    }

    private String buildInboxTitle(ScheduleNotificationEvent event) {
        String name = event.scheduleName() == null || event.scheduleName().isBlank() ? event.scheduleId()
                : event.scheduleName().trim();
        String key = switch (event.eventType()) {
            case REPORT_READY -> "notification.inbox.readyTitle";
            case REPORT_FAILED -> "notification.inbox.failedTitle";
            case SCHEDULE_PAUSED -> "notification.inbox.pausedTitle";
        };
        return truncate(messageCatalog.format(event.locale(), key, Map.of("name", name)), MAX_TITLE_LENGTH);
    }

    private String buildInboxMessage(ScheduleNotificationEvent event) {
        LocaleDefinition def = messageCatalog.registry().resolve(event.locale());
        String tag = def.tag();
        Locale formatLocale = Locale.forLanguageTag(def.formatLocale() + "-u-nu-latn");
        switch (event.eventType()) {
            case REPORT_READY: {
                StringBuilder sb = new StringBuilder();
                if (event.rowCount() != null && event.byteSize() != null && event.format() != null) {
                    String rows = String.format(formatLocale, "%,d", event.rowCount());
                    sb.append(messageCatalog.format(tag, "notification.inbox.readyMessage",
                            Map.of("rowCount", rows, "size", NotificationEmailRenderer.formatBytes(event.byteSize()),
                                    "format", event.format().id().toUpperCase(Locale.ROOT))));
                } else {
                    sb.append(messageCatalog.format(tag, "notification.inbox.readyMessageNoStats"));
                }
                if (event.expiresAt() != null) {
                    ZoneId zone = safeZone(event.timezone());
                    DateTimeFormatter shortDate = DateTimeFormatter.ofPattern("d MMM yyyy", formatLocale);
                    sb.append(messageCatalog.format(tag, "notification.inbox.expiresSuffix",
                            Map.of("expiresAt", shortDate.format(event.expiresAt().atZone(zone)))));
                }
                return truncate(sb.toString(), MAX_MESSAGE_LENGTH);
            }
            case REPORT_FAILED: {
                StringBuilder sb = new StringBuilder(messageCatalog.format(tag, "notification.inbox.failedMessage"));
                if (event.errorCode() != null && !event.errorCode().isBlank()) {
                    sb.append(" (").append(event.errorCode()).append(")");
                }
                if (event.safeErrorMessage() != null && !event.safeErrorMessage().isBlank()) {
                    sb.append(": ").append(event.safeErrorMessage());
                } else {
                    sb.append(".");
                }
                return truncate(sb.toString(), MAX_MESSAGE_LENGTH);
            }
            case SCHEDULE_PAUSED: {
                StringBuilder sb = new StringBuilder(messageCatalog.format(tag, "notification.inbox.pausedMessage"));
                if (event.pausedReason() != null && !event.pausedReason().isBlank()) {
                    sb.append(" (").append(event.pausedReason()).append(")");
                }
                if (event.safeErrorMessage() != null && !event.safeErrorMessage().isBlank()) {
                    sb.append(": ").append(event.safeErrorMessage());
                } else {
                    sb.append(".");
                }
                return truncate(sb.toString(), MAX_MESSAGE_LENGTH);
            }
        }
        return "";
    }

    private static ZoneId safeZone(String timezone) {
        if (timezone == null || timezone.isBlank()) {
            return ZoneId.of("UTC");
        }
        try {
            return ZoneId.of(timezone.trim());
        } catch (RuntimeException e) {
            return ZoneId.of("UTC");
        }
    }

    private static String truncate(String value, int maxLength) {
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength - 1) + "…";
    }

    private static void validateId(String notificationId) {
        if (notificationId == null || !notificationId.matches("^[A-Za-z0-9_-]{1,64}$")) {
            throw new NabehException("NOTIFICATION_NOT_FOUND", "Notification not found");
        }
    }

    private CallerScope requireAuthenticated(HttpServletRequest request) {
        CallerScope caller = callerResolver.resolveCaller(request);
        if (CallerScope.ANONYMOUS.equals(caller)) {
            throw new NabehException("NOTIFICATION_REQUIRES_AUTH", "Notifications require an authenticated caller");
        }
        return caller;
    }

    private void countEnqueued(String channel, NotificationEventType eventType, String outcome) {
        if (meterRegistry == null) {
            return;
        }
        meterRegistry.counter("nabeh.notification.enqueued", "channel", channel, "eventType", eventType.name(),
                "outcome", outcome).increment();
    }

    private static String tenant(@Nullable String tenantId) {
        return tenantId == null ? "" : tenantId;
    }
}
