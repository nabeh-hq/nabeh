package io.github.nabehhq.nabeh.linking;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;

import io.github.nabehhq.nabeh.api.SemanticLayerException;
import io.github.nabehhq.nabeh.cache.CacheIdentity;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.properties.NabehProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SchemaIndexCoordinatorTest {

    private VectorStore vectorStore;
    private EmbeddingModel embeddingModel;
    private CacheIdentity cacheIdentity;
    private NabehProperties properties;

    @BeforeEach
    void setUp() {
        vectorStore = mock(VectorStore.class);
        embeddingModel = mock(EmbeddingModel.class);
        cacheIdentity = new CacheIdentity("fingerprint1234567890", "test-model");
        properties = new NabehProperties();
        when(embeddingModel.dimensions()).thenReturn(768);
    }

    @Test
    void catalogWithSingleQuote_failsBeforeAnyEmbedCall() {
        SemanticTable table = new SemanticTable("orders", "Orders", List.of(), List.of(), List.of(), List.of());
        SemanticModel modelWithQuote = new SemanticModel(1, "bad'catalog", "postgres", List.of(table), List.of(),
                List.of(), new SemanticSettings(10, 100));

        SchemaIndexCoordinator coordinator = new SchemaIndexCoordinator(modelWithQuote, vectorStore, embeddingModel,
                cacheIdentity, properties, null);

        assertThatThrownBy(coordinator::start).isInstanceOf(SemanticLayerException.class)
                .hasMessageContaining("single quotes");

        verify(vectorStore, never()).add(anyList());
    }

    @Test
    void publish_flipsGenerationOnlyAfterAdd() throws Exception {
        SemanticColumn col = new SemanticColumn("id", "integer", true, "ID", null, null, null);
        SemanticTable table = new SemanticTable("orders", "Orders", List.of(), List.of(), List.of(col), List.of());
        SemanticModel model = new SemanticModel(1, "test_cat", "postgres", List.of(table), List.of(), List.of(),
                new SemanticSettings(10, 100));

        AtomicBoolean addCalled = new AtomicBoolean(false);
        AtomicBoolean genWasNullDuringAdd = new AtomicBoolean(false);

        SchemaIndexCoordinator coordinator = new SchemaIndexCoordinator(model, vectorStore, embeddingModel,
                cacheIdentity, properties, null);

        doAnswer(inv -> {
            addCalled.set(true);
            genWasNullDuringAdd.set(coordinator.currentGeneration() == null);
            return null;
        }).when(vectorStore).add(anyList());

        coordinator.start();

        // Wait up to 2 seconds for background index thread
        long deadline = System.currentTimeMillis() + 2000;
        while (!coordinator.isUp() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }

        assertThat(addCalled).isTrue();
        assertThat(genWasNullDuringAdd).isTrue();
        assertThat(coordinator.isUp()).isTrue();
        assertThat(coordinator.currentGeneration()).isNotNull();
        assertThat(coordinator.currentGeneration().fingerprint()).isEqualTo("fingerprint1234567890");

        coordinator.stop();
    }

    @Test
    void publish_exceeding20PercentFailureRatio_doesNotPublish() throws Exception {
        // Create 5 tables -> 5 table fragments
        SemanticTable t1 = new SemanticTable("t1", "Table 1", List.of(), List.of(), List.of(), List.of());
        SemanticTable t2 = new SemanticTable("t2", "Table 2", List.of(), List.of(), List.of(), List.of());
        SemanticTable t3 = new SemanticTable("t3", "Table 3", List.of(), List.of(), List.of(), List.of());
        SemanticTable t4 = new SemanticTable("t4", "Table 4", List.of(), List.of(), List.of(), List.of());
        SemanticTable t5 = new SemanticTable("t5", "Table 5", List.of(), List.of(), List.of(), List.of());
        SemanticModel model = new SemanticModel(1, "test_cat", "postgres", List.of(t1, t2, t3, t4, t5), List.of(),
                List.of(), new SemanticSettings(10, 100));

        // Set batch size to 1 so each table is a batch
        properties.getSchemaLinking().setEmbedBatchSize(1);

        // Fail 2 out of 5 batches (40% > 20%)
        AtomicBoolean secondFailed = new AtomicBoolean(false);
        AtomicBoolean thirdFailed = new AtomicBoolean(false);

        doAnswer(inv -> {
            List<Document> docs = inv.getArgument(0);
            if (!docs.isEmpty()) {
                String id = docs.get(0).getId();
                if (id.contains(":t2:")) {
                    secondFailed.set(true);
                    throw new RuntimeException("Fail t2");
                }
                if (id.contains(":t3:")) {
                    thirdFailed.set(true);
                    throw new RuntimeException("Fail t3");
                }
            }
            return null;
        }).when(vectorStore).add(anyList());

        SchemaIndexCoordinator coordinator = new SchemaIndexCoordinator(model, vectorStore, embeddingModel,
                cacheIdentity, properties, null);

        coordinator.start();

        long deadline = System.currentTimeMillis() + 2000;
        while (coordinator.getStatus() == SchemaLinkingStatus.INDEXING && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }

        assertThat(coordinator.getStatus()).isEqualTo(SchemaLinkingStatus.DEGRADED);
        assertThat(coordinator.isUp()).isFalse();
        assertThat(coordinator.currentGeneration()).isNull();

        coordinator.stop();
    }
}
