package io.github.nabehhq.nabeh.autoconfigure;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Diagnostics when no {@link ChatModel} bean is present in the application context.
 */
public class NoChatModelFailureAnalyzer extends AbstractFailureAnalyzer<NoSuchBeanDefinitionException> {

    @Override
    protected @Nullable FailureAnalysis analyze(Throwable rootFailure, NoSuchBeanDefinitionException cause) {
        if (cause.getBeanType() == null || !ChatModel.class.isAssignableFrom(cause.getBeanType())) {
            return null;
        }

        String description = "Nabeh requires a Spring AI ChatModel bean to generate SQL queries, but none was found in the application context.";
        String action = "Add a Spring AI model starter dependency to your project (e.g. 'spring-ai-starter-model-ollama' or 'spring-ai-starter-model-openai'), "
                + "or register a custom ChatModel bean.";

        return new FailureAnalysis(description, action, cause);
    }
}
