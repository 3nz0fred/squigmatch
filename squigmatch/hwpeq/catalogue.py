"""The device catalogue: a signed JSON list of device definitions that is updated without an app release.

Protocol code still ships with the app; the catalogue only adds or overrides device DEFINITIONS (which USB ids use
which WalkPlay scheme, FiiO or KT Micro model parameters) for the protocol families the app already implements.

    {"schema": 1, "version": 3, "min_app": "9.0.4", "devices": [{"family": "walkplay", "vid": ..., "pid": ...,
                                                                  "name": "...", "scheme": 16}, ...]}

Published as the `devices` GitHub release (catalogue.json + catalogue.json.sig, an Ed25519 signature over the exact
file bytes by the same key that signs app releases). The downloaded copy is cached in the config folder and
verified again every time it is loaded. The whole file is ignored when its signature, schema or min_app is wrong;
a single invalid entry is skipped with a reason and the rest still load. Everything in it is treated as hostile:
types and ranges are checked by each family's from_catalogue(entry), which raises ValueError with the reason.
Never raises to callers: problems end up in status().

Schema 2 (`devices/catalogue-v2.json`, published next to the v1 file as catalogue-v2.json + .sig) carries the same
entries plus a full description of each DAC (limits per filter type, tested-by, status, named quirks; see devspec.py
and devices/README.md). This app reads v2 first and falls back to v1 when v2 is missing, unsigned, too new or
unusable; installed apps that only know v1 keep reading catalogue.json untouched. The two files are cached and
verified separately (device-catalogue-v2.json and device-catalogue.json).
"""
from __future__ import annotations

import base64
import json
import math
import os
import re
import threading
import time
from dataclasses import dataclass
from datetime import datetime, timezone

from .. import file_lock, safe_file, updates

CATALOGUE_URL = f"https://github.com/{updates.REPO}/releases/download/devices/catalogue.json"
SIGNATURE_URL = CATALOGUE_URL + ".sig"
CATALOGUE_V2_URL = f"https://github.com/{updates.REPO}/releases/download/devices/catalogue-v2.json"
SIGNATURE_V2_URL = CATALOGUE_V2_URL + ".sig"
FILE_NAME = "device-catalogue.json"
SIG_NAME = FILE_NAME + ".sig"
FILE_NAME_V2 = "device-catalogue-v2.json"
SIG_NAME_V2 = FILE_NAME_V2 + ".sig"
STATE_NAME = "device-catalogue-state.json"
SCHEMA = 1
SCHEMA_V2 = 2
MAX_BYTES = 256 * 1024
MAX_SIG_BYTES = 1024
MAX_DEVICES = 2000
MAX_STATUS_SKIPPED = 50
REFRESH_INTERVAL = 24 * 3600.0
TIMEOUT = 15.0
FAMILIES = ("walkplay", "fiio", "ktmicro", "moondrop", "qudelix")

_TOKEN = re.compile(r"^[A-Z0-9][A-Z0-9 \-]{0,29}$")
_MISSING = object()


class CatalogueError(Exception):
    """The whole catalogue file is unusable; str(e) says why in plain words."""


class SaveError(Exception):
    """A verified list that could not be written here. Not counted as a completed check."""


@dataclass(frozen=True)
class Entry:
    family: str       # "walkplay" | "fiio" | "ktmicro", or (schema 2, status "planned") "moondrop" | "moondrop_freedsp1"
    vid: int
    pid: int
    tokens: tuple
    obj: object       # what the family's from_catalogue / from_spec built (a Scheme wrapper, a fiio or ktmicro Model)
    spec: object = None   # schema 2: the devspec.Spec (planned entries have only this)

    @property
    def planned(self) -> bool:
        return self.spec is not None and self.spec.planned


# ---------------------------------------------------------------------------------------------- validation helpers
def _is_int(v) -> bool:
    return isinstance(v, int) and not isinstance(v, bool)


def _is_num(v) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool) and math.isfinite(v)


def get_int(entry: dict, key: str, lo: int, hi: int, default=_MISSING) -> int:
    v = entry.get(key, default)
    if v is _MISSING:
        raise ValueError(f"missing '{key}'")
    if not _is_int(v) or not lo <= v <= hi:
        raise ValueError(f"'{key}' must be a whole number from {lo} to {hi}")
    return v


