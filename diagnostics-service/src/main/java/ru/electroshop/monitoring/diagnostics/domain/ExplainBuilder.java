package ru.electroshop.monitoring.diagnostics.domain;

import ru.electroshop.monitoring.common.thermal.ThermalConstants;
import ru.electroshop.monitoring.diagnostics.dto.ExplainDto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds the "full calculation" document of one model minute from a {@link StepDetail}. */
public final class ExplainBuilder {

    public static final String STANDARD = "IEC 60076-7:2018, 8.2.3 (difference equations), 6.3 (ageing)";

    public static final List<String> FORMULAS = List.of(
            "K = I_HV / RATED_CURRENT_HV",
            "D_theta_o = dt / (k11 * tau_o) * ( ((1 + K^2 * R) / (1 + R))^x * Delta_theta_or - (theta_o - theta_a) )",
            "D_dth1 = dt / (k22 * tau_w) * ( k21 * H_gr * K^y - dth1 )",
            "D_dth2 = dt / ((1 / k22) * tau_o) * ( (k21 - 1) * H_gr * K^y - dth2 )",
            "theta_o += D_theta_o; dth1 += D_dth1; dth2 += D_dth2",
            "Delta_theta_h = dth1 - dth2",
            "theta_h = theta_o_measured_or_calculated + Delta_theta_h",
            "V = 2^((theta_h - 98) / 6)",
            "L += V * dt",
            "remaining_life_h = reference_life_h - L / 60",
            "remaining_life_pct = 100 * remaining_life_h / reference_life_h");

    private ExplainBuilder() {
    }

    public static ExplainDto build(StepDetail d, String source, Map<String, Object> method, List<String> extraNotes) {
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("I_HV", d.iHv());
        inputs.put("RATED_CURRENT_HV", d.ratedCurrent());
        inputs.put("K", d.k());
        inputs.put("theta_a", d.thetaA());
        inputs.put("TOP_OIL_measured", d.topOilMeasured());
        inputs.put("TOP_OIL_validity", d.topOilMeasured() != null ? "valid" : "invalid");
        inputs.put("TOP_OIL_reason", d.topOilReason());
        inputs.put("thetaOSource", d.thetaOSource());

        ThermalConstants c = d.constants();
        Map<String, Object> constants = new LinkedHashMap<>();
        constants.put("R", c.r());
        constants.put("DELTA_THETA_OR", c.deltaThetaOr());
        constants.put("H_GR", c.hGr());
        constants.put("X", c.x());
        constants.put("Y", c.y());
        constants.put("K11", c.k11());
        constants.put("K21", c.k21());
        constants.put("K22", c.k22());
        constants.put("TAU_O", c.tauO());
        constants.put("TAU_W", c.tauW());
        constants.put("DT_MIN", c.dt());
        constants.put("REFERENCE_LIFE_H", c.referenceLifeH());

        Map<String, Object> prev = new LinkedHashMap<>();
        prev.put("theta_o", d.thetaOPrev());
        prev.put("dth1", d.dth1Prev());
        prev.put("dth2", d.dth2Prev());
        prev.put("L", d.lPrev());

        Map<String, Object> mid = new LinkedHashMap<>();
        mid.put("steady_top_oil_rise", d.steadyTopOilRise());
        mid.put("D_theta_o", d.dThetaO());
        mid.put("D_dth1", d.dDth1());
        mid.put("D_dth2", d.dDth2());
        mid.put("dth1", d.dth1());
        mid.put("dth2", d.dth2());
        mid.put("Delta_theta_h", d.deltaThetaH());
        mid.put("theta_o_calc", d.thetaOCalc());
        mid.put("dt_lt_tau_w_half", c.dt() < c.tauW() / 2);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("thetaO", d.thetaOUsed());
        res.put("thetaOSource", d.thetaOSource());
        res.put("thetaOCalc", d.thetaOCalc());
        res.put("thetaH", d.thetaH());
        res.put("V", d.v());
        res.put("L", d.l());
        res.put("remainingLifeH", d.remainingLifeH());
        res.put("remainingLifePct", d.remainingLifePct());

        List<String> notes = new ArrayList<>();
        if ("calculated".equals(d.thetaOSource())) {
            notes.add("Measured TOP_OIL is missing or invalid (" + d.topOilReason()
                    + "): theta_h uses the calculated top-oil temperature");
        }
        if (d.initializedSteadyState()) {
            notes.add("Initial conditions: steady state at the current load (K) and ambient temperature");
        }
        if (d.gapSteps() > 0) {
            notes.add(d.gapSteps() + " skipped minute(s) before this one were stepped with the previous inputs");
        }
        if (!d.stored()) {
            notes.add("Minute was already stored before a restart: L was not accumulated again");
        }
        if (extraNotes != null) {
            notes.addAll(extraNotes);
        }
        for (Map<String, Object> m : List.of(inputs, prev, mid, res)) {
            m.replaceAll((k, v) -> v instanceof Double x && (x.isNaN() || x.isInfinite()) ? null : v);
        }
        return new ExplainDto(d.equipmentId(), d.ts(), source, STANDARD, method, inputs, constants, prev, mid, res,
                FORMULAS, notes);
    }
}
