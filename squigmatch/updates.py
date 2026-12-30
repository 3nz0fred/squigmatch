"""Checking for and installing new SquigMatch releases (pure Python, no Qt).

Releases come from the GitHub API. A release is `vX.Y.Z` (stable) or `vX.Y.Z-beta.N` (a GitHub pre-release).
The Stable channel only looks at releases that are not marked pre-release; Beta looks at all of them.
"""
from __future__ import annotations

import base64
import hashlib
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

import requests

from . import __version__

REPO = "3nz0fred/squigmatch"
RELEASES_URL = f"https://api.github.com/repos/{REPO}/releases"
RELEASE_PAGE = f"https://github.com/{REPO}"
CHANNELS = ("stable", "beta")
SCRIPT_NAME = "SquigMatch.py"
_HEADERS = {"User-Agent": "SquigMatch-updater", "Accept": "application/vnd.github+json"}
_VERSION = re.compile(r"^v?(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$")


class DownloadCancelled(Exception):
    """The caller asked for the download to stop."""


def parse_version(text: str) -> tuple:
    """'v8.2.0-beta.3' -> a tuple that sorts like the versions do: 8.1.0 < 8.2.0-beta.1 < 8.2.0-beta.2 < 8.2.0.

    A release (no pre-release tag) sorts after every pre-release of the same numbers. Within a pre-release,
    numeric parts compare as numbers and sort before text parts, as in semantic versioning.
    """
    m = _VERSION.match(str(text).strip())
    if m is None:
        raise ValueError(f"not a version: {text!r}")
    major, minor, patch = (int(x) for x in m.groups()[:3])
    pre = m.group(4)
    if pre is None:
        tail = (1, ())
    else:
        tail = (0, tuple((0, int(p), "") if p.isdigit() else (1, 0, p) for p in pre.split(".")))
    return (major, minor, patch) + tail


def asset_url(release: dict, name: str) -> str | None:
    """The download link of the asset called `name` (exact match first, then ignoring case), or None."""
    assets = [a for a in (release.get("assets") or []) if isinstance(a, dict)]
    for a in assets:
        if a.get("name") == name:
            return a.get("browser_download_url")
    for a in assets:
        if str(a.get("name", "")).lower() == name.lower():
            return a.get("browser_download_url")
    return None


def pick_update(releases, current: str, channel: str = "stable", asset_name: str | None = None):
    """The newest release on `channel` if it is newer than `current`, else None.

    Returns (version, release, url): version without the leading "v", the GitHub release dict, and the
    download link of `asset_name` in that release (None if there is no such asset or no name was given).
    Drafts and tags that are not versions are ignored.
    """
    if channel not in CHANNELS:
        raise ValueError(f"unknown channel {channel!r}")
    best = None
    for rel in releases or []:
        if not isinstance(rel, dict) or rel.get("draft"):
            continue
        if channel == "stable" and rel.get("prerelease"):
            continue
        try:
            key = parse_version(rel.get("tag_name", ""))
        except ValueError:
            continue
        if best is None or key > best[0]:
            best = (key, rel)
    if best is None:
        return None
    key, rel = best
    if key <= parse_version(current):
        return None
    version = str(rel["tag_name"]).strip().lstrip("vV")
    url = asset_url(rel, asset_name) if asset_name else None
    return version, rel, url


def fetch_releases(timeout: float = 15.0) -> list:
    """All releases of the SquigMatch repository, newest first, as GitHub returns them."""
    resp = requests.get(RELEASES_URL, params={"per_page": 100}, headers=_HEADERS, timeout=timeout)
    resp.raise_for_status()
    data = resp.json()
    if not isinstance(data, list):
        raise ValueError("unexpected reply from GitHub")
    return data


def check_for_update(channel: str = "stable", asset_name: str | None = None, current: str = __version__):
    """Fetch the releases and pick the update (see pick_update). Network errors propagate to the caller."""
    return pick_update(fetch_releases(), current, channel, asset_name)


def running_asset_name() -> str | None:
    """The release asset this copy of SquigMatch is: the exe when frozen, SquigMatch.py when run as the
    single-file script, otherwise None (a package install: the update is opened in the browser)."""
    if getattr(sys, "frozen", False):
        return os.path.basename(sys.executable)
    main_file = getattr(sys.modules.get("__main__"), "__file__", "") or ""
    if os.path.basename(main_file) == SCRIPT_NAME:
        return SCRIPT_NAME
    return None


