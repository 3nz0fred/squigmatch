"""A lock shared between processes: an OS lock on a small file, which the system releases when the process that
holds it dies. msvcrt on Windows, fcntl elsewhere (Android)."""
from __future__ import annotations

import errno
import os
import time
from pathlib import Path

POLL_S = 0.05
# what a lock attempt fails with when somebody else holds it; anything else means locking doesn't work there
_HELD = {errno.EACCES, errno.EAGAIN, errno.EWOULDBLOCK, errno.EDEADLK, getattr(errno, "EDEADLOCK", errno.EDEADLK)}


class LockTimeout(Exception):
    """Another process kept the lock for longer than we were prepared to wait."""


class LockUnsupported(OSError):
    """The file system the lock file is on can't lock files."""


def _try_lock(fd: int) -> bool:
    try:
        if os.name == "nt":
            import msvcrt
            os.lseek(fd, 0, os.SEEK_SET)
            msvcrt.locking(fd, msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError as e:
        if e.errno in _HELD:
            return False
        raise LockUnsupported(e.errno, e.strerror or str(e)) from None
    return True


def acquire(path: Path, timeout_s: float) -> int:
    """Lock `path` (made if missing) and return the handle release() takes. LockTimeout when another holder keeps
    it for `timeout_s`; LockUnsupported when locking doesn't work there; OSError when the file can't be opened."""
    path.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(str(path), os.O_RDWR | os.O_CREAT, 0o666)
    deadline = time.monotonic() + timeout_s
    try:
        while not _try_lock(fd):
            if time.monotonic() >= deadline:
                raise LockTimeout(str(path))
            time.sleep(POLL_S)
    except BaseException:
        os.close(fd)
        raise
    return fd


def release(fd: int) -> None:
    try:
        if os.name == "nt":
            import msvcrt
            os.lseek(fd, 0, os.SEEK_SET)
            msvcrt.locking(fd, msvcrt.LK_UNLCK, 1)
    finally:
        os.close(fd)  # closing releases an fcntl lock
