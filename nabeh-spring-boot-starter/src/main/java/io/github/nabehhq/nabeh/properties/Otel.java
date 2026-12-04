package io.github.nabehhq.nabeh.properties;

import org.jspecify.annotations.Nullable;

/**
 * OpenTelemetry export. The starter only reads the statement flags used by the observation filter. The server
 * post-processor turns {@code nabeh.otel.*} into the Boot export keys. Defaults stay off and carry no URL.
 */
public class Otel {
    private boolean enabled = false;
    private boolean includeStatement = false;
    private int statementMaxLength = 4096;
    private String transport = "http";
    private String metricsEndpoint = "";
    private String endpoint = "";
    private String scheme = "http";
    private String host = "";
    private String port = "";
    private String path = "";
    private String authorization = "";
    private @Nullable String samplingProbability;
    private String environment = "";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isIncludeStatement() {
        return includeStatement;
    }

    public void setIncludeStatement(boolean includeStatement) {
        this.includeStatement = includeStatement;
    }

    public int getStatementMaxLength() {
        return statementMaxLength;
    }

    public void setStatementMaxLength(int statementMaxLength) {
        this.statementMaxLength = statementMaxLength;
    }

    public String getTransport() {
        return transport;
    }

    public void setTransport(String transport) {
        this.transport = transport;
    }

    public String getMetricsEndpoint() {
        return metricsEndpoint;
    }

    public void setMetricsEndpoint(String metricsEndpoint) {
        this.metricsEndpoint = metricsEndpoint;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public String getScheme() {
        return scheme;
    }

    public void setScheme(String scheme) {
        this.scheme = scheme;
    }

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public String getPort() {
        return port;
    }

    public void setPort(String port) {
        this.port = port;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public String getAuthorization() {
        return authorization;
    }

    public void setAuthorization(String authorization) {
        this.authorization = authorization;
    }

    public @Nullable String getSamplingProbability() {
        return samplingProbability;
    }

    public void setSamplingProbability(@Nullable String samplingProbability) {
        this.samplingProbability = samplingProbability;
    }

    public String getEnvironment() {
        return environment;
    }

    public void setEnvironment(String environment) {
        this.environment = environment;
    }
}
