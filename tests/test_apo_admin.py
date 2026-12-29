"""Push and remove where Windows refuses the write (B6): nothing is elevated until allow_admin, and every answer of
the admin copy is told. Temp folders only; the "admin copy" is the same script run unelevated, or a stand-in."""
from __future__ import annotations

import json
import os
import subprocess
import sys
import time
from pathlib import Path

import pytest

from squigmatch import apo_push, elevate
from squigmatch_mobile import bridge

from tests import test_apo_push
from tests.test_apo_push import KA15, SPEAKERS, block, eq, problem, push, snapshot

pc = test_apo_push.pc     # the fixture
pytestmark = pytest.mark.skipif(sys.platform != "win32", reason="Windows only")
REPO = Path(__file__).resolve().parents[1]


def unelevated(exe, params, timeout_s):
    return subprocess.run(f'"{exe}" {params}', timeout=timeout_s, shell=False).returncode


def refuse(monkeypatch, name="config.txt"):
    """Windows says no to writing `name` as the user we are."""
    real = apo_push._replace

    def replace(path, data, **kw):
        if Path(path).name == name:
            raise PermissionError(13, "denied")
        real(path, data, **kw)
    monkeypatch.setattr(apo_push, "_replace", replace)


def admin(monkeypatch, runner=unelevated):
    """The admin copy is `runner`; returns the list of times it was asked."""
    asked = []

    def run(exe, params, timeout_s):
        asked.append(timeout_s)
        return runner(exe, params, timeout_s)
    monkeypatch.setattr(elevate, "_run_elevated", run)
    return asked


def remove(cfg, guid, expected, **kw):
    return json.loads(bridge.apo_desk_remove(guid, expected, str(cfg), **kw))


@pytest.fixture
def two(pc):
    """An APO folder with a profile on the KA15 and one of the user's own files."""
    cfg = pc[0]
    push(cfg, "ka", KA15)
    (cfg / "peace.txt").write_bytes(b"# my own\n")
    return cfg


def test_a_refused_write_asks_first_and_changes_nothing(two, monkeypatch):
    asked = admin(monkeypatch)
    refuse(monkeypatch)
    before = snapshot(two)
    r = push(two, "peace", SPEAKERS, overwrite=True)
    assert r["ok"] is False and r["needs_admin"] is True and "permission" in r["message"]
    assert r["config_backup"] == "" and r["profile_backup"] == ""
    r = remove(two, KA15, "ka.txt")
    assert r["ok"] is False and r["needs_admin"] is True and r["backup"] == ""
    assert snapshot(two) == before and not asked       # no copies left behind, and Windows was never asked


def test_accepted_push_writes_the_same_as_a_direct_one(two, monkeypatch):
    before = (two / "config.txt").read_bytes()
    asked = admin(monkeypatch)
    refuse(monkeypatch)
    r = push(two, "peace", SPEAKERS, overwrite=True, allow_admin=True)
    assert asked == [apo_push.ADMIN_WAIT_S] and r["ok"] and r["needs_admin"] is False
    assert block(two)["outputs"] == {KA15: "ka.txt", SPEAKERS: "peace.txt"}
    assert Path(r["config_backup"]).read_bytes() == before
    assert Path(r["profile_backup"]).read_bytes() == b"# my own\n"
    assert b"1000" in (two / "peace.txt").read_bytes() and not list(two.glob("*.tmp"))


def test_accepted_remove(two, monkeypatch):
    before = (two / "config.txt").read_bytes()
    asked = admin(monkeypatch)
    refuse(monkeypatch)
    r = remove(two, KA15, "ka.txt", allow_admin=True)
    assert len(asked) == 1 and r["ok"] and r["needs_admin"] is False
    assert b"ka.txt" not in (two / "config.txt").read_bytes() and Path(r["backup"]).read_bytes() == before


def test_no_prompt_when_the_write_goes_through(two, monkeypatch):
    asked = admin(monkeypatch)
    assert push(two, "new", allow_admin=True)["needs_admin"] is False
    assert remove(two, KA15, "ka.txt", allow_admin=True)["ok"] and not asked


