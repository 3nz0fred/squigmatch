"""Hardware findings from real units: the Retro Nano over USB, whole-dB pre-gain on the KA15/Melody, the JA11 and
JIEZI slot maps and pre-gain offset, the ktmicro/WalkPlay built-in tables, and high shelves on DSPs without one."""
import itertools

import pytest

from squigmatch.hwpeq import devspec, discovery, service, walkplay
from squigmatch.hwpeq.discovery import UsbCandidate
from squigmatch.hwpeq.fiio import FiioDriver
from squigmatch.hwpeq.model import DeviceUnsupported, HwBand, HwEq
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from tests.hwpeq_sim import SimFiio, candidate
from tests.test_hwpeq_catalogue_v2 import band_payloads, cand, cat_dir, fiio_driver, repo, wp_driver  # noqa: F401

RETRO = candidate(0x0A12, 0x4007, "RETRO NANO")
BANDS = HwEq((HwBand("PK", 1000.0, -3.0, 2.0), HwBand("LSC", 100.0, 2.0, 0.7), HwBand("HSC", 8000.0, -2.0, 0.7)), 0.0)


def fiio_builtin(c, active, **sim):
    info = identify(c)
    simulator = SimFiio(active=active, **sim)
    return FiioDriver(info, FakeTransport(simulator), sleep=lambda s: None), info, simulator


def sent(sim):
    return [cmd for cmd, _is_set, _data in sim.log]


# ------------------------------------------------------------------ A. Retro Nano over USB
def test_the_0xff00_interface_beats_other_vendor_pages():
    pages = [(0, 0x0001), (1, 0x000C), (2, 0xFFA0), (3, 0xFF00)]
    for order in itertools.permutations(pages):
        cs = [UsbCandidate(0x0A12, 0x4007, "RETRO NANO", "", "S", f"p{i}", i, page) for i, page in order]
        ((picked, info),) = discovery.pick_interfaces(cs, identify)
        assert (picked.interface, picked.usage_page) == (3, 0xFF00) and info.model == "FiiO Retro Nano"
    assert [discovery._rank(UsbCandidate(1, 2, "", "", "", "p", 0, p)) for p in (0xFF00, 0xFFA0, 0x000C)] == [0, 1, 2]


@pytest.mark.parametrize("via", ["builtin", "catalogue"])
def test_retro_nano_has_no_pregain_over_usb(via, request):
    if via == "builtin":
        d, info, sim = fiio_builtin(RETRO, 160, no_pregain=True)
    else:
        request.getfixturevalue("repo")
        d, info, _tr, _sl, sim = fiio_driver(None, 0x0A12, 0x4007, "RETRO NANO", no_pregain=True)
        sim.saved[160] = sim.saved.pop(sim.active)
        sim.active = 160
    assert info.pregain_range == (0.0, 0.0) and info.profile.verified and "pre-gain" in info.note.lower()
    assert d.read_eq().pregain == 0.0                         # the pre-gain GET is never sent: it would time out
    assert 0x17 not in sent(sim)
    d.write_eq(BANDS, 160)
    assert 0x17 not in sent(sim)
    assert list(sim.saved[160].bands[:3]) == list(BANDS.bands)
    with pytest.raises(DeviceUnsupported, match="pre-gain"):
        d.write_eq(HwEq(BANDS.bands, -3.0), 160)


def test_retro_nano_builtin_slots_and_note():
    info = identify(RETRO)
    assert [s.id for s in info.slots if s.writable][0] == 160 and info.disabled_slot == 11
    assert "11" in info.note and "isn't confirmed" in info.note and "didn't answer" not in info.note


def test_a_device_with_a_pregain_still_reads_it():
    d, _info, sim = fiio_builtin(candidate(), 7, pregain=-5.0)
    assert d.read_eq().pregain == -5.0 and 0x17 in sent(sim)