def download(url: str, dest, progress=None, should_stop=None, timeout: float = 60.0) -> Path:
    """Stream `url` into `dest` via `dest.part`, renaming it only when complete.

    progress(done_bytes, total_bytes_or_None) is called per chunk; should_stop() is polled per chunk and
    raises DownloadCancelled when it returns True. A failed or cancelled download leaves no partial file.
    """
    dest = Path(dest)
    part = dest.with_name(dest.name + ".part")
    resp = requests.get(url, stream=True, headers={"User-Agent": _HEADERS["User-Agent"]}, timeout=timeout)
    try:
        resp.raise_for_status()
        length = resp.headers.get("Content-Length")
        total = int(length) if length and not resp.headers.get("Content-Encoding") else None
        done = 0
        with open(part, "wb") as fh:
            for chunk in resp.iter_content(chunk_size=64 * 1024):
                if should_stop is not None and should_stop():
                    raise DownloadCancelled()
                if not chunk:
                    continue
                fh.write(chunk)
                done += len(chunk)
                if progress is not None:
                    progress(done, total)
        if total is not None and done != total:
            raise OSError(f"download incomplete ({done} of {total} bytes)")
        os.replace(part, dest)
    except BaseException:
        resp.close()
        try:
            part.unlink()
        except OSError:
            pass
        raise
    resp.close()
    return dest


SUMS_NAME = "SHA256SUMS"
SIG_NAME = "SHA256SUMS.sig"
# The Ed25519 public key whose private half (a GitHub secret) signs SHA256SUMS in the release workflow.
UPDATE_PUBLIC_KEY = "54b5oRHw9TAFjvW0bTG5xdeHH0rFb7Yze8DP/DsyIsc="


class UpdateVerificationError(Exception):
    """The download could not be shown to come from a SquigMatch release: it is deleted, never installed."""


def parse_sums(text: str) -> dict:
    """{file name: sha256 hex} from a sha256sum-style SHA256SUMS ("<hex>  <name>" or "<hex> *<name>")."""
    out = {}
    for line in text.splitlines():
        parts = line.strip().split(None, 1)
        if len(parts) != 2 or len(parts[0]) != 64:
            continue
        out[parts[1].lstrip("*").strip()] = parts[0].lower()
    return out


def verified_sums(sums: bytes, signature_b64: str, public_b64: str | None = None) -> dict:
    """The hashes in SHA256SUMS, only if its signature checks out; UpdateVerificationError otherwise."""
    from . import ed25519
    try:
        sig = base64.b64decode(signature_b64.strip(), validate=True)
        pub = base64.b64decode(public_b64 or UPDATE_PUBLIC_KEY, validate=True)
    except (ValueError, TypeError):
        raise UpdateVerificationError("The release signature is not readable.") from None
    if not ed25519.verify(pub, sums, sig):
        raise UpdateVerificationError("The release's file list is not signed by SquigMatch.")
    return parse_sums(sums.decode("utf-8", "replace"))


def expected_sha256(sums: bytes, signature_b64: str, asset_name: str, public_b64: str | None = None) -> str:
    """The sha256 the signed SHA256SUMS gives for `asset_name`; UpdateVerificationError if the list's signature
    is bad or the file is not in it. Shared by download_verified and the Android updater (via the engine bridge)."""
    expected = verified_sums(sums, signature_b64, public_b64).get(asset_name)
    if not expected:
        raise UpdateVerificationError(f"{asset_name} is not in the release's signed file list.")
    return expected


def _fetch_bytes(url: str, timeout: float = 30.0) -> bytes:
    resp = requests.get(url, headers={"User-Agent": _HEADERS["User-Agent"]}, timeout=timeout)
    resp.raise_for_status()
    return resp.content


