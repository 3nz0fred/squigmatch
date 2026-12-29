"""FiiO over USB: what is read after a slot change must be the new slot's EQ.

Measured on a real BTR17 (2026-12-26): it names the new slot at once, but goes on sending the old slot's bands and
pre-gain until about 0.55 s later. Asked before that, it needs up to 1.2 s."""
import json
from pathlib import Path

import pytest

from squigmatch.hwpeq import catalogue, fiio, service
from squigmatch.hwpeq.fiio import FiioDriver
from squigmatch.hwpeq.model import HwBand, HwEq
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from tests.hwpeq_sim import SimFiio, candidate

LOAD_S = 0.55


class SlowFiio(SimFiio):
    """A BTR17: a new slot's EQ is only there LOAD_S after the select."""
    now, due = 0.0, None

    def sleep(self, s):
        self.now += s

    def __call__(self, report_id, payload):
        if self.due is not None and self.now >= self.due:
            self._load()
        return super().__call__(report_id, payload)

    def _load(self):
        self.due = None
        eq = self.saved.get(self.active)
        if eq is not None:
            self.ram, self.count, self.pregain = list(eq.bands), len(eq.bands), eq.pregain

    def _set(self, cmd, data):
        if cmd == 0x16:
            self.active, self.due = data[0], self.now + LOAD_S
        else:
            super()._set(cmd, data)


def eq_of(slot):
    return HwEq((HwBand("PK", 100.0 + slot, -1.0, 1.0),), -float(slot % 7))


def btr17(active=162):
    info = identify(candidate(pid=0x0088, product="FIIO BTR17"))
    sim = SlowFiio(active=active)
    sim.saved = {s.id: eq_of(s.id) for s in info.slots}
    sim._load()
    return FiioDriver(info, FakeTransport(sim), sleep=sim.sleep), sim, info


@pytest.fixture(autouse=True)
def home(tmp_path, monkeypatch):
    monkeypatch.setattr(service, "_config_dir", lambda: tmp_path)
    return tmp_path


def test_every_slot_reads_as_itself():
    drv, sim, info = btr17()
    got = service.read_all_slots(drv, info)
    assert got["eqs"] == {s.id: eq_of(s.id) for s in info.slots if s.id != info.disabled_slot}
    assert got["slot"] == 162 and got["eq"] == eq_of(162)


def test_the_backup_before_a_write_is_the_slot_that_is_overwritten():
    drv, sim, info = btr17()
    new = HwEq((HwBand("PK", 1000.0, -6.0, 1.0),), 0.0)
    service.write_with_backup(drv, info, new, 169)
    (backup,) = (json.loads(p.read_text(encoding="utf-8")) for p in service.backup_dir(info).glob("*.json"))
    assert (backup["slot"], service.eq_from_dict(backup["eq"])) == (169, eq_of(169))
    assert sim.saved[169] == new and sim.saved[162] == eq_of(162)


def model_info(name):
    m = next(m for m in fiio.MODELS if m.name == name)
    return identify(candidate(pid=m.pids[0] if m.pids else 0x9999, product=name))


def test_only_models_seen_to_switch_at_once_are_read_sooner():
    quick = {m.name for m in fiio.MODELS if not m.blocked and model_info(m.name).params["slot_wait_s"] < 1.0}
    assert quick == {"FiiO KA15", "SnowSky Melody", "FiiO Retro Nano"}


def test_the_wait_also_holds_for_models_from_a_device_list():
    raw = json.loads((Path(__file__).resolve().parents[1] / "devices" / "catalogue-v2.json").read_text(encoding="utf-8"))
    _v, entries, _skipped = catalogue.parse(json.dumps(raw).encode(), app_version="9.2.0", check_app=True, schema=2)
    waits = {e.spec.name: e.obj.slot_wait_s
             for e in entries if e.family == "fiio" and not e.planned}
    assert waits["FiiO BTR17"] == 1.0
    assert waits["FiiO KA15"] == 0.1
    assert {n for n, w in waits.items() if w < 1.0} <= {"FiiO KA15", "SnowSky Melody", "SnowSky RETRO NANO"}


def test_copies_read_too_soon_by_older_versions_are_not_used(home):
    _drv, _sim, info = btr17()
    path = service._slots_path(info)
    path.parent.mkdir(parents=True)
    old = {"eq": service.eq_to_dict(eq_of(168)), "saved": "2026-12-26T00:22:46", "source": "read"}
    path.write_text(json.dumps({"version": 1, "device": info.key, "slots": {"0": old, "160": old}}), encoding="utf-8")
    assert service.known_slots(info) == {}
    service.remember_slot(info, 160, eq_of(160), "read")
    assert {k: v[0] for k, v in service.known_slots(info).items()} == {160: eq_of(160)}


def test_copies_of_devices_without_the_fault_stay(home):
    info = identify(candidate())      # KA15
    path = service._slots_path(info)
    path.parent.mkdir(parents=True)
    old = {"eq": service.eq_to_dict(eq_of(7)), "saved": "2026-12-03T18:19:18", "source": "read"}
    path.write_text(json.dumps({"version": 1, "device": info.key, "slots": {"7": old}}), encoding="utf-8")
    assert set(service.known_slots(info)) == {7}
