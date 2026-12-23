"""squig.link directory, phonebook indexing and measurement downloads (with on-disk caches).

Two kinds of database are indexed separately: IEMs (711 / 5128 couplers) and headphones.
"""
from __future__ import annotations

import hashlib
import ipaddress
import json
import os
import re
import socket
import threading
import time
import urllib.parse
from concurrent.futures import ThreadPoolExecutor, as_completed
from contextlib import contextmanager
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import requests
import urllib3

from . import __version__, dsp
from .measurements import Measurement

USER_AGENT = f"SquigMatch/{__version__}"
CONFIG_DIR = Path(os.environ.get("SQUIGMATCH_HOME", Path.home() / ".squigmatch"))
INDEX_VERSION = 9  # bump whenever parse_phonebook changes what an entry looks like
MEASUREMENT_CACHE = CONFIG_DIR / "measurements"
INDEX_TTL_S = 3 * 86400
PARTIAL_INDEX_TTL_S = 3 * 3600        # an index some database didn't answer for is rebuilt soon
MAX_BYTES = 20_000_000                # one measurement, phone book, directory or config.js
DOWNLOAD_DEADLINE_S = 60.0            # for a whole download (the timeouts only bound each wait)
MAX_REDIRECTS = 5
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
_sessions: dict[int, requests.Session] = {}  # thread id -> its session, so a finished pool's can be closed
_sessions_lock = threading.Lock()


def http() -> requests.Session:
    s = getattr(_tls, "session", None)
    if s is None:
        s = requests.Session()
        s.headers["User-Agent"] = USER_AGENT
        _tls.session = s
        with _sessions_lock:
            _sessions[threading.get_ident()] = s
    return s


def _close_other_sessions() -> None:
    """Close the sessions of every thread but this one (call after a pool has finished: its threads are gone)."""
    me = threading.get_ident()
    with _sessions_lock:
        gone = [t for t in _sessions if t != me]
        stale = [_sessions.pop(t) for t in gone]
    for s in stale:
        s.close()


# ---- addresses from a share code or a saved set, and size limits

class NotAllowed(requests.RequestException):
    pass


class TooLarge(requests.RequestException):
    pass


@contextmanager
def untrusted():
    """Downloads of this thread use addresses somebody else wrote (a share code): squig.link databases and public
    https hosts only, redirects included."""
    before = guarded()
    _tls.untrusted = True
    try:
        yield
    finally:
        _tls.untrusted = before


def guarded() -> bool:
    return getattr(_tls, "untrusted", False)


def _check_address(url: str) -> None:
    refused = NotAllowed(f"That address is not allowed here (only public https sites): {url[:120]}")
    try:
        parts = urllib3.util.parse_url(requests.utils.requote_uri(url))   # as the download will read it
    except (ValueError, urllib3.exceptions.HTTPError):
        raise refused from None
    host = (parts.host or "").strip("[]").rstrip(".").lower()
    if (parts.scheme or "").lower() != "https" or not host:
        raise refused
    if host == "squig.link" or host.endswith(".squig.link"):
        return
    try:
        found = socket.getaddrinfo(host.split("%")[0], 443, type=socket.SOCK_STREAM)
    except (OSError, UnicodeError):
        raise requests.ConnectionError(f"Could not find {host}.") from None
    for info in found:
        ip = ipaddress.ip_address(info[4][0].split("%")[0])
        ip = getattr(ip, "ipv4_mapped", None) or ip
        if not ip.is_global or ip.is_multicast:
            raise refused


def _load_body(r, cap: int, deadline: float) -> None:
    """Read a streamed response into r.content, refusing one over `cap` bytes or slower than the deadline."""
    big = TooLarge(f"The download is too large (over {cap // 1_000_000} MB).")
    declared = str(r.headers.get("Content-Length", ""))
    if declared.isdigit() and int(declared) > cap:
        raise big
    read1 = getattr(r.raw, "read1", None)           # urllib3 2: returns what has arrived, so a trickle is timed
    if read1 is None or not isinstance(r.raw, urllib3.response.HTTPResponse):
        chunks = r.iter_content(16384)
    else:
        chunks = iter(lambda: read1(65536, decode_content=True), b"")
    got, size = [], 0
    try:
        for chunk in chunks:
            size += len(chunk)
            if size > cap:
                raise big
            if time.monotonic() > deadline:
                raise requests.Timeout("The download took too long.")
            got.append(chunk)
    except (urllib3.exceptions.HTTPError, OSError) as e:
        if isinstance(e, requests.RequestException):
            raise
        raise requests.ConnectionError(str(e)) from None
    r._content, r._content_consumed = b"".join(got), True


