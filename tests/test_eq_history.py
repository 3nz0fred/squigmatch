"""Shared EQ history store (squigmatch.eq_history): atomic JSON, max 30, newest first, deduped by (label, eq)."""
import json
import threading
from pathlib import Path

import pytest

from squigmatch import eq_history, squig
from squigmatch.hwpeq.model import HwBand, HwEq
from squigmatch.manual_eq import Band, ManualEq
from tests.two_procs import run_two


@pytest.fixture(autouse=True)
def config_dir(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    return tmp_path


def _sample_eq(fc: float = 1000.0, gain: float = 3.0) -> dict:
    return {
        "preamp": -abs(gain),
        "bands": [{"type": "PK", "fc": fc, "gain": gain, "q": 1.0, "enabled": True}],
    }


def test_empty_and_corrupt_file_return_empty_list(config_dir):
    assert eq_history.load_history() == []
    path = config_dir / "eq_history.json"
    for junk in ("{not json", "[]", '{"entries": 5}', '{"entries": [{"bad": 1}]}', ""):
        path.write_text(junk, encoding="utf-8")
        assert eq_history.load_history() == []


def test_record_eq_persists_newest_first_and_atomic(config_dir):
    first = eq_history.record_eq("Blessing 2 to Harman", _sample_eq(200.0, 2.0), source="match", kind="iem")
    second = eq_history.record_eq("HD 600 to Target", _sample_eq(3000.0, -2.5), source="device_write", kind="headphone")
    loaded = eq_history.load_history()
    assert [e.id for e in loaded] == [second.id, first.id]
    assert loaded[0].label == "HD 600 to Target"
    assert loaded[0].source == "device_write"
    assert loaded[0].kind == "headphone"
    assert loaded[1].kind == "iem"
    assert (config_dir / "eq_history.json").is_file()
    assert not list(config_dir.glob(".eq_history-*.tmp"))


def test_dedupes_by_label_and_eq_and_bumps_to_top():
    eq_a = _sample_eq(500.0, 4.0)
    eq_b = _sample_eq(1500.0, -3.0)
    eq_history.record_eq("Profile A", eq_a, source="match", kind="iem")
    eq_history.record_eq("Profile B", eq_b, source="match", kind="iem")
    # Same (label, eq) again -> bumped to index 0, count remains 2
    eq_history.record_eq("Profile A", eq_a, source="device_write", kind="iem")
    loaded = eq_history.load_history()
    assert len(loaded) == 2
    assert [e.label for e in loaded] == ["Profile A", "Profile B"]
    assert loaded[0].source == "device_write"

    # Same label, different EQ -> kept as a distinct entry
    eq_history.record_eq("Profile A", _sample_eq(800.0, 1.5), source="editor")
    assert len(eq_history.load_history()) == 3


def test_capped_at_30_newest_entries():
    for i in range(35):
        eq_history.record_eq(f"Match {i:02d}", _sample_eq(100.0 + i * 20, 2.0), source="match", kind="iem")
    loaded = eq_history.load_history()
    assert len(loaded) == eq_history.MAX_ENTRIES == 30
    assert loaded[0].label == "Match 34"
    assert loaded[-1].label == "Match 05"


def test_clear_history_removes_file_and_is_idempotent(config_dir):
    eq_history.clear_history()
    eq_history.record_eq("Temp", _sample_eq(), source="editor")
    assert len(eq_history.load_history()) == 1
    eq_history.clear_history()
    assert eq_history.load_history() == []
    assert not (config_dir / "eq_history.json").exists()


def test_accepts_manual_eq_hweq_and_validates_inputs():
    manual = ManualEq([Band("PK", 250.0, 2.5, 1.2)], preamp=-2.5)
    e1 = eq_history.record_eq("From Editor", manual, source="editor")
    assert e1.band_count == 1 and e1.eq["preamp"] == -2.5

    hw = HwEq((HwBand("LPQ", 9000.0, 0.0, 0.7), HwBand("PK", 120.0, 3.0, 1.0)), pregain=-3.0)
    e2 = eq_history.record_eq("From Hardware", hw, source="device_write")
    assert e2.band_count == 2 and e2.eq["bands"][0]["type"] == "LPQ"

    with pytest.raises(ValueError):
        eq_history.record_eq("Bad source", _sample_eq(), source="unknown")
    with pytest.raises(ValueError):
        eq_history.record_eq("Bad eq", {"bands": "nope"}, source="match")


def test_concurrent_recorders_produce_valid_json(config_dir):
    def worker(idx: int):
        for j in range(5):
            eq_history.record_eq(f"W{idx}-{j}", _sample_eq(200.0 + idx * 50 + j, 1.0), source="match")

    threads = [threading.Thread(target=worker, args=(i,)) for i in range(4)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    data = json.loads((config_dir / "eq_history.json").read_text(encoding="utf-8"))
    assert len(data["entries"]) == 20


def test_two_processes_both_keep_their_entries(config_dir):
    run_two(config_dir, """
from squigmatch import eq_history
for i in range(12):
    eq_history.record_eq(f"{tag}-{i}", {"preamp": 0, "bands": []}, source="editor")
""")
    assert {e.label for e in eq_history.load_history()} == {f"{t}-{i}" for t in "ab" for i in range(12)}


def test_unreadable_history_is_not_saved_over(config_dir, monkeypatch):
    path = config_dir / "eq_history.json"
    eq_history.record_eq("Kept", _sample_eq(), source="editor")
    before = path.read_bytes()
    real = Path.read_bytes

    def refuse(self):
        if self.name == "eq_history.json":
            raise PermissionError(13, "Access is denied")
        return real(self)

    monkeypatch.setattr(Path, "read_bytes", refuse)
    with pytest.raises(OSError, match="not saving over it"):
        eq_history.record_eq("New", _sample_eq(2000.0), source="editor")
    monkeypatch.undo()
    assert path.read_bytes() == before


def test_damaged_history_is_moved_aside_and_kept(config_dir):
    path = config_dir / "eq_history.json"
    path.write_bytes(b"{not json")
    eq_history.record_eq("New", _sample_eq(), source="editor")
    assert (config_dir / "eq_history.json.bak").read_bytes() == b"{not json"
    assert [e.label for e in eq_history.load_history()] == ["New"]


def test_entries_it_cannot_read_are_kept_in_a_copy(config_dir):
    path = config_dir / "eq_history.json"
    raw = b'{"version": 2, "entries": [{"source": "from-a-newer-version"}]}'
    path.write_bytes(raw)
    eq_history.record_eq("New", _sample_eq(), source="editor")
    assert (config_dir / "eq_history.json.bak").read_bytes() == raw
    assert set(json.loads(path.read_text(encoding="utf-8"))) == {"version", "entries"}


def test_a_busy_history_is_cleared_once_it_is_free_and_the_message_names_no_folder(config_dir, monkeypatch):
    eq_history.record_eq("One", {"preamp": 0.0, "bands": []}, source="editor")
    real, busy = Path.unlink, [2]

    def unlink(self, *a, **kw):
        if self.name.endswith(".json") and busy[0]:
            busy[0] -= 1
            raise PermissionError(13, "The file is in use", str(self))
        return real(self, *a, **kw)

    monkeypatch.setattr(Path, "unlink", unlink)
    eq_history.clear_history()
    assert not eq_history.load_history()
    eq_history.record_eq("Two", {"preamp": 0.0, "bands": []}, source="editor")
    busy[0] = 10 ** 9
    with pytest.raises(OSError) as e:
        eq_history.clear_history()
    assert str(e.value) == f"Could not remove {eq_history.WHAT} (The file is in use)."
