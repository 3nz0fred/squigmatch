"""Sending one EQ to Equalizer APO without the Qt app's dialogs: plan() works out what a push would do and changes
nothing, push() does it. The other apps' data is the user's: a file SquigMatch didn't write is only replaced when
asked to, the profiles config.txt already assigns are kept, config.txt is copied before it changes, and both files
are swapped in whole."""
from __future__ import annotations

import errno
import hashlib
import json
import os
import sys
import tempfile
import threading
import time
import uuid
from contextlib import contextmanager
from datetime import datetime
from pathlib import Path

from . import apo_outputs, dsp, elevate, export, file_lock
from .elevate import DestinationChanged
from .problems import EngineProblem

BACKUP_TAG = ".squigmatch-backup-"
CLIP_TOLERANCE_DB = 0.05
LOCK_WAIT_S = 20.0
REPLACE_WAIT_S = 2.0   # for another program to close the file (Windows won't replace one that is open)
PUSH_TRIES = 3         # how often a push is planned again when a file changes while it waits
ADMIN_WAIT_S = 120.0   # for the elevated copy (Windows' own question comes before it and has its own time limit)
ANY = object()         # _replace: whatever the file holds now
RECORD_UNSAVED = "The list of which output uses which profile couldn't be saved in SquigMatch's folder."
REMOVED = "Removed. Equalizer APO's config.txt was updated."
NEEDS_ADMIN = ("There is no permission to write to Equalizer APO's folder, so nothing was changed. SquigMatch can "
               "do it as administrator: Windows will ask you first.")
CHANGED_SINCE_SHOWN = ("config.txt changed since this list was shown, so nothing was removed. "
                       "Check the list again.")


class FileHeld(PermissionError):
    """A file couldn't be swapped in, most likely because another program has it open."""


def current_assignments(raw: bytes, record: dict) -> tuple[dict, list[str]]:
    """(assignments, the outputs the default is written for) as config.txt has them now. The block is what
    Equalizer APO really does, and another SquigMatch app may have written it, so it wins over `record` (this app's
    apo-outputs.json), which only supplies labels and settles whether a lone output is "all other outputs".
    ValueError when the block can't be understood."""
    block = export.apo_read_block(export.decode_config(raw)[0])
    empty = {"default": None, "outputs": {}}
    if block is None:
        return empty, []
    known = {g.casefold(): e for g, e in (record.get("outputs") or {}).items()}
    default, others, files = block["default"], list(block["others"]), dict(block["outputs"])
    lone = block["maybe_others"]
    if lone and default is None and record.get("default") == files[lone] and lone.casefold() not in known:
        default, others = files.pop(lone), [lone]
    outputs = {g: {"file": f, "label": (known.get(g.casefold()) or {}).get("label") or g} for g, f in files.items()}
    return {"default": default, "outputs": outputs}, others


def _clip_warning(filters, preamp: float) -> str | None:
    over = dsp.peak_gain_db(filters) + preamp
    if over <= CLIP_TOLERANCE_DB:
        return None
    return (f"This EQ can clip: its boosts reach {over:+.1f} dB after the preamp. "
            f"A preamp of {preamp - over:.1f} dB or lower avoids it.")


def also_uses(assignments: dict, listed, guid: str | None, filename: str, shown=None) -> list[str]:
    """The outputs, besides the one chosen, that play `filename` now: writing to it changes them too. A push to all
    other outputs means to change those without a profile of their own, so only the others count then."""
    own = {g.casefold(): e["file"] for g, e in assignments["outputs"].items()}
    known = {o.guid.casefold() for o in listed}
    rows = [(o.guid.casefold(), o.label) for o in apo_outputs.pickable(listed, assignments)]
    rows += [(g.casefold(), e["label"]) for g, e in assignments["outputs"].items() if g.casefold() not in known]
    out = []
    for g, label in rows:
        if guid and g == guid.casefold():
            continue
        file = own.get(g) or (assignments["default"] if guid else None)
        if file and file.casefold() == filename.casefold():
            out.append((shown or {}).get(g, label))
    return out


