"""Training of the ML twin (spec 7.2).

    python -m mltwin.train --tsn TSN-1 --synthetic --days 365 --seed 42
    python -m mltwin.train --tsn TSN-1 --measurements --from 2026-07-01T00:00:00Z --to 2026-08-15T00:00:00Z
    python -m mltwin.train --all --synthetic          # every TSN
    python -m mltwin.train --tsn TSN-1 --synthetic --no-db   # without PostgreSQL (file + report only)

Steps: data -> hourly features (features.build_features) -> time split 70/15/15 (no shuffle) ->
Ridge and LightGBM (HistGradientBoosting fallback), both as physics-informed hybrids (predict.HybridTopOilModel),
choice by validation MAE -> FIT = mean(|E|) + 4 std(|E|) and sigma = std(E) on validation ->
test metrics and IEC 60076-7 comparison -> detection metrics on the labelled anomaly set ->
joblib bundle MODELS_DIR/<tsn>/<version>.joblib -> ml_model row (previous one deactivated) -> docs/ML_REPORT.md.
"""
from __future__ import annotations

import argparse
import logging
import math
import os
import sys
import threading
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Callable

import joblib
import numpy as np
import pandas as pd
from sklearn.linear_model import Ridge
from sklearn.metrics import mean_absolute_error, mean_squared_error, r2_score

from . import config, synth
from .features import FEATURES, TARGET, build_features, complete_mask
from .levels import DEFAULT_THRESHOLDS, level_series
from .predict import HybridTopOilModel
from .thermal import I_RATED

log = logging.getLogger(__name__)

TARGETS = {"recall": 0.90, "false_alarms_per_month": 1.0, "mae": 1.5}
RECOVERY_HOURS = 12      # after a fan_failure episode: cooling down + 6 h level window, not counted as FA
MIN_MEASUREMENT_DAYS = 30
_train_lock = threading.Lock()


def _gbm():
    try:
        from lightgbm import LGBMRegressor
        return "LightGBM", LGBMRegressor(n_estimators=400, learning_rate=0.03, num_leaves=15,
                                         min_child_samples=40, subsample=1.0, random_state=0,
                                         deterministic=True, force_row_wise=True,
                                         n_jobs=min(4, os.cpu_count() or 1), verbose=-1)
    except Exception:  # pragma: no cover - fallback when LightGBM cannot be imported
        from sklearn.ensemble import HistGradientBoostingRegressor
        return "HistGradientBoosting", HistGradientBoostingRegressor(max_iter=400, learning_rate=0.05,
                                                                     random_state=0)


def candidates(features: list[str] | None = None) -> dict[str, HybridTopOilModel]:
    gname, gbm = _gbm()
    feats = list(features) if features else None  # None: the model default, FEATURES
    return {"Ridge": HybridTopOilModel(Ridge(alpha=1.0), feats), gname: HybridTopOilModel(gbm, feats)}


def _metrics(y, p) -> dict[str, float]:
    y = np.asarray(y, dtype=float); p = np.asarray(p, dtype=float)
    return {"mae": float(mean_absolute_error(y, p)), "rmse": float(np.sqrt(mean_squared_error(y, p))),
            "r2": float(r2_score(y, p))}


def time_split(data: pd.DataFrame) -> tuple[pd.DataFrame, pd.DataFrame, pd.DataFrame]:
    n = len(data)
    a, b = int(round(n * 0.70)), int(round(n * 0.85))
    return data.iloc[:a], data.iloc[a:b], data.iloc[b:]


def _runs(flag: np.ndarray) -> list[tuple[int, int]]:
    """[start, end) index ranges where flag is true."""
    out, start = [], None
    for i, f in enumerate(flag):
        if f and start is None:
            start = i
        elif not f and start is not None:
            out.append((start, i)); start = None
    if start is not None:
        out.append((start, len(flag)))
    return out


