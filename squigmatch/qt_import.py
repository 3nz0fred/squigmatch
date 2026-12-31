"""The new Windows app's one-time copy of what the earlier (Qt) app saved: lists, presets, recent EQs, saved
comparisons, the comparison that was open, band colours and device slot names. (Defaults, profiles, themes and the EQ
in the editor: QtImport.kt.)

The earlier app's folder is only read: no lock, no moving aside, no writing. Each kind is marked as done in
"qt-import.json" of the new folder once it is saved there, so that something deleted later doesn't come back. A kind
that couldn't be read or saved is tried again at the next start; the merging leaves out what is already there, so
doing it twice adds nothing.
"""
from __future__ import annotations

import json
from pathlib import Path

from . import band_colours, compare, eq_history, library, presets, safe_file
from .hwpeq import service

MARK = "qt-import.json"
FROM = "your earlier SquigMatch app"


def _count(n: int, one: str, many: str) -> str:
    return f"{n} {one if n == 1 else many}"


def _last(home: Path, raw: bytes) -> tuple[int, int]:
    """The comparison that was open in the earlier app; the new one keeps its own as a set with a fixed name."""
    data = safe_file.parse_json(raw)
    found = data.get("compare_last") if isinstance(data, dict) else None
    if found is None:
        return 0, 0
    if not isinstance(found, dict):
        return 0, 1
    cset = compare.CompareSet.from_dict(found)
    if not cset.curves and not cset.references:
        return 0, 0
    return compare.SetStore(home / "compare-sets.json").merge_last(cset), 0


# kind -> (file, merge(home, bytes) -> (added, left out), the added in words, the whole in words)
_KINDS = {
    "lists": ("library.json", lambda home, raw: library.Library(home / "library.json").merge(raw),
              lambda n: _count(n, "item in your lists", "items in your lists"), library.WHAT),
    "presets": ("presets.json", lambda home, raw: presets.Library(home / "presets.json").merge(raw),
                lambda n: _count(n, "preset", "presets"), "your presets"),
    "history": ("eq_history.json", lambda home, raw: eq_history.merge(raw, home / "eq_history.json"),
                lambda n: _count(n, "recent EQ", "recent EQs"), eq_history.WHAT),
    "comparisons": ("compare-sets.json", lambda home, raw: compare.SetStore(home / "compare-sets.json").merge(raw),
                    lambda n: _count(n, "saved comparison", "saved comparisons"), compare.SetStore.WHAT),
    "band_colours": ("band-colours.json", lambda home, raw: band_colours.merge(raw, home / "band-colours.json"),
                     lambda n: "your band colours", band_colours.WHAT),
    "slot_names": ("device-slot-names.json",
                   lambda home, raw: service.merge_slot_names(raw, home / "device-slot-names.json"),
                   lambda n: _count(n, "device slot name", "device slot names"), service.NAMES_WHAT),
    "last_comparison": ("ui.json", _last, lambda n: "the comparison you had open", ""),   # QtImport.kt reports a damaged ui.json
}


def _read_mark(path: Path) -> list[str]:
    raw = safe_file.read_bytes(path)
    if raw is None:
        return []
    # Only absence means first use. Guessing at a damaged or newer record can
    # bring back items deliberately deleted since the first import.
    record = safe_file.parse_json(raw)
    if not isinstance(record, dict) or type(record.get("version")) is not int or record["version"] != 1:
        raise ValueError("Unsupported import record")
    done = record.get("done")
    if not isinstance(done, list) or not all(isinstance(k, str) and k in _KINDS for k in done):
        raise ValueError("Invalid import record")
    return done


def run(qt_home, home) -> str | None:
    """Copy what hasn't been copied yet. What to tell the user, or None. Never raises an OSError."""
    qt_home, home = Path(qt_home), Path(home)
    try:
        done = _read_mark(home / MARK)
    except ValueError:
        return ("Saved data import paused. SquigMatch can't recognise qt-import.json. "
                "Check the app version or restore a known good backup in Settings.")
    except OSError:
        return "Saved data import paused. SquigMatch can't read qt-import.json and will retry at the next start."
    before = list(done)
    got, damaged, failed, left_out = [], [], False, 0
    for kind, (name, merge, words, what) in _KINDS.items():
        if kind in done:
            continue
        try:
            raw = safe_file.read_bytes(qt_home / name)
            if raw is None:
                continue
            added, bad = merge(home, raw)
        except OSError:
            failed = True
            continue
        except ValueError:
            if what:
                damaged.append(what)
        else:
            left_out += bad
            if added:
                got.append(words(added))
        done.append(kind)
    if done != before:
        try:
            safe_file.write(home / MARK, json.dumps({"version": 1, "done": done}).encode("utf-8"))
        except OSError:
            failed = True
    said = []
    if got:
        said.append(f"Also copied from {FROM}: {', '.join(got)}.")
    if left_out:
        said.append(f"{_count(left_out, 'saved item', 'saved items')} there could not be read and "
                    f"{'was' if left_out == 1 else 'were'} left out.")
    if damaged:
        said.append(f"Not copied, because the file there is damaged: {', '.join(damaged)}.")
    if failed:
        said.append(f"Not everything from {FROM} could be copied. SquigMatch will try again at the next start.")
    return " ".join(said) or None