def sha256_of(path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def download_verified(release: dict, asset_name: str, dest, progress=None, should_stop=None) -> Path:
    """Download `asset_name` from `release` into `dest`, but only keep it if the release's signed SHA256SUMS
    lists it with the same hash. Releases made before signing began (no SHA256SUMS) are refused too."""
    return download_checked(release, asset_name, dest, progress, should_stop)[0]


def download_checked(release: dict, asset_name: str, dest, progress=None, should_stop=None) -> tuple[Path, str]:
    """download_verified, which also gives the signed hash, to check the file again before it is used."""
    sums_url, sig_url, url = (asset_url(release, n) for n in (SUMS_NAME, SIG_NAME, asset_name))
    if not url:
        raise UpdateVerificationError(f"The release has no {asset_name}.")
    if not sums_url or not sig_url:
        raise UpdateVerificationError("This release is not signed, so it cannot be installed automatically. "
                                      "Download it from the release page instead.")
    expected = expected_sha256(_fetch_bytes(sums_url), _fetch_bytes(sig_url).decode("ascii", "replace"), asset_name)
    path = download(url, dest, progress=progress, should_stop=should_stop)
    if sha256_of(path) != expected:
        try:
            Path(path).unlink()
        except OSError:
            pass
        raise UpdateVerificationError(f"The downloaded {asset_name} does not match the signed release; "
                                      "it was deleted.")
    return path, expected


def _relaunch_for(frozen: bool, executable: str, argv: list, main_spec_name: str) -> tuple[str, list]:
    args = list(argv[1:])
    if frozen:
        return executable, args
    if main_spec_name == "squigmatch.__main__":
        return executable, ["-m", "squigmatch", *args]
    return executable, [os.path.abspath(argv[0]), *args]


RESET_ENV = "PYINSTALLER_RESET_ENVIRONMENT"


def independent_env(base=None) -> dict:
    """The environment for a new, independent copy of SquigMatch. Without RESET_ENV, a process started from
    the one-file exe counts as a helper of this copy and reuses its unpacked files, which are deleted as this
    copy exits: the new copy then dies on its next import (seen as 'No module named PyQt6.QtOpenGL')."""
    env = dict(os.environ if base is None else base)
    env[RESET_ENV] = "1"
    return env


def relaunch_command() -> tuple[str, list]:
    """The program and arguments that start this same SquigMatch again (exe, script or `python -m squigmatch`)."""
    main = sys.modules.get("__main__")
    spec_name = getattr(getattr(main, "__spec__", None), "name", "") or ""
    return _relaunch_for(bool(getattr(sys, "frozen", False)), sys.executable, sys.argv, spec_name)


def _cmd_quote(text: str) -> str:
    """Quote a path for the batch file. Paths cannot hold `"`; `%` can (a user folder named a%b%c) and cmd expands
    %NAME% even inside quotes, so it is doubled."""
    return '"' + str(text).replace('"', "").replace("%", "%%") + '"'


def replacement_script(target, new, pid: int, relaunch: list) -> str:
    """A Windows batch file that waits for `pid` to exit, moves `new` over `target`, starts the program
    again with the arguments in `relaunch`, and deletes itself. Lines end in CRLF, as cmd expects."""
    lines = [
        "@echo off",
        "chcp 65001 >NUL",
        "setlocal",
        f"set \"PID={int(pid)}\"",
        "set /a TRIES=0",
        ":wait",
        # Full paths: a Unix `find` (Git, MSYS) earlier on the PATH would break the wait.
        '"%SystemRoot%\\System32\\tasklist.exe" /FI "PID eq %PID%" 2>NUL'
        ' | "%SystemRoot%\\System32\\find.exe" "%PID%" >NUL',
        "if not errorlevel 1 (",
        "    ping -n 2 127.0.0.1 >NUL",
        "    goto wait",
        ")",
        ":move",
        "set /a TRIES+=1",
        f"move /Y {_cmd_quote(new)} {_cmd_quote(target)} >NUL 2>&1",
        "if errorlevel 1 (",
        "    if %TRIES% GEQ 60 goto giveup",
        "    ping -n 2 127.0.0.1 >NUL",
        "    goto move",
        ")",
        "start \"\" " + " ".join(_cmd_quote(x) for x in relaunch),
        "goto done",
        ":giveup",
        f"echo Could not replace {_cmd_quote(target)}. The new version is at {_cmd_quote(new)}.",
        "pause",
        ":done",
        "(goto) 2>NUL & del \"%~f0\"",  # delete this file without cmd complaining it has gone
    ]
    return "\r\n".join(lines) + "\r\n"


# A hidden console of its own, NOT DETACHED_PROCESS: a batch file with no console at all gives every command in it
# (tasklist, find, ping) a new visible window, and its `tasklist | find` wait never ends (9.0.1 -> 9.0.2: a stack of
# cmd windows stuck on system32\find.exe and the update never applied). The script still outlives SquigMatch.
REPLACEMENT_FLAGS = (getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000)
                     | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0x00000200))


def start_replacement(target, new, relaunch: list, pid: int | None = None) -> Path:
    """Write the replacement batch file to the temp folder and start it detached (Windows only)."""
    fd, name = tempfile.mkstemp(prefix="squigmatch-update-", suffix=".cmd")
    path = Path(name)
    with os.fdopen(fd, "w", encoding="utf-8", newline="") as fh:
        fh.write(replacement_script(target, new, os.getpid() if pid is None else pid, relaunch))
    subprocess.Popen(["cmd.exe", "/c", str(path)], creationflags=REPLACEMENT_FLAGS, close_fds=True,
                     env=independent_env())
    return path