def capped_get(session, url: str, timeout, cap: int | None = None, total_s: float | None = None):
    """session.get with a size limit and an overall deadline; inside untrusted() every hop's address is checked."""
    cap = MAX_BYTES if cap is None else cap
    deadline = time.monotonic() + (DOWNLOAD_DEADLINE_S if total_s is None else total_s)
    checked = guarded()
    for _hop in range(MAX_REDIRECTS + 1):
        if checked:
            _check_address(url)
        r = session.get(url, timeout=timeout, stream=True, **({"allow_redirects": False} if checked else {}))
        if checked and r.status_code in (301, 302, 303, 307, 308) and r.headers.get("Location"):
            url = urllib.parse.urljoin(url, r.headers["Location"])
            r.close()
            continue
        if isinstance(r, requests.Response):
            try:
                _load_body(r, cap, deadline)
            finally:
                r.close()
        return r
    raise requests.TooManyRedirects("Too many redirects.")


def _cache_path(url: str) -> Path:
    return MEASUREMENT_CACHE / (hashlib.sha1(url.encode("utf-8")).hexdigest() + ".txt")


def cached_get_text(url: str, timeout=8.0, use_cache=True):
    """GET a text file, caching hits for 30 days and 404s for 1 day. Returns None if there is no such file."""
    p = _cache_path(url)
    miss = p.with_suffix(".missing")
    now = time.time()
    if use_cache:
        if p.exists() and now - p.stat().st_mtime < MEASUREMENT_TTL_S:
            return p.read_text(encoding="utf-8", errors="ignore")
        if miss.exists() and now - miss.stat().st_mtime < MISSING_TTL_S:
            return None
    r = capped_get(http(), url, timeout)
    if r.status_code in (401, 403):
        raise PermissionError(f"This database does not allow measurement downloads (HTTP {r.status_code}).")
    if r.status_code == 404:
        _atomic_write(miss, "")
        return None
    r.raise_for_status()
    text = r.text
    if len(text) < 100 or text.lstrip().startswith("<"):
        return None  # an error or sign-in page served as "200 OK": not a measurement, and not proof it's missing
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
        dbs = site.get("dbs")
        for db in dbs if isinstance(dbs, list) else []:
            if not isinstance(db, dict):
                continue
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


def _directory(kind: str = KIND_IEM) -> tuple[list[DBTarget], bool]:
    """(databases, whether squig.link's directory answered)."""
    targets, listed = [], False
    try:
        r = capped_get(http(), DIRECTORY_URL, 8)
        r.raise_for_status()
        targets, listed = parse_directory(r.json(), kind), True
    except Exception:  # noqa: BLE001 - offline, or a strange reply: the built-in list still works
        targets = []
    seen = {t.base_url for t in targets}
    targets += [t for t in FALLBACK_DBS if t.kind == kind and t.base_url not in seen]
    return targets, listed


def fetch_directory(kind: str = KIND_IEM) -> list[DBTarget]:
    return _directory(kind)[0]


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
    """'(tips: E-type)' -> 'tips: E-type'. Only a matching outer pair is removed: '(A) [B]' stays whole."""
    s = str(s).strip() if s is not None else ""
    while len(s) >= 2 and s[0] + s[-1] in ("()", "[]"):
        inner, depth = s[1:-1], 0
        for ch in inner:
            depth += (ch == s[0]) - (ch == s[-1])
            if depth < 0:  # the first bracket closes before the end: not one outer pair
                return s
        s = inner.strip()
    return s


def _sibling_split(model: str, brand: str):
    """('Acme Nova', 'Bass') for 'Acme Nova Bass'; None when the name has no variant-like ending."""
    sib = SIBLING_VARIANT_REGEX.search(model)
    if not sib:
        return None
    base = model[:sib.start()].strip(" -–—_(")
    if len(base) < 3 or base.casefold() == brand.casefold():
        return None  # "CrinEar Reference": the word is the product's whole name
    if base[-1] in ":/&+×" or base.lower().endswith((" x", " and")):
        return None  # "Truthear Zero:RED", "Truthear x Crinacle Red"
    return base, sib.group(1).strip()


