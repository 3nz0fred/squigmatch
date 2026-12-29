"""Tests for Moondrop FreeDSP v2 / Param-Only v3 driver, Qudelix 0x0A12 collision fix, and catalogue v4."""
from __future__ import annotations

import struct
from dataclasses import replace
from pathlib import Path

import pytest

from squigmatch.hwpeq import catalogue, discovery, driver, fiio, moondrop, registry
from squigmatch.hwpeq.model import HwBand, HwEq
from squigmatch.hwpeq.transport import FakeTransport


def _cand(vid: int, pid: int, product: str) -> discovery.UsbCandidate:
    return discovery.UsbCandidate(
        vid=vid, pid=pid, product=product, manufacturer="", serial="TEST",
        path="fake://dev", interface=3, usage_page=0xFF00, usage=1,
    )


def test_the_device_list_parses_all_entries_with_zero_skipped():
    raw = (Path(__file__).resolve().parents[1] / "devices" / "catalogue-v2.json").read_bytes()
    version, entries, skipped = catalogue.parse(raw, app_version="9.2.0", check_app=True, schema=2)
    assert version == 5
    assert skipped == [], skipped
    assert len(entries) >= 44


def test_qudelix_5k_on_0a12_4007_not_hijacked_by_fiio():
    c = _cand(0x0A12, 0x4007, "Qudelix-5K USB DAC 96KHz")
    info = registry.identify(c)
    assert info.family == "qudelix" and info.supported
    assert "Qudelix" in info.model
    # Retro Nano on the same VID:PID still matches FiiO when product name says RETRO NANO
    rn = registry.identify(_cand(0x0A12, 0x4007, "SNOWSKY RETRO NANO"))
    assert rn.family == "fiio"
    assert "Retro Nano" in rn.model


def test_moondrop_marigold_routes_to_moondrop_not_walkplay():
    info = registry.identify(_cand(0x35D8, 0x011C, "MOONDROP Marigold"))
    assert info.family == "moondrop"
    assert info.supported is True
    assert info.profile.max_bands == 8
    assert "LSC" not in info.types and "HSC" not in info.types


@pytest.mark.parametrize("pid, name", [(0x0099, "FIIO K17"), (0x0098, "FIIO K15")])
def test_fiio_k17_and_k15_are_recognised_but_not_written_to(pid, name):
    info = registry.identify(_cand(0x2972, pid, name))
    assert not info.supported and "another protocol" in info.note


def test_moondrop_v2_read_and_write_roundtrip(monkeypatch):
    monkeypatch.setattr(moondrop, "WAIT_PEQ_WRITE_S", 0.0)
    monkeypatch.setattr(moondrop, "WAIT_OP_S", 0.0)
    monkeypatch.setattr(moondrop, "WAIT_WRITE_EQ_S", 0.0)
    monkeypatch.setattr(moondrop, "WAIT_FLASH_S", 0.0)

    info = registry.identify(_cand(0x35D8, 0x011D, "DAWN PRO2"))
    assert info.family == "moondrop"
    # Respond to 8 band reads (band 0 = PK 1000 Hz +3.5 dB Q=1.50, bands 1..7 disabled) + preamp -3.5 dB
    band_replies = []
    for i in range(8):
        hdr = bytes([moondrop.OP_READ, moondrop.CMD_EQ_UPDATE, 31]) + (b"\x00" * 24)
        if i == 0:
            body = struct.pack("<HhhB", 1000, 384, 896, 2)
        else:
            body = struct.pack("<HhhB", 1000, 256, 0, 0)
        band_replies.append((moondrop.REPORT_ID, hdr + body))
    pregain_reply = (moondrop.REPORT_ID, bytes([moondrop.OP_READ, moondrop.CMD_PRE_GAIN, 2]) + struct.pack("<h", -896))

    def moondrop_responder(rid, pkt):
        if len(pkt) >= 2 and pkt[0] == moondrop.OP_READ:
            if pkt[1] == moondrop.CMD_EQ_UPDATE and band_replies:
                return [band_replies.pop(0)]
            if pkt[1] == moondrop.CMD_PRE_GAIN:
                return [pregain_reply]
        return []

    t = FakeTransport(moondrop_responder)
    drv = driver.driver_for(info, t)

    eq = drv.read_eq()
    assert len(eq.bands) == 1
    assert eq.bands[0].type == "PK"
    assert eq.bands[0].fc == 1000.0
    assert eq.bands[0].gain == 3.5
    assert eq.bands[0].q == 1.5
    assert eq.pregain == -3.5

    t.writes.clear()
    drv.write_eq(HwEq((HwBand("PK", 1000.0, 3.5, 1.4, True),), -3.5), 7)
    cmds = [entry[1][1] for entry in t.writes]
    assert cmds.count(moondrop.CMD_EQ_UPDATE) == 8
    assert moondrop.CMD_EQ_COEFF in cmds
    assert moondrop.CMD_PRE_GAIN in cmds
    assert moondrop.CMD_EQ_SAVE_FLASH in cmds
    # Verify band 0 write payload length = 3 header + 33 payload = 36 bytes
    band0_pkt = next(entry[1] for entry in t.writes if entry[1][1] == moondrop.CMD_EQ_UPDATE)
    assert len(band0_pkt) == 36
    assert band0_pkt[2] == 33


def test_moondrop_v3_echo_bp_32_bands_write(monkeypatch):
    monkeypatch.setattr(moondrop, "WAIT_PEQ_WRITE_S", 0.0)
    monkeypatch.setattr(moondrop, "WAIT_OP_S", 0.0)
    monkeypatch.setattr(moondrop, "WAIT_WRITE_EQ_S", 0.0)
    monkeypatch.setattr(moondrop, "WAIT_FLASH_S", 0.0)

    info = registry.identify(_cand(0x35D8, 0x0F05, "MOONDROP Echo-BP"))
    assert info.family == "moondrop"
    assert info.profile.max_bands == 32
    t = FakeTransport()
    drv = driver.driver_for(info, t)
    drv.write_eq(HwEq((HwBand("LSC", 80.0, 4.0, 0.71, True),), -4.0), 0)
    cmds = [entry[1][1] for entry in t.writes]
    assert cmds.count(moondrop.CMD_EQ_UPDATE) == 32
    assert moondrop.CMD_ECHO_COMMIT in cmds
    band0_pkt = next(entry[1] for entry in t.writes if entry[1][1] == moondrop.CMD_EQ_UPDATE)
    assert band0_pkt[2] == 31  # 11 + payload_offset(20)