# ------------------------------------------------------------------ B. whole-dB pre-gain
def test_ka15_and_melody_store_whole_db_and_the_write_is_whole_db():
    for pid, product in ((0x0104, "FiiO KA15"), (0x0126, "SnowSky Melody")):
        assert identify(candidate(pid=pid, product=product)).params["pregain_step"] == 1.0
    d, _info, sim = fiio_builtin(candidate(), 7)
    d.write_eq(HwEq(BANDS.bands, -3.4), 7)
    assert sim.pregain == -4.0 and d.read_eq().pregain == -4.0
    d.write_eq(HwEq(BANDS.bands, -0.5), 7)
    assert sim.pregain == -1.0


def test_v2_ka15_and_melody_pregain_step_is_a_whole_db(repo):
    assert identify(cand(0x2972, 0x0104, "FiiO KA15")).params["pregain_step"] == 1.0
    assert identify(cand(0x2972, 0x0126, "SnowSky Melody")).params["pregain_step"] == 1.0


# ------------------------------------------------------------------ C. JIEZI and JA11
def test_jiezi_uses_report_7_slots_160_to_162_and_off_240_with_or_without_the_catalogue(cat_dir, request):
    c = candidate(0x2972, 0x0151, "JadeAudio JIEZI")
    for with_catalogue in (False, True):
        if with_catalogue:
            request.getfixturevalue("repo")
        info = identify(c)
        assert info.model == "JadeAudio JIEZI"
        assert info.params["report_id"] == 7 and info.disabled_slot == 240
        assert [(s.id, s.name) for s in info.slots if s.writable] == [(160, "USER1"), (161, "USER2"), (162, "USER3")]
        assert info.pregain_range == (-12.0, 12.0) and info.params["pregain_step"] == 1.0


@pytest.mark.parametrize("via", ["builtin", "catalogue"])
def test_ja11_user_slot_off_slot_and_the_12_db_pregain_register(via, request):
    c = candidate(0x2972, 0x0102, "JadeAudio JA11")
    if via == "catalogue":
        request.getfixturevalue("repo")
    info = identify(c)
    assert info.params["report_id"] == 2 and info.disabled_slot == 4
    assert info.params["post_save_wait_s"] == 2.2
    assert [(s.id, s.name) for s in info.slots] == [(3, "USER1")]
    assert info.pregain_range == (-24.0, 0.0) and devspec.preamp_offset(info) == 12.0
    sim = SimFiio(active=3)
    d = FiioDriver(info, FakeTransport(sim), sleep=lambda s: None)
    d.write_eq(HwEq((HwBand("PK", 1000.0, 2.0, 1.0),), -3.3), 3)
    assert sim.pregain == 8.7                                  # the register holds the pre-gain plus 12 dB
    assert d.read_eq().pregain == -3.3                         # and it is shown as the user set it
    res = service.write_with_backup(d, info, HwEq((HwBand("PK", 1000.0, 2.0, 1.0),), -24.0), 3)
    assert res["verified"], res["diffs"]
    assert sim.pregain == -12.0
    with pytest.raises(DeviceUnsupported):
        d.write_eq(HwEq((HwBand("PK", 1000.0, 2.0, 1.0),), -24.5), 3)
    d.set_enabled(False)
    assert sim.active == 4


def test_the_new_quirks_are_validated():
    assert devspec.parse_quirks({"preamp_offset_db": 12}, "fiio") == {"preamp_offset_db": 12.0}
    assert devspec.parse_quirks({"hs_via_ls_preamp": True}, "walkplay") == {"hs_via_ls_preamp": True}
    for bad, family in (({"preamp_offset_db": 12}, "walkplay"), ({"hs_via_ls_preamp": True}, "fiio"),
                        ({"preamp_offset_db": 99}, "fiio"), ({"hs_via_ls_preamp": "yes"}, "walkplay")):
        with pytest.raises(ValueError):
            devspec.parse_quirks(bad, family)


