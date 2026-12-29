"""Leftovers of the third review of the shared files. Temp folders, a faked output list, answered dialogs; the admin
copy is run unelevated or declined by a stand-in."""
from __future__ import annotations

import json
import os
import stat
import subprocess
import sys
import threading
import time
from contextlib import contextmanager
from pathlib import Path
from types import SimpleNamespace

import pytest

pytest.importorskip("PyQt6")
from PyQt6.QtWidgets import QPushButton, QVBoxLayout, QWidget

from squigmatch import apo_push, elevate, export, presets
from squigmatch.ui import settings_window, workspace
from squigmatch.ui.settings_window import SettingsWindow
from squigmatch_mobile import bridge

from tests.test_apo_push import HDMI, KA15, SPEAKERS, USER, block, push, snapshot
from tests.test_qt_apo_push import pc, qt_push  # noqa: F401 - pc is a fixture
from tests.test_round3_files import (EQ, REAL_ADMIN, _all_assigned, _protected, app, profiles,  # noqa: F401
                                     questions, settings, unelevated)

win = pytest.mark.skipif(sys.platform != "win32", reason="Windows only")
EDIT = b"Preamp: -7 dB # user edit\r\n"


def within(seconds, fn):
    """fn()'s result, failing rather than hanging if it takes longer."""
    box = {}

    def work():
        try:
            box["result"] = fn()
        except BaseException as e:  # noqa: BLE001 - handed back below
            box["error"] = e
    thread = threading.Thread(target=work, daemon=True)
    thread.start()
    thread.join(seconds)
    if thread.is_alive():
        pytest.fail(f"still running after {seconds} s")
    if "error" in box:
        raise box["error"]
    return box.get("result")


@contextmanager
def refusing_new_files(folder):
    """A real ACL, as on a protected Program Files folder: nothing new can be made in `folder`."""
    subprocess.run(["icacls", str(folder), "/deny", "*S-1-1-0:(WD,AD)"], check=True, capture_output=True)
    try:
        yield
    finally:
        subprocess.run(["icacls", str(folder), "/remove:d", "*S-1-1-0"], check=True, capture_output=True)


# ---- no endless search for a temp name
@win
def test_qt_asks_for_admin_rights_at_once_where_new_files_are_refused(pc, monkeypatch):
    cfg, _tmp, said = pc
    asked = []
    monkeypatch.setattr(elevate, "write_files_as_admin", lambda files, **k: asked.append(list(files)))
    monkeypatch.setattr(workspace, "_run_keeping_ui_alive", lambda fn: fn())
    with refusing_new_files(cfg):
        assert within(20, lambda: workspace.write_protected(None, said.append, {cfg / "config.txt": b"new"}, cfg))
    assert asked == [[cfg / "config.txt"]]


@win
def test_compose_says_no_permission_at_once_where_new_files_are_refused(pc):
    cfg = pc[0]
    push(cfg, "Mine")
    before = snapshot(cfg)
    with refusing_new_files(cfg):      # the same name again: config.txt stays, so no dated copy is tried first
        r = within(20, lambda: push(cfg, "Mine"))
    assert r["needs_admin"] is True and "no permission" in r["message"]
    assert snapshot(cfg) == before


@win
def test_a_preset_save_fails_at_once_where_new_files_are_refused(tmp_path):
    folder = tmp_path / "home"
    folder.mkdir()
    lib = presets.Library(folder / "presets.json")
    lib.save("One", EQ)
    with refusing_new_files(folder):
        with pytest.raises(OSError, match="Could not save"):
            within(20, lambda: lib.save("Two", EQ))


# ---- the retry must not overwrite another program's save
def busy_saving(monkeypatch, name, edit, times=1):
    """Another program holds `name`, saves `edit(n)` over it and lets go, just as we try to swap it."""
    real, calls = os.replace, []

    def replace(src, dst):
        if Path(dst).name == name and len(calls) < times:
            calls.append(1)
            Path(dst).write_bytes(edit(len(calls)))
            raise PermissionError(13, "denied")
        real(src, dst)
    monkeypatch.setattr(os, "replace", replace)
    return calls


def test_a_compose_push_keeps_an_edit_saved_while_it_waits(pc, monkeypatch):
    cfg = pc[0]
    busy_saving(monkeypatch, "config.txt", lambda n: EDIT)
    assert push(cfg, "Mine")["ok"]
    assert EDIT in (cfg / "config.txt").read_bytes() and block(cfg)["default"] == "Mine.txt"


