"""The packaged self-test's idea of a good fit (packaging/profile_windows.py)."""
import json
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "packaging"))
try:
    import profile_windows as p
except (ImportError, AttributeError):       # no psutil, or not Windows
    p = None
pytestmark = pytest.mark.skipif(p is None, reason="needs Windows and psutil")


def fit(home, off=0.0, filters=10, ok=True, points=256):
    eq = [0.0] * 256
    eq[20:241:10] = p.FIT_EQ
    eq[120] += off
    (home / "fit.json").write_text(json.dumps({"ok": ok, "state": {"curves": {"eq": eq[:points], "filters": [{}] * filters, "preamp": -4.5}}}))


def test_another_processors_filters_with_the_same_sound_pass(tmp_path):
    fit(tmp_path, off=0.12)
    assert p.verify_fit(tmp_path, p.FIT_EQ) == "fit within 0.12 dB"


@pytest.mark.parametrize("wrong", [dict(off=0.5), dict(off=float("nan")), dict(filters=9), dict(ok=False), dict(points=0), dict(points=200)])
def test_a_wrong_fit_fails(tmp_path, wrong):
    fit(tmp_path, **wrong)
    with pytest.raises(ValueError, match="Unexpected fit"):
        p.verify_fit(tmp_path, p.FIT_EQ)
