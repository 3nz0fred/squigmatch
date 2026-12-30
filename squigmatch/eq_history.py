"""Shared recent EQ history across workspaces, editor and Device EQ.

Pure Python (no Qt): stored atomically in CONFIG_DIR / "eq_history.json", newest first, capped at MAX_ENTRIES and
deduplicated by (label, eq).
"""
from __future__ import annotations

import json
import re
import threading
import uuid
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path

from . import dsp, safe_file, squig

FILE_VERSION = 1
MAX_ENTRIES = 30
LABEL_MAX = 120
SOURCES = ("match", "device_write", "editor")
KINDS = ("", squig.KIND_IEM, squig.KIND_HEADPHONE)

_lock = threading.RLock()


def _history_path(path=None) -> Path:
    return Path(path) if path is not None else squig.CONFIG_DIR / "eq_history.json"


def _clean_label(label) -> str:
    s = re.sub(r"\s+", " ", str(label or "")).strip()
    return s[:LABEL_MAX] if s else "Untitled EQ"


def _normalize_eq(eq) -> dict:
    """Normalize a dict, ManualEq, HwEq or list of filters into {"preamp": float, "bands": [...]}."""
    if hasattr(eq, "to_dict"):
        d = eq.to_dict()
    elif hasattr(eq, "bands") and hasattr(eq, "pregain"):
        d = {
            "preamp": float(eq.pregain),
            "bands": [
                {"type": b.type, "fc": float(b.fc), "gain": float(b.gain), "q": float(b.q),
                 "enabled": bool(getattr(b, "enabled", True))}
                for b in eq.bands
            ],
        }
    elif isinstance(eq, dict):
        d = eq
    else:
        raise ValueError("eq_dict must be a dict with 'bands'")

    raw_bands = d.get("bands", [])
    if not isinstance(raw_bands, list):
        raise ValueError("an EQ needs a 'bands' list")
    try:
        bands = [
            {
                "type": str(b["type"]),
                "fc": float(b["fc"]),
                "gain": float(b["gain"]),
                "q": float(b["q"]),
                "enabled": bool(b.get("enabled", True)),
            }
            for b in raw_bands
        ]
        preamp = float(d.get("preamp", 0.0))
    except (KeyError, TypeError, ValueError, AttributeError) as e:
        raise ValueError(f"a band is missing a valid field ({e})") from None
    return {"preamp": preamp, "bands": bands}


@dataclass(frozen=True)
class HistoryEntry:
    id: str
    label: str
    kind: str
    source: str
    eq: dict
    created: str

    def to_dict(self) -> dict:
        return {
            "id": self.id,
            "label": self.label,
            "kind": self.kind,
            "source": self.source,
            "eq": dict(self.eq),
            "created": self.created,
        }

    @classmethod
    def from_dict(cls, d) -> "HistoryEntry":
        if not isinstance(d, dict):
            raise ValueError("a history entry must be an object")
        eid = str(d.get("id") or "").strip() or uuid.uuid4().hex[:12]
        label = _clean_label(d.get("label"))
        kind = str(d.get("kind") or "")
        if kind not in KINDS:
            kind = ""
        source = str(d.get("source") or "editor")
        if source not in SOURCES:
            raise ValueError(f"unknown source {source!r}")
        eq = _normalize_eq(d.get("eq"))
        created = str(d.get("created") or "").strip() or datetime.now().isoformat(timespec="seconds")
        return cls(id=eid, label=label, kind=kind, source=source, eq=eq, created=created)

    @property
    def band_count(self) -> int:
        return len(self.eq.get("bands", []))

    def peq_filters(self) -> list[dsp.PEQFilter]:
        return [
            dsp.PEQFilter(b["type"], float(b["fc"]), float(b["gain"]), float(b["q"]))
            for b in self.eq.get("bands", [])
            if b.get("enabled", True)
        ]


WHAT = "the recent EQ history"


def _parse(raw: bytes) -> tuple[list[HistoryEntry], int]:
    """(entries, how many could not be read). ValueError when the file is not a history at all."""
    data = safe_file.parse_json(raw)
    items = data.get("entries") if isinstance(data, dict) else None
    if not isinstance(items, list):
        raise ValueError("not a history file")
    out: list[HistoryEntry] = []
    bad = 0
    for item in items:
        try:
            out.append(HistoryEntry.from_dict(item))
        except ValueError:
            bad += 1
    return out, bad


def load_history(path=None) -> list[HistoryEntry]:
    """Return recent EQ history entries, newest first. Returns [] if missing or unreadable."""
    target = _history_path(path)
    with _lock:
        try:
            raw = safe_file.read_bytes(target)
            return [] if raw is None else _parse(raw)[0][:MAX_ENTRIES]
        except (OSError, ValueError):
            return []


def record_eq(label: str, eq_dict, source: str, kind: str = "", path=None) -> HistoryEntry:
    """Record an EQ in history (newest first, deduped by (label, eq), max 30 entries)."""
    if source not in SOURCES:
        raise ValueError(f"unknown source {source!r} (expected one of {SOURCES})")
    if kind not in KINDS:
        raise ValueError(f"unknown kind {kind!r} (expected one of {KINDS})")
    clean = _clean_label(label)
    norm_eq = _normalize_eq(eq_dict)
    entry = HistoryEntry(
        id=uuid.uuid4().hex[:12],
        label=clean,
        kind=kind,
        source=source,
        eq=norm_eq,
        created=datetime.now().isoformat(timespec="seconds"),
    )
    target = _history_path(path)
    with _lock, safe_file.editing(target, WHAT, _parse) as (found, raw):
        existing, bad = found or ([], 0)
        _store(target, [entry] + [e for e in existing if (e.label, e.eq) != (clean, norm_eq)], raw if bad else None)
    return entry


def _store(target: Path, entries: list[HistoryEntry], damaged: bytes | None) -> None:
    """Save the newest entries. `damaged`: the file's bytes when it holds entries that are about to be left out."""
    if damaged is not None:
        try:
            safe_file.keep_copy(target, damaged)
        except OSError as e:
            raise OSError(f"Could not save {WHAT} ({e.strerror or e}).") from None
    data = {"version": FILE_VERSION, "entries": [e.to_dict() for e in entries[:MAX_ENTRIES]]}
    safe_file.save(target, WHAT, json.dumps(data, indent=2, ensure_ascii=False).encode("utf-8"))


def merge(raw: bytes, path=None) -> tuple[int, int]:
    """Add another history file's entries by date, except the ones that are already here (same label and EQ).
    (how many were added, how many could not be read); ValueError when it isn't a history."""
    others, unread = _parse(raw)
    target = _history_path(path)
    with _lock, safe_file.editing(target, WHAT, _parse) as (found, here):
        existing, bad = found or ([], 0)
        seen = [(e.label, e.eq) for e in existing]
        new = []
        for e in others:
            if (e.label, e.eq) not in seen:
                seen.append((e.label, e.eq))
                new.append(e)
        both = sorted(existing + new, key=lambda e: e.created, reverse=True)[:MAX_ENTRIES]
        added = sum(any(e is n for n in new) for e in both)
        if added:
            _store(target, both, here if bad else None)
    return added, unread


def clear_history(path=None) -> None:
    """Remove all stored EQ history entries."""
    target = _history_path(path)
    with _lock:
        safe_file.remove(target, WHAT)
