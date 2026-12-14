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
"""
from __future__ import annotations

import numpy as np
import pandas as pd

BASE_FEATURES = ["K_mean", "K_max", "theta_a", "tap_pos", "fans_on_share",
                 "hour_sin", "hour_cos", "doy_sin", "doy_cos"]
LAGS = (1, 2, 3)
LAG_FEATURES = [f"{c}_lag{l}" for c in ("K_mean", "theta_a") for l in LAGS]
FEATURES = BASE_FEATURES + LAG_FEATURES
TARGET = "theta_o"

# an hour is used only if at least this many minutes of load and ambient are present
MIN_MINUTES_PER_HOUR = 30


def build_features(minutes: pd.DataFrame, rated_current: float | None = None,
                   min_minutes: int = MIN_MINUTES_PER_HOUR) -> pd.DataFrame:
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
    })
    if hourly.empty:
        return pd.DataFrame(columns=FEATURES + [TARGET, "n_minutes", "n_top_oil"])
    full = pd.date_range(hourly.index.min(), hourly.index.max(), freq="h")
    hourly = hourly.reindex(full)
    hourly.index.name = "hour"
    hourly[["n_minutes", "n_ambient", "n_top_oil"]] = hourly[["n_minutes", "n_ambient", "n_top_oil"]].fillna(0)
    bad = (hourly["n_minutes"] < min_minutes) | (hourly["n_ambient"] < min_minutes)
    hourly.loc[bad, ["K_mean", "K_max", "theta_a", "tap_pos", "fans_on_share"]] = np.nan
    hourly = hourly.drop(columns=["n_ambient"])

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
