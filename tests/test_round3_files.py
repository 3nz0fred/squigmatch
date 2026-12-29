"""Third review, shared files: the APO push/remove of both apps and the preset library. Temp folders, a faked
output list, answered dialogs; the admin copy is run unelevated or declined by a stand-in."""
from __future__ import annotations

import json
import os
import stat
import subprocess
import sys
from pathlib import Path
from types import SimpleNamespace

import pytest

pytest.importorskip("PyQt6")
from PyQt6.QtWidgets import QApplication

from squigmatch import apo_push, elevate, export, presets, squig
from squigmatch.ui import workspace
from squigmatch.ui.settings_window import SettingsWindow

from tests.test_apo_push import HDMI, KA15, SPEAKERS, USER, block, preview, push, snapshot
from tests.test_qt_apo_push import backups, pc, qt_push  # noqa: F401 - pc is a fixture

win = pytest.mark.skipif(sys.platform != "win32", reason="Windows only")
REAL_ADMIN = elevate.write_files_as_admin
MINE = b"# my own\nPreamp: -2 dB\n"


@pytest.fixture(scope="module", autouse=True)
def app():
    yield QApplication.instance() or QApplication([])      # the admin write runs a local event loop


def unelevated(exe, params, timeout_s):
    return subprocess.run(f'"{exe}" {params}', timeout=timeout_s, shell=False).returncode


def questions(monkeypatch, answer):
    """Record every question; `answer(title, text)` says yes or no."""
    asked = []
    button = workspace.QMessageBox.StandardButton

    def ask(_parent, title, text, *a):
        asked.append((title, text))
        return button.Yes if answer(title, text) else button.No
    monkeypatch.setattr(workspace.QMessageBox, "question", ask)
    return asked


def settings(pc, monkeypatch):
    cfg, tmp, said = pc
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp / "qt")
    monkeypatch.setattr("squigmatch.ui.settings_window.find_apo_config_dir", lambda: cfg)
    window = SimpleNamespace(apo_status=SimpleNamespace(setText=said.append), _refresh_apo=lambda: None)
    window._apo_state = lambda: SettingsWindow._apo_state(window)
    return window


def profiles(cfg):
    return {n: b for n, b in snapshot(cfg).items() if apo_push.BACKUP_TAG not in n}


# ---- shared-files-1
@pytest.mark.parametrize("replace", [False, True])
def test_a_file_that_appears_while_qt_asks_is_not_replaced_unasked(pc, monkeypatch, replace):
    cfg = pc[0]

    def answer(title, _text):
        if title.startswith("Activate"):
            (cfg / "peace.txt").write_bytes(MINE)
            return True
        return replace
    asked = questions(monkeypatch, answer)
    assert qt_push(pc, monkeypatch, "peace", None) is replace
    assert [t for t, _ in asked] == ["Activate in Equalizer APO?", "Replace this file?"]
    if replace:
        copies = [p.read_bytes() for p in cfg.glob("peace.txt" + apo_push.BACKUP_TAG + "*")]
        assert copies == [MINE]
    else:
        assert (cfg / "peace.txt").read_bytes() == MINE and (cfg / "config.txt").read_bytes() == USER.encode()


# ---- shared-files-3
def _protected(monkeypatch, meanwhile):
    """config.txt can only be written by the admin copy; `meanwhile()` runs while its prompt is up."""
    real = apo_push._replace

    def refuse(path, data, **kw):
        if Path(path).name == "config.txt":
            raise PermissionError(13, "denied")
        real(path, data, **kw)

    def admin(files, *a, **k):
        meanwhile()
        REAL_ADMIN(files, *a, runner=unelevated, **k)
    real_write = Path.write_bytes

    def write(self, data):
        if self.name == "config.txt" and not admin.outside:
            raise PermissionError(13, "denied")
        return real_write(self, data)
    admin.outside = False
    monkeypatch.setattr(apo_push, "_replace", refuse)
    monkeypatch.setattr(Path, "write_bytes", write)
    monkeypatch.setattr(elevate, "write_files_as_admin", admin)

    def other_program(data):
        admin.outside = True
        try:
            (meanwhile.cfg / "config.txt").write_bytes(data)
        finally:
            admin.outside = False
    return other_program


