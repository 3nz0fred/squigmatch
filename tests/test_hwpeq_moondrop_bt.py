"""Moondrop Bluetooth: what is sent, and when a write counts as done. All on a simulated device."""
import struct

import pytest

from squigmatch.hwpeq import bluetooth, gaia3, moondrop_bt, service
from squigmatch.hwpeq.model import DeviceError, DeviceProtocolError, DeviceUnsupported, HwBand, HwEq

GET_SLOT, SET_SLOT, GET_EQ, SET_EQ = 0x0A02, 0x0A03, 0x0A05, 0x0A06
CUSTOM = 0x3F
NEW = HwEq((HwBand("PK", 100.0, 3.0, 1.0), HwBand("PK", 3000.0, -2.5, 2.0)), -3.0)
TABLES = {5: (20, 110, 630, 3560, 20000), 10: (25, 53, 112, 238, 505, 1070, 2268, 4807, 10190, 20000)}


@pytest.fixture(autouse=True)
def _home(tmp_path, monkeypatch):
    from squigmatch import squig
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path / "squigmatch-test")


class Sim:
    """`silent`: applies a write without answering. `ignore`: answers but keeps the old EQ. `late`: EQ reads that still
    show the old EQ after a write. `stub`: the dummy EQ answer of the first Space Travel. `refuse`: commands it refuses.
    `on_read(sim, n)` runs before the n-th EQ read."""

    def __init__(self, bands=10, slot=CUSTOM, silent=False, ignore=False, late=0, stub=False, refuse=(), on_read=None,
                 nudge=0):
        self.bands = [struct.pack(">HHBh", f, 2867, 0, 0) for f in TABLES[bands]]
        self.pre, self.slot, self.queue, self.sent = -150, slot, [], []
        self.silent, self.ignore, self.late, self.stub, self.refuse = silent, ignore, late, stub, refuse
        self.on_read, self.nudge, self.reads, self.old, self.stale = on_read, nudge, 0, None, 0

    def write(self, _rid, data):
        _v, cmd, p = gaia3.parse_frame(data)
        self.sent.append((cmd, p))
        if cmd in self.refuse:
            return self._reply(cmd | 0x0180, b"\x05")
        if cmd == GET_SLOT:
            self._reply(cmd | 0x0100, bytes([self.slot]))
        elif cmd == SET_SLOT:
            assert len(p) == 1, "an empty select means factory"
            self.slot = p[0]
            self._reply(cmd | 0x0100, b"\x01")
            self._reply(0x0A81, p)
        elif cmd == GET_EQ:
            self.reads += 1
            if self.on_read:
                self.on_read(self, self.reads)
            if self.stub:
                return self._reply(cmd | 0x0100, bytes([p[0], 1]) + bytes(7))
            bands, pre = self.bands, self.pre
            if self.stale:
                self.stale -= 1
                bands, pre = self.old
            last = min(p[1], len(bands) - 1)
            self._reply(cmd | 0x0100, bytes([p[0], last]) + struct.pack(">h", pre) + b"".join(bands[p[0]:last + 1]))
        elif cmd == SET_EQ:
            if not self.ignore:
                if not self.stale:
                    self.old, self.stale = (list(self.bands), self.pre), self.late
                self.pre = struct.unpack(">h", p[2:4])[0]
                for i in range(p[0], p[1] + 1):
                    at = 4 + 7 * (i - p[0])
                    f, q, t, g = struct.unpack(">HHBh", p[at:at + 7])
                    self.bands[i] = struct.pack(">HHBh", f + self.nudge, q, t, g)
            if not self.silent:
                self._reply(cmd | 0x0100, b"")

    def _reply(self, cmd, payload):
        self.queue.append(gaia3.frame(cmd, payload, version=4))

    def read(self, _timeout):
        return (0, self.queue.pop(0)) if self.queue else None

    def close(self):
        pass

    def cmds(self, *which):
        return [(c, p) for c, p in self.sent if c in which]


def setup(name="MOONDROP MIRAGE", **kw):
    info = bluetooth.identify_bluetooth(name, "40:ED:98:00:00:01")
    sim = Sim(bands=info.profile.max_bands or 5, **kw)
    return info, sim, moondrop_bt.MoondropBtDriver(info, sim, sleep=lambda _s: None, timeout_ms=1)


