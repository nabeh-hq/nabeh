package io.github.nabehhq.nabeh.core.cache;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SemanticNabehQueryCacheTest {

    private final Clock fixedClock = Clock.fixed(Instant.parse("2026-10-19T10:00:00Z"), ZoneOffset.UTC);

    private CachedSql sampleSql(String sql) {
        return new CachedSql(sql, "explanation", "en");
    }

    @Test
    void exactHitReturnsResultViaL1() {
        SemanticNabehQueryCache cache = new SemanticNabehQueryCache(100, Duration.ofMinutes(10), null, 0.90,
                fixedClock);
        CachedSql result = sampleSql("SELECT * FROM customers");

        cache.put("key1", "top customers", "retail", result);

        assertThat(cache.get("key1", "top customers", "retail")).isPresent().contains(result);
    }

    @Test
    void semanticHitWhenSimilarityExceedsThreshold() {
        // Stub embedder:
        // "top customers" -> [1.0, 0.0]
        // "best clients" -> [0.98, 0.1] (cosine similarity ~ 0.995 > 0.90)
        QuestionEmbedder embedder = text -> switch (text) {
            case "top customers" -> new float[] { 1.0f, 0.0f };
            case "best clients" -> new float[] { 0.98f, 0.1f };
            default -> new float[] { 0.0f, 1.0f };
        };

        SemanticNabehQueryCache cache = new SemanticNabehQueryCache(100, Duration.ofMinutes(10), embedder, 0.90,
                fixedClock);
        CachedSql result = sampleSql("SELECT * FROM customers ORDER BY revenue DESC");

        cache.put("key-top-customers", "top customers", "retail", result);

        // Different question and key, but semantically equivalent in the same partition
        var hit = cache.get("key-best-clients", "best clients", "retail");
        assertThat(hit).isPresent().contains(result);
    }

    @Test
    void semanticMissWhenSimilarityBelowThreshold() {
        QuestionEmbedder embedder = text -> switch (text) {
            case "top customers" -> new float[] { 1.0f, 0.0f };
            case "products in stock" -> new float[] { 0.0f, 1.0f }; // orthogonal, cosine similarity = 0.0
            default -> new float[] { 0.0f, 0.0f };
        };

        SemanticNabehQueryCache cache = new SemanticNabehQueryCache(100, Duration.ofMinutes(10), embedder, 0.90,
                fixedClock);
        cache.put("key1", "top customers", "retail", sampleSql("SELECT * FROM customers"));

        var miss = cache.get("key2", "products in stock", "retail");
        assertThat(miss).isEmpty();
    }

    @Test
    void partitionMismatchPreventsSemanticCrossMatch() {
        // Identical vectors, but different partition (e.g. retail vs hr)
        QuestionEmbedder embedder = text -> new float[] { 1.0f, 0.0f };

        SemanticNabehQueryCache cache = new SemanticNabehQueryCache(100, Duration.ofMinutes(10), embedder, 0.90,
                fixedClock);
        cache.put("key1", "query", "retail", sampleSql("SELECT 1 FROM retail_table"));

        var miss = cache.get("key2", "query", "hr");
        assertThat(miss).isEmpty();
    }

    @Test
    void expiredEntriesAreNotReturnedSemantically() {
        QuestionEmbedder embedder = text -> new float[] { 1.0f, 0.0f };

        // Cache with 5 seconds TTL
        Instant now = Instant.parse("2026-10-19T10:00:00Z");
        MutableClock clock = new MutableClock(now);

        SemanticNabehQueryCache cache = new SemanticNabehQueryCache(100, Duration.ofSeconds(5), embedder, 0.90, clock);
        cache.put("key1", "query", "retail", sampleSql("SELECT 1"));

        // Advance clock past expiration
        clock.setInstant(now.plusSeconds(10));

        var result = cache.get("key2", "query", "retail");
        assertThat(result).isEmpty();
    }

    @Test
    void maxSizeEnforcesEviction() {
        SemanticNabehQueryCache cache = new SemanticNabehQueryCache(2, Duration.ofMinutes(10), null, 0.90, fixedClock);

        cache.put("key1", sampleSql("SELECT 1"));
        cache.put("key2", sampleSql("SELECT 2"));
        cache.put("key3", sampleSql("SELECT 3"));

        assertThat(cache.size()).isLessThanOrEqualTo(2);
        assertThat(cache.get("key3")).isPresent();
    }

    @Test
    void invalidateAllClearsSemanticCache() {
        QuestionEmbedder embedder = text -> new float[] { 1.0f, 0.0f };
        SemanticNabehQueryCache cache = new SemanticNabehQueryCache(100, Duration.ofMinutes(10), embedder, 0.90,
                fixedClock);

        cache.put("key1", "query", "retail", sampleSql("SELECT 1"));
        cache.invalidateAll();

        assertThat(cache.size()).isEqualTo(0);
        assertThat(cache.get("key1", "query", "retail")).isEmpty();
    }

    @Test
    void invalidateMatchingDropsParaphraseCopiesOfTheSameSql() {
        QuestionEmbedder embedder = text -> new float[] { 1.0f, 0.0f };
        SemanticNabehQueryCache cache = new SemanticNabehQueryCache(100, Duration.ofMinutes(10), embedder, 0.90,
                fixedClock);
        CachedSql sql = sampleSql("SELECT 1");
        cache.put("key1", "show orders", "retail", sql);
        cache.get("key2", "list orders", "retail");

        cache.invalidateMatching("retail", "SELECT 1");

        assertThat(cache.get("key1")).isEmpty();
        assertThat(cache.get("key2")).isEmpty();
        assertThat(cache.size()).isEqualTo(0);
    }

    @Test
    void embedderFailureDegradesGracefullyToL1() {
        // Embedder that throws an exception (e.g. external embedding service 503 / 404)
        QuestionEmbedder failingEmbedder = text -> {
            throw new RuntimeException("Model offline or not found");
        };

        SemanticNabehQueryCache cache = new SemanticNabehQueryCache(100, Duration.ofMinutes(10), failingEmbedder, 0.90,
                fixedClock);
        CachedSql result = sampleSql("SELECT 1");

        // Put should not throw
        cache.put("key1", "query", "retail", result);

        // Exact L1 hit still succeeds even though embedder throws
        var exactHit = cache.get("key1", "query", "retail");
        assertThat(exactHit).isPresent().contains(result);

        // L2 lookup fails gracefully returning empty rather than throwing exception
        var miss = cache.get("key2", "different query", "retail");
        assertThat(miss).isEmpty();
    }

    private static class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void setInstant(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