@win
def test_a_config_edit_made_during_the_admin_prompt_is_kept(pc, monkeypatch):
    cfg = pc[0]
    push(cfg, "for-ka15", KA15)
    calls = []

    def meanwhile():
        calls.append(1)
        if len(calls) == 1:
            other(b"Preamp: -7 dB\r\n" + (cfg / "config.txt").read_bytes())
    meanwhile.cfg = cfg
    other = _protected(monkeypatch, meanwhile)
    assert qt_push(pc, monkeypatch, "for-all", None)
    assert b"Preamp: -7 dB" in (cfg / "config.txt").read_bytes() and len(calls) == 2
    assert block(cfg)["default"] == "for-all.txt" and block(cfg)["outputs"] == {KA15: "for-ka15.txt"}


@win
def test_a_config_that_keeps_changing_ends_in_a_plain_error(pc, monkeypatch):
    cfg, _tmp, said = pc
    push(cfg, "for-ka15", KA15)
    calls = []

    def meanwhile():
        calls.append(1)
        other(b"# %d\r\n" % len(calls) + (cfg / "config.txt").read_bytes())
    meanwhile.cfg = cfg
    other = _protected(monkeypatch, meanwhile)
    assert qt_push(pc, monkeypatch, "for-all", None) is False
    assert len(calls) == 3 and "kept changing" in said[-1] and not (cfg / "for-all.txt").exists()


@win
@pytest.mark.parametrize("before", [b"other", None])
def test_the_admin_copy_writes_nothing_over_a_changed_file(tmp_path, before):
    dest, profile = tmp_path / "config.txt", tmp_path / "p.txt"
    dest.write_bytes(b"now")
    with pytest.raises(elevate.DestinationChanged):
        elevate.write_files_as_admin({profile: b"new", dest: b"new"}, expected={dest: before, profile: None},
                                     runner=unelevated)
    assert dest.read_bytes() == b"now" and not profile.exists()


# ---- shared-files-4
@win
def test_the_admin_copy_rolls_the_profile_back_when_config_cannot_be_written(tmp_path):
    old, new, copy = tmp_path / "Same.txt", tmp_path / "New.txt", tmp_path / ("x" + apo_push.BACKUP_TAG + "1")
    config = tmp_path / "config.txt"
    old.write_bytes(b"old eq")
    config.write_bytes(b"old config")
    os.chmod(config, stat.S_IREAD)
    try:
        with pytest.raises(elevate.ElevationFailed, match="nothing was changed"):
            elevate.write_files_as_admin({copy: b"old config", old: b"new eq", new: b"new", config: b"new config"},
                                         keep=[copy], runner=unelevated)
    finally:
        os.chmod(config, stat.S_IWRITE)
    assert old.read_bytes() == b"old eq" and not new.exists() and config.read_bytes() == b"old config"
    assert copy.read_bytes() == b"old config" and not list(tmp_path.glob("*.tmp"))


@win
def test_a_declined_prompt_leaves_the_live_profile_as_it_was(pc, monkeypatch):
    cfg, _tmp, said = pc
    push(cfg, "Same")
    before = profiles(cfg)

    def declined(*a, **k):
        raise elevate.ElevationCancelled()
    monkeypatch.setattr(elevate, "write_files_as_admin", declined)
    os.chmod(cfg / "config.txt", stat.S_IREAD)
    try:
        assert qt_push(pc, monkeypatch, "Same", KA15) is False
    finally:
        os.chmod(cfg / "config.txt", stat.S_IWRITE)
    assert profiles(cfg) == before and "nothing was changed" in said[-1]


def test_a_full_disk_leaves_the_profile_and_config_as_they_were(pc, monkeypatch):
    cfg, _tmp, said = pc
    push(cfg, "Same")
    before = profiles(cfg)
    for owner, name in ((apo_push, "_replace"), (Path, "write_bytes")):
        def fail(path, data, real=getattr(owner, name), **kw):
            if Path(path).name == "config.txt":
                raise OSError(28, "No space left on device")
            return real(path, data, **kw)
        monkeypatch.setattr(owner, name, fail)
    assert qt_push(pc, monkeypatch, "Same", KA15) is False
    assert profiles(cfg) == before and "Nothing was changed" in said[-1] and "No space" in said[-1]


# ---- missed 1
@pytest.mark.parametrize("edit", ["# mine", "", "Preamp: -3 dB"])
def test_a_hand_edited_single_profile_block_is_left_alone(pc, monkeypatch, edit):
    cfg = pc[0]
    push(cfg, "for-all")
    path = cfg / "config.txt"
    path.write_bytes(path.read_bytes().replace(b"Include: for-all.txt", edit.encode() + b"\r\nInclude: for-all.txt"))
    before = snapshot(cfg)
    with pytest.raises(ValueError):
        export.apo_read_block(path.read_text())
    assert qt_push(pc, monkeypatch, "new", None) is False
    with pytest.raises(Exception, match="can't read its own block"):
        push(cfg, "new")
    assert snapshot(cfg) == before


