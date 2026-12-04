package io.github.nabehhq.nabeh.history;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;

import io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;

/**
 * Chat HTTP routes. Registered after {@link NabehAutoConfiguration} so the caller resolver bean already exists. The
 * store itself is created earlier, because the ask pipeline needs it.
 */
@AutoConfiguration(after = NabehAutoConfiguration.class)
@ConditionalOnProperty(prefix = "nabeh", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.chat-history", name = "enabled", havingValue = "true")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnBean({ NabehChatHistory.class, NabehCallerResolver.class })
public class NabehChatHistoryWebAutoConfiguration {

    @Bean
    public ChatHistoryController chatHistoryController(NabehChatHistory history, NabehCallerResolver callerResolver,
            NabehProperties properties) {
        return new ChatHistoryController(history, callerResolver, properties);
    }
}
