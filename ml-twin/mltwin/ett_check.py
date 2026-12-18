"""Real-data check on the ETDataset (ETT) transformer archive (plan step 4).

    python -m mltwin.ett_check --download                       # fetch ETTh1/ETTh2, run the check
    python -m mltwin.ett_check --csv data/ett/ETTh1.csv --fit-mode both --inject 20

This is a *check*, not a training source: it shows how the method behaves on real transformer noise, which the
synthetic plant cannot tell. The ETT-small files (Zhou et al., "Informer", AAAI 2021) carry hourly oil
temperature ``OT`` and load columns ``HUFL/HULL/MUFL/MULL/LUFL/LULL`` but **no** ambient temperature, fan
status, tap position or rated current, so those inputs are mapped as below and the result must be read with
that in mind (see the caveats written into docs/ml_ett_check.json and the report section):

* ``K = |HUFL| / quantile(|HUFL|, 0.99)`` clipped to [0, 1.5] (HUFL may be negative, units unknown);
* ``theta_a`` unknown -> a constant 20 degC, and as a sensitivity run a seasonal sine (mean 12 degC,
  amplitude 10 degC, minimum on 15 January); both are reported;
* ``fans_on = 1``, ``tap_pos = 0``;
* the hourly rows are upsampled to minutes (inputs forward-filled, ``TOP_OIL`` linearly interpolated) so that
  ``features.build_features`` and the physics state are used unchanged, then the hourly features feed the same
  ``train.fit_and_evaluate`` as training (70/15/15 time split, ``anomalies=None``).

On the unlabelled test part every alarm run is counted as a false alarm, so the reported rate is an **upper
bound**. ``--inject N`` adds N synthetic fan-failure signatures (first-order rise to +5 degC, tau = 2 h, lasting
12 h, random non-overlapping places, fixed seed) to the test oil temperature and reports recall / delay.

The CSV files are **not** committed: they are downloaded at run time into ``ml-twin/data/ett/`` (gitignored).
"""
from __future__ import annotations

import argparse
import json
import logging
import os
import sys
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import numpy as np
import pandas as pd

from . import config, train
from .features import TARGET, build_features
from .levels import DEFAULT_THRESHOLDS, level_series

log = logging.getLogger(__name__)

ETT_DIR = "ett"                                       # under config.data_dir() (ml-twin/data/ett, gitignored)
ETT_SMALL_URL = "https://raw.githubusercontent.com/zhouhaoyi/ETDataset/main/ETT-small/"
ETT_FILES = ("ETTh1.csv", "ETTh2.csv")
COLUMNS = ["date", "HUFL", "HULL", "MUFL", "MULL", "LUFL", "LULL", "OT"]

# theta_a is not in the dataset: a constant, and (sensitivity run) a seasonal sine, minimum on 15 January
THETA_A_CONST = 20.0
SEASONAL_MEAN, SEASONAL_AMPLITUDE, SEASONAL_MIN_DOY = 12.0, 10.0, 15
# injected fan-failure signature: first-order rise to +5 degC with tau = 2 h, lasting 12 h
INJECT_RISE, INJECT_TAU_H, INJECT_DURATION_H = 5.0, 2.0, 12
K_CLIP = 1.5

CAVEATS = (
    "The ETDataset has no ambient temperature, fan status, tap position or rated current, so theta_a is a constant "
    "20 degC (and, as a sensitivity run, a seasonal sine), fans are taken as always on and K is a load factor "
    "normalised by the 99th percentile of |HUFL| in unknown units. The test part carries no labels, so every alarm "
    "run is counted as a false alarm and the rate is an upper bound. FIT is expected to be far wider than on the "
    "synthetic plant (real sensor and model error, wrong physics constants, missing ambient); that is the point of "
    "the check: it shows what to expect on the plant's own archive. Because the real-data FIT is wide (tens of "
    "degC), the injected +5 degC fan-failure signature can sit below it and not raise the level, so the injected "
    "recall here is low by construction and is **not** a verdict on detection: on real data the false-alarm rate "
    "and the width of FIT are the numbers to watch, and a real fault must exceed the plant's own noise to alarm."
)


