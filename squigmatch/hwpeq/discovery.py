"""Finding USB devices. UsbCandidate is what a platform reports for one HID interface; list_desktop() fills it from
hidapi."""
from __future__ import annotations

import re
import sys
import threading
from dataclasses import dataclass, replace

SD_LOCK = threading.Lock()
_held_streams = 0   # PortAudio streams of the app that a restart must not cut off (Bluetooth's silent stream)
_portaudio_down = False   # a restart ended PortAudio and could not start it again


def hold_stream(change: int) -> None:
    """+1 when such a stream is opened, -1 when it is closed. Call it holding SD_LOCK."""
    global _held_streams
    _held_streams = max(0, _held_streams + change)


def restart_portaudio(sd) -> bool:
    """PortAudio lists the devices once, when it starts: start it again, unless that would close a held stream
    (False). Call it holding SD_LOCK. Raises when it cannot be started."""
    global _portaudio_down
    if _held_streams:
        return False
    _portaudio_down = True
    try:
        sd._terminate()
    except Exception:  # noqa: BLE001 - it isn't running, e.g. the last start failed: just start it
        pass
    sd._initialize()
    _portaudio_down = False
    return True


def ensure_portaudio(sd) -> None:
    """Start PortAudio if the last restart failed; without it every call fails. Call it holding SD_LOCK."""
    if _portaudio_down:
        restart_portaudio(sd)


@dataclass(frozen=True)
class UsbCandidate:
    vid: int
    pid: int
    product: str
    manufacturer: str
    serial: str
    path: str       # hidapi path (desktop) or an Android device name
    interface: int
    usage_page: int
    usage: int = 0


def _candidate(d: dict) -> UsbCandidate:
    def text(v):
        return v.decode("utf-8", "replace") if isinstance(v, bytes) else (v or "")
    iface = d.get("interface_number", -1)
    return UsbCandidate(
        int(d.get("vendor_id", 0) or 0),
        int(d.get("product_id", 0) or 0),
        text(d.get("product_string")),
        text(d.get("manufacturer_string")),
        text(d.get("serial_number")),
        text(d.get("path")),
        int(-1 if iface is None else iface),
        int(d.get("usage_page", 0) or 0),
        int(d.get("usage", 0) or 0),
    )


def _rank(c: UsbCandidate) -> int:
    """Lower is better. A PEQ interface is a vendor-defined HID collection (usage page >= 0xFF00); the consumer
    and generic-desktop collections are what the OS already owns. Page 0xFF00 itself beats the other vendor pages:
    the Retro Nano has 0xFF00 on interface 3 and 0xFFA0 on interface 2, and only 0xFF00 takes the EQ reports.
    Within 0xFF00, vendor usage 1 (the standard command/output collection) beats other/unset usages."""
    if c.usage_page == 0xFF00:
        if c.usage == 1:
            return -2
        return -1 if c.usage > 0 else 0
    return 1 if c.usage_page > 0xFF00 else 2


def _rank_key(c: UsbCandidate) -> tuple[int, int]:
    return (_rank(c), 0 if c.usage == 1 else (1 if c.usage > 0 else 2))


def _read_descriptor_reports(path: str):
    """Best-effort parsed HID report descriptor for `path`, or None if unavailable."""
    try:
        import hid
        from . import probe
        dev = hid.device()
        try:
            dev.open_path(path if isinstance(path, bytes) else str(path).encode())
            raw = dev.get_report_descriptor()
        finally:
            try:
                dev.close()
            except OSError:
                pass
        return probe.parse_report_descriptor(bytes(raw)) if raw else None
    except Exception:  # noqa: BLE001 - fall back to usage-page ranking when descriptor cannot be read
        return None


def _descriptor_rank(c: UsbCandidate, info, descriptor_reports) -> tuple[int, int]:
    """Rank HID collections by I/O capability and report_id match so Feature-only (BTR17 MQA) or Input-only
    (media keys) collections never beat the bidirectional PEQ collection."""
    if not descriptor_reports:
        return (1, 1)
    kinds = {r.get("kind") for r in descriptor_reports}
    io_tier = 0 if ("input" in kinds and "output" in kinds) else 2
    want_rid = info.params.get("report_id")
    rid_tier = (
        0 if want_rid is not None and any(r.get("kind") == "output" and r.get("id") == want_rid
                                          for r in descriptor_reports)
        else 1
    )
    return (io_tier, rid_tier)


def pick_interfaces(candidates, identify, descriptor_fn=None) -> list:
    """One (candidate, info) per physical device, preferring the vendor-page interface (and bidirectional
    report-descriptor collections when `descriptor_fn` is provided) when there are several. All interfaces of
    one device share a key."""
    groups: dict = {}
    for c in candidates:
        info = identify(c)
        groups.setdefault(info.key, []).append((c, info))
    out = []
    for group in groups.values():
        if descriptor_fn is not None and len(group) > 1 and any(i.supported for _c, i in group):
            best = min(
                group,
                key=lambda item: (*_descriptor_rank(item[0], item[1], descriptor_fn(item[0].path)),
                                  *_rank_key(item[0])),
            )
        else:
            best = min(group, key=lambda item: _rank_key(item[0]))
        out.append(best)
    return out


def list_desktop(read_descriptors: bool = True) -> list:
    """[(UsbCandidate, DeviceInfo)] for every attached USB device with a HID interface; [] if hidapi is missing.

    `read_descriptors=False` is enumeration only: no HID device is opened (the interface is picked by usage page)."""
    try:
        import hid
    except ImportError:
        return []
    from .registry import identify
    try:
        found = [_candidate(d) for d in hid.enumerate()]
    except OSError:
        return []
    return pick_interfaces(found, identify, descriptor_fn=_read_descriptor_reports if read_descriptors else None)


