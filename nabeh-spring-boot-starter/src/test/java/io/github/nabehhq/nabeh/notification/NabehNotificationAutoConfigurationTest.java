package io.github.nabehhq.nabeh.notification.autoconfigure;

import java.util.concurrent.ScheduledExecutorService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.i18n.NabehI18nAutoConfiguration;
import io.github.nabehhq.nabeh.notification.CallerEmailResolver;
import io.github.nabehhq.nabeh.notification.NotificationChannel;
import io.github.nabehhq.nabeh.notification.NotificationService;
import io.github.nabehhq.nabeh.notification.SmtpEmailNotificationChannel;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;

import static org.assertj.core.api.Assertions.assertThat;

class NabehNotificationAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(
                    AutoConfigurations.of(NabehI18nAutoConfiguration.class, NabehNotificationAutoConfiguration.class))
            .withUserConfiguration(BaseBeans.class).withPropertyValues("nabeh.report.metadata.store=memory");

    @Test
    void inAppWorksWithZeroEmailConfigAndWithoutOptionalMailOrFreeMarkerClasses() {
        runner.withClassLoader(new FilteredClassLoader("org.springframework.mail", "freemarker"))
                .withPropertyValues("nabeh.report.enabled=true").run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(NotificationService.class);
                    assertThat(context).doesNotHaveBean(SmtpEmailNotificationChannel.class);
                    assertThat(context.containsBean("nabehNotifySweepRunner")).isTrue();
                    assertThat(context.getBean("nabehNotifySweepRunner")).isInstanceOf(ApplicationRunner.class);
                    assertThat(context.containsBean("nabehNotifySweepExecutor")).isTrue();
                    assertThat(context.getBean("nabehNotifySweepExecutor"))
                            .isInstanceOf(ScheduledExecutorService.class);
                    assertThat(context.getBean(CallerEmailResolver.class).resolveEmail(null, CallerScope.HOST))
                            .isEmpty();
                });
    }

    @Test
    void emailEnabledFailsFastWhenMailOrFreeMarkerMissingFromClasspath() {
        runner.withClassLoader(new FilteredClassLoader("org.springframework.mail"))
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.notification.email.enabled=true")
                .run(context -> assertThat(context).hasFailed());

        runner.withClassLoader(new FilteredClassLoader("freemarker"))
                .withPropertyValues("nabeh.report.enabled=true", "nabeh.notification.email.enabled=true")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void startupValidationRejectsInsecureMispathedCrlfAndMissingSmtpFields() {
        // http:// rejected unless allow-insecure-base-url=true
        runner.withPropertyValues(baseValidEmailProps())
                .withPropertyValues("nabeh.notification.public-base-url=http://nabeh.company.com").run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("https");
                });

        // public-base-url ending with nabeh.web.path rejected
        runner.withPropertyValues(baseValidEmailProps())
                .withPropertyValues("nabeh.notification.public-base-url=https://nabeh.company.com/nabeh")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("nabeh.web.path");
                });

        // CR/LF in from-name or subject-prefix rejected
        runner.withPropertyValues(baseValidEmailProps())
                .withPropertyValues("nabeh.notification.email.from-name=Nabeh\r\nX-Evil: 1").run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("CR/LF");
                });
        runner.withPropertyValues(baseValidEmailProps())
                .withPropertyValues("nabeh.notification.email.subject-prefix=[Nabeh]\nX-Evil: 1").run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("CR/LF");
                });

        // Blank smtp.host rejected
        runner.withPropertyValues("nabeh.report.enabled=true", "nabeh.notification.email.enabled=true",
                "nabeh.notification.public-base-url=https://nabeh.company.com",
                "nabeh.notification.email.from=noreply@company.com", "nabeh.notification.email.smtp.host=")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("smtp.host");
                });

        // smtp.auth=true with blank smtp.username rejected
        runner.withPropertyValues("nabeh.report.enabled=true", "nabeh.notification.email.enabled=true",
                "nabeh.notification.public-base-url=https://nabeh.company.com",
                "nabeh.notification.email.from=noreply@company.com",
                "nabeh.notification.email.smtp.host=smtp.company.com", "nabeh.notification.email.smtp.auth=true",
                "nabeh.notification.email.smtp.username=").run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("smtp.username");
                });
    }

    @Test
    void validHttpsEmailConfigBuildsIsolatedSmtpChannel() {
        runner.withPropertyValues(baseValidEmailProps()).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(NotificationChannel.class);
            assertThat(context).hasSingleBean(SmtpEmailNotificationChannel.class);
        });
    }

    private static String[] baseValidEmailProps() {
        return new String[] { "nabeh.report.enabled=true", "nabeh.notification.email.enabled=true",
                "nabeh.notification.public-base-url=https://nabeh.company.com",
                "nabeh.notification.email.from=noreply@company.com",
                "nabeh.notification.email.smtp.host=smtp.company.com",
                "nabeh.notification.email.smtp.username=smtp-user", "nabeh.notification.email.smtp.password=secret" };
    }

    @Configuration(proxyBeanMethods = false)
    static class BaseBeans {
        @Bean
        NabehPersistenceDataSources persistenceDataSources() {
            return new NabehPersistenceDataSources(new NabehProperties(), new StaticListableBeanFactory());
        }

        @Bean
        NabehCallerResolver callerResolver() {
            return request -> new CallerScope("alice", "tenant-1");
        }
    }
}
