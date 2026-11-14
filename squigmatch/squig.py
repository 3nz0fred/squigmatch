"""squig.link directory, phonebook indexing and measurement downloads (with on-disk caches).

Two kinds of database are indexed separately: IEMs (711 / 5128 couplers) and headphones.
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import threading
import time
import urllib.parse
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import requests

from . import dsp
from .measurements import Measurement

USER_AGENT = "SquigMatch/7.1"
CONFIG_DIR = Path(os.environ.get("SQUIGMATCH_HOME", Path.home() / ".squigmatch"))
INDEX_VERSION = 8
MEASUREMENT_CACHE = CONFIG_DIR / "measurements"
INDEX_TTL_S = 3 * 86400
MEASUREMENT_TTL_S = 30 * 86400
MISSING_TTL_S = 86400
DIRECTORY_URL = "https://squig.link/squigsites.json"
IEM_DB_TYPES = {"IEMs", "5128", "Earbuds"}

KIND_IEM, KIND_HEADPHONE = "iem", "headphone"
KINDS = (KIND_IEM, KIND_HEADPHONE)
KIND_NOUN = {KIND_IEM: "IEMs", KIND_HEADPHONE: "headphones"}
HEADPHONE_RIG = "hp"  # headphone rigs other than the 5128 (GRAS, EARS, ...): squig doesn't label them

DEFAULT_VARIANT = "Default"


@dataclass(frozen=True)
class DBTarget:
    reviewer: str
    rig: str
    base_url: str
    kind: str = KIND_IEM


# Used only when squigsites.json can't be fetched (all phonebooks returned 200 on 2026-11-07).
FALLBACK_DBS = [
    DBTarget("Super* Review", "711", "https://squig.link/data/"),
    DBTarget("Timmy (Gizaudio)", "711", "https://timmyv.squig.link/data/"),
    DBTarget("HBB", "711", "https://hbb.squig.link/data/"),
    DBTarget("Jaytiss", "711", "https://jaytiss.squig.link/data/"),
    DBTarget("Paul Wasabii", "711", "https://pw.squig.link/data/"),
    DBTarget("Precogvision", "711", "https://precog.squig.link/data/"),
    DBTarget("Tone Deaf Monk", "711", "https://tonedeafmonk.squig.link/data/"),
    DBTarget("DucBloke", "711", "https://ducbloke.squig.link/data/"),
    DBTarget("Super* Review (headphones)", HEADPHONE_RIG, "https://squig.link/headphones/data/", KIND_HEADPHONE),
    DBTarget("aden (headphones)", HEADPHONE_RIG, "https://aden.squig.link/headphones/data/", KIND_HEADPHONE),
    DBTarget("Earphones Archive (headphones)", "5128", "https://earphonesarchive.squig.link/headphones/data/",
             KIND_HEADPHONE),
]


def index_cache_path(kind: str = KIND_IEM) -> Path:
    return CONFIG_DIR / f"index_v{INDEX_VERSION}_{kind}.json"

# ------------------------------------------------------------------------------------------
# HTTP with per-thread sessions and an on-disk cache
# ------------------------------------------------------------------------------------------

_tls = threading.local()


def http() -> requests.Session:
    s = getattr(_tls, "session", None)
    if s is None:
        s = requests.Session()
        s.headers["User-Agent"] = USER_AGENT
        _tls.session = s
    return s


def _cache_path(url: str) -> Path:
    return MEASUREMENT_CACHE / (hashlib.sha1(url.encode("utf-8")).hexdigest() + ".txt")


def cached_get_text(url: str, timeout=8.0, use_cache=True):
    """GET a text file, caching hits for 30 days and misses (404s) for 1 day. Returns None if missing."""
    p = _cache_path(url)
    miss = p.with_suffix(".missing")
    now = time.time()
    if use_cache:
        if p.exists() and now - p.stat().st_mtime < MEASUREMENT_TTL_S:
            return p.read_text(encoding="utf-8", errors="ignore")
        if miss.exists() and now - miss.stat().st_mtime < MISSING_TTL_S:
            return None
    r = http().get(url, timeout=timeout)
    if r.status_code in (401, 403):
        raise PermissionError(f"This database does not allow measurement downloads (HTTP {r.status_code}).")
    if r.status_code == 404:
        _atomic_write(miss, "")
        return None
    r.raise_for_status()
    text = r.text
    if len(text) < 100 or text.lstrip().startswith("<"):
        _atomic_write(miss, "")
        return None
    _atomic_write(p, text)
    return text


def _atomic_write(path: Path, text: str):
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_name(path.name + f".{os.getpid()}.{threading.get_ident()}.tmp")
        tmp.write_text(text, encoding="utf-8")
        os.replace(tmp, path)
    except OSError:
        pass  # caching is best-effort


# ------------------------------------------------------------------------------------------
# Directory (squigsites.json)
# ------------------------------------------------------------------------------------------

def build_db_base_url(site: dict, db: dict):
    """Base URL of a squig database, following squig.link's own rules for each urlType."""
    username = str(site.get("username", "")).strip()
    folder = str(db.get("folder", "/")).strip().strip("/")
    folder = "/" + (folder + "/" if folder else "")
    url_type = site.get("urlType", "subdomain")
    if url_type == "subdomain" and username:
        root = f"https://{username}.squig.link"
    elif url_type == "labFolder" and username:
        root = f"https://squig.link/lab/{username}"
    elif url_type == "altDomain" and site.get("altDomain"):
        root = str(site["altDomain"]).rstrip("/")
    elif url_type == "root":
        root = "https://squig.link"
    else:
        return None
    return f"{root}{folder}data/"


