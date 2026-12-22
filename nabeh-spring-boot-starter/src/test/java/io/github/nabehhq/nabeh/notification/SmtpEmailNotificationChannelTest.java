package io.github.nabehhq.nabeh.notification;

import java.time.Instant;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.notification.NotificationChannel.DeliveryResult;
import io.github.nabehhq.nabeh.notification.NotificationChannel.Status;
import io.github.nabehhq.nabeh.properties.Notification;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SmtpEmailNotificationChannelTest {

    private static final Instant NOW = Instant.parse("2026-12-10T06:02:14Z");

    private static ScheduleNotificationEvent readyEvent() {
        return new ScheduleNotificationEvent("sched-ready:rep-1", NotificationEventType.REPORT_READY, "tenant-1",
                "alice", "sch-1", "sq-1", "تقرير المبيعات", "Sales Query", "rep-1", ReportFormat.CSV, 100L, 2048L,
                "UTC", NOW, NOW.plusSeconds(86400), null, null, null, "en");
    }

    private static Notification.Email emailProps() {
        Notification.Email email = new Notification.Email();
        email.setEnabled(true);
        email.setFrom("noreply@company.com");
        email.setFromName("Nabeh Reports");
        email.setReplyTo("support@company.com");
        email.setSubjectPrefix("[Nabeh]");
        return email;
    }

    @Test
    void constructsMultipartAlternativeMimeMessageWithAutoSubmittedHeader() throws Exception {
        JavaMailSender sender = mock(JavaMailSender.class);
        MimeMessage mimeMessage = new MimeMessage(Session.getInstance(new Properties()));
        when(sender.createMimeMessage()).thenReturn(mimeMessage);

        NotificationEmailRenderer renderer = new NotificationEmailRenderer("https://nabeh.company.com/nabeh",
                "[Nabeh]");
        SmtpEmailNotificationChannel channel = new SmtpEmailNotificationChannel(sender, renderer, emailProps());

        DeliveryResult result = channel.send("alice@company.com", readyEvent());
        assertThat(result.status()).isEqualTo(Status.SENT);
        verify(sender).send(mimeMessage);

        assertThat(mimeMessage.getHeader("Auto-Submitted", null)).isEqualTo("auto-generated");
        assertThat(mimeMessage.getSubject()).contains("[Nabeh] Report ready:").contains("تقرير المبيعات")
                .contains("(CSV)");
        assertThat(mimeMessage.getFrom()[0].toString()).contains("noreply@company.com");
        assertThat(mimeMessage.getReplyTo()[0].toString()).contains("support@company.com");

        assertThat(mimeMessage.getContent()).isInstanceOf(MimeMultipart.class);
        MimeMultipart multipart = (MimeMultipart) mimeMessage.getContent();
        assertThat(multipart.getContentType()).startsWith("multipart/alternative");
        assertThat(multipart.getCount()).isEqualTo(2);
        assertThat(multipart.getBodyPart(0).getContentType()).contains("text/plain");
        assertThat(multipart.getBodyPart(1).getContentType()).contains("text/html");
    }

    @Test
    void rejectsCrlfOrMalformedRecipientAsPermanentFailure() {
        JavaMailSender sender = mock(JavaMailSender.class);
        NotificationEmailRenderer renderer = new NotificationEmailRenderer("https://nabeh.company.com/nabeh",
                "[Nabeh]");
        SmtpEmailNotificationChannel channel = new SmtpEmailNotificationChannel(sender, renderer, emailProps());

        DeliveryResult crlf = channel.send("alice@company.com\r\nBcc: evil@attacker.com", readyEvent());
        assertThat(crlf.status()).isEqualTo(Status.PERMANENT_FAILURE);
        assertThat(crlf.errorCode()).isEqualTo("INVALID_ADDRESS");

        DeliveryResult invalid = channel.send("not-an-email", readyEvent());
        assertThat(invalid.status()).isEqualTo(Status.PERMANENT_FAILURE);
    }

    @Test
    void classifiesSmtp552AsRetryableAnd550AsPermanent() {
        JavaMailSender sender = mock(JavaMailSender.class);
        MimeMessage mimeMessage = new MimeMessage(Session.getInstance(new Properties()));
        when(sender.createMimeMessage()).thenReturn(mimeMessage);
        NotificationEmailRenderer renderer = new NotificationEmailRenderer("https://nabeh.company.com/nabeh",
                "[Nabeh]");
        SmtpEmailNotificationChannel channel = new SmtpEmailNotificationChannel(sender, renderer, emailProps());

        doThrow(new MailSendException("failed", null, Map.of("msg", new StubSmtpException(552)))).when(sender)
                .send(any(MimeMessage.class));
        DeliveryResult quota = channel.send("alice@company.com", readyEvent());
        assertThat(quota.status()).isEqualTo(Status.RETRYABLE_FAILURE);
        assertThat(quota.errorCode()).isEqualTo("SMTP_552");

        doThrow(new MailSendException("failed", null, Map.of("msg", new StubSmtpException(550)))).when(sender)
                .send(any(MimeMessage.class));
        DeliveryResult rejected = channel.send("alice@company.com", readyEvent());
        assertThat(rejected.status()).isEqualTo(Status.PERMANENT_FAILURE);
        assertThat(rejected.errorCode()).isEqualTo("SMTP_550");

        doThrow(new MailSendException("connect timeout")).when(sender).send(any(MimeMessage.class));
        DeliveryResult network = channel.send("alice@company.com", readyEvent());
        assertThat(network.status()).isEqualTo(Status.RETRYABLE_FAILURE);
    }

    private static final class StubSmtpException extends MessagingException {
        private final int returnCode;

        StubSmtpException(int returnCode) {
            super("SMTP " + returnCode);
            this.returnCode = returnCode;
        }

        @SuppressWarnings("unused")
        public int getReturnCode() {
            return returnCode;
        }
    }
}
