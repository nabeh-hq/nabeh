package io.github.nabehhq.nabeh.notification.autoconfigure;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import io.github.nabehhq.nabeh.i18n.CallerLocaleResolver;
import io.github.nabehhq.nabeh.i18n.MessageCatalog;
import io.github.nabehhq.nabeh.notification.CallerEmailResolver;
import io.github.nabehhq.nabeh.notification.NotificationChannel;
import io.github.nabehhq.nabeh.notification.NotificationDispatcher;
import io.github.nabehhq.nabeh.notification.NotificationEmailRenderer;
import io.github.nabehhq.nabeh.notification.NotificationEmailValidator;
import io.github.nabehhq.nabeh.notification.NotificationService;
import io.github.nabehhq.nabeh.notification.SmtpEmailNotificationChannel;
import io.github.nabehhq.nabeh.notification.repository.InMemoryNotificationDeliveryRepository;
import io.github.nabehhq.nabeh.notification.repository.InMemoryNotificationRepository;
import io.github.nabehhq.nabeh.notification.repository.JdbcNotificationDeliveryRepository;
import io.github.nabehhq.nabeh.notification.repository.JdbcNotificationRepository;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRepository;
import io.github.nabehhq.nabeh.notification.repository.NotificationRepository;
import io.github.nabehhq.nabeh.notification.web.NabehNotificationController;
import io.github.nabehhq.nabeh.notification.web.NabehNotificationControllerAdvice;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.Notification;
import io.github.nabehhq.nabeh.savedquery.autoconfigure.NabehSavedQueryAutoConfiguration;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import tools.jackson.databind.ObjectMapper;

/**
 * Auto-configuration for scheduled report notifications (In-App center, transactional outbox, and optional SMTP email
 * channel).
 */