def db_kind(site: dict, db: dict):
    """IEM or headphone database? Some headphone DBs are typed '5128', so folder and name count too."""
    db_type = str(db.get("type", "IEMs"))
    folder = str(db.get("folder", "")).lower()
    name = str(site.get("name", "")).lower()
    if "headphone" in db_type.lower() or "headphone" in folder:
        return KIND_HEADPHONE
    if db_type == "5128" and "headphone" in name:  # e.g. "Fox Told Me So (headphones)", typed 5128
        return KIND_HEADPHONE
    return KIND_IEM if db_type in IEM_DB_TYPES else None


def rig_for(db_type: str, base_url: str, kind: str = KIND_IEM) -> str:
    if "5128" in db_type or "5128" in base_url:
        return "5128"
    return "711" if kind == KIND_IEM else HEADPHONE_RIG


def parse_directory(sites, kind: str = KIND_IEM) -> list[DBTarget]:
    out, seen = [], set()
    for site in sites if isinstance(sites, list) else []:
        if not isinstance(site, dict):
            continue
        name = str(site.get("name") or site.get("username") or "Unknown")
        for db in site.get("dbs", []) or []:
            db_type = str(db.get("type", "IEMs"))
            if db_kind(site, db) != kind:
                continue
            base = build_db_base_url(site, db)
            if not base or base in seen:
                continue
            seen.add(base)
            plain = db_type in ("IEMs", "Headphones") or db_type.lower() in name.lower()
            reviewer = name if plain else f"{name} ({db_type})"
            out.append(DBTarget(reviewer, rig_for(db_type, base, kind), base, kind))
    return out


def fetch_directory(kind: str = KIND_IEM) -> list[DBTarget]:
    targets = []
    try:
        r = http().get(DIRECTORY_URL, timeout=8)
        r.raise_for_status()
        targets = parse_directory(r.json(), kind)
    except (requests.RequestException, ValueError):
        targets = []
    seen = {t.base_url for t in targets}
    targets += [t for t in FALLBACK_DBS if t.kind == kind and t.base_url not in seen]
    return targets


# ------------------------------------------------------------------------------------------
# Phonebooks
# ------------------------------------------------------------------------------------------

_FILTER_WORDS = r"(?:\s*(?:Filter|Nozzle|Mode))?"
SIBLING_VARIANT_REGEX = re.compile(
    r"\s*[(\-–—]?\s*\b("
    r"Standard|Rumble|Rose\s*Gold" + _FILTER_WORDS + r"|Silver" + _FILTER_WORDS + r"|Red" + _FILTER_WORDS + r"|"
    r"Gold" + _FILTER_WORDS + r"|Black" + _FILTER_WORDS + r"|Blue" + _FILTER_WORDS + r"|"
    r"Balanced" + _FILTER_WORDS + r"|Treble" + _FILTER_WORDS + r"|Bass" + _FILTER_WORDS + r"|"
    r"Reference|Atmospheric|Warm|Bright|Switch\s*(?:On|Off|[01IO/\-])+|[01]{2,4}\s*Switch|"
    r"Foam(?:\s*Tips?)?|Silicone(?:\s*Tips?)?"
    r")\b\)?\s*$",
    re.IGNORECASE,
)


def _clean_suffix(s) -> str:
    return str(s).strip().strip("()[]").strip() if s is not None else ""