def reaches(new_raw: bytes, guid: str | None, filename: str) -> bool:
    """Would any output play `filename` with this config.txt?"""
    block = export.apo_read_block(export.decode_config(new_raw)[0]) or {"default": None, "outputs": {}, "others": []}
    if guid:
        wanted = next((f for g, f in block["outputs"].items() if g.casefold() == guid.casefold()), None)
    else:       # a default that is only remembered is written for no output
        wanted = block["default"] if block["others"] or not block["outputs"] else None
    return bool(wanted) and wanted.casefold() == filename.casefold()    # Windows file names


CHANGED_SINCE_PREVIEW = ("Equalizer APO's folder or outputs changed since this was shown, so nothing was written. "
                         "Check it and push again.")


def reserved_name() -> str:
    return (f"{export.APO_MAIN_CONFIG} is Equalizer APO's own settings file, so a profile can't be saved under "
            "that name. Nothing was changed.")


def nothing_plays(filename: str) -> str:
    return (f"Nothing would play {filename}: every output SquigMatch can see has its own profile, or the list of "
            "outputs couldn't be read. Nothing was changed. Choose a single output instead.")


def plan(cfg_dir: Path, filters, preamp: float, name: str, output_guid: str | None = None) -> dict:
    """Everything a push of this EQ would do. Keys starting with "_" are for push()."""
    stem = export.safe_filename(name or "SquigMatch")
    if export.is_reserved_apo_name(stem):
        raise EngineProblem(reserved_name(), "apo_reserved_name")
    filename = f"{stem}.txt"
    profile_path = cfg_dir / filename
    config_path = cfg_dir / export.APO_MAIN_CONFIG
    try:
        found = config_path.read_bytes() if config_path.exists() else None
        raw = found or b""
        if profile_path.is_dir():
            raise EngineProblem(f"{profile_path} is a folder. Choose another name.", "apo_write_failed",
                                config_backup="")
        old_profile = profile_path.read_bytes() if profile_path.exists() else None
    except OSError as e:
        raise EngineProblem(f"Could not read Equalizer APO's folder ({e.strerror or e}). Nothing was changed.",
                            "apo_write_failed", config_backup="") from None

    record = apo_outputs.load_assignments()
    listed = apo_outputs.list_outputs()
    try:
        current, others = current_assignments(raw, record)
    except ValueError as e:
        raise EngineProblem(
            f"SquigMatch can't read its own block in {config_path}: {e}. Nothing was changed. Fix or remove the "
            "block by hand, then push again.", "apo_block_unreadable", config_path=str(config_path)) from None

    guid = output_guid or None
    if guid:   # keep config.txt's own spelling, so one output is never listed twice
        guid = next((g for g in current["outputs"] if g.casefold() == guid.casefold()), guid)
    by_guid = {o.guid.casefold(): o for o in listed}
    label = ""
    if guid:
        o = by_guid.get(guid.casefold())
        label = o.label if o else (current["outputs"].get(guid) or {}).get("label") or guid
    updated = apo_outputs.apply_choice(current, guid, filename, label)
    shown = apo_outputs.shown_labels(listed, updated)   # names as they will be: the chosen output counts as seen
    all_guids = [o.guid for o in listed]
    all_guids += [g for g in others if g.casefold() not in by_guid]   # don't drop outputs we can't see just now
    try:
        new_raw = export.apo_updated_config_assignments(
            raw, updated["default"], apo_outputs.per_output_files(updated), all_guids)
    except UnicodeEncodeError:
        raise EngineProblem(
            f"{config_path} is saved in an encoding that can't hold some characters of '{stem}'. Use a name with "
            "plain letters and digits, or re-save config.txt as UTF-8. Nothing was changed.",
            "apo_encoding") from None

    def same_file(name) -> bool:       # Windows file names: "HD600.txt" and "hd600.txt" are one file
        return bool(name) and name.casefold() == filename.casefold()

    if not reaches(new_raw, guid, filename):
        raise EngineProblem(nothing_plays(filename), "apo_reaches_nothing")

    assigned = {g.casefold(): e["file"] for g, e in updated["outputs"].items()}
    rows = []
    for o in apo_outputs.pickable(listed, updated):
        own = assigned.get(o.guid.casefold())
        rows.append({"guid": o.guid, "label": shown[o.guid.casefold()], "active": bool(o.active), "apo_installed": o.apo_installed,
                     "file": own or updated["default"] or "", "own": own is not None})
    rows += [{"guid": g, "label": shown.get(g.casefold(), e["label"]), "active": False, "apo_installed": None, "file": e["file"], "own": True}
             for g, e in updated["outputs"].items() if g.casefold() not in by_guid]
    uses = [r for r in rows if same_file(r["file"])]
    keeps = [r for r in rows if r["own"] and not same_file(r["file"])]
    missing_apo = [r["label"] for r in uses if r["apo_installed"] is False]

    if guid:
        target = shown.get(guid.casefold(), label)
        headline = f"for {target}"
    elif updated["outputs"]:
        target, headline = "all other outputs", "for all other outputs"
    else:
        target, headline = "all outputs", ""
    warnings = []
    if missing_apo:
        warnings.append(f"Equalizer APO isn't installed on {', '.join(missing_apo)}: run its Configurator.")
    if not listed:
        warnings.append("The list of outputs couldn't be read, so check that the right output uses the profile.")
    if keeps:
        warnings.append("Keeping their own profile: "
                        + ", ".join(f"{r['label']} ({r['file']})" for r in keeps) + ".")
    also = also_uses(current, listed, guid, filename, shown)
    if also and old_profile is not None:
        warnings.append(f"{', '.join(also)} already uses {filename}, so it changes too.")
    clip = _clip_warning(filters, preamp)
    if clip:
        warnings.append(clip)

    replaces = "none"
    if old_profile is not None:
        replaces = "squigmatch" if export.is_squigmatch_profile(old_profile) else "foreign"
    text = export.apo_text(filters, preamp, header_lines=[f"SquigMatch profile: {stem}"])
    # what a preview shows and a push may replace: a push told what was shown writes nothing when this differs
    seen = hashlib.sha256(json.dumps([
        str(profile_path), str(config_path), guid,
        *(None if b is None else hashlib.sha256(b).hexdigest() for b in (found, old_profile, new_raw)),
        sorted((r["guid"].casefold(), r["file"]) for r in uses),
        sorted((r["guid"].casefold(), r["file"]) for r in keeps),
    ]).encode("utf-8")).hexdigest()
    return {
        "seen": seen, "has_config": found is not None,
        "file": filename, "path": str(profile_path), "config_path": str(config_path), "target": target,
        "headline": f"{headline}: {filename}" if headline else f": {filename}",
        "outputs": rows, "uses_file": [r["label"] for r in uses],
        "keeps_own": [{"guid": r["guid"], "label": r["label"], "file": r["file"]} for r in keeps],
        "not_installed": missing_apo, "warnings": warnings, "replaces": replaces,
        "needs_overwrite": replaces == "foreign", "config_changes": new_raw != raw,
        "first_time": not export.apo_has_managed_include(export.decode_config(raw)[0]),
        "_raw": raw, "_found": found, "_new_raw": new_raw, "_old_profile": old_profile,
        "_profile": text.replace("\n", "\r\n").encode("utf-8"), "_assignments": updated,
    }


