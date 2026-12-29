"""Byte formats, slots and limits as the makers' own apps use them. The expected bytes follow the makers' packet builders."""
import json
import struct
from pathlib import Path

import pytest

from squigmatch.hwpeq import bluetooth, bt_windows, fiio, fiio_bt, moondrop, moondrop_bt, registry, service
from squigmatch.hwpeq.model import DeviceProtocolError, DeviceTimeout, DeviceUnsupported, HwBand, HwEq
from tests.test_hwpeq_moondrop_v4 import _cand

ADDR = "40:ED:98:00:00:01"
CATALOGUE = json.loads((Path(__file__).parents[1] / "devices" / "catalogue-v2.json").read_text("utf-8"))["devices"]


def bt(name):
    return bluetooth.identify_bluetooth(name, ADDR)


def usb(product, pid=0x7F01):
    return registry.identify(_cand(0x2972, pid, product))


class Wire:
    """Records what is sent and answers with whatever `answer(sent)` returns."""

    def __init__(self, answer=lambda _p: [], is_ble=None):
        self.sent, self.queue, self.answer = [], [], answer
        if is_ble is not None:
            self.is_ble = is_ble

    def write(self, _rid, payload):
        self.sent.append(bytes(payload))
        self.queue += self.answer(bytes(payload))

    def read(self, _ms):
        return (0, self.queue.pop(0)) if self.queue else None


def bt_driver(name, wire):
    return fiio_bt.FiioBtDriver(bt(name), wire, sleep=lambda _s: None, timeout_ms=1)


# ---------------------------------------------------------------- Moondrop USB: 1/256 steps
@pytest.mark.parametrize("model", moondrop.MODELS, ids=lambda m: m.name)
def test_moondrop_usb_sends_q_gain_and_pregain_in_256ths(model, monkeypatch):
    monkeypatch.setattr(moondrop.time, "sleep", lambda _s: None)
    info = registry.identify(_cand(model.vid, model.pid, model.tokens[0]))
    wire = Wire()
    pregain = -3.5 if model.has_preamp else 0.0
    moondrop.MoondropDriver(info, wire).write_eq(HwEq((HwBand("PK", 1000.0, -2.5, 1.5),), pregain), model.peq_index)
    band = next(p for p in wire.sent if p[1] == moondrop.CMD_EQ_UPDATE)
    at = 3 + 24 if model.mode == "v2" else 3 + 4 + model.payload_offset
    assert struct.unpack_from("<Hhh", band, at) == (1000, 384, -640)
    sent = [struct.unpack_from("<h", p, 3)[0] for p in wire.sent if p[1] == moondrop.CMD_PRE_GAIN]
    assert sent == ([-32768] if model.duck else []) + ([-896] if model.has_preamp else [])


def test_moondrop_usb_reads_256ths_without_losing_any():
    info = registry.identify(_cand(0x35D8, 0x011D, "DAWN PRO2"))

    def answer(p):
        if p[1] == moondrop.CMD_PRE_GAIN:
            return [p[:3] + struct.pack("<h", -601)]
        return [bytes([p[0], p[1]]).ljust(27, b"\0") + struct.pack("<HhhB", 100, 181, 769, 2)]
    eq = moondrop.MoondropDriver(info, Wire(answer)).read_eq()
    assert (eq.bands[0].q, eq.bands[0].gain, eq.pregain) == (181 / 256, 769 / 256, -601 / 256)


@pytest.mark.parametrize("name", ["MM3A", "AG RAYS", "E.S. COMBO"])
def test_slot_zero_is_not_used_as_off_where_the_maker_has_a_preset_there(name):
    m = next(m for m in moondrop.MODELS if name in m.tokens)
    wire = Wire()
    with pytest.raises(DeviceUnsupported):
        moondrop.MoondropDriver(registry.identify(_cand(m.vid, m.pid, name)), wire).set_enabled(False)
    assert wire.sent == []