def extract_phone_variants(p_name: str, p_file, p_suffix) -> list[dict]:
    """Turn a phonebook entry's file/suffix fields into [{name, file}] variants."""
    if isinstance(p_file, list):
        files = [str(f).strip() for f in p_file if str(f).strip()]
        if not files:
            return []
        if len(files) == 2:
            f0, f1 = files[0].lower(), files[1].lower()
            if (f0.endswith(" l.txt") and f1.endswith(" r.txt")) or (f0.endswith(" l") and f1.endswith(" r")):
                stem = re.sub(r"\s+[lr](\.txt)?$", "", files[0], flags=re.IGNORECASE)
                label = _clean_suffix(p_suffix) if isinstance(p_suffix, str) else ""
                return [{"name": label or DEFAULT_VARIANT, "file": stem}]
        suffixes = p_suffix if isinstance(p_suffix, list) else []
        variants = []
        for i, f in enumerate(files):
            label = _clean_suffix(suffixes[i]) if i < len(suffixes) else ""
            if not label:
                rem = f[len(p_name):] if f.lower().startswith(p_name.lower()) else f
                rem = re.sub(r"\.txt$", "", rem, flags=re.IGNORECASE).strip(" -–—_()[]")
                label = rem or (DEFAULT_VARIANT if i == 0 else f"Variant {i + 1}")
            variants.append({"name": label, "file": f})
        return variants
    if not p_file:
        return []
    return [{"name": _clean_suffix(p_suffix) or DEFAULT_VARIANT, "file": str(p_file).strip()}]


def short_name(model: str, brand: str) -> str:
    """Model name without the brand: 'ThieAudio Monarch MkIV' -> 'Monarch MkIV'."""
    if brand and model.lower().startswith(brand.lower()) and len(model) > len(brand):
        rest = model[len(brand):].strip(" -–—_:")
        if rest:
            return rest
    return model


def parse_phonebook(data, db: DBTarget) -> list[dict]:
    grouped: dict[str, dict] = {}
    for brand in data if isinstance(data, list) else []:
        if not isinstance(brand, dict):
            continue
        b_name = str(brand.get("name", "")).strip()
        b_suffix = str(brand.get("suffix", "")).strip()
        full_brand = f"{b_name} {b_suffix}".strip()
        for phone in brand.get("phones", []) or []:
            if not isinstance(phone, dict):
                continue
            p_name = str(phone.get("name", "")).strip()
            if not p_name or not phone.get("file"):
                continue
            variants = extract_phone_variants(p_name, phone.get("file"), phone.get("suffix"))
            if not variants:
                continue
            model = p_name if (not full_brand or p_name.lower().startswith(full_brand.lower())) else f"{full_brand} {p_name}"
            base_model = model
            sib = SIBLING_VARIANT_REGEX.search(model)
            if sib and len(variants) == 1 and variants[0]["name"] == DEFAULT_VARIANT:
                cand = model[:sib.start()].strip(" -–—_(")
                if len(cand) >= 3:
                    base_model = cand
                    variants[0]["name"] = sib.group(1).strip()
            key = base_model.lower()
            if key not in grouped:
                grouped[key] = {"model": base_model, "brand": full_brand, "short": short_name(base_model, full_brand),
                                "reviewer": db.reviewer, "rig": db.rig, "kind": db.kind,
                                "base_url": db.base_url, "variants": list(variants)}
            else:
                have = {v["file"] for v in grouped[key]["variants"]}
                grouped[key]["variants"] += [v for v in variants if v["file"] not in have]
    out = []
    for entry in grouped.values():
        n = len(entry["variants"])
        tag = f" ({n} variants)" if n > 1 else ""
        entry["label"] = f"{entry['model']}{tag}  —  [{entry['reviewer']} | {entry['rig']}]"
        out.append(entry)
    return out


def fetch_phonebook(db: DBTarget) -> list[dict]:
    r = http().get(db.base_url + "phone_book.json", timeout=8)
    if r.status_code != 200:
        return []
    try:
        data = r.json()
    except ValueError:
        return []
    return parse_phonebook(data, db)


def load_cached_index(kind: str = KIND_IEM):
    path = index_cache_path(kind)
    try:
        if path.exists() and time.time() - path.stat().st_mtime < INDEX_TTL_S:
            cached = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(cached, list) and len(cached) > 50 and "variants" in cached[0]:
                return cached
    except (OSError, ValueError):
        pass
    return None


