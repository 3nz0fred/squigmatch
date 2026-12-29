"""Write files into a protected folder (Equalizer APO's config folder in Program Files) with admin rights.

SquigMatch itself keeps running as the normal user. When Windows refuses a write, the files are staged in a
temporary folder and one elevated PowerShell copies them into place, so Windows shows its usual "Do you want
to allow this app to make changes?" prompt once per push. The bytes are copied as they are: nothing is
re-encoded on the way.

The staging folder can be written by any program running as the user, so the elevated side trusts nothing in it:
the commands travel on its command line (-EncodedCommand, which nothing else can change once it is started), with
the SHA-256 of every staged file. All files are read into memory and checked first; if any of them changed, nothing
is copied. Nor is anything if a destination no longer holds what the caller read. Each file is swapped in from a
temporary file beside it, and if one can't be, those already written are put back. Nothing is written back into the staging folder (an error log there could be swapped for a link).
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


class ElevationTimedOut(ElevationFailed):
    """The elevated copy was still running when the wait ended: what it wrote isn't known."""


class DestinationChanged(ElevationFailed):
    """A file to be replaced changed while the admin prompt was up, so nothing was written."""


def available() -> bool:
    return sys.platform == "win32"


def _ps_text(text) -> str:
    """The base64 form a path takes in the script. A file name may hold any of PowerShell's quote characters (the
    curly ones quote too), so no path is ever written as quoted text: it would run as commands with admin rights."""
    return base64.b64encode(str(text).encode("utf-8")).decode("ascii")


EXIT_CHANGED = 2       # a staged file changed after it was written: nothing copied
EXIT_COPY_FAILED = 3   # a destination could not be written: the others are as they were
EXIT_DEST_CHANGED = 4  # a destination isn't what the caller read: nothing is left written
EXIT_NOT_RESTORED = 5  # a destination could not be written, nor another put back

# A new file under a name nobody can guess, then swapped in, so a destination is never left half written.
# $want is what the destination must still hold at every try (its hash, '' for no file, $null for anything).
_PUT = """function Sum($bytes) { ([BitConverter]::ToString($sha.ComputeHash($bytes))).Replace('-', '').ToLower() }
function Put($path, $bytes, $want) {
    $script:moved = $false
    $tmp = $path + '.' + [Guid]::NewGuid().ToString('N') + '.squigmatch-tmp'
    try {
        $f = [IO.File]::Open($tmp, 'CreateNew', 'Write')
        try { $f.Write($bytes, 0, $bytes.Length); $f.Flush($true) } finally { $f.Dispose() }
        for ($t = 0; ; $t++) {
            try {
                if ($null -ne $want) {
                    $now = if ([IO.File]::Exists($path)) { Sum ([IO.File]::ReadAllBytes($path)) } else { '' }
                    if ($now -ne $want) { $script:moved = $true; throw 'changed' }
                }
                if ([IO.File]::Exists($path)) { [IO.File]::Replace($tmp, $path, [NullString]::Value) }
                else { [IO.File]::Move($tmp, $path) }
                break
            } catch { if ($script:moved -or $t -ge 20) { throw }; Start-Sleep -Milliseconds 100 }
        }
    } finally { if ([IO.File]::Exists($tmp)) { [IO.File]::Delete($tmp) } }
}""".split("\n")


