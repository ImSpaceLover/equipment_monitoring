"""Hourly features of the ML twin - ONE function for training and streaming (spec 7.1, 7.3, 11).

Input: minute rows with columns
    ts        minute start (UTC, model time)
    K         load factor, or I_HV (A) together with ``rated_current`` (passport RATED_CURRENT_HV): K = I_HV / I_rated
    AMBIENT   ambient temperature, degC (alias ``theta_a``)
    TAP_POS   tap position
    FANS_ON   fans on (0/1)
    TOP_OIL   measured top-oil temperature, degC (target; NaN = no valid value)
Missing minute values are NaN and are ignored by the hourly aggregation.

Output: one row per model hour (index = hour start, contiguous), columns FEATURES + ``theta_o`` (target,
mean of TOP_OIL) + ``n_minutes`` / ``n_top_oil`` (number of minutes with K / TOP_OIL values).
Rows whose features are incomplete (e.g. lags of an hour without data) contain NaN; use ``complete_mask``.

``theta_o_phys`` (added to the 15 features of spec 7.1, docs/DECISIONS.md) is the thermal state of the oil: the
hour mean of the first-order IEC 60076-7 top-oil equation, integrated minute by minute over the whole stream
(``PhysState`` carries it from hour to hour), with ONAF constants while the fans are reported on and ONAN
otherwise. Three hourly lags cannot tell how hot the oil still is after an overload; this state can. After a
start or a gap of more than ``PHYS_MAX_GAP_MIN`` the state starts from the measured top-oil temperature (steady state without
a valid measurement) and is "warm" only after
``PHYS_WARMUP_MIN`` minutes; earlier hours have NaN.
"""
from __future__ import annotations

import math
from dataclasses import dataclass

import numpy as np
import pandas as pd

from .thermal import ONAF, ONAN, steady_top_oil_rise

BASE_FEATURES = ["K_mean", "K_max", "theta_a", "tap_pos", "fans_on_share",
                 "hour_sin", "hour_cos", "doy_sin", "doy_cos"]
LAGS = (1, 2, 3)
LAG_FEATURES = [f"{c}_lag{l}" for c in ("K_mean", "theta_a") for l in LAGS]
PHYS_FEATURE = "theta_o_phys"
FEATURES = BASE_FEATURES + LAG_FEATURES + [PHYS_FEATURE]
TARGET = "theta_o"

# thermal state: minutes until an initial (steady-state) guess has decayed (time constant k11*tau_o <= 105 min)
PHYS_WARMUP_MIN = 240
# a longer gap without inputs restarts the state (and the warm-up)
PHYS_MAX_GAP_MIN = 180


@dataclass
class PhysState:
    """Carried state of the top-oil equation (one per equipment in streaming, a fresh one in training)."""
    theta: float | None = None          # top-oil temperature at ``last_min``
    last_min: int | None = None         # minutes since the epoch (UTC) of the last row
    inputs: tuple[float, float, float] | None = None  # last known (K, theta_a, fans)
    since_min: int | None = None        # start of the current integration (warm-up reference)


def _constants(fans: float):
    return ONAF if fans >= 0.5 else ONAN


def phys_top_oil(ts, K, theta_a, fans, state: PhysState, top_oil=None) -> tuple[np.ndarray, np.ndarray]:
    """Integrate the top-oil equation over minute rows (sorted by ts) from ``state`` (updated in place).

    d theta_o / dt = (theta_a + steady_rise(K) - theta_o) / (k11 tau_o) as the IEC 60076-7 difference equation
    with a 1-minute step and the inputs of the row itself (the scheme of thermal.ThermalState.step); a gap of g
    minutes applies g steps with the row's inputs. Missing inputs keep the last known value.
    A (re)start takes the measured top-oil temperature of the row (``top_oil``) as the state, or, without a valid
    measurement, the steady state of the row's inputs; the plant is rarely in steady state when monitoring starts.
    Returns (theta per row, warm per row).
    """
    n = len(ts)
    tmin = (pd.DatetimeIndex(pd.to_datetime(pd.Series(ts), utc=True)).tz_localize(None)
            .to_numpy().astype("datetime64[m]").astype(np.int64))
    theta = np.full(n, np.nan)
    warm = np.zeros(n, dtype=bool)
    for i in range(n):
        t = int(tmin[i])
        k, a, f = float(K[i]), float(theta_a[i]), float(fans[i])
        prev = state.inputs
        if prev is not None:
            k = prev[0] if math.isnan(k) else k
            a = prev[1] if math.isnan(a) else a
            f = prev[2] if math.isnan(f) else f
        if math.isnan(k) or math.isnan(a):
            continue
        f = 0.0 if math.isnan(f) else f
        gap = t - state.last_min if state.last_min is not None else None
        if state.theta is None or gap is None or gap > PHYS_MAX_GAP_MIN:
            meas = float(top_oil[i]) if top_oil is not None else math.nan
            if math.isfinite(meas):
                state.theta = meas
            else:
                state.theta = a + steady_top_oil_rise(k, _constants(f))
            state.since_min = t
        elif gap > 0:
            c = _constants(f)
            u = a + steady_top_oil_rise(max(k, 0.0), c)
            state.theta = u + (state.theta - u) * (1.0 - c.dt / (c.k11 * c.tau_o)) ** gap
        state.last_min = t
        state.inputs = (k, a, f)
        theta[i] = state.theta
        warm[i] = t - state.since_min >= PHYS_WARMUP_MIN
    return theta, warm

