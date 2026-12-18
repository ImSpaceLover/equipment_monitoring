"""REST API of ml-twin (port 8085) and the lifecycle of the streaming consumer.

GET  /health                  no auth; 200 {"status":"UP"} once every TSN has an active model, else 503
POST /ml/train                ENGINEER/ADMIN; body {"tsn","source","from","to","days","seed","fitMode"} -> 202 {"jobId"}
GET  /ml/train/{jobId}        any valid token; job status and results
GET  /ml/model                any valid token; active models per TSN with metadata and metrics
GET  /ml/report               any valid token; {"models": {tsn: metrics}, "markdown": "...", "images": {...}}
GET  /ml/report/img/{name}    any valid token; PNG plots (ml_<tsn>_forecast.png, ml_<tsn>_residual.png)
Authorization: Bearer <JWT HS256> (claims sub, role), key env JWT_SECRET (same as the Java services).
"""
from __future__ import annotations

import asyncio
import logging
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import jwt
from fastapi import Depends, FastAPI, HTTPException, Request
from fastapi.responses import FileResponse, JSONResponse

from . import config, report
from .consumer import HourlyProcessor, KafkaWorker
from .features import FEATURES
from .levels import DEFAULT_THRESHOLDS
from .predict import ModelRegistry
from .schemas import TrainRequest
from .thermal import I_RATED

log = logging.getLogger("mltwin.api")

TRAIN_ROLES = {"ENGINEER", "ADMIN"}


