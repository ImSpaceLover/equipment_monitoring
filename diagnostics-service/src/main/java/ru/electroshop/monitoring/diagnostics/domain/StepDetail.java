package ru.electroshop.monitoring.diagnostics.domain;

import ru.electroshop.monitoring.common.thermal.ThermalConstants;

import java.time.Instant;

/**
 * All inputs, intermediate values and results of one model minute of the IEC 60076-7 calculation
 * (kept in a ring buffer for GET /thermal/{eq}/explain).
 *
 * @param thetaOPrev   calculated top-oil temperature before the step
 * @param dth1Prev     hot-spot rise component 1 before the step
 * @param dth2Prev     hot-spot rise component 2 before the step
 * @param thetaOUsed   top-oil temperature used for theta_h (measured if valid, else calculated)
 * @param gapSteps     extra steps made with the previous inputs for skipped minutes before this one
 * @param stored       false if the minute was already stored before a restart (calc values not written again)
 */
public record StepDetail(Instant ts, String equipmentId, double iHv, double ratedCurrent, double k, double thetaA,
                         Double topOilMeasured, String topOilReason, String thetaOSource,
                         double thetaOPrev, double dth1Prev, double dth2Prev,
                         double steadyTopOilRise, double dThetaO, double dDth1, double dDth2,
                         double thetaOCalc, double dth1, double dth2, double deltaThetaH, double thetaOUsed,
                         double thetaH, double v, double lPrev, double l, double remainingLifeH,
                         double remainingLifePct, int gapSteps, boolean initializedSteadyState, boolean stored,
                         ThermalConstants constants) {
}
