"""Unit tests for descriptor-aware HidapiTransport framing and desktop discovery enhancements."""
from __future__ import annotations

import sys
import types

import pytest

from squigmatch.hwpeq import bluetooth, discovery
from squigmatch.hwpeq.discovery import UsbCandidate
from squigmatch.hwpeq.model import DeviceError
from squigmatch.hwpeq.transport import HidapiTransport


def hx(text: str) -> bytes:
    return bytes.fromhex(text.replace(" ", ""))


# Numbered WalkPlay descriptor: report 0x4B input 63 bytes, output 63 bytes (64 bytes on wire with report id)
NUMBERED_63_DESC = hx(
    "06 01 ff 09 01 a1 01 "
    "85 4b 09 01 15 00 25 03 75 08 95 3f 81 03 "
    "85 4b 09 02 15 00 25 03 75 08 95 3f 91 02 "
    "c0"
)

# Numbered oversized descriptor: report 7 output 65 bytes (66 on wire), input 128 bytes (129 on wire)
NUMBERED_OVERSIZE_DESC = hx(
    "06 00 ff 09 01 a1 01 "
    "85 07 09 01 15 00 26 ff 00 75 08 95 80 81 02 "
    "85 07 09 02 15 00 26 ff 00 75 08 95 41 91 02 "
    "c0"
)

# Unnumbered descriptor (no report ID item -> id 0): input 32 bytes, output 32 bytes
UNNUMBERED_32_DESC = hx(
    "06 00 ff 09 01 a1 01 "
    "09 01 15 00 26 ff 00 75 08 95 20 81 02 "
    "09 02 15 00 26 ff 00 75 08 95 20 91 02 "
    "c0"
)


def _install_fake_hid(monkeypatch, *, desc=None, reply_bytes=None, write_ret=None, write_err=None,
                      read_err=None, err_text=""):
    state = {"writes": [], "reads": [], "nonblock": []}

    class FakeDev:
        def open_path(self, path):
            state["path"] = path

        def set_nonblocking(self, flag):
            state["nonblock"].append(flag)

        def get_report_descriptor(self):
            return desc if desc is not None else b""

        def write(self, data):
            if write_err is not None:
                raise write_err
            state["writes"].append(bytes(data))
            if write_ret is not None:
                return write_ret
            return len(data)

        def read(self, n, timeout_ms=0):
            state["reads"].append((n, timeout_ms))
            if read_err is not None:
                raise read_err
            return list(reply_bytes) if reply_bytes is not None else []

        def error(self):
            return err_text

        def close(self):
            state["closed"] = True

    monkeypatch.setitem(sys.modules, "hid", types.SimpleNamespace(device=FakeDev))
    return state


def test_hidapi_numbered_descriptor_uses_exact_output_length(monkeypatch):
    state = _install_fake_hid(monkeypatch, desc=NUMBERED_63_DESC, reply_bytes=b"\x4b" + b"\xab" * 63)
    tr = HidapiTransport(b"devpath")
    tr.write(0x4B, b"\x80\x09\x00")
    assert len(state["writes"][0]) == 64
    assert state["writes"][0][:4] == b"\x4b\x80\x09\x00"
    rid, payload = tr.read(50)
    assert state["reads"][0] == (65, 50)
    assert rid == 0x4B and len(payload) == 63 and payload[:2] == b"\xab\xab"


def test_hidapi_oversized_input_and_output_reports(monkeypatch):
    state = _install_fake_hid(monkeypatch, desc=NUMBERED_OVERSIZE_DESC, reply_bytes=b"\x07" + b"\xcd" * 128)
    tr = HidapiTransport(b"devpath")
    tr.write(7, b"\xbb\x0b")
    assert len(state["writes"][0]) == 66
    assert state["writes"][0][:3] == b"\x07\xbb\x0b"
    rid, payload = tr.read(25)
    assert state["reads"][0] == (129, 25)
    assert rid == 7 and len(payload) == 128


