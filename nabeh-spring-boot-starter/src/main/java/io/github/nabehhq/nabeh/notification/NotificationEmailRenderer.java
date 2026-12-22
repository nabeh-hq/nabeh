package io.github.nabehhq.nabeh.notification;

import java.io.IOException;
import java.io.StringWriter;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import freemarker.core.TemplateClassResolver;
import freemarker.template.Configuration;
import freemarker.template.Template;
import freemarker.template.TemplateException;
import freemarker.template.TemplateExceptionHandler;
import io.github.nabehhq.nabeh.core.i18n.LocaleDefinition;
import io.github.nabehhq.nabeh.i18n.MessageCatalog;

/**
 * Renders localized multipart email subjects, HTML bodies ({@code .ftlh}), and plain-text bodies ({@code .txt.ftl})
 * using a private, hardened FreeMarker {@link Configuration} backed directly by {@link MessageCatalog}.
 */
public class NotificationEmailRenderer {

    private static final Pattern REPORT_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private final Configuration configuration;
    private final String appBaseUrl;
    private final String subjectPrefix;
    private final MessageCatalog messageCatalog;

    public NotificationEmailRenderer(String appBaseUrl, String subjectPrefix) {
        this(appBaseUrl, subjectPrefix, MessageCatalog.loadDefault());
    }

    public NotificationEmailRenderer(String appBaseUrl, String subjectPrefix, MessageCatalog messageCatalog) {
        if (appBaseUrl == null || appBaseUrl.isBlank()) {
            throw new IllegalArgumentException("appBaseUrl must not be blank");
        }
        String normalizedBase = appBaseUrl.trim();
        while (normalizedBase.endsWith("/")) {
            normalizedBase = normalizedBase.substring(0, normalizedBase.length() - 1);
        }
        this.appBaseUrl = normalizedBase;
        this.subjectPrefix = sanitizeHeaderText(
                subjectPrefix == null || subjectPrefix.isBlank() ? "[Nabeh]" : subjectPrefix.trim());
        this.messageCatalog = Objects.requireNonNull(messageCatalog, "messageCatalog must not be null");

        Configuration cfg = new Configuration(Configuration.VERSION_2_3_34);
        cfg.setClassLoaderForTemplateLoading(NotificationEmailRenderer.class.getClassLoader(),
                "templates/nabeh/notification");
        cfg.setDefaultEncoding("UTF-8");
        cfg.setRecognizeStandardFileExtensions(true);
        cfg.setTemplateExceptionHandler(TemplateExceptionHandler.RETHROW_HANDLER);
        cfg.setLogTemplateExceptions(false);
        cfg.setNewBuiltinClassResolver(TemplateClassResolver.ALLOWS_NOTHING_RESOLVER);
        cfg.setAPIBuiltinEnabled(false);
        this.configuration = cfg;

        preloadTemplates();
    }

    public record RenderedEmail(String subject, String htmlBody, String textBody) {
    }

    public RenderedEmail render(ScheduleNotificationEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        String reportId = validateReportId(event.eventType(), event.reportId());
        LocaleDefinition locale = messageCatalog.registry().resolve(event.locale());
        Map<String, Object> model = buildModel(event, reportId, locale);

        String baseName = switch (event.eventType()) {
            case REPORT_READY -> "report-ready";
            case REPORT_FAILED -> "report-failed";
            case SCHEDULE_PAUSED -> "schedule-paused";
        };
        String html = process(baseName + ".ftlh", model);
        String text = process(baseName + ".txt.ftl", model);
        String subject = buildSubject(event, locale);
        return new RenderedEmail(subject, html, text);
    }

    private void preloadTemplates() {
        String[] templates = { "_layout.ftlh", "report-ready.ftlh", "report-ready.txt.ftl", "report-failed.ftlh",
                "report-failed.txt.ftl", "schedule-paused.ftlh", "schedule-paused.txt.ftl" };
        for (String name : templates) {
            try {
                configuration.getTemplate(name);
            } catch (IOException e) {
                throw new IllegalStateException("Failed to load notification email template: " + name, e);
            }
        }
    }

