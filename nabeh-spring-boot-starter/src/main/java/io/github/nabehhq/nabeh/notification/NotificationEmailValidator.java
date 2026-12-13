package io.github.nabehhq.nabeh.notification;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.springframework.util.ClassUtils;

import io.github.nabehhq.nabeh.api.NabehException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

/**
 * Shared validation for email headers and RFC 5322 recipient/sender addresses across save-time, startup config, and
 * SMTP send paths.
 */
public final class NotificationEmailValidator {

    public static final int MAX_EMAIL_LENGTH = 320;
    public static final int MAX_LOCAL_PART_LENGTH = 64;

    private static final Pattern LOCAL_PART_PATTERN = Pattern
            .compile("^[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*$");
    private static final Pattern DOMAIN_PATTERN = Pattern.compile(
            "^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+$");
    private static final boolean JAKARTA_MAIL_PRESENT = ClassUtils.isPresent("jakarta.mail.internet.InternetAddress",
            NotificationEmailValidator.class.getClassLoader());

    private NotificationEmailValidator() {
    }

    public static boolean containsControlOrLineBreak(@Nullable String value) {
        if (value == null) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\r' || c == '\n' || Character.isISOControl(c)) {
                return true;
            }
        }
        return false;
    }

    public static boolean containsWhitespaceOrControl(@Nullable String value) {
        if (value == null) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                return true;
            }
        }
        return false;
    }

    public static String validateSyntax(@Nullable String raw) {
        if (raw == null || raw.isBlank() || containsControlOrLineBreak(raw)) {
            throw new IllegalArgumentException("Email address is invalid");
        }
        String trimmed = raw.trim();
        if (trimmed.length() > MAX_EMAIL_LENGTH) {
            throw new IllegalArgumentException("Email address exceeds maximum length");
        }
        int at = trimmed.indexOf('@');
        if (at <= 0 || at != trimmed.lastIndexOf('@') || at >= trimmed.length() - 1) {
            throw new IllegalArgumentException("Email address must contain a single @");
        }
        String localPart = trimmed.substring(0, at);
        String domain = trimmed.substring(at + 1);
        if (localPart.length() > MAX_LOCAL_PART_LENGTH || !LOCAL_PART_PATTERN.matcher(localPart).matches()
                || !DOMAIN_PATTERN.matcher(domain).matches()) {
            throw new IllegalArgumentException("Email address syntax is invalid");
        }
        if (JAKARTA_MAIL_PRESENT) {
            JakartaMailAddressCheck.validate(trimmed);
        }
        return trimmed;
    }

    public static boolean isValidSyntax(@Nullable String raw) {
        try {
            validateSyntax(raw);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static String validateSyntaxAndDomain(@Nullable String raw, @Nullable List<String> allowedDomains) {
        String trimmed;
        try {
            trimmed = validateSyntax(raw);
        } catch (IllegalArgumentException e) {
            throw new NabehException("INVALID_NOTIFICATION_EMAIL", "Notification email address is invalid");
        }
        if (allowedDomains != null && !allowedDomains.isEmpty()) {
            int at = trimmed.lastIndexOf('@');
            String domain = trimmed.substring(at + 1).toLowerCase(Locale.ROOT);
            if (!allowedDomains.contains(domain)) {
                throw new NabehException("INVALID_NOTIFICATION_EMAIL",
                        "Notification email domain is not in the allowed domains list");
            }
        }
        return trimmed;
    }

    private static final class JakartaMailAddressCheck {

        private static void validate(String address) {
            try {
                InternetAddress[] parsed = InternetAddress.parse(address, true);
                if (parsed.length != 1) {
                    throw new IllegalArgumentException("Expected a single email address");
                }
                parsed[0].validate();
                if (!address.equals(parsed[0].getAddress())) {
                    throw new IllegalArgumentException("Email address must not include a display name or comments");
                }
            } catch (AddressException e) {
                throw new IllegalArgumentException("Email address failed RFC validation", e);
            }
        }
    }
}
