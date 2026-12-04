package io.github.nabehhq.nabeh.linking;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaFragment;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaFragmentFactory;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaFragmentKind;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkMode;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkRequest;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkResult;
import io.github.nabehhq.nabeh.core.semantic.linking.SelectionMode;
import io.github.nabehhq.nabeh.properties.NabehProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VectorSchemaLinkerTest {

    private VectorStore vectorStore;
    private SchemaIndexCoordinator coordinator;
    private NabehProperties properties;
    private VectorSchemaLinker linker;
    private SemanticModel model;

    @BeforeEach
    void setUp() {
        vectorStore = mock(VectorStore.class);
        coordinator = mock(SchemaIndexCoordinator.class);
        properties = new NabehProperties();

        // 2 tables in model
        SemanticColumn col = new SemanticColumn("id", "integer", true, "ID", null, null, null);
        SemanticTable orders = new SemanticTable("orders", "Orders", List.of(), List.of(), List.of(col), List.of());
        SemanticTable customers = new SemanticTable("customers", "Customers", List.of(), List.of(), List.of(col),
                List.of());
        model = new SemanticModel(1, "test_cat", "postgres", List.of(orders, customers), List.of(), List.of(),
                new SemanticSettings(10, 100));

        linker = new VectorSchemaLinker(vectorStore, coordinator, properties, null);
    }

    @Test
    void link_passesTopKThresholdAndFingerprintFilterToSearchRequest() {
        properties.getSchemaLinking().setTopK(15);
        properties.getSchemaLinking().setSimilarityThreshold(0.25);

        String ordersTableId = SchemaFragmentFactory.buildId("test_cat", SchemaFragmentKind.TABLE, "orders", "-", "-");
        SchemaFragment ordersFrag = new SchemaFragment(ordersTableId, SchemaFragmentKind.TABLE, "table orders",
                "orders", "", "", "");

        IndexGeneration gen = new IndexGeneration("fp123", "test_cat", System.currentTimeMillis(), 1,
                Map.of(ordersTableId, ordersFrag));
        when(coordinator.currentGeneration()).thenReturn(gen);
        when(coordinator.isUp()).thenReturn(true);
        when(coordinator.catalog()).thenReturn(Map.of(ordersTableId, ordersFrag));
        when(coordinator.withReadLock(any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(0)).get());

        Document doc = Document.builder().id(ordersTableId).text("table orders").score(0.8).build();
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc));

        SchemaLinkRequest request = new SchemaLinkRequest("Show orders", "", List.of(), model, SchemaLinkMode.ALWAYS);
        SchemaLinkResult result = linker.link(request);

        assertThat(result.resultStatus()).isEqualTo("ok");
        assertThat(result.selection().selectedTableNames()).contains("orders");

        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore).similaritySearch(captor.capture());

        SearchRequest sr = captor.getValue();
        assertThat(sr.getTopK()).isEqualTo(15);
        assertThat(sr.getSimilarityThreshold()).isEqualTo(0.25);
        assertThat(sr.getFilterExpression().toString()).contains("test_cat");
        assertThat(sr.getFilterExpression().toString()).contains("fp123");
    }

    @Test
    void link_ignoresUnknownDocumentIds() {
        String ordersTableId = SchemaFragmentFactory.buildId("test_cat", SchemaFragmentKind.TABLE, "orders", "-", "-");
        SchemaFragment ordersFrag = new SchemaFragment(ordersTableId, SchemaFragmentKind.TABLE, "table orders",
                "orders", "", "", "");

        IndexGeneration gen = new IndexGeneration("fp123", "test_cat", System.currentTimeMillis(), 1,
                Map.of(ordersTableId, ordersFrag));
        when(coordinator.currentGeneration()).thenReturn(gen);
        when(coordinator.isUp()).thenReturn(true);
        when(coordinator.catalog()).thenReturn(Map.of(ordersTableId, ordersFrag));
        when(coordinator.withReadLock(any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(0)).get());

        Document validDoc = Document.builder().id(ordersTableId).text("table orders").score(0.8).build();
        Document alienDoc = Document.builder().id("alien:id:999").text("alien").score(0.99).build();
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(validDoc, alienDoc));

        SchemaLinkRequest request = new SchemaLinkRequest("Show orders", "", List.of(), model, SchemaLinkMode.ALWAYS);
        SchemaLinkResult result = linker.link(request);

        assertThat(result.selection().selectedTableNames()).contains("orders");
        assertThat(result.selection().selectedTableNames()).doesNotContain("alien");
    }

    @Test
    void link_onEmbedderException_returnsFallbackAndDoesNotThrow() {
        IndexGeneration gen = new IndexGeneration("fp123", "test_cat", System.currentTimeMillis(), 1, Map.of());
        when(coordinator.currentGeneration()).thenReturn(gen);
        when(coordinator.isUp()).thenReturn(true);
        when(coordinator.withReadLock(any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(0)).get());

        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenThrow(new RuntimeException("Ollama offline"));

        SchemaLinkRequest request = new SchemaLinkRequest("Show orders", "", List.of(), model, SchemaLinkMode.ALWAYS);
        SchemaLinkResult result = linker.link(request);

        assertThat(result.resultStatus()).isEqualTo("error");
        // Because model has 2 tables <= 12 threshold, fallback is FULL
        assertThat(result.selection().mode()).isEqualTo(SelectionMode.FULL);
        verify(coordinator).recordAskFailure("error");
    }
}
