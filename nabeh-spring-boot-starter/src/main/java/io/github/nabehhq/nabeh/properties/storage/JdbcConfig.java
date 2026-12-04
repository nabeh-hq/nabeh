package io.github.nabehhq.nabeh.properties.storage;

import org.jspecify.annotations.Nullable;

/**
 * Base configuration for JDBC storage.
 */
public class JdbcConfig {
    private @Nullable String url;
    private @Nullable String username;
    private @Nullable String password;
    private @Nullable String driverClassName;
    private int maximumPoolSize = 2;

    public @Nullable String getUrl() {
        return url;
    }

    public void setUrl(@Nullable String url) {
        this.url = url;
    }

    public @Nullable String getUsername() {
        return username;
    }

    public void setUsername(@Nullable String username) {
        this.username = username;
    }

    public @Nullable String getPassword() {
        return password;
    }

    public void setPassword(@Nullable String password) {
        this.password = password;
    }

    public @Nullable String getDriverClassName() {
        return driverClassName;
    }

    public void setDriverClassName(@Nullable String driverClassName) {
        this.driverClassName = driverClassName;
    }

    public int getMaximumPoolSize() {
        return maximumPoolSize;
    }

    public void setMaximumPoolSize(int maximumPoolSize) {
        this.maximumPoolSize = maximumPoolSize;
    }
}
