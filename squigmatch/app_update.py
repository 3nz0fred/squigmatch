"""The new Windows app's own update: download the release's installer, check it, and start it as the app closes.

A file is only started when all of this holds:
- the release's file list (SHA256SUMS) is signed with SquigMatch's release key and names the file with this hash
  (updates.download_verified). The hash is taken again right before the start, with the file held against changes;
- the installer says it is the version that was offered. The signed list has no version in it, so without this an old
  signed installer could be passed off as a new one;
- no write to a device or to Equalizer APO is running.
The installer (packaging/installer-preview.iss) waits until the app has closed, and opens it again.
"""
from __future__ import annotations

import contextlib
import ctypes
import os
import shutil
import subprocess
import sys
import threading
from pathlib import Path

import requests

from . import __version__, updates

FOLDER = "updates"
WAIT_FOR_CLOSE_S = 600       # how long the installer waits for the app to close
WAIT_FOR_WRITES_S = 35.0     # a read that is putting the playing slot back, or a write that is about to end
# what the app and the engine put into their own environment; the installer passes its environment on to the new app
_OWN_ENV = ("PYTHONIOENCODING", "PYTHONUTF8", "PYTHONUNBUFFERED")
_start_env: dict | None = None      # the environment the engine was started with (see remember_env)


class UpdateError(Exception):
    """The update can't go on. The message is for people."""


def remember_env() -> None:
    """Call before the engine sets SQUIGMATCH_HOME for itself: the updated app must choose its folder as before."""
    global _start_env
    _start_env = dict(os.environ)


def _installer_env() -> dict:
    env = dict(os.environ if _start_env is None else _start_env)
    return {k: v for k, v in env.items() if k.upper() not in _OWN_ENV and not k.upper().startswith(("_JPACKAGE", "_PYI", "_MEI"))}


def product_version(path) -> str:
    """The version text in a Windows program's file properties, "" when it has none."""
    dll = ctypes.WinDLL("version")
    name = str(path)
    size = dll.GetFileVersionInfoSizeW(name, None)
    data = ctypes.create_string_buffer(size or 1)
    if not size or not dll.GetFileVersionInfoW(name, 0, size, data):
        return ""
    value, length = ctypes.c_void_p(), ctypes.c_uint()

    def query(block):
        return dll.VerQueryValueW(data, block, ctypes.byref(value), ctypes.byref(length)) and length.value and value.value
    if not query("\\VarFileInfo\\Translation"):
        return ""
    lang, page = (ctypes.c_ushort * 2).from_address(value.value)
    if not query(f"\\StringFileInfo\\{lang:04x}{page:04x}\\ProductVersion"):
        return ""
    return ctypes.wstring_at(value.value, length.value).rstrip("\0").strip()


@contextlib.contextmanager
def _held(path):
    """Keep others from changing, replacing or deleting the file meanwhile; reading and starting it stay possible."""
    k32 = ctypes.WinDLL("kernel32", use_last_error=True)
    k32.CreateFileW.restype = ctypes.c_void_p
    k32.CreateFileW.argtypes = [ctypes.c_wchar_p, ctypes.c_uint32, ctypes.c_uint32, ctypes.c_void_p, ctypes.c_uint32,
                                ctypes.c_uint32, ctypes.c_void_p]
    k32.CloseHandle.argtypes = [ctypes.c_void_p]
    handle = k32.CreateFileW(str(path), 0x80000000, 1, None, 3, 0, None)     # GENERIC_READ, FILE_SHARE_READ, OPEN_EXISTING
    if handle in (None, ctypes.c_void_p(-1).value):
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        yield
    finally:
        k32.CloseHandle(handle)


