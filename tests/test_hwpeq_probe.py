"""Dump for support: report descriptor parser, read-only probes, suggestion and dump text (hwpeq/probe.py)."""
import json
import os

import pytest

from squigmatch import squig
from squigmatch.hwpeq import catalogue, fiio, ktmicro, probe, walkplay
from squigmatch.hwpeq.transport import FakeTransport
from tests.hwpeq_sim import SimFiio


def hx(s):
    return bytes.fromhex(s.replace(" ", ""))


TEC_DESC = hx("05 0c 09 01 a1 01 85 03 09 e9 09 ea 09 cd 09 cf 15 00 25 01 75 01 95 04 81 02 75 04 95 01 81 03 85 4b "
              "06 01 ff 09 01 15 00 25 03 75 08 95 3f 81 03 85 54 09 03 15 00 25 03 75 08 95 3f 81 03 85 4b 09 02 "
              "15 00 25 03 75 08 95 3f 91 02 85 54 09 04 15 00 25 03 75 08 95 3f 91 02 c0")
BAND0_REPLY = hx("80 09 00 00 00 00 00 00 00 00 40 98 54 2c 80 a7 bc d3 3f 68 ab d3 7f 59 43 2c c0 1f 00 c0 "
                 "00 00 00 02 00 6c").ljust(63, b"\0")
