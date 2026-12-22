"""ML residual level (spec section 6.2).

count = number of hours with |E| > FIT among the last 6 hourly values.
level = highest rule level whose threshold on count holds (rule rows of parameter ML_EXCEED_HOURS,
seed: level1 >= 1, level2 >= 2, level3 >= 4, level4 >= 6); additionally level 4 if the current |E| > 2*FIT.
"""
from __future__ import annotations

from datetime import datetime, timedelta
from typing import Iterable, Mapping, Sequence

WINDOW_HOURS = 6
DEFAULT_THRESHOLDS: dict[int, float] = {1: 1, 2: 2, 3: 4, 4: 6}


def exceed_count(abs_e: Sequence[float], fit: float, window: int = WINDOW_HOURS) -> int:
    last = list(abs_e)[-window:]
    return sum(1 for v in last if v is not None and abs(v) > fit)


def level_from_count(count: int, thresholds: Mapping[int, float] = DEFAULT_THRESHOLDS) -> int:
    level = 0
    for lvl, thr in sorted(thresholds.items()):
        if count >= thr:
            level = max(level, int(lvl))
    return level


def compute_level(abs_e: Sequence[float], fit: float,
                  thresholds: Mapping[int, float] = DEFAULT_THRESHOLDS,
                  window: int = WINDOW_HOURS) -> tuple[int, int]:
    """abs_e: hourly residuals, oldest first, the last element is the current hour.

    Returns (level, count)."""
    values = list(abs_e)
    if not values:
        return 0, 0
    count = exceed_count(values, fit, window)
    level = level_from_count(count, thresholds)
    if abs(values[-1]) > 2 * fit:
        level = 4
    return level, count


def window_continuous(hours: Sequence[datetime], window: int = WINDOW_HOURS) -> bool:
    """True if the window is full (``window`` observations) and its hours are consecutive model hours.

    hours: model-hour starts of the observations, oldest first (the timestamps of the same observations
    that compute_level counts). A gap (a skipped hour) or a partial window gives False."""
    hs = list(hours)
    if len(hs) != window:
        return False
    return all(b - a == timedelta(hours=1) for a, b in zip(hs, hs[1:]))


def level_series(abs_e: Iterable[float], fit: float,
                 thresholds: Mapping[int, float] = DEFAULT_THRESHOLDS) -> list[int]:
    """Level at every hour of a continuous hourly series (used for detection metrics)."""
    out: list[int] = []
    hist: list[float] = []
    for v in abs_e:
        hist.append(v)
        if len(hist) > WINDOW_HOURS:
            hist.pop(0)
        out.append(compute_level(hist, fit, thresholds)[0])
    return out
