import asyncio
import socket
from datetime import timezone

from asyncua import Client, ua

from emulator.main import Runtime
from emulator.model import Settings
from emulator.server import NAMESPACE_URI


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


async def test_server_serves_model_time_and_comm_loss():
    port = free_port()
    settings = Settings.from_env({"DEMO_MODE": "true", "OPCUA_ENDPOINT": f"opc.tcp://0.0.0.0:{port}/"})
    rt = Runtime(settings)
    await rt.start()
    try:
        await asyncio.sleep(2.3)
        async with Client(f"opc.tcp://127.0.0.1:{port}/") as client:
            assert await client.get_namespace_index(NAMESPACE_URI) == 2
            eps = await client.get_endpoints()
            assert all("0.0.0.0" not in e.EndpointUrl for e in eps)
            node = client.get_node("ns=2;s=Electroshop/TSN-1/TopOil")
            dv = await node.read_data_value()
            assert dv.StatusCode.is_good()
            assert dv.Value.VariantType == ua.VariantType.Double
            src = dv.SourceTimestamp.replace(tzinfo=timezone.utc) if dv.SourceTimestamp.tzinfo is None \
                else dv.SourceTimestamp
            assert src.year == 2026 and src.month == 7 and src.day == 10
            assert (src - settings.model_start).total_seconds() >= 60  # model time, ahead of wall
            assert (src - settings.model_start).total_seconds() % 60 == 0
            tap = await client.get_node("ns=2;s=Electroshop/TSN-2/TapPos").read_data_value()
            assert tap.Value.VariantType == ua.VariantType.Int32
            fans = await client.get_node("ns=2;s=Electroshop/TSN-2/FansOn").read_data_value()
            assert fans.Value.VariantType == ua.VariantType.Boolean

            # comm_loss on TSN-1: its timestamps stop advancing, TSN-2 continues
            wall = rt.emulator.clock.start_wall
            rt.emulator.scenarios.start("comm_loss", "TSN-1", rt.emulator.model_now(), wall)
            await asyncio.sleep(1.2)
            t1 = (await node.read_data_value()).SourceTimestamp
            t2 = (await client.get_node("ns=2;s=Electroshop/TSN-2/TopOil").read_data_value()).SourceTimestamp
            await asyncio.sleep(2.1)
            assert (await node.read_data_value()).SourceTimestamp == t1
            assert (await client.get_node("ns=2;s=Electroshop/TSN-2/TopOil").read_data_value()).SourceTimestamp > t2

            # short circuit event
            rt.emulator.scenarios.start("short_circuit", "TSN-2", rt.emulator.model_now(), wall)
            await asyncio.sleep(1.2)
            ev = await client.get_node("ns=2;s=Electroshop/TSN-2/Event").read_value()
            assert '"SHORT_CIRCUIT"' in ev
    finally:
        await rt.stop()
