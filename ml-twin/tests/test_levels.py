import pytest

from mltwin.levels import DEFAULT_THRESHOLDS, compute_level, level_from_count, level_series

FIT = 1.0
H, L = 1.5, 0.2   # above / below FIT, but below 2*FIT


@pytest.mark.parametrize("history,level,count", [
    ([L] * 6, 0, 0),                              # level 0: |E| <= FIT
    ([H, L, L, L, L, L], 1, 1),                   # 1 of 6
    ([L, L, L, L, L, H], 1, 1),
    ([H, L, H, L, L, L], 2, 2),                   # 2 of 6
    ([H, H, H, L, L, L], 2, 3),                   # 3 of 6
    ([H, H, H, H, L, L], 3, 4),                   # 4 of 6
    ([H, H, H, H, H, L], 3, 5),                   # 5 of 6
    ([H, H, H, H, H, H], 4, 6),                   # all 6
    ([L, L, L, L, L, 2.5], 4, 1),                 # current |E| > 2 FIT
    ([L, L, L, L, L, -2.5], 4, 1),                # sign does not matter
    ([2.5, L, L, L, L, L], 1, 1),                 # earlier |E| > 2 FIT only counts as one exceedance
    ([L, L, L, L, L, 1.0], 0, 0),                 # equal to FIT is not an exceedance
    ([L, L, L, L, L, 2.0], 1, 1),                 # exactly 2 FIT is not level 4
    ([H, H, H, H, H, H, H, L, L, L, L, L, L], 0, 0),  # only the last 6 hours count
])
def test_level_table(history, level, count):
    assert compute_level(history, FIT) == (level, count)


def test_short_history_and_empty():
    assert compute_level([], FIT) == (0, 0)
    assert compute_level([H, H], FIT) == (2, 2)


def test_thresholds_from_rules():
    thr = {1: 2, 2: 3, 3: 5, 4: 6}
    assert level_from_count(1, thr) == 0
    assert level_from_count(2, thr) == 1
    assert level_from_count(4, thr) == 2
    assert level_from_count(6, thr) == 4
    assert level_from_count(4, DEFAULT_THRESHOLDS) == 3


def test_level_series_matches_window():
    seq = [L, H, H, L, H, H, H, L, L, L, L, L, L, L]
    assert level_series(seq, FIT) == [compute_level(seq[max(0, i - 5):i + 1], FIT)[0] for i in range(len(seq))]
