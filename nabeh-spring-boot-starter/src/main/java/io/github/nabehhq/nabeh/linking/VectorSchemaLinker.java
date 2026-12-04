package io.github.nabehhq.nabeh.linking;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import io.github.nabehhq.nabeh.core.semantic.linking.KeywordSchemaLinker;
import io.github.nabehhq.nabeh.core.semantic.linking.PlannerOptions;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkMode;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkRequest;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkResult;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinker;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaPromptSelection;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaSelectionPlanner;
import io.github.nabehhq.nabeh.core.semantic.linking.ScoredFragment;
import io.github.nabehhq.nabeh.core.semantic.linking.SelectionMode;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

/**
 * Spring AI VectorStore adapter for embeddings-based schema linking.
 */
public class VectorSchemaLinker implements SchemaLinker {

    private static final Logger log = LoggerFactory.getLogger(VectorSchemaLinker.class);

    private final VectorStore vectorStore;
    private final SchemaIndexCoordinator coordinator;
    private final NabehProperties properties;
    private final KeywordSchemaLinker fallbackLinker;
    private final @Nullable MeterRegistry meterRegistry;
    private final ExecutorService searchExecutor;
    private final ObservationRegistry observationRegistry;

    public VectorSchemaLinker(VectorStore vectorStore, SchemaIndexCoordinator coordinator, NabehProperties properties,
            @Nullable MeterRegistry meterRegistry) {
        this(vectorStore, coordinator, properties, meterRegistry, Executors.newVirtualThreadPerTaskExecutor(), null);
    }

    public VectorSchemaLinker(VectorStore vectorStore, SchemaIndexCoordinator coordinator, NabehProperties properties,
            @Nullable MeterRegistry meterRegistry, ExecutorService searchExecutor,
            @Nullable ObservationRegistry observationRegistry) {
        this.vectorStore = Objects.requireNonNull(vectorStore, "vectorStore must not be null");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.meterRegistry = meterRegistry;
        this.searchExecutor = Objects.requireNonNull(searchExecutor, "searchExecutor must not be null");
        this.observationRegistry = observationRegistry != null ? observationRegistry : ObservationRegistry.NOOP;
        this.fallbackLinker = new KeywordSchemaLinker(properties.getSchemaLinking().toPlannerOptions());
    }

    private List<Document> similaritySearch(@Nullable Observation parent, SearchRequest searchRequest) {
        if (parent == null) {
            return coordinator.withReadLock(() -> vectorStore.similaritySearch(searchRequest));
        }
        try (Observation.Scope ignored = parent.openScope()) {
            return coordinator.withReadLock(() -> vectorStore.similaritySearch(searchRequest));
        }
    }

