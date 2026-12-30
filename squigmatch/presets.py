"""Preset library: EQs the user saved (My Library), favourites, online copies, import and export (spec:
docs/presets.md, "Preset" and "Library operations"). No Qt and no network here.

Presets keep their EQ as a plain dict ({"preamp", "bands"}) rather than a ManualEq, because presets copied from
online sources can have more bands than the editor's 12. Opening one in the editor keeps the 12 strongest.

The library lives in one JSON file (default CONFIG_DIR/presets.json), rewritten atomically on every change. A file
that cannot be read as a library is moved to "<name>.bak" and the library starts empty.

Two SquigMatch windows can share the file: a change holds "<name>.lock" and re-reads the file first if it differs
from what this library last saw, so one window never erases what the other saved. Reading takes no file lock.
"""
from __future__ import annotations

import json
import os
import re
import threading
import time
import uuid
from contextlib import contextmanager
from dataclasses import dataclass, replace
from pathlib import Path

from . import export, file_lock, safe_file, squig
from .manual_eq import Band, ManualEq, _clean

SOURCES = ("mine", "autoeq", "opra")
KINDS = ("iem", "headphone", "")
SOURCE_LABELS = {"mine": "My Library", "autoeq": "AutoEQ", "opra": "OPRA"}
FILE_VERSION = 1
NAME_MAX = 120
FILTERS = ("all", "favourites")
LOCK_WAIT_S = 10.0   # for another window to finish saving
REPLACE_WAIT_S = 2.0   # for another window to finish reading (Windows won't replace a file that is open)
_PREAMP_LINE = re.compile(r"(?im)^\s*preamp\s*:")


def _now() -> float:
    return time.time()


def eq_from_dict(d) -> ManualEq:
    """A manual EQ from {"preamp", "bands"} without the editor's band cap (presets may hold more bands).
    Values are clamped like ManualEq does. ValueError when the shape is wrong."""
    if not isinstance(d, dict) or not isinstance(d.get("bands", []), list):
        raise ValueError("an EQ needs a 'bands' list")
    try:
        bands = [_clean(Band(b["type"], b["fc"], b["gain"], b["q"], bool(b.get("enabled", True))))
                 for b in d.get("bands", [])]
        preamp = float(d.get("preamp", 0.0))
    except (KeyError, TypeError, AttributeError) as e:
        raise ValueError(f"a band is missing a field ({e})") from None
    except (OverflowError, RecursionError):
        raise ValueError("a number is too large") from None
    eq = ManualEq([], preamp)
    eq.bands = bands
    return eq


def _clean_name(name) -> str:
    s = re.sub(r"\s+", " ", str(name or "")).strip()
    if not s:
        raise ValueError("Give the preset a name.")
    return s[:NAME_MAX]


def _text(value, default: str = "") -> str:
    return default if value is None else str(value)


@dataclass
class Preset:
    id: str
    name: str
    eq: dict
    source: str = "mine"
    author: str = ""
    details: str = ""
    kind: str = ""
    favourite: bool = False
    created: float = 0.0
    updated: float = 0.0
    notes: str = ""

    def to_dict(self) -> dict:
        return {"id": self.id, "name": self.name, "eq": dict(self.eq), "source": self.source,
                "author": self.author, "details": self.details, "kind": self.kind, "favourite": self.favourite,
                "created": self.created, "updated": self.updated, "notes": self.notes}

    @classmethod
    def from_dict(cls, d) -> "Preset":
        """Read one preset. ValueError when it is not usable (no EQ, bad bands)."""
        if not isinstance(d, dict):
            raise ValueError("a preset must be an object")
        pid = _text(d.get("id")).strip() or uuid.uuid4().hex[:12]
        name = _text(d.get("name")).strip()[:NAME_MAX] or "Untitled preset"
        eq = eq_from_dict(d.get("eq")).to_dict()
        source = _text(d.get("source"), "mine")
        kind = _text(d.get("kind"))
        now = _now()
        try:
            created = float(d.get("created") or now)
            updated = float(d.get("updated") or now)
        except (TypeError, ValueError, OverflowError):
            raise ValueError("a date is not a number") from None
        return cls(id=pid, name=name, eq=eq, source=source if source in SOURCES else "mine",
                   author=_text(d.get("author")), details=_text(d.get("details")),
                   kind=kind if kind in KINDS else "", favourite=bool(d.get("favourite", False)),
                   created=created, updated=updated, notes=_text(d.get("notes")))

    def manual_eq(self) -> ManualEq:
        return eq_from_dict(self.eq)


def _matches(words: list[str], *fields) -> bool:
    hay = " ".join(_text(f) for f in fields).lower()
    return all(w in hay for w in words)


