"""Role-based browser smoke tests against a local Vite preview. No running plant services required."""
import json
import os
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


class Backend:
    def __init__(self):
        self.warning = WARNING.copy()
        self.sockets = {}
        self.fail_ack = False
        self.sql = []

    def rest(self, route):
        url = urlparse(route.request.url)
        path = url.path.removeprefix("/api")
        data = []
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


def check_layout(page, name):
    for width in [375, 768, 1280]:
        page.set_viewport_size(dict(width=width, height=920))
        page.wait_for_function("document.documentElement.scrollWidth <= window.innerWidth")
        if name == "engineer":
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
    page.goto(BASE + "/login")
    page.get_by_text(role, exact=True).click()
    page.get_by_role("button", name="Войти").click()
    page.wait_for_url(BASE + "/" + role)
    text = page.get_by_text
    ack = page.get_by_role("button", name="Квитировать", exact=True)
    if role == "engineer":
        expect(ack).to_be_visible()
        check_layout(page, role)
        expect(ack).to_have_count(1)
        api.fail_ack = True
        ack.click()
        expect(text("Состояние изменилось", exact=False)).to_be_visible()
        expect(ack).to_be_visible()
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
        expect(text("Онлайн")).to_be_visible()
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
        for role in ["engineer", "admin", "operator", "lab", "demo"]:
            check(browser, role)
        browser.close()
