package io.github.nabehhq.nabeh.autoconfigure;

import java.util.HashSet;
import java.util.Set;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.NabehStoreType;
import liquibase.integration.spring.SpringLiquibase;

/**
 * Single Liquibase auto-configuration for Nabeh's own internal schema tables.
 * <p>
 * Uses a single {@link SpringLiquibase} bean with context filtering to achieve per-feature table creation. Each
 * changeset in the changelog files has a context label (e.g., {@code feedback-jdbc}). The bean builds a context filter
 * at startup from {@link NabehProperties}, so only changesets matching active JDBC features run.
 * <p>
 * This matches the old per-feature {@code initializeSchema()} behavior with better startup performance (~100ms vs
 * ~500ms for 8 beans).
 * <p>
 * Activation requires all three conditions:
 * <ul>
 * <li>Liquibase is on the classpath</li>
 * <li>{@code nabeh.liquibase.enabled=true} (default {@code false})</li>
 * <li>The persistence DataSource bean exists (requires {@code nabeh.persistence.jdbc.url} to be set)</li>
 * </ul>
 * This prevents conflicts when the user has their own migration tool (Flyway, custom Liquibase, etc.). The
 * {@code nabeh-server} sets the property to {@code true} in its own config.
 * <p>
 * Feature-to-context mapping:
 * <ul>
 * <li>Feedback ({@code nabeh.feedback.store=jdbc}) → context {@code feedback-jdbc}</li>
 * <li>Memory ({@code nabeh.memory.store=jdbc}) → context {@code memory-jdbc}</li>
 * <li>Schema linking ({@code nabeh.schema-linking.store=jdbc}) → context {@code schema-jdbc}</li>
 * <li>Audit ({@code nabeh.audit.store=jdbc} or {@code auto}) → context {@code audit-jdbc}</li>
 * <li>Report metadata ({@code nabeh.report.metadata.store=jdbc} or {@code auto}) → context {@code report-jdbc}</li>
 * <li>Chat history ({@code nabeh.chat-history.store=jdbc} or {@code auto}) → context {@code chat-jdbc}</li>
 * <li>Continuation cursors ({@code nabeh.continuation.store=jdbc} or {@code auto} with JDBC memory) → context
 * {@code continuation-jdbc}</li>
 * <li>HTTP sessions ({@code nabeh.session.store=jdbc}, {@code nabeh-server}) → context {@code session-jdbc}</li>
 * </ul>
 */
@AutoConfiguration(after = NabehPersistenceAutoConfiguration.class)
@ConditionalOnClass(SpringLiquibase.class)
@ConditionalOnBean(name = NabehPersistenceDataSources.PERSISTENCE_DATASOURCE_BEAN)
@ConditionalOnProperty(prefix = "nabeh.liquibase", name = "enabled", havingValue = "true")
public class NabehLiquibaseAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public SpringLiquibase nabehLiquibase(
            @Qualifier(NabehPersistenceDataSources.PERSISTENCE_DATASOURCE_BEAN) DataSource ds,
            NabehProperties properties, Environment environment) {
        SpringLiquibase liquibase = new SpringLiquibase();
        liquibase.setDataSource(ds);
        liquibase.setChangeLog("classpath:db/changelog/db.changelog-master.yaml");
        liquibase.setContexts(buildContextFilter(properties, environment));
        return liquibase;
    }

    /**
     * Builds a comma-separated context filter based on which features use JDBC.
     * <p>
     * Only features with {@code store=jdbc} or {@code store=auto} (which resolves to JDBC since the persistence
     * DataSource exists) are included in the filter. This ensures only the relevant changesets run.
     */
    private static String buildContextFilter(NabehProperties props, Environment environment) {
        Set<String> contexts = new HashSet<>();

        // Feedback - explicit jdbc only (enum type)
        if (NabehStoreType.JDBC == props.getFeedback().getStore()) {
            contexts.add("feedback-jdbc");
        }

        // Memory - explicit jdbc only (enum type)
        if (NabehStoreType.JDBC == props.getMemory().getStore()) {
            contexts.add("memory-jdbc");
        }

        // Schema linking - explicit jdbc only (enum type)
        if (NabehStoreType.JDBC == props.getSchemaLinking().getStore()) {
            contexts.add("schema-jdbc");
        }

        // Audit - jdbc or auto (auto resolves to JDBC since DataSource exists) (String type)
        String auditStore = normalize(props.getAudit().getStore());
        if ("jdbc".equals(auditStore) || "auto".equals(auditStore)) {
            contexts.add("audit-jdbc");
        }

        // Report metadata (saved queries, reports, schedules) - jdbc or auto (String type)
        String reportStore = normalize(props.getReport().getMetadata().getStore());
        if ("jdbc".equals(reportStore) || "auto".equals(reportStore)) {
            contexts.add("report-jdbc");
        }

        // Chat history - jdbc or auto (String type)
        String chatStore = normalize(props.getChatHistory().getStore());
        if ("jdbc".equals(chatStore) || "auto".equals(chatStore)) {
            contexts.add("chat-jdbc");
        }

        // Continuation cursors - explicit jdbc, or auto when memory.store=jdbc
        if (props.getContinuation().isEnabled()) {
            String contStore = normalize(props.getContinuation().getStore());
            if ("jdbc".equals(contStore)
                    || ("auto".equals(contStore) && props.getMemory().getStore() == NabehStoreType.JDBC)) {
                contexts.add("continuation-jdbc");
            }
        }

        // HTTP sessions (nabeh-server) - explicit jdbc only
        String sessionStore = environment.getProperty("nabeh.session.store");
        if (sessionStore != null && "jdbc".equalsIgnoreCase(sessionStore.trim())) {
            contexts.add("session-jdbc");
        }

        return String.join(",", contexts);
    }

    private static String normalize(String value) {
        if (value == null || value.trim().isEmpty()) {
            return "auto";
        }
        return value.trim().toLowerCase();
    }
}
