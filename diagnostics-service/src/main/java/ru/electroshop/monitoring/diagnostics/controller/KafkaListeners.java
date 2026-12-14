package ru.electroshop.monitoring.diagnostics.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.kafka.Topics;
import ru.electroshop.monitoring.common.messages.MlResidual;
import ru.electroshop.monitoring.common.messages.TelemetryValid;
import ru.electroshop.monitoring.diagnostics.service.ThermalService;
import ru.electroshop.monitoring.diagnostics.service.WebSocketPublisher;

/** Kafka consumers (group diagnostics-service). Values are JSON strings. */
@Component
public class KafkaListeners {
    private static final Logger log = LoggerFactory.getLogger(KafkaListeners.class);
    private final ThermalService thermal;
    private final WebSocketPublisher ws;

    public KafkaListeners(ThermalService thermal, WebSocketPublisher ws) {
        this.thermal = thermal;
        this.ws = ws;
    }

    @KafkaListener(id = "diag-telemetry", topics = Topics.TELEMETRY_VALID)
    public void telemetry(String json) {
        try {
            thermal.onTelemetry(KafkaJson.read(json, TelemetryValid.class));
        } catch (Exception e) {
            log.warn("Bad telemetry.valid message {}: {}", json, e.getMessage());
        }
    }

    @KafkaListener(id = "diag-ml", topics = Topics.ML_RESIDUAL)
    public void mlResidual(String json) {
        try {
            thermal.onMlResidual(KafkaJson.read(json, MlResidual.class));
        } catch (Exception e) {
            log.warn("Bad ml.residual message {}: {}", json, e.getMessage());
        }
    }

    @KafkaListener(id = "diag-health", topics = Topics.SYSTEM_HEALTH)
    public void health(String json) {
        ws.rawJson(WebSocketPublisher.TOPIC_HEALTH, json);
    }

    @KafkaListener(id = "diag-notifications", topics = Topics.NOTIFICATIONS)
    public void notifications(String json) {
        ws.rawJson(WebSocketPublisher.TOPIC_NOTIFICATIONS, json);
    }
}
