"""Closing the app (or a backup that can't be saved) leaves the device playing what it played before; reads that
switch slots end on the playing slot; refusals made before anything changed don't read as partial writes."""
from __future__ import annotations

import json
import subprocess
import sys
import time
from dataclasses import replace
from pathlib import Path

import pytest

from squigmatch import squig
from squigmatch.hwpeq import gaia1, gaia3, service
from squigmatch.hwpeq.driver import driver_for
from squigmatch.hwpeq.fiio import FiioDriver
from squigmatch.hwpeq.model import DeviceError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from squigmatch_mobile import bridge
from tests.hwpeq_sim import SimFiio, candidate
from tests.test_hwpeq_gaia import BTR17, RETRO, SimBtr, SimRetro
from tests.test_hwpeq_service import MELODY, melody_sim
from tests.test_write_incomplete_after_send import Refusing

ROOT = Path(__file__).resolve().parents[1]
KA15 = identify(candidate())
OLD = HwEq((HwBand("PK", 200.0, 3.0, 1.0),), -3.0)
NEW = HwEq((HwBand("PK", 1000.0, 2.0, 1.0),), -2.0)
FIXED_EQ = HwEq(tuple(HwBand("PK", f, 1.0, q) for f, q in gaia3.FIXED_BANDS), 0.0)
RETRO_EQ = HwEq((HwBand("PK", 100.0, 3.0, 1.0),), -6.0)
EQ_PACKETS = (0x15, 0x17, 0x18, 0x19, 0x21)    # FiiO SETs that change a slot's EQ


