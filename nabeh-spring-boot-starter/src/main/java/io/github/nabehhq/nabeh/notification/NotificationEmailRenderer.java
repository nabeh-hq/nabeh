package io.github.nabehhq.nabeh.notification;

import java.io.IOException;
import java.io.StringWriter;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import freemarker.core.TemplateClassResolver;
import freemarker.template.Configuration;
import freemarker.template.Template;
import freemarker.template.TemplateException;
import freemarker.template.TemplateExceptionHandler;

/**
 * Renders multipart email subjects, HTML bodies ({@code .ftlh}), and plain-text bodies ({@code .txt.ftl}) using a
 * private, hardened FreeMarker {@link Configuration} (D9).
 */
public class NotificationEmailRenderer {

    private static final Pattern REPORT_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.US);

    private final Configuration configuration;
    private final String appBaseUrl;
    private final String subjectPrefix;

    public NotificationEmailRenderer(String appBaseUrl, String subjectPrefix) {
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
        Map<String, Object> model = buildModel(event, reportId);

        String baseName = switch (event.eventType()) {
            case REPORT_READY -> "report-ready";
            case REPORT_FAILED -> "report-failed";
            case SCHEDULE_PAUSED -> "schedule-paused";
        };
        String html = process(baseName + ".ftlh", model);
        String text = process(baseName + ".txt.ftl", model);
        String subject = buildSubject(event);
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

    private Map<String, Object> buildModel(ScheduleNotificationEvent event, String safeReportId) {
        ZoneId zone = safeZone(event.timezone());
        String scheduleName = safeString(event.scheduleName());
        String savedQueryName = safeString(event.savedQueryName());
        String formatLabel = event.format() == null ? "" : event.format().id().toUpperCase(Locale.ROOT);
        String rowCountFormatted = event.rowCount() == null ? ""
                : NumberFormat.getIntegerInstance(Locale.US).format(event.rowCount());
        String byteSizeFormatted = event.byteSize() == null ? "" : formatBytes(event.byteSize());
        String generatedAtDisplay = formatInstant(event.occurredAt(), zone);
        String expiresAtDisplay = event.expiresAt() == null ? "" : formatInstant(event.expiresAt(), zone);
        String errorCode = safeString(event.errorCode());
        String safeErrorMessage = safeString(event.safeErrorMessage());
        String pausedReason = safeString(event.pausedReason());

        return Map.ofEntries(Map.entry("scheduleName", scheduleName), Map.entry("savedQueryName", savedQueryName),
                Map.entry("formatLabel", formatLabel), Map.entry("rowCountFormatted", rowCountFormatted),
                Map.entry("byteSizeFormatted", byteSizeFormatted), Map.entry("generatedAtDisplay", generatedAtDisplay),
                Map.entry("expiresAtDisplay", expiresAtDisplay), Map.entry("timezone", zone.getId()),
                Map.entry("errorCode", errorCode), Map.entry("safeErrorMessage", safeErrorMessage),
                Map.entry("pausedReason", pausedReason), Map.entry("appBaseUrl", appBaseUrl),
                Map.entry("reportId", safeReportId));
    }

    private String buildSubject(ScheduleNotificationEvent event) {
        String safeName = sanitizeHeaderText(event.scheduleName());
        if (safeName.isEmpty()) {
            safeName = event.scheduleId();
        }
        switch (event.eventType()) {
            case REPORT_READY: {
                String fmt = event.format() == null ? "REPORT" : event.format().id().toUpperCase(Locale.ROOT);
                return subjectPrefix + " Report ready: " + safeName + " (" + fmt + ")";
            }
            case REPORT_FAILED:
                return subjectPrefix + " Scheduled report failed: " + safeName;
            case SCHEDULE_PAUSED:
                return subjectPrefix + " Schedule paused: " + safeName;
        }
        throw new IllegalStateException("Unhandled event type: " + event.eventType());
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

    private static String formatInstant(Instant instant, ZoneId zone) {
        return DISPLAY_TIME.format(instant.atZone(zone));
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
