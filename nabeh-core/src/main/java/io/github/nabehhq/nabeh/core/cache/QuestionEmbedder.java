package io.github.nabehhq.nabeh.core.cache;

import org.jspecify.annotations.NullMarked;

/**
 * Functional interface for embedding natural language text into dense float vectors. Used for Tier-2 semantic vector
 * cache matching. Pure Java interface with zero Spring dependencies.
 */
@NullMarked
@FunctionalInterface
public interface QuestionEmbedder {

    /**
     * Embeds the given text into a dense float vector.
     *
     * @param text
     *            the text to embed
     *
     * @return dense float array representation
     */
    float[] embed(String text);
}