def test_qudelix_5k_and_t71_read_write_roundtrip():
    from squigmatch.hwpeq import bluetooth, qudelix

    # 1. Qudelix-5K USB HID roundtrip (20 bands, group=2, Custom 1 = slot 22)
    info = registry.identify(_cand(0x0A12, 0x4007, "Qudelix-5K"))
    assert info.family == "qudelix" and info.supported and info.slots == qudelix.LIVE_SLOTS
    info = replace(info, slots=qudelix.SLOTS)   # the app offers no writing yet; the wire format is tested all the same
    eq = HwEq((HwBand("LSC", 80.0, 4.5, 0.71, True), HwBand("PK", 1000.0, -3.0, 1.41, True),
               HwBand("HSC", 8000.0, 2.0, 0.7, True)), -4.5)
    packed = qudelix.pack_preset_v3(eq, group=qudelix.GROUP_ALL)
    assert len(packed) == 128
    decoded = qudelix.unpack_preset_v3(packed, group=qudelix.GROUP_ALL)
    assert decoded.pregain == -4.5
    assert len(decoded.bands) == 3
    assert decoded.bands[0].type == "LSC" and decoded.bands[0].fc == 80.0 and decoded.bands[0].gain == 4.5
    assert decoded.bands[1].type == "PK" and decoded.bands[1].gain == -3.0

    chunks = [packed[i:i + 48] for i in range(0, len(packed), 48)]
    replies = []
    off = 0
    for idx, ch in enumerate(chunks):
        hdr = bytes([qudelix.route_id(0, qudelix.GROUP_ALL), ((len(chunks) - 1) << 4) | idx,
                     0, len(ch), (off >> 8) & 0xFF, off & 0xFF])
        rx = bytes([len(hdr) + len(ch) + 2, (qudelix.CMD_RSP_EQ_PRESET >> 8) & 0xFF,
                    qudelix.CMD_RSP_EQ_PRESET & 0xFF]) + hdr + ch
        replies.append((9, rx))
        off += len(ch)
    t = FakeTransport(lambda rid, p: replies if ((p[2] << 8) | p[3]) == qudelix.CMD_REQ_EQ_PRESET else [])
    drv = qudelix.QudelixDriver(info, t, sleep=lambda _: None)
    got = drv.read_eq()
    assert len(got.bands) == 3 and got.pregain == -4.5

    t.writes.clear()
    drv.write_eq(eq, 22)
    cmds = [((w[1][2] << 8) | w[1][3]) for w in t.writes]
    assert cmds.count(qudelix.CMD_SET_EQ_PRESET) == 3
    assert qudelix.CMD_SET_EQ_ENABLE in cmds and qudelix.CMD_SAVE_EQ_PRESET in cmds

    # 2. Qudelix-T71 NXP framing
    t71 = registry.identify(_cand(0x1FC9, 0x7110, "Qudelix-T71"))
    assert t71.family == "qudelix" and t71.params["nxp"] is True and t71.params["report_id"] == 2
    t71 = replace(t71, slots=qudelix.SLOTS)
    t2 = FakeTransport()
    drv2 = qudelix.QudelixDriver(t71, t2, sleep=lambda _: None)
    drv2.write_eq(eq, 23)
    assert all(rid == 2 and pkt[0] == 0x00 for rid, pkt in t2.writes)

    # 3. Qudelix-5K Bluetooth SPP identification & unpadded framing + stream reassembly
    qbt = bluetooth.identify_bluetooth("Qudelix-5K", "40:ED:98:00:00:01")
    assert qbt is not None and qbt.family == "qudelix" and qbt.params["bt"] == "spp"
    spp_tx = qudelix.encode_qx_frame(qudelix.CMD_REQ_EQ_PRESET, bytes([1 << qudelix.GROUP_ALL]), pad=False)
    assert len(spp_tx) == 5 and spp_tx[0] == 4 and spp_tx[1] == 0x80  # exact length, no 64B HID zero-padding
    concat_rx = b"".join(r[1] for r in replies)
    t_spp = FakeTransport(lambda rid, p: [(0, concat_rx[:50]), (0, concat_rx[50:])]
                          if ((p[2] << 8) | p[3]) == qudelix.CMD_REQ_EQ_PRESET else [])
    got_spp = qudelix.QudelixDriver(qbt, t_spp, sleep=lambda _: None).read_eq()
    assert len(got_spp.bands) == 3 and got_spp.pregain == -4.5


def test_tanchjim_bt_tws_and_moondrop_mm3a_and_fiio_extra(monkeypatch):
    from squigmatch.hwpeq import bluetooth, tanchjim_bt

    monkeypatch.setattr(tanchjim_bt, "OFFERED", frozenset({"mino", "revo", "rita", "echo_gaia4"}))

    # Tanchjim MINO & REVO Bluetooth TWS
    mino = bluetooth.identify_bluetooth("TANCHJIM-MINO", "40:ED:98:00:00:02")
    assert mino is not None and mino.family == "tanchjim_bt" and mino.params["variant"] == "mino"
    revo = bluetooth.identify_bluetooth("TANCHJIM-REVO", "40:ED:98:00:00:03")
    assert revo is not None and revo.family == "tanchjim_bt" and revo.params["variant"] == "revo"

    eq = HwEq((HwBand("PK", 1000.0, 3.0, 1.5, True), HwBand("LSC", 80.0, -2.5, 0.7, True)), 0.0)
    tm = FakeTransport(
        lambda rid, pkt: [(0, tanchjim_bt.MINO_WRITE_HDR + tanchjim_bt.encode_bands(eq.bands))]
        if pkt == tanchjim_bt.MINO_READ_CMD else []
    )
    dm = tanchjim_bt.TanchjimBtDriver(mino, tm, sleep=lambda _: None)
    dm.write_eq(eq, 1)
    assert tm.writes[0][1].startswith(tanchjim_bt.MINO_WRITE_HDR)
    assert len(tm.writes[0][1]) == 9 + 70
    got = dm.read_eq()
    assert len(got.bands) == 5 and got.bands[0].gain == 3.0 and got.bands[1].type == "LSC"
    assert all(b.gain == 0.0 for b in got.bands[2:])

    # Moondrop MM3A
    mm3a = registry.identify(_cand(0x35D8, 0x012E, "MOONDROP MM3A"))
    assert mm3a.family == "moondrop" and mm3a.params["mode"] == "v3" and mm3a.params["peq_index"] == 63

    # Net-new FiiO Control Web models
    for name in ("FIIO AIR AMP", "FIIO FP3", "FIIO FX17", "FIIO FX25", "FIIO GAME ENGINE",
                 "FIIO GAME ENGINE MINI", "FIIO JD1 GAMING", "FIIO JK13", "FIIO TS13"):
        info = registry.identify(_cand(0x2972, 0x9999, name))
        assert info.family == "fiio" and info.supported, name


