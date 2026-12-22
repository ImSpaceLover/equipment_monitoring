"""Streaming part (spec 7.3): telemetry.valid -> hourly windows (model time) -> prediction -> ml.residual.

Per equipment the consumer keeps the minute values of the current and the previous 3 model hours.
When a minute of a later hour arrives, the previous hour is finalised: features are built with the same
``features.build_features`` as in training (K = I_HV / RATED_CURRENT_HV from the passport), the active model
predicts theta_o, E = measured - predicted (measured = mean of the valid TOP_OIL minutes; an hour without valid
TOP_OIL produces no message), the level is computed from the last 6 hourly |E| and the result is published to
ml.residual keyed by equipmentId. The thermal state of the oil (features.PhysState) is integrated over the
finalised hour's minutes and carried to the next hour, so it reflects everything since the stream started.
Hours whose features are incomplete (warm-up of the thermal state: first 4 hours or after a gap > 3 h; lags
over a gap) are skipped.
"""
from __future__ import annotations

import asyncio
import json
import logging
import math
from collections import deque
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from typing import Callable

import numpy as np
import pandas as pd

from . import config
from .features import FEATURES, PhysState, build_features, complete_mask, phys_top_oil
from .levels import DEFAULT_THRESHOLDS, WINDOW_HOURS, compute_level, window_continuous
from .schemas import MlResidual, TelemetryValid

log = logging.getLogger(__name__)

PARAMS = ("I_HV", "AMBIENT", "TAP_POS", "FANS_ON", "TOP_OIL")
KEEP_HOURS = 4          # current hour + 3 lags
RESET_BACKWARDS_H = 6   # a jump back in model time by more than this resets the state (emulator restart)


def iso_z(t: datetime) -> str:
    return t.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


@dataclass
class EquipmentWindow:
    """Minute values of one equipment: minute ts -> {parameter: value or NaN}."""
    minutes: dict[datetime, dict[str, float]] = field(default_factory=dict)
    current_hour: datetime | None = None
    abs_e: deque = field(default_factory=lambda: deque(maxlen=WINDOW_HOURS))
    # model hours (start) of the observations in abs_e, same order: evidence of the window coverage
    e_hours: deque = field(default_factory=lambda: deque(maxlen=WINDOW_HOURS))
    last_hour_done: datetime | None = None
    phys: PhysState = field(default_factory=PhysState)

    def reset(self) -> None:
        self.minutes.clear(); self.current_hour = None; self.abs_e.clear(); self.e_hours.clear()
        self.last_hour_done = None
        self.phys = PhysState()

    def frame(self, upto_hour: datetime) -> pd.DataFrame:
        lo = upto_hour - timedelta(hours=KEEP_HOURS - 1)
        hi = upto_hour + timedelta(hours=1)
        rows = [{"ts": ts, **vals} for ts, vals in sorted(self.minutes.items()) if lo <= ts < hi]
        df = pd.DataFrame(rows, columns=["ts", *PARAMS, "THETA_O_PHYS", "PHYS_WARM"])
        return df

    def integrate_hour(self, hour: datetime, rated_current: float) -> None:
        """Carry the thermal state over the minutes of ``hour`` and store it per minute."""
        hi = hour + timedelta(hours=1)
        keys = sorted(ts for ts in self.minutes if hour <= ts < hi)
        if not keys:
            return
        rows = [self.minutes[k] for k in keys]
        K = np.array([r["I_HV"] for r in rows], dtype=float) / float(rated_current)
        theta, warm = phys_top_oil(keys, K, np.array([r["AMBIENT"] for r in rows], dtype=float),
                                   np.array([r["FANS_ON"] for r in rows], dtype=float), self.phys,
                                   top_oil=np.array([r["TOP_OIL"] for r in rows], dtype=float))
        for k, th, wm in zip(keys, theta, warm):
            self.minutes[k]["THETA_O_PHYS"] = float(th)
            self.minutes[k]["PHYS_WARM"] = bool(wm)

    def prune(self, keep_from: datetime) -> None:
        for ts in [t for t in self.minutes if t < keep_from]:
            del self.minutes[ts]


