"""plan_fit: the best-effort preview of what a device can really store."""
import pytest

from squigmatch.dsp import PEQFilter
from squigmatch.hwpeq import service
from squigmatch.hwpeq.fiio import FiioDriver
from squigmatch.hwpeq.registry import identify
from squigmatch.hwpeq.transport import FakeTransport
from squigmatch.manual_eq import Band, ManualEq
from tests.hwpeq_sim import SimFiio, candidate

KA15 = identify(candidate())
BTR17 = identify(candidate(pid=0x9999, product="FIIO BTR17"))  # PK / LSC / HSC only

FOURTEEN = [PEQFilter("LSC", 100, 4.0, 0.7), PEQFilter("HSC", 8000, -3.0, 0.7)] + [
    PEQFilter("PK", fc, g, q) for fc, g, q in (
        (60, 2.0, 2.0), (200, -3.0, 1.5), (350, 2.5, 3.0), (600, -2.0, 2.5), (900, 3.0, 4.0), (1500, -3.5, 1.2),
        (2500, 4.0, 2.0), (3500, -2.5, 3.5), (5000, 3.0, 2.5), (7000, -4.0, 3.0), (11000, 3.0, 2.0),
        (14000, -2.0, 1.5))]


def check_with_driver(plan, info):
    """The FiiO driver's own validation: raises DeviceUnsupported if the device would refuse it."""
    d = FiioDriver(info, FakeTransport(SimFiio()), sleep=lambda s: None)
    slot = next(s.id for s in info.slots if s.writable)
    d._check(plan.device, slot)


def test_direct_case_is_exact():
    flt = [PEQFilter("PK", 1000, 3.0, 1.0), PEQFilter("LSC", 100, 2.0, 0.7)]
    plan = service.plan_fit(flt, KA15)
    assert plan.method == "direct" and plan.reasons == [] and plan.exact
    assert plan.rms_db < 0.05 and len(plan.original_db) == len(plan.device_db)
    assert plan.original == flt and plan.original_pregain is None
    assert plan.device == service.fit_for_device(flt, KA15)[0]
    check_with_driver(plan, KA15)


def test_manual_eq_keeps_its_preamp():
    eq = ManualEq([Band("PK", 1000, 3.0, 1.0, True)], -6.0)
    plan = service.plan_fit(eq, KA15)
    assert plan.original_pregain == -6.0 and plan.device.pregain <= -6.0


def test_fourteen_bands_on_a_ten_band_device():
    plan = service.plan_fit(FOURTEEN, KA15)
    assert plan.method in ("refit", "trimmed") and len(plan.device.bands) <= 10
    assert not plan.exact and any("14 bands" in r and "stores 10" in r for r in plan.reasons)
    trimmed_only, _ = service.fit_for_device(FOURTEEN, KA15)
    from squigmatch import dsp
    rms_trim, _, _ = service._compare_curves(dsp.cascade_db(FOURTEEN), dsp.cascade_db(service._hw_filters(trimmed_only)))
    assert plan.rms_db <= rms_trim + 1e-9
    if plan.method == "refit":
        assert plan.rms_db < rms_trim
    check_with_driver(plan, KA15)


def test_unstorable_type_on_a_three_type_device_is_handled():
    flt = [PEQFilter("PK", 1000, 3.0, 1.0), PEQFilter("BP", 2000, 6.0, 2.0), PEQFilter("PK", 100, -2.0, 1.0)]
    plan = service.plan_fit(flt, BTR17)
    assert any("Band 2 is a band-pass filter" in r and "can't store" in r for r in plan.reasons)
    assert plan.method == "refit" and all(b.type in BTR17.types for b in plan.device.bands)
    check_with_driver(plan, BTR17)


def test_out_of_range_gain_names_the_band():
    plan = service.plan_fit([PEQFilter("PK", 500, 2.0, 1.0), PEQFilter("PK", 1000, 15.0, 1.0)], KA15)
    assert any(r.startswith("Band 2's gain +15 dB is above") and "+12 dB limit" in r for r in plan.reasons)
    assert not plan.exact
    check_with_driver(plan, KA15)


def test_pregain_warning_is_kept_even_when_direct():
    plan = service.plan_fit([PEQFilter("PK", 1000, 12, 1), PEQFilter("PK", 1000, 12, 1)], KA15)
    assert plan.method == "direct" and any("clip" in r for r in plan.reasons) and not plan.exact


def test_stop_request_still_returns_a_storable_plan():
    plan = service.plan_fit(FOURTEEN, KA15, should_stop=lambda: True)
    check_with_driver(plan, KA15)


def test_unsupported_device_raises():
    from squigmatch.hwpeq.discovery import UsbCandidate
    from squigmatch.hwpeq.model import DeviceUnsupported
    info = identify(UsbCandidate(0x1234, 0x5678, "Mystery", "", "", "p", 0, 0))
    with pytest.raises(DeviceUnsupported):
        service.plan_fit([PEQFilter("PK", 1000, 3, 1)], info)
