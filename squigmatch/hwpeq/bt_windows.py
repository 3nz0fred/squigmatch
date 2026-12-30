"""Bluetooth transports and discovery for the Windows app (the Android app has its own, written in Kotlin).

Both transports follow the hwpeq Transport protocol (write / read / close, report id always 0) and are synchronous:
each runs an asyncio loop in a background thread. bleak and the winrt packages are imported when a transport is
opened, never at import, so SquigMatch starts without them.

    BleGaiaTransport  Retro Nano: GATT write to ...1101..., notifications of ...1102... (one per read)
    SppGaiaTransport  BTR17: RFCOMM stream socket to the SDP record named "GAIA"; read() gives one whole frame

For a device that needs audio (the Retro Nano's DSP only runs while something plays) a silent output stream is
open from the moment the transport is created until it is closed.
Probe scripts these were taken from: tools/gaia_probe/ (gaia.py, gaia_spp.py, sppinfo.py, silence.py).
"""
from __future__ import annotations

import asyncio
import atexit
import concurrent.futures
import re
import sys
import threading
import time
from dataclasses import replace
from queue import Empty, Queue
from typing import Callable

from . import bluetooth, gaia3
from .discovery import SD_LOCK, UsbCandidate, ensure_portaudio, hold_stream, restart_portaudio
from .model import DeviceError, DeviceTimeout
from .transport import PacketLog

CMD_CHAR = "00001101-d102-11e1-9b23-00025b00a5a5"
RSP_CHAR = "00001102-d102-11e1-9b23-00025b00a5a5"

CONNECT_TRIES = 2
CONNECT_WAIT_S = 4.0       # between attempts: the first connection often fails
SETTLE_S = 1.5             # Windows needs this after an LE connect before the services are usable
CONNECT_TIMEOUT_S = 10.0
WRITE_TIMEOUT_S = 10.0
SPP_NAME = "GAIA"
PATH_PREFIX = "bt:"


def available() -> bool:
    """Bluetooth EQ works on Windows with bleak and the winrt packages installed."""
    if sys.platform != "win32":
        return False
    import importlib.util
    return all(importlib.util.find_spec(m) is not None for m in ("bleak", "winrt.windows.devices.bluetooth"))


MISSING_TEXT = ("Bluetooth EQ needs the 'bleak' and 'winrt' packages (py -m pip install bleak "
                "winrt-Windows.Devices.Bluetooth winrt-Windows.Devices.Bluetooth.Rfcomm "
                "winrt-Windows.Devices.Enumeration winrt-Windows.Networking.Sockets winrt-Windows.Storage.Streams "
                "winrt-Windows.Foundation winrt-Windows.Foundation.Collections). The SquigMatch exe includes them.")


class _LoopThread:
    """An asyncio loop on its own thread, so async Bluetooth calls can be made from synchronous code."""

    def __init__(self):
        self.loop = asyncio.new_event_loop()
        self._thread = threading.Thread(target=self._run, name="bt-loop", daemon=True)
        self._thread.start()

    def _run(self):
        asyncio.set_event_loop(self.loop)
        self.loop.run_forever()

    def run(self, coro, timeout: float):
        fut = asyncio.run_coroutine_threadsafe(coro, self.loop)
        try:
            return fut.result(timeout)
        except concurrent.futures.TimeoutError as e:
            fut.cancel()
            raise DeviceTimeout("Bluetooth didn't answer in time.") from e

    def stop(self):
        if self.loop.is_running():
            self.loop.call_soon_threadsafe(self.loop.stop)
            self._thread.join(2.0)
        if not self.loop.is_running():
            self.loop.close()


# ---------------------------------------------------------------------------------------------- silence
def _pick_wasapi_output(devices, hostapi_name, name: str) -> int | None:
    """Pick the best WASAPI output device index matching `name`, preferring Headphones/Stereo over Hands-Free."""
    want = str(name or "").strip().upper()
    if not want:
        return None
    tokens = [t for t in re.split(r"[^A-Z0-9]+", want) if t]
    core_tokens = [t for t in tokens if t != "FIIO"] or tokens
    best = None
    for idx, d in enumerate(devices):
        if d.get("max_output_channels", 0) <= 0:
            continue
        if "WASAPI" not in str(hostapi_name(d["hostapi"]) or "").upper():
            continue
        dname = str(d.get("name", "")).upper()
        exact = want in dname
        if not exact and not all(t in dname for t in core_tokens):
            continue
        hands_free = "HANDS-FREE" in dname or "HANDS FREE" in dname
        preferred = "HEADPHONES" in dname or "STEREO" in dname
        score = (hands_free, not preferred, not exact, idx)
        if best is None or score < best[0]:
            best = (score, idx)
    return best[1] if best is not None else None


