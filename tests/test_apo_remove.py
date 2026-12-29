"""Removing a profile from Equalizer APO's config.txt, and what status lists (B5). Temp folders only; the output
list is faked."""
from __future__ import annotations

import json
import os
import shutil
import sys
from pathlib import Path
from types import SimpleNamespace

import pytest

from squigmatch import apo_outputs, apo_push
from squigmatch.hwpeq import service
from squigmatch.hwpeq.model import DeviceError
from squigmatch_mobile import bridge

from tests import test_apo_push
from tests.test_apo_push import HDMI, KA15, SPEAKERS, USER, block, out, problem, push, qt_setup, snapshot

pc = test_apo_push.pc     # the fixture
win = pytest.mark.skipif(sys.platform != "win32", reason="Windows only")


def remove(cfg, guid, expected):
    return json.loads(bridge.apo_desk_remove(guid, expected, str(cfg)))


def status(monkeypatch, cfg):
    monkeypatch.setattr(bridge, "_find_apo_config_dir", lambda: cfg)
    return json.loads(bridge.apo_desk_status())


def backups(cfg):
    return [p for p in cfg.iterdir() if p.name.startswith("config.txt" + apo_push.BACKUP_TAG)]


def test_removing_one_of_two_outputs_keeps_the_other_and_a_copy(pc):
    cfg, _outputs, record = pc
    push(cfg, "ka", KA15)
    push(cfg, "sp", SPEAKERS)
    before = (cfg / "config.txt").read_bytes()
    r = remove(cfg, KA15.upper(), "KA.txt")
    assert r["ok"] and r["message"] == "Removed. Equalizer APO's config.txt was updated."
    assert block(cfg)["outputs"] == {SPEAKERS: "sp.txt"}
    assert Path(r["backup"]).read_bytes() == before and Path(r["backup"]).parent == cfg
    assert (cfg / "config.txt").read_bytes().startswith(USER.encode())
    assert (cfg / "ka.txt").exists()       # the profile file is the user's to delete
    assert list(apo_outputs.load_assignments(record)["outputs"]) == [SPEAKERS]


def test_removing_all_outputs_leaves_only_the_users_own_lines(pc):
    cfg, _outputs, _record = pc
    push(cfg, "for-all")
    r = remove(cfg, "", "for-all.txt")
    assert r["ok"] and b"for-all" not in (cfg / "config.txt").read_bytes()
    assert (cfg / "config.txt").read_bytes().startswith(USER.encode())


def test_removing_the_default_keeps_the_outputs_own_profiles(pc):
    cfg, _outputs, _record = pc
    qt_setup(cfg)
    assert remove(cfg, None, "peace.txt")["ok"]
    assert block(cfg)["outputs"] == {KA15: "ka15.txt"} and block(cfg)["default"] is None


@pytest.mark.parametrize("encoding, bom", [("utf-16-le", b"\xff\xfe"), ("cp1252", b""), ("utf-8", b"\xef\xbb\xbf")])
def test_lines_squigmatch_did_not_write_are_kept_byte_for_byte(pc, encoding, bom):
    cfg, _outputs, _record = pc
    mine = bom + "Preamp: -1 dB\r\n# caf\u00e9\nInclude: mine.txt\r\n".encode(encoding)
    (cfg / "config.txt").write_bytes(mine)
    push(cfg, "ka", KA15)
    push(cfg, "sp", SPEAKERS)
    assert remove(cfg, KA15, "ka.txt")["ok"]
    assert (cfg / "config.txt").read_bytes().startswith(mine)
    assert remove(cfg, SPEAKERS, "sp.txt")["ok"]
    after = (cfg / "config.txt").read_bytes()
    assert after.startswith(mine) and b"SquigMatch" not in after


@pytest.mark.parametrize("expected", ["old.txt", "", None])
def test_nothing_is_removed_when_config_txt_changed_since_it_was_shown(pc, expected):
    cfg, _outputs, _record = pc
    push(cfg, "new", KA15)
    before = snapshot(cfg)
    with pytest.raises(Exception, match="changed since this list was shown") as e:
        remove(cfg, KA15, expected)
    assert problem(e)["code"] == "apo_changed" and snapshot(cfg) == before


def test_an_output_with_no_profile_is_refused(pc):
    cfg, _outputs, _record = pc
    push(cfg, "for-all")
    before = snapshot(cfg)
    with pytest.raises(Exception, match="changed since this list was shown"):
        remove(cfg, KA15, "for-all.txt")
    assert snapshot(cfg) == before