def get_bool(entry: dict, key: str, default: bool) -> bool:
    v = entry.get(key, default)
    if not isinstance(v, bool):
        raise ValueError(f"'{key}' must be true or false")
    return v


def get_range(entry: dict, key: str, lo: float, hi: float, default: tuple, allow_equal: bool = False) -> tuple:
    """[min, max] with lo <= min < max <= hi (min == max too when `allow_equal`)."""
    v = entry.get(key, default)
    if (not isinstance(v, (list, tuple)) or len(v) != 2 or not all(_is_num(x) for x in v)
            or not lo <= v[0] <= hi or not (v[0] <= v[1] if allow_equal else v[0] < v[1]) or v[1] > hi):
        raise ValueError(f"'{key}' must be [min, max] within {lo:g} to {hi:g}, "
                         f"min {'at most' if allow_equal else 'below'} max")
    return (float(v[0]), float(v[1]))


def get_choice(entry: dict, key: str, choices, default=_MISSING):
    v = entry.get(key, default)
    if v is _MISSING:
        raise ValueError(f"missing '{key}'")
    if not isinstance(v, str) or v not in choices:
        raise ValueError(f"'{key}' must be one of {', '.join(str(c) for c in choices)}")
    return v


def common(entry: dict) -> dict:
    """The keys every entry has: vid, pid, name, tokens, verified, note (validated)."""
    name = entry.get("name")
    if not isinstance(name, str) or not 1 <= len(name.strip()) <= 60 or not name.isprintable():
        raise ValueError("'name' must be text of 1 to 60 characters")
    note = entry.get("note", "")
    if not isinstance(note, str) or len(note) > 300 or not note.isprintable():
        raise ValueError("'note' must be text of at most 300 characters")
    tokens = entry.get("tokens", [])
    if (not isinstance(tokens, list) or len(tokens) > 8
            or not all(isinstance(t, str) and _TOKEN.match(t) for t in tokens)):
        raise ValueError("'tokens' must be a list of up to 8 upper-case words")
    return {"vid": get_int(entry, "vid", 0, 0xFFFF), "pid": get_int(entry, "pid", 0, 0xFFFF), "name": name.strip(),
            "tokens": tuple(tokens), "verified": get_bool(entry, "verified", False), "note": note.strip()}


def has_word(upper_product: str, token: str) -> bool:
    return re.search(rf"(?<![A-Z0-9]){re.escape(token)}(?![A-Z0-9])", upper_product) is not None


def build_entry(entry, schema: int = SCHEMA) -> Entry:
    """One catalogue entry -> Entry. ValueError with a readable reason when it isn't valid."""
    if not isinstance(entry, dict):
        raise ValueError("not an object")
    if schema == SCHEMA_V2:
        return build_entry_v2(entry)
    family = entry.get("family")
    if family not in FAMILIES:
        raise ValueError(f"unknown family {family!r}" if isinstance(family, str) else "missing 'family'")
    from .registry import family_module
    module = family_module(family)
    c = common(entry)
    return Entry(family, c["vid"], c["pid"], c["tokens"], module.from_catalogue(entry))


def build_entry_v2(entry: dict) -> Entry:
    """One schema-2 entry -> Entry (family-specific fields as in schema 1, plus the device description)."""
    from . import devspec
    from .registry import family_module
    spec = devspec.parse_spec(entry)
    if spec.planned:
        return Entry(spec.family, spec.vid, spec.pid, spec.tokens, spec, spec)
    module = family_module(spec.family)
    return Entry(spec.family, spec.vid, spec.pid, spec.tokens, module.from_spec(spec, entry), spec)


def schema_of(raw: bytes) -> int:
    """The schema number a catalogue file says it has (1 when it says nothing readable)."""
    try:
        v = json.loads(raw.decode("utf-8")).get("schema")
    except (ValueError, RecursionError, AttributeError):
        return SCHEMA
    return v if _is_int(v) and v in (SCHEMA, SCHEMA_V2) else SCHEMA


