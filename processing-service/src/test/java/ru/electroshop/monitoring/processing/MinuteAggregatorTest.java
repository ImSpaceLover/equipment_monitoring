package ru.electroshop.monitoring.processing;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.processing.service.MinuteAggregator;
import ru.electroshop.monitoring.common.messages.TelemetryValid;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MinuteAggregatorTest {
    private static final Instant M0 = Instant.parse("2026-07-10T06:00:00Z");

    @Test
    void meanOfValidSamplesFlushedOnNextMinute() {
        MinuteAggregator a = new MinuteAggregator();
        assertTrue(a.add(1, "TSN-1", "TOP_OIL", M0.plusSeconds(1), 50.0, true, null, 0).isEmpty());
        assertTrue(a.add(1, "TSN-1", "TOP_OIL", M0.plusSeconds(20), 52.0, true, null, 1).isEmpty());
        assertTrue(a.add(1, "TSN-1", "TOP_OIL", M0.plusSeconds(40), 99.0, false, "RATE", 2).isEmpty());
        List<TelemetryValid> out = a.add(1, "TSN-1", "TOP_OIL", M0.plusSeconds(61), 53.0, true, null, 3);
        assertEquals(1, out.size());
        TelemetryValid v = out.getFirst();
        assertEquals(M0, v.ts());
        assertEquals(51.0, v.value(), 1e-9);
        assertEquals("valid", v.validity());
        assertNull(v.reasonCode());
        assertFalse(v.isCalculated());
        assertEquals("TSN-1", v.equipmentId());
        assertEquals("TOP_OIL", v.parameterCode());
    }

    @Test
    void minuteWithoutValidSamplesIsInvalidWithLastReason() {
        MinuteAggregator a = new MinuteAggregator();
        a.add(1, "TSN-1", "TOP_OIL", M0.plusSeconds(5), 70.0, false, "RATE", 0);
        a.add(1, "TSN-1", "TOP_OIL", M0.plusSeconds(10), 70.0, false, "STUCK", 0);
        TelemetryValid v = a.add(1, "TSN-1", "TOP_OIL", M0.plusSeconds(60), 70.0, false, "STUCK", 0).getFirst();
        assertNull(v.value());
        assertEquals("invalid", v.validity());
        assertEquals("STUCK", v.reasonCode());
    }

    @Test
    void channelsAreIndependent() {
        MinuteAggregator a = new MinuteAggregator();
        a.add(1, "TSN-1", "TOP_OIL", M0, 50.0, true, null, 0);
        assertTrue(a.add(2, "TSN-1", "AMBIENT", M0.plusSeconds(70), 20.0, true, null, 0).isEmpty());
        assertEquals(2, a.size());
    }

    @Test
    void idleBucketIsFlushedAfterFiveWallSeconds() {
        MinuteAggregator a = new MinuteAggregator();
        a.add(1, "TSN-1", "TOP_OIL", M0, 50.0, true, null, 10_000);
        assertTrue(a.flushIdle(14_000, 5_000).isEmpty());
        List<TelemetryValid> out = a.flushIdle(15_000, 5_000);
        assertEquals(1, out.size());
        assertEquals(50.0, out.getFirst().value());
        assertEquals(0, a.size());
    }

    @Test
    void demoModeOneSamplePerMinute() {
        MinuteAggregator a = new MinuteAggregator();
        for (int i = 0; i < 5; i++) {
            List<TelemetryValid> out = a.add(1, "TSN-1", "I_HV", M0.plusSeconds(60L * i), 1000.0 + i, true, null, i);
            if (i > 0) {
                assertEquals(M0.plusSeconds(60L * (i - 1)), out.getFirst().ts());
                assertEquals(1000.0 + i - 1, out.getFirst().value());
            }
        }
    }
}
