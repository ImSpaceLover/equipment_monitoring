"""ENG-02 / T13: ml.residual carries the producer's own evidence of the level (exceedCount, windowSize,
windowContinuous); the level itself is unchanged and older messages without the fields still parse."""
import json
from datetime import timedelta

import numpy as np
import pandas as pd

from mltwin.consumer import HourlyProcessor
from mltwin.features import FEATURES
from mltwin.levels import compute_level, window_continuous
from mltwin.schemas import MlResidual, TelemetryValid
from mltwin.synth import simulate_minutes

RATED = 1924.5
PREDICTED = 50.0
FIT = 1.0
WARMUP_H = 4          # hours 0-3 warm up the thermal state, the first residual is for hour 4


class ConstantModel:
    def predict(self, X):
        return np.full(len(X), PREDICTED)


class Registry:
    def get(self, tsn):
        return {"model": ConstantModel(), "fit": FIT, "version": "vtest", "features": FEATURES}


def _stream(errors: dict[int, float | None], hours: int) -> list[MlResidual]:
    """Streams `hours` model hours; in hour h the measured oil is PREDICTED + errors[h] (constant over the hour),
    so E of that hour is exactly errors[h]; errors[h] None = no valid TOP_OIL in the hour (no residual)."""
    minutes = simulate_minutes("TSN-1", days=1, seed=5).iloc[:hours * 60]
    results: list[MlResidual] = []
    proc = HourlyProcessor(Registry(), rated_current=lambda t: RATED, publish=results.append)
    start = minutes.ts.iloc[0]
    for r in minutes.itertuples(index=False):
        ts = r.ts.to_pydatetime()
        h = int((r.ts - start) / pd.Timedelta(hours=1))
        for code, value in (("I_HV", r.K * RATED), ("AMBIENT", r.AMBIENT), ("TAP_POS", r.TAP_POS),
                            ("FANS_ON", r.FANS_ON)):
            proc.on_message(TelemetryValid(ts=ts, equipmentId="TSN-1", parameterCode=code, value=value))
        e = errors.get(h, 0.1)
        if e is None:
            proc.on_message(TelemetryValid(ts=ts, equipmentId="TSN-1", parameterCode="TOP_OIL", value=None,
                                           validity="invalid", reasonCode="RANGE"))
        else:
            proc.on_message(TelemetryValid(ts=ts, equipmentId="TSN-1", parameterCode="TOP_OIL",
                                           value=PREDICTED + e))
    # one minute of the next hour finalises the last hour
    last = minutes.ts.iloc[-1].to_pydatetime() + timedelta(minutes=1)
    proc.on_message(TelemetryValid(ts=last, equipmentId="TSN-1", parameterCode="AMBIENT", value=1.0))
    return results


def _errors(values: list[float | None]) -> dict[int, float | None]:
    return {WARMUP_H + i: v for i, v in enumerate(values)}


def test_count_and_full_continuous_window():
    pattern = [1.5, 0.2, 1.5, 1.5, 1.5, 0.2]
    res = _stream(_errors(pattern), WARMUP_H + len(pattern))
    assert len(res) == 6
    last = res[-1]
    assert last.exceedCount == 4
    assert last.windowSize == 6
    assert last.windowContinuous is True
    assert last.level == 3                      # 4 of 6 -> level 3 (seed thresholds)
    assert [r.exceedCount for r in res] == [1, 1, 2, 3, 4, 4]
    assert [r.windowSize for r in res] == [1, 2, 3, 4, 5, 6]


def test_partial_five_observation_window_is_not_continuous():
    pattern = [1.5, 1.5, 0.2, 1.5, 1.5]
    res = _stream(_errors(pattern), WARMUP_H + len(pattern))
    last = res[-1]
    assert last.windowSize == 5
    assert last.exceedCount == 4
    assert last.windowContinuous is False       # "4 of 5 observations", never "4 h of 6"


def test_single_extreme_error_gives_level_4_with_one_exceedance():
    pattern = [0.2, 0.2, 0.2, 0.2, 0.2, 2.5]
    res = _stream(_errors(pattern), WARMUP_H + len(pattern))
    last = res[-1]
    assert last.level == 4
    assert last.exceedCount == 1                # the level does not identify the number of exceedances
    assert last.windowSize == 6 and last.windowContinuous is True


def test_window_over_a_gap_is_not_continuous():
    # hour 6 has no valid TOP_OIL: no residual; the 6 observations then span 7 model hours
    pattern = [1.5, 1.5, None, 1.5, 0.2, 0.2, 0.2]
    res = _stream(_errors(pattern), WARMUP_H + len(pattern))
    assert len(res) == 6
    last = res[-1]
    assert last.windowSize == 6
    assert last.windowContinuous is False
    assert last.exceedCount == 3


def test_level_output_unchanged():
    pattern = [1.5, 0.2, 2.5, 0.2, 1.5, 1.5, 1.5, 0.2, 0.2, 1.2]
    res = _stream(_errors(pattern), WARMUP_H + len(pattern))
    hist: list[float] = []
    for r, e in zip(res, pattern):
        hist.append(abs(e))
        level, count = compute_level(hist[-6:], FIT)
        assert r.level == level
        assert r.exceedCount == count
        assert r.E == round(e, 3)


def test_window_continuous_helper():
    t0 = pd.Timestamp("2026-07-10T00:00:00Z").to_pydatetime()
    hours = [t0 + timedelta(hours=i) for i in range(6)]
    assert window_continuous(hours)
    assert not window_continuous(hours[:5])
    assert not window_continuous(hours[:5] + [t0 + timedelta(hours=6)])


def test_old_message_without_evidence_still_parses_and_new_fields_serialise():
    old = {"ts": "2026-07-10T08:00:00Z", "equipmentId": "TSN-1", "modelVersion": "v7", "predicted": 69.98,
           "measured": 71.4, "E": 1.42, "fit": 0.79, "level": 3}
    m = MlResidual.model_validate(old)
    assert m.exceedCount is None and m.windowSize is None and m.windowContinuous is None
    new = MlResidual(**old, exceedCount=4, windowSize=6, windowContinuous=True)
    out = json.loads(new.model_dump_json())
    assert out["exceedCount"] == 4 and out["windowSize"] == 6 and out["windowContinuous"] is True
    assert out["E"] == 1.42
