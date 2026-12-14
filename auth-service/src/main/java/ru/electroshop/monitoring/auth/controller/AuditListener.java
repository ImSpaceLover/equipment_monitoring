package ru.electroshop.monitoring.auth.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import ru.electroshop.monitoring.auth.service.AuditService;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.kafka.Topics;
import ru.electroshop.monitoring.common.messages.AuditEvent;

/** Topic "audit" (all services -> auth) -> audit_log. Group auth-service, auto-offset-reset earliest. */
@Component
public class AuditListener {
    private static final Logger log = LoggerFactory.getLogger(AuditListener.class);
    private final AuditService auditService;

    public AuditListener(AuditService auditService) {
        this.auditService = auditService;
    }

    @KafkaListener(topics = Topics.AUDIT, groupId = "auth-service",
            properties = "auto.offset.reset=earliest")
    public void onAudit(String json) {
        AuditEvent event;
        try {
            event = KafkaJson.read(json, AuditEvent.class);
        } catch (Exception e) {
            log.warn("Skipping malformed audit message: {}", e.getMessage());
            return;
        }
        if (event == null) {
            return;
        }
        auditService.store(event);
    }
}
