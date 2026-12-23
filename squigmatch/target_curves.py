"""Target curves published by squig.link databases: standard references and reviewers' own targets.

Every squig.link site runs CrinGraph, whose config.js lists the target curves it offers:

    const targets = [
        { type:"Δ" , files:["Δ 10dB","IEF Comp"] },
        { type:"Reference Targets", files:["Harman IE 2019", "Super 22"] },
    ];

Each curve is a REW-style text file at ``<data folder><name> Target.txt``. This module reads those lists
(tolerating comments, unquoted keys, trailing commas and commented-out entries), sorts the curves into
"standard" references and "reviewer" preference curves, merges the same curve offered by several sites and
caches the result like the measurement index. Nothing here touches Qt; network failures never raise.

Classification (by the curve's name only, the group names on the sites are not consistent):
* standard: Harman (any year / variant), Olive-Welti, diffuse-field and free-field curves (DF, FF, KEMAR,
  5128, JM-1, ISO 11904 ...), Etymotic, IEF Neutral and the Sennheiser HD 600 / HD 800 references.
* reviewer: everything else (Super 22, Bad Guy, Timmy, Precog, Antdroid, IEF 2023, ...).
Δ / ∆ groups and files (differences to a reference), compensation curves ("IEF Comp") and rig conversions
("711 to 5128") are skipped. The same name on the same rig from several sites is one entry: the author's own
site first when that is obvious ("Precog" on precog.squig.link), otherwise a well-known site (squig.link
itself, hbb, precog...), otherwise the first site in squig.link's directory; the others stay as download fallbacks. Curves no site really has (listed in config.js but never
uploaded) are dropped when the index is built.
"""
from __future__ import annotations

import json
import re
import time
import urllib.parse
from concurrent.futures import ThreadPoolExecutor

import numpy as np

from . import dsp, squig
from .measurements import Measurement

INDEX_VERSION = 1
STANDARD, REVIEWER = "standard", "reviewer"
CATEGORY_TITLE = {STANDARD: "Standard targets", REVIEWER: "Reviewer targets"}
CONFIG_PATHS = ("config.js", "assets/js/config.js")  # CrinGraph's place, then newer squig sites' place
TIMEOUT_S = 6.0
TARGET_SUFFIX = " Target.txt"

_DELTA = ("Δ", "∆")
_STANDARD_RE = re.compile(
    r"harman|olive|welti|diffuse\s*field|free\s*field|\b(?:df|ff)\b|kemar|\b5128\b|jm-?1|\biso\b|11904|"
    r"etymotic|\bety\b|ief\s*neutral|sennheiser|\bhd\s?[68]00\b",
    re.IGNORECASE)
_COMP_RE = re.compile(r"\bcomp(?:ensation)?\b", re.IGNORECASE)
_RIG_CONVERSION_RE = re.compile(r"\b(?:711|4128|5128|jm-?1)\s*(?:to|->|→)\s*(?:711|4128|5128|jm-?1)\b", re.IGNORECASE)
# Curves named after a reviewer whose site name doesn't contain that name.
_OWNER_ALIASES = {"bad guy": ("hbb",), "ief": ("crinacle", "hangout"), "crinacle": ("crinacle", "hangout")}
# For a curve that isn't anyone's own (a standard target), the best-known sites first.
_WELL_KNOWN_SITES = ("squig.link", "hbb.squig.link", "precog.squig.link", "timmyv.squig.link", "pw.squig.link",
                     "jaytiss.squig.link")
_GENERIC_WORDS = {"target", "adjusted", "neutral", "tilt", "the", "and", "new", "old", "v1", "v2", "v3", "iem",
                  "compensated", "preference", "bass", "treble", "with", "without", "boost"}


def cache_path(kind: str = squig.KIND_IEM):
    return squig.CONFIG_DIR / f"target_curves_v{INDEX_VERSION}_{kind}.json"


# ------------------------------------------------------------------------------------------
# config.js
# ------------------------------------------------------------------------------------------

def strip_js_comments(text: str) -> str:
    """Remove // and /* */ comments, leaving string literals (which may contain '//') alone."""
    out, i, n = [], 0, len(text)
    while i < n:
        c = text[i]
        if c in "\"'`":
            j = i + 1
            while j < n and text[j] != c:
                j += 2 if text[j] == "\\" else 1
            out.append(text[i:j + 1])
            i = j + 1
        elif text.startswith("//", i):
            j = text.find("\n", i)
            i = n if j < 0 else j
        elif text.startswith("/*", i):
            j = text.find("*/", i + 2)
            i = n if j < 0 else j + 2
        else:
            out.append(c)
            i += 1
    return "".join(out)