# ---- shared-files-6, missed 3
def test_qt_asks_before_changing_another_outputs_profile(pc, monkeypatch):
    cfg = pc[0]
    push(cfg, "HD600", SPEAKERS)
    before = snapshot(cfg)
    asked = questions(monkeypatch, lambda title, text: False)
    assert qt_push(pc, monkeypatch, "hd600", KA15) is False
    assert len(asked) == 1 and "Speakers" in asked[0][1] and snapshot(cfg) == before


def test_a_push_to_all_others_names_an_output_that_uses_the_same_file(pc):
    cfg = pc[0]
    push(cfg, "HD600", SPEAKERS)
    assert "Speakers already uses hd600.txt" in push(cfg, "hd600")["message"]


# ---- shared-files-7
def test_a_file_briefly_open_elsewhere_is_waited_for(pc, monkeypatch):
    cfg = pc[0]
    real, tries = os.replace, []

    def busy(src, dst):
        if Path(dst).name == "config.txt" and len(tries) < 3:
            tries.append(1)
            raise PermissionError(13, "denied")
        real(src, dst)
    monkeypatch.setattr(os, "replace", busy)
    assert push(cfg, "Mine")["ok"] and len(tries) == 3


def test_a_file_held_open_says_so(pc, monkeypatch):
    cfg = pc[0]
    real = os.replace

    def busy(src, dst):
        if Path(dst).name == "config.txt":
            raise PermissionError(13, "denied")
        real(src, dst)
    monkeypatch.setattr(os, "replace", busy)
    with pytest.raises(Exception, match="open in another program"):
        push(cfg, "Mine")


def test_qt_does_not_ask_for_admin_rights_over_a_file_that_is_only_held_open(pc, monkeypatch):
    cfg, _tmp, said = pc
    push(cfg, "Same")
    before = snapshot(cfg)
    real = os.replace

    def busy(src, dst):
        if Path(dst).name == "config.txt":
            raise PermissionError(13, "denied")
        real(src, dst)
    monkeypatch.setattr(os, "replace", busy)
    monkeypatch.setattr(elevate, "write_files_as_admin", lambda *a, **k: pytest.fail("asked for admin rights"))
    assert qt_push(pc, monkeypatch, "Same", KA15) is False
    assert snapshot(cfg) == before and "open in another program" in said[-1]


# ---- shared-files-8
EQ = {"preamp": -2.0, "bands": [{"type": "PK", "fc": 1000, "gain": 2, "q": 1}]}


def test_a_change_that_cannot_be_saved_is_not_kept_in_memory(tmp_path, monkeypatch):
    lib = presets.Library(tmp_path / "presets.json")
    one = lib.save("One", EQ)
    before = lib.list()

    def held(*_a):
        raise PermissionError(13, "denied")
    monkeypatch.setattr(presets.safe_file, "write", held)
    for change in (lambda: lib.save("Two", EQ), lambda: lib.delete(one.id), lambda: lib.rename(one.id, "x"),
                   lambda: lib.set_favourite(one.id), lambda: lib.duplicate(one.id),
                   lambda: lib.update_eq(one.id, {"preamp": -9})):
        with pytest.raises(OSError):
            change()
        assert lib.list() == before


# ---- shared-files-2, -5
def _all_assigned(cfg):
    push(cfg, "for-all")
    for name, guid in (("a", KA15), ("b", SPEAKERS), ("c", HDMI)):
        push(cfg, name, guid)


def test_the_default_comes_back_when_an_output_is_freed(pc, monkeypatch):
    cfg = pc[0]
    _all_assigned(cfg)
    assert block(cfg)["default"] == "for-all.txt" and block(cfg)["others"] == []
    window = settings(pc, monkeypatch)
    SettingsWindow._remove_apo(window, HDMI, "c.txt")
    assert block(cfg)["default"] == "for-all.txt" and block(cfg)["others"] == [HDMI]


