"""Windows output devices (for Equalizer APO's per-device profiles) and which profile each one uses.

list_outputs() reads the render endpoints Windows keeps under HKLM\\...\\MMDevices\\Audio\\Render. It never
raises and returns [] on other platforms. Assignments are stored in apo-outputs.json in SquigMatch's config
folder: {"default": file | null, "outputs": {guid: {"file": ..., "label": ...}}}.
"""
from __future__ import annotations

import json
import sys
from dataclasses import dataclass
from pathlib import Path

from . import safe_file, squig

RENDER_KEY = r"SOFTWARE\Microsoft\Windows\CurrentVersion\MMDevices\Audio\Render"
CLSID_KEY = r"SOFTWARE\Classes\CLSID"
FRIENDLY_NAME = "{a45c254e-df1c-4efd-8020-67d146a850e0},2"
INTERFACE_NAME = "{b3f8fa53-0004-438e-9003-51a46e139bfc},6"
STATE_ACTIVE = 1


@dataclass(frozen=True)
class Output:
    guid: str                      # the braced endpoint GUID, "{8a2c...}"
    name: str                      # "Headphones"
    device: str                    # "FIIO KA15"
    state: int                     # 1 = active; anything else is disabled / unplugged / not present
    apo_installed: bool | None     # None when unknown

    @property
    def active(self) -> bool:
        return self.state == STATE_ACTIVE

    @property
    def label(self) -> str:
        if self.name and self.device and self.name != self.device:
            return f"{self.name} ({self.device})"
        return self.name or self.device or self.guid


class RegistryReader:
    """What list_outputs needs from the registry: key names and value dicts. Tests substitute a fake."""

    def subkeys(self, path: str) -> list[str]:
        raise NotImplementedError

    def values(self, path: str) -> dict:
        raise NotImplementedError

    def default_value(self, path: str):
        return self.values(path).get("")


class WinRegistryReader(RegistryReader):
    def __init__(self):
        import winreg
        self._w = winreg
        self._flags = winreg.KEY_READ | winreg.KEY_WOW64_64KEY

    def _open(self, path):
        return self._w.OpenKey(self._w.HKEY_LOCAL_MACHINE, path, 0, self._flags)

    def subkeys(self, path):
        out = []
        try:
            with self._open(path) as k:
                i = 0
                while True:
                    try:
                        out.append(self._w.EnumKey(k, i))
                    except OSError:
                        break
                    i += 1
        except OSError:
            pass
        return out

    def values(self, path):
        out = {}
        try:
            with self._open(path) as k:
                i = 0
                while True:
                    try:
                        name, data, _t = self._w.EnumValue(k, i)
                    except OSError:
                        break
                    out[name] = data
                    i += 1
        except OSError:
            pass
        return out

    def default_value(self, path):
        try:
            with self._open(path) as k:
                return self._w.QueryValueEx(k, "")[0]
        except OSError:
            return None


STATE_MASK = 0xF  # DeviceState keeps flags in its high bits; the state itself is the low nibble


def _fx_strings(values: dict) -> list[str]:
    out = []
    for v in values.values():
        if isinstance(v, str):
            out.append(v.strip().casefold())
        elif isinstance(v, (list, tuple)):  # REG_MULTI_SZ
            out += [x.strip().casefold() for x in v if isinstance(x, str)]
    return out


def _apo_clsids(reader: RegistryReader, candidates) -> set[str]:
    """Which of the CLSIDs the endpoints reference belong to Equalizer APO. Only those keys are opened:
    walking all of HKLM\\...\\CLSID takes a noticeable fraction of a second."""
    found = set()
    for c in candidates:
        if not (c.startswith("{") and c.endswith("}") and len(c) == 38):
            continue
        default = reader.default_value(f"{CLSID_KEY}\\{c}")
        if isinstance(default, str) and "equalizerapo" in default.replace(" ", "").casefold():
            found.add(c)
    return found


def _text(v) -> str:
    return v.strip() if isinstance(v, str) else ""


def parse_outputs(reader: RegistryReader) -> list[Output]:
    """Read every render endpoint through `reader`. Active ones come first, then by label."""
    raw = []
    for guid in reader.subkeys(RENDER_KEY):
        if not (guid.startswith("{") and guid.endswith("}")):
            continue
        base = f"{RENDER_KEY}\\{guid}"
        props = reader.values(f"{base}\\Properties")
        state = reader.values(base).get("DeviceState")
        raw.append((guid, props, state, _fx_strings(reader.values(f"{base}\\FxProperties"))))
    clsids = _apo_clsids(reader, {v for *_x, fx in raw for v in fx})
    outs = []
    for guid, props, state, fx in raw:
        installed = None if not clsids else any(v in clsids for v in fx)
        outs.append(Output(guid, _text(props.get(FRIENDLY_NAME)), _text(props.get(INTERFACE_NAME)),
                           state & STATE_MASK if isinstance(state, int) else 0, installed))
    outs.sort(key=lambda o: (not o.active, o.label.casefold()))
    return outs


