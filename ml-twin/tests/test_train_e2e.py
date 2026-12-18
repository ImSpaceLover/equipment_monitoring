"""Fast end-to-end training (60 days) into temporary directories, without a database."""
import joblib
import numpy as np
import pandas as pd

from mltwin import train
from mltwin.features import FEATURES


class FakeDb:
    def __init__(self):
        self.registered = []
        self.registered_kwargs = []

    def exceed_thresholds(self):
        return {1: 1, 2: 2, 3: 4, 4: 6}

    def register_model(self, *args, **kwargs):
        self.registered.append(args)
        self.registered_kwargs.append(kwargs)
        return 99


def test_train_synthetic_60_days(tmp_path, monkeypatch):
    monkeypatch.setenv("DATA_DIR", str(tmp_path / "data"))
    db = FakeDb()
    res = train.run_training("TSN-2", "synthetic", days=60, seed=11, db=db,
                             models_dir=tmp_path / "models", docs_dir=tmp_path / "docs")
    path = tmp_path / "models" / "TSN-2" / f"{res['version']}.joblib"
    assert path.is_file()
    assert res["ml_model_id"] == 99 and db.registered[0][0] == "TSN-2"
    b = joblib.load(path)
    assert b["features"] == FEATURES and b["fit"] > 0 and b["sigma"] > 0
    assert res["test"]["mae"] < 1.5
    assert res["detection"]["fan_failure_episodes"] > 0
    assert (tmp_path / "data" / "synthetic_TSN-2_11.parquet").is_file()
    rep = (tmp_path / "docs" / "ML_REPORT.md").read_text()
    assert "## TSN-2" in rep and res["version"] in rep
    assert (tmp_path / "docs" / "img" / "ml_TSN-2_forecast.png").is_file()
    assert (tmp_path / "docs" / "img" / "ml_TSN-2_residual.png").is_file()
    # predicting with the stored bundle
    h = pd.read_parquet(tmp_path / "data" / "synthetic_TSN-2_11.parquet").dropna(subset=FEATURES)
    assert abs(b["model"].predict(h[FEATURES].iloc[-5:]) - h["theta_o"].iloc[-5:]).max() < 3

    # retrain rewrites only the section of the TSN
    res2 = train.run_training("TSN-2", "synthetic", days=30, seed=12, db=None,
                              models_dir=tmp_path / "models", docs_dir=tmp_path / "docs", save_data=False)
    rep2 = (tmp_path / "docs" / "ML_REPORT.md").read_text()
    assert rep2.count("## TSN-2") == 1 and res2["version"] in rep2 and res["version"] not in rep2


def test_split_is_time_ordered():
    df = pd.DataFrame({"x": range(100)}, index=pd.date_range("2025-01-01", periods=100, freq="h"))
    a, b, c = train.time_split(df)
    assert (len(a), len(b), len(c)) == (70, 15, 15)
    assert a.index.max() < b.index.min() and b.index.max() < c.index.min()


class MeasurementsDb(FakeDb):
    def __init__(self, days):
        super().__init__()
        from mltwin.synth import simulate_minutes
        m = simulate_minutes("TSN-1", days=days, seed=21)
        self.minutes = m[["ts", "I_HV", "AMBIENT", "TAP_POS", "FANS_ON", "TOP_OIL"]]

    def passport_value(self, code, param):
        return 1924.5 if param == "RATED_CURRENT_HV" else None

    def minute_measurements(self, code, t_from, t_to):
        return self.minutes[(self.minutes.ts >= t_from) & (self.minutes.ts < t_to)]


def test_train_on_measurements(tmp_path):
    from datetime import timedelta
    from mltwin.synth import START
    db = MeasurementsDb(32)
    res = train.run_training("TSN-1", "measurements", days=30, seed=1, t_from=START,
                             t_to=START + timedelta(days=32), db=db, models_dir=tmp_path / "m",
                             docs_dir=tmp_path / "d")
    assert res["source"]["source"] == "measurements" and res["test"]["mae"] < 1.5
    assert db.registered


def test_train_on_measurements_needs_30_days(tmp_path):
    import pytest
    from datetime import timedelta
    from mltwin.synth import START
    db = MeasurementsDb(20)
    with pytest.raises(ValueError, match="30 days"):
        train.run_training("TSN-1", "measurements", t_from=START, t_to=START + timedelta(days=40), db=db,
                           models_dir=tmp_path / "m", docs_dir=tmp_path / "d")
    with pytest.raises(ValueError, match="at least 30 days"):
        train.run_training("TSN-1", "measurements", t_from=START, t_to=START + timedelta(days=10), db=db,
                           models_dir=tmp_path / "m", docs_dir=tmp_path / "d")


def test_feature_subset_ablation(tmp_path):
    """The ablation harness: fit_and_evaluate on a subset of the feature columns trains only those and
    records them; the default (None) keeps the full FEATURES list. This is how the false-alarm plan's
    candidate features were tested (docs/DECISIONS.md item 59)."""
    from mltwin import synth
    from mltwin.levels import DEFAULT_THRESHOLDS
    hourly = synth.generate("TSN-1", 45, 5)
    anomalies, _ = synth.generate_anomalies("TSN-1", 45, 5)
    src = {"source": "synthetic", "days": 45, "seed": 5}
    full = train.fit_and_evaluate("TSN-1", hourly, anomalies, dict(DEFAULT_THRESHOLDS), src)
    assert full["features"] == list(FEATURES) and full["model"].features == list(FEATURES)
    subset = [f for f in FEATURES if not f.startswith("doy_")]
    assert len(subset) < len(FEATURES)
    res = train.fit_and_evaluate("TSN-1", hourly, anomalies, dict(DEFAULT_THRESHOLDS), src, features=subset)
    assert res["features"] == subset and res["model"].features == subset
    assert res["detection"]["fan_failure_episodes"] > 0
    # a saved bundle of the subset model carries exactly those features
    version, path = train.save_bundle(res, tmp_path / "models")
    assert joblib.load(path)["features"] == subset


