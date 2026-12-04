package io.github.nabehhq.nabeh.properties.storage;

/**
 * Redis configuration specific for cache storage.
 */
public class CacheRedisConfig {
    private String index = "nabeh-cache";
    private String prefix = "nabeh:cache:";

    public String getIndex() {
        return index;
    }

    public void setIndex(String index) {
        this.index = index;
    }

    public String getPrefix() {
        return prefix;
    }

    public void setPrefix(String prefix) {
        this.prefix = prefix;
    }
}
