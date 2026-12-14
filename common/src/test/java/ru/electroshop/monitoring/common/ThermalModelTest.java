package ru.electroshop.monitoring.common;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.common.thermal.ThermalConstants;
import ru.electroshop.monitoring.common.thermal.ThermalModel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** Control values of spec section 6.1. */
class ThermalModelTest {

    @Test
    void steadyStateAtRatedLoad() {
        ThermalModel m = new ThermalModel(ThermalConstants.defaultsOnaf());
        m.initSteadyState(0.3, 20);
        ThermalModel.Step s = null;
        for (int i = 0; i < 24 * 60; i++) {
            s = m.step(1.0, 20, null);
        }
        assertThat(s.thetaOCalc()).isCloseTo(65, within(1.0));
        assertThat(s.thetaH()).isCloseTo(91, within(1.0));
    }

    @Test
    void agingRate() {
        assertThat(ThermalModel.agingRate(98)).isCloseTo(1.0, within(1e-9));
        assertThat(ThermalModel.agingRate(104)).isCloseTo(2.0, within(1e-9));
    }

    @Test
    void measuredTopOilIsUsedForHotSpot() {
        ThermalModel m = new ThermalModel(ThermalConstants.defaultsOnaf());
        m.initSteadyState(1.0, 20);
        ThermalModel.Step s = m.step(1.0, 20, 70.0);
        assertThat(s.thetaH()).isCloseTo(70 + 26, within(0.01));
    }

    @Test
    void stepMustBeLessThanHalfTauW() {
        var bad = new ThermalConstants(6, 45, 26, 0.8, 1.3, 0.5, 2.0, 2.0, 150, 7, 4, 180000);
        assertThatThrownBy(() -> new ThermalModel(bad)).isInstanceOf(IllegalStateException.class);
    }
}