def public(planned: dict) -> dict:
    return {k: v for k, v in planned.items() if not k.startswith("_") and k != "headline"}


def message(planned: dict, verb: str, warnings) -> str:
    return " ".join([f"{verb} in Equalizer APO{' ' if planned['headline'][0] != ':' else ''}{planned['headline']}.",
                     *warnings])


def _backup_names(path: Path):
    """Names for a dated copy beside `path`, in the order to try them."""
    stem = f"{path.name}{BACKUP_TAG}{datetime.now().strftime('%Y%m%d-%H%M%S')}"
    yield path.with_name(stem)
    n = 2
    while True:
        yield path.with_name(f"{stem}-{n}")
        n += 1


def backup_path(path: Path) -> Path:
    """A name for a dated copy of `path` that nothing has yet. Only safe while holding apo_lock()."""
    return next(p for p in _backup_names(path) if not p.exists())


def _copy_aside(path: Path, data: bytes) -> Path:
    for copy in _backup_names(path):
        try:
            with open(copy, "xb") as fh:
                fh.write(data)
            return copy
        except FileExistsError:
            pass


def _replace(path: Path, data: bytes, expected=ANY) -> None:
    """All of `data` or nothing: a temp file beside the target (not a .txt, so APO ignores it), then swapped in.
    `expected` is the bytes read from the target, or None if it didn't exist: DestinationChanged if that no longer
    holds when a swap is tried."""
    target = Path(os.path.realpath(path))
    # not mkstemp: in a folder that refuses new files, Windows has it try other names practically for ever
    tmp = target.with_name(f".squigmatch-{uuid.uuid4().hex}.tmp")
    out = open(tmp, "xb")
    try:
        with out as fh:
            fh.write(data)
            fh.flush()
            os.fsync(fh.fileno())
        deadline = time.monotonic() + REPLACE_WAIT_S
        while True:
            try:
                if expected is not ANY and _holds(target) != expected:
                    raise DestinationChanged(f"{target.name} was changed by another program.")
                os.replace(tmp, target)
                break
            except PermissionError:
                if time.monotonic() < deadline:
                    time.sleep(0.05)
                elif target.exists() and os.access(target, os.W_OK):    # not marked read-only
                    raise FileHeld(errno.EACCES, f"{target.name} may be open in another program", str(target)) from None
                else:
                    raise
    except BaseException:
        try:
            os.remove(tmp)
        except OSError:
            pass
        raise