# ---------------------------------------------------------------- Tanchjim Stargate II
@pytest.mark.parametrize("pid", [0x43D4, 0xF3D4])
@pytest.mark.parametrize("listed", [False, True])
def test_stargate_ii_has_eight_bands_and_the_makers_limits(pid, listed):
    if listed:
        e = next(e for e in CATALOGUE if e["family"] == "walkplay" and e["pid"] == pid)
        got = (e["scheme"], e["bands"], tuple(e["gain"]), tuple(e["q"]), tuple(e["preamp"]))
    else:
        i = registry.identify(_cand(0x3302, pid, "Stargate II"))
        p = i.profile
        got = (i.params["scheme"], p.max_bands, (p.gain_min, p.gain_max), (p.q_min, p.q_max), i.pregain_range)
    assert got == (15, 8, (-10, 10), (0.1, 5), (-8, 4))


# ---------------------------------------------------------------- FiiO Bluetooth: how each model wraps a command
@pytest.mark.parametrize("name, ble, sent, reply", [
    ("FIIO BTR17", False, "ff030002001dcc030401", "ff030003001dcd030401a1"),
    ("FIIO FW3", False, "ff030001001dcc0304", "ff030003001dcd03000403"),
    ("FIIO SP5", False, "ff010002000a04030401", "ff010003000a84030401a1"),
    ("FIIO UTWS5", False, "ff030000001dcc1b", "ff030001001dcd1b08"),
    ("FIIO UTWS5 2025", False, "ff030000001dcc1b", "ff030001001dcd1b08"),
    ("FIIO FW5", False, "ff030000001dcc1b", "ff030001001dcd1b04"),
    ("FIIO UTWS5", True, "001d301b", "001d311b08"),
    ("FIIO BTR7", False, "ff010001000a040304", "ff010003000a8403000408"),
    ("RETRO NANO", True, "000a040304", "000a84030004a0"),
    ("FIIO EH11", True, "f1100008030401ff", "f1100009030401a1ff"),
    ("FIIO EH13", True, "f1100008030401ff", "f1100009030401a1ff"),
    ("FIIO SA1", True, "f1100008030401ff", "f1100009030401a1ff"),
    ("FIIO K13 R2R", True, "f1100008030401ff", "f1100009030401a1ff"),
    ("FIIO K13", True, "f1100008030401ff", "f1100009030401a1ff"),
    ("JadeAudio Trustblu", True, "f1100008030401ff", "f1100009030401a1ff"),
    ("FIIO RETRO BOX", True, "f1100008030401ff", "f1100009030401a1ff"),
    ("Fiio PeaClip Ns", True, "f1100008030401ff", "f1100009030401a1ff"),
])
def test_asking_for_the_slot_in_the_models_own_wrapper(name, ble, sent, reply):
    wire = Wire(lambda p: [bytes.fromhex(reply)] if p == bytes.fromhex(sent) else [], is_ble=ble)
    drv = bt_driver(name, wire)
    get_slot = drv._cmds()[2]
    assert drv._request(get_slot) == bytes.fromhex(reply)[-2 if reply.startswith("f1") else -1:][:1]
    assert wire.sent == [bytes.fromhex(sent)]


@pytest.mark.parametrize("damaged", ["f1100009030401a1", "f110000a030401a1ff", "f1100009030401a100", "f110ff", "ff030003001dcd030401a1"])
def test_a_wrapped_reply_that_isnt_whole_is_no_answer(damaged):
    with pytest.raises(DeviceTimeout):
        bt_driver("FIIO EH11", Wire(lambda _p: [bytes.fromhex(damaged)], is_ble=True))._request(fiio_bt.CMD3_GET_SLOT)


def test_a_wrapped_band_write_carries_its_whole_length():
    drv = bt_driver("FIIO EH11", Wire(is_ble=True))
    drv._send_set(fiio_bt.CMD3_SET_BAND, fiio_bt.encode_band_payload(160, 1, HwBand("PK", 1000.0, -3.0, 0.71), cmd_bytes=3))
    assert drv.transport.sent == [bytes.fromhex("f1100011130d010101ffe203e8004700ff")]


def test_a_refused_write_is_noticed_on_the_fw3():
    refused = bytes.fromhex("ff030002001dcd130504")
    with pytest.raises(DeviceProtocolError):
        bt_driver("FIIO FW3", Wire(lambda _p: [refused], is_ble=False))._send_set(fiio_bt.CMD_SET_SLOT, b"\x03")


