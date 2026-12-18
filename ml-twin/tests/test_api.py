import time

import jwt
from fastapi.testclient import TestClient

from mltwin import api, config


class Svc(api.Service):
    def tsn_codes(self):
        return ["TSN-1"]


def _tok(role):
    return jwt.encode({"sub": "u", "role": role, "exp": int(time.time()) + 60}, config.jwt_key(), algorithm="HS256")


def test_auth_and_health(tmp_path, monkeypatch):
    monkeypatch.setenv("DOCS_DIR", str(tmp_path))
    s = Svc(db=None, use_kafka=False)
    app = api.create_app(s, start_background=False)
    with TestClient(app) as c:
        assert c.get("/health").status_code == 503
        s.ready = True
        assert c.get("/health").status_code == 200
        assert c.get("/ml/model").status_code == 401
        assert c.get("/ml/model", headers={"Authorization": "Bearer bad"}).status_code == 401
        assert c.get("/ml/model", headers={"Authorization": f"Bearer {_tok('OPERATOR')}"}).status_code == 200
        assert c.post("/ml/train", json={}, headers={"Authorization": f"Bearer {_tok('OPERATOR')}"}).status_code == 403
        r = c.post("/ml/train", json={"source": "measurements", "from": "2026-01-01T00:00:00Z",
                                      "to": "2026-01-05T00:00:00Z"},
                   headers={"Authorization": f"Bearer {_tok('ENGINEER')}"})
        assert r.status_code == 400
        r = c.get("/ml/report", headers={"Authorization": f"Bearer {_tok('ADMIN')}"})
        assert r.status_code == 200 and set(r.json()) == {"models", "markdown", "images"}
        assert c.get("/ml/train/nope", headers={"Authorization": f"Bearer {_tok('ADMIN')}"}).status_code == 404


def test_train_fit_mode_calibrated(tmp_path, monkeypatch):
    """Plan step 3.6: POST /ml/train accepts fitMode ("spec"/"calibrated", anything else -> 422),
    the trained bundle stores the mode and GET /ml/model exposes fitMode/fitSpec/detectionByMode."""
    import joblib
    monkeypatch.setenv("DATA_DIR", str(tmp_path / "data"))
    monkeypatch.setenv("MODELS_DIR", str(tmp_path / "models"))
    monkeypatch.setenv("DOCS_DIR", str(tmp_path / "docs"))
    s = Svc(db=None, use_kafka=False)
    app = api.create_app(s, start_background=False)
    eng = {"Authorization": f"Bearer {_tok('ENGINEER')}"}
    adm = {"Authorization": f"Bearer {_tok('ADMIN')}"}
    with TestClient(app) as c:
        s.ready = True
        assert c.post("/ml/train", json={"tsn": "TSN-1", "fitMode": "bogus"}, headers=eng).status_code == 422
        r = c.post("/ml/train", json={"tsn": "TSN-1", "source": "synthetic", "days": 30, "seed": 5,
                                      "fitMode": "calibrated"}, headers=eng)
        assert r.status_code == 202
        job = {}
        for _ in range(240):
            job = c.get(f"/ml/train/{r.json()['jobId']}", headers=adm).json()
            if job["status"] in ("done", "failed", "partial"):
                break
            time.sleep(0.5)
        assert job["status"] == "done", job["errors"]
        m = job["results"]["TSN-1"]
        assert m["fit_mode"] == "calibrated" and m["detection_by_mode"]
        b = joblib.load(m["file_path"])
        assert b["fit_mode"] == "calibrated" and b["fit"] >= b["fit_spec"]
        row = next(x for x in c.get("/ml/model", headers=adm).json() if x["equipmentId"] == "TSN-1")
        assert row["fitMode"] == "calibrated" and row["fitSpec"] is not None
        assert row["detectionByMode"] and set(row["detectionByMode"]) == {"spec", "calibrated"}