class Service:
    def __init__(self, db=None, use_kafka: bool = True) -> None:
        self.db = db
        self.use_kafka = use_kafka
        self.registry = ModelRegistry()
        self.ready = False
        self.startup_error: str | None = None
        # per-TSN record of how the active model came to be: {"action": "loaded"|"trained", "reason": code,
        # "version": ..., "at": iso}; exposed in /health (modelStatus) and GET /ml/model (plan step 5)
        self.model_status: dict[str, dict[str, Any]] = {}
        self.jobs: dict[str, dict[str, Any]] = {}
        self.executor = ThreadPoolExecutor(max_workers=1, thread_name_prefix="train")
        self._rated: dict[str, float] = {}
        self._thr: tuple[float, dict[int, float]] = (0.0, dict(DEFAULT_THRESHOLDS))
        self.processor = HourlyProcessor(self.registry, self.rated_current, self.thresholds)
        self.worker: KafkaWorker | None = None

    # ------------------------------------------------------------------ reference data with fallbacks
    def rated_current(self, tsn: str) -> float:
        if tsn not in self._rated:
            v = None
            if self.db is not None:
                try:
                    v = self.db.passport_value(tsn, "RATED_CURRENT_HV")
                except Exception as e:  # noqa: BLE001
                    log.warning("RATED_CURRENT_HV of %s not readable: %s", tsn, e)
                    return I_RATED
            self._rated[tsn] = v or I_RATED
        return self._rated[tsn]

    def thresholds(self) -> dict[int, float]:
        ts, thr = self._thr
        if self.db is not None and time.time() - ts > 300:
            try:
                thr = self.db.exceed_thresholds() or dict(DEFAULT_THRESHOLDS)
            except Exception as e:  # noqa: BLE001
                log.warning("ML_EXCEED_HOURS rules not readable: %s", e)
            self._thr = (time.time(), thr)
        return thr

    # ------------------------------------------------------------------ startup
    def tsn_codes(self) -> list[str]:
        if self.db is not None:
            return self.db.tsn_codes()
        return config.default_tsns()

    def _model_decision(self, tsn: str, m: dict[str, Any] | None) -> tuple[str, str, str | None]:
        """Decide how the model of one TSN is obtained at start-up. Returns ``(action, reason, version)`` where
        action is ``"loaded"`` (the registry already holds a usable bundle) or ``"trained"``; ``reason`` is a fixed
        English code (plan step 5): active_model_loaded, no_active_model, file_missing, file_unreadable,
        feature_set_changed, no_database_latest_file. Logs the decision with its reason code."""
        if self.db is None:
            b = self.registry.get(tsn)
            if b is not None:
                return "loaded", "active_model_loaded", b.get("version")
            log.info("%s: no saved model file -> automatic training on synthetic data (no_database_latest_file)", tsn)
            return "trained", "no_database_latest_file", None
        if m is None:
            log.info("%s: no usable active model -> automatic training on synthetic data (no_active_model)", tsn)
            return "trained", "no_active_model", None
        file_path = m.get("file_path")
        if not file_path or not Path(file_path).is_file():
            log.info("%s: active model %s file missing -> automatic training (file_missing)", tsn, m.get("version"))
            return "trained", "file_missing", m.get("version")
        try:
            bundle = self.registry.load_file(tsn, file_path)
        except Exception as e:  # noqa: BLE001
            log.warning("%s: cannot load %s (%s), retraining (file_unreadable)", tsn, file_path, e)
            return "trained", "file_unreadable", m.get("version")
        if list(bundle.get("features") or []) == list(FEATURES):
            log.info("%s: active model %s loaded (active_model_loaded)", tsn, m["version"])
            return "loaded", "active_model_loaded", m.get("version")
        log.info("%s: active model %s uses an older feature set, retraining (feature_set_changed)", tsn, m["version"])
        return "trained", "feature_set_changed", m.get("version")

    def ensure_models(self) -> None:
        """Load the active model of every TSN; train on synthetic data where none is usable."""
        while True:
            try:
                tsns = self.tsn_codes()
                active = {m["equipment_code"]: m for m in self.db.active_models()} if self.db is not None else {}
                break
            except Exception as e:  # noqa: BLE001
                self.startup_error = f"database not available: {e}"
                log.warning("%s; retrying in 5 s", self.startup_error)
                time.sleep(5)
        if self.db is None:
            self.registry.load_latest_files(config.models_dir())
        for tsn in tsns:
            action, reason, version = self._model_decision(tsn, active.get(tsn))
            if action == "loaded":
                self.model_status[tsn] = {"action": "loaded", "reason": reason, "version": version, "at": _now()}
                continue
            # _train_and_activate records the trained status with this reason
            self._train_and_activate(tsn, "synthetic", config.DEFAULT_DAYS, config.DEFAULT_SEED, None, None,
                                     reason=reason)
        self.ready = True
        self.startup_error = None
        log.info("models ready: %s", {k: v["version"] for k, v in self.registry.all().items()})

    def _train_and_activate(self, tsn, source, days, seed, t_from, t_to, progress=None,
                            fit_mode: str | None = None, reason: str | None = None) -> dict[str, Any]:
        from .train import public_metrics, run_training
        res = run_training(tsn, source, days, seed, t_from, t_to, db=self.db, progress=progress,
                           fit_mode=fit_mode)
        self.registry.load_file(tsn, res["file_path"])
        # a retrain triggered by POST /ml/train has no decision reason -> manual_retrain (plan step 5)
        self.model_status[tsn] = {"action": "trained", "reason": reason or "manual_retrain",
                                  "version": res.get("version"), "at": _now()}
        out = public_metrics(res)
        out["ml_model_id"] = res.get("ml_model_id")
        out["duration_s"] = res.get("duration_s")
        return out

    # ------------------------------------------------------------------ jobs
    def submit(self, req: TrainRequest, user: str) -> dict[str, Any]:
        tsns = [req.tsn] if req.tsn else self.tsn_codes()
        if req.source == "measurements":
            if req.from_ is None or req.to is None:
                raise HTTPException(400, "'from' and 'to' are required for source=measurements")
            if (req.to - req.from_).total_seconds() < 30 * 86400:
                raise HTTPException(400, "training on measurements needs a period of at least 30 days")
        job_id = uuid.uuid4().hex[:12]
        job = {"jobId": job_id, "status": "queued", "tsns": tsns, "source": req.source,
               "request": req.model_dump(by_alias=True, mode="json"), "requestedBy": user,
               "createdAt": _now(), "startedAt": None, "finishedAt": None, "results": {}, "errors": {},
               "progress": []}
        self.jobs[job_id] = job
        self.executor.submit(self._run_job, job, req)
        return job

    def _run_job(self, job: dict[str, Any], req: TrainRequest) -> None:
        job["status"] = "running"; job["startedAt"] = _now()
        for tsn in job["tsns"]:
            try:
                job["results"][tsn] = self._train_and_activate(
                    tsn, req.source, req.days, req.seed, req.from_, req.to,
                    progress=lambda m, t=tsn: job["progress"].append(f"{_now()} {t}: {m}"),
                    fit_mode=req.fit_mode)
            except Exception as e:  # noqa: BLE001
                log.exception("training job %s, %s failed", job["jobId"], tsn)
                job["errors"][tsn] = str(e)
        job["finishedAt"] = _now()
        job["status"] = "failed" if job["errors"] and not job["results"] else \
            ("partial" if job["errors"] else "done")


def _now() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


# ---------------------------------------------------------------------- auth
def principal(request: Request) -> dict[str, Any]:
    h = request.headers.get("authorization", "")
    if not h.lower().startswith("bearer "):
        raise HTTPException(401, "missing bearer token", headers={"WWW-Authenticate": "Bearer"})
    try:
        claims = jwt.decode(h[7:].strip(), config.jwt_key(), algorithms=["HS256"],
                            options={"require": ["sub"]})
    except jwt.PyJWTError as e:
        raise HTTPException(401, f"invalid token: {e}", headers={"WWW-Authenticate": "Bearer"}) from e
    return claims


def engineer(claims: dict[str, Any] = Depends(principal)) -> dict[str, Any]:
    if str(claims.get("role", "")).upper() not in TRAIN_ROLES:
        raise HTTPException(403, "role ENGINEER or ADMIN required")
    return claims


