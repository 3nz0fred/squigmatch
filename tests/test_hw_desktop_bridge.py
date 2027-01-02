"""Tests for the desktop sidecar hw_desk_* wrappers in squigmatch_mobile/bridge.py.

No real hardware is touched: discovery and transport opening are monkeypatched to FakeTransport.
"""
from __future__ import annotations

import json

import pytest

from squigmatch.hwpeq import discovery, registry
from squigmatch.hwpeq.model import HwBand, HwEq
from squigmatch.hwpeq.transport import FakeTransport
from squigmatch_mobile import bridge


def _ka15_cand(path="fake://ka15"):
    return discovery.UsbCandidate(
        vid=0x2972, pid=0x0104, product="FiiO KA15", manufacturer="FiiO",
        serial="SN123", path=path, interface=3, usage_page=0xFF00, usage=1,
    )


def _bt_cand(path="bt:spp:AA:BB:CC:DD:EE:FF:0"):
    return discovery.UsbCandidate(
        vid=0, pid=0, product="FiiO BTR17", manufacturer="FiiO",
        serial="", path=path, interface=-1, usage_page=0, usage=0,
    )


def test_hw_desk_list_returns_usb_and_bt_entries(monkeypatch):
    monkeypatch.delenv("SQUIGMATCH_NO_DEVICE_SCAN", raising=False)    # discovery is replaced below
    ka15 = _ka15_cand()
    ka15_info = registry.identify(ka15)
    bt = _bt_cand()
    from squigmatch.hwpeq.bluetooth import identify_bluetooth
    bt_info = identify_bluetooth("FiiO BTR17", "AA:BB:CC:DD:EE:FF")
    assert bt_info is not None

    monkeypatch.setattr(discovery, "list_all_desktop", lambda read_descriptors=True, fresh_bluetooth=False: [
        (ka15, ka15_info),
        (bt, bt_info),
    ])
    monkeypatch.setattr(discovery, "audio_output_names", lambda: ["FiiO KA15"])
    monkeypatch.setattr(discovery, "audio_usb_ids", lambda: {(0x2972, 0x0104)})

    rows = json.loads(bridge.hw_desk_list(read_descriptors=False))
    assert len(rows) == 2

    usb_row, bt_row = rows
    assert usb_row["path"] == "fake://ka15"
    assert usb_row["audio"] is True
    assert usb_row["bluetooth"] is False
    assert usb_row["connected"] is True
    assert json.loads(usb_row["raw"])["model"] == ka15_info.model

    assert bt_row["path"] == "bt:spp:AA:BB:CC:DD:EE:FF:0"
    assert bt_row["bluetooth"] is True
    assert json.loads(bt_row["raw"])["bt"] == "spp"
    assert json.loads(bt_row["raw"])["address"] == "AA:BB:CC:DD:EE:FF"


def test_hw_desk_presence_never_opens_descriptors(monkeypatch):
    monkeypatch.delenv("SQUIGMATCH_NO_DEVICE_SCAN", raising=False)    # discovery is replaced below
    called = []
    monkeypatch.setattr(discovery, "list_presence_desktop", lambda: called.append(True) or [])
    monkeypatch.setattr(discovery, "audio_output_names", lambda: [])
    monkeypatch.setattr(discovery, "audio_usb_ids", lambda: set())
    assert json.loads(bridge.hw_desk_presence()) == []
    assert called == [True]


def test_hw_desk_read_and_log_report(monkeypatch):
    fake = FakeTransport()
    ka15 = _ka15_cand()
    info = registry.identify(ka15)
    raw = bridge.hw_identify(ka15.vid, ka15.pid, ka15.product, ka15.manufacturer, ka15.serial)

    class _FakeDriver:
        def __init__(self, _info, transport):
            self.info = _info
            self.t = transport

        def read_slot(self):
            self.t.write(0, b"\xAA\x0B\x00\x00")
            self.t.read(100)
            return 160

        def read_eq(self):
            return HwEq((HwBand("PK", 1000.0, 2.0, 1.4, True),), -2.0)

        def dac_settings(self):
            return {}

    fake.push(0, b"\xBB\x0B\x00\x01")
    monkeypatch.setattr(bridge, "_desk_open", lambda path, info_json: bridge._DesktopTransport(fake, info.key))
    import squigmatch.hwpeq.driver as drv_mod
    monkeypatch.setattr(drv_mod, "driver_for", lambda inf, t: _FakeDriver(inf, t))

    out = json.loads(bridge.hw_desk_read("fake://ka15", raw))
    assert out["slot"] == 160
    assert out["pregain"] == -2.0
    assert len(out["eq"]["bands"]) == 1
    assert fake.closed is True

    rep = bridge.hw_report(raw, "desktop test")
    assert "AA 0B 00 00" in rep
    assert "BB 0B 00 01" in rep