@pytest.mark.parametrize("name", ["FIIO EH11", "FIIO EH13", "FIIO SA1", "FIIO K13 R2R", "FIIO K13", "FIIO RETRO BOX"])
def test_wrapped_models_use_their_own_channel(name):
    p = bt(name).params
    assert (p["ble_write_uuid"], p["ble_notify_uuid"]) == (
        "00001101-04a5-1000-1000-40ed981a04a5", "00001102-04a5-1000-1000-40ed981a04a5")
    assert "ble_write_uuid" not in bt("RETRO NANO").params


@pytest.mark.parametrize("path", ["squigmatch/hwpeq/bt_windows.py",
                                  "android/app/src/main/java/app/squigmatch/android/device/BleGaiaTransport.kt"])
def test_the_firmware_update_channel_is_never_used(path):
    assert "00001201-04a5" not in (Path(__file__).parents[1] / path).read_text("utf-8")


def test_only_models_with_ff01_frames_are_read_that_way():
    ff01 = {n for n in ("FIIO SP5", "FIIO BTR7", "FIIO K7", "FIIO FW3", "FIIO UTWS5", "FIIO BTR17") if bt(n).params["gaia"] == 1}
    assert ff01 == {"FIIO SP5", "FIIO BTR7", "FIIO K7"}


def test_the_k19_is_not_offered_while_its_save_is_unknown():
    assert not bt("FIIO K19").supported


@pytest.mark.parametrize("name, gain", [("FIIO BTR17", (-12, 12)), ("FIIO UTWS17", (-24, 12))])
def test_bluetooth_gain_is_the_makers(name, gain):
    p = bt(name).profile
    assert (p.gain_min, p.gain_max) == gain


# ---------------------------------------------------------------- FiiO USB
def users(info):
    return [s.id for s in info.slots if s.writable]


@pytest.mark.parametrize("product", ["FIIO K19", "FIIO K17", "FIIO K17 R2R", "FIIO K15", "FIIO KG13"])
def test_models_with_another_usb_protocol_are_not_offered(product):
    assert not usb(product).supported


def test_nothing_is_saved_with_the_factory_reset_command():
    assert {m.save_cmd for m in fiio.MODELS} == {0x19} and set(fiio._SAVE_CMDS.values()) == {0x19}
    assert not [e["name"] for e in CATALOGUE if e.get("save") == "v2"]
    wire = Wire()
    with pytest.raises(DeviceUnsupported):
        fiio.FiioDriver(usb("FIIO BTR17", 0x0088), wire)._set(0x21, b"\xa0")
    assert wire.sent == []


@pytest.mark.parametrize("product, pid, count", [
    ("FIIO BT11", 0x4032, 3), ("FIIO Air Link", 0x4033, 3), ("SNOWSKY MAGE", 0x7F01, 3), ("FIIO FG3", 0x7F01, 3),
    ("FIIO LS-TC2", 0x7F01, 1), ("FIIO DSP Audio", 0x7F01, 1), ("JadeAudio Trustblu", 0x7F01, 10)])
def test_usb_user_slots_are_the_makers(product, pid, count):
    assert users(usb(product, pid)) == list(range(160, 160 + count))
    for e in CATALOGUE:
        if e["family"] == "fiio" and e["pid"] == pid:
            assert e["slots"] == count


@pytest.mark.parametrize("product", ["FIIO BT11", "FIIO Air Link"])
def test_bt11_and_air_link_only_have_an_eq_in_one_usb_mode(product):
    assert not usb(product).supported


@pytest.mark.parametrize("product, pid", [
    ("FIIO BTR19", 0x7F01), ("FIIO QX11", 0x0130), ("FIIO FP3", 0x7F01), ("FIIO FX17", 0x7F01), ("FIIO FX25", 0x7F01),
    ("FIIO LS-TC2", 0x7F01), ("FIIO OAK NANO", 0x4016), ("FIIO BT11", 0x4032), ("FIIO Air Link", 0x4033),
    ("JadeAudio Trustblu", 0x7F01), ("FIIO FG3", 0x7F01), ("FIIO GAME ENGINE", 0x7F01),
    ("FIIO GAME ENGINE MINI", 0x7F01), ("FIIO JD1 GAMING", 0x7F01)])
