"""What must hold for every Bluetooth and Moondrop driver before a write: the backup is the whole EQ, and Undo can write
it back. All on simulated devices."""
import json
import struct
from pathlib import Path

import pytest

from squigmatch.hwpeq import bluetooth, bt_windows, devspec, fiio_bt, moondrop, moondrop_bt, qudelix, registry, service
from squigmatch.hwpeq.model import DeviceError, DeviceUnsupported, HwBand, HwEq
from tests.test_hwpeq_moondrop_v4 import _cand

BTR17 = bluetooth.identify_bluetooth("FIIO BTR17", "40:ED:98:00:00:01")
NEW = HwEq(tuple(HwBand("PK", 1000.0, 1.0, 1.0) for _ in range(10)), -1.0)


@pytest.fixture(autouse=True)
def _home(tmp_path, monkeypatch):
    from squigmatch import squig
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path / "squigmatch-test")


class SimBtr17:
    """`lose`: the bands whose reply never arrives, `lose_times` reads long. `mute_pregain`: no pre-gain reply."""

    def __init__(self, q=1.0, pregain=-6.0, code=0, lose=(), lose_times=99, mute_pregain=0):
        self.slot, self.on, self.queue, self.band_writes = 160, 1, [], 0
        self.bands = {i: struct.pack(">hHHB", 30, 100 * (i + 1), round(q * 100), code) for i in range(10)}
        self.pregain = round(pregain * 10)
        self.lose, self.lose_times, self.mute_pregain = lose, lose_times, mute_pregain

    def write(self, _rid, frame):
        cmd, data = fiio_bt.decode_frame(frame, cmd_bytes=3)

        def reply(payload):
            self.queue.append(fiio_bt.encode_frame(cmd, payload, cmd_bytes=3))
        if cmd == fiio_bt.CMD3_GET_ENABLE:
            reply(bytes([self.on]))
        elif cmd == fiio_bt.CMD3_GET_SLOT:
            reply(bytes([self.slot]))
        elif cmd == fiio_bt.CMD3_GET_BANDS:
            lost = self.lose if self.lose_times > 0 else ()
            self.lose_times -= 1
            for i in range(10):
                if i not in lost:
                    reply(bytes([i, i]) + self.bands[i])
        elif cmd == fiio_bt.CMD3_GET_PREGAIN:
            if self.mute_pregain > 0:
                self.mute_pregain -= 1
            else:
                reply(struct.pack(">h", self.pregain))
        elif cmd == fiio_bt.CMD3_SET_ENABLE:
            self.on = data[0]
        elif cmd == fiio_bt.CMD3_SET_SLOT:
            self.slot = data[0]
        elif cmd == fiio_bt.CMD3_SET_BAND:
            self.band_writes += 1
            self.bands[data[0]] = bytes(data[2:9])
        elif cmd == fiio_bt.CMD3_SET_PREGAIN:
            self.pregain = struct.unpack(">h", data)[0]

    def read(self, _timeout_ms):
        return (0, self.queue.pop(0)) if self.queue else None


def btr17(sim):
    return fiio_bt.FiioBtDriver(BTR17, sim, sleep=lambda _s: None, timeout_ms=1)


@pytest.mark.parametrize("sim", [SimBtr17(lose=(3,)), SimBtr17(mute_pregain=99)], ids=["band", "pre-gain"])
def test_a_lost_reply_never_becomes_a_backup(sim):
    before = dict(sim.bands), sim.pregain
    with pytest.raises(DeviceError):
        service.write_with_backup(btr17(sim), BTR17, NEW, 160)
    assert (sim.bands, sim.pregain) == before and sim.band_writes == 0
    assert service.list_backups(BTR17) == []


def test_a_reply_lost_once_is_asked_for_again():
    eq = btr17(SimBtr17(lose=(3,), lose_times=1, mute_pregain=1)).read_eq()
    assert [b.fc for b in eq.bands] == [100.0 * (i + 1) for i in range(10)] and eq.pregain == -6.0