# ---------------------------------------------------------------------- app
def create_app(service: Service | None = None, start_background: bool = True) -> FastAPI:
    svc_holder: dict[str, Service] = {}

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        svc = service
        if svc is None:
            from .db import Database
            svc = Service(Database())
        svc_holder["svc"] = svc
        app.state.svc = svc
        tasks = []
        if start_background:
            threading.Thread(target=_safe_ensure, args=(svc,), name="ensure-models", daemon=True).start()
            if svc.use_kafka:
                svc.worker = KafkaWorker(svc.processor)
                tasks.append(asyncio.create_task(svc.worker.run()))
        yield
        if svc.worker:
            svc.worker.stop()
        for t in tasks:
            t.cancel()
        svc.executor.shutdown(wait=False, cancel_futures=True)

    app = FastAPI(title="ml-twin", version="1.0", lifespan=lifespan,
                  description="ML twin of the TSN top-oil temperature (spec 5.6, 7)")

    def svc() -> Service:
        return app.state.svc

    @app.get("/health")
    def health():
        s = svc()
        body = {"status": "UP" if s.ready else "STARTING",
                "models": {k: v["version"] for k, v in s.registry.all().items()},
                "modelStatus": s.model_status,
                "kafka": None if s.worker is None else s.worker.connected,
                "residualsPublished": s.processor.published}
        if s.startup_error:
            body["error"] = s.startup_error
        return JSONResponse(body, status_code=200 if s.ready else 503)

    @app.post("/ml/train", status_code=202)
    def train(req: TrainRequest, claims: dict = Depends(engineer)):
        job = svc().submit(req, str(claims.get("sub")))
        return {"jobId": job["jobId"], "status": job["status"], "tsns": job["tsns"],
                "statusUrl": f"/ml/train/{job['jobId']}"}

    @app.get("/ml/train/{job_id}")
    def train_status(job_id: str, _: dict = Depends(principal)):
        job = svc().jobs.get(job_id)
        if job is None:
            raise HTTPException(404, "unknown job")
        return job

    @app.get("/ml/model")
    def models(_: dict = Depends(principal)):
        s = svc()
        rows = {}
        if s.db is not None:
            try:
                rows = {m["equipment_code"]: m for m in s.db.active_models()}
            except Exception as e:  # noqa: BLE001
                log.warning("ml_model not readable: %s", e)
        out = []
        for tsn in sorted(set(rows) | set(s.registry.all())):
            b = s.registry.get(tsn) or {}
            r = rows.get(tsn, {})
            m = b.get("metrics", {})
            by_mode = m.get("detection_by_mode") or b.get("detection_by_mode") or {}
            st = s.model_status.get(tsn) or {}
            out.append({
                "equipmentId": tsn, "id": r.get("id"), "version": r.get("version") or b.get("version"),
                "isActive": True, "method": "ML_TOPOIL", "modelName": b.get("model_name"),
                "trainFrom": _iso(r.get("train_from") or b.get("train_from")),
                "trainTo": _iso(r.get("train_to") or b.get("train_to")),
                "fitThreshold": r.get("fit_threshold", b.get("fit")), "sigma": r.get("sigma", b.get("sigma")),
                "fitMode": r.get("fit_mode") or b.get("fit_mode") or "spec",
                "fitSpec": r.get("fit_spec") if r.get("fit_spec") is not None else b.get("fit_spec"),
                "fitCalibrated": ((b.get("fit_calibration") or {}).get("fit")
                                  if isinstance(b.get("fit_calibration"), dict) else None),
                "filePath": r.get("file_path") or b.get("file_path"),
                "features": b.get("features"), "trainedAt": _iso(b.get("trained_at")),
                "loaded": s.registry.get(tsn) is not None and
                          (not r or b.get("version") == r.get("version")),
                "source": m.get("source"), "test": m.get("test"),
                "detection": {k: (m.get("detection") or {}).get(k) for k in
                              ("recall", "delay_mean_h", "false_alarms_per_month")},
                "detectionByMode": {
                    mode: {k: (d or {}).get(k) for k in ("recall", "delay_mean_h", "false_alarms_per_month")}
                    for mode, d in by_mode.items()} or None,
                "loadAction": st.get("action"), "loadReason": st.get("reason"), "loadedAt": st.get("at"),
            })
        return out

    @app.get("/ml/report")
    def get_report(_: dict = Depends(principal)):
        s = svc()
        metrics = {tsn: b.get("metrics") for tsn, b in s.registry.all().items()}
        images = {tsn: [f"/ml/report/img/ml_{tsn}_forecast.png", f"/ml/report/img/ml_{tsn}_residual.png"]
                  for tsn in metrics}
        return {"models": metrics, "markdown": report.read_report(), "images": images}

    @app.get("/ml/report/img/{name}")
    def get_img(name: str, _: dict = Depends(principal)):
        p = report.safe_image(name)
        if p is None:
            raise HTTPException(404, "no such image")
        return FileResponse(p, media_type="image/png")

    return app


def _safe_ensure(s: Service) -> None:
    while True:
        try:
            s.ensure_models()
            return
        except Exception as e:  # noqa: BLE001
            log.exception("model initialisation failed, retrying in 30 s")
            s.startup_error = str(e)
            time.sleep(30)


def _iso(v):
    if v is None:
        return None
    if isinstance(v, datetime):
        return v.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    return str(v)


app = create_app()