def test_hidapi_unnumbered_reports_preserve_first_byte_and_send_exact_writefile_len(monkeypatch):
    # On Windows hidapi, unnumbered output reports still require a leading 0x00 report ID byte
    # (OutputReportByteLength = 1 + data_bytes = 33), while hid_read strips 0x00 so data[0] is payload[0].
    raw_in = b"\xde\xad\xbe\xef" + b"\x00" * 28
    state = _install_fake_hid(monkeypatch, desc=UNNUMBERED_32_DESC, reply_bytes=raw_in)
    tr = HidapiTransport(b"devpath")
    tr.write(0, b"\xaa\xbb")
    assert len(state["writes"][0]) == 33
    assert state["writes"][0][:3] == b"\x00\xaa\xbb"
    rid, payload = tr.read(10)
    assert rid == 0 and payload == raw_in


def test_hidapi_fallback_without_descriptor(monkeypatch):
    state = _install_fake_hid(monkeypatch, desc=b"", reply_bytes=b"\x07\x01\x02" + b"\x00" * 62)
    tr = HidapiTransport(b"devpath")
    tr.write(7, b"\xbb\x0b")
    assert len(state["writes"][0]) == 65
    rid, payload = tr.read(10)
    assert rid == 7 and payload[:2] == b"\x01\x02" and len(payload) == 64


def test_hidapi_nonblocking_read_zero_and_errors(monkeypatch):
    state = _install_fake_hid(monkeypatch, desc=NUMBERED_63_DESC, write_ret=-1, err_text="Invalid handle")
    tr = HidapiTransport(b"devpath")
    assert state["nonblock"] == [1]
    assert tr.read(0) is None
    assert state["reads"][-1] == (65, 0)
    with pytest.raises(DeviceError, match="Invalid handle"):
        tr.write(0x4B, b"\x80")

    _install_fake_hid(monkeypatch, write_err=OSError("unplugged"), read_err=ValueError("closed"))
    tr2 = HidapiTransport(b"devpath")
    with pytest.raises(DeviceError, match="unplugged"):
        tr2.write(7, b"\x01")
    with pytest.raises(DeviceError, match="closed"):
        tr2.read(10)


def test_discovery_usage_ranking_and_devicestate_filter(monkeypatch):
    cand = discovery._candidate({
        "vendor_id": 0x0A12,
        "product_id": 0x4007,
        "product_string": "RETRO NANO",
        "path": "p",
        "interface_number": 3,
        "usage_page": 0xFF00,
        "usage": 1,
    })
    assert cand.usage == 1
    assert UsbCandidate(1, 2, "P", "", "", "p", 0, 0xFF00).usage == 0

    u0 = UsbCandidate(0x0A12, 0x4007, "RETRO NANO", "", "S", "p0", 3, 0xFF00, usage=0)
    u2 = UsbCandidate(0x0A12, 0x4007, "RETRO NANO", "", "S", "p2", 3, 0xFF00, usage=2)
    u1 = UsbCandidate(0x0A12, 0x4007, "RETRO NANO", "", "S", "p1", 3, 0xFF00, usage=1)
    assert discovery._rank(u1) < discovery._rank(u2) < discovery._rank(u0)

    class FakeReg:
        def subkeys(self, path):
            return ["{active}", "{unplugged}", "{disabled}"]

        def values(self, path):
            if path.endswith("\\{active}"):
                return {"DeviceState": 0x10000001}
            if path.endswith("\\{unplugged}"):
                return {"DeviceState": 8}
            if path.endswith("\\{disabled}"):
                return {"DeviceState": 2}
            if path.endswith("\\{active}\\Properties"):
                return {discovery.USB_PATH_PROP: r"{1}.USB\VID_2972&PID_0104&MI_00\1"}
            if path.endswith("\\{unplugged}\\Properties"):
                return {discovery.USB_PATH_PROP: r"{1}.USB\VID_1234&PID_5678&MI_00\2"}
            if path.endswith("\\{disabled}\\Properties"):
                return {discovery.USB_PATH_PROP: r"{1}.USB\VID_9999&PID_0001&MI_00\3"}
            return {}

    assert discovery.audio_usb_ids(FakeReg()) == {(0x2972, 0x0104)}


