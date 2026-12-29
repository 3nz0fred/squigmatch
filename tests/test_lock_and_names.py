"""APO file names are compared without case (M3); a file system without locking isn't "busy" (M6)."""
import errno
import json
import os

import pytest

from squigmatch import file_lock, presets
from squigmatch.hwpeq import service

from tests.test_apo_push import HDMI, KA15, pc, preview, push  # noqa: F401 - pc is a fixture

EQ = {"preamp": -3.0, "bands": [{"type": "PK", "fc": 100.0, "gain": 3.0, "q": 1.0}]}


def test_a_name_differing_only_in_case_is_the_same_file(pc):
    cfg = pc[0]
    push(cfg, "Warm", KA15)
    p = preview(cfg, "warm", HDMI)
    assert sorted(p["uses_file"]) == ["HDMI", "KA15"] and p["keeps_own"] == []
    assert any("KA15 already uses" in w for w in p["warnings"])
    assert not any("Keeping their own" in w for w in p["warnings"])


def fail_locking(monkeypatch, code):
    def refuse(*_a):
        raise OSError(code, os.strerror(code))
    if os.name == "nt":
        import msvcrt
        monkeypatch.setattr(msvcrt, "locking", refuse)
    else:
        import fcntl
        monkeypatch.setattr(fcntl, "flock", refuse)


def test_no_locking_is_told_apart_from_locked(tmp_path, monkeypatch):
    fail_locking(monkeypatch, errno.EACCES)
    with pytest.raises(file_lock.LockTimeout):
        file_lock.acquire(tmp_path / "a.lock", 0.1)
    fail_locking(monkeypatch, errno.EINVAL)
    with pytest.raises(file_lock.LockUnsupported):
        file_lock.acquire(tmp_path / "a.lock", 0.1)


def test_presets_and_devices_work_where_files_cannot_be_locked(tmp_path, monkeypatch):
    fail_locking(monkeypatch, errno.EINVAL)
    lib = presets.Library(tmp_path / "presets.json")
    lib.save("Mine", EQ)
    assert [p.name for p in presets.Library(tmp_path / "presets.json").list()] == ["Mine"]
    lock = service.DeviceLock("test-no-locking")
    assert lock.acquire(blocking=False)
    lock.release()