def _matching_bracket(text: str, start: int) -> int:
    """Index of the bracket closing the one at `start` (strings skipped); -1 if unbalanced."""
    depth, i, n = 0, start, len(text)
    while i < n:
        c = text[i]
        if c in "\"'`":
            j = i + 1
            while j < n and text[j] != c:
                j += 2 if text[j] == "\\" else 1
            i = j + 1
            continue
        if c in "[{(":
            depth += 1
        elif c in "]})":
            depth -= 1
            if depth == 0:
                return i
        i += 1
    return -1


_STRING_RE = re.compile(r"\"((?:[^\"\\]|\\.)*)\"|'((?:[^'\\]|\\.)*)'|`([^`]*)`")
_TARGETS_RE = re.compile(r"(?<![\w$.])targets\s*=\s*\[")
_TYPE_RE = re.compile(r"""(?:^|[{,\s])["']?type["']?\s*:\s*""")
_FILES_RE = re.compile(r"""(?:^|[{,\s])["']?files["']?\s*:\s*\[""")


def _unescape(s: str) -> str:
    return re.sub(r"\\(.)", r"\1", s)


def _strings(text: str) -> list[str]:
    return [_unescape(next(g for g in m.groups() if g is not None)) for m in _STRING_RE.finditer(text)]


def parse_config_targets(js: str) -> list[tuple[str, list[str]]]:
    """[(group type, [curve names])] from a config.js; [] when it has no readable `targets` list."""
    if not isinstance(js, str):
        return []
    text = strip_js_comments(js)
    m = _TARGETS_RE.search(text)
    if not m:
        return []
    start = m.end() - 1
    end = _matching_bracket(text, start)
    body = text[start + 1:end if end > 0 else len(text)]
    groups, i = [], 0
    while True:
        i = body.find("{", i)
        if i < 0:
            break
        j = _matching_bracket(body, i)
        obj = body[i + 1:j if j > 0 else len(body)]
        i = len(body) if j < 0 else j + 1
        tm = _TYPE_RE.search(obj)
        gtype = ""
        if tm:
            sm = _STRING_RE.match(obj, tm.end())
            gtype = _unescape(next(g for g in sm.groups() if g is not None)).strip() if sm else ""
        fm = _FILES_RE.search(obj)
        if not fm:
            continue
        fend = _matching_bracket(obj, fm.end() - 1)
        names = [s.strip() for s in _strings(obj[fm.end():fend if fend > 0 else len(obj)])]
        groups.append((gtype, [s for s in names if s]))
    return groups


def is_delta(name: str) -> bool:
    return any(d in name for d in _DELTA)


def is_rig_conversion(name: str) -> bool:
    """'711 to 5128', '5128 to 711 (DD Bass)': the difference between two rigs, not something to tune to."""
    return bool(_RIG_CONVERSION_RE.search(name))


def usable_targets(groups) -> list[tuple[str, str]]:
    """[(group, name)] without Δ groups/files, compensation curves, rig conversions and repeats."""
    out, seen = [], set()
    for gtype, names in groups:
        if is_delta(gtype) or "compensation" in gtype.lower():
            continue
        for name in names:
            if is_delta(name) or _COMP_RE.search(name) or is_rig_conversion(name) or name.casefold() in seen:
                continue
            seen.add(name.casefold())
            out.append((gtype, name))
    return out


def classify(name: str) -> str:
    return STANDARD if _STANDARD_RE.search(name) else REVIEWER


def site_url(base_url: str) -> str:
    """The graph tool's folder for a data folder: '.../headphones/data/' -> '.../headphones/'."""
    return base_url[:-len("data/")] if base_url.endswith("data/") else base_url


def curve_url(base_url: str, name: str) -> str:
    file = name if name.lower().endswith(".txt") else name + TARGET_SUFFIX
    return base_url + urllib.parse.quote(file)


def _utf8(r) -> str:
    """config.js is UTF-8, but sent as text/javascript without a charset it would be read as Latin-1."""
    raw = getattr(r, "content", None)
    if isinstance(raw, bytes):
        try:
            return raw.decode("utf-8-sig")
        except UnicodeDecodeError:
            pass
    return r.text


