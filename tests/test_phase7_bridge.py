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


def test_ab_desk_uses_audio_engine_and_maps_modes(monkeypatch):
    from squigmatch import audio

    class _FakeAudioEngine:
        def __init__(self):
            self.available = True
            self.is_playing = False
            self.mode = "eq"
            self.source = "pink_noise"
            self.loudness_match = True
            self.filters = None
            self.pregain = 0.0

        def set_filters(self, filters, pregain):
            self.filters = filters
            self.pregain = pregain

        def start(self):
            self.is_playing = True

        def stop(self):
            self.is_playing = False

    fake = _FakeAudioEngine()
    monkeypatch.setattr(audio, "AudioEngine", lambda: fake)
    monkeypatch.setattr(bridge, "_ab_player", None)
    try:
        eq = json.dumps({
            "preamp": -2.0,
            "bands": [{"type": "PK", "fc": 1000, "gain": 2.0, "q": 1.0, "enabled": True}],
        })
        st = json.loads(bridge.ab_desk_start(eq, mode="orig", source="pink_noise", loudness_match=False))
        assert st["playing"] is True
        assert fake.is_playing is True
        assert fake.mode == "bypass"
        assert st["mode"] == "orig"
        assert fake.loudness_match is False

        st = json.loads(bridge.ab_desk_set(mode="diff"))
        assert fake.mode == "delta"
        assert st["mode"] == "diff"

        st = json.loads(bridge.ab_desk_set(mode="eq"))
        assert fake.mode == "eq"
        assert st["mode"] == "eq"

        st = json.loads(bridge.ab_desk_stop())
        assert st["playing"] is False
        assert fake.is_playing is False
    finally:
        monkeypatch.setattr(bridge, "_ab_player", None)
