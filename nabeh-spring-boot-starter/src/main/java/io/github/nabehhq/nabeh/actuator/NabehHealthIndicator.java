package io.github.nabehhq.nabeh.actuator;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.executor.StartupProbeResult;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.linking.SchemaIndexCoordinator;
import io.github.nabehhq.nabeh.linking.SchemaLinkingHealth;

/**
 * Spring Boot Actuator HealthIndicator for Nabeh: checks DB connectivity, read-only enforcement, semantic layer catalog
 * status, and schema linking health. Exposed at /actuator/health/nabeh.
 */
public class NabehHealthIndicator implements HealthIndicator {

    private final ReadOnlyQueryExecutor executor;
    private final SemanticModel semanticModel;
    private final @Nullable DatabasePrivilegeHolder privilegeHolder;
    private final boolean requireReadOnly;
    private final @Nullable SchemaIndexCoordinator coordinator;

    public NabehHealthIndicator(ReadOnlyQueryExecutor executor, SemanticModel semanticModel) {
        this(executor, semanticModel, null, false, null);
    }

    public NabehHealthIndicator(ReadOnlyQueryExecutor executor, SemanticModel semanticModel,
            @Nullable DatabasePrivilegeHolder privilegeHolder, boolean requireReadOnly) {
        this(executor, semanticModel, privilegeHolder, requireReadOnly, null);
    }

    public NabehHealthIndicator(ReadOnlyQueryExecutor executor, SemanticModel semanticModel,
            @Nullable DatabasePrivilegeHolder privilegeHolder, boolean requireReadOnly,
            @Nullable SchemaIndexCoordinator coordinator) {
        this.executor = executor;
        this.semanticModel = semanticModel;
        this.privilegeHolder = privilegeHolder;
        this.requireReadOnly = requireReadOnly;
        this.coordinator = coordinator;
    }

    @Override
    public Health health() {
        StartupProbeResult connProbe = executor.probeConnectivity();

        if (!connProbe.connected()) {
            return Health.down().withDetail("database", "disconnected").withDetail("error",
                    connProbe.warning() != null ? connProbe.warning() : "Database connection failed").build();
        }

        StartupProbeResult priv = privilegeHolder != null ? privilegeHolder.get() : null;
        boolean writable = priv != null && !priv.readOnlyEnforced();

        Health.Builder builder;
        if (requireReadOnly && writable) {
            builder = Health.outOfService().withDetail("database", "connected").withDetail("readOnlyEnforced", false);
        } else {
            boolean readOnly = priv != null ? priv.readOnlyEnforced() : connProbe.readOnlyEnforced();
            builder = Health.up().withDetail("database", "connected").withDetail("readOnlyEnforced", readOnly);
        }

        builder.withDetail("semanticCatalog", semanticModel.catalog())
                .withDetail("tablesCount", semanticModel.tables().size())
                .withDetail("dialect", semanticModel.dialect());

        if (priv != null && priv.warning() != null) {
            builder.withDetail("securityWarning", priv.warning());
        } else if (connProbe.warning() != null) {
            builder.withDetail("securityWarning", connProbe.warning());
        }

        if (coordinator != null) {
            SchemaLinkingHealth slh = coordinator.health();
            builder.withDetail("schemaLinking", slh.status().name())
                    .withDetail("indexedDocuments", slh.indexedDocuments()).withDetail("fingerprint", slh.fingerprint())
                    .withDetail("embeddingDimensions", slh.embeddingDimensions())
                    .withDetail("storeScope", slh.storeScope()).withDetail("storeType", slh.storeType());
        } else {
            builder.withDetail("schemaLinking", "DISABLED");
        }

        return builder.build();
    }
}
