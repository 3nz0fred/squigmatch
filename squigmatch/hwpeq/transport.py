"""How bytes reach a device. Drivers only see the Transport protocol, so tests use FakeTransport and the Android
app hands in a Kotlin-backed one.

Every transport keeps the last 20 packets each way for the "Copy device report" button.
HID framing ported from devicePEQ by Jerome O'Flaherty (0BSD).
"""
from __future__ import annotations

from collections import deque
from typing import Callable, Protocol

from .model import DeviceError

LOG_LEN = 20


class Transport(Protocol):
    def write(self, report_id: int, payload: bytes) -> None: ...      # payload WITHOUT the id
    def read(self, timeout_ms: int) -> tuple[int, bytes] | None: ...  # (report_id, payload) or None on timeout
    def close(self) -> None: ...


class PacketLog:
    """Ring buffers of the most recent packets, as hex strings. Base class for transports."""

    def __init__(self):
        self.sent: deque[str] = deque(maxlen=LOG_LEN)
        self.received: deque[str] = deque(maxlen=LOG_LEN)

    def _log_tx(self, report_id: int, payload: bytes) -> None:
        self.sent.append(f"{report_id:02X}: {bytes(payload).hex(' ').upper()}")

    def _log_rx(self, report_id: int, payload: bytes) -> None:
        self.received.append(f"{report_id:02X}: {bytes(payload).hex(' ').upper()}")

    def report(self) -> str:
        lines = ["Sent (oldest first):"] + [f"  {p}" for p in self.sent]
        lines += ["Received (oldest first):"] + [f"  {p}" for p in self.received]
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

    `report_len` is the full report size including the id byte; writes are padded with zeros to it. 65 (id + 64)
    is what FiiO, WalkPlay and Qudelix devices declare; pass the real one if a descriptor says otherwise.
    """

    def __init__(self, path, report_len: int = 65):
        super().__init__()
        try:
            import hid
        except ImportError as e:
            raise DeviceError("Device EQ needs the 'hidapi' package (pip install hidapi).") from e
        self.report_len = report_len
        self._dev = hid.device()
        try:
            self._dev.open_path(path if isinstance(path, bytes) else str(path).encode())
        except (OSError, ValueError) as e:
            raise DeviceError(f"Couldn't open the device ({e}). Is another program using it?") from e

    def write(self, report_id: int, payload: bytes) -> None:
        buf = (bytes([report_id]) + bytes(payload)).ljust(self.report_len, b"\x00")
        self._log_tx(report_id, payload)
        if self._dev.write(list(buf)) < 0:
            raise DeviceError("Writing to the device failed.")

    def read(self, timeout_ms: int):
        # hidapi treats a timeout of 0 as "wait forever", which hung every drain (read(0)) before the first
        # request went out. 1 ms is the shortest real wait, the same as the Android transport.
        data = self._dev.read(self.report_len, max(int(timeout_ms), 1))
        if not data:
            return None
        rid, payload = data[0], bytes(data[1:])
        self._log_rx(rid, payload)
        return rid, payload

    def close(self) -> None:
        try:
            self._dev.close()
        except OSError:
            pass
