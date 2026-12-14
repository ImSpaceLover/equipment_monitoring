package ru.electroshop.monitoring.processing.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import ru.electroshop.monitoring.processing.service.TelemetryProcessor;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.kafka.Topics;
import ru.electroshop.monitoring.common.messages.TelemetryRaw;

@Component
public class TelemetryListener {
    private static final Logger log = LoggerFactory.getLogger(TelemetryListener.class);
    private final TelemetryProcessor processor;

    public TelemetryListener(TelemetryProcessor processor) {
        this.processor = processor;
    }

    @KafkaListener(topics = Topics.TELEMETRY_RAW, groupId = "processing-service")
    public void onRaw(String json) {
        TelemetryRaw raw;
        try {
            raw = KafkaJson.read(json, TelemetryRaw.class);
        } catch (Exception e) {
            log.warn("telemetry.raw message ignored (not parsable): {}", json);
            return;
        }
        try {
            processor.process(raw);
        } catch (Exception e) {
            log.error("telemetry.raw processing failed for {}: {}", raw, e.toString(), e);
        }
    }
}