# ------------------------------------------------------------------------------------------- silent writes
@pytest.mark.parametrize("name", ["MOONDROP U.C.T.S.", "MOONDROP Ultrasonic", "MOONDROP EVO 2"])
def test_a_write_that_gets_no_answer_is_judged_by_reading_it_back(name):
    info, sim, d = setup(name, silent=True)
    out = service.write_with_backup(d, info, NEW, CUSTOM)
    assert out["verified"], out["diffs"]
    ranges = [tuple(p[:2]) for _c, p in sim.cmds(SET_EQ)]
    assert ranges == ([(0, 6), (7, 9)] if info.profile.max_bands == 10 else [(0, 4)])     # each part once, all of them


def test_a_write_is_never_sent_twice():
    info, sim, d = setup("MOONDROP U.C.T.S.", silent=True, ignore=True)
    assert not service.write_with_backup(d, info, NEW, CUSTOM)["verified"]
    assert len(sim.cmds(SET_EQ)) == 1


def test_an_ignored_write_is_reported_although_it_was_answered():
    info, _sim, d = setup(ignore=True)
    out = service.write_with_backup(d, info, NEW, CUSTOM)
    assert not out["verified"] and any("band 1" in x for x in out["diffs"])


def test_the_read_back_waits_for_a_slow_device():
    info, sim, d = setup("MOONDROP Ultrasonic", silent=True, late=2)
    assert service.write_with_backup(d, info, NEW, CUSTOM)["verified"]
    assert len(sim.cmds(SET_EQ)) == 1


def test_a_refused_write_is_an_error():
    info, _sim, d = setup(refuse=(SET_EQ,))
    with pytest.raises(DeviceError, match="refused"):
        service.write_with_backup(d, info, NEW, CUSTOM)


@pytest.mark.parametrize("name,ok", [("MOONDROP MIRAGE", False), ("MOONDROP Sparxie", False),
                                     ("MOONDROP U.C.T.S.", False), ("MOONDROP Ultrasonic", False),
                                     ("MOONDROP Space Travel 2", True)])
def test_models_known_to_store_exactly_what_they_get_must_read_back_exactly(name, ok):
    """1 Hz off is inside the usual tolerance; on these four it means the write isn't what is stored."""
    info, _sim, d = setup(name, nudge=1)
    out = service.write_with_backup(d, info, HwEq((HwBand("PK", 3000.0, 2.0, 1.0),), -2.0), CUSTOM)
    assert out["verified"] is ok, out["diffs"]


# ------------------------------------------------------------------------------------------- the closed list
@pytest.mark.parametrize("cmd,payload", [
    (SET_SLOT, b""), (SET_SLOT, b"\x00"), (SET_SLOT, b"\x01"), (SET_SLOT, b"\x3f\x00"), (0x2004, b""), (0x2007, b""),
    (0x4002, b""), (0x0A07, b"\x00"), (SET_EQ, b""), (SET_EQ, bytes([0, 9, 0, 0])), (SET_EQ, bytes([5, 4]) + bytes(9)),
    (SET_EQ, bytes([7, 10]) + bytes(2 + 28)), (SET_EQ, bytes([0, 0]) + bytes(7)), (GET_EQ, b""), (GET_EQ, b"\x00\x0a"),
])
def test_nothing_outside_the_closed_list_is_sent(cmd, payload):
    _info, sim, d = setup()
    with pytest.raises(DeviceUnsupported, match="never sends"):
        d._request(cmd, payload)
    assert sim.sent == []


def test_switching_the_eq_off_is_not_offered():
    info, sim, d = setup()
    assert info.disabled_slot is None and info.params["can_disable"] is False
    for call in (lambda: d.set_enabled(False), lambda: d.select_slot(0)):
        with pytest.raises(DeviceUnsupported):
            call()
    assert sim.sent == []
    d.set_enabled(True)
    assert sim.cmds(SET_SLOT) == [(SET_SLOT, b"\x3f")]


# ------------------------------------------------------------------------------------------- presets and the backup
def test_custom_is_selected_and_confirmed_before_a_write():
    info, sim, d = setup(slot=2)
    assert service.write_with_backup(d, info, NEW, CUSTOM)["verified"]
    first_write = next(i for i, (c, _p) in enumerate(sim.sent) if c == SET_EQ)
    assert (SET_SLOT, b"\x3f") in sim.sent[:first_write] and sim.slot == CUSTOM


def test_a_device_that_does_not_switch_to_custom_is_left_alone():
    info, sim, d = setup(slot=2)
    real = sim.write

    def stuck(rid, data):
        real(rid, data)
        sim.slot = 2
    sim.write = stuck
    with pytest.raises(DeviceError, match="Custom"):
        service.write_with_backup(d, info, NEW, CUSTOM)
    assert not sim.cmds(SET_EQ)


