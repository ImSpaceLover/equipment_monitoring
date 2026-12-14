"""Model clock, configuration and the per-TSN plant model behind the OPC UA server.

Everything here is independent of OPC UA and FastAPI so it can be unit-tested with an injected
wall clock.
"""
from __future__ import annotations

import math
import os
import time
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Mapping

import numpy as np

from .scenarios import ScenarioManager, load_scenarios
from .thermal import PlantSimulator

TSN_IDS = ("TSN-1", "TSN-2")
TSN_SEEDS = {"TSN-1": 101, "TSN-2": 202}

# Variables written every wall second (Event is written only when an event occurs).
PERIODIC_VARS = ("I_HV", "U_LV", "TapPos", "TopOil", "Ambient", "FansOn")
ALL_VARS = PERIODIC_VARS + ("Event",)

DEMO_MODEL_START = datetime(2026, 7, 10, 6, 0, 0, tzinfo=timezone.utc)
MAX_SUBSTEP_MIN = 1.0  # sub-step of the thermal model, model minutes

DEFAULT_SCENARIO_DIR = Path(__file__).resolve().parent.parent / "scenarios"


def parse_bool(v: str | None, default: bool = False) -> bool:
    if v is None or v.strip() == "":
        return default
    return v.strip().lower() in ("1", "true", "yes", "on")


def parse_iso(s: str) -> datetime:
    s = s.strip()
    if s.endswith("Z") or s.endswith("z"):
        s = s[:-1] + "+00:00"
    dt = datetime.fromisoformat(s)
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


def iso(dt: datetime) -> str:
    """ISO-8601 UTC with a trailing Z (milliseconds only when non-zero)."""
    dt = dt.astimezone(timezone.utc)
    spec = "seconds" if dt.microsecond == 0 else "milliseconds"
    return dt.replace(tzinfo=None).isoformat(timespec=spec) + "Z"


@dataclass
class Settings:
    demo_mode: bool
    time_scale: float
    model_start: datetime
    opcua_endpoint: str = "opc.tcp://0.0.0.0:4840/"
    api_host: str = "0.0.0.0"
    api_port: int = 8090
    scenario_dir: Path = DEFAULT_SCENARIO_DIR

    @classmethod
    def from_env(cls, env: Mapping[str, str] | None = None, now: datetime | None = None) -> "Settings":
        env = os.environ if env is None else env
        demo = parse_bool(env.get("DEMO_MODE"), False)
        ts_raw = (env.get("TIME_SCALE") or "").strip()
        time_scale = float(ts_raw) if ts_raw else (60.0 if demo else 1.0)
        if time_scale <= 0:
            raise ValueError("TIME_SCALE must be > 0")
        ms_raw = (env.get("MODEL_START") or "").strip()
        if ms_raw:
            model_start = parse_iso(ms_raw)
        elif demo:
            model_start = DEMO_MODEL_START
        else:
            model_start = (now or datetime.now(timezone.utc)).replace(microsecond=0)
        sd = (env.get("SCENARIO_DIR") or "").strip()
        return cls(
            demo_mode=demo,
            time_scale=time_scale,
            model_start=model_start,
            opcua_endpoint=(env.get("OPCUA_ENDPOINT") or "").strip() or "opc.tcp://0.0.0.0:4840/",
            api_host=(env.get("API_HOST") or "").strip() or "0.0.0.0",
            api_port=int((env.get("API_PORT") or "").strip() or 8090),
            scenario_dir=Path(sd) if sd else DEFAULT_SCENARIO_DIR,
        )


class ModelClock:
    """model_time = MODEL_START + (wall - start_wall) * TIME_SCALE (wall = POSIX seconds)."""

    def __init__(self, model_start: datetime, time_scale: float, start_wall: float | None = None) -> None:
        self.model_start = model_start
        self.time_scale = float(time_scale)
        self.start_wall = time.time() if start_wall is None else float(start_wall)

    def model_at(self, wall: float) -> datetime:
        return self.model_start + timedelta(seconds=(wall - self.start_wall) * self.time_scale)

    def now(self) -> datetime:
        return self.model_at(time.time())

    def model_seconds(self, wall_seconds: float) -> float:
        return wall_seconds * self.time_scale


@dataclass
class Publication:
    """What the OPC UA server has to write for one TSN in one tick."""

    tsn: str
    model_ts: datetime
    values: dict[str, Any]          # PERIODIC_VARS
    event: str | None = None        # JSON for the Event variable, if an event occurred


