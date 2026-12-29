"""Faults fixed in 9.1.4: the wrong save command, models that got the wrong protocol, and devices that restart."""
import dataclasses

import pytest

from squigmatch import squig
from squigmatch.hwpeq import fiio, ktmicro, service, transport, walkplay
from squigmatch.hwpeq.driver import driver_for
from squigmatch.hwpeq.model import DeviceError, DeviceRestarting, DeviceUnsupported, HwBand, HwEq
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from tests.hwpeq_sim import SimFiio, candidate
from tests.hwpeq_sim_more import SimKt, kt_candidate, wp_candidate

EQ = HwEq((HwBand("PK", 200.0, 2.0, 1.0),), 0.0)
RESET_TO_FACTORY = 0x21   # in FiiO's own web app 0x21 is the factory reset and 0x19 the save


@pytest.fixture(autouse=True)
def config_dir(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)


# ------------------------------------------------------------------ FiiO
def test_btr17_saves_with_the_save_command_and_never_the_factory_reset():
    info = identify(candidate(pid=0x0088, product="FIIO BTR17"))
    tr = FakeTransport(SimFiio(active=160))
    fiio.FiioDriver(info, tr, sleep=lambda s: None).write_eq(EQ, 161)
    cmds = [w[1][4] for w in tr.writes]
    assert 0x19 in cmds and RESET_TO_FACTORY not in cmds


def test_a_device_list_from_before_914_cannot_bring_the_factory_reset_back():
    m = fiio.from_catalogue({"vid": 0x2972, "pid": 0x0088, "name": "FiiO BTR17", "users": "USERS_B", "save": "v2"})
    assert m.save_cmd == 0x19


@pytest.mark.parametrize("product", ["FiiO K17", "FiiO K17 R2R", "FiiO K19"])
def test_k17_and_k19_are_listed_but_not_written(product):
    info = identify(candidate(pid=0x9999, product=product))
    assert not info.supported and "another protocol" in info.note
    with pytest.raises(DeviceUnsupported):
        driver_for(info, FakeTransport())


def test_bt11_uses_the_makers_three_user_slots():
    info = identify(candidate(pid=0x4032, product="FIIO BT11"))
    assert [s.id for s in info.slots if s.writable] == [160, 161, 162] and info.disabled_slot is None


# ------------------------------------------------------------------ wrong or unproven protocol
@pytest.mark.parametrize("pid", [0x2011, 0x20E4, 0x2345])
def test_walkplay_schemes_17_and_19_are_not_written(pid):
    info = identify(wp_candidate(0x3302, pid, ""))
    assert not info.supported and "another protocol" in info.note


def test_a_device_list_cannot_switch_schemes_17_and_19_back_on():
    for no in (17, 19):
        with pytest.raises(ValueError, match="scheme"):
            walkplay.from_catalogue({"vid": 0x3302, "pid": 0x2011, "name": "X", "scheme": no})


@pytest.mark.parametrize("product", ["", "TANCHJIM ONE DSP", "Kiwi Ears Allegro Pro"])
def test_unnamed_0111_devices_are_not_written(product):
    info = identify(kt_candidate(0x0111, product))
    assert not info.supported and "frequencies" in info.note


# ------------------------------------------------------------------ devices that restart after a save
class Restarting(FakeTransport):
    """A KT Micro dongle as measured on real ones: the save takes it off USB, and only a new connection answers."""

    def __init__(self, sim, comes_back=True):
        super().__init__(sim)
        self.gone, self.comes_back, self.reopened = False, comes_back, 0

    def write(self, rid, payload):
        if self.gone:
            raise DeviceError("Writing to the device failed.")
        super().write(rid, payload)
        self.gone = payload[4] == ktmicro.OP_SAVE

    def read(self, timeout_ms):
        if self.gone:
            raise DeviceError("Reading from the device failed.")
        return super().read(timeout_ms)

    def reopen(self, timeout_ms):
        self.reopened += 1
        if self.comes_back:
            self.gone = False
            self.inbox.clear()
        return self.comes_back


def kt(cand, sim_type=SimKt, **kw):
    info = identify(cand)
    sim = sim_type(info.params["model"])
    tr = Restarting(sim, **kw)
    return ktmicro.KtMicroDriver(info, tr, sleep=lambda s: None, timeout_ms=1), sim, tr


KT_MODELS = [kt_candidate(0x0111, "KT02H20 HIFI Audio"), kt_candidate(0x0111, "Kiwi Ears-Allegro Mini"),
             kt_candidate(0x0113, "Chu2 DSP"), dataclasses.replace(kt_candidate(0x20E3, "AD1"), vid=0x3302),
             kt_candidate(0x1112, "Tanchjim Bunny")]


@pytest.mark.parametrize("cand", KT_MODELS, ids=lambda c: c.product)
def test_a_write_is_read_back_on_the_new_connection(cand):
    d, sim, tr = kt(cand)
    res = service.write_with_backup(d, d.info, EQ, 3)
    assert res["verified"] and sim.commits == 1 and tr.reopened == 1


def test_undo_works_on_a_device_that_restarts():
    d, sim, tr = kt(KT_MODELS[0])
    d.write_eq(HwEq((HwBand("PK", 500.0, 4.0, 1.5),), 0.0), 3)
    service.write_with_backup(d, d.info, EQ, 3)
    assert service.restore_last_backup(d, d.info)["verified"]
    assert d.read_eq().bands[0].fc == 500.0


def test_a_device_that_does_not_come_back_says_the_eq_was_saved():
    d, sim, tr = kt(KT_MODELS[0], comes_back=False)
    with pytest.raises(match="saved") as e:
        service.write_with_backup(d, d.info, EQ, 3)
    assert "Read it again" in str(e.value) and sim.commits == 1


def test_an_eq_the_device_did_not_take_is_never_saved():
    class Deaf(SimKt):
        def __call__(self, rid, p):
            return [] if p[4] == ktmicro.OP_WRITE and p[0] == 0x26 else super().__call__(rid, p)
    d, sim, tr = kt(KT_MODELS[0], Deaf)
    with pytest.raises(DeviceError, match="band 1"):
        d.write_eq(EQ, 3)
    assert sim.commits == 0


class FakeHid:
    """The hidapi module: open_path works again only after `down` failed tries."""

    def __init__(self):
        self.down, self.opened = 0, []

    def device(self):
        hid = self

        class Dev:
            def open_path(self, path):
                if hid.down:
                    hid.down -= 1
                    raise OSError("open failed")
                hid.opened.append(path)

            def close(self):
                pass
        return Dev()


def test_the_usb_connection_opens_again_once_the_device_is_back(monkeypatch):
    hid = FakeHid()
    monkeypatch.setitem(__import__("sys").modules, "hid", hid)
    monkeypatch.setattr(transport.time, "sleep", lambda s: None)
    tr = transport.HidapiTransport(b"path")
    hid.down = 3
    assert tr.reopen(5000) is True
    assert hid.opened == [b"path", b"path"]


def test_the_usb_connection_gives_up_in_time(monkeypatch):
    hid = FakeHid()
    monkeypatch.setitem(__import__("sys").modules, "hid", hid)
    monkeypatch.setattr(transport.time, "sleep", lambda s: None)
    tr = transport.HidapiTransport(b"path")
    hid.down = 10 ** 9
    assert tr.reopen(20) is False


def test_the_phone_transport_passes_reopen_on():
    from squigmatch_mobile.bridge import _KotlinTransport

    class Java:
        def reopen(self, ms):
            return ms == 4000
    assert _KotlinTransport(Java()).reopen(4000) is True
    assert _KotlinTransport(object()).reopen(4000) is False
