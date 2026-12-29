"""The backup write_with_backup takes must be of the slot it is about to overwrite, also on a model that can't say
which slot is playing (SnowSky Melody: its slot answer only tells the truth straight after a select)."""
from __future__ import annotations

import json
from pathlib import Path

import pytest

from squigmatch import squig
from squigmatch.hwpeq import service
from squigmatch.hwpeq.fiio import FiioDriver
from squigmatch.hwpeq.model import DeviceTimeout, DeviceUnsupported, HwBand, HwEq
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from tests.hwpeq_sim import SimFiio, candidate

MELODY = identify(candidate(pid=0x0126, product="SNOWSKY Melody"))
USER1, USER2 = 160, 161
EQ1 = HwEq((HwBand("PK", 200.0, 3.0, 1.0),), -3.0)
EQ2 = HwEq((HwBand("PK", 5000.0, -4.0, 2.0),), 0.0)
NEW = HwEq((HwBand("PK", 1000.0, 2.0, 1.0),), -2.0)


@pytest.fixture(autouse=True)
def config_dir(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    return tmp_path


def melody(playing=USER2, **kw):
    sim = SimFiio(active=playing, echo_slot=True, present={0, 1, 2, 3, 4, 5, 6, 160, 161, 162}, **kw)
    sim.saved = {USER1: EQ1, USER2: EQ2}
    sim.ram = list(sim.saved.get(playing, EQ2).bands)
    sim.count, sim.pregain = len(sim.ram), sim.saved.get(playing, EQ2).pregain
    return new_driver(sim), sim


def new_driver(sim):
    return FiioDriver(MELODY, FakeTransport(sim), sleep=lambda s: None)


def backup_eq(result):
    data = json.loads(Path(result["backup"]).read_text(encoding="utf-8"))
    return data["slot"], service.eq_from_dict(data["eq"])


def check_write_and_restore(driver, sim):
    result = service.write_with_backup(driver, MELODY, NEW, USER1)
    assert result["verified"], result["diffs"]
    assert backup_eq(result) == (USER1, EQ1)
    back = service.restore_backup_file(new_driver(sim), MELODY, result["backup"])
    assert back["verified"], back["diffs"]
    assert sim.saved[USER1] == EQ1 and sim.saved[USER2] == EQ2


def test_unknown_active_slot_still_backs_up_the_target():
    # Sequence A: SquigMatch has selected no slot yet, USER2 plays, the write goes to USER1
    d, sim = melody()
    assert d.read_slot() is None
    check_write_and_restore(d, sim)


def test_stale_remembered_slot_still_backs_up_the_target():
    # Sequence B: SquigMatch last selected USER1, then the user switched to USER2 on the device itself
    d, sim = melody(playing=USER1)
    d.select_slot(USER1)
    sim.active, sim.ram, sim.pregain = USER2, list(EQ2.bands), EQ2.pregain
    check_write_and_restore(new_driver(sim), sim)


def test_a_target_that_cannot_be_confirmed_is_not_written(config_dir):
    d, sim = melody()
    sim.present = {161}
    with pytest.raises(DeviceUnsupported, match="Nothing was written"):
        service.write_with_backup(d, MELODY, NEW, USER1)
    assert sim.saved == {USER1: EQ1, USER2: EQ2}
    assert not any(is_set and cmd in (0x15, 0x17, 0x18, 0x19, 0x21) for cmd, is_set, _ in sim.log)
    assert not list(config_dir.rglob("device-backups/*/*.json"))
    # nothing is known about what played before, so no made-up slot is selected afterwards
    assert [data[0] for cmd, is_set, data in sim.log if is_set and cmd == 0x16] == [USER1]


def test_a_slot_answer_that_never_comes_stops_the_write(config_dir):
    d, sim = melody()
    d.read_slot = lambda: None
    with pytest.raises(DeviceUnsupported, match="Nothing was written"):
        service.write_with_backup(d, MELODY, NEW, USER1)
    assert sim.saved[USER1] == EQ1
    assert not list(config_dir.rglob("device-backups/*/*.json"))


def test_an_unreadable_target_after_an_unknown_slot_writes_nothing(config_dir):
    d, sim = melody()

    def fail():
        raise DeviceTimeout("No answer")

    d.read_eq = fail
    with pytest.raises(DeviceTimeout):
        service.write_with_backup(d, MELODY, NEW, USER1)
    assert sim.saved == {USER1: EQ1, USER2: EQ2}
    assert not list(config_dir.rglob("device-backups/*/*.json"))