def _holds(path: Path) -> bytes | None:
    try:
        return path.read_bytes()
    except FileNotFoundError:
        return None


def push(cfg_dir: Path, filters, preamp: float, name: str, output_guid: str | None = None,
         overwrite: bool = False, allow_admin: bool = False, seen: str | None = None) -> dict:
    """Carry out plan(). `seen` is plan()'s own "seen" from the preview the user agreed to: when a plan made now
    differs, nothing is written ("apo_changed_since_preview"). Where Windows refuses the write, nothing is changed and the result is {"ok": False,
    "needs_admin": True, "message", ...}; called again with `allow_admin` (the user agreed), Windows is asked."""
    with apo_lock():
        for _ in range(PUSH_TRIES):
            try:
                return _push_locked(cfg_dir, filters, preamp, name, output_guid, overwrite, allow_admin, seen)
            except DestinationChanged:      # nothing of ours is left in place: plan again from what is there now
                pass
        raise EngineProblem("Could not write to Equalizer APO's folder: a file in it kept changing. Nothing was "
                            "changed. Try again.", "apo_write_failed", config_backup="")


@contextmanager
def apo_lock():
    """Held by every SquigMatch app while it reads config.txt in order to write it."""
    lock_path = Path(tempfile.gettempdir()) / "squigmatch-apo.lock"
    try:
        fd = file_lock.acquire(lock_path, LOCK_WAIT_S)
    except file_lock.LockTimeout:
        raise EngineProblem("Another SquigMatch window is writing to Equalizer APO. Try again.",
                            "apo_write_failed", config_backup="") from None
    except OSError:
        fd = None       # no lock file to be had here: carry on without one
    try:
        yield
    finally:
        if fd is not None:
            file_lock.release(fd)


def _delete(path: Path, ours: bytes) -> None:
    """Undo writing a new file: delete it only while it still holds what was written (DestinationChanged otherwise)."""
    now = _holds(path)
    if now is None:
        return
    if now != ours:
        raise DestinationChanged(f"{path.name} was changed by another program.")
    path.unlink()