def test_no_off_slot_is_made_up(product, pid):
    assert usb(product, pid).disabled_slot is None
    assert all(e.get("off") is None for e in CATALOGUE if e["family"] == "fiio" and e["pid"] == pid)


@pytest.mark.parametrize("product", ["FIIO FG3", "FIIO GAME ENGINE", "FIIO GAME ENGINE MINI", "FIIO JD1 GAMING"])
def test_presets_with_other_ids_are_not_listed_under_wrong_ones(product):
    assert all(s.writable for s in usb(product).slots)


@pytest.mark.parametrize("product", ["FIIO FP3", "FIIO FX17", "FIIO FX25", "FIIO LS-TC2", "FIIO OAK NANO"])
def test_eight_band_models(product):
    assert usb(product).profile.max_bands == 8


def test_more_bands_than_expected_are_never_cut_off():
    from squigmatch.hwpeq.fiio import CMD_COUNT, CMD_SLOT, crc8_maxim

    def answer(p):
        body = {CMD_SLOT: b"\xa0", CMD_COUNT: b"\x0a"}.get(p[4])
        if p[0] != 0xBB or body is None:
            return []
        head = bytes([0xBB, 0x0B, 0, 0, p[4], len(body)]) + body
        return [head + bytes([crc8_maxim(head), 0xEE])]
    with pytest.raises(DeviceProtocolError):
        fiio.FiioDriver(usb("FIIO FP3"), Wire(answer), sleep=lambda _s: None, timeout_ms=1).read_eq()


def test_usb_q_stays_inside_what_the_makers_app_sends():
    for m in fiio.MODELS:
        if not m.blocked:
            assert m.q == (0.25, 8.0), m.name
    for e in CATALOGUE:
        if e["family"] != "fiio":
            continue
        quirks = e.get("quirks", {})
        for rng, scale in ((e["q"], quirks.get("peak_q_scale", 1)),
                           (e.get("shelf_q", e["q"]), quirks.get("shelf_q_scale", 1))):
            assert 0.25 <= rng[0] * scale and rng[1] * scale <= 8.0, e["name"]


@pytest.mark.parametrize("product, pid, pause", [
    ("FIIO BTR17", 0x0088, 0.1), ("FIIO QX13", 0x0128, 0.1), ("FIIO BTR13", 0x7F01, 0.1), ("FIIO KA17", 0x0093, 0.2),
    ("FIIO BR15 R2R", 0x7F01, 0.2), ("FIIO AIR AMP", 0x7F01, 0.2), ("FIIO BT11", 0x4032, 0.3)])
def test_usb_writes_are_spaced_like_the_makers(product, pid, pause):
    assert usb(product, pid).params["write_pacing_s"] == pause


def test_listed_usb_models_are_spaced_like_the_makers():
    for e in CATALOGUE:
        if e["family"] == "fiio":
            m = fiio.from_spec(__import__("squigmatch.hwpeq.devspec", fromlist=["x"]).parse_spec(e), e)
            assert max(m.write_pacing_s, e.get("quirks", {}).get("write_pacing_ms", 0) / 1000) >= 0.1, e["name"]


@pytest.mark.parametrize("product, wait", [("FIIO BTR15", 1.0), ("FIIO BTR19", 1.0), ("FIIO BTR25", 1.0), ("FIIO BTR17", 1.0)])
def test_a_slot_change_gets_the_time_it_needs(product, wait):
    slept = []
    info = usb(product)
    fiio.FiioDriver(info, Wire(), sleep=slept.append).select_slot(users(info)[0])
    assert max(slept) == wait


def test_ka15_pregain_range_is_the_makers():
    e = next(e for e in CATALOGUE if e["name"] == "FiiO KA15")
    assert e["preamp"] == [-12, 12]


# ---------------------------------------------------------------- Moondrop Bluetooth
@pytest.mark.parametrize("name", ["Nicole Reeyn", "MOONDROP MM3A", "MOONDROP EDGE 2"])
def test_chip_is_the_one_in_the_makers_product_list(name):
    assert bt(name).params["chip"] == "bluetrum"
