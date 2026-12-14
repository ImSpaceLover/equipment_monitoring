from fastapi.testclient import TestClient

from emulator.api import create_app


def test_rest_endpoints(emu):
    c = TestClient(create_app(emu))
    assert c.get("/health").json()["status"] == "UP"
    names = {s["name"] for s in c.get("/scenarios").json()}
    assert "overload" in names
    r = c.post("/scenarios/overload/start", params={"tsn": "TSN-1"})
    assert r.status_code == 200 and r.json()["tsn"] == ["TSN-1"]
    lst = {s["name"]: s for s in c.get("/scenarios").json()}
    assert lst["overload"]["tsn"]["TSN-1"]["active"] and not lst["overload"]["tsn"]["TSN-2"]["active"]
    assert lst["overload"]["tsn"]["TSN-1"]["remainingModelS"] > 0
    st = c.get("/state").json()
    assert st["tsn"]["TSN-1"]["activeScenarios"] == ["overload"]
    assert "TopOil" in st["tsn"]["TSN-1"]["values"]
    assert c.post("/scenarios/overload/stop", params={"tsn": "TSN-1"}).json()["tsn"] == ["TSN-1"]
    assert c.post("/scenarios/nope/start").status_code == 404
    assert c.post("/scenarios/overload/start", params={"tsn": "TSN-7"}).status_code == 404
    assert c.post("/scenarios/comm_loss/start").json()["tsn"] == ["TSN-1", "TSN-2"]
    r = c.options("/scenarios", headers={"Origin": "http://x", "Access-Control-Request-Method": "GET"})
    assert r.headers.get("access-control-allow-origin") in ("*", "http://x")
