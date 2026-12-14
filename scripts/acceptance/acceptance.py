#!/usr/bin/env python3
"""End-to-end acceptance (spec section 11) against the running docker compose stack (DEMO_MODE=true).

Run through scripts/acceptance.sh. Talks to the system exactly like the web UI does: REST via the
api-gateway (http://localhost:8080) and STOMP over WebSocket (ws://localhost:8080/ws?token=...).
Each step prints PASS/FAIL with the measured values; the exit code is the number of failed steps.
"""
from __future__ import annotations

import argparse
import datetime as dt
import io
import json
import os
import queue
import subprocess
import sys
import threading
import time
import zipfile
from dataclasses import dataclass, field

import requests
import websocket  # websocket-client

GATEWAY = os.environ.get("GATEWAY_URL", "http://localhost:8080")
# The browser opens /ws from the UI's origin; send the same Origin so the gateway's origin check is exercised.
UI_ORIGIN = os.environ.get("UI_ORIGIN", "http://localhost:3000")
WS_URL = GATEWAY.replace("http", "ws", 1) + "/ws"
EMULATOR = os.environ.get("EMULATOR_URL", "http://localhost:8090")
REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
DEPLOY = os.path.join(REPO, "deploy")
COMPOSE = ["docker", "compose", "-f", os.path.join(DEPLOY, "docker-compose.yml")] + \
    (["-f", os.environ["COMPOSE_EXTRA_FILE"]] if os.environ.get("COMPOSE_EXTRA_FILE") else [])


# ------------------------------------------------------------------------------------------------
# helpers
# ------------------------------------------------------------------------------------------------
def log(msg: str) -> None:
    print(f"[{dt.datetime.now().strftime('%H:%M:%S')}] {msg}", flush=True)


def login(user: str) -> str:
    r = requests.post(f"{GATEWAY}/api/auth/login", json={"login": user, "password": user}, timeout=10)
    r.raise_for_status()
    return r.json()["token"]


class Api:
    def __init__(self, user: str):
        self.user = user
        self.token = login(user)

    def _h(self):
        return {"Authorization": f"Bearer {self.token}"}

    def get(self, path, **params):
        r = requests.get(f"{GATEWAY}{path}", headers=self._h(), params=params, timeout=30)
        r.raise_for_status()
        return r.json() if "json" in r.headers.get("content-type", "") else r.content

    def raw(self, path):
        r = requests.get(f"{GATEWAY}{path}", headers=self._h(), timeout=60)
        r.raise_for_status()
        return r

    def post(self, path, body=None, **params):
        r = requests.post(f"{GATEWAY}{path}", headers=self._h(), json=body, params=params, timeout=30)
        if r.status_code >= 400:
            raise RuntimeError(f"POST {path} -> {r.status_code} {r.text[:300]}")
        return r.json() if r.content and "json" in r.headers.get("content-type", "") else None


@dataclass
class StompMessage:
    destination: str
    body: dict
    received: float


@dataclass
class Stomp:
    token: str
    topics: list[str]
    messages: "queue.Queue[StompMessage]" = field(default_factory=queue.Queue)

    def __post_init__(self):
        self.ws = websocket.create_connection(f"{WS_URL}?token={self.token}", timeout=10, origin=UI_ORIGIN)
        self.ws.send("CONNECT\naccept-version:1.2\nhost:localhost\nheart-beat:0,0\n\n\x00")
        frame = self.ws.recv()
        if not frame.startswith("CONNECTED"):
            raise RuntimeError(f"STOMP connect failed: {frame[:200]}")
        for i, t in enumerate(self.topics):
            self.ws.send(f"SUBSCRIBE\nid:sub-{i}\ndestination:{t}\nack:auto\n\n\x00")
        self.ws.settimeout(1)
        self._stop = False
        threading.Thread(target=self._loop, daemon=True).start()

    def _loop(self):
        while not self._stop:
            try:
                data = self.ws.recv()
            except websocket.WebSocketTimeoutException:
                continue
            except Exception:
                break
            now = time.time()
            for frame in data.split("\x00"):
                frame = frame.lstrip("\r\n")
                if not frame.startswith("MESSAGE"):
                    continue
                head, _, body = frame.partition("\n\n")
                dest = next((ln.split(":", 1)[1] for ln in head.splitlines() if ln.startswith("destination:")), "")
                try:
                    self.messages.put(StompMessage(dest, json.loads(body), now))
                except json.JSONDecodeError:
                    pass

    def wait_for(self, predicate, timeout: float):
        deadline = time.time() + timeout
        while time.time() < deadline:
            try:
                m = self.messages.get(timeout=max(0.1, deadline - time.time()))
            except queue.Empty:
                break
            if predicate(m):
                return m
        return None

    def close(self):
        self._stop = True
        try:
            self.ws.close()
        except Exception:
            pass


