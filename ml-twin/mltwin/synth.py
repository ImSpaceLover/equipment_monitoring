"""Synthetic training data (spec 7.1): the plant physics of the emulator (shared thermal.PlantSimulator),
direct minute simulation without OPC UA, then hourly aggregation with features.build_features.

* default 365 days per TSN starting 2025-01-01T00:00Z (``START``), fixed seed;
  the random stream is ``numpy.random.default_rng([seed, crc32(tsn), stream])`` - each TSN gets its own data;
* measurement noise N(0, 0.3) degC on minute TopOil (inside PlantSimulator);
* 0.5 % missing minute values per measured signal, filled by linear interpolation;
* separate labelled anomaly set (stream 1): ``fan_failure`` episodes 6-48 h (anomaly = 1) and
  ``overload`` episodes K = 1.3 for 3 h (anomaly = 0), as the emulator scenarios.

CLI: python -m mltwin.synth --tsn TSN-1 --days 365 --seed 42
"""
from __future__ import annotations

import argparse
import zlib
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path

import numpy as np
import pandas as pd

from . import config
from .features import build_features
from .thermal import I_RATED, ONAF, PlantSimulator, ThermalState

START = datetime(2025, 1, 1, tzinfo=timezone.utc)
MISSING_SHARE = 0.005
OVERLOAD_K = 1.3
OVERLOAD_HOURS = 3


@dataclass
class Episode:
    episode_id: int
    kind: str          # fan_failure | overload
    start_h: int       # hour index from the start of the simulation
    hours: int


def _rng(tsn: str, seed: int, stream: int) -> np.random.Generator:
    return np.random.default_rng([int(seed), zlib.crc32(tsn.encode()), int(stream)])


def make_episodes(days: int, rng: np.random.Generator) -> list[Episode]:
    """Non-overlapping episodes separated by 2.5-8 days of normal operation."""
    eps: list[Episode] = []
    total_h = days * 24
    cursor = 48
    i = 0
    while True:
        cursor += int(rng.integers(60, 192))
        kind = "fan_failure" if rng.random() < 0.67 else "overload"
        hours = int(rng.integers(6, 49)) if kind == "fan_failure" else OVERLOAD_HOURS
        if cursor + hours + 24 >= total_h:
            break
        i += 1
        eps.append(Episode(i, kind, cursor, hours))
        cursor += hours
    return eps


def simulate_minutes(tsn: str, days: int, seed: int, stream: int = 0,
                     episodes: list[Episode] | None = None, start: datetime = START) -> pd.DataFrame:
    """Minute rows ts, K, I_HV, AMBIENT, TAP_POS, FANS_ON, TOP_OIL (+ TOP_OIL_TRUE, anomaly, episode_id)."""
    rng = _rng(tsn, seed, stream)
    sim = PlantSimulator(rng)
    n = int(days) * 24 * 60
    fan_fail = np.zeros(n, dtype=bool)
    load_ovr = np.full(n, np.nan)
    ep_id = np.zeros(n, dtype=np.int32)
    for e in episodes or []:
        a, b = e.start_h * 60, (e.start_h + e.hours) * 60
        ep_id[a:b] = e.episode_id
        if e.kind == "fan_failure":
            fan_fail[a:b] = True
        else:
            load_ovr[a:b] = OVERLOAD_K
    K = np.empty(n); amb = np.empty(n); tap = np.empty(n); fans = np.empty(n)
    top = np.empty(n); top_true = np.empty(n)
    one = timedelta(minutes=1)
    t = start
    step = sim.step
    has_eps = bool(episodes)
    for i in range(n):
        if has_eps:
            sim.fan_failure = bool(fan_fail[i])
            lo = load_ovr[i]
            sim.load_override = None if lo != lo else float(lo)
        r = step(t)
        K[i] = r["K"]; amb[i] = r["Ambient"]; tap[i] = r["TapPos"]; fans[i] = r["FansOn"]
        top[i] = r["TopOil"]; top_true[i] = r["TopOilTrue"]
        t += one
    df = pd.DataFrame({
        "ts": pd.date_range(start, periods=n, freq="min"),
        "K": K, "AMBIENT": amb, "TAP_POS": tap, "FANS_ON": fans, "TOP_OIL": top,
    })
    # 0.5 % missing minute values per signal, filled by linear interpolation
    miss_rng = _rng(tsn, seed, stream + 100)
    for c in ("K", "AMBIENT", "TAP_POS", "FANS_ON", "TOP_OIL"):
        mask = miss_rng.random(n) < MISSING_SHARE
        col = df[c].to_numpy().copy()
        col[mask] = np.nan
        df[c] = pd.Series(col).interpolate(method="linear", limit_direction="both").to_numpy()
    df["I_HV"] = df["K"] * I_RATED
    df["TOP_OIL_TRUE"] = top_true
    df["anomaly"] = fan_fail.astype(np.int8)
    df["episode_id"] = ep_id
    return df