def _start(command: list, cwd: Path) -> None:
    """Start the installer on its own. It must not run in the app's folder, which it is going to replace."""
    frozen = bool(getattr(sys, "frozen", False))
    k32 = ctypes.WinDLL("kernel32")
    if frozen:
        k32.SetDllDirectoryW(None)       # inherited: the installer would look for its libraries in the engine's folder
    try:
        proc = subprocess.Popen(command, cwd=cwd, env=_installer_env(), close_fds=True, stdin=subprocess.DEVNULL,
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    finally:
        if frozen:
            k32.SetDllDirectoryW(getattr(sys, "_MEIPASS", None))
    try:
        proc.wait(1.0)
    except subprocess.TimeoutExpired:
        return
    raise UpdateError("The installer didn't start. Nothing was changed.")


def _writing() -> bool:
    from . import apo_push
    from .hwpeq import service
    return not service.wait_for_writes(WAIT_FOR_WRITES_S) or apo_push.admin_pending()


class Updater:
    """One download at a time; what is ready is forgotten when the engine stops."""

    def __init__(self, home):
        self.folder = Path(home) / FOLDER
        self._busy = threading.Lock()
        self._stop = threading.Event()
        self._progress = (0, None)
        self._ready: tuple[Path, str, str] | None = None     # the installer, its signed hash, its version

    def clean(self) -> None:
        """Forget and delete what was downloaded. A file that is in use (the installer that just ran) goes next time."""
        self._ready = None
        shutil.rmtree(self.folder, ignore_errors=True)

    def progress(self) -> dict:
        done, total = self._progress
        return {"done": done, "total": total}

    def cancel(self) -> None:
        self._stop.set()

    def download(self, channel: str, asset: str, version: str, current: str = __version__) -> dict:
        """{"ready", "version"}; ready is false when it was cancelled. `version` is the one the user was shown."""
        # The same release also contains the Qt installer and portable executables.
        if asset != "SquigMatch-Desktop-Setup.exe":
            raise ValueError("This is not the Windows preview installer.")
        if not self._busy.acquire(blocking=False):
            raise UpdateError("The update is already being downloaded.")
        try:
            self._stop.clear()
            self._progress = (0, None)
            self.clean()
            try:
                return self._download(channel, asset, version, current)
            except updates.DownloadCancelled:
                self.clean()
                return {"ready": False, "version": version}
            except BaseException:
                self.clean()
                raise
        except requests.RequestException:
            raise UpdateError("The update could not be downloaded: the connection failed. Try again.") from None
        except OSError as e:
            raise UpdateError(f"The update could not be downloaded ({e.strerror or e}). Try again.") from None
        finally:
            self._busy.release()

    def _download(self, channel, asset, version, current) -> dict:
        found = updates.check_for_update(channel, asset, current)
        if found is None or found[0] != version:
            raise UpdateError(f"SquigMatch {version} is no longer the newest version. Check for updates again.")
        self.folder.mkdir(parents=True, exist_ok=True)

        def tell(done, total):
            self._progress = (done, total)
        if self._stop.is_set():
            raise updates.DownloadCancelled()
        path, sha = updates.download_checked(found[1], asset, self.folder / asset, progress=tell, should_stop=self._stop.is_set)
        if product_version(path) != version:
            raise updates.UpdateVerificationError(f"The downloaded installer is not SquigMatch {version}; it was deleted.")
        if self._stop.is_set():
            raise updates.DownloadCancelled()
        self._ready = (path, sha, version)
        return {"ready": True, "version": version}

    def install(self, app_folder) -> dict:
        """Start the installer that is ready, for the app in `app_folder`; the app must close right after. {"started": True}"""
        app = Path(app_folder)
        if self._ready is None:
            raise UpdateError("The update is not ready. Download it again.")
        if not all((app / f).is_file() for f in ("SquigMatch.exe", "unins000.exe", "app/SquigMatch.cfg")):
            raise UpdateError("This copy of SquigMatch was not installed, so it can't update itself.")
        if _writing():
            raise UpdateError("SquigMatch is still writing. Try again when it has finished.")
        path, sha, version = self._ready
        try:
            with _held(path):
                if updates.sha256_of(path) != sha:
                    raise UpdateError("")
                _start([str(path), "/SILENT", "/NORESTART", f"/DIR={app}", f"/WAITSECONDS={WAIT_FOR_CLOSE_S}", "/RELAUNCH=1",
                        f"/LOG={self.folder / 'setup.log'}"], self.folder)
        except UpdateError as e:
            if str(e):
                raise
            self.clean()
            raise UpdateError("The downloaded update was changed, so it was not started. Download it again.") from None
        except OSError as e:
            if not path.exists():
                self.clean()
            raise UpdateError(f"The installer could not be started ({e.strerror or e}). Nothing was changed.") from None
        return {"started": True, "version": version}