def evaluate_detection(model, anomalies: pd.DataFrame, fit: float,
                       thresholds: dict[int, float]) -> tuple[dict[str, Any], pd.DataFrame]:
    """Recall / delay on fan_failure episodes, false alarms per 30 days outside fan_failure episodes."""
    aa = anomalies[complete_mask(anomalies) & anomalies[TARGET].notna()].copy()
    aa["predicted"] = model.predict(aa[model.features])
    aa["E"] = aa[TARGET] - aa["predicted"]
    aa["absE"] = aa["E"].abs()
    aa["level"] = level_series(aa["absE"].to_numpy(), fit, thresholds)
    kind = aa["episode_kind"].fillna("").to_numpy()
    ep = aa["episode_id"].fillna(0).astype(int).to_numpy()
    lvl = aa["level"].to_numpy()
    n = len(aa)

    # clean hours: not in a fan_failure episode and not in its recovery tail
    excluded = np.zeros(n, dtype=bool)
    episodes = []
    for eid in sorted(set(ep[kind == "fan_failure"])):
        idx = np.flatnonzero(ep == eid)
        s, e = idx[0], idx[-1] + 1
        excluded[s:min(n, e + RECOVERY_HOURS)] = True
        hit = np.flatnonzero(lvl[s:e] >= 1)
        episodes.append({"episode_id": int(eid), "start": aa.index[s].isoformat(), "hours": int(e - s),
                         "detected": bool(hit.size), "delay_h": int(hit[0] + 1) if hit.size else None,
                         "max_level": int(lvl[s:e].max()), "max_absE": float(aa["absE"].iloc[s:e].max())})
    alarm_runs = _runs(lvl >= 1)
    fa_runs = [(s, e) for s, e in alarm_runs if not excluded[s]]
    # overload zone: overload hours and the following RECOVERY_HOURS (the 3 h lags cannot describe the
    # cooling-down after an overload, see report)
    over_zone = np.zeros(n, dtype=bool)
    for eid in sorted(set(ep[kind == "overload"])):
        idx = np.flatnonzero(ep == eid)
        over_zone[idx[0]:min(n, idx[-1] + 1 + RECOVERY_HOURS)] = True
    fa_overload = [(s, e) for s, e in fa_runs if over_zone[s]]
    other_hours = int((~excluded & ~over_zone).sum())
    clean_hours = int((~excluded).sum())
    months = clean_hours / 720.0
    detected = [e for e in episodes if e["detected"]]
    delays = [e["delay_h"] for e in detected]
    over_ids = sorted(set(ep[kind == "overload"]))
    res = {
        "fan_failure_episodes": len(episodes),
        "detected_episodes": len(detected),
        "recall": (len(detected) / len(episodes)) if episodes else None,
        "delay_mean_h": float(np.mean(delays)) if delays else None,
        "delay_median_h": float(np.median(delays)) if delays else None,
        "delay_max_h": int(np.max(delays)) if delays else None,
        "overload_episodes": len(over_ids),
        "clean_hours": clean_hours,
        "false_alarms": len(fa_runs),
        "false_alarms_overload": len(fa_overload),
        "false_alarms_per_month": (len(fa_runs) / months) if months > 0 else None,
        "false_alarms_outside_overload": len(fa_runs) - len(fa_overload),
        "false_alarms_per_month_outside_overload":
            ((len(fa_runs) - len(fa_overload)) / (other_hours / 720.0)) if other_hours else None,
        "missed": [e for e in episodes if not e["detected"]],
        "episodes": episodes,
        "fa_starts": [aa.index[s].isoformat() for s, _ in fa_runs],
    }
    return res, aa


def new_version() -> str:
    return "v" + datetime.now(timezone.utc).strftime("%Y%m%d%H%M%S")


def calibrated_fit(abs_val, target_per_month: float, fit_spec: float) -> dict[str, Any]:
    """GPD (peaks over threshold) quantile of |E| for a target false-alarm rate (plan step 3.2).

    The validation set is only ~55 days, so the empirical quantile at p = target/720 per hour rests on
    <= 1 point. u = 90th percentile of |E|, exceedances y = |E| - u are fitted with a generalized
    Pareto distribution (scipy.stats.genpareto, floc=0); the threshold satisfies
    P(|E| > FIT_cal) = target/720 per hour:
        FIT_cal = u + beta/xi * ((p/zeta)^(-xi) - 1),  zeta = len(y)/len(abs_val),
        for |xi| < 1e-6 the exponential limit u + beta*ln(zeta/p).
    Guard rails: never below the spec FIT; if the fit fails or xi >= 0.5 (unstable heavy tail),
    fall back to max(fit_spec, quantile(abs_val, 1 - p)) with method "quantile_fallback".
    """
    a = np.asarray(abs_val, dtype=float)
    a = a[np.isfinite(a)]
    p = max(float(target_per_month), 0.0) / 720.0
    u = float(np.quantile(a, 0.90))
    y = a[a > u] - u
    base = {"fit_spec": float(fit_spec), "u": u}
    xi: float | None = None
    beta: float | None = None
    if y.size >= 10 and p > 0:
        try:
            from scipy.stats import genpareto
            xi_f, _loc, beta_f = genpareto.fit(y, floc=0)
            xi, beta = float(xi_f), float(beta_f)
        except Exception:  # noqa: BLE001 - scipy missing or degenerate tail
            xi = beta = None
        if xi is not None and np.isfinite(xi) and np.isfinite(beta) and beta > 0 and xi < 0.5:
            zeta = y.size / a.size
            if abs(xi) < 1e-6:
                fit_cal = u + beta * math.log(zeta / p)
            else:
                fit_cal = u + beta / xi * ((p / zeta) ** (-xi) - 1.0)
            if np.isfinite(fit_cal):
                return {**base, "fit": max(fit_cal, float(fit_spec)), "method": "gpd", "xi": xi, "beta": beta}
    return {**base, "fit": max(float(fit_spec), float(np.quantile(a, 1 - p))),
            "method": "quantile_fallback", "xi": xi, "beta": beta}


