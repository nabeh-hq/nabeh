package io.github.nabehhq.nabeh.mcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.slf4j.MarkerFactory;
import org.springframework.context.ApplicationEventPublisher;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * Optional structured audit. One append-only event per tool call, emitted best-effort on a dedicated logger and as an
 * application event hosts can sink to JDBC. A sink failure never fails the tool call.
 */
public class McpAudit {

    private static final Logger AUDIT = LoggerFactory.getLogger("NABEH_MCP_AUDIT");
    private static final Marker MARKER = MarkerFactory.getMarker("NABEH_MCP_AUDIT");

    private final NabehMcpProperties properties;
    private final @Nullable ApplicationEventPublisher publisher;
    private final @Nullable MeterRegistry meterRegistry;

    public McpAudit(NabehMcpProperties properties, @Nullable ApplicationEventPublisher publisher,
            @Nullable MeterRegistry meterRegistry) {
        this.properties = properties;
        this.publisher = publisher;
        this.meterRegistry = meterRegistry;
    }

    public void record(AuditRecord record) {
        if (!properties.getAudit().isEnabled()) {
            return;
        }
        try {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("ts", record.timestamp());
            event.put("requestId", record.requestId());
            event.put("actorId", record.actorId());
            event.put("tenantId", record.tenantId());
            event.put("tool", record.tool());
            event.put("outcome", record.outcome());
            event.put("errorCode", record.errorCode());
            event.put("durationMs", record.durationMs());
            event.put("rowCount", record.rowCount());
            event.put("bytes", record.bytes());
            event.put("sqlHash", hash(record.sql()));
            event.put("questionHash", hash(record.question()));
            if (properties.getAudit().isIncludeSql() && record.sql() != null) {
                event.put("sql", record.sql());
            }
            if (properties.getAudit().isIncludeQuestion() && record.question() != null) {
                event.put("question", record.question());
            }
            event.put("remoteAddress", record.remoteAddress());
            event.put("protocolVersion", record.protocolVersion());
            AUDIT.info(MARKER, Json.write(event));
            if (publisher != null) {
                publisher.publishEvent(redact(record));
            }
        } catch (RuntimeException ex) {
            if (meterRegistry != null) {
                meterRegistry.counter("nabeh.mcp.audit.dropped").increment();
            }
            AUDIT.debug("MCP audit event dropped: {}", ex.getMessage());
        }
    }

    private AuditRecord redact(AuditRecord record) {
        boolean includeSql = properties.getAudit().isIncludeSql();
        boolean includeQuestion = properties.getAudit().isIncludeQuestion();
        if (includeSql && includeQuestion) {
            return record;
        }
        return new AuditRecord(record.timestamp(), record.requestId(), record.actorId(), record.tenantId(),
                record.tool(), record.outcome(), record.errorCode(), record.durationMs(), record.rowCount(),
                record.bytes(), includeSql ? record.sql() : null, includeQuestion ? record.question() : null,
                record.remoteAddress(), record.protocolVersion());
    }

    static String hash(@Nullable String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            return "";
        }
    }

    public record AuditRecord(Instant timestamp, String requestId, String actorId, @Nullable String tenantId,
            String tool, String outcome, @Nullable String errorCode, long durationMs, int rowCount, long bytes,
            @Nullable String sql, @Nullable String question, @Nullable String remoteAddress,
            @Nullable String protocolVersion) {
    }
}
