package io.github.nabehhq.nabeh.notification;

import java.io.UnsupportedEncodingException;
import java.lang.reflect.Method;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;

import org.jspecify.annotations.Nullable;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

import io.github.nabehhq.nabeh.properties.Notification;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

/**
 * SMTP email delivery channel constructing clean {@code multipart/alternative} MIME messages without attachments
 * (§6.4).
 */
public class SmtpEmailNotificationChannel implements NotificationChannel {

    public static final String CHANNEL_ID = NotificationChannel.EMAIL_CHANNEL_ID;
    private static final Set<Integer> PERMANENT_SMTP_CODES = Set.of(501, 550, 551, 553, 554);

    private final JavaMailSender mailSender;
    private final NotificationEmailRenderer renderer;
    private final String from;
    private final String fromName;
    private final @Nullable String replyTo;

    public SmtpEmailNotificationChannel(JavaMailSender mailSender, NotificationEmailRenderer renderer,
            Notification.Email emailProps) {
        this.mailSender = Objects.requireNonNull(mailSender, "mailSender must not be null");
        this.renderer = Objects.requireNonNull(renderer, "renderer must not be null");
        Objects.requireNonNull(emailProps, "emailProps must not be null");
        this.from = emailProps.getFrom();
        this.fromName = emailProps.getFromName();
        this.replyTo = emailProps.getReplyTo().isBlank() ? null : emailProps.getReplyTo();
    }

    @Override
    public String channelId() {
        return CHANNEL_ID;
    }

    @Override
    public DeliveryResult send(String recipient, ScheduleNotificationEvent event) {
        InternetAddress toAddress;
        try {
            toAddress = parseSingleAddress(recipient);
        } catch (AddressException e) {
            return DeliveryResult.permanent("INVALID_ADDRESS", "Invalid recipient email address");
        }

        NotificationEmailRenderer.RenderedEmail rendered;
        try {
            rendered = renderer.render(event);
        } catch (RuntimeException e) {
            return DeliveryResult.permanent("RENDER_FAILED", "Failed to render notification email template");
        }

        try {
            MimeMessage message = buildMimeMessage(toAddress, rendered, event);
            mailSender.send(message);
            return DeliveryResult.sent();
        } catch (AddressException e) {
            return DeliveryResult.permanent("INVALID_ADDRESS", "Invalid email address header");
        } catch (MailException | MessagingException e) {
            return classifySendFailure(e);
        } catch (RuntimeException e) {
            return DeliveryResult.retryable("SMTP_SEND_FAILED", "Transient error dispatching notification email");
        }
    }

    private MimeMessage buildMimeMessage(InternetAddress toAddress, NotificationEmailRenderer.RenderedEmail rendered,
            ScheduleNotificationEvent event) throws MessagingException {
        MimeMessage message = mailSender.createMimeMessage();

        MimeMultipart alternative = new MimeMultipart("alternative");
        MimeBodyPart textPart = new MimeBodyPart();
        textPart.setText(rendered.textBody(), "UTF-8", "plain");
        alternative.addBodyPart(textPart);

        MimeBodyPart htmlPart = new MimeBodyPart();
        htmlPart.setText(rendered.htmlBody(), "UTF-8", "html");
        alternative.addBodyPart(htmlPart);

        message.setContent(alternative);
        message.setFrom(buildFromAddress());
        message.setRecipient(MimeMessage.RecipientType.TO, toAddress);
        if (replyTo != null) {
            message.setReplyTo(new InternetAddress[] { parseSingleAddress(replyTo) });
        }
        message.setSubject(rendered.subject(), "UTF-8");
        message.setSentDate(Date.from(event.occurredAt()));
        message.setHeader("Auto-Submitted", "auto-generated");
        message.saveChanges();
        return message;
    }

    private InternetAddress buildFromAddress() throws AddressException {
        if (fromName == null || fromName.isBlank()) {
            return parseSingleAddress(from);
        }
        try {
            InternetAddress address = new InternetAddress(from, fromName, "UTF-8");
            address.validate();
            return address;
        } catch (UnsupportedEncodingException e) {
            throw new AddressException("Unsupported UTF-8 encoding");
        }
    }

    private static InternetAddress parseSingleAddress(String address) throws AddressException {
        String normalized;
        try {
            normalized = NotificationEmailValidator.validateSyntax(address);
        } catch (IllegalArgumentException e) {
            throw new AddressException(e.getMessage());
        }
        InternetAddress[] parsed = InternetAddress.parse(normalized, true);
        return parsed[0];
    }

    static DeliveryResult classifySendFailure(Throwable failure) {
        IdentityHashMap<Throwable, Boolean> visited = new IdentityHashMap<>();
        FailureInspection inspection = inspectThrowable(failure, visited);
        if (inspection.addressInvalid) {
            return DeliveryResult.permanent("INVALID_ADDRESS", "Invalid recipient email address");
        }
        if (inspection.smtpReturnCode != null) {
            int code = inspection.smtpReturnCode;
            if (PERMANENT_SMTP_CODES.contains(code)) {
                return DeliveryResult.permanent("SMTP_" + code, "SMTP relay rejected recipient (" + code + ")");
            }
            return DeliveryResult.retryable("SMTP_" + code, "SMTP relay returned transient error (" + code + ")");
        }
        return DeliveryResult.retryable("SMTP_SEND_FAILED", "SMTP delivery failed transiently");
    }

    private static FailureInspection inspectThrowable(@Nullable Throwable t,
            IdentityHashMap<Throwable, Boolean> visited) {
        if (t == null || visited.put(t, Boolean.TRUE) != null) {
            return new FailureInspection(false, null);
        }
        if (t instanceof AddressException) {
            return new FailureInspection(true, null);
        }
        Integer code = extractReturnCode(t);
        if (code != null) {
            return new FailureInspection(false, code);
        }
        if (t instanceof MailSendException mse) {
            for (Exception failed : mse.getFailedMessages().values()) {
                FailureInspection nested = inspectThrowable(failed, visited);
                if (nested.addressInvalid || nested.smtpReturnCode != null) {
                    return nested;
                }
            }
            for (Throwable sub : mse.getMessageExceptions()) {
                FailureInspection nested = inspectThrowable(sub, visited);
                if (nested.addressInvalid || nested.smtpReturnCode != null) {
                    return nested;
                }
            }
        }
        if (t instanceof MessagingException me) {
            FailureInspection next = inspectThrowable(me.getNextException(), visited);
            if (next.addressInvalid || next.smtpReturnCode != null) {
                return next;
            }
        }
        return inspectThrowable(t.getCause(), visited);
    }

    private static @Nullable Integer extractReturnCode(Throwable t) {
        try {
            Method method = t.getClass().getMethod("getReturnCode");
            if (method.getReturnType() == int.class || method.getReturnType() == Integer.class) {
                Object result = method.invoke(t);
                if (result instanceof Integer code && code > 0) {
                    return code;
                }
            }
        } catch (ReflectiveOperationException ignored) {
            // Not an SMTP exception with a return code.
        }
        return null;
    }

    private record FailureInspection(boolean addressInvalid, @Nullable Integer smtpReturnCode) {
    }
}