def fetch_config(db: squig.DBTarget, timeout=TIMEOUT_S) -> str | None:
    """The database's config.js text (either place), or None. Never raises."""
    site = site_url(db.base_url)
    for path in CONFIG_PATHS:
        try:
            r = squig.capped_get(squig.http(), site + path, timeout)
        except Exception:  # noqa: BLE001 - any network problem means "no curves from this site"
            continue
        text = _utf8(r) if r.status_code == 200 else ""
        if text and not text.lstrip().startswith("<") and _TARGETS_RE.search(text):
            return text
    return None


def db_curves(db: squig.DBTarget, js: str | None) -> list[dict]:
    if not js:
        return []
    out = []
    for group, name in usable_targets(parse_config_targets(js)):
        out.append({"name": name, "group": group, "category": classify(name), "reviewer": db.reviewer,
                    "rig": db.rig, "kind": db.kind, "base_url": db.base_url, "url": curve_url(db.base_url, name)})
    return out


def fetch_db_curves(db: squig.DBTarget) -> list[dict]:
    try:
        return db_curves(db, fetch_config(db))
    except Exception:  # noqa: BLE001 - a strange config.js must not stop the other sites
        return []


# ------------------------------------------------------------------------------------------
# Index
# ------------------------------------------------------------------------------------------

def curve_key(name: str) -> str:
    return " ".join(name.casefold().split())


def _owner_score(curve: dict) -> int:
    """1 when the site looks like the curve's author's own ('Precog' on precog.squig.link)."""
    if curve["category"] != REVIEWER:
        return 0
    host = urllib.parse.urlparse(curve["base_url"]).netloc.split(".")[0].casefold()
    where = f"{curve['reviewer'].casefold()} {host}"
    key = curve_key(curve["name"])
    for alias, owners in _OWNER_ALIASES.items():
        if key.startswith(alias) and any(o in where for o in owners):
            return 1
    words = [w for w in re.split(r"[^\w]+", key) if len(w) >= 3 and not w.isdigit() and w not in _GENERIC_WORDS]
    return int(any(w in where or (len(host) >= 3 and host in w) for w in words))


def _site_rank(curve: dict) -> int:
    host = urllib.parse.urlparse(curve["base_url"]).netloc.casefold()
    return _WELL_KNOWN_SITES.index(host) if host in _WELL_KNOWN_SITES else len(_WELL_KNOWN_SITES)


def merge_curves(curves: list[dict]) -> list[dict]:
    """One entry per curve name and rig: the author's own site first if there is one, else a well-known site
    (squig.link itself, hbb, precog, ...), else the first site that offers it. Every other site offering it
    is kept in "sources" (fallbacks for the download)."""
    groups: dict[tuple, list[dict]] = {}
    for c in curves:
        groups.setdefault((curve_key(c["name"]), c["rig"]), []).append(c)
    out = []
    for same in groups.values():
        ranked = sorted(enumerate(same), key=lambda t: (-_owner_score(t[1]), _site_rank(t[1]), t[0]))
        main = dict(ranked[0][1])
        main["sources"] = [{k: c[k] for k in ("reviewer", "rig", "base_url", "url")} for _i, c in ranked]
        main["label"] = curve_label(main)
        out.append(main)
    out.sort(key=lambda c: (c["category"] != STANDARD, c["name"].casefold(), c["reviewer"].casefold()))
    return out


def _probe(url: str, timeout=TIMEOUT_S):
    """True: the file is there; False: the site says it isn't; None: couldn't tell (offline, odd answer)."""
    try:
        r = squig.http().head(url, timeout=timeout, allow_redirects=True)
    except Exception:  # noqa: BLE001
        return None
    if r.status_code == 200:
        return True
    return False if r.status_code in (404, 410) else None


def verify_sources(curve: dict) -> dict | None:
    """Sites list curves they never uploaded ("Fortnite (Coming Soon)"). Put the first site that really has
    the file first; None when every site answers that it's missing. Unknown answers keep the curve as it is."""
    sources = curve.get("sources") or []
    missing = []
    for i, src in enumerate(sources):
        got = _probe(src["url"])
        if got:
            if i == 0 and not missing:
                return curve
            rest = [s for s in sources if s is not src and s not in missing] + missing
            out = dict(curve, reviewer=src["reviewer"], rig=src["rig"], base_url=src["base_url"], url=src["url"],
                       sources=[src] + rest)
            out["label"] = curve_label(out)
            return out
        if got is False:
            missing.append(src)
    return None if sources and len(missing) == len(sources) else curve


def curve_label(c: dict) -> str:
    more = len(c.get("sources") or ()) - 1
    extra = f" +{more}" if more > 0 else ""
    return f"{c['name']}  ·  {c['reviewer']}{extra} | {c['rig']}"