def test_a_compose_push_over_a_config_that_keeps_changing_gives_up(pc, monkeypatch):
    cfg = pc[0]
    calls = busy_saving(monkeypatch, "config.txt", lambda n: b"# %d\r\n" % n, times=99)
    with pytest.raises(Exception, match="kept changing"):
        push(cfg, "Mine")
    assert len(calls) == 3 and (cfg / "config.txt").read_bytes() == b"# 3\r\n" and not (cfg / "Mine.txt").exists()


def test_a_compose_push_does_not_replace_a_profile_saved_while_it_waits(pc, monkeypatch):
    cfg = pc[0]
    push(cfg, "Mine")
    busy_saving(monkeypatch, "Mine.txt", lambda n: b"# my own\n")
    with pytest.raises(Exception, match="wasn't written by SquigMatch"):
        push(cfg, "Mine")
    assert (cfg / "Mine.txt").read_bytes() == b"# my own\n"


def test_a_qt_push_keeps_an_edit_saved_while_it_waits(pc, monkeypatch):
    cfg = pc[0]
    push(cfg, "old")
    busy_saving(monkeypatch, "config.txt", lambda n: EDIT + (cfg / "config.txt").read_bytes())
    assert qt_push(pc, monkeypatch, "new", None)
    assert EDIT in (cfg / "config.txt").read_bytes() and block(cfg)["default"] == "new.txt"


def holding(path, folder, then=None):
    """Hold `path` open (readable, not replaceable) until the admin copy's temp file shows up in `folder`; then
    `then()`, and let go."""
    fh = open(path, "rb")

    def release():
        end = time.monotonic() + 30
        while time.monotonic() < end and not list(folder.glob("*.squigmatch-tmp")):
            time.sleep(0.005)
        time.sleep(0.3)
        if then:
            then()
        fh.close()
    thread = threading.Thread(target=release, daemon=True)
    thread.start()
    return thread


@win
def test_the_admin_copy_waits_for_a_file_briefly_open_elsewhere(tmp_path):
    config = tmp_path / "config.txt"
    config.write_bytes(b"old")
    thread = holding(config, tmp_path)
    elevate.write_files_as_admin({config: b"new"}, expected={config: b"old"}, runner=unelevated)
    thread.join(5)
    assert config.read_bytes() == b"new"


@win
def test_the_admin_copy_keeps_an_edit_saved_while_it_waits(tmp_path):
    config, profile = tmp_path / "config.txt", tmp_path / "p.txt"
    config.write_bytes(b"old")
    thread = holding(config, tmp_path, lambda: config.write_bytes(b"user edit"))
    # config.txt goes first, so that the temp file seen is its own
    with pytest.raises(elevate.DestinationChanged):
        elevate.write_files_as_admin({config: b"new", profile: b"eq"}, expected={config: b"old", profile: None},
                                     runner=unelevated)
    thread.join(5)
    assert config.read_bytes() == b"user edit" and not profile.exists() and not list(tmp_path.glob("*.squigmatch-tmp"))


@win
def test_the_admin_copy_says_when_a_file_could_not_be_put_back(tmp_path):
    first, locked = tmp_path / "a.txt", tmp_path / "b.txt"
    first.write_bytes(b"old a")
    locked.write_bytes(b"old b")
    os.chmod(locked, stat.S_IREAD)
    held = []

    def hold():
        end = time.monotonic() + 30
        while time.monotonic() < end and not held:
            try:                            # the script swapping the file can refuse a read for a moment
                if first.read_bytes() == b"new a":
                    held.append(open(first, "rb"))
            except OSError:
                pass
            time.sleep(0.005)
    thread = threading.Thread(target=hold, daemon=True)
    thread.start()
    try:
        with pytest.raises(elevate.ElevationFailed, match="not every file could be put back"):
            elevate.write_files_as_admin({first: b"new a", locked: b"new b"}, runner=unelevated)
    finally:
        thread.join(5)
        for fh in held:
            fh.close()
        os.chmod(locked, stat.S_IWRITE)