@pytest.mark.parametrize("held", [dict(q=0.2), dict(q=12.0), dict(pregain=-30.0), dict(code=9)],
                         ids=["low Q", "high Q", "pre-gain", "unknown filter type"])
def test_undo_puts_back_what_is_outside_our_own_limits(held):
    sim = SimBtr17(**held)
    before = dict(sim.bands), sim.pregain
    assert service.write_with_backup(btr17(sim), BTR17, NEW, 160)["verified"]
    assert (sim.bands, sim.pregain) != before
    assert service.restore_last_backup(btr17(sim), BTR17)["verified"]
    assert (sim.bands, sim.pregain) == before


def test_a_new_write_still_keeps_to_the_limits():
    sim = SimBtr17()
    with pytest.raises(DeviceUnsupported):
        service.write_with_backup(btr17(sim), BTR17, HwEq((HwBand("PK", 1000.0, 1.0, 0.1),)), 160)
    assert sim.band_writes == 0


@pytest.mark.parametrize("name,has", [("MOONDROP MIRAGE", True), ("MOONDROP Space Travel 2", True),
                                      ("MOONDROP Voyager", False)])
def test_moondrop_offers_a_pregain_only_where_it_is_sent(name, has):
    info = bluetooth.identify_bluetooth(name, "40:ED:98:00:00:02")
    assert (info.pregain_range != (0.0, 0.0)) is has and devspec.has_preamp(info) is has
    assert moondrop_bt.MoondropBtDriver(info, None)._has_pregain_header is has


def test_moondrop_bt_keeps_a_filter_type_it_does_not_know():
    raw = struct.pack(">HHBh", 100, 4096, 5, 60)
    (band,), _pre, _hdr = moondrop_bt.decode_moondrop_bands(bytes(4) + raw)
    assert band.code == 5 and moondrop_bt._pack_band(band) == raw


def test_qudelix_is_shown_and_never_changed():
    for info in (registry.identify(_cand(0x0A12, 0x4007, "Qudelix-5K")), registry.identify(_cand(0x1FC9, 0x7110, "Qudelix-T71")),
                 bluetooth.identify_bluetooth("Qudelix-5K", "40:ED:98:00:00:01")):
        assert info.supported and not any(s.writable for s in info.slots)
        with pytest.raises(DeviceUnsupported):
            qudelix.QudelixDriver(info, None).write_eq(NEW, info.slots[0].id)


@pytest.mark.parametrize("vid,pid", [(0x0A12, 0x4004), (0x0A12, 0x4003), (0x1FC9, 0x7100)])
def test_another_product_with_the_chip_makers_id_is_not_a_qudelix(vid, pid):
    assert registry.identify(_cand(vid, pid, "USB Headset")).family != "qudelix"


def test_the_device_list_agrees_with_the_built_in_moondrop_models():
    """The downloaded list wins over the built-in table, so a difference would silently undo a correction."""
    path = Path(__file__).parents[1] / "devices" / "catalogue-v2.json"
    entries = [e for e in json.loads(path.read_text("utf-8"))["devices"] if e["family"] == "moondrop"]
    assert len(entries) == len(moondrop.MODELS)
    for e in entries:
        m = moondrop.BY_VP[(e["vid"], e["pid"])]
        assert (e["peq_index"], tuple(e["gain"]), e["bands"], e["mode"], tuple(e["preamp"])) == (
            m.peq_index, m.gain, m.bands, m.mode, m.preamp), m.name