def parse(raw: bytes, app_version: str | None = None, check_app: bool = True,
          schema: int = SCHEMA) -> tuple[int, list, list]:
    """(version, entries, skipped reasons) of catalogue bytes whose signature was already checked.
    `schema` is the format the file must have (1 for catalogue.json, 2 for catalogue-v2.json).
    CatalogueError when the file as a whole can't be used."""
    if len(raw) > MAX_BYTES:
        raise CatalogueError("The device list is larger than 256 KB.")
    try:
        data = json.loads(raw.decode("utf-8"))
    except (ValueError, RecursionError):
        raise CatalogueError("The device list is not valid JSON.") from None
    if not isinstance(data, dict):
        raise CatalogueError("The device list is not a JSON object.")
    if data.get("schema") != schema or isinstance(data.get("schema"), bool):
        raise CatalogueError(f"The device list uses format {data.get('schema')!r}; this version reads format "
                             f"{schema}.")
    version = data.get("version")
    if not _is_int(version) or not 1 <= version <= 2 ** 31:
        raise CatalogueError("The device list has no valid version number.")
    min_app = data.get("min_app", "0.0.0")
    try:
        needs = updates.parse_version(min_app)
    except ValueError:
        raise CatalogueError("The device list has an unreadable min_app.") from None
    if check_app and needs > updates.parse_version(app_version or updates.__version__):
        raise CatalogueError(f"The device list needs SquigMatch {min_app} or newer.")
    devices = data.get("devices")
    if not isinstance(devices, list):
        raise CatalogueError("The device list has no 'devices' list.")
    entries, skipped = [], []
    for i, raw_entry in enumerate(devices):
        if i >= MAX_DEVICES:
            skipped.append(f"entries after {MAX_DEVICES} ignored")
            break
        try:
            entries.append(build_entry(raw_entry, schema))
        except ValueError as e:
            label = raw_entry.get("name") if isinstance(raw_entry, dict) else None
            skipped.append(f"entry {i + 1}" + (f" ({str(label)[:40]})" if isinstance(label, str) else "") + f": {e}")
        except Exception as e:  # noqa: BLE001 - hostile input must never break loading
            skipped.append(f"entry {i + 1}: {type(e).__name__}")
    return version, entries, skipped


def verify(raw: bytes, signature_b64) -> None:
    """CatalogueError unless `signature_b64` is a valid signature of `raw` by the SquigMatch update key."""
    from .. import ed25519
    try:
        sig = base64.b64decode(str(signature_b64).strip(), validate=True)
        pub = base64.b64decode(updates.UPDATE_PUBLIC_KEY, validate=True)
        ok = ed25519.verify(pub, raw, sig)
    except (ValueError, TypeError):
        ok = False
    if not ok:
        raise CatalogueError("The device list is not signed by SquigMatch.")


# ---------------------------------------------------------------------------------------------- state
_lock = threading.RLock()
_refresh_lock = threading.Lock()
_loaded = {"stamp": object(), "version": 0, "schema": 0, "entries": [], "skipped": [], "error": None,
           "fallback": None}
_net = {"error": None, "checked": None}   # checked: epoch seconds of the last completed download


def _dir():
    from .. import squig
    return squig.CONFIG_DIR


def _stamp(path):
    try:
        st = os.stat(path)
        return (st.st_mtime_ns, st.st_size)
    except OSError:
        return None


def _load_file(d, file_name: str, sig_name: str, schema: int):
    """(version, entries, skipped, error) of one cached file, or None when there is no such file. Verified here."""
    path = d / file_name
    st = _stamp(path)
    if st is None:
        return None
    try:
        if st[1] > MAX_BYTES:
            raise CatalogueError("The device list is larger than 256 KB.")
        if _stamp(d / sig_name) is None:
            raise CatalogueError("The device list has no signature.")
        raw = path.read_bytes()
        verify(raw, (d / sig_name).read_text(encoding="ascii", errors="replace")[:MAX_SIG_BYTES])
        version, entries_, skipped = parse(raw, schema=schema)
        return version, entries_, skipped, None
    except CatalogueError as e:
        return 0, [], [], str(e)
    except OSError as e:
        return 0, [], [], f"The device list could not be read: {e.strerror or type(e).__name__}"


