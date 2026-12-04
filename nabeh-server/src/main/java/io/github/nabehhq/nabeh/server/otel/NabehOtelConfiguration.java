package io.github.nabehhq.nabeh.server.otel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;

import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.handler.DefaultTracingObservationHandler;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.trace.export.SpanExporter;

/**
 * Active only when export is on. Installs the log appender, replaces Boot's tracing handler so report and schedule
 * spans can carry a link, and wraps the OTLP exporters with the redactors.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "nabeh.otel", name = "enabled", havingValue = "true")
public class NabehOtelConfiguration {

    private static final Logger log = LoggerFactory.getLogger(NabehOtelConfiguration.class);

    @Bean
    static NabehOtelStartupWarnings nabehOtelStartupWarnings(Environment environment) {
        return new NabehOtelStartupWarnings(environment);
    }

    @Bean
    DefaultTracingObservationHandler defaultTracingObservationHandler(Tracer tracer) {
        return new NabehLinkingTracingObservationHandler(tracer);
    }

    @Bean
    static BeanPostProcessor nabehRedactingExporterPostProcessor(Environment environment) {
        boolean includeStatement = environment.getProperty("nabeh.otel.include-statement", Boolean.class, false);
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof NabehRedactingSpanExporter || bean instanceof NabehRedactingLogRecordExporter) {
                    return bean;
                }
                if (bean instanceof SpanExporter spanExporter) {
                    return new NabehRedactingSpanExporter(spanExporter, includeStatement);
                }
                if (bean instanceof LogRecordExporter logRecordExporter) {
                    return new NabehRedactingLogRecordExporter(logRecordExporter, includeStatement);
                }
                return bean;
            }
        };
    }

    @Bean
    NabehOpenTelemetryAppenderInstalled nabehOpenTelemetryAppenderInstalled(OpenTelemetry openTelemetry) {
        OpenTelemetryAppender.install(openTelemetry);
        return new NabehOpenTelemetryAppenderInstalled();
    }

    static final class NabehOpenTelemetryAppenderInstalled {
    }

    static final class NabehOtelStartupWarnings {
        NabehOtelStartupWarnings(Environment environment) {
            ConfigurableEnvironment env = (ConfigurableEnvironment) environment;
            if (environment.getProperty("nabeh.otel.include-statement", Boolean.class, false)) {
                log.warn("nabeh.otel.include-statement is true; questions and SQL are exported to {}",
                        NabehOtelEnvironmentPostProcessor.receiverHost(env));
            }
            String authorization = environment.getProperty("nabeh.otel.authorization", "");
            String scheme = NabehOtelEnvironmentPostProcessor.receiverScheme(env);
            String host = NabehOtelEnvironmentPostProcessor.receiverHost(env);
            if (authorization != null && !authorization.isBlank() && "http".equalsIgnoreCase(scheme)
                    && !NabehOtelEnvironmentPostProcessor.loopback(host)) {
                log.warn("nabeh.otel.authorization is sent in clear text to {}", host);
            }
            String transport = environment.getProperty("nabeh.otel.transport", "http");
            String metrics = environment.getProperty("nabeh.otel.metrics-endpoint", "");
            if ("grpc".equalsIgnoreCase(transport) && (metrics == null || metrics.isBlank())) {
                log.info("OTLP metrics export is disabled; /actuator/metrics still serves meters");
            }
        }
    }
}
