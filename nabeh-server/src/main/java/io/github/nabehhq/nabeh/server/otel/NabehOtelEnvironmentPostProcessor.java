package io.github.nabehhq.nabeh.server.otel;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * The only writer of Boot's OpenTelemetry export keys. Operator values under {@code management.opentelemetry.*} and
 * {@code management.otlp.*} are overwritten because this source is added first.
 */
public class NabehOtelEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String SOURCE = "nabehOtelExport";

    private static final List<String> SIGNAL_SUFFIXES = List.of("/v1/traces", "/v1/logs", "/v1/metrics");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        int maxLength = environment.getProperty("nabeh.otel.statement-max-length", Integer.class, 4096);
        if (maxLength < 64) {
            throw new IllegalStateException("nabeh.otel.statement-max-length must be at least 64");
        }
        boolean enabled = environment.getProperty("nabeh.otel.enabled", Boolean.class, false);
        Map<String, Object> written = new LinkedHashMap<>();
        written.put("management.tracing.baggage.enabled", "false");
        if (!enabled) {
            written.put("management.tracing.export.enabled", "false");
            written.put("management.tracing.export.zipkin.enabled", "false");
            written.put("management.tracing.export.otlp.enabled", "false");
            written.put("management.otlp.metrics.export.enabled", "false");
        } else {
            writeEnabled(environment, written);
        }
        environment.getPropertySources().addFirst(new MapPropertySource(SOURCE, written));
    }

    private static void writeEnabled(ConfigurableEnvironment environment, Map<String, Object> written) {
        String transport = environment.getProperty("nabeh.otel.transport", "http").trim().toLowerCase(Locale.ROOT);
        if (!"http".equals(transport) && !"grpc".equals(transport)) {
            throw new IllegalStateException("nabeh.otel.transport must be http or grpc");
        }
        String endpoint = blankToEmpty(environment.getProperty("nabeh.otel.endpoint"));
        String host = blankToEmpty(environment.getProperty("nabeh.otel.host"));
        String port = blankToEmpty(environment.getProperty("nabeh.otel.port"));
        String path = blankToEmpty(environment.getProperty("nabeh.otel.path"));
        String scheme = blankToEmpty(environment.getProperty("nabeh.otel.scheme", "http"));
        String metricsEndpoint = blankToEmpty(environment.getProperty("nabeh.otel.metrics-endpoint"));
        boolean endpointSet = !endpoint.isEmpty();
        boolean hostSet = !host.isEmpty() && !port.isEmpty();
        if (host.isEmpty() != port.isEmpty()) {
            throw new IllegalStateException("nabeh.otel.host and nabeh.otel.port must both be set");
        }
        if (endpointSet == hostSet) {
            throw new IllegalStateException(
                    "nabeh.otel.enabled=true requires exactly one target: endpoint, or host and port");
        }
        if ("grpc".equals(transport) && !path.isEmpty()) {
            throw new IllegalStateException("nabeh.otel.path is not allowed when nabeh.otel.transport=grpc");
        }
        if ("http".equals(transport) && !metricsEndpoint.isEmpty()) {
            throw new IllegalStateException("nabeh.otel.metrics-endpoint is only used when nabeh.otel.transport=grpc");
        }
        rejectSignalSuffix(endpoint, "nabeh.otel.endpoint");
        rejectSignalSuffix(path, "nabeh.otel.path");
        rejectSignalSuffix(metricsEndpoint, "nabeh.otel.metrics-endpoint");

        String base = endpointSet ? stripTrailingSlash(endpoint) : hostBase(scheme, host, port, path);
        String authorization = blankToEmpty(environment.getProperty("nabeh.otel.authorization"));
        written.put("management.tracing.export.enabled", "true");
        written.put("management.tracing.export.zipkin.enabled", "false");
        written.put("management.tracing.export.otlp.enabled", "true");
        written.put("management.opentelemetry.tracing.export.otlp.transport", transport);
        written.put("management.opentelemetry.logging.export.otlp.transport", transport);
        if ("http".equals(transport)) {
            written.put("management.opentelemetry.tracing.export.otlp.endpoint", base + "/v1/traces");
            written.put("management.opentelemetry.logging.export.otlp.endpoint", base + "/v1/logs");
            enableHttpMetrics(written, base + "/v1/metrics", authorization);
        } else {
            written.put("management.opentelemetry.tracing.export.otlp.endpoint", base);
            written.put("management.opentelemetry.logging.export.otlp.endpoint", base);
            if (metricsEndpoint.isEmpty()) {
                written.put("management.otlp.metrics.export.enabled", "false");
            } else {
                String metricsBase = stripTrailingSlash(metricsEndpoint);
                String metricsScheme = schemeOf(metricsBase);
                if (!"http".equals(metricsScheme) && !"https".equals(metricsScheme)) {
                    throw new IllegalStateException("nabeh.otel.metrics-endpoint must be an http or https URL");
                }
                enableHttpMetrics(written, metricsBase + "/v1/metrics", authorization);
            }
        }
        copyAuthorization(written, "management.opentelemetry.tracing.export.otlp.headers.Authorization", authorization);
        copyAuthorization(written, "management.opentelemetry.logging.export.otlp.headers.Authorization", authorization);

        String sampling = blankToEmpty(environment.getProperty("nabeh.otel.sampling-probability"));
        if (!sampling.isEmpty()) {
            written.put("management.tracing.sampling.probability", sampling);
        }
        String deployment = blankToEmpty(environment.getProperty("nabeh.otel.environment"));
        if (!deployment.isEmpty()) {
            written.put("management.opentelemetry.resource-attributes.deployment.environment", deployment);
        }
        String existingCorrelation = blankToEmpty(environment.getProperty("logging.pattern.correlation"));
        if (!existingCorrelation.contains("%X{traceId}") || !existingCorrelation.contains("%X{spanId}")) {
            written.put("logging.pattern.correlation", "[%X{traceId:-},%X{spanId:-}] ");
        }
    }

    /**
     * Cumulative temporality. OpenObserve charts counters with PromQL {@code rate()} and {@code increase()}, which stay
     * at 0 for delta samples, so the explorer shows no data.
     */
    private static void enableHttpMetrics(Map<String, Object> written, String metricsUrl, String authorization) {
        written.put("management.otlp.metrics.export.enabled", "true");
        written.put("management.otlp.metrics.export.url", metricsUrl);
        written.put("management.otlp.metrics.export.aggregationTemporality", "cumulative");
        copyAuthorization(written, "management.otlp.metrics.export.headers.Authorization", authorization);
    }

    private static void copyAuthorization(Map<String, Object> written, String key, String authorization) {
        if (!authorization.isEmpty()) {
            written.put(key, authorization);
        }
    }

    private static String hostBase(String scheme, String host, String port, String path) {
        String normalizedScheme = scheme.isEmpty() ? "http" : scheme;
        String suffix = path.isEmpty() ? "" : (path.startsWith("/") ? path : "/" + path);
        return stripTrailingSlash(normalizedScheme + "://" + host + ":" + port + suffix);
    }

    private static void rejectSignalSuffix(String value, String property) {
        if (value.isEmpty()) {
            return;
        }
        String trimmed = stripTrailingSlash(value);
        for (String suffix : SIGNAL_SUFFIXES) {
            if (trimmed.endsWith(suffix)) {
                throw new IllegalStateException(property + " must not end with " + suffix);
            }
        }
    }

    static String receiverHost(ConfigurableEnvironment environment) {
        String endpoint = blankToEmpty(environment.getProperty("nabeh.otel.endpoint"));
        if (!endpoint.isEmpty()) {
            return hostOf(endpoint);
        }
        return blankToEmpty(environment.getProperty("nabeh.otel.host"));
    }

    static String receiverScheme(ConfigurableEnvironment environment) {
        String endpoint = blankToEmpty(environment.getProperty("nabeh.otel.endpoint"));
        if (!endpoint.isEmpty()) {
            return schemeOf(endpoint);
        }
        String metrics = blankToEmpty(environment.getProperty("nabeh.otel.metrics-endpoint"));
        if (!metrics.isEmpty()
                && "grpc".equalsIgnoreCase(blankToEmpty(environment.getProperty("nabeh.otel.transport", "http")))) {
            return schemeOf(metrics);
        }
        return blankToEmpty(environment.getProperty("nabeh.otel.scheme", "http"));
    }

    static boolean loopback(String host) {
        if (host == null) {
            return false;
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        return "localhost".equals(normalized) || "127.0.0.1".equals(normalized) || "::1".equals(normalized)
                || "0:0:0:0:0:0:0:1".equals(normalized);
    }

    private static String hostOf(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? "" : host;
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    private static String schemeOf(String url) {
        try {
            String scheme = URI.create(url).getScheme();
            return scheme == null ? "" : scheme.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    private static String stripTrailingSlash(String value) {
        String current = value;
        while (current.endsWith("/")) {
            current = current.substring(0, current.length() - 1);
        }
        return current;
    }

    private static String blankToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
