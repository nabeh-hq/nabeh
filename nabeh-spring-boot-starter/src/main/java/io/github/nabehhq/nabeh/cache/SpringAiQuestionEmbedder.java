package io.github.nabehhq.nabeh.cache;

import java.util.Objects;

import org.jspecify.annotations.NullMarked;
import org.springframework.ai.embedding.EmbeddingModel;

import io.github.nabehhq.nabeh.core.cache.QuestionEmbedder;

/**
 * Adapter implementing {@link QuestionEmbedder} by delegating to Spring AI's {@link EmbeddingModel}.
 */
@NullMarked
public class SpringAiQuestionEmbedder implements QuestionEmbedder {

    private final EmbeddingModel embeddingModel;

    public SpringAiQuestionEmbedder(EmbeddingModel embeddingModel) {
        this.embeddingModel = Objects.requireNonNull(embeddingModel, "embeddingModel must not be null");
    }

    @Override
    public float[] embed(String text) {
        Objects.requireNonNull(text, "text must not be null");
        return embeddingModel.embed(text);
    }
}
