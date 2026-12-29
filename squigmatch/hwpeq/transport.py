"""How bytes reach a device. Drivers only see the Transport protocol, so tests use FakeTransport and the Android
app hands in a Kotlin-backed one.

Every transport keeps the last 20 packets each way for the "Copy device report" button.
HID framing ported from devicePEQ by Jerome O'Flaherty (0BSD).
"""
from __future__ import annotations

import threading
import time
from collections import deque
from typing import Callable, Protocol

from .model import DeviceError

LOG_LEN = 20
REOPEN_POLL_S = 0.25


class Transport(Protocol):
    def write(self, report_id: int, payload: bytes) -> None: ...      # payload WITHOUT the id
    def read(self, timeout_ms: int) -> tuple[int, bytes] | None: ...  # (report_id, payload) or None on timeout
    def close(self) -> None: ...


class PacketLog:
    """Ring buffers of the most recent packets, as hex strings. Base class for transports."""

    def __init__(self):
        self._lock = threading.Lock()
        self.sent: deque[str] = deque(maxlen=LOG_LEN)
        self.received: deque[str] = deque(maxlen=LOG_LEN)

    def _log_tx(self, report_id: int, payload: bytes) -> None:
        entry = f"{report_id:02X}: {bytes(payload).hex(' ').upper()}"
        with self._lock:
            self.sent.append(entry)

    def _log_rx(self, report_id: int, payload: bytes) -> None:
        entry = f"{report_id:02X}: {bytes(payload).hex(' ').upper()}"
        with self._lock:
            self.received.append(entry)

    def report(self) -> str:
        with self._lock:
            sent = list(self.sent)
            received = list(self.received)
        lines = ["Sent (oldest first):"] + [f"  {p}" for p in sent]
        lines += ["Received (oldest first):"] + [f"  {p}" for p in received]
        return "\n".join(lines)


def packet_report(transport) -> str:
    """The packet log of any transport, or '' if it keeps none."""
    fn = getattr(transport, "report", None)
    return fn() if callable(fn) else ""


class FakeTransport(PacketLog):
    """For tests: records every write, and answers through `responder(report_id, payload) -> list of replies`
    where a reply is (report_id, payload). Replies queue up and come back from read() in order."""

    def __init__(self, responder: Callable[[int, bytes], list] | None = None):
        super().__init__()
        self.responder = responder
        self.writes: list[tuple[int, bytes]] = []
        self.inbox: deque[tuple[int, bytes]] = deque()
        self.closed = False

    def write(self, report_id: int, payload: bytes) -> None:
        payload = bytes(payload)
        self.writes.append((report_id, payload))
        self._log_tx(report_id, payload)
        for reply in (self.responder(report_id, payload) if self.responder else None) or []:
            self.inbox.append((reply[0], bytes(reply[1])))

    def push(self, report_id: int, payload: bytes) -> None:
        """Queue an unsolicited input report (stale data, for the drain tests)."""
        self.inbox.append((report_id, bytes(payload)))

    def read(self, timeout_ms: int):
        if not self.inbox:
            return None
        rid, payload = self.inbox.popleft()
        self._log_rx(rid, payload)
        return rid, payload

    def close(self) -> None:
        self.closed = True


class HidapiTransport(PacketLog):
    """Desktop transport on the `hid` module (pip package `hidapi`). Opens by path. Imported lazily, so the app
    runs without it.

    When the device exposes a HID report descriptor (`get_report_descriptor()`), input/output report lengths and
    whether reports are numbered (`id > 0`) are read from it. Otherwise `report_len` (65: 1-byte id + 64-byte data)
    is used as the fallback.
    """

    def __init__(self, path, report_len: int = 65):
        super().__init__()
        try:
            import hid
        except ImportError as e:
            raise DeviceError("Device EQ needs the 'hidapi' package (pip install hidapi).") from e
        self.report_len = report_len
        self._hid, self._path = hid, path
        self._open()

    def _open(self) -> None:
        path = self._path
        self._dev = self._hid.device()
        try:
            self._dev.open_path(path if isinstance(path, bytes) else str(path).encode())
        except (OSError, ValueError) as e:
            raise DeviceError(f"Couldn't open the device ({e}). Is another program using it?") from e
        # cython-hidapi's read(n, 0) calls hid_read(), which blocks forever unless set_nonblocking(1) was called;
        # timed reads (timeout_ms > 0) still use hid_read_timeout() and wait normally.
        nonblock = getattr(self._dev, "set_nonblocking", None)
        if callable(nonblock):
            try:
                nonblock(1)
            except (OSError, ValueError):
                pass
        reports: list[dict] = []
        get_desc = getattr(self._dev, "get_report_descriptor", None)
        if callable(get_desc):
            try:
                raw = get_desc()
                if raw:
                    from . import probe
                    reports = probe.parse_report_descriptor(bytes(raw))
            except Exception:  # noqa: BLE001 - fall back to report_len when descriptor is unavailable
                reports = []
        self._report_sizes: dict[tuple[int, str], int] = {
            (r["id"], r["kind"]): r["bytes"]
            for r in reports
            if r["kind"] in ("input", "output")
        }
        self._has_descriptor = bool(reports)
        self._numbered_reports = any(r["id"] > 0 for r in reports)
        max_in = max(
            (sz + (1 if rid > 0 else 0) for (rid, kind), sz in self._report_sizes.items() if kind == "input"),
            default=0,
        )
        self._read_len = max(max_in, self.report_len)

    def reopen(self, timeout_ms: int) -> bool:
        """Open the same device again after it restarted. False when it isn't back within `timeout_ms`."""
        self.close()
        deadline = time.monotonic() + timeout_ms / 1000
        while True:
            try:
                self._open()
                return True
            except DeviceError:
                if time.monotonic() >= deadline:
                    return False
                time.sleep(REOPEN_POLL_S)

    def write(self, report_id: int, payload: bytes) -> None:
        payload_b = bytes(payload)
        data_bytes = self._report_sizes.get((report_id, "output"))
        if data_bytes is not None:
            # hidapi always expects a leading report ID byte (0x00 for unnumbered reports) followed by data_bytes.
            wire_len = data_bytes + (1 if report_id else 0)
            buf = bytes([report_id]) + payload_b.ljust(data_bytes if report_id else wire_len, b"\x00")
        else:
            buf = (bytes([report_id]) + payload_b).ljust(self.report_len, b"\x00")
        self._log_tx(report_id, payload_b)
        try:
            written = self._dev.write(list(buf))
        except (OSError, ValueError) as e:
            raise DeviceError(f"Writing to the device failed ({e}).") from e
        if written is not None and written < 0:
            err = ""
            err_fn = getattr(self._dev, "error", None)
            if callable(err_fn):
                try:
                    err = str(err_fn() or "").strip()
                except Exception:  # noqa: BLE001
                    err = ""
            raise DeviceError(f"Writing to the device failed ({err})." if err else "Writing to the device failed.")

    def read(self, timeout_ms: int):
        try:
            data = self._dev.read(self._read_len, max(int(timeout_ms), 0))
        except (OSError, ValueError) as e:
            raise DeviceError(f"Reading from the device failed ({e}).") from e
        if not data:
            return None
        if self._has_descriptor and not self._numbered_reports:
            rid, payload = 0, bytes(data)
        else:
            rid, payload = data[0], bytes(data[1:])
        self._log_rx(rid, payload)
        return rid, payload

    def close(self) -> None:
        try:
            self._dev.close()
        except OSError:
            pass