def test_fiio_bt_multislot_feature_0x66_and_moondrop_tws_mirage():
    from squigmatch.hwpeq import bluetooth, fiio_bt, moondrop_bt

    # 1a. FiiO BT feature 0x66 3-byte commands (BTR17/BTR19: 10 USER slots 160..169, cmd_bytes=3)
    btr19 = bluetooth.identify_bluetooth("FIIO BTR19", "40:ED:98:00:00:01")
    assert btr19 is not None and btr19.family == "fiio_bt" and len(btr19.slots) == 10
    assert btr19.params["cmd_bytes"] == 3
    eq = HwEq((HwBand("LSC", 90.0, 3.5, 0.71, True), HwBand("PK", 1000.0, -2.0, 1.5, True)), -3.5)

    def responder_3b(rid, pkt):
        parsed = fiio_bt.decode_frame(pkt, cmd_bytes=3)
        assert parsed is not None
        cmd, data = parsed
        if cmd == fiio_bt.CMD3_GET_SLOT:
            return [(0, fiio_bt.encode_frame(cmd, bytes([161]), cmd_bytes=3))]
        if cmd == fiio_bt.CMD3_GET_BANDS:
            # 3-byte models reply with one frame per band: [idx, idx, 7B band]
            out = []
            for i in range(10):
                b = eq.bands[i] if i < len(eq.bands) else HwBand("PK", 1000.0, 0.0, 0.71, True)
                out.append((0, fiio_bt.encode_frame(cmd, fiio_bt.encode_band_payload(0, i, b, cmd_bytes=3), cmd_bytes=3)))
            return out
        if cmd == fiio_bt.CMD3_GET_PREGAIN:
            return [(0, fiio_bt.encode_frame(cmd, struct.pack(">h", -35), cmd_bytes=3))]
        return []

    t = FakeTransport(responder_3b)
    drv = fiio_bt.FiioBtDriver(btr19, t, sleep=lambda _: None)
    assert drv.read_slot() == 161
    got = drv.read_eq()
    assert len(got.bands) == 10 and got.bands[0].type == "LSC" and got.bands[0].gain == 3.5 and got.pregain == -3.5

    t.writes.clear()
    drv.write_eq(eq, 162)
    cmds = [fiio_bt.decode_frame(w[1], cmd_bytes=3)[0] for w in t.writes]
    assert cmds[0] == fiio_bt.CMD3_SET_ENABLE and cmds[1] == fiio_bt.CMD3_SET_SLOT  # enables & selects slot first
    assert cmds.count(fiio_bt.CMD3_SET_BAND) == 10
    assert fiio_bt.CMD3_SET_PREGAIN in cmds
    assert fiio_bt.CMD3_RESET_SLOT not in cmds  # never reset after write!

    # Verify f66_3 (BTR17/BTR19) EQ off -> on remembers & restores the previous user slot instead of staying on 240
    st3 = {"en": 1, "slot": 161}

    def responder_3b_state(rid, pkt):
        cmd, data = fiio_bt.decode_frame(pkt, cmd_bytes=3)
        if cmd == fiio_bt.CMD3_GET_ENABLE:
            return [(0, fiio_bt.encode_frame(cmd, bytes([st3["en"]]), cmd_bytes=3))]
        if cmd == fiio_bt.CMD3_SET_ENABLE and data:
            st3["en"] = data[0]
        elif cmd == fiio_bt.CMD3_GET_SLOT:
            return [(0, fiio_bt.encode_frame(cmd, bytes([st3["slot"]]), cmd_bytes=3))]
        elif cmd == fiio_bt.CMD3_SET_SLOT and data:
            st3["slot"] = data[0]
        return []

    drv_3b = fiio_bt.FiioBtDriver(btr19, FakeTransport(responder_3b_state), sleep=lambda _: None)
    assert drv_3b.read_slot() == 161
    drv_3b.set_enabled(False)
    assert st3 == {"en": 0, "slot": 240} and drv_3b.read_slot() == 240 and drv_3b._resume_slot == 161
    drv_3b.set_enabled(True)
    assert st3 == {"en": 1, "slot": 161} and drv_3b.read_slot() == 161

    # 1b. FiiO BT feature 0x66 2-byte GAIA v1 BLE (Retro Nano: 3 USER slots 160..162 -> slot_idx 0..2)
    rn = bluetooth.identify_bluetooth("RETRO NANO", "40:ED:98:00:00:01")
    assert rn is not None and rn.family == "fiio_bt" and rn.params["cmd_bytes"] == 2
    assert rn.params["bt"] == "ble" and rn.params["gaia"] == 1

    def _rn_reply(cmd: int, payload: bytes = b"", status: int = 0) -> bytes:
        return bytes([0x00, 0x0A, 0x84, (cmd >> 8) & 0xFF, status, cmd & 0xFF]) + payload

    rn_state = {"en": 0, "slot": 4}  # mirrors real Retro Nano starting with EQ off on factory preset 4

    def responder_2b(rid, pkt):
        assert pkt[:3] == b"\x00\x0a\x04"  # raw BLE GAIA v1 FiiO custom prefix
        parsed = fiio_bt.decode_frame(pkt, cmd_bytes=2)
        assert parsed is not None
        cmd, data = parsed
        if cmd == fiio_bt.CMD_GET_ENABLE:
            return [(0, _rn_reply(cmd, bytes([rn_state["en"]])))]
        if cmd == fiio_bt.CMD_SET_ENABLE and data:
            rn_state["en"] = data[0]
            return [(0, _rn_reply(cmd))]
        if cmd == fiio_bt.CMD_GET_SLOT:
            return [(0, _rn_reply(cmd, bytes([rn_state["slot"]])))]
        if cmd == fiio_bt.CMD_SET_SLOT and data:
            if not rn_state["en"]:
                return [(0, _rn_reply(cmd, status=0x05))]
            rn_state["slot"] = data[0]
            return [(0, _rn_reply(cmd))]
        if cmd == fiio_bt.CMD_GET_BANDS:
            sidx, bidx = data[0], data[1]
            assert sidx in (0, 1, 2)  # 0-based user slot index, NOT 160..162!
            b = eq.bands[bidx] if bidx < len(eq.bands) else HwBand("PK", 1000.0, 0.0, 0.71, True)
            return [(0, _rn_reply(cmd, fiio_bt.encode_band_payload(sidx, bidx, b)))]
        if cmd == fiio_bt.CMD_GET_PREGAIN:
            assert data[0] in (0, 1, 2)
            return [(0, _rn_reply(cmd, struct.pack(">Bh", data[0], -35)))]
        if cmd in (fiio_bt.CMD_SET_BAND, fiio_bt.CMD_SET_PREGAIN):
            return [(0, _rn_reply(cmd))]
        return []

    t2 = FakeTransport(responder_2b)
    drv2 = fiio_bt.FiioBtDriver(rn, t2, sleep=lambda _: None)
    # While EQ is off (0x0301 == 0), read_slot reports disabled_slot (240) instead of stale factory slot 4
    assert drv2.read_slot() == rn.disabled_slot
    # select_slot(160) enables EQ first (0x1301 [1]) before sending 0x1304 [160], avoiding status 0x05 refusal
    drv2.select_slot(160)
    assert rn_state == {"en": 1, "slot": 160}
    assert drv2.read_slot() == 160
    # select_slot(240) disables EQ cleanly
    drv2.select_slot(rn.disabled_slot)
    assert rn_state["en"] == 0 and drv2.read_slot() == rn.disabled_slot
    got2 = drv2.read_slot_eq(161)  # USER2 -> slot_idx 1
    assert len(got2.bands) == 10 and got2.bands[0].type == "LSC" and got2.pregain == -3.5
    t2.writes.clear()
    drv2.write_eq(eq, 161)
    assert rn_state == {"en": 1, "slot": 161}
    cmds2 = [fiio_bt.decode_frame(w[1], cmd_bytes=2)[0] for w in t2.writes]
    assert cmds2.count(fiio_bt.CMD_SET_BAND) == 10 and fiio_bt.CMD_SET_PREGAIN in cmds2
    assert fiio_bt.CMD_SET_ENABLE in cmds2 and fiio_bt.CMD_SET_SLOT in cmds2
    assert fiio_bt.CMD_RESET_SLOT not in cmds2
    # Verify band writes used slot_idx=1 while SET_SLOT used preset ID=161
    set_band_slots = {fiio_bt.decode_frame(w[1], cmd_bytes=2)[1][0] for w in t2.writes
                      if fiio_bt.decode_frame(w[1], cmd_bytes=2)[0] == fiio_bt.CMD_SET_BAND}
    set_slot_vals = [fiio_bt.decode_frame(w[1], cmd_bytes=2)[1][0] for w in t2.writes
                     if fiio_bt.decode_frame(w[1], cmd_bytes=2)[0] == fiio_bt.CMD_SET_SLOT]
    assert set_band_slots == {1} and set_slot_vals == [161]

    # 1c. FiiO BT BLE GATT raw PDU (no FF 03 RFCOMM wrapper: K13 R2R / BR15 R2R / EH11)
    k13 = bluetooth.identify_bluetooth("FIIO K13 R2R", "40:ED:98:00:00:01")
    assert k13 is not None and k13.params["bt"] == "ble" and k13.params["proto"] == "f66_3"
    ble_pkt = fiio_bt.encode_frame(fiio_bt.CMD3_GET_SLOT, proto="f66_3", ble=True)
    assert ble_pkt == bytes.fromhex("00 1D CC 03 04 01")  # raw GATT PDU, no FF 03 header!
    assert fiio_bt.decode_frame(bytes.fromhex("00 1D CD 03 04 01 A0"), proto="f66_3") == (fiio_bt.CMD3_GET_SLOT, b"\xa0")

    # 1d. FiiO BT legacy (BTR5 / K9 Pro: vendor 0x000A, 0x04xx), tws1 (UTWS5: 00 1D 30), and BR13 (gaia3_ble)
    k9 = bluetooth.identify_bluetooth("FIIO K9 Pro", "40:ED:98:00:00:01")
    assert k9 is not None and k9.params["proto"] == "legacy" and k9.params["bt"] == "ble"
    leg_tx = fiio_bt.encode_frame(fiio_bt.LEG_GET_SLOT, proto="legacy", ble=False)
    assert leg_tx == bytes.fromhex("FF 01 00 00 00 0A 04 35")
    assert fiio_bt.decode_frame(bytes.fromhex("FF 01 00 02 00 0A 84 35 00 04"), proto="legacy") == (fiio_bt.LEG_GET_SLOT, b"\x04")

    utws5 = bluetooth.identify_bluetooth("FIIO UTWS5", "40:ED:98:00:00:01")
    assert utws5 is not None and utws5.params["proto"] == "tws1"
    tws_tx = fiio_bt.encode_frame(fiio_bt.TWS_GET_SLOT, proto="tws1", ble=False)
    assert tws_tx == bytes.fromhex("FF 03 00 00 00 1D CC 1B")
    assert fiio_bt.decode_frame(bytes.fromhex("FF 03 00 01 00 1D CD 1B 04"), proto="tws1") == (fiio_bt.TWS_GET_SLOT, b"\x04")

    assert bluetooth.identify_bluetooth("FIIO BR13", "40:ED:98:00:00:01").family == "unsupported"
    br13_tx = fiio_bt.encode_frame(fiio_bt.BR13_GET_SLOT, proto="gaia3_ble", ble=True)
    assert br13_tx == bytes.fromhex("00 1D 0A 02")
    assert fiio_bt.decode_frame(bytes.fromhex("00 1D 0B 02 3E"), proto="gaia3_ble") == (fiio_bt.BR13_GET_SLOT, b"\x3e")

    # 2. Moondrop TWS (Jieli, Bluetrum and Qualcomm chips)
    for bt_name, want_model, want_chip, want_bands in (
        ("MOONDROP MIRAGE", "Moondrop Mirage (Bluetooth)", "jieli", 10),
        ("MOONDROP Dots", "Moondrop Dots (Bluetooth)", "jieli", 10),
        ("MOONDROP Pudding", "Moondrop Pudding (Bluetooth)", "jieli", 10),
        ("MOONDROP EVO 2", "Moondrop EVO 2 (Bluetooth)", "bluetrum", 10),
        ("SPACE TRAVEL 2 ULTRA", "Moondrop Space Travel 2 Ultra (Bluetooth)", "bluetrum", 5),
        ("Robin's Earphones", "Moondrop Robin's Earphones (Bluetooth)", "bluetrum", 5),
        ("MOONDROP PILL 2", "Moondrop Pill 2 (Bluetooth)", "bluetrum", 5),
        ("Moondrop Golden Ages 2", "Moondrop Golden Ages 2 (Bluetooth)", "bluetrum", 5),
        ("MOONDROP Ultrasonic", "Moondrop Ultrasonic (Bluetooth)", "bluetrum", 5),
        ("MOONDROP littlewhite", "Moondrop Littlewhite (Bluetooth)", "qualcomm", 5),
    ):
        info = bluetooth.identify_bluetooth(bt_name, "40:ED:98:00:00:02")
        assert info is not None and info.family == "moondrop_bt" and info.model == want_model
        assert info.params["chip"] == want_chip and info.profile.max_bands == want_bands

    # Mirage / Sparxie (Jieli): GAIA v4 (FF 04), 4-byte pregain header, raw Hz, type=0 PK.
    # read_eq requests [0..9] in one shot first (bypassing Sparxie's start!=0 firmware bug),
    # and falls back to [7..9] if a device truncates [0..9] to [0..6].
    from squigmatch.hwpeq import gaia3
    mirage = bluetooth.identify_bluetooth("MOONDROP Mirage", "40:ED:98:00:00:02")
    assert mirage.params["bt"] == "spp" and mirage.params["gaia"] == 3
    assert mirage.types == ("PK",) and mirage.profile.shelves is False
    mirage_eq = HwEq((HwBand("PK", 80.0, -0.5, 1.6, True), HwBand("PK", 170.0, 1.5, 1.7, True)), -2.5)
    p0_9 = moondrop_bt.encode_gaia_peq_payload(mirage_eq, 10, bluetrum=True, start=0, end=9, pk_code=0)
    p0_6 = moondrop_bt.encode_gaia_peq_payload(mirage_eq, 10, bluetrum=True, start=0, end=6, pk_code=0)
    p7_9 = moondrop_bt.encode_gaia_peq_payload(mirage_eq, 10, bluetrum=True, start=7, end=9, pk_code=0)

    def mirage_resp(rid, pkt):
        _v, cmd, data = gaia3.parse_frame(pkt)
        if cmd == gaia3.CMD_GET_CONFIG:
            if data == b"\x00\x09":
                return [(0, gaia3.frame(cmd | 0x0100, p0_9, version=4))]
            return [(0, gaia3.frame(cmd | 0x0100, p0_6 if data == b"\x00\x06" else p7_9, version=4))]
        if cmd in (gaia3.CMD_SET_CONFIG, gaia3.CMD_SET_EQ_SET):
            return [(0, gaia3.frame(cmd | 0x0100, b"", version=4))]
        if cmd == gaia3.CMD_GET_EQ_SET:
            return [(0, gaia3.frame(cmd | 0x0100, bytes([gaia3.USER_SET]), version=4))]
        return []

    tm = FakeTransport(mirage_resp)
    dm = moondrop_bt.MoondropBtDriver(mirage, tm, sleep=lambda _: None)
    assert dm.read_slot() == gaia3.USER_SET
    got_m = dm.read_eq()
    assert len(got_m.bands) == 10 and got_m.pregain == -2.5
    assert got_m.bands[0].type == "PK" and got_m.bands[0].fc == 80.0 and got_m.bands[0].gain == -0.5
    assert got_m.bands[1].fc == 170.0 and got_m.bands[1].gain == 1.5
    # Verify single-shot [0..9] read was used
    get_cfg_reqs = [gaia3.parse_frame(w[1])[2] for w in tm.writes if gaia3.parse_frame(w[1])[1] == gaia3.CMD_GET_CONFIG]
    assert get_cfg_reqs == [b"\x00\x09"]

    # Also verify fallback chunking if a device truncates [0..9] to [0..6]
    def trunc_resp(rid, pkt):
        _v, cmd, data = gaia3.parse_frame(pkt)
        if cmd == gaia3.CMD_GET_CONFIG:
            return [(0, gaia3.frame(cmd | 0x0100, p0_6 if data[0] == 0 else p7_9, version=4))]
        return []
    got_trunc = moondrop_bt.MoondropBtDriver(mirage, FakeTransport(trunc_resp), sleep=lambda _: None).read_eq()
    assert len(got_trunc.bands) == 10 and got_trunc.pregain == -2.5
    tm.writes.clear()
    dm.write_eq(mirage_eq, gaia3.USER_SET)
    cmds_m = [gaia3.parse_frame(w[1])[1] for w in tm.writes]
    assert cmds_m.count(gaia3.CMD_SET_CONFIG) == 2  # chunked [0..6] and [7..9]
    assert gaia3.CMD_SET_EQ_SET in cmds_m
    assert all(w[1][1] == 4 for w in tm.writes)  # GAIA Transport v4 frames (FF 04)

    # Bluetrum (Space Travel 2) includes 2-byte pregain header in 0x0A06 payload
    st2 = bluetooth.identify_bluetooth("SPACE TRAVEL 2", "40:ED:98:00:00:03")
    bt_pay = moondrop_bt.encode_gaia_peq_payload(mirage_eq, 5, bluetrum=True)
    assert len(bt_pay) == 4 + 5 * 7  # [start, end, pregain_s16] + 5 x 7B bands

    # Windows split_frames and gaia3.parse_frame both accept GAIA v4 (FF 04) frames from Mirage
    from squigmatch.hwpeq import bt_windows
    v4_reply = gaia3.frame(0x0B02, bytes([0x3F]), version=4)
    assert v4_reply[:2] == b"\xff\x04"
    assert bt_windows.split_frames(bytearray(v4_reply)) == [v4_reply]
    assert gaia3.parse_frame(v4_reply) == (gaia3.VENDOR, 0x0B02, b"\x3f")