@dataclass
class TsnModel:
    tsn: str
    sim: PlantSimulator
    model_time: datetime | None = None        # model time of the last simulation step
    last_true: dict[str, Any] = field(default_factory=dict)   # last simulated values (incl. TopOilTrue, K)
    published: dict[str, Any] = field(default_factory=dict)   # last values written to OPC UA
    published_ts: datetime | None = None
    last_event: str | None = None

    def advance(self, t: datetime) -> dict[str, Any]:
        """Advance the plant up to model time t in sub-steps of at most one model minute."""
        if self.model_time is None:
            sample = self.sim.step(t, dt=0.0)  # initialise in steady state at t
        else:
            total_min = (t - self.model_time).total_seconds() / 60.0
            if total_min <= 0:
                return self.last_true
            n = max(1, math.ceil(total_min / MAX_SUBSTEP_MIN - 1e-9))
            dt = total_min / n
            sample = self.last_true
            for i in range(1, n + 1):
                sample = self.sim.step(self.model_time + timedelta(minutes=dt * i), dt=dt)
        self.model_time = t
        self.last_true = sample
        return sample


def round_values(sample: Mapping[str, Any]) -> dict[str, Any]:
    return {
        "I_HV": round(float(sample["I_HV"]), 2),
        "U_LV": round(float(sample["U_LV"]), 3),
        "TapPos": int(sample["TapPos"]),
        "TopOil": round(float(sample["TopOil"]), 2),
        "Ambient": round(float(sample["Ambient"]), 2),
        "FansOn": bool(sample["FansOn"]),
    }


class Emulator:
    """Plant models of all TSN + scenario manager. tick() is called once per wall second."""

    def __init__(self, settings: Settings, start_wall: float | None = None,
                 scenarios: ScenarioManager | None = None) -> None:
        self.settings = settings
        self.clock = ModelClock(settings.model_start, settings.time_scale, start_wall)
        self.tsns: dict[str, TsnModel] = {
            tsn: TsnModel(tsn, PlantSimulator(np.random.default_rng(TSN_SEEDS[tsn]))) for tsn in TSN_IDS
        }
        self.scenarios = scenarios or ScenarioManager(load_scenarios(settings.scenario_dir), TSN_IDS)
        self.last_tick_model: datetime | None = None
        self.last_tick_wall: float | None = None

    def model_now(self, wall: float | None = None) -> datetime:
        return self.clock.model_at(time.time() if wall is None else wall)

    def tick(self, wall: float) -> dict[str, Publication | None]:
        """Advance all TSN to the model time of `wall`. Returns per TSN what to write (None = comm_loss)."""
        t = self.clock.model_at(wall)
        self.scenarios.expire(t, wall)
        out: dict[str, Publication | None] = {}
        for tsn, m in self.tsns.items():
            fx = self.scenarios.effects(tsn)
            m.sim.load_override = fx.load_override
            m.sim.fan_failure = fx.fan_failure
            sample = m.advance(t)
            values = round_values(sample)
            if fx.comm_loss:
                out[tsn] = None
                continue
            if fx.freeze_vars:
                for var in fx.freeze_vars:
                    frozen = self.scenarios.frozen_value(tsn, var)
                    if frozen is None:
                        frozen = m.published.get(var, values[var])
                        self.scenarios.set_frozen_value(tsn, var, frozen)
                    values[var] = frozen
            for var, delta in fx.spikes:
                values[var] = round(values[var] + delta, 2)
            event = None
            if fx.events:
                event = fx.events[0](t, sample)
                m.last_event = event
            self.scenarios.consume_one_shots(tsn)
            m.published = values
            m.published_ts = t
            out[tsn] = Publication(tsn, t, values, event)
        self.last_tick_model = t
        self.last_tick_wall = wall
        return out

    def state(self, wall: float | None = None) -> dict[str, Any]:
        wall = time.time() if wall is None else wall
        t = self.model_now(wall)
        return {
            "modelTime": iso(t),
            "timeScale": self.settings.time_scale,
            "demoMode": self.settings.demo_mode,
            "modelStart": iso(self.settings.model_start),
            "lastTickModelTime": iso(self.last_tick_model) if self.last_tick_model else None,
            "tsn": {
                tsn: {
                    "values": m.published,
                    "sourceTimestamp": iso(m.published_ts) if m.published_ts else None,
                    "lastEvent": m.last_event,
                    "K": round(float(m.last_true["K"]), 4) if m.last_true else None,
                    "topOilTrue": round(float(m.last_true["TopOilTrue"]), 2) if m.last_true else None,
                    "thetaH": round(float(m.last_true["ThetaH"]), 2) if m.last_true else None,
                    "activeScenarios": self.scenarios.active_names(tsn),
                }
                for tsn, m in self.tsns.items()
            },
        }
