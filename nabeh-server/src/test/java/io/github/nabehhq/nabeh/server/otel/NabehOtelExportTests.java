package io.github.nabehhq.nabeh.server.otel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import io.github.nabehhq.nabeh.server.NabehServerApplication;
import io.micrometer.registry.otlp.OtlpMetricsSender;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.logs.data.Body;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.export.BatchLogRecordProcessor;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NabehOtelExportTests {

    private static final String EXCLUDES = "spring.autoconfigure.exclude=io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration,"
            + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
            + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
            + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,"
            + "org.springframework.boot.data.jdbc.autoconfigure.DataJdbcAutoConfiguration,"
            + "org.springframework.boot.liquibase.autoconfigure.LiquibaseAutoConfiguration,"
            + "org.springframework.boot.health.autoconfigure.contributor.DataSourceHealthContributorAutoConfiguration";

    @AfterEach
    void resetLogbackAppender() {
        OpenTelemetryAppender.install(OpenTelemetry.noop());
    }

    @Test
    void defaultPropertiesDisableExportAndTheJarHasNoManagementKeys() throws Exception {
        String properties = Files.readString(Path.of("src/main/resources/application.properties").toAbsolutePath());
        assertThat(properties).contains("nabeh.otel.enabled=false");
        // The jar properties must not contain OTel export endpoints or management.otlp.* keys.
        // Actuator management.* keys (health, info) are fine.
        assertThat(properties).doesNotContain("management.opentelemetry.").doesNotContain("management.otlp.")
                .doesNotContain("management.tracing.export.").doesNotContain("management.logging.export.");
        assertThat(properties).doesNotContain("http://").doesNotContain("https://");

        try (ConfigurableApplicationContext context = boot("nabeh.otel.enabled=false", "nabeh.enabled=false",
                "nabeh.report.enabled=false", EXCLUDES)) {
            assertThat(context.getEnvironment().getProperty("management.tracing.export.enabled")).isEqualTo("false");
            assertThat(context.getEnvironment().getProperty("management.tracing.export.zipkin.enabled"))
                    .isEqualTo("false");
            assertThat(context.getEnvironment().getProperty("management.tracing.export.otlp.enabled"))
                    .isEqualTo("false");
            // management.logging.export.otlp.enabled is not a standard Boot property;
            // log export is disabled by not writing the log endpoint.
            assertThat(context.getEnvironment().getProperty("management.opentelemetry.logging.export.otlp.endpoint"))
                    .isNull();
            assertThat(context.getEnvironment().getProperty("management.otlp.metrics.export.enabled"))
                    .isEqualTo("false");
            assertThat(context.getBeanProvider(NabehOtelConfiguration.class).getIfAvailable()).isNull();
        }
    }

    @Test
    void hostTargetMapsEverySignalAndOverwritesAPresetMetricsUrl() {
        try (ConfigurableApplicationContext context = boot("nabeh.enabled=false", "nabeh.report.enabled=false",
                EXCLUDES, "nabeh.otel.enabled=true", "nabeh.otel.host=openobserve", "nabeh.otel.port=5080",
                "nabeh.otel.path=/api/default", "nabeh.otel.authorization=Basic secret-value",
                "management.otlp.metrics.export.url=http://preset.example/v1/metrics")) {
            MapPropertySource written = (MapPropertySource) context.getEnvironment().getPropertySources()
                    .get(NabehOtelEnvironmentPostProcessor.SOURCE);
            assertThat(written).as("nabehOtelExport property source should exist").isNotNull();
            assertThat(written.getProperty("management.opentelemetry.tracing.export.otlp.endpoint"))
                    .isEqualTo("http://openobserve:5080/api/default/v1/traces");
            assertThat(written.getProperty("management.opentelemetry.logging.export.otlp.endpoint"))
                    .isEqualTo("http://openobserve:5080/api/default/v1/logs");
            assertThat(written.getProperty("management.otlp.metrics.export.url"))
                    .isEqualTo("http://openobserve:5080/api/default/v1/metrics");
            assertThat(written.getProperty("management.opentelemetry.tracing.export.otlp.headers.Authorization"))
                    .isEqualTo("Basic secret-value");
            assertThat(written.getProperty("management.opentelemetry.logging.export.otlp.headers.Authorization"))
                    .isEqualTo("Basic secret-value");
            assertThat(written.getProperty("management.otlp.metrics.export.headers.Authorization"))
                    .isEqualTo("Basic secret-value");
            assertThat(written.getProperty("management.otlp.metrics.export.aggregationTemporality"))
                    .isEqualTo("cumulative");
            assertThat(context.getEnvironment().getProperty("management.otlp.metrics.export.url"))
                    .isEqualTo("http://openobserve:5080/api/default/v1/metrics");
            assertThat(context.getBean(SpanExporter.class)).isInstanceOf(NabehRedactingSpanExporter.class);
            assertThat(context.getBean(LogRecordExporter.class)).isInstanceOf(NabehRedactingLogRecordExporter.class);
        }
    }

    @Test
    void endpointAndGrpcFormsFollowTheTransport() {
        try (ConfigurableApplicationContext http = boot("nabeh.enabled=false", "nabeh.report.enabled=false", EXCLUDES,
                "nabeh.otel.enabled=true", "nabeh.otel.endpoint=http://otel-collector:4318")) {
            assertThat(http.getEnvironment().getProperty("management.opentelemetry.tracing.export.otlp.endpoint"))
                    .isEqualTo("http://otel-collector:4318/v1/traces");
            assertThat(http.getEnvironment().getProperty("management.opentelemetry.logging.export.otlp.endpoint"))
                    .isEqualTo("http://otel-collector:4318/v1/logs");
            assertThat(http.getEnvironment().getProperty("management.otlp.metrics.export.url"))
                    .isEqualTo("http://otel-collector:4318/v1/metrics");
            assertThat(http.getEnvironment().getProperty("management.otlp.metrics.export.aggregationTemporality"))
                    .isEqualTo("cumulative");
            assertThat(http.getEnvironment().getProperty("management.opentelemetry.tracing.export.otlp.transport"))
                    .isEqualTo("http");
        }

        try (ConfigurableApplicationContext grpc = boot("nabeh.enabled=false", "nabeh.report.enabled=false", EXCLUDES,
                "nabeh.otel.enabled=true", "nabeh.otel.transport=grpc",
                "nabeh.otel.endpoint=http://otel-collector:4317")) {
            assertThat(grpc.getEnvironment().getProperty("management.opentelemetry.tracing.export.otlp.endpoint"))
                    .isEqualTo("http://otel-collector:4317");
            assertThat(grpc.getEnvironment().getProperty("management.opentelemetry.tracing.export.otlp.transport"))
                    .isEqualTo("grpc");
            assertThat(grpc.getEnvironment().getProperty("management.otlp.metrics.export.enabled")).isEqualTo("false");
            assertThat(grpc.getEnvironment().getProperty("management.otlp.metrics.export.url"))
                    .isNotEqualTo("http://otel-collector:4317");
        }

        try (ConfigurableApplicationContext metrics = boot("nabeh.enabled=false", "nabeh.report.enabled=false",
                EXCLUDES, "nabeh.otel.enabled=true", "nabeh.otel.transport=grpc",
                "nabeh.otel.endpoint=http://otel-collector:4317",
                "nabeh.otel.metrics-endpoint=http://otel-collector:4318")) {
            assertThat(metrics.getEnvironment().getProperty("management.otlp.metrics.export.url"))
                    .isEqualTo("http://otel-collector:4318/v1/metrics");
            assertThat(metrics.getEnvironment().getProperty("management.otlp.metrics.export.aggregationTemporality"))
                    .isEqualTo("cumulative");
            assertThat(metrics.getEnvironment().getProperty("management.opentelemetry.tracing.export.otlp.transport"))
                    .isEqualTo("grpc");
        }
    }

    @Test
    void missingTargetOrConflictingTargetOrShortStatementsFailStartup() {
        assertThatThrownBy(
                () -> boot("nabeh.enabled=false", "nabeh.report.enabled=false", EXCLUDES, "nabeh.otel.enabled=true"))
                        .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> boot("nabeh.enabled=false", "nabeh.report.enabled=false", EXCLUDES,
                "nabeh.otel.enabled=true", "nabeh.otel.endpoint=http://otel-collector:4318",
                "nabeh.otel.host=openobserve", "nabeh.otel.port=5080")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> boot("nabeh.enabled=false", "nabeh.report.enabled=false", EXCLUDES,
                "nabeh.otel.enabled=true", "nabeh.otel.endpoint=http://otel-collector:4318",
                "nabeh.otel.metrics-endpoint=http://otel-collector:4318")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> boot("nabeh.enabled=false", EXCLUDES, "nabeh.otel.statement-max-length=8"))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void redactingExporterDropsUnknownAttributesAndARewritingFailure() {
        CopyOnWriteArrayList<SpanData> spans = new CopyOnWriteArrayList<>();
        SpanExporter delegate = capturingSpans(spans);
        NabehRedactingSpanExporter exporter = new NabehRedactingSpanExporter(delegate, false);
        SpanData source = mock(SpanData.class);
        when(source.getAttributes()).thenReturn(Attributes.of(AttributeKey.stringKey("outcome"), "success",
                AttributeKey.stringKey("mystery"), "drop-me", AttributeKey.stringKey("baggage.user"), "ada"));
        when(source.getEvents()).thenReturn(List.of(EventData.create(1L, "exception",
                Attributes.of(AttributeKey.stringKey("exception.type"), "java.sql.SQLException",
                        AttributeKey.stringKey("exception.message"), "Duplicate entry 'sentinel-literal'",
                        AttributeKey.stringKey("exception.stacktrace"), "stack"))));
        assertThat(exporter.export(List.of(source)).isSuccess()).isTrue();
        assertThat(spans.get(0).getAttributes().get(AttributeKey.stringKey("mystery"))).isNull();
        assertThat(spans.get(0).getAttributes().get(AttributeKey.stringKey("baggage.user"))).isNull();
        assertThat(spans.get(0).getAttributes().get(AttributeKey.stringKey("outcome"))).isEqualTo("success");
        assertThat(spans.get(0).getEvents().get(0).getAttributes().get(AttributeKey.stringKey("exception.message")))
                .doesNotContain("sentinel-literal").contains("?");

        SpanData broken = mock(SpanData.class);
        when(broken.getAttributes()).thenThrow(new IllegalStateException("rewrite"));
        CopyOnWriteArrayList<SpanData> leaked = new CopyOnWriteArrayList<>();
        assertThat(new NabehRedactingSpanExporter(capturingSpans(leaked), false).export(List.of(broken)).isSuccess())
                .isTrue();
        assertThat(leaked).isEmpty();
    }

    @Test
    void redactingExporterKeepsTheAdmissionLinkAndDropsUnknownLinkAttributes() {
        CopyOnWriteArrayList<SpanData> spans = new CopyOnWriteArrayList<>();
        NabehRedactingSpanExporter exporter = new NabehRedactingSpanExporter(capturingSpans(spans), false);
        SpanData source = mock(SpanData.class);
        when(source.getAttributes()).thenReturn(Attributes.empty());
        when(source.getEvents()).thenReturn(List.of());
        String traceId = "0123456789abcdef0123456789abcdef";
        String spanId = "0123456789abcdef";
        when(source.getLinks()).thenReturn(List.of(
                LinkData.create(SpanContext.create(traceId, spanId, TraceFlags.getSampled(), TraceState.getDefault()),
                        Attributes.of(AttributeKey.stringKey("mystery"), "drop-me", AttributeKey.stringKey("outcome"),
                                "success"))));

        assertThat(exporter.export(List.of(source)).isSuccess()).isTrue();

        assertThat(spans.get(0).getLinks()).hasSize(1);
        assertThat(spans.get(0).getLinks().get(0).getSpanContext().getTraceId()).isEqualTo(traceId);
        assertThat(spans.get(0).getLinks().get(0).getSpanContext().getSpanId()).isEqualTo(spanId);
        assertThat(spans.get(0).getLinks().get(0).getAttributes().get(AttributeKey.stringKey("mystery"))).isNull();
        assertThat(spans.get(0).getLinks().get(0).getAttributes().get(AttributeKey.stringKey("outcome")))
                .isEqualTo("success");
    }

    @Test
    void logBodyWithInterpolatedSqlIsRedactedAndAnExplainWarningIsOnlyMasked() {
        CopyOnWriteArrayList<String> bodies = new CopyOnWriteArrayList<>();
        LogRecordExporter delegate = new LogRecordExporter() {
            @Override
            public CompletableResultCode export(Collection<LogRecordData> logs) {
                logs.forEach(log -> bodies.add(log.getBody().asString()));
                return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode flush() {
                return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode shutdown() {
                return CompletableResultCode.ofSuccess();
            }
        };
        NabehRedactingLogRecordExporter exporter = new NabehRedactingLogRecordExporter(delegate, false);
        exporter.export(List.of(log("WARN ran SELECT id FROM orders WHERE name = 'sentinel'"),
                log("EXPLAIN inspection failed or unsupported: Duplicate entry 'sentinel-literal'")));
        assertThat(bodies).containsExactly("[redacted]", "EXPLAIN inspection failed or unsupported: Duplicate entry ?");
        assertThat(bodies).noneMatch(body -> body.contains("mystery"));
    }

    private static LogRecordData log(String body) {
        LogRecordData record = mock(LogRecordData.class);
        when(record.getBody()).thenReturn(Body.string(body));
        when(record.getAttributes()).thenReturn(Attributes.of(AttributeKey.stringKey("mystery"), "no",
                AttributeKey.stringKey("code.filepath"), "Planner.java"));
        return record;
    }

    private static SpanExporter capturingSpans(CopyOnWriteArrayList<SpanData> spans) {
        return new SpanExporter() {
            @Override
            public CompletableResultCode export(Collection<SpanData> batch) {
                spans.addAll(batch);
                return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode flush() {
                return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode shutdown() {
                return CompletableResultCode.ofSuccess();
            }
        };
    }

    private static ConfigurableApplicationContext boot(String... args) {
        List<String> run = new ArrayList<>();
        for (String arg : args) {
            run.add("--" + arg);
        }
        SpringApplication application = new SpringApplicationBuilder(NabehServerApplication.class,
                NoOpOtlpTransportConfig.class).web(WebApplicationType.NONE).build();
        // Manually invoke the EnvironmentPostProcessor before the context refreshes,
        // because SpringApplicationBuilder in WebApplicationType.NONE mode does not
        // trigger SpringFactoriesLoader for EnvironmentPostProcessor registration.
        NabehOtelEnvironmentPostProcessor postProcessor = new NabehOtelEnvironmentPostProcessor();
        application.addInitializers(context -> {
            postProcessor.postProcessEnvironment((ConfigurableEnvironment) context.getEnvironment(), application);
        });
        return application.run(run.toArray(String[]::new));
    }

    /**
     * Replaces OTLP network processors and metrics sender in tests so context shutdown never attempts DNS or HTTP/gRPC
     * export to unreachable hosts while keeping OTLP auto-configurations and redaction wrappers active.
     */
    @ConditionalOnProperty(prefix = "nabeh.otel", name = "enabled", havingValue = "true")
    static final class NoOpOtlpTransportConfig {

        @Bean
        BatchLogRecordProcessor noOpBatchLogRecordProcessor() {
            return BatchLogRecordProcessor.builder(LogRecordExporter.composite()).build();
        }

        @Bean
        BatchSpanProcessor noOpBatchSpanProcessor() {
            return BatchSpanProcessor.builder(SpanExporter.composite()).build();
        }

        @Bean
        OtlpMetricsSender noOpOtlpMetricsSender() {
            return request -> {
            };
        }
    }
}
