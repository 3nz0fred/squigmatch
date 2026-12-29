"""Ready-made EQs online: the OPRA database and the AutoEq results (spec: docs/presets.md, "Discover online").

Parsing is pure (parse_opra_lines, opra_eq_to_manual, parse_autoeq_index, autoeq_url) so it can be tested with
inline samples. The network is only in download_* and fetch(). Indexes are cached as compact JSON under
CONFIG_DIR/cache for CACHE_TTL_S seconds; when a download fails, an older cached copy is used if there is one.

Result dicts (what search() returns and fetch() takes): source ("opra" / "autoeq"), id (position in the index),
label, author, details, kind ("iem" / "headphone" / ""), notes, and for AutoEq path (e.g. "oratory1990/over-ear/
HD 650"); search() leaves the EQ out, fetch() finds it again in the cached index by id.
"""
from __future__ import annotations

import json
import os
import re
import tempfile
import threading
import time
import uuid
from urllib.parse import quote, unquote

import requests

from . import squig
from .manual_eq import Band, ManualEq, _clean
from .presets import Preset, eq_from_dict, _now

OPRA_URL = "https://opra.roonlabs.net/database_v1.jsonl"
AUTOEQ_INDEX_URL = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/INDEX.md"
AUTOEQ_RESULTS_URL = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/"
CACHE_TTL_S = 7 * 86400
TIMEOUT_S = 30
DEADLINE_S = 300.0
OPRA_MAX_BYTES = 100_000_000
USER_AGENT = squig.USER_AGENT
SOURCES = ("autoeq", "opra")
LABELS = {"opra": "OPRA", "autoeq": "AutoEQ"}
CREDITS = {
    "opra": "OPRA data: CC BY-SA 4.0, https://github.com/opra-project/OPRA",
    "autoeq": "AutoEq: MIT licence, https://github.com/jaakkopasanen/AutoEq",
}
KINDS = ("iem", "headphone")

_OPRA_TYPES = {"low_shelf": "LSC", "high_shelf": "HSC", "peak_dip": "PK"}
_OPRA_KINDS = {"in_ear": "iem", "earbuds": "iem", "over_the_ear": "headphone", "on_ear": "headphone"}
_AUTOEQ_KINDS = {"in-ear": "iem", "over-ear": "headphone", "on-ear": "headphone"}
# "- [Name](./source/rig type/Name) by source on rig"; " on rig" is missing for sources with one rig. The path
# may contain brackets (e.g. "1MORE%20Aero%20(ANC%20Off)"), so it runs to the last ")" before " by ".
_AUTOEQ_LINE = re.compile(
    r"^\s*-\s*\[(?P<name>.+?)\]\(\./(?P<path>.+)\)\s+by\s+(?P<source>.+?)(?:\s+on\s+(?P<rig>.+?))?\s*$")


class OnlineError(RuntimeError):
    """A message the user can read as it is."""


# ------------------------------------------------------------------------------------------ progress
_progress_lock = threading.Lock()
_progress_msg = ""


def set_progress(msg: str) -> None:
    global _progress_msg
    with _progress_lock:
        _progress_msg = str(msg)


def progress() -> str:
    with _progress_lock:
        return _progress_msg


# ------------------------------------------------------------------------------------------ pure parsing
def _first(d: dict, *keys, default=None):
    for k in keys:
        if d.get(k) is not None:
            return d[k]
    return default


