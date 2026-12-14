"""Model wrapper used for training and streaming prediction.

``HybridTopOilModel`` is a physics-informed regressor: from the hourly features only (features.FEATURES,
no extra inputs) it computes an IEC 60076-7 style prior of the top-oil temperature
(steady-state rise for the hour's load with ONAF/ONAN constants blended by ``fans_on_share``, first-order
response over the current hour and the 3 lagged hours) and fits the regressor (Ridge or LightGBM) on the
residual ``theta_o - prior``, with the prior as an additional input column. This lets the model
extrapolate physically to unseen operating points (overload K = 1.3, fans reported on in winter) where
a pure tree ensemble would saturate.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field
from typing import Any

import numpy as np
import pandas as pd

from .features import FEATURES
from .thermal import ONAF, ONAN, ThermalConstants


def _steady_rise(K: np.ndarray, c: ThermalConstants) -> np.ndarray:
    return ((1 + K * K * c.R) / (1 + c.R)) ** c.x * c.delta_theta_or


def physics_prior(X: pd.DataFrame, c_on: ThermalConstants = ONAF, c_off: ThermalConstants = ONAN,
                  variant: str = "B") -> np.ndarray:
    """Hour-mean top-oil temperature of the first-order IEC 60076-7 top-oil equation
    d theta_o / dt = (theta_a + steady_rise(K) - theta_o) / (k11 tau_o), driven by the hourly inputs of the
    current and the 3 lagged hours (the state before them is extrapolated linearly)."""
    share = np.clip(X["fans_on_share"].to_numpy(dtype=float), 0.0, 1.0)

    def u(k_col, a_col):
        k = np.clip(X[k_col].to_numpy(dtype=float), 0.0, None)
        rise = share * _steady_rise(k, c_on) + (1 - share) * _steady_rise(k, c_off)
        return X[a_col].to_numpy(dtype=float) + rise

    T = share * c_on.k11 * c_on.tau_o + (1 - share) * c_off.k11 * c_off.tau_o  # minutes
    a = np.exp(-60.0 / T)
    m = T / 60.0 * (1 - a)  # hour-mean factor of a first-order step response
    u3, u2, u1, u0 = (u("K_mean_lag3", "theta_a_lag3"), u("K_mean_lag2", "theta_a_lag2"),
                      u("K_mean_lag1", "theta_a_lag1"), u("K_mean", "theta_a"))
    if variant == "A":
        x = u3
    else:
        x = u3 + (u3 - u2)          # state at the start of the lag-3 hour (linear extrapolation)
        x = u3 + (x - u3) * a
    for uu in (u2, u1):
        x = uu + (x - uu) * a
    return u0 + (x - u0) * m


@dataclass
class HybridTopOilModel:
    regressor: Any
    features: list[str] = field(default_factory=lambda: list(FEATURES))

    def _design(self, X: pd.DataFrame) -> tuple[pd.DataFrame, np.ndarray]:
        prior = physics_prior(X)
        D = X[self.features].copy()
        D["physics_prior"] = prior
        return D, prior

    def fit(self, X: pd.DataFrame, y) -> "HybridTopOilModel":
        D, prior = self._design(X)
        self.regressor.fit(D, np.asarray(y, dtype=float) - prior)
        return self

    def predict(self, X: pd.DataFrame) -> np.ndarray:
        D, prior = self._design(X)
        return prior + np.asarray(self.regressor.predict(D), dtype=float)


def predict_one(bundle: dict, features_row: pd.DataFrame) -> float:
    """Predict theta_o for one hourly feature row with a saved model bundle."""
    X = features_row[bundle["features"]]
    return float(bundle["model"].predict(X)[0])


def is_finite(v: Any) -> bool:
    try:
        return v is not None and math.isfinite(float(v))
    except (TypeError, ValueError):
        return False


class ModelRegistry:
    """Active model bundles per TSN (loaded from the ml_model table, or from MODELS_DIR without a DB)."""

    def __init__(self) -> None:
        import threading
        self._lock = threading.Lock()
        self._bundles: dict[str, dict] = {}

    def get(self, tsn: str) -> dict | None:
        with self._lock:
            return self._bundles.get(tsn)

    def set(self, tsn: str, bundle: dict) -> None:
        with self._lock:
            self._bundles[tsn] = bundle

    def all(self) -> dict[str, dict]:
        with self._lock:
            return dict(self._bundles)

    def load_file(self, tsn: str, path) -> dict:
        import joblib
        bundle = joblib.load(path)
        bundle.setdefault("file_path", str(path))
        self.set(tsn, bundle)
        return bundle

    def load_latest_files(self, models_dir) -> None:
        from pathlib import Path
        for d in sorted(Path(models_dir).glob("*")):
            files = sorted(d.glob("v*.joblib"))
            if files:
                self.load_file(d.name, files[-1])
