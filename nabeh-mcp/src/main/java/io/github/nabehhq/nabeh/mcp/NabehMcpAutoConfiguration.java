package io.github.nabehhq.nabeh.mcp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.api.SqlRunnerService;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinker;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.github.nabehhq.nabeh.web.SanitizedSchemaFactory;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;

/**
 * Registers the Nabeh MCP tools when this module and an MCP server starter are on the classpath.
 */
@AutoConfiguration
@ConditionalOnClass(McpTool.class)
@ConditionalOnBean(NabehService.class)
@ConditionalOnProperty(prefix = "nabeh.mcp", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(NabehMcpProperties.class)
public class NabehMcpAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(NabehMcpAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public SanitizedSchemaFactory sanitizedSchemaFactory() {
        return new SanitizedSchemaFactory();
    }

    @Bean
    @ConditionalOnMissingBean
    public McpCallerResolver mcpCallerResolver(NabehCallerResolver callerResolver, Environment environment) {
        boolean stdio = environment.getProperty("spring.ai.mcp.server.stdio", Boolean.class, false);
        return new McpCallerResolver(callerResolver, stdio);
    }

    @Bean
    @ConditionalOnMissingBean
    public McpErrorMapper mcpErrorMapper() {
        return new McpErrorMapper();
    }

    @Bean
    @ConditionalOnMissingBean
    public McpRateLimiter mcpRateLimiter(NabehMcpProperties properties) {
        return new McpRateLimiter(properties);
    }

    /**
     * Spring Security is optional in the starter. Register the real authorizer only when its classes are present;
     * otherwise fall back to allow-all.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.security.core.context.SecurityContextHolder")
    static class SpringSecurityAuthorizerConfiguration {

        @Bean
        @ConditionalOnMissingBean
        McpToolAuthorizer mcpToolAuthorizer(NabehMcpProperties properties) {
            return new SpringSecurityMcpToolAuthorizer(properties);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingClass("org.springframework.security.core.context.SecurityContextHolder")
    static class AllowAllAuthorizerConfiguration {

        @Bean
        @ConditionalOnMissingBean
        McpToolAuthorizer mcpToolAuthorizer() {
            return McpToolAuthorizer.allowAll();
        }
    }

    @Bean
    @ConditionalOnMissingBean
    public McpAudit mcpAudit(NabehMcpProperties properties, ObjectProvider<ApplicationEventPublisher> publisher,
            ObjectProvider<MeterRegistry> meterRegistry) {
        return new McpAudit(properties, publisher.getIfAvailable(), meterRegistry.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    public NabehMcpTools nabehMcpTools(NabehService nabehService, ObjectProvider<SqlRunnerService> sqlRunnerService,
            SemanticModel semanticModel, SanitizedSchemaFactory schemaFactory, McpCallerResolver callerResolver,
            NabehMcpProperties properties, ObjectProvider<NabehProperties> nabehProperties,
            ObjectProvider<MeterRegistry> meterRegistry, ObjectProvider<SchemaLinker> schemaLinker,
            McpToolAuthorizer authorizer, McpRateLimiter rateLimiter, McpAudit audit,
            ObjectProvider<ObservationRegistry> observationRegistry,
            ObjectProvider<PaginationCursorStore> cursorStore) {
        log.info("Nabeh MCP tool support registered");
        SqlRunnerService runner = sqlRunnerService.getIfAvailable();
        if (runner == null && nabehService instanceof SqlRunnerService fallback) {
            runner = fallback;
        }
        return new NabehMcpTools(nabehService, runner, semanticModel, schemaFactory, callerResolver, properties,
                nabehProperties.getIfAvailable(), meterRegistry.getIfAvailable(), schemaLinker.getIfAvailable(),
                authorizer, rateLimiter, audit, observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP),
                cursorStore.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "nabeh.mcp.tools", name = "ask", havingValue = "true", matchIfMissing = true)
    public NabehAskTool nabehAskTool(NabehMcpTools tools, McpErrorMapper errors) {
        log.info("Nabeh MCP ask tool registered");
        return new NabehAskTool(tools, errors);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "nabeh.mcp.tools", name = "schema", havingValue = "true", matchIfMissing = true)
    public NabehSchemaTools nabehSchemaTools(NabehMcpTools tools, McpErrorMapper errors) {
        log.info("Nabeh MCP schema tools registered (explain-schema, get-schema, search-schema)");
        return new NabehSchemaTools(tools, errors);
    }

    @Bean
    @ConditionalOnMissingBean
    @Conditional(RunSqlToolCondition.class)
    public NabehRunSqlTool nabehRunSqlTool(NabehMcpTools tools, McpErrorMapper errors) {
        log.info("Nabeh MCP run-sql tool registered");
        return new NabehRunSqlTool(tools, errors);
    }
}