def opra_eq_to_manual(eq_json) -> tuple[ManualEq, list[str]]:
    """One OPRA eq object (a dict or its JSON text) -> (ManualEq, warnings).

    preamp = parameters.gain_db. Bands: low_shelf -> LSC, high_shelf -> HSC, peak_dip -> PK; any other type
    (e.g. low_pass) is skipped and reported in the warnings. The result may hold more than 12 bands."""
    d = json.loads(eq_json) if isinstance(eq_json, str) else dict(eq_json or {})
    warnings: list[str] = []
    params = d.get("parameters") or {}
    try:
        preamp = float(params.get("gain_db", 0.0) or 0.0)
    except (TypeError, ValueError, AttributeError):
        preamp = 0.0
        warnings.append("preamp not read, set to 0 dB")
    bands: list[Band] = []
    raw_bands = params.get("bands") if isinstance(params, dict) and params.get("bands") is not None else d.get("bands")
    for i, raw in enumerate(raw_bands or [], start=1):
        btype = str(raw.get("type", "")).strip().lower() if isinstance(raw, dict) else ""
        mapped = _OPRA_TYPES.get(btype)
        if mapped is None:
            warnings.append(f"band {i} ({btype or 'unknown type'}) skipped: not supported by SquigMatch")
            continue
        try:
            fc = _first(raw, "frequency", "fc", "freq")
            gain = _first(raw, "gain_db", "gain", default=0.0)
            q = _first(raw, "q", default=1.0)
            bands.append(_clean(Band(mapped, float(fc), float(gain), float(q), bool(raw.get("enabled", True)))))
        except (TypeError, ValueError):
            warnings.append(f"band {i} skipped: its frequency, gain or Q is not a number")
    eq = ManualEq([], preamp)
    eq.bands = bands
    return eq, warnings


def _opra_author(rec: dict) -> tuple[str, str]:
    author = rec.get("author")
    if isinstance(author, dict):
        author = _first(author, "name", "id", "username", default="")
    details = _first(rec, "details", "description", "notes", default="")
    return str(author or "").strip(), str(details or "").strip()


def parse_opra_lines(lines) -> list[dict]:
    """OPRA's database_v1.jsonl -> index entries, one per EQ preset.

    Each line is one record, {"type": "vendor" | "product" | "eq", "id": ..., "data": {...}}, in any order:
    vendors give a name; products give a name, a subtype (in_ear, over_the_ear, ...) and a vendor_id; EQs give
    author, details and parameters (gain_db + bands) and point at their product with data.product_id.
    Lines that are not JSON, EQs without a known product or without usable bands are left out.
    Entry: source "opra", id, label "Vendor Product", vendor, name, author, details, kind, notes (warnings about
    skipped bands) and eq ({"preamp", "bands"})."""
    vendors: dict[str, str] = {}
    products: dict[str, dict] = {}
    eqs: list[dict] = []
    for line in lines:
        line = str(line).strip()
        if not line:
            continue
        try:
            rec = json.loads(line)
        except ValueError:
            continue
        if not isinstance(rec, dict) or not isinstance(rec.get("data"), dict):
            continue
        kind, data = rec.get("type"), rec["data"]
        if kind == "vendor":
            vendors[str(rec.get("id"))] = str(data.get("name") or "").strip()
        elif kind == "product":
            products[str(rec.get("id"))] = data
        elif kind == "eq" and data.get("type", "parametric_eq") == "parametric_eq":
            eqs.append((rec.get("id"), data))
    entries: list[dict] = []
    for eq_id, data in eqs:
        product = products.get(str(data.get("product_id")))
        if product is None:
            continue
        try:
            eq, warnings = opra_eq_to_manual(data)
        except (TypeError, ValueError, AttributeError):
            continue
        if not eq.bands:
            continue
        vendor = vendors.get(str(product.get("vendor_id")), "")
        name = str(product.get("name") or "").strip()
        author, details = _opra_author(data)
        subtype = str(product.get("subtype") or "").strip().lower()
        entries.append({"source": "opra", "id": str(len(entries)), "label": f"{vendor} {name}".strip(),
                        "vendor": vendor, "name": name, "author": author, "details": details,
                        "kind": _OPRA_KINDS.get(subtype, ""), "notes": "; ".join(warnings),
                        "eq": eq.to_dict(), "eq_id": str(eq_id or "")})
    return entries


