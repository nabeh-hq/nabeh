package io.github.nabehhq.nabeh.mcp;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class McpAuditTest {

    @Test
    void publishedEventsAreRedactedUnlessRawTextIsEnabled() {
        NabehMcpProperties properties = new NabehMcpProperties();
        properties.getAudit().setEnabled(true);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        McpAudit audit = new McpAudit(properties, publisher, null);

        audit.record(record());

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(captor.capture());
        McpAudit.AuditRecord published = (McpAudit.AuditRecord) captor.getValue();
        assertThat(published.sql()).isNull();
        assertThat(published.question()).isNull();
        assertThat(published.actorId()).isEqualTo("ada");
    }

    @Test
    void rawTextIsPublishedWhenBothOptInsAreEnabled() {
        NabehMcpProperties properties = new NabehMcpProperties();
        properties.getAudit().setEnabled(true);
        properties.getAudit().setIncludeSql(true);
        properties.getAudit().setIncludeQuestion(true);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        McpAudit audit = new McpAudit(properties, publisher, null);

        audit.record(record());

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(captor.capture());
        McpAudit.AuditRecord published = (McpAudit.AuditRecord) captor.getValue();
        assertThat(published.sql()).isEqualTo("SELECT 1");
        assertThat(published.question()).isEqualTo("revenue");
    }

    private static McpAudit.AuditRecord record() {
        return new McpAudit.AuditRecord(Instant.parse("2026-10-29T00:00:00Z"), "req-1", "ada", null, "ask", "success",
                null, 12L, 1, 42L, "SELECT 1", "revenue", "127.0.0.1", "HTTP/1.1");
    }
}