def iec_top_oil(K: np.ndarray, theta_a: np.ndarray) -> np.ndarray:
    """Pure IEC 60076-7 top-oil prediction (ONAF passport constants, as diagnostics-service computes it)."""
    st = ThermalState()
    out = np.empty(len(K))
    stp = st.step
    for i in range(len(K)):
        out[i] = stp(float(K[i]), float(theta_a[i]), ONAF)[0]
    return out


def hourly_from_minutes(minutes: pd.DataFrame, with_iec: bool = True) -> pd.DataFrame:
    hourly = build_features(minutes)
    hour = minutes["ts"].dt.floor("h")
    if with_iec:
        iec = iec_top_oil(minutes["K"].to_numpy(), minutes["AMBIENT"].to_numpy())
        hourly["theta_o_iec"] = pd.Series(iec).groupby(hour.to_numpy()).mean().reindex(hourly.index).to_numpy()
    if "anomaly" in minutes.columns:
        hourly["anomaly"] = minutes.groupby(hour)["anomaly"].max().reindex(hourly.index).to_numpy()
        hourly["episode_id"] = minutes.groupby(hour)["episode_id"].max().reindex(hourly.index).to_numpy()
    return hourly


def generate(tsn: str, days: int = 365, seed: int = 42, start: datetime = START) -> pd.DataFrame:
    """Normal-operation hourly data set."""
    return hourly_from_minutes(simulate_minutes(tsn, days, seed, stream=0, start=start))


def generate_anomalies(tsn: str, days: int = 365, seed: int = 42,
                       start: datetime = START) -> tuple[pd.DataFrame, list[Episode]]:
    eps = make_episodes(days, _rng(tsn, seed, 2))
    hourly = hourly_from_minutes(simulate_minutes(tsn, days, seed, stream=1, episodes=eps, start=start),
                                 with_iec=False)
    kinds = {e.episode_id: e.kind for e in eps}
    hourly["episode_kind"] = [kinds.get(int(i), "") for i in hourly["episode_id"]]
    return hourly, eps


def paths(tsn: str, seed: int, out_dir: Path | None = None) -> tuple[Path, Path]:
    d = out_dir or config.data_dir()
    return d / f"synthetic_{tsn}_{seed}.parquet", d / f"synthetic_{tsn}_{seed}_anomalies.parquet"


def generate_and_save(tsn: str, days: int = 365, seed: int = 42,
                      out_dir: Path | None = None) -> tuple[pd.DataFrame, pd.DataFrame]:
    normal = generate(tsn, days, seed)
    anomalies, _ = generate_anomalies(tsn, days, seed)
    p1, p2 = paths(tsn, seed, out_dir)
    try:
        p1.parent.mkdir(parents=True, exist_ok=True)
        normal.to_parquet(p1)
        anomalies.to_parquet(p2)
    except OSError:
        pass  # read-only data dir: the data are kept in memory only
    return normal, anomalies


def main(argv: list[str] | None = None) -> None:
    ap = argparse.ArgumentParser(description="Generate synthetic ML twin data")
    ap.add_argument("--tsn", default="TSN-1")
    ap.add_argument("--days", type=int, default=365)
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--out", type=Path, default=None)
    a = ap.parse_args(argv)
    normal, anomalies = generate_and_save(a.tsn, a.days, a.seed, a.out)
    p1, p2 = paths(a.tsn, a.seed, a.out)
    print(f"{p1}: {len(normal)} h; {p2}: {len(anomalies)} h, "
          f"{int(anomalies.groupby('episode_id').size().shape[0]) - 1} episodes")


if __name__ == "__main__":
    main()
