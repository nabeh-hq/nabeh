package io.github.nabehhq.nabeh.server;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

import javax.sql.DataSource;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.SavedQuery;
import io.github.nabehhq.nabeh.notification.NotificationDispatcher;
import io.github.nabehhq.nabeh.notification.NotificationEmailRenderer;
import io.github.nabehhq.nabeh.notification.NotificationEventType;
import io.github.nabehhq.nabeh.notification.NotificationService;
import io.github.nabehhq.nabeh.notification.ScheduleNotificationEvent;
import io.github.nabehhq.nabeh.notification.SmtpEmailNotificationChannel;
import io.github.nabehhq.nabeh.notification.repository.InMemoryNotificationDeliveryRepository;
import io.github.nabehhq.nabeh.notification.repository.InMemoryNotificationRepository;
import io.github.nabehhq.nabeh.notification.repository.JdbcNotificationDeliveryRepository;
import io.github.nabehhq.nabeh.notification.repository.JdbcNotificationRepository;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord.DeliveryStatus;
import io.github.nabehhq.nabeh.notification.repository.NotificationRecord;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.Notification;
import io.github.nabehhq.nabeh.savedquery.repository.JdbcSavedQueryRepository;
import io.github.nabehhq.nabeh.savedquery.repository.JdbcScheduleRepository;
import io.github.nabehhq.nabeh.savedquery.repository.SavedQueryRecord;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRows;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.integration.spring.SpringLiquibase;
import liquibase.resource.ClassLoaderResourceAccessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Container-backed integration tests for {@code 011-notifications} Liquibase migrations and JDBC persistence across
 * PostgreSQL and MySQL, plus end-to-end SMTP notification dispatch through Mailpit.
 */
class NotificationIntegrationTests {

    private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");

    @Nested
    @Testcontainers(disabledWithoutDocker = true)
    class PostgresLiquibaseAndJdbcTests {

        @Container
        static final GenericContainer<?> postgres = new GenericContainer<>("postgres:13.18-alpine")
                .withExposedPorts(5432).withEnv("POSTGRES_DB", "nabeh").withEnv("POSTGRES_USER", "nabeh")
                .withEnv("POSTGRES_PASSWORD", "nabeh").waitingFor(Wait.forListeningPort());

        @Test
        void upgradesExistingSchedulesAndExercisesNotificationJdbcRepositories() throws Exception {
            String url = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/nabeh";
            DriverManagerDataSource ds = new DriverManagerDataSource(url, "nabeh", "nabeh");
            verifyLiquibaseUpgradeAndJdbcBehaviour(ds);
        }
    }

    @Nested
    @Testcontainers(disabledWithoutDocker = true)
    class MySqlLiquibaseAndJdbcTests {

        @Container
        static final GenericContainer<?> mysql = new GenericContainer<>("mysql:8.4").withExposedPorts(3306)
                .withEnv("MYSQL_DATABASE", "nabeh").withEnv("MYSQL_USER", "nabeh").withEnv("MYSQL_PASSWORD", "nabeh")
                .withEnv("MYSQL_ROOT_PASSWORD", "root").waitingFor(Wait.forListeningPort());

        @Test
        void upgradesExistingSchedulesAndExercisesNotificationJdbcRepositories() throws Exception {
            String url = "jdbc:mysql://" + mysql.getHost() + ":" + mysql.getMappedPort(3306)
                    + "/nabeh?allowPublicKeyRetrieval=true&useSSL=false";
            DriverManagerDataSource ds = new DriverManagerDataSource(url, "nabeh", "nabeh");
            verifyLiquibaseUpgradeAndJdbcBehaviour(ds);
        }
    }

    @Nested
    @Testcontainers(disabledWithoutDocker = true)
    class MailpitEndToEndTests {

        @Container
        static final GenericContainer<?> mailpit = new GenericContainer<>("axllent/mailpit:v1.30")
                .withExposedPorts(1025, 8025).waitingFor(Wait.forHttp("/api/v1/messages").forPort(8025));

