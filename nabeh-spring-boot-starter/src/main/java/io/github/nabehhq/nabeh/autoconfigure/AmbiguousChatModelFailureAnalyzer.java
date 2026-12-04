package io.github.nabehhq.nabeh.autoconfigure;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Diagnostics when multiple {@link ChatModel} beans are present without an explicit qualifier or selection.
 */
public class AmbiguousChatModelFailureAnalyzer extends AbstractFailureAnalyzer<NoUniqueBeanDefinitionException> {

    @Override
    protected @Nullable FailureAnalysis analyze(Throwable rootFailure, NoUniqueBeanDefinitionException cause) {
        if (cause.getBeanType() == null || !ChatModel.class.isAssignableFrom(cause.getBeanType())) {
            return null;
        }

        String description = "Multiple ChatModel beans were discovered in the application context. "
                + "Nabeh cannot automatically determine which model to use for query generation: " + cause.getMessage();
        String action = "Disambiguate the model by doing one of the following:\n"
                + "1. Annotate the intended ChatModel bean definition with @NabehChatModel.\n"
                + "2. Set 'nabeh.ai.chat-model-bean-name=<beanName>' in your application.properties.\n"
                + "3. Mark one of the ChatModel beans as @Primary.";

        return new FailureAnalysis(description, action, cause);
    }
}
