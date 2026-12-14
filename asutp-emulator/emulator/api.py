"""FastAPI scenario control (port 8090). Routes are at the root; the gateway strips /api/emulator."""
from __future__ import annotations

import time
from typing import Any

from fastapi import FastAPI, HTTPException, Query
from fastapi.middleware.cors import CORSMiddleware

from .model import Emulator, iso
from .scenarios import UnknownScenario, UnknownTsn

TSN_QUERY = Query(None, description="TSN-1 | TSN-2; omitted = all TSN")


def create_app(emulator: Emulator, runtime: Any | None = None) -> FastAPI:
    app = FastAPI(title="ASUTP emulator", version="1.0.0",
                  description="Scenario control of the OPC UA ASUTP emulator")
    app.add_middleware(CORSMiddleware, allow_origins=["*"], allow_methods=["*"], allow_headers=["*"])

    def _err(e: Exception) -> HTTPException:
        if isinstance(e, UnknownScenario):
            return HTTPException(404, f"unknown scenario: {e}")
        if isinstance(e, UnknownTsn):
            return HTTPException(404, f"unknown tsn: {e}")
        return HTTPException(400, str(e))

    @app.get("/health")
    def health() -> dict[str, Any]:
        opc_ok = runtime is None or getattr(runtime, "opc_running", True)
        return {"status": "UP" if opc_ok else "DOWN", "opcua": opc_ok,
                "modelTime": iso(emulator.model_now()), "timeScale": emulator.settings.time_scale}

    @app.get("/state")
    def state() -> dict[str, Any]:
        return emulator.state()

    @app.get("/scenarios")
    def scenarios() -> list[dict[str, Any]]:
        wall = time.time()
        return emulator.scenarios.describe(emulator.model_now(wall), wall)

    @app.post("/scenarios/{name}/start")
    def start(name: str, tsn: str | None = TSN_QUERY) -> dict[str, Any]:
        wall = time.time()
        t = emulator.model_now(wall)
        try:
            targets = emulator.scenarios.start(name, tsn, t, wall)
        except (UnknownScenario, UnknownTsn) as e:
            raise _err(e) from e
        return {"scenario": name, "tsn": targets, "status": "started", "modelTime": iso(t)}

    @app.post("/scenarios/{name}/stop")
    def stop(name: str, tsn: str | None = TSN_QUERY) -> dict[str, Any]:
        try:
            stopped = emulator.scenarios.stop(name, tsn)
        except (UnknownScenario, UnknownTsn) as e:
            raise _err(e) from e
        return {"scenario": name, "tsn": stopped, "status": "stopped",
                "modelTime": iso(emulator.model_now())}

    return app
