"""The new Windows app's own update (squigmatch/app_update.py): test keys and made-up files, no network."""
import base64
import hashlib
import json
import os
import subprocess
import sys
import threading
from pathlib import Path
from unittest import mock

import pytest
import requests

from squigmatch import app_update, apo_push, ed25519, updates
from squigmatch.hwpeq import service

pytestmark = pytest.mark.skipif(sys.platform != "win32", reason="the Windows app's updater")
ASSET = "SquigMatch-Desktop-Setup.exe"
SEED = bytes(range(32))
PUBLIC = base64.b64encode(ed25519.public_key(SEED)).decode()
SETUP = b"an installer" * 1000


class Reply:
    def __init__(self, body):
        self.body, self.headers, self.content = body, {"Content-Length": str(len(body))}, body

    def raise_for_status(self):
        pass

    def iter_content(self, chunk_size=1):
        for i in range(0, len(self.body), 4000):
            yield self.body[i:i + 4000]

    def close(self):
        pass


@pytest.fixture
def world(tmp_path, monkeypatch):
    """A release, an installed app, and what was started."""
    class World:
        tag, files, version, started = "v9.9.0", {}, "9.9.0", []
        home, app = tmp_path / "home", tmp_path / "my app"

        def publish(self, body=SETUP, listed=None, seed=SEED, name=ASSET):
            sums = f"{hashlib.sha256(body if listed is None else listed).hexdigest()}  {name}\n".encode()
            self.files = {ASSET: body, "SHA256SUMS": sums, "SHA256SUMS.sig": base64.b64encode(ed25519.sign(seed, sums))}

        def releases(self):
            return [{"tag_name": self.tag, "prerelease": False, "assets": [{"name": n, "browser_download_url": n} for n in self.files]}]

        def get(self, url, **_):
            return Reply(self.files[url])
    w = World()
    w.publish()
    w.started = []
    (w.app / "app").mkdir(parents=True)
    for f in ("SquigMatch.exe", "unins000.exe", "app/SquigMatch.cfg"):
        (w.app / f).write_text("")
    monkeypatch.setattr(updates, "UPDATE_PUBLIC_KEY", PUBLIC)
    monkeypatch.setattr(updates, "fetch_releases", lambda *a, **k: w.releases())
    monkeypatch.setattr(requests, "get", lambda url, **k: w.get(url, **k))
    monkeypatch.setattr(app_update, "product_version", lambda path: w.version)
    monkeypatch.setattr(app_update, "_start", lambda command, cwd: w.started.append((command, cwd)))
    monkeypatch.setattr(app_update, "WAIT_FOR_WRITES_S", 0.1)
    w.up = app_update.Updater(w.home)
    w.download = lambda version="9.9.0", current="9.1.0": w.up.download("stable", ASSET, version, current)
    return w


def left(w):
    return sorted(p.name for p in w.up.folder.iterdir()) if w.up.folder.exists() else []


@pytest.mark.parametrize("other", ["SquigMatch-Setup.exe", "SquigMatch.exe", "squigmatch-cli.exe", "../" + ASSET])
def test_only_the_compose_installer_can_replace_the_preview(world, monkeypatch, other):
    world.download()
    monkeypatch.setattr(updates, "fetch_releases", lambda *a, **k: pytest.fail("unexpected lookup"))
    with pytest.raises(ValueError, match="Windows preview"):
        world.up.download("stable", other, world.version)
    assert left(world) == [ASSET]
    assert world.up.install(world.app)["started"]


def test_a_signed_installer_is_downloaded_and_started_for_this_app(world):
    assert world.download() == {"ready": True, "version": "9.9.0"}
    assert world.up.progress() == {"done": len(SETUP), "total": len(SETUP)}
    assert world.started == []
    assert world.up.install(str(world.app)) == {"started": True, "version": "9.9.0"}
    (command, cwd), = world.started
    assert command[0] == str(world.home / "updates" / ASSET) and cwd == world.home / "updates"
    assert {"/SILENT", "/RELAUNCH=1", "/WAITSECONDS=600", f"/DIR={world.app}"} <= set(command)


@pytest.mark.parametrize("change, words", [
    (dict(seed=bytes(32)), "not signed"),
    (dict(listed=b"something else"), "does not match"),
    (dict(name="Other.exe"), "not in the release's signed file list"),
])
def test_what_is_not_signed_for_is_deleted_and_never_started(world, change, words):
    world.publish(**change)
    with pytest.raises(updates.UpdateVerificationError, match=words):
        world.download()
    assert left(world) == []
    with pytest.raises(app_update.UpdateError, match="not ready"):
        world.up.install(world.app)
    assert world.started == []


@pytest.mark.parametrize("missing", ["SHA256SUMS", "SHA256SUMS.sig"])
def test_an_unsigned_release_is_refused(world, missing):
    del world.files[missing]
    with pytest.raises(updates.UpdateVerificationError, match="not signed"):
        world.download()


def test_an_old_signed_installer_offered_as_new_is_refused(world):
    world.version = "9.0.0"
    with pytest.raises(updates.UpdateVerificationError, match="is not SquigMatch 9.9.0"):
        world.download()
    assert left(world) == []


@pytest.mark.parametrize("version, current", [("9.9.0", "9.9.0"), ("9.9.0", "10.0.0"), ("9.8.0", "9.1.0")])
def test_only_the_newer_version_that_was_shown_is_fetched(world, version, current):
    with pytest.raises(app_update.UpdateError, match="no longer the newest"):
        world.download(version, current)
    assert left(world) == []


def test_a_file_changed_after_the_check_is_not_started(world):
    world.download()
    (world.up.folder / ASSET).write_bytes(b"something else")
    with pytest.raises(app_update.UpdateError, match="was changed"):
        world.up.install(world.app)
    assert world.started == [] and left(world) == []
    assert world.download()["ready"]        # and it can be had again


def test_a_file_that_is_gone_is_not_started(world):
    world.download()
    (world.up.folder / ASSET).unlink()
    with pytest.raises(app_update.UpdateError, match="could not be started"):
        world.up.install(world.app)
    with pytest.raises(app_update.UpdateError, match="not ready"):
        world.up.install(world.app)


def test_nobody_can_change_the_file_between_the_check_and_the_start(world, monkeypatch):
    world.download()
    path = world.up.folder / ASSET

    def start(command, cwd):
        for change in (lambda: path.write_bytes(b"x"), path.unlink, lambda: os.replace(__file__ + ".none", path)):
            with pytest.raises(OSError):
                change()
        assert path.read_bytes() == SETUP
        world.started.append(command)
    monkeypatch.setattr(app_update, "_start", start)
    world.up.install(world.app)
    assert len(world.started) == 1


def test_nothing_starts_while_a_device_or_apo_is_written(world, monkeypatch):
    world.download()
    writing, done = threading.Event(), threading.Event()

    def write():
        service.begin_sending()
        writing.set()
        done.wait(10)
        service.call_finished()
    t = threading.Thread(target=write)
    t.start()
    try:
        assert writing.wait(5)
        with pytest.raises(app_update.UpdateError, match="still writing"):
            world.up.install(world.app)
    finally:
        done.set()
        t.join()
    monkeypatch.setattr(apo_push, "_admin_writes", 1)
    with pytest.raises(app_update.UpdateError, match="still writing"):
        world.up.install(world.app)
    monkeypatch.setattr(apo_push, "_admin_writes", 0)
    assert world.started == []
    assert world.up.install(world.app)["started"]       # what was refused only for that is still ready


def test_a_copy_that_was_not_installed_is_left_alone(world):
    world.download()
    (world.app / "unins000.exe").unlink()
    with pytest.raises(app_update.UpdateError, match="was not installed"):
        world.up.install(world.app)
    assert world.started == []


def test_cancelling_leaves_nothing(world):
    def get(url, **_):
        if url == ASSET:
            world.up.cancel()
        return Reply(world.files[url])
    world.get = get
    assert world.download() == {"ready": False, "version": "9.9.0"}
    assert left(world) == []
    del world.get
    assert world.download()["ready"]


def test_a_lost_connection_is_said_plainly(world):
    def get(url, **_):
        raise requests.ConnectionError("HTTPSConnectionPool(host=...)")
    world.get = get
    with pytest.raises(app_update.UpdateError, match="the connection failed"):
        world.download()


def test_the_version_is_read_from_a_real_program():
    assert app_update.product_version(sys.executable).startswith("3.10")
    assert app_update.product_version(__file__) == ""


def test_an_installer_that_ends_at_once_was_not_started(tmp_path):
    with pytest.raises(app_update.UpdateError, match="didn't start"):
        app_update._start([sys.executable, "-c", "pass"], tmp_path)


def test_the_installer_gets_the_environment_the_app_was_started_with():
    before = {"PATH": "p", "SQUIGMATCH_HOME": "chosen", "PYTHONUTF8": "1", "_JPACKAGE_LAUNCHER": "1"}
    with mock.patch.object(app_update, "_start_env", before):
        assert app_update._installer_env() == {"PATH": "p", "SQUIGMATCH_HOME": "chosen"}


def test_the_worker_remembers_it_before_it_sets_its_own_home(tmp_path):
    code = ("import os,sys;os._exit = lambda code: None;from squigmatch import app_update as a;from squigmatch_mobile import sidecar;"
            "sidecar.main(['--home', sys.argv[1]]);assert 'SQUIGMATCH_HOME' not in a._installer_env();sys.stderr.write('fine')")
    env = {k: v for k, v in os.environ.items() if k != "SQUIGMATCH_HOME"}
    got = subprocess.run([sys.executable, "-c", code, str(tmp_path)], input=b"", capture_output=True, env=env, timeout=60,
                         cwd=Path(__file__).resolve().parents[1])
    assert got.stderr.endswith(b"fine"), got.stderr


def test_the_bridge_deletes_what_an_earlier_run_left(tmp_path, monkeypatch):
    from squigmatch import squig
    from squigmatch_mobile import bridge
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(bridge, "_updater", None)
    (tmp_path / "updates").mkdir()
    (tmp_path / "updates" / ASSET).write_text("old")
    monkeypatch.setattr(updates, "check_for_update", lambda *a: None)
    bridge.update_check("beta", ASSET)      # what the app asks at its start
    assert not (tmp_path / "updates").exists()
    assert json.loads(bridge.update_progress()) == {"done": 0, "total": None}


def test_checking_again_keeps_what_is_ready(world, monkeypatch):
    from squigmatch_mobile import bridge
    monkeypatch.setattr(bridge, "_updater", world.up)
    world.download()
    bridge.update_check("stable", ASSET)
    assert world.up.install(world.app)["started"]