# an hour is used only if at least this many minutes of load and ambient are present
MIN_MINUTES_PER_HOUR = 30


def build_features(minutes: pd.DataFrame, rated_current: float | None = None,
                   min_minutes: int = MIN_MINUTES_PER_HOUR) -> pd.DataFrame:
    """Hourly features. The thermal state is taken from the minute columns THETA_O_PHYS / PHYS_WARM when present
    (streaming, integrated with the carried state), otherwise integrated here from a fresh ``PhysState``."""
    df = pd.DataFrame({"ts": pd.to_datetime(minutes["ts"], utc=True)})
    if "K" in minutes.columns:
        df["K"] = pd.to_numeric(minutes["K"], errors="coerce").to_numpy(dtype=float)
    else:
        if not rated_current:
            raise ValueError("rated_current (RATED_CURRENT_HV) is required to compute K from I_HV")
        df["K"] = pd.to_numeric(minutes["I_HV"], errors="coerce").to_numpy(dtype=float) / float(rated_current)
    amb = minutes["AMBIENT"] if "AMBIENT" in minutes.columns else minutes["theta_a"]
    df["AMBIENT"] = pd.to_numeric(amb, errors="coerce").to_numpy(dtype=float)
    for c in ("TAP_POS", "FANS_ON", "TOP_OIL"):
        df[c] = pd.to_numeric(minutes[c], errors="coerce").to_numpy(dtype=float) if c in minutes.columns else np.nan

    if "THETA_O_PHYS" in minutes.columns:
        df["PHYS"] = pd.to_numeric(minutes["THETA_O_PHYS"], errors="coerce").to_numpy(dtype=float)
        warm = minutes["PHYS_WARM"] if "PHYS_WARM" in minutes.columns else pd.Series(True, index=minutes.index)
        df["PHYS_WARM"] = warm.fillna(False).astype(bool).to_numpy()
    else:
        order = np.argsort(df["ts"].to_numpy(), kind="stable")
        th, wm = phys_top_oil(df["ts"].to_numpy()[order], df["K"].to_numpy()[order],
                              df["AMBIENT"].to_numpy()[order], df["FANS_ON"].to_numpy()[order], PhysState(),
                              top_oil=df["TOP_OIL"].to_numpy()[order])
        phys = np.empty(len(df)); phys[order] = th
        w = np.empty(len(df), dtype=bool); w[order] = wm
        df["PHYS"] = phys
        df["PHYS_WARM"] = w

    df["hour"] = df["ts"].dt.floor("h")
    g = df.groupby("hour", sort=True)
    hourly = pd.DataFrame({
        "K_mean": g["K"].mean(),
        "K_max": g["K"].max(),
        "theta_a": g["AMBIENT"].mean(),
        "tap_pos": g["TAP_POS"].mean(),
        "fans_on_share": g["FANS_ON"].mean(),
        TARGET: g["TOP_OIL"].mean(),
        "n_minutes": g["K"].count(),
        "n_ambient": g["AMBIENT"].count(),
        "n_top_oil": g["TOP_OIL"].count(),
        PHYS_FEATURE: g["PHYS"].mean(),
        "phys_warm": g["PHYS_WARM"].min(),
    })
    if hourly.empty:
        return pd.DataFrame(columns=FEATURES + [TARGET, "n_minutes", "n_top_oil"])
    full = pd.date_range(hourly.index.min(), hourly.index.max(), freq="h")
    hourly = hourly.reindex(full)
    hourly.index.name = "hour"
    hourly[["n_minutes", "n_ambient", "n_top_oil"]] = hourly[["n_minutes", "n_ambient", "n_top_oil"]].fillna(0)
    bad = (hourly["n_minutes"] < min_minutes) | (hourly["n_ambient"] < min_minutes)
    hourly.loc[bad, ["K_mean", "K_max", "theta_a", "tap_pos", "fans_on_share"]] = np.nan
    hourly.loc[hourly["phys_warm"] != True, PHYS_FEATURE] = np.nan  # noqa: E712 (NaN after reindex)
    hourly = hourly.drop(columns=["n_ambient", "phys_warm"])

    idx = hourly.index
    hour = idx.hour.to_numpy(dtype=float)
    doy = idx.day_of_year.to_numpy(dtype=float)
    hourly["hour_sin"] = np.sin(2 * np.pi * hour / 24.0)
    hourly["hour_cos"] = np.cos(2 * np.pi * hour / 24.0)
    hourly["doy_sin"] = np.sin(2 * np.pi * doy / 365.25)
    hourly["doy_cos"] = np.cos(2 * np.pi * doy / 365.25)
    for c in ("K_mean", "theta_a"):
        for l in LAGS:
            hourly[f"{c}_lag{l}"] = hourly[c].shift(l)
    return hourly[FEATURES + [TARGET, "n_minutes", "n_top_oil"]]


def complete_mask(hourly: pd.DataFrame) -> pd.Series:
    return hourly[FEATURES].notna().all(axis=1)