class SimMoondrop:
    """Answers like a Moondrop USB device. `mute`: commands it never answers. `flash` is what survives unplugging."""

    def __init__(self, info, mute=()):
        self.n, self.off = info.profile.max_bands, 27 if info.params["mode"] == "v2" else 7 + info.params["payload_offset"]
        self.bands = {i: struct.pack("<HhhB", 100 * (i + 1), 256, 512, 2) for i in range(self.n)}
        self.pregain, self.active, self.flash, self.mute, self.queue, self.sent = -600, 3, None, mute, [], []

    def write(self, _rid, p):
        op, cmd, body = p[0], p[1], bytes(p[3:])
        self.sent.append((op, cmd))
        if op == moondrop.OP_READ:
            if cmd in self.mute:
                return
            data = {moondrop.CMD_EQ_ACTIVE: bytes([self.active]), moondrop.CMD_PRE_GAIN: struct.pack("<h", self.pregain)}
            if cmd == moondrop.CMD_EQ_UPDATE:
                self.queue.append(bytes([op, cmd]).ljust(self.off, b"\0") + self.bands[body[1]])
            else:
                self.queue.append(bytes([op, cmd, 0]) + data[cmd] + bytes(4))
        elif cmd == moondrop.CMD_EQ_UPDATE:
            self.bands[body[1]] = body[self.off - 3:self.off + 4]
        elif cmd == moondrop.CMD_PRE_GAIN:
            self.pregain = struct.unpack_from("<h", body)[0]
        elif cmd == moondrop.CMD_EQ_ACTIVE:
            self.active = body[0]
        elif cmd == moondrop.CMD_EQ_SAVE_FLASH:
            self.flash = dict(self.bands)

    def read(self, _timeout_ms):
        return (0, self.queue.pop(0)) if self.queue else None


@pytest.fixture
def no_waits(monkeypatch):
    monkeypatch.setattr(moondrop.time, "sleep", lambda _s: None)


@pytest.mark.parametrize("model", moondrop.MODELS, ids=lambda m: m.name)
def test_every_moondrop_usb_write_is_kept_and_can_be_undone(model, no_waits):
    info = registry.identify(_cand(model.vid, model.pid, model.tokens[0]))
    sim = SimMoondrop(info)
    before = dict(sim.bands)
    drv = moondrop.MoondropDriver(info, sim)
    pregain = -1.0 if model.has_preamp else 0.0
    assert service.write_with_backup(drv, info, HwEq((HwBand("PK", 1000.0, 1.0, 1.0),), pregain), model.peq_index)["verified"]
    assert sim.flash == sim.bands != before     # still there after unplugging
    assert (moondrop.OP_WRITE, moondrop.CMD_EQ_ACTIVE) in sim.sent or not model.has_index
    if not model.has_index:                     # the maker's app never asks these for a slot
        assert not [c for c in sim.sent if c[1] == moondrop.CMD_EQ_ACTIVE]
    assert service.restore_last_backup(drv, info)["verified"] and sim.bands == before == sim.flash


def test_moondrop_selects_its_slot_first_when_it_does_not_say_which_plays(no_waits):
    info = registry.identify(_cand(0x35D8, 0x011D, "DAWN PRO2"))
    sim = SimMoondrop(info, mute=(moondrop.CMD_EQ_ACTIVE,))
    service.write_with_backup(moondrop.MoondropDriver(info, sim), info, HwEq((HwBand("PK", 1000.0, 1.0, 1.0),)), 7)
    select = sim.sent.index((moondrop.OP_WRITE, moondrop.CMD_EQ_ACTIVE))
    assert select < sim.sent.index((moondrop.OP_READ, moondrop.CMD_EQ_UPDATE))     # so the backup is of slot 7


def test_mm3a_is_quiet_while_its_bands_change(no_waits):
    info = registry.identify(_cand(0x35D8, 0x012E, "MM3A"))
    sim = SimMoondrop(info)
    moondrop.MoondropDriver(info, sim).write_eq(HwEq((HwBand("PK", 1000.0, 6.0, 1.0),), -6.0), 63)
    writes = [c for op, c in sim.sent if op == moondrop.OP_WRITE]
    assert writes[0] == moondrop.CMD_PRE_GAIN and sim.pregain == -1536


def test_legacy_fiio_frames_are_cut_and_joined_by_the_stream():
    one, two = bytes.fromhex("ff010001000a841900"), bytes.fromhex("ff010002000a84350004")
    buf = bytearray(one[:5])
    assert bt_windows.split_frames(buf, (1, 3, 4)) == []
    buf += one[5:] + two
    assert bt_windows.split_frames(buf, (1, 3, 4)) == [one, two] and not buf
