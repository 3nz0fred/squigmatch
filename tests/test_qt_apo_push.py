"""The Qt app's push and remove share config.txt with the Compose app (N3). Temp folders, a faked output list and
answered dialogs; no window is opened and nothing is elevated."""
from __future__ import annotations

from types import SimpleNamespace

import pytest

pytest.importorskip("PyQt6")

from squigmatch import apo_outputs, apo_push, export, squig
from squigmatch.dsp import PEQFilter
from squigmatch.ui import workspace
from squigmatch.ui.settings_window import SettingsWindow

from tests.test_apo_push import HDMI, KA15, SPEAKERS, USER, block, out, push

OUTPUTS = [out(KA15, "KA15"), out(SPEAKERS, "Speakers"), out(HDMI, "HDMI")]


@pytest.fixture
def pc(tmp_path, monkeypatch):
    """(APO config folder, {app: its own home}, what Qt reported)."""
    monkeypatch.setattr(apo_outputs, "list_outputs", lambda: list(OUTPUTS))
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path / "compose")
    cfg = tmp_path / "config"
    cfg.mkdir()
    (cfg / "config.txt").write_bytes(USER.encode())
    said = []
    yes = workspace.QMessageBox.StandardButton.Yes
    for name in ("warning", "critical"):
        monkeypatch.setattr(workspace.QMessageBox, name, lambda *a, **k: None)
    monkeypatch.setattr(workspace.QMessageBox, "question", lambda *a, **k: yes)
    monkeypatch.setattr(workspace, "apo_config_dir", lambda parent: cfg)
    return cfg, tmp_path, said


def qt_push(pc, monkeypatch, name, guid, dialog=None):
    cfg, tmp, said = pc
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp / "qt")
    monkeypatch.setattr(workspace, "_push_dialog", dialog or (lambda *a: (name, guid or "")))
    return workspace.push_profile(None, said.append, [PEQFilter("PK", 1000.0, 2.0, 1.0)], -2.0,
                                  lambda stem: [f"SquigMatch profile: {stem}"], name)


def backups(cfg):
    return sorted(p.read_bytes() for p in cfg.iterdir() if p.name.startswith("config.txt" + apo_push.BACKUP_TAG))


def test_a_qt_push_keeps_the_compose_apps_per_output_profile(pc, monkeypatch):
    cfg = pc[0]
    push(cfg, "for-ka15", KA15)
    before = (cfg / "config.txt").read_bytes()
    assert qt_push(pc, monkeypatch, "for-all", None)
    assert block(cfg)["outputs"] == {KA15: "for-ka15.txt"} and block(cfg)["default"] == "for-all.txt"
    assert before in backups(cfg)


def test_a_push_made_while_qts_dialog_was_open_is_kept(pc, monkeypatch):
    cfg, tmp, _said = pc

    def dialog(*_a):
        monkeypatch.setattr(squig, "CONFIG_DIR", tmp / "compose")
        push(cfg, "for-ka15", KA15)
        monkeypatch.setattr(squig, "CONFIG_DIR", tmp / "qt")
        return "for-speakers", SPEAKERS
    assert qt_push(pc, monkeypatch, "for-speakers", SPEAKERS, dialog)
    assert block(cfg)["outputs"] == {KA15: "for-ka15.txt", SPEAKERS: "for-speakers.txt"}


def test_qt_waits_for_the_same_lock(pc, monkeypatch):
    cfg, _tmp, said = pc
    monkeypatch.setattr(apo_push, "LOCK_WAIT_S", 0.2)
    with apo_push.apo_lock():
        assert qt_push(pc, monkeypatch, "for-all", None) is False
    assert (cfg / "config.txt").read_bytes() == USER.encode() and not (cfg / "for-all.txt").exists()
    assert "writing to Equalizer APO" in said[-1]


def test_an_unreadable_block_is_reported_and_nothing_changes(pc, monkeypatch):
    cfg, _tmp, said = pc
    push(cfg, "for-ka15", KA15)
    broken = (cfg / "config.txt").read_bytes().replace(b"Include: for-ka15.txt", b"Preamp: -9 dB")
    (cfg / "config.txt").write_bytes(broken)
    assert qt_push(pc, monkeypatch, "for-all", None) is False
    assert (cfg / "config.txt").read_bytes() == broken and not (cfg / "for-all.txt").exists()
    assert "can't read" in said[-1] and "Nothing was changed" in said[-1]
    window = SimpleNamespace(apo_status=SimpleNamespace(setText=said.append), _refresh_apo=lambda: None)
    window._apo_state = lambda: SettingsWindow._apo_state(window)
    monkeypatch.setattr("squigmatch.ui.settings_window.find_apo_config_dir", lambda: cfg)
    SettingsWindow._remove_apo(window, KA15)
    assert (cfg / "config.txt").read_bytes() == broken and "can't read" in said[-1]


def test_removing_in_qt_keeps_the_others_and_a_copy(pc, monkeypatch):
    cfg, tmp, said = pc
    push(cfg, "for-ka15", KA15)
    push(cfg, "for-speakers", SPEAKERS)
    before = (cfg / "config.txt").read_bytes()
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp / "qt")
    monkeypatch.setattr("squigmatch.ui.settings_window.find_apo_config_dir", lambda: cfg)
    window = SimpleNamespace(apo_status=SimpleNamespace(setText=said.append), _refresh_apo=lambda: None)
    window._apo_state = lambda: SettingsWindow._apo_state(window)
    SettingsWindow._remove_apo(window, KA15)
    assert block(cfg)["outputs"] == {SPEAKERS: "for-speakers.txt"}
    assert before in backups(cfg)


def _lock_free() -> bool:
    try:
        with apo_push.apo_lock():
            return True
    except apo_push.EngineProblem:
        return False


def test_an_unsaved_record_is_said_after_the_lock_is_free(pc, monkeypatch):
    cfg, _tmp, said = pc
    shown = []
    monkeypatch.setattr(apo_push, "LOCK_WAIT_S", 0.1)
    monkeypatch.setattr(apo_outputs, "save_assignments", lambda *a, **k: False)
    monkeypatch.setattr(workspace.QMessageBox, "warning", lambda _p, _t, text: shown.append((text, _lock_free())))
    assert qt_push(pc, monkeypatch, "for-all", None) is True
    assert shown == [(workspace.RECORD_UNSAVED, True)]
    assert "Active in Equalizer APO" in said[-1] and workspace.RECORD_UNSAVED in said[-1]

    window = SimpleNamespace(apo_status=SimpleNamespace(setText=said.append), _refresh_apo=lambda: None)
    window._apo_state = lambda: SettingsWindow._apo_state(window)
    monkeypatch.setattr("squigmatch.ui.settings_window.find_apo_config_dir", lambda: cfg)
    shown.clear()
    SettingsWindow._remove_apo(window, None)
    assert shown == [(workspace.RECORD_UNSAVED, True)]
    assert said[-1].startswith("Removed.") and workspace.RECORD_UNSAVED in said[-1]
