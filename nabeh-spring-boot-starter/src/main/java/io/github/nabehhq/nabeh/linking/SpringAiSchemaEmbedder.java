package io.github.nabehhq.nabeh.linking;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.springframework.ai.embedding.EmbeddingModel;

/**
 * Adapts Spring AI's {@link EmbeddingModel} with timed execution.
 */
public class SpringAiSchemaEmbedder {

    private final EmbeddingModel embeddingModel;
    private final ExecutorService executor;

    public SpringAiSchemaEmbedder(EmbeddingModel embeddingModel) {
        this.embeddingModel = Objects.requireNonNull(embeddingModel, "embeddingModel must not be null");
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
    }

    public float[] embed(String text, Duration timeout) throws Exception {
        Objects.requireNonNull(text, "text must not be null");
        Objects.requireNonNull(timeout, "timeout must not be null");
        return CompletableFuture.supplyAsync(() -> embeddingModel.embed(text), executor).get(timeout.toMillis(),
                TimeUnit.MILLISECONDS);
    }

    public EmbeddingModel getEmbeddingModel() {
        return embeddingModel;
    }
}
