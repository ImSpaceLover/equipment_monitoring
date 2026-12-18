"""Multi-seed evaluation of the false-alarm rate — the honest yardstick (plan: docs/plans/ML_FALSE_ALARMS_PLAN.md).

    python -m mltwin.evaluate --tsn TSN-1 --tsn TSN-2 --seeds 42-51 --days 365 --json docs/ml_multiseed.json

For every (tsn, seed): synthetic data (``synth.generate`` + ``synth.generate_anomalies``) and
``train.fit_and_evaluate`` — nothing is saved (no bundle, no DB row, no report). Then the pooled
false-alarm rate over all seeds with a 90 % Poisson confidence interval. One year of data carries ~16
false alarms, so a single-seed rate has ~±0.3 per month of Poisson uncertainty; every feature or
threshold change is judged on this pooled rate, never on one seed.
"""
from __future__ import annotations

import argparse
import json
import logging
import sys
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Iterable

import numpy as np
from scipy.stats import chi2

from . import config, synth, train
from .features import FEATURES
from .levels import DEFAULT_THRESHOLDS

log = logging.getLogger(__name__)


def poisson_ci(n: int, months: float) -> tuple[float, float]:
    """90 % confidence interval of a Poisson rate (counts per month of exposure), by the chi-square
    formula: lower = chi2.ppf(0.05, 2n) / (2 T) — 0 when n = 0; upper = chi2.ppf(0.95, 2n+2) / (2 T)."""
    if months <= 0:
        raise ValueError("exposure (months) must be positive")
    lo = 0.0 if n == 0 else float(chi2.ppf(0.05, 2 * n) / (2 * months))
    hi = float(chi2.ppf(0.95, 2 * n + 2) / (2 * months))
    return lo, hi


def _row_from(tsn: str, seed: int, res: dict[str, Any], mode: str) -> dict[str, Any]:
    """One per-seed row for a threshold mode, from a fit_and_evaluate result (both modes are computed)."""
    det = (res.get("detection_by_mode") or {}).get(mode) or {}
    fa = int(det.get("false_alarms") or 0)
    clean = int(det.get("clean_hours") or 0)
    fit = float(res["fit_spec"] if mode == "spec" else res["fit_calibration"]["fit"])
    return {
        "tsn": tsn, "seed": seed, "fit_mode": mode,
        "false_alarms": fa,
        "clean_hours": clean,
        "false_alarms_overload": int(det.get("false_alarms_overload") or 0),
        "fan_failure_episodes": int(det.get("fan_failure_episodes") or 0),
        "detected_episodes": int(det.get("detected_episodes") or 0),
        "delay_mean_h": det.get("delay_mean_h"),
        "mae": float(res["test"]["mae"]),
        "mae_val": float(res["scores"][res["model_name"]]["val"]["mae"]),
        "fit": fit,
        "rate_per_month": (fa / (clean / 720.0)) if clean else None,
    }


def evaluate_one(tsn: str, seed: int, days: int, features: list[str] | None = None,
                 fit_mode: str = "spec") -> dict[str, Any]:
    """Train and evaluate one (tsn, seed); no files, no DB (fit_and_evaluate only computes).
    ``features``: feature columns to train on (default FEATURES) — the ablation of the false-alarm plan.
    ``fit_mode``: "spec" or "calibrated" — which threshold mode the row reports (both are always fitted)."""
    hourly = synth.generate(tsn, days, seed)
    anomalies, _ = synth.generate_anomalies(tsn, days, seed)
    src = {"source": "synthetic", "days": days, "seed": seed, "start": synth.START.isoformat()}
    res = train.fit_and_evaluate(tsn, hourly, anomalies, dict(DEFAULT_THRESHOLDS), src, features=features)
    return _row_from(tsn, seed, res, fit_mode)


