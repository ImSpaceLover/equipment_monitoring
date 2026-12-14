"""Thermal state of the oil (features.PhysState / phys_top_oil): follows the plant through an overload,
is carried across hours in streaming and restarts its warm-up after a long gap."""
from datetime import datetime, timedelta, timezone

import numpy as np
import pandas as pd

from mltwin.consumer import HourlyProcessor
from mltwin.features import PHYS_FEATURE, PHYS_WARMUP_MIN, PhysState, build_features, phys_top_oil
from mltwin.schemas import TelemetryValid
from mltwin.thermal import I_RATED, PlantSimulator

T0 = datetime(2026, 7, 10, 6, 0, tzinfo=timezone.utc)


def _plant(hours: int, overload: tuple[int, int] | None = None, seed: int = 1) -> pd.DataFrame:
    sim = PlantSimulator(np.random.default_rng(seed))
    rows = []
    for i in range(hours * 60):
        t = T0 + timedelta(minutes=i)
        sim.load_override = 1.3 if overload and overload[0] <= i < overload[1] else None
        r = sim.step(t)
        rows.append({"ts": t, "K": r["K"], "AMBIENT": r["Ambient"], "TAP_POS": r["TapPos"],
                     "FANS_ON": float(r["FansOn"]), "TOP_OIL": r["TopOil"], "TRUE": r["TopOilTrue"]})
    return pd.DataFrame(rows)


def test_state_follows_the_plant_through_an_overload():
    # 46 min overload as in the acceptance run (07:15-08:01), fans switch on during it
    m = _plant(12, overload=(75, 121))
    theta, warm = phys_top_oil(m.ts.to_numpy(), m.K.to_numpy(), m.AMBIENT.to_numpy(), m.FANS_ON.to_numpy(),
                               PhysState())
    assert m.FANS_ON.diff().abs().sum() > 0
    np.testing.assert_allclose(theta, m.TRUE.to_numpy(), atol=1e-9)
    assert not warm[:PHYS_WARMUP_MIN].any() and warm[PHYS_WARMUP_MIN:].all()


class _Capture:
    def __init__(self):
        self.rows = []

    def predict(self, X):
        self.rows.append(X.copy())
        return X[PHYS_FEATURE].to_numpy()


class _Registry:
    def __init__(self, model):
        from mltwin.features import FEATURES
        self.bundle = {"model": model, "fit": 0.5, "version": "vtest", "features": FEATURES}

    def get(self, tsn):
        return self.bundle


def _stream(m: pd.DataFrame, proc: HourlyProcessor) -> None:
    for r in m.itertuples(index=False):
        for code, v in (("I_HV", r.K * I_RATED), ("AMBIENT", r.AMBIENT), ("TAP_POS", r.TAP_POS),
                        ("FANS_ON", r.FANS_ON), ("TOP_OIL", r.TOP_OIL)):
            proc.on_message(TelemetryValid(ts=r.ts, equipmentId="TSN-1", parameterCode=code, value=v))


def test_streaming_carries_the_state_like_training():
    m = _plant(10, overload=(75, 255))
    model = _Capture()
    proc = HourlyProcessor(_Registry(model), rated_current=lambda t: I_RATED)
    _stream(m, proc)
    stream = pd.concat(model.rows)[PHYS_FEATURE]
    train = build_features(m.drop(columns=["TRUE"]))[PHYS_FEATURE].dropna()
    assert list(stream.index) == list(train.index)[:len(stream)] and len(stream) >= 5
    np.testing.assert_allclose(stream.to_numpy(), train.to_numpy()[:len(stream)], rtol=0, atol=1e-9)


def test_long_gap_restarts_the_warm_up():
    m = _plant(12)
    gap = m[(m.ts < T0 + timedelta(hours=5)) | (m.ts >= T0 + timedelta(hours=9))]
    _, warm = phys_top_oil(gap.ts.to_numpy(), gap.K.to_numpy(), gap.AMBIENT.to_numpy(), gap.FANS_ON.to_numpy(),
                           PhysState())
    after = (gap.ts >= T0 + timedelta(hours=9)).to_numpy()
    assert warm[~after][-1]                      # warm before the gap
    assert not warm[after][:PHYS_WARMUP_MIN].any()  # 4 h gap > 3 h: warm-up again


def test_start_mid_transient_takes_the_measured_oil_temperature():
    # monitoring starts 1 h after the plant (as in the live stack): the oil is not in steady state then
    m = _plant(8).iloc[60:].reset_index(drop=True)
    args = (m.ts.to_numpy(), m.K.to_numpy(), m.AMBIENT.to_numpy(), m.FANS_ON.to_numpy())
    measured, _ = phys_top_oil(*args, PhysState(), top_oil=m.TRUE.to_numpy())
    guessed, _ = phys_top_oil(*args, PhysState())
    np.testing.assert_allclose(measured, m.TRUE.to_numpy(), atol=1e-9)
    assert abs(guessed[0] - m.TRUE.iloc[0]) > 1.0  # a steady-state guess would be degrees off


def test_start_without_valid_measurement_falls_back_to_steady_state():
    m = _plant(2)
    top = m.TRUE.to_numpy().copy()
    top[0] = np.nan
    theta, _ = phys_top_oil(m.ts.to_numpy(), m.K.to_numpy(), m.AMBIENT.to_numpy(), m.FANS_ON.to_numpy(),
                            PhysState(), top_oil=top)
    np.testing.assert_allclose(theta, m.TRUE.to_numpy(), atol=1e-9)  # the plant itself starts in steady state
