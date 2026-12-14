package ru.electroshop.monitoring.common.kafka;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * All Kafka values are plain JSON strings (StringSerializer / StringDeserializer, no type headers),
 * so that Java and Python services interoperate. Use this mapper to convert DTO records.
 */
public final class KafkaJson {
    public static final JsonMapper MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private KafkaJson() {
    }

    public static String write(Object value) {
        return MAPPER.writeValueAsString(value);
    }

    public static <T> T read(String json, Class<T> type) {
        return MAPPER.readValue(json, type);
    }
}