def _push_locked(cfg_dir, filters, preamp, name, output_guid, overwrite, allow_admin, seen) -> dict:
    p = plan(cfg_dir, filters, preamp, name, output_guid)
    if seen and p["seen"] != seen:
        raise EngineProblem(CHANGED_SINCE_PREVIEW, "apo_changed_since_preview")
    profile_path, config_path = Path(p["path"]), Path(p["config_path"])
    if p["needs_overwrite"] and not overwrite:
        raise EngineProblem(
            f"{profile_path} already exists and wasn't written by SquigMatch, so it was left as it is. Choose "
            "another name, or confirm that it may be replaced.", "apo_foreign_file",
            file=p["file"], path=str(profile_path))

    config_backup = profile_backup = ""
    wrote_profile = False
    try:
        if p["config_changes"] and config_path.exists():
            config_backup = str(_copy_aside(config_path, p["_raw"]))
        if p["replaces"] == "foreign":
            profile_backup = str(_copy_aside(profile_path, p["_old_profile"]))
        _replace(profile_path, p["_profile"], expected=p["_old_profile"])
        wrote_profile = True
        if p["config_changes"]:
            _replace(config_path, p["_new_raw"], expected=p["_found"])
    except (OSError, DestinationChanged) as e:
        left = "Nothing was changed."
        if wrote_profile:   # config.txt is as before: put the profile back too
            try:
                if p["_old_profile"] is None:
                    _delete(profile_path, p["_profile"])
                else:
                    _replace(profile_path, p["_old_profile"], expected=p["_profile"])
            except DestinationChanged:
                left = f"config.txt is unchanged. Another program changed {profile_path} meanwhile, so it was left as it is."
            except OSError:
                left = f"config.txt is unchanged, but {profile_path} already holds the new EQ."
        if isinstance(e, DestinationChanged) and left.startswith("Nothing"):
            _drop(config_backup, profile_backup)    # push() starts again and makes its own
            raise
        if left.startswith("Nothing") and _wants_admin(e):
            _drop(config_backup, profile_backup)
            if not allow_admin:
                return {**public(p), "ok": False, "needs_admin": True, "message": NEEDS_ADMIN, "config_backup": "",
                        "profile_backup": "", "record_saved": False}
            config_backup, profile_backup = _push_as_admin(p, profile_path, config_path)
        else:
            if not left.startswith("Nothing") and config_backup:
                left += f" The earlier config.txt is also saved as {config_backup}."
            raise EngineProblem(f"{_write_failed(e)} {left}", "apo_write_failed",
                                config_backup=config_backup) from None

    warnings = list(p["warnings"])
    saved = apo_outputs.save_assignments(p["_assignments"])
    if not saved:
        warnings.append(RECORD_UNSAVED)
    return {**public(p), "ok": True, "needs_admin": False, "warnings": warnings,
            "message": message(p, "Active", warnings), "config_backup": config_backup,
            "profile_backup": profile_backup, "record_saved": saved}


def _wants_admin(e: Exception) -> bool:
    return isinstance(e, PermissionError) and not only_held(e) and elevate.available()


def _push_as_admin(p: dict, profile_path: Path, config_path: Path) -> tuple[str, str]:
    """The same files as a direct push, in one elevated copy; (copy of config.txt, copy of the profile)."""
    config_copy = backup_path(config_path) if p["config_changes"] and p["_found"] is not None else None
    profile_copy = backup_path(profile_path) if p["replaces"] == "foreign" else None
    files, expected = {}, {profile_path: p["_old_profile"]}
    for copy, data in ((config_copy, p["_raw"]), (profile_copy, p["_old_profile"])):
        if copy:
            files[copy], expected[copy] = data, None
    files[profile_path] = p["_profile"]
    expected[config_path] = p["_found"]
    if p["config_changes"]:
        files[config_path] = p["_new_raw"]
    _as_admin(files, expected, config_copy, profile_copy)
    return str(config_copy or ""), str(profile_copy or "")


_admin_writes = 0
_admin_lock = threading.Lock()


def admin_pending() -> bool:
    """Is an elevated write under way (Windows asking, or copying)? An app that is closing waits for it."""
    return _admin_writes > 0


