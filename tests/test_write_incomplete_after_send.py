"""Once a packet that changes the device has been sent, a refusal from it can't read as "nothing was written"."""
import pytest

from squigmatch import squig
from squigmatch.hwpeq import gaia1, service
from squigmatch.hwpeq.model import DeviceUnsupported, HwBand, HwEq
from squigmatch.hwpeq.transport import FakeTransport

from tests.test_hwpeq_gaia import RETRO, SimRetro

EQ = HwEq((HwBand("PK", 100.0, 3.0, 1.0), HwBand("PK", 1000.0, -2.0, 1.0)), -6.0)


@pytest.fixture(autouse=True)
def config_dir(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    return tmp_path


class Refusing(SimRetro):
    """Says "not supported" (status 1) to the `nth` request with command `cmd`, and to all after it."""

    def __init__(self, cmd, nth, **kw):
        super().__init__(**kw)
        self.cmd, self.nth, self.seen = cmd, nth, 0

    def __call__(self, rid, p):
        cmd = (p[2] << 8) | p[3]
        if cmd == self.cmd:
            self.seen += 1
            if self.seen >= self.nth:
                return [(0, bytes([0, 0x0A, (cmd | 0x8000) >> 8, (cmd | 0x8000) & 0xFF, 1]))]
        return super().__call__(rid, p)


def driver(sim):
    return gaia1.GaiaV1Driver(RETRO, FakeTransport(sim), sleep=lambda s: None, timeout_ms=1)


def test_refused_set_part_way_reports_a_partial_write_with_the_backup():
    with pytest.raises(service.WriteIncomplete) as e:
        service.write_with_backup(driver(Refusing(0x021A, 8)), RETRO, EQ, 1)
    assert e.value.code == "write_incomplete" and e.value.data["backup"]
    assert "Nothing was written" not in str(e.value)


def test_refused_read_back_reports_a_partial_write():
    sim = Refusing(0x029A, 10 ** 9)

    def after_first_set(rid, p, inner=sim.__call__):
        if (p[2] << 8 | p[3]) == 0x021A:
            sim.nth = 0
        return inner(rid, p)
    drv = gaia1.GaiaV1Driver(RETRO, FakeTransport(after_first_set), sleep=lambda s: None, timeout_ms=1)
    with pytest.raises(service.WriteIncomplete):
        service.write_with_backup(drv, RETRO, EQ, 1)


def test_refused_set_during_restore_reports_a_partial_restore():
    path = service.write_with_backup(driver(SimRetro()), RETRO, EQ, 1)["backup"]
    with pytest.raises(service.WriteIncomplete) as e:
        service.restore_backup_file(driver(Refusing(0x021A, 8)), RETRO, path)
    assert e.value.code == "restore_incomplete" and e.value.data["backup"] != path


def test_a_refusal_before_anything_is_sent_stays_a_plain_refusal():
    sim = SimRetro()
    with pytest.raises(DeviceUnsupported):
        service.write_with_backup(driver(sim), RETRO, HwEq(EQ.bands, 30.0), 1)
    assert not any(cmd == 0x021A for cmd, _ in sim.log)
