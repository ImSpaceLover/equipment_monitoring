"""Multi-seed evaluation harness (mltwin.evaluate): Poisson CI and the pooled false-alarm rate."""
import json

import pytest

from mltwin import report
from mltwin.evaluate import evaluate, markdown_table, parse_seeds, poisson_ci


def test_poisson_ci_zero_count():
    lo, hi = poisson_ci(0, 1.0)
    assert lo == 0.0
    assert hi == pytest.approx(2.996, abs=1e-3)


def test_poisson_ci_ten_counts_ten_months():
    lo, hi = poisson_ci(10, 10.0)
    assert lo < 1.0 < hi


def test_evaluate_two_seeds():
    res = evaluate(["TSN-1"], seeds=[1, 2], days=45)
    rows = res["rows"]
    assert len(rows) == 2 and [r["seed"] for r in rows] == [1, 2]
    keys = {"tsn", "seed", "false_alarms", "clean_hours", "false_alarms_overload",
            "fan_failure_episodes", "detected_episodes", "delay_mean_h", "mae", "fit",
            "rate_per_month"}
    for r in rows:
        assert r["tsn"] == "TSN-1" and keys <= set(r)
    agg = res["by_tsn"]["TSN-1"]
    fa = sum(r["false_alarms"] for r in rows)
    hours = sum(r["clean_hours"] for r in rows)
    assert agg["pooled_rate"] == pytest.approx(fa / (hours / 720.0))
    lo, hi = agg["ci90"]
    assert lo <= agg["pooled_rate"] <= hi
    assert agg["seeds"] == 2
    assert 0 <= agg["seeds_le_1"] <= 2
    overall = res["overall"]
    assert overall["pooled_rate"] == pytest.approx(fa / (hours / 720.0))


def test_parse_seeds():
    assert parse_seeds("42-44") == [42, 43, 44]
    assert parse_seeds("1,3,7-9") == [1, 3, 7, 8, 9]
    with pytest.raises(ValueError):
        parse_seeds("")


def test_evaluate_fit_mode_both():
    """--fit-mode both: one fit per pair, one row per threshold mode, aggregates nested per mode."""
    res = evaluate(["TSN-1"], seeds=[1], days=30, fit_mode="both")
    assert res["fit_mode"] == "both"
    assert len(res["rows"]) == 2 and {r["fit_mode"] for r in res["rows"]} == {"spec", "calibrated"}
    for mode in ("spec", "calibrated"):
        agg = res["by_tsn"]["TSN-1"][mode]
        assert agg["seeds"] == 1 and agg["false_alarms"] >= 0
        assert res["overall"][mode]["pooled_rate"] == agg["pooled_rate"]
    with pytest.raises(ValueError):
        evaluate(["TSN-1"], seeds=[1], days=30, fit_mode="nope")


def test_markdown_table_both_modes():
    a = {"seeds": 1, "false_alarms": 2, "clean_hours": 720, "months": 1.0, "pooled_rate": 2.0,
         "ci90": [0.55, 7.22], "episodes": 1, "detected_episodes": 1, "pooled_recall": 1.0,
         "delay_mean_h": 1.0, "mae_mean": 0.03, "mae_max": 0.03, "fit_mean": 0.13, "seeds_le_1": 0}
    summary = {"fit_mode": "both", "by_tsn": {"TSN-1": {"spec": a, "calibrated": dict(a, false_alarms=0,
                                                                                       pooled_rate=0.0,
                                                                                       ci90=[0.0, 4.2],
                                                                                       seeds_le_1=1)}},
               "overall": {"spec": a, "calibrated": a}}
    tbl = markdown_table(summary)
    assert "### spec threshold" in tbl and "### calibrated threshold" in tbl
    assert tbl.count("| TSN-1 |") == 2
    md = report.multi_seed_markdown(summary)
    assert "### calibrated threshold" in md and "| TSN-1 |" in md


def test_markdown_table_and_report_section(tmp_path):
    summary = {
        "generated_at": "2026-01-02T03:04:05Z", "days": 365, "seeds": [42, 43],
        "rows": [],
        "by_tsn": {"TSN-1": {"seeds": 2, "false_alarms": 24, "clean_hours": 14400, "months": 20.0,
                             "pooled_rate": 1.2, "ci90": [0.86, 1.62], "episodes": 20, "detected_episodes": 20,
                             "pooled_recall": 1.0, "delay_mean_h": 2.5, "mae_mean": 0.03, "mae_max": 0.04,
                             "fit_mean": 0.13, "seeds_le_1": 1}},
        "overall": {"seeds": 2, "false_alarms": 24, "clean_hours": 14400, "months": 20.0,
                    "pooled_rate": 1.2, "ci90": [0.86, 1.62], "episodes": 20, "detected_episodes": 20,
                    "pooled_recall": 1.0, "delay_mean_h": 2.5, "mae_mean": 0.03, "mae_max": 0.04,
                    "fit_mean": 0.13, "seeds_le_1": 1},
    }
    md = report.multi_seed_markdown(summary)
    assert "## Multi-seed evaluation" in md and "| TSN-1 |" in md and "| overall |" in md
    tbl = markdown_table(summary)
    assert "| TSN-1 | 2 | 24 | 14400 | 1.20 |" in tbl and "## Multi-seed" not in tbl

    p = tmp_path / report.MULTI_SEED_NAME
    p.write_text(json.dumps(summary), encoding="utf-8")
    sec = report.multi_seed_section(tmp_path)
    assert sec.startswith(report.MULTI_SEED_BEGIN) and sec.rstrip().endswith(report.MULTI_SEED_END)
    assert "| TSN-1 |" in sec
    assert report.multi_seed_section(tmp_path / "empty") == ""  # no JSON, no section