        @Test
        void dispatchesReadyFailedAndPausedEmailsAsMultipartAlternativeWithDownloadDeepLink() throws Exception {
            InMemoryNotificationRepository inbox = new InMemoryNotificationRepository();
            InMemoryNotificationDeliveryRepository deliveries = new InMemoryNotificationDeliveryRepository();

            JavaMailSenderImpl mailSender = new JavaMailSenderImpl();
            mailSender.setHost(mailpit.getHost());
            mailSender.setPort(mailpit.getMappedPort(1025));
            mailSender.setProtocol("smtp");
            Properties smtpProps = new Properties();
            smtpProps.setProperty("mail.smtp.auth", "false");
            smtpProps.setProperty("mail.smtp.starttls.enable", "false");
            smtpProps.setProperty("mail.smtp.connectiontimeout", "5000");
            smtpProps.setProperty("mail.smtp.timeout", "5000");
            mailSender.setJavaMailProperties(smtpProps);

            NabehProperties nabehProps = new NabehProperties();
            nabehProps.getNotification().setEnabled(true);
            nabehProps.getNotification().setPublicBaseUrl("http://localhost:8080");
            nabehProps.getNotification().setAllowInsecureBaseUrl(true);

            Notification.Email emailProps = nabehProps.getNotification().getEmail();
            emailProps.setEnabled(true);
            emailProps.setFrom("noreply@nabeh.local");
            emailProps.setFromName("Nabeh Reports");
            emailProps.setReplyTo("support@nabeh.local");
            emailProps.setSubjectPrefix("[Nabeh]");

            ObjectMapper mapper = new ObjectMapper();
            Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
            NotificationEmailRenderer renderer = new NotificationEmailRenderer("http://localhost:8080/nabeh",
                    "[Nabeh]");
            SmtpEmailNotificationChannel channel = new SmtpEmailNotificationChannel(mailSender, renderer, emailProps);
            NotificationDispatcher dispatcher = new NotificationDispatcher(deliveries, List.of(channel), mapper, clock,
                    new SimpleMeterRegistry(), ObservationRegistry.NOOP);
            NotificationService service = new NotificationService(inbox, deliveries,
                    (req, caller) -> Optional.of("alice@nabeh.local"), req -> new CallerScope("alice", "tenant-1"),
                    nabehProps, mapper, clock, new SimpleMeterRegistry(), true, dispatcher);

            NotificationService.ScheduleNotificationSettings settings = new NotificationService.ScheduleNotificationSettings(
                    true, "READY,FAILED,PAUSED", "alice@nabeh.local", null);

            service.onScheduleEvent(settings,
                    new ScheduleNotificationEvent("k-ready", NotificationEventType.REPORT_READY, "tenant-1", "alice",
                            "sch-1", "sq-1", "Daily Orders", "Orders", "rep-e2e-1", ReportFormat.CSV, 1234L, 51200L,
                            "UTC", NOW, NOW.plusSeconds(86400), null, null, null, null));
            service.onScheduleEvent(settings,
                    new ScheduleNotificationEvent("k-failed", NotificationEventType.REPORT_FAILED, "tenant-1", "alice",
                            "sch-1", "sq-1", "Daily Orders", "Orders", "rep-e2e-2", ReportFormat.CSV, null, null, "UTC",
                            NOW, NOW.plusSeconds(86400), "QUERY_FAILED", "Database connection reset", null, null));
            service.onScheduleEvent(settings,
                    new ScheduleNotificationEvent("k-paused", NotificationEventType.SCHEDULE_PAUSED, "tenant-1",
                            "alice", "sch-2", "sq-1", "Hourly Sync", "Orders", null, ReportFormat.XLSX, null, null,
                            "UTC", NOW, NOW.plusSeconds(86400), "QUERY_REJECTED", "Policy violation",
                            "CONSECUTIVE_FAILURES", null));

            dispatcher.dispatchCycle(NOW);

            assertThat(deliveries.countDead()).isZero();
            assertThat(deliveries.findDueCandidates(NOW.plusSeconds(60), 10)).isEmpty();
            assertThat(inbox.list("tenant-1", "alice", false, 0, 10, NOW)).hasSize(3);

            String baseUrl = "http://" + mailpit.getHost() + ":" + mailpit.getMappedPort(8025);
            HttpClient http = HttpClient.newHttpClient();
            HttpResponse<String> listRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/messages")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(listRes.statusCode()).isEqualTo(200);

            JsonNode listJson = mapper.readTree(listRes.body());
            JsonNode messages = listJson.path("messages");
            assertThat(messages).hasSize(3);

            List<String> subjects = new ArrayList<>();
            boolean foundReadyDeepLink = false;
            boolean foundFailedCode = false;
            boolean foundPausedSchedule = false;

            for (JsonNode summary : messages) {
                String id = summary.path("ID").asText();
                HttpResponse<String> detailRes = http.send(
                        HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/message/" + id)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                assertThat(detailRes.statusCode()).isEqualTo(200);
                JsonNode detail = mapper.readTree(detailRes.body());

                String subject = detail.path("Subject").asText();
                String text = detail.path("Text").asText();
                String html = detail.path("HTML").asText();
                subjects.add(subject);
                assertThat(text).isNotBlank();
                assertThat(html).isNotBlank();

                HttpResponse<String> rawRes = http.send(
                        HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/message/" + id + "/raw")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                assertThat(rawRes.statusCode()).isEqualTo(200);
                assertThat(rawRes.body()).containsIgnoringCase("multipart/alternative")
                        .containsIgnoringCase("Auto-Submitted: auto-generated");

                if (subject.contains("Report ready:")) {
                    assertThat(text).contains("http://localhost:8080/nabeh/?download=rep-e2e-1");
                    assertThat(html).contains("http://localhost:8080/nabeh/?download=rep-e2e-1");
                    foundReadyDeepLink = true;
                } else if (subject.contains("Scheduled report failed:")) {
                    assertThat(text).contains("QUERY_FAILED");
                    foundFailedCode = true;
                } else if (subject.contains("Schedule paused:")) {
                    assertThat(text).contains("Hourly Sync");
                    foundPausedSchedule = true;
                }
            }

            assertThat(subjects).hasSize(3);
            assertThat(foundReadyDeepLink).isTrue();
            assertThat(foundFailedCode).isTrue();
            assertThat(foundPausedSchedule).isTrue();
        }
    }

    private static void verifyLiquibaseUpgradeAndJdbcBehaviour(DataSource ds) throws Exception {
        awaitDatabase(ds);
        JdbcTemplate jdbc = new JdbcTemplate(ds);

        // 1. Apply only pre-011 changesets in report-jdbc context (005, 006, 007)
        try (Connection conn = ds.getConnection();
                ClassLoaderResourceAccessor accessor = new ClassLoaderResourceAccessor()) {
            Database db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(conn));
            try (Liquibase pre = new Liquibase("db/changelog/db.changelog-master.yaml", accessor, db)) {
                pre.update(3, new Contexts("report-jdbc"), new LabelExpression());
            }
        }

        // Verify nabeh_notifications does not exist yet
        assertThatThrownBy(() -> jdbc.queryForObject("SELECT COUNT(*) FROM nabeh_notifications", Integer.class))
                .isInstanceOf(Exception.class);

        // Insert existing saved query and pre-upgrade schedule row
        JdbcSavedQueryRepository savedQueries = new JdbcSavedQueryRepository(ds);
        savedQueries.save(new SavedQueryRecord(new SavedQuery("sq-legacy", "t1", "alice", "Legacy Query", "SELECT 1",
                ReportFormat.CSV, NOW, NOW, NOW, null, null, null, null, null, null, false), "hash-leg"));
        jdbc.update("""
                INSERT INTO nabeh_schedules (
                    schedule_id, saved_query_id, tenant_id, actor_id, name, format, kind, cron, run_at,
                    definition_key, timezone, enabled, next_fire_at, consecutive_failures, paused_reason,
                    last_run_at, last_report_id, last_outcome, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, "sch-legacy", "sq-legacy", "t1", "alice", "Legacy", "CSV", "RECURRING", "0 8 * * *", null, "k-leg",
                "UTC", true, Timestamp.from(NOW.plusSeconds(60)), 0, null, null, null, null, Timestamp.from(NOW),
                Timestamp.from(NOW));

        // 2. Run full master changelog (including 011-notifications) via SpringLiquibase
        SpringLiquibase liquibase = new SpringLiquibase();
        liquibase.setDataSource(ds);
        liquibase.setChangeLog("classpath:db/changelog/db.changelog-master.yaml");
        liquibase.setContexts("report-jdbc");
        liquibase.afterPropertiesSet();

        // Upgrade safety: existing schedule has email notifications disabled
        JdbcScheduleRepository scheduleRepo = new JdbcScheduleRepository(ds);
        ScheduleRows.StoredSchedule legacy = scheduleRepo.findById("sch-legacy").orElseThrow();
        assertThat(legacy.notifyEmailEnabled()).isFalse();
        assertThat(legacy.notifyEvents()).isEqualTo("READY,FAILED,PAUSED");
        assertThat(legacy.notifyEmailAddress()).isNull();

        // 3. Exercise JdbcNotificationRepository & JdbcNotificationDeliveryRepository
        JdbcNotificationRepository inbox = new JdbcNotificationRepository(ds);
        JdbcNotificationDeliveryRepository deliveries = new JdbcNotificationDeliveryRepository(ds);

        NotificationRecord first = new NotificationRecord("ntf-1", "ev-1", "t1", "alice",
                NotificationEventType.REPORT_READY, "sch-legacy", "sq-legacy", "rep-1", "Daily ready", "Generated",
                null, NOW, NOW.plusSeconds(3600));
        assertThat(inbox.insertIgnore(first)).isTrue();
        assertThat(inbox.insertIgnore(
                new NotificationRecord("ntf-1-dup", "ev-1", "t1", "alice", NotificationEventType.REPORT_READY,
                        "sch-legacy", "sq-legacy", "rep-1", "Dup", "Dup", null, NOW, NOW.plusSeconds(3600)))).isFalse();

        // Expired rows stay hidden from list/countUnread and reject markRead even before sweep deletes them
        assertThat(inbox.insertIgnore(new NotificationRecord("ntf-expired", "ev-exp", "t1", "alice",
                NotificationEventType.REPORT_READY, "sch-legacy", "sq-legacy", "rep-exp", "Expired", "Old", null,
                NOW.minusSeconds(120), NOW.minusSeconds(1)))).isTrue();
        assertThat(inbox.list("t1", "alice", false, 0, 10, NOW)).extracting(NotificationRecord::notificationId)
                .containsExactly("ntf-1");
        assertThat(inbox.countUnread("t1", "alice", NOW)).isEqualTo(1);
        assertThat(inbox.markRead("t1", "alice", "ntf-expired", NOW.plusSeconds(5))).isFalse();

        assertThat(inbox.markRead("t1", "alice", "ntf-1", NOW.plusSeconds(5))).isTrue();
        assertThat(inbox.countUnread("t1", "alice", NOW)).isZero();

        // Outbox idempotency + CAS claim + lease reclaim
        NotificationDeliveryRecord del = new NotificationDeliveryRecord("ndl-1", "ev-1", "email", "t1", "alice",
                "alice@corp.com", NotificationEventType.REPORT_READY, "sch-legacy", "rep-1", "{}",
                DeliveryStatus.PENDING, 0, 5, NOW.minusSeconds(5), null, null, null, null, NOW, NOW);
        assertThat(deliveries.insertIgnore(del)).isTrue();
        assertThat(deliveries.insertIgnore(new NotificationDeliveryRecord("ndl-1-dup", "ev-1", "email", "t1", "alice",
                "alice@corp.com", NotificationEventType.REPORT_READY, "sch-legacy", "rep-1", "{}",
                DeliveryStatus.PENDING, 0, 5, NOW.minusSeconds(5), null, null, null, null, NOW, NOW))).isFalse();

        assertThat(deliveries.findDueCandidates(NOW, 10)).hasSize(1);
        Instant leaseUntil = NOW.plusSeconds(120);
        assertThat(deliveries.claimForSending("ndl-1", NOW, leaseUntil)).isTrue();
        assertThat(deliveries.claimForSending("ndl-1", NOW.plusSeconds(10), NOW.plusSeconds(130))).isFalse();
        NotificationDeliveryRecord claimed = deliveries.findById("ndl-1").orElseThrow();
        assertThat(claimed.status()).isEqualTo(DeliveryStatus.SENDING);
        assertThat(claimed.attempts()).isEqualTo(1);

        // Lease expires -> reclaimable after leaseUntil
        Instant afterLease = leaseUntil.plusSeconds(5);
        assertThat(deliveries.findDueCandidates(afterLease, 10)).extracting(NotificationDeliveryRecord::deliveryId)
                .containsExactly("ndl-1");
        assertThat(deliveries.claimForSending("ndl-1", afterLease, afterLease.plusSeconds(120))).isTrue();
        assertThat(deliveries.findById("ndl-1").orElseThrow().attempts()).isEqualTo(2);
        assertThat(deliveries.markSent("ndl-1", afterLease.plusSeconds(1))).isTrue();

        // 4. Delete cascade: deleting parent saved query deletes schedule cleanly without FK errors,
        // cancels PENDING outbox rows, and preserves SENT outbox and inbox rows
        savedQueries.save(new SavedQueryRecord(new SavedQuery("sq-del", "t1", "alice", "Temp Query", "SELECT 1",
                ReportFormat.CSV, NOW, NOW, NOW, null, null, null, null, null, null, false), "hash-del"));
        jdbc.update("""
                INSERT INTO nabeh_schedules (
                    schedule_id, saved_query_id, tenant_id, actor_id, name, format, kind, cron, run_at,
                    definition_key, timezone, enabled, next_fire_at, consecutive_failures, paused_reason,
                    last_run_at, last_report_id, last_outcome, created_at, updated_at,
                    notify_email_enabled, notify_events, notify_email_address
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, "sch-del", "sq-del", "t1", "alice", "Temp Sch", "CSV", "RECURRING", "0 9 * * *", null, "k-del",
                "UTC", true, Timestamp.from(NOW.plusSeconds(60)), 0, null, null, null, null, Timestamp.from(NOW),
                Timestamp.from(NOW), true, "READY", null);

        deliveries.insertIgnore(new NotificationDeliveryRecord("ndl-pending", "ev-pending", "email", "t1", "alice",
                "alice@corp.com", NotificationEventType.REPORT_READY, "sch-del", "rep-p", "{}", DeliveryStatus.PENDING,
                0, 5, NOW.plusSeconds(60), null, null, null, null, NOW, NOW));
        deliveries.insertIgnore(new NotificationDeliveryRecord("ndl-sent-keep", "ev-sent", "email", "t1", "alice",
                "alice@corp.com", NotificationEventType.REPORT_READY, "sch-del", "rep-s", "{}", DeliveryStatus.SENT, 1,
                5, NOW, null, NOW, null, null, NOW, NOW));
        inbox.insertIgnore(
                new NotificationRecord("ntf-keep", "ev-inbox-keep", "t1", "alice", NotificationEventType.REPORT_READY,
                        "sch-del", "sq-del", "rep-s", "Kept", "Kept msg", null, NOW, NOW.plusSeconds(3600)));

        scheduleRepo.deleteBySavedQuery("sq-del");
        savedQueries.delete("t1", "alice", "sq-del");

        assertThat(scheduleRepo.findById("sch-del")).isEmpty();
        assertThat(deliveries.findById("ndl-pending")).isEmpty();
        assertThat(deliveries.findById("ndl-sent-keep")).isPresent();
        assertThat(inbox.list("t1", "alice", false, 0, 10, NOW)).extracting(NotificationRecord::notificationId)
                .contains("ntf-keep", "ntf-1");
    }

    private static void awaitDatabase(DataSource ds) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(45));
        SQLException last = null;
        while (Instant.now().isBefore(deadline)) {
            try (Connection c = ds.getConnection()) {
                if (c.isValid(2)) {
                    return;
                }
            } catch (SQLException e) {
                last = e;
            }
            Thread.sleep(300);
        }
        throw new IllegalStateException("Database container did not become ready in time", last);
    }
}