    @Override
    public SchemaLinkResult link(SchemaLinkRequest request) {
        Objects.requireNonNull(request, "request must not be null");

        // 1. Mode checks
        if (request.mode() == SchemaLinkMode.NEVER) {
            recordMetric("full", "ok");
            return fallbackLinker.link(request);
        }

        int fullRenderThreshold = properties.getSchemaLinking().getFullRenderMaxTables();
        if (request.mode() == SchemaLinkMode.AUTO && request.model().tables().size() <= fullRenderThreshold) {
            recordMetric("full", "ok");
            return fallbackLinker.link(request);
        }

        // 2. Published generation check
        IndexGeneration gen = coordinator.currentGeneration();
        if (gen == null || !coordinator.isUp()) {
            return degradeToFallback(request, "fallback");
        }

        // 3. Retrieval text (NFR1: single embed call)
        String retrievalText = request.question();
        if (request.interpretedQuestion() != null && !request.interpretedQuestion().isBlank()
                && !request.interpretedQuestion().equals(request.question())) {
            retrievalText = retrievalText + "\n" + request.interpretedQuestion();
        }

        int maxChars = properties.getQuery().getMaxQuestionChars();
        if (maxChars > 0 && retrievalText.length() > maxChars) {
            retrievalText = retrievalText.substring(0, maxChars);
        }

        String catalogName = gen.catalogName().replace("'", "''");
        String fingerprint = gen.fingerprint().replace("'", "''");

        SearchRequest searchRequest = SearchRequest.builder().query(retrievalText)
                .topK(properties.getSchemaLinking().getTopK())
                .similarityThreshold(properties.getSchemaLinking().getSimilarityThreshold())
                .filterExpression("nabeh_namespace == 'schema-linking' && nabeh_catalog == '" + catalogName
                        + "' && nabeh_fingerprint == '" + fingerprint + "'")
                .build();

        Duration timeout = properties.getSchemaLinking().getEmbedTimeout();
        long tStart = System.currentTimeMillis();

        Observation parent = observationRegistry.getCurrentObservation();
        try {
            List<Document> documents = CompletableFuture
                    .supplyAsync(() -> similaritySearch(parent, searchRequest), searchExecutor)
                    .get(timeout.toMillis(), TimeUnit.MILLISECONDS);

            long duration = System.currentTimeMillis() - tStart;
            if (meterRegistry != null) {
                meterRegistry.timer("nabeh.schema.linking.embed", "phase", "query").record(Duration.ofMillis(duration));
            }

            // Map documents to ScoredFragment; drop unknown ids (D7)
            List<ScoredFragment> scoredFragments = new ArrayList<>();
            if (documents.isEmpty()) {
                coordinator.invalidateSharedGeneration("no documents matched the generation filter");
            }
            for (Document doc : documents) {
                if (coordinator.catalog().containsKey(doc.getId())) {
                    double score = doc.getScore() != null ? doc.getScore() : 0.0;
                    scoredFragments.add(new ScoredFragment(doc.getId(), score));
                }
            }

            PlannerOptions options = properties.getSchemaLinking().toPlannerOptions();
            SchemaSelectionPlanner.PlanInput planInput = new SchemaSelectionPlanner.PlanInput(request.model(),
                    request.question(), request.interpretedQuestion(), request.historySql(), scoredFragments,
                    coordinator.catalog(), SelectionMode.LINKED, options);

            SchemaPromptSelection selection = SchemaSelectionPlanner.plan(planInput);
            String planHint = SchemaSelectionPlanner.buildPlanHint(request.model(), selection.selectedTableNames(),
                    selection.selectedTerms());
            String summary = SchemaSelectionPlanner.buildSummary(selection);

            recordMetric("linked", "ok");
            return new SchemaLinkResult(selection, planHint, summary, "ok");

        } catch (TimeoutException te) {
            log.warn("Schema linking embedding search timed out after {}ms; falling back to degraded mode (NFR3, D16)",
                    timeout.toMillis());
            coordinator.recordAskFailure("timeout");
            return degradeToFallback(request, "timeout");
        } catch (Exception e) {
            log.warn("Schema linking embedding search failed ({}); falling back to degraded mode (NFR3)",
                    e.getMessage());
            coordinator.recordAskFailure("error");
            return degradeToFallback(request, "error");
        }
    }

    private SchemaLinkResult degradeToFallback(SchemaLinkRequest request, String resultStatus) {
        int threshold = properties.getSchemaLinking().getFullRenderMaxTables();
        if (request.model().tables().size() <= threshold) {
            recordMetric("full", resultStatus);
            SchemaLinkRequest fallbackReq = new SchemaLinkRequest(request.question(), request.interpretedQuestion(),
                    request.historySql(), request.model(), SchemaLinkMode.NEVER);
            SchemaLinkResult res = fallbackLinker.link(fallbackReq);
            return new SchemaLinkResult(res.selection(), res.planHint(), res.summary(), resultStatus);
        }

        // Above threshold: COMPACT fallback
        PlannerOptions options = properties.getSchemaLinking().toPlannerOptions();
        SchemaSelectionPlanner.PlanInput planInput = new SchemaSelectionPlanner.PlanInput(request.model(),
                request.question(), request.interpretedQuestion(), request.historySql(), List.of(),
                coordinator.catalog(), SelectionMode.COMPACT, options);

        SchemaPromptSelection selection = SchemaSelectionPlanner.plan(planInput);
        String planHint = SchemaSelectionPlanner.buildPlanHint(request.model(), selection.selectedTableNames(),
                selection.selectedTerms());
        String summary = SchemaSelectionPlanner.buildSummary(selection);

        recordMetric("compact", resultStatus);
        return new SchemaLinkResult(selection, planHint, summary, resultStatus);
    }

    private void recordMetric(String mode, String result) {
        if (meterRegistry != null) {
            meterRegistry.counter("nabeh.schema.linking", "mode", mode, "result", result).increment();
        }
    }

    public VectorStore getVectorStore() {
        return vectorStore;
    }

    public SchemaIndexCoordinator getCoordinator() {
        return coordinator;
    }

    /**
     * True when the schema index is published and ask-time linking can run.
     */
    public boolean indexReady() {
        return coordinator.isUp();
    }
}
