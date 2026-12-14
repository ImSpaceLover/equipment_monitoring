"""docs/ML_REPORT.md and the PNG plots docs/img/ml_<tsn>_forecast.png, ml_<tsn>_residual.png.

The report keeps one section per TSN between markers; retraining a TSN rewrites only its section."""
from __future__ import annotations

import re
import threading
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402
import numpy as np  # noqa: E402

from . import config  # noqa: E402

REPORT_NAME = "ML_REPORT.md"
_lock = threading.Lock()

HEADER = """# ML twin report (ml-twin)

Generated automatically by `mltwin.train` (spec 7.2). Each TSN section is rewritten when its model is retrained
(`POST /ml/train` or `python -m mltwin.train --tsn TSN-1 --synthetic`).

Method in short:
* target `theta_o` = hourly mean of the measured top-oil temperature; features (`mltwin/features.py`, the same function
  in training and streaming): `K_mean, K_max, theta_a, tap_pos, fans_on_share, hour_sin, hour_cos, doy_sin, doy_cos,
  K_mean_lag1..3, theta_a_lag1..3`;
* synthetic data: plant physics of the emulator (`mltwin/thermal.py` = `asutp-emulator/emulator/thermal.py`),
  minute simulation from 2025-01-01T00:00Z, noise N(0, 0.3) degC on TopOil, 0.5 % missing minute values filled by
  linear interpolation, hourly aggregation;
* models: `Ridge` and `LightGBM` (fallback `HistGradientBoosting`), both physics-informed hybrids
  (`mltwin/predict.py`): a prior of `theta_o` computed from the same 15 features only - the first-order IEC 60076-7
  top-oil equation driven by `theta_a + steady_rise(K)` of the current and the 3 lagged hours, ONAF/ONAN constants
  blended by `fans_on_share` - plus the regressor on the residual `theta_o - prior` (prior also given as an input);
  selection by validation MAE. A pure tree model (tried first) reached test MAE 0.18 degC but only 41 % recall,
  because it cannot extrapolate to "fans reported on" in the cold season and saturates at overload K = 1.3;
* time split 70 / 15 / 15 % without shuffling; `FIT = mean(|E|) + 4 std(|E|)` and `sigma = std(E)` on validation;
* IEC 60076-7 comparison: the pure difference equations (ONAF passport constants, as diagnostics-service computes
  `THETA_O_CALC`) on the same minute inputs, averaged per hour;
* detection: labelled anomaly set (separate simulation) with `fan_failure` episodes (6-48 h, anomaly = 1) and
  `overload` episodes (K = 1.3 for 3 h, anomaly = 0). Level by spec 6.2 with the `ML_EXCEED_HOURS` rules.
  Recall = share of fan_failure episodes where the level reached >= 1 inside the episode; delay = hours from the
  episode start to the end of the first hour with level >= 1; false alarms = episodes of level >= 1 that start
  outside fan_failure episodes and their 12 h recovery tail (overload hours included), per 30 days of such hours.
* targets: recall >= 90 %, <= 1 false alarm per month, MAE <= 1.5 degC (not met values are marked **NOT MET**).

Known limitations (honest reading of the numbers below):
* the false-alarm target is **not met** when overload episodes are counted: after a 3 h overload (K = 1.3) the oil
  cools down for several hours, but the fixed feature set has only 3 hourly lags of `K_mean`/`theta_a`, so the
  model cannot know that an overload happened 4-6 h ago; almost every overload episode produces one ML warning
  episode in its tail. Outside the overload episodes and their 12 h tail the rate is within the target (see the
  informative row). The anomaly set has ~1.3-1.8 overloads per month, far more than real operation;
* the remaining false alarms cluster in evenings of September (top oil just below the 60 degC fan threshold,
  fan state of previous hours is not a feature);
* with the time split the test period is November-December (no fans), while validation (FIT) is
  September-November; the test MAE is therefore lower than the validation MAE.
"""


def report_path(docs_dir: Path | None = None) -> Path:
    return (docs_dir or config.docs_dir()) / REPORT_NAME


def img_dir(docs_dir: Path | None = None) -> Path:
    return (docs_dir or config.docs_dir()) / "img"


def _f(v: Any, nd: int = 3) -> str:
    if v is None:
        return "-"
    if isinstance(v, float):
        return f"{v:.{nd}f}"
    return str(v)


def _ok(flag: bool | None) -> str:
    return "-" if flag is None else ("met" if flag else "**NOT MET**")


