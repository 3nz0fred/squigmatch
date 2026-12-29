"""Restores save what they replace and take only this device's backups (I1, I6); a finished write is never reported
as failed, and a half-finished one says so (I4); the device lock holds against other processes (I11)."""
from __future__ import annotations

import json
import subprocess
import sys
from pathlib import Path

import pytest

from squigmatch import problems, squig
from squigmatch.hwpeq import service
from squigmatch.hwpeq.fiio import FiioDriver
from squigmatch.hwpeq.model import DeviceTimeout, DeviceUnsupported, HwBand, HwEq
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from squigmatch_mobile import bridge
from tests.hwpeq_sim import SimFiio, candidate

ROOT = Path(__file__).resolve().parents[1]
KA15 = identify(candidate())
OLD = HwEq((HwBand("PK", 200.0, 3.0, 1.0),), -3.0)
X = HwEq((HwBand("PK", 1000.0, 2.0, 1.0),), -2.0)
Y = HwEq((HwBand("PK", 3000.0, -4.0, 2.0),), 0.0)


@pytest.fixture(autouse=True)
def config_dir(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    return tmp_path


def rig():
    sim = SimFiio(active=7, bands=list(OLD.bands), pregain=OLD.pregain)
    return FiioDriver(KA15, FakeTransport(sim), sleep=lambda s: None), sim


def test_restore_saves_what_it_replaces_and_returns_the_path():
    d, sim = rig()
    w = service.write_with_backup(d, KA15, X, 7)
    r = service.restore_last_backup(d, KA15)
    assert r["verified"] and sim.saved[7] == OLD
    assert service.eq_from_dict(json.loads(Path(r["replaced_backup"]).read_text("utf-8"))["eq"]) == X
    # "the last backup" is still the one from before the write, so doing it again gives the same result
    again = service.restore_last_backup(d, KA15)
    assert again["restored"] == w["backup"] and sim.saved[7] == OLD


def test_two_writes_can_be_undone_one_after_the_other():
    d, sim = rig()
    first = service.write_with_backup(d, KA15, X, 7)
    second = service.write_with_backup(d, KA15, Y, 7)
    service.restore_backup_file(d, KA15, second["backup"])
    assert sim.saved[7] == X
    service.restore_backup_file(d, KA15, first["backup"])
    assert sim.saved[7] == OLD


def test_restore_refuses_a_file_outside_this_devices_folder(config_dir):
    d, sim = rig()
    w = service.write_with_backup(d, KA15, X, 7)
    outside = config_dir / "elsewhere.json"
    outside.write_bytes(Path(w["backup"]).read_bytes())
    other = service.backup_dir(KA15).parent / "another-device"
    other.mkdir()
    (other / "a.json").write_bytes(outside.read_bytes())
    sneaky = service.backup_dir(KA15) / ".." / "another-device" / "a.json"
    log = len(sim.log)
    for path in (outside, other / "a.json", sneaky, service.backup_dir(KA15) / "missing.json"):
        with pytest.raises(DeviceUnsupported) as e:
            service.restore_backup_file(d, KA15, path)
        assert e.value.code == "bad_backup"
    assert len(sim.log) == log and sim.saved[7] == X


def lose_the_device_after(sim, command):
    """From the first SET of `command` on, nothing answers (the cable is out)."""
    gone = {"yes": False}
    orig = sim.__call__

    def answer(report_id, payload):
        if gone["yes"]:
            raise DeviceTimeout("KA15 didn't answer.")
        out = orig(report_id, payload)
        if payload[0] == 0xAA and payload[4] == command:
            gone["yes"] = True
        return out

    return answer


def test_a_write_that_dies_part_way_says_so_and_names_the_backup():
    sim = SimFiio(active=7, bands=list(OLD.bands), pregain=OLD.pregain)
    d = FiioDriver(KA15, FakeTransport(lose_the_device_after(sim, 0x15)), sleep=lambda s: None)
    with pytest.raises(service.WriteIncomplete, match="may be partly written") as e:
        service.write_with_backup(d, KA15, X, 7)
    assert e.value.code == "write_incomplete" and e.value.data["slot"] == 7
    assert Path(e.value.data["backup"]).is_file() and e.value.data["backup"] in str(e.value)
    assert problems.details(str(e.value))["data"]["backup"] == e.value.data["backup"]
    assert json.loads(bridge.problem_details(str(e.value)))["code"] == "write_incomplete"
    assert bridge.problem_details("Something else") == "null"


def test_a_restore_that_dies_part_way_says_so_too():
    d, sim = rig()
    w = service.write_with_backup(d, KA15, X, 7)
    broken = FiioDriver(KA15, FakeTransport(lose_the_device_after(sim, 0x15)), sleep=lambda s: None)
    with pytest.raises(service.WriteIncomplete, match="may be partly written") as e:
        service.restore_backup_file(broken, KA15, w["backup"])
    assert e.value.code == "restore_incomplete" and e.value.data["restoring"] == str(Path(w["backup"]).resolve())
    saved = json.loads(Path(e.value.data["backup"]).read_text("utf-8"))
    assert service.eq_from_dict(saved["eq"]) == X


def test_a_failed_read_before_a_restore_writes_nothing():
    d, sim = rig()
    w = service.write_with_backup(d, KA15, X, 7)
    d.read_eq = lambda: (_ for _ in ()).throw(DeviceTimeout("No answer"))
    with pytest.raises(DeviceTimeout):
        service.restore_backup_file(d, KA15, w["backup"])
    assert sim.saved[7] == X


def fail_the_state_read(monkeypatch):
    def boom(driver, info):
        raise DeviceTimeout("KA15 didn't answer.")

    monkeypatch.setattr(service, "read_active_slot", boom)


INFO = json.dumps({"vid": 0x2972, "pid": 0x0104, "product": "FiiO KA15", "manufacturer": "FiiO", "serial": ""})
EDITOR_EQ = json.dumps({"preamp": -2.0, "bands": [{"type": "PK", "fc": 1000, "gain": 2.0, "q": 1.0}]})


class Kotlin:
    """The shape of Android's UsbHidTransport over the sim."""

    def __init__(self, sim):
        self.t = FakeTransport(sim)

    def write(self, report_id, data):
        self.t.write(report_id, bytes(data))

    def read(self, timeout_ms):
        r = self.t.read(timeout_ms)
        return None if r is None else bytes([r[0]]) + bytes(r[1])

    def read_pregain(self):
        return None


@pytest.fixture
def quick(monkeypatch):
    monkeypatch.setattr("time.sleep", lambda s: None)


def test_bridge_write_stays_a_success_when_the_state_read_fails(monkeypatch, quick):
    sim = SimFiio(active=7, bands=list(OLD.bands), pregain=OLD.pregain)
    fail_the_state_read(monkeypatch)
    r = json.loads(bridge.hw_write(Kotlin(sim), INFO, EDITOR_EQ, 7))
    assert r["verified"] and r["state_available"] is False and r["slot"] == 7 and Path(r["backup"]).is_file()
    assert [b["fc"] for b in r["eq"]["bands"]] == [1000.0] and "didn't answer" in r["state_error"]
    back = json.loads(bridge.hw_restore(Kotlin(sim), INFO, None, r["backup"]))
    assert back["verified"] and back["state_available"] is False and Path(back["replaced_backup"]).is_file()
    assert sim.saved[7] == OLD


def test_bridge_restore_by_path_and_the_backup_list(quick):
    sim = SimFiio(active=7, bands=list(OLD.bands), pregain=OLD.pregain)
    first = json.loads(bridge.hw_write(Kotlin(sim), INFO, EDITOR_EQ, 7))
    second = json.loads(bridge.hw_write(Kotlin(sim), INFO, json.dumps(service.eq_to_dict(Y)), 8))
    assert first["state_available"] is True
    rows = json.loads(bridge.hw_backups(INFO))["backups"]
    assert [r["path"] for r in rows] == [second["backup"], first["backup"]]
    row = rows[1]
    assert (row["slot"], row["kind"], row["bands"], row["pregain"]) == (7, "write", 1, -3.0)
    assert row["slot_name"] == "USER1" and "200 Hz +3" in row["summary"] and row["saved"][:2] == "20"
    back = json.loads(bridge.hw_restore(Kotlin(sim), INFO, None, first["backup"]))
    assert back["restored_slot"] == 7 and sim.saved[7] == OLD and sim.saved[8].bands == Y.bands
    rows = json.loads(bridge.hw_backups(INFO))["backups"]
    assert rows[0]["kind"] == "restore" and rows[0]["path"] == back["replaced_backup"]


def test_a_transport_that_fails_to_close_does_not_fail_the_write(monkeypatch):
    class T:
        def close(self):
            raise OSError("gone")

    monkeypatch.setattr(bridge, "_desk_open", lambda path, info: T())
    assert bridge._with_desk_transport("p", INFO, lambda t: "done") == "done"


HOLD = """
import sys, time
from squigmatch.hwpeq import service
with service.device_lock(sys.argv[1]):
    print("held", flush=True)
    time.sleep(60)
"""


def test_the_device_lock_holds_across_processes_and_is_freed_when_one_dies(monkeypatch):
    key = f"test-{__import__('os').getpid()}"
    other = subprocess.Popen([sys.executable, "-c", HOLD, key], cwd=ROOT, stdout=subprocess.PIPE, text=True)
    try:
        assert other.stdout.readline().strip() == "held"
        lock = service.device_lock(key)
        assert lock.acquire(blocking=False) is False
        monkeypatch.setattr(service, "DEVICE_LOCK_WAIT_S", 0.2)
        with pytest.raises(service.DeviceBusy) as e:
            with lock:
                pass
        assert e.value.code == "device_busy"
        other.kill()
        other.wait(10)
        monkeypatch.setattr(service, "DEVICE_LOCK_WAIT_S", 10.0)
        with lock:
            with lock:      # reentrant
                pass
    finally:
        other.kill()
        other.wait(10)