def build_script(items, expected=(), keep=()) -> str:
    """PowerShell for [(staged, dest, sha256 hex)]: read and check every staged file, check that each (dest,
    sha256 hex or None for "no such file") of `expected` still holds, then write them all. Destinations in `keep`
    (dated copies) stay when the rest are rolled back."""
    lines = ["$ErrorActionPreference = 'Stop'", "$sha = [Security.Cryptography.SHA256]::Create()", "$data = @()"]
    lines.append("function P($s) { [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($s)) }")
    names = {}      # path: the script's variable holding it

    def var(path) -> str:
        if path not in names:
            names[path] = f"$p{len(names)}"
            lines.append(f"{names[path]} = P '{_ps_text(path)}'")
        return names[path]

    for staged, _dest, digest in items:
        q = var(staged)
        lines += [f"$b = [IO.File]::ReadAllBytes({q})",
                  "$h = ([BitConverter]::ToString($sha.ComputeHash($b))).Replace('-', '').ToLower()",
                  f"if ($h -ne '{digest}') {{ exit {EXIT_CHANGED} }}",
                  "$data += ,$b"]
    changed = f"exit {EXIT_DEST_CHANGED}"
    for dest, digest in expected:
        q = var(dest)
        if digest is None:
            lines.append(f"if ([IO.File]::Exists({q}) -or [IO.Directory]::Exists({q})) {{ {changed} }}")
        else:
            lines += [f"if (-not [IO.File]::Exists({q})) {{ {changed} }}",
                      f"$h = ([BitConverter]::ToString($sha.ComputeHash([IO.File]::ReadAllBytes({q})))).Replace('-', '')",
                      f"if ($h.ToLower() -ne '{digest}') {{ {changed} }}"]
    dests = [var(d) for _s, d, _h in items]
    lines += _PUT
    held = dict(expected)
    want = ["$null" if d not in held else f"'{held[d] or ''}'" for _s, d, _h in items]
    lines += [f"$dest = @({', '.join(dests)})",
              f"$keep = @({', '.join('$true' if d in keep else '$false' for _s, d, _h in items)})",
              f"$want = @({', '.join(want)})",
              f"$new = @({', '.join(repr(h) for _s, _d, h in items)})",
              "$old = New-Object 'object[]' $dest.Count",
              "$n = 0",
              "try {",
              "    for ($i = 0; $i -lt $dest.Count; $i++) {",
              "        if ([IO.File]::Exists($dest[$i])) { $old[$i] = [IO.File]::ReadAllBytes($dest[$i]) }",
              "    }",
              "    for (; $n -lt $dest.Count; $n++) { Put $dest[$n] $data[$n] $want[$n] }",
              "} catch {",
              f"    $code = {EXIT_COPY_FAILED}",
              f"    if ($script:moved) {{ $code = {EXIT_DEST_CHANGED} }}",
              "    for ($i = $n - 1; $i -ge 0; $i--) {",
              "        if ($keep[$i]) { continue }",
              "        try {",
              "            if ($null -ne $old[$i]) { Put $dest[$i] $old[$i] $new[$i] }",
              "            elseif ([IO.File]::Exists($dest[$i])) {",
              "                if ((Sum ([IO.File]::ReadAllBytes($dest[$i]))) -ne $new[$i]) { throw 'changed' }",
              "                [IO.File]::Delete($dest[$i])",
              "            }",
              f"        }} catch {{ $code = {EXIT_NOT_RESTORED} }}",
              "    }",
              "    exit $code",
              "}",
              "exit 0"]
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
            raise ElevationTimedOut("The admin copy did not finish in time.")
        code = wintypes.DWORD()
        kernel32.GetExitCodeProcess(info.hProcess, ctypes.byref(code))
        return int(code.value)
    finally:
        kernel32.CloseHandle(info.hProcess)


def write_files_as_admin(files: dict, timeout_s: float = 120.0, runner=None, expected=None, keep=()) -> None:
    """Write {destination path: bytes}, in order, with admin rights (one UAC prompt). `expected` is {destination:
    the bytes read from it, or None if it didn't exist}: DestinationChanged, with nothing written, if that no longer
    holds. When a file can't be written those before it are put back, except the dated copies in `keep`. Raises
    ElevationCancelled or ElevationFailed. `runner(exe, params, timeout)` is only replaced in tests."""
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
            items.append((staged, Path(os.path.realpath(dest)), hashlib.sha256(data).hexdigest()))
        checks = [(Path(os.path.realpath(d)), None if old is None else hashlib.sha256(old).hexdigest())
                  for d, old in (expected or {}).items()]
        kept = {Path(os.path.realpath(d)) for d in keep}
        powershell = os.path.join(os.environ.get("SystemRoot", r"C:\Windows"),
                                  r"System32\WindowsPowerShell\v1.0\powershell.exe")
        params = f"-NoProfile -NonInteractive -WindowStyle Hidden -EncodedCommand {encoded_command(build_script(items, checks, kept))}"
        code = runner(powershell, params, timeout_s)
        if code == EXIT_CHANGED:
            raise ElevationFailed("A staged file was changed by another program before it could be copied, "
                                  "so nothing was written.")
        if code == EXIT_DEST_CHANGED:
            raise DestinationChanged("A file changed while Windows asked for permission, so nothing was written.")
        if code != 0:
            outcome = {EXIT_COPY_FAILED: ", so nothing was changed",
                       EXIT_NOT_RESTORED: ", and not every file could be put back"}.get(code, "")
            raise ElevationFailed(f"Windows could not write the files into place (exit code {code}){outcome}: check "
                                  "that the folder exists and the files aren't open in another program.")
    finally:
        shutil.rmtree(stage, ignore_errors=True)