def fit_and_evaluate(tsn: str, hourly: pd.DataFrame, anomalies: pd.DataFrame | None,
                     thresholds: dict[int, float], source: dict[str, Any],
                     features: list[str] | None = None, fit_mode: str | None = None) -> dict[str, Any]:
    """Fit and evaluate one model. ``features``: the feature columns to use (default FEATURES);
    the ablation of the false-alarm plan trains subsets of build_features' output.
    ``fit_mode``: "spec" (default, config.FIT_MODE) or "calibrated" — the threshold of the effective
    mode becomes ``res["fit"]``; both modes are always computed (``detection_by_mode``, ``fit_spec``,
    ``fit_calibration``) so the UI and the report can show them side by side (plan step 3)."""
    feats = list(features) if features else list(FEATURES)
    mode = (fit_mode or config.FIT_MODE or "spec").lower()
    if mode not in ("spec", "calibrated"):
        raise ValueError(f"unknown fit mode {mode!r} (spec or calibrated)")
    data = hourly[complete_mask(hourly) & hourly[TARGET].notna()]
    if len(data) < 24 * 7:
        raise ValueError(f"not enough hourly rows for training: {len(data)}")
    train, val, test = time_split(data)
    scores, fitted = {}, {}
    for name, model in candidates(feats).items():
        t0 = time.time()
        model.fit(train[feats], train[TARGET])
        scores[name] = {"val": _metrics(val[TARGET], model.predict(val[feats])),
                        "test": _metrics(test[TARGET], model.predict(test[feats])),
                        "fit_seconds": round(time.time() - t0, 2)}
        fitted[name] = model
    best = min(scores, key=lambda k: scores[k]["val"]["mae"])
    model = fitted[best]
    e_val = val[TARGET].to_numpy() - model.predict(val[feats])
    abs_val = np.abs(e_val)
    fit_spec = float(abs_val.mean() + 4 * abs_val.std())
    sigma = float(e_val.std())
    calibration = calibrated_fit(abs_val, config.TARGET_FA_PER_MONTH, fit_spec)
    fit = fit_spec if mode == "spec" else calibration["fit"]
    p_test = model.predict(test[feats])
    iec = None
    if "theta_o_iec" in test.columns and test["theta_o_iec"].notna().all():
        iec = _metrics(test[TARGET], test["theta_o_iec"])
    detection_by_mode: dict[str, Any] = {}
    det_frame = None
    if anomalies is not None:
        det_spec, frame_spec = evaluate_detection(model, anomalies, fit_spec, thresholds)
        detection_by_mode["spec"] = det_spec
        frame_cal = frame_spec
        if calibration["fit"] == fit_spec:
            det_cal = det_spec
        else:
            det_cal, frame_cal = evaluate_detection(model, anomalies, calibration["fit"], thresholds)
        detection_by_mode["calibrated"] = det_cal
        det_frame = frame_spec if mode == "spec" else frame_cal
        detection = det_spec if mode == "spec" else det_cal
    else:
        detection = None
    return {
        "tsn": tsn, "model_name": best, "model": model, "fit": fit, "sigma": sigma,
        "fit_mode": mode, "fit_spec": fit_spec, "fit_calibration": calibration,
        "detection_by_mode": detection_by_mode,
        "features": feats,
        "scores": scores, "test": scores[best]["test"], "iec_test": iec, "detection": detection,
        "rows": {"train": len(train), "val": len(val), "test": len(test)},
        "periods": {k: [d.index[0].isoformat(), d.index[-1].isoformat()]
                    for k, d in (("train", train), ("val", val), ("test", test))},
        "train_from": data.index[0].to_pydatetime(),
        "train_to": (data.index[-1] + pd.Timedelta(hours=1)).to_pydatetime(),
        "source": source, "thresholds": {int(k): float(v) for k, v in thresholds.items()},
        "_test_frame": test.assign(predicted=p_test), "_det_frame": det_frame,
    }


