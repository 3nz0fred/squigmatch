"""APO push, Listen and device writes can use the whole fit, not only the editor's 12 filters (I8)."""
from __future__ import annotations

import json
import threading
from types import SimpleNamespace

import pytest

from squigmatch import apo_outputs, dsp, squig
from squigmatch.dsp import PEQFilter
from squigmatch_mobile import bridge
from tests.hwpeq_sim import candidate

FILTERS = [PEQFilter("PK", 60.0 * 1.4 ** i, 1.0 + 0.1 * i, 2.0) for i in range(18)]


@pytest.fixture
def fitted(monkeypatch, tmp_path):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    kind = SimpleNamespace(lock=threading.Lock(), session=SimpleNamespace(all_filters=lambda: list(FILTERS)))
    monkeypatch.setattr(bridge, "_kind", lambda name: kind)
    return tmp_path


def test_the_default_still_keeps_the_12_strongest_and_says_so(fitted):
    out = json.loads(bridge.eq_from_fit("iem"))
    assert len(out["bands"]) == 12 and out["filters"] == 18
    assert out["warnings"] == ["The fit has 18 filters; the editor kept the 12 strongest."]


def test_full_has_every_filter_with_its_own_preamp(fitted):
    out = json.loads(bridge.eq_from_fit("iem", True))
    assert [b["fc"] for b in out["bands"]] == [f.fc for f in FILTERS]
    assert out["warnings"] == [] and out["filters"] == 18
    assert out["preamp"] == pytest.approx(dsp.preamp_for(FILTERS))


def test_the_full_fit_reaches_apo_and_the_device_applies_its_own_limit(fitted, monkeypatch):
    doc = bridge.eq_from_fit("iem", True)
    cfg = fitted / "config"
    cfg.mkdir()
    (cfg / "config.txt").write_bytes(b"")
    monkeypatch.setattr(apo_outputs, "list_outputs", lambda: [])
    pushed = json.loads(bridge.apo_desk_push(doc, "Full", None, str(cfg)))
    assert (cfg / pushed["file"]).read_text(encoding="utf-8").count("Filter") == 18
    info = json.dumps({"vid": 0x2972, "pid": candidate().pid, "product": "FiiO KA15", "serial": ""})
    assert len(json.loads(bridge.hw_plan(doc, info))["eq"]["bands"]) == 10
