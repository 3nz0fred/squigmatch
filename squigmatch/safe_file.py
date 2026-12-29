"""The handling of the small files the user cares about (preset library, saved lists, ui.json, compare sets):
change under a lock and re-read first, try a busy file again briefly, move aside only a file whose content is bad
(numbered copies) and never save over a file that couldn't be read. Errors are OSError with a message for people."""
from __future__ import annotations

import json
import os
import time
import uuid
from contextlib import contextmanager
from pathlib import Path

from . import file_lock

# for the files a window reads and writes on its own thread: the three waits together stay under a second
LOCK_WAIT_S = 0.5     # for another window to finish saving
READ_WAIT_S = 0.2     # for another program to let go of the file
REPLACE_WAIT_S = 0.2  # (Windows won't replace a file that is open)


def read_bytes(path, wait_s: float = READ_WAIT_S) -> bytes | None:
    """The file's bytes, None when there is no file. OSError when it is there but can't be read."""
    deadline = time.monotonic() + wait_s
    while True:
        try:
            return Path(path).read_bytes()
        except FileNotFoundError:
            return None
        except OSError:
            if time.monotonic() >= deadline:
                raise
            time.sleep(0.02)


def parse_json(raw: bytes):
    """ValueError for anything that isn't JSON text, very deep nesting included."""
    try:
        return json.loads(raw.decode("utf-8-sig"))
    except RecursionError:
        raise ValueError("nested too deeply") from None


@contextmanager
def locked(path, wait_s: float = LOCK_WAIT_S):
    """Hold "<path>.lock" across processes. file_lock.LockTimeout when another holder keeps it; on a drive without
    file locks nothing is held."""
    path = Path(path)
    try:
        fd = file_lock.acquire(path.with_name(path.name + ".lock"), wait_s)
    except file_lock.LockUnsupported:
        fd = None
    try:
        yield
    finally:
        if fd is not None:
            file_lock.release(fd)


def backup_path(path) -> Path:
    """The first copy name not taken yet."""
    path = Path(path)
    stem = f"{path.name}.{int(time.time())}"
    names = [f"{path.name}.bak", f"{stem}.bak", *(f"{stem}-{n}.bak" for n in range(2, 100))]
    bak = next((p for p in map(path.with_name, names) if not p.exists()), None)
    if bak is None:
        raise OSError("too many copies")
    return bak


def move_aside(path) -> Path:
    bak = backup_path(path)
    os.replace(path, bak)
    return bak


def keep_copy(path, data: bytes) -> Path:
    bak = backup_path(path)
    with open(bak, "xb") as fh:
        fh.write(data)
    return bak


def write(path, data: bytes, wait_s: float = REPLACE_WAIT_S) -> None:
    """Replace the file in one step."""
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    # not mkstemp: in a folder that refuses new files, Windows has it try other names practically for ever
    tmp = str(path.with_name(f".{path.stem}-{uuid.uuid4().hex}.tmp"))
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_BINARY", 0), 0o600)
    try:
        with os.fdopen(fd, "wb") as fh:
            fh.write(data)
        deadline = time.monotonic() + wait_s
        while True:
            try:
                os.replace(tmp, path)
                return
            except PermissionError:
                if time.monotonic() >= deadline:
                    raise
                time.sleep(0.02)
    except BaseException:
        try:
            os.remove(tmp)
        except OSError:
            pass
        raise


@contextmanager
def editing(path, what: str, parse, wait_s: float | None = None):
    """Change one file: locked, and freshly read. Gives (parse(bytes), bytes), or (None, None) when there is no file
    or it was damaged (`parse` raised ValueError) and has been moved aside. `what` names it in messages.
    `wait_s` replaces the waits for the lock and for a busy file."""
    path = Path(path)
    lock = locked(path, LOCK_WAIT_S if wait_s is None else wait_s)
    try:
        lock.__enter__()
    except file_lock.LockTimeout:
        raise OSError(f"Another SquigMatch window is busy with {what}. Try again.") from None
    except OSError as e:
        raise OSError(f"Could not save {what} ({e.strerror or e}).") from None
    try:
        try:
            raw = read_bytes(path, READ_WAIT_S if wait_s is None else wait_s)
        except OSError as e:
            raise OSError(f"Could not read {what} ({e.strerror or e}); not saving over it.") from None
        data = None
        if raw is not None:
            try:
                data = parse(raw)
            except ValueError:
                try:
                    move_aside(path)
                except OSError as e:
                    raise OSError(f"The file with {what} is damaged and could not be moved aside "
                                  f"({e.strerror or e}).") from None
                raw = None
        yield data, raw
    finally:
        lock.__exit__(None, None, None)


def save(path, what: str, data: bytes, wait_s: float = REPLACE_WAIT_S) -> None:
    """write(), with a message for people."""
    try:
        write(path, data, wait_s)
    except OSError as e:
        raise OSError(f"Could not save {what} ({e.strerror or e}).") from None


def remove(path, what: str, wait_s: float = REPLACE_WAIT_S) -> None:
    """Delete the file, if there is one, under its lock; a busy one is tried again briefly. The message of the
    OSError is for people and holds no folder names."""
    path = Path(path)
    try:
        with locked(path):
            deadline = time.monotonic() + wait_s
            while True:
                try:
                    path.unlink(missing_ok=True)
                    return
                except PermissionError:
                    if time.monotonic() >= deadline:
                        raise
                    time.sleep(0.02)
    except file_lock.LockTimeout:
        raise OSError(f"Another SquigMatch window is busy with {what}. Try again.") from None
    except OSError as e:
        raise OSError(f"Could not remove {what} ({e.strerror or type(e).__name__}).") from None
