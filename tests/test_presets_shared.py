"""Two windows share one preset file (I11): neither may erase what the other saved."""
from __future__ import annotations

import subprocess
import sys
from pathlib import Path

import pytest

from squigmatch import presets

ROOT = Path(__file__).resolve().parents[1]
EQ = {"preamp": -3.0, "bands": [{"type": "PK", "fc": 100.0, "gain": 3.0, "q": 1.0}]}


@pytest.fixture
def two(tmp_path):
    path = tmp_path / "presets.json"
    return presets.Library(path), presets.Library(path), path


def names(lib):
    return [p.name for p in lib.list()]


def test_both_windows_saves_survive(two):
    a, b, path = two
    a.save("From A", EQ)
    b.save("From B", EQ)
    a.save("Again A", EQ)
    assert names(presets.Library(path)) == ["Again A", "From A", "From B"]
    assert names(a) == names(b) == ["Again A", "From A", "From B"]


def test_rename_delete_and_favourite_act_on_the_current_file(two):
    a, b, path = two
    first = a.save("First", EQ)
    second = b.save("Second", EQ)
    a.rename(second.id, "Renamed")
    b.set_favourite(first.id, True)
    a.delete(first.id)
    b.duplicate(second.id)
    assert names(presets.Library(path)) == ["Renamed", "Renamed (copy)"]
    with pytest.raises(ValueError):
        b.rename(first.id, "Gone")


def test_a_file_damaged_meanwhile_is_kept_aside_and_nothing_is_lost(two):
    a, _b, path = two
    a.save("Mine", EQ)
    path.write_text("{broken", encoding="utf-8")
    a.save("Next", EQ)
    assert names(presets.Library(path)) == ["Mine", "Next"]
    assert path.with_name("presets.json.bak").read_text(encoding="utf-8") == "{broken"


SAVE = """
import sys
from squigmatch import presets
lib = presets.Library(sys.argv[1])
for i in range(15):
    lib.save(f"{sys.argv[2]} {i}", {"preamp": 0.0, "bands": []})
"""


def test_two_processes_saving_at_once_keep_everything(tmp_path):
    path = tmp_path / "presets.json"
    procs = [subprocess.Popen([sys.executable, "-c", SAVE, str(path), who], cwd=ROOT) for who in ("a", "b")]
    assert [p.wait(120) for p in procs] == [0, 0]
    assert len(presets.Library(path).list()) == 30