def declined(*_a):
    raise elevate.ElevationCancelled()


def too_slow(*_a):
    raise elevate.ElevationTimedOut("The admin copy did not finish in time.")


def broke(*_a):
    return elevate.EXIT_COPY_FAILED


@pytest.mark.parametrize("runner, code, words", [
    (declined, "apo_admin_declined", "didn't give administrator permission, so nothing was changed"),
    (too_slow, "apo_admin_timeout", "isn't known"),
    (broke, "apo_admin_failed", "administrator write failed.*nothing was changed"),
])
def test_every_answer_of_the_admin_copy_is_told(two, monkeypatch, runner, code, words):
    refuse(monkeypatch)
    before = snapshot(two)
    for call in (lambda: push(two, "new", allow_admin=True), lambda: remove(two, KA15, "ka.txt", allow_admin=True)):
        admin(monkeypatch, runner)
        with pytest.raises(Exception, match=words) as e:
            call()
        assert problem(e)["code"] == code
    assert snapshot(two) == before


# PowerShell ends a single-quoted string at any of these, not only at the ASCII apostrophe
QUOTES = ["'", "\u2018", "\u2019", "\u201a", "\u201b"]


@pytest.mark.parametrize("quote", QUOTES)
@pytest.mark.parametrize("pattern", ["Bob{q}s IEM to X", "x{q}+$(sc owned.marker ran)+{q}"])
def test_a_quote_in_a_profile_name_is_only_part_of_the_name(two, monkeypatch, tmp_path, quote, pattern):
    ran = tmp_path / "ran"
    ran.mkdir()
    monkeypatch.chdir(ran)      # where a command smuggled out of a name would leave its file
    admin(monkeypatch)
    refuse(monkeypatch)
    name = pattern.format(q=quote)
    before = set(snapshot(two))
    r = push(two, name, SPEAKERS, allow_admin=True)
    assert r["ok"] and r["file"] == f"{name}.txt" and (two / r["file"]).is_file()
    assert set(snapshot(two)) - before == {r["file"], Path(r["config_backup"]).name}
    assert not list(ran.iterdir())


def held(monkeypatch, runner_code):
    """The admin copy writes its dated copies, then answers `runner_code` (or takes too long: None)."""
    def answer(exe, params, timeout_s):
        assert unelevated(exe, params, timeout_s) == 0
        if runner_code is None:
            raise elevate.ElevationTimedOut("The admin copy did not finish in time.")
        return runner_code
    admin(monkeypatch, answer)
    refuse(monkeypatch)


@pytest.mark.parametrize("runner_code, code", [
    (elevate.EXIT_COPY_FAILED, "apo_admin_failed"), (elevate.EXIT_NOT_RESTORED, "apo_admin_failed"),
    (elevate.EXIT_DEST_CHANGED, "apo_changed_meanwhile"), (None, "apo_admin_timeout")])
def test_a_failed_admin_write_says_where_the_dated_copies_are(two, monkeypatch, runner_code, code):
    before = (two / "config.txt").read_bytes()
    held(monkeypatch, runner_code)
    with pytest.raises(Exception, match="earlier files are saved as") as e:
        push(two, "peace", SPEAKERS, overwrite=True, allow_admin=True)
    found = problem(e)
    assert found["code"] == code
    config, profile = Path(found["data"]["config_backup"]), Path(found["data"]["profile_backup"])
    assert config.read_bytes() == before and profile.read_bytes() == b"# my own\n"
    assert str(config) in str(e.value) and str(profile) in str(e.value)


def test_a_failed_admin_remove_says_where_the_copy_is(two, monkeypatch):
    before = (two / "config.txt").read_bytes()
    held(monkeypatch, elevate.EXIT_NOT_RESTORED)
    with pytest.raises(Exception, match="earlier file is saved as") as e:
        remove(two, KA15, "ka.txt", allow_admin=True)
    assert Path(problem(e)["data"]["config_backup"]).read_bytes() == before


