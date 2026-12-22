"""Role-based browser smoke tests against a local Vite preview. No running plant services required."""
import copy
import json
import math
import os
import re
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from playwright.sync_api import expect, sync_playwright

BASE = "http://127.0.0.1:4173"
TS = "2026-07-10T09:30:00Z"
UNITS = [
    dict(code=f"TSN-{i}", name=f"Рабочий ТСН-{i} (10ВВТЭ-16000/10)", location=f"Блок {i}", status="in_service",
         thetaO=71.4, thetaH=96.7, V=0.93, L=4320000, remainingLifeH=108000, remainingLifePct=60, ts=TS,
         warningLevel=3, ml=dict(level=3 if i == 1 else 0, E=1.42 if i == 1 else 0.02, fit=0.79))
    for i in [1, 2]
]
WARNING = dict(id=17, equipmentId="TSN-1", source="ml", ruleCode="ML_RESIDUAL_LEVEL", status="active",
               raisedAt=TS, holdUntil="2026-07-10T21:30:00Z", level=3, value=3, setpoint=3)


# Deterministic Cobalt fixtures shared with the frontend unit tests (12 TSNs, watermark 12:00 MSK).
FIX = json.loads((Path(__file__).resolve().parent.parent / "frontend/src/pages/engineer/monitor/__fixtures__/monitor.json")
                 .read_text(encoding="utf-8"))
STEPS = [60, 300, 900, 1800, 3600, 7200, 14400, 21600, 43200, 86400]
ML_KEYS = {"ML_PREDICTED", "E", "ML_RESIDUAL_LEVEL", "ML_EXCEED_HOURS"}
STEP_KEYS = {"TAP_POS", "FANS_ON", "ML_RESIDUAL_LEVEL", "ML_EXCEED_HOURS"}


def iso(t):
    return t.strftime("%Y-%m-%dT%H:%M:%SZ")


def parse(ts):
    return datetime.strptime(ts, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)


STATS = {"TAP_POS": "last", "FANS_ON": "last", "ML_EXCEED_HOURS": "last", "L": "last", "REMAINING_LIFE": "last",
         "REMAINING_LIFE_PCT": "last", "ML_RESIDUAL_LEVEL": "max", "EVENT_COUNT": "count"}
UNITS_OF = {"TOP_OIL": "degC", "THETA_H": "degC", "AMBIENT": "degC", "THETA_O_CALC": "degC", "ML_PREDICTED": "degC", "E": "degC"}
ARCHIVE_FROM = parse("2026-07-01T00:00:00Z")
# T11: period B loses coverage — TSN-10 ML history starts on 09.07 08:00 MSK
ML_FROM = {"TSN-10": parse("2026-07-09T05:00:00Z")}
# T10 / Figure 3: hot spot of TSN-1 at 09:00–09:05 MSK is 94.3 °C on 10.07 and 85.8 °C on 09.07
FIG3 = {parse("2026-07-10T06:00:00Z"): 94.3, parse("2026-07-09T06:00:00Z"): 85.8}


def theta_h_minute(t):
    """Minute values of the TSN-1 hot spot shaped like Figure 3: a peak near 09:00 MSK, yesterday about 8 °C cooler there."""
    for start, v in FIG3.items():
        if start <= t < start + timedelta(minutes=5):
            return v
    day = parse("2026-07-10T03:00:00Z") if t >= parse("2026-07-10T00:00:00Z") else parse("2026-07-09T03:00:00Z")
    m = (t - day).total_seconds() / 60
    if day.day == 10:
        return 89.0 + 5.2 * math.exp(-(((m - 180) / 55) ** 2)) + 3.0 * math.exp(-(((m - 320) / 40) ** 2)) + 0.5 * math.sin(m / 9)
    return 86.4 + 2.8 * math.exp(-(((m - 110) / 30) ** 2)) + 5.5 * math.exp(-(((m - 340) / 35) ** 2)) - 0.8 * math.exp(-(((m - 180) / 25) ** 2)) \
        + 0.4 * math.sin(m / 8)


def pick_step(dur, max_points, key, requested=None):
    step = requested or next((s for s in STEPS if math.ceil(dur / s) <= max_points), STEPS[-1])
    return max(step, 3600) if key in ML_KEYS else step