def _add_variants(have: list, new: list):
    """Append variants not already present (by file), keeping variant names unique within the entry."""
    files = {v["file"] for v in have}
    names = {v["name"].lower() for v in have}
    for v in new:
        if v["file"] in files:
            continue
        name, n = v["name"], 2
        while name.lower() in names:
            name, n = f"{v['name']} ({n})", n + 1
        have.append({"name": name, "file": v["file"]})
        files.add(v["file"])
        names.add(name.lower())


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
            if not label:  # no suffix given: name the variant by what its file name adds to the phone's name
                at = f.lower().find(p_name.lower()) if p_name else -1
                rem = f[at + len(p_name):] if at >= 0 else f
                rem = _clean_suffix(re.sub(r"\.txt$", "", rem, flags=re.IGNORECASE).strip(" -–—_"))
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
    phones = []  # (model, brand, variants)
    for brand in data if isinstance(data, list) else []:
        if not isinstance(brand, dict):
            continue
        b_name = str(brand.get("name", "")).strip()
        b_suffix = str(brand.get("suffix", "")).strip()
        full_brand = f"{b_name} {b_suffix}".strip()
        phones_of = brand.get("phones")
        for phone in phones_of if isinstance(phones_of, list) else []:
            if not isinstance(phone, dict):
                continue
            p_name = str(phone.get("name", "")).strip()
            if not p_name or not phone.get("file"):
                continue
            variants = extract_phone_variants(p_name, phone.get("file"), phone.get("suffix"))
            if not variants:
                continue
            model = p_name if (not full_brand or p_name.lower().startswith(full_brand.lower())) else f"{full_brand} {p_name}"
            phones.append((model, full_brand, variants))

    # Some reviewers list each nozzle / tuning of one IEM as its own phone ("Nova Bass", "Nova Treble").
    # Such a trailing word is only folded into a variant when this database also lists the plain model or
    # a second version of it. On its own it is part of the product's name ("CrinEar Reference").
    splits, family = {}, {}
    for i, (model, brand, variants) in enumerate(phones):
        if len(variants) == 1 and variants[0]["name"] == DEFAULT_VARIANT:
            split = _sibling_split(model, brand)
            if split:
                splits[i] = split
                family.setdefault(split[0].lower(), set()).add(model.lower())
    plain = {model.lower() for i, (model, _b, _v) in enumerate(phones) if i not in splits}
    splits = {i: s for i, s in splits.items() if s[0].lower() in plain or len(family[s[0].lower()]) >= 2}

    grouped: dict[str, dict] = {}
    for i in [i for i in range(len(phones)) if i not in splits] + sorted(splits):  # the plain model's variants first
        model, full_brand, variants = phones[i]
        if i in splits:
            model, variant_name = splits[i]
            variants = [{"name": variant_name, "file": variants[0]["file"]}]
        entry = grouped.setdefault(model.lower(), {
            "model": model, "brand": full_brand, "short": short_name(model, full_brand), "reviewer": db.reviewer,
            "rig": db.rig, "kind": db.kind, "base_url": db.base_url, "variants": []})
        _add_variants(entry["variants"], variants)
    out = []
    for entry in grouped.values():
        n = len(entry["variants"])
        tag = f" ({n} variants)" if n > 1 else ""
        entry["label"] = f"{entry['model']}{tag}  —  [{entry['reviewer']} | {entry['rig']}]"
        out.append(entry)
    return out


def fetch_phonebook(db: DBTarget) -> list[dict]:
    """[] when the database says it has none; an exception when it didn't give an answer."""
    r = capped_get(http(), db.base_url + "phone_book.json", 8)
    if r.status_code in (404, 410):      # 401 and 403 are often a network filter: not an answer
        return []
    if r.status_code != 200:
        raise requests.HTTPError(f"HTTP {r.status_code}")
    return parse_phonebook(r.json(), db)


def _index_info_path(kind: str) -> Path:
    return index_cache_path(kind).with_suffix(".info.json")


def _index_info(kind: str) -> dict:
    """{"answered", "total"} of a cached index that is partial, else {}."""
    try:
        info = json.loads(_index_info_path(kind).read_text(encoding="utf-8"))
        return info if int(info["answered"]) < int(info["total"]) else {}
    except (OSError, ValueError, TypeError, KeyError):
        return {}


def _read_index(kind: str) -> list | None:
    """The cached index whatever its age."""
    try:
        cached = json.loads(index_cache_path(kind).read_text(encoding="utf-8"))
        if isinstance(cached, list) and len(cached) > 50 and "variants" in cached[0]:
            return cached
    except (OSError, ValueError, TypeError, RecursionError):
        pass
    return None


