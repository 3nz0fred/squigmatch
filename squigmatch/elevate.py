"""Write files into a protected folder (Equalizer APO's config folder in Program Files) with admin rights.

SquigMatch itself keeps running as the normal user. When Windows refuses a write, the files are staged in a
temporary folder and one elevated PowerShell copies them into place, so Windows shows its usual "Do you want
to allow this app to make changes?" prompt once per push. The bytes are copied as they are: nothing is
re-encoded on the way.
"""
from __future__ import annotations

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


def _ps_quote(path) -> str:
    return "'" + str(path).replace("'", "''") + "'"


def build_script(pairs, log_path) -> str:
    """The PowerShell that copies each staged file to its destination; any failure is logged and exits 1."""
    lines = ["$ErrorActionPreference = 'Stop'", "try {"]
    for staged, dest in pairs:
        lines.append(f"    Copy-Item -LiteralPath {_ps_quote(staged)} -Destination {_ps_quote(dest)} -Force")
    lines += ["    exit 0", "} catch {",
              f"    $_.Exception.Message | Out-File -LiteralPath {_ps_quote(log_path)} -Encoding utf8",
              "    exit 1", "}"]
    return "\r\n".join(lines) + "\r\n"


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
        pairs = []
        for i, (dest, data) in enumerate(files.items()):
            staged = stage / f"{i}.bin"
            staged.write_bytes(data)
            pairs.append((staged, Path(dest)))
        log = stage / "error.txt"
        script = stage / "copy.ps1"
        script.write_text(build_script(pairs, log), encoding="utf-8-sig")  # BOM: PowerShell 5 reads it as UTF-8
        powershell = os.path.join(os.environ.get("SystemRoot", r"C:\Windows"),
                                  r"System32\WindowsPowerShell\v1.0\powershell.exe")
        code = runner(powershell, f'-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "{script}"', timeout_s)
        if code != 0:
            detail = log.read_text(encoding="utf-8-sig", errors="replace").strip() if log.exists() else ""
            raise ElevationFailed(detail or f"The admin copy failed (exit code {code}).")
    finally:
        shutil.rmtree(stage, ignore_errors=True)