def _as_admin(files: dict, expected: dict, config_copy: Path | None, profile_copy: Path | None) -> None:
    """One elevated copy (one Windows question); every way it can go wrong has its own words. Not tried again: the
    user would be asked a second time about something they haven't seen. The two dated copies (part of `files`) stay
    after a failure, so it says where they are."""
    global _admin_writes
    keep = tuple(c for c in (config_copy, profile_copy) if c)

    def failed(message: str, code: str) -> EngineProblem:
        config, profile = (str(c) if c and os.path.exists(c) else "" for c in (config_copy, profile_copy))
        copies = [c for c in (config, profile) if c]
        if copies:
            message += (f" The earlier file{'s are' if len(copies) > 1 else ' is'} saved as "
                        f"{' and '.join(copies)}.")
        return EngineProblem(message, code, config_backup=config, profile_backup=profile)
    with _admin_lock:
        _admin_writes += 1
    try:
        elevate.write_files_as_admin(files, ADMIN_WAIT_S, expected=expected, keep=keep)
    except elevate.ElevationCancelled:
        raise EngineProblem("Windows didn't give administrator permission, so nothing was changed.",
                            "apo_admin_declined", config_backup="") from None
    except DestinationChanged:
        raise failed("A file in Equalizer APO's folder changed while Windows asked for permission, so nothing was "
                     "written. Try again.", "apo_changed_meanwhile") from None
    except elevate.ElevationTimedOut:
        raise failed("The administrator write didn't finish in time, so it isn't known whether Equalizer APO was "
                     "updated. Check what is playing.", "apo_admin_timeout") from None
    except (elevate.ElevationFailed, OSError) as e:
        raise failed(f"The administrator write failed. {e}", "apo_admin_failed") from None
    finally:
        with _admin_lock:
            _admin_writes -= 1


def remove(cfg_dir: Path, guid: str | None, expected_file: str | None, writer=None,
           allow_admin: bool = False) -> dict:
    """Take the profile of one output (guid ""/None: the default) out of SquigMatch's block in config.txt, keeping a
    dated copy. Refused when that assignment is no longer `expected_file` (what the user was shown; None: whatever
    it is now). The profile file itself stays. `writer(files, expected, keep) -> bool` does the writing for an app
    with its own way of writing (it says why when it returns False and may raise DestinationChanged); files is
    {path: bytes} in order, the dated copy first. Without a writer a refused write is answered as push() does.
    Returns {"ok", "message", "backup", "needs_admin", "record_saved"}."""
    with apo_lock():
        for _ in range(PUSH_TRIES):
            try:
                return _remove_locked(cfg_dir, guid or None, expected_file, writer, allow_admin)
            except DestinationChanged:
                pass
        raise EngineProblem("Nothing was removed: a file in Equalizer APO's folder kept changing while SquigMatch "
                            "was writing it. Try again.", "apo_write_failed", config_backup="")


