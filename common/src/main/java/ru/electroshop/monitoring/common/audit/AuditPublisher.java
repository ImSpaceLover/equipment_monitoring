package ru.electroshop.monitoring.common.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.kafka.Topics;
import ru.electroshop.monitoring.common.messages.AuditEvent;
import ru.electroshop.monitoring.common.security.CurrentUser;
import ru.electroshop.monitoring.common.security.MonitoringPrincipal;

import java.time.Instant;
import java.util.Map;

/** Sends user actions to topic "audit"; auth-service stores them in audit_log. */
public class AuditPublisher {
    private static final Logger log = LoggerFactory.getLogger(AuditPublisher.class);
    private final KafkaTemplate<String, String> kafka;

    public AuditPublisher(KafkaTemplate<String, String> kafka) {
        this.kafka = kafka;
    }

    /** Uses the login of the current request user ("system" if none). */
    public void publish(String action, String objectType, Long objectId, Map<String, Object> details) {
        String login = CurrentUser.get().map(MonitoringPrincipal::login).orElse("system");
        publish(login, action, objectType, objectId, details);
    }

    public void publish(String userLogin, String action, String objectType, Long objectId, Map<String, Object> details) {
        AuditEvent e = new AuditEvent(Instant.now(), userLogin, action, objectType, objectId, details);
        try {
            kafka.send(Topics.AUDIT, userLogin, KafkaJson.write(e));
        } catch (Exception ex) {
            log.warn("Audit event not sent: {}", ex.getMessage());
        }
    }
}
