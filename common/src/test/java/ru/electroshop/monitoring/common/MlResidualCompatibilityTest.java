package ru.electroshop.monitoring.common;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.messages.MlResidual;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Old-producer / new-consumer compatibility of ml.residual (the window evidence fields are optional). */
class MlResidualCompatibilityTest {
    @Test
    void oldMessageWithoutEvidenceDeserializes() {
        MlResidual r = KafkaJson.read("""
                {"ts":"2026-07-10T08:00:00Z","equipmentId":"TSN-1","modelVersion":"v7","predicted":69.98,
                 "measured":71.4,"E":1.42,"fit":0.79,"level":3}
                """, MlResidual.class);
        assertThat(r.ts()).isEqualTo(Instant.parse("2026-07-10T08:00:00Z"));
        assertThat(r.E()).isEqualTo(1.42);
        assertThat(r.level()).isEqualTo(3);
        assertThat(r.exceedCount()).isNull();
        assertThat(r.windowSize()).isNull();
        assertThat(r.windowContinuous()).isNull();
    }

    @Test
    void newMessageRoundTrips() {
        MlResidual r = KafkaJson.read("""
                {"ts":"2026-07-10T08:00:00Z","equipmentId":"TSN-1","modelVersion":"v7","predicted":69.98,
                 "measured":71.4,"E":1.42,"fit":0.79,"level":4,"exceedCount":1,"windowSize":5,
                 "windowContinuous":false,"unknownField":1}
                """, MlResidual.class);
        assertThat(r.exceedCount()).isEqualTo(1);
        assertThat(r.windowSize()).isEqualTo(5);
        assertThat(r.windowContinuous()).isFalse();
        String json = KafkaJson.write(r);
        assertThat(json).contains("\"E\":1.42", "\"exceedCount\":1", "\"windowSize\":5", "\"windowContinuous\":false");
        assertThat(KafkaJson.read(json, MlResidual.class)).isEqualTo(r);
        assertThat(new MlResidual(r.ts(), "TSN-1", "v7", 1.0, 2.0, 1.0, 0.5, 2).windowSize()).isNull();
    }
}