def load_cached(kind: str = squig.KIND_IEM, max_age_s=None):
    path = cache_path(kind)
    max_age = squig.INDEX_TTL_S if max_age_s is None else max_age_s
    try:
        if path.exists() and time.time() - path.stat().st_mtime < max_age:
            data = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(data, list) and data and all(isinstance(c, dict) and c.get("name") and c.get("url")
                                                      for c in data):
                return data
    except (OSError, ValueError):
        pass
    return None


def build_index(kind: str = squig.KIND_IEM, force_refresh=False, progress=None, max_workers=16,
                dbs=None, verify=True) -> list[dict]:
    """Every target curve offered by the squig.link databases of one kind. Never raises: [] when offline.
    With `verify`, curves whose file no site really has are left out (one HEAD request per curve)."""
    say = progress or (lambda _m: None)
    if not force_refresh:
        cached = load_cached(kind)
        if cached:
            return cached
    try:
        targets = list(dbs) if dbs is not None else squig.fetch_directory(kind)
        with ThreadPoolExecutor(max_workers=max_workers) as pool:
            per_db = list(pool.map(fetch_db_curves, targets))  # in directory order, so "first" is stable
            curves = merge_curves([c for got in per_db for c in got])
            if verify:
                curves = [c for c in pool.map(verify_sources, curves) if c is not None]
        squig._close_other_sessions()
    except Exception:  # noqa: BLE001 - offline or anything odd: no curves, never a crash
        curves = []
    if curves:
        squig._atomic_write(cache_path(kind), json.dumps(curves))
    else:
        curves = load_cached(kind, max_age_s=float("inf")) or []  # offline: an old list beats none
    say(f"{len(curves)} target curves available.")
    return curves


def by_category(curves) -> dict[str, list[dict]]:
    out = {STANDARD: [], REVIEWER: []}
    for c in curves:
        out.get(c.get("category"), out[REVIEWER]).append(c)
    return out


# ------------------------------------------------------------------------------------------
# Download
# ------------------------------------------------------------------------------------------

def measurement_label(c: dict) -> str:
    return f"{c['name']} target — {c['reviewer']}"


def download_curve(curve: dict, use_cache=True) -> Measurement:
    """The curve as a single-channel measurement, from its main site or any other site that offers it."""
    sources = curve.get("sources") or [{k: curve.get(k, "") for k in ("reviewer", "rig", "base_url", "url")}]
    problems = []
    for src in sources:
        try:
            text = squig.cached_get_text(src["url"], use_cache=use_cache)
            if not text:
                problems.append(f"{src['reviewer']}: not found")
                continue
            spl, valid = dsp.parse_fr_text(text)
        except Exception as e:  # noqa: BLE001 - try the next site
            problems.append(f"{src['reviewer']}: {e}")
            continue
        found = dict(curve, reviewer=src["reviewer"], rig=src["rig"], base_url=src["base_url"], url=src["url"])
        return Measurement(spl=np.asarray(spl), valid=np.asarray(valid), label=measurement_label(found),
                           model=curve["name"], reviewer=src["reviewer"], rig=src["rig"],
                           variant=squig.DEFAULT_VARIANT, channels=1, short=curve["name"],
                           base_url=src["base_url"], file=urllib.parse.unquote(src["url"][len(src["base_url"]):]))
    raise FileNotFoundError(f"The target curve '{curve['name']}' could not be downloaded"
                            + (f" ({'; '.join(problems)})" if problems else "") + ".")


def is_curve_file(file: str) -> bool:
    return str(file).endswith(TARGET_SUFFIX)


def find_curve(curves, name: str, rig: str | None = None, base_url: str | None = None) -> dict | None:
    """The index entry for a saved curve: same name (and rig), preferring the same site."""
    key = curve_key(name)
    same = [c for c in curves if curve_key(c["name"]) == key and (rig is None or c["rig"] == rig)]
    if base_url:
        for c in same:
            if any(s.get("base_url") == base_url for s in c.get("sources") or [c]):
                return c
    return same[0] if same else None


def curve_from_saved(name: str, reviewer: str, rig: str, base_url: str, kind: str, url: str = "") -> dict:
    """A curve entry rebuilt from a favourite or a profile, for when the index hasn't loaded (or lost it)."""
    c = {"name": name, "group": "", "category": classify(name), "reviewer": reviewer, "rig": rig, "kind": kind,
         "base_url": base_url, "url": url or curve_url(base_url, name)}
    c["sources"] = [{k: c[k] for k in ("reviewer", "rig", "base_url", "url")}]
    c["label"] = curve_label(c)
    return c
