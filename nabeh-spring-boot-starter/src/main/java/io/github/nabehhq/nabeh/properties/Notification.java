package io.github.nabehhq.nabeh.properties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Configuration for scheduled report notifications ({@code nabeh.notification.*}).
 */
public class Notification {

    private boolean enabled = true;
    private String publicBaseUrl = "";
    private boolean allowInsecureBaseUrl = false;
    private Duration dispatchInterval = Duration.ofSeconds(10);
    private Duration outboxRetention = Duration.ofDays(14);
    private final InApp inApp = new InApp();
    private final Email email = new Email();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getPublicBaseUrl() {
        return publicBaseUrl;
    }

    public void setPublicBaseUrl(String publicBaseUrl) {
        this.publicBaseUrl = publicBaseUrl == null ? "" : publicBaseUrl.trim();
    }

    public boolean isAllowInsecureBaseUrl() {
        return allowInsecureBaseUrl;
    }

    public void setAllowInsecureBaseUrl(boolean allowInsecureBaseUrl) {
        this.allowInsecureBaseUrl = allowInsecureBaseUrl;
    }

    public Duration getDispatchInterval() {
        return dispatchInterval;
    }

    public void setDispatchInterval(Duration dispatchInterval) {
        if (dispatchInterval == null || dispatchInterval.compareTo(Duration.ofSeconds(2)) < 0
                || dispatchInterval.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalArgumentException("nabeh.notification.dispatch-interval must be between 2s and 5m");
        }
        this.dispatchInterval = dispatchInterval;
    }

    public Duration getOutboxRetention() {
        return outboxRetention;
    }

    public void setOutboxRetention(Duration outboxRetention) {
        if (outboxRetention == null || outboxRetention.toDays() < 1 || outboxRetention.toDays() > 90) {
            throw new IllegalArgumentException("nabeh.notification.outbox-retention must be between 1d and 90d");
        }
        this.outboxRetention = outboxRetention;
    }

    public InApp getInApp() {
        return inApp;
    }

    public Email getEmail() {
        return email;
    }

    /**
     * {@code nabeh.notification.in-app.*}.
     */
    public static class InApp {
        private boolean enabled = true;
        private Duration retention = Duration.ofDays(30);
        private int maxPerActor = 200;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getRetention() {
            return retention;
        }

        public void setRetention(Duration retention) {
            if (retention == null || retention.toDays() < 1 || retention.toDays() > 365) {
                throw new IllegalArgumentException("nabeh.notification.in-app.retention must be between 1d and 365d");
            }
            this.retention = retention;
        }

        public int getMaxPerActor() {
            return maxPerActor;
        }

        public void setMaxPerActor(int maxPerActor) {
            if (maxPerActor < 20 || maxPerActor > 2000) {
                throw new IllegalArgumentException(
                        "nabeh.notification.in-app.max-per-actor must be between 20 and 2000");
            }
            this.maxPerActor = maxPerActor;
        }
    }

    /**
     * {@code nabeh.notification.email.*}.
     */
    public static class Email {
        private boolean enabled = false;
        private String from = "";
        private String fromName = "Nabeh Reports";
        private String replyTo = "";
        private String subjectPrefix = "[Nabeh]";
        private boolean allowCustomRecipient = false;
        private List<String> allowedDomains = new ArrayList<>();
        private int maxFailureEmailsPerSchedulePerDay = 3;
        private final Smtp smtp = new Smtp();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getFrom() {
            return from;
        }

        public void setFrom(String from) {
            this.from = from == null ? "" : from.trim();
        }

        public String getFromName() {
            return fromName;
        }

        public void setFromName(String fromName) {
            this.fromName = fromName == null ? "Nabeh Reports" : fromName.trim();
        }

        public String getReplyTo() {
            return replyTo;
        }

        public void setReplyTo(String replyTo) {
            this.replyTo = replyTo == null ? "" : replyTo.trim();
        }

        public String getSubjectPrefix() {
            return subjectPrefix;
        }

        public void setSubjectPrefix(String subjectPrefix) {
            this.subjectPrefix = subjectPrefix == null ? "[Nabeh]" : subjectPrefix.trim();
        }

        public boolean isAllowCustomRecipient() {
            return allowCustomRecipient;
        }

