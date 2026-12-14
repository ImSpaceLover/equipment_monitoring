package ru.electroshop.monitoring.diagnostics.domain;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.common.thermal.ThermalConstants;
import ru.electroshop.monitoring.diagnostics.dto.ExplainDto;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class ExplainBuilderTest {
    static final Instant T0 = Instant.parse("2026-07-10T06:00:00Z");

    @Test
    void explainContainsInputsConstantsIntermediatesAndStandard() {
        ThermalConstants k = ThermalConstants.defaultsOnaf();
        ThermalCalculator c = new ThermalCalculator("TSN-1", k, 1924.5, 4320000, null, 10);
        c.compute(new MinuteAssembler.MinuteInput(T0, 1924.5, 20, 64.0, null, false, false));
        StepDetail d = c.compute(new MinuteAssembler.MinuteInput(T0.plusSeconds(60), 1.3 * 1924.5, 30, null,
                "STUCK", false, false)).orElseThrow();

        ExplainDto e = ExplainBuilder.build(d, "memory", Map.of("code", "IEC60076_7_DIFF"), null);

        assertThat(e.equipmentId()).isEqualTo("TSN-1");
        assertThat(e.ts()).isEqualTo(T0.plusSeconds(60));
        assertThat(e.standard()).isEqualTo("IEC 60076-7:2018, 8.2.3 (difference equations), 6.3 (ageing)");
        assertThat(e.inputs()).containsEntry("thetaOSource", "calculated").containsEntry("theta_a", 30.0)
                .containsEntry("TOP_OIL_reason", "STUCK").containsKeys("I_HV", "RATED_CURRENT_HV", "K");
        assertThat((Double) e.inputs().get("K")).isCloseTo(1.3, within(1e-9));
        assertThat(e.constants()).containsKeys("R", "DELTA_THETA_OR", "H_GR", "X", "Y", "K11", "K21", "K22",
                "TAU_O", "TAU_W", "DT_MIN", "REFERENCE_LIFE_H");
        assertThat(e.intermediate()).containsKeys("D_theta_o", "D_dth1", "D_dth2", "dth1", "dth2", "Delta_theta_h",
                "theta_o_calc", "steady_top_oil_rise").containsEntry("dt_lt_tau_w_half", true);
        // the reported intermediates reproduce the result
        double dth1 = (Double) e.previousState().get("dth1") + (Double) e.intermediate().get("D_dth1");
        double dth2 = (Double) e.previousState().get("dth2") + (Double) e.intermediate().get("D_dth2");
        assertThat(dth1 - dth2).isCloseTo((Double) e.intermediate().get("Delta_theta_h"), within(1e-9));
        double thetaO = (Double) e.previousState().get("theta_o") + (Double) e.intermediate().get("D_theta_o");
        assertThat(thetaO).isCloseTo((Double) e.results().get("thetaOCalc"), within(1e-9));
        assertThat((Double) e.results().get("thetaH")).isCloseTo(thetaO + (dth1 - dth2), within(1e-9));
        assertThat((Double) e.results().get("V"))
                .isCloseTo(Math.pow(2, ((Double) e.results().get("thetaH") - 98) / 6), within(1e-9));
        assertThat(e.formulas()).anyMatch(f -> f.startsWith("D_theta_o"))
                .anyMatch(f -> f.startsWith("V = 2^"));
        assertThat(e.notes()).anyMatch(n -> n.contains("calculated top-oil"));
    }
}