def test_an_unreadable_block_changes_nothing(pc):
    cfg, _outputs, _record = pc
    push(cfg, "ka", KA15)
    (cfg / "config.txt").write_bytes((cfg / "config.txt").read_bytes().replace(b"Include: ka.txt", b"Preamp: -9 dB"))
    before = snapshot(cfg)
    with pytest.raises(Exception, match="can't read its own block") as e:
        remove(cfg, KA15, "ka.txt")
    assert problem(e)["code"] == "apo_block_unreadable" and snapshot(cfg) == before


@win
def test_a_config_held_by_another_program_is_left_as_it_is(pc, monkeypatch):
    import ctypes
    from ctypes import wintypes
    cfg, _outputs, _record = pc
    push(cfg, "ka", KA15)
    before = snapshot(cfg)
    monkeypatch.setattr(apo_push, "REPLACE_WAIT_S", 0.2)
    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel32.CreateFileW.restype = wintypes.HANDLE
    handle = kernel32.CreateFileW(str(cfg / "config.txt"), 0x80000000, 1, None, 3, 0, None)   # share: read only
    try:
        with pytest.raises(Exception, match="open in another program.*Nothing was changed") as e:
            remove(cfg, KA15, "ka.txt")
    finally:
        kernel32.CloseHandle(wintypes.HANDLE(handle))
    assert problem(e)["code"] == "apo_write_failed" and snapshot(cfg) == before


def test_a_file_that_keeps_changing_ends_in_a_plain_error(pc, monkeypatch):
    cfg, _outputs, _record = pc
    push(cfg, "ka", KA15)
    before = snapshot(cfg)

    def moved(*a, **k):
        raise apo_push.DestinationChanged("changed")
    monkeypatch.setattr(apo_push, "_replace", moved)
    with pytest.raises(Exception, match="Nothing was removed.*kept changing"):
        remove(cfg, KA15, "ka.txt")
    assert snapshot(cfg) == before


def test_a_line_added_between_the_read_and_the_swap_is_kept(pc, monkeypatch):
    cfg, _outputs, _record = pc
    push(cfg, "ka", KA15)
    theirs = b"Preamp: -7 dB\r\n" + (cfg / "config.txt").read_bytes()
    real, calls = apo_push._copy_aside, []

    def meanwhile(path, data):
        copy = real(path, data)
        if not calls:       # another program saves, once, after config.txt was read
            (cfg / "config.txt").write_bytes(theirs)
        calls.append(copy)
        return copy
    monkeypatch.setattr(apo_push, "_copy_aside", meanwhile)
    r = remove(cfg, KA15, "ka.txt")
    after = (cfg / "config.txt").read_bytes()
    assert r["ok"] and after.startswith(b"Preamp: -7 dB\r\n") and b"ka.txt" not in after
    assert Path(r["backup"]).read_bytes() == theirs and len(backups(cfg)) == 2     # the push's and this one


def test_remove_waits_for_the_apo_lock(pc, monkeypatch):
    cfg, _outputs, _record = pc
    push(cfg, "ka", KA15)
    before = snapshot(cfg)
    monkeypatch.setattr(apo_push, "LOCK_WAIT_S", 0.2)
    with apo_push.apo_lock():
        with pytest.raises(Exception, match="writing to Equalizer APO"):
            remove(cfg, KA15, "ka.txt")
    assert snapshot(cfg) == before


def test_a_record_that_cannot_be_saved_is_said(pc, monkeypatch):
    cfg, _outputs, _record = pc
    push(cfg, "ka", KA15)
    monkeypatch.setattr(apo_outputs, "save_assignments", lambda *a, **k: False)
    r = remove(cfg, KA15, "ka.txt")
    assert r["ok"] and r["record_saved"] is False and apo_push.RECORD_UNSAVED in r["message"]


def test_a_remove_not_begun_at_close_writes_nothing(pc):
    cfg, _outputs, _record = pc
    push(cfg, "ka", KA15)
    service.call_finished()
    before = snapshot(cfg)
    service.close_for_writes()
    try:
        with pytest.raises(DeviceError, match="Nothing was written"):
            remove(cfg, KA15, "ka.txt")
    finally:
        service._writes._closing = False
    assert snapshot(cfg) == before


