package ru.electroshop.monitoring.processing.repository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.kafka.Topics;
import ru.electroshop.monitoring.common.messages.SystemHealth;
import ru.electroshop.monitoring.common.messages.TelemetryValid;

import java.util.concurrent.atomic.AtomicLong;

/** Kafka producer of processing: telemetry.valid (key = equipment code) and system.health. */
@Component
public class ProcessingProducer {
    private static final Logger log = LoggerFactory.getLogger(ProcessingProducer.class);
    private final KafkaTemplate<String, String> kafka;
    private final AtomicLong lastErrorLog = new AtomicLong();

    public ProcessingProducer(KafkaTemplate<String, String> kafka) {
        this.kafka = kafka;
    }

    public void sendValid(TelemetryValid v) {
        send(Topics.TELEMETRY_VALID, v.equipmentId(), KafkaJson.write(v));
    }

    public void sendHealth(SystemHealth h) {
        send(Topics.SYSTEM_HEALTH, h.equipmentId() != null ? h.equipmentId() : "processing", KafkaJson.write(h));
    }

    private void send(String topic, String key, String json) {
        try {
            kafka.send(topic, key, json).whenComplete((r, ex) -> {
                if (ex != null) {
                    logError(topic, ex);
                }
            });
        } catch (Exception ex) {
            logError(topic, ex);
        }
    }

    private void logError(String topic, Throwable ex) {
        long now = System.currentTimeMillis();
        long last = lastErrorLog.get();
        if (now - last > 10_000 && lastErrorLog.compareAndSet(last, now)) {
            log.warn("Kafka send to {} failed: {}", topic, ex.toString());
        }
    }
}
