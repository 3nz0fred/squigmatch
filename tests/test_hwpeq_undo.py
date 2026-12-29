"""Undo must be able to go back to whatever was read from the device (review-rest-H), on simulated devices."""
import json
from pathlib import Path

import pytest

from squigmatch import squig
from squigmatch.hwpeq import bluetooth, gaia3, service
from squigmatch.hwpeq.gaia3 import FIXED_BANDS, GaiaV3Driver
from squigmatch.hwpeq.ktmicro import KtMicroDriver
from squigmatch.hwpeq.model import DeviceError, DeviceUnsupported, HwBand, HwEq
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from squigmatch_mobile import bridge
from tests.hwpeq_sim import candidate
from tests.hwpeq_sim_more import SimKt
from tests.test_hwpeq_gaia import RETRO, SimBtr, retro

CHU = identify(candidate(vid=0x31B2, pid=0x0113, product="CHU II DSP"))
BTR = gaia3.make_info(bluetooth.key_for("40:ED:98:00:00:01"), "FiiO BTR17", "40:ED:98:00:00:01")
FLAT = HwEq((HwBand("PK", 1000.0, 1.0, 1.0),), -1.0)


@pytest.fixture(autouse=True)
def config_dir(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    return tmp_path


def writes(sim_log):
    return [p for p in sim_log if p[0] == 0x021A]


def test_retro_rounding_just_below_a_limit_is_clamped_on_restore():
    drv, sim = retro(truncate=True)
    assert service.write_with_backup(drv, RETRO, HwEq((HwBand("PK", 20.0, 3.0, 1.0),), -3.0), 1)["verified"]
    res = service.write_with_backup(drv, RETRO, FLAT, 1)     # the backup holds 19.67 Hz
    out = service.restore_backup_file(drv, RETRO, res["backup"])
    assert out["verified"], out["diffs"]
    assert abs(drv.read_eq().bands[0].fc - 20.0) < 0.5


def test_retro_restore_writes_a_type_we_do_not_offer_and_a_value_outside_our_limits():
    drv, sim = retro()
    sim.params.update({(1, 0): 8, (1, 2): 14 * 60})     # a high-pass, +14 dB (ours stop at 12)
    sim.params[(2, 0)] = 4                              # a type code this driver doesn't know
    sim.params[(2, 2)] = 120
    before = dict(sim.params)
    res = service.write_with_backup(drv, RETRO, FLAT, 1)
    out = service.restore_backup_file(drv, RETRO, res["backup"])
    assert out["verified"], out["diffs"]
    assert sim.params == before
    assert drv.restoring is False


def test_an_unknown_code_is_never_sent_by_a_normal_write():
    drv, sim = retro()
    service.write_with_backup(drv, RETRO, HwEq((HwBand("PK", 1000.0, 1.0, 1.0, False, code=4),), 0.0), 1)
    assert sim.params[(1, 0)] == 0


def test_normal_writes_keep_the_limits():
    drv, _ = retro()
    with pytest.raises(DeviceUnsupported):
        service.write_with_backup(drv, RETRO, HwEq((HwBand("PK", 1000.0, 14.0, 1.0),), 0.0), 1)


def test_chu_restore_writes_the_backups_own_values():
    old = (HwBand("LSC", 100.0, 8.0, 0.5),)
    sim = SimKt(CHU.params["model"], bands=old)
    drv = KtMicroDriver(CHU, FakeTransport(sim), sleep=lambda s: None)
    res = service.write_with_backup(drv, CHU, HwEq((HwBand("PK", 1000.0, 1.0, 1.0),), 0.0), 3)
    out = service.restore_backup_file(drv, CHU, res["backup"])
    assert out["verified"], out["diffs"]
    assert drv.read_eq().bands == old


def test_an_eq_that_could_not_be_written_back_is_refused_before_any_write():
    drv, sim = retro()
    sim.params[(1, 3)] = 0xFFFF      # fine to carry
    sim.params[(1, 1)] = 0xFFFF      # 21845 Hz: still carried
    drv.check_restorable(drv.read_eq())
    too_many = SimKt(CHU.params["model"])
    d = KtMicroDriver(CHU, FakeTransport(too_many), sleep=lambda s: None)
    d.read_eq = lambda: HwEq((HwBand("PK", 1000.0, 1.0, 1.0),) * 6, 0.0)
    with pytest.raises(DeviceUnsupported, match="couldn't write back"):
        service.write_with_backup(d, CHU, HwEq((), 0.0), 3)
    assert not [p for p in too_many.log if p[4] != 0x52]
    assert not service.list_backups(CHU)


# ---------------------------------------------------------------------------------------- BTR17 presets
def btr_bridge(monkeypatch, sim):
    monkeypatch.setattr(bluetooth, "identify_bluetooth", lambda name, addr, **kw: BTR)
    t = FakeTransport(sim)
    t._is_python_transport = True
    info = json.dumps({"vid": 0, "pid": 0, "product": "FiiO BTR17", "bt": "spp", "address": "40:ED:98:00:00:01"})
    eq = json.dumps({"preamp": 0, "bands": [{"type": "PK", "fc": f, "gain": 0.0, "q": q, "enabled": True}
                                            for f, q in FIXED_BANDS]})
    return t, info, eq


def test_undo_on_a_btr17_goes_back_to_the_factory_preset(monkeypatch):
    sim = SimBtr(active=1)
    t, info, eq = btr_bridge(monkeypatch, sim)
    res = json.loads(bridge.hw_write(t, info, eq, 0x3F))
    out = json.loads(bridge.hw_restore(t, info, 1, res["backup"]))
    assert sim.active == 1 and out["active"] == 1 and out["warnings"] == []


def test_service_restore_goes_back_to_the_factory_preset():
    sim = SimBtr(active=1)
    drv = GaiaV3Driver(BTR, FakeTransport(sim), sleep=lambda s: None, timeout_ms=1)
    res = service.write_with_backup(drv, BTR, HwEq((), 0.0), 0x3F)
    out = service.restore_backup_file(drv, BTR, res["backup"], then_slot=1)
    assert sim.active == 1 and out["warnings"] == []


def test_a_slot_that_cannot_be_put_back_is_a_warning(monkeypatch):
    sim = SimBtr(active=1)
    t, info, eq = btr_bridge(monkeypatch, sim)
    res = json.loads(bridge.hw_write(t, info, eq, 0x3F))
    out = json.loads(bridge.hw_restore(t, info, 5, res["backup"]))
    assert out["warnings"] and "previous slot" in out["warnings"][0]
    drv = GaiaV3Driver(BTR, t, sleep=lambda s: None, timeout_ms=1)
    assert service.restore_backup_file(drv, BTR, res["backup"], then_slot=5)["warnings"]


# ---------------------------------------------------------------------------------------- Android transport errors
class _JavaIOException(Exception):
    """Chaquopy's java.io.IOException is neither an OSError nor a DeviceError."""


class _Dropped:
    def write(self, *a):
        raise _JavaIOException("The Bluetooth link closed.")

    def read(self, *a):
        raise _JavaIOException("The Bluetooth link closed.")


@pytest.mark.parametrize("call", [lambda t: t.write(0, b"x"), lambda t: t.read(1)])
def test_a_kotlin_transport_exception_becomes_an_oserror(call):
    with pytest.raises(OSError, match="link closed"):
        call(bridge._KotlinTransport(_Dropped()))


def test_btr17_link_lost_before_the_write_says_nothing_was_written():
    drv = GaiaV3Driver(BTR, bridge._KotlinTransport(_Dropped()), sleep=lambda s: None)
    with pytest.raises(DeviceError, match="Nothing was written"):
        drv._check_not_parametric()


# ------------------------------------------------------------------------- which files may be written (check-rest)
def retro_backup(drv, **changes):
    """A backup of the Retro Nano with `changes` to the file (None drops the field)."""
    path = Path(service.write_with_backup(drv, RETRO, FLAT, 1)["backup"])
    data = json.loads(path.read_text(encoding="utf-8"))
    data.update(changes)
    path.write_text(json.dumps({k: v for k, v in data.items() if v is not None}), encoding="utf-8")
    return path


def one_band(gain=1.0, **extra):
    return {"pregain": 0.0, "bands": [{"type": "PK", "fc": 1000.0, "gain": gain, "q": 1.0, **extra}]}


def test_a_backup_of_another_device_is_refused_before_anything_is_sent():
    drv, sim = retro()
    path = retro_backup(drv, device="bt:other", eq=one_band(40.0))
    before, sent = dict(sim.params), len(sim.log)
    with pytest.raises(service.BadBackup, match="another device"):
        service.restore_backup_file(drv, RETRO, path)
    assert sim.params == before and len(sim.log) == sent


def test_the_last_backup_skips_files_of_another_device():
    drv, _ = retro()
    own = retro_backup(drv)
    foreign = own.with_name("99999999-" + own.name)     # sorts newest
    foreign.write_text(own.read_text(encoding="utf-8").replace(RETRO.key, "bt:other"), encoding="utf-8")
    assert service.restore_last_backup(drv, RETRO)["restored"] == str(own)


def test_a_backup_without_a_device_is_restored_within_our_limits():
    drv, sim = retro()
    out = service.restore_backup_file(drv, RETRO, retro_backup(drv, device=None, eq=one_band(3.0, code=4)))
    assert out["verified"], out["diffs"]
    assert sim.params[(1, 0)] != 4      # a raw type code only goes back with a backup of this device
    path = retro_backup(drv, device=None, eq=one_band(40.0))
    before = dict(sim.params)
    with pytest.raises(DeviceUnsupported, match="outside"):
        service.restore_backup_file(drv, RETRO, path)
    assert sim.params == before and drv.restoring is False


@pytest.mark.parametrize("code", [99999, -1, float("inf")])
def test_a_type_code_that_does_not_fit_is_a_bad_backup(code):
    drv, sim = retro()
    path = retro_backup(drv, eq=one_band(code=code))
    sent = len(sim.log)
    with pytest.raises(service.BadBackup):
        service.restore_backup_file(drv, RETRO, path)
    assert len(sim.log) == sent


@pytest.mark.parametrize("stored", [-13.0, 13.0])
def test_a_pregain_one_whole_step_outside_our_limit_goes_back_as_it_was(stored):
    ka15 = identify(candidate())
    assert service.pregain_step(ka15) == 1.0 and ka15.pregain_range == (-12.0, 12.0)
    assert service._settle(HwEq((), stored), ka15).pregain == stored