def test_modular_registry_and_roster_additions(monkeypatch):
    from squigmatch.hwpeq import bluetooth, gaia3, modules, tanchjim_bt

    monkeypatch.setattr(tanchjim_bt, "OFFERED", frozenset({"mino", "revo", "rita", "echo_gaia4"}))

    # Modular plugin registry lists all vendor families cleanly
    fams = {m.family for m in modules.all_modules()}
    assert {"fiio", "fiio_bt", "moondrop", "moondrop_bt", "qudelix", "tanchjim_bt", "walkplay", "ktmicro"} <= fams

    # Qudelix-5K Plus & Qudelix Link USB PIDs
    q5kp = registry.identify(_cand(0x0A12, 0x5000, "Qudelix-5K Plus"))
    assert q5kp.family == "qudelix" and q5kp.supported and "Plus" in q5kp.model
    qlink = registry.identify(_cand(0x0A12, 0x6000, "Qudelix Link"))
    assert qlink.family == "qudelix" and qlink.supported and "Link" in qlink.model

    # Moondrop USB fixes (Chu2 DSP & Old Fashioned -> ktmicro, BLUE ROSE peqIndex=0, E.S. combo peqIndex=4, GM01 Pro 99)
    chu2 = registry.identify(_cand(0x31B2, 0x0113, "Chu2 DSP"))
    assert chu2.family == "ktmicro" and chu2.profile.max_bands == 5
    oldf = registry.identify(_cand(0x35D8, 0x0122, "Old Fashioned"))
    assert oldf.family == "ktmicro" and oldf.profile.max_bands == 5
    brose = registry.identify(_cand(0x35D8, 0x0131, "BLUE ROSE"))
    assert brose.params["peq_index"] == 0 and brose.profile.gain_min == -15.0
    es = registry.identify(_cand(0x35D8, 0x98D5, "E.S. combo"))
    assert es.params["peq_index"] == 4 and not es.profile.shelves
    gm01 = registry.identify(_cand(0x35D8, 0x0133, "GM01 Pro"))
    assert gm01.params["peq_index"] == 99

    # Moondrop BT additions (Nicole Reeyn, MM3A)
    for bt_nm in ("MOONDROP Nicole Reeyn", "MOONDROP MM3A"):
        m = bluetooth.identify_bluetooth(bt_nm, "40:ED:98:00:00:01")
        assert m is not None and m.family == "moondrop_bt"

    # Tanchjim BT ECHO (GAIA v4 Classic SPP), SOVA (revo), RITA (7B/band)
    echo = bluetooth.identify_bluetooth("TANCHJIM-ECHO", "40:ED:98:00:00:01")
    assert echo is not None and echo.family == "tanchjim_bt" and echo.params["variant"] == "echo_gaia4"
    assert echo.params["bt"] == "spp" and echo.profile.max_bands == 10
    sova = bluetooth.identify_bluetooth("TANCHJIM-SOVA", "40:ED:98:00:00:02")
    assert sova is not None and sova.params["variant"] == "revo"
    rita = bluetooth.identify_bluetooth("TANCHJIM-RITA AT", "40:ED:98:00:00:03")
    assert rita is not None and rita.params["variant"] == "rita"
    eq = HwEq((HwBand("PK", 1000.0, 2.5, 1.4, True), HwBand("HSC", 8000.0, -1.5, 0.7, True)), 0.0)
    tr = FakeTransport(lambda rid, pkt: [(0, tanchjim_bt.REVO_WRITE_HDR + tanchjim_bt.encode_rita_bands(eq.bands) + b"\xaa")]
                       if pkt == tanchjim_bt.REVO_READ_CMD else [])
    dr = tanchjim_bt.TanchjimBtDriver(rita, tr, sleep=lambda _: None)
    dr.write_eq(eq, 1)
    assert len(tr.writes[0][1]) == 5 + 35 + 1
    got_r = dr.read_eq()
    assert len(got_r.bands) == 5 and got_r.bands[0].gain == 2.5 and got_r.bands[1].type == "HSC"

    # ECHO GAIA v4 read/write roundtrip
    band_bytes = bytearray([0, 9])
    for i in range(10):
        b = eq.bands[i] if i < len(eq.bands) else HwBand("PK", 1000.0, 0.0, 1.0, True)
        band_bytes += struct.pack(">HHBh", int(b.fc), int(round(b.q * 4096)), 13 if b.type == "PK" else 11, int(round(b.gain * 60)))

    def echo_resp(rid, pkt):
        _v, cmd, _pl = gaia3.parse_frame(pkt)
        if cmd == gaia3.CMD_GET_EQ_SET:
            return [(0, gaia3.frame(cmd | 0x0100, bytes([0x3F]), version=4))]
        if cmd == gaia3.CMD_GET_CONFIG:
            return [(0, gaia3.frame(cmd | 0x0100, bytes(band_bytes), version=4))]
        return [(0, gaia3.frame(cmd | 0x0100, b"", version=4))]

    te = FakeTransport(echo_resp)
    de = tanchjim_bt.TanchjimBtDriver(echo, te, sleep=lambda _: None)
    assert de.read_slot() == 0x3F
    got_e = de.read_eq()
    assert len(got_e.bands) == 10 and got_e.bands[0].gain == 2.5
    de.write_eq(eq, 0x3F)
    assert any(gaia3.parse_frame(w[1])[1] == gaia3.CMD_SET_CONFIG for w in te.writes)


