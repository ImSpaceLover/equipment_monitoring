package ru.electroshop.monitoring.diagnostics.domain;

import ru.electroshop.monitoring.common.thermal.ThermalConstants;
import ru.electroshop.monitoring.common.thermal.ThermalModel;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

/**
 * Thermal calculation of one transformer: wraps the common {@link ThermalModel} (IEC 60076-7 difference
 * equations), accumulates insulation wear and keeps the step details of recent minutes. Not thread-safe.
 * <p>
 * The hot-spot rise components dth1/dth2 are tracked here with the same equations as in ThermalModel (which does
 * not expose them) only to report the intermediate values in "explain".
 */
public class ThermalCalculator {

    /** Skipped minutes are bridged with the previous inputs up to this many steps; longer gaps restart steady. */
    public static final int MAX_GAP_STEPS = 24 * 60;

    private final String equipmentId;
    private final int bufferSize;
    private ThermalConstants constants;
    private double ratedCurrent;
    private double initialWearMin;
    private ThermalModel model;
    private double dth1;
    private double dth2;
    private double wear;
    private Instant wearStoredUntil;
    private Instant lastTs;
    private double lastK;
    private double lastThetaA;
    private final Deque<StepDetail> history = new ArrayDeque<>();

    /**
     * @param initialWearMin  L at start: last stored L of the equipment, else INITIAL_WEAR_MIN
     * @param wearStoredUntil ts of that stored L (minutes up to it are not counted again), null if none
     * @param bufferSize      number of step details kept for explain
     */
    public ThermalCalculator(String equipmentId, ThermalConstants constants, double ratedCurrent,
                             double initialWearMin, Instant wearStoredUntil, int bufferSize) {
        this.equipmentId = equipmentId;
        this.bufferSize = bufferSize;
        this.wear = initialWearMin;
        this.initialWearMin = initialWearMin;
        this.wearStoredUntil = wearStoredUntil;
        setConstants(constants, ratedCurrent);
    }

    /** Replaces the constants (validates dt &lt; tau_w/2); the model restarts from steady state at the next minute. */
    public final void setConstants(ThermalConstants c, double ratedCurrent) {
        if (!(ratedCurrent > 0)) {
            throw new IllegalStateException("RATED_CURRENT_HV of " + equipmentId + " must be > 0");
        }
        ThermalModel m = new ThermalModel(c); // validates dt < tau_w / 2
        if (c.equals(this.constants) && ratedCurrent == this.ratedCurrent) {
            return;
        }
        this.constants = c;
        this.ratedCurrent = ratedCurrent;
        this.model = m;
    }

    public ThermalConstants constants() {
        return constants;
    }

    public double ratedCurrent() {
        return ratedCurrent;
    }

    public double wear() {
        return wear;
    }

    public double initialWear() {
        return initialWearMin;
    }

    public Instant lastTs() {
        return lastTs;
    }

    /**
     * Computes one model minute.
     *
     * @return empty if the minute is not after the last computed one
     */
    public Optional<StepDetail> compute(MinuteAssembler.MinuteInput in) {
        if (lastTs != null && !in.ts().isAfter(lastTs)) {
            return Optional.empty();
        }
        double k = in.iHv() / ratedCurrent;
        double thetaA = in.thetaA();
        int stepsPerMinute = Math.max(1, (int) Math.round(1.0 / constants.dt()));
        boolean init = false;
        int gapSteps = 0;
        if (!model.isInitialized()) {
            initSteady(k, thetaA);
            init = true;
        } else if (lastTs != null) {
            long gapMinutes = Duration.between(lastTs, in.ts()).toMinutes() - 1;
            if (gapMinutes > MAX_GAP_STEPS) {
                initSteady(k, thetaA);
                init = true;
            } else {
                for (long i = 0; i < gapMinutes; i++) {
                    Instant gapTs = lastTs.plus(Duration.ofMinutes(i + 1));
                    for (int s = 0; s < stepsPerMinute; s++) {
                        ThermalModel.Step st = model.step(lastK, lastThetaA, null);
                        advanceDth(lastK);
                        addWear(gapTs, st.v());
                    }
                    gapSteps++;
                }
            }
        }
        StepDetail d = null;
        for (int s = 0; s < stepsPerMinute; s++) {
            double thetaOPrev = model.thetaO();
            double dth1Prev = dth1;
            double dth2Prev = dth2;
            double steadyRise = model.steadyTopOilRise(k);
            ThermalModel.Step st = model.step(k, thetaA, in.topOilMeasured());
            double[] dd = advanceDth(k);
            double lPrev = wear;
            addWear(in.ts(), st.v());
            double remaining = constants.referenceLifeH() - wear / 60.0;
            double pct = 100.0 * remaining / constants.referenceLifeH();
            double thetaOUsed = in.topOilMeasured() != null ? in.topOilMeasured() : st.thetaOCalc();
            d = new StepDetail(in.ts(), equipmentId, in.iHv(), ratedCurrent, k, thetaA, in.topOilMeasured(),
                    in.topOilReason(), in.topOilMeasured() != null ? "measured" : "calculated",
                    thetaOPrev, dth1Prev, dth2Prev, steadyRise, st.thetaOCalc() - thetaOPrev, dd[0], dd[1],
                    st.thetaOCalc(), dth1, dth2, st.deltaThetaH(), thetaOUsed, st.thetaH(), st.v(), lPrev, wear,
                    remaining, pct, gapSteps, init, isNew(in.ts()), constants);
        }
        lastTs = in.ts();
        lastK = k;
        lastThetaA = thetaA;
        history.addLast(d);
        while (history.size() > bufferSize) {
            history.removeFirst();
        }
        return Optional.of(d);
    }

    /** Step details kept in memory, oldest first. */
    public List<StepDetail> history() {
        return new ArrayList<>(history);
    }

    public Optional<StepDetail> latest() {
        return Optional.ofNullable(history.peekLast());
    }

    /** The detail of the minute ts (or the latest one before it) if it is still in the ring buffer. */
    public Optional<StepDetail> find(Instant ts) {
        if (history.isEmpty() || ts.isBefore(history.peekFirst().ts())) {
            return Optional.empty();
        }
        StepDetail best = null;
        for (StepDetail d : history) {
            if (!d.ts().isAfter(ts)) {
                best = d;
            } else {
                break;
            }
        }
        return Optional.ofNullable(best);
    }

    private boolean isNew(Instant ts) {
        return wearStoredUntil == null || ts.isAfter(wearStoredUntil);
    }

    private void addWear(Instant ts, double v) {
        if (isNew(ts)) {
            wear += v * constants.dt();
        }
    }

    private void initSteady(double k, double thetaA) {
        model.initSteadyState(k, thetaA);
        dth1 = constants.k21() * constants.hGr() * Math.pow(k, constants.y());
        dth2 = (constants.k21() - 1) * constants.hGr() * Math.pow(k, constants.y());
    }

    /** Same equations as ThermalModel.step for dth1/dth2; returns the increments. */
    private double[] advanceDth(double k) {
        ThermalConstants c = constants;
        double ky = Math.pow(k, c.y());
        double d1 = c.dt() / (c.k22() * c.tauW()) * (c.k21() * c.hGr() * ky - dth1);
        double d2 = c.dt() / ((1 / c.k22()) * c.tauO()) * ((c.k21() - 1) * c.hGr() * ky - dth2);
        dth1 += d1;
        dth2 += d2;
        return new double[]{d1, d2};
    }
}
