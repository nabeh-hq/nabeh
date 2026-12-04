package io.github.nabehhq.nabeh.cache;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CachingEmbeddingModelTest {

    private EmbeddingModel delegate;
    private CachingEmbeddingModel cachingModel;

    @BeforeEach
    void setUp() {
        delegate = mock(EmbeddingModel.class);
        cachingModel = new CachingEmbeddingModel(delegate, 2);
    }

    @Test
    void constructor_withNullDelegate_throwsNpe() {
        assertThatThrownBy(() -> new CachingEmbeddingModel(null)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("delegate");
    }

    @Test
    void embedString_cachesVectorOnRepeatedCall() {
        float[] vector = new float[] { 0.1f, 0.2f, 0.3f };
        when(delegate.embed("test query")).thenReturn(vector);

        float[] first = cachingModel.embed("test query");
        float[] second = cachingModel.embed("test query");

        assertThat(first).isEqualTo(vector);
        assertThat(second).isEqualTo(vector);
        verify(delegate, times(1)).embed("test query");
        assertThat(cachingModel.size()).isEqualTo(1);
    }

    @Test
    void embedDocument_cachesVectorOnRepeatedCall() {
        float[] vector = new float[] { 0.5f, 0.6f };
        Document doc = new Document("document content");
        when(delegate.getEmbeddingContent(doc)).thenReturn("document content");
        when(delegate.embed(doc)).thenReturn(vector);

        float[] first = cachingModel.embed(doc);
        float[] second = cachingModel.embed(doc);

        assertThat(first).isEqualTo(vector);
        assertThat(second).isEqualTo(vector);
        verify(delegate, times(1)).embed(doc);
        assertThat(cachingModel.size()).isEqualTo(1);
    }

    @Test
    void lruEviction_whenCapacityExceeded_removesEldest() {
        // CachingEmbeddingModel min capacity is 16
        CachingEmbeddingModel model = new CachingEmbeddingModel(delegate, 16);
        when(delegate.embed(anyString())).thenAnswer(invocation -> new float[] { 0.1f });

        for (int i = 0; i < 20; i++) {
            model.embed("query-" + i);
        }

        assertThat(model.size()).isLessThanOrEqualTo(17);
    }

    @Test
    void dimensions_delegatesToUnderlyingModel() {
        when(delegate.dimensions()).thenReturn(1536);
        assertThat(cachingModel.dimensions()).isEqualTo(1536);
        verify(delegate).dimensions();
    }
}