    private String process(String templateName, Map<String, Object> model) {
        try {
            Template template = configuration.getTemplate(templateName);
            StringWriter writer = new StringWriter(2048);
            template.process(model, writer);
            return writer.toString();
        } catch (IOException | TemplateException e) {
            throw new IllegalStateException("Failed to render notification template " + templateName, e);
        }
    }

    private Map<String, Object> buildModel(ScheduleNotificationEvent event, String safeReportId,
            LocaleDefinition locale) {
        ZoneId zone = safeZone(event.timezone());
        String tag = locale.tag();
        Locale formatLocale = Locale.forLanguageTag(locale.formatLocale() + "-u-nu-latn");
        String scheduleName = safeString(event.scheduleName());
        String displayName = scheduleName.isEmpty() ? event.scheduleId() : scheduleName;
        String savedQueryName = safeString(event.savedQueryName());
        String formatLabel = event.format() == null ? "" : event.format().id().toUpperCase(Locale.ROOT);
        String rowCountFormatted = event.rowCount() == null ? ""
                : NumberFormat.getIntegerInstance(formatLocale).format(event.rowCount());
        String byteSizeFormatted = event.byteSize() == null ? "" : formatBytes(event.byteSize());
        String generatedAtDisplay = formatInstant(event.occurredAt(), zone, formatLocale);
        String expiresAtDisplay = event.expiresAt() == null ? "" : formatInstant(event.expiresAt(), zone, formatLocale);
        String errorCode = safeString(event.errorCode());
        String safeErrorMessage = safeString(event.safeErrorMessage());
        String pausedReason = safeString(event.pausedReason());

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("locale", tag);
        model.put("direction", locale.direction().wireValue());
        model.put("scheduleName", scheduleName);
        model.put("savedQueryName", savedQueryName);
        model.put("formatLabel", formatLabel);
        model.put("rowCountFormatted", rowCountFormatted);
        model.put("byteSizeFormatted", byteSizeFormatted);
        model.put("generatedAtDisplay", generatedAtDisplay);
        model.put("expiresAtDisplay", expiresAtDisplay);
        model.put("timezone", zone.getId());
        model.put("errorCode", errorCode);
        model.put("safeErrorMessage", safeErrorMessage);
        model.put("pausedReason", pausedReason);
        model.put("appBaseUrl", appBaseUrl);
        model.put("reportId", safeReportId);

        model.put("msgTitle", messageCatalog.format(tag, "notification.email.title"));
        model.put("msgOpenNabeh", messageCatalog.format(tag, "notification.email.openNabeh"));
        model.put("msgStatusReady", messageCatalog.format(tag, "notification.email.statusReady"));
        model.put("msgStatusFailed", messageCatalog.format(tag, "notification.email.statusFailed"));
        model.put("msgStatusPaused", messageCatalog.format(tag, "notification.email.statusPaused"));
        model.put("msgReadyHeading",
                messageCatalog.format(tag, "notification.email.reportReadyHeading", Map.of("name", displayName)));
        model.put("msgReadyLead", messageCatalog.format(tag, "notification.email.reportReadyLead"));
        model.put("msgReadyFooter", messageCatalog.format(tag, "notification.email.reportReadyFooter",
                Map.of("expiresAt", expiresAtDisplay, "timezone", zone.getId())));
        model.put("msgFailedHeading",
                messageCatalog.format(tag, "notification.email.reportFailedHeading", Map.of("name", displayName)));
        model.put("msgFailedLead", messageCatalog.format(tag, "notification.email.reportFailedLead"));
        model.put("msgFailedBody", messageCatalog.format(tag, "notification.email.reportFailedBody"));
        model.put("msgFailedFooter", messageCatalog.format(tag, "notification.email.reportFailedFooter"));
        model.put("msgPausedHeading",
                messageCatalog.format(tag, "notification.email.schedulePausedHeading", Map.of("name", displayName)));
        model.put("msgPausedLead", messageCatalog.format(tag, "notification.email.schedulePausedLead"));
        model.put("msgPausedBody", messageCatalog.format(tag, "notification.email.schedulePausedBody"));
        model.put("msgPausedFooter", messageCatalog.format(tag, "notification.email.schedulePausedFooter"));
        model.put("msgDownloadReport", messageCatalog.format(tag, "notification.email.downloadReport"));
        model.put("msgCopyLinkHint", messageCatalog.format(tag, "notification.email.copyLinkHint"));
        model.put("msgQueryLabel", messageCatalog.format(tag, "notification.email.queryLabel"));
        model.put("msgFormatLabel", messageCatalog.format(tag, "notification.email.formatLabel"));
        model.put("msgRowsLabel", messageCatalog.format(tag, "notification.email.rowsLabel"));
        model.put("msgSizeLabel", messageCatalog.format(tag, "notification.email.sizeLabel"));
        model.put("msgGeneratedAtLabel", messageCatalog.format(tag, "notification.email.generatedAtLabel"));
        model.put("msgExpiresAtLabel", messageCatalog.format(tag, "notification.email.expiresAtLabel"));
        model.put("msgTimeLabel", messageCatalog.format(tag, "notification.email.timeLabel"));
        model.put("msgErrorCodeLabel", messageCatalog.format(tag, "notification.email.errorCodeLabel"));
        model.put("msgDetailsLabel", messageCatalog.format(tag, "notification.email.detailsLabel"));
        model.put("msgPauseReasonLabel", messageCatalog.format(tag, "notification.email.pauseReasonLabel"));
        model.put("msgPausedAtLabel", messageCatalog.format(tag, "notification.email.pausedAtLabel"));
        return model;
    }

