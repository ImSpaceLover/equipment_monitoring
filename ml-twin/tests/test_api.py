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
