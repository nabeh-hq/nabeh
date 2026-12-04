package io.github.nabehhq.nabeh.properties.storage;

import org.jspecify.annotations.Nullable;

/**
 * Base configuration for Redis storage.
 */
public class RedisConfig {
    private String host = "localhost";
    private int port = 6379;
    private @Nullable String password;
    private int database = 0;
    private boolean ssl = false;

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public @Nullable String getPassword() {
        return password;
    }

    public void setPassword(@Nullable String password) {
        this.password = password;
    }

    public int getDatabase() {
        return database;
    }

    public void setDatabase(int database) {
        this.database = database;
    }

    public boolean isSsl() {
        return ssl;
    }

    public void setSsl(boolean ssl) {
        this.ssl = ssl;
    }
}