def test_fit_dialog_multislot_and_busy_window():
    import os
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    from PyQt6.QtWidgets import QApplication
    from squigmatch.hwpeq import bluetooth, service
    from squigmatch.ui.fit_dialog import FitDialog
    from squigmatch.ui.loading import BusyWindow

    app = QApplication.instance() or QApplication([])
    rn = bluetooth.identify_bluetooth("RETRO NANO", "40:ED:98:00:00:01")
    eq = HwEq((HwBand("PK", 1000.0, 2.0, 1.4, True),), -2.0)
    plan = service.plan_fit(eq, rn)
    slots = [(s.id, s.name) for s in rn.slots]
    dlg = FitDialog(plan, rn, "USER1", slots=slots, selected_slot_id=160)
    assert dlg.slot_combo is not None and dlg.slot_combo.count() == 3
    assert [dlg.slot_combo.itemText(i) for i in range(3)] == ["USER1", "USER2", "USER3"]
    dlg.slot_combo.setCurrentIndex(2)
    assert dlg.selected_slot_id == 162 and dlg.slot_name == "USER3"
    assert "USER3" in dlg.write_btn.text()
    dlg.close()

    # Single-slot device hides slot_combo in FitDialog
    dlg1 = FitDialog(plan, rn, "USER1", slots=[(160, "USER1")], selected_slot_id=160)
    assert dlg1.slot_combo is None
    dlg1.close()

    # BusyWindow constructs, updates message, and finishes cleanly offscreen
    bw = BusyWindow("Reading FiiO Retro Nano", "Connecting…")
    bw.set_message("Reading USER2 (2/3)…")
    assert bw.msg_lbl.text() == "Reading USER2 (2/3)…"
    bw.finish()
    app.processEvents()


