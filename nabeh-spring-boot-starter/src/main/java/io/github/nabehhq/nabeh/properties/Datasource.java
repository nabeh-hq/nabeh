package io.github.nabehhq.nabeh.properties;

import java.time.Duration;

import org.jspecify.annotations.Nullable;

/**
 * Configuration for the Nabeh datasource connection.
 */
public class Datasource {
    private @Nullable String url;
    private @Nullable String username;
    private @Nullable String password;
    private @Nullable String driverClassName;
    private int maximumPoolSize = Runtime.getRuntime().availableProcessors();
    private Duration connectionTimeout = Duration.ofSeconds(30);
    private boolean requireReadOnly = true;

    public boolean isRequireReadOnly() {
        return requireReadOnly;
    }

    public void setRequireReadOnly(boolean requireReadOnly) {
        this.requireReadOnly = requireReadOnly;
    }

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

    public Duration getConnectionTimeout() {
        return connectionTimeout;
    }

    public void setConnectionTimeout(Duration connectionTimeout) {
        this.connectionTimeout = connectionTimeout;
    }
}
