"""Spec 11: the ML features are identical in training and in streaming."""
import numpy as np
import pandas as pd

from mltwin.consumer import HourlyProcessor
from mltwin.features import FEATURES, build_features, complete_mask
from mltwin.schemas import TelemetryValid
from mltwin.synth import simulate_minutes

RATED = 1924.5


class CaptureModel:
    def __init__(self):
        self.rows = []

    def predict(self, X):
        self.rows.append(X.copy())
        return np.full(len(X), 50.0)


class Registry:
    def __init__(self, model):
        self.bundle = {"model": model, "fit": 1.0, "version": "vtest", "features": FEATURES}

    def get(self, tsn):
        return self.bundle


def _messages(minutes: pd.DataFrame, invalid_top_oil: set):
    for r in minutes.itertuples(index=False):
        ts = r.ts.to_pydatetime()
        yield TelemetryValid(ts=ts, equipmentId="TSN-1", parameterCode="I_HV", value=r.K * RATED, validity="valid")
        yield TelemetryValid(ts=ts, equipmentId="TSN-1", parameterCode="AMBIENT", value=r.AMBIENT, validity="valid")
        yield TelemetryValid(ts=ts, equipmentId="TSN-1", parameterCode="TAP_POS", value=r.TAP_POS, validity="valid")
        yield TelemetryValid(ts=ts, equipmentId="TSN-1", parameterCode="FANS_ON", value=r.FANS_ON, validity="valid")
        if ts in invalid_top_oil:
            yield TelemetryValid(ts=ts, equipmentId="TSN-1", parameterCode="TOP_OIL", value=None,
                                 validity="invalid", reasonCode="RANGE")
        else:
            yield TelemetryValid(ts=ts, equipmentId="TSN-1", parameterCode="TOP_OIL", value=r.TOP_OIL,
                                 validity="valid")


def test_features_identical_training_and_streaming():
    minutes = simulate_minutes("TSN-1", days=1, seed=7)
    minutes = minutes[minutes.ts < minutes.ts.iloc[0] + pd.Timedelta(hours=10)].reset_index(drop=True)
    invalid = set(minutes.ts.iloc[[100, 101, 400, 401, 402]].dt.to_pydatetime())

    # training path: K directly, invalid TOP_OIL minutes are missing (NaN)
    train_min = minutes[["ts", "K", "AMBIENT", "TAP_POS", "FANS_ON", "TOP_OIL"]].copy()
    train_min.loc[train_min.ts.isin(invalid), "TOP_OIL"] = np.nan
    train_h = build_features(train_min)
    train_h = train_h[complete_mask(train_h)]

    # streaming path: I_HV messages, K = I_HV / RATED_CURRENT_HV
    model = CaptureModel()
    results = []
    proc = HourlyProcessor(Registry(model), rated_current=lambda tsn: RATED, publish=results.append)
    for m in _messages(minutes, invalid):
        proc.on_message(m)
    # one more minute of the next hour finalises the last full hour
    proc.on_message(TelemetryValid(ts=minutes.ts.iloc[-1] + pd.Timedelta(minutes=1), equipmentId="TSN-1",
                                   parameterCode="AMBIENT", value=1.0, validity="valid"))
    stream_h = pd.concat(model.rows)
    assert len(stream_h) == len(train_h) == 6  # 10 hours - 4 hours of thermal-state warm-up
    assert list(stream_h.index) == list(train_h.index)
    np.testing.assert_allclose(stream_h[FEATURES].to_numpy(), train_h[FEATURES].to_numpy(), rtol=1e-12, atol=1e-12)
    measured = [r.measured for r in results]
    np.testing.assert_allclose(measured, train_h["theta_o"].round(3).to_numpy(), atol=1e-9)
    assert [r.ts for r in results] == [t.strftime("%Y-%m-%dT%H:%M:%SZ") for t in train_h.index]


def test_hour_without_valid_top_oil_gives_no_residual():
    minutes = simulate_minutes("TSN-1", days=1, seed=3).iloc[:7 * 60]
    hour5 = set(minutes.ts.iloc[5 * 60:6 * 60].dt.to_pydatetime())
    results = []
    proc = HourlyProcessor(Registry(CaptureModel()), rated_current=lambda t: RATED, publish=results.append)
    for m in _messages(minutes, hour5):
        proc.on_message(m)
    # hours 0-3 warm-up, hour 4 published, hour 5 (no valid TOP_OIL) skipped, hour 6 still open
    assert [r.ts[11:13] for r in results] == ["04"]