def test_status_lists_assignments_with_outputs_that_are_not_there(pc, monkeypatch):
    cfg, outputs, _record = pc
    push(cfg, "for-all")
    push(cfg, "ka", KA15)
    push(cfg, "sp", SPEAKERS)
    outputs[:] = [out(KA15, "KA15"), out(SPEAKERS, "Speakers", active=False), out(HDMI, "HDMI")]
    listed = status(monkeypatch, cfg)["assignments"]
    assert listed == [
        {"guid": "", "label": "All other outputs", "file": "for-all.txt", "connected": True},
        {"guid": KA15, "label": "KA15", "file": "ka.txt", "connected": True},
        {"guid": SPEAKERS, "label": "Speakers", "file": "sp.txt", "connected": False}]
    outputs[:] = [out(HDMI, "HDMI")]        # both unplugged and forgotten by Windows: the names are remembered
    listed = status(monkeypatch, cfg)["assignments"]
    assert [(a["label"], a["connected"]) for a in listed[1:]] == [("KA15", False), ("Speakers", False)]
    assert remove(cfg, KA15, "ka.txt")["ok"] and block(cfg)["outputs"] == {SPEAKERS: "sp.txt"}


def test_status_calls_a_lone_default_all_outputs_and_lists_nothing_without_apo(pc, monkeypatch):
    cfg, _outputs, _record = pc
    push(cfg, "for-all")
    assert [a["label"] for a in status(monkeypatch, cfg)["assignments"]] == ["All outputs"]
    assert status(monkeypatch, None)["assignments"] == []


@pytest.mark.parametrize("name", ["config", "CONFIG", " config "])
def test_the_name_of_apos_own_file_is_refused_not_renamed(pc, name):
    cfg, _outputs, _record = pc
    before = snapshot(cfg)
    with pytest.raises(Exception, match="own settings file.*Nothing was changed") as e:
        push(cfg, name)
    assert problem(e)["code"] == "apo_reserved_name" and snapshot(cfg) == before


def test_qt_and_the_bridge_write_the_same_bytes(pc, monkeypatch, tmp_path):
    pytest.importorskip("PyQt6")
    from squigmatch.ui.settings_window import SettingsWindow
    cfg, _outputs, _record = pc
    push(cfg, "for-all")
    push(cfg, "ka", KA15)
    push(cfg, "sp", SPEAKERS)
    for old in backups(cfg):
        old.unlink()
    theirs = tmp_path / "qt-config"
    shutil.copytree(cfg, theirs)
    said = []
    for guid, file in ((KA15, "ka.txt"), (None, "for-all.txt")):
        assert remove(cfg, guid, file)["ok"]
        monkeypatch.setattr("squigmatch.ui.settings_window.find_apo_config_dir", lambda: theirs)
        window = SimpleNamespace(apo_status=SimpleNamespace(setText=said.append), _refresh_apo=lambda: None)
        SettingsWindow._remove_apo(window, guid, file)
        assert said[-1].startswith("Removed.")
        assert (theirs / "config.txt").read_bytes() == (cfg / "config.txt").read_bytes()
    assert sorted(p.read_bytes() for p in backups(theirs)) == sorted(p.read_bytes() for p in backups(cfg))
    assert os.path.exists(theirs / "ka.txt")


def test_status_and_remove_use_the_folder_the_user_chose(pc, monkeypatch, tmp_path):
    cfg, _outputs, _record = pc
    push(cfg, "for-all")
    installed = tmp_path / "installed"
    installed.mkdir()
    monkeypatch.setattr(bridge, "_find_apo_config_dir", lambda: installed)
    chosen = json.loads(bridge.apo_desk_status(str(cfg)))
    assert chosen["found"] and chosen["config_dir"] == str(cfg) and chosen["has_config"]
    assert [a["file"] for a in chosen["assignments"]] == ["for-all.txt"]
    empty = json.loads(bridge.apo_desk_status())
    assert empty["config_dir"] == str(installed) and not empty["has_config"] and empty["assignments"] == []


@pytest.mark.parametrize("folder", ["gone", "cfg-file"])
def test_a_chosen_folder_that_is_not_there_is_not_swapped_for_the_installed_one(pc, monkeypatch, tmp_path, folder):
    cfg, _outputs, _record = pc
    push(cfg, "for-all")
    (tmp_path / "cfg-file").write_text("x")
    monkeypatch.setattr(bridge, "_find_apo_config_dir", lambda: cfg)
    r = json.loads(bridge.apo_desk_status(str(tmp_path / folder)))
    assert not r["found"] and r["config_dir"] == "" and r["assignments"] == []
    with pytest.raises(FileNotFoundError):
        bridge.apo_desk_remove("", "for-all.txt", str(tmp_path / folder))