def parse_autoeq_index(md_text) -> list[dict]:
    """AutoEq results/INDEX.md -> index entries. Lines look like
    `- [Name](./source/rig type/Name) by source on rig`. Entry: source "autoeq", id, label (= name), name,
    path ("source/rig type/Name"), author (= the source), details ("Measured by X on Y"), kind, rig."""
    entries: list[dict] = []
    for line in str(md_text).splitlines():
        m = _AUTOEQ_LINE.match(line)
        if not m:
            continue
        path = unquote(m.group("path").strip())   # the index links are URL-encoded ("711%20in-ear")
        parts = [p for p in path.split("/") if p]
        if not parts:
            continue
        source, rig = m.group("source").strip(), (m.group("rig") or "").strip()
        # the rig folder is e.g. "711 in-ear", "GRAS 43AG-7 over-ear" or just "in-ear"
        kind = next((k for p in parts[:-1] for suffix, k in _AUTOEQ_KINDS.items() if p.lower().endswith(suffix)), "")
        name = m.group("name").strip()
        entries.append({"source": "autoeq", "id": str(len(entries)), "label": name, "name": name, "path": path,
                        "author": source, "details": f"Measured by {source}" + (f" on {rig}" if rig else ""),
                        "kind": kind,
                        "rig": rig, "notes": ""})
    return entries


def autoeq_url(entry) -> str:
    """The ParametricEQ.txt of an AutoEq entry, with every path part URL-encoded:
    results/<path>/<Name> ParametricEQ.txt."""
    parts = [p for p in str(entry["path"]).split("/") if p]
    segs = parts + [parts[-1] + " ParametricEQ.txt"]
    return AUTOEQ_RESULTS_URL + "/".join(quote(s, safe="") for s in segs)


# ------------------------------------------------------------------------------------------ network
_tls = threading.local()


def _session() -> requests.Session:
    s = getattr(_tls, "session", None)
    if s is None:
        s = requests.Session()
        s.headers["User-Agent"] = USER_AGENT
        _tls.session = s
    return s


def _get(url: str, cap: int | None = None) -> requests.Response:
    r = squig.capped_get(_session(), url, TIMEOUT_S, cap, DEADLINE_S)
    r.raise_for_status()
    return r


def download_opra_lines() -> list[str]:
    return _get(OPRA_URL, OPRA_MAX_BYTES).content.decode("utf-8", errors="replace").splitlines()


def download_autoeq_index_text() -> str:
    return _get(AUTOEQ_INDEX_URL).content.decode("utf-8", errors="replace")


def download_text(url: str) -> str:
    return _get(url).content.decode("utf-8", errors="replace")


def _short(e: Exception) -> str:
    text = str(e).strip() or e.__class__.__name__
    return text[:160]


# ------------------------------------------------------------------------------------------ cache
def _cache_file(source: str):
    return squig.CONFIG_DIR / "cache" / f"{source}_index.json"


