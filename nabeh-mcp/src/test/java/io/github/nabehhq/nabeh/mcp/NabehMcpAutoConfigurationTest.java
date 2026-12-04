package io.github.nabehhq.nabeh.mcp;

import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;

import static org.assertj.core.api.Assertions.assertThat;

class NabehMcpAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(NabehMcpAutoConfiguration.class));

    @Test
    void defaultProperties_registerTools() {
        runner.withUserConfiguration(Stubs.class).run(context -> {
            assertThat(context).hasSingleBean(NabehMcpTools.class);
            assertThat(context).hasSingleBean(NabehAskTool.class);
            assertThat(context).hasSingleBean(NabehSchemaTools.class);
            assertThat(context).hasSingleBean(NabehRunSqlTool.class);
            assertThat(context).hasSingleBean(McpCallerResolver.class);
        });
    }

    @Test
    void disabled_omitsTools() {
        runner.withUserConfiguration(Stubs.class).withPropertyValues("nabeh.mcp.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(NabehMcpTools.class));
    }

    @Test
    void perToolFlags_omitOnlyThatTool() {
        runner.withUserConfiguration(Stubs.class).withPropertyValues("nabeh.mcp.tools.ask=false").run(context -> {
            assertThat(context).doesNotHaveBean(NabehAskTool.class);
            assertThat(context).hasSingleBean(NabehSchemaTools.class);
            assertThat(context).hasSingleBean(NabehRunSqlTool.class);
        });

        runner.withUserConfiguration(Stubs.class).withPropertyValues("nabeh.mcp.tools.schema=false").run(context -> {
            assertThat(context).hasSingleBean(NabehAskTool.class);
            assertThat(context).doesNotHaveBean(NabehSchemaTools.class);
            assertThat(context).hasSingleBean(NabehRunSqlTool.class);
        });

        runner.withUserConfiguration(Stubs.class).withPropertyValues("nabeh.mcp.tools.sql=false").run(context -> {
            assertThat(context).hasSingleBean(NabehAskTool.class);
            assertThat(context).hasSingleBean(NabehSchemaTools.class);
            assertThat(context).doesNotHaveBean(NabehRunSqlTool.class);
        });
    }

    @Test
    void runSqlKillSwitch_omitsRunSqlTool() {
        runner.withUserConfiguration(Stubs.class).withPropertyValues("nabeh.run-sql.enabled=false").run(context -> {
            assertThat(context).hasSingleBean(NabehAskTool.class);
            assertThat(context).hasSingleBean(NabehSchemaTools.class);
            assertThat(context).doesNotHaveBean(NabehRunSqlTool.class);
        });
    }

    @Test
    void withoutService_omitsTools() {
        runner.run(context -> assertThat(context).doesNotHaveBean(NabehMcpTools.class));
    }

    @Configuration
    static class Stubs {
        @Bean
        NabehService nabehService() {
            return new NabehService() {
                @Override
                public QueryResult ask(AskRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
                        QueryCancellation cancellation) {
                    throw new UnsupportedOperationException();
                }
            };
        }

        @Bean
        SemanticModel semanticModel() {
            return new SemanticModel(1, "demo", "mysql", List.of(), List.of(), List.of(),
                    new SemanticSettings(10, 100));
        }

        @Bean
        NabehCallerResolver nabehCallerResolver() {
            return request -> CallerScope.HOST;
        }
    }
}