@pytest.mark.parametrize("remembered", [True, False])
def test_a_default_push_that_reaches_no_output_is_refused(pc, monkeypatch, remembered):
    cfg, _tmp, said = pc
    if remembered:
        _all_assigned(cfg)
    else:
        for name, guid in (("a", KA15), ("b", SPEAKERS), ("c", HDMI)):
            push(cfg, name, guid)
    before = snapshot(cfg)
    assert qt_push(pc, monkeypatch, "new", None) is False
    assert "Nothing would play new.txt" in said[-1] and snapshot(cfg) == before
    with pytest.raises(Exception, match="Nothing would play"):
        preview(cfg, "new")


# ---- shared-files-10, -11
def test_remove_leaves_a_profile_the_row_did_not_show(pc, monkeypatch):
    cfg, _tmp, said = pc
    push(cfg, "A", KA15)
    push(cfg, "B", KA15)
    before = snapshot(cfg)
    SettingsWindow._remove_apo(settings(pc, monkeypatch), KA15, "A.txt")
    assert snapshot(cfg) == before and "changed" in said[-1]


def test_qt_asks_again_when_the_block_is_removed_while_its_dialog_is_open(pc, monkeypatch):
    cfg = pc[0]
    push(cfg, "old")
    asked = questions(monkeypatch, lambda title, text: False)

    def dialog(*_a):
        (cfg / "config.txt").write_bytes(USER.encode())
        return "new", ""
    assert qt_push(pc, monkeypatch, "new", None, dialog)
    assert [t for t, _ in asked] == ["Activate in Equalizer APO?"]
    assert (cfg / "config.txt").read_bytes() == USER.encode()


def test_a_no_does_not_overwrite_a_profile_that_has_just_become_active(pc, monkeypatch):
    cfg, tmp, said = pc

    def answer(_title, _text):
        monkeypatch.setattr(squig, "CONFIG_DIR", tmp / "compose")
        push(cfg, "x")
        monkeypatch.setattr(squig, "CONFIG_DIR", tmp / "qt")
        answer.live = (cfg / "x.txt").read_bytes() + b"# compose\n"
        (cfg / "x.txt").write_bytes(answer.live)
        return False
    questions(monkeypatch, answer)
    assert qt_push(pc, monkeypatch, "x", None) is False
    assert (cfg / "x.txt").read_bytes() == answer.live and "left as it is" in said[-1]


# ---- shared-files-12, missed 4 and 5
def _library(path, *names, broken=None):
    lib = presets.Library(path)
    for n in names:
        lib.save(n, EQ)
    if broken:
        data = json.loads(path.read_text(encoding="utf-8"))
        next(p for p in data["presets"] if p["name"] == broken)["eq"]["bands"][0].pop("q")
        path.write_text(json.dumps(data), encoding="utf-8")
    return lib


def test_load_does_not_move_a_library_that_has_just_been_saved(tmp_path, monkeypatch):
    path = tmp_path / "presets.json"
    _library(path, "Good")
    good = path.read_bytes()
    path.write_bytes(b"damaged")
    real = Path.read_bytes

    def read(self):
        data = real(self)
        if self == path and data == b"damaged":
            path.write_bytes(good)      # another window saves just after our read
        return data
    monkeypatch.setattr(Path, "read_bytes", read)
    lib = presets.Library(path)
    assert path.exists() and [p.name for p in lib.list()] == ["Good"]


def test_loading_a_damaged_file_keeps_the_presets_in_memory(tmp_path):
    path = tmp_path / "presets.json"
    lib = _library(path, "Good")
    path.write_bytes(b"damaged")
    lib.load()
    assert [p.name for p in lib.presets] == ["Good"] and (tmp_path / "presets.json.bak").read_bytes() == b"damaged"


def test_an_unreadable_preset_is_copied_aside_before_it_is_dropped(tmp_path):
    path = tmp_path / "presets.json"
    _library(path, "One", "Two", broken="Two")
    original = path.read_bytes()
    lib = presets.Library(path)
    lib.save("Three", EQ)
    lib.save("Four", EQ)
    assert [p.read_bytes() for p in tmp_path.glob("presets.json*.bak")] == [original]


def test_saving_works_again_once_the_damaged_file_is_deleted(tmp_path, monkeypatch):
    path = tmp_path / "presets.json"
    path.write_bytes(b"damaged")

    def held(src, dst):
        raise PermissionError(13, "denied")
    with monkeypatch.context() as m:
        m.setattr(os, "replace", held)
        lib = presets.Library(path)
    assert lib._blocked
    path.unlink()
    lib.save("New", EQ)
    assert [p.name for p in presets.Library(path).list()] == ["New"]