    private String buildSubject(ScheduleNotificationEvent event, LocaleDefinition locale) {
        String safeName = sanitizeHeaderText(event.scheduleName());
        if (safeName.isEmpty()) {
            safeName = event.scheduleId();
        }
        String fmt = event.format() == null ? "REPORT" : event.format().id().toUpperCase(Locale.ROOT);
        String raw = switch (event.eventType()) {
            case REPORT_READY -> messageCatalog.format(locale.tag(), "notification.email.reportReadySubject",
                    Map.of("prefix", subjectPrefix, "name", safeName, "format", fmt));
            case REPORT_FAILED -> messageCatalog.format(locale.tag(), "notification.email.reportFailedSubject",
                    Map.of("prefix", subjectPrefix, "name", safeName));
            case SCHEDULE_PAUSED -> messageCatalog.format(locale.tag(), "notification.email.schedulePausedSubject",
                    Map.of("prefix", subjectPrefix, "name", safeName));
        };
        // Always sanitize AFTER ICU interpolation to neutralize CR/LF in external overrides.
        return sanitizeHeaderText(raw);
    }

    private static String validateReportId(NotificationEventType eventType, String reportId) {
        if (reportId == null || reportId.isBlank()) {
            if (eventType == NotificationEventType.REPORT_READY) {
                throw new IllegalArgumentException("REPORT_READY notification requires a reportId");
            }
            return "";
        }
        if (!REPORT_ID_PATTERN.matcher(reportId).matches()) {
            throw new IllegalArgumentException("Invalid reportId format for notification link");
        }
        return reportId;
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

    private static String formatInstant(Instant instant, ZoneId zone, Locale formatLocale) {
        return DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", formatLocale).format(instant.atZone(zone));
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KiB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MiB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%.1f GiB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private static String safeString(String value) {
        return value == null ? "" : value;
    }

    public static String sanitizeHeaderText(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\r' || c == '\n') {
                sb.append(' ');
            } else if (!Character.isISOControl(c)) {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }
}
