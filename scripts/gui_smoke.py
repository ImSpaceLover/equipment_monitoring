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


def series_points(unit, key, start, end, max_points):
    """Buckets of [start, end) aligned from start (ML: whole UTC hours), with the fixture scenarios."""
    dur = (end - start).total_seconds()
    step = next((s for s in STEPS if math.ceil(dur / s) <= max_points), STEPS[-1])
    if key in ML_KEYS:
        step = max(step, 3600)
        start = start.replace(minute=0, second=0) + (timedelta(hours=1) if start.minute or start.second else timedelta())
    base = unit["values"][key]["value"]
    last = parse(unit["lastSampleTs"]) + timedelta(minutes=1)
    idx = int(unit["equipmentId"].split("-")[1])
    pts, t = [], start
    while t < end:
        nxt = min(t + timedelta(seconds=step), end)
        x = (t - start).total_seconds() / max(dur, 1)
        if base is None or isinstance(base, bool) and key != "FANS_ON":
            base_v = 1 if key == "FANS_ON" else None
        else:
            base_v = base
        v = None
        if key == "FANS_ON":
            v = 1 if (math.sin(x * 9 + idx) > -0.2) else 0
        elif base_v is not None:
            if key in ("TAP_POS", "ML_RESIDUAL_LEVEL", "ML_EXCEED_HOURS"):
                v = max(0, round(base_v - (1 if x < 0.7 else 0) * (1 if base_v else 0)))
            elif key == "EVENT_COUNT":
                v = 1 if int(x * 97 + idx) % 17 == 0 else 0
            elif key in ("L",):
                v = round(base_v - (1 - x) * 1440, 0)
            elif key == "REMAINING_LIFE":
                v = round(base_v + (1 - x) * 24, 0)
            else:
                amp = max(abs(base_v) * 0.03, 0.2)
                v = round(base_v + amp * (math.sin(x * 12 + idx) * 0.6 + (x - 1) * 0.8), 2)
        quality = "valid" if v is not None else "missing"
        if t >= last:
            v, quality = None, "missing"
        sc = FIX["scenarios"]
        for name in ("missingHour", "restored"):
            m = sc[name]
            if m["equipmentId"] == unit["equipmentId"] and m["key"] == key and parse(m["from"]) <= t < parse(m["to"]):
                v, quality = None, "missing" if name == "missingHour" else "restored"
        p = dict(ts=iso(t), to=iso(nxt), value=v, quality=quality, valid=0 if v is None else 1, expected=1, invalid=0,
                 restored=1 if quality == "restored" else 0)
        if key in ML_KEYS:
            ver = sc["mlVersionChange"]
            p["modelVersion"] = ver["from"] if unit["equipmentId"] == ver["equipmentId"] and t < parse(ver["at"]) else "v7"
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

    def monitor(self, route, url, path):
        q = parse_qs(url.query)
        if path == "/diagnostics/monitor/snapshot":
            fields = [f for f in q.get("fields", [""])[0].split(",") if f]
            rows = self.monitor_rows(fields)
            return route.fulfill(json=dict(revision="snap-1", serverTime=FIX["serverTime"], modelTo=FIX["modelTo"], total=len(rows),
                                           warningsAvailable=True, eventHour=FIX["eventHour"], rows=rows))
        m = re.match(r"^/diagnostics/monitor/([^/]+)/(context|series)$", path)
        unit = next((u for u in FIX["units"] if m and u["equipmentId"] == m.group(1)), None)
        if not unit:
            return route.fulfill(status=404, json=dict(code="unknown_equipment", message="Нет такого ТСН"))
        if m.group(2) == "context":
            self.context_calls.append(unit["equipmentId"])
            open_ = [w for w in self.mwarnings if w["equipmentId"] == unit["equipmentId"] and w["status"] != "reset"]
            rp = unit["values"]["RATED_POWER_MVA"]
            return route.fulfill(json=dict(
                equipmentId=unit["equipmentId"], name=unit["name"], location=unit["location"],
                ratedPower=dict(value=rp["value"], unit="MVA", source=rp["source"], effectiveFrom=rp["effectiveFrom"]),
                modelTo=FIX["modelTo"], lastSampleTs=unit["lastSampleTs"], extents={}, cadenceSeconds={}, warningsAvailable=True,
                activeCount=sum(w["status"] == "active" for w in open_), acknowledgedCount=sum(w["status"] == "acknowledged" for w in open_),
                warnings=open_, evidence={str(w["id"]): FIX["evidence"][str(w["id"])] for w in open_ if str(w["id"]) in FIX["evidence"]},
                nextCursor=None))
        body = route.request.post_data_json
        self.series_calls.append((unit["equipmentId"], body))
        out = []
        for w in body["windows"]:
            for key in w["keys"]:
                step, pts = series_points(unit, key, parse(w["from"]), parse(w["to"]), w.get("maxPoints", 240))
                out.append(dict(windowId=w["id"], key=key, unit="", source=unit["values"][key]["source"], stat="mean",
                                stepSeconds=step, **{"from": w["from"]}, to=w["to"], points=pts, reason=None))
        return route.fulfill(json=dict(equipmentId=unit["equipmentId"], series=out, errors=[]))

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
        def receive(msg):
            text = msg.decode() if isinstance(msg, bytes) else msg
            if text.startswith("CONNECT"):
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
    page = browser.new_page(viewport=dict(width=1280, height=920))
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
    print("PASS", role, flush=True)


if __name__ == "__main__":
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(executable_path=os.getenv("CHROMIUM"))
        roles = ["engineer", "engineer-classic", "admin", "operator", "lab", "demo"]
        for role in [r for r in roles if r in os.getenv("GUI_ROLES", ",".join(roles)).split(",")]:
            check(browser, role)
        browser.close()