def load_cached_index(kind: str = KIND_IEM):
    """The cached index while it is fresh: 3 days, or 3 hours when some database had not answered."""
    try:
        age = time.time() - index_cache_path(kind).stat().st_mtime
    except OSError:
        return None
    if age >= (PARTIAL_INDEX_TTL_S if _index_info(kind) else INDEX_TTL_S):
        return None
    return _read_index(kind)


def build_index(force_refresh=False, progress=None, max_workers=16, kind: str = KIND_IEM) -> list[dict]:
    """Index every squig.link database of one kind. `progress(msg)` is called as work proceeds. A database that does
    not answer keeps its entries from the last index."""
    say = progress or (lambda _m: None)
    noun = KIND_NOUN[kind]
    if not force_refresh:
        cached = load_cached_index(kind)
        if cached:
            info = _index_info(kind)
            note = f" ({info['answered']} of {info['total']} databases answered)" if info else ""
            say(f"Loaded {len(cached):,} {noun} from cache{note}.")
            return cached
    old = _read_index(kind) or []
    say(f"Fetching squig.link directory ({noun})...")
    targets, listed = _directory(kind)
    entries, done, failed = [], 0, set()
    with ThreadPoolExecutor(max_workers=max_workers) as pool:
        futures = {pool.submit(fetch_phonebook, t): t for t in targets}
        for fut in as_completed(futures):
            done += 1
            try:
                entries.extend(fut.result())
            except Exception:  # noqa: BLE001 - one bad site never stops the others
                failed.add(futures[fut].base_url)
            if done % 10 == 0 or done == len(targets):
                say(f"Indexed {done}/{len(targets)} databases ({len(entries):,} {noun})...")
    _close_other_sessions()
    answered = len(targets) - len(failed)
    if not answered and old:
        say(f"Could not reach squig.link: using the saved index of {len(old):,} {noun}, which may be out of date.")
        return old
    asked = {t.base_url for t in targets}
    # without the directory the databases it lists can't be asked, so their saved entries stay too
    unasked = set() if listed else {e.get("base_url") for e in old} - asked
    entries += [e for e in old if e.get("base_url") in failed or e.get("base_url") in unasked]
    total = len(targets) + len(unasked)
    partial = answered < total
    entries.sort(key=lambda e: e["label"].lower())
    if len(entries) <= 50 and len(old) > len(entries):
        say(f"squig.link gave only {len(entries):,} {noun}: using the saved index of {len(old):,}, which may be out of "
            "date.")
        return old
    if len(entries) > 50:
        _atomic_write(index_cache_path(kind), json.dumps(entries))
        _atomic_write(_index_info_path(kind), json.dumps({"answered": answered, "total": total}))
    if partial:
        say(f"Ready: {len(entries):,} {noun}. Only {answered} of {total} databases answered; the others keep their "
            "saved entries.")
    else:
        say(f"Ready: {len(entries):,} {noun} from {len(targets)} databases.")
    return entries


_LABEL_NOISE = re.compile(r"\(\d+ variants\)|[\[\]|—]")  # so a label pasted from `search` works as a query


def search_index(index, query: str, rig=None, limit=50) -> list[dict]:
    """Every word of the query must appear in the model, brand, reviewer, rig or a variant name.

    An exact model name ranks first, then names that start with the query, then shorter names. Entries
    that only match through a variant name ("red", "foam tips") rank after those matching on their own.
    """
    tokens = _LABEL_NOISE.sub(" ", query.lower()).split()
    if not tokens:
        return []
    q = " ".join(tokens)
    hits = []
    for e in index:
        if rig is not None and e["rig"] != rig:
            continue
        model = e["model"].lower()
        primary = f"{model} {e.get('brand', '')} {e.get('reviewer', '')} {e['rig']}".lower()
        via_variant = False
        if not all(t in primary for t in tokens):
            names = " ".join(str(v.get("name", "")) for v in e.get("variants", ())).lower()
            if not all(t in primary or t in names for t in tokens):
                continue
            via_variant = True
        short = str(e.get("short") or "").lower()
        rank = (model != q and short != q, via_variant, not (model.startswith(q) or short.startswith(q)), len(model))
        hits.append((rank, e.get("label", model).lower(), e))
    hits.sort(key=lambda h: h[:2])
    return [e for _rank, _label, e in hits[:limit]]


def model_key(model: str) -> str:
    """'Moondrop Blessing 2', 'MOONDROP Blessing2' and 'Moondrop Blessing-2' are the same model."""
    return re.sub(r"[\W_]+", "", model.casefold())


