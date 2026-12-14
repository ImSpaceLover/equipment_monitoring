"""Runs the OPC UA server, the 1 Hz model tick and the REST API in one asyncio process."""
from __future__ import annotations

import asyncio
import logging
import time

import uvicorn

from .api import create_app
from .model import TSN_IDS, Emulator, Settings, iso
from .server import OpcUaServer

log = logging.getLogger("emulator")


class Runtime:
    def __init__(self, settings: Settings) -> None:
        self.settings = settings
        self.emulator = Emulator(settings)
        self.opc = OpcUaServer(settings.opcua_endpoint, TSN_IDS)
        self.opc_running = False
        self._task: asyncio.Task | None = None

    async def tick_once(self, wall: float) -> None:
        for pub in self.emulator.tick(wall).values():
            if pub is not None:
                await self.opc.publish(pub)

    async def _loop(self) -> None:
        start = self.emulator.clock.start_wall
        n = 0
        while True:
            # model time is taken at the scheduled wall second, so model timestamps are exact
            # multiples of TIME_SCALE seconds; if the loop lags, it catches up to the current second
            n = max(n, int(time.time() - start))
            try:
                await self.tick_once(start + n)
            except Exception:  # keep the server alive
                log.exception("tick failed")
            n += 1
            await asyncio.sleep(max(0.0, start + n - time.time()))

    async def start(self) -> None:
        await self.opc.start()
        self.opc_running = True
        # restart the clock now that the server is up, so the first sample is MODEL_START
        self.emulator.clock.start_wall = time.time()
        self._task = asyncio.create_task(self._loop())
        log.info("model clock: start=%s scale=%s", iso(self.settings.model_start), self.settings.time_scale)

    async def stop(self) -> None:
        if self._task:
            self._task.cancel()
            try:
                await self._task
            except asyncio.CancelledError:
                pass
        self.opc_running = False
        await self.opc.stop()


async def amain() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    logging.getLogger("asyncua").setLevel(logging.WARNING)
    settings = Settings.from_env()
    rt = Runtime(settings)
    await rt.start()
    app = create_app(rt.emulator, rt)
    server = uvicorn.Server(uvicorn.Config(app, host=settings.api_host, port=settings.api_port,
                                           log_level="info", access_log=False))
    try:
        await server.serve()
    finally:
        await rt.stop()


def main() -> None:
    asyncio.run(amain())


if __name__ == "__main__":
    main()
