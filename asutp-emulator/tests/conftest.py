import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from emulator.model import Emulator, Settings  # noqa: E402


@pytest.fixture
def demo_settings():
    return Settings.from_env({"DEMO_MODE": "true"})


@pytest.fixture
def emu(demo_settings):
    e = Emulator(demo_settings, start_wall=1000.0)
    e.tick(1000.0)
    return e
