package ru.electroshop.monitoring.diagnostics.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MonitorQualityTest {
    @ParameterizedTest(name = "valid {0} / expected {1}, restored {2} -> {3}")
    @CsvSource({
            "5, 5, 0, valid",
            "4, 5, 1, partial",
            "1, 5, 0, partial",
            "0, 5, 5, restored",
            "0, 5, 2, restored",
            "0, 5, 0, missing",
            "0, 0, 0, missing",
    })
    void bucketQuality(int valid, int expected, int restored, String quality) {
        assertThat(MonitorQuality.classify(valid, expected, restored)).isEqualTo(quality);
    }

    @Test
    void minuteDataIsStaleAfterTwoNominalPeriods() {
        Instant modelTo = Instant.parse("2026-07-10T09:00:00Z");
        assertThat(MonitorQuality.minuteStale(Instant.parse("2026-07-10T08:59:00Z"), modelTo)).isFalse();
        assertThat(MonitorQuality.minuteStale(Instant.parse("2026-07-10T08:57:00Z"), modelTo)).isFalse(); // 120 s
        assertThat(MonitorQuality.minuteStale(Instant.parse("2026-07-10T08:56:00Z"), modelTo)).isTrue();  // 180 s
        assertThat(MonitorQuality.minuteStale(Instant.parse("2026-07-10T08:56:00Z"), null)).isFalse();
    }

    @Test
    void mlHourIsOverdueFifteenModelMinutesAfterTheNextExpectedHour() {
        Instant h = Instant.parse("2026-07-10T07:00:00Z"); // 10:00-11:00 MSK; the 11:00 output is due at 12:00
        assertThat(MonitorQuality.hourStale(h, Instant.parse("2026-07-10T09:15:00Z"))).isFalse();
        assertThat(MonitorQuality.hourStale(h, Instant.parse("2026-07-10T09:16:00Z"))).isTrue(); // 12:16 MSK
    }

    @Test
    void watermarkAndEventHour() {
        assertThat(MonitorQuality.watermark(Instant.parse("2026-07-10T08:59:00Z")))
                .isEqualTo(Instant.parse("2026-07-10T09:00:00Z"));
        assertThat(MonitorQuality.watermark(null)).isNull();
        assertThat(MonitorQuality.lastCompletedHour(Instant.parse("2026-07-10T09:00:00Z")))
                .containsExactly(Instant.parse("2026-07-10T08:00:00Z"), Instant.parse("2026-07-10T09:00:00Z"));
        assertThat(MonitorQuality.lastCompletedHour(Instant.parse("2026-07-10T09:37:00Z")))
                .containsExactly(Instant.parse("2026-07-10T08:00:00Z"), Instant.parse("2026-07-10T09:00:00Z"));
        assertThat(MonitorQuality.lastCompletedHour(null)).isNull();
    }

    @Test
    void naturalEquipmentOrder() {
        List<String> codes = new ArrayList<>(List.of("TSN-10", "TSN-2", "TSN-1", "TSN-11", "TSN-02", "T-1"));
        codes.sort(MonitorQuality.NATURAL);
        assertThat(codes).containsExactly("T-1", "TSN-1", "TSN-02", "TSN-2", "TSN-10", "TSN-11");
    }
}