def test_list_all_desktop_tags_usb_present_on_combo_bt(monkeypatch):
    from squigmatch.hwpeq import bt_windows, registry

    usb_retro = UsbCandidate(0x0A12, 0x4007, "RETRO NANO", "FiiO", "S1", "usb-p", 3, 0xFF00, 1)
    usb_btr17 = UsbCandidate(0x2972, 0x0088, "FIIO BTR17", "FiiO", "S2", "usb-p2", 3, 0xFF00, 1)
    usb_list = [(usb_retro, registry.identify(usb_retro)), (usb_btr17, registry.identify(usb_btr17))]

    bt_retro_info = bluetooth.identify_bluetooth("RETRO NANO", "40:ED:98:00:00:01", connected=True, le_paired=True)
    bt_btr17_info = bluetooth.identify_bluetooth("FIIO BTR17", "40:ED:98:00:00:02", connected=True, le_paired=True)
    bt_btr11_info = bluetooth.identify_bluetooth("FIIO BTR11", "40:ED:98:00:00:03", connected=True, le_paired=False)
    bt_list = [
        (bt_windows.candidate(bt_retro_info), bt_retro_info),
        (bt_windows.candidate(bt_btr17_info), bt_btr17_info),
        (bt_windows.candidate(bt_btr11_info), bt_btr11_info),
    ]

    monkeypatch.setattr(discovery, "list_desktop", lambda *_a, **_k: list(usb_list))
    monkeypatch.setattr(bt_windows, "list_bluetooth", lambda *_a, **_k: list(bt_list))
    all_devs = discovery.list_all_desktop()
    by_key = {info.key: info for _c, info in all_devs}
    assert by_key[bt_retro_info.key].params.get("usb_present") is True
    assert by_key[bt_btr17_info.key].params.get("usb_present") is True
    assert "usb_present" not in by_key[bt_btr11_info.key].params

    # Unplugging USB clears the tag even if bt_windows returns cached DeviceInfo objects
    monkeypatch.setattr(discovery, "list_desktop", lambda *_a, **_k: [])
    all_devs2 = discovery.list_all_desktop()
    by_key2 = {info.key: info for _c, info in all_devs2}
    assert "usb_present" not in by_key2[bt_retro_info.key].params
    assert "usb_present" not in by_key2[bt_btr17_info.key].params
    # Cached DeviceInfo objects passed from bt_windows must not be mutated in place
    assert "usb_present" not in bt_retro_info.params
    assert "usb_present" not in bt_btr17_info.params


def test_packet_log_is_thread_safe_under_concurrent_writes_reads_and_reports():
    import threading
    from squigmatch.hwpeq.transport import FakeTransport

    tr = FakeTransport()
    errors = []

    def writer(tid: int):
        try:
            for i in range(150):
                tr._log_tx(tid, bytes([i & 0xFF]))
                tr._log_rx(tid, bytes([(i + 1) & 0xFF]))
        except Exception as exc:  # noqa: BLE001
            errors.append(exc)

    def reader():
        try:
            for _ in range(150):
                rep = tr.report()
                assert "Sent (oldest first):" in rep and "Received (oldest first):" in rep
        except Exception as exc:  # noqa: BLE001
            errors.append(exc)

    threads = [threading.Thread(target=writer, args=(i,)) for i in range(4)] + [
        threading.Thread(target=reader) for _ in range(2)
    ]
    for th in threads:
        th.start()
    for th in threads:
        th.join()
    assert errors == []
