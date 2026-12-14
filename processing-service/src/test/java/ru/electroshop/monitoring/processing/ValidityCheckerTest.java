package ru.electroshop.monitoring.processing;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.processing.service.ValidityChecker;
import ru.electroshop.monitoring.processing.service.ValidityChecker.Result;
import ru.electroshop.monitoring.processing.service.ValidityChecker.Rule;
import ru.electroshop.monitoring.processing.service.ValidityChecker.State;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ValidityCheckerTest {
    /** TOP_OIL rule of the seed: -45..130 degC, 5 degC/min, stuck 0.5 h. */
    private static final Rule TOP_OIL = new Rule(-45.0, 130.0, 5.0, 0.5);
    private static final Instant T0 = Instant.parse("2026-07-10T06:00:00Z");

    private static Instant min(int m) {
        return T0.plus(Duration.ofMinutes(m));
    }

    @Test
    void validValueInRange() {
        Result r = ValidityChecker.check(TOP_OIL, new State(), T0, 55.0, "Good");
        assertTrue(r.valid());
    }

    @Test
    void outOfRangeIsRange() {
        State st = new State();
        assertEquals("RANGE", ValidityChecker.check(TOP_OIL, st, T0, 131.0, "Good").reasonCode());
        assertEquals("RANGE", ValidityChecker.check(TOP_OIL, st, min(1), -50.0, "Good").reasonCode());
        assertEquals("RANGE", ValidityChecker.check(TOP_OIL, st, min(2), null, "Good").reasonCode());
    }

    @Test
    void badOpcStatusIsOpcStatusFirst() {
        Result r = ValidityChecker.check(TOP_OIL, new State(), T0, 500.0, "Bad_SensorFailure");
        assertFalse(r.valid());
        assertEquals("OPC_STATUS", r.reasonCode());
    }

    @Test
    void rateUsesModelMinutes() {
        State st = new State();
        assertTrue(ValidityChecker.check(TOP_OIL, st, min(0), 50.0, "Good").valid());
        assertEquals("RATE", ValidityChecker.check(TOP_OIL, st, min(1), 56.0, "Good").reasonCode());
        // 10 degC within 3 minutes of the last valid value = 3.3 degC/min -> valid
        assertTrue(ValidityChecker.check(TOP_OIL, st, min(3), 60.0, "Good").valid());
    }

    @Test
    void rateGuardForFastSamples() {
        State st = new State();
        assertTrue(ValidityChecker.check(TOP_OIL, st, T0, 50.0, "Good").valid());
        // two samples 1 s apart: dt guarded by max(dt, 1 min), 4 degC -> 4 degC/min -> valid
        assertTrue(ValidityChecker.check(TOP_OIL, st, T0.plusSeconds(1), 54.0, "Good").valid());
    }

    @Test
    void spikeFlagsOnlyTheSpikeSample() {
        State st = new State();
        double[] values = {60.0, 60.2, 100.2, 60.4, 60.5};
        String[] expected = {null, null, "RATE", null, null};
        for (int i = 0; i < values.length; i++) {
            Result r = ValidityChecker.check(TOP_OIL, st, min(i), values[i], "Good");
            assertEquals(expected[i], r.reasonCode(), "sample " + i);
        }
    }

    @Test
    void stuckAfterStuckHoursUntilValueChanges() {
        State st = new State();
        // 0.5 h = 30 model minutes; samples every model minute with the same value
        for (int m = 0; m <= 30; m++) {
            assertTrue(ValidityChecker.check(TOP_OIL, st, min(m), 70.0, "Good").valid(), "minute " + m);
        }
        assertEquals("STUCK", ValidityChecker.check(TOP_OIL, st, min(31), 70.0, "Good").reasonCode());
        assertEquals("STUCK", ValidityChecker.check(TOP_OIL, st, min(40), 70.0, "Good").reasonCode());
        assertTrue(ValidityChecker.check(TOP_OIL, st, min(41), 70.3, "Good").valid());
    }

    @Test
    void noRuleMeansValid() {
        State st = new State();
        assertTrue(ValidityChecker.check(Rule.NONE, st, T0, 1e9, "Good").valid());
        assertTrue(ValidityChecker.check(null, st, min(1), -1e9, "Good").valid());
    }
}
