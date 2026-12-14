package ru.electroshop.monitoring.common.thermal;

/**
 * Constants of the IEC 60076-7 difference-equation model. Values come from parameter_value of the equipment
 * passport (see V3__seed.sql), never hard-coded in the calculation logic; {@link #defaultsOnaf()} is used only
 * in tests.
 */
public record ThermalConstants(double r, double deltaThetaOr, double hGr, double x, double y,
                               double k11, double k21, double k22, double tauO, double tauW, double dt,
                               double referenceLifeH) {

    public static ThermalConstants defaultsOnaf() {
        return new ThermalConstants(6, 45, 26, 0.8, 1.3, 0.5, 2.0, 2.0, 150, 7, 1, 180000);
    }

    /** IEC 60076-7 requires dt &lt; tau_w / 2 for stability of the explicit scheme. */
    public void validate() {
        if (!(dt < tauW / 2)) {
            throw new IllegalStateException("Thermal model step dt=" + dt + " min must be < tau_w/2=" + (tauW / 2));
        }
    }
}
