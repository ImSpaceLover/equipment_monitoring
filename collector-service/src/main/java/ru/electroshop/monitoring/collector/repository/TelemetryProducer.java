package ru.electroshop.monitoring.collector.repository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.kafka.Topics;
import ru.electroshop.monitoring.common.messages.SystemHealth;
import ru.electroshop.monitoring.common.messages.TelemetryRaw;

import java.util.concurrent.atomic.AtomicLong;

/** Kafka producer of the collector: telemetry.raw and system.health (key = equipment code). */
@Component
public class TelemetryProducer {
    private static final Logger log = LoggerFactory.getLogger(TelemetryProducer.class);
    private final KafkaTemplate<String, String> kafka;
    private final AtomicLong lastErrorLog = new AtomicLong();

    public TelemetryProducer(KafkaTemplate<String, String> kafka) {
        this.kafka = kafka;
    }

    public void sendRaw(TelemetryRaw raw) {
        send(Topics.TELEMETRY_RAW, raw.equipmentId(), KafkaJson.write(raw));
    }

    public void sendHealth(SystemHealth health) {
        String key = health.equipmentId() != null ? health.equipmentId() : "collector";
        send(Topics.SYSTEM_HEALTH, key, KafkaJson.write(health));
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