def _opener() -> urllib.request.OpenerDirector:
    """A urllib opener that honours HTTPS_PROXY / https_proxy (the build proxy variables)."""
    proxy = os.environ.get("HTTPS_PROXY") or os.environ.get("https_proxy") \
        or os.environ.get("HTTP_PROXY") or os.environ.get("http_proxy")
    if proxy:
        return urllib.request.build_opener(urllib.request.ProxyHandler({"http": proxy, "https": proxy}))
    return urllib.request.build_opener()


def download(dest_dir: Path | None = None, files: tuple[str, ...] = ETT_FILES) -> dict[str, Path]:
    """Fetch the ETT-small CSV files into ``dest_dir`` (default ``ml-twin/data/ett/``). Never called by tests."""
    d = Path(dest_dir) if dest_dir else config.data_dir() / ETT_DIR
    d.mkdir(parents=True, exist_ok=True)
    opener = _opener()
    opener.addheaders = [("User-Agent", "equipment-monitoring ml-twin ett_check")]
    out: dict[str, Path] = {}
    for name in files:
        dest = d / name
        if dest.is_file() and dest.stat().st_size > 0:
            log.info("ETT %s already present (%d bytes)", name, dest.stat().st_size)
            out[name] = dest
            continue
        url = ETT_SMALL_URL + name
        log.info("downloading %s", url)
        with opener.open(url, timeout=120) as r, open(dest, "wb") as f:
            f.write(r.read())
        out[name] = dest
    return out


def load_ett_csv(path: str | Path) -> pd.DataFrame:
    """Read one ETT CSV into an hourly frame indexed by UTC ``date`` with at least ``HUFL`` and ``OT``."""
    df = pd.read_csv(path)
    missing = {"date", "HUFL", "OT"} - set(df.columns)
    if missing:
        raise ValueError(f"{path}: missing columns {sorted(missing)} (expected {COLUMNS})")
    df["date"] = pd.to_datetime(df["date"], utc=True, format="mixed")
    df = df.set_index("date").sort_index()
    df = df[~df.index.duplicated(keep="first")]
    return df[["HUFL", "OT"]]


def ett_to_minutes(ett: pd.DataFrame, theta_a_mode: str = "const") -> pd.DataFrame:
    """Map ETT hourly rows to the minute rows ``build_features`` expects (plan step 4.2)."""
    if theta_a_mode not in ("const", "seasonal"):
        raise ValueError(f"unknown theta_a mode {theta_a_mode!r}")
    hufl = pd.to_numeric(ett["HUFL"], errors="coerce").astype(float)
    q99 = float(np.quantile(np.abs(hufl.to_numpy()), 0.99)) if hufl.notna().any() else 1.0
    if not np.isfinite(q99) or q99 <= 0:
        q99 = 1.0
    k = (hufl.abs() / q99).clip(0.0, K_CLIP)
    idx = ett.index
    base = pd.DataFrame({
        "ts": idx,
        "K": k.to_numpy(dtype=float),
        "theta_a": _theta_a(idx, theta_a_mode),
        "TAP_POS": 0.0,
        "FANS_ON": 1.0,
        "TOP_OIL": pd.to_numeric(ett["OT"], errors="coerce").to_numpy(dtype=float),
    }).set_index("ts")
    full = pd.date_range(base.index.min(), base.index.max(), freq="min")
    minutes = base.reindex(full)
    for c in ("K", "theta_a", "TAP_POS", "FANS_ON"):
        minutes[c] = minutes[c].ffill()
    minutes["TOP_OIL"] = minutes["TOP_OIL"].interpolate(method="linear", limit_direction="both")
    return minutes.reset_index().rename(columns={"index": "ts"})


def _theta_a(idx: pd.DatetimeIndex, mode: str) -> np.ndarray:
    if mode == "seasonal":
        doy = idx.day_of_year.to_numpy(dtype=float)
        return SEASONAL_MEAN - SEASONAL_AMPLITUDE * np.cos(2 * np.pi * (doy - SEASONAL_MIN_DOY) / 365.25)
    return np.full(len(idx), THETA_A_CONST)


def _fault_signature(duration_h: int = INJECT_DURATION_H, rise: float = INJECT_RISE,
                     tau_h: float = INJECT_TAU_H) -> np.ndarray:
    t = np.arange(duration_h, dtype=float)
    return rise * (1.0 - np.exp(-t / tau_h))


