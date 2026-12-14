import json
from datetime import timedelta

import pytest

from emulator.model import DEFAULT_SCENARIO_DIR, Emulator, Settings, TsnModel, iso
from emulator.scenarios import UnknownScenario, UnknownTsn, load_scenarios
from emulator.thermal import I_RATED

EXPECTED = {"overload", "fan_failure", "sensor_freeze", "spike", "comm_loss", "short_circuit"}


def test_load_all_scenarios():
    defs = load_scenarios(DEFAULT_SCENARIO_DIR)
    assert set(defs) == EXPECTED
    assert defs["overload"].duration_h == 3
    assert defs["overload"].parameters["load_factor"] == 1.3
    assert defs["spike"].one_shot and defs["short_circuit"].one_shot
    for d in defs.values():
        assert d.description


def test_substeps_at_most_one_minute(emu):
    m: TsnModel = emu.tsns["TSN-1"]
    calls = []
    orig = m.sim.step

    def spy(t, dt=1.0):
        calls.append(dt)
        return orig(t, dt)

    m.sim.step = spy
    emu.tick(1001.0)  # 60 model seconds
    emu.tick(1003.5)  # 150 model seconds
    assert calls[0] == pytest.approx(1.0)
    assert len(calls) == 4 and all(dt <= 1.0 + 1e-9 for dt in calls)
    assert sum(calls) == pytest.approx(3.5)


def test_tsn_use_different_seeds(emu):
    p = emu.tick(1001.0)
    assert p["TSN-1"].values != p["TSN-2"].values


def test_start_stop_and_unknown(emu):
    t = emu.model_now(1000.0)
    assert emu.scenarios.start("overload", "TSN-1", t, 1000.0) == ["TSN-1"]
    assert emu.scenarios.active_names("TSN-1") == ["overload"]
    assert emu.scenarios.active_names("TSN-2") == []
    assert emu.scenarios.stop("overload", "TSN-1") == ["TSN-1"]
    assert emu.scenarios.active_names("TSN-1") == []
    with pytest.raises(UnknownScenario):
        emu.scenarios.start("nope", "TSN-1", t, 1000.0)
    with pytest.raises(UnknownTsn):
        emu.scenarios.start("overload", "TSN-9", t, 1000.0)
    assert emu.scenarios.start("fan_failure", None, t, 1000.0) == ["TSN-1", "TSN-2"]


def test_overload_sets_load_and_auto_expires(emu):
    emu.scenarios.start("overload", "TSN-1", emu.model_now(1000.0), 1000.0)
    p = emu.tick(1001.0)
    assert emu.tsns["TSN-1"].last_true["K"] == pytest.approx(1.3)
    assert p["TSN-1"].values["I_HV"] == pytest.approx(1.3 * I_RATED, abs=0.01)
    # 3 model hours = 180 wall seconds at TIME_SCALE 60
    emu.tick(1179.0)
    assert "overload" in emu.scenarios.active_names("TSN-1")
    desc = {d["name"]: d for d in emu.scenarios.describe(emu.model_now(1179.0), 1179.0)}
    assert desc["overload"]["tsn"]["TSN-1"]["remainingModelS"] == pytest.approx(60.0)
    emu.tick(1180.0)
    assert emu.scenarios.active_names("TSN-1") == []
    assert emu.tsns["TSN-1"].sim.load_override is None


def test_fan_failure_reports_fans_on(emu):
    emu.scenarios.start("fan_failure", "TSN-2", emu.model_now(1000.0), 1000.0)
    p = emu.tick(1001.0)
    assert p["TSN-2"].values["FansOn"] is True
    assert emu.tsns["TSN-2"].sim.fan_failure


def test_spike_applied_once(emu):
    before = emu.tick(1001.0)["TSN-1"].values["TopOil"]
    emu.scenarios.start("spike", "TSN-1", emu.model_now(1001.0), 1001.0)
    spiked = emu.tick(1002.0)["TSN-1"].values["TopOil"]
    after = emu.tick(1003.0)["TSN-1"].values["TopOil"]
    assert spiked - before > 35
    assert abs(after - before) < 5
    assert emu.scenarios.active_names("TSN-1") == []


def test_freeze_keeps_value_and_timestamps_advance(emu):
    v0 = emu.tick(1001.0)["TSN-1"].values["TopOil"]
    emu.scenarios.start("sensor_freeze", "TSN-1", emu.model_now(1001.0), 1001.0)
    pubs = [emu.tick(1002.0 + i)["TSN-1"] for i in range(30)]
    assert all(p.values["TopOil"] == v0 for p in pubs)
    assert pubs[-1].model_ts - pubs[0].model_ts == timedelta(minutes=29)
    # other variables keep changing
    assert len({p.values["I_HV"] for p in pubs}) > 1
    emu.scenarios.stop("sensor_freeze", "TSN-1")
    vals = [emu.tick(1040.0 + i)["TSN-1"].values["TopOil"] for i in range(5)]
    assert any(v != v0 for v in vals)


def test_freeze_auto_expires_after_2_model_hours(emu):
    emu.scenarios.start("sensor_freeze", "TSN-1", emu.model_now(1000.0), 1000.0)
    emu.tick(1119.0)
    assert emu.scenarios.active_names("TSN-1") == ["sensor_freeze"]
    emu.tick(1120.0)
    assert emu.scenarios.active_names("TSN-1") == []


def test_comm_loss_stops_publication_of_selected_tsn(emu):
    emu.scenarios.start("comm_loss", "TSN-1", emu.model_now(1000.0), 1000.0)
    p = emu.tick(1001.0)
    assert p["TSN-1"] is None and p["TSN-2"] is not None
    # wall-time limit 120 s
    assert emu.tick(1119.0)["TSN-1"] is None
    assert emu.tick(1120.0)["TSN-1"] is not None


def test_short_circuit_event(emu):
    emu.scenarios.start("short_circuit", "TSN-2", emu.model_now(1000.0), 1000.0)
    p = emu.tick(1001.0)
    assert p["TSN-1"].event is None
    ev = json.loads(p["TSN-2"].event)
    assert ev == {"type": "SHORT_CIRCUIT", "ts": iso(p["TSN-2"].model_ts),
                  "current": round(10 * I_RATED, 1), "durationS": 0.3}
    assert ev["current"] == 19245.0
    assert emu.tick(1002.0)["TSN-2"].event is None


def test_physics_overload_raises_hot_spot():
    e = Emulator(Settings.from_env({"DEMO_MODE": "true"}), start_wall=0.0)
    e.tick(0.0)
    e.scenarios.start("overload", "TSN-1", e.model_now(0.0), 0.0)
    for w in range(1, 150):
        e.tick(float(w))
    assert e.tsns["TSN-1"].last_true["ThetaH"] > 110
