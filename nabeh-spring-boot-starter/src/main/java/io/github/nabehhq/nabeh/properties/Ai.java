package io.github.nabehhq.nabeh.properties;

import java.time.Duration;

import org.jspecify.annotations.Nullable;

/**
 * Configuration for AI model settings.
 */
public class Ai {
    private @Nullable String chatModelBeanName;
    private Duration requestTimeout = Duration.ofSeconds(30);

    public @Nullable String getChatModelBeanName() {
        return chatModelBeanName;
    }

    public void setChatModelBeanName(@Nullable String chatModelBeanName) {
        this.chatModelBeanName = chatModelBeanName;
    }

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    public void setRequestTimeout(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
    }
}
