"""Reading the preset library never takes the file lock, and a save remembers what it wrote (N4, M2)."""
import os
import time

import pytest

from squigmatch import file_lock, presets

EQ = {"preamp": -3.0, "bands": [{"type": "PK", "fc": 100.0, "gain": 3.0, "q": 1.0}]}


def names(lib):
    return [p.name for p in lib.list()]


def test_reads_do_not_wait_for_a_window_that_is_saving(tmp_path, monkeypatch):
    path = tmp_path / "presets.json"
    a, b = presets.Library(path), presets.Library(path)
    first = a.save("First", EQ)
    monkeypatch.setattr(presets, "LOCK_WAIT_S", 30.0)
    fd = file_lock.acquire(path.with_name("presets.json.lock"), 1.0)
    try:
        start = time.monotonic()
        assert names(b) == ["First"] and b.get(first.id).name == "First" and "First" in b.export_library()[1]
        assert time.monotonic() - start < 5.0
    finally:
        file_lock.release(fd)


def test_a_save_remembers_its_own_bytes_not_what_is_there_afterwards(tmp_path, monkeypatch):
    path = tmp_path / "presets.json"
    other = tmp_path / "other.json"
    presets.Library(other).save("From elsewhere", EQ)
    theirs = other.read_bytes()
    lib = presets.Library(path)
    real = os.replace

    def replaced_and_then_overwritten(src, dst):
        real(src, dst)
        path.write_bytes(theirs)
    monkeypatch.setattr(presets.os, "replace", replaced_and_then_overwritten)
    lib.save("Mine", EQ)
    monkeypatch.setattr(presets.os, "replace", real)
    assert names(lib) == ["From elsewhere"]


def test_a_read_leaves_a_damaged_file_for_the_next_change_to_deal_with(tmp_path):
    path = tmp_path / "presets.json"
    lib = presets.Library(path)
    lib.save("Mine", EQ)
    path.write_text("{broken", encoding="utf-8")
    assert names(lib) == ["Mine"] and path.read_text(encoding="utf-8") == "{broken"
    lib.save("Next", EQ)
    assert names(presets.Library(path)) == ["Mine", "Next"]
    assert path.with_name("presets.json.bak").read_text(encoding="utf-8") == "{broken"


def test_a_save_waits_out_a_reader_holding_the_file_open(tmp_path, monkeypatch):
    path = tmp_path / "presets.json"
    lib = presets.Library(path)
    real, fails = os.replace, [2]

    def busy(src, dst):
        if fails[0]:
            fails[0] -= 1
            raise PermissionError(13, "Access is denied")
        real(src, dst)
    monkeypatch.setattr(presets.os, "replace", busy)
    lib.save("Mine", EQ)
    assert names(presets.Library(path)) == ["Mine"] and fails[0] == 0
