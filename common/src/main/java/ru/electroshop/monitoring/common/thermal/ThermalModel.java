package ru.electroshop.monitoring.common.thermal;

/**
 * IEC 60076-7:2018 difference equations (Annex C, ONAF) and paper ageing (non thermally upgraded paper, 6.3).
 * The same model is implemented in Python (asutp-emulator/emulator/thermal.py, ml-twin/mltwin/thermal.py).
 * One instance keeps the state of one transformer.
 */
public class ThermalModel {
    private final ThermalConstants c;
    private double thetaO;
    private double dth1;
    private double dth2;
    private boolean initialized;

    public ThermalModel(ThermalConstants c) {
        c.validate();
        this.c = c;
    }

    /** Steady-state initial conditions at load factor k and ambient thetaA. */
    public void initSteadyState(double k, double thetaA) {
        thetaO = thetaA + steadyTopOilRise(k);
        dth1 = c.k21() * c.hGr() * Math.pow(k, c.y());
        dth2 = (c.k21() - 1) * c.hGr() * Math.pow(k, c.y());
        initialized = true;
    }

    public double steadyTopOilRise(double k) {
        return Math.pow((1 + k * k * c.r()) / (1 + c.r()), c.x()) * c.deltaThetaOr();
    }

    public boolean isInitialized() {
        return initialized;
    }

    /**
     * One step of length c.dt() minutes.
     *
     * @return the step result; thetaH uses the measured top-oil temperature when given (not null), otherwise the
     * calculated one.
     */
    public Step step(double k, double thetaA, Double thetaOMeasured) {
        if (!initialized) {
            initSteadyState(k, thetaA);
        }
        double dt = c.dt();
        double dThetaO = dt / (c.k11() * c.tauO()) * (steadyTopOilRise(k) - (thetaO - thetaA));
        double dDth1 = dt / (c.k22() * c.tauW()) * (c.k21() * c.hGr() * Math.pow(k, c.y()) - dth1);
        double dDth2 = dt / ((1 / c.k22()) * c.tauO()) * ((c.k21() - 1) * c.hGr() * Math.pow(k, c.y()) - dth2);
        thetaO += dThetaO;
        dth1 += dDth1;
        dth2 += dDth2;
        double deltaThetaH = dth1 - dth2;
        double base = thetaOMeasured != null ? thetaOMeasured : thetaO;
        double thetaH = base + deltaThetaH;
        return new Step(thetaO, deltaThetaH, thetaH, agingRate(thetaH));
    }

    /** Relative ageing rate V = 2^((theta_h - 98) / 6). */
    public static double agingRate(double thetaH) {
        return Math.pow(2, (thetaH - 98) / 6);
    }

    public double thetaO() {
        return thetaO;
    }

    public ThermalConstants constants() {
        return c;
    }

    /** Result of one step: calculated top-oil, hot-spot gradient, hot-spot temperature and ageing rate. */
    public record Step(double thetaOCalc, double deltaThetaH, double thetaH, double v) {
    }
}