class Library:
    """The saved presets. Every public method is thread-safe; changes are written to disk at once."""

    def __init__(self, path=None):
        self.path = Path(path) if path is not None else squig.CONFIG_DIR / "presets.json"
        self._lock = threading.RLock()
        self.presets: list[Preset] = []
        self._blocked: str | None = None   # why saving is refused (the file on disk could not be read or kept)
        self.load()

    # ------------------------------------------------------------------ file
    def load(self) -> None:
        with self._lock:
            self._blocked = None
            self._seen = None      # the file's bytes as last loaded or saved
            self._dropped = False  # the file holds presets that couldn't be read: saving would lose them
            try:
                raw_bytes = self.path.read_bytes()
            except FileNotFoundError:
                return
            except OSError as e:
                # unreadable (locked, no permission): never save over it
                self._blocked = f"Could not read the preset library ({e.strerror or e}); not saving over it."
                return
            self._adopt(raw_bytes, move_damaged=False)
            if self._seen is None:      # damaged: only moved aside under the file lock, after reading it again
                try:
                    with self._shared():
                        pass
                except OSError:
                    pass                # the next change tries again

    def _adopt(self, raw_bytes: bytes, move_damaged: bool = True) -> None:
        """Take the file's presets. A damaged file is moved aside (or, without `move_damaged`, left alone) and
        what is in memory is kept."""
        try:
            data = safe_file.parse_json(raw_bytes)
            raw = data.get("presets") if isinstance(data, dict) else None
            if not isinstance(raw, list):
                raise ValueError("not a preset library")
        except ValueError:
            if not move_damaged:
                return
            self._seen = raw_bytes      # if it can't be moved, don't try again (saving stays refused)
            self._move_damaged_aside()
            return
        self.presets = self._read_many(raw)
        self._dropped = len(self.presets) < len(raw)
        self._seen = raw_bytes
        self._blocked = None

    def _refresh(self, move_damaged: bool = True) -> None:
        """Pick up what another window saved. Raises OSError when the file is there but can't be read."""
        try:
            raw_bytes = self.path.read_bytes()
        except FileNotFoundError:
            self._blocked, self._seen, self._dropped = None, None, False      # nothing left to save over
            return
        except OSError as e:
            raise OSError(f"Could not read the preset library ({e.strerror or e}); not saving over it.") from None
        if raw_bytes != self._seen:
            self._adopt(raw_bytes, move_damaged)

    @contextmanager
    def _shared(self):
        """Hold the library across processes, up to date with the file."""
        with self._lock:
            lock = safe_file.locked(self.path, LOCK_WAIT_S)
            try:
                lock.__enter__()
            except file_lock.LockTimeout:
                raise OSError("Another SquigMatch window is busy with the preset library. Try again.") from None
            except OSError as e:
                raise OSError(f"Could not save the preset library ({e.strerror or e}).") from None
            try:
                self._refresh()
                before = list(self.presets)
                try:
                    yield
                except BaseException:
                    self.presets = before      # a change that wasn't saved didn't happen
                    raise
            finally:
                lock.__exit__(None, None, None)

    def _catch_up(self) -> None:
        """Before reading: show the other window's changes, or what we have if the file can't be had now. No file
        lock (saves swap the file in whole), so a damaged file is not moved: only a change may do that."""
        try:
            self._refresh(move_damaged=False)
        except OSError:
            pass

    def _read_many(self, raw: list) -> list[Preset]:
        out: list[Preset] = []
        seen: set[str] = set()
        for item in raw:
            try:
                p = Preset.from_dict(item)
            except ValueError:
                continue  # one bad preset does not lose the others
            if p.id in seen:
                p = replace(p, id=self._unused_id(seen))
            seen.add(p.id)
            out.append(p)
        return out

    def _move_damaged_aside(self) -> None:
        try:
            safe_file.move_aside(self.path)
        except OSError as e:
            # could not keep the damaged file: refuse to save rather than overwrite it
            self._blocked = f"The preset library is damaged and could not be moved aside ({e.strerror or e})."

    def _copy_aside(self) -> None:
        """Keep the file as it is before a save drops the presets in it that couldn't be read."""
        try:
            safe_file.keep_copy(self.path, self._seen)
        except OSError as e:
            raise OSError(f"Could not keep a copy of the preset library ({e.strerror or e}); not saving over "
                          "it.") from None
        self._dropped = False

    def _save(self) -> None:
        if self._blocked:
            raise OSError(self._blocked)
        if self._dropped:
            self._copy_aside()
        data = {"version": FILE_VERSION, "presets": [p.to_dict() for p in self.presets]}
        written = json.dumps(data, indent=2, ensure_ascii=False).replace("\n", os.linesep).encode("utf-8")
        try:
            safe_file.write(self.path, written, REPLACE_WAIT_S)
        except OSError as e:
            raise OSError(f"Could not save the preset library ({e.strerror or e}).") from None
        self._seen = written      # not read back: another window may have replaced it already

    # ------------------------------------------------------------------ lookup
    def _ids(self) -> set[str]:
        return {p.id for p in self.presets}

    def _unused_id(self, taken: set[str]) -> str:
        while True:
            pid = uuid.uuid4().hex[:12]
            if pid not in taken:
                return pid

    def _new_id(self) -> str:
        return self._unused_id(self._ids())

    def _index(self, pid) -> int:
        for i, p in enumerate(self.presets):
            if p.id == pid:
                return i
        raise ValueError(f"no preset with id {pid!r}")

    def get(self, pid) -> Preset:
        with self._lock:
            self._catch_up()
            return replace(self.presets[self._index(pid)])

    def list(self, filter: str = "all", query: str = "") -> list[Preset]:
        """Presets sorted by name. filter: "all" or "favourites". query: every word must appear in name, author
        or details (case-insensitive)."""
        if filter not in FILTERS:
            raise ValueError(f"unknown filter {filter!r} (use 'all' or 'favourites')")
        words = str(query or "").lower().split()
        with self._lock:
            self._catch_up()
            out = [replace(p) for p in self.presets
                   if (filter == "all" or p.favourite) and (not words or _matches(words, p.name, p.author, p.details))]
        return sorted(out, key=lambda p: (p.name.casefold(), p.name))

    # ------------------------------------------------------------------ changes
    def save(self, name, eq, kind: str = "", source: str = "mine", author: str = "", details: str = "",
             notes: str = "") -> Preset:
        """A new preset. `eq` is a ManualEq or its dict."""
        if source not in SOURCES:
            raise ValueError(f"unknown source {source!r}")
        if kind not in KINDS:
            raise ValueError(f"unknown kind {kind!r} (use 'iem', 'headphone' or '')")
        eq_dict = _eq_dict(eq)
        with self._shared():
            now = _now()
            p = Preset(self._new_id(), _clean_name(name), eq_dict, source, _text(author), _text(details), kind,
                       False, now, now, _text(notes))
            self.presets.append(p)
            self._save()
            return replace(p)

    def save_copy(self, preset: Preset) -> Preset:
        """Save an online preset to My Library. An identical copy already there (same source, name, author and
        EQ) is returned instead of adding another."""
        with self._shared():
            for p in self.presets:
                if (p.source, p.name, p.author, p.eq) == (preset.source, preset.name, preset.author, preset.eq):
                    return replace(p)
            now = _now()
            new = replace(preset, id=self._new_id(), favourite=False, created=now, updated=now,
                          eq=dict(preset.eq))
            self.presets.append(new)
            self._save()
            return replace(new)

    def merge(self, raw: bytes) -> tuple[int, int]:
        """Add another library file's presets, with their dates, notes and favourites, except the ones that are
        already here (same source, name, author and EQ). (how many were new, how many could not be read);
        ValueError when it isn't a preset library."""
        data = safe_file.parse_json(raw)
        items = data.get("presets") if isinstance(data, dict) else None
        if not isinstance(items, list):
            raise ValueError("not a preset library")
        found = self._read_many(items)
        with self._shared():
            here = [(p.source, p.name, p.author, p.eq) for p in self.presets]
            new = [p for p in found if (p.source, p.name, p.author, p.eq) not in here]
            for p in new:
                self.presets.append(replace(p, id=self._new_id()) if p.id in self._ids() else p)
            if new:
                self._save()
        return len(new), len(items) - len(found)

    def update_eq(self, pid, eq) -> Preset:
        with self._shared():
            i = self._index(pid)
            self.presets[i] = replace(self.presets[i], eq=_eq_dict(eq), updated=_now())
            self._save()
            return replace(self.presets[i])

    def rename(self, pid, name) -> Preset:
        with self._shared():
            i = self._index(pid)
            self.presets[i] = replace(self.presets[i], name=_clean_name(name), updated=_now())
            self._save()
            return replace(self.presets[i])

    def duplicate(self, pid) -> Preset:
        with self._shared():
            src = self.presets[self._index(pid)]
            now = _now()
            name = _clean_name(f"{src.name} (copy)")
            new = replace(src, id=self._new_id(), name=name, favourite=False, created=now, updated=now,
                          eq=dict(src.eq))
            self.presets.append(new)
            self._save()
            return replace(new)

    def delete(self, pid) -> None:
        with self._shared():
            del self.presets[self._index(pid)]
            self._save()

    def set_favourite(self, pid, on: bool = True) -> Preset:
        with self._shared():
            i = self._index(pid)
            self.presets[i] = replace(self.presets[i], favourite=bool(on), updated=_now())
            self._save()
            return replace(self.presets[i])

    # ------------------------------------------------------------------ import
    def import_text(self, name, text: str):
        """An Equalizer APO or AutoEq ParametricEQ text as one new preset named after the file. Returns
        (preset, warnings). ValueError when the text has no preamp and no filters."""
        eq, warnings = ManualEq.from_text(text)
        if not eq.bands and not _PREAMP_LINE.search(str(text)):
            raise ValueError("No EQ found in this file (expected 'Preamp:' and 'Filter' lines).")
        p = self.save(_clean_name(name), eq, source="mine")
        return p, warnings

    def import_library(self, text: str) -> dict:
        """Merge a SquigMatch library .json (or a bare list of presets) into this library.
        A preset already here (same name, EQ, source and author, whatever its id) is skipped, so a file can be
        imported again. Otherwise a preset whose id is taken gets a new one.
        Returns {"added", "skipped", "warnings"}."""
        try:
            data = json.loads(str(text))
        except (ValueError, RecursionError):
            raise ValueError("This is not a SquigMatch preset file (the JSON could not be read).") from None
        raw = data.get("presets") if isinstance(data, dict) else data
        if not isinstance(raw, list):
            raise ValueError("This is not a SquigMatch preset file (no 'presets' list).")
        added = skipped = 0
        warnings: list[str] = []
        with self._shared():
            by_id = {p.id: p for p in self.presets}
            before = list(self.presets)      # not what this file adds: its own twins all come in
            for n, item in enumerate(raw, start=1):
                try:
                    p = Preset.from_dict(item)
                except ValueError as e:
                    warnings.append(f"preset {n} skipped: {e}")
                    continue
                same = by_id.get(p.id)
                if ((same is not None and (same.name, same.eq, same.source) == (p.name, p.eq, p.source))
                        or any((q.source, q.name, q.author, q.eq) == (p.source, p.name, p.author, p.eq)
                               for q in before)):
                    skipped += 1
                    continue
                if same is not None:
                    p = replace(p, id=self._unused_id(set(by_id)))
                by_id[p.id] = p
                self.presets.append(p)
                added += 1
            if added:
                self._save()
        return {"added": added, "skipped": skipped, "warnings": warnings}

    # ------------------------------------------------------------------ export
    def export_preset(self, pid, fmt: str):
        """(file name, text) for one preset. fmt: "apo", "autoeq" or "wavelet"."""
        p = self.get(pid)
        eq = p.manual_eq()
        stem = export.safe_filename(p.name)
        if fmt == "apo":
            return f"{stem}.txt", eq.to_apo_text()
        if fmt == "autoeq":
            return f"{stem}.txt", eq.to_autoeq_text()
        if fmt == "wavelet":
            return f"{stem} (Wavelet).txt", export.wavelet_from_filters(eq.to_filters())
        raise ValueError(f"unknown format {fmt!r} (use 'apo', 'autoeq' or 'wavelet')")

    def export_library(self, which: str = "all"):
        """(file name, JSON text) for the whole library or only the favourites."""
        if which not in FILTERS:
            raise ValueError(f"unknown selection {which!r} (use 'all' or 'favourites')")
        with self._lock:
            self._catch_up()
            items = [p for p in self.presets if which == "all" or p.favourite]
            data = {"version": FILE_VERSION, "presets": [p.to_dict() for p in items]}
        name = "SquigMatch presets.json" if which == "all" else "SquigMatch favourite presets.json"
        return name, json.dumps(data, indent=2, ensure_ascii=False)

    # ------------------------------------------------------------------ preview
    def stats(self, preset: Preset, band_limit: int = 12) -> dict:
        """Numbers for the preview tiles. filters: enabled bands. fits: whether every band (bypassed ones count,
        as they do in the editor) fits in band_limit."""
        bands = preset.eq.get("bands", [])
        label = SOURCE_LABELS.get(preset.source, preset.source)
        if preset.author and preset.source != "mine":
            label = f"{label} · {preset.author}"
        return {"preamp": float(preset.eq.get("preamp", 0.0)),
                "filters": sum(1 for b in bands if b.get("enabled", True)),
                "fits": len(bands) <= band_limit,
                "source_label": label}


def _eq_dict(eq) -> dict:
    if isinstance(eq, ManualEq):
        return eq_from_dict(eq.to_dict()).to_dict()
    return eq_from_dict(eq).to_dict()
