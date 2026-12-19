"""Database access (schema ``monitoring``). ml-twin owns table ``ml_model``."""
from __future__ import annotations

import logging
import threading
from datetime import datetime
from typing import Any

import pandas as pd
from sqlalchemy import create_engine, text
from sqlalchemy.engine import Engine

from . import config

log = logging.getLogger(__name__)

STREAM_PARAMS = ("I_HV", "AMBIENT", "TAP_POS", "FANS_ON", "TOP_OIL")


class Database:
    def __init__(self, url: str | None = None) -> None:
        self.url = url or config.db_url()
        self._engine: Engine | None = None
        self._lock = threading.Lock()

    @property
    def engine(self) -> Engine:
        with self._lock:
            if self._engine is None:
                self._engine = create_engine(
                    self.url, pool_pre_ping=True, pool_size=3, max_overflow=2,
                    connect_args={"options": "-csearch_path=monitoring", "connect_timeout": 5})
            return self._engine

    def ping(self) -> bool:
        with self.engine.connect() as c:
            return c.execute(text("SELECT 1")).scalar() == 1

    # ---------------------------------------------------------------------------- reference data
    def tsn_codes(self) -> list[str]:
        with self.engine.connect() as c:
            rows = c.execute(text(
                "SELECT e.code FROM equipment e JOIN equipment_type t ON t.id = e.type_id "
                "WHERE t.code = 'TSN' AND e.status <> 'decommissioned' ORDER BY e.code")).all()
        return [r[0] for r in rows]

    def equipment_id(self, code: str) -> int:
        with self.engine.connect() as c:
            v = c.execute(text("SELECT id FROM equipment WHERE code = :c"), {"c": code}).scalar()
        if v is None:
            raise ValueError(f"unknown equipment {code}")
        return int(v)

    def method_id(self, code: str = "ML_TOPOIL") -> int:
        with self.engine.connect() as c:
            v = c.execute(text("SELECT id FROM method WHERE code = :c"), {"c": code}).scalar()
        if v is None:
            raise ValueError(f"unknown method {code}")
        return int(v)

    def passport_value(self, equipment_code: str, parameter_code: str) -> float | None:
        with self.engine.connect() as c:
            v = c.execute(text(
                "SELECT pv.value_num FROM parameter_value pv "
                "JOIN equipment_parameter ep ON ep.id = pv.equipment_parameter_id "
                "JOIN equipment e ON e.id = ep.equipment_id JOIN parameter p ON p.id = ep.parameter_id "
                "WHERE e.code = :e AND p.code = :p AND pv.value_num IS NOT NULL "
                "AND pv.valid_from <= now() AND (pv.valid_to IS NULL OR pv.valid_to > now()) "
                "ORDER BY pv.valid_from DESC LIMIT 1"), {"e": equipment_code, "p": parameter_code}).scalar()
        return None if v is None else float(v)

    def exceed_thresholds(self) -> dict[int, float]:
        """Rule rows of parameter ML_EXCEED_HOURS (level -> minimal count of hours with |E| > FIT)."""
        with self.engine.connect() as c:
            rows = c.execute(text(
                "SELECT r.level, r.threshold FROM rule r JOIN parameter p ON p.id = r.parameter_id "
                "JOIN equipment_type t ON t.id = r.type_id "
                "WHERE p.code = 'ML_EXCEED_HOURS' AND t.code = 'TSN' AND r.comparison = '>=' "
                "ORDER BY r.level")).all()
        return {int(r[0]): float(r[1]) for r in rows}

    # ---------------------------------------------------------------------------- ml_model
    def active_models(self) -> list[dict[str, Any]]:
        with self.engine.connect() as c:
            rows = c.execute(text(
                "SELECT m.id, e.code AS equipment_code, m.version, m.train_from, m.train_to, m.fit_threshold, "
                "m.sigma, m.file_path, m.is_active, me.code AS method_code, m.fit_mode, m.fit_spec "
                "FROM ml_model m JOIN equipment e ON e.id = m.equipment_id JOIN method me ON me.id = m.method_id "
                "WHERE m.is_active ORDER BY e.code, m.id DESC")).mappings().all()
        out, seen = [], set()
        for r in rows:
            if r["equipment_code"] in seen:
                continue
            seen.add(r["equipment_code"])
            d = dict(r)
            for k in ("fit_threshold", "sigma", "fit_spec"):
                d[k] = None if d[k] is None else float(d[k])
            out.append(d)
        return out

    def models(self, equipment_code: str | None = None) -> list[dict[str, Any]]:
        q = ("SELECT m.id, e.code AS equipment_code, m.version, m.train_from, m.train_to, m.fit_threshold, "
             "m.sigma, m.file_path, m.is_active, m.fit_mode, m.fit_spec "
             "FROM ml_model m JOIN equipment e ON e.id = m.equipment_id ")
        params: dict[str, Any] = {}
        if equipment_code:
            q += "WHERE e.code = :e "
            params["e"] = equipment_code
        q += "ORDER BY m.id DESC"
        with self.engine.connect() as c:
            return [dict(r) for r in c.execute(text(q), params).mappings().all()]

    def register_model(self, equipment_code: str, version: str, train_from: datetime, train_to: datetime,
                       fit: float, sigma: float, file_path: str,
                       fit_mode: str = "spec", fit_spec: float | None = None) -> int:
        """Insert the new active model and deactivate the previous one (one transaction)."""
        eq = self.equipment_id(equipment_code)
        mid = self.method_id("ML_TOPOIL")
        with self.engine.begin() as c:
            c.execute(text("UPDATE ml_model SET is_active = false WHERE equipment_id = :e AND method_id = :m "
                           "AND is_active"), {"e": eq, "m": mid})
            new_id = c.execute(text(
                "INSERT INTO ml_model (equipment_id, method_id, version, train_from, train_to, fit_threshold, "
                "sigma, file_path, is_active, fit_mode, fit_spec) "
                "VALUES (:e, :m, :v, :f, :t, :fit, :s, :p, true, :mode, :spec) RETURNING id"),
                {"e": eq, "m": mid, "v": version, "f": train_from, "t": train_to, "fit": fit, "s": sigma,
                 "p": file_path, "mode": fit_mode, "spec": fit_spec}).scalar()
        return int(new_id)

    # ---------------------------------------------------------------------------- measurements
    def minute_measurements(self, equipment_code: str, t_from: datetime, t_to: datetime) -> pd.DataFrame:
        """Valid measurements of the stream parameters averaged per minute, pivoted to columns."""
        sql = text(
            "SELECT date_trunc('minute', m.ts) AS ts, p.code AS code, avg(m.value)::float8 AS value "
            "FROM measurement m JOIN channel ch ON ch.id = m.channel_id "
            "JOIN equipment_parameter ep ON ep.id = ch.equipment_parameter_id "
            "JOIN parameter p ON p.id = ep.parameter_id JOIN equipment e ON e.id = ep.equipment_id "
            "WHERE e.code = :e AND p.code = ANY(:codes) AND m.validity = 'valid' "
            "AND m.ts >= :f AND m.ts < :t GROUP BY 1, 2 ORDER BY 1")
        with self.engine.connect() as c:
            rows = c.execute(sql, {"e": equipment_code, "codes": list(STREAM_PARAMS),
                                   "f": t_from, "t": t_to}).all()
        if not rows:
            return pd.DataFrame(columns=["ts", *STREAM_PARAMS])
        df = pd.DataFrame(rows, columns=["ts", "code", "value"])
        wide = df.pivot_table(index="ts", columns="code", values="value", aggfunc="mean")
        for c_ in STREAM_PARAMS:
            if c_ not in wide.columns:
                wide[c_] = float("nan")
        wide = wide.reset_index()
        wide["ts"] = pd.to_datetime(wide["ts"], utc=True)
        return wide[["ts", *STREAM_PARAMS]]
