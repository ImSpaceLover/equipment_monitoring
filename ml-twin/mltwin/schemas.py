"""Pydantic models with the same fields as the Kafka contracts (spec section 8, common/messages)."""
from __future__ import annotations

from datetime import datetime
from typing import Literal, Optional

from pydantic import BaseModel, ConfigDict, Field


class TelemetryValid(BaseModel):
    """Topic telemetry.valid: minute average per channel, ts = minute start (model time)."""
    model_config = ConfigDict(extra="ignore")
    ts: datetime
    equipmentId: str
    parameterCode: str
    value: Optional[float] = None
    validity: str = "valid"
    reasonCode: Optional[str] = None
    isCalculated: Optional[bool] = False


class MlResidual(BaseModel):
    """Topic ml.residual: ts = start of the model hour.

    Evidence of the level (optional, absent in messages of older producers):
    exceedCount = number of the window's observations with |E| > FIT (the count compute_level used),
    windowSize = number of hourly observations in the window (<= 6),
    windowContinuous = the window holds 6 observations of consecutive model hours (judged from their own hours).
    """
    model_config = ConfigDict(populate_by_name=True)
    ts: str
    equipmentId: str
    modelVersion: str
    predicted: Optional[float]
    measured: Optional[float]
    E: Optional[float]
    fit: Optional[float]
    level: Optional[int]
    exceedCount: Optional[int] = None
    windowSize: Optional[int] = None
    windowContinuous: Optional[bool] = None


class TrainRequest(BaseModel):
    model_config = ConfigDict(populate_by_name=True)
    tsn: Optional[str] = None
    source: Literal["synthetic", "measurements"] = "synthetic"
    from_: Optional[datetime] = Field(default=None, alias="from")
    to: Optional[datetime] = None
    days: Optional[int] = Field(default=None, ge=14, le=3650)
    seed: Optional[int] = None
    # threshold mode of the trained model (DECISIONS 60); None = the server default ML_FIT_MODE
    fit_mode: Optional[Literal["spec", "calibrated"]] = Field(default=None, alias="fitMode")