@AutoConfiguration(after = NabehSavedQueryAutoConfiguration.class)
@ConditionalOnProperty(prefix = "nabeh.report", name = "enabled", havingValue = "true", matchIfMissing = false)
@ConditionalOnProperty(prefix = "nabeh.notification", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(NabehProperties.class)
public class NabehNotificationAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(NabehNotificationAutoConfiguration.class);

    static final String MAIL_SENDER_CLASS = "org.springframework.mail.javamail.JavaMailSenderImpl";
    static final String FREEMARKER_CONFIG_CLASS = "freemarker.template.Configuration";

    @Bean
    @ConditionalOnMissingBean(NotificationRepository.class)
    public NotificationRepository nabehNotificationRepository(NabehProperties properties,
            NabehPersistenceDataSources persistenceDataSources) {
        if (useJdbc(properties, persistenceDataSources)) {
            DataSource ds = persistenceDataSources.shared();
            if (ds == null) {
                throw new IllegalStateException(
                        "nabeh.report.metadata.store=jdbc but no writable DataSource is resolvable");
            }
            return new JdbcNotificationRepository(ds);
        }
        return new InMemoryNotificationRepository();
    }

    @Bean
    @ConditionalOnMissingBean(NotificationDeliveryRepository.class)
    public NotificationDeliveryRepository nabehNotificationDeliveryRepository(NabehProperties properties,
            NabehPersistenceDataSources persistenceDataSources) {
        if (useJdbc(properties, persistenceDataSources)) {
            DataSource ds = persistenceDataSources.shared();
            if (ds == null) {
                throw new IllegalStateException(
                        "nabeh.report.metadata.store=jdbc but no writable DataSource is resolvable");
            }
            return new JdbcNotificationDeliveryRepository(ds);
        }
        return new InMemoryNotificationDeliveryRepository();
    }

    @Bean
    @ConditionalOnMissingBean(CallerEmailResolver.class)
    public CallerEmailResolver nabehDefaultCallerEmailResolver() {
        return (request, caller) -> Optional.empty();
    }

    @Bean
    @ConditionalOnMissingBean(NotificationDispatcher.class)
    public NotificationDispatcher nabehNotificationDispatcher(NotificationDeliveryRepository deliveryRepository,
            ObjectProvider<NotificationChannel> channels, ObjectProvider<ObjectMapper> objectMapperProvider,
            ObjectProvider<MeterRegistry> meterRegistry, ObjectProvider<ObservationRegistry> observationRegistry) {
        ObjectMapper objectMapper = objectMapperProvider.getIfAvailable(ObjectMapper::new);
        return new NotificationDispatcher(deliveryRepository, channels.orderedStream().toList(), objectMapper,
                Clock.systemUTC(), meterRegistry.getIfAvailable(),
                observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP));
    }

    @Bean
    @ConditionalOnMissingBean(NotificationService.class)
    public NotificationService nabehNotificationService(NotificationRepository notificationRepository,
            NotificationDeliveryRepository deliveryRepository, CallerEmailResolver callerEmailResolver,
            NabehCallerResolver callerResolver, NabehProperties properties,
            ObjectProvider<ObjectMapper> objectMapperProvider, ObjectProvider<MeterRegistry> meterRegistry,
            ObjectProvider<NotificationChannel> channels, NotificationDispatcher dispatcher,
            MessageCatalog messageCatalog, CallerLocaleResolver callerLocaleResolver) {
        ObjectMapper objectMapper = objectMapperProvider.getIfAvailable(ObjectMapper::new);
        boolean emailActive = channels.orderedStream()
                .anyMatch(c -> NotificationChannel.EMAIL_CHANNEL_ID.equals(c.channelId()));
        return new NotificationService(notificationRepository, deliveryRepository, callerEmailResolver, callerResolver,
                properties, objectMapper, Clock.systemUTC(), meterRegistry.getIfAvailable(), emailActive, dispatcher,
                messageCatalog, callerLocaleResolver);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "nabeh.web", name = "enabled", havingValue = "true", matchIfMissing = true)
    public NabehNotificationController nabehNotificationController(NotificationService notifications) {
        return new NabehNotificationController(notifications);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "nabeh.web", name = "enabled", havingValue = "true", matchIfMissing = true)
    public NabehNotificationControllerAdvice nabehNotificationControllerAdvice() {
        return new NabehNotificationControllerAdvice();
    }

    @Bean(destroyMethod = "shutdownNow")
    public ScheduledExecutorService nabehNotifyDispatchExecutor() {
        return Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "nabeh-notify-dispatch");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Bean
    public ApplicationRunner nabehNotifyDispatchRunner(NotificationDispatcher dispatcher,
            @Qualifier("nabehNotifyDispatchExecutor") ScheduledExecutorService executor, NabehProperties properties,
            ObjectProvider<NotificationChannel> channels) {
        return args -> {
            List<NotificationChannel> activeChannels = channels.orderedStream().toList();
            if (activeChannels.isEmpty()) {
                return;
            }
            long delayMillis = properties.getNotification().getDispatchInterval().toMillis();
            executor.scheduleWithFixedDelay(() -> {
                try {
                    dispatcher.dispatchCycle(Instant.now());
                } catch (RuntimeException e) {
                    log.warn("Notification dispatch cycle failed ({}): {}", e.getClass().getSimpleName(),
                            e.getMessage());
                }
            }, delayMillis, delayMillis, TimeUnit.MILLISECONDS);
        };
    }

    @Bean(destroyMethod = "shutdownNow")
    public ScheduledExecutorService nabehNotifySweepExecutor() {
        return Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "nabeh-notify-sweep");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Bean
    public ApplicationRunner nabehNotifySweepRunner(NotificationService notificationService,
            @Qualifier("nabehNotifySweepExecutor") ScheduledExecutorService sweepExecutor) {
        return args -> sweepExecutor.scheduleAtFixedRate(() -> {
            try {
                notificationService.sweep(Instant.now());
            } catch (RuntimeException e) {
                log.warn("Notification retention sweep failed ({}): {}", e.getClass().getSimpleName(), e.getMessage());
            }
        }, 1, 1, TimeUnit.HOURS);
    }

    // ---------- Optional SMTP email channel (isolated from host spring.mail.* and MVC FreeMarker) ----------

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = { MAIL_SENDER_CLASS, FREEMARKER_CONFIG_CLASS })
    @ConditionalOnProperty(prefix = "nabeh.notification.email", name = "enabled", havingValue = "true")
    static class SmtpEmailChannelConfiguration {

        @Bean
        @ConditionalOnMissingBean(NotificationEmailRenderer.class)
        NotificationEmailRenderer nabehNotificationEmailRenderer(NabehProperties properties,
                MessageCatalog messageCatalog) {
            Notification cfg = properties.getNotification();
            String appBaseUrl = validateAndBuildAppBaseUrl(cfg, properties.getWeb().getPath());
            Notification.Email email = cfg.getEmail();
            validateEmailHeaderText("nabeh.notification.email.subject-prefix", email.getSubjectPrefix());
            return new NotificationEmailRenderer(appBaseUrl, email.getSubjectPrefix(), messageCatalog);
        }

        @Bean
        @ConditionalOnMissingBean(name = "nabehEmailNotificationChannel")
        NotificationChannel nabehEmailNotificationChannel(NabehProperties properties,
                NotificationEmailRenderer renderer) {
            Notification cfg = properties.getNotification();
            Notification.Email email = cfg.getEmail();
            validateEmailAndSmtpConfig(email);
            JavaMailSenderImpl mailSender = buildMailSender(email.getSmtp());
            return new SmtpEmailNotificationChannel(mailSender, renderer, email);
        }

        private static JavaMailSenderImpl buildMailSender(Notification.Smtp smtp) {
            JavaMailSenderImpl sender = new JavaMailSenderImpl();
            sender.setHost(smtp.getHost());
            sender.setPort(smtp.getPort());
            sender.setDefaultEncoding("UTF-8");
            if (smtp.isAuth()) {
                sender.setUsername(smtp.getUsername());
                sender.setPassword(smtp.getPassword());
            }
            Properties props = sender.getJavaMailProperties();
            props.put("mail.transport.protocol", "smtp");
            props.put("mail.smtp.auth", String.valueOf(smtp.isAuth()));
            props.put("mail.smtp.starttls.enable", String.valueOf(smtp.isStarttlsEnabled()));
            props.put("mail.smtp.starttls.required", String.valueOf(smtp.isStarttlsRequired()));
            props.put("mail.smtp.ssl.enable", String.valueOf(smtp.isSslEnabled()));
            props.put("mail.smtp.ssl.checkserveridentity", String.valueOf(smtp.isSslCheckServerIdentity()));
            props.put("mail.smtp.connectiontimeout", String.valueOf(smtp.getConnectionTimeout().toMillis()));
            props.put("mail.smtp.timeout", String.valueOf(smtp.getTimeout().toMillis()));
            props.put("mail.smtp.writetimeout", String.valueOf(smtp.getWriteTimeout().toMillis()));
            return sender;
        }

        static String validateAndBuildAppBaseUrl(Notification cfg, String rawWebPath) {
            String rawBase = cfg.getPublicBaseUrl();
            if (rawBase == null || rawBase.isBlank()
                    || NotificationEmailValidator.containsControlOrLineBreak(rawBase)) {
                throw new IllegalStateException(
                        "nabeh.notification.public-base-url must be set when nabeh.notification.email.enabled=true");
            }
            URI uri;
            try {
                uri = URI.create(rawBase.trim());
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("nabeh.notification.public-base-url is not a valid URI", e);
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!uri.isAbsolute() || (!"https".equals(scheme) && !"http".equals(scheme))) {
                throw new IllegalStateException(
                        "nabeh.notification.public-base-url must be an absolute HTTP/HTTPS URI");
            }
            if ("http".equals(scheme) && !cfg.isAllowInsecureBaseUrl()) {
                throw new IllegalStateException(
                        "nabeh.notification.public-base-url must use https unless nabeh.notification.allow-insecure-base-url=true");
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                throw new IllegalStateException("nabeh.notification.public-base-url must include a valid host");
            }
            if (uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getRawUserInfo() != null) {
                throw new IllegalStateException(
                        "nabeh.notification.public-base-url must not contain userinfo, query parameters, or fragments");
            }
            String baseStr = uri.toString();
            while (baseStr.endsWith("/")) {
                baseStr = baseStr.substring(0, baseStr.length() - 1);
            }
            String normalizedPath = uri.getPath() == null ? "" : uri.getPath();
            while (normalizedPath.endsWith("/")) {
                normalizedPath = normalizedPath.substring(0, normalizedPath.length() - 1);
            }
            String webPath = normalizeWebPath(rawWebPath);
            if (!webPath.isEmpty() && (normalizedPath.equals(webPath) || normalizedPath.endsWith(webPath))) {
                throw new IllegalStateException(
                        "nabeh.notification.public-base-url must not end with nabeh.web.path (" + webPath + ")");
            }
            return baseStr + webPath;
        }

        static void validateEmailAndSmtpConfig(Notification.Email email) {
            validateRfcAddress("nabeh.notification.email.from", email.getFrom(), true);
            validateEmailHeaderText("nabeh.notification.email.from-name", email.getFromName());
            validateEmailHeaderText("nabeh.notification.email.reply-to", email.getReplyTo());
            if (!email.getReplyTo().isBlank()) {
                validateRfcAddress("nabeh.notification.email.reply-to", email.getReplyTo(), false);
            }
            validateEmailHeaderText("nabeh.notification.email.subject-prefix", email.getSubjectPrefix());

            Notification.Smtp smtp = email.getSmtp();
            if (smtp.getHost() == null || smtp.getHost().isBlank()
                    || NotificationEmailValidator.containsWhitespaceOrControl(smtp.getHost())) {
                throw new IllegalStateException(
                        "nabeh.notification.email.smtp.host must be non-blank without whitespace or control characters");
            }
            if (smtp.getPort() < 1 || smtp.getPort() > 65535) {
                throw new IllegalStateException("nabeh.notification.email.smtp.port must be between 1 and 65535");
            }
            validateTimeoutRange("connection-timeout", smtp.getConnectionTimeout());
            validateTimeoutRange("timeout", smtp.getTimeout());
            validateTimeoutRange("write-timeout", smtp.getWriteTimeout());
            if (smtp.isAuth()) {
                if (smtp.getUsername() == null || smtp.getUsername().isBlank()
                        || NotificationEmailValidator.containsControlOrLineBreak(smtp.getUsername())) {
                    throw new IllegalStateException(
                            "nabeh.notification.email.smtp.username must be set when nabeh.notification.email.smtp.auth=true");
                }
            }
        }

        private static void validateRfcAddress(String key, String value, boolean required) {
            if (value == null || value.isBlank()) {
                if (required) {
                    throw new IllegalStateException(key + " must be set when nabeh.notification.email.enabled=true");
                }
                return;
            }
            if (NotificationEmailValidator.containsControlOrLineBreak(value)) {
                throw new IllegalStateException(key + " must not contain CR/LF or control characters");
            }
            try {
                NotificationEmailValidator.validateSyntax(value);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException(key + " is not a valid email address: " + e.getMessage(), e);
            }
        }

        private static void validateEmailHeaderText(String key, @Nullable String value) {
            if (value != null && NotificationEmailValidator.containsControlOrLineBreak(value)) {
                throw new IllegalStateException(key + " must not contain CR/LF or control characters");
            }
        }

        private static void validateTimeoutRange(String key, Duration value) {
            if (value == null || value.compareTo(Duration.ofSeconds(1)) < 0
                    || value.compareTo(Duration.ofSeconds(60)) > 0) {
                throw new IllegalStateException("nabeh.notification.email.smtp." + key + " must be between 1s and 60s");
            }
        }

        private static String normalizeWebPath(@Nullable String webPath) {
            if (webPath == null || webPath.isBlank() || "/".equals(webPath.trim())) {
                return "";
            }
            String normalized = webPath.trim();
            if (!normalized.startsWith("/")) {
                normalized = "/" + normalized;
            }
            while (normalized.endsWith("/")) {
                normalized = normalized.substring(0, normalized.length() - 1);
            }
            return normalized;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingClass(MAIL_SENDER_CLASS)
    @ConditionalOnProperty(prefix = "nabeh.notification.email", name = "enabled", havingValue = "true")
    static class MissingMailSenderConfiguration {

        @Bean
        NotificationChannel nabehMissingMailSender() {
            throw new IllegalStateException("nabeh.notification.email.enabled=true requires "
                    + "org.springframework.boot:spring-boot-starter-mail on the runtime classpath");
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = MAIL_SENDER_CLASS)
    @ConditionalOnMissingClass(FREEMARKER_CONFIG_CLASS)
    @ConditionalOnProperty(prefix = "nabeh.notification.email", name = "enabled", havingValue = "true")
    static class MissingFreeMarkerConfiguration {

        @Bean
        NotificationChannel nabehMissingFreeMarker() {
            throw new IllegalStateException("nabeh.notification.email.enabled=true requires "
                    + "org.freemarker:freemarker on the runtime classpath");
        }
    }

    private static boolean useJdbc(NabehProperties properties, NabehPersistenceDataSources persistenceDataSources) {
        String store = properties.getReport().getMetadata().getStore();
        if ("auto".equals(store)) {
            return persistenceDataSources.shared() != null;
        }
        return "jdbc".equals(store);
    }
}