def same_model_entries(index, entry: dict) -> list[dict]:
    """Every database's entry for the same model on the same rig: the given entry first, one per database."""
    key, rig = model_key(entry["model"]), entry["rig"]
    out, seen = [entry], {entry.get("base_url")}
    for e in index:
        if e["rig"] == rig and e.get("base_url") not in seen and model_key(e["model"]) == key:
            seen.add(e.get("base_url"))
            out.append(e)
    return out


# ------------------------------------------------------------------------------------------
# Measurements
# ------------------------------------------------------------------------------------------

def _url(base_url: str, name: str) -> str:
    return base_url + urllib.parse.quote(name)


MAX_SAMPLES = 10


def _fetch_named(base, pairs, use_cache):
    """[(channel name, file name)] -> [(channel name, (spl, valid))] for the files that exist and parse."""
    got = []
    for ch, name in pairs:
        text = cached_get_text(_url(base, name), use_cache=use_cache)
        if text:
            try:
                got.append((ch, dsp.parse_fr_text(text)))
            except ValueError:
                continue
    return got


def _fetch_curves(base, names, use_cache):
    return [c for _ch, c in _fetch_named(base, [("", n) for n in names], use_cache)]


def _fetch_samples(base, fname, use_cache):
    """Graph tools with num_samples > 1 store several seatings: 'X L1.txt', 'X L2.txt', ..., 'X R1.txt'.
    Returns [(name, curve)] with names "L1", "L2", ..., "R1"."""
    out = []
    for ch in ("L", "R"):
        for i in range(1, MAX_SAMPLES + 1):
            got = _fetch_named(base, [(f"{ch}{i}", f"{fname} {ch}{i}.txt")], use_cache)
            if not got:
                break
            out += got
    return out


def download_measurement(entry: dict, variant: dict | None = None, use_cache=True) -> Measurement:
    """Download (or read from cache) one variant of an index entry, averaging channels and seatings.

    `spl` is the dB mean of every file, exactly as it always was (fits depend on it). The individual files are
    kept as well, in the order fetched, in `channels_db` / `channel_names` ("L", "R", or "L1", "L2", ..., "R1"
    for multi-seating databases; "" for a single combined file) for the Compare view."""
    variant = variant or entry["variants"][0]
    fname = str(variant["file"]).strip()
    base = entry["base_url"]
    if fname.lower().endswith(".txt"):
        named = _fetch_named(base, [("", fname)], use_cache)
    else:
        named = (_fetch_named(base, [("L", fname + " L.txt"), ("R", fname + " R.txt")], use_cache)
                 or _fetch_named(base, [("", fname + ".txt")], use_cache)
                 or _fetch_samples(base, fname, use_cache))
    if not named:
        raise FileNotFoundError(f"No measurement files found for '{fname}' at {base}")
    channels = [c for _ch, c in named]
    spl = np.mean([c[0] for c in channels], axis=0)
    valid = np.logical_and.reduce([c[1] for c in channels])
    vname = variant.get("name", DEFAULT_VARIANT)
    label = entry["model"] + (f" [{vname}]" if vname != DEFAULT_VARIANT else "") + f" — {entry['reviewer']}"
    return Measurement(spl=spl, valid=valid, label=label, model=entry["model"], reviewer=entry["reviewer"],
                       rig=entry["rig"], variant=vname, channels=len(channels),
                       brand=entry.get("brand", ""), short=entry.get("short") or entry["model"],
                       base_url=base, file=fname, channels_db=[np.array(c[0]) for c in channels],
                       channel_names=[ch for ch, _c in named])


def local_measurement_from_text(text: str, name: str, source_path: str = "") -> Measurement:
    """A measurement from the text of a REW / squig style .txt or .csv file called `name` (no extension).

    `source_path` is what tells two imports of the same file apart (the file's path; the phone has no path, so
    the bridge passes a name and content tag). Raises ValueError when the text has too few frequency points."""
    spl, valid = dsp.parse_fr_text(text)
    return Measurement(spl=spl, valid=valid, label=f"{name} [local file]", model=name,
                       reviewer="Local file", rig="unknown", variant=DEFAULT_VARIANT, channels=1,
                       short=name, source_path=source_path)


def load_local_measurement(path) -> Measurement:
    p = Path(path)
    return local_measurement_from_text(p.read_text(encoding="utf-8", errors="ignore"), p.stem, str(p))