@pytest.mark.parametrize("change", ["preset", "eq"])
def test_an_eq_changed_after_the_backup_is_not_overwritten(change):
    def on_read(sim, n):
        if n == 1:      # the backup's read: the change comes right after it
            old = list(sim.bands)
            sim._after = old
        elif n == 2 and change == "eq":
            sim.bands[0] = struct.pack(">HHBh", 60, 4096, 0, 120)
    info, sim, d = setup(on_read=on_read)
    if change == "preset":
        check = d.check_current

        def and_then(current):
            check(current)
            sim.slot = 3
        d.check_current = and_then
    with pytest.raises(DeviceUnsupported, match="changed while"):
        service.write_with_backup(d, info, NEW, CUSTOM)
    assert not sim.cmds(SET_EQ)
    assert sim.slot == (3 if change == "preset" else CUSTOM)        # a preset picked since then stays
    assert not list(service.backup_dir(info).glob("*.json"))       # that backup can't be trusted


def test_an_eq_outside_the_limits_is_refused_before_a_preset_is_left():
    info, sim, d = setup(slot=2)
    with pytest.raises(DeviceUnsupported):
        service.write_with_backup(d, info, HwEq((HwBand("PK", 100.0, 20.0, 1.0),), 0.0), CUSTOM)
    assert sim.slot == 2 and not sim.cmds(SET_SLOT, SET_EQ)


def test_reading_custom_does_not_switch_away_from_a_preset():
    info, sim, d = setup(slot=2)
    out = service.read_slot_eq(d, info, CUSTOM)
    assert out["slot"] == 2 and out["eqs"] == {} and sim.slot == 2 and not sim.cmds(SET_SLOT)


def test_undo_writes_the_old_eq_back():
    info, sim, d = setup("MOONDROP U.C.T.S.", silent=True)
    before = (list(sim.bands), sim.pre)
    path = service.write_with_backup(d, info, NEW, CUSTOM)["backup"]
    assert sim.bands != before[0]
    assert service.restore_backup_file(d, info, path)["verified"]
    assert [struct.unpack(">HHBh", b)[::3] for b in sim.bands] == [struct.unpack(">HHBh", b)[::3] for b in before[0]]
    assert sim.pre == before[1]


# ------------------------------------------------------------------------------------------- models
def test_the_first_space_travel_is_not_offered():
    """It answers an EQ read with the same dummy every time, so there is nothing to back up or check."""
    for name in ("MOONDROP SPACE TRAVEL", "Space Travel"):
        info = bluetooth.identify_bluetooth(name, "40:ED:98:00:00:02")
        assert info is not None and not info.supported and "read" in info.note
    for name in ("MOONDROP Space Travel 2", "SPACE TRAVEL 2 ULTRA", "PANDAER Space Travel 2"):
        assert bluetooth.identify_bluetooth(name, "40:ED:98:00:00:02").supported


@pytest.mark.parametrize("name", ["MOONDROP Space Travel 2", "MOONDROP EVO 2"])
def test_a_dummy_eq_answer_stops_a_write(name):
    info, sim, d = setup(name, stub=True)
    with pytest.raises(DeviceError):
        service.write_with_backup(d, info, NEW, CUSTOM)
    assert not sim.cmds(SET_EQ)


def test_an_all_zero_eq_is_not_taken_for_real():
    info, sim, d = setup("MOONDROP U.C.T.S.")
    sim.bands = [bytes(7)] * 5
    with pytest.raises(DeviceProtocolError):
        d.read_eq()


def test_a_reply_for_other_bands_is_not_used():
    info, sim, d = setup()
    sim.write = lambda _r, _d: sim._reply(GET_EQ | 0x0100, bytes([3, 9, 0, 0]) + b"".join(sim.bands[3:]))
    with pytest.raises(DeviceProtocolError):
        d.read_eq()


def test_evo_2_boost_limit():
    p = bluetooth.identify_bluetooth("Moondrop EVO 2", "40:ED:98:00:00:03").profile
    assert (p.gain_min, p.gain_max, p.max_bands) == (-12.0, 3.0, 10)


def test_only_what_squigmatch_wrote_to_a_real_one_is_called_tested():
    tested = {m[0] for m in moondrop_bt.TWS_MODELS
              if bluetooth.identify_bluetooth("MOONDROP " + m[0], "40:ED:98:00:00:03").profile.verified}
    assert tested == {"MIRAGE", "SPARXIE"}