def save_bundle(res: dict[str, Any], models_dir: Path) -> tuple[str, Path]:
    d = Path(models_dir).resolve() / res["tsn"]
    d.mkdir(parents=True, exist_ok=True)
    version = new_version()
    while (d / f"{version}.joblib").exists():
        time.sleep(1.0)
        version = new_version()
    path = d / f"{version}.joblib"
    bundle = {
        "tsn": res["tsn"], "version": version, "model": res["model"], "model_name": res["model_name"],
        "features": list(res["model"].features), "fit": res["fit"], "sigma": res["sigma"],
        "fit_mode": res.get("fit_mode", "spec"), "fit_spec": res.get("fit_spec", res["fit"]),
        "fit_calibration": res.get("fit_calibration"), "detection_by_mode": res.get("detection_by_mode"),
        "train_from": res["train_from"], "train_to": res["train_to"],
        "trained_at": datetime.now(timezone.utc), "thresholds": res["thresholds"],
        "metrics": public_metrics(res, version, str(path)),
    }
    tmp = path.with_suffix(".tmp")
    joblib.dump(bundle, tmp)
    os.replace(tmp, path)
    return version, path


def public_metrics(res: dict[str, Any], version: str | None = None, path: str | None = None) -> dict[str, Any]:
    keys = ("tsn", "model_name", "fit", "sigma", "scores", "test", "iec_test", "detection", "rows",
            "periods", "source", "thresholds")
    out = {k: res[k] for k in keys}
    out["fit_mode"] = res.get("fit_mode", "spec")
    out["fit_spec"] = res.get("fit_spec", res.get("fit"))
    out["fit_calibration"] = res.get("fit_calibration")
    out["detection_by_mode"] = res.get("detection_by_mode") or {}
    out["train_from"] = res["train_from"].isoformat()
    out["train_to"] = res["train_to"].isoformat()
    out["version"] = version or res.get("version")
    out["file_path"] = path or res.get("file_path")
    out["targets"] = TARGETS
    det = res["detection"] or {}
    out["targets_met"] = {
        "mae": res["test"]["mae"] <= TARGETS["mae"],
        "recall": None if det.get("recall") is None else det["recall"] >= TARGETS["recall"],
        "false_alarms_per_month": None if det.get("false_alarms_per_month") is None
        else det["false_alarms_per_month"] <= TARGETS["false_alarms_per_month"],
    }
    return out


def _thresholds(db) -> dict[int, float]:
    if db is not None:
        try:
            t = db.exceed_thresholds()
            if t:
                return t
        except Exception as e:  # noqa: BLE001
            log.warning("cannot read ML_EXCEED_HOURS rules, using defaults: %s", e)
    return dict(DEFAULT_THRESHOLDS)