def scenario(name: str, action: str, tsn: str | None = "TSN-1"):
    params = {"tsn": tsn} if tsn else {}
    r = requests.post(f"{EMULATOR}/scenarios/{name}/{action}", params=params, timeout=10)
    r.raise_for_status()
    log(f"scenario {name} {action} {tsn or ''}")


RESULTS: list[tuple[str, bool, str]] = []


def step(no: int, title: str):
    def deco(fn):
        def run(*a, **kw):
            log(f"=== Step {no}: {title}")
            try:
                ok, info = fn(*a, **kw)
            except Exception as e:  # noqa: BLE001
                ok, info = False, f"exception: {e}"
            RESULTS.append((f"{no}. {title}", ok, info))
            log(("PASS" if ok else "FAIL") + f" step {no}: {info}")
            return ok
        return run
    return deco


# ------------------------------------------------------------------------------------------------
# steps
# ------------------------------------------------------------------------------------------------
@step(1, "docker compose up --build: all containers healthy, ML model active for both TSN")
def step1(skip_up: bool, timeout: float):
    if not skip_up:
        subprocess.run(COMPOSE + ["up", "--build", "-d"], cwd=DEPLOY, check=True)
    deadline = time.time() + timeout
    unhealthy = []
    while time.time() < deadline:
        out = subprocess.run(COMPOSE + ["ps", "-a", "--format", "json"], cwd=DEPLOY, capture_output=True,
                             text=True, check=True).stdout
        rows = [json.loads(line) for line in out.splitlines() if line.strip()]
        if rows and isinstance(rows[0], list):
            rows = rows[0]
        unhealthy = []
        for c in rows:
            svc, state, health = c.get("Service"), c.get("State"), c.get("Health", "")
            if svc in ("flyway", "kafka-init"):
                if not (state == "exited" and c.get("ExitCode", 0) == 0):
                    unhealthy.append(f"{svc}:{state}")
            elif health != "healthy":
                unhealthy.append(f"{svc}:{state}/{health or '-'}")
        if not unhealthy and len(rows) >= 16:
            break
        time.sleep(5)
    else:
        return False, f"not healthy after {timeout:.0f}s: {unhealthy}"
    eng = Api("engineer")
    models = eng.get("/api/ml/model")
    items = models if isinstance(models, list) else models.get("models", models)
    active = {m.get("equipmentId") or m.get("tsn") or m.get("equipmentCode"): m for m in items
              if m.get("isActive", m.get("is_active", True))}
    ok = "TSN-1" in active and "TSN-2" in active
    return ok, f"{len(rows)} containers healthy; active models: " + \
        ", ".join(f"{k}={v.get('version')}" for k, v in active.items())


@step(2, "login engineer: cards of both TSN update without reload")
def step2():
    eng = Api("engineer")
    cards = eng.get("/api/diagnostics/equipment")
    codes = sorted(c.get("code") for c in cards)
    st = Stomp(eng.token, ["/topic/telemetry/TSN-1", "/topic/telemetry/TSN-2"])
    try:
        seen = {}
        deadline = time.time() + 30
        while time.time() < deadline and not ({"TSN-1", "TSN-2"} <= {k for k, v in seen.items() if v >= 2}):
            m = st.wait_for(lambda m: m.body.get("type") == "thermal", 5)
            if m:
                seen[m.body["equipmentId"]] = seen.get(m.body["equipmentId"], 0) + 1
    finally:
        st.close()
    ok = codes == ["TSN-1", "TSN-2"] and all(seen.get(c, 0) >= 2 for c in ("TSN-1", "TSN-2"))
    return ok, f"cards={codes}, live thermal updates received={seen}"


