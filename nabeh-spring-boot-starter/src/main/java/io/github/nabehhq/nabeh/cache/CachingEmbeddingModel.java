package io.github.nabehhq.nabeh.cache;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import org.jspecify.annotations.NullMarked;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/**
 * Thread-safe LRU caching decorator for Spring AI {@link EmbeddingModel}. Caches vector embeddings for identical text
 * snippets within a single JVM, avoiding redundant embedding model invocations across query cache lookup, schema
 * linking, and query cache storage.
 */
@NullMarked
public class CachingEmbeddingModel implements EmbeddingModel {

    private final EmbeddingModel delegate;
    private final Map<String, float[]> cache;
    private final int capacity;

    public CachingEmbeddingModel(EmbeddingModel delegate) {
        this(delegate, 512);
    }

    public CachingEmbeddingModel(EmbeddingModel delegate, int capacity) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.capacity = Math.max(16, capacity);
        this.cache = Collections.synchronizedMap(new LinkedHashMap<>(this.capacity, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, float[]> eldest) {
                return size() > CachingEmbeddingModel.this.capacity;
            }
        });
    }

    @Override
    public float[] embed(String text) {
        Objects.requireNonNull(text, "text must not be null");
        float[] cached = cache.get(text);
        if (cached != null) {
            return cached.clone();
        }
        float[] vector = delegate.embed(text);
        cache.put(text, vector.clone());
        return vector;
    }

    @Override
    public float[] embed(Document document) {
        Objects.requireNonNull(document, "document must not be null");
        String content = getEmbeddingContent(document);
        float[] cached = cache.get(content);
        if (cached != null) {
            return cached.clone();
        }
        float[] vector = delegate.embed(document);
        cache.put(content, vector.clone());
        return vector;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        return delegate.call(request);
    }

    @Override
    public int dimensions() {
        return delegate.dimensions();
    }

    @Override
    public String getEmbeddingContent(Document document) {
        return delegate.getEmbeddingContent(document);
    }

    public void clear() {
        cache.clear();
    }

    public int size() {
        return cache.size();
    }

    public EmbeddingModel getDelegate() {
        return delegate;
    }
}
