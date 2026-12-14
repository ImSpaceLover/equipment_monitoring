"""Scenario definitions (scenarios/*.yaml) and their activation state per TSN.

YAML fields:
  name            scenario name (URL path segment)
  description     human readable text
  type            overload | fan_failure | sensor_freeze | spike | comm_loss | short_circuit (default: name)
  duration        model hours; null = until stopped; 0 = one-shot (applied to the next written sample)
  duration_wall_s optional limit in wall seconds (used by comm_loss)
  parameters      type specific parameters
"""
from __future__ import annotations

import json
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any, Callable, Iterable

import yaml

from .thermal import I_RATED

TYPES = ("overload", "fan_failure", "sensor_freeze", "spike", "comm_loss", "short_circuit")


class ScenarioError(Exception):
    pass


class UnknownScenario(ScenarioError):
    pass


class UnknownTsn(ScenarioError):
    pass


@dataclass(frozen=True)
class ScenarioDef:
    name: str
    description: str
    type: str
    duration_h: float | None
    duration_wall_s: float | None
    parameters: dict[str, Any]

    @property
    def one_shot(self) -> bool:
        return self.duration_h is not None and self.duration_h == 0

    @classmethod
    def from_dict(cls, d: dict[str, Any]) -> "ScenarioDef":
        if not isinstance(d, dict) or not d.get("name"):
            raise ScenarioError(f"scenario without name: {d!r}")
        typ = d.get("type") or d["name"]
        if typ not in TYPES:
            raise ScenarioError(f"scenario {d['name']}: unknown type {typ!r}")
        dur = d.get("duration")
        dws = d.get("duration_wall_s")
        return cls(
            name=str(d["name"]),
            description=str(d.get("description") or ""),
            type=typ,
            duration_h=None if dur is None else float(dur),
            duration_wall_s=None if dws is None else float(dws),
            parameters=dict(d.get("parameters") or {}),
        )


def load_scenarios(directory: Path | str) -> dict[str, ScenarioDef]:
    defs: dict[str, ScenarioDef] = {}
    for p in sorted(Path(directory).glob("*.y*ml")):
        with open(p, encoding="utf-8") as f:
            sd = ScenarioDef.from_dict(yaml.safe_load(f))
        defs[sd.name] = sd
    return defs


@dataclass
class ActiveScenario:
    definition: ScenarioDef
    started_model: datetime
    started_wall: float
    ends_model: datetime | None
    ends_wall: float | None
    frozen: dict[str, Any] = field(default_factory=dict)  # sensor_freeze: variable -> frozen value


@dataclass
class Effects:
    load_override: float | None = None
    fan_failure: bool = False
    comm_loss: bool = False
    freeze_vars: list[str] = field(default_factory=list)
    spikes: list[tuple[str, float]] = field(default_factory=list)
    events: list[Callable[[datetime, dict], str]] = field(default_factory=list)


def short_circuit_event(sd: ScenarioDef) -> Callable[[datetime, dict], str]:
    mult = float(sd.parameters.get("current_multiple", 10))
    dur = float(sd.parameters.get("duration_s", 0.3))

    def make(t: datetime, _sample: dict) -> str:
        from .model import iso
        return json.dumps({"type": "SHORT_CIRCUIT", "ts": iso(t),
                           "current": round(mult * I_RATED, 1), "durationS": dur})
    return make