# ------------------------------------------------------------------ D. built-in tables
def test_protocol_max_builtin():
    info = identify(cand(0x3302, 0x43CC, ""))
    assert (info.profile.gain_min, info.profile.gain_max, info.pregain_range) == (-12.0, 12.0, (-30.0, 0.0))
    assert info.types == ("PK", "LSC", "HSC", "LPQ", "HPQ") and info.params["pregain_step"] == 1.0
    assert identify(cand(0x3302, 0x4367, "")).profile.gain_max == 10.0     # other scheme-16 devices are unchanged


def test_ad1_is_no_longer_in_the_walkplay_range():
    assert walkplay._lookup(0x3302, 0x20E3) is None and walkplay._lookup(0x3302, 0x20E2) is not None


# ------------------------------------------------------------------ E. high shelf on DSPs without one
@pytest.mark.parametrize("vid,pid,name", [(0x3302, 0xC20F, "CrinEar Protocol Micro"), (0x3302, 0x12C5, "Moondrop Echo-A")])
def test_high_shelf_is_a_flipped_low_shelf_plus_pregain(repo, vid, pid, name):
    d, info, tr, _sl, sim = wp_driver(vid, pid, name)
    assert "HSC" in info.types and devspec.hs_via_ls(info) and "hardware" in info.note
    assert "not written yet" not in info.note
    eq = HwEq((HwBand("HSC", 8000.0, 2.6, 0.7), HwBand("PK", 1000.0, -2.0, 1.0)), -6.0)
    res = service.write_with_backup(d, info, eq, walkplay.CUSTOM_SLOT)
    assert res["verified"], res["diffs"]
    p = band_payloads(tr)
    assert p[0] == walkplay.band_payload(0, HwBand("LSC", 8000.0, -3.0, 0.7), fs=93750.0)   # 2.6 rounds to 3 dB
    assert sim.pregain == -3                                      # -6 plus the 3 dB of the shelf
    got = d.read_eq()
    assert (got.bands[0].type, got.bands[0].gain, got.pregain) == ("LSC", -3.0, -3.0)
    assert service.compare_eq(eq, got, info) == []
    other = HwEq((HwBand("HSC", 8000.0, 2.6, 0.7), HwBand("PK", 1000.0, -2.0, 1.0)), -8.0)
    assert service.compare_eq(other, got, info)                   # a real difference is still noticed


def test_high_shelf_that_would_push_the_pregain_out_of_range_is_refused(repo):
    d, _info, tr, _sl, sim = wp_driver(0x3302, 0xC20F, "CrinEar Protocol Micro")
    with pytest.raises(DeviceUnsupported, match="no high shelf.*pre-gain at 2 dB"):
        d.write_eq(HwEq((HwBand("HSC", 8000.0, 4.0, 0.7),), -2.0), walkplay.CUSTOM_SLOT)
    assert tr.writes == []
    d.write_eq(HwEq((HwBand("HSC", 8000.0, -9.0, 0.7),), 0.0), walkplay.CUSTOM_SLOT)   # a cut lowers it: fine
    assert sim.pregain == -9


def test_a_device_without_the_quirk_writes_a_high_shelf_as_is(repo):
    d, info, tr, *_ = wp_driver(0x3302, 0x43CC, "")
    eq = HwEq((HwBand("HSC", 8000.0, 3.0, 0.7),), -3.0)
    assert devspec.to_device_eq(info, eq) is eq
    d.write_eq(eq, walkplay.CUSTOM_SLOT)
    assert band_payloads(tr)[0] == walkplay.band_payload(0, HwBand("HSC", 8000.0, 3.0, 0.7))


def test_several_high_shelves_and_a_disabled_one_add_up(repo):
    _d, info, *_ = wp_driver(0x3302, 0xC20F, "CrinEar Protocol Micro")
    eq = HwEq((HwBand("HSC", 6000.0, 2.0, 0.7), HwBand("HSC", 9000.0, -1.0, 0.7),
               HwBand("HSC", 12000.0, 5.0, 0.7, False)), -4.0)
    dev = devspec.to_device_eq(info, eq)
    assert [(b.type, b.gain) for b in dev.bands] == [("LSC", -2.0), ("LSC", 1.0), ("LSC", 0.0)]
    assert dev.pregain == -3.0