@pytest.fixture(autouse=True)
def fresh(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(service, "_writes", service._WriteGate())
    return tmp_path


def ka15(active=7):
    sim = SimFiio(active=active, bands=list(OLD.bands), pregain=OLD.pregain)
    sim.saved[8] = OLD
    return FiioDriver(KA15, FakeTransport(sim), sleep=lambda s: None), sim


def eq_sets(sim):
    return [c for c, is_set, _ in sim.log if is_set and c in EQ_PACKETS]


def on_select(sim, fn, nth=1):
    """Run fn when the nth slot select reaches the device."""
    seen = []

    def hook(cmd, is_set, data):
        if is_set and cmd == 0x16:
            seen.append(data[0])
            if len(seen) == nth:
                fn()
    sim.on_write = hook


def backups(tmp_path):
    return list(tmp_path.rglob("device-backups/*/*.json"))


# ------------------------------------------------------------------ gate-1, gate-6
@pytest.mark.parametrize("start", [7, KA15.disabled_slot])
def test_closing_during_the_select_puts_back_what_was_playing(fresh, start):
    d, sim = ka15(start)
    registered = []
    on_select(sim, lambda: (registered.append(not service.wait_for_writes(0)), service.close_for_writes()))
    with pytest.raises(DeviceError, match="Nothing was written"):
        service.write_with_backup(d, KA15, NEW, 8)
    assert registered == [True]
    assert sim.active == start and not eq_sets(sim) and not backups(fresh)


def test_closing_during_a_restores_select_puts_back_what_was_playing(fresh):
    d, sim = ka15()
    path = service.write_with_backup(d, KA15, NEW, 8)["backup"]
    d.select_slot(7)
    sim.log.clear()
    service.call_finished()
    on_select(sim, service.close_for_writes)
    with pytest.raises(DeviceError, match="Nothing was written"):
        service.restore_backup_file(d, KA15, path)
    assert sim.active == 7 and not eq_sets(sim)


def test_a_write_not_begun_at_close_leaves_the_device_untouched():
    d, sim = ka15()
    service.close_for_writes()
    with pytest.raises(DeviceError, match="Nothing was written"):
        service.write_with_backup(d, KA15, NEW, 8)
    assert not any(is_set for _, is_set, _ in sim.log)


def test_a_failed_put_back_is_in_the_message():
    d, sim = ka15()

    def hook(cmd, is_set, data):
        if is_set and cmd == 0x16:
            if data[0] == 7:
                raise DeviceTimeout("KA15 didn't answer.")
            service.close_for_writes()
    sim.on_write = hook
    with pytest.raises(DeviceError, match="Nothing was written.*couldn't.*KA15 didn't answer"):
        service.write_with_backup(d, KA15, NEW, 8)


def test_a_backup_that_cannot_be_saved_puts_back_what_was_playing(monkeypatch):
    d, sim = ka15()

    def full(*a, **kw):
        raise OSError(28, "No space left on device")
    monkeypatch.setattr(service, "_save_backup", full)
    with pytest.raises(OSError, match="No space left"):
        service.write_with_backup(d, KA15, NEW, 8)
    assert sim.active == 7 and not eq_sets(sim)


def test_closing_puts_a_btr17_back_on_its_factory_set():
    sim = SimBtr(active=1)
    d = gaia3.GaiaV3Driver(BTR17, FakeTransport(sim), sleep=lambda s: None, timeout_ms=1)

    def answer(rid, p):
        if (p[6] << 8 | p[7]) == gaia3.CMD_SET_EQ_SET:
            service.close_for_writes()
        return sim(rid, p)
    d.transport = FakeTransport(answer)
    with pytest.raises(DeviceError, match="Nothing was written") as e:
        service.write_with_backup(d, BTR17, FIXED_EQ, gaia3.SLOT_USER)
    assert sim.active == 1 and "couldn't" not in str(e.value)


# ------------------------------------------------------------------ gate-2
def test_read_all_stops_at_close_and_selects_the_playing_slot():
    d, sim = ka15()
    registered = []
    on_select(sim, lambda: (registered.append(not service.wait_for_writes(0)), service.close_for_writes()), nth=2)
    r = service.read_all_slots(d, KA15)
    selects = [b[0] for c, is_set, b in sim.log if is_set and c == 0x16]
    assert registered == [True] and len(selects) == 3 and selects[-1] == 7 and sim.active == 7 and r["slot"] == 7


def test_reads_begun_after_close_switch_nothing():
    d, sim = ka15()
    service.close_for_writes()
    assert service.read_all_slots(d, KA15)["slot"] == 7
    with pytest.raises(DeviceError, match="closing") as e:
        service.read_slot_eq(d, KA15, 8)
    assert "written" not in str(e.value)
    assert not any(is_set for _, is_set, _ in sim.log)


def test_a_single_slot_read_is_waited_for_while_away():
    d, sim = ka15()
    registered = []
    on_select(sim, lambda: (registered.append(not service.wait_for_writes(0)), service.close_for_writes()))
    service.read_slot_eq(d, KA15, 8)
    assert registered == [True] and sim.active == 7


@pytest.mark.parametrize("playing", [3, 240])
def test_melody_stops_once_it_knows_which_slot_was_playing(playing):
    d, sim = melody_sim(active=playing)
    slots = (0, 1, 2, 3, 4, 5, 6, 160, 161, 162)
    for sid in slots:
        sim.saved[sid] = HwEq((HwBand("PK", 1000.0 + sid, 1.0, 1.0),), 0.0)
    sim.saved[240] = HwEq((), 0.0)
    if playing == 240:
        sim.ram, sim.count, sim.pregain = [HwBand("PK", 0.0, 0.0, 1.0)] * 10, 10, 0.0
    else:
        sim.ram, sim.count = list(sim.saved[3].bands), 1
    on_select(sim, service.close_for_writes)
    r = service.read_all_slots(d, MELODY)
    assert sim.active == playing and len(r["eqs"]) < len(slots)


# the real bridge functions in a real worker, on a simulated KA15 whose selected slot is noted in a file
WORKER = """
import sys, time
from pathlib import Path
from squigmatch.hwpeq import fiio, service
from squigmatch.hwpeq.transport import FakeTransport
from squigmatch_mobile import bridge, sidecar
from tests.hwpeq_sim import SimFiio
home = sys.argv[1]
sim = SimFiio(active=7)
def note(cmd, is_set, data):
    if is_set and cmd == 0x16:
        with open(Path(home, "selects"), "a") as f:
            f.write(f"{data[0]}\\n")
        time.sleep(0.3)
sim.on_write = note
bridge._desk_open = lambda path, info: bridge._DesktopTransport(FakeTransport(sim), "sim")
sys.exit(sidecar.main(["--home", home]))
"""


def test_the_worker_exits_on_the_playing_slot(tmp_path):
    info = bridge.hw_identify(0x2972, 0x0104, "FiiO KA15", "FiiO", "")
    proc = subprocess.Popen([sys.executable, "-c", WORKER, str(tmp_path)], cwd=ROOT,
                            stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        proc.stdin.write((json.dumps({"id": 1, "fn": "hw_desk_read_all", "args": ["sim", info]}) + "\n").encode())
        proc.stdin.flush()
        selects = tmp_path / "selects"
        deadline = time.monotonic() + 60
        while not (selects.exists() and len(selects.read_text().split()) >= 2):
            assert time.monotonic() < deadline and proc.poll() is None
            time.sleep(0.02)
        proc.stdin.close()
        assert proc.wait(60) == 0
    finally:
        proc.kill()
        proc.wait(10)
    assert selects.read_text().split()[-1] == "7"


# ------------------------------------------------------------------ gate-3
class Parametric(SimBtr):
    """A BTR17 whose Custom slot holds an EQ written over USB; `answers` limits how often it reads out."""

    def __init__(self, fc=2500.0, answers=99):
        super().__init__(active=0x3F)
        self.fc, self.answers = fc, answers

    def __call__(self, rid, p):
        if (p[6] << 8 | p[7]) != gaia3.CMD_GET_CONFIG:
            return super().__call__(rid, p)
        self.log.append((gaia3.CMD_GET_CONFIG, b""))
        if self.answers <= 0:
            return []
        self.answers -= 1
        s, e = p[8], p[9]
        body = b"".join(int((self.fc if i == 6 else f) * 3).to_bytes(2, "big") + round(q * 4096).to_bytes(2, "big")
                        + bytes([gaia3.TYPE_PEAKING, 0, 0]) for i, (f, q) in enumerate(gaia3.FIXED_BANDS)
                        if s <= i <= e)
        return [(0, gaia3.frame((p[6] << 8 | p[7]) | 0x0100, bytes([s, e]) + body))]


def btr(sim):
    return gaia3.GaiaV3Driver(BTR17, FakeTransport(sim), sleep=lambda s: None, timeout_ms=1)


def sent_config(sim):
    return any(cmd == gaia3.CMD_SET_CONFIG for cmd, _ in sim.log)


def test_btr17_parametric_slot_is_refused_before_the_backup(fresh):
    sim = Parametric()
    with pytest.raises(DeviceUnsupported, match="parametric EQ"):
        service.write_with_backup(btr(sim), BTR17, FIXED_EQ, gaia3.SLOT_USER)
    assert not sent_config(sim) and not backups(fresh)
    path = service._save_backup(BTR17, gaia3.SLOT_USER, FIXED_EQ, gaia3.SLOT_USER)
    with pytest.raises(DeviceUnsupported, match="parametric EQ"):
        service.restore_backup_file(btr(sim), BTR17, path)
    assert not sent_config(sim) and len(backups(fresh)) == 1


def test_btr17_pre_check_read_with_no_answer_is_not_a_partial_write():
    sim = Parametric(fc=2000.0, answers=1)
    with pytest.raises(DeviceUnsupported, match="didn't answer"):
        service.write_with_backup(btr(sim), BTR17, FIXED_EQ, gaia3.SLOT_USER)
    assert not sent_config(sim)


# ------------------------------------------------------------------ gate-4
def retro(sim):
    return gaia1.GaiaV1Driver(RETRO, FakeTransport(sim), sleep=lambda s: None, timeout_ms=1)


def test_retro_nano_refusing_the_first_set_changes_nothing():
    sim = Refusing(0x021A, 1)
    with pytest.raises(DeviceUnsupported, match="Nothing was written"):
        service.write_with_backup(retro(sim), RETRO, RETRO_EQ, 1)
    assert sim.eq_on == 0    # it was off, and the write's select had switched it on


def test_retro_nano_refusing_the_second_set_is_a_partial_write():
    with pytest.raises(service.WriteIncomplete):
        service.write_with_backup(retro(Refusing(0x021A, 2)), RETRO, RETRO_EQ, 1)


def test_retro_nano_refusal_after_an_unanswered_set_is_a_partial_write():
    sim = Refusing(0x021A, 2)
    first = []

    def lost(rid, p):
        out = sim(rid, p)
        if (p[2] << 8 | p[3]) == 0x021A and not first:
            first.append(1)
            return []       # applied, but the answer never arrives; the resend is refused
        return out
    with pytest.raises(service.WriteIncomplete):
        service.write_with_backup(retro(lost), RETRO, RETRO_EQ, 1)


# ------------------------------------------------------------------ restore into an alternate bank
def alt_ka15(monkeypatch, present):
    sim = SimFiio(active=1, bands=list(OLD.bands), pregain=OLD.pregain, present=present)
    sim.saved[160] = OLD
    monkeypatch.setattr(bridge, "_desk_open", lambda path, info: bridge._DesktopTransport(FakeTransport(sim), "sim"))
    return sim, bridge.hw_identify(0x2972, 0x0104, "FiiO KA15", "FiiO", "")


def test_restore_after_a_partial_write_to_an_alternate_slot(monkeypatch):
    sim, info = alt_ka15(monkeypatch, {0, 1, 2, 3, 4, 5, 6, 160, 161, 162, 240})
    assert service.resolved_bank(KA15) is None

    def dead_save(cmd, is_set, data):
        if is_set and cmd == 0x19:
            sim.on_write = None
            raise DeviceTimeout("KA15 didn't answer.")
    sim.on_write = dead_save
    with pytest.raises(service.WriteIncomplete) as e:
        bridge.hw_desk_write("sim", info, {"bands": [{"fc": 1000, "gain": 2}], "preamp": -2}, 160)
    out = json.loads(bridge.hw_desk_restore("sim", info, None, e.value.data["backup"]))
    assert out["verified"] and sim.saved[160] == OLD and service.resolved_bank(KA15) == "alt"


def test_restore_never_reaches_a_slot_the_device_lacks(monkeypatch):
    sim, info = alt_ka15(monkeypatch, {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10})
    path = service._save_backup(KA15, 160, NEW, 7)
    with pytest.raises(DeviceUnsupported, match="Nothing was written"):
        bridge.hw_desk_restore("sim", info, None, str(path))
    assert not eq_sets(sim) and service.resolved_bank(KA15) is None


# ------------------------------------------------------------------ APO push
def test_apo_push_not_begun_at_close_writes_nothing(tmp_path, monkeypatch):
    from squigmatch import apo_push
    pushed = []
    monkeypatch.setattr(apo_push, "push", lambda *a: pushed.append(not service.wait_for_writes(0)) or {})
    (tmp_path / "config.txt").write_bytes(b"")
    eq = {"bands": [{"fc": 1000, "gain": -2}], "preamp": 0}
    bridge.apo_desk_push(eq, "x", None, str(tmp_path))
    assert pushed == [True]     # registered, so end of input waits for it
    service.call_finished()
    service.close_for_writes()
    with pytest.raises(DeviceError, match="Nothing was written"):
        bridge.apo_desk_push(eq, "x", None, str(tmp_path))
    assert len(pushed) == 1


@pytest.mark.parametrize("playing", [7, KA15.disabled_slot])
def test_a_refused_alternate_restore_leaves_an_older_ka15_as_it_was(monkeypatch, playing):
    sim, info = alt_ka15(monkeypatch, {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10})
    sim.active = playing
    path = service._save_backup(KA15, 160, NEW, 7)
    with pytest.raises(DeviceUnsupported, match="Nothing was written") as e:
        bridge.hw_desk_restore("sim", info, None, str(path))
    assert sim.active == playing and "couldn't" not in str(e.value) and not eq_sets(sim)


@pytest.mark.parametrize("sim_class,info,slot", [(SimRetro, RETRO, 1)])
def test_closing_during_the_select_switches_a_retro_nano_off_again(sim_class, info, slot):
    sim = sim_class()
    sim.eq_on = 0

    def answer(rid, p):
        if (p[2] << 8 | p[3]) == gaia1.CMD_SET_USER_EQ_CONTROL:
            service.close_for_writes()
        return sim(rid, p)
    with pytest.raises(DeviceError, match="Nothing was written"):
        service.write_with_backup(retro(answer), info, RETRO_EQ, slot)
    assert sim.eq_on == 0


# ------------------------------------------------------------------ put-back details
@pytest.mark.parametrize("off_first", [True, False])
def test_putting_eq_off_back_keeps_the_slot_eq_on_returns_to(monkeypatch, off_first):
    monkeypatch.setattr(service, "_resume_slots", {})
    d, sim = ka15(7 if off_first else KA15.disabled_slot)
    if off_first:
        service.set_enabled(d, KA15, False)

    def full(*a, **kw):
        raise OSError(28, "No space left on device")
    monkeypatch.setattr(service, "_save_backup", full)
    with pytest.raises(OSError, match="No space left"):
        service.write_with_backup(d, KA15, NEW, 8)
    assert sim.active == KA15.disabled_slot
    service.set_enabled(d, KA15, True)
    assert sim.active == 7


@pytest.mark.parametrize("error", [DeviceTimeout("KA15 didn't answer."), OSError("device gone")])
def test_a_device_lost_before_a_write_keeps_its_kind_of_error(error):
    d, sim = ka15()
    lost = []

    def hook(cmd, is_set, data):
        if lost:
            raise error
        if is_set and cmd == 0x16:
            lost.append(1)
    sim.on_write = hook
    with pytest.raises(type(error)) as e:
        service.write_with_backup(d, KA15, NEW, 8)
    first = str(error).rstrip(".")
    assert str(e.value).startswith(f"{first}. SquigMatch also couldn't put back what was playing: {first}")


# ------------------------------------------------------------------ an alternate slot asked of an older KA15
OLDER = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10}


@pytest.mark.parametrize("playing", [7, KA15.disabled_slot])
def test_an_alternate_write_refused_by_an_older_ka15_leaves_it_as_it_was(monkeypatch, playing):
    sim, info = alt_ka15(monkeypatch, OLDER)
    sim.active = playing
    with pytest.raises(DeviceUnsupported, match="Nothing was written") as e:
        bridge.hw_desk_write("sim", info, {"bands": [{"fc": 1000, "gain": 2}], "preamp": -2}, 160)
    assert sim.active == playing and "couldn't" not in str(e.value) and not eq_sets(sim)


@pytest.mark.parametrize("playing", [7, KA15.disabled_slot])
def test_reading_an_alternate_slot_of_an_older_ka15_leaves_it_as_it_was(monkeypatch, playing):
    sim, info = alt_ka15(monkeypatch, OLDER)
    sim.active = playing
    out = json.loads(bridge.hw_desk_read_slot("sim", info, 160))
    assert sim.active == playing and out["slot"] == playing and out["missing"] == [160]
    assert out["disabled_slot"] == KA15.disabled_slot
    assert [s["id"] for s in out["slots"]] == [s.id for s in KA15.slots]
    if playing == KA15.disabled_slot:
        assert not out["eq"]["bands"]


@pytest.mark.parametrize("playing", [7, 1, KA15.disabled_slot])
def test_selecting_an_alternate_slot_of_an_older_ka15_leaves_it_as_it_was(monkeypatch, playing):
    sim, info = alt_ka15(monkeypatch, OLDER)
    sim.active = playing
    with pytest.raises(DeviceUnsupported, match="isn't available"):
        bridge.hw_desk_select("sim", info, 160)
    assert sim.active == playing and not eq_sets(sim)


# ------------------------------------------------------------------ restore into an alternate bank, in the service
NEWER = {0, 1, 2, 3, 4, 5, 6, 160, 161, 162, 240}


def newer_ka15(present=NEWER):
    sim = SimFiio(active=1, bands=list(OLD.bands), pregain=OLD.pregain, present=present)
    return FiioDriver(KA15, FakeTransport(sim), sleep=lambda s: None), sim


def selects(sim):
    return [b[0] for c, is_set, b in sim.log if is_set and c == 0x16]


@pytest.mark.parametrize("then_slot", [7, KA15.disabled_slot])
def test_an_alternate_restore_never_selects_an_older_slot_afterwards(then_slot):
    d, sim = newer_ka15()
    r = service.restore_backup_file(d, KA15, service._save_backup(KA15, 160, NEW, 1), then_slot=then_slot)
    assert r["verified"] and service.resolved_bank(KA15) == "alt"
    assert sim.active == 160 and then_slot not in selects(sim) and d.info.slot(7) is None
    assert any("previous slot" in w for w in r["warnings"])


def test_a_failed_alternate_restore_gives_the_driver_its_info_back():
    d, sim = newer_ka15(OLDER)
    with pytest.raises(DeviceUnsupported, match="Nothing was written"):
        service.restore_backup_file(d, KA15, service._save_backup(KA15, 160, NEW, 1))
    assert d.info is KA15


# ------------------------------------------------------------------ read-all, more stop points
@pytest.mark.parametrize("at", [9, 160])
def test_read_all_stops_at_close_around_the_alternate_bank(at):
    d, sim = newer_ka15()

    def hook(cmd, is_set, data):
        if is_set and cmd == 0x16 and data[0] == at:
            service.close_for_writes()
    sim.on_write = hook
    service.read_all_slots(d, KA15)
    after = selects(sim)[selects(sim).index(at) + 1:]
    assert after == [1] and sim.active == 1
    assert service.resolved_bank(KA15) == (None if at == 9 else "alt")


@pytest.mark.parametrize("playing", [3, 240])
def test_a_melody_read_all_begun_after_close_selects_nothing(playing):
    d, sim = melody_sim(active=playing)
    if playing == 240:
        sim.ram, sim.count = [], 0
    else:
        sim.saved[3] = HwEq((HwBand("PK", 1003.0, 1.0, 1.0),), 0.0)
        sim.ram, sim.count = list(sim.saved[3].bands), 1
    service.close_for_writes()
    service.read_all_slots(d, MELODY)
    assert not any(is_set for _, is_set, _ in sim.log)
