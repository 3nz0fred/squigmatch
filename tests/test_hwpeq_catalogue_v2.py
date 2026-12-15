"""The schema-2 device catalogue (devices/catalogue-v2.json): validation, v2-then-v1 fallback, every quirk's effect on
the bytes a driver writes, name tokens for shared USB ids, planned (recognised, not yet supported) devices, and
fits that respect each device's own limits."""
import base64
import copy
import json
import math
from pathlib import Path

import pytest

from squigmatch import dsp, ed25519, squig, updates
from squigmatch.hwpeq import catalogue, devspec, fiio, ktmicro, service, walkplay
from squigmatch.hwpeq.discovery import UsbCandidate
from squigmatch.hwpeq.driver import driver_for
from squigmatch.hwpeq.model import DeviceUnsupported, HwBand, HwEq
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from tests.hwpeq_sim import SimFiio
from tests.hwpeq_sim_more import SimKt, SimWalkPlay

SEED = bytes(range(32))
PUB_B64 = base64.b64encode(ed25519.public_key(SEED)).decode()
REPO_V2 = Path(__file__).resolve().parents[1] / "devices" / "catalogue-v2.json"


def cand(vid, pid, product=""):
    return UsbCandidate(vid, pid, product, "", "", "p", 0, 0xFF00)


def sign(raw: bytes, seed=SEED) -> str:
    return base64.b64encode(ed25519.sign(seed, raw)).decode()


def doc2(devices, version=1, schema=2, min_app="9.0.0"):
    return json.dumps({"schema": schema, "version": version, "min_app": min_app, "devices": devices}).encode()


def doc1(devices, version=1):
    return json.dumps({"schema": 1, "version": version, "min_app": "9.0.0", "devices": devices}).encode()


V1_NEW = {"family": "walkplay", "vid": 0x3302, "pid": 0x7777, "name": "Test Dongle", "scheme": 16}
REPO_ENTRIES = json.loads(REPO_V2.read_bytes())["devices"]


def repo_entry(name):
    return copy.deepcopy(next(e for e in REPO_ENTRIES if e["name"] == name))