def _inject_windows(n_hours: int, n_episodes: int, duration: int, seed: int) -> list[int]:
    """Non-overlapping start indices (hours) for ``n_episodes`` episodes of ``duration`` hours."""
    rng = np.random.default_rng(seed)
    if n_hours <= duration or n_episodes <= 0:
        return []
    starts: list[int] = []
    occupied = np.zeros(n_hours, dtype=bool)
    guard = 0
    while len(starts) < n_episodes and guard < n_episodes * 200:
        guard += 1
        s = int(rng.integers(0, n_hours - duration))
        if occupied[s:s + duration].any():
            continue
        occupied[s:s + duration] = True
        starts.append(s)
    return sorted(starts)


def _alarm_runs(abs_e: np.ndarray, fit: float) -> tuple[int, float, list[int]]:
    """Number of level>=1 runs on an unlabelled hourly residual series and the rate per 30 days (upper bound)."""
    levels = np.asarray(level_series(abs_e.tolist(), fit))
    runs = train._runs(levels >= 1)
    months = len(abs_e) / 720.0
    return len(runs), (len(runs) / months if months > 0 else None), levels.tolist()


def _injected_recall_delay(abs_e: np.ndarray, fit: float, starts: list[int],
                           duration: int = INJECT_DURATION_H) -> dict[str, Any]:
    """Recall / delay of the level>=1 detection on injected episodes (same delay convention as detection)."""
    levels = np.asarray(level_series(abs_e.tolist(), fit))
    detected, delays = 0, []
    for s in starts:
        e = min(len(levels), s + duration)
        hit = np.flatnonzero(levels[s:e] >= 1)
        if hit.size:
            detected += 1
            delays.append(int(hit[0] + 1))
    return {
        "episodes": len(starts), "detected": detected,
        "recall": (detected / len(starts)) if starts else None,
        "delay_mean_h": float(np.mean(delays)) if delays else None,
        "delay_max_h": int(np.max(delays)) if delays else None,
    }


def run_one(ett: pd.DataFrame, theta_a_mode: str = "const", fit_modes: tuple[str, ...] = ("spec",),
            inject_n: int = 0, inject_seed: int = 42, tsn: str | None = None) -> list[dict[str, Any]]:
    """Map one ETT file to features, fit the hybrid models and evaluate both threshold modes on the test part."""
    tsn = tsn or "ETT"
    minutes = ett_to_minutes(ett, theta_a_mode)
    hourly = build_features(minutes)
    src = {"source": "ett", "file_rows": int(len(ett)), "theta_a": theta_a_mode,
           "from": str(ett.index[0]), "to": str(ett.index[-1])}
    res = train.fit_and_evaluate(tsn, hourly, None, dict(DEFAULT_THRESHOLDS), src)
    test = res["_test_frame"]
    predicted = test["predicted"].to_numpy(dtype=float)
    theta_o = test[TARGET].to_numpy(dtype=float)
    fits = {"spec": res["fit_spec"], "calibrated": res["fit_calibration"]["fit"]}
    out: list[dict[str, Any]] = []
    for mode in fit_modes:
        fit = float(fits[mode])
        abs_e = np.abs(theta_o - predicted)
        runs, rate, _ = _alarm_runs(abs_e, fit)
        row: dict[str, Any] = {
            "tsn": tsn, "theta_a": theta_a_mode, "fit_mode": mode, "model_name": res["model_name"],
            "mae": res["test"]["mae"], "fit": fit, "fit_spec": res["fit_spec"],
            "sigma": res["sigma"], "test_hours": int(len(test)), "alarm_runs": runs,
            "alarm_runs_per_month_upper": rate, "rows": res["rows"],
        }
        if inject_n > 0:
            starts = _inject_windows(len(test), inject_n, INJECT_DURATION_H, inject_seed)
            sig = _fault_signature()
            inj = theta_o.copy()
            for s in starts:
                inj[s:s + len(sig)] += sig
            inj_abs = np.abs(inj - predicted)
            row["inject"] = {"n": inject_n, **_injected_recall_delay(inj_abs, fit, starts)}
        else:
            row["inject"] = None
        out.append(row)
    return out