class HourlyProcessor:
    """Pure (no Kafka) streaming logic; ``publish`` receives MlResidual objects."""

    def __init__(self, models, rated_current: Callable[[str], float],
                 thresholds: Callable[[], dict[int, float]] | None = None,
                 publish: Callable[[MlResidual], None] | None = None) -> None:
        self.models = models                      # object with .get(tsn) -> bundle dict or None
        self.rated_current = rated_current
        self.thresholds = thresholds or (lambda: dict(DEFAULT_THRESHOLDS))
        self.publish = publish or (lambda r: None)
        self.windows: dict[str, EquipmentWindow] = {}
        self.published = 0

    def on_message(self, msg: TelemetryValid) -> list[MlResidual]:
        if msg.parameterCode not in PARAMS:
            return []
        ts = msg.ts if msg.ts.tzinfo else msg.ts.replace(tzinfo=timezone.utc)
        ts = ts.astimezone(timezone.utc).replace(second=0, microsecond=0)
        hour = ts.replace(minute=0)
        w = self.windows.setdefault(msg.equipmentId, EquipmentWindow())
        out: list[MlResidual] = []
        if w.current_hour is not None and hour < w.current_hour - timedelta(hours=RESET_BACKWARDS_H):
            log.info("%s: model time jumped back to %s, resetting window", msg.equipmentId, iso_z(ts))
            w.reset()
        if w.last_hour_done is not None and hour <= w.last_hour_done:
            return []  # late value of an already finalised hour
        if w.current_hour is None:
            w.current_hour = hour
        elif hour > w.current_hour:
            r = self.finalize(msg.equipmentId, w, w.current_hour)
            if r is not None:
                out.append(r)
            w.current_hour = hour
            w.prune(hour - timedelta(hours=KEEP_HOURS - 1))
        valid = msg.validity == "valid" and msg.value is not None and math.isfinite(msg.value)
        w.minutes.setdefault(ts, {p: math.nan for p in PARAMS})[msg.parameterCode] = \
            float(msg.value) if valid else math.nan
        return out

    def finalize(self, tsn: str, w: EquipmentWindow, hour: datetime) -> MlResidual | None:
        w.last_hour_done = hour
        bundle = self.models.get(tsn)
        w.integrate_hour(hour, self.rated_current(tsn))
        if bundle is None:
            return None
        df = w.frame(hour)
        if df.empty:
            return None
        hourly = build_features(df, rated_current=self.rated_current(tsn))
        key = pd.Timestamp(hour)
        if key not in hourly.index:
            return None
        row = hourly.loc[[key]]
        if not bool(complete_mask(row).iloc[0]):
            log.debug("%s %s: incomplete features, skipped", tsn, iso_z(hour))
            return None
        predicted = float(bundle["model"].predict(row[bundle.get("features") or FEATURES])[0])
        measured = row["theta_o"].iloc[0]
        if measured is None or not math.isfinite(float(measured)):
            log.info("%s %s: no valid TOP_OIL in the hour, no residual", tsn, iso_z(hour))
            return None
        measured = float(measured)
        e = measured - predicted
        fit = float(bundle["fit"])
        w.abs_e.append(abs(e))
        w.e_hours.append(hour)
        # count = the producer's own number of |E| > FIT among the window (unrounded E), not derived from level
        level, count = compute_level(list(w.abs_e), fit, self.thresholds())
        res = MlResidual(ts=iso_z(hour), equipmentId=tsn, modelVersion=bundle["version"],
                         predicted=round(predicted, 3), measured=round(measured, 3), E=round(e, 3),
                         fit=round(fit, 3), level=int(level), exceedCount=int(count),
                         windowSize=len(w.abs_e), windowContinuous=window_continuous(list(w.e_hours)))
        self.publish(res)
        self.published += 1
        return res


class KafkaWorker:
    """aiokafka consumer (group ml-twin) + producer around HourlyProcessor."""

    def __init__(self, processor: HourlyProcessor, bootstrap: str | None = None) -> None:
        self.processor = processor
        self.bootstrap = bootstrap or config.kafka_bootstrap()
        self._stop = asyncio.Event()
        self.connected = False
        self.last_error: str | None = None

    async def run(self) -> None:
        from aiokafka import AIOKafkaConsumer, AIOKafkaProducer
        while not self._stop.is_set():
            consumer = producer = None
            try:
                producer = AIOKafkaProducer(bootstrap_servers=self.bootstrap, linger_ms=5)
                await producer.start()
                consumer = AIOKafkaConsumer(config.TOPIC_IN, bootstrap_servers=self.bootstrap,
                                            group_id=config.GROUP_ID, auto_offset_reset="latest",
                                            enable_auto_commit=True)
                await consumer.start()
                self.connected = True
                log.info("consuming %s from %s", config.TOPIC_IN, self.bootstrap)
                while not self._stop.is_set():
                    batch = await consumer.getmany(timeout_ms=1000, max_records=2000)
                    for _tp, records in batch.items():
                        for rec in records:
                            await self._handle(rec.value, producer)
            except asyncio.CancelledError:
                raise
            except Exception as e:  # noqa: BLE001
                self.connected = False
                self.last_error = str(e)
                log.warning("kafka loop error: %s; retrying in 5 s", e)
                await asyncio.sleep(5)
            finally:
                self.connected = False
                for c in (consumer, producer):
                    if c is not None:
                        try:
                            await c.stop()
                        except Exception:  # noqa: BLE001
                            pass

    async def _handle(self, raw: bytes, producer) -> None:
        try:
            msg = TelemetryValid.model_validate(json.loads(raw))
        except Exception as e:  # noqa: BLE001
            log.debug("bad telemetry.valid message: %s", e)
            return
        try:
            results = await asyncio.to_thread(self.processor.on_message, msg) \
                if self._is_hour_change(msg) else self.processor.on_message(msg)
        except Exception:  # noqa: BLE001
            log.exception("processing failed")
            return
        for r in results:
            payload = r.model_dump_json().encode()
            await producer.send_and_wait(config.TOPIC_OUT, payload, key=r.equipmentId.encode())
            log.info("ml.residual %s %s level=%s E=%.3f", r.equipmentId, r.ts, r.level, r.E)

    def _is_hour_change(self, msg: TelemetryValid) -> bool:
        w = self.processor.windows.get(msg.equipmentId)
        return w is not None and w.current_hour is not None and \
            msg.ts.astimezone(timezone.utc).replace(minute=0, second=0, microsecond=0) > w.current_hour

    def stop(self) -> None:
        self._stop.set()