def test_correction_clipping_covers_any_feature_column():
    """The learned correction is clipped to its training range (DECISIONS 59); this is over the whole design
    matrix, so it holds for every feature column a model is fitted with, including future additions."""
    import numpy as np
    import pytest
    from sklearn.linear_model import Ridge
    from mltwin.predict import HybridTopOilModel
    rng = np.random.default_rng(7)
    n = 120
    cols = ["K_mean", "theta_a", "theta_o_phys", "K_mean_lag3"]
    X = pd.DataFrame(rng.uniform(0.0, 1.0, size=(n, len(cols))), columns=cols,
                     index=pd.date_range("2025-01-01", periods=n, freq="h"))
    X["theta_o"] = 50.0 + X["theta_o_phys"] + 0.5 * X["K_mean"]
    m = HybridTopOilModel(Ridge(alpha=1.0), cols)
    m.fit(X, X["theta_o"])
    row = X.iloc[[3]]
    from mltwin.features import PHYS_FEATURE
    for col in cols:
        if col == PHYS_FEATURE:
            continue  # theta_o_phys is the physics prior, added unclipped; the correction inputs clip
        extreme = row.copy()
        extreme[col] = 1e6                      # far outside the training range
        at_hi = row.copy()
        at_hi[col] = m.hi[col]                  # the clipping limit
        assert m.predict(extreme)[0] == pytest.approx(m.predict(at_hi)[0])


def test_calibrated_fit_gaussian_tail():
    """Plan step 3.6: on synthetic Gaussian |E| (n = 1300, sigma = 1) the calibrated threshold is never
    below the spec formula, and its empirical exceedance rate on a fresh 1e6 sample is within a factor
    of 2 of the target probability target/720 per hour."""
    from mltwin import config
    rng = np.random.default_rng(42)
    a = np.abs(rng.normal(0.0, 1.0, size=1300))
    fit_spec = float(a.mean() + 4 * a.std())
    cal = train.calibrated_fit(a, config.TARGET_FA_PER_MONTH, fit_spec)
    assert cal["fit"] >= fit_spec
    assert cal["method"] in ("gpd", "quantile_fallback")
    big = np.abs(np.random.default_rng(7).normal(0.0, 1.0, size=1_000_000))
    rate = float((big > cal["fit"]).mean())
    p = config.TARGET_FA_PER_MONTH / 720.0
    assert 0.5 * p <= rate <= 2.0 * p


def test_calibrated_fit_heavy_tail_stays_sane():
    """Plan step 3.6: heavy-tailed input (Pareto, shape 3) — either the GPD shape stays below 0.5 or the
    quantile fallback is used; the result is finite and never below the spec FIT."""
    rng = np.random.default_rng(3)
    a = rng.pareto(3.0, size=1300) + 1.0
    fit_spec = float(a.mean() + 4 * a.std())
    cal = train.calibrated_fit(a, 0.5, fit_spec)
    assert np.isfinite(cal["fit"]) and cal["fit"] >= fit_spec
    assert cal["method"] == "quantile_fallback" or (cal["xi"] is not None and cal["xi"] < 0.5)


def test_fit_modes_both_computed(tmp_path):
    """Plan step 3: every model carries both threshold modes; the effective mode is the config default
    ("spec") unless asked otherwise; a calibrated bundle stores fit_mode, fit_spec and the calibration."""
    from mltwin import synth
    from mltwin.levels import DEFAULT_THRESHOLDS
    hourly = synth.generate("TSN-1", 45, 5)
    anomalies, _ = synth.generate_anomalies("TSN-1", 45, 5)
    src = {"source": "synthetic", "days": 45, "seed": 5}
    res = train.fit_and_evaluate("TSN-1", hourly, anomalies, dict(DEFAULT_THRESHOLDS), src)
    assert res["fit_mode"] == "spec" and res["fit"] == res["fit_spec"]
    assert set(res["detection_by_mode"]) == {"spec", "calibrated"}
    assert res["detection_by_mode"]["spec"]["fan_failure_episodes"] > 0
    cal = res["fit_calibration"]
    assert cal["fit"] >= res["fit_spec"] and cal["method"] in ("gpd", "quantile_fallback")
    res_cal = train.fit_and_evaluate("TSN-1", hourly, anomalies, dict(DEFAULT_THRESHOLDS), src,
                                     fit_mode="calibrated")
    assert res_cal["fit_mode"] == "calibrated"
    assert res_cal["fit"] == res_cal["fit_calibration"]["fit"] >= res_cal["fit_spec"]
    assert res_cal["detection"]["fan_failure_episodes"] == res["detection"]["fan_failure_episodes"] > 0
    version, path = train.save_bundle(res_cal, tmp_path / "models")
    b = joblib.load(path)
    assert b["fit_mode"] == "calibrated" and b["fit"] == res_cal["fit"]
    assert b["fit_spec"] == res_cal["fit_spec"] and b["fit_calibration"]["method"] == cal["method"]
    assert b["metrics"]["fit_mode"] == "calibrated" and b["metrics"]["detection_by_mode"]
    # an invalid mode is rejected instead of silently falling back
    import pytest
    with pytest.raises(ValueError, match="unknown fit mode"):
        train.fit_and_evaluate("TSN-1", hourly, anomalies, dict(DEFAULT_THRESHOLDS), src, fit_mode="nope")
