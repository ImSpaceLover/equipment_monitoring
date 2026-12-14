package ru.electroshop.monitoring.diagnostics.repository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.kafka.Topics;
import ru.electroshop.monitoring.common.messages.AlertMessage;
import ru.electroshop.monitoring.common.messages.ThermalCalc;

/** Kafka producer of thermal.calc and alerts (key = equipment code, value = JSON). */
@Component
public class KafkaPublisher {
    private static final Logger log = LoggerFactory.getLogger(KafkaPublisher.class);
    private final KafkaTemplate<String, String> kafka;

    public KafkaPublisher(KafkaTemplate<String, String> kafka) {
        this.kafka = kafka;
    }

    public void thermalCalc(ThermalCalc calc) {
        send(Topics.THERMAL_CALC, calc.equipmentId(), KafkaJson.write(calc));
    }

    public void alert(AlertMessage alert) {
        send(Topics.ALERTS, alert.equipmentId(), KafkaJson.write(alert));
    }

    private void send(String topic, String key, String json) {
        try {
            kafka.send(topic, key, json).whenComplete((r, ex) -> {
                if (ex != null) {
                    log.warn("Kafka send to {} failed: {}", topic, ex.getMessage());
                }
            });
        } catch (Exception e) {
            log.warn("Kafka send to {} failed: {}", topic, e.getMessage());
        }
    }
}
