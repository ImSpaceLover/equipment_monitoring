package ru.electroshop.monitoring.auth.controller;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.electroshop.monitoring.auth.service.AuditService;
import ru.electroshop.monitoring.common.messages.AuditEvent;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class AuditListenerTest {
    @Test
    void parsesJsonOfTopicAudit() {
        AuditService service = mock(AuditService.class);
        new AuditListener(service).onAudit("""
                {"ts":"2026-07-10T06:00:00Z","userLogin":"engineer","action":"WARNING_ACK","objectType":"WARNING",
                 "objectId":42,"details":{"level":2,"comment":"ok"},"extra":"ignored"}""");
        ArgumentCaptor<AuditEvent> c = ArgumentCaptor.forClass(AuditEvent.class);
        verify(service).store(c.capture());
        AuditEvent e = c.getValue();
        assertThat(e.ts()).isEqualTo(Instant.parse("2026-07-10T06:00:00Z"));
        assertThat(e.userLogin()).isEqualTo("engineer");
        assertThat(e.action()).isEqualTo("WARNING_ACK");
        assertThat(e.objectType()).isEqualTo("WARNING");
        assertThat(e.objectId()).isEqualTo(42L);
        assertThat(e.details()).containsEntry("level", 2).containsEntry("comment", "ok");
    }

    @Test
    void skipsMalformedMessages() {
        AuditService service = mock(AuditService.class);
        new AuditListener(service).onAudit("not json");
        verify(service, never()).store(any());
    }
}
