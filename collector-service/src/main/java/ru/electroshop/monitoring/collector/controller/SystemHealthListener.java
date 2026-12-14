package ru.electroshop.monitoring.collector.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import ru.electroshop.monitoring.collector.service.FailureService;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.kafka.Topics;
import ru.electroshop.monitoring.common.messages.SystemHealth;
import ru.electroshop.monitoring.common.model.HealthKind;

/**
 * system.health from other services: STORAGE_ERROR / SERVICE_DOWN are stored in system_failure (kind storage / other;
 * one open row per source and kind), RESTORED of the same source resolves them. Nothing is re-published (the
 * original message already reached diagnostics), which avoids loops. Own messages (source collector) are ignored.
 */
@Component
public class SystemHealthListener {
    private static final Logger log = LoggerFactory.getLogger(SystemHealthListener.class);
    private final FailureService failures;

    public SystemHealthListener(FailureService failures) {
        this.failures = failures;
    }

    @KafkaListener(topics = Topics.SYSTEM_HEALTH, groupId = "collector-service")
    public void onHealth(String json) {
        try {
            SystemHealth h = KafkaJson.read(json, SystemHealth.class);
            if (h == null || h.source() == null || FailureService.SOURCE.equals(h.source())) {
                return;
            }
            if (HealthKind.STORAGE_ERROR.name().equals(h.kind()) || HealthKind.SERVICE_DOWN.name().equals(h.kind())) {
                failures.storeExternal(h);
            } else if (HealthKind.RESTORED.name().equals(h.kind()) && h.failureId() == null) {
                failures.resolveExternal(h);
            }
        } catch (Exception e) {
            log.warn("system.health message ignored: {} ({})", e.toString(), json);
        }
    }
}
