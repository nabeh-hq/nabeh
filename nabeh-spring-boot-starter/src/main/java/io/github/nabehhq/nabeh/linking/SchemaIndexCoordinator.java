package io.github.nabehhq.nabeh.linking;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionTextParser;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.task.TaskExecutor;

import io.github.nabehhq.nabeh.api.SemanticLayerException;
import io.github.nabehhq.nabeh.cache.CacheIdentity;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaFragment;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaFragmentFactory;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaIndexOptions;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkMode;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.persistence.SchemaGeneration;
import io.github.nabehhq.nabeh.persistence.SchemaGenerationMarker;
import io.github.nabehhq.nabeh.properties.NabehProperties;

/**
 * Coordinates indexing of the semantic model into the schema vector store. Manages deterministic document generation,
 * batching, publication flip, and health.
 */
public class SchemaIndexCoordinator implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(SchemaIndexCoordinator.class);

    private final SemanticModel semanticModel;
    private final VectorStore vectorStore;
    private final EmbeddingModel embeddingModel;
    private final CacheIdentity cacheIdentity;
    private final NabehProperties properties;
    private final ExecutorService executor;
    private final boolean ownsExecutor;
    private final @Nullable SchemaGenerationMarker generationMarker;
    private final String storeType;

    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();
    private final AtomicReference<IndexGeneration> currentGeneration = new AtomicReference<>();
    private volatile SchemaLinkingStatus status = SchemaLinkingStatus.INDEXING;
    private volatile Map<String, SchemaFragment> catalog = Map.of();
    private volatile boolean running = false;
    private volatile @Nullable String invalidatedFingerprint;

    public SchemaIndexCoordinator(SemanticModel semanticModel, VectorStore vectorStore, EmbeddingModel embeddingModel,
            CacheIdentity cacheIdentity, NabehProperties properties, @Nullable TaskExecutor taskExecutor) {
        this(semanticModel, vectorStore, embeddingModel, cacheIdentity, properties, taskExecutor, null, null);
    }

    public SchemaIndexCoordinator(SemanticModel semanticModel, VectorStore vectorStore, EmbeddingModel embeddingModel,
            CacheIdentity cacheIdentity, NabehProperties properties, @Nullable TaskExecutor taskExecutor,
            @Nullable SchemaGenerationMarker generationMarker, @Nullable String storeType) {
        this.semanticModel = Objects.requireNonNull(semanticModel, "semanticModel must not be null");
        this.vectorStore = Objects.requireNonNull(vectorStore, "vectorStore must not be null");
        this.embeddingModel = Objects.requireNonNull(embeddingModel, "embeddingModel must not be null");
        this.cacheIdentity = Objects.requireNonNull(cacheIdentity, "cacheIdentity must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.generationMarker = generationMarker;
        this.storeType = storeType != null ? storeType : NabehPersistenceDataSources.storeTypeName(vectorStore);

        if (taskExecutor != null) {
            this.executor = Executors.newSingleThreadExecutor(); // fallback or wrap
            this.ownsExecutor = true;
        } else {
            this.executor = Executors.newSingleThreadExecutor();
            this.ownsExecutor = true;
        }
    }

    @Override
    public void start() {
        if (!properties.getSchemaLinking().isEnabled()) {
            this.status = SchemaLinkingStatus.DISABLED;
            this.running = true;
            return;
        }

        SchemaLinkMode linkMode = SchemaLinkMode.fromString(properties.getSchemaLinking().getMode());
        if (linkMode == SchemaLinkMode.NEVER) {
            this.status = SchemaLinkingStatus.DISABLED;
            this.running = true;
            return;
        }

        // Validate catalog does not contain single quotes to prevent filter expression errors
        if (semanticModel.catalog().contains("'")) {
            throw new SemanticLayerException("Catalog name '" + semanticModel.catalog()
                    + "' contains single quotes which is invalid for schema linking filter expressions");
        }

        // Check for unqualified business-term definitions (D17)
        for (SemanticBusinessTerm term : semanticModel.businessTerms()) {
            boolean mentionsTable = false;
            for (SemanticTable t : semanticModel.tables()) {
                if (Pattern.compile("\\b" + Pattern.quote(t.name()) + "\\b", Pattern.CASE_INSENSITIVE)
                        .matcher(term.definition()).find()) {
                    mentionsTable = true;
                    break;
                }
            }
            if (!mentionsTable) {
                log.warn(
                        "Business term '{}' definition '{}' names no known table. Term will not pull a table automatically (D17)",
                        term.term(), term.definition());
            }
        }

        // Build in-memory fragments catalog
        List<SchemaFragment> fragments = SchemaFragmentFactory.createFragments(semanticModel,
                new SchemaIndexOptions(properties.getSchemaLinking().isIndexSamples()));
        this.catalog = Collections
                .unmodifiableMap(fragments.stream().collect(Collectors.toMap(SchemaFragment::id, f -> f)));

        String storeScope = "memory".equals(storeType) ? "local" : "shared";
        log.info("Schema linking configured: mode={}, store={}, storeScope={}, fragments={}",
                properties.getSchemaLinking().getMode(), vectorStore.getClass().getSimpleName(), storeScope,
                fragments.size());
        if ("memory".equals(storeType)) {
            log.info("in-memory schema store is not shared across replicas (D15)");
        }

        this.status = SchemaLinkingStatus.INDEXING;
        this.running = true;

        if (properties.getSchemaLinking().isIndexOnStartup()) {
            executor.submit(this::publishIndex);
        }
    }

    public void rebuild() {
        if (!running) {
            return;
        }
        executor.submit(this::publishIndex);
    }

    private void publishIndex() {
        try {
            this.status = SchemaLinkingStatus.INDEXING;
            String catalogName = semanticModel.catalog().trim();
            String fingerprint = cacheIdentity.semanticFingerprint();
            String cacheFilePath = properties.getSchemaLinking().getCacheFile();

            // Check if cache-file is provided and store is SimpleVectorStore
            if (cacheFilePath != null && !cacheFilePath.isBlank() && vectorStore instanceof SimpleVectorStore svs) {
                File cacheFile = new File(cacheFilePath);
                if (cacheFile.exists()) {
                    try {
                        svs.load(cacheFile);
                        rwLock.writeLock().lock();
                        try {
                            currentGeneration.set(new IndexGeneration(fingerprint, catalogName,
                                    System.currentTimeMillis(), catalog.size(), catalog));
                            this.status = SchemaLinkingStatus.UP;
                            log.info("Schema index loaded from cache file: {}", cacheFilePath);
                            return;
                        } finally {
                            rwLock.writeLock().unlock();
                        }
                    } catch (Exception e) {
                        log.warn("Failed to load schema cache file {}; rebuilding index: {}", cacheFilePath,
                                e.getMessage());
                    }
                }
            }

            // cache-file is a local-store feature only (D8).
            if (cacheFilePath != null && !cacheFilePath.isBlank() && !(vectorStore instanceof SimpleVectorStore)) {
                log.info("nabeh.schema-linking.cache-file is ignored for shared schema stores; "
                        + "it only applies to the in-memory store");
            }

            // Shared stores reuse an existing generation when the marker still matches.
            if (generationMarker != null) {
                SchemaGeneration existing = readMarker(catalogName);
                int dimensions = dimensions();
                if (existing != null && existing.matches(fingerprint, cacheIdentity.modelId(), dimensions)) {
                    rwLock.writeLock().lock();
                    try {
                        currentGeneration.set(new IndexGeneration(existing.fingerprint(), catalogName,
                                existing.updatedAtEpochMillis(), existing.documentCount(), catalog));
                        this.status = SchemaLinkingStatus.UP;
                        log.info(
                                "Schema index generation reused from the shared {} marker "
                                        + "({} documents, fingerprint={}); skipping embedding",
                                storeType, existing.documentCount(),
                                existing.fingerprint().substring(0, Math.min(12, existing.fingerprint().length())));
                        return;
                    } finally {
                        rwLock.writeLock().unlock();
                    }
                }
            }

            // Embed fragments in batches
            int batchSize = properties.getSchemaLinking().getEmbedBatchSize();
            List<SchemaFragment> fragList = new ArrayList<>(catalog.values());
            int totalDocs = fragList.size();
            int failedDocs = 0;
            List<Document> documentsToAdd = new ArrayList<>();

            for (int i = 0; i < totalDocs; i += batchSize) {
                int end = Math.min(i + batchSize, totalDocs);
                List<SchemaFragment> batch = fragList.subList(i, end);
                List<Document> batchDocs = new ArrayList<>();

                for (SchemaFragment frag : batch) {
                    Map<String, Object> meta = new HashMap<>();
                    meta.put("nabeh_namespace", "schema-linking");
                    meta.put("nabeh_catalog", catalogName);
                    meta.put("nabeh_fingerprint", fingerprint);
                    meta.put("nabeh_kind", frag.kind().name());
                    meta.put("nabeh_table", frag.tableName());
                    meta.put("nabeh_column", frag.columnName());

                    batchDocs.add(new Document(frag.id(), frag.embeddingText(), meta));
                }

                try {
                    vectorStore.add(batchDocs);
                    documentsToAdd.addAll(batchDocs);
                } catch (Exception batchEx) {
                    log.debug("Batch add failed; retrying individually: {}", batchEx.getMessage());
                    for (Document doc : batchDocs) {
                        try {
                            vectorStore.add(List.of(doc));
                            documentsToAdd.add(doc);
                        } catch (Exception singleEx) {
                            failedDocs++;
                            log.debug("Document add failed for id {}: {}", doc.getId(), singleEx.getMessage());
                        }
                    }
                }
            }

            if (totalDocs > 0) {
                double failureRatio = (double) failedDocs / totalDocs;
                if (failureRatio > 0.20) {
                    log.warn("Schema indexing failure ratio {}% exceeds 20% threshold; index not published",
                            (int) (failureRatio * 100));
                    this.status = SchemaLinkingStatus.DEGRADED;
                    return;
                }
            }

            // Publish generation under write lock
            rwLock.writeLock().lock();
            try {
                currentGeneration.set(new IndexGeneration(fingerprint, catalogName, System.currentTimeMillis(),
                        totalDocs - failedDocs, catalog));
                this.status = SchemaLinkingStatus.UP;
                this.invalidatedFingerprint = null;
                log.info("Schema index generation published ({} documents, fingerprint={})", totalDocs - failedDocs,
                        fingerprint.substring(0, Math.min(12, fingerprint.length())));
            } finally {
                rwLock.writeLock().unlock();
            }

            if (generationMarker != null) {
                try {
                    generationMarker.write(new SchemaGeneration(catalogName, fingerprint, cacheIdentity.modelId(),
                            dimensions(), totalDocs - failedDocs, System.currentTimeMillis()));
                } catch (Exception e) {
                    log.warn("Failed to write the shared schema generation marker: {}", e.getMessage());
                }
            }

            // Best-effort delete of previous documents with different fingerprint
            try {
                String deleteFilter = "nabeh_namespace == 'schema-linking' && nabeh_catalog == '"
                        + catalogName.replace("'", "''") + "' && nabeh_fingerprint != '"
                        + fingerprint.replace("'", "''") + "'";
                FilterExpressionTextParser parser = new FilterExpressionTextParser();
                vectorStore.delete(parser.parse(deleteFilter));
            } catch (Exception e) {
                log.warn("Best-effort deletion of previous schema generations failed: {}", e.getMessage());
            }

            // Save cache file if configured and store is SimpleVectorStore
            if (cacheFilePath != null && !cacheFilePath.isBlank() && vectorStore instanceof SimpleVectorStore svs) {
                try {
                    svs.save(new File(cacheFilePath));
                } catch (Exception e) {
                    log.warn("Failed to save schema vector store to cache file {}: {}", cacheFilePath, e.getMessage());
                }
            }

        } catch (Exception e) {
            log.warn("Failed to publish schema index: {}", e.getMessage(), e);
            this.status = SchemaLinkingStatus.DEGRADED;
        }
    }

    public <T> T withReadLock(Supplier<T> action) {
        rwLock.readLock().lock();
        try {
            return action.get();
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public void recordAskFailure(String reason) {
        this.status = SchemaLinkingStatus.DEGRADED;
    }

    /**
     * Called when a vector search on a shared store returns no documents. The marker is dropped once per fingerprint
     * and a rebuild is scheduled, so an empty index heals instead of being trusted forever.
     */
    public void invalidateSharedGeneration(String reason) {
        if (generationMarker == null) {
            return;
        }
        String fingerprint = cacheIdentity.semanticFingerprint();
        if (fingerprint.equals(invalidatedFingerprint)) {
            return;
        }
        invalidatedFingerprint = fingerprint;
        String catalogName = semanticModel.catalog().trim();
        try {
            generationMarker.clear(catalogName);
        } catch (Exception e) {
            log.warn("Failed to clear the shared schema generation marker: {}", e.getMessage());
        }
        log.warn("Shared {} schema index returned no documents ({}); dropping the marker and rebuilding", storeType,
                reason);
        rebuild();
    }

    private @Nullable SchemaGeneration readMarker(String catalogName) {
        try {
            return generationMarker != null ? generationMarker.read(catalogName) : null;
        } catch (Exception e) {
            log.debug("Failed to read the shared schema generation marker; treating it as a miss: {}", e.getMessage());
            return null;
        }
    }

    private int dimensions() {
        try {
            return embeddingModel.dimensions();
        } catch (Exception e) {
            return 0;
        }
    }

    public boolean isUp() {
        return status == SchemaLinkingStatus.UP && currentGeneration.get() != null;
    }

    public SchemaLinkingStatus getStatus() {
        return status;
    }

    public @Nullable IndexGeneration currentGeneration() {
        return currentGeneration.get();
    }

    public Map<String, SchemaFragment> catalog() {
        return catalog;
    }

    public SchemaLinkingHealth health() {
        IndexGeneration gen = currentGeneration.get();
        int docCount = gen != null ? gen.documentCount() : 0;
        String fp = gen != null ? gen.fingerprint() : cacheIdentity.semanticFingerprint();
        String fpTruncated = fp.substring(0, Math.min(12, fp.length()));
        int dims = dimensions();
        String storeScope = "memory".equals(storeType) ? "local" : "shared";
        return new SchemaLinkingHealth(status, docCount, fpTruncated, dims, storeScope, storeType);
    }

    public static boolean containsNonDefaultScript(SemanticModel model, LanguagePacks packs) {
        var detector = packs.scriptDetector();
        for (SemanticTable t : model.tables()) {
            if (detector.containsNonDefaultScript(t.description()))
                return true;
            for (String s : t.synonyms())
                if (detector.containsNonDefaultScript(s))
                    return true;
            for (SemanticColumn c : t.columns()) {
                if (detector.containsNonDefaultScript(c.description()))
                    return true;
            }
        }
        for (SemanticBusinessTerm term : model.businessTerms()) {
            if (detector.containsNonDefaultScript(term.definition()))
                return true;
            for (String s : term.synonyms())
                if (detector.containsNonDefaultScript(s))
                    return true;
        }
        return false;
    }

    @Override
    public void stop() {
        this.running = false;
        if (ownsExecutor) {
            executor.shutdownNow();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return 1000;
    }
}