def list_outputs(reader: RegistryReader | None = None) -> list[Output]:
    try:
        if reader is None:
            if sys.platform != "win32":
                return []
            reader = WinRegistryReader()
        return parse_outputs(reader)
    except Exception:  # noqa: BLE001 - best effort; the caller treats [] as "unknown"
        return []


# ---------------------------------------------------------------------------------------------- assignments
def assignments_path() -> Path:
    return squig.CONFIG_DIR / "apo-outputs.json"


def load_assignments(path: Path | None = None) -> dict:
    """{"default": file | None, "outputs": {guid: {"file", "label"}}}; a missing or corrupt file reads as empty."""
    empty = {"default": None, "outputs": {}}
    try:
        data = json.loads((path or assignments_path()).read_text(encoding="utf-8"))
        default = data.get("default")
        outputs = {}
        for guid, entry in (data.get("outputs") or {}).items():
            if isinstance(guid, str) and isinstance(entry, dict) and isinstance(entry.get("file"), str) and entry["file"]:
                outputs[guid] = {"file": entry["file"], "label": str(entry.get("label") or guid)}
        return {"default": default if isinstance(default, str) and default else None, "outputs": outputs}
    except (OSError, ValueError, AttributeError, TypeError):
        return empty


WHAT = "the list of which output uses which profile"


def _parse(raw: bytes) -> dict:
    data = safe_file.parse_json(raw)
    if not isinstance(data, dict):
        raise ValueError("not an assignment file")
    return data


def save_assignments(data: dict, path: Path | None = None) -> bool:
    """Save under a lock, in one step. False when it could not be saved; a file that can't be read is left as it is.
    Which output uses which file is what config.txt says (callers hold apo_push.apo_lock() from reading it to here);
    only an output's name is kept from the file when the caller knows it by nothing better than its id."""
    path = path or assignments_path()
    try:
        with safe_file.editing(path, WHAT, _parse) as (old, _raw):
            known = (old or {}).get("outputs")
            outputs = {g: dict(e) for g, e in data.get("outputs", {}).items()}
            for guid, entry in outputs.items():
                was = known.get(guid) if isinstance(known, dict) else None
                if entry.get("label") == guid and isinstance(was, dict) and was.get("label"):
                    entry["label"] = was["label"]
            out = {**data, "outputs": outputs}
            safe_file.save(path, WHAT, json.dumps(out, indent=2, ensure_ascii=False).encode("utf-8"))
        return True
    except OSError:
        return False


def apply_choice(assignments: dict, choice: str | None, filename: str, label: str = "") -> dict:
    """New assignments after pushing `filename`. `choice` is None for the default ("All outputs" /
    "All other outputs") or an endpoint GUID. The input is not modified."""
    out = {"default": assignments.get("default"),
           "outputs": {g: dict(e) for g, e in assignments.get("outputs", {}).items()}}
    if choice is None:
        out["default"] = filename
    else:
        out["outputs"][choice] = {"file": filename, "label": label or choice}
    return out


def remove_assignment(assignments: dict, guid: str | None) -> dict:
    """New assignments with one output's profile (guid) or the default (None) removed."""
    out = {"default": assignments.get("default"),
           "outputs": {g: dict(e) for g, e in assignments.get("outputs", {}).items()}}
    if guid is None:
        out["default"] = None
    else:
        out["outputs"].pop(guid, None)
    return out


def shown_labels(outputs, assignments) -> dict[str, str]:
    """{guid casefolded: the name to show}, for the listed outputs and the ones only remembered. Outputs the user can
    see (pickable or remembered with a profile) that share a name get the start of their id after it, so the user can
    tell which one is meant."""
    names = {o.guid.casefold(): o.label for o in outputs}
    for guid, entry in assignments.get("outputs", {}).items():
        names.setdefault(guid.casefold(), entry["label"])
    visible = {o.guid.casefold() for o in pickable(outputs, assignments)}
    visible |= {g.casefold() for g in assignments.get("outputs", {})}
    groups: dict[str, list[str]] = {}
    for guid, label in names.items():
        if guid in visible:
            groups.setdefault(label.casefold(), []).append(guid)
    for group in (g for g in groups.values() if len(g) > 1):
        ids = {g: g.strip("{}").replace("-", "") for g in group}
        length = next((n for n in (4, 8) if len({i[:n] for i in ids.values()}) == len(group)), None)
        for guid in group:
            names[guid] = f"{names[guid]} [id {ids[guid][:length]}]"
    return names


def pickable(outputs, assignments) -> list[Output]:
    """The outputs worth offering: connected ones and ones that already have a profile. Windows remembers
    every output it has ever seen (old monitors, Bluetooth headsets, each USB port a DAC was plugged into),
    which runs to dozens of entries."""
    assigned = {g.casefold() for g in assignments.get("outputs", {})}
    return [o for o in outputs if o.active or o.guid.casefold() in assigned]


def per_output_files(assignments: dict) -> dict[str, str]:
    return {g: e["file"] for g, e in assignments.get("outputs", {}).items()}