def run_check(csv_paths: list[str | Path], fit_mode: str = "spec", inject_n: int = 0, inject_seed: int = 42,
              out_path: str | Path | None = None, limit_hours: int | None = None) -> dict[str, Any]:
    """Run the check over the given CSV files and write the JSON summary. ``limit_hours`` caps each file (tests)."""
    fit_modes = ("spec", "calibrated") if fit_mode == "both" else (fit_mode,)
    files: dict[str, Any] = {}
    for p in csv_paths:
        path = Path(p)
        name = path.stem
        ett = load_ett_csv(path)
        if limit_hours and len(ett) > limit_hours:
            ett = ett.iloc[-limit_hours:]
        results: list[dict[str, Any]] = []
        for theta_a_mode in ("const", "seasonal"):
            results += run_one(ett, theta_a_mode, fit_modes, inject_n, inject_seed, tsn=name)
        files[name] = {
            "rows": int(len(ett)), "from": str(ett.index[0]), "to": str(ett.index[-1]), "results": results,
        }
        log.info("%s: %d rows, %d result rows", name, len(ett), len(results))
    summary = {
        "generated_at": datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M:%S UTC"),
        "dataset": "ETDataset (Zhou et al., Informer, AAAI 2021), ETT-small",
        "fit_mode": fit_mode, "inject": inject_n, "inject_seed": inject_seed,
        "caveats": CAVEATS, "files": files,
    }
    if out_path:
        op = Path(out_path)
        op.parent.mkdir(parents=True, exist_ok=True)
        op.write_text(json.dumps(summary, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        log.info("written %s", op)
    return summary


def _markdown_table(rows: list[dict[str, Any]]) -> list[str]:
    lines = [
        "| theta_a | fit mode | MAE, degC | FIT, degC | alarm runs /month (upper bound) | injected recall | "
        "injected delay mean, h |",
        "| --- | --- | --- | --- | --- | --- | --- |",
    ]
    for r in rows:
        inj = r.get("inject") or {}
        rec = "-" if inj.get("recall") is None else f"{100 * inj['recall']:.0f} %"
        dly = "-" if inj.get("delay_mean_h") is None else f"{inj['delay_mean_h']:.1f}"
        rate = "-" if r["alarm_runs_per_month_upper"] is None else f"{r['alarm_runs_per_month_upper']:.2f}"
        lines.append(f"| {r['theta_a']} | {r['fit_mode']} | {r['mae']:.3f} | {r['fit']:.3f} | {rate} | {rec} | {dly} |")
    return lines


def main(argv: list[str] | None = None) -> int:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    if hasattr(sys.stdout, "reconfigure"):
        try:
            sys.stdout.reconfigure(encoding="utf-8")
        except Exception:  # noqa: BLE001
            pass
    ap = argparse.ArgumentParser(description="Real-data check on the ETDataset (ETT) — not a training source.")
    ap.add_argument("--csv", action="append", default=[], help="ETT CSV file(s), repeatable")
    ap.add_argument("--download", action="store_true", help="download ETTh1/ETTh2 into ml-twin/data/ett/ and use them")
    ap.add_argument("--fit-mode", choices=["spec", "calibrated", "both"], default=config.FIT_MODE)
    ap.add_argument("--inject", type=int, default=20, help="synthetic fan-failure signatures to inject (0 = none)")
    ap.add_argument("--inject-seed", type=int, default=42)
    ap.add_argument("--limit-hours", type=int, default=None, help="cap each file to the last N hours (fast checks)")
    ap.add_argument("--out", default=str(config.docs_dir() / "ml_ett_check.json"))
    args = ap.parse_args(argv)

    paths: list[Path] = [Path(p) for p in args.csv]
    if args.download:
        paths += list(download().values())
    if not paths:
        ap.error("nothing to check: pass --csv and/or --download")
    summary = run_check(paths, args.fit_mode, args.inject, args.inject_seed, args.out, args.limit_hours)
    for name, f in summary["files"].items():
        print(f"\n## {name} ({f['rows']} rows)")
        print("\n".join(_markdown_table(f["results"])))
    print(f"\nJSON: {args.out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())