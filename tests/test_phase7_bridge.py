"""Tests for Phase 7 desktop APO push & A/B Listen bridge wrappers."""
from __future__ import annotations

import json

from squigmatch import apo_outputs
from squigmatch_mobile import bridge


def test_apo_desk_push_writes_profile_and_managed_include(tmp_path, monkeypatch):
    monkeypatch.setattr(apo_outputs, "assignments_path", lambda: tmp_path / "apo-outputs.json")
    monkeypatch.setattr(apo_outputs, "list_outputs", lambda: [])
    cfg = tmp_path / "apo_cfg"
    cfg.mkdir()
    (cfg / "config.txt").write_text("Preamp: -1 dB\n", encoding="utf-8")

    eq = json.dumps({
        "preamp": -3.5,
        "bands": [{"type": "PK", "fc": 1000, "gain": 3.5, "q": 1.4, "enabled": True}],
    })
    res = json.loads(bridge.apo_desk_push(eq, "Blessing 2 to Monarch", config_dir_override=str(cfg)))
    assert res["ok"] is True
    assert (cfg / res["file"]).exists()
    config_text = (cfg / "config.txt").read_text(encoding="utf-8")
    assert res["file"] in config_text
    assert "Preamp: -1 dB" in config_text


def test_apo_desk_status_returns_schema(monkeypatch):
    monkeypatch.setattr(apo_outputs, "list_outputs", lambda: [])
    monkeypatch.setattr(apo_outputs, "load_assignments", lambda: {"default": None, "outputs": {}})
    status = json.loads(bridge.apo_desk_status())
    assert set(("found", "config_dir", "default_file", "outputs")).issubset(status.keys())


def test_ab_desk_state_reports_sources():
    st = json.loads(bridge.ab_desk_state())
    assert "pink_noise" in st["sources"]
    assert "playing" in st
    assert "mode" in st