PREGAIN_REPLY = hx("80 03 02 c8 07 00").ljust(63, b"\0")
FREQS = (31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
TEC = {"vid": 0x3302, "pid": 0x43E8, "product": "TTGK TE-C", "manufacturer": "TTGK", "serial": "ABC123"}


@pytest.fixture(autouse=True)
def config_dir(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    catalogue.reset()
    return tmp_path


def band_reply(idx, fc, q, gain, code):
    d = bytearray(63)
    d[0], d[1], d[4] = 0x80, 0x09, idx
    d[27:29] = fc.to_bytes(2, "little")
    d[29:31] = round(q * 256).to_bytes(2, "little")
    d[31:33] = round(gain * 256).to_bytes(2, "little", signed=True)
    d[33], d[35] = code, 0x6C
    return bytes(d)


class TecSim:
    """Answers like the TE-C: bands 0..9 are a real EQ (LSC at 1, HSC at 9), 10..19 a second flat set."""

    def __call__(self, rid, payload):
        if rid != 0x4B or payload[0] != 0x80:
            raise AssertionError(f"not a read: {rid:02X} {payload.hex()}")
        if payload[1] == 0x03:
            return [(0x4B, PREGAIN_REPLY)]
        idx = payload[4]
        if idx == 0:
            return [(0x4B, BAND0_REPLY)]
        if idx < 10:
            code = 1 if idx == 1 else 3 if idx == 9 else 2
            return [(0x4B, band_reply(idx, FREQS[idx], 0.75, (idx % 4) - 1.5, code))]
        return [(0x4B, band_reply(idx, FREQS[idx - 10], 1.0, 0.0, 2))]


# ------------------------------------------------------------------ descriptor
def test_descriptor_golden_te_c():
    assert probe.parse_report_descriptor(TEC_DESC) == [
        {"id": 3, "kind": "input", "usage_page": 0x0C, "bytes": 1},
        {"id": 0x4B, "kind": "input", "usage_page": 0xFF01, "bytes": 63},
        {"id": 0x54, "kind": "input", "usage_page": 0xFF01, "bytes": 63},
        {"id": 0x4B, "kind": "output", "usage_page": 0xFF01, "bytes": 63},
        {"id": 0x54, "kind": "output", "usage_page": 0xFF01, "bytes": 63},
    ]


def test_descriptor_garbage_and_truncated():
    assert probe.parse_report_descriptor(b"") == []
    assert probe.parse_report_descriptor(None) == []
    for n in range(len(TEC_DESC)):                        # every truncation parses without raising
        assert isinstance(probe.parse_report_descriptor(TEC_DESC[:n]), list)
    assert probe.parse_report_descriptor(TEC_DESC[:40])[0]["id"] == 3
    assert probe.parse_report_descriptor(b"\xfe\x05\x00abcde\x05\x0c") == []
    for _ in range(50):
        assert isinstance(probe.parse_report_descriptor(os.urandom(300)), list)
    assert isinstance(probe.parse_report_descriptor(b"\x81" * 10000), list)


def test_descriptor_push_pop():
    (r,) = probe.parse_report_descriptor(hx("06 00 ff 85 07 75 08 95 10 a4 75 01 95 01 b4 91 02"))
    assert (r["id"], r["kind"], r["usage_page"], r["bytes"]) == (7, "output", 0xFF00, 16)


# ------------------------------------------------------------------ probes
def test_walkplay_dump_te_c():
    tr = FakeTransport(TecSim())
    out = probe.dump(TEC, TEC_DESC, tr)
    s = out["suggestion"]
    assert s["family"] == "walkplay" and (s["vid"], s["pid"], s["scheme"]) == (13058, 17384, 16)
    assert s["verified"] is False and s["bands"] == 10 and s["filters"] == ["PK", "LSC", "HSC"]
    catalogue.build_entry(s, schema=catalogue.SCHEMA_V2)
    (fam,) = out["families"]
    assert fam["band_count"] == 10 and fam["types"] == ["PK", "LSC", "HSC"] and fam["pregain"] == 7.78
    assert fam["bands"][1]["type"] == "LSC" and fam["bands"][9]["type"] == "HSC" and fam["slot_byte"] == 0x6C
    assert len(fam["bands"]) == 20
    text = out["text"]
    for needle in ("0x4B", "FF01", "80 09 00 00 00 00", "7.78", "3302:43E8", "ABC123", "device dump",
                   "To add it: put this entry in devices/catalogue-v2.json (or attach this dump to an issue)",
                   '"scheme": 16'):
        assert needle in text, needle
    assert all(rid == 0x4B and p[0] == 0x80 for rid, p in tr.writes)


def test_walkplay_unknown_pid_picks_scheme_and_second_set_by_frequency():
    cand = {"vid": 0x3302, "pid": 0x4999, "product": "Mystery DAC"}
    out = probe.dump(cand, None, FakeTransport(TecSim()))     # no descriptor: gated by vendor id
    assert out["suggestion"]["scheme"] == 16 and out["suggestion"]["name"] == "Mystery DAC"
    assert out["families"][0]["count_basis"].startswith("a flat second set")
    assert "USB vendor id" in out["text"]


def test_walkplay_duplicate_of_band_zero_ends_the_count():
    def sim(rid, p):
        if p[1] == 0x03:
            return [(0x4B, PREGAIN_REPLY)]
        idx = p[4]
        return [(0x4B, band_reply(idx, FREQS[idx], 0.75, 0.0, 2) if idx < 5 else band_reply(idx, 31, 0.75, 0.0, 2))]
    out = probe.dump({"vid": 0x3302, "pid": 0x4998, "product": "x"}, None, FakeTransport(sim))
    assert out["families"][0]["band_count"] == 5
    assert out["suggestion"] is None   # no scheme SquigMatch can write has five bands


def test_whitelist_walkplay():
    tr = FakeTransport(TecSim())
    probe.dump(TEC, TEC_DESC, tr)
    assert tr.writes and all(probe.is_read("walkplay", r, p) for r, p in tr.writes)
    for bad in (walkplay.TEMP_WRITE_PAYLOAD, walkplay.FLASH_PAYLOAD, walkplay.pregain_payload(1),
                bytes([0x80, 0x05, 0, 0, 0, 0]), bytes([0x80, 0x17, 0, 0, 0, 0]), bytes([0x80, 0x09, 0, 0, 20, 0]),
                walkplay.enable_payload(True), bytes([0x80, 0x03, 0x00, 0x01])):
        assert not probe.is_read("walkplay", 0x4B, bad)
    assert not probe.is_read("walkplay", 0x07, walkplay.band_read_payload(0))
    assert not probe.is_read("nonsense", 0x4B, walkplay.band_read_payload(0))


def test_prober_refuses_non_reads():
    p = probe.Prober(FakeTransport())
    p.family = "walkplay"
    with pytest.raises(probe.ProbeRefused):
        p.ask(0x4B, walkplay.FLASH_PAYLOAD, "x", lambda d: True)
    p.family = "fiio"
    with pytest.raises(probe.ProbeRefused):
        p.ask(7, fiio.set_packet(0x15, b"\0" * 8), "x", lambda d: True)
    p.family = "ktmicro"
    with pytest.raises(probe.ProbeRefused):
        p.ask(0x4B, ktmicro.packet(0x26, ktmicro.OP_WRITE, b"\1\2\3\4"), "x", lambda d: True)
    with pytest.raises(probe.ProbeRefused):
        p.ask(0x4B, ktmicro.commit_packet(), "x", lambda d: True)
    assert p.tr.writes == []


def test_fiio_probe_reads_only():
    sim = SimFiio(active=7)
    tr = FakeTransport(sim)
    desc = hx("06 00 ff 85 07 09 01 15 00 25 ff 75 08 95 3f 81 02 09 02 91 02 c0")
    out = probe.dump({"vid": 0x2972, "pid": 0x0104, "product": "FiiO KA15"}, desc, tr)
    (fam,) = out["families"]
    assert fam["family"] == "fiio" and fam["answered"] and fam["report"] == 7 and fam["band_count"] == 1
    assert out["suggestion"]["family"] == "fiio" and out["suggestion"]["bands"] == 1
    assert catalogue.build_entry(out["suggestion"], schema=catalogue.SCHEMA_V2)
    assert tr.writes and all(probe.is_read("fiio", r, p) for r, p in tr.writes)
    assert all(not is_set for _cmd, is_set, _d in sim.log)
    assert {cmd for cmd, _s, _d in sim.log} <= {0x15, 0x16, 0x17, 0x18}
    for bad in (fiio.set_packet(0x15, b"\0" * 8), fiio.get_packet(0x1B), fiio.get_packet(0x19, b"\x07"),
                fiio.get_packet(0x15)):
        assert not probe.is_read("fiio", 7, bad)


def test_ktmicro_probe_reads_only():
    regs = {0x24: bytes([3, 0, 0, 0]), 0x26: ktmicro.encode_gain_freq(2.0, 100), 0x27: ktmicro.encode_q_type(1.0, "PK"),
            0x28: ktmicro.encode_gain_freq(0.0, 1000), 0x29: ktmicro.encode_q_type(0.7, "LSC")}

    def sim(rid, p):
        assert p[4] == 0x52
        return [(0x4B, bytes([p[0], 0, 0, 0, 0x52, 0]) + regs[p[0]])] if p[0] in regs else []
    tr = FakeTransport(sim)
    out = probe.dump({"vid": 0x31B2, "pid": 0x0111, "product": "KT thing"}, None, tr)
    (fam,) = out["families"]
    assert fam["answered"] and fam["slot"] == 3 and len(fam["bands"]) == 2
    assert out["suggestion"]["family"] == "ktmicro"
    assert catalogue.build_entry(out["suggestion"], schema=catalogue.SCHEMA_V2)
    assert tr.writes and all(probe.is_read("ktmicro", r, p) for r, p in tr.writes)
    for bad in (ktmicro.packet(0x24, ktmicro.OP_WRITE, b"\3"), ktmicro.commit_packet(),
                ktmicro.packet(0x70, ktmicro.OP_READ), ktmicro.packet(0x26, ktmicro.OP_READ, b"\1")):
        assert not probe.is_read("ktmicro", 0x4B, bad)


def test_gating():
    reports = probe.parse_report_descriptor(TEC_DESC)
    assert probe.plan(0x3302, reports) == [("walkplay", [0x4B])]
    assert probe.plan(0x31B2, reports) == [("ktmicro", [0x4B])]
    assert probe.plan(0x1234, reports) == [("walkplay", [0x4B]), ("ktmicro", [0x4B])]
    assert probe.plan(0x2972, reports) == []                    # a FiiO vid without a FiiO report id
    assert probe.plan(0x3302, []) == []
    assert probe.plan(0x1234, None) == []
    assert probe.plan(0x2972, None) == [("fiio", [7, 1, 2])]
    assert probe.plan(0x31B2, None) == [("ktmicro", [0x4B])]


def test_silent_device():
    tr = FakeTransport()
    out = probe.dump(TEC, TEC_DESC, tr)
    assert out["suggestion"] is None
    assert "nothing answered" in out["text"] and "none" in out["text"]
    assert len(tr.writes) == 3                                  # two band reads (two timeouts), one pre-gain read
    out = probe.dump({"vid": 0x3302, "pid": 0x43E8}, None, None)
    assert out["suggestion"] is None and "nothing was probed" in out["text"]


def test_unknown_device_sends_nothing():
    tr = FakeTransport()
    out = probe.dump({"vid": 0x1234, "pid": 0x5678, "product": "Mouse"}, None, tr)
    assert tr.writes == [] and out["suggestion"] is None and out["families"] == []


def test_one_family_failing_is_recorded():
    class Boom(FakeTransport):
        def read(self, timeout_ms):
            raise OSError("unplugged")
    out = probe.dump(TEC, TEC_DESC, Boom())
    assert out["families"][0]["error"].startswith("OSError") and out["suggestion"] is None
    assert "unplugged" in out["text"]


def test_time_cap():
    t = [0.0]

    def clock():
        t[0] += 4.0
        return t[0]
    out = probe.dump(TEC, TEC_DESC, FakeTransport(TecSim()), budget_s=15.0, clock=clock)
    assert "time limit" in out["text"]
    assert len(out["families"][0]["exchanges"]) < 21


def test_suggestions_pass_build_entry_for_every_scheme_shape():
    for sch in walkplay.SCHEMES.values():
        res = {"candidate": {"vid": 0x1234, "pid": 0x9999, "product": "X" * 100},
               "families": [{"family": "walkplay", "answered": True, "band_count": sch.bands, "types": list(sch.types)}]}
        s = probe.suggest(res)
        assert s and catalogue.build_entry(s, schema=catalogue.SCHEMA_V2) and len(s["name"]) <= 60
        assert walkplay.SCHEMES[s["scheme"]].bands == sch.bands
    assert probe.suggest({"candidate": {"vid": 1, "pid": 2}, "families": [{"family": "walkplay", "answered": True,
                                                                          "band_count": 33, "types": ["PK"]}]}) is None


def test_text_is_json_serialisable_and_has_no_path():
    out = probe.dump({**TEC, "path": r"\\?\hid#secret"}, TEC_DESC, FakeTransport(TecSim()))
    assert "secret" not in out["text"]
    json.dumps({"text": out["text"], "suggestion": out["suggestion"]})
