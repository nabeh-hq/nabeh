package io.github.nabehhq.nabeh.autoconfigure;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Matches when schema linking is enabled and not explicitly disabled with mode {@code never}.
 */
public class OnSchemaLinkingActiveCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String enabled = context.getEnvironment().getProperty("nabeh.schema-linking.enabled", "true");
        if ("false".equalsIgnoreCase(enabled)) {
            return false;
        }
        String mode = context.getEnvironment().getProperty("nabeh.schema-linking.mode", "auto");
        return !"never".equalsIgnoreCase(mode);
    }
}