def section_markdown(m: dict[str, Any]) -> str:
    tsn = m["tsn"]
    det = m.get("detection") or {}
    tm = m.get("targets_met", {})
    src = m["source"]
    src_s = (f"synthetic, {src['days']} days from {src['start']}, seed {src['seed']}" if src["source"] == "synthetic"
             else f"measurements {src['from']} .. {src['to']} (anomaly set: synthetic, seed {src['anomaly_set']['seed']})")
    lines = [
        f"## {tsn}",
        "",
        f"* model version: `{m['version']}` ({m['model_name']} hybrid), file `{m['file_path']}`",
        f"* trained: {datetime.now(timezone.utc).strftime('%Y-%m-%d %H:%M:%S')} UTC; data: {src_s}",
        f"* periods: train {m['periods']['train'][0]} .. {m['periods']['train'][1]} ({m['rows']['train']} h), "
        f"validation {m['periods']['val'][0]} .. {m['periods']['val'][1]} ({m['rows']['val']} h), "
        f"test {m['periods']['test'][0]} .. {m['periods']['test'][1]} ({m['rows']['test']} h)",
        f"* FIT = {m['fit']:.3f} degC, sigma = std(E) = {m['sigma']:.3f} degC (validation); level thresholds "
        f"(hours of |E| > FIT among the last 6): {', '.join(f'L{k} >= {v:g}' for k, v in sorted(m['thresholds'].items()))}, L4 also if |E| > 2 FIT",
        "",
        "### Forecast accuracy (theta_o, degC)",
        "",
        "| Model | Val MAE | Test MAE | Test RMSE | Test R2 |",
        "| --- | --- | --- | --- | --- |",
    ]
    for name, s in m["scores"].items():
        mark = " (selected)" if name == m["model_name"] else ""
        lines.append(f"| {name} hybrid{mark} | {_f(s['val']['mae'])} | {_f(s['test']['mae'])} | "
                     f"{_f(s['test']['rmse'])} | {_f(s['test']['r2'], 4)} |")
    if m.get("iec_test"):
        i = m["iec_test"]
        lines.append(f"| IEC 60076-7 difference equations (ONAF constants) | - | {_f(i['mae'])} | {_f(i['rmse'])} | "
                     f"{_f(i['r2'], 4)} |")
    lines += ["", "### Detection (labelled anomaly set)", ""]
    if det:
        lines += [
            "| Metric | Value | Target | Status |",
            "| --- | --- | --- | --- |",
            f"| Test MAE, degC | {_f(m['test']['mae'])} | <= 1.5 | {_ok(tm.get('mae'))} |",
            f"| Recall of fan_failure episodes | {det['detected_episodes']}/{det['fan_failure_episodes']} = "
            f"{_f(100 * det['recall'] if det['recall'] is not None else None, 1)} % | >= 90 % | {_ok(tm.get('recall'))} |",
            f"| False alarms per month | {_f(det['false_alarms_per_month'], 2)} ({det['false_alarms']} in "
            f"{det['clean_hours']} h, of them {det['false_alarms_overload']} during/after overload) | <= 1 | "
            f"{_ok(tm.get('false_alarms_per_month'))} |",
            f"| False alarms per month outside overload episodes and their 12 h tail (informative) | "
            f"{_f(det.get('false_alarms_per_month_outside_overload'), 2)} ({det.get('false_alarms_outside_overload')}) | - | - |",
            f"| Detection delay, h (mean / median / max) | {_f(det['delay_mean_h'], 1)} / {_f(det['delay_median_h'], 1)} / "
            f"{_f(det['delay_max_h'])} | - | - |",
            f"| Overload episodes (label 0) | {det['overload_episodes']} | - | - |",
            "",
        ]
        if det["missed"]:
            lines.append("Missed fan_failure episodes: " + "; ".join(
                f"{e['start']} ({e['hours']} h, max |E| {e['max_absE']:.2f})" for e in det["missed"]))
            lines.append("")
        if det["fa_starts"]:
            lines.append("False alarm starts: " + ", ".join(det["fa_starts"][:30]) +
                         (" ..." if len(det["fa_starts"]) > 30 else ""))
            lines.append("")
    else:
        lines += ["No anomaly set.", ""]
    lines += [
        f"![forecast {tsn}](img/ml_{tsn}_forecast.png)",
        "",
        f"![residual {tsn}](img/ml_{tsn}_residual.png)",
        "",
    ]
    return "\n".join(lines)