def test_hardware_slot_names_fiio_bt_fiio_usb_qudelix_and_fit_dialog(tmp_path, monkeypatch):
    import os
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    from PyQt6.QtWidgets import QApplication
    from squigmatch import squig
    from squigmatch.hwpeq import bluetooth, fiio, fiio_bt, qudelix, service
    from squigmatch.ui.fit_dialog import FitDialog

    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)

    # 1. FiiO BT f66_2 (Retro Nano): 0x030B get / 0x130B set with space-padded 8B ASCII
    rn = bluetooth.identify_bluetooth("RETRO NANO", "40:ED:98:00:00:01")
    assert service.hardware_slot_name_limit(rn) == 8
    rn_names = {0: b"HD650   ", 1: b"        ", 2: b"BASS    "}

    def rn_resp(rid, pkt):
        cmd, data = fiio_bt.decode_frame(pkt, cmd_bytes=2)
        if cmd == fiio_bt.CMD_GET_NAME and data:
            return [(0, bytes([0x00, 0x0A, 0x84, 0x03, 0x00, 0x0B, data[0]]) + rn_names[data[0]])]
        if cmd == fiio_bt.CMD_SET_NAME and len(data) == 9:
            rn_names[data[0]] = data[1:]
            return [(0, bytes([0x00, 0x0A, 0x84, 0x13, 0x00, 0x0B]))]
        return []

    drv_rn = fiio_bt.FiioBtDriver(rn, FakeTransport(rn_resp), sleep=lambda _: None)
    assert drv_rn.read_slot_names() == {160: "HD650", 162: "BASS"}
    stored, pushed = service.write_slot_name(drv_rn, rn, 161, "Harman 2019")
    assert pushed is True and stored == "Harman 2"
    assert rn_names[1] == b"Harman 2"
    # Short name is space-padded to 8 bytes so Retro Nano clears trailing chars
    stored2, _ = service.write_slot_name(drv_rn, rn, 161, "POP")
    assert stored2 == "POP" and rn_names[1] == b"POP     "

    # 2. FiiO BT f66_3 (BTR17): batch 0x030C01 get / 0x130C01 set [slot, slot, 8B null-padded]
    btr = bluetooth.identify_bluetooth("FIIO BTR17", "40:ED:98:00:00:02")
    assert service.hardware_slot_name_limit(btr) == 8
    btr_names = {160 + i: f"UserEq{i + 1:02d}".encode("ascii") for i in range(10)}
    btr_names[162] = b"IEMFlat\x00"

    def btr_resp(rid, pkt):
        cmd, data = fiio_bt.decode_frame(pkt, cmd_bytes=3)
        if cmd == fiio_bt.CMD3_GET_NAME and len(data) == 2:
            return [(0, fiio_bt.encode_frame(cmd, bytes([sid, sid]) + btr_names[sid], cmd_bytes=3))
                    for sid in range(data[0], data[1] + 1) if sid in btr_names]
        if cmd == fiio_bt.CMD3_SET_NAME and len(data) == 10:
            btr_names[data[0]] = data[2:]
        return []

    drv_btr = fiio_bt.FiioBtDriver(btr, FakeTransport(btr_resp), sleep=lambda _: None)
    got_btr = drv_btr.read_slot_names()
    assert got_btr[160] == "UserEq01" and got_btr[162] == "IEMFlat"
    # Sync skips factory placeholders (UserEq01..) and persists custom names (IEMFlat)
    synced = service.sync_hardware_slot_names(btr, got_btr)
    assert synced == {162: "IEMFlat"} and service.slot_names_of(btr.key) == {162: "IEMFlat"}
    stored_b, pushed_b = service.write_slot_name(drv_btr, btr, 160, "Focal")
    assert pushed_b and stored_b == "Focal" and btr_names[160] == b"Focal\x00\x00\x00"

    # 3. FiiO USB (KA15): CMD_NAME = 0x30 (alphanumeric max 8 chars; Air Amp max 5)
    ka15 = registry.identify(_cand(0x2972, 0x0104, "FIIO KA15"))
    assert service.hardware_slot_name_limit(ka15) == 8
    air_amp = registry.identify(_cand(0x2972, 0x9999, "FIIO AIR AMP"))
    assert service.hardware_slot_name_limit(air_amp) == 5
    usb_names = {7: b"WarmEQ", 8: b"", 9: b""}

    def ka15_resp(rid, pkt):
        if len(pkt) >= 6 and pkt[0] == 0xBB and pkt[4] == fiio.CMD_NAME:
            sid = pkt[6]
            pl = bytes([sid]) + usb_names.get(sid, b"")
            body = bytes([0xBB, 0x0B, 0x00, 0x01, fiio.CMD_NAME, len(pl)]) + pl
            return [(rid, body + bytes([fiio.crc8_maxim(body), 0xEE]))]
        if len(pkt) >= 6 and pkt[0] == 0xAA and pkt[4] == fiio.CMD_NAME:
            nlen = pkt[5]
            usb_names[pkt[6]] = pkt[7:6 + nlen]
        return []

    drv_usb = fiio.FiioDriver(ka15, FakeTransport(ka15_resp), sleep=lambda _: None)
    assert drv_usb.read_slot_names() == {7: "WarmEQ"}
    st_u, pu_u = service.write_slot_name(drv_usb, ka15, 8, "HD 650!")
    assert pu_u and st_u == "HD650" and usb_names[8] == b"HD650"

    # 4. Qudelix (5K): 0x070A set / 0x070B req / 0x070C rsp (UTF-8 up to 32 bytes)
    q5k = registry.identify(_cand(0x0A12, 0x4007, "Qudelix-5K"))
    q5k = replace(q5k, slots=qudelix.SLOTS)
    assert service.hardware_slot_name_limit(q5k) == 32
    qx_names = {0: b"Sennheiser HD 650"}

    def qx_resp(rid, pkt):
        if len(pkt) < 4 or pkt[1] != 0x80:
            return []
        cmd = (pkt[2] << 8) | pkt[3]
        data = pkt[4:pkt[0] + 1]
        if cmd == qudelix.CMD_REQ_EQ_PRESET_NAME and len(data) >= 2:
            grp, idx = data[0], data[1]
            raw = qx_names.get(idx, b"")
            pl = bytes([grp, idx, len(raw)]) + raw
            rx = bytes([len(pl) + 2, (qudelix.CMD_RSP_EQ_PRESET_NAME >> 8) & 0xFF,
                        qudelix.CMD_RSP_EQ_PRESET_NAME & 0xFF]) + pl
            return [(9, rx)]
        if cmd == qudelix.CMD_SET_EQ_PRESET_NAME and len(data) >= 3:
            qx_names[data[1]] = data[3:3 + data[2]]
        return []

    drv_qx = qudelix.QudelixDriver(q5k, FakeTransport(qx_resp), sleep=lambda _: None)
    assert drv_qx.read_slot_names() == {22: "Sennheiser HD 650"}
    st_q, pu_q = service.write_slot_name(drv_qx, q5k, 23, "Moondrop Blessing 3 Dusk")
    assert pu_q and st_q == "Moondrop Blessing 3 Dusk" and qx_names[1] == b"Moondrop Blessing 3 Dusk"

    # 5. Smart model-name auto-shortener
    assert service.suggest_slot_name("Hifiman Edition XS to hifiman arya organic", btr) == "XS2ORG"
    assert service.suggest_slot_name("Hifiman Edition XS to hifiman arya organic", max_len=9, charset="ascii") == "XS to ORG"
    assert service.suggest_slot_name("Hifiman Edition XS to hifiman arya organic", ka15) == "XS2ORG"
    assert service.suggest_slot_name("Hifiman Edition XS to hifiman arya organic", air_amp) == "XS2OR"
    assert service.suggest_slot_name("Hifiman Edition XS to hifiman arya organic", q5k) == "Edition XS to arya organic"
    assert service.suggest_slot_name("Edition XS to HE1000 Stealth", btr) == "XS2HE1K"
    assert service.suggest_slot_name("Sennheiser HD 650 to Harman 2018", btr) == "6502HRM"
    assert service.suggest_slot_name("AFUL Performer 8s to Thieaudio Monarch MkIV", btr) == "P8S2MK4"
    assert service.suggest_slot_name("Moondrop Blessing 3 to Moondrop Dusk", btr) == "B32DUSK"
    assert service.suggest_slot_name("EQ editor", btr) == ""

    # 6. FitDialog Auto / Manual / Off slot-name modes + hard char/byte limits + SlotRenameDialog
    from PyQt6.QtGui import QValidator
    from squigmatch.ui.fit_dialog import SlotRenameDialog

    _app = QApplication.instance() or QApplication([])
    eq = HwEq((HwBand("PK", 1000.0, 2.0, 1.4, True),), -2.0)
    plan = service.plan_fit(eq, rn)
    slots = [(s.id, s.name) for s in rn.slots]

    # Off mode keeps current slot name
    dlg_off = FitDialog(plan, rn, "USER1", slots=slots, selected_slot_id=160,
                        suggested_name="Hifiman Edition XS to hifiman arya organic", naming_mode="off")
    assert dlg_off.naming_mode == "off"
    assert dlg_off.chosen_slot_name is None
    assert dlg_off.name_edit is not None and not dlg_off.name_edit.isEnabled()
    dlg_off.close()

    # Auto mode populates smart shortened name and enforces hard limit + live counter
    seen_modes = []
    dlg = FitDialog(plan, rn, "USER1", slots=slots, selected_slot_id=160,
                    suggested_name="Hifiman Edition XS to hifiman arya organic", naming_mode="auto",
                    on_naming_mode_changed=seen_modes.append)
    assert dlg.naming_mode == "auto"
    assert dlg.name_edit is not None and dlg.name_edit.text() == "XS2ORG"
    assert dlg.name_edit.maxLength() == 8
    assert dlg.chosen_slot_name == "XS2ORG"
    assert dlg.name_counter_lbl is not None and "6 / 8 chars" in dlg.name_counter_lbl.text()
    # Non-ASCII rejected by FiiO BT ASCII validator
    assert dlg.name_edit.validator().validate("XS→ORG", 0)[0] == QValidator.State.Invalid
    # Editing switches mode from Auto -> Manual
    dlg.name_edit.setText("MY_EQ")
    dlg.name_edit.textEdited.emit("MY_EQ")
    assert dlg.naming_mode == "manual" and dlg.chosen_slot_name == "MY_EQ" and "manual" in seen_modes
    dlg.close()

    # FiiO USB word-only validator blocks spaces & symbols; Qudelix validator blocks > 32 UTF-8 bytes
    rd_ka15 = SlotRenameDialog(ka15, ka15.slots[-1], "HD 650!")
    assert rd_ka15.name_edit.maxLength() == 8 and rd_ka15.entered_name == "HD650"
    assert rd_ka15.name_edit.validator().validate("XS ORG", 0)[0] == QValidator.State.Invalid
    assert rd_ka15.name_edit.validator().validate("XS2ORG", 0)[0] == QValidator.State.Acceptable
    rd_ka15.close()

    rd_q5k = SlotRenameDialog(q5k, q5k.slots[0], "HD650")
    assert rd_q5k.name_edit.maxLength() == 32
    assert rd_q5k.name_edit.validator().validate("é" * 16, 0)[0] == QValidator.State.Acceptable
    assert rd_q5k.name_edit.validator().validate("é" * 17, 0)[0] == QValidator.State.Invalid
    rd_q5k.close()