def test_desktop_slot_name_needs_an_explicit_request(monkeypatch):
    calls = []
    info = bridge.hw_identify(0x2972, 0x0104, "FiiO KA15", "FiiO", "")
    fake = FakeTransport()
    monkeypatch.setattr(bridge, "_desk_open", lambda path, info: bridge._DesktopTransport(fake, "test"))
    monkeypatch.setattr(bridge, "hw_write", lambda transport, *args: calls.append(args))
    bridge.hw_desk_write("fake", info, "eq", 7, "Preset")
    bridge.hw_desk_write("fake", info, "eq", 7, "Preset", "EQ", "word")
    assert calls == [(info, "eq", 7, "Preset"), (info, "eq", 7, "Preset", "EQ", "word")]
    assert fake.closed


def test_slot_name_requires_confirmed_state_and_keeps_local_choice_local(monkeypatch):
    from squigmatch.hwpeq import service

    info = registry.identify(_ka15_cand())
    saved = []
    monkeypatch.setattr(service, "hardware_slot_name_rule", lambda _: (20, "local", "test"))
    monkeypatch.setattr(service, "save_slot_name", lambda *args: saved.append(args))
    monkeypatch.setattr(service, "write_slot_name", lambda *args: pytest.fail("unexpected hardware call"))
    for slot, available in [(7, False), (8, True)]:
        out = {"verified": True}
        bridge._name_after_write(None, info, 7, "Studio", "local", out, {"state_available": available, "slot": slot})
        assert "unchanged" in out["name_result"] and not saved
    out = {"verified": True}
    bridge._name_after_write(None, info, 7, "Studio", "local", out, {"state_available": True, "slot": 7})
    assert saved == [(info.key, 7, "Studio")]
    assert "SquigMatch only" in out["name_result"]


def test_hw_desk_write_and_select_always_close_on_error(monkeypatch):
    fake = FakeTransport()
    ka15 = _ka15_cand()
    info = registry.identify(ka15)
    raw = bridge.hw_identify(ka15.vid, ka15.pid, ka15.product, ka15.manufacturer, ka15.serial)

    class _BoomDriver:
        def __init__(self, _info, _transport):
            pass

        def select_slot(self, _slot):
            raise RuntimeError("boom")

    monkeypatch.setattr(bridge, "_desk_open", lambda path, info_json: bridge._DesktopTransport(fake, info.key))
    import squigmatch.hwpeq.driver as drv_mod
    monkeypatch.setattr(drv_mod, "driver_for", lambda inf, t: _BoomDriver(inf, t))

    with pytest.raises(RuntimeError, match="boom"):
        bridge.hw_desk_select("fake://ka15", raw, 160)
    assert fake.closed is True


def test_hw_desk_probe_uses_read_only_dump(monkeypatch):
    fake = FakeTransport()
    ka15 = _ka15_cand()
    info = registry.identify(ka15)
    raw = bridge.hw_identify(ka15.vid, ka15.pid, ka15.product, ka15.manufacturer, ka15.serial)
    seen = {}

    monkeypatch.setattr(bridge, "_read_raw_descriptor", lambda path: b"\x06\x00\xFF")
    monkeypatch.setattr(bridge, "_desk_open", lambda path, info_json: bridge._DesktopTransport(fake, info.key))
    import squigmatch.hwpeq.probe as probe_mod

    def _fake_dump(cand, desc, t):
        seen["desc"] = desc
        return {"text": "ok dump", "suggestion": None}

    monkeypatch.setattr(probe_mod, "dump", _fake_dump)

    out = json.loads(bridge.hw_desk_probe("fake://ka15", raw))
    assert out == {"text": "ok dump", "suggestion": None}
    assert seen["desc"] == b"\x06\x00\xFF"
    assert fake.closed is True