def build_index(force_refresh=False, progress=None, max_workers=16, kind: str = KIND_IEM) -> list[dict]:
    """Index every squig.link database of one kind. `progress(msg)` is called as work proceeds."""
    say = progress or (lambda _m: None)
    noun = KIND_NOUN[kind]
    if not force_refresh:
        cached = load_cached_index(kind)
        if cached:
            say(f"Loaded {len(cached):,} {noun} from cache.")
            return cached
    say(f"Fetching squig.link directory ({noun})...")
    targets = fetch_directory(kind)
    entries, done = [], 0
    with ThreadPoolExecutor(max_workers=max_workers) as pool:
        futures = {pool.submit(fetch_phonebook, t): t for t in targets}
        for fut in as_completed(futures):
            done += 1
            try:
                entries.extend(fut.result())
            except (requests.RequestException, ValueError):
                pass
            if done % 10 == 0 or done == len(targets):
                say(f"Indexed {done}/{len(targets)} databases ({len(entries):,} {noun})...")
    entries.sort(key=lambda e: e["label"].lower())
    if len(entries) > 50:
        _atomic_write(index_cache_path(kind), json.dumps(entries))
    say(f"Ready: {len(entries):,} {noun} from {len(targets)} databases.")
    return entries


def search_index(index, query: str, rig=None, limit=50) -> list[dict]:
    """All query tokens must appear in the label; exact model-name matches rank first."""
    tokens = [t for t in query.lower().split() if t]
    if not tokens:
        return []
    hits = [e for e in index if all(t in e["label"].lower() for t in tokens) and (rig is None or e["rig"] == rig)]
    q = query.lower().strip()
    hits.sort(key=lambda e: (e["model"].lower() != q, not e["model"].lower().startswith(q), len(e["model"]), e["label"].lower()))
    return hits[:limit]


# ------------------------------------------------------------------------------------------
# Measurements
# ------------------------------------------------------------------------------------------

def _url(base_url: str, name: str) -> str:
    return base_url + urllib.parse.quote(name)


MAX_SAMPLES = 10


def _fetch_curves(base, names, use_cache):
    curves = []
    for name in names:
        text = cached_get_text(_url(base, name), use_cache=use_cache)
        if text:
            try:
                curves.append(dsp.parse_fr_text(text))
            except ValueError:
                continue
    return curves


def _fetch_samples(base, fname, use_cache):
    """Graph tools with num_samples > 1 store several seatings: 'X L1.txt', 'X L2.txt', ..., 'X R1.txt'."""
    curves = []
    for ch in ("L", "R"):
        for i in range(1, MAX_SAMPLES + 1):
            got = _fetch_curves(base, [f"{fname} {ch}{i}.txt"], use_cache)
            if not got:
                break
            curves += got
    return curves


def download_measurement(entry: dict, variant: dict | None = None, use_cache=True) -> Measurement:
    """Download (or read from cache) one variant of an index entry, averaging channels and seatings."""
    variant = variant or entry["variants"][0]
    fname = str(variant["file"]).strip()
    base = entry["base_url"]
    if fname.lower().endswith(".txt"):
        channels = _fetch_curves(base, [fname], use_cache)
    else:
        channels = (_fetch_curves(base, [fname + " L.txt", fname + " R.txt"], use_cache)
                    or _fetch_curves(base, [fname + ".txt"], use_cache)
                    or _fetch_samples(base, fname, use_cache))
    if not channels:
        raise FileNotFoundError(f"No measurement files found for '{fname}' at {base}")
    spl = np.mean([c[0] for c in channels], axis=0)
    valid = np.logical_and.reduce([c[1] for c in channels])
    vname = variant.get("name", DEFAULT_VARIANT)
    label = entry["model"] + (f" [{vname}]" if vname != DEFAULT_VARIANT else "") + f" — {entry['reviewer']}"
    return Measurement(spl=spl, valid=valid, label=label, model=entry["model"], reviewer=entry["reviewer"],
                       rig=entry["rig"], variant=vname, channels=len(channels),
                       brand=entry.get("brand", ""), short=entry.get("short") or entry["model"])


def load_local_measurement(path) -> Measurement:
    p = Path(path)
    spl, valid = dsp.parse_fr_text(p.read_text(encoding="utf-8", errors="ignore"))
    return Measurement(spl=spl, valid=valid, label=f"{p.stem} [local file]", model=p.stem,
                       reviewer="Local file", rig="unknown", variant=DEFAULT_VARIANT, channels=1,
                       short=p.stem, source_path=str(p))