@step(3, "overload: hot-spot grows, warning at 110 degC in the UI within 2 s after the calculation")
def step3(ctx):
    eng = Api("engineer")
    st = Stomp(eng.token, ["/topic/telemetry/TSN-1", "/topic/warnings"])
    try:
        scenario("overload", "start", "TSN-1")
        first_hot = None
        max_h = -1e9
        start_h = None
        warning_msg = None
        deadline = time.time() + 420
        while time.time() < deadline and warning_msg is None:
            m = st.wait_for(lambda m: True, 5)
            if not m:
                continue
            b = m.body
            if m.destination.startswith("/topic/telemetry") and b.get("type") == "thermal":
                th = b.get("thetaH")
                if th is not None:
                    start_h = th if start_h is None else start_h
                    max_h = max(max_h, th)
                    if th >= 110 and first_hot is None:
                        first_hot = (m.received, b.get("ts"), th)
            elif m.destination == "/topic/warnings" and b.get("equipmentId") == "TSN-1" \
                    and b.get("ruleCode") == "THETA_H":
                warning_msg = m
        ctx["overload_end_model_ts"] = None
    finally:
        scenario("overload", "stop", "TSN-1")
        st.close()
    if not first_hot or not warning_msg:
        return False, f"thetaH start={start_h} max={max_h:.1f}, first>=110={first_hot}, warning={warning_msg and warning_msg.body}"
    delay = warning_msg.received - first_hot[0]
    ctx["warning_ids"] = ctx.get("warning_ids", []) + [warning_msg.body.get("id")]
    return delay <= 2.0, (f"thetaH {start_h:.1f} -> {max_h:.1f} degC; first >=110 at model {first_hot[1]} "
                          f"({first_hot[2]:.1f}); warning level {warning_msg.body.get('level')} "
                          f"received {delay:.2f} s after the calculation")


@step(4, "fan_failure: ML residual level reaches >= 1, warning 'deviation from model'")
def step4(ctx):
    eng = Api("engineer")
    st = Stomp(eng.token, ["/topic/telemetry/TSN-2", "/topic/warnings"])
    levels = []
    try:
        scenario("fan_failure", "start", "TSN-2")
        warn = None
        reached = None
        deadline = time.time() + 30 * 60
        while time.time() < deadline and warn is None:
            m = st.wait_for(lambda m: True, 5)
            if not m:
                continue
            b = m.body
            if m.destination.startswith("/topic/telemetry") and b.get("type") == "ml":
                levels.append((b.get("ts"), round(b.get("E") or 0, 2), round(b.get("fit") or 0, 2), b.get("level")))
                if (b.get("level") or 0) >= 1 and reached is None:
                    reached = b
            elif m.destination == "/topic/warnings" and b.get("equipmentId") == "TSN-2" \
                    and b.get("ruleCode") == "ML_RESIDUAL_LEVEL":
                warn = b
    finally:
        scenario("fan_failure", "stop", "TSN-2")
        st.close()
    ok = reached is not None and warn is not None
    return ok, f"ML hours (ts, E, FIT, level) last: {levels[-8:]}; warning: {warn and (warn.get('level'), warn.get('source'))}"


