"""A file system without locking isn't "busy"."""
import errno
import os

import pytest

from squigmatch import file_lock, presets

EQ = {"preamp": -3.0, "bands": [{"type": "PK", "fc": 100.0, "gain": 3.0, "q": 1.0}]}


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


def test_presets_work_where_files_cannot_be_locked(tmp_path, monkeypatch):
    fail_locking(monkeypatch, errno.EINVAL)
    lib = presets.Library(tmp_path / "presets.json")
    lib.save("Mine", EQ)
    assert [p.name for p in presets.Library(tmp_path / "presets.json").list()] == ["Mine"]
