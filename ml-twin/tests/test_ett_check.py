"""Step 4 (plan): the ETT real-data check. A tiny generated CSV in the ETT format exercises the loader, the
input mapping, the fit/evaluate run and the injected-fault detection. No network, no committed dataset."""
import numpy as np
import pandas as pd
import pytest

from mltwin import ett_check


def _write_ett_csv(path, days=30, seed=7, noise=0.1):
    """A small ETT-format CSV: daily-sinusoidal load (HUFL) and an oil temperature that follows it closely,
    so the hybrid model's residual is nearly pure noise and the injected +5 degC signature stands out."""
    rng = np.random.default_rng(seed)
    idx = pd.date_range("2026-01-01", periods=days * 24, freq="h", tz="UTC")
    t = np.arange(len(idx), dtype=float)
    daily = np.sin(2 * np.pi * t / 24.0)
    hufl = 50.0 + 15.0 * daily + rng.normal(0.0, 1.0, len(idx))
    ot = 45.0 + 3.0 * np.sin(2 * np.pi * t / 24.0 + 0.7) + 0.02 * t + rng.normal(0.0, noise, len(idx))
    df = pd.DataFrame({
        "date": idx.strftime("%Y-%m-%d %H:%M:%S"),
        "HUFL": hufl, "HULL": hufl * 0.6, "MUFL": hufl * 0.3, "MULL": hufl * 0.2,
        "LUFL": hufl * 0.1, "LULL": hufl * 0.05, "OT": ot,
    })
    df.to_csv(path, index=False)
    return path


def test_load_ett_csv(tmp_path):
    p = _write_ett_csv(tmp_path / "ETTh1.csv", days=10)
    df = ett_check.load_ett_csv(p)
    assert list(df.columns) == ["HUFL", "OT"]
    assert isinstance(df.index, pd.DatetimeIndex) and str(df.index.tz) == "UTC"
    assert len(df) == 10 * 24
    assert df["HUFL"].notna().all() and df["OT"].notna().all()


def test_load_ett_csv_missing_column(tmp_path):
    p = tmp_path / "bad.csv"
    pd.DataFrame({"date": ["2026-01-01 00:00:00"], "OT": [40.0]}).to_csv(p, index=False)
    with pytest.raises(ValueError, match="missing columns"):
        ett_check.load_ett_csv(p)


def test_ett_to_minutes_mapping(tmp_path):
    p = _write_ett_csv(tmp_path / "ETTh1.csv", days=5)
    minutes = ett_check.ett_to_minutes(ett_check.load_ett_csv(p), "const")
    # one row per minute from the first to the last hourly timestamp (inclusive), inputs forward-filled
    hours = 5 * 24
    assert len(minutes) == (hours - 1) * 60 + 1
    assert minutes["FANS_ON"].eq(1.0).all() and minutes["TAP_POS"].eq(0.0).all()
    assert np.allclose(minutes["theta_a"], ett_check.THETA_A_CONST)
    assert minutes["K"].between(0.0, ett_check.K_CLIP).all()
    assert minutes["TOP_OIL"].notna().all()
    seasonal = ett_check.ett_to_minutes(ett_check.load_ett_csv(p), "seasonal")
    assert seasonal["theta_a"].min() >= ett_check.SEASONAL_MEAN - ett_check.SEASONAL_AMPLITUDE - 1e-9
    assert not np.allclose(seasonal["theta_a"], ett_check.THETA_A_CONST)


def test_inject_windows_non_overlapping():
    starts = ett_check._inject_windows(500, 8, ett_check.INJECT_DURATION_H, seed=1)
    assert len(starts) == 8 and starts == sorted(starts)
    for a, b in zip(starts, starts[1:]):
        assert b >= a + ett_check.INJECT_DURATION_H


def test_run_one_returns_finite_metrics(tmp_path):
    p = _write_ett_csv(tmp_path / "ETTh1.csv", days=30)
    rows = ett_check.run_one(ett_check.load_ett_csv(p), "const", ("spec", "calibrated"), inject_n=0)
    assert {r["fit_mode"] for r in rows} == {"spec", "calibrated"}
    for r in rows:
        assert np.isfinite(r["mae"]) and np.isfinite(r["fit"]) and np.isfinite(r["fit_spec"])
        assert r["fit"] >= r["fit_spec"]                      # calibrated never below spec
        assert r["alarm_runs_per_month_upper"] is not None and r["alarm_runs_per_month_upper"] >= 0
        assert r["test_hours"] > 0 and r["inject"] is None


def test_inject_finds_faults(tmp_path):
    p = _write_ett_csv(tmp_path / "ETTh1.csv", days=30, noise=0.1)
    rows = ett_check.run_one(ett_check.load_ett_csv(p), "const", ("spec",), inject_n=5, inject_seed=3)
    inj = rows[0]["inject"]
    assert inj is not None and inj["episodes"] == 5
    assert inj["detected"] >= 1                                # the +5 degC signature raises the level
    assert inj["recall"] is not None and 0.0 < inj["recall"] <= 1.0
    if inj["detected"]:
        assert inj["delay_mean_h"] is not None and inj["delay_mean_h"] >= 1.0


def test_run_check_writes_json(tmp_path):
    p1 = _write_ett_csv(tmp_path / "ETTh1.csv", days=21)
    p2 = _write_ett_csv(tmp_path / "ETTh2.csv", days=21, seed=9)
    out = tmp_path / "out" / "ml_ett_check.json"
    summary = ett_check.run_check([p1, p2], fit_mode="both", inject_n=3, inject_seed=5,
                                  out_path=out, limit_hours=21 * 24)
    assert out.is_file()
    assert set(summary["files"]) == {"ETTh1", "ETTh2"}
    for f in summary["files"].values():
        modes = {(r["theta_a"], r["fit_mode"]) for r in f["results"]}
        assert modes == {("const", "spec"), ("const", "calibrated"),
                         ("seasonal", "spec"), ("seasonal", "calibrated")}
        for r in f["results"]:
            assert np.isfinite(r["mae"]) and np.isfinite(r["fit"])
            assert r["inject"]["episodes"] == 3