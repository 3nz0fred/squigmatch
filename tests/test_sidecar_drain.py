"""End of input (the app closed): a device write or restore that has started sending finishes; one that hasn't is
refused, and anything else is dropped (I3, N2)."""
from __future__ import annotations

import json
import subprocess
import sys
import time
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]

# the worker with slow stand-ins for two bridge calls; each leaves a file behind if it got to the end
WORKER = """
import sys, time
from pathlib import Path
from squigmatch.hwpeq import service
from squigmatch_mobile import bridge, sidecar
home, drain = sys.argv[1], float(sys.argv[2])
sidecar.DRAIN_S = drain

def slow(name):
    def call(seconds, before_send=0.0):
        Path(home, name + ".started").write_text("")
        time.sleep(float(before_send))
        if name != "hw_desk_read":
            service.begin_sending()      # what write_with_backup and a restore do before their first packet
            Path(home, name + ".sending").write_text("")
        time.sleep(float(seconds))
        Path(home, name + ".finished").write_text("")
        return "{}"
    call.__module__ = bridge.__name__
    setattr(bridge, name, call)

for name in ("hw_desk_write", "hw_desk_restore", "hw_desk_read"):
    slow(name)
sys.exit(sidecar.main(["--home", home]))
"""


def run(tmp_path, fn, seconds, drain=30.0, marker="sending"):
    """Start the call, close stdin as soon as it is running, and return how long the worker took to exit."""
    proc = subprocess.Popen([sys.executable, "-c", WORKER, str(tmp_path), str(drain)], cwd=ROOT,
                            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    try:
        proc.stdin.write((json.dumps({"id": 1, "fn": fn, "args": [seconds]}) + "\n").encode())
        proc.stdin.flush()
        deadline = time.monotonic() + 60
        while not (tmp_path / f"{fn}.{marker}").exists():
            assert time.monotonic() < deadline and proc.poll() is None
            time.sleep(0.02)
        closed = time.monotonic()
        proc.stdin.close()
        assert proc.wait(60) == 0
        return time.monotonic() - closed
    finally:
        proc.kill()
        proc.wait(10)


@pytest.mark.parametrize("fn", ["hw_desk_write", "hw_desk_restore"])
def test_a_running_write_or_restore_is_finished_first(tmp_path, fn):
    run(tmp_path, fn, 2.0)
    assert (tmp_path / f"{fn}.finished").exists()


def test_a_read_does_not_hold_the_exit_up(tmp_path):
    assert run(tmp_path, "hw_desk_read", 30.0, marker="started") < 15.0
    assert not (tmp_path / "hw_desk_read.finished").exists()


def test_the_wait_for_a_stuck_write_is_bounded(tmp_path):
    assert run(tmp_path, "hw_desk_write", 40.0, drain=1.0) < 20.0
    assert not (tmp_path / "hw_desk_write.finished").exists()


def test_a_write_that_has_not_started_sending_is_refused(tmp_path):
    """It is dropped at once, not waited for and then cut off part way through."""
    proc = subprocess.Popen([sys.executable, "-c", WORKER, str(tmp_path), "30"], cwd=ROOT,
                            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    try:
        for req in ({"id": 1, "fn": "hw_desk_restore", "args": [6.0]},        # keeps the worker alive
                    {"id": 2, "fn": "hw_desk_write", "args": [0.0, 2.0]}):    # sends only after stdin has closed
            proc.stdin.write((json.dumps(req) + "\n").encode())
        proc.stdin.flush()
        deadline = time.monotonic() + 60
        while not ((tmp_path / "hw_desk_restore.sending").exists() and (tmp_path / "hw_desk_write.started").exists()):
            assert time.monotonic() < deadline and proc.poll() is None
            time.sleep(0.02)
        proc.stdin.close()
        replies = {r["id"]: r for r in map(json.loads, proc.stdout.read().splitlines())}
        assert proc.wait(60) == 0
    finally:
        proc.kill()
        proc.wait(10)
    assert not (tmp_path / "hw_desk_write.sending").exists()
    assert not replies[2]["ok"] and "Nothing was written." in replies[2]["error"]
    assert (tmp_path / "hw_desk_restore.finished").exists()


def test_a_write_that_has_not_started_does_not_hold_the_exit_up(tmp_path):
    proc_time = run_unstarted(tmp_path)
    assert proc_time < 15.0 and not (tmp_path / "hw_desk_write.sending").exists()


def run_unstarted(tmp_path):
    proc = subprocess.Popen([sys.executable, "-c", WORKER, str(tmp_path), "30"], cwd=ROOT,
                            stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        proc.stdin.write((json.dumps({"id": 1, "fn": "hw_desk_write", "args": [0.0, 30.0]}) + "\n").encode())
        proc.stdin.flush()
        deadline = time.monotonic() + 60
        while not (tmp_path / "hw_desk_write.started").exists():
            assert time.monotonic() < deadline and proc.poll() is None
            time.sleep(0.02)
        closed = time.monotonic()
        proc.stdin.close()
        assert proc.wait(60) == 0
        return time.monotonic() - closed
    finally:
        proc.kill()
        proc.wait(10)