def _aggregate(rows: list[dict[str, Any]]) -> dict[str, Any]:
    fa = sum(r["false_alarms"] for r in rows)
    hours = sum(r["clean_hours"] for r in rows)
    months = hours / 720.0
    episodes = sum(r["fan_failure_episodes"] for r in rows)
    detected = sum(r["detected_episodes"] for r in rows)
    delays = [r["delay_mean_h"] for r in rows if r["delay_mean_h"] is not None]
    maes = [r["mae"] for r in rows]
    mae_vals = [r["mae_val"] for r in rows if r.get("mae_val") is not None]
    fits = [r["fit"] for r in rows]
    rates = [r["rate_per_month"] for r in rows if r["rate_per_month"] is not None]
    return {
        "seeds": len(rows),
        "false_alarms": fa,
        "clean_hours": hours,
        "months": round(months, 3),
        "pooled_rate": (fa / months) if months else None,
        "ci90": [poisson_ci(fa, months)[0], poisson_ci(fa, months)[1]] if months else [None, None],
        "episodes": episodes,
        "detected_episodes": detected,
        "pooled_recall": (detected / episodes) if episodes else None,
        "delay_mean_h": float(np.mean(delays)) if delays else None,
        "mae_mean": float(np.mean(maes)) if maes else None,
        "mae_max": float(np.max(maes)) if maes else None,
        "mae_val_mean": float(np.mean(mae_vals)) if mae_vals else None,
        "fit_mean": float(np.mean(fits)) if fits else None,
        "seeds_le_1": sum(1 for v in rates if v <= 1.0),
    }


def _run_pair(pair: tuple[str, int, int, list[str] | None, str]) -> dict[str, Any]:
    tsn, seed, days, features, fit_mode = pair
    return evaluate_one(tsn, seed, days, features=features, fit_mode=fit_mode)


def _run_pair_both(pair: tuple[str, int, int, list[str] | None]) -> list[dict[str, Any]]:
    """One fit, two rows: ``--fit-mode both`` must not train every model twice."""
    tsn, seed, days, features = pair
    hourly = synth.generate(tsn, days, seed)
    anomalies, _ = synth.generate_anomalies(tsn, days, seed)
    src = {"source": "synthetic", "days": days, "seed": seed, "start": synth.START.isoformat()}
    res = train.fit_and_evaluate(tsn, hourly, anomalies, dict(DEFAULT_THRESHOLDS), src, features=features)
    return [_row_from(tsn, seed, res, m) for m in ("spec", "calibrated")]


def _map(pairs: list, fn, jobs: int) -> list:
    if jobs > 1 and len(pairs) > 1:
        from concurrent.futures import ProcessPoolExecutor
        with ProcessPoolExecutor(max_workers=jobs) as ex:
            return list(ex.map(fn, pairs))
    return [fn(p) for p in pairs]


def evaluate(tsns: Iterable[str], seeds: Iterable[int], days: int = 365, jobs: int = 1,
             features: list[str] | None = None, fit_mode: str = "spec") -> dict[str, Any]:
    """Evaluate every (tsn, seed); per-seed rows plus pooled aggregates per TSN and overall.
    ``fit_mode`` "both" fits once per pair and reports the aggregates of each threshold mode
    (``by_tsn[tsn]`` and ``overall`` become {"spec": ..., "calibrated": ...})."""
    if fit_mode not in ("spec", "calibrated", "both"):
        raise ValueError(f"unknown fit mode {fit_mode!r}")
    tsns, seeds = list(tsns), list(seeds)
    summary: dict[str, Any] = {
        "generated_at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "days": days,
        "seeds": seeds,
        "features": list(features) if features else list(FEATURES),
        "fit_mode": fit_mode,
    }
    if fit_mode == "both":
        pairs = [(t, s, days, features) for t in tsns for s in seeds]
        rows = [r for group in _map(pairs, _run_pair_both, jobs) for r in group]
        summary["rows"] = rows
        summary["by_tsn"] = {
            t: {m: _aggregate([r for r in rows if r["tsn"] == t and r["fit_mode"] == m])
                for m in ("spec", "calibrated")}
            for t in tsns}
        summary["overall"] = {m: _aggregate([r for r in rows if r["fit_mode"] == m])
                              for m in ("spec", "calibrated")}
        return summary
    pairs = [(t, s, days, features, fit_mode) for t in tsns for s in seeds]
    rows = _map(pairs, _run_pair, jobs)
    summary["rows"] = rows
    summary["by_tsn"] = {t: _aggregate([r for r in rows if r["tsn"] == t]) for t in tsns}
    summary["overall"] = _aggregate(rows)
    return summary


def parse_seeds(spec: str) -> list[int]:
    """``42-51`` or ``1,3,7-9`` -> sorted list of seeds."""
    out: list[int] = []
    for part in str(spec).split(","):
        part = part.strip()
        if not part:
            continue
        if "-" in part:
            a, b = part.split("-", 1)
            out.extend(range(int(a), int(b) + 1))
        else:
            out.append(int(part))
    if not out:
        raise ValueError(f"no seeds in {spec!r}")
    return out


