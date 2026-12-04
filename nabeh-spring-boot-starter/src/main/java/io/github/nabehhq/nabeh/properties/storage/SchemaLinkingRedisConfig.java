package io.github.nabehhq.nabeh.properties.storage;

/**
 * Redis configuration specific for schema linking. Redis schema index store options. {@code index} is the Redis index
 * name. {@code prefix} is the key prefix.
 */
public class SchemaLinkingRedisConfig {
    private String index = "nabeh-schema";
    private String prefix = "nabeh:schema:";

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