def _load_cached() -> None:
    """(Re)load the cached files when they changed: schema 2 first, schema 1 when 2 is missing or unusable.
    Caller holds _lock."""
    d = _dir()
    stamp = (str(d), _stamp(d / FILE_NAME_V2), _stamp(d / SIG_NAME_V2), _stamp(d / FILE_NAME), _stamp(d / SIG_NAME))
    if stamp == _loaded["stamp"]:
        return
    new = {"stamp": stamp, "version": 0, "schema": 0, "entries": [], "skipped": [], "error": None, "fallback": None}
    first_error = None
    for schema, fname, sname in ((SCHEMA_V2, FILE_NAME_V2, SIG_NAME_V2), (SCHEMA, FILE_NAME, SIG_NAME)):
        got = _load_file(d, fname, sname, schema)
        if got is None:
            continue
        version, entries_, skipped, error = got
        if error is None:
            new.update({"version": version, "schema": schema, "entries": entries_, "skipped": skipped})
            new["fallback"] = first_error
            break
        first_error = first_error or error
    else:
        new["error"] = first_error
    _loaded.update(new)


def reset() -> None:
    """Forget everything in memory (the next call reloads from disk). Used by tests."""
    with _lock:
        _loaded.update({"stamp": object(), "version": 0, "schema": 0, "entries": [], "skipped": [], "error": None,
                        "fallback": None})
        _net.update({"error": None, "checked": None})


def entries(family: str) -> list:
    """The valid downloaded entries of one family, in file order. Never raises."""
    try:
        with _lock:
            _load_cached()
            return [e for e in _loaded["entries"] if e.family == family]
    except Exception:  # noqa: BLE001
        return []


def _best(cands, c):
    """The entry for UsbCandidate `c` among `cands`, or None. Exact vid+pid first (an entry whose tokens match the
    product name beats one without tokens), then entries of the same vid whose tokens appear in the product name."""
    if not cands:
        return None
    up = c.product.upper()
    same = [e for e in cands if e.vid == c.vid and e.pid == c.pid]
    for e in same:
        if e.tokens and any(has_word(up, t) for t in e.tokens):
            return e
    for e in same:
        if not e.tokens:
            return e
    for e in cands:
        # walkplay vids are shared by many makers, so a name alone never claims a walkplay device
        if e.vid == c.vid and e.tokens and e.family != "walkplay" and any(has_word(up, t) for t in e.tokens):
            return e
    return None


def match(family: str, c):
    """The object (Scheme wrapper or Model) of the catalogue entry for UsbCandidate `c`, or None."""
    try:
        e = _best(entries(family), c)
        return e.obj if e is not None else None
    except Exception:  # noqa: BLE001 - identify() must never fail because of the catalogue
        return None


def best_entry(c):
    """The catalogue Entry (any family, planned ones too) for UsbCandidate `c`, or None. Never raises."""
    try:
        with _lock:
            _load_cached()
            return _best(list(_loaded["entries"]), c)
    except Exception:  # noqa: BLE001
        return None


def _iso(epoch) -> str | None:
    return datetime.fromtimestamp(epoch, timezone.utc).astimezone().isoformat(timespec="seconds") if epoch else None


def _read_checked() -> float | None:
    try:
        v = json.loads((_dir() / STATE_NAME).read_text(encoding="utf-8")).get("checked")
        return float(v) if _is_num(v) else None
    except (OSError, ValueError, AttributeError):
        return None


def status() -> dict:
    """{"version", "source", "devices", "checked", "error", "skipped"}; see the module docstring. The keys are
    the ones the desktop UI and the Android app read: new information goes in details(), not here."""
    with _lock:
        try:
            _load_cached()
        except Exception as e:  # noqa: BLE001
            _loaded.update({"version": 0, "schema": 0, "entries": [], "skipped": [], "error": f"{type(e).__name__}",
                            "fallback": None})
        checked = _net["checked"] or _read_checked()
        v = _loaded["version"]
        return {"version": v, "source": "downloaded" if v else "built-in", "devices": len(_loaded["entries"]),
                "checked": _iso(checked), "error": _net["error"] or _loaded["error"],
                "skipped": list(_loaded["skipped"][:MAX_STATUS_SKIPPED])}


def details() -> dict:
    """What status() leaves out: {"schema": the format of the file in use (0 = none, built-in only), "fallback": why
    the schema-2 file wasn't used when the schema-1 one is (None otherwise), "planned": names of the devices that are
    recognised but have no driver yet}."""
    with _lock:
        try:
            _load_cached()
        except Exception:  # noqa: BLE001
            return {"schema": 0, "fallback": None, "planned": []}
        return {"schema": _loaded["schema"], "fallback": _loaded["fallback"],
                "planned": [e.spec.name for e in _loaded["entries"] if e.planned]}


