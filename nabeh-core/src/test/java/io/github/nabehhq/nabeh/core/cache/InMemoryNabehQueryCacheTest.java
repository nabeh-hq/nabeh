package io.github.nabehhq.nabeh.core.cache;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class InMemoryNabehQueryCacheTest {

    private CachedSql sampleSql(String sql) {
        return new CachedSql(sql, "explanation", "en");
    }

    @Test
    void putAndGetReturnsCachedResult() {
        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(100, Duration.ofMinutes(10));
        CachedSql result = sampleSql("SELECT 1");

        cache.put("key1", result);

        assertThat(cache.get("key1")).isPresent().contains(result);
        assertThat(cache.size()).isEqualTo(1);
    }

    @Test
    void expiredEntriesAreNotReturned() throws InterruptedException {
        // Very short TTL for test
        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(100, Duration.ofMillis(50));
        CachedSql result = sampleSql("SELECT 1");

        cache.put("key1", result);
        assertThat(cache.get("key1")).isPresent();

        Thread.sleep(70);

        assertThat(cache.get("key1")).isEmpty();
    }

    @Test
    void maxSizeEnforcesEviction() {
        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(2, Duration.ofMinutes(10));

        cache.put("key1", sampleSql("SELECT 1"));
        cache.put("key2", sampleSql("SELECT 2"));
        cache.put("key3", sampleSql("SELECT 3"));

        assertThat(cache.size()).isLessThanOrEqualTo(2);
        // The newest entry must be present
        assertThat(cache.get("key3")).isPresent();
    }

    @Test
    void invalidateAllClearsAllEntries() {
        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(100, Duration.ofMinutes(10));
        cache.put("key1", sampleSql("SELECT 1"));
        cache.put("key2", sampleSql("SELECT 2"));

        cache.invalidateAll();

        assertThat(cache.size()).isEqualTo(0);
        assertThat(cache.get("key1")).isEmpty();
    }

    @Test
    void invalidateRemovesOneKeyAndMatchingSqlInTheSamePartition() {
        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(100, Duration.ofMinutes(10));
        cache.put("exact", "show orders", "retail", sampleSql("SELECT 1"));
        cache.put("paraphrase", "list orders", "retail", sampleSql("SELECT 1"));
        cache.put("other", "show orders", "hr", sampleSql("SELECT 1"));

        cache.invalidate("exact");
        assertThat(cache.get("exact")).isEmpty();
        assertThat(cache.get("paraphrase")).isPresent();

        cache.invalidateMatching("retail", "SELECT 1");
        assertThat(cache.get("paraphrase")).isEmpty();
        assertThat(cache.get("other")).isPresent();
    }

    @Test
    void queryCacheKeyNormalizesWhitespaceAndCasing() {
        String key1 = QueryCacheKey.of("  What is Total Sales?  ", "retail", "h2", "UTC", true);
        String key2 = QueryCacheKey.of("what is total sales?", "RETAIL", "H2", "UTC", true);

        assertThat(key1).isEqualTo(key2);
    }

    @Test
    void queryCacheKeyConversationalAndArabicEquivalence() {
        String key1 = QueryCacheKey.of("Show paid orders", "retail", "postgres", "UTC", false);
        String key2 = QueryCacheKey.of("Can you please show me paid orders?", "retail", "postgres", "UTC", false);
        String key3 = QueryCacheKey.of("orders paid", "retail", "postgres", "UTC", false);

        assertThat(key1).isEqualTo(key2).isEqualTo(key3);

        String arKey1 = QueryCacheKey.of("ما هي الطلبات المدفوعة؟", "retail", "postgres", "UTC", false);
        String arKey2 = QueryCacheKey.of("اعرض لي الطلبات المدفوعه من فضلك", "retail", "postgres", "UTC", false);
        assertThat(arKey1).isEqualTo(arKey2);
    }
}
