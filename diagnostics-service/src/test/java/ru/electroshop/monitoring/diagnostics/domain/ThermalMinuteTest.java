package ru.electroshop.monitoring.diagnostics.domain;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.common.messages.TelemetryValid;
import ru.electroshop.monitoring.common.thermal.ThermalConstants;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** Minute assembly of I_HV / AMBIENT / TOP_OIL and the measured vs calculated top-oil source. */
class ThermalMinuteTest {
    static final Instant T0 = Instant.parse("2026-07-10T06:00:00Z");
    static final double RATED = 1924.5;

    static TelemetryValid v(int minute, String code, Double value) {
        return new TelemetryValid(T0.plusSeconds(60L * minute), "TSN-1", code, value, "valid", null, false);
    }

    static TelemetryValid inv(int minute, String code, String reason) {
        return new TelemetryValid(T0.plusSeconds(60L * minute), "TSN-1", code, null, "invalid", reason, false);
    }

    @Test
    void minuteCompletesWhenAllThreeArrived() {
        MinuteAssembler a = new MinuteAssembler();
        assertThat(a.accept(v(0, "I_HV", 1924.5))).isEmpty();
        assertThat(a.accept(v(0, "U_LV", 10.5))).isEmpty(); // ignored parameter
        assertThat(a.accept(v(0, "AMBIENT", 20.0))).isEmpty();
        List<MinuteAssembler.MinuteInput> out = a.accept(v(0, "TOP_OIL", 64.0));
        assertThat(out).hasSize(1);
        MinuteAssembler.MinuteInput in = out.get(0);
        assertThat(in.ts()).isEqualTo(T0);
        assertThat(in.iHv()).isEqualTo(1924.5);
        assertThat(in.thetaA()).isEqualTo(20.0);
        assertThat(in.topOilMeasured()).isEqualTo(64.0);
        // late message of the computed minute is ignored
        assertThat(a.accept(v(0, "TOP_OIL", 70.0))).isEmpty();
    }

    @Test
    void laterMinuteCompletesPendingOneWithLastKnownValues() {
        MinuteAssembler a = new MinuteAssembler();
        a.accept(v(0, "I_HV", 1000.0));
        a.accept(v(0, "AMBIENT", 15.0));
        a.accept(v(0, "TOP_OIL", 50.0));
        a.accept(v(1, "I_HV", 1100.0)); // AMBIENT and TOP_OIL of minute 1 are missing
        List<MinuteAssembler.MinuteInput> out = a.accept(v(2, "I_HV", 1200.0));
        assertThat(out).hasSize(1);
        assertThat(out.get(0).ts()).isEqualTo(T0.plusSeconds(60));
        assertThat(out.get(0).iHv()).isEqualTo(1100.0);
        assertThat(out.get(0).thetaA()).isEqualTo(15.0);
        assertThat(out.get(0).ambientFromLastKnown()).isTrue();
        assertThat(out.get(0).topOilMeasured()).isEqualTo(50.0); // carried for a few minutes
    }

    @Test
    void invalidTopOilSwitchesToCalculated() {
        MinuteAssembler a = new MinuteAssembler();
        a.accept(v(0, "I_HV", 1924.5));
        a.accept(v(0, "AMBIENT", 20.0));
        a.accept(v(0, "TOP_OIL", 64.0));
        a.accept(v(1, "I_HV", 1924.5));
        a.accept(v(1, "AMBIENT", 20.0));
        List<MinuteAssembler.MinuteInput> out = a.accept(inv(1, "TOP_OIL", "STUCK"));
        assertThat(out).hasSize(1);
        assertThat(out.get(0).topOilMeasured()).isNull();
        assertThat(out.get(0).topOilReason()).isEqualTo("STUCK");
    }

    @Test
    void invalidLoadUsesLastValid() {
        MinuteAssembler a = new MinuteAssembler();
        a.accept(v(0, "I_HV", 1500.0));
        a.accept(v(0, "AMBIENT", 20.0));
        a.accept(v(0, "TOP_OIL", 64.0));
        a.accept(inv(1, "I_HV", "RANGE"));
        a.accept(v(1, "AMBIENT", 21.0));
        MinuteAssembler.MinuteInput in = a.accept(v(1, "TOP_OIL", 64.5)).get(0);
        assertThat(in.iHv()).isEqualTo(1500.0);
        assertThat(in.iHvFromLastKnown()).isTrue();
        assertThat(in.thetaA()).isEqualTo(21.0);
    }

    @Test
    void nothingComputedBeforeFirstValidLoad() {
        MinuteAssembler a = new MinuteAssembler();
        a.accept(inv(0, "I_HV", "OPC_STATUS"));
        a.accept(v(0, "AMBIENT", 20.0));
        assertThat(a.accept(v(0, "TOP_OIL", 60.0))).isEmpty();
    }

