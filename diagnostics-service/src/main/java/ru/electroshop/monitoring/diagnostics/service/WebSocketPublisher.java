package ru.electroshop.monitoring.diagnostics.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeTypeUtils;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Pushes JSON payloads to STOMP topics (simple broker). */
@Service
public class WebSocketPublisher {
    public static final String TOPIC_TELEMETRY = "/topic/telemetry/";
    public static final String TOPIC_WARNINGS = "/topic/warnings";
    public static final String TOPIC_HEALTH = "/topic/health";
    public static final String TOPIC_NOTIFICATIONS = "/topic/notifications";

    private static final Logger log = LoggerFactory.getLogger(WebSocketPublisher.class);
    private static final Map<String, Object> JSON_HEADERS =
            Map.of(MessageHeaders.CONTENT_TYPE, MimeTypeUtils.APPLICATION_JSON);

    private final SimpMessagingTemplate template;

    public WebSocketPublisher(SimpMessagingTemplate template) {
        this.template = template;
    }

    /** Sends {"type": type, ...fields of value} to /topic/telemetry/{equipmentId}. */
    public void telemetry(String equipmentId, String type, Object value) {
        sendJson(TOPIC_TELEMETRY + equipmentId, typed(type, value));
    }

    public void warning(Object dto) {
        sendJson(TOPIC_WARNINGS, KafkaJson.write(dto));
    }

    /** Forwards a JSON document as is. */
    public void rawJson(String topic, String json) {
        sendJson(topic, json);
    }

    static String typed(String type, Object value) {
        JsonNode tree = KafkaJson.MAPPER.readTree(KafkaJson.write(value));
        ObjectNode node = KafkaJson.MAPPER.createObjectNode();
        node.put("type", type);
        if (tree instanceof ObjectNode o) {
            node.setAll(o);
        }
        return KafkaJson.MAPPER.writeValueAsString(node);
    }

    private void sendJson(String destination, String json) {
        try {
            template.convertAndSend(destination, json.getBytes(StandardCharsets.UTF_8), JSON_HEADERS);
        } catch (Exception e) {
            log.warn("WebSocket send to {} failed: {}", destination, e.getMessage());
        }
    }
}
