"""Write files into a protected folder (Equalizer APO's config folder in Program Files) with admin rights.

SquigMatch itself keeps running as the normal user. When Windows refuses a write, the files are staged in a
temporary folder and one elevated PowerShell copies them into place, so Windows shows its usual "Do you want
to allow this app to make changes?" prompt once per push. The bytes are copied as they are: nothing is
re-encoded on the way.

The staging folder can be written by any program running as the user, so the elevated side trusts nothing in it:
the commands travel on its command line (-EncodedCommand, which nothing else can change once it is started), with
the SHA-256 of every staged file. All files are read into memory and checked first; if any of them changed, nothing
is copied. Nothing is written back into the staging folder (an error log there could be swapped for a link).
"""
from __future__ import annotations

import base64
import hashlib
import os
import shutil
import sys
import tempfile
from pathlib import Path

ERROR_CANCELLED = 1223  # the user pressed "No" on the UAC prompt


class ElevationCancelled(Exception):
    """The user declined the Windows admin prompt."""


class ElevationFailed(Exception):
    """The elevated copy ran but didn't finish."""


def available() -> bool:
    return sys.platform == "win32"


def _ps_path(path) -> str:
    """A path as PowerShell reads it, sent as base64. A file name may hold any of PowerShell's quote characters (the
    curly ones quote too), so a path is never written as quoted text: it would run as commands with admin rights."""
    b64 = base64.b64encode(str(path).encode("utf-8")).decode("ascii")
    return f"([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('{b64}')))"


EXIT_CHANGED = 2       # a staged file changed after it was written: nothing copied
EXIT_COPY_FAILED = 3   # a destination could not be written


def build_script(items) -> str:
    """PowerShell for [(staged, dest, sha256 hex)]: read and check every staged file, then write them all."""
    lines = ["$ErrorActionPreference = 'Stop'", "$sha = [Security.Cryptography.SHA256]::Create()", "$data = @()"]
    for staged, _dest, digest in items:
        lines += [f"$b = [IO.File]::ReadAllBytes({_ps_path(staged)})",
                  "$h = ([BitConverter]::ToString($sha.ComputeHash($b))).Replace('-', '').ToLower()",
                  f"if ($h -ne '{digest}') {{ exit {EXIT_CHANGED} }}",
                  "$data += ,$b"]
    lines.append("try {")
    for n, (_staged, dest, _digest) in enumerate(items):
        lines.append(f"    [IO.File]::WriteAllBytes({_ps_path(dest)}, $data[{n}])")
    lines += ["} catch {", f"    exit {EXIT_COPY_FAILED}", "}", "exit 0"]
    return "\r\n".join(lines) + "\r\n"


def encoded_command(script: str) -> str:
    """The -EncodedCommand form of a script: base64 of its UTF-16-LE text."""
    return base64.b64encode(script.encode("utf-16-le")).decode("ascii")


def _run_elevated(exe: str, params: str, timeout_s: float) -> int:
    """ShellExecuteEx with the 'runas' verb; returns the process's exit code."""
    import ctypes
    from ctypes import wintypes

    class SHELLEXECUTEINFOW(ctypes.Structure):
        _fields_ = [("cbSize", wintypes.DWORD), ("fMask", ctypes.c_ulong), ("hwnd", wintypes.HWND),
                    ("lpVerb", wintypes.LPCWSTR), ("lpFile", wintypes.LPCWSTR), ("lpParameters", wintypes.LPCWSTR),
                    ("lpDirectory", wintypes.LPCWSTR), ("nShow", ctypes.c_int), ("hInstApp", wintypes.HINSTANCE),
                    ("lpIDList", ctypes.c_void_p), ("lpClass", wintypes.LPCWSTR), ("hkeyClass", wintypes.HKEY),
                    ("dwHotKey", wintypes.DWORD), ("hIconOrMonitor", wintypes.HANDLE), ("hProcess", wintypes.HANDLE)]

    SEE_MASK_NOCLOSEPROCESS, SW_HIDE = 0x00000040, 0
    info = SHELLEXECUTEINFOW()
    info.cbSize = ctypes.sizeof(info)
    info.fMask = SEE_MASK_NOCLOSEPROCESS
    info.lpVerb, info.lpFile, info.lpParameters, info.nShow = "runas", exe, params, SW_HIDE
    shell32, kernel32 = ctypes.windll.shell32, ctypes.windll.kernel32
    if not shell32.ShellExecuteExW(ctypes.byref(info)):
        err = ctypes.GetLastError()
        if err == ERROR_CANCELLED:
            raise ElevationCancelled()
        raise ElevationFailed(f"Windows could not start the admin copy (error {err}).")
    try:
        if kernel32.WaitForSingleObject(info.hProcess, int(timeout_s * 1000)) != 0:
            raise ElevationFailed("The admin copy did not finish in time.")
        code = wintypes.DWORD()
        kernel32.GetExitCodeProcess(info.hProcess, ctypes.byref(code))
        return int(code.value)
    finally:
        kernel32.CloseHandle(info.hProcess)


def write_files_as_admin(files: dict, timeout_s: float = 120.0, runner=None) -> None:
    """Write {destination path: bytes} with admin rights (one UAC prompt). Raises ElevationCancelled or
    ElevationFailed. `runner(exe, params, timeout)` is only replaced in tests."""
    if not files:
        return
    if runner is None:
        if not available():
            raise ElevationFailed("Admin writes are only supported on Windows.")
        runner = _run_elevated
    stage = Path(tempfile.mkdtemp(prefix="squigmatch-admin-"))
    try:
        items = []
        for i, (dest, data) in enumerate(files.items()):
            staged = stage / f"{i}.bin"
            staged.write_bytes(data)
            items.append((staged, Path(dest), hashlib.sha256(data).hexdigest()))
        powershell = os.path.join(os.environ.get("SystemRoot", r"C:\Windows"),
                                  r"System32\WindowsPowerShell\v1.0\powershell.exe")
        params = f"-NoProfile -NonInteractive -WindowStyle Hidden -EncodedCommand {encoded_command(build_script(items))}"
        code = runner(powershell, params, timeout_s)
        if code == EXIT_CHANGED:
            raise ElevationFailed("A staged file was changed by another program before it could be copied, "
                                  "so nothing was written.")
        if code != 0:
            raise ElevationFailed(f"Windows could not write the files into place (exit code {code}): check that "
                                  "the folder exists and the files aren't open in another program.")
    finally:
        shutil.rmtree(stage, ignore_errors=True)
