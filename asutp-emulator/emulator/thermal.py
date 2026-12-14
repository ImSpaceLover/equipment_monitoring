"""Shared physics of a station service transformer (TSN), 80 MVA, 24/10.5 kV, ONAF.

This module is the single source of the plant physics used by
  * asutp-emulator (emulator/thermal.py)  - live simulation behind the OPC UA server;
  * ml-twin (mltwin/thermal.py)           - synthetic training data (identical copy).
Keep both copies identical (tests compare them).

Thermal model: IEC 60076-7:2018 difference equations (spec section 6.1).
Java counterpart: common/src/main/java/.../thermal/ThermalModel.java.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, replace
from datetime import datetime, timedelta, timezone

import numpy as np

RATED_POWER_VA = 80e6
RATED_VOLTAGE_HV_V = 24e3
RATED_VOLTAGE_LV_KV = 10.5
I_RATED = RATED_POWER_VA / (math.sqrt(3) * RATED_VOLTAGE_HV_V)  # ~1924.5 A

FANS_ON_ABOVE = 60.0   # degC top oil, fans switch on
FANS_OFF_BELOW = 50.0  # degC top oil, fans switch off
MEASUREMENT_NOISE = 0.3  # degC, N(0, 0.3) on TopOil


@dataclass(frozen=True)
class ThermalConstants:
    R: float = 6.0
    delta_theta_or: float = 45.0
    H_gr: float = 26.0
    x: float = 0.8
    y: float = 1.3
    k11: float = 0.5
    k21: float = 2.0
    k22: float = 2.0
    tau_o: float = 150.0
    tau_w: float = 7.0
    dt: float = 1.0
    reference_life_h: float = 180000.0

    def validate(self) -> None:
        if not self.dt < self.tau_w / 2:
            raise ValueError(f"dt={self.dt} must be < tau_w/2={self.tau_w / 2}")


ONAF = ThermalConstants()
# Emulator constants when the fans are off (natural cooling); may be refined.
ONAN = replace(ONAF, x=0.8, delta_theta_or=52.0, tau_o=210.0, tau_w=10.0)


def steady_top_oil_rise(K: float, c: ThermalConstants) -> float:
    return ((1 + K * K * c.R) / (1 + c.R)) ** c.x * c.delta_theta_or


def aging_rate(theta_h: float) -> float:
    """Relative ageing rate of non thermally upgraded paper: V = 2^((theta_h - 98)/6)."""
    return 2.0 ** ((theta_h - 98.0) / 6.0)


class ThermalState:
    """State of the IEC 60076-7 difference equations for one transformer."""

    def __init__(self) -> None:
        self.theta_o: float | None = None
        self.dth1 = 0.0
        self.dth2 = 0.0

    def init_steady(self, K: float, theta_a: float, c: ThermalConstants) -> None:
        self.theta_o = theta_a + steady_top_oil_rise(K, c)
        self.dth1 = c.k21 * c.H_gr * K ** c.y
        self.dth2 = (c.k21 - 1) * c.H_gr * K ** c.y

    def step(self, K: float, theta_a: float, c: ThermalConstants, dt: float | None = None,
             theta_o_measured: float | None = None) -> tuple[float, float, float]:
        """Advance by dt minutes (default c.dt). Returns (theta_o_calc, delta_theta_h, theta_h)."""
        if self.theta_o is None:
            self.init_steady(K, theta_a, c)
        dt = c.dt if dt is None else dt
        d_theta_o = dt / (c.k11 * c.tau_o) * (steady_top_oil_rise(K, c) - (self.theta_o - theta_a))
        d_dth1 = dt / (c.k22 * c.tau_w) * (c.k21 * c.H_gr * K ** c.y - self.dth1)
        d_dth2 = dt / ((1 / c.k22) * c.tau_o) * ((c.k21 - 1) * c.H_gr * K ** c.y - self.dth2)
        self.theta_o += d_theta_o
        self.dth1 += d_dth1
        self.dth2 += d_dth2
        delta_h = self.dth1 - self.dth2
        base = self.theta_o if theta_o_measured is None else theta_o_measured
        return self.theta_o, delta_h, base + delta_h


# ---------------------------------------------------------------------------------------------
# Operating conditions (load and weather) - spec section 5.1
# ---------------------------------------------------------------------------------------------

def hour_of_day(t: datetime) -> float:
    return t.hour + t.minute / 60.0 + t.second / 3600.0


def day_of_year(t: datetime) -> float:
    return t.timetuple().tm_yday + hour_of_day(t) / 24.0


def load_factor_mean(t: datetime) -> float:
    """K(t) without noise: 0.65 + 0.20*sin(2*pi*(h-8)/24)."""
    return 0.65 + 0.20 * math.sin(2 * math.pi * (hour_of_day(t) - 8) / 24)


def ambient_mean(t: datetime) -> float:
    """Seasonal wave (mid-January -10 degC, mid-July +25 degC) plus a diurnal wave (+-5 degC, max at 15:00)."""
    seasonal = 7.5 - 17.5 * math.cos(2 * math.pi * (day_of_year(t) - 15) / 365.25)
    diurnal = 5.0 * math.cos(2 * math.pi * (hour_of_day(t) - 15) / 24)
    return seasonal + diurnal


def tap_position(K: float) -> int:
    """Simple on-load tap changer regulation: 1..19, nominal 10, raises with load to keep U_LV."""
    return int(min(19, max(1, round(10 + (K - 0.65) * 8))))


def lv_voltage(K: float, tap: int, rng: np.random.Generator | None = None) -> float:
    u = RATED_VOLTAGE_LV_KV * (1 - 0.06 * K * K + 0.0125 * (tap - 10) * 0.6)
    if rng is not None:
        u += rng.normal(0, 0.02)
    return u


class PlantSimulator:
    """Minute-level simulation of one TSN, shared by the emulator and synthetic data generation.

    Overrides (set by scenarios):
      load_override   - K fixed value (overload: 1.3)
      fan_failure     - FansOn reported true, but cooling behaves like ONAN
    """

    def __init__(self, rng: np.random.Generator, c_onaf: ThermalConstants = ONAF,
                 c_onan: ThermalConstants = ONAN) -> None:
        self.rng = rng
        self.c_onaf = c_onaf
        self.c_onan = c_onan
        self.state = ThermalState()
        self.fans_on = False
        self.load_override: float | None = None
        self.fan_failure = False

    def step(self, t: datetime, dt: float = 1.0) -> dict:
        """Advance the plant by dt minutes ending at time t; returns the true (noise-free top-oil) values."""
        K = self.load_override if self.load_override is not None else \
            load_factor_mean(t) + self.rng.normal(0, 0.03)
        K = max(0.0, K)
        theta_a = ambient_mean(t) + self.rng.normal(0, 0.2)
        if self.fan_failure:
            fans_reported = True
            cooling = self.c_onan
        else:
            fans_reported = self.fans_on
            cooling = self.c_onaf if self.fans_on else self.c_onan
        if self.state.theta_o is None:
            self.state.init_steady(K, theta_a, cooling)
            self.fans_on = self.state.theta_o > FANS_ON_ABOVE
        theta_o, _, theta_h = self.state.step(K, theta_a, cooling, dt=dt)
        # fan control with hysteresis on the measured top-oil temperature
        if not self.fans_on and theta_o > FANS_ON_ABOVE:
            self.fans_on = True
        elif self.fans_on and theta_o < FANS_OFF_BELOW:
            self.fans_on = False
        tap = tap_position(K)
        return {
            "ts": t,
            "K": K,
            "I_HV": K * I_RATED,
            "U_LV": lv_voltage(K, tap, self.rng),
            "TapPos": tap,
            "TopOilTrue": theta_o,
            "TopOil": theta_o + self.rng.normal(0, MEASUREMENT_NOISE),
            "Ambient": theta_a,
            "FansOn": bool(fans_reported),
            "ThetaH": theta_h,
        }


def utc(year: int, month: int, day: int, hour: int = 0) -> datetime:
    return datetime(year, month, day, hour, tzinfo=timezone.utc)


def minutes(start: datetime, n: int):
    for i in range(n):
        yield start + timedelta(minutes=i)