        public void setAllowCustomRecipient(boolean allowCustomRecipient) {
            this.allowCustomRecipient = allowCustomRecipient;
        }

        public List<String> getAllowedDomains() {
            return allowedDomains;
        }

        public void setAllowedDomains(List<String> allowedDomains) {
            if (allowedDomains == null) {
                this.allowedDomains = new ArrayList<>();
                return;
            }
            List<String> normalized = new ArrayList<>(allowedDomains.size());
            for (String domain : allowedDomains) {
                if (domain != null && !domain.isBlank()) {
                    normalized.add(domain.trim().toLowerCase(Locale.ROOT));
                }
            }
            this.allowedDomains = normalized;
        }

        public int getMaxFailureEmailsPerSchedulePerDay() {
            return maxFailureEmailsPerSchedulePerDay;
        }

        public void setMaxFailureEmailsPerSchedulePerDay(int maxFailureEmailsPerSchedulePerDay) {
            if (maxFailureEmailsPerSchedulePerDay < 1 || maxFailureEmailsPerSchedulePerDay > 50) {
                throw new IllegalArgumentException(
                        "nabeh.notification.email.max-failure-emails-per-schedule-per-day must be between 1 and 50");
            }
            this.maxFailureEmailsPerSchedulePerDay = maxFailureEmailsPerSchedulePerDay;
        }

        public Smtp getSmtp() {
            return smtp;
        }
    }

    /**
     * {@code nabeh.notification.email.smtp.*}.
     */
    public static class Smtp {
        private String host = "";
        private int port = 587;
        private String username = "";
        private String password = "";
        private boolean auth = true;
        private boolean starttlsEnabled = true;
        private boolean starttlsRequired = true;
        private boolean sslEnabled = false;
        private boolean sslCheckServerIdentity = true;
        private Duration connectionTimeout = Duration.ofSeconds(5);
        private Duration timeout = Duration.ofSeconds(10);
        private Duration writeTimeout = Duration.ofSeconds(10);

        public String getHost() {
            return host;
        }

        public void setHost(String host) {
            this.host = host == null ? "" : host.trim();
        }

        public int getPort() {
            return port;
        }

        public void setPort(int port) {
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("nabeh.notification.email.smtp.port must be between 1 and 65535");
            }
            this.port = port;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username == null ? "" : username.trim();
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password == null ? "" : password;
        }

        public boolean isAuth() {
            return auth;
        }

        public void setAuth(boolean auth) {
            this.auth = auth;
        }

        public boolean isStarttlsEnabled() {
            return starttlsEnabled;
        }

        public void setStarttlsEnabled(boolean starttlsEnabled) {
            this.starttlsEnabled = starttlsEnabled;
        }

        public boolean isStarttlsRequired() {
            return starttlsRequired;
        }

        public void setStarttlsRequired(boolean starttlsRequired) {
            this.starttlsRequired = starttlsRequired;
        }

        public boolean isSslEnabled() {
            return sslEnabled;
        }

        public void setSslEnabled(boolean sslEnabled) {
            this.sslEnabled = sslEnabled;
        }

        public boolean isSslCheckServerIdentity() {
            return sslCheckServerIdentity;
        }

        public void setSslCheckServerIdentity(boolean sslCheckServerIdentity) {
            this.sslCheckServerIdentity = sslCheckServerIdentity;
        }

        public Duration getConnectionTimeout() {
            return connectionTimeout;
        }

        public void setConnectionTimeout(Duration connectionTimeout) {
            validateTimeout("connection-timeout", connectionTimeout);
            this.connectionTimeout = connectionTimeout;
        }

        public Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(Duration timeout) {
            validateTimeout("timeout", timeout);
            this.timeout = timeout;
        }

        public Duration getWriteTimeout() {
            return writeTimeout;
        }

        public void setWriteTimeout(Duration writeTimeout) {
            validateTimeout("write-timeout", writeTimeout);
            this.writeTimeout = writeTimeout;
        }

        private static void validateTimeout(String key, Duration value) {
            if (value == null || value.compareTo(Duration.ofSeconds(1)) < 0
                    || value.compareTo(Duration.ofSeconds(60)) > 0) {
                throw new IllegalArgumentException(
                        "nabeh.notification.email.smtp." + key + " must be between 1s and 60s");
            }
        }
    }
}