def _fmt_rate(v: float | None) -> str:
    return "-" if v is None else f"{v:.2f}"


def _fmt_ci(ci: list[float | None]) -> str:
    if ci[0] is None or ci[1] is None:
        return "-"
    return f"{ci[0]:.2f}…{ci[1]:.2f}"


def _mode_summaries(summary: dict[str, Any]) -> list[tuple[str, dict[str, Any], dict[str, Any]]]:
    """[(mode, by_tsn, overall)] — one entry for single-mode runs, two for ``--fit-mode both``."""
    by, ov = summary.get("by_tsn") or {}, summary.get("overall") or {}
    nested = bool(by) and all(isinstance(v, dict) and "spec" in v and "calibrated" in v for v in by.values())
    if summary.get("fit_mode") == "both" and nested:
        return [(m, {t: v[m] for t, v in by.items()}, ov.get(m) or {}) for m in ("spec", "calibrated")]
    return [(summary.get("fit_mode") or "spec", by, ov)]


def markdown_table(summary: dict[str, Any]) -> str:
    """Markdown table of the aggregates (per TSN and overall); one table per threshold mode for "both"."""
    parts = []
    for mode, by, ov in _mode_summaries(summary):
        lines = [
            "| TSN | seeds | false alarms | clean hours | pooled rate /month | 90 % CI | pooled recall | "
            "mean delay, h | MAE mean / max, °C | FIT mean, °C | seeds with rate ≤ 1.0 |",
            "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |",
        ]
        for name, a in list(by.items()) + [("overall", ov)]:
            lines.append(
                f"| {name} | {a['seeds']} | {a['false_alarms']} | {a['clean_hours']} | {_fmt_rate(a['pooled_rate'])} | "
                f"{_fmt_ci(a['ci90'])} | "
                f"{'-' if a['pooled_recall'] is None else format(100 * a['pooled_recall'], '.1f') + ' %'} | "
                f"{'-' if a['delay_mean_h'] is None else format(a['delay_mean_h'], '.1f')} | "
                f"{'-' if a['mae_mean'] is None else format(a['mae_mean'], '.3f') + ' / ' + format(a['mae_max'], '.3f')} | "
                f"{'-' if a['fit_mean'] is None else format(a['fit_mean'], '.3f')} | {a['seeds_le_1']}/{a['seeds']} |")
        if summary.get("fit_mode") == "both":
            lines.insert(0, f"### {mode} threshold\n")
        parts.append("\n".join(lines))
    return "\n\n".join(parts)


def main(argv: list[str] | None = None) -> int:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    # the table has non-ASCII characters (≤, °C); a cp1251 console must not kill the run
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    ap = argparse.ArgumentParser(description="Multi-seed evaluation of the false-alarm rate (pooled, Poisson CI)")
    ap.add_argument("--tsn", action="append", help="equipment code (repeatable); default all TSN")
    ap.add_argument("--seeds", default=f"{config.DEFAULT_SEED}-{config.DEFAULT_SEED + 9}",
                    help="seed range or list, e.g. 42-51 or 1,3,7-9")
    ap.add_argument("--days", type=int, default=config.DEFAULT_DAYS)
    ap.add_argument("--jobs", type=int, default=1, help="parallel worker processes")
    ap.add_argument("--fit-mode", choices=["spec", "calibrated", "both"], default=config.FIT_MODE,
                    help="threshold mode of the rows; \"both\" fits once per pair and aggregates each mode")
    ap.add_argument("--json", type=Path, default=None, help="write rows and aggregates to this JSON file")
    a = ap.parse_args(argv)
    tsns = a.tsn or config.default_tsns()
    seeds = parse_seeds(a.seeds)
    log.info("evaluating %s x seeds %s x %s days (jobs=%s, fit_mode=%s)", tsns, seeds, a.days, a.jobs, a.fit_mode)
    summary = evaluate(tsns, seeds, days=a.days, jobs=a.jobs, fit_mode=a.fit_mode)
    print(markdown_table(summary))
    if a.json:
        a.json.parent.mkdir(parents=True, exist_ok=True)
        tmp = a.json.with_suffix(".tmp")
        tmp.write_text(json.dumps(summary, indent=1), encoding="utf-8")
        tmp.replace(a.json)
        log.info("written %s", a.json)
    return 0


if __name__ == "__main__":
    sys.exit(main())