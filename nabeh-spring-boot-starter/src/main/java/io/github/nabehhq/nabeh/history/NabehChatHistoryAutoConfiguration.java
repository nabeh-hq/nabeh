package io.github.nabehhq.nabeh.history;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration;
import io.github.nabehhq.nabeh.autoconfigure.NabehPersistenceAutoConfiguration;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import io.github.nabehhq.nabeh.history.NabehChatHistory.ChatTitleNamer;
import io.github.nabehhq.nabeh.observe.NabehObservations;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.pipeline.ContinuationService;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

/**
 * Chat history store, API, and retention. Absent when {@code nabeh.enabled=false} or
 * {@code nabeh.chat-history.enabled=false}.
 */
@AutoConfiguration(before = NabehAutoConfiguration.class, after = NabehPersistenceAutoConfiguration.class)
@EnableConfigurationProperties(NabehProperties.class)
@ConditionalOnProperty(prefix = "nabeh", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.chat-history", name = "enabled", havingValue = "true")
public class NabehChatHistoryAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(NabehChatHistoryAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean(ChatHistoryStore.class)
    public ChatHistoryStore chatHistoryStore(NabehProperties properties,
            ObjectProvider<NabehPersistenceDataSources> persistence) {
        String selected = normalize(properties.getChatHistory().getStore());
        if ("memory".equals(selected)) {
            return new InMemoryChatHistoryStore();
        }
        DataSource dataSource = resolve(persistence.getIfAvailable());
        if (dataSource == null) {
            log.warn(
                    "Chat history is saving in memory (nabeh.chat-history.store={}): no writable persistence datasource. "
                            + "Chats will not survive a restart.",
                    selected);
            return new InMemoryChatHistoryStore();
        }
        try {
            return new JdbcChatHistoryStore(dataSource);
        } catch (JdbcChatHistoryStore.UnsupportedDialectException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            if ("jdbc".equals(selected)) {
                throw new IllegalStateException("nabeh.chat-history.store=jdbc but JDBC setup failed (" + ex + ")", ex);
            }
            log.error("Chat history is saving in memory (nabeh.chat-history.store={}): JDBC setup failed ({}). "
                    + "Chats will not survive a restart.", selected, ex, ex);
            return new InMemoryChatHistoryStore();
        }
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(NabehChatHistory.class)
    public NabehChatHistory nabehChatHistory(ChatHistoryStore store, NabehProperties properties,
            ObjectProvider<NabehConversationMemory> memory, ObjectProvider<ChatModel> chatModel,
            ObjectProvider<ObservationRegistry> observationRegistry,
            ObjectProvider<ContinuationService> continuationService) {
        ChatTitleNamer namer = null;
        ChatModel model = chatModel.getIfAvailable();
        if (properties.getChatHistory().getTitle().isEnabled() && model != null) {
            namer = titleNamer(ChatClient.builder(model).build(), properties.getChatHistory().getTitle().getTimeout(),
                    NabehObservations.registry(observationRegistry.getIfAvailable()));
        }
        return new NabehChatHistory(store, properties, memory.getIfAvailable(), namer,
                observationRegistry.getIfAvailable(), continuationService.getIfAvailable());
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    public ChatHistoryRetention nabehChatHistoryRetention(NabehChatHistory history, NabehProperties properties) {
        return new ChatHistoryRetention(history, properties.getChatHistory().getRetention(),
                properties.getChatHistory().getSweepInterval());
    }

    static ChatTitleNamer titleNamer(ChatClient chatClient, Duration timeout, ObservationRegistry registry) {
        Duration bound = timeout == null || timeout.isNegative() || timeout.isZero() ? Duration.ofSeconds(8) : timeout;
        return (question, explanation) -> {
            String prompt = "Question:\n" + question;
            if (explanation != null && !explanation.isBlank()) {
                String shortExplanation = explanation.length() > 500 ? explanation.substring(0, 500) : explanation;
                prompt = prompt + "\n\nExplanation:\n" + shortExplanation;
            }
            String user = prompt;
            Observation parent = registry.getCurrentObservation();
            try {
                String content = CompletableFuture.supplyAsync(() -> {
                    if (parent == null) {
                        return callTitleModel(chatClient, user);
                    }
                    try (Observation.Scope ignored = parent.openScope()) {
                        return callTitleModel(chatClient, user);
                    }
                }).get(bound.toMillis(), TimeUnit.MILLISECONDS);
                return cleanTitle(content);
            } catch (Exception ex) {
                log.warn("Chat title model call failed: {}", ex.toString());
                return null;
            }
        };
    }

    private static String callTitleModel(ChatClient chatClient, String user) {
        return chatClient.prompt().system("Write one short chat title in the same language as the question. "
                + "No quotes. No trailing punctuation. Do not mention SQL.").user(user).call().content();
    }

    static @Nullable String cleanTitle(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String line = raw.trim().replaceAll("\\s+", " ");
        if ((line.startsWith("\"") && line.endsWith("\"")) || (line.startsWith("'") && line.endsWith("'"))) {
            line = line.substring(1, line.length() - 1).trim();
        }
        line = line.replaceAll("[.!?]+$", "").trim();
        if (line.length() > 80) {
            line = line.substring(0, 80).trim();
        }
        return line.isEmpty() ? null : line;
    }

    private static String normalize(String store) {
        String selected = store == null ? "auto" : store.trim().toLowerCase();
        if (!"auto".equals(selected) && !"jdbc".equals(selected) && !"memory".equals(selected)) {
            throw new IllegalStateException(
                    "nabeh.chat-history.store must be auto, jdbc, or memory, but was '" + store + "'");
        }
        return selected;
    }

    private static DataSource resolve(NabehPersistenceDataSources persistence) {
        if (persistence == null) {
            return null;
        }
        try {
            return persistence.shared();
        } catch (RuntimeException ex) {
            log.debug("Chat history found no writable persistence datasource: {}", ex.getMessage());
            return null;
        }
    }
}
