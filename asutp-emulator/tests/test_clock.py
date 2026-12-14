from datetime import datetime, timedelta, timezone

from emulator.model import DEMO_MODEL_START, ModelClock, Settings, iso, parse_iso


def test_demo_defaults():
    s = Settings.from_env({"DEMO_MODE": "true", "TIME_SCALE": "", "MODEL_START": ""})
    assert s.time_scale == 60
    assert s.model_start == datetime(2026, 7, 10, 6, 0, tzinfo=timezone.utc) == DEMO_MODEL_START


def test_non_demo_defaults():
    now = datetime(2026, 12, 14, 10, 20, 30, 123456, tzinfo=timezone.utc)
    s = Settings.from_env({"DEMO_MODE": "false"}, now=now)
    assert s.time_scale == 1
    assert s.model_start == now.replace(microsecond=0)


def test_env_overrides():
    s = Settings.from_env({"DEMO_MODE": "true", "TIME_SCALE": "10", "MODEL_START": "2026-01-15T00:00:00Z"})
    assert s.time_scale == 10
    assert s.model_start == datetime(2026, 1, 15, tzinfo=timezone.utc)


def test_clock_math():
    c = ModelClock(DEMO_MODEL_START, 60, start_wall=500.0)
    assert c.model_at(500.0) == DEMO_MODEL_START
    assert c.model_at(501.0) == DEMO_MODEL_START + timedelta(minutes=1)
    assert c.model_at(560.0) == DEMO_MODEL_START + timedelta(hours=1)
    assert c.model_at(500.0 + 24 * 60) == DEMO_MODEL_START + timedelta(days=1)


def test_iso_roundtrip():
    assert iso(DEMO_MODEL_START) == "2026-07-10T06:00:00Z"
    assert parse_iso("2026-07-10T06:00:00Z") == DEMO_MODEL_START
