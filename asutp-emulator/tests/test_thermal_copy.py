from pathlib import Path

import pytest

REPO = Path(__file__).resolve().parents[2]


def test_thermal_identical_to_ml_twin():
    ours = REPO / "asutp-emulator" / "emulator" / "thermal.py"
    theirs = REPO / "ml-twin" / "mltwin" / "thermal.py"
    if not theirs.exists():
        pytest.skip("ml-twin/mltwin/thermal.py not present")
    assert ours.read_bytes() == theirs.read_bytes()