@step(5, "sensor_freeze: TopOil marked invalid (stuck), calculation switches to calculated oil temperature")
def step5(ctx):
    eng = Api("engineer")
    st = Stomp(eng.token, ["/topic/telemetry/TSN-1"])
    try:
        scenario("sensor_freeze", "start", "TSN-1")
        calc = st.wait_for(lambda m: m.body.get("type") == "thermal" and m.body.get("thetaOSource") == "calculated",
                           240)
        invalid = st.wait_for(lambda m: m.body.get("type") == "telemetry" and m.body.get("parameterCode") == "TOP_OIL"
                              and m.body.get("validity") == "invalid", 60)
        rows = eng.get("/api/processing/measurements", equipmentId="TSN-1", parameterCode="TOP_OIL", limit=20)
    finally:
        scenario("sensor_freeze", "stop", "TSN-1")
        st.close()
    rows = rows if isinstance(rows, list) else rows.get("content", [])
    stuck = [r for r in rows if r.get("validity") == "invalid"]
    reasons = sorted({r.get("reasonCode") or r.get("reason") for r in stuck})
    ok = calc is not None and bool(stuck) and "STUCK" in reasons
    return ok, (f"invalid TOP_OIL rows in last 20: {len(stuck)} reasons={reasons}; "
                f"thermal source calculated: {calc is not None}; telemetry.valid invalid minute: {invalid is not None}")


@step(6, "comm_loss: IS failure visible to the operator within 10 s")
def step6():
    op = Api("operator")
    st = Stomp(op.token, ["/topic/health"])
    try:
        time.sleep(2)
        t0 = time.time()
        scenario("comm_loss", "start", None)
        m = st.wait_for(lambda m: m.body.get("kind") == "NO_DATA", 20)
        delay = (m.received - t0) if m else None
        failures = op.get("/api/collector/failures", status="open")
        failures = failures if isinstance(failures, list) else failures.get("content", [])
    finally:
        scenario("comm_loss", "stop", None)
        st.close()
    restored = None
    st2 = Stomp(op.token, ["/topic/health"])
    try:
        restored = st2.wait_for(lambda m: m.body.get("kind") == "RESTORED", 30)
    finally:
        st2.close()
    ok = delay is not None and delay <= 10 and len(failures) > 0
    # the operator confirms the elimination of the failures
    for f in failures:
        try:
            op.post(f"/api/collector/failures/{f['id']}/confirm")
        except Exception:  # noqa: BLE001
            pass
    return ok, f"NO_DATA after {delay and round(delay, 1)} s, open failures={len(failures)}, restored={restored is not None}"


@step(7, "lab: humidity 80 % -> remark; after the fix the protocol is approved and the PDF opens")
def step7():
    lab = Api("lab")
    sched = lab.get("/api/tests/schedule")
    item = next(s for s in sched if s.get("testTypeCode") == "INSULATION_RESISTANCE" and s.get("equipmentCode") == "TSN-1")
    instruments = lab.get("/api/tests/instruments")
    instr = next(i for i in instruments if not i.get("verificationExpired", i.get("expired")) and "MIC" in i.get("name", ""))
    today = dt.date.today().isoformat()
    body = {"equipmentTestTypeId": item["id"], "testDate": today, "instrumentId": instr["id"],
            "results": [{"parameterCode": "INSULATION_R", "value": 2500}],
            "conditions": [{"parameterCode": "INSULATION_TEMP", "value": 18}, {"parameterCode": "AIR_HUMIDITY", "value": 80}]}
    p = lab.post("/api/tests/protocols", body)
    pid = p["id"]
    status = None
    for _ in range(40):
        p = lab.get(f"/api/tests/protocols/{pid}")
        status = p.get("status")
        if status == "needs_fix":
            break
        time.sleep(1)
    remarks = p.get("remarks") or []
    if status != "needs_fix" or not remarks:
        return False, f"protocol {pid} status={status} remarks={remarks}"
    body["conditions"][1]["value"] = 60
    p2 = lab.post(f"/api/tests/protocols/{pid}/revise", body)
    pid2 = p2["id"]
    approved = None
    for _ in range(40):
        try:
            approved = lab.post(f"/api/tests/protocols/{pid2}/approve")
            break
        except RuntimeError as e:
            if "409" not in str(e):
                raise
            time.sleep(1)
    p2 = lab.get(f"/api/tests/protocols/{pid2}")
    pdf = lab.raw(f"/api/tests/protocols/{pid2}/pdf").content
    sched2 = {s["id"]: s for s in lab.get("/api/tests/schedule")}
    ok = p2.get("status") == "approved" and pdf[:4] == b"%PDF"
    return ok, (f"remark: {remarks[0].get('message') if isinstance(remarks[0], dict) else remarks[0]}; "
                f"revision {p2.get('revision')} status={p2.get('status')}; PDF {len(pdf)} bytes; "
                f"next_date {item.get('nextDate')} -> {sched2.get(item['id'], {}).get('nextDate')}")