def _read_cache(source: str):
    """(fetched time, entries) or None when there is no usable cache file."""
    try:
        data = json.loads(_cache_file(source).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    if not isinstance(data, dict) or not isinstance(data.get("entries"), list):
        return None
    try:
        return float(data.get("fetched", 0.0)), data["entries"]
    except (TypeError, ValueError):
        return None


def _write_cache(source: str, entries: list[dict]) -> None:
    path = _cache_file(source)
    payload = json.dumps({"fetched": time.time(), "source": source, "entries": entries}, separators=(",", ":"),
                         ensure_ascii=False)
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        fd, tmp = tempfile.mkstemp(dir=str(path.parent), prefix=f".{source}-", suffix=".tmp")
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as fh:
                fh.write(payload)
            os.replace(tmp, path)
        except BaseException:
            try:
                os.remove(tmp)
            except OSError:
                pass
            raise
    except OSError:
        pass  # caching is best-effort


def _check_source(source: str) -> None:
    if source not in SOURCES:
        raise ValueError(f"unknown source {source!r} (use 'autoeq' or 'opra')")


def _build_index(source: str) -> list[dict]:
    if source == "opra":
        entries = parse_opra_lines(download_opra_lines())
    else:
        entries = parse_autoeq_index(download_autoeq_index_text())
    if not entries:
        raise ValueError("the downloaded index had no entries")
    return entries


def load_index(source: str, force: bool = False) -> list[dict]:
    """The index entries for one source. Downloads when there is no cache or it is older than 7 days (or force).
    A failed download falls back to an older cached copy; with no copy at all, OnlineError."""
    _check_source(source)
    label = LABELS[source]
    cached = _read_cache(source)
    if cached is not None and not force and time.time() - cached[0] < CACHE_TTL_S:
        return cached[1]
    set_progress(f"Downloading the {label} index...")
    try:
        entries = _build_index(source)
    except (requests.RequestException, ValueError) as e:
        if cached is not None:
            set_progress(f"Could not download the {label} index; using the saved copy.")
            return cached[1]
        raise OnlineError(f"Could not download the {label} index ({_short(e)}). Check the internet connection "
                          "and try again.") from None
    _write_cache(source, entries)
    set_progress(f"{len(entries):,} {label} presets ready.")
    return entries


# ------------------------------------------------------------------------------------------ search
def search(query: str, source: str = "all", kind=None, limit: int = 100) -> list[dict]:
    """Results matching every word of `query` (case-insensitive) in label, author, details or rig, best first:
    names that start with the query, then names that contain all words, then shorter names. Blocking the first
    time (the index is downloaded). `kind` "iem" / "headphone" narrows the list; None or "" keeps both."""
    if source != "all":
        _check_source(source)
    if kind not in (None, "", *KINDS):
        raise ValueError(f"unknown kind {kind!r} (use 'iem', 'headphone' or None)")
    kind = kind or None
    sources = SOURCES if source == "all" else (source,)
    words = str(query or "").lower().split()
    phrase = " ".join(words)
    ranked = []
    for src in sources:
        for e in load_index(src):
            if kind and e.get("kind") != kind:
                continue
            hay = " ".join(str(e.get(k) or "") for k in ("label", "author", "details", "rig")).lower()
            if words and not all(w in hay for w in words):
                continue
            label = str(e.get("label", "")).lower()
            key = (0 if label.startswith(phrase) else 1, 0 if all(w in label for w in words) else 1,
                   len(label), label)
            ranked.append((key, e))
    ranked.sort(key=lambda kv: kv[0])
    return [{k: v for k, v in e.items() if k != "eq"} for _key, e in ranked[:max(0, int(limit))]]


# ------------------------------------------------------------------------------------------ fetch
def _opra_entry(result: dict) -> dict:
    if isinstance(result.get("eq"), dict):
        return result
    index = load_index("opra")
    if result.get("eq_id"):       # OPRA's own id: the position changes when the index is downloaded again
        entry = next((e for e in index if e.get("eq_id") == result["eq_id"]
                      and e.get("label") == result.get("label")), None)
        if entry is not None:
            return entry
        raise OnlineError("This preset is no longer in the index. Search again.")
    try:
        entry = index[int(result["id"])]
    except (KeyError, IndexError, TypeError, ValueError):
        raise OnlineError("This preset is no longer in the index. Search again.") from None
    if any(entry.get(k) != result.get(k) for k in ("label", "author", "details")):
        raise OnlineError("The OPRA index has changed since this search. Search again.")
    return entry


def fetch(result) -> Preset:
    """The preset for one search result (a dict or its JSON text). Not saved: the caller saves it (the bridge's
    online_open saves it to My Library). OPRA comes from the cached index; AutoEq downloads its ParametricEQ.txt."""
    if isinstance(result, str):
        result = json.loads(result)
    if not isinstance(result, dict):
        raise ValueError("a result must be an object")
    src = result.get("source")
    _check_source(src)
    if src == "opra":
        entry = _opra_entry(result)
        eq = eq_from_dict(entry["eq"]).to_dict()
        notes = entry.get("notes", "")
    else:
        if not result.get("path"):
            raise ValueError("this AutoEq result has no path; search again")
        url = autoeq_url(result)
        set_progress(f"Downloading {result.get('label', 'the preset')}...")
        try:
            text = download_text(url)
        except requests.RequestException as e:
            raise OnlineError(f"Could not download this preset ({_short(e)}). Check the internet connection and "
                              "try again.") from None
        eq_obj, warnings = ManualEq.from_text(text)
        if not eq_obj.bands and not re.search(r"(?im)^\s*preamp\s*:", text):
            raise OnlineError("The downloaded file had no EQ in it.")
        eq = eq_obj.to_dict()
        notes = "; ".join(warnings)
    now = _now()
    return Preset(id=uuid.uuid4().hex[:12], name=str(result.get("label") or result.get("name") or "Untitled preset"), eq=eq,
                  source=src, author=str(result.get("author") or ""), details=str(result.get("details") or ""),
                  kind=result.get("kind") or "", favourite=False, created=now, updated=now, notes=notes)