# ---------------------------------------------------------------------------------------------- download
def _fetch(url: str, limit: int) -> bytes:
    """GET `url`; at most `limit` bytes, else CatalogueError. The one place that touches the network."""
    import requests
    resp = requests.get(url, headers={"User-Agent": updates._HEADERS["User-Agent"]}, timeout=TIMEOUT, stream=True)
    try:
        resp.raise_for_status()
        body = b""
        for chunk in resp.iter_content(chunk_size=16 * 1024):
            body += chunk
            if len(body) > limit:
                raise CatalogueError("The device list download is too large.")
        return body
    finally:
        resp.close()


def _save_checked(now: float) -> None:
    try:
        safe_file.write(_dir() / STATE_NAME, json.dumps({"checked": now}).encode("ascii"))
    except OSError:
        pass


def _download_one(url: str, sig_url: str, file_name: str, sig_name: str, schema: int) -> None:
    """Download, verify and cache one catalogue file (only when newer than the cached one). Raises on any failure."""
    raw = _fetch(url, MAX_BYTES)
    sig = _fetch(sig_url, MAX_SIG_BYTES).decode("ascii", "replace")
    verify(raw, sig)                                      # nothing touches the disk before this passes
    version, _entries, _skipped = parse(raw, schema=schema)
    d = _dir()
    # the list and its signature are two files: the lock keeps another app from mixing its pair into ours
    try:
        with _lock, safe_file.locked(d / file_name):
            for name in (file_name, sig_name):    # OSError: there is a list we can't read, so leave it alone
                safe_file.read_bytes(d / name)
            have = _load_file(d, file_name, sig_name, schema)
            if version > (have[0] if have and have[3] is None else 0):
                safe_file.write(d / file_name, raw)
                safe_file.write(d / sig_name, sig.strip().encode("ascii") + b"\n")
    except file_lock.LockTimeout:
        raise SaveError("Another SquigMatch window is busy with the device list.") from None
    except OSError as e:
        raise SaveError(f"The device list could not be saved ({e.strerror or type(e).__name__}).") from None


def refresh(force: bool = False) -> dict:
    """Download, verify and cache newer catalogues: schema 2 first, then schema 1 (so the v1 cache stays current for
    the fallback, and an app talking to a release without v2 still works). Without `force`, at most once per 24
    hours. Never raises; a failure is in the returned status()["error"]. Returns status()."""
    with _refresh_lock:
        now = time.time()
        if not force:
            last = _net["checked"] or _read_checked()
            if last and 0 <= now - last < REFRESH_INTERVAL:
                return status()
        errors = {}
        for schema, args in ((SCHEMA_V2, (CATALOGUE_V2_URL, SIGNATURE_V2_URL, FILE_NAME_V2, SIG_NAME_V2)),
                             (SCHEMA, (CATALOGUE_URL, SIGNATURE_URL, FILE_NAME, SIG_NAME))):
            try:
                _download_one(*args, schema)
                errors[schema] = None
            except (CatalogueError, SaveError) as e:
                errors[schema] = e
            except Exception as e:  # noqa: BLE001 - offline, DNS, 404, disk full ...: status only
                errors[schema] = f"Could not check for new devices: {str(e)[:120] or type(e).__name__}"
        # an error is shown only when nothing could be downloaded; reaching the server counts as a completed check
        ok = [s for s, e in errors.items() if e is None]
        # a list that could not be saved (a busy file) is fetched again next time, not in a day
        reached = not any(isinstance(e, SaveError) for e in errors.values()) and (
            bool(ok) or any(isinstance(e, CatalogueError) for e in errors.values()))
        if ok:
            _net["error"] = None
        else:
            e = errors[SCHEMA]
            if isinstance(errors[SCHEMA_V2], Exception) and not isinstance(e, Exception):
                e = errors[SCHEMA_V2]
            _net["error"] = str(e)
        if reached:
            _net["checked"] = time.time()    # don't ask again for a day
            _save_checked(_net["checked"])
        return status()
