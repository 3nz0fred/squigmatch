"""fit_for_device, backups, verification and locking, on a simulated FiiO device."""
import json
import threading
from pathlib import Path

import pytest

from squigmatch import dsp, squig
from squigmatch.dsp import PEQFilter
from squigmatch.hwpeq import service
from squigmatch.hwpeq.discovery import pick_interfaces
from squigmatch.hwpeq.fiio import FiioDriver
from squigmatch.hwpeq.model import DeviceTimeout, DeviceUnsupported, HwBand, HwEq
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from squigmatch.manual_eq import ManualEq
from tests.hwpeq_sim import SimFiio, candidate
from tests.two_procs import run_two

KA15 = identify(candidate())
BTR17 = identify(candidate(pid=0x9999, product="FIIO BTR17"))
KA17 = identify(candidate(pid=0x0093, product="FiiO KA17"))


@pytest.fixture(autouse=True)
def config_dir(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    return tmp_path


def driver(info=KA15, **sim_kw):
    sim = SimFiio(**sim_kw)
    return FiioDriver(info, FakeTransport(sim), sleep=lambda s: None), sim


# ------------------------------------------------------------------ fit_for_device
def test_fit_basic_adds_no_clip_pregain():
    filters = [PEQFilter("PK", 1000, 6.0, 1.0), PEQFilter("LSC", 100, 3.0, 0.7)]
    eq, warnings = service.fit_for_device(filters, KA15)
    assert warnings == []
    assert eq.pregain <= 0 and eq.pregain == round(eq.pregain, 1)
    assert dsp.peak_gain_db([PEQFilter(b.type, b.fc, b.gain, b.q) for b in eq.bands]) + eq.pregain <= 1e-9
    assert eq.pregain < -5


def test_fit_too_many_bands_keeps_strongest():
    filters = [PEQFilter("PK", 100 * (i + 1), 0.5 + (3.0 if i in (2, 7) else 0.0), 1.0) for i in range(12)]
    eq, warnings = service.fit_for_device(filters, KA15)
    assert len(eq.bands) == 10
    assert {b.fc for b in eq.bands} >= {300.0, 800.0}
    assert "strongest" in warnings[0] and [b.fc for b in eq.bands] == sorted(b.fc for b in eq.bands)


def test_fit_refuses_shelf_on_pk_only_device():
    pk_only = identify(candidate(pid=0x9999, product="FiiO KA15"))
    pk_only = type(pk_only)(**{**pk_only.__dict__, "types": ("PK",)})
    with pytest.raises(DeviceUnsupported, match=r"Band 2 is a low shelf filter"):
        service.fit_for_device([PEQFilter("PK", 500, 2, 1), PEQFilter("LSC", 100, 3, 0.7)], pk_only)


def test_fit_clamps_and_warns():
    eq, warnings = service.fit_for_device([PEQFilter("PK", 10, 15.0, 20.0)], KA15)
    b = eq.bands[0]
    assert (b.fc, b.gain, b.q) == (20.0, 12.0, 8.0)
    assert [w.startswith("Band 1") for w in warnings] == [True, True, True, False]  # + a pregain-limit warning


def test_fit_pregain_limited_by_device_range_warns():
    # two +12 dB peaks at the same place: ~24 dB of boost, but the KA15's pregain stops at -12 dB
    eq, warnings = service.fit_for_device([PEQFilter("PK", 1000, 12, 1), PEQFilter("PK", 1000, 12, 1)], KA15)
    assert eq.pregain == -12.0 and any("clip" in w for w in warnings)


def test_fit_pregain_is_headroom_only_for_cuts_and_never_positive():
    eq, _ = service.fit_for_device([PEQFilter("PK", 1000, -4, 1)], KA15)
    assert -1.0 <= eq.pregain <= 0.0  # the KA15 stores whole dB, so the 0.1 dB of headroom rounds down to -1
    assert service.fit_for_device([], KA15)[0].pregain == 0.0


def test_fit_accepts_manual_eq_and_respects_extra_cut():
    m = ManualEq(preamp=-9.0)
    m.add(1000, "PK", 3.0, 1.0)
    m.add(2000, "PK", 2.0, 1.0, enabled=False)  # a disabled band isn't written
    eq, _ = service.fit_for_device(m, KA15)
    assert len(eq.bands) == 1 and eq.pregain == -9.0


def test_fit_unsupported_device_refused():
    info = identify(candidate(pid=0x0777, product="FiiO BTR5"))
    with pytest.raises(DeviceUnsupported, match="Bluetooth-only"):
        service.fit_for_device([], info)


def test_to_manual_eq():
    eq = HwEq((HwBand("PK", 100, 2, 1), HwBand("LPQ", 9000, 0, 0.7), HwBand("HSC", 8000, -1, 0.7, enabled=False)), -2.0)
    m = service.to_manual_eq(eq)
    assert [(b.type, b.fc, b.enabled) for b in m.bands] == [("PK", 100, True), ("HSC", 8000, False)]
    assert m.preamp == -2.0
    assert service.to_manual_eq(HwEq((), 3.0)).preamp == 0.0


# ------------------------------------------------------------------ backup / write / verify
NEW = HwEq((HwBand("PK", 200.0, 2.0, 1.0), HwBand("HSC", 6000.0, -3.0, 0.7)), -2.0)
OLD = (HwBand("PK", 500.0, 4.0, 1.5),)


def test_backup_is_written_before_the_first_eq_write(config_dir):
    seen = {}

    def on_write(cmd, is_set, data):
        if is_set and cmd == 0x17 and "files" not in seen:
            seen["files"] = list((config_dir / "device-backups").rglob("*.json"))

    d, sim = driver(bands=list(OLD), pregain=-1.0, on_write=on_write)
    result = service.write_with_backup(d, KA15, NEW, 7)
    assert len(seen["files"]) == 1
    saved = json.loads(seen["files"][0].read_text())
    assert saved["slot"] == 7 and saved["eq"]["bands"][0]["fc"] == 500.0 and saved["eq"]["pregain"] == -1.0
    assert result["verified"] and result["diffs"] == [] and result["backup"] == str(seen["files"][0])
    assert seen["files"][0].parent.name == "2972-0104-FiiO-KA15"
    assert sim.saved[7] == NEW


def test_backup_reads_the_target_slot_not_the_active_one():
    d, sim = driver(active=7, bands=list(OLD))
    sim.saved[8] = HwEq((HwBand("PK", 3000.0, -5.0, 2.0),), 0.0)
    result = service.write_with_backup(d, KA15, NEW, 8)
    saved = json.loads(open(result["backup"]).read())
    assert saved["slot"] == 8 and saved["active_before"] == 7 and saved["eq"]["bands"][0]["fc"] == 3000.0
    assert sim.saved[7].bands == OLD  # the other slot is untouched


def test_unreadable_slot_means_nothing_is_written():
    sim = SimFiio()
    d = FiioDriver(KA15, FakeTransport(lambda rid, p: []), sleep=lambda s: None)
    with pytest.raises(DeviceTimeout):
        service.write_with_backup(d, KA15, NEW, 7)
    assert all(w[1][0] != 0xAA for w in d.transport.writes)


def test_verify_mismatch_is_reported_with_both_values():
    d, sim = driver(bands=list(OLD))
    sim.tamper = lambda eq: HwEq(tuple(HwBand(b.type, b.fc, b.gain + 1.0, b.q) for b in eq.bands), eq.pregain)
    result = service.write_with_backup(d, KA15, NEW, 7)
    assert result["verified"] is False
    assert any("band 1 gain: wrote 2 dB, device has 3 dB" in x for x in result["diffs"])
    assert len(result["diffs"]) == 2


def test_verify_tolerates_the_devices_rounding_step():
    d, sim = driver()
    sim.tamper = lambda eq: HwEq(tuple(HwBand(b.type, b.fc, b.gain + 0.05, b.q) for b in eq.bands), eq.pregain)
    assert service.write_with_backup(d, KA15, NEW, 7)["verified"] is True


def test_verify_notices_wrong_band_count_and_pregain():
    d, sim = driver()
    sim.tamper = lambda eq: HwEq(eq.bands[:1], eq.pregain - 2)
    diffs = service.write_with_backup(d, KA15, NEW, 7)["diffs"]
    assert any("band count" in x for x in diffs) and any("pre-gain" in x for x in diffs)


def test_fixed_count_device_reset_is_really_flat():
    """The KA15 keeps 10 bands whatever count is sent. Resetting a slot to one flat band used to leave bands 2-10
    with their old boosts and cuts and fail verification ("wrote 1, device has 10")."""
    old = [HwBand("PK", 100.0 * (i + 1), 3.0 - i, 1.0) for i in range(10)]
    d, sim = driver(bands=old, fixed_count=10)
    result = service.write_with_backup(d, KA15, HwEq((HwBand("PK", 1000.0, 0.0, 1.0),), 0.0), 7)
    assert result["verified"] is True and result["diffs"] == []
    assert len(sim.saved[7].bands) == 10 and all(b.gain == 0.0 for b in sim.saved[7].bands)
    d2, sim2 = driver(bands=old, fixed_count=10)
    assert service.write_with_backup(d2, KA15, NEW, 7)["verified"] is True   # fewer bands than the device keeps
    assert sim2.saved[7].bands[:2] == NEW.bands and all(b.gain == 0.0 for b in sim2.saved[7].bands[2:])


def test_extra_bands_that_still_boost_are_reported():
    d, sim = driver(fixed_count=10)
    sim.tamper = lambda eq: HwEq(eq.bands[:2] + (HwBand("PK", 4000.0, 5.0, 1.0),) * 8, eq.pregain)
    assert any("band count" in x for x in service.write_with_backup(d, KA15, NEW, 7)["diffs"])


def test_disabled_band_verifies_as_zero_gain():
    eq = HwEq((HwBand("PK", 200.0, 5.0, 1.0, enabled=False),), 0.0)
    d, sim = driver()
    assert service.write_with_backup(d, KA15, eq, 7)["verified"] is True


def test_restore_last_backup_writes_the_old_eq_back():
    d, sim = driver(bands=list(OLD), pregain=-1.0)
    service.write_with_backup(d, KA15, NEW, 7)
    assert sim.saved[7] == NEW
    result = service.restore_last_backup(d, KA15)
    assert result["verified"] and result["slot"] == 7
    assert sim.saved[7] == HwEq(OLD, -1.0)
    again = service.restore_last_backup(d, KA15)  # restoring doesn't make a new backup, so it's repeatable
    assert again["restored"] == result["restored"]


def test_restore_without_backup_says_so():
    d, _ = driver()
    with pytest.raises(DeviceUnsupported, match="no backup"):
        service.restore_last_backup(d, KA15)


def test_latest_of_several_backups_is_restored():
    d, sim = driver(bands=list(OLD))
    service.write_with_backup(d, KA15, NEW, 7)                                   # backs up OLD
    second = HwEq((HwBand("PK", 900.0, 1.0, 1.0),), 0.0)
    service.write_with_backup(d, KA15, second, 7)                                # backs up NEW
    service.restore_last_backup(d, KA15)
    assert sim.saved[7] == NEW


def test_backup_folders_are_per_device(config_dir):
    d, _ = driver(KA17, active=4)
    service.write_with_backup(d, KA17, HwEq((HwBand("PK", 200.0, 2.0, 1.0),), -2.0), 4)
    assert (config_dir / "device-backups" / "2972-0093-FiiO-KA17").is_dir()
    assert not (config_dir / "device-backups" / "2972-0104-FiiO-KA15").exists()


def test_btr17_round_trip_uses_its_own_slots():
    d, sim = driver(BTR17, active=160)
    assert service.write_with_backup(d, BTR17, NEW, 163)["verified"]
    assert sim.saved[163] == NEW


# ------------------------------------------------------------------ locks and discovery
def test_device_lock_is_per_key_and_serialises_operations():
    assert service.device_lock("a") is service.device_lock("a")
    assert service.device_lock("a") is not service.device_lock("b")
    order = []
    gate = threading.Event()

    def on_write(cmd, is_set, data):
        if is_set and cmd == 0x17:
            order.append("start")
            gate.wait(0.3)  # hold the first write while the second one tries to begin
            order.append("end")

    d1, _ = driver(on_write=on_write)
    d2, _ = driver(on_write=lambda cmd, is_set, data: order.append("other") if cmd == 0x17 and is_set else None)
    t1 = threading.Thread(target=service.write_with_backup, args=(d1, KA15, NEW, 7))
    t2 = threading.Thread(target=service.write_with_backup, args=(d2, KA15, NEW, 7))
    t1.start()
    while "start" not in order:
        pass
    t2.start()
    gate.set()
    t1.join()
    t2.join()
    assert order == ["start", "end", "other"]


def test_pick_interfaces_prefers_vendor_page():
    cands = [candidate(usage_page=0x0C), candidate(usage_page=0xFF00), candidate(vid=0x1234, pid=1, product="x")]
    picked = pick_interfaces(cands, identify)
    assert len(picked) == 2
    assert [c.usage_page for c, i in picked if i.family == "fiio"] == [0xFF00]


def test_hidapi_transport_uses_nonblocking_zero_timeout_on_drain(monkeypatch):
    """read(0) passes timeout 0 directly (with set_nonblocking(1) on open) so _drain() is instant."""
    import sys
    import types
    from squigmatch.hwpeq.transport import HidapiTransport
    seen = []
    nonblock = []

    class FakeDev:
        def open_path(self, path): pass
        def set_nonblocking(self, flag):
            nonblock.append(flag)
        def read(self, n, timeout_ms=0):
            seen.append(timeout_ms)
            return []
        def close(self): pass

    monkeypatch.setitem(sys.modules, "hid", types.SimpleNamespace(device=FakeDev))
    tr = HidapiTransport(b"path")
    assert tr.read(0) is None and tr.read(1000) is None
    assert nonblock == [1]
    assert seen == [0, 1000]


# ------------------------------------------------------------------ slot memory
def test_slot_memory_round_trip(config_dir):
    assert service.known_slots(KA15) == {}
    service.remember_slot(KA15, 7, NEW, "read")
    service.remember_slot(KA15, 8, HwEq(OLD, -1.0), "written")
    got = service.known_slots(KA15)
    assert set(got) == {7, 8}
    eq, when, source = got[7]
    assert eq == NEW and source == "read" and when[:2] == "20" and "T" in when
    assert got[8][0] == HwEq(OLD, -1.0) and got[8][2] == "written"
    assert not list((config_dir / "device-slots").glob("*.tmp"))
    service.remember_slot(KA15, 7, HwEq((), 0.0), "restored")  # overwrites only that slot
    assert service.known_slots(KA15)[7][2] == "restored" and 8 in service.known_slots(KA15)


def test_slot_memory_is_per_device():
    service.remember_slot(KA15, 7, NEW, "read")
    assert service.known_slots(KA17) == {}


def test_corrupt_slot_file_reads_as_empty_and_recovers(config_dir):
    folder = config_dir / "device-slots"
    folder.mkdir()
    path = folder / "2972-0104-FiiO-KA15.json"
    for junk in ("{not json", "[]", '{"slots": 5}', '{"slots": {"7": {"eq": 3}}}', ""):
        path.write_text(junk, encoding="utf-8")
        assert service.known_slots(KA15) == {}
    service.remember_slot(KA15, 7, NEW, "read")
    assert service.known_slots(KA15)[7][0] == NEW


def test_write_with_backup_remembers_the_slot():
    d, sim = driver(bands=list(OLD))
    service.write_with_backup(d, KA15, NEW, 7)
    eq, _, source = service.known_slots(KA15)[7]
    assert eq == NEW and source == "written"


def test_unverified_write_is_not_remembered():
    d, sim = driver(bands=list(OLD))
    sim.tamper = lambda eq: HwEq(eq.bands[:1], eq.pregain)
    assert service.write_with_backup(d, KA15, NEW, 7)["verified"] is False
    assert service.known_slots(KA15) == {}


def test_restore_remembers_the_slot():
    d, sim = driver(bands=list(OLD), pregain=-1.0)
    service.write_with_backup(d, KA15, NEW, 7)
    service.restore_last_backup(d, KA15)
    eq, _, source = service.known_slots(KA15)[7]
    assert eq == HwEq(OLD, -1.0) and source == "restored"


# ------------------------------------------------------------------ reading every slot
def test_read_all_slots_reads_each_and_puts_the_playing_one_back():
    d, sim = driver(active=8, bands=[HwBand("PK", 800.0, 2.0, 1.0)])
    sim.saved[7] = HwEq((HwBand("PK", 700.0, -1.0, 1.0),), -1.0)
    sim.saved[9] = HwEq((HwBand("HSC", 9000.0, 3.0, 0.7),), -2.0)
    for p in range(7):
        sim.saved[p] = HwEq((HwBand("PK", 100.0 * (p + 1), 1.0, 1.0),), 0.0)
    r = service.read_all_slots(d, KA15)
    assert r["missing"] == [] and r["slot"] == 8 and sim.active == 8
    assert r["eq"] == sim.saved[8] and r["eqs"][7] == sim.saved[7] and r["eqs"][9] == sim.saved[9]
    assert set(r["eqs"]) == set(range(10))
    # presets already known are not read again; user slots always are
    d2, sim2 = driver(active=8)
    for sid in range(10):
        sim2.saved.setdefault(sid, HwEq((HwBand("PK", 1000.0, 0.0, 1.0),), 0.0))
    r2 = service.read_all_slots(d2, KA15, known={0, 1, 2, 3, 4, 5, 6})
    assert set(r2["eqs"]) == {7, 8, 9}


def test_read_all_finds_slots_the_unit_does_not_have():
    """The SnowSky Melody's model lists USER1-10 but a unit has 3: selecting a missing one answers 0xF0."""
    melody = identify(candidate(pid=0x0126, product="SNOWSKY Melody"))
    d, sim = driver(info=melody, active=162, present={0, 1, 2, 3, 4, 5, 6, 160, 161, 162})
    for sid in (0, 1, 2, 3, 4, 5, 6, 160, 161):
        sim.saved[sid] = HwEq((HwBand("PK", 1000.0 + sid, 1.0, 1.0),), 0.0)
    r = service.read_all_slots(d, melody)
    assert r["missing"] == list(range(163, 170))
    assert sim.active == 162 and r["slot"] == 162
    assert set(r["eqs"]) == {0, 1, 2, 3, 4, 5, 6, 160, 161, 162}
    service.set_missing_slots(melody, r["missing"])
    service.remember_slot(melody, 160, r["eqs"][160], "read")       # the two parts of the file don't clobber
    assert service.missing_slots(melody) == set(range(163, 170)) and 160 in service.known_slots(melody)


def test_read_all_from_eq_off_puts_eq_off_back():
    d, sim = driver(active=10)
    sim.saved[10] = HwEq((), 0.0)
    for sid in range(10):
        sim.saved[sid] = HwEq((HwBand("PK", 1000.0, 1.0, 1.0),), 0.0)
    r = service.read_all_slots(d, KA15)
    assert sim.active == 10 and r["slot"] == 10 and 10 not in r["eqs"] and len(r["eqs"]) == 10



# ---------------------------------------------------------------- SnowSky Melody quirks (measured 2026-12-04)
MELODY = identify(candidate(pid=0x0126, product="SNOWSKY Melody"))
FIT = HwEq((HwBand("PK", 1371.0, 1.6, 5.63), HwBand("PK", 13911.0, 6.5, 6.28)), -9.5)


def melody_sim(**kw):
    return driver(info=MELODY, echo_slot=True, present={0, 1, 2, 3, 4, 5, 6, 160, 161, 162}, **kw)


def test_melody_write_verifies_although_its_slot_answer_echoes():
    # Before the fix: "active slot: selected 160, device reports 255" (the pre-gain's first byte, FF)
    d, sim = melody_sim(active=0)
    sim.saved[160] = HwEq((HwBand("PK", 1000.0, 0.0, 1.0),), 0.0)
    r = service.write_with_backup(d, MELODY, FIT, 160)
    assert r["verified"], r["diffs"]
    assert sim.active == 160


def test_melody_pregain_is_rounded_down_to_whole_db():
    d, sim = melody_sim(active=160)
    d.write_eq(FIT, 160)
    assert sim.saved[160].pregain == -10.0      # -9.5 asked; the Melody would drop the .5 and keep -9 (louder)
    eq, _warnings = service.fit_for_device(FIT.bands, MELODY)
    assert eq.pregain == int(eq.pregain)


def test_a_q_stored_slightly_off_still_verifies():
    d, sim = melody_sim(active=160)
    sim.tamper = lambda eq: HwEq(tuple(HwBand(b.type, b.fc, b.gain, round(b.q * 1.003, 2)) for b in eq.bands),
                                 eq.pregain)
    r = service.write_with_backup(d, MELODY, FIT, 160)
    assert r["verified"], r["diffs"]
    assert service.compare_eq(FIT, HwEq(FIT.bands[:1] + (HwBand("PK", 13911.0, 6.5, 6.5),), -10.0), MELODY)


def test_melody_read_all_finds_the_playing_slot_by_its_eq():
    d, sim = melody_sim(active=161)
    for sid in (0, 1, 2, 3, 4, 5, 6, 160, 161, 162):
        sim.saved[sid] = HwEq((HwBand("PK", 1000.0 + sid, 1.0, 1.0),), 0.0)
    sim.ram = list(sim.saved[161].bands)
    assert d.read_slot() is None                 # nothing selected yet: unknown, not the echoed byte
    r = service.read_all_slots(d, MELODY)
    assert sim.active == 161 and r["slot"] == 161
    assert r["missing"] == list(range(163, 170))
    assert set(r["eqs"]) == {0, 1, 2, 3, 4, 5, 6, 160, 161, 162}


def test_device_refit_spends_no_bands_on_the_top_of_the_range():
    # An EQ with deep, narrow cuts near 20 kHz (what a max-out fit used to produce) re-fitted for a 10-band device:
    # the old re-fit stacked its ±12 dB bands at 19.6 kHz to chase them.
    filters = [PEQFilter("LSC", 90, 4.0, 0.7), PEQFilter("PK", 300, -2.0, 1.0), PEQFilter("PK", 2500, 3.0, 2.0),
               PEQFilter("PK", 5500, -4.0, 4.0), PEQFilter("PK", 8000, 2.5, 3.0)]
    filters += [PEQFilter("PK", 19600, -25.0, 12.0), PEQFilter("PK", 18900, -20.0, 15.0)]
    filters += [PEQFilter("PK", 60 * 1.5 ** i, 0.8 * (-1) ** i, 2.0) for i in range(8)]   # 15 bands > 10
    plan = service.plan_fit(filters, MELODY)
    assert plan.method == "refit" or len(plan.device.bands) <= 10
    assert [b for b in plan.device.bands if b.fc > 16000 and b.type == "PK"] == []


# ------------------------------------------------------------------ phase 2 service hardening
def test_resume_slot_persists_across_ephemeral_fiio_drivers():
    sim = SimFiio(active=8, bands=list(OLD))
    d1 = FiioDriver(KA15, FakeTransport(sim), sleep=lambda s: None)
    service.set_enabled(d1, KA15, False)
    assert sim.active == 10 and service.resume_slot(KA15) == 8
    # A brand-new FiioDriver (like desktop/Android open per operation) restores slot 8, not USER1 (7)
    d2 = FiioDriver(KA15, FakeTransport(sim), sleep=lambda s: None)
    service.set_enabled(d2, KA15, True)
    assert sim.active == 8


def test_read_all_slots_skips_missing_unless_force_all():
    d, sim = driver(info=MELODY, active=161, present={0, 1, 2, 3, 4, 5, 6, 160, 161, 162})
    for sid in (0, 1, 2, 3, 4, 5, 6, 160, 162):
        sim.saved[sid] = HwEq((HwBand("PK", 1000.0 + sid, 1.0, 1.0),), 0.0)
    service.set_missing_slots(MELODY, range(163, 170))
    r = service.read_all_slots(d, MELODY)
    selected = [data[0] for cmd, is_set, data in sim.log if is_set and cmd == 0x16]
    assert not any(s in selected for s in range(163, 170))
    assert r["missing"] == list(range(163, 170))

    d2, sim2 = driver(info=MELODY, active=161, present={0, 1, 2, 3, 4, 5, 6, 160, 161, 162})
    for sid in (0, 1, 2, 3, 4, 5, 6, 160, 162):
        sim2.saved[sid] = HwEq((HwBand("PK", 1000.0 + sid, 1.0, 1.0),), 0.0)
    r2 = service.read_all_slots(d2, MELODY, force_all=True)
    selected2 = [data[0] for cmd, is_set, data in sim2.log if is_set and cmd == 0x16]
    assert all(s in selected2 for s in range(163, 170))
    assert r2["missing"] == list(range(163, 170))


def test_read_all_from_eq_off_does_not_call_read_eq_at_end_including_retro_nano():
    retro_info = identify(candidate(0x0A12, 0x4007, "RETRO NANO"))
    d, sim = driver(info=retro_info, active=11, present={0, 1, 2, 3, 4, 5, 6, 160, 161, 162, 11}, no_pregain=True)
    for sid in (0, 1, 2, 3, 4, 5, 6, 160, 161, 162):
        sim.saved[sid] = HwEq((HwBand("PK", 1000.0, 1.0, 1.0),), 0.0)
    # Fail read_eq() if it is ever invoked while active == disabled_slot (11)
    orig_read_eq = d.read_eq

    def guarded_read_eq():
        assert sim.active != 11, "read_eq() must not be called when EQ is off (slot 11)"
        return orig_read_eq()

    d.read_eq = guarded_read_eq
    r = service.read_all_slots(d, retro_info)
    assert r["slot"] == 11 and r["eq"] == HwEq((), 0.0) and sim.active == 11


def test_melody_read_all_find_playing_starts_from_eq_off():
    d, sim = melody_sim(active=240)
    sim.saved[240] = HwEq((), 0.0)
    sim.ram = [HwBand("PK", 0.0, 0.0, 1.0)] * 10
    sim.count = 10
    for sid in (0, 1, 2, 3, 4, 5, 6, 160, 161, 162):
        sim.saved[sid] = HwEq((HwBand("PK", 1000.0 + sid, 1.0, 1.0),), 0.0)
    r = service.read_all_slots(d, MELODY)
    assert sim.active == 240 and r["slot"] == 240 and r["eq"] == HwEq((), 0.0)
    assert set(r["eqs"]) == {0, 1, 2, 3, 4, 5, 6, 160, 161, 162}


def test_read_active_slot_is_non_disruptive_and_handles_eq_off():
    d, sim = driver(active=8, bands=[HwBand("PK", 800.0, 2.0, 1.0)])
    r = service.read_active_slot(d, KA15)
    assert r["slot"] == 8 and r["eq"] == HwEq((HwBand("PK", 800.0, 2.0, 1.0),), 0.0)
    assert r["eqs"] == {8: r["eq"]}
    assert not any(is_set and cmd == 0x16 for cmd, is_set, _ in sim.log)

    d_off, _ = driver(active=10)
    d_off.read_eq = lambda: (_ for _ in ()).throw(AssertionError("read_eq should not run when EQ is off"))
    r_off = service.read_active_slot(d_off, KA15)
    assert r_off["slot"] == 10 and r_off["eq"] == HwEq((), 0.0) and r_off["eqs"] == {}


def test_dac_options_uses_human_readable_filter_names():
    from squigmatch.hwpeq import walkplay
    assert service.DAC_OPTIONS["filter"] == list(walkplay.DAC_FILTERS.items())
    assert ("FAST-LL" in [name for _, name in service.DAC_OPTIONS["filter"]])


# ------------------------------------------------------------------ phase 3 backups, undo & batching
def test_save_backup_is_atomic_and_returns_unique_paths(config_dir):
    p1 = service._save_backup(KA15, 7, NEW, 7)
    p2 = service._save_backup(KA15, 7, HwEq(OLD, -1.0), 7)
    assert p1 != p2 and p1.is_file() and p2.is_file()
    assert not list((config_dir / "device-backups").rglob("*.tmp"))
    assert json.loads(p1.read_text(encoding="utf-8"))["eq"]["bands"][0]["fc"] == 200.0
    assert json.loads(p2.read_text(encoding="utf-8"))["eq"]["bands"][0]["fc"] == 500.0


def test_restore_backup_file_restores_specific_backup_and_then_slot():
    d, sim = driver(active=7, bands=list(OLD), pregain=-1.0)
    old8 = HwEq((HwBand("PK", 3000.0, -5.0, 2.0),), 0.0)
    sim.saved[8] = old8
    r1 = service.write_with_backup(d, KA15, NEW, 7)
    second = HwEq((HwBand("PK", 900.0, 1.0, 1.0),), 0.0)
    service.write_with_backup(d, KA15, second, 8)
    assert sim.saved[7] == NEW and sim.saved[8] == second
    res = service.restore_backup_file(d, KA15, r1["backup"], then_slot=8)
    assert res["verified"] and res["slot"] == 7
    assert sim.saved[7] == HwEq(OLD, -1.0)
    assert sim.active == 8


def test_write_with_backup_restores_active_slot_when_prewrite_read_eq_fails(config_dir):
    d, sim = driver(active=7, bands=list(OLD))
    d.read_eq = lambda: (_ for _ in ()).throw(DeviceTimeout("No answer"))
    with pytest.raises(DeviceTimeout):
        service.write_with_backup(d, KA15, NEW, 8)
    assert sim.active == 7
    assert not list((config_dir / "device-backups").rglob("*.json"))


def test_remember_slots_batches_and_read_slot_eq_restores_active(config_dir):
    service.remember_slots(KA15, {7: NEW, 8: HwEq(OLD, -1.0)}, "read", missing=[9])
    known = service.known_slots(KA15)
    assert set(known) == {7, 8} and service.missing_slots(KA15) == {9}
    assert not list((config_dir / "device-slots").rglob("*.tmp"))

    d, sim = driver(active=7, bands=list(OLD))
    sim.saved[8] = HwEq((HwBand("PK", 2200.0, 3.0, 1.0),), -2.0)
    r = service.read_slot_eq(d, KA15, 8)
    assert sim.active == 7 and r["slot"] == 7
    assert r["eqs"][8] == sim.saved[8]


def test_ka15_dual_bank_resolves_users_b_when_active_or_users_a_refused(config_dir):
    # Newer KA15 firmware uses USERS_B (160, 161, 162) instead of USERS_A (7, 8, 9)
    ka15_live = identify(candidate(0x2972, 0x0104, "FIIO KA15"))
    present = {0, 1, 2, 3, 4, 5, 6, 10, 160, 161, 162}
    d, sim = driver(info=ka15_live, active=162, present=present, bands=list(OLD))
    for sid in (160, 161):
        sim.saved[sid] = HwEq((HwBand("PK", 1000.0 + sid, 1.0, 1.0),), 0.0)
    r = service.read_active_slot(d, ka15_live)
    resolved = r["info"]
    assert [s.id for s in resolved.slots if s.writable] == [160, 161, 162]
    assert d.info is resolved
    assert 162 in r["eqs"]

    # Also resolves during read_all_slots when starting on factory slot 0 (7..9 refused -> probes 160..162)
    d2, sim2 = driver(info=ka15_live, active=0, present=present, bands=list(OLD))
    for sid in (0, 1, 2, 3, 4, 5, 6, 160, 161, 162):
        sim2.saved[sid] = HwEq((HwBand("PK", 800.0 + sid, 1.0, 1.0),), 0.0)
    r2 = service.read_all_slots(d2, ka15_live, force_all=True)
    assert [s.id for s in r2["info"].slots if s.writable] == [160, 161, 162]
    assert {160, 161, 162}.issubset(set(r2["eqs"]))
    assert sim2.active == 0

    # Bank choice ("alt") is persisted so a fresh identify() resolves with driver=None across polls/non-user starts
    assert service.resolved_bank(ka15_live) == "alt"
    fresh_ka15 = identify(candidate(0x2972, 0x0104, "FIIO KA15"))
    resolved_offline = service.resolve_info(None, fresh_ka15)
    assert [s.id for s in resolved_offline.slots if s.writable] == [160, 161, 162]


def test_write_with_backup_rejects_unavailable_slot_and_restores_active(config_dir):
    ka15_live = identify(candidate(0x2972, 0x0104, "FIIO KA15"))
    present = {0, 1, 2, 3, 4, 5, 6, 10, 160, 161, 162}
    d, sim = driver(info=ka15_live, active=0, present=present, bands=list(OLD))
    with pytest.raises(DeviceUnsupported, match="Slot 7 isn't available"):
        service.write_with_backup(d, ka15_live, NEW, 7)
    assert sim.active == 0
    assert not list((config_dir / "device-backups").rglob("*.json"))


def test_device_lock_is_reentrant():
    lock = service.device_lock("reentrant-test")
    assert isinstance(lock, service.DeviceLock)
    with lock:
        with lock:
            pass


def test_fit_for_device_and_plan_fit_accept_hweq_preserving_pregain_and_types():
    jiezi = identify(candidate(0x2972, 0x0151, "JadeAudio JIEZI"))
    hw_neg = HwEq((HwBand("PK", 1000.0, -3.0, 1.0), HwBand("LPQ", 8000.0, 0.0, 0.7)), pregain=-5.0)
    fitted, _warnings = service.fit_for_device(hw_neg, jiezi)
    assert fitted.pregain == -5.0
    assert [b.type for b in fitted.bands] == ["PK", "LPQ"]
    plan_neg = service.plan_fit(hw_neg, jiezi)
    assert plan_neg.method == "direct"
    assert plan_neg.original_pregain == -5.0
    assert plan_neg.device.pregain == -5.0

    # Positive pregain is NOT clamped to 0 by ManualEq on plan_fit (original_pregain keeps +2.0)
    hw_pos = HwEq((HwBand("PK", 1000.0, -3.0, 1.0), HwBand("LPQ", 8000.0, 0.0, 0.7)), pregain=2.0)
    plan_pos = service.plan_fit(hw_pos, jiezi)
    assert plan_pos.original_pregain == 2.0
    assert [b.type for b in plan_pos.device.bands] == ["PK", "LPQ"]


def test_ka15_alt_off_resolves_240_and_inherits_from_builtin_model(config_dir):
    from squigmatch.hwpeq import devspec, fiio
    # Simulate an older downloaded catalogue-v2 entry that omits alt_users and alt_off
    entry = {
        "family": "fiio", "vid": 0x2972, "pid": 0x0104, "name": "FiiO KA15", "bands": 10,
        "filters": ["PK", "LSC", "HSC", "LPQ", "HPQ", "BP", "AP"], "gain": [-12, 12], "q": [0.1, 10],
        "freq": [20, 20000], "preamp": [-24, 0], "preamp_step": 1.0, "slots": 3, "users": "USERS_A", "off": 10,
        "verified": True,
    }
    spec = devspec.parse_spec(entry)
    m = fiio.from_spec(spec, entry)
    assert m.alt_users == fiio.USERS_B[:3] and m.alt_off == 240
    info = fiio._info(candidate(0x2972, 0x0104, "FIIO KA15"), m)
    d, _ = driver(info=info, active=240, present={0, 1, 2, 3, 4, 5, 6, 160, 161, 162, 240})
    r = service.read_active_slot(d, info)
    assert r["info"].disabled_slot == 240
    assert [s.id for s in r["info"].slots if s.writable] == [160, 161, 162]


def test_walkplay_write_and_verify_retries_once_on_dropped_packet(config_dir):
    bp = identify(candidate(0x3302, 0x43E8, "TE-C"))
    calls = []
    wanted = HwEq((HwBand("PK", 1000.0, 1.5, 1.41),), -2.0)

    class FlakyWalkPlay:
        def read_slot(self):
            return 101

        def read_eq(self):
            # First read after first write simulates a dropped pregain packet (0.0 instead of -2.0)
            if len(calls) == 1:
                return HwEq(wanted.bands, 0.0)
            return wanted

        def write_eq(self, eq, slot):
            calls.append((eq, slot))

    diffs, got = service._write_and_verify(FlakyWalkPlay(), bp, wanted, 101)
    assert diffs == [] and got == wanted and len(calls) == 2


# ------------------------------------------------------------------ slot names and slot memory shared by two apps
def _refuse_reads(monkeypatch, name):
    real_bytes, real_text = Path.read_bytes, Path.read_text

    def refuse(real):
        def read(self, *a, **kw):
            if self.name == name:
                raise PermissionError(13, "Access is denied")
            return real(self, *a, **kw)
        return read

    monkeypatch.setattr(Path, "read_bytes", refuse(real_bytes))
    monkeypatch.setattr(Path, "read_text", refuse(real_text))


def test_two_processes_both_keep_their_slot_names(config_dir):
    run_two(config_dir, """
from squigmatch.hwpeq import service
for i in range(8):
    service.save_slot_name(f"dev-{tag}", i, f"name {i}")
""")
    for t in "ab":
        assert len(service.slot_names_of(f"dev-{t}")) == 8


def test_slot_names_saved_by_another_app_are_seen(config_dir):
    service.save_slot_name("dev", 1, "Mine")
    assert service.slot_names_of("dev") == {1: "Mine"}
    service.slot_names_path().write_text('{"dev": {"1": "Theirs"}}', encoding="utf-8")
    assert service.slot_names_of("dev") == {1: "Theirs"}


def test_unreadable_slot_names_are_not_saved_over(config_dir, monkeypatch):
    service.save_slot_name("dev", 1, "Kept")
    path = service.slot_names_path()
    before = path.read_bytes()
    _refuse_reads(monkeypatch, "device-slot-names.json")
    service._names_cache = None
    with pytest.raises(OSError, match="not saving over it"):
        service.save_slot_name("dev", 2, "New")
    monkeypatch.undo()
    assert path.read_bytes() == before


def test_damaged_slot_names_are_moved_aside_and_kept(config_dir):
    service.slot_names_path().write_bytes(b"{not json")
    service.save_slot_name("dev", 1, "New")
    assert (config_dir / "device-slot-names.json.bak").read_bytes() == b"{not json"
    assert service.slot_names_of("dev") == {1: "New"}


def _memory(config_dir):
    return config_dir / "device-slots" / f"{service.safe_name(KA15.key)}.json"


def test_two_processes_both_keep_what_their_slots_held(config_dir):
    run_two(config_dir, """
from squigmatch.hwpeq import service
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.model import HwEq
from tests.hwpeq_sim import candidate
info = identify(candidate())
for i in range(8):
    service.remember_slot(info, i + (0 if tag == "a" else 100), HwEq((), 0.0), "read")
""")
    assert len(service.known_slots(KA15)) == 16


def test_unreadable_slot_memory_is_not_saved_over(config_dir, monkeypatch):
    service.remember_slot(KA15, 1, HwEq((), -1.0), "read")
    before = _memory(config_dir).read_bytes()
    _refuse_reads(monkeypatch, _memory(config_dir).name)
    service.remember_slot(KA15, 2, HwEq((), 0.0), "read")      # never raises
    monkeypatch.undo()
    assert _memory(config_dir).read_bytes() == before


def test_damaged_slot_memory_is_moved_aside_and_kept(config_dir):
    path = _memory(config_dir)
    path.parent.mkdir(parents=True)
    path.write_bytes(b"{not json")
    service.remember_slot(KA15, 1, HwEq((), 0.0), "read")
    assert path.with_name(path.name + ".bak").read_bytes() == b"{not json"
    assert list(service.known_slots(KA15)) == [1]


def test_unreadable_slot_names_are_tried_once_a_while_without_waiting(config_dir, monkeypatch):
    service.save_slot_name("dev", 1, "Kept")
    assert service.slot_names_of("dev") == {1: "Kept"}
    path = service.slot_names_path()
    path.write_text('{"dev": {"1": "Changed"}}', encoding="utf-8")
    tries, real = [], Path.read_bytes

    def refuse(self):
        if self.name == path.name:
            tries.append(1)
            raise PermissionError(13, "Access is denied")
        return real(self)

    clock = [1000.0]
    monkeypatch.setattr(Path, "read_bytes", refuse)
    monkeypatch.setattr(service.time, "monotonic", lambda: clock[0])
    monkeypatch.setattr(service.time, "sleep", lambda s: pytest.fail("the window thread waited"))
    for _ in range(10):
        assert service.slot_names_of("dev") == {1: "Kept"}      # the last good names
    assert len(tries) == 1
    clock[0] += service.NAMES_RETRY_S + 1
    monkeypatch.setattr(Path, "read_bytes", real)
    assert service.slot_names_of("dev") == {1: "Changed"}
