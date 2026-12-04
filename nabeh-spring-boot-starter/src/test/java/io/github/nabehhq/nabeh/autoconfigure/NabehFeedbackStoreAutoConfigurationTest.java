package io.github.nabehhq.nabeh.autoconfigure;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.nabehhq.nabeh.core.feedback.FeedbackEntry;
import io.github.nabehhq.nabeh.core.feedback.FeedbackRating;
import io.github.nabehhq.nabeh.core.feedback.InMemoryNabehFeedbackRepository;
import io.github.nabehhq.nabeh.core.feedback.NabehFeedbackRepository;
import io.github.nabehhq.nabeh.persistence.JdbcNabehFeedbackRepository;
import io.github.nabehhq.nabeh.persistence.NabehStoreConfigurationException;

import static org.assertj.core.api.Assertions.assertThat;

class NabehFeedbackStoreAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(NabehPersistenceAutoConfiguration.class,
                    NabehAutoConfiguration.class, NabehLiquibaseAutoConfiguration.class));

    private static String jdbcUrl() {
        return "nabeh.persistence.jdbc.url=jdbc:h2:mem:feedback_ac_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
    }

    @Test
    void defaultsToInMemoryRepository() {
        contextRunner.run(context -> assertThat(context.getBean(NabehFeedbackRepository.class))
                .isInstanceOf(InMemoryNabehFeedbackRepository.class));
    }

    @Test
    void jdbcStoreReplacesInMemoryRepositoryAndPersists() {
        contextRunner.withPropertyValues("nabeh.feedback.store=jdbc", "nabeh.feedback.max-entries=5", jdbcUrl(),
                "nabeh.liquibase.enabled=true").run(context -> {
                    assertThat(context).hasSingleBean(NabehFeedbackRepository.class);
                    NabehFeedbackRepository repository = context.getBean(NabehFeedbackRepository.class);
                    assertThat(repository).isInstanceOf(JdbcNabehFeedbackRepository.class);

                    repository.save(new FeedbackEntry("Q1", "SELECT 1", FeedbackRating.POSITIVE, null));
                    assertThat(repository.count()).isEqualTo(1);
                });
    }

    @Test
    void disabledFeedbackCreatesNoRepository() {
        contextRunner.withPropertyValues("nabeh.feedback.enabled=false", "nabeh.feedback.store=jdbc", jdbcUrl())
                .run(context -> assertThat(context).doesNotHaveBean(NabehFeedbackRepository.class));
    }

    @Test
    void customRepositoryConflictsWithExplicitStore() {
        contextRunner.withUserConfiguration(CustomFeedbackConfig.class)
                .withPropertyValues("nabeh.feedback.store=jdbc", jdbcUrl())
                .run(context -> assertThat(context).getFailure().isInstanceOf(NabehStoreConfigurationException.class)
                        .hasMessageContaining("nabeh.feedback.store=jdbc"));
    }

    @Test
    void customRepositoryIsKeptWhenStoreIsMemory() {
        contextRunner.withUserConfiguration(CustomFeedbackConfig.class)
                .run(context -> assertThat(context.getBean(NabehFeedbackRepository.class))
                        .isSameAs(context.getBean(CustomFeedbackConfig.class).repository));
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomFeedbackConfig {
        final NabehFeedbackRepository repository = new InMemoryNabehFeedbackRepository(1) {
        };

        @Bean
        NabehFeedbackRepository customFeedbackRepository() {
            return repository;
        }
    }
}