def test_a_config_changed_while_windows_asked_is_left_as_it_is_and_not_asked_twice(two, monkeypatch):
    theirs = b"Preamp: -7 dB\r\n" + (two / "config.txt").read_bytes()

    def meanwhile(exe, params, timeout_s):
        (two / "config.txt").write_bytes(theirs)
        return unelevated(exe, params, timeout_s)
    refuse(monkeypatch)
    for call in (lambda: push(two, "new", allow_admin=True), lambda: remove(two, KA15, "ka.txt", allow_admin=True)):
        (two / "config.txt").write_bytes(theirs[len(b"Preamp: -7 dB\r\n"):])
        asked = admin(monkeypatch, meanwhile)
        with pytest.raises(Exception, match="changed while Windows asked") as e:
            call()
        assert problem(e)["code"] == "apo_changed_meanwhile" and len(asked) == 1
        assert (two / "config.txt").read_bytes() == theirs and not (two / "new.txt").exists()


def test_the_lock_is_held_while_windows_asks_so_another_app_writes_nothing(two, monkeypatch):
    refused = []

    def while_waiting(exe, params, timeout_s):
        assert apo_push.admin_pending()
        monkeypatch.setattr(apo_push, "LOCK_WAIT_S", 0.2)
        try:
            with apo_push.apo_lock():
                pass
        except apo_push.EngineProblem as e:
            refused.append(str(e))
        return unelevated(exe, params, timeout_s)
    admin(monkeypatch, while_waiting)
    refuse(monkeypatch)
    assert not apo_push.admin_pending()
    assert push(two, "new", allow_admin=True)["ok"]
    assert refused and "writing to Equalizer APO" in refused[0] and not apo_push.admin_pending()


WRAPPER = """
import os, subprocess, sys, tempfile, time
from pathlib import Path
home = sys.argv[sys.argv.index('--home') + 1]
os.environ['SQUIGMATCH_HOME'] = home
sys.path.insert(0, {repo!r})
from squigmatch import apo_outputs, apo_push, elevate
from squigmatch_mobile import sidecar
def runner(exe, params, timeout_s):
    Path({asked!r}).write_text('asked')
    time.sleep(3)
    return subprocess.run(f'"{{exe}}" {{params}}', timeout=timeout_s, shell=False).returncode
real = apo_push._replace
def replace(path, data, **kw):
    if Path(path).name == 'config.txt':
        raise PermissionError(13, 'denied')
    real(path, data, **kw)
assert callable(elevate._run_elevated)
elevate._run_elevated = runner
apo_push._replace = replace
apo_outputs.list_outputs = lambda reader=None: []
sidecar.DRAIN_S = 0.5
sys.exit(sidecar.main())
"""


def test_a_window_closed_while_windows_asks_still_gets_the_write_finished(tmp_path):
    cfg, asked = tmp_path / "config", tmp_path / "asked"
    cfg.mkdir()
    (cfg / "config.txt").write_bytes(b"")
    script = tmp_path / "wrapped.py"
    script.write_text(WRAPPER.format(repo=str(REPO), asked=str(asked)), encoding="utf-8")
    env = {**os.environ, "SQUIGMATCH_NO_DEVICE_SCAN": "1"}
    p = subprocess.Popen([sys.executable, str(script), "--home", str(tmp_path / "home")], stdin=subprocess.PIPE,
                         stdout=subprocess.PIPE, env=env)
    try:
        request = {"id": 1, "fn": "apo_desk_push", "args": [eq(), "late", None, str(cfg), False, True]}
        p.stdin.write((json.dumps(request) + "\n").encode())
        p.stdin.flush()
        end = time.monotonic() + 60
        while not asked.exists():
            assert time.monotonic() < end and p.poll() is None
            time.sleep(0.05)
        p.stdin.close()
        p.wait(60)
    finally:
        if p.poll() is None:
            p.kill()
        p.stdout.close()
    assert b"Include: late.txt" in (cfg / "config.txt").read_bytes()