def _model_key(text: str) -> str:
    """Normalize a model/product string for USB-vs-BT combo correlation."""
    cleaned = re.sub(r"\(bluetooth\)|bluetooth|snowsky|jadeaudio|fiio", "", str(text or ""), flags=re.IGNORECASE)
    return re.sub(r"[^A-Z0-9]+", "", cleaned.upper())


def _device_model_keys(cand: UsbCandidate, info) -> set[str]:
    return {_model_key(x) for x in (cand.product, getattr(info, "product", ""), getattr(info, "model", ""))} - {""}


def list_presence_desktop() -> list:
    """Who is here right now, for the quiet refresh while Device EQ is hidden: list_all_desktop() with enumeration and
    Windows' own Bluetooth connection status only. No HID device is opened, nothing is written to any device, and the
    Bluetooth status is read fresh (not from the 10 s cache), so a device switched off shows within a poll."""
    return list_all_desktop(read_descriptors=False, fresh_bluetooth=True)


def list_all_desktop(read_descriptors: bool = True, fresh_bluetooth: bool = False) -> list:
    """list_desktop() plus the paired Bluetooth devices SquigMatch can talk to (Windows, when bleak and winrt are
    there). Bluetooth entries have vid = pid = 0, key "bt:..." and a candidate whose path starts with "bt:"."""
    found = list_desktop(read_descriptors)
    usb_keys = set()
    for uc, uinfo in found:
        usb_keys.update(_device_model_keys(uc, uinfo))
    try:
        from . import bt_windows
        bt_found = bt_windows.list_bluetooth(force=fresh_bluetooth)
        for bc, binfo in bt_found:
            if _device_model_keys(bc, binfo) & usb_keys:
                params = {**binfo.params, "usb_present": True}
            else:
                params = {k: v for k, v in binfo.params.items() if k != "usb_present"}
            found.append((bc, replace(binfo, params=params)))
    except Exception:  # noqa: BLE001 - Bluetooth must never take the USB list down
        pass
    return found


# ---------------------------------------------------------------------------------------------- audio or not
AUDIO_WORDS = ("DAC", "AUDIO", "HIFI", "HI-FI", "AMP", "HEADPHONE", "HEADSET", "DSP", "SOUND", "USB-C", "CX3199",
               "ES9", "CS431", "AK44", "TYPE-C")
NOT_AUDIO_WORDS = ("RECEIVER", "KEYBOARD", "MOUSE", "GAMEPAD", "CONTROLLER", "TOUCHPAD", "TRACKPAD", "PEN",
                   "FINGERPRINT")


def audio_output_names() -> list[str]:
    """Names of the audio output devices the OS reports; [] if sounddevice is missing or fails. Never raises."""
    try:
        import sounddevice
        with SD_LOCK:
            ensure_portaudio(sounddevice)
            devices = sounddevice.query_devices()
        return [str(d.get("name", "")) for d in devices if d.get("max_output_channels", 0) > 0]
    except Exception:
        return []


USB_PATH_PROP = "{b3f8fa53-0004-438e-9003-51a46e139bfc},2"   # an audio endpoint's device path: "{1}.USB\VID_..."


def audio_usb_ids(reader=None) -> set[tuple[int, int]]:
    """(VID, PID) of every active USB audio output in Windows MMDevices registry. A DAC whose name says nothing
    about audio ("NICEHCK NK1 MAX") is still found this way. Empty off Windows; never raises."""
    try:
        from .. import apo_outputs
        if reader is None:
            if sys.platform != "win32":
                return set()
            reader = apo_outputs.WinRegistryReader()
        ids = set()
        for guid in reader.subkeys(apo_outputs.RENDER_KEY):
            base = rf"{apo_outputs.RENDER_KEY}\{guid}"
            state = reader.values(base).get("DeviceState")
            if isinstance(state, int) and (state & apo_outputs.STATE_MASK) != apo_outputs.STATE_ACTIVE:
                continue
            path = reader.values(rf"{base}\Properties").get(USB_PATH_PROP)
            m = re.search(r"VID_([0-9A-F]{4})&PID_([0-9A-F]{4})", str(path or "").upper())
            if m:
                ids.add((int(m.group(1), 16), int(m.group(2), 16)))
        return ids
    except Exception:  # noqa: BLE001 - the list just falls back to the name checks
        return set()


def _words(text: str) -> list[str]:
    import re
    return [w for w in re.split(r"[^A-Z0-9-]+", text.upper()) if w]


def looks_like_audio(c: UsbCandidate, info, output_names=(), audio_ids=()) -> bool:
    """Is this probably a DAC/dongle/headphone amp, rather than a mouse or keyboard receiver? Used to hide the
    rest of the HID list by default. `audio_ids`: (VID, PID) pairs the OS has an audio output for."""
    if info.family != "unsupported":
        return True
    if (c.vid, c.pid) in audio_ids:
        return True
    if info.params.get("audio"):
        return True
    product = (c.product or "").upper()
    words = _words(product)
    if any(w in NOT_AUDIO_WORDS for w in words):
        return False
    if len(product.strip()) >= 3:
        p = product.strip()
        for n in output_names:
            n = str(n).upper()
            if p in n or (len(n.strip()) >= 3 and n.strip() in p):
                return True
    return any(w == a or w.startswith(a) for w in words for a in AUDIO_WORDS)