@pytest.fixture(autouse=True)
def cat_dir(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(updates, "UPDATE_PUBLIC_KEY", PUB_B64)
    monkeypatch.setattr(updates, "__version__", "9.1.0")
    catalogue.reset()
    yield tmp_path
    catalogue.reset()


def install(d, raw: bytes, v2: bool, sig: str | None = None):
    name, sname = (catalogue.FILE_NAME_V2, catalogue.SIG_NAME_V2) if v2 else (catalogue.FILE_NAME, catalogue.SIG_NAME)
    (d / name).write_bytes(raw)
    (d / sname).write_text(sign(raw) if sig is None else sig)


@pytest.fixture
def repo(cat_dir):
    """The repo's own catalogue-v2.json installed (signed with the test key)."""
    install(cat_dir, REPO_V2.read_bytes(), True)
    return cat_dir


def hexb(b):
    return bytes(b).hex(" ").upper()


# ================================================================== the file itself
def test_repo_file_validates_and_lists_every_dac():
    version, entries, skipped = catalogue.parse(REPO_V2.read_bytes(), check_app=False, schema=2)
    assert skipped == [] and version >= 1
    assert len(entries) == 23
    assert {e.family for e in entries} == {"walkplay", "fiio", "ktmicro", "moondrop", "moondrop_freedsp1"}
    assert sorted(e.spec.name for e in entries if e.planned) == ["Moondrop DUSK-SP", "Moondrop Dawn Pro 2",
                                                                  "Moondrop FreeDSP Mini"]
    for e in entries:
        assert e.spec.tested and e.spec.status in ("supported", "planned")


def test_repo_file_is_not_read_as_schema_1():
    with pytest.raises(catalogue.CatalogueError, match="format 2"):
        catalogue.parse(REPO_V2.read_bytes(), check_app=False, schema=1)
    assert catalogue.schema_of(REPO_V2.read_bytes()) == 2
    assert catalogue.schema_of(b"[]") == 1 and catalogue.schema_of(b"nonsense") == 1


def test_every_supported_entry_builds_an_info_that_agrees_with_its_entry(repo):
    for e in REPO_ENTRIES:
        if e.get("status") == "planned":
            continue
        info = identify(cand(e["vid"], e["pid"], (e.get("tokens") or [""])[0]))
        assert info.supported and info.family == e["family"], e["name"]
        p = info.profile
        assert (info.model, p.max_bands, list(info.types)) == (e["name"], e["bands"], e["filters"]), e["name"]
        assert (p.gain_min, p.gain_max, p.q_min, p.q_max) == (*e["gain"], *e["q"]), e["name"]
        assert (p.fc_min, p.fc_max) == tuple(float(x) for x in e["freq"]), e["name"]
        assert info.params["quirks"] == {k: v for k, v in e.get("quirks", {}).items() if v is not False}, e["name"]
        assert info.params["tested"] == tuple(e["tested"])
        if "shelf_gain" in e:
            assert (p.shelf_gain_min, p.shelf_gain_max) == tuple(float(x) for x in e["shelf_gain"])
        if "shelf_q" in e:
            assert (p.shelf_q_min, p.shelf_q_max) == tuple(float(x) for x in e["shelf_q"])


BAD = [
    ("unknown quirk", lambda e: e["quirks"].update(turbo=True), "unknown quirk 'turbo'"),
    ("quirk type", lambda e: e["quirks"].update(shelf_q_scale="1.41"), "shelf_q_scale"),
    ("quirk range", lambda e: e["quirks"].update(shelf_q_scale=40), "shelf_q_scale"),
    ("quirk bool", lambda e: e["quirks"].update(fill_bands=1), "fill_bands"),
    ("pacing range", lambda e: e["quirks"].update(write_pacing_ms=-1), "write_pacing_ms"),
    ("pacing nan", lambda e: e["quirks"].update(write_pacing_ms=float("nan")), "write_pacing_ms"),
    ("fs on wrong family", lambda e: e["quirks"].update(fs_hz=93750), "isn't implemented for fiio"),
    ("quirks not object", lambda e: e.update(quirks=["fill_bands"]), "quirks"),
    ("filters unknown", lambda e: e.update(filters=["PK", "XX"]), "filters"),
    ("filters empty", lambda e: e.update(filters=[]), "filters"),
    ("filters dup", lambda e: e.update(filters=["PK", "PK"]), "filters"),
    ("filter the family can't store", lambda e: e.update(filters=["PK", "AP"], family="ktmicro"), "can't store"),
    ("gain order", lambda e: e.update(gain=[12, -12]), "gain"),
    ("gain huge", lambda e: e.update(gain=[-99, 99]), "gain"),
    ("q zero", lambda e: e.update(q=[0, 10]), "'q'"),
    ("shelf_q inverted", lambda e: e.update(shelf_q=[2, 1]), "shelf_q"),
    ("freq text", lambda e: e.update(freq=["a", "b"]), "freq"),
    ("preamp step", lambda e: e.update(preamp_step=0.3), "preamp_step"),
    ("preamp inverted", lambda e: e.update(preamp=[0, -3]), "preamp"),
    ("tested unknown", lambda e: e.update(tested=["somebody"]), "tested"),
    ("untested + more", lambda e: e.update(tested=["untested", "developer"]), "tested"),
    ("status unknown", lambda e: e.update(status="soon"), "status"),
    ("planned family on supported", lambda e: e.update(family="moondrop"), "unknown family"),
    ("slots over users", lambda e: e.update(slots=9), "slots"),
    ("bands zero", lambda e: e.update(bands=0), "bands"),
    ("vid bool", lambda e: e.update(vid=True), "vid"),
    ("name long", lambda e: e.update(name="x" * 61), "name"),
]


@pytest.mark.parametrize("label,mutate,reason", BAD, ids=[b[0] for b in BAD])
def test_bad_fiio_entries_are_skipped_with_a_reason(cat_dir, label, mutate, reason):
    good = repo_entry("FiiO KA15")
    bad = repo_entry("FiiO KA15")
    mutate(bad)
    raw = doc2([good, bad])
    install(cat_dir, raw, True)
    st = catalogue.status()
    assert (catalogue.details()["schema"], st["devices"], len(st["skipped"])) == (2, 1, 1), st
    assert reason in st["skipped"][0], st["skipped"]
    assert identify(cand(0x2972, 0x0104, "FiiO KA15")).supported     # the good entry still loads


def test_bad_planned_entries(cat_dir):
    planned = repo_entry("Moondrop FreeDSP Mini")
    cases = [dict(planned, reason=""), {k: v for k, v in planned.items() if k != "reason"},
             dict(planned, family="fiio"), dict(planned, quirks={"made_up": True}), dict(planned, reason="x" * 301)]
    install(cat_dir, doc2([planned] + cases), True)
    st = catalogue.status()
    assert (st["devices"], len(st["skipped"])) == (1, len(cases))


def test_missing_and_wrong_typed_family_specific_fields(cat_dir):
    no_scheme = repo_entry("TANCHJIM SPACE II")
    del no_scheme["scheme"]
    bad_scheme = dict(repo_entry("TANCHJIM SPACE II"), scheme=99)
    install(cat_dir, doc2([no_scheme, bad_scheme]), True)
    st = catalogue.status()
    assert st["devices"] == 0 and len(st["skipped"]) == 2


def test_walkplay_v2_entries_may_carry_name_tokens(cat_dir):
    # schema 2 allows tokens on walkplay so two products on one id can be told apart (TE-C vs Black Pearl)
    tokened = dict(repo_entry("TANCHJIM SPACE II"), tokens=["SPACE"])
    install(cat_dir, doc2([tokened]), True)
    assert catalogue.status()["devices"] == 1


def test_unknown_fields_are_ignored(cat_dir):
    e = repo_entry("FiiO KA15")
    e["future_field"] = {"anything": [1, 2, 3]}
    install(cat_dir, doc2([e, {"nothing": "useful"}]), True)
    st = catalogue.status()
    assert (st["devices"], len(st["skipped"])) == (1, 1)


def test_file_level_rejections_for_schema_2(cat_dir):
    for raw, sig, part in ((doc2([], schema=1), None, "format 1"), (doc2([], min_app="9.9.9"), None, "needs SquigMatch"),
                           (doc2([]), sign(doc2([]), bytes(32)), "not signed"), (b"[1,", None, "JSON")):
        catalogue.reset()
        install(cat_dir, raw, True, sig)
        st = catalogue.status()
        assert part in st["error"] and st["source"] == "built-in", (part, st)


# ================================================================== v2 first, v1 as the fallback
def test_v2_is_preferred_over_v1(cat_dir):
    install(cat_dir, doc1([V1_NEW], version=7), False)
    install(cat_dir, REPO_V2.read_bytes(), True)
    st, det = catalogue.status(), catalogue.details()
    assert (det["schema"], st["version"], st["devices"], st["error"], det["fallback"]) == (2, json.loads(REPO_V2.read_bytes())["version"], 23, None, None)
    assert not identify(cand(0x3302, 0x7777)).supported          # the v1-only entry isn't read


def test_v1_alone_still_works(cat_dir):
    install(cat_dir, doc1([V1_NEW], version=4), False)
    st, det = catalogue.status(), catalogue.details()
    assert (det["schema"], st["version"], st["devices"], st["error"], det["fallback"]) == (1, 4, 1, None, None)
    assert identify(cand(0x3302, 0x7777)).family == "walkplay"


@pytest.mark.parametrize("what", ["tampered", "unsigned", "too_new", "bad_schema", "wrong_key"])
def test_unusable_v2_falls_back_to_v1(cat_dir, what):
    install(cat_dir, doc1([V1_NEW], version=4), False)
    raw = REPO_V2.read_bytes()
    if what == "tampered":
        install(cat_dir, raw, True)
        (cat_dir / catalogue.FILE_NAME_V2).write_bytes(raw.replace(b"FiiO KA15", b"FiiO KA1X"))
    elif what == "unsigned":
        install(cat_dir, raw, True)
        (cat_dir / catalogue.SIG_NAME_V2).unlink()
    elif what == "too_new":
        install(cat_dir, doc2([], min_app="99.0.0"), True)
    elif what == "bad_schema":
        install(cat_dir, doc2([], schema=1), True)
    else:
        install(cat_dir, raw, True, sign(raw, bytes(32)))
    st, det = catalogue.status(), catalogue.details()
    assert (det["schema"], st["version"], st["devices"], st["error"]) == (1, 4, 1, None)
    assert det["fallback"], "the details say why v2 wasn't used"
    assert identify(cand(0x3302, 0x7777)).supported


def test_both_unusable_is_a_status_error_and_built_in(cat_dir):
    install(cat_dir, REPO_V2.read_bytes(), True, "!!not base64")
    install(cat_dir, doc1([V1_NEW]), False, "!!not base64")
    st = catalogue.status()
    assert (st["version"], st["source"], st["devices"]) == (0, "built-in", 0)
    assert "not signed" in st["error"]
    assert identify(cand(0x2972, 0x0104, "FiiO KA15")).model == "FiiO KA15"       # built-ins untouched


def test_status_keeps_exactly_the_keys_the_apps_read(repo):
    st = catalogue.status()
    assert set(st) == {"version", "source", "devices", "checked", "error", "skipped"}
    assert st["source"] == "downloaded"
    assert catalogue.details()["planned"] == ["Moondrop Dawn Pro 2", "Moondrop FreeDSP Mini", "Moondrop DUSK-SP"]


class Served:
    def __init__(self, v2=None, v1=None, v2_sig=None, v1_sig=None):
        self.files = {}
        for url, sig_url, raw, sig in ((catalogue.CATALOGUE_V2_URL, catalogue.SIGNATURE_V2_URL, v2, v2_sig),
                                       (catalogue.CATALOGUE_URL, catalogue.SIGNATURE_URL, v1, v1_sig)):
            if raw is not None:
                self.files[url] = raw
                self.files[sig_url] = (sign(raw) if sig is None else sig).encode()
        self.calls = []

    def __call__(self, url, limit):
        self.calls.append(url)
        if url not in self.files:
            raise OSError("404")
        return self.files[url]


def test_refresh_downloads_v2_and_keeps_v1_current(cat_dir, monkeypatch):
    served = Served(v2=REPO_V2.read_bytes(), v1=doc1([V1_NEW], version=3))
    monkeypatch.setattr(catalogue, "_fetch", served)
    st = catalogue.refresh(True)
    assert (catalogue.details()["schema"], st["devices"], st["error"]) == (2, 23, None)
    assert served.calls[0] == catalogue.CATALOGUE_V2_URL
    assert (cat_dir / catalogue.FILE_NAME_V2).exists() and (cat_dir / catalogue.SIG_NAME_V2).exists()
    assert (cat_dir / catalogue.FILE_NAME).exists()
    catalogue.reset()                       # survives a restart and is verified again
    assert catalogue.details()["schema"] == 2


def test_refresh_without_v2_published_uses_v1(cat_dir, monkeypatch):
    monkeypatch.setattr(catalogue, "_fetch", Served(v1=doc1([V1_NEW], version=3)))
    st = catalogue.refresh(True)
    assert (catalogue.details()["schema"], st["version"], st["error"]) == (1, 3, None)
    assert not (cat_dir / catalogue.FILE_NAME_V2).exists()


def test_refresh_with_a_badly_signed_v2_keeps_the_v1(cat_dir, monkeypatch):
    raw = REPO_V2.read_bytes()
    monkeypatch.setattr(catalogue, "_fetch", Served(v2=raw, v1=doc1([V1_NEW], version=3),
                                                    v2_sig=sign(raw, bytes(32))))
    st = catalogue.refresh(True)
    assert (catalogue.details()["schema"], st["version"], st["error"]) == (1, 3, None)
    assert not (cat_dir / catalogue.FILE_NAME_V2).exists()      # nothing unverified touches the disk


def test_refresh_never_downgrades_v2(cat_dir, monkeypatch):
    monkeypatch.setattr(catalogue, "_fetch", Served(v2=doc2([repo_entry("FiiO KA15")], version=5)))
    catalogue.refresh(True)
    monkeypatch.setattr(catalogue, "_fetch", Served(v2=doc2([repo_entry("FiiO KA15")], version=4)))
    assert catalogue.refresh(True)["version"] == 5


def test_refresh_offline_is_status_not_exception(cat_dir, monkeypatch):
    monkeypatch.setattr(catalogue, "_fetch", lambda url, limit: (_ for _ in ()).throw(OSError("offline")))
    st = catalogue.refresh(True)
    assert "offline" in st["error"] and st["source"] == "built-in"


# ================================================================== recognising devices: shared ids and names
def test_shared_id_31b2_0111_is_told_apart_by_usb_name(repo):
    allegro = identify(cand(0x31B2, 0x0111, "Kiwi Ears-Allegro Mini"))
    jm12 = identify(cand(0x31B2, 0x0111, "KT02H20 HIFI Audio"))
    assert (allegro.model, allegro.profile.max_bands, allegro.types) == ("Kiwi Ears Allegro Mini", 5, ("PK",))
    assert (jm12.model, jm12.profile.max_bands, jm12.types) == ("JCally JM12", 5, ("PK", "LSC", "HSC"))
    assert identify(cand(0x31B2, 0x0111, "JCally something")).model == "JCally JM12"


def test_another_name_on_the_shared_id_is_left_to_the_built_in_table(repo):
    other = identify(cand(0x31B2, 0x0111, "Kiwi Ears Allegro Pro"))
    assert other.family == "ktmicro" and other.model.startswith("KT Micro 0111")


def test_retro_nano_is_matched_by_name_on_its_own_vendor_id(repo):
    info = identify(cand(0x0A12, 0x4007, "RETRO NANO"))
    assert (info.family, info.model, info.profile.q_min, info.profile.q_max) == ("fiio", "SnowSky RETRO NANO", 0.25, 8.0)
    assert not identify(cand(0x0A12, 0x4007, "Some Bluetooth Speaker")).supported or \
        identify(cand(0x0A12, 0x4007, "Some Bluetooth Speaker")).model != "SnowSky RETRO NANO"


def test_ad1_on_a_walkplay_vendor_id_is_a_kt_micro_device(repo):
    info = identify(cand(0x3302, 0x20E3, "AD1"))
    assert (info.family, info.model) == ("ktmicro", "Kiwi Ears AD1")
    assert isinstance(driver_for(info, FakeTransport()), ktmicro.KtMicroDriver)


def test_ad1_without_the_catalogue_is_ktmicro_not_walkplay():
    """The WalkPlay pid range 0x2000-0x20FF used to claim it; 0x20E3 is excluded and the built-in ktmicro table has it."""
    info = identify(cand(0x3302, 0x20E3, "AD1"))
    assert (info.family, info.model) == ("ktmicro", "Kiwi Ears AD1")
    assert identify(cand(0x3302, 0x20E4, "")).family == "walkplay"   # the rest of the range is unchanged


def test_builtin_devices_still_identify_without_a_catalogue():
    assert identify(cand(0x2972, 0x0104, "FiiO KA15")).model == "FiiO KA15"
    assert identify(cand(0x3302, 0x43CC, "")).model == "CrinEar Protocol Max"


def test_catalogue_beats_builtin_numbers_for_the_same_device(cat_dir):
    before = identify(cand(0x3302, 0x43CC, ""))
    assert (before.profile.gain_max, before.pregain_range) == (12.0, (-30.0, 0.0))   # built-in override
    assert before.profile.shelf_q_max is None   # the catalogue adds the shelf Q limit
    install(cat_dir, REPO_V2.read_bytes(), True)
    after = identify(cand(0x3302, 0x43CC, ""))
    assert (after.profile.gain_max, after.pregain_range, after.types) == (12.0, (-30.0, 0.0),
                                                                          ("PK", "LSC", "HSC", "LPQ", "HPQ"))


# ================================================================== planned devices
PLANNED = [(0x35D8, 0x011D, "DAWN PRO2", "Moondrop Dawn Pro 2"), (0x35D8, 0x98D4, "FreeDSP Mini", "Moondrop FreeDSP Mini"),
           (0x35D8, 0x1499, "DUSK-SP", "Moondrop DUSK-SP")]


@pytest.mark.parametrize("vid,pid,product,name", PLANNED)
def test_planned_devices_are_recognised_but_refused(repo, vid, pid, product, name):
    info = identify(cand(vid, pid, product))
    assert (info.supported, info.family, info.model) == (False, "unsupported", name)
    assert info.params["planned"] is True and info.params.get("audio") is True
    assert "recognised" in info.note and "can't write to it yet" in info.note and "Nothing was sent" in info.note
    assert "isn't in the list yet" not in info.note                # not shown as an unknown device
    with pytest.raises(DeviceUnsupported, match="recognised"):
        driver_for(info, FakeTransport())
    with pytest.raises(DeviceUnsupported, match="recognised"):
        service.fit_for_device([dsp.PEQFilter("PK", 1000, 1.0, 1.0)], info)
    with pytest.raises(DeviceUnsupported, match="recognised"):
        service.plan_fit([dsp.PEQFilter("PK", 1000, 1.0, 1.0)], info)


def test_dawn_pro_2_with_a_space_is_a_different_version_and_not_claimed(repo):
    info = identify(cand(0x35D8, 0x011D, "DAWN PRO 2"))
    assert info.model != "Moondrop Dawn Pro 2"


def test_planned_devices_are_unknown_without_the_catalogue():
    info = identify(cand(0x35D8, 0x98D4, "FreeDSP Mini"))
    assert info.family == "unsupported" and not info.params.get("planned")


def test_catalogue_status_counts_planned_entries(repo):
    assert catalogue.status()["devices"] == 23


# ================================================================== quirk plumbing (pure functions)
def test_quirk_transforms_round_trip():
    info = identify_with({"shelf_q_scale": 1.41, "peak_q_scale": 1.5, "shelf_gain_scale": 0.5, "freq_scale": 0.5})
    for b in (HwBand("PK", 1000, 3.0, 1.0), HwBand("LSC", 100, 6.0, 0.7), HwBand("HSC", 8000, -4.0, 0.9),
              HwBand("LPQ", 5000, 0.0, 0.7)):
        wire = devspec.encode_band(info, b)
        back = devspec.decode_band(info, wire)
        assert (back.type, back.fc, back.gain, back.q) == (b.type, b.fc, b.gain, b.q)
    w = devspec.encode_band(info, HwBand("LSC", 100, 6.0, 1.0))
    assert (w.fc, w.gain, w.q) == (50.0, 3.0, 1.41)
    assert devspec.encode_band(info, HwBand("PK", 100, 6.0, 1.0)) == HwBand("PK", 50.0, 6.0, 1.5)
    lp = devspec.encode_band(info, HwBand("LPQ", 100, 0.0, 1.0))
    assert lp.q == 1.0 and lp.fc == 50.0                       # pass filters only get the frequency scale


def test_no_quirks_means_bands_are_untouched():
    info = identify(cand(0x2972, 0x0104, "FiiO KA15"))
    b = HwBand("LSC", 100, 3.0, 0.7)
    assert devspec.encode_band(info, b) is b and devspec.decode_band(info, b) is b


def identify_with(quirks):
    entry = repo_entry("FiiO KA15")
    entry["quirks"] = quirks
    e = catalogue.build_entry(entry, 2)
    return fiio._info(cand(0x2972, 0x0104, "FiiO KA15"), e.obj)


# ================================================================== quirks in the bytes a driver writes: FiiO
def fiio_driver(repo, vid, pid, product, **sim):
    info = identify(cand(vid, pid, product))
    assert info.supported and info.family == "fiio", info.note
    simulator = SimFiio(active=next(s.id for s in info.slots if s.writable), **sim)
    tr = FakeTransport(simulator)
    sleeps = []
    return fiio.FiioDriver(info, tr, sleep=sleeps.append), info, tr, sleeps, simulator


def band_writes(tr):
    """(index, packet) of every 0x15 SET the driver wrote."""
    return [(w[1][6], w[1]) for w in tr.writes if w[1][0] == 0xAA and w[1][4] == fiio.CMD_BAND]


def test_ka15_shelf_q_is_written_times_1_41_and_peak_q_is_not(repo):
    d, info, tr, sleeps, sim = fiio_driver(repo, 0x2972, 0x0104, "FiiO KA15")
    eq = HwEq((HwBand("LSC", 105, 3.0, 0.71), HwBand("PK", 1000, -2.0, 1.0), HwBand("HSC", 8000, 1.0, 1.0)), -3.0)
    d.write_eq(eq, 7)
    pk = {i: p for i, p in band_writes(tr)}
    assert hexb(pk[0]) == "AA 0A 00 00 15 08 00 00 1E 00 69 00 64 01 00 EE"    # Q 0.71 x 1.41 = 1.00 -> 0x64
    assert hexb(pk[1]) == "AA 0A 00 00 15 08 01 FF EC 03 E8 00 64 00 00 EE"    # PEAK Q stays 1.00 on the KA15
    assert pk[2][12] == 0x8D                                                    # HSC Q 1.0 x 1.41 = 1.41 -> 141


def test_ka15_round_trips_through_the_verifying_writer(repo):
    d, info, tr, sleeps, sim = fiio_driver(repo, 0x2972, 0x0104, "FiiO KA15")
    eq = HwEq((HwBand("LSC", 105, 3.0, 0.71), HwBand("PK", 1000, -2.0, 1.0), HwBand("HSC", 8000, 1.0, 1.0)), -3.0)
    res = service.write_with_backup(d, info, eq, 7)
    assert res["verified"], res["diffs"]
    got = d.read_eq()
    assert [(b.type, b.fc, b.gain) for b in got.bands[:3]] == [("LSC", 105.0, 3.0), ("PK", 1000.0, -2.0), ("HSC", 8000.0, 1.0)]
    assert got.bands[0].q == pytest.approx(0.71, abs=0.01)                       # read back in the user's terms


def test_k13_peak_q_fill_bands_and_pacing(repo):
    d, info, tr, sleeps, sim = fiio_driver(repo, 0x2972, 0x0120, "FiiO K13 R2R")
    assert [s.id for s in info.slots if s.writable] == list(range(160, 170))
    eq = HwEq((HwBand("PK", 1000, -2.5, 0.71), HwBand("LSC", 105, 3.0, 0.7)), 0.0)
    d.write_eq(eq, 160)
    bands = band_writes(tr)
    assert [i for i, _ in bands] == list(range(10))                             # always ten bands
    p = dict(bands)
    assert hexb(p[0]) == "AA 0A 00 00 15 08 00 FF E7 03 E8 00 64 00 00 EE"      # PEAK Q 0.71 x 1.41 = 1.00
    assert p[1][12] == 0x46 and p[1][13] == 1                                   # the shelf's Q is NOT scaled on K13
    assert all(p[i][7:9] == b"\x00\x00" for i in range(2, 10))                  # flat 0 dB fill
    count = [w for w in tr.writes if w[1][4] == fiio.CMD_COUNT and w[1][0] == 0xAA]
    assert count[0][1][6] == 10
    assert sleeps.count(0.3) == 11                                              # 300 ms after each of the ten writes + save
    # pacing sits between the band writes, before the save
    order = [("w" if w[1][4] == fiio.CMD_BAND and w[1][0] == 0xAA else "o") for w in tr.writes]
    assert "".join(order).count("w") == 10


def test_k13_round_trips_and_reads_back_the_users_terms(repo):
    d, info, tr, sleeps, sim = fiio_driver(repo, 0x2972, 0x0120, "FiiO K13 R2R")
    eq = HwEq((HwBand("PK", 1000, -2.5, 0.71), HwBand("PK", 3000, 4.0, 2.0)), -4.0)
    res = service.write_with_backup(d, info, eq, 160)
    assert res["verified"], res["diffs"]
    assert d.read_eq().bands[0].q == pytest.approx(0.71, abs=0.01)


@pytest.mark.parametrize("vid,pid,name", [(0x2972, 0x0151, "JadeAudio JIEZI"), (0x2972, 0x0126, "SnowSky Melody"),
                                          (0x2972, 0x0147, "SnowSky Tiny A"), (0x0A12, 0x4007, "RETRO NANO")])
def test_fill_bands_devices_always_write_ten_bands(repo, vid, pid, name):
    d, info, tr, sleeps, sim = fiio_driver(repo, vid, pid, name)
    d.write_eq(HwEq((HwBand("PK", 1000, -2.5, 1.0),), 0.0), next(s.id for s in info.slots if s.writable))
    assert [i for i, _ in band_writes(tr)] == list(range(10))
    assert not any(s == 0.3 for s in sleeps)                                    # pacing is the K13's only


def test_shelf_q_scale_on_melody_and_jiezi_but_not_peaks(repo):
    for vid, pid, name in ((0x2972, 0x0126, "SnowSky Melody"), (0x2972, 0x0151, "JadeAudio JIEZI")):
        d, info, tr, _s, _sim = fiio_driver(repo, vid, pid, name)
        d.write_eq(HwEq((HwBand("HSC", 4000, 2.0, 0.71), HwBand("PK", 1000, 1.0, 0.71)), 0.0),
                   next(s.id for s in info.slots if s.writable))
        p = dict(band_writes(tr))
        assert (p[0][12], p[1][12]) == (100, 71), name                          # 0.71 x 1.41 -> 100; peak 0.71 -> 71


def test_retro_nano_refuses_what_it_cannot_store(repo):
    d, info, tr, sleeps, sim = fiio_driver(repo, 0x0A12, 0x4007, "RETRO NANO")
    slot = next(s.id for s in info.slots if s.writable)
    assert [s.name for s in info.slots if s.writable] == ["USER1", "USER2", "USER3"]
    for band, msg in ((HwBand("PK", 1000, 1.0, 0.2), "Q"), (HwBand("PK", 1000, 1.0, 8.5), "Q"),
                      (HwBand("AP", 1000, 0.0, 1.0), "AP filter"), (HwBand("BP", 1000, 0.0, 1.0), "BP filter")):
        with pytest.raises(DeviceUnsupported, match=msg):
            d.write_eq(HwEq((band,), 0.0), slot)
    assert tr.writes == []                                                      # refused before anything was sent
    d.write_eq(HwEq((HwBand("PK", 1000, 1.0, 0.25), HwBand("PK", 2000, 1.0, 8.0)), 0.0), slot)


def test_pacing_and_fill_are_off_for_devices_that_do_not_ask_for_them(repo):
    d, info, tr, sleeps, sim = fiio_driver(repo, 0x2972, 0x0104, "FiiO KA15")
    d.write_eq(HwEq((HwBand("PK", 1000, 1.0, 1.0),), 0.0), 7)
    assert [i for i, _ in band_writes(tr)] == [0]                                # one band, no filler
    assert 0.3 not in sleeps


# ================================================================== quirks in the bytes a driver writes: WalkPlay
def wp_driver(vid, pid, product="", **sim):
    info = identify(cand(vid, pid, product))
    assert info.supported and info.family == "walkplay", info.note
    simulator = SimWalkPlay(real_bands=info.profile.max_bands, **sim)
    tr = FakeTransport(simulator)
    sleeps = []
    return walkplay.WalkPlayDriver(info, tr, sleep=sleeps.append), info, tr, sleeps, simulator


def band_payloads(tr):
    return {w[1][4]: w[1] for w in tr.writes if w[1][0] == 0x01 and w[1][1] == walkplay.CMD_BAND}


def test_ember_stores_half_the_shelf_gain(repo):
    d, info, tr, *_ = wp_driver(0x3302, 0x44D9, "AFUL EMBER-01")
    d.write_eq(HwEq((HwBand("LSC", 100, 6.0, 0.7), HwBand("PK", 1000, 6.0, 1.0), HwBand("HSC", 8000, -4.0, 0.7)), -3.0), 101)
    p = band_payloads(tr)
    gain = lambda i: int.from_bytes(p[i][31:33], "little", signed=True) / 256  # noqa: E731
    assert (gain(0), gain(1), gain(2)) == (3.0, 6.0, -2.0)                      # shelves halved, the peak is not
    assert p[0][27:29] == (100).to_bytes(2, "little")                            # frequency untouched
    assert p[0] == walkplay.band_payload(0, HwBand("LSC", 100, 3.0, 0.7))        # coefficients computed for 3 dB


def test_ember_round_trip_shows_the_users_gain(repo):
    d, info, tr, *_ = wp_driver(0x3302, 0x44D9, "AFUL EMBER-01")
    eq = HwEq((HwBand("LSC", 100, 6.0, 0.7), HwBand("PK", 1000, 6.0, 1.0)), -3.0)
    res = service.write_with_backup(d, info, eq, 101)
    assert res["verified"], res["diffs"]
    got = d.read_eq()
    assert (got.bands[0].gain, got.bands[1].gain) == (6.0, 6.0)


def test_black_pearl_shelf_q_scale_and_no_other_quirks(repo):
    d, info, tr, *_ = wp_driver(0x3302, 0x43E8, "TRN Black Pearl")
    assert info.model == "TRN Black Pearl v2" and info.types == ("PK", "LSC", "HSC")
    d.write_eq(HwEq((HwBand("LSC", 100, 3.0, 0.71), HwBand("PK", 1000, 3.0, 0.71)), -3.0), 101)
    p = band_payloads(tr)
    q = lambda i: int.from_bytes(p[i][29:31], "little") / 256  # noqa: E731
    assert q(0) == pytest.approx(1.0, abs=0.01) and q(1) == pytest.approx(0.71, abs=0.01)
    assert p[0] == walkplay.band_payload(0, HwBand("LSC", 100, 3.0, 0.71 * 1.41))
    res = service.write_with_backup(d, info, HwEq((HwBand("HSC", 4000, 2.0, 0.71),), -2.0), 101)
    assert res["verified"], res["diffs"]
    assert d.read_eq().bands[0].q == pytest.approx(0.71, abs=0.01)


def test_micro_and_echo_a_design_their_filters_at_93750_hz(repo):
    for vid, pid, name, scheme in ((0x3302, 0xC20F, "CrinEar Protocol Micro", 11), (0x3302, 0x12C5, "Moondrop Echo-A", 11)):
        d, info, tr, *_ = wp_driver(vid, pid, name)
        assert info.params["scheme"] == scheme and info.profile.max_bands == 8
        band = HwBand("PK", 1000, 4.0, 1.0)
        d.write_eq(HwEq((band, HwBand("LPQ", 8000, 0.0, 0.7)), -4.0), 101)
        p = band_payloads(tr)
        assert p[0] == walkplay.band_payload(0, band, fs=93750.0)
        assert p[0][7:27] == walkplay.biquad_ints("PK", 1000, 4.0, 1.0, 93750.0)
        assert p[0][7:27] != walkplay.biquad_ints("PK", 1000, 4.0, 1.0, 96000.0)  # the default rate would differ
        assert p[1][7:27] == walkplay.biquad_ints("LPQ", 8000, 0.0, 0.7, 93750.0)
        assert all(p[i][7:27] == walkplay.band_payload(i, walkplay.pad_band(i), fs=93750.0)[7:27] for i in range(2, 8))


def test_biquad_matches_the_response_at_its_design_rate():
    """A band designed for fs reproduces the same dB curve as dsp.cascade at that fs (the coefficients mean it)."""
    for fs in (96000.0, 93750.0):
        raw = walkplay.biquad_ints("PK", 1000, 6.0, 1.0, fs)
        b0, b1, b2, na1, na2 = (int.from_bytes(raw[i:i + 4], "little", signed=True) / (1 << 30) for i in range(0, 20, 4))
        w = 2 * math.pi * 1000 / fs
        z = complex(math.cos(w), -math.sin(w))
        h = (b0 + b1 * z + b2 * z * z) / (1 - na1 * z - na2 * z * z)
        assert 20 * math.log10(abs(h)) == pytest.approx(6.0, abs=0.05)


def test_micro_pregain_goes_down_to_minus_30_and_hs_is_offered_via_a_low_shelf(repo):
    d, info, tr, *_ = wp_driver(0x3302, 0xC20F, "CrinEar Protocol Micro")
    assert info.pregain_range == (-30.0, 0.0) and "HSC" in info.types
    d.write_eq(HwEq((HwBand("PK", 1000, 1.0, 1.0),), -25.0), 101)
    with pytest.raises(DeviceUnsupported, match="Pre-gain"):
        d.write_eq(HwEq((HwBand("PK", 1000, 1.0, 1.0),), -31.0), 101)


def test_tp65_preamp_is_never_written_and_a_profile_with_another_preamp_is_refused(repo):
    d, info, tr, *_ = wp_driver(0x3302, 0x4325, "EPZ TP65")
    assert info.pregain_range == (0.0, 0.0) and info.params["preamp_writable"] is False
    with pytest.raises(DeviceUnsupported) as e:
        d.write_eq(HwEq((HwBand("PK", 1000, -2.0, 1.0),), -3.0), 101)
    assert "fixed at 0 dB" in str(e.value) and "use cuts" in str(e.value).lower()
    assert tr.writes == []
    d.write_eq(HwEq((HwBand("PK", 1000, -2.0, 1.0),), 0.0), 101)
    assert not any(w[1][1] == walkplay.CMD_PREGAIN for w in tr.writes)           # no 01 03 packet at all
    assert any(w[1][1] == walkplay.CMD_FLASH for w in tr.writes)                 # the rest of the sequence still ran


def test_tp65_fit_keeps_the_preamp_at_zero_and_warns(repo):
    info = identify(cand(0x3302, 0x4325, "EPZ TP65"))
    hw, warnings = service.fit_for_device([dsp.PEQFilter("PK", 1000, 6.0, 1.0)], info)
    assert hw.pregain == 0.0
    assert any("clip" in w for w in warnings)


def test_preamp_read_only_compares_with_what_the_dac_reports():
    info = identify_walkplay_with({"preamp_read_only": True}, preamp=[-12, 0])
    sim = SimWalkPlay(real_bands=10, pregain=-6)
    tr = FakeTransport(sim)
    d = walkplay.WalkPlayDriver(info, tr, sleep=lambda s: None)
    with pytest.raises(DeviceUnsupported, match="can't be changed \\(it is -6 dB\\)"):
        d.write_eq(HwEq((HwBand("PK", 1000, 1.0, 1.0),), -3.0), 101)
    assert not any(w[1][0] == 0x01 for w in tr.writes)
    d.write_eq(HwEq((HwBand("PK", 1000, 1.0, 1.0),), -6.0), 101)
    assert not any(w[1][1] == walkplay.CMD_PREGAIN and w[1][0] == 0x01 for w in tr.writes)


def identify_walkplay_with(quirks, **extra):
    e = repo_entry("TANCHJIM SPACE II")
    e["quirks"] = quirks
    e.update(extra)
    return _walkplay_info(e)


def _walkplay_info(entry):
    entry = dict(entry)
    built = catalogue.build_entry(entry, 2)
    sch = built.obj
    from squigmatch.hwpeq.model import DeviceInfo, Slot
    from squigmatch.devices import DeviceProfile
    base = DeviceInfo(key="k", vid=built.vid, pid=built.pid, product="", family="walkplay", model=sch.name,
                      profile=DeviceProfile(sch.name, max_bands=10), types=sch.scheme.types,
                      slots=(Slot(101, "Custom", True),), disabled_slot=None, pregain_range=(0.0, 0.0),
                      params={"scheme": sch.scheme.no, "probe_max": None, "pregain_step": 1.0})
    return devspec.apply(base, sch.spec)


# ================================================================== quirks in the bytes a driver writes: KT Micro
def kt_driver(pid, product, vid=0x31B2):
    info = identify(cand(vid, pid, product))
    assert info.supported and info.family == "ktmicro", info.note
    m = info.params["model"]
    sim = SimKt(m)
    tr = FakeTransport(sim)
    sleeps = []
    return ktmicro.KtMicroDriver(info, tr, sleep=sleeps.append), info, tr, sleeps, sim


def reg_writes(tr):
    return {w[1][0]: bytes(w[1][6:10]) for w in tr.writes if w[1][4] == ktmicro.OP_WRITE}


def test_allegro_mini_ad1_and_jm12_write_half_the_frequency(repo):
    for pid, product, vid in ((0x0111, "Kiwi Ears-Allegro Mini", 0x31B2), (0x20E3, "AD1", 0x3302),
                              (0x0111, "KT02H20 HIFI Audio", 0x31B2)):
        d, info, tr, sleeps, sim = kt_driver(pid, product, vid)
        assert info.params["quirks"]["freq_scale"] == 0.5
        d.write_eq(HwEq((HwBand("PK", 1000, -2.5, 0.71), HwBand("PK", 4000, 3.0, 2.0)), 0.0), 3)
        regs = reg_writes(tr)
        assert hexb(regs[0x26]) == "E7 FF F4 01", product                         # -2.5 dB, 500 Hz (1000 / 2)
        assert regs[0x28][2:] == (2000).to_bytes(2, "little")
        assert hexb(regs[0x27]) == "C6 02 00 00"                                  # Q 0.71 unchanged, PEAK
        res = service.write_with_backup(d, info, HwEq((HwBand("PK", 1000, -2.5, 0.71),), 0.0), 3)
        assert res["verified"], res["diffs"]
        assert d.read_eq().bands[0].fc == 1000.0                                   # read back in the user's terms


def test_chu_ii_does_not_scale_the_frequency(repo):
    d, info, tr, sleeps, sim = kt_driver(0x0113, "Chu2 DSP")
    assert "freq_scale" not in info.params["quirks"]
    d.write_eq(HwEq((HwBand("PK", 1000, -2.5, 0.71),), 0.0), 3)
    assert reg_writes(tr)[0x26] == bytes.fromhex("E7FFE803")                      # 1000 Hz as shown


def test_no_preamp_devices_refuse_a_profile_with_a_preamp(repo):
    for pid, product, vid in ((0x0113, "Chu2 DSP", 0x31B2), (0x0111, "Kiwi Ears-Allegro Mini", 0x31B2), (0x20E3, "AD1", 0x3302)):
        d, info, tr, *_ = kt_driver(pid, product, vid)
        assert info.pregain_range == (0.0, 0.0) and info.params["preamp_writable"] is False
        with pytest.raises(DeviceUnsupported, match="has no pre-gain"):
            d.write_eq(HwEq((HwBand("PK", 1000, 1.0, 1.0),), -3.0), 3)
        assert tr.writes == []
        assert not any(w[1][0] == ktmicro.REG_PREGAIN for w in tr.writes)


def test_per_type_limits_are_enforced_by_the_driver(repo):
    d, info, tr, *_ = kt_driver(0x0113, "Chu2 DSP")
    p = info.profile
    assert (p.shelf_gain_min, p.shelf_gain_max, p.shelf_q_min, p.shelf_q_max) == (-6.0, 6.0, 0.7, 1.0)
    d.write_eq(HwEq((HwBand("PK", 1000, 12.0, 10.0), HwBand("LSC", 100, 6.0, 0.7), HwBand("HSC", 8000, -6.0, 1.0)), 0.0), 3)
    for band, msg in ((HwBand("LSC", 100, 7.0, 0.7), "gain"), (HwBand("HSC", 8000, 1.0, 1.5), "Q"),
                      (HwBand("LSC", 100, 1.0, 0.5), "Q"), (HwBand("PK", 1000, 13.0, 1.0), "gain"),
                      (HwBand("PK", 9, 1.0, 1.0), "frequency")):
        with pytest.raises(DeviceUnsupported, match=msg):
            d.write_eq(HwEq((band,), 0.0), 3)


def test_allegro_mini_is_peaks_only_from_40_hz(repo):
    d, info, tr, *_ = kt_driver(0x0111, "Kiwi Ears-Allegro Mini")
    assert info.types == ("PK",) and info.profile.fc_min == 40.0 and info.profile.shelves is False
    with pytest.raises(DeviceUnsupported, match="LSC filter"):
        d.write_eq(HwEq((HwBand("LSC", 100, 1.0, 0.7),), 0.0), 3)
    with pytest.raises(DeviceUnsupported, match="frequency"):
        d.write_eq(HwEq((HwBand("PK", 39, 1.0, 1.0),), 0.0), 3)
    d.write_eq(HwEq((HwBand("PK", 40, 1.0, 1.0),), 0.0), 3)


def test_write_pacing_applies_to_kt_micro_and_walkplay_too():
    entry = repo_entry("Kiwi Ears AD1")
    entry["quirks"]["write_pacing_ms"] = 250
    built = catalogue.build_entry(entry, 2)
    info = ktmicro._info(cand(0x3302, 0x20E3, "AD1"), built.obj)
    sleeps = []
    d = ktmicro.KtMicroDriver(info, FakeTransport(SimKt(built.obj)), sleep=sleeps.append)
    d.write_eq(HwEq((HwBand("PK", 1000, 1.0, 1.0),), 0.0), 3)
    assert sleeps.count(0.25) == 10                                      # one pause per register write (5 bands x 2)


# ================================================================== fits respect each device's own limits
def test_retro_nano_fit_keeps_q_inside_0_25_to_8(repo):
    info = identify(cand(0x0A12, 0x4007, "RETRO NANO"))
    hw, warnings = service.fit_for_device([dsp.PEQFilter("PK", 1000, 3.0, 0.1), dsp.PEQFilter("PK", 3000, 3.0, 9.0)], info)
    assert [b.q for b in hw.bands] == [0.25, 8.0]
    assert any("Q 0.1 is outside" in w for w in warnings)
    assert hw.pregain == int(hw.pregain)                                        # whole dB


def test_chu_ii_shelf_is_clamped_to_its_own_range_but_peaks_keep_theirs(repo):
    info = identify(cand(0x31B2, 0x0113, "Chu2 DSP"))
    hw, warnings = service.fit_for_device([dsp.PEQFilter("LSC", 100, 9.0, 0.4), dsp.PEQFilter("PK", 1000, 9.0, 3.0),
                                           dsp.PEQFilter("HSC", 8000, -9.0, 2.0)], info)
    lsc, pk, hsc = hw.bands
    assert (lsc.gain, lsc.q) == (6.0, 0.7) and (pk.gain, pk.q) == (9.0, 3.0) and (hsc.gain, hsc.q) == (-6.0, 1.0)
    assert len([w for w in warnings if w.startswith("Band")]) == 4


def test_allegro_mini_refuses_a_shelf_instead_of_relabelling_it(repo):
    info = identify(cand(0x31B2, 0x0111, "Kiwi Ears-Allegro Mini"))
    with pytest.raises(DeviceUnsupported, match="low shelf"):
        service.fit_for_device([dsp.PEQFilter("LSC", 100, 3.0, 0.7)], info)
    hw, _w = service.fit_for_device([dsp.PEQFilter("PK", 20, 3.0, 1.0)], info)
    assert hw.bands[0].fc == 40.0


def test_a_refit_for_chu_ii_stays_inside_every_limit(repo):
    info = identify(cand(0x31B2, 0x0113, "Chu2 DSP"))
    target = [dsp.PEQFilter("LSC", 90, 8.0, 0.7), dsp.PEQFilter("PK", 300, -4.0, 1.5), dsp.PEQFilter("PK", 2500, 5.0, 2.0),
              dsp.PEQFilter("HSC", 7000, -8.0, 0.8), dsp.PEQFilter("PK", 12000, 3.0, 4.0), dsp.PEQFilter("PK", 600, 2.0, 1.0)]
    plan = service.plan_fit(target, info)
    assert len(plan.device.bands) <= 5
    for b in plan.device.bands:
        glo, ghi, qlo, qhi = info.profile.limits(b.type)
        assert glo - 1e-9 <= b.gain <= ghi + 1e-9 and qlo - 1e-9 <= b.q <= qhi + 1e-9, b
        assert 10.0 <= b.fc <= 20000.0
    assert plan.device.pregain == 0.0 or plan.device.pregain >= info.pregain_range[0]


def test_profile_limits_and_quantize_per_type():
    from squigmatch.devices import DeviceProfile
    p = DeviceProfile("X", max_bands=5, gain_min=-12, gain_max=12, q_min=0.1, q_max=10, shelf_gain_min=-6,
                      shelf_gain_max=6, shelf_q_min=0.7, shelf_q_max=1.0)
    assert p.limits("PK") == (-12.0, 12.0, 0.1, 10.0) and p.limits("HSC") == (-6.0, 6.0, 0.7, 1.0)
    out = p.quantize([dsp.PEQFilter("LSC", 100, 9, 5), dsp.PEQFilter("PK", 100, 9, 5)])
    assert (out[0].gain, out[0].q, out[1].gain, out[1].q) == (6.0, 1.0, 9.0, 5.0)
    assert any("shelf" in m or "gain" in m for m in p.problems([dsp.PEQFilter("LSC", 100, 9, 0.7)]))
    assert p.problems([dsp.PEQFilter("LSC", 100, 5, 0.8), dsp.PEQFilter("PK", 100, 9, 5)]) == []


def test_default_profile_has_no_shelf_overrides():
    from squigmatch.devices import DeviceProfile
    p = DeviceProfile("X", max_bands=5)
    assert p.limits("LSC") == p.limits("PK")


def test_optimizer_config_carries_the_shelf_limits():
    from squigmatch import optimizer
    from squigmatch.devices import DeviceProfile
    p = DeviceProfile("X", max_bands=5, shelf_gain_min=-6, shelf_gain_max=6, shelf_q_min=0.7, shelf_q_max=1.0)
    cfg = p.apply(optimizer.OptimizerConfig())
    assert cfg.shelf_gain_limit == (-6.0, 6.0) and cfg.shelf_q_limit == (0.7, 1.0)
    assert optimizer._bounds_for(1, cfg)[1] == (-6.0, 6.0)
    assert optimizer.shelf_q_range(cfg) == (0.7, 1.0)
    plain = DeviceProfile("Y", max_bands=5).apply(optimizer.OptimizerConfig())
    assert plain.shelf_gain_limit is None and plain.shelf_q_limit is None


# ================================================================== signing
def test_sign_tool_signs_either_schema_and_prints_no_key(tmp_path, capsys, monkeypatch):
    import importlib.util
    spec = importlib.util.spec_from_file_location("sign_catalogue", REPO_V2.parents[1] / "packaging" / "sign_catalogue.py")
    tool = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(tool)
    monkeypatch.setattr(tool, "UPDATE_PUBLIC_KEY", PUB_B64)
    key = base64.b64encode(SEED).decode()
    monkeypatch.setenv("UPDATE_SIGNING_KEY", key)
    v2 = tmp_path / "catalogue-v2.json"
    v2.write_bytes(REPO_V2.read_bytes())
    v1 = tmp_path / "catalogue.json"
    v1.write_bytes(doc1([V1_NEW]))
    for path in (v2, v1):
        assert tool.main([str(path)]) == 0
        sig = path.with_name(path.name + ".sig").read_text().strip()
        assert ed25519.verify(ed25519.public_key(SEED), path.read_bytes(), base64.b64decode(sig))
    out = capsys.readouterr()
    assert key not in out.out + out.err and "schema 2" in out.out
    bad = tmp_path / "bad-v2.json"
    entries = [repo_entry("FiiO KA15")]
    entries[0]["quirks"]["nonsense"] = True
    bad.write_bytes(doc2(entries))
    assert tool.main([str(bad)]) == 1
    assert not bad.with_name("bad-v2.json.sig").exists()


def test_ttgk_te_c_on_the_black_pearl_id_keeps_its_own_verified_definition(repo):
    """3302:43E8 is used by both the TTGK TE-C (probed and written on the developer's unit) and the TRN Black Pearl.
    The v2 Black Pearl entry is matched by name only, so a TE-C keeps the built-in TE-C definition (no shelf Q
    scaling, its own pre-gain range)."""
    info = identify(cand(0x3302, 0x43E8, "TTGK TE-C"))
    assert info.supported and info.family == "walkplay" and info.model == "TRN Black Pearl v1 (TTGK TE-C)"
    pearl = identify(cand(0x3302, 0x43E8, "TRN Black Pearl"))
    assert pearl.model == "TRN Black Pearl v2"


# ================================================================== review fixes for 9.1.0-beta.6 (C1-C7)
def test_c1_a_jcally_name_on_another_kt_id_is_not_the_jm12(repo):
    # before: the JM12 entry's "JCALLY" token claimed every 31B2 id whose name said JCally
    other = identify(cand(0x31B2, 0x0999, "JCally JM6"))
    assert other is None or other.model != "JCally JM12"
    assert identify(cand(0x31B2, 0x0111, "JCally something")).model == "JCally JM12"   # its own id still works


def test_c2_a_wide_device_shelf_q_is_narrowed_to_the_well_behaved_range():
    from squigmatch import optimizer
    from squigmatch.devices import DeviceProfile
    wide = DeviceProfile("X", max_bands=5, shelf_q_min=0.1, shelf_q_max=7.07).apply(optimizer.OptimizerConfig())
    lo, hi = optimizer.shelf_q_range(wide)
    assert (lo, hi) == (max(optimizer.SHELF_Q[0], wide.min_q, 0.1), min(optimizer.SHELF_Q[1], 7.07))
    outside = DeviceProfile("Y", max_bands=5, shelf_q_min=2.0, shelf_q_max=3.0).apply(optimizer.OptimizerConfig())
    assert optimizer.shelf_q_range(outside) == (2.0, 2.0)          # never past the device's own limit


def test_c3_fit_leaves_room_for_the_pregain_a_high_shelf_adds(repo):
    info = identify(cand(0x3302, 0x12C5, "Moondrop Echo-A"))          # pre-gain -12..0, HS made from LS + pre-gain
    assert devspec.hs_via_ls(info)
    hw, warnings = service.fit_for_device([dsp.PEQFilter("HSC", 8000, 4.0, 0.7)], info)
    dev = devspec.to_device_eq(info, hw)
    assert dev.pregain == hw.pregain + 4.0 and dev.pregain <= 0.0
    devspec.check_limits(info, hw)                                     # before: fit OK, then the write was refused
    big_cut = HwEq((HwBand("HSC", 8000, -8.0, 0.7),), -6.0)            # puts the register at -14 dB
    with pytest.raises(DeviceUnsupported, match="cut smaller"):
        devspec.check_limits(info, big_cut)


def test_c4_kt_and_walkplay_entries_must_say_whole_db_and_ktmicro_must_have_the_register(cat_dir):
    wp = dict(repo_entry("TANCHJIM SPACE II"), preamp_step=0.1)
    kt_step = dict(repo_entry("JCally JM12"), name="KT A", pid=0x0500, preamp=[-10, 0], pregain_reg=True,
                   quirks={}, preamp_step=0.5)
    kt_noreg = dict(repo_entry("JCally JM12"), name="KT B", pid=0x0501, preamp=[-10, 0], quirks={}, preamp_step=1.0)
    install(cat_dir, doc2([wp, kt_step, kt_noreg]), True)
    st = catalogue.status()
    assert st["devices"] == 0 and len(st["skipped"]) == 3, st["skipped"]
    assert any("whole dB" in s for s in st["skipped"]) and any("pregain_reg" in s for s in st["skipped"])


def test_c5_walkplay_pregain_is_rounded_down_not_to_nearest():
    assert walkplay.pregain_payload(-2.5)[4] == (-3) & 0xFF
    assert walkplay.pregain_payload(-2.4)[4] == (-3) & 0xFF
    assert walkplay.pregain_payload(-3.0)[4] == (-3) & 0xFF


@pytest.mark.parametrize("change,reason", [
    (dict(filters=["PK", "HSC"]), "LSC and HSC"),
    (dict(quirks={"fs_hz": 93750, "hs_via_ls_preamp": True, "shelf_gain_scale": 0.5}), "shelf_gain_scale"),
    (dict(gain=[-10, 6]), "symmetric"),
])
def test_c6_bad_hs_via_ls_entries_are_skipped(cat_dir, change, reason):
    e = dict(repo_entry("Moondrop Echo-A"), **change)
    install(cat_dir, doc2([e]), True)
    st = catalogue.status()
    assert st["devices"] == 0 and reason in st["skipped"][0], st["skipped"]


def test_c7_a_high_shelf_rounded_to_whole_db_is_reported(repo):
    info = identify(cand(0x3302, 0x12C5, "Moondrop Echo-A"))
    _hw, warnings = service.fit_for_device([dsp.PEQFilter("HSC", 8000, 0.4, 0.7)], info)
    assert any("no shelf at all" in w for w in warnings), warnings
    _hw, warnings = service.fit_for_device([dsp.PEQFilter("HSC", 8000, 3.0, 0.7)], info)
    assert not any("whole dB" in w for w in warnings), warnings
