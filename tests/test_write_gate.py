"""The gate between "not started" and "started sending" that a closing app uses (N2)."""
import threading

import pytest

from squigmatch import squig
from squigmatch.hwpeq import service
from squigmatch.hwpeq.driver import driver_for
from squigmatch.hwpeq.model import DeviceError, HwBand, HwEq
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport

from tests.hwpeq_sim import SimFiio, candidate

EQ = HwEq((HwBand("PK", 100.0, 3.0, 1.0),), -3.0)


@pytest.fixture(autouse=True)
def fresh(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(service, "_writes", service._WriteGate())


def fiio(sim):
    info = identify(candidate())
    return driver_for(info, FakeTransport(sim)), info


def test_a_write_reaching_the_device_after_close_sends_no_band():
    sim = SimFiio(pregain=-3.0)
    drv, info = fiio(sim)
    sent = []
    drv.write_eq = lambda eq, slot: sent.append(slot)
    service.close_for_writes()
    with pytest.raises(DeviceError, match="Nothing was written"):
        service.write_with_backup(drv, info, EQ, next(s.id for s in info.slots if s.writable))
    assert not sent and service.wait_for_writes(0)


def test_a_started_call_is_waited_for_until_it_returns_and_may_go_on_sending():
    started, release = threading.Event(), threading.Event()

    def write():
        service.begin_sending()
        started.set()
        release.wait(10)
        service.begin_sending()     # the same call, still running: not refused
        service.call_finished()
    thread = threading.Thread(target=write)
    thread.start()
    assert started.wait(10)
    service.close_for_writes()
    assert not service.wait_for_writes(0.05)
    release.set()
    assert service.wait_for_writes(10)
    thread.join(10)
