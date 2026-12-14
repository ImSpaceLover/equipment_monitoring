import numpy as np
import pandas as pd

from mltwin import synth
from mltwin.features import FEATURES


def test_synth_deterministic_with_seed():
    a = synth.simulate_minutes("TSN-1", days=2, seed=42)
    b = synth.simulate_minutes("TSN-1", days=2, seed=42)
    pd.testing.assert_frame_equal(a, b)
    c = synth.simulate_minutes("TSN-1", days=2, seed=43)
    d = synth.simulate_minutes("TSN-2", days=2, seed=42)
    assert not np.allclose(a.TOP_OIL, c.TOP_OIL)
    assert not np.allclose(a.TOP_OIL, d.TOP_OIL)
    assert len(a) == 2 * 1440 and a[["K", "AMBIENT", "TOP_OIL"]].notna().all().all()


def test_hourly_dataset_columns_and_noise():
    h = synth.generate("TSN-1", days=3, seed=1)
    assert list(h.columns[:len(FEATURES)]) == FEATURES
    # first 3 hours: no lags; first 4 hours: thermal state warming up
    assert len(h) == 72 and h[FEATURES].iloc[4:].notna().all().all()
    assert h["theta_o_phys"].iloc[:4].isna().all()
    assert h["theta_o"].between(-40, 120).all()
    m = synth.simulate_minutes("TSN-1", days=3, seed=1)
    noise = (m.TOP_OIL - m.TOP_OIL_TRUE).std()
    assert 0.25 < noise < 0.35


def test_anomaly_set_labels():
    h, eps = synth.generate_anomalies("TSN-1", days=40, seed=5)
    assert eps, "episodes expected"
    for e in eps:
        assert (e.kind == "fan_failure" and 6 <= e.hours <= 48) or (e.kind == "overload" and e.hours == 3)
        rows = h[h.episode_id == e.episode_id]
        assert len(rows) == e.hours
        assert (rows.anomaly == (1 if e.kind == "fan_failure" else 0)).all()
    assert (h[h.episode_id == 0].anomaly == 0).all()
