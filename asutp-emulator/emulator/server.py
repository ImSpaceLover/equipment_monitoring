"""OPC UA server (asyncua): address space Objects/Electroshop/<TSN>/<Var> in namespace index 2."""
from __future__ import annotations

import logging
from datetime import datetime, timezone
from typing import Iterable

from asyncua import Server, ua

from .model import ALL_VARS, Publication

log = logging.getLogger(__name__)

NAMESPACE_URI = "urn:electroshop:asutp-emulator"
ROOT = "Electroshop"

VAR_TYPES: dict[str, ua.VariantType] = {
    "I_HV": ua.VariantType.Double,
    "U_LV": ua.VariantType.Double,
    "TapPos": ua.VariantType.Int32,
    "TopOil": ua.VariantType.Double,
    "Ambient": ua.VariantType.Double,
    "FansOn": ua.VariantType.Boolean,
    "Event": ua.VariantType.String,
}
INITIAL: dict[str, object] = {"I_HV": 0.0, "U_LV": 0.0, "TapPos": 10, "TopOil": 0.0, "Ambient": 0.0,
                              "FansOn": False, "Event": ""}


def node_id_str(tsn: str, var: str) -> str:
    return f"{ROOT}/{tsn}/{var}"


class OpcUaServer:
    def __init__(self, endpoint: str, tsn_ids: Iterable[str]) -> None:
        self.endpoint = endpoint
        self.tsn_ids = tuple(tsn_ids)
        self.server = Server()
        self.ns: int | None = None
        self.nodes: dict[tuple[str, str], ua.NodeId] = {}

    async def start(self) -> None:
        s = self.server
        await s.init()
        s.set_endpoint(self.endpoint)
        s.set_server_name("Electroshop ASUTP emulator")
        s.set_security_policy([ua.SecurityPolicyType.NoSecurity])
        s.set_security_IDs(["Anonymous"])
        # Endpoint URLs returned by GetEndpoints take the host:port the client used
        # (asyncua default), so a client connecting to asutp-emulator:4840 never sees 0.0.0.0.
        s.set_match_discovery_endpoint_url(True)
        self.ns = await s.register_namespace(NAMESPACE_URI)
        if self.ns != 2:
            raise RuntimeError(f"namespace {NAMESPACE_URI} got index {self.ns}, expected 2")
        objects = s.nodes.objects
        root = await objects.add_folder(ua.NodeId(ROOT, self.ns), ua.QualifiedName(ROOT, self.ns))
        for tsn in self.tsn_ids:
            folder = await root.add_folder(ua.NodeId(f"{ROOT}/{tsn}", self.ns), ua.QualifiedName(tsn, self.ns))
            for var in ALL_VARS:
                nid = ua.NodeId(node_id_str(tsn, var), self.ns)
                await folder.add_variable(nid, ua.QualifiedName(var, self.ns),
                                          ua.Variant(INITIAL[var], VAR_TYPES[var]))
                self.nodes[(tsn, var)] = nid
        await s.start()
        log.info("OPC UA server listening on %s (ns=%d %s)", self.endpoint, self.ns, NAMESPACE_URI)

    async def stop(self) -> None:
        await self.server.stop()

    async def write(self, tsn: str, var: str, value: object, source_ts: datetime,
                    server_ts: datetime | None = None, status: int = ua.StatusCodes.Good) -> None:
        dv = ua.DataValue(
            Value=ua.Variant(value, VAR_TYPES[var]),
            StatusCode_=ua.StatusCode(status),
            SourceTimestamp=source_ts.astimezone(timezone.utc),
            ServerTimestamp=(server_ts or datetime.now(timezone.utc)),
        )
        await self.server.write_attribute_value(self.nodes[(tsn, var)], dv)

    async def publish(self, pub: Publication) -> None:
        wall = datetime.now(timezone.utc)
        for var, value in pub.values.items():
            await self.write(pub.tsn, var, value, pub.model_ts, wall)
        if pub.event is not None:
            await self.write(pub.tsn, "Event", pub.event, pub.model_ts, wall)
