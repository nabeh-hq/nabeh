package io.github.nabehhq.nabeh.notification;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.notification.NotificationEmailRenderer.RenderedEmail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationEmailRendererTest {

    private static final Instant OCCURRED = Instant.parse("2026-12-10T06:02:14Z");
    private static final Instant EXPIRES = Instant.parse("2026-12-17T06:02:14Z");

    private final NotificationEmailRenderer renderer = new NotificationEmailRenderer("https://nabeh.company.com/nabeh",
            "[Nabeh]");

    @Test
    void rendersReadyFailedAndPausedHtmlAndPlainTextWithEscapingAndRtlSupport() {
        ScheduleNotificationEvent ready = new ScheduleNotificationEvent("sched-ready:rep-7f8a",
                NotificationEventType.REPORT_READY, "tenant-1", "alice", "sch-1", "sq-1",
                "<script>alert(1)</script> & تقرير المبيعات", "Sales \"Q4\" <Report>", "rep-7f8a", ReportFormat.XLSX,
                142_810L, 19_293_798L, "Africa/Cairo", OCCURRED, EXPIRES, null, null, null, "en");

        RenderedEmail readyMail = renderer.render(ready);
        assertThat(readyMail.subject()).startsWith("[Nabeh] Report ready: ").contains("(XLSX)");
        assertThat(readyMail.htmlBody()).contains("href=\"https://nabeh.company.com/nabeh/?download=rep-7f8a\"")
                .contains("href=\"https://nabeh.company.com/nabeh/\"").contains("dir=\"auto\"")
                .contains("&lt;script&gt;alert(1)&lt;/script&gt; &amp; تقرير المبيعات")
                .contains("Sales &quot;Q4&quot; &lt;Report&gt;").doesNotContain("<script>");
        assertThat(readyMail.textBody()).contains("https://nabeh.company.com/nabeh/?download=rep-7f8a")
                .contains("<script>alert(1)</script> & تقرير المبيعات").doesNotContain("&lt;").doesNotContain("<html");

        ScheduleNotificationEvent failed = new ScheduleNotificationEvent("sched-failed:rep-9b",
                NotificationEventType.REPORT_FAILED, "tenant-1", "alice", "sch-1", "sq-1", "Daily Export", "Orders SQL",
                "rep-9b", ReportFormat.CSV, null, null, "UTC", OCCURRED, null, "QUERY_FAILED",
                "Execution <timed out> & aborted", null, "en");
        RenderedEmail failedMail = renderer.render(failed);
        assertThat(failedMail.subject()).isEqualTo("[Nabeh] Scheduled report failed: Daily Export");
        assertThat(failedMail.htmlBody()).contains("QUERY_FAILED").contains("Execution &lt;timed out&gt; &amp; aborted")
                .contains("https://nabeh.company.com/nabeh/");
        assertThat(failedMail.textBody()).contains("QUERY_FAILED").contains("Execution <timed out> & aborted")
                .doesNotContain("<table");

        ScheduleNotificationEvent paused = new ScheduleNotificationEvent("sched-paused:sch-1:CONSECUTIVE_FAILURES:sr-1",
                NotificationEventType.SCHEDULE_PAUSED, "tenant-1", "alice", "sch-1", "sq-1", "Daily Export",
                "Orders SQL", null, ReportFormat.CSV, null, null, "UTC", OCCURRED, null, "SQL_SCHEMA_MISMATCH",
                "Column missing", "CONSECUTIVE_FAILURES", "en");
        RenderedEmail pausedMail = renderer.render(paused);
        assertThat(pausedMail.subject()).isEqualTo("[Nabeh] Schedule paused: Daily Export");
        assertThat(pausedMail.htmlBody()).contains("CONSECUTIVE_FAILURES").contains("SQL_SCHEMA_MISMATCH")
                .contains("Column missing");
        assertThat(pausedMail.textBody()).contains("CONSECUTIVE_FAILURES").contains("SQL_SCHEMA_MISMATCH");
    }

    @Test
    void sanitizesControlCharsInSubjectAndValidatesReportId() {
        ScheduleNotificationEvent crlfName = new ScheduleNotificationEvent("sched-failed:rep-1",
                NotificationEventType.REPORT_FAILED, "", "alice", "sch-1", "sq-1", "Name\r\nBcc: evil@attacker.com",
                null, "rep-1", ReportFormat.CSV, null, null, "UTC", OCCURRED, null, "QUERY_FAILED", "Failed", null,
                "en");
        RenderedEmail mail = renderer.render(crlfName);
        assertThat(mail.subject()).doesNotContain("\r").doesNotContain("\n");

        ScheduleNotificationEvent badId = new ScheduleNotificationEvent("sched-ready:bad",
                NotificationEventType.REPORT_READY, "", "alice", "sch-1", "sq-1", "Name", null,
                "rep-1\" onclick=\"evil()", ReportFormat.CSV, 1L, 10L, "UTC", OCCURRED, EXPIRES, null, null, null,
                "en");
        assertThatThrownBy(() -> renderer.render(badId)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rendersArabicRtlEmailWithLatinDigits() {
        ScheduleNotificationEvent readyAr = new ScheduleNotificationEvent("sched-ready:rep-ar",
                NotificationEventType.REPORT_READY, "tenant-1", "alice", "sch-ar", "sq-1", "تقرير المبيعات", null,
                "rep-ar", ReportFormat.CSV, 11L, 2048L, "Africa/Cairo", OCCURRED, EXPIRES, null, null, null, "ar");
        RenderedEmail mail = renderer.render(readyAr);
        assertThat(mail.subject()).contains("التقرير جاهز").contains("(CSV)");
        assertThat(mail.htmlBody()).contains("lang=\"ar\"").contains("dir=\"rtl\"").contains("align=\"left\"")
                .contains(">11<").doesNotContain("١١");
    }
}
