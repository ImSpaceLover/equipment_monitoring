"""Configuration from environment variables (docs/DESIGN.md section 3)."""
from __future__ import annotations

import os
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]


def _env(name: str, default: str) -> str:
    v = os.environ.get(name)
    return default if v is None or v == "" else v


def db_url() -> str:
    return "postgresql+psycopg://{u}:{p}@{h}:{port}/{db}".format(
        u=_env("DB_USER", "monitoring"), p=_env("DB_PASSWORD", "monitoring"),
        h=_env("DB_HOST", "localhost"), port=_env("DB_PORT", "5432"), db=_env("DB_NAME", "monitoring"))


def kafka_bootstrap() -> str:
    return _env("KAFKA_BOOTSTRAP_SERVERS", "localhost:9092")


def models_dir() -> Path:
    return Path(_env("MODELS_DIR", "./models"))


def docs_dir() -> Path:
    return Path(_env("DOCS_DIR", str(REPO_ROOT / "docs")))


def data_dir() -> Path:
    return Path(_env("DATA_DIR", str(Path(__file__).resolve().parents[1] / "data")))


def jwt_key() -> str:
    return _env("JWT_SECRET", "demo-jwt-signing-key-change-me-0123456789abcdef")


def demo_mode() -> bool:
    return _env("DEMO_MODE", "false").lower() in ("1", "true", "yes")


def default_tsns() -> list[str]:
    return [s.strip() for s in _env("ML_TSNS", "TSN-1,TSN-2").split(",") if s.strip()]


DEFAULT_DAYS = int(_env("ML_DEFAULT_DAYS", "365"))
DEFAULT_SEED = int(_env("ML_DEFAULT_SEED", "42"))
PORT = int(_env("PORT", "8085"))

# threshold mode of a trained model (docs/plans/ML_FALSE_ALARMS_PLAN.md step 3, DECISIONS 60):
# "spec" = FIT = mean(|E|) + 4 std(|E|) on validation (spec 6.2, the default);
# "calibrated" = the GPD (peak-over-threshold) quantile of |E| for ML_TARGET_FA_PER_MONTH.
FIT_MODE = _env("ML_FIT_MODE", "spec").lower()
TARGET_FA_PER_MONTH = float(_env("ML_TARGET_FA_PER_MONTH", "0.5"))

TOPIC_IN = _env("ML_TOPIC_IN", "telemetry.valid")
TOPIC_OUT = _env("ML_TOPIC_OUT", "ml.residual")
GROUP_ID = _env("ML_GROUP_ID", "ml-twin")