class ScenarioManager:
    def __init__(self, definitions: dict[str, ScenarioDef], tsn_ids: Iterable[str]) -> None:
        self.definitions = definitions
        self.tsn_ids = tuple(tsn_ids)
        self.active: dict[str, dict[str, ActiveScenario]] = {t: {} for t in self.tsn_ids}

    # -- control -------------------------------------------------------------------------------

    def _targets(self, name: str, tsn: str | None) -> list[str]:
        if name not in self.definitions:
            raise UnknownScenario(name)
        if tsn is None or tsn == "" or tsn.lower() == "all":
            return list(self.tsn_ids)
        if tsn not in self.tsn_ids:
            raise UnknownTsn(tsn)
        return [tsn]

    def start(self, name: str, tsn: str | None, model_now: datetime, wall_now: float) -> list[str]:
        """(Re)start a scenario. A running instance is restarted (timer reset, freeze re-captured)."""
        targets = self._targets(name, tsn)
        sd = self.definitions[name]
        for t in targets:
            ends_model = None if sd.duration_h is None or sd.one_shot else \
                model_now + timedelta(hours=sd.duration_h)
            ends_wall = None if sd.duration_wall_s is None else wall_now + sd.duration_wall_s
            self.active[t][name] = ActiveScenario(sd, model_now, wall_now, ends_model, ends_wall)
        return targets

    def stop(self, name: str, tsn: str | None) -> list[str]:
        targets = self._targets(name, tsn)
        stopped = []
        for t in targets:
            if self.active[t].pop(name, None) is not None:
                stopped.append(t)
        return stopped

    def expire(self, model_now: datetime, wall_now: float) -> None:
        for t in self.tsn_ids:
            for name, a in list(self.active[t].items()):
                if (a.ends_model is not None and model_now >= a.ends_model) or \
                        (a.ends_wall is not None and wall_now >= a.ends_wall):
                    del self.active[t][name]

    def consume_one_shots(self, tsn: str) -> None:
        for name, a in list(self.active[tsn].items()):
            if a.definition.one_shot:
                del self.active[tsn][name]

    # -- effects -------------------------------------------------------------------------------

    def effects(self, tsn: str) -> Effects:
        fx = Effects()
        for a in self.active[tsn].values():
            sd = a.definition
            p = sd.parameters
            if sd.type == "overload":
                k = float(p.get("load_factor", 1.3))
                fx.load_override = k if fx.load_override is None else max(fx.load_override, k)
            elif sd.type == "fan_failure":
                fx.fan_failure = True
            elif sd.type == "comm_loss":
                fx.comm_loss = True
            elif sd.type == "sensor_freeze":
                fx.freeze_vars.append(str(p.get("variable", "TopOil")))
            elif sd.type == "spike":
                fx.spikes.append((str(p.get("variable", "TopOil")), float(p.get("delta", 40.0))))
            elif sd.type == "short_circuit":
                fx.events.append(short_circuit_event(sd))
        return fx

    def _freeze(self, tsn: str, var: str) -> ActiveScenario | None:
        for a in self.active[tsn].values():
            if a.definition.type == "sensor_freeze" and a.definition.parameters.get("variable", "TopOil") == var:
                return a
        return None

    def frozen_value(self, tsn: str, var: str) -> Any:
        a = self._freeze(tsn, var)
        return None if a is None else a.frozen.get(var)

    def set_frozen_value(self, tsn: str, var: str, value: Any) -> None:
        a = self._freeze(tsn, var)
        if a is not None:
            a.frozen[var] = value

    # -- views ---------------------------------------------------------------------------------

    def active_names(self, tsn: str) -> list[str]:
        return sorted(self.active[tsn])

    def describe(self, model_now: datetime, wall_now: float) -> list[dict[str, Any]]:
        from .model import iso
        out = []
        for name, sd in self.definitions.items():
            per_tsn = {}
            for t in self.tsn_ids:
                a = self.active[t].get(name)
                if a is None:
                    per_tsn[t] = {"active": False}
                    continue
                per_tsn[t] = {
                    "active": True,
                    "startedAt": iso(a.started_model),
                    "endsAt": iso(a.ends_model) if a.ends_model else None,
                    "remainingModelS": max(0.0, (a.ends_model - model_now).total_seconds())
                    if a.ends_model else None,
                    "remainingWallS": max(0.0, a.ends_wall - wall_now) if a.ends_wall is not None else None,
                    "pendingOneShot": sd.one_shot,
                }
            out.append({
                "name": name,
                "description": sd.description,
                "type": sd.type,
                "durationH": sd.duration_h,
                "durationWallS": sd.duration_wall_s,
                "parameters": sd.parameters,
                "active": any(v["active"] for v in per_tsn.values()),
                "tsn": per_tsn,
            })
        return out
