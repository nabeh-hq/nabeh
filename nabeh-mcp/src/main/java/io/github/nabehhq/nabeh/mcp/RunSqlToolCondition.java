package io.github.nabehhq.nabeh.mcp;

import org.springframework.boot.autoconfigure.condition.ConditionMessage;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Registers {@code run-sql} only when both switches allow it: the service kill switch {@code nabeh.run-sql.enabled} and
 * the per-tool flag {@code nabeh.mcp.tools.sql}.
 */
final class RunSqlToolCondition extends SpringBootCondition {

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Environment environment = context.getEnvironment();
        boolean serviceEnabled = environment.getProperty("nabeh.run-sql.enabled", Boolean.class, true);
        boolean toolEnabled = environment.getProperty("nabeh.mcp.tools.sql", Boolean.class, true);
        if (serviceEnabled && toolEnabled) {
            return ConditionOutcome.match(ConditionMessage.forCondition("NabehRunSqlTool")
                    .because("nabeh.run-sql.enabled=true and nabeh.mcp.tools.sql=true"));
        }
        return ConditionOutcome.noMatch(ConditionMessage.forCondition("NabehRunSqlTool")
                .because("nabeh.run-sql.enabled=" + serviceEnabled + ", nabeh.mcp.tools.sql=" + toolEnabled));
    }
}
