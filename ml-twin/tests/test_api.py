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
        # plan step 5: a retrain triggered by POST /ml/train is recorded as manual_retrain
        st = s.model_status.get("TSN-1")
        assert st and st["action"] == "trained" and st["reason"] == "manual_retrain" and st["version"]
        assert row["loadAction"] == "trained" and row["loadReason"] == "manual_retrain" and row["loadedAt"]


def _bundle_file(tmp_path, name, features, version="v1"):
    import joblib
    p = tmp_path / name
    joblib.dump({"version": version, "features": list(features), "model_name": "Ridge", "fit": 0.1,
                 "metrics": {}}, p)
    return p


class FakeDb:
    def __init__(self, rows):
        self._rows = rows

    def active_models(self):
        return self._rows


def test_model_decision_codes(tmp_path):
    """Plan step 5.3: the start-up decision returns the fixed reason codes (no training happens here)."""
    from mltwin.features import FEATURES
    good = _bundle_file(tmp_path, "good.joblib", FEATURES)
    db = FakeDb([{"equipment_code": "TSN-1", "file_path": str(good), "version": "v1"}])
    s = api.Service(db=db, use_kafka=False)
    # matching bundle -> loaded / active_model_loaded
    assert s._model_decision("TSN-1", {"file_path": str(good), "version": "v1"}) == \
        ("loaded", "active_model_loaded", "v1")
    # older feature set -> trained / feature_set_changed
    old = _bundle_file(tmp_path, "old.joblib", ["K_mean", "theta_a"], version="v0")
    assert s._model_decision("TSN-1", {"file_path": str(old), "version": "v0"}) == \
        ("trained", "feature_set_changed", "v0")
    # unreadable file -> trained / file_unreadable
    bad = tmp_path / "bad.joblib"
    bad.write_bytes(b"this is not a joblib bundle")
    assert s._model_decision("TSN-1", {"file_path": str(bad), "version": "v2"}) == \
        ("trained", "file_unreadable", "v2")
    # missing file -> trained / file_missing
    assert s._model_decision("TSN-1", {"file_path": str(tmp_path / "nope.joblib"), "version": "v3"}) == \
        ("trained", "file_missing", "v3")
    # no active row -> trained / no_active_model
    assert s._model_decision("TSN-1", None) == ("trained", "no_active_model", None)
    # no database: empty registry -> trained / no_database_latest_file; a loaded file -> loaded
    s2 = api.Service(db=None, use_kafka=False)
    assert s2._model_decision("TSN-1", None) == ("trained", "no_database_latest_file", None)
    s2.registry.set("TSN-1", {"version": "v9"})
    assert s2._model_decision("TSN-1", None) == ("loaded", "active_model_loaded", "v9")


def test_ensure_models_records_loaded_status(tmp_path):
    """A usable active model is loaded and recorded without retraining."""
    from mltwin.features import FEATURES
    good = _bundle_file(tmp_path, "v7.joblib", FEATURES, version="v7")
    db = FakeDb([{"equipment_code": "TSN-1", "file_path": str(good), "version": "v7"}])
    s = Svc(db=db, use_kafka=False)
    s.ensure_models()
    st = s.model_status["TSN-1"]
    assert st["action"] == "loaded" and st["reason"] == "active_model_loaded" and st["version"] == "v7"
    assert s.ready and s.registry.get("TSN-1") is not None


def test_ensure_models_trains_with_reason(tmp_path, monkeypatch):
    """With no active model the service trains, and the reason code is carried into model_status."""
    db = FakeDb([])
    s = Svc(db=db, use_kafka=False)
    recorded = {}

    def fake_train(tsn, source, days, seed, t_from, t_to, progress=None, fit_mode=None, reason=None):
        recorded["reason"] = reason
        s.model_status[tsn] = {"action": "trained", "reason": reason, "version": "vX", "at": "now"}
        return {}

    monkeypatch.setattr(s, "_train_and_activate", fake_train)
    s.ensure_models()
    assert recorded["reason"] == "no_active_model"
    assert s.model_status["TSN-1"] == {"action": "trained", "reason": "no_active_model", "version": "vX",
                                       "at": "now"}


def test_health_exposes_model_status(tmp_path, monkeypatch):
    monkeypatch.setenv("DOCS_DIR", str(tmp_path))
    s = Svc(db=None, use_kafka=False)
    app = api.create_app(s, start_background=False)
    with TestClient(app) as c:
        s.ready = True
        s.model_status["TSN-1"] = {"action": "loaded", "reason": "active_model_loaded", "version": "v1",
                                   "at": "2026-01-01T00:00:00Z"}
        body = c.get("/health").json()
        assert body["modelStatus"]["TSN-1"]["reason"] == "active_model_loaded"