class SilentStream:
    """A silent WASAPI output stream on the Bluetooth device's audio endpoint (found by name each time: Windows
    renumbers the endpoints after a reconnect), written from a thread until closed."""

    def __init__(self, name: str):
        self._stop = threading.Event()
        self._lock = threading.Lock()
        self._closed = False
        self._thread = None
        self._stream = None
        self.error = ""
        try:
            import numpy as np
            import sounddevice as sd

            def find():
                return _pick_wasapi_output(
                    sd.query_devices(),
                    lambda hi: sd.query_hostapis(hi)["name"],
                    name,
                )

            def open_stream(dev_idx: int):
                sr = int(sd.query_devices(dev_idx)["default_samplerate"])
                st = sd.OutputStream(device=dev_idx, channels=2, samplerate=sr, dtype="float32")
                try:
                    st.start()
                except Exception:
                    try:
                        st.close()
                    except Exception:  # noqa: BLE001
                        pass
                    raise
                return st, sr

            with SD_LOCK:
                ensure_portaudio(sd)
                dev = find()
                refreshed = False
                if dev is None:
                    # endpoints appear after a reconnect: re-read the list (only when needed, it would cut off a
                    refreshed = restart_portaudio(sd)     # stream the app is playing)
                    dev = find() if refreshed else None
                if dev is None:
                    self.error = f"Windows has no audio output called '{name}'."
                    return
                try:
                    self._stream, rate = open_stream(dev)
                except Exception:
                    if refreshed or not restart_portaudio(sd):
                        raise
                    dev = find()
                    if dev is None:
                        self.error = f"Windows has no audio output called '{name}'."
                        return
                    self._stream, rate = open_stream(dev)
                hold_stream(1)
            self._zeros = np.zeros((rate // 10, 2), np.float32)
        except Exception as e:  # noqa: BLE001 - the EQ may still work if something else is playing
            self.error = f"Couldn't start a silent audio stream ({e})."
            return
        self._thread = threading.Thread(target=self._pump, name="bt-silence", daemon=True)
        self._thread.start()

    @property
    def running(self) -> bool:
        return self._thread is not None

    def _pump(self):
        while not self._stop.is_set():
            try:
                self._stream.write(self._zeros)
            except Exception:  # noqa: BLE001 - the stream died (device left): stop quietly
                break

    def close(self):
        with self._lock:
            if self._closed:
                return
            self._closed = True
            self._stop.set()
            thread, self._thread = self._thread, None
            stream, self._stream = self._stream, None
            if thread is not None:
                thread.join(2.0)
            if stream is not None:
                with SD_LOCK:
                    try:
                        stream.stop()
                        stream.close()
                    except Exception:  # noqa: BLE001
                        pass
                    finally:
                        hold_stream(-1)


# ---------------------------------------------------------------------------------------------- BLE
def _mac_int(address: str) -> int:
    return int(bluetooth.normalise_address(address).replace(":", ""), 16)


class BleGaiaTransport(PacketLog):
    """GAIA v1 over GATT (Retro Nano). Connects in the constructor, with retries."""

    def __init__(self, address: str, name: str = "", needs_audio: bool = True, tries: int = CONNECT_TRIES,
                 stop: Callable[[], bool] | None = None, cmd_char: str = CMD_CHAR, rsp_char: str = RSP_CHAR):
        super().__init__()
        try:
            from bleak import BleakClient
        except ImportError as e:
            raise DeviceError(MISSING_TEXT) from e
        self.address = bluetooth.normalise_address(address)
        self._name = str(name or "Bluetooth device").strip()
        self._cmd_char = cmd_char or CMD_CHAR
        self._rsp_char = rsp_char or RSP_CHAR
        self.is_ble = True
        self._write_response = True
        self._q: Queue = Queue()
        self._client = None
        self._silence = None
        self.silence_error = ""
        self._loop = _LoopThread()
        self.closed = False
        self._closed_once = False
        try:
            self._connect(BleakClient, tries, stop=stop)
            if needs_audio and name:
                self._silence = SilentStream(name)
                self.silence_error = self._silence.error
        except BaseException:
            self.close()
            raise

    def _connect(self, BleakClient, tries: int, stop: Callable[[], bool] | None = None) -> None:
        last = None
        for attempt in range(tries):
            if stop is not None and stop():
                raise DeviceError("Bluetooth connection cancelled.")

            def _on_disconnect(c):
                if c is self._client:
                    self.closed = True
                    self._q.put(None)
                    if self._silence is not None:
                        self._silence.close()

            # On Windows, uncached WinRT GATT discovery can stall past the timeout on devices like the Retro Nano;
            # try cached services first (fast connect) and fall back to fresh discovery on retry.
            client = BleakClient(
                self.address,
                timeout=CONNECT_TIMEOUT_S,
                disconnected_callback=_on_disconnect,
                winrt=dict(use_cached_services=(attempt == 0)),
            )
            try:
                self._loop.run(client.connect(), CONNECT_TIMEOUT_S + 5)
                time.sleep(SETTLE_S)
                # Resolve actual write/notify characteristics (fall back across known vendor pairs if needed)
                pairs = [
                    (self._cmd_char, self._rsp_char),
                    ("00001101-04a5-1000-1000-40ed981a04a5", "00001102-04a5-1000-1000-40ed981a04a5"),
                    ("9eca0001-7f3a-4f32-9a38-a91b2c6e0100", "9eca0003-7f3a-4f32-9a38-a91b2c6e0100"),
                    ("0000ae01-0000-1000-8000-00805f9b34fb", "0000ae02-0000-1000-8000-00805f9b34fb"),
                    ("43484152-2dab-3141-6972-6f6861424c45", "43484152-2dab-3241-6972-6f6861424c45"),
                    ("65786365-6c70-6f69-6e74-2e636f820001", "65786365-6c70-6f69-6e74-2e636f820002"),
                    (CMD_CHAR, RSP_CHAR),
                ]
                services = getattr(client, "services", None)
                if services is not None:
                    by_uuid = {c.uuid.lower(): c for s in services for c in s.characteristics}
                    for w_u, r_u in pairs:
                        wc = by_uuid.get(w_u.lower())
                        rc = by_uuid.get(r_u.lower())
                        if wc is not None and rc is not None:
                            self._cmd_char, self._rsp_char = wc.uuid, rc.uuid
                            props = {p.lower() for p in getattr(wc, "properties", ())}
                            self._write_response = ("write" in props) or ("write-without-response" not in props)
                            break
                self._loop.run(client.start_notify(self._rsp_char, lambda _h, d: self._q.put(bytes(d))), 10)
                self._client = client
                return
            except Exception as e:  # noqa: BLE001 - bleak raises BleakError, OSError, TimeoutError ...
                last = e
                try:
                    self._loop.run(client.disconnect(), 5)
                except Exception:  # noqa: BLE001
                    pass
                msg_low = str(e).lower()
                if "authentication" in msg_low or "access is denied" in msg_low or "access denied" in msg_low:
                    break
                if attempt + 1 < tries:
                    if stop is not None and stop():
                        raise DeviceError("Bluetooth connection cancelled.") from e
                    deadline = time.monotonic() + CONNECT_WAIT_S
                    while time.monotonic() < deadline:
                        if stop is not None and stop():
                            raise DeviceError("Bluetooth connection cancelled.") from e
                        time.sleep(min(0.1, max(0.0, deadline - time.monotonic())))
        detail = str(last).strip() or type(last).__name__
        raise DeviceError(f"Couldn't connect to {self._name} over Bluetooth LE ({detail}). Make sure it is on, in "
                          "range and paired in Windows (Settings > Bluetooth). If it keeps failing, turn it off and on.")

    def write(self, report_id: int, payload: bytes) -> None:
        payload = bytes(payload)
        self._log_tx(0, payload)
        try:
            self._loop.run(
                self._client.write_gatt_char(self._cmd_char, payload, response=self._write_response),
                WRITE_TIMEOUT_S,
            )
        except DeviceError:
            raise
        except Exception as e:  # noqa: BLE001
            text = str(e)
            if "authentication" in text.lower() or "access denied" in text.lower():
                raise DeviceError(f"Windows refused the write: {self._name}'s Bluetooth LE side isn't paired yet. "
                                  "Put it in pairing mode and pair it in Windows Settings > Bluetooth & devices, "
                                  "then try again.") from e
            raise DeviceError(f"Writing to {self._name} failed ({e}).") from e

    def read(self, timeout_ms: int):
        if self.closed and self._q.empty():
            raise DeviceError("Bluetooth device disconnected.")
        try:
            data = self._q.get_nowait() if timeout_ms <= 0 else self._q.get(timeout=timeout_ms / 1000.0)
        except Empty:
            if self.closed:
                raise DeviceError("Bluetooth device disconnected.")
            return None
        if data is None:
            raise DeviceError("Bluetooth device disconnected.")
        self._log_rx(0, data)
        return 0, data

    def close(self) -> None:
        self.closed = True
        self._q.put(None)
        if self._closed_once:
            return
        self._closed_once = True
        try:
            if self._client is not None:
                try:
                    self._loop.run(self._client.disconnect(), 10)
                except Exception:  # noqa: BLE001
                    pass
        finally:
            self._loop.stop()
            if self._silence is not None:
                self._silence.close()


# ---------------------------------------------------------------------------------------------- SPP
def sdp_service_name(raw: bytes) -> str:
    """The text of an SDP string element (type 4: header 0x25 + 1-byte length, or 0x26 + 2-byte length)."""
    if len(raw) >= 2 and raw[0] == 0x25:
        return raw[2:2 + raw[1]].decode("utf-8", "replace")
    if len(raw) >= 3 and raw[0] == 0x26:
        return raw[3:3 + ((raw[1] << 8) | raw[2])].decode("utf-8", "replace")
    return ""


def split_frames(buffer: bytearray, versions: tuple = gaia3.VERSIONS) -> list[bytes]:
    """Take every complete GAIA v3/v4 frame off the front of `buffer` (total = 8 + len, +1 with a check byte,
    or 9 + len16 for v4 length extension). Bytes before a `0xFF 0x03` / `0xFF 0x04` frame header are dropped."""
    out = []
    while True:
        while buffer and (buffer[0] != 0xFF or (len(buffer) >= 2 and buffer[1] not in versions)):
            del buffer[0]
        if len(buffer) < 4:
            return out
        has_len_ext = buffer[1] >= gaia3.VERSION_V4 and bool(buffer[2] & 2)
        if has_len_ext:
            if len(buffer) < 5:
                return out
            total = 9 + ((buffer[3] << 8) | buffer[4]) + (1 if buffer[2] & 1 else 0)
        else:
            total = 8 + buffer[3] + (1 if buffer[2] & 1 else 0)
        if len(buffer) < total:
            return out
        out.append(bytes(buffer[:total]))
        del buffer[:total]


class SppGaiaTransport(PacketLog):
    """Classic RFCOMM serial port (GAIA v3 for FiiO/Moondrop, or raw frames for Qudelix-5K). Connects in the
    constructor. write() takes one complete frame; a reader thread cuts the incoming stream into frames, and read()
    returns one per call."""

    def __init__(self, address: str, name: str = "", tries: int = 3, stop: Callable[[], bool] | None = None,
                 raw_frames: bool = False, versions: tuple = gaia3.VERSIONS):
        super().__init__()
        try:
            import winrt.windows.devices.bluetooth  # noqa: F401
        except ImportError as e:
            raise DeviceError(MISSING_TEXT) from e
        self.address = bluetooth.normalise_address(address)
        self._name = str(name or "Bluetooth device").strip()
        self._raw_frames = raw_frames
        self._versions = versions
        self._q: Queue = Queue()
        self._loop = _LoopThread()
        self._sock = None
        self._writer = None
        self._reader = None
        self._reader_task = None
        self.closed = False
        self._closed_once = False
        try:
            self._connect(tries, stop=stop)
        except BaseException:
            self.close()
            raise

    async def _open(self):
        from winrt.windows.devices.bluetooth import BluetoothCacheMode, BluetoothDevice
        from winrt.windows.networking.sockets import StreamSocket
        from winrt.windows.storage.streams import DataReader, DataWriter, InputStreamOptions
        dev = await BluetoothDevice.from_bluetooth_address_async(_mac_int(self.address))
        if dev is None:
            raise OSError("Windows doesn't know this Bluetooth device. Pair it first.")
        try:
            res = await dev.get_rfcomm_services_with_cache_mode_async(BluetoothCacheMode.UNCACHED)
            gaia_uuid_prefix = "00001107-d102-11e1-9b23-00025b00a5a5"
            gaia_services = [s for s in res.services if str(s.service_id.uuid).lower() == gaia_uuid_prefix]
            spp_services = [s for s in res.services if str(s.service_id.uuid).lower().startswith("00001101")]
            matching = list(gaia_services)
            named_spp, other_spp = [], []
            for s in spp_services:
                is_gaia = False
                try:
                    attrs = await s.get_sdp_raw_attributes_with_cache_mode_async(BluetoothCacheMode.UNCACHED)
                    if attrs.has_key(0x0100):
                        buf = attrs.lookup(0x0100)
                        arr = bytearray(buf.length)
                        DataReader.from_buffer(buf).read_bytes(arr)
                        is_gaia = sdp_service_name(bytes(arr)) == SPP_NAME
                except Exception:  # noqa: BLE001
                    pass
                (named_spp if is_gaia else other_spp).append(s)
            matching.extend(named_spp)
            matching.extend(other_spp)
            if not matching:
                raise OSError("The device has no Bluetooth serial (SPP/GAIA) port.")
            last_err = None
            for s in matching:
                sock = StreamSocket()
                try:
                    await sock.connect_async(s.connection_host_name, s.connection_service_name)
                    self._sock = sock
                    self._writer = DataWriter(sock.output_stream)
                    self._reader = DataReader(sock.input_stream)
                    self._reader.input_stream_options = InputStreamOptions.PARTIAL
                    self._reader_task = asyncio.ensure_future(self._read_loop())
                    return
                except Exception as e:  # noqa: BLE001
                    last_err = e
                    try:
                        sock.close()
                    except Exception:  # noqa: BLE001
                        pass
            raise last_err
        finally:
            if hasattr(dev, "close"):
                try:
                    dev.close()
                except Exception:  # noqa: BLE001
                    pass

    async def _read_loop(self):
        buffer = bytearray()
        try:
            while True:
                n = await self._reader.load_async(256)
                if n == 0:
                    break
                arr = bytearray(n)
                self._reader.read_bytes(arr)
                if self._raw_frames:
                    self._q.put(bytes(arr))
                else:
                    buffer += arr
                    for f in split_frames(buffer, self._versions):
                        self._q.put(f)
        except asyncio.CancelledError:
            raise
        except Exception:  # noqa: BLE001 - the socket closed (or the device left): reads just stop
            pass
        finally:
            self.closed = True
            self._q.put(None)

    def _connect(self, tries: int, stop: Callable[[], bool] | None = None) -> None:
        last = None
        for attempt in range(tries):
            if stop is not None and stop():
                raise DeviceError("Bluetooth connection cancelled.")
            try:
                self._loop.run(self._open(), CONNECT_TIMEOUT_S)
                return
            except Exception as e:  # noqa: BLE001
                last = e
                if self._sock is not None:   # a socket from a timed-out attempt: close it before the next one
                    try:
                        self._loop.run(self._shutdown(), 5)
                    except Exception:  # noqa: BLE001
                        pass
                    self._sock = self._writer = self._reader = self._reader_task = None
                if attempt + 1 < tries:
                    if stop is not None and stop():
                        raise DeviceError("Bluetooth connection cancelled.") from e
                    deadline = time.monotonic() + 2.0
                    while time.monotonic() < deadline:
                        if stop is not None and stop():
                            raise DeviceError("Bluetooth connection cancelled.") from e
                        time.sleep(min(0.1, max(0.0, deadline - time.monotonic())))
        detail = str(last).strip() or type(last).__name__
        raise DeviceError(f"Couldn't open {self._name}'s Bluetooth serial port ({detail}). Make sure it is on, paired "
                          "and connected in Windows, and that no other companion app is using it.")

    def write(self, report_id: int, payload: bytes) -> None:
        payload = bytes(payload)
        self._log_tx(0, payload)

        async def send():
            self._writer.write_bytes(payload)
            await self._writer.store_async()
        try:
            self._loop.run(send(), WRITE_TIMEOUT_S)
        except DeviceError:
            raise
        except Exception as e:  # noqa: BLE001
            raise DeviceError(f"Writing to {self._name} failed ({e}).") from e

    def read(self, timeout_ms: int):
        if self.closed and self._q.empty():
            raise DeviceError("Bluetooth device disconnected.")
        try:
            data = self._q.get_nowait() if timeout_ms <= 0 else self._q.get(timeout=timeout_ms / 1000.0)
        except Empty:
            if self.closed:
                raise DeviceError("Bluetooth device disconnected.")
            return None
        if data is None:
            raise DeviceError("Bluetooth device disconnected.")
        self._log_rx(0, data)
        return 0, data

    def close(self) -> None:
        self.closed = True
        self._q.put(None)
        if self._closed_once:
            return
        self._closed_once = True
        try:
            if self._sock is not None or self._reader_task is not None:
                try:
                    self._loop.run(self._shutdown(), 5)
                except Exception:  # noqa: BLE001
                    pass
        finally:
            self._loop.stop()

    async def _shutdown(self):
        task, self._reader_task = self._reader_task, None
        writer, self._writer = self._writer, None
        reader, self._reader = self._reader, None
        sock, self._sock = self._sock, None
        if task is not None:
            task.cancel()
        for obj in (writer, reader, sock):
            if obj is not None:
                try:
                    obj.close()
                except Exception:  # noqa: BLE001
                    pass
        if task is not None:
            try:
                await asyncio.wait_for(task, timeout=1.0)
            except (asyncio.CancelledError, asyncio.TimeoutError, Exception):  # noqa: BLE001
                pass


# ---------------------------------------------------------------------------------------------- discovery
_ADDRESS_AT_END = re.compile(r"([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5})$")
_cache: tuple[float, list] | None = None
CACHE_S = 5.0
UNKNOWN_MAX_S = 30.0          # a "connected" kept only because the status couldn't be read lasts this long
_clock = time.monotonic       # a test replaces it
_unknown_since: dict = {}     # address -> when its status first couldn't be read (in a row)
_fail_since: float | None = None   # when Windows first couldn't be asked at all (in a row)


async def _paired_async() -> list[dict]:
    """Paired Bluetooth devices with separate classic/LE pairing and connection status."""
    from winrt.windows.devices.bluetooth import BluetoothConnectionStatus, BluetoothDevice, BluetoothLEDevice
    from winrt.windows.devices.enumeration import DeviceInformation
    found: dict[str, dict] = {}
    for kind, selector, opener in (
        ("classic", BluetoothDevice.get_device_selector_from_pairing_state(True), BluetoothDevice.from_id_async),
        ("le", BluetoothLEDevice.get_device_selector_from_pairing_state(True), BluetoothLEDevice.from_id_async),
    ):
        for d in await DeviceInformation.find_all_async_aqs_filter(selector):
            m = _ADDRESS_AT_END.search(str(d.id))
            if not m or not d.name:
                continue
            addr = m.group(1).upper()
            entry = found.setdefault(addr, {
                "name": str(d.name),
                "address": addr,
                "classic_paired": False,
                "classic_connected": False,
                "le_paired": False,
                "le_connected": False,
            })
            if not entry["name"]:
                entry["name"] = str(d.name)
            is_conn = False
            try:
                dev = await opener(d.id)
                if dev is not None:
                    is_conn = dev.connection_status == BluetoothConnectionStatus.CONNECTED
                    if hasattr(dev, "close"):
                        dev.close()
            except Exception:  # noqa: BLE001 - the status couldn't be read: unknown, not "disconnected"
                is_conn = False
                entry["unknown"] = True
            if kind == "classic":
                entry["classic_paired"] = True
                entry["classic_connected"] = entry["classic_connected"] or is_conn
            else:
                entry["le_paired"] = True
                entry["le_connected"] = entry["le_connected"] or is_conn
    return list(found.values())


def _paired_states():
    """The paired devices' states; [] when there is no Bluetooth support. None when Windows can't be asked (an
    exception): "unknown", so a caller keeps what it knew instead of dropping every paired device."""
    if not available():
        return []
    try:
        return asyncio.run(_paired_async())
    except Exception:  # noqa: BLE001 - discovery must never break the Device EQ tab
        return None


def paired_devices() -> list[tuple[str, str]]:
    """[(name, "AA:BB:CC:DD:EE:FF")] of the paired devices; [] when Bluetooth or the packages aren't there."""
    return [(d["name"], d["address"]) for d in (_paired_states() or [])]


def candidate(info) -> UsbCandidate:
    """The UsbCandidate the Device EQ tab keeps for a Bluetooth device; `path` says how to open it."""
    p = info.params
    bt_name = str(p.get("bt_name") or info.product or "")
    return UsbCandidate(0, 0, bt_name, "", p["address"], f"{PATH_PREFIX}{p['bt']}:{p['address']}:"
                        f"{int(bool(p.get('needs_audio')))}", -1, 0)


_bt_list_lock = threading.Lock()


def list_bluetooth(force: bool = False) -> list:
    """[(UsbCandidate, DeviceInfo)] for every paired FiiO device (cached for a few seconds: the tab polls)."""
    global _cache, _fail_since
    with _bt_list_lock:
        return _list_bluetooth_locked(force)


def _list_bluetooth_locked(force: bool = False) -> list:
    global _cache, _fail_since
    now = _clock()
    if not force and _cache is not None and now - _cache[0] < CACHE_S:
        return list(_cache[1])
    out = []
    states = _paired_states()
    if states is None:                      # Windows couldn't be asked: keep the last answer, ask again next time
        if _cache is None:
            return []
        if _fail_since is None:
            _fail_since = now
        kept = list(_cache[1])
        if now - _fail_since >= UNKNOWN_MAX_S:     # but not for ever: after that nothing is claimed to be connected
            kept = [(c, replace(i, params={**i.params, "connected": False})) for c, i in kept]
        return kept
    _fail_since = None
    for entry in states:
        if isinstance(entry, dict):
            name = entry["name"]
            address = entry["address"]
            connected = bool(entry.get("classic_connected") or entry.get("le_connected"))
            if entry.get("unknown") and not connected:      # a status that couldn't be read keeps what was known ...
                was = {i.params.get("address"): i.params.get("connected") for _c, i in (_cache[1] if _cache else [])}
                since = _unknown_since.setdefault(address, now)
                if was.get(address) is True and now - since < UNKNOWN_MAX_S:     # ... for a while
                    connected = True
            else:
                _unknown_since.pop(address, None)
            le_paired = bool(entry.get("le_paired"))
            info = bluetooth.identify_bluetooth(
                name, address, connected=connected, le_paired=le_paired, bt_name=name,
            )
        else:
            name, address = entry
            info = bluetooth.identify_bluetooth(name, address, bt_name=name)
        if info is not None:
            out.append((candidate(info), info))
    _cache = (now, out)
    return list(out)


def is_bluetooth(cand) -> bool:
    return str(getattr(cand, "path", "")).startswith(PATH_PREFIX)


IDLE_CLOSE_S = 20.0    # a connection is kept this long after its last use: the Retro Nano's LE side stops
                       # answering after about ten connect/disconnect cycles, so the tab must not reconnect per click


class _Lease:
    """What the Device EQ tab gets from open_transport: the shared transport of one device, whose close() only
    starts the idle timer."""

    def __init__(self, pool, key, transport):
        self._pool, self._key, self._t = pool, key, transport

    @property
    def is_ble(self) -> bool:
        return bool(getattr(self._t, "is_ble", False))

    @property
    def silence_error(self) -> str:
        return str(getattr(self._t, "silence_error", "") or "")

    def write(self, report_id: int, payload: bytes) -> None:
        try:
            self._t.write(report_id, payload)
        except DeviceError:
            self._pool.discard(self._key, self._t)   # a broken link is not reused
            raise

    def read(self, timeout_ms: int):
        try:
            return self._t.read(timeout_ms)
        except DeviceError:
            self._pool.discard(self._key, self._t)
            raise

    def report(self) -> str:
        return self._t.report()

    def close(self) -> None:
        self._pool.release(self._key, self._t)


class _Pool:
    def __init__(self, idle_s: float = IDLE_CLOSE_S):
        self.idle_s = idle_s
        self._lock = threading.Lock()
        self._key_locks: dict[str, threading.Lock] = {}
        self._items: dict = {}     # key -> [transport, timer or None]
        self._closed = False

    def _lock_for(self, key: str) -> threading.Lock:
        with self._lock:
            lk = self._key_locks.get(key)
            if lk is None:
                lk = threading.Lock()
                self._key_locks[key] = lk
            return lk

    def acquire(self, key: str, make):
        with self._lock_for(key):
            stale = None
            with self._lock:
                if self._closed:
                    raise DeviceError("Shutting down.")
                item = self._items.get(key)
                if item is not None:
                    if item[1] is not None:
                        item[1].cancel()
                        item[1] = None
                    if not item[0].closed:
                        return _Lease(self, key, item[0])
                    stale = item[0]
                    del self._items[key]
            if stale is not None:
                try:
                    stale.close()
                except Exception:  # noqa: BLE001
                    pass
            transport = make()
            with self._lock:
                if self._closed:
                    close_new = True
                else:
                    close_new = False
                    self._items[key] = [transport, None]
            if close_new:
                try:
                    transport.close()
                except Exception:  # noqa: BLE001
                    pass
                raise DeviceError("Shutting down.")
            return _Lease(self, key, transport)

    def release(self, key: str, transport) -> None:
        with self._lock:
            if self._closed:
                return
            item = self._items.get(key)
            if item is None or item[0] is not transport:
                return
            if item[1] is not None:
                item[1].cancel()
            timer = threading.Timer(self.idle_s, lambda: self._expire(key, transport, timer))
            timer.daemon = True
            item[1] = timer
            timer.start()

    def discard(self, key: str, transport) -> None:
        with self._lock_for(key):
            with self._lock:
                item = self._items.get(key)
                if item is not None and item[0] is transport:
                    del self._items[key]
                    if item[1] is not None:
                        item[1].cancel()
            # Closed here under _lock_for(key) so a reconnect can't start while the old link is still closing.
            try:
                transport.close()
            except Exception:  # noqa: BLE001
                pass

    def _expire(self, key: str, transport, timer) -> None:
        with self._lock_for(key):
            with self._lock:
                item = self._items.get(key)
                # Only the timer that is still armed may close: acquire() cancels it and clears item[1], but a timer
                # whose callback already started can't be cancelled and would close a transport just handed out.
                if item is None or item[0] is not transport or item[1] is not timer:
                    return
                del self._items[key]
            try:
                transport.close()
            except Exception:  # noqa: BLE001
                pass

    def drop_idle(self) -> int:
        """Expire only leases still idle when we take their key lock."""
        with self._lock:
            idle = [(key, t, timer) for key, (t, timer) in self._items.items() if timer is not None]
            busy = len(self._items) - len(idle)
        for key, transport, timer in idle:
            timer.cancel()
            self._expire(key, transport, timer)
        return busy

    def close_all(self) -> None:
        with self._lock:
            self._closed = True
            keys = list(self._items.keys())
        for key in keys:
            with self._lock_for(key):
                with self._lock:
                    item = self._items.pop(key, None)
                if item is not None:
                    transport, timer = item
                    if timer is not None:
                        timer.cancel()
                    try:
                        transport.close()
                    except Exception:  # noqa: BLE001
                        pass


POOL = _Pool()
atexit.register(POOL.close_all)


def open_transport(cand, stop: Callable[[], bool] | None = None):
    """The transport for a Bluetooth candidate made by candidate(); connects before returning (or reuses the
    connection still open from the last operation)."""
    try:
        _, kind, rest = str(cand.path).split(":", 2)
        address, needs_audio = rest.rsplit(":", 1)
    except ValueError as e:
        raise DeviceError("That isn't a Bluetooth device.") from e
    if kind == "ble":
        info = bluetooth.identify_bluetooth(cand.product, address)
        cmd_char = (info.params.get("ble_write_uuid") if info else None) or CMD_CHAR
        rsp_char = (info.params.get("ble_notify_uuid") if info else None) or RSP_CHAR
        return POOL.acquire(
            cand.path,
            lambda: BleGaiaTransport(address, cand.product, needs_audio == "1", stop=stop,
                                     cmd_char=cmd_char, rsp_char=rsp_char),
        )
    if kind == "spp":
        info = bluetooth.identify_bluetooth(cand.product, address)
        raw_frames = info is not None and info.family == "qudelix"
        # the older FiiO models frame with `FF 01`; a serial stream can cut or join frames, so those are split too
        versions = (1, *gaia3.VERSIONS) if info is not None and info.params.get("gaia") == 1 else gaia3.VERSIONS

        def _make_spp_or_ble():
            try:
                return SppGaiaTransport(address, cand.product, stop=stop, raw_frames=raw_frames,
                                        versions=versions)
            except DeviceError as err:
                # Some FiiO connect_mode=2 units (e.g. QCC51xx firmware like Retro Nano) omit Classic SPP
                # and expose their FiiO control channel on BLE GATT instead: fall back automatically.
                msg = str(err).lower()
                if (info is not None and info.family == "fiio_bt"
                        and ("gaia" in msg or "serial" in msg or "rfcomm" in msg or "service" in msg)):
                    cmd_char = info.params.get("ble_write_uuid") or CMD_CHAR
                    rsp_char = info.params.get("ble_notify_uuid") or RSP_CHAR
                    return BleGaiaTransport(address, cand.product, False, stop=stop,
                                            cmd_char=cmd_char, rsp_char=rsp_char)
                raise

        return POOL.acquire(cand.path, _make_spp_or_ble)
    raise DeviceError("There is no Bluetooth EQ channel for this device.")