# ---- held for reading only is not "no permission"
@win
def test_qt_does_not_ask_for_admin_rights_over_a_file_shared_only_for_reading(pc, monkeypatch):
    import ctypes
    from ctypes import wintypes
    cfg, _tmp, said = pc
    push(cfg, "Same")
    before = snapshot(cfg)
    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel32.CreateFileW.restype = wintypes.HANDLE
    monkeypatch.setattr(elevate, "write_files_as_admin", lambda *a, **k: pytest.fail("asked for admin rights"))
    handle = kernel32.CreateFileW(str(cfg / "config.txt"), 0x80000000, 1, None, 3, 0, None)   # share: read only
    try:
        assert qt_push(pc, monkeypatch, "Same", KA15) is False
    finally:
        kernel32.CloseHandle(wintypes.HANDLE(handle))
    assert snapshot(cfg) == before and "open in another program" in said[-1]


# ---- "Include :"
@pytest.mark.parametrize("guid", [None, KA15])
def test_a_block_written_with_a_space_before_the_colon_is_replaced(pc, guid):
    cfg = pc[0]
    push(cfg, "a")
    path = cfg / "config.txt"
    path.write_bytes(path.read_bytes().replace(b"Include: a.txt", b"Include : a.txt"))
    assert export.apo_managed_default(path.read_text()) == "a.txt"
    push(cfg, "b")
    assert b"a.txt" not in path.read_bytes() and path.read_bytes().count(b"b.txt") == 1


# ---- a remembered default is not one in use
def test_status_does_not_report_a_default_no_output_uses(pc, monkeypatch):
    cfg = pc[0]
    monkeypatch.setattr(bridge, "_find_apo_config_dir", lambda: cfg)
    push(cfg, "for-all")
    assert json.loads(bridge.apo_desk_status())["default_file"] == "for-all.txt"
    for name, guid in (("a", KA15), ("b", SPEAKERS), ("c", HDMI)):
        push(cfg, name, guid)
    assert json.loads(bridge.apo_desk_status())["default_file"] == ""


# ---- fixes no test held
def _meanwhile_in_admin(monkeypatch, pc, profile, config_too):
    """The profile can only be written by the admin copy, and becomes the user's own while its prompt is up."""
    cfg = pc[0]
    real = apo_push._replace

    def refuse(path, data, **kw):
        if Path(path).name == profile:
            raise PermissionError(13, "denied")
        real(path, data, **kw)
    calls = []

    def admin(files, *a, **k):
        calls.append(1)
        if len(calls) == 1:
            (cfg / profile).write_bytes(b"# my own\n")
        REAL_ADMIN(files, *a, runner=unelevated, **k)
    monkeypatch.setattr(apo_push, "_replace", refuse)
    monkeypatch.setattr(elevate, "write_files_as_admin", admin)


@win
@pytest.mark.parametrize("activate", [True, False])
def test_a_profile_changed_during_the_admin_prompt_is_asked_about(pc, monkeypatch, activate):
    cfg = pc[0]
    push(cfg, "x")
    if not activate:
        (cfg / "config.txt").write_bytes(USER.encode())
    _meanwhile_in_admin(monkeypatch, pc, "x.txt", activate)
    asked = questions(monkeypatch, lambda title, text: False)
    assert qt_push(pc, monkeypatch, "x", None) is False
    assert (cfg / "x.txt").read_bytes() == b"# my own\n" and asked[-1][0] == "Replace this file?"


def test_a_settings_row_removes_the_file_it_shows(pc, monkeypatch):
    cfg = pc[0]
    push(cfg, "A", KA15)
    removed = []
    holder = QWidget()
    window = settings(pc, monkeypatch)
    window.apo_box = QVBoxLayout(holder)
    window._remove_apo = lambda guid, shown=None: removed.append((guid, shown))
    SettingsWindow._refresh_apo(window)
    [button] = [b for b in holder.findChildren(QPushButton) if b.isEnabled()]
    button.click()
    assert removed == [(KA15, "A.txt")]


def test_a_refused_remove_refreshes_the_list(pc, monkeypatch):
    cfg = pc[0]
    push(cfg, "B", KA15)
    window, refreshed = settings(pc, monkeypatch), []
    window._refresh_apo = lambda: refreshed.append(1)
    SettingsWindow._remove_apo(window, KA15, "A.txt")
    assert refreshed == [1]