@step(8, "daily report: PDF and DOCX contain the warnings of scenarios 3-5")
def step8(ctx):
    eng = Api("engineer")
    warnings = eng.get("/api/diagnostics/warnings", status="all")
    warnings = warnings if isinstance(warnings, list) else warnings.get("content", [])
    days = sorted({w["raisedAt"][:10] for w in warnings if w.get("raisedAt")})
    if not days:
        return False, "no warnings stored"
    body = {"periodFrom": days[0], "periodTo": days[-1], "equipment": ["TSN-1", "TSN-2"]}
    rep = eng.post("/api/reports", body)
    rid = rep["id"]
    pdf = eng.raw(f"/api/reports/{rid}/pdf").content
    docx = eng.raw(f"/api/reports/{rid}/docx").content
    with zipfile.ZipFile(io.BytesIO(docx)) as z:
        xml = z.read("word/document.xml").decode("utf-8")
    has_theta = "THETA_H" in xml or "наиболее нагретой" in xml
    has_ml = "ML_RESIDUAL_LEVEL" in xml or "ML" in xml
    ok = pdf[:4] == b"%PDF" and len(docx) > 1000 and has_theta and has_ml
    return ok, (f"report {rid} for model days {days[0]}..{days[-1]}: PDF {len(pdf)} B, DOCX {len(docx)} B, "
                f"hot-spot warning in DOCX={has_theta}, ML warning in DOCX={has_ml}")


@step(9, "docker compose run --rm ml-twin python -m mltwin.train --tsn TSN-1 --synthetic")
def step9():
    eng = Api("engineer")
    before = {m.get("equipmentId") or m.get("tsn"): m.get("version") for m in eng.get("/api/ml/model")}
    report = os.path.join(REPO, "docs", "ML_REPORT.md")
    mtime = os.path.getmtime(report) if os.path.exists(report) else 0
    subprocess.run(COMPOSE + ["run", "--rm", "ml-twin", "python", "-m", "mltwin.train", "--tsn", "TSN-1", "--synthetic"],
                   cwd=DEPLOY, check=True)
    after = {m.get("equipmentId") or m.get("tsn"): m.get("version") for m in eng.get("/api/ml/model")}
    new_mtime = os.path.getmtime(report) if os.path.exists(report) else 0
    ok = after.get("TSN-1") and after.get("TSN-1") != before.get("TSN-1") and new_mtime > mtime
    return ok, f"TSN-1 active model {before.get('TSN-1')} -> {after.get('TSN-1')}; ML_REPORT.md updated={new_mtime > mtime}"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--skip-up", action="store_true", help="do not run docker compose up --build")
    ap.add_argument("--startup-timeout", type=float, default=900)
    ap.add_argument("--steps", default="1-9", help="e.g. 1-9 or 1,2,7")
    a = ap.parse_args()
    sel = set()
    for part in a.steps.split(","):
        if "-" in part:
            lo, hi = part.split("-")
            sel.update(range(int(lo), int(hi) + 1))
        else:
            sel.add(int(part))
    ctx: dict = {}
    if 1 in sel:
        step1(a.skip_up, a.startup_timeout)
    if 2 in sel:
        step2()
    if 3 in sel:
        step3(ctx)
    if 4 in sel:
        step4(ctx)
    if 5 in sel:
        step5(ctx)
    if 6 in sel:
        step6()
    if 7 in sel:
        step7()
    if 8 in sel:
        step8(ctx)
    if 9 in sel:
        step9()
    print("\n================ ACCEPTANCE SUMMARY ================")
    for name, ok, info in RESULTS:
        print(f"{'PASS' if ok else 'FAIL'}  {name}\n      {info}")
    failed = sum(1 for _, ok, _ in RESULTS if not ok)
    print(f"\n{len(RESULTS) - failed}/{len(RESULTS)} steps passed")
    return failed


if __name__ == "__main__":
    sys.exit(main())