def plot(res: dict[str, Any], docs_dir: Path | None = None) -> list[Path]:
    d = img_dir(docs_dir)
    d.mkdir(parents=True, exist_ok=True)
    tsn = res["tsn"]
    out = []
    test = res["_test_frame"]
    win = test.iloc[-14 * 24:]
    fig, ax = plt.subplots(figsize=(11, 4.2))
    ax.plot(win.index, win["theta_o"], color="#1f77b4", lw=1.3, label="measured theta_o (hourly mean)")
    ax.plot(win.index, win["predicted"], color="#d62728", lw=1.1, ls="--", label=f"ML forecast ({res['model_name']})")
    if "theta_o_iec" in win.columns and win["theta_o_iec"].notna().any():
        ax.plot(win.index, win["theta_o_iec"], color="#7f7f7f", lw=0.9, label="IEC 60076-7 (ONAF)")
    ax.set_title(f"{tsn}: top-oil temperature, last 14 days of the test period (MAE {res['test']['mae']:.3f} degC)")
    ax.set_ylabel("degC"); ax.grid(alpha=0.3); ax.legend(loc="upper left", fontsize=8)
    fig.autofmt_xdate(); fig.tight_layout()
    p = d / f"ml_{tsn}_forecast.png"; fig.savefig(p, dpi=90); plt.close(fig); out.append(p)

    det = res.get("_det_frame")
    fig, axes = plt.subplots(2, 1, figsize=(11, 6.5))
    e_test = (test["theta_o"] - test["predicted"]).abs()
    axes[0].plot(test.index, e_test, lw=0.7, color="#1f77b4", label="|E| test period (normal operation)")
    axes[0].axhline(res["fit"], color="#d62728", lw=1.2, label=f"FIT = {res['fit']:.2f} degC")
    axes[0].set_ylabel("|E|, degC"); axes[0].grid(alpha=0.3); axes[0].legend(fontsize=8, loc="upper left")
    axes[0].set_title(f"{tsn}: |E| = |measured - predicted|, test period (normal operation)")
    if det is not None and len(det):
        ax = axes[1]
        ax.plot(det.index, det["absE"].clip(upper=4 * res["fit"]), lw=0.6, color="#1f77b4",
                label="|E| anomaly set (clipped at 4 FIT)")
        ax.axhline(res["fit"], color="#d62728", lw=1.2, label="FIT")
        for kind, color in (("fan_failure", "#ff7f0e"), ("overload", "#2ca02c")):
            m = (det["episode_kind"] == kind).to_numpy()
            ax.fill_between(det.index, 0, 4 * res["fit"], where=m, color=color, alpha=0.25, step="mid",
                            label=f"{kind} episodes")
        ax.set_ylabel("|E|, degC"); ax.grid(alpha=0.3); ax.legend(fontsize=8, loc="upper left", ncol=4)
        ax.set_title(f"{tsn}: labelled anomaly set, level >= 1 when |E| > FIT")
    for ax in axes:
        plt.setp(ax.get_xticklabels(), rotation=25, ha="right")
    fig.tight_layout()
    p = d / f"ml_{tsn}_residual.png"; fig.savefig(p, dpi=90); plt.close(fig); out.append(p)
    return out


def write_report(res: dict[str, Any], docs_dir: Path | None = None) -> Path:
    from .train import public_metrics
    m = public_metrics(res)
    plot(res, docs_dir)
    path = report_path(docs_dir)
    with _lock:
        text = path.read_text(encoding="utf-8") if path.exists() else HEADER
        if not text.startswith("# ML twin report"):
            text = HEADER
        else:
            text = HEADER + text[text.find("<!-- BEGIN "):] if "<!-- BEGIN " in text else HEADER
        sec = f"<!-- BEGIN {m['tsn']} -->\n{section_markdown(m)}<!-- END {m['tsn']} -->\n"
        pat = re.compile(rf"<!-- BEGIN {re.escape(m['tsn'])} -->.*?<!-- END {re.escape(m['tsn'])} -->\n?", re.S)
        if pat.search(text):
            text = pat.sub(lambda _: sec, text)
        else:
            text = text.rstrip("\n") + "\n\n" + sec
        # keep the sections ordered by TSN code
        secs = re.findall(r"<!-- BEGIN (\S+) -->.*?<!-- END \1 -->\n?", text, re.S)
        blocks = {t: re.search(rf"<!-- BEGIN {re.escape(t)} -->.*?<!-- END {re.escape(t)} -->\n?", text, re.S).group(0)
                  for t in secs}
        text = HEADER.rstrip("\n") + "\n\n" + "\n".join(b.rstrip("\n") + "\n" for _, b in sorted(blocks.items()))
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_suffix(".tmp")
        tmp.write_text(text, encoding="utf-8")
        tmp.replace(path)
    return path


def read_report(docs_dir: Path | None = None) -> str:
    p = report_path(docs_dir)
    return p.read_text(encoding="utf-8") if p.exists() else ""


def safe_image(name: str, docs_dir: Path | None = None) -> Path | None:
    if not re.fullmatch(r"ml_[A-Za-z0-9_\-]+_(forecast|residual)\.png", name):
        return None
    p = img_dir(docs_dir) / name
    return p if p.is_file() else None


def np_float(v):  # pragma: no cover - helper for JSON
    return float(v) if isinstance(v, (np.floating,)) else v