def run_training(tsn: str, source: str = "synthetic", days: int | None = None, seed: int | None = None,
                 t_from: datetime | None = None, t_to: datetime | None = None, db=None,
                 models_dir: Path | None = None, docs_dir: Path | None = None, write_report: bool = True,
                 save_data: bool = True, progress: Callable[[str], None] | None = None,
                 fit_mode: str | None = None) -> dict[str, Any]:
    """Train one TSN model. ``db`` = mltwin.db.Database or None (no DB writes, defaults for rules).
    ``fit_mode``: "spec" (default) or "calibrated" — the threshold mode of the trained model."""
    say = progress or (lambda m: log.info("%s: %s", tsn, m))
    days = days or config.DEFAULT_DAYS
    seed = config.DEFAULT_SEED if seed is None else seed
    models_dir = models_dir or config.models_dir()
    thresholds = _thresholds(db)
    with _train_lock:
        t0 = time.time()
        if source == "synthetic":
            say(f"generating synthetic data: {days} days, seed {seed}")
            if save_data:
                hourly, anomalies = synth.generate_and_save(tsn, days, seed)
            else:
                hourly = synth.generate(tsn, days, seed)
                anomalies, _ = synth.generate_anomalies(tsn, days, seed)
            src = {"source": "synthetic", "days": days, "seed": seed, "start": synth.START.isoformat()}
        elif source == "measurements":
            if db is None:
                raise ValueError("training on measurements needs the database")
            if t_from is None or t_to is None:
                raise ValueError("'from' and 'to' are required for source=measurements")
            if t_to - t_from < timedelta(days=MIN_MEASUREMENT_DAYS):
                raise ValueError(f"period must be at least {MIN_MEASUREMENT_DAYS} days")
            say(f"loading measurements {t_from.isoformat()} .. {t_to.isoformat()}")
            minutes = db.minute_measurements(tsn, t_from, t_to)
            rated = db.passport_value(tsn, "RATED_CURRENT_HV") or I_RATED
            hourly = build_features(minutes, rated_current=rated)
            usable = int((complete_mask(hourly) & hourly[TARGET].notna()).sum()) if len(hourly) else 0
            if usable < MIN_MEASUREMENT_DAYS * 24:
                raise ValueError(f"not enough measurement data: {usable} complete hours, "
                                 f"need at least {MIN_MEASUREMENT_DAYS * 24} ({MIN_MEASUREMENT_DAYS} days)")
            say("generating synthetic anomaly set for detection metrics")
            anomalies, _ = synth.generate_anomalies(tsn, days, seed)
            src = {"source": "measurements", "from": t_from.isoformat(), "to": t_to.isoformat(),
                   "rated_current_hv": rated, "anomaly_set": {"days": days, "seed": seed}}
        else:
            raise ValueError(f"unknown source {source}")
        say("fitting models")
        res = fit_and_evaluate(tsn, hourly, anomalies, thresholds, src, fit_mode=fit_mode)
        version, path = save_bundle(res, models_dir)
        res["version"], res["file_path"] = version, str(path)
        if db is not None:
            res["ml_model_id"] = db.register_model(tsn, version, res["train_from"], res["train_to"],
                                                   res["fit"], res["sigma"], str(path),
                                                   fit_mode=res.get("fit_mode", "spec"),
                                                   fit_spec=res.get("fit_spec"))
        res["duration_s"] = round(time.time() - t0, 1)
        if write_report:
            from . import report
            try:
                report.write_report(res, docs_dir)
            except OSError as e:
                log.warning("cannot write report: %s", e)
        say(f"done: version {version}, {res['model_name']}, test MAE {res['test']['mae']:.3f}, "
            f"FIT {res['fit']:.3f} ({res.get('fit_mode', 'spec')}), {res['duration_s']} s")
        return res


def _parse_dt(s: str) -> datetime:
    d = datetime.fromisoformat(s.replace("Z", "+00:00"))
    return d if d.tzinfo else d.replace(tzinfo=timezone.utc)


def main(argv: list[str] | None = None) -> int:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    ap = argparse.ArgumentParser(description="Train the ML twin of the top-oil temperature")
    ap.add_argument("--tsn", action="append", help="equipment code (repeatable); default all TSN")
    ap.add_argument("--all", action="store_true")
    g = ap.add_mutually_exclusive_group()
    g.add_argument("--synthetic", action="store_true", help="train on synthetic data (default)")
    g.add_argument("--measurements", action="store_true", help="train on table measurement")
    ap.add_argument("--from", dest="t_from")
    ap.add_argument("--to", dest="t_to")
    ap.add_argument("--days", type=int, default=config.DEFAULT_DAYS)
    ap.add_argument("--seed", type=int, default=config.DEFAULT_SEED)
    ap.add_argument("--no-db", action="store_true", help="do not use PostgreSQL")
    ap.add_argument("--no-report", action="store_true")
    a = ap.parse_args(argv)
    db = None
    if not a.no_db:
        from .db import Database
        db = Database()
    tsns = a.tsn or []
    if a.all or not tsns:
        tsns = db.tsn_codes() if db is not None else config.default_tsns()
    source = "measurements" if a.measurements else "synthetic"
    rc = 0
    for tsn in tsns:
        try:
            res = run_training(tsn, source, a.days, a.seed,
                               _parse_dt(a.t_from) if a.t_from else None,
                               _parse_dt(a.t_to) if a.t_to else None, db=db, write_report=not a.no_report)
            det = res["detection"] or {}
            print(f"{tsn}: version={res['version']} model={res['model_name']} file={res['file_path']} "
                  f"MAE={res['test']['mae']:.3f} RMSE={res['test']['rmse']:.3f} R2={res['test']['r2']:.4f} "
                  f"FIT={res['fit']:.3f} recall={det.get('recall')} FA/month={det.get('false_alarms_per_month')}")
        except Exception as e:  # noqa: BLE001
            log.exception("training of %s failed", tsn)
            print(f"{tsn}: FAILED: {e}", file=sys.stderr)
            rc = 1
    return rc


if __name__ == "__main__":
    sys.exit(main())