def series_points(unit, key, start, end, max_points, requested=None):
    """Buckets of [start, end) aligned from start (ML: whole UTC hours, partial edge hours marked), with the fixture scenarios."""
    dur = (end - start).total_seconds()
    step = pick_step(dur, max_points, key, requested)
    base = unit["values"][key]["value"]
    last = parse(unit["lastSampleTs"]) + timedelta(minutes=1)
    eq = unit["equipmentId"]
    idx = int(eq.split("-")[1])
    sc = FIX["scenarios"]
    pts = []
    if key in ML_KEYS:
        t = start.replace(minute=0, second=0)
    else:
        t = start
    while t < end:
        nxt = t + timedelta(seconds=step)
        lo, hi = max(t, start), min(nxt, end)
        if key in ML_KEYS and (lo != t or hi != nxt):
            pts.append(dict(ts=iso(lo), to=iso(hi), value=None, quality="missing", edge=True))
            t = nxt
            continue
        x = (t - start).total_seconds() / max(dur, 1)
        v = None
        minutes = max(1, int((hi - lo).total_seconds() // 60))
        if key == "THETA_H" and eq == "TSN-1":
            vals = [theta_h_minute(lo + timedelta(minutes=i)) for i in range(minutes)]
            v = round(sum(vals) / len(vals), 2)
        elif key == "FANS_ON":
            v = 1 if (math.sin(x * 9 + idx) > -0.2) else 0
        elif base is not None and not isinstance(base, bool):
            if key in ("TAP_POS", "ML_RESIDUAL_LEVEL", "ML_EXCEED_HOURS"):
                v = max(0, round(base - (1 if x < 0.7 else 0) * (1 if base else 0)))
            elif key == "EVENT_COUNT":
                v = 1 if int(x * 97 + idx) % 17 == 0 else 0
            elif key == "L":
                v = round(base - (1 - x) * 1440, 0)
            elif key == "REMAINING_LIFE":
                v = round(base + (1 - x) * 24, 0)
            else:
                amp = max(abs(base) * 0.03, 0.2)
                v = round(base + amp * (math.sin(x * 12 + idx) * 0.6 + (x - 1) * 0.8), 2)
        quality = "valid" if v is not None else "missing"
        if t >= last or t < ARCHIVE_FROM or (key in ML_KEYS and t < ML_FROM.get(eq, ARCHIVE_FROM)):
            v, quality = None, "missing"
        for name in ("missingHour", "restored"):
            m = sc[name]
            if m["equipmentId"] == eq and m["key"] == key and parse(m["from"]) <= t < parse(m["to"]):
                v, quality = None, "missing" if name == "missingHour" else "restored"
        expected = 1 if key in ML_KEYS else minutes
        p = dict(ts=iso(lo), to=iso(hi), value=v, quality=quality, valid=0 if v is None else expected, expected=expected, invalid=0,
                 restored=expected if quality == "restored" else 0)
        if quality == "restored" and base is not None:
            p["restoredValue"] = round(base - 0.4, 2)
        if key in ML_KEYS:
            ver = sc["mlVersionChange"]
            p["modelVersion"] = ver["from"] if eq == ver["equipmentId"] and t < parse(ver["at"]) else "v7"
            if v is not None and key == "ML_PREDICTED":
                p.update(predicted=v, measured=round(v + 0.6 * math.sin(x * 7 + idx) + 0.4, 2))
            if v is not None and key == "E":
                p["E"] = v
                # FIT recorded per hour (CMP-02): TSN-1 changed it at midnight MSK; TSN-10's v6 hours recorded none
                if not (eq == ver["equipmentId"] and t < parse(ver["at"])):
                    p["fit"] = 0.85 if eq == "TSN-1" and t < parse("2026-07-09T21:00:00Z") else 0.79
            if v is not None and key == "ML_EXCEED_HOURS":
                p.update(exceedCount=v, windowSize=6, windowContinuous=True)
        if key in ("TAP_POS", "FANS_ON"):
            p["changeCount"] = 1 if v is not None and int(x * 40) % 9 == 0 else 0
        pts.append(p)
        t = nxt
    return step, pts


class Backend:
    def __init__(self):
        self.warning = WARNING.copy()
        self.sockets = {}
        self.fail_ack = False
        self.sql = []
        # Cobalt monitor endpoints
        self.mwarnings = copy.deepcopy(FIX["warnings"])
        self.ack_mode = None  # None | "conflict" | "timeout" | "forbidden"
        self.acks = []
        self.series_calls = []
        self.context_calls = []
        self.monitor_mode = False
        self.fail_keys = set()  # (windowId, key) pairs answered with a per-series error
        # ENG-03 recovery switches
        self.ws_down = False  # the socket is refused
        self.http_down = False  # monitor HTTP requests fail at the network level
        self.warnings_down = False  # the warning service is unavailable: unknown counts
        self.empty_fleet = False  # the authorized fleet is empty
        self.expired = False  # every request answers 401 (expired session)
        self.hold_snapshot = False  # snapshot requests wait until release()
        self.held = []
        self.all_sockets = []
        self.snapshot_calls = 0

    def monitor_rows(self, fields):
        rows = []
        for u in FIX["units"]:
            open_ = [w for w in self.mwarnings if w["equipmentId"] == u["equipmentId"] and w["status"] != "reset"]
            active = [w for w in open_ if w["status"] == "active"]
            rows.append(dict(equipmentId=u["equipmentId"], name=u["name"], location=u["location"], lastSampleTs=u["lastSampleTs"],
                             activeCount=len(active), acknowledgedCount=len(open_) - len(active),
                             maxActiveLevel=max((w["level"] for w in active), default=None),
                             values={f: u["values"][f] for f in fields}))
        return rows

    def release(self):
        held, self.held = self.held, []
        self.hold_snapshot = False
        for route, url, path in held:
            self.monitor(route, url, path)

    def drop_sockets(self):
        for socket in self.all_sockets:
            try:
                socket.close()
            except Exception:  # already closed
                pass
        self.all_sockets = []

    def monitor(self, route, url, path):
        q = parse_qs(url.query)
        if self.http_down:
            return route.abort("connectionrefused")
        if path == "/diagnostics/monitor/snapshot":
            if self.hold_snapshot:
                self.held.append((route, url, path))
                return None
            self.snapshot_calls += 1
            fields = [f for f in q.get("fields", [""])[0].split(",") if f]
            rows = [] if self.empty_fleet else self.monitor_rows(fields)
            if self.warnings_down:
                for r in rows:
                    r.update(activeCount=None, acknowledgedCount=None, maxActiveLevel=None)
            return route.fulfill(json=dict(revision="snap-1", serverTime=FIX["serverTime"], modelTo=FIX["modelTo"], total=len(rows),
                                           warningsAvailable=not self.warnings_down, eventHour=FIX["eventHour"], rows=rows))
        m = re.match(r"^/diagnostics/monitor/([^/]+)/(context|series)$", path)
        unit = next((u for u in FIX["units"] if m and u["equipmentId"] == m.group(1)), None)
        if not unit:
            return route.fulfill(status=404, json=dict(code="unknown_equipment", message="Нет такого ТСН"))
        if m.group(2) == "context":
            self.context_calls.append(unit["equipmentId"])
            open_ = [] if self.warnings_down else [
                w for w in self.mwarnings if w["equipmentId"] == unit["equipmentId"] and w["status"] != "reset"]
            rp = unit["values"]["RATED_POWER_MVA"]
            return route.fulfill(json=dict(
                equipmentId=unit["equipmentId"], name=unit["name"], location=unit["location"],
                ratedPower=dict(value=rp["value"], unit="MVA", source=rp["source"], effectiveFrom=rp["effectiveFrom"]),
                modelTo=FIX["modelTo"], lastSampleTs=unit["lastSampleTs"], extents=self.extents(unit), cadenceSeconds={},
                warningsAvailable=not self.warnings_down,
                activeCount=None if self.warnings_down else sum(w["status"] == "active" for w in open_),
                acknowledgedCount=None if self.warnings_down else sum(w["status"] == "acknowledged" for w in open_),
                warnings=open_, evidence={str(w["id"]): FIX["evidence"][str(w["id"])] for w in open_ if str(w["id"]) in FIX["evidence"]},
                nextCursor=None))
        body = route.request.post_data_json
        self.series_calls.append((unit["equipmentId"], body))
        out, errors = [], []
        for w in body["windows"]:
            a, b = parse(w["from"]), parse(w["to"])
            dur = (b - a).total_seconds()
            if b <= a or dur < 60 or dur > 31 * 86400 or b > parse(FIX["modelTo"]):
                return route.fulfill(status=422, json=dict(code="invalid_window", message="Недопустимый период", field="windows[].to",
                                                           correlationId="c-test"))
            if w.get("stepSeconds") and math.ceil(dur / w["stepSeconds"]) > w.get("maxPoints", 240):
                return route.fulfill(status=422, json=dict(code="too_many_points", message="Слишком много точек", field="stepSeconds",
                                                           correlationId="c-test"))
            for key in w["keys"]:
                if (w["id"], key) in self.fail_keys:
                    errors.append(dict(windowId=w["id"], key=key, code="data_unavailable", retryable=True))
                    continue
                step, pts = series_points(unit, key, a, b, w.get("maxPoints", 240), w.get("stepSeconds"))
                out.append(dict(windowId=w["id"], key=key, unit=UNITS_OF.get(key, ""), source=unit["values"][key]["source"],
                                stat=STATS.get(key, "mean"), stepSeconds=float(step), **{"from": w["from"]}, to=w["to"], points=pts,
                                reason=None))
        return route.fulfill(json=dict(equipmentId=unit["equipmentId"], series=out, errors=errors))

    def extents(self, unit):
        last = iso(parse(unit["lastSampleTs"]) + timedelta(minutes=1))
        ml_to = iso(parse(unit["lastSampleTs"]).replace(minute=0) + timedelta(hours=1))
        out = {}
        for key in unit["values"]:
            if key == "RATED_POWER_MVA":
                continue
            if key in ML_KEYS:
                out[key] = {"from": iso(ML_FROM.get(unit["equipmentId"], ARCHIVE_FROM)), "to": ml_to}
            else:
                out[key] = {"from": iso(ARCHIVE_FROM), "to": last}
        return out

    def monitor_ack(self, route, wid, query):
        w = next((x for x in self.mwarnings if x["id"] == wid), None)
        self.acks.append((wid, query.get("expectedLevel", [None])[0]))
        if self.ack_mode == "timeout":
            return route.abort("timedout")
        if self.ack_mode == "forbidden":
            return route.fulfill(status=403, json=dict(message="Недостаточно прав"))
        if not w or self.ack_mode == "conflict" or str(w["level"]) != query.get("expectedLevel", [""])[0]:
            return route.fulfill(status=409, json=dict(message="Состояние изменилось"))
        if w["status"] == "active":  # a repeated acknowledgement keeps the original author and time
            w.update(status="acknowledged", ackUser="engineer", ackAt="2026-07-10T09:00:05Z")
        return route.fulfill(json=w)

    def escalate_monitor(self, wid, level):
        w = next(x for x in self.mwarnings if x["id"] == wid)
        w.update(status="active", level=level, value=level, ackUser=None, ackAt=None)
        socket, sub = self.sockets["/topic/warnings"]
        socket.send(f"MESSAGE\ndestination:/topic/warnings\nsubscription:{sub}\nmessage-id:2\n\n" + json.dumps(w) + "\0")

    def rest(self, route):
        url = urlparse(route.request.url)
        path = url.path.removeprefix("/api")
        data = []
        if self.expired and path != "/auth/login":
            return route.fulfill(status=401, json=dict(message="Сеанс истёк"))
        if path.startswith("/diagnostics/monitor/"):
            return self.monitor(route, url, path)
        m = re.match(r"^/diagnostics/warnings/(\d+)/ack$", path)
        if m and self.monitor_mode:
            return self.monitor_ack(route, int(m.group(1)), parse_qs(url.query))
        if path == "/auth/login":
            role = route.request.post_data_json["login"]
            data = dict(token="test", user=dict(login=role, role=role.upper(), fullName="Сидоров К. П. (электроцех)"))
        elif path == "/diagnostics/warnings":
            if parse_qs(url.query)["status"] == ["open"] and self.warning["status"] != "reset":
                data = [self.warning]
        elif path == "/diagnostics/warnings/17/ack":
            assert parse_qs(url.query)["expectedLevel"] == [str(self.warning["level"])]
            if self.fail_ack:
                return route.fulfill(status=409, json={"message": "Состояние изменилось"})
            self.warning.update(status="acknowledged", ackUser="engineer", ackAt=TS)
            data = self.warning
        elif path.endswith("/equipment"):
            data = UNITS
        elif "/thermal/" in path:
            data = dict(points=[dict(ts=f"2026-07-10T0{i}:00:00Z", thetaH=85 + i, topOil=65 + i) for i in range(10)])
        elif path == "/collector/channels":
            data = [dict(channelId=i, equipmentCode=u["code"], parameterCode="TOP_OIL", parameterName="Масло",
                         status="ok" if i else "late", lastValue=67 + i, unit="degC", ageSeconds=2 if i else 300)
                    for i, u in enumerate(UNITS)]
        elif path == "/tests/schedule":
            data = [dict(id=i, equipmentCode=u["code"], nextDate="2026-07-20", daysLeft=5 if i else -2,
                         testTypeName="Испытание изоляции", periodMonths=12) for i, u in enumerate(UNITS)]
        elif path == "/tests/protocols":
            data = [dict(id=i, equipmentCode=u["code"], status="approved" if i else "needs_fix",
                         testDate="2026-07-01", number=f"И-{i}") for i, u in enumerate(UNITS)]
        elif path == "/admin/sql/tables":
            data = dict(database="monitoring", pgAdminUrl="", tables=[
                dict(name="equipment", description="Единицы оборудования",
                     columns=[dict(name=k, type=t) for k, t in [("id", "integer"), ("code", "text"), ("name", "text")]])])
        elif path == "/admin/sql/query":
            self.sql.append(route.request.post_data_json["sql"])
            if self.sql[-1].startswith("DELETE"):
                return route.fulfill(status=400, json=dict(message="Допустим один SELECT"))
            data = dict(table="equipment", columns=["id", "code", "name"],
                        rows=[[str(i+1), u["code"], u["name"]] for i, u in enumerate(UNITS)], truncated=False)
        return route.fulfill(json=data)

    def ws(self, socket):
        self.all_sockets.append(socket)
        down = self.ws_down  # a socket opened while the broker is down never gets CONNECTED (closed by drop_sockets)

        def receive(msg):
            text = msg.decode() if isinstance(msg, bytes) else msg
            if text.startswith("CONNECT") and not down:
                socket.send("CONNECTED\nversion:1.2\nheart-beat:0,0\n\n\0")
            if text.startswith("SUBSCRIBE"):
                headers = dict(line.split(":", 1) for line in text.splitlines() if ":" in line)
                self.sockets[headers["destination"]] = (socket, headers["id"])

        socket.on_message(receive)

    def escalate(self):
        self.warning = dict(WARNING, level=4, value=4)
        socket, sub = self.sockets["/topic/warnings"]
        socket.send(f"MESSAGE\ndestination:/topic/warnings\nsubscription:{sub}\nmessage-id:1\n\n"
                    + json.dumps(self.warning) + "\0")


def rows_of(page):
    return page.locator("[data-testid^=fleet-row-]")


def first_codes(page, n=6):
    return [rows_of(page).nth(i).get_attribute("data-code") for i in range(n)]


def wait_plots(page, n=18):
    page.wait_for_function(f"() => document.querySelectorAll('.cb-plot svg').length >= {n}")


def type_minute(page, selector, value):
    field = page.locator(selector)
    field.click()
    field.fill(value)
    field.press("Enter")


def exact_period(page, start, end, dialog="period-dialog"):
    page.get_by_test_id(dialog).get_by_role("radio", name="Точный период").click()
    type_minute(page, "#period-from", start)
    type_minute(page, "#period-to", end)


def open_expanded(page, key):
    page.get_by_test_id(f"plot-{key}").locator(".cb-plot-open").click()
    expect(page.get_by_test_id("expanded-plot")).to_be_visible()
    page.wait_for_function("() => !document.querySelector('.cb-xmodal[class*=zoom-]')")  # opening animation done


def pin_bucket(page, steps):
    overlay = page.get_by_test_id("xplot-overlay")
    overlay.focus()
    overlay.press("Home")
    for _ in range(steps):
        overlay.press("ArrowRight")
    overlay.press("Enter")
    expect(page.get_by_test_id("pin-label")).to_be_visible()


def windows_of(api, expanded=False):
    """Windows of the last overview request, or of the last expanded-chart request (1,200-point budget)."""
    for _, body in reversed(api.series_calls):
        if expanded == any(w.get("maxPoints") == 1200 for w in body["windows"]):
            return {w["id"]: w for w in body["windows"]}
    raise AssertionError("no matching series request")


def check_period_exact(page, api):
    """T08 · exact period 06:00–12:00 MSK: validation, one UTC query, only 06:00…11:59 buckets (any browser timezone)."""
    wait_plots(page)
    calls = len(api.series_calls)
    page.get_by_test_id("period-menu").click()
    page.get_by_role("menuitem", name="Точный период…").click()
    error = page.get_by_test_id("period-error")
    exact_period(page, "10.07.2026 12:00", "10.07.2026 06:00")
    expect(error).to_have_text("Конец периода должен быть позже начала")
    expect(page.get_by_test_id("period-dialog-ok")).to_be_disabled()
    type_minute(page, "#period-to", "10.07.2026 13:00")
    expect(error).to_contain_text("Конец периода не может быть позже последних данных модели")
    type_minute(page, "#period-from", "01.06.2026 00:00")
    type_minute(page, "#period-to", "10.07.2026 00:00")
    expect(error).to_have_text("Период должен быть не длиннее 31 суток")
    page.get_by_role("button", name="Отмена").click()  # cancel leaves the charts untouched
    assert len(api.series_calls) == calls and page.get_by_test_id("history").count() == 0
    page.get_by_test_id("period-menu").click()
    page.get_by_role("menuitem", name="Точный период…").click()
    exact_period(page, "10.07.2026 06:00", "10.07.2026 12:00")
    expect(error).to_have_text("Длительность 6 ч")
    page.get_by_test_id("period-dialog-ok").click()
    expect(page.get_by_test_id("history")).to_contain_text("10.07.2026 06:00 МСК – 10.07.2026 12:00 МСК")
    wait_plots(page)
    a = windows_of(api)["A"]
    assert (a["from"], a["to"]) == ("2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z"), a
    open_expanded(page, "THETA_H")
    expect(page.get_by_test_id("xplot-period")).to_contain_text("10.07.2026")
    expect(page.get_by_test_id("xplot-step")).to_contain_text("Шаг 1 мин")
    page.get_by_test_id("show-values").click()
    rows = page.get_by_test_id("values-table").locator("tbody tr")
    expect(rows).to_have_count(360)
    first, last = rows.first.locator("td").first.inner_text(), rows.last.locator("td").first.inner_text()
    assert first.startswith("10.07.2026 06:00") or first.startswith("06:00"), first
    assert "11:59" in last and "05:59" not in first, last
    page.get_by_role("button", name="Закрыть").click()
    page.get_by_test_id("history").get_by_role("button", name="К текущим данным").click()
    expect(page.get_by_test_id("history")).to_have_count(0)


def check_investigation(page, api):
    """T08–T11, T16 retry and T18 basics on the expanded chart (Figure 3)."""
    shots = os.getenv("GUI_SCREENSHOTS")
    page.set_viewport_size(dict(width=1440, height=1000))
    check_period_exact(page, api)

    # T09 · global live 6 h, fixed week on V; global 12 h keeps V; zoom V; relink
    page.get_by_role("button", name="6 ч", exact=True).click()
    wait_plots(page)
    open_expanded(page, "V")
    page.get_by_test_id("own-period").click()
    exact_period(page, "03.07.2026 12:00", "10.07.2026 12:00")
    page.get_by_test_id("period-dialog-ok").click()
    expect(page.get_by_test_id("local-chip")).to_be_visible()
    expect(page.get_by_test_id("xplot-period")).to_contain_text("03.07.2026")
    page.get_by_role("button", name="Закрыть").click()
    expect(page.get_by_test_id("overrides-note")).to_contain_text("Свой период у 1 графика")
    page.get_by_role("button", name="12 ч", exact=True).click()
    wait_plots(page)
    expect(page.get_by_test_id("local-V")).to_contain_text("03.07.2026 12:00 – 10.07.2026 12:00 МСК")
    ws = windows_of(api)
    assert (ws["A"]["from"], ws["A"]["to"]) == ("2026-07-09T21:00:00Z", "2026-07-10T09:00:00Z") and "V" not in ws["A"]["keys"], ws
    local = [w for w in ws.values() if w["keys"] == ["V"]]
    assert len(local) == 1 and (local[0]["from"], local[0]["to"]) == ("2026-07-03T09:00:00Z", "2026-07-10T09:00:00Z"), ws
    expect(page.get_by_test_id("model-time")).to_have_text("10.07.2026 · 12:00 МСК")  # table stays current
    if shots:
        page.locator("#trends").screenshot(path=Path(shots) / "cobalt-overview-local-1440.png")
    open_expanded(page, "V")
    box = page.get_by_test_id("xplot-overlay").bounding_box()
    page.mouse.move(box["x"] + box["width"] * 0.5, box["y"] + box["height"] / 2)
    page.mouse.down()
    page.mouse.move(box["x"] + box["width"] * 0.7, box["y"] + box["height"] / 2, steps=5)
    page.mouse.up()
    expect(page.get_by_test_id("zoom-back")).to_be_enabled()
    expect(page.get_by_test_id("xplot-period")).not_to_contain_text("03.07.2026")
    page.get_by_test_id("zoom-back").click()
    expect(page.get_by_test_id("xplot-period")).to_contain_text("03.07.2026")
    page.get_by_test_id("relink").click()
    expect(page.get_by_test_id("own-period")).to_be_visible()
    page.get_by_role("button", name="Закрыть").click()
    expect(page.get_by_test_id("overrides-note")).to_have_count(0)
    wait_plots(page)
    ws = windows_of(api)
    assert list(ws) == ["A"] and "V" in ws["A"]["keys"] and ws["A"]["from"] == "2026-07-09T21:00:00Z", ws

    # T10 · Figure 3: THETA_H local 06:00–12:00, B «На сутки раньше», step 5 min, cursor pinned at 09:00
    open_expanded(page, "THETA_H")
    page.get_by_test_id("own-period").click()
    exact_period(page, "10.07.2026 06:00", "10.07.2026 12:00")
    page.get_by_test_id("period-dialog-ok").click()
    page.get_by_test_id("xplot-compare").click()
    page.get_by_role("menuitem", name="На сутки раньше").click()
    page.get_by_test_id("xplot-step").click()
    page.get_by_role("menuitem", name="5 мин", exact=True).click()
    expect(page.get_by_test_id("xplot-step")).to_contain_text("Шаг 5 мин")
    pin_bucket(page, 36)
    expect(page.get_by_test_id("pin-label")).to_contain_text("Курсор закреплён +03:00")
    expect(page.get_by_test_id("read-A")).to_contain_text("10.07.2026 09:00–09:05 МСК")
    expect(page.get_by_test_id("read-B")).to_contain_text("09.07.2026 09:00–09:05 МСК")
    expect(page.get_by_test_id("value-A")).to_have_text("94,3\u00a0°C")
    expect(page.get_by_test_id("value-B")).to_have_text("85,8\u00a0°C")
    expect(page.get_by_test_id("delta")).to_contain_text("+8,5\u00a0°C")
    expect(page.get_by_test_id("read-A")).to_contain_text("5 из 5 минут")
    expect(page.get_by_test_id("xplot-intervals")).to_contain_text("A 10.07.2026 06:00–12:00 МСК")
    expect(page.get_by_test_id("xplot-intervals")).to_contain_text("B 09.07.2026 06:00–12:00 МСК")
    ws = windows_of(api, True)
    assert ws["B"]["compareTo"] == "A" and ws["B"]["stepSeconds"] == ws["A"]["stepSeconds"] == 300, ws
    assert (ws["B"]["from"], ws["B"]["to"]) == ("2026-07-09T03:00:00Z", "2026-07-09T09:00:00Z"), ws
    if shots:
        page.screenshot(path=Path(shots) / "cobalt-expanded-compare-1440.png")
    for width in (390, 768, 1280, 1440):
        page.set_viewport_size(dict(width=width, height=1300 if width == 390 else 1000))
        page.wait_for_function("document.documentElement.scrollWidth <= window.innerWidth")
        overflow = page.evaluate("() => { const c = document.querySelector('.cb-xmodal .ant-modal-content'); return c.scrollWidth - c.clientWidth; }")
        assert overflow <= 1, (width, overflow)
        if shots and width == 390:
            page.wait_for_timeout(400)  # let the chart and the full-screen layout settle
            page.screenshot(path=Path(shots) / "cobalt-expanded-compare-390.png")
    page.set_viewport_size(dict(width=1440, height=1000))
    # Escape releases the cursor first; the chart stays open
    page.get_by_test_id("xplot-overlay").press("Escape")
    expect(page.get_by_test_id("pin-label")).to_have_count(0)
    expect(page.get_by_test_id("expanded-plot")).to_be_visible()
    # previous period and a custom start: B always lasts as long as A
    page.get_by_test_id("xplot-compare").click()
    page.get_by_role("menuitem", name="Предыдущий период").click()
    expect(page.get_by_test_id("xplot-intervals")).to_contain_text("B 10.07.2026 00:00–06:00 МСК")
    page.get_by_test_id("xplot-compare").click()
    page.get_by_role("menuitem", name="Выбрать начало B…").click()
    type_minute(page, "#compare-from", "08.07.2026 06:00")
    expect(page.get_by_test_id("compare-end")).to_contain_text("08.07.2026 12:00")
    page.get_by_test_id("compare-start-dialog-ok").click()
    expect(page.get_by_test_id("xplot-intervals")).to_contain_text("B 08.07.2026 06:00–12:00 МСК")
    ws = windows_of(api, True)
    assert (ws["B"]["from"], ws["B"]["to"]) == ("2026-07-08T03:00:00Z", "2026-07-08T09:00:00Z"), ws
    page.get_by_test_id("xplot-compare").click()
    page.get_by_role("menuitem", name="Убрать сравнение").click()
    expect(page.get_by_test_id("read-B")).to_have_count(0)
    expect(page.get_by_test_id("xplot-period")).to_contain_text("10.07.2026")
    expect(page.get_by_test_id("xplot-period")).to_contain_text("06:00")
    page.get_by_test_id("relink").click()
    page.get_by_role("button", name="Закрыть").click()
    expect(page.locator(":focus")).to_have_class("cb-plot-open")  # focus returns to the opened chart

    # T11 · TSN-10 ML: no B coverage before 09.07 08:00, v6 → v7 at 10.07 06:00, unaligned custom B
    search = page.get_by_label("Найти ТСН по номеру, наименованию или месту")
    search.fill("ТСН-10")
    page.get_by_test_id("fleet-row-TSN-10").locator(".eq-btn").click()
    search.fill("")
    expect(page.get_by_test_id("trend-title")).to_have_text("Параметры ТСН-10")
    wait_plots(page)
    open_expanded(page, "ML_PREDICTED")
    page.get_by_test_id("own-period").click()
    exact_period(page, "10.07.2026 05:00", "10.07.2026 12:00")
    page.get_by_test_id("period-dialog-ok").click()
    page.get_by_test_id("xplot-compare").click()
    page.get_by_role("menuitem", name="На сутки раньше").click()
    expect(page.get_by_test_id("xplot-step")).to_contain_text("Шаг 1 ч")
    expect(page.get_by_test_id("version-note")).to_contain_text("v6 → v7")
    ws = windows_of(api, True)
    assert ws["A"]["stepSeconds"] == 3600 and ws["A"]["from"] == "2026-07-10T02:00:00Z", ws
    assert ws["B"]["from"] == "2026-07-09T02:00:00Z" and ws["B"]["stepSeconds"] == 3600, ws
    pin_bucket(page, 0)  # 05:00: B has no ML history yet
    expect(page.get_by_test_id("value-A")).not_to_have_text("—")
    expect(page.get_by_test_id("value-B")).to_have_text("—")
    expect(page.get_by_test_id("delta-reason")).to_be_visible()
    for _ in range(4):  # 09:00: A is v7, B is v6
        page.get_by_test_id("xplot-overlay").press("ArrowRight")
    expect(page.get_by_test_id("read-A")).to_contain_text("10.07.2026 09:00–10:00 МСК")
    expect(page.get_by_test_id("delta-reason")).to_contain_text("v7 в A и v6 в B")
    page.get_by_test_id("show-values").click()
    first = page.get_by_test_id("values-table").locator("tbody tr").first
    expect(first).to_contain_text("—")  # the B gap stays a gap
    page.get_by_test_id("show-values").click()
    page.get_by_test_id("xplot-compare").click()
    page.get_by_role("menuitem", name="Выбрать начало B…").click()
    type_minute(page, "#compare-from", "09.07.2026 08:30")
    page.get_by_test_id("compare-start-dialog-ok").click()
    expect(page.get_by_test_id("delta-reason")).to_contain_text("Выровняйте по часам")
    assert windows_of(api, True)["B"]["from"] == "2026-07-09T05:30:00Z", windows_of(api, True)
    page.get_by_test_id("delta").get_by_role("button", name="Выровнять по часам").click()
    expect(page.get_by_test_id("xplot-intervals")).to_contain_text("B 09.07.2026 08:00")
    page.get_by_test_id("relink").click()
    page.get_by_role("button", name="Закрыть").click()

    # T16 · only one chart fails; «Повторить» re-requests that series alone
    api.fail_keys = {("A", "K")}
    page.get_by_role("button", name="24 ч", exact=True).click()
    expect(page.get_by_test_id("failed-K")).to_contain_text("Не удалось загрузить")
    expect(page.get_by_test_id("val-K")).to_have_text("—")
    expect(page.locator("[data-testid^=failed-]")).to_have_count(1)
    api.fail_keys = set()
    calls = len(api.series_calls)
    page.get_by_test_id("failed-K").get_by_role("button", name=re.compile("Повторить")).click()
    expect(page.get_by_test_id("failed-K")).to_have_count(0)
    retry = api.series_calls[calls][1]["windows"]
    assert len(api.series_calls) == calls + 1 and [(w["id"], w["keys"]) for w in retry] == [("A", ["K"])], retry
    expect(page.get_by_test_id("val-K")).not_to_have_text("—")
    check_fit_guides(page, api)


def check_fit_guides(page, api):
    """CMP-02 · ±FIT guides come only from the FIT recorded for each hour; hours without one get no guide."""
    page.get_by_role("button", name="24 ч", exact=True).click()
    wait_plots(page)
    open_expanded(page, "E")
    note = page.get_by_test_id("fit-note")
    expect(note).to_contain_text("значение, записанное за каждый час модели")
    expect(note).to_contain_text("Нет записанного FIT за 18 ч")  # TSN-10: v6 hours recorded no FIT
    assert note.get_attribute("data-fit-known") == "6", note.get_attribute("data-fit-known")
    page.get_by_role("button", name="Закрыть").click()
    search = page.get_by_label("Найти ТСН по номеру, наименованию или месту")
    search.fill("ТСН-1 ")
    page.get_by_test_id("fleet-row-TSN-1").locator(".eq-btn").click()
    search.fill("")
    expect(page.get_by_test_id("trend-title")).to_have_text("Параметры ТСН-1")
    wait_plots(page)
    open_expanded(page, "E")
    expect(note).to_contain_text("0,79–0,85")  # the recorded FIT changed at midnight MSK; no current threshold back-filled
    page.get_by_role("button", name="Закрыть").click()


def check_recovery(page, api):
    """ENG-03 / TAB-04 · first-load skeleton, socket down, both channels down, reconnect, warnings unknown, empty fleet, expired session."""
    conn = page.get_by_test_id("connection")
    table = page.locator(".cb-table")
    strip = page.get_by_test_id("warning-strip")
    page.set_viewport_size(dict(width=1440, height=1000))
    # first load: skeleton rows with the page's dimensions and no fictitious status, then the real rows
    api.hold_snapshot = True
    page.reload(wait_until="domcontentloaded")  # the held snapshot request would keep the load event waiting
    expect(page.get_by_test_id("trend-skeleton")).to_be_visible()
    expect(table.locator("tbody tr[aria-hidden=true]")).to_have_count(6)
    expect(table).not_to_contain_text("В норме")
    skeleton_height = table.bounding_box()["height"]
    api.release()
    expect(rows_of(page)).to_have_count(6)
    wait_plots(page)
    assert abs(table.bounding_box()["height"] - skeleton_height) < 0.25 * skeleton_height, (skeleton_height, table.bounding_box())
    expect(conn).to_have_text("На связи")
    expect(table).to_contain_text("В норме")

    # socket down, HTTP still answers: «Обновление по запросу», polling continues
    api.ws_down = True
    api.drop_sockets()
    expect(conn).to_have_text("Обновление по запросу")
    polls = api.snapshot_calls
    expect(page.get_by_test_id("transport-note")).to_have_count(0)
    page.wait_for_timeout(16000)
    assert api.snapshot_calls > polls, (polls, api.snapshot_calls)
    expect(strip).to_contain_text("ТСН-1 · Температура масла")

    # both down: last readings stay with their times, «Нет связи», never «В норме», acknowledgement disabled
    api.http_down = True
    expect(conn).to_have_text("Нет связи", timeout=20000)
    note = page.get_by_test_id("transport-note")
    expect(note).to_contain_text("Показаны последние полученные данные: время модели 10.07.2026 · 12:00 МСК, обновлено в")
    expect(page.get_by_test_id("last-success")).to_contain_text("Обновлено в")
    expect(rows_of(page)).to_have_count(6)
    expect(page.get_by_test_id("fleet-row-TSN-1")).to_contain_text("71,4")
    expect(table).not_to_contain_text("В норме")
    expect(table).to_contain_text("Нет связи")
    expect(strip).to_contain_text("Состояние предупреждений неизвестно")
    expect(page.get_by_test_id("stale-warnings")).to_contain_text("Последние известные: 2 активных")
    expect(page.get_by_test_id("stale-warnings")).to_contain_text("устарело")
    expect(strip.get_by_role("button", name="Квитировать")).to_have_count(0)

    # reconnect: snapshot, context and live trends are re-read before «На связи»
    calls = (api.snapshot_calls, len(api.context_calls), len(api.series_calls))
    api.http_down = False
    api.ws_down = False
    api.drop_sockets()  # the pending socket closes; the client reconnects
    expect(conn).to_have_text("На связи", timeout=20000)
    expect(page.get_by_test_id("transport-note")).to_have_count(0)
    assert api.snapshot_calls > calls[0] and len(api.context_calls) > calls[1] and len(api.series_calls) > calls[2], calls
    expect(table).to_contain_text("В норме")
    expect(strip.get_by_role("button", name="Квитировать", exact=True)).to_be_enabled()

    # warning service unavailable: unknown counts and statuses, last known warnings stale, no acknowledgement
    api.warnings_down = True
    expect(strip).to_contain_text("Состояние предупреждений неизвестно", timeout=20000)
    expect(page.get_by_test_id("tab-active")).to_contain_text("—", timeout=20000)
    expect(page.get_by_test_id("stale-warnings")).to_contain_text("устарело")
    strip.get_by_role("button", name="Показать (2)").click()
    expect(strip.locator(".cb-strip-list")).to_contain_text("Устарело")
    expect(strip.get_by_role("button", name="Квитировать")).to_have_count(0)
    expect(page.get_by_test_id("fleet-row-TSN-1")).to_contain_text("Неизвестно")
    expect(table).not_to_contain_text("В норме")
    expect(page.get_by_text("Состояние предупреждений неизвестно").first).to_be_visible()
    api.warnings_down = False

    # empty authorized fleet
    api.empty_fleet = True
    page.reload()
    expect(table).to_contain_text("Нет доступных ТСН")
    expect(page.get_by_test_id("tab-all")).to_contain_text("0")
    expect(page.locator("#trends")).to_have_count(0)
    expect(page.locator(".cb-cobalt, .cobalt")).not_to_contain_text("В норме")
    api.empty_fleet = False

    # expired session: the normal login flow, protected data gone with the page
    page.reload()
    expect(rows_of(page)).to_have_count(6)
    api.expired = True
    page.get_by_role("button", name="24 ч", exact=True).click()
    page.wait_for_url(re.compile(r"/login\?expired=1"), timeout=20000)
    expect(page.locator(".cobalt")).to_have_count(0)
    expect(page.get_by_text("ТСН-1", exact=True)).to_have_count(0)
    api.expired = False


def check_cobalt(page, api):
    """Cobalt «Мониторинг ТСН» (T01, T04–T07, T14–T15) against the deterministic monitor fixtures."""
    text = page.get_by_text
    ack = page.get_by_role("button", name="Квитировать", exact=True)
    strip = page.get_by_test_id("warning-strip")
    title = page.get_by_test_id("trend-title")
    expect(page.get_by_role("heading", name="Мониторинг ТСН")).to_be_visible()
    expect(page.get_by_test_id("model-time")).to_have_text("10.07.2026 · 12:00 МСК")
    # T01 · clean account: six rows, four optional columns, all 18 plots, first unit selected
    expect(rows_of(page)).to_have_count(6)
    expect(page.locator(".cb-table thead .th-sort")).to_have_count(6)
    expect(page.locator("[data-testid^=plot-]")).to_have_count(18)
    expect(title).to_have_text("Параметры ТСН-1")
    expect(page.get_by_test_id("tab-all")).to_contain_text("12")
    expect(page.get_by_test_id("tab-active")).to_contain_text("3")
    expect(page.get_by_test_id("tab-acknowledged")).to_contain_text("1")
    expect(text("1–6 из 12", exact=True)).to_be_visible()
    expect(page.get_by_test_id("view-menu")).to_contain_text("Обзор")
    check_layout(page, "cobalt", widths=(390, 768, 1280, 1440))
    page.set_viewport_size(dict(width=1440, height=1000))
    # series: ONE batched request with every visible plot
    page.wait_for_function("() => document.querySelectorAll('.cb-plot svg').length >= 18")
    eq, body = api.series_calls[-1]
    assert eq == "TSN-1" and len(body["windows"]) == 1 and len(body["windows"][0]["keys"]) == 18, body
    assert body["windows"][0]["to"] == "2026-07-10T09:00:00Z" and body["windows"][0]["from"] == "2026-07-09T09:00:00Z", body

    # T01 · select TSN-10 from page two: header, strip and readings belong to TSN-10, no page jump
    page.get_by_role("button", name="Следующая страница").click()
    expect(text("7–12 из 12", exact=True)).to_be_visible()
    page.get_by_test_id("fleet-row-TSN-10").locator(".eq-btn").click()
    expect(title).to_have_text("Параметры ТСН-10")
    expect(strip).to_contain_text("ТСН-10")
    expect(strip).to_contain_text("Нет активных предупреждений")
    expect(page.get_by_test_id("fleet-row-TSN-10")).to_have_class("sel")
    expect(text("7–12 из 12", exact=True)).to_be_visible()
    page.wait_for_function("() => document.querySelectorAll('.cb-plot svg').length >= 18")
    assert api.series_calls[-1][0] == "TSN-10" and api.context_calls[-1] == "TSN-10"
    expect(page.get_by_test_id("announcer")).to_contain_text("Выбран ТСН-10")

    # T05 · sorting the whole snapshot; selection kept; stale and missing last
    page.locator(".th-sort[data-sort=THETA_H]").click()
    expect(text("1–6 из 12", exact=True)).to_be_visible()
    assert first_codes(page, 2) == ["TSN-11", "TSN-2"], first_codes(page, 2)
    expect(page.locator("th[aria-sort]")).to_have_count(1)
    expect(page.locator("th[aria-sort=descending] .th-sort")).to_contain_text("Горячая точка")
    expect(page.get_by_test_id("offpage")).to_contain_text("ТСН-10 вне текущей страницы")
    expect(title).to_have_text("Параметры ТСН-10")
    page.get_by_test_id("offpage").get_by_role("button", name="Показать").click()
    expect(page.get_by_test_id("fleet-row-TSN-10")).to_be_visible()
    assert [rows_of(page).nth(i).get_attribute("data-code") for i in (4, 5)] == ["TSN-12", "TSN-7"]
    page.locator(".th-sort[data-sort=THETA_H]").click()  # ascending: stale and missing still last
    page.get_by_role("button", name="Следующая страница").click()
    assert [rows_of(page).nth(i).get_attribute("data-code") for i in (3, 4, 5)] == ["TSN-11", "TSN-12", "TSN-7"]
    # T06 · status then oil (Shift), third key refused
    page.locator(".th-sort[data-sort=status]").click()
    page.locator(".th-sort[data-sort=TOP_OIL]").click(modifiers=["Shift"])
    assert first_codes(page, 4) == ["TSN-1", "TSN-3", "TSN-9", "TSN-5"], first_codes(page, 4)
    expect(page.locator("th.sorted .prio")).to_have_count(2)
    page.locator(".th-sort[data-sort=THETA_H]").click(modifiers=["Shift"])
    expect(text("Можно выбрать два поля")).to_be_visible()
    expect(page.get_by_role("group", name="Порядок сортировки")).to_be_visible()
    page.keyboard.press("Escape")
    page.get_by_label("Найти ТСН по номеру, наименованию или месту").fill("ТСН-2")
    expect(rows_of(page)).to_have_count(1)
    expect(page.get_by_test_id("found")).to_have_text("Найдено 1 из 12")
    page.get_by_role("button", name="Сбросить фильтры").first.click()
    expect(rows_of(page)).to_have_count(6)
    expect(title).to_have_text("Параметры ТСН-10")

    # T04 · source hints: focus and Escape, no sort side effect
    hint = page.get_by_role("button", name="Источник параметра Масло").first
    hint.focus()
    expect(page.locator(".src-hint-tip")).to_contain_text("Данные из АСУ ТП")
    page.keyboard.press("Escape")
    expect(page.locator(".src-hint-tip")).to_have_count(0)
    hint.click()
    expect(page.locator(".src-hint-tip")).to_contain_text("Температура верхних слоёв масла")
    page.mouse.click(5, 5)
    expect(page.locator(".src-hint-tip")).to_have_count(0)
    assert first_codes(page, 1) == ["TSN-1"]
    search = page.get_by_label("Найти ТСН по номеру, наименованию или месту")
    search.fill("tsn 6")
    expect(page.get_by_test_id("fleet-row-TSN-6")).to_contain_text("63,7°C· расчёт")
    page.get_by_test_id("fleet-row-TSN-6").get_by_role("button", name="Источник параметра Масло").click()
    expect(page.locator(".src-hint-tip")).to_contain_text("Нет измерения АСУ ТП · показана расчётная температура")
    page.keyboard.press("Escape")
    search.fill("")
    expect(title).to_have_text("Параметры ТСН-10")

    # T02 · editor: filter «масло», change matching plots, cancel, repeat, apply; zero plots blocks Apply
    page.get_by_test_id("open-plots").click()
    drawer = page.locator(".cb-drawer")
    drawer.get_by_label("Найти параметр по названию, коду или синониму").fill("масло")
    drawer.get_by_role("button", name="Снять найденные").click()
    expect(page.get_by_test_id("apply-params")).to_have_text("Применить · 16 графиков")
    drawer.get_by_role("button", name="Отмена").click()
    expect(page.locator("[data-testid^=plot-]")).to_have_count(18)
    page.get_by_test_id("open-plots").click()
    expect(drawer.get_by_label("Найти параметр по названию, коду или синониму")).to_have_value("")
    expect(page.get_by_test_id("apply-params")).to_have_text("Применить · 18 графиков")
    drawer.get_by_label("Найти параметр по названию, коду или синониму").fill("масло")
    drawer.get_by_role("button", name="Снять найденные").click()
    page.get_by_test_id("apply-params").click()
    expect(page.locator("[data-testid^=plot-]")).to_have_count(16)
    expect(page.get_by_test_id("plot-TOP_OIL")).to_have_count(0)
    expect(page.locator(".cb-table thead .th-sort")).to_have_count(6)
    expect(page.get_by_test_id("view-menu")).to_contain_text("Изменён")
    page.get_by_test_id("open-plots").click()
    drawer.get_by_role("button", name="Снять выбор").click()
    expect(page.get_by_test_id("apply-params")).to_be_disabled()
    expect(drawer.get_by_text("Выберите хотя бы один график")).to_be_visible()
    page.keyboard.press("Escape")
    expect(page.locator("[data-testid^=plot-]")).to_have_count(16)
    # hiding the primary sort column warns before the key is removed
    page.get_by_role("button", name=re.compile("^Столбцы · 4")).click()
    drawer.get_by_role("button", name="Убрать «Масло»").click()
    expect(drawer.get_by_text("сортировка по нему будет снята", exact=False)).to_be_visible()
    drawer.get_by_role("button", name="Отмена").click()
    page.get_by_test_id("view-menu").click()
    page.get_by_role("menuitem", name="Все 18 · только графики").click()
    expect(page.locator("[data-testid^=plot-]")).to_have_count(18)

    # T03 · save a personal view; it persists in this browser
    page.get_by_test_id("view-menu").click()
    page.get_by_role("menuitem", name="Сохранить как…").click()
    page.get_by_role("dialog").get_by_role("textbox").fill("  Утренняя проверка ")
    page.get_by_role("dialog").get_by_role("button", name="Сохранить").click()
    expect(page.get_by_test_id("view-menu")).to_contain_text("Утренняя проверка")
    stored = page.evaluate("() => Object.entries(localStorage).filter(([k]) => k.startsWith('cobalt.monitor.views|'))")
    assert len(stored) == 1 and stored[0][0].endswith("|engineer"), stored
    doc = json.loads(stored[0][1])
    assert doc["views"][0]["name"] == "Утренняя проверка" and doc["views"][0]["schemaVersion"] == 1, doc
    assert doc["views"][0]["sort"] == [{"key": "status", "direction": "desc"}, {"key": "TOP_OIL", "direction": "desc"}], doc

    # T14/T15 · acknowledge from the strip: 409 keeps the action, then success leaves the second active item
    page.get_by_test_id("fleet-row-TSN-1").click()
    expect(title).to_have_text("Параметры ТСН-1")
    expect(strip).to_contain_text("ТСН-1 · Температура масла на 1,42 °C выше прогноза ML")
    expect(strip).to_contain_text("Порог 0,79 °C превышен в течение 4 из последних 6 часов")
    expect(strip).to_contain_text("Все предупреждения (2)")
    api.ack_mode = "conflict"
    ack.click()
    expect(strip).to_contain_text("Уровень или состояние изменились. Проверьте предупреждение")
    expect(ack).to_be_visible()
    assert api.acks[-1] == (17, "3"), api.acks
    api.ack_mode = "timeout"
    ack.click()
    expect(strip).to_contain_text("Ответ сервера не получен")
    expect(page.get_by_role("button", name="Повторить", exact=True)).to_be_visible()
    api.ack_mode = None
    page.get_by_role("button", name="Повторить", exact=True).click()
    expect(strip).to_contain_text("Уровень 1")
    expect(strip).to_contain_text("Температура наиболее нагретой точки: 96,2 °C при уставке 95,0 °C")
    expect(page.get_by_test_id("tab-active")).to_contain_text("3")
    expect(page.get_by_test_id("tab-acknowledged")).to_contain_text("2")
    ack.click()
    expect(strip).to_contain_text("Нет активных предупреждений")
    expect(page.get_by_test_id("tab-active")).to_contain_text("2")
    expect(page.get_by_test_id("fleet-row-TSN-1")).to_contain_text("Квитировано")
    # escalation reactivates the warning
    api.escalate_monitor(17, 4)
    expect(strip).to_contain_text("Уровень 4")
    expect(ack).to_be_visible()
    expect(page.get_by_test_id("fleet-row-TSN-1")).to_contain_text("Уровень 4")

    # reload: the personal view is the last applied layout; startup is live with no search or filter
    page.reload()
    expect(page.get_by_test_id("view-menu")).to_contain_text("Утренняя проверка")
    expect(page.get_by_test_id("tab-all")).to_have_attribute("aria-pressed", "true")
    expect(page.get_by_label("Найти ТСН по номеру, наименованию или месту")).to_have_value("")
    shots = os.getenv("GUI_SCREENSHOTS")
    page.set_viewport_size(dict(width=1440, height=1000))
    page.get_by_test_id("view-menu").click()
    page.get_by_role("menuitem", name="Сбросить вид").click()
    expect(page.get_by_test_id("view-menu")).to_contain_text("Обзор")
    page.goto(BASE + "/engineer/classic")
    expect(page.get_by_test_id("tsn-card-TSN-1")).to_be_visible()
    if shots:
        page.goto(BASE + "/engineer")
        expect(page.locator("[data-testid^=plot-]")).to_have_count(18)


def check_layout(page, name, widths=(375, 768, 1280)):
    for width in widths:
        page.set_viewport_size(dict(width=width, height=920))
        page.wait_for_function("document.documentElement.scrollWidth <= window.innerWidth")
        if name == "engineer-classic":
            page.wait_for_function("""() => {
                const chart = document.querySelector('.echarts-for-react');
                return chart && Math.abs(chart.clientWidth - chart.querySelector('canvas')?.clientWidth) < 2;
            }""")
        if directory := os.getenv("GUI_SCREENSHOTS"):
            page.screenshot(path=Path(directory) / f"{name}-{width}.png")
        assert page.evaluate("document.documentElement.scrollWidth") <= width, (name, width)


def check(browser, role):
    # T08 is repeated in a browser whose own timezone is not Moscow
    context = browser.new_context(viewport=dict(width=1280, height=920), timezone_id="America/New_York") if role == "engineer-timezone" else None
    page = context.new_page() if context else browser.new_page(viewport=dict(width=1280, height=920))
    page.set_default_timeout(10000)
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    api = Backend()
    page.route("**/api/**", api.rest)
    page.route_web_socket("**/ws?*", api.ws)
    login = role.split("-")[0]
    page.goto(BASE + "/login")
    page.get_by_text(login, exact=True).click()
    page.get_by_role("button", name="Войти").click()
    page.wait_for_url(BASE + "/" + login)
    text = page.get_by_text
    ack = page.get_by_role("button", name="Квитировать", exact=True)
    if role == "engineer":
        api.monitor_mode = True
        check_cobalt(page, api)
    elif role == "engineer-investigation":
        api.monitor_mode = True
        check_investigation(page, api)
    elif role == "engineer-recovery":
        api.monitor_mode = True
        check_recovery(page, api)
    elif role == "engineer-timezone":
        api.monitor_mode = True
        assert page.evaluate("Intl.DateTimeFormat().resolvedOptions().timeZone") == "America/New_York"
        page.set_viewport_size(dict(width=1440, height=1000))
        check_period_exact(page, api)
    elif role == "engineer-classic":
        # rollback path: the previous engineer screen stays reachable
        page.goto(BASE + "/engineer/classic")
        expect(ack).to_be_visible()
        check_layout(page, role)
        expect(ack).to_have_count(1)
        api.fail_ack = True
        ack.click()
        expect(text("Состояние изменилось", exact=False)).to_be_visible()
        expect(ack).to_be_visible(timeout=15000)  # the list is re-read after the conflict
        api.fail_ack = False
        ack.click()
        expect(text("Нет активных предупреждений", exact=True)).to_be_visible()
        card = page.get_by_test_id("tsn-card-TSN-1")
        expect(card).to_contain_text("Квитировано · 1")
        page.reload()
        expect(card).to_contain_text("Квитировано · 1")
        expect(ack).to_have_count(0)
        text("Квитированные · 1").click()
        expect(page.locator(".warning-feed")).to_contain_text("engineer")
        text("Активные · 0").click()
        expect(page.get_by_test_id("stomp-status").locator("visible=true")).to_have_attribute("aria-label", "Онлайн")
        api.escalate()
        expect(ack).to_be_visible()
        expect(card).to_contain_text("Активно · уровень 4")
        page.goto(BASE + "/admin")
        expect(text("Нет доступа")).to_be_visible()
        assert not api.sql
    elif role == "admin":
        page.get_by_role("tab", name="База данных SQL").click()
        expect(page.locator("#sql-input")).to_have_value("SELECT * FROM monitoring.equipment\nORDER BY id DESC\nLIMIT 50;")
        page.locator("#sql-input").press("Control+Enter")
        expect(text("TSN-1", exact=True)).to_be_visible()
        check_layout(page, "sql")
        page.locator("#sql-input").fill("DELETE FROM equipment")
        text("Выполнить", exact=True).click()
        expect(text("Допустим один SELECT")).to_be_visible()
        expect(text("TSN-1", exact=True)).to_have_count(0)
        page.get_by_role("button", name="Все разделы").click()
        page.get_by_role("menuitem", name="Состояние ТСН").click()
        expect(ack).to_be_visible()
    elif role == "operator":
        expect(text("Проблемные каналы · 1 из 1")).to_be_visible()
        expect(page.locator(".ant-descriptions").first).to_contain_text("задержка")
        expect(page.locator(".ant-descriptions").first).not_to_contain_text("67 °C")
        expect(page.locator("td.ant-table-cell").filter(has_text="68 °C")).to_have_count(1)
        text("Только с задержкой или без данных").click()
        expect(page.locator(".row-late")).to_have_count(1)
        expect(page.locator("td.ant-table-cell").filter(has_text="68 °C")).to_have_count(0)
        check_layout(page, role)
    elif role == "lab":
        text("Просрочены · 1").click()
        expect(page.locator(".row-overdue")).to_have_count(1)
        expect(page.locator(".row-due-soon")).to_have_count(0)
        text("Требуют исправления · 1").click()
        expect(text("И-1", exact=True)).to_have_count(0)
        check_layout(page, role)
    elif role == "demo":
        expect(text("Активные · 1")).to_be_visible()
        expect(ack).to_have_count(0)
        check_layout(page, role)
    assert not errors, errors
    page.close()
    if context:
        context.close()
    print("PASS", role, flush=True)


if __name__ == "__main__":
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(executable_path=os.getenv("CHROMIUM"))
        roles = ["engineer", "engineer-investigation", "engineer-recovery", "engineer-timezone", "engineer-classic", "admin", "operator", "lab", "demo"]
        for role in [r for r in roles if r in os.getenv("GUI_ROLES", ",".join(roles)).split(",")]:
            check(browser, role)
        browser.close()