def _remove_locked(cfg_dir, guid, expected_file, writer, allow_admin) -> dict:
    config_path = cfg_dir / export.APO_MAIN_CONFIG
    try:
        found = _holds(config_path)
    except OSError as e:
        raise EngineProblem(f"Could not read Equalizer APO's folder ({e.strerror or e}). Nothing was changed.",
                            "apo_write_failed", config_backup="") from None
    raw = found or b""
    try:
        current, others = current_assignments(raw, apo_outputs.load_assignments())
    except ValueError as e:
        raise EngineProblem(
            f"SquigMatch can't read its own block in {config_path}: {e}. Nothing was changed. Fix or remove the "
            "block by hand.", "apo_block_unreadable", config_path=str(config_path)) from None
    if guid:
        guid = next((g for g in current["outputs"] if g.casefold() == guid.casefold()), None)
        now = current["outputs"][guid]["file"] if guid else None
    else:
        now = current["default"]
    if not now or (expected_file is not None and now.casefold() != expected_file.casefold()):
        raise EngineProblem(CHANGED_SINCE_SHOWN, "apo_changed")
    updated = apo_outputs.remove_assignment(current, guid)
    listed = [o.guid for o in apo_outputs.list_outputs()]
    listed += [g for g in others if g.casefold() not in {x.casefold() for x in listed}]
    try:
        new_raw = export.apo_updated_config_assignments(
            raw, updated["default"], apo_outputs.per_output_files(updated), listed)
    except UnicodeEncodeError:
        raise EngineProblem("config.txt's encoding can't hold the remaining profile names; nothing changed.",
                            "apo_encoding") from None

    backup = ""
    if new_raw != raw:
        if writer is not None:
            copy = backup_path(config_path) if found is not None else None
            files = {copy: raw} if copy else {}
            files[config_path] = new_raw
            expected = {**({copy: None} if copy else {}), config_path: found}
            if not writer(files, expected, (copy,) if copy else ()):
                return _not_removed("")
            backup = str(copy or "")
        else:
            backup = _write_config(config_path, raw, found, new_raw, allow_admin)
            if backup is None:
                return _not_removed(NEEDS_ADMIN, needs_admin=True)
    saved = apo_outputs.save_assignments(updated)
    return {"ok": True, "needs_admin": False, "message": REMOVED if saved else f"{REMOVED} {RECORD_UNSAVED}",
            "backup": backup, "record_saved": saved}


def _not_removed(why: str, needs_admin: bool = False) -> dict:
    return {"ok": False, "needs_admin": needs_admin, "message": why, "backup": "", "record_saved": False}


def _write_config(config_path: Path, raw: bytes, found: bytes | None, new_raw: bytes,
                  allow_admin: bool) -> str | None:
    """Swap in the new config.txt after copying the old one aside; the copy's path. A failure leaves neither. None
    when it takes administrator rights the user hasn't agreed to yet."""
    backup = None
    try:
        if found is not None:
            backup = _copy_aside(config_path, raw)
        _replace(config_path, new_raw, expected=found)
    except (OSError, DestinationChanged) as e:
        _drop(backup)
        if isinstance(e, DestinationChanged):
            raise
        if _wants_admin(e):
            if not allow_admin:
                return None
            copy = backup_path(config_path) if found is not None else None
            _as_admin({**({copy: raw} if copy else {}), config_path: new_raw},
                      {**({copy: None} if copy else {}), config_path: found}, copy, None)
            return str(copy or "")
        raise EngineProblem(_write_failed(e) + " Nothing was changed.", "apo_write_failed",
                            config_backup="") from None
    return str(backup or "")


def _write_failed(e: OSError) -> str:
    if isinstance(e, PermissionError) and only_held(e):
        why = f"{Path(e.filename).name} may be open in another program"
    else:
        why = ("there is no permission to write there" if isinstance(e, PermissionError)
               else e.strerror or str(e))
    return f"Could not write to Equalizer APO's folder ({why})."


def _drop(*copies) -> None:
    """Delete dated copies made for a write that changed nothing."""
    for copy in filter(None, copies):
        try:
            os.unlink(copy)
        except OSError:
            pass


def _open_for_writing_error(path) -> int:
    """0 if `path` can be opened for writing, else why not: on Windows 32 is another program's hold on it and 5 is
    no permission."""
    if sys.platform != "win32":
        try:
            with open(path, "r+b"):
                return 0
        except OSError:
            return -1
    import ctypes
    from ctypes import wintypes     # open() doesn't say which of the two it was
    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel32.CreateFileW.restype = wintypes.HANDLE
    handle = kernel32.CreateFileW(str(path), 0x40000000, 7, None, 3, 0, None)   # write, sharing all, existing
    if handle == wintypes.HANDLE(-1).value:
        return ctypes.get_last_error()
    kernel32.CloseHandle(wintypes.HANDLE(handle))
    return 0


def only_held(e: PermissionError) -> bool:
    """Is another program's hold on the file all that stopped the write? Admin rights wouldn't help then."""
    if e.filename is None:
        return False
    error = _open_for_writing_error(e.filename)
    return error == 32 or (error == 0 and isinstance(e, FileHeld))