@pytest.mark.parametrize("times,said_last", [(1, "Removed."), (99, "kept changing")])
def test_remove_starts_again_when_a_file_changes_under_it(pc, monkeypatch, times, said_last):
    cfg, _tmp, said = pc
    push(cfg, "A", KA15)
    real, calls = settings_window.write_protected, []

    def moved(*a, **k):
        calls.append(1)
        if len(calls) <= times:
            raise elevate.DestinationChanged("changed")
        return real(*a, **k)
    monkeypatch.setattr(settings_window, "write_protected", moved)
    SettingsWindow._remove_apo(settings(pc, monkeypatch), KA15, "A.txt")
    assert said_last in said[-1] and len(calls) == min(times + 1, 3)


def test_qt_names_the_outputs_on_the_default_that_share_the_name(pc, monkeypatch):
    cfg = pc[0]
    push(cfg, "HD600")
    asked = questions(monkeypatch, lambda title, text: False)
    assert qt_push(pc, monkeypatch, "hd600", KA15) is False
    assert "Speakers" in asked[0][1] and "HDMI" in asked[0][1]


def test_compose_names_the_dated_copy_when_it_cannot_put_the_profile_back(pc, monkeypatch):
    cfg = pc[0]
    push(cfg, "Mine")
    real, profile = os.replace, []

    def replace(src, dst):
        if Path(dst).name == "config.txt" or (Path(dst).name == "Mine.txt" and profile):
            raise OSError(28, "No space left on device")
        if Path(dst).name == "Mine.txt":
            profile.append(1)
        real(src, dst)
    monkeypatch.setattr(os, "replace", replace)
    with pytest.raises(Exception, match="already holds the new EQ") as e:
        push(cfg, "Mine", KA15)
    assert any(str(p) in str(e.value) for p in cfg.glob("config.txt" + apo_push.BACKUP_TAG + "*"))


# ---- undoing a push leaves a file another program saved over the new profile
def _then_config_fails(monkeypatch, profile):
    """config.txt can't be written, and by then another program has saved its own content over the new profile."""
    real = apo_push._replace

    def replace(path, data, **k):
        if path.name == "config.txt":
            profile.write_bytes(EDIT)
            raise OSError(28, "No space left on device")
        real(path, data, **k)
    monkeypatch.setattr(apo_push, "_replace", replace)


def test_a_failed_compose_push_keeps_what_another_program_saved_as_the_new_profile(pc, monkeypatch):
    cfg = pc[0]
    _then_config_fails(monkeypatch, cfg / "New.txt")
    with pytest.raises(Exception, match="Another program changed .*New.txt.*left as it is"):
        push(cfg, "New")
    assert (cfg / "New.txt").read_bytes() == EDIT


def test_a_failed_qt_push_keeps_what_another_program_saved_as_the_new_profile(pc, monkeypatch):
    cfg, _tmp, said = pc
    _then_config_fails(monkeypatch, cfg / "New.txt")
    assert qt_push(pc, monkeypatch, "New", KA15) is False
    assert (cfg / "New.txt").read_bytes() == EDIT and "Nothing was changed" not in said[-1]


@win
def test_the_admin_copy_keeps_what_another_program_saved_as_a_new_file(tmp_path):
    new, locked = tmp_path / "new.txt", tmp_path / "b.txt"
    locked.write_bytes(b"old b")
    os.chmod(locked, stat.S_IREAD)

    def save():
        end = time.monotonic() + 30
        while time.monotonic() < end:
            try:
                if new.read_bytes() == b"new":
                    new.write_bytes(EDIT)
                    return
            except OSError:
                pass
            time.sleep(0.005)
    thread = threading.Thread(target=save, daemon=True)
    thread.start()
    try:
        with pytest.raises(elevate.ElevationFailed, match="not every file could be put back"):
            elevate.write_files_as_admin({new: b"new", locked: b"new b"}, runner=unelevated)
        assert new.read_bytes() == EDIT
    finally:
        thread.join(5)
        os.chmod(locked, stat.S_IWRITE)


def test_a_compose_push_that_gives_up_leaves_no_dated_copies(pc, monkeypatch):
    cfg = pc[0]
    push(cfg, "Same")
    before = sorted(p.name for p in cfg.iterdir())
    real = apo_push._replace

    def replace(path, data, **k):
        if path.name == "config.txt":
            raise apo_push.DestinationChanged("changed")
        real(path, data, **k)
    monkeypatch.setattr(apo_push, "_replace", replace)
    with pytest.raises(Exception, match="kept changing"):
        push(cfg, "Other")
    assert sorted(p.name for p in cfg.iterdir()) == before