    @Test
    void measuredVsCalculatedSource() {
        ThermalCalculator c = new ThermalCalculator("TSN-1", ThermalConstants.defaultsOnaf(), RATED, 1000, null, 10);
        // steady state K=1, theta_a=20: theta_o ~ 65, theta_h ~ 91 (calculated source)
        StepDetail calc = c.compute(new MinuteAssembler.MinuteInput(T0, RATED, 20, null, "STUCK", false, false))
                .orElseThrow();
        assertThat(calc.thetaOSource()).isEqualTo("calculated");
        assertThat(calc.k()).isCloseTo(1.0, within(1e-9));
        assertThat(calc.thetaOCalc()).isCloseTo(65.0, within(1.0));
        assertThat(calc.thetaOUsed()).isEqualTo(calc.thetaOCalc());
        assertThat(calc.thetaH()).isCloseTo(91.0, within(1.0));
        assertThat(calc.initializedSteadyState()).isTrue();

        // next minute with a valid measured TOP_OIL of 70: theta_h = 70 + Delta_theta_h
        StepDetail meas = c.compute(new MinuteAssembler.MinuteInput(T0.plusSeconds(60), RATED, 20, 70.0, null,
                false, false)).orElseThrow();
        assertThat(meas.thetaOSource()).isEqualTo("measured");
        assertThat(meas.thetaOUsed()).isEqualTo(70.0);
        assertThat(meas.thetaH()).isCloseTo(70.0 + meas.deltaThetaH(), within(1e-9));
        assertThat(meas.thetaOCalc()).isCloseTo(calc.thetaOCalc(), within(1e-6)); // calc model not disturbed
        assertThat(meas.deltaThetaH()).isCloseTo(meas.dth1() - meas.dth2(), within(1e-9));
    }

    @Test
    void wearAccumulatesAndRemainingLife() {
        ThermalConstants k = ThermalConstants.defaultsOnaf();
        ThermalCalculator c = new ThermalCalculator("TSN-1", k, RATED, 1000, null, 10);
        StepDetail d = c.compute(new MinuteAssembler.MinuteInput(T0, RATED, 20, null, null, false, false))
                .orElseThrow();
        assertThat(d.lPrev()).isEqualTo(1000);
        assertThat(d.l()).isCloseTo(1000 + d.v() * k.dt(), within(1e-9));
        assertThat(d.remainingLifeH()).isCloseTo(k.referenceLifeH() - d.l() / 60, within(1e-9));
        assertThat(d.remainingLifePct()).isCloseTo(100 * d.remainingLifeH() / k.referenceLifeH(), within(1e-9));
    }

    @Test
    void gapIsBridgedAndOldMinutesIgnored() {
        ThermalCalculator c = new ThermalCalculator("TSN-1", ThermalConstants.defaultsOnaf(), RATED, 0, null, 100);
        c.compute(new MinuteAssembler.MinuteInput(T0, RATED, 20, null, null, false, false));
        StepDetail d = c.compute(new MinuteAssembler.MinuteInput(T0.plusSeconds(600), 1.3 * RATED, 20, null, null,
                false, false)).orElseThrow();
        assertThat(d.gapSteps()).isEqualTo(9);
        assertThat(d.l()).isGreaterThan(10 * 0.44); // 11 minutes of wear at V >= 0.45 (theta_h ~ 91 at K=1)
        assertThat(c.compute(new MinuteAssembler.MinuteInput(T0.plusSeconds(300), RATED, 20, null, null, false,
                false))).isEmpty();
        assertThat(c.find(T0.plusSeconds(600))).contains(d);
        assertThat(c.find(T0.plusSeconds(300))).map(StepDetail::ts).contains(T0);
    }

    @Test
    void wearNotCountedTwiceAfterRestart() {
        ThermalCalculator c = new ThermalCalculator("TSN-1", ThermalConstants.defaultsOnaf(), RATED, 500,
                T0.plusSeconds(60), 10);
        StepDetail old = c.compute(new MinuteAssembler.MinuteInput(T0.plusSeconds(60), RATED, 20, null, null, false,
                false)).orElseThrow();
        assertThat(old.stored()).isFalse();
        assertThat(old.l()).isEqualTo(500);
        StepDetail fresh = c.compute(new MinuteAssembler.MinuteInput(T0.plusSeconds(120), RATED, 20, null, null,
                false, false)).orElseThrow();
        assertThat(fresh.stored()).isTrue();
        assertThat(fresh.l()).isGreaterThan(500);
    }

    @Test
    void invalidStepRejected() {
        ThermalConstants bad = new ThermalConstants(6, 45, 26, 0.8, 1.3, 0.5, 2, 2, 150, 7, 4, 180000);
        assertThatThrownBy(() -> new ThermalCalculator("TSN-1", bad, RATED, 0, null, 10))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("tau_w/2");
    }

    @Test
    void ringBufferIsBounded() {
        ThermalCalculator c = new ThermalCalculator("TSN-1", ThermalConstants.defaultsOnaf(), RATED, 0, null, 3);
        List<StepDetail> all = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            all.add(c.compute(new MinuteAssembler.MinuteInput(T0.plusSeconds(60L * i), RATED, 20, null, null, false,
                    false)).orElseThrow());
        }
        assertThat(c.history()).containsExactly(all.get(2), all.get(3), all.get(4));
    }
}
