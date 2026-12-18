"""docs/ML_REPORT.md and the PNG plots docs/img/ml_<tsn>_forecast.png, ml_<tsn>_residual.png.

The report keeps one section per TSN between markers; retraining a TSN rewrites only its section."""
from __future__ import annotations

import logging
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
MULTI_SEED_NAME = "ml_multiseed.json"
MULTI_SEED_BEGIN = "<!-- BEGIN MULTI_SEED -->"
MULTI_SEED_END = "<!-- END MULTI_SEED -->"
ETT_NAME = "ml_ett_check.json"
ETT_BEGIN = "<!-- BEGIN ETT -->"
ETT_END = "<!-- END ETT -->"
_lock = threading.Lock()

HEADER = """# ML twin report (ml-twin)

Generated automatically by `mltwin.train` (spec 7.2). Each TSN section is rewritten when its model is retrained
(`POST /ml/train` or `python -m mltwin.train --tsn TSN-1 --synthetic`).

Method in short:
* target `theta_o` = hourly mean of the measured top-oil temperature; features (`mltwin/features.py`, the same function
  in training and streaming): `K_mean, K_max, theta_a, tap_pos, fans_on_share, hour_sin, hour_cos, doy_sin, doy_cos,
  K_mean_lag1..3, theta_a_lag1..3` (spec 7.1) plus `theta_o_phys`, the thermal state of the oil: the first-order
  IEC 60076-7 top-oil equation integrated minute by minute over the whole stream (ONAF constants while the fans are
  reported on, ONAN otherwise), hour mean; the first 4 h after a start or a gap > 3 h are skipped (warm-up)
  (docs/DECISIONS.md item 59);
* synthetic data: plant physics of the emulator (`mltwin/thermal.py` = `asutp-emulator/emulator/thermal.py`),
  minute simulation from 2025-01-01T00:00Z, noise N(0, 0.3) degC on TopOil, 0.5 % missing minute values filled by
  linear interpolation, hourly aggregation;
* models: `Ridge` and `LightGBM` (fallback `HistGradientBoosting`), both physics-informed hybrids
  (`mltwin/predict.py`): prior = `theta_o_phys`, plus the regressor on the residual `theta_o - prior`, whose
  inputs are clipped to their training range (no extrapolation at overload K = 1.3); selection by validation MAE.
  A fan failure shows because the fans are reported on (ONAF state) while the plant cools like ONAN;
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
* the false-alarm target is **not met in the default (spec) mode**: 1.14 alarms per month pooled over 20 runs
  (90 % CI 1.02-1.28, see «Multi-seed evaluation»); they are measurement noise. The synthetic plant
  follows the same equation as `theta_o_phys`, so the residual is almost only the N(0, 0.3) sensor noise averaged
  per hour (std of E about 0.04 degC); `FIT = mean(|E|) + 4 std(|E|)` of a half-normal |E| lies at about 3.2 sigma
  of E, and level 1 needs only one hour above FIT, which gives roughly one alarm a month by construction.
  The opt-in calibrated threshold (`ML_FIT_MODE=calibrated`, DECISIONS 60 — a deviation from the spec formula)
  brings the pooled rate to 0.89 per month (90 % CI 0.79-1.01) with recall 100 % and the same delay, but its
  upper CI still touches 1.0;
* overloads now cause only a few alarms a year (before `theta_o_phys`: almost one per overload episode);
* FIT (about 0.13 degC) reflects synthetic noise only; a model trained on real measurements gets its FIT from the
  real sensor and model errors.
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
    # threshold modes (plan step 3): the spec formula vs the calibrated GPD threshold; the detection
    # table above judges the active mode, this one always shows both
    by_mode = m.get("detection_by_mode") or {}
    cal = m.get("fit_calibration") or {}
    if by_mode and cal:
        active = m.get("fit_mode") or "spec"
        lines += ["### Threshold modes", "",
                  "| Mode | FIT, degC | false alarms /month | recall | mean delay, h |",
                  "| --- | --- | --- | --- | --- |"]
        for mode, fit_v in (("spec", m.get("fit_spec")), ("calibrated", cal.get("fit"))):
            d = by_mode.get(mode) or {}
            mark = " (active)" if mode == active else ""
            lines.append(
                f"| {mode}{mark} | {_f(fit_v)} | {_f(d.get('false_alarms_per_month'), 2)} | "
                f"{'-' if d.get('recall') is None else format(100 * d['recall'], '.1f') + ' %'} | "
                f"{'-' if d.get('delay_mean_h') is None else format(d['delay_mean_h'], '.1f')} |")
        xi_s = (f", xi = {cal['xi']:.3f}, beta = {cal['beta']:.3f}, u = {cal['u']:.3f}"
                if cal.get("xi") is not None and cal.get("beta") is not None else "")
        lines += ["", f"Calibrated threshold: GPD peaks over threshold for a target of "
                      f"{config.TARGET_FA_PER_MONTH:g} false alarms per month, method `{cal.get('method')}`{xi_s}. "
                      f"It is a deviation from the spec formula and never lower than it.", ""]
    lines += [
        f"![forecast {tsn}](img/ml_{tsn}_forecast.png)",
        "",
        f"![residual {tsn}](img/ml_{tsn}_residual.png)",
        "",
    ]
    return "\n".join(lines)


def multi_seed_markdown(summary: dict[str, Any]) -> str:
    """The «Multi-seed evaluation» section body from a summary written by ``mltwin.evaluate --json``.
    ``--fit-mode both`` summaries carry one table per threshold mode."""
    from .evaluate import _mode_summaries
    seeds = summary.get("seeds") or []
    seed_s = f"{seeds[0]}-{seeds[-1]}" if len(seeds) > 1 else (", ".join(str(s) for s in seeds) or "-")
    lines = [
        "## Multi-seed evaluation",
        "",
        f"`python -m mltwin.evaluate` — {summary.get('days', '?')} days per seed, seeds {seed_s}"
        + (f", generated {summary['generated_at']}" if summary.get("generated_at") else "")
        + ". Pooled rate = total false alarms / (clean hours / 720); 90 % CI is the Poisson interval.",
        "",
    ]
    for mode, by, ov in _mode_summaries(summary):
        if summary.get("fit_mode") == "both":
            lines += [f"### {mode} threshold", ""]
        lines += [
            "| TSN | seeds | false alarms | clean hours | pooled rate /month | 90 % CI | pooled recall | "
            "mean delay, h | MAE mean / max, °C | FIT mean, °C | seeds with rate ≤ 1.0 |",
            "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |",
        ]
        for name, a in list(by.items()) + [("overall", ov)]:
            lines.append(
                f"| {name} | {a['seeds']} | {a['false_alarms']} | {a['clean_hours']} | {_f(a['pooled_rate'], 2)} | "
                f"{_f(a['ci90'][0], 2)}…{_f(a['ci90'][1], 2)} | "
                f"{'-' if a['pooled_recall'] is None else format(100 * a['pooled_recall'], '.1f') + ' %'} | "
                f"{'-' if a['delay_mean_h'] is None else format(a['delay_mean_h'], '.1f')} | "
                f"{'-' if a['mae_mean'] is None else format(a['mae_mean'], '.3f') + ' / ' + format(a['mae_max'], '.3f')} | "
                f"{'-' if a['fit_mean'] is None else format(a['fit_mean'], '.3f')} | {a['seeds_le_1']}/{a['seeds']} |")
        lines.append("")
    return "\n".join(lines).rstrip("\n") + "\n"


def multi_seed_section(docs_dir: Path | None = None) -> str:
    """The multi-seed section between markers when ``docs/ml_multiseed.json`` exists, else empty.
    A normal training keeps it: it is re-read on every report write, never dropped by accident."""
    p = (docs_dir or config.docs_dir()) / MULTI_SEED_NAME
    if not p.is_file():
        return ""
    import json
    try:
        summary = json.loads(p.read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        log = logging.getLogger(__name__)
        log.warning("cannot read %s: %s", p, e)
        return ""
    return f"{MULTI_SEED_BEGIN}\n{multi_seed_markdown(summary)}{MULTI_SEED_END}\n"


def ett_markdown(summary: dict[str, Any]) -> str:
    """The «Real-data check (ETT)» section body from ``docs/ml_ett_check.json`` (plan step 4)."""
    lines = [
        "## Real-data check (ETT)",
        "",
        f"`mltwin.ett_check` on the ETDataset (ETT-small, {summary.get('dataset', '')}), "
        + (f"generated {summary['generated_at']}" if summary.get("generated_at") else "")
        + f"; injected fan-failure signatures: {summary.get('inject', 0)}.",
        "",
        summary.get("caveats", ""),
        "",
    ]
    for name, f in (summary.get("files") or {}).items():
        lines += [f"### {name} ({f.get('rows', '?')} rows, {f.get('from', '?')} .. {f.get('to', '?')})", ""]
        rows = f.get("results") or []
        if not rows:
            continue
        lines += [
            "| theta_a | fit mode | MAE, degC | FIT, degC | alarm runs /month (upper bound) | "
            "injected recall | injected delay mean, h |",
            "| --- | --- | --- | --- | --- | --- | --- |",
        ]
        for r in rows:
            inj = r.get("inject") or {}
            rec = "-" if inj.get("recall") is None else f"{100 * inj['recall']:.0f} %"
            dly = "-" if inj.get("delay_mean_h") is None else f"{inj['delay_mean_h']:.1f}"
            rate = "-" if r.get("alarm_runs_per_month_upper") is None else f"{r['alarm_runs_per_month_upper']:.2f}"
            lines.append(f"| {r.get('theta_a')} | {r.get('fit_mode')} | {r.get('mae', float('nan')):.3f} | "
                         f"{r.get('fit', float('nan')):.3f} | {rate} | {rec} | {dly} |")
        lines.append("")
    return "\n".join(lines).rstrip("\n") + "\n"


def ett_section(docs_dir: Path | None = None) -> str:
    """The ETT section between markers when ``docs/ml_ett_check.json`` exists, else empty. Re-read on every
    report write like the multi-seed section, so a normal training keeps it."""
    p = (docs_dir or config.docs_dir()) / ETT_NAME
    if not p.is_file():
        return ""
    import json
    try:
        summary = json.loads(p.read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        log = logging.getLogger(__name__)
        log.warning("cannot read %s: %s", p, e)
        return ""
    return f"{ETT_BEGIN}\n{ett_markdown(summary)}{ETT_END}\n"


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
        # the multi-seed and ETT sections live behind the TSN sections and mirror their JSON files; drop any
        # embedded copy (the ordered rewrite above sorts them among the TSN codes) and re-append at the end
        pat_ms = re.compile(rf"{re.escape(MULTI_SEED_BEGIN)}.*?{re.escape(MULTI_SEED_END)}\n?", re.S)
        text = pat_ms.sub("", text)
        pat_ett = re.compile(rf"{re.escape(ETT_BEGIN)}.*?{re.escape(ETT_END)}\n?", re.S)
        text = pat_ett.sub("", text)
        text += multi_seed_section(docs_dir)
        text += ett_section(docs_dir)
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
