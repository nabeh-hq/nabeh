package io.github.nabehhq.nabeh.actuator;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.executor.StartupProbeResult;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.linking.SchemaIndexCoordinator;
import io.github.nabehhq.nabeh.linking.SchemaLinkingHealth;
import io.github.nabehhq.nabeh.linking.SchemaLinkingStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NabehHealthIndicatorTest {

    @Mock
    private ReadOnlyQueryExecutor executor;

    private SemanticModel semanticModel;
    private DatabasePrivilegeHolder privilegeHolder;

    @BeforeEach
    void setUp() {
        SemanticTable table = new SemanticTable("orders", "Orders table", List.of(), List.of(), List.of(), List.of());

        semanticModel = new SemanticModel(1, "retail", "postgres", List.of(table), List.of(), List.of(),
                new SemanticSettings(100, 1000));

        privilegeHolder = new DatabasePrivilegeHolder();
    }

    @Test
    void health_whenConnectedAndReadOnly_returnsUpWithDetails() {
        when(executor.probeConnectivity()).thenReturn(new StartupProbeResult(true, true, false, null));
        privilegeHolder.set(new StartupProbeResult(true, true, false, null));

        NabehHealthIndicator healthIndicator = new NabehHealthIndicator(executor, semanticModel, privilegeHolder, true);
        Health health = healthIndicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("database", "connected");
        assertThat(health.getDetails()).containsEntry("readOnlyEnforced", true);
        assertThat(health.getDetails()).containsEntry("semanticCatalog", "retail");
        assertThat(health.getDetails()).containsEntry("tablesCount", 1);
        assertThat(health.getDetails()).containsEntry("dialect", "postgres");
    }

    @Test
    void health_whenWritableAndRequireReadOnlyTrue_returnsOutOfService() {
        when(executor.probeConnectivity()).thenReturn(new StartupProbeResult(true, false, false, null));
        privilegeHolder.set(new StartupProbeResult(true, false, false,
                "Database user has write privileges. Read-only session mode was not enforced."));

        NabehHealthIndicator healthIndicator = new NabehHealthIndicator(executor, semanticModel, privilegeHolder, true);
        Health health = healthIndicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(health.getDetails()).containsEntry("readOnlyEnforced", false);
        assertThat(health.getDetails()).containsKey("securityWarning");
    }

    @Test
    void health_whenWritableAndRequireReadOnlyFalse_returnsUpWithWarning() {
        when(executor.probeConnectivity()).thenReturn(new StartupProbeResult(true, false, false, null));
        privilegeHolder.set(new StartupProbeResult(true, false, false,
                "Database user has write privileges. Read-only session mode was not enforced."));

        NabehHealthIndicator healthIndicator = new NabehHealthIndicator(executor, semanticModel, privilegeHolder,
                false);
        Health health = healthIndicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("readOnlyEnforced", false);
        assertThat(health.getDetails()).containsKey("securityWarning");
    }

    @Test
    void health_whenDisconnected_returnsDown() {
        when(executor.probeConnectivity())
                .thenReturn(new StartupProbeResult(false, false, false, "Connection refused"));

        NabehHealthIndicator healthIndicator = new NabehHealthIndicator(executor, semanticModel, privilegeHolder, true);
        Health health = healthIndicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("database", "disconnected");
        assertThat(health.getDetails()).containsEntry("error", "Connection refused");
    }

    @Test
    void health_whenDisconnectedWithNullWarning_returnsDefaultErrorMessage() {
        when(executor.probeConnectivity()).thenReturn(new StartupProbeResult(false, false, false, null));

        NabehHealthIndicator healthIndicator = new NabehHealthIndicator(executor, semanticModel, privilegeHolder, true);
        Health health = healthIndicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("database", "disconnected");
        assertThat(health.getDetails()).containsEntry("error", "Database connection failed");
    }

    @Test
    void health_whenCoordinatorPresent_reportsSchemaLinkingDetails() {
        when(executor.probeConnectivity()).thenReturn(new StartupProbeResult(true, true, false, null));
        privilegeHolder.set(new StartupProbeResult(true, true, false, null));

        SchemaIndexCoordinator coordinator = Mockito.mock(SchemaIndexCoordinator.class);
        when(coordinator.health()).thenReturn(
                new SchemaLinkingHealth(SchemaLinkingStatus.UP, 42, "abc123def456", 384, "local", "memory"));

        NabehHealthIndicator healthIndicator = new NabehHealthIndicator(executor, semanticModel, privilegeHolder, true,
                coordinator);
        Health health = healthIndicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("schemaLinking", "UP");
        assertThat(health.getDetails()).containsEntry("indexedDocuments", 42);
        assertThat(health.getDetails()).containsEntry("fingerprint", "abc123def456");
        assertThat(health.getDetails()).containsEntry("embeddingDimensions", 384);
        assertThat(health.getDetails()).containsEntry("storeScope", "local");
    }

    @Test
    void health_whenCoordinatorNull_reportsSchemaLinkingDisabled() {
        when(executor.probeConnectivity()).thenReturn(new StartupProbeResult(true, true, false, null));
        privilegeHolder.set(new StartupProbeResult(true, true, false, null));

        NabehHealthIndicator healthIndicator = new NabehHealthIndicator(executor, semanticModel, privilegeHolder, true,
                null);
        Health health = healthIndicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("schemaLinking", "DISABLED");
    }
}
