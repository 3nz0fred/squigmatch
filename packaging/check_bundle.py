"""Check a built engine folder: only the listed packages, no Qt, not too big, its data files are there, and every
module it needs imports.

    <build environment>/python packaging/check_bundle.py <engine folder>   (build_compose_desktop.py runs this itself)

Reading the packages inside the exe needs PyInstaller, so run it with the environment that built the folder.
The import check starts the engine with device scanning off and an empty temporary home; it only imports.
"""
from __future__ import annotations

import argparse
import fnmatch
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ENGINE_EXE = "squigmatch-sidecar.exe" if os.name == "nt" else "squigmatch-sidecar"

# The first clean build (Python 3.10, requirements-engine.txt) measured MEASURED_MB; the limit leaves room for updates.
MEASURED_MB = 134
MAX_MB = 170

# Top-level import names that may be in the engine, besides Python's own.
ALLOWED = frozenset({
    "squigmatch", "squigmatch_mobile",
    "numpy", "scipy",
    "sounddevice", "_sounddevice", "_sounddevice_data", "soundfile", "_soundfile", "_soundfile_data",
    "cffi", "_cffi_backend", "pycparser",
    "hid", "bleak", "winrt", "async_timeout", "typing_extensions",
    "requests", "urllib3", "idna", "charset_normalizer", "certifi",
})
# Folders and dist-info entries named after the distribution or a library folder rather than the import.
ALIASES = {
    "numpy.libs": "numpy", "scipy.libs": "scipy", "hidapi": "hid", "charset_normalizer": "charset_normalizer",
    "winrt_runtime": "winrt",
}
# Loose libraries Python and its own modules need.
ALLOWED_DLLS = ("python3*.dll", "vcruntime*.dll", "msvcp*.dll", "ucrtbase.dll", "api-ms-win-*.dll",
                "libcrypto-*.dll", "libssl-*.dll", "libffi-*.dll")
NEVER = ("pyqt", "pyside", "shiboken")   # the Qt app's libraries: not even if someone lists one

# What the engine imports besides its own modules (the DLL-backed ones are the ones a bad build loses).
THIRD_PARTY_IMPORTS = (
    "numpy", "scipy.interpolate", "scipy.ndimage", "scipy.optimize", "scipy.signal",
    "sounddevice", "soundfile", "hid", "bleak", "requests", "certifi",
    "winrt.windows.devices.bluetooth", "winrt.windows.devices.bluetooth.advertisement",
    "winrt.windows.devices.bluetooth.genericattributeprofile", "winrt.windows.devices.bluetooth.rfcomm",
    "winrt.windows.devices.enumeration", "winrt.windows.devices.radios", "winrt.windows.foundation",
    "winrt.windows.foundation.collections", "winrt.windows.networking", "winrt.windows.networking.sockets",
    "winrt.windows.storage.streams",
)


def archive_modules(exe: Path) -> list[str]:
    """The pure-Python modules packed inside the exe."""
    from PyInstaller.archive.readers import CArchiveReader

    reader = CArchiveReader(str(exe))
    names: list[str] = []
    for entry in reader.toc:
        if entry.lower().endswith(".pyz"):
            names += list(reader.open_embedded_archive(entry).toc)
    if not names:
        raise RuntimeError(f"no Python modules found inside {exe}")
    return names


def _top(name: str) -> str:
    """The package an entry of _internal stands for."""
    if name.endswith((".dist-info", ".egg-info")):
        name = name.rsplit(".", 1)[0].split("-")[0]
        if name.lower().startswith("winrt_"):
            name = "winrt"
        return ALIASES.get(name, name)
    return ALIASES.get(name, name.split(".")[0])


def packages(folder: Path, archive=archive_modules) -> list[str]:
    """Every package in the engine folder that is not part of Python, sorted."""
    folder = Path(folder)
    found = {m.split(".")[0] for m in archive(folder / ENGINE_EXE)}
    internal = folder / "_internal"
    for entry in internal.iterdir():
        if entry.is_dir() or entry.suffix.lower() in (".pyd", ".so"):
            found.add(_top(entry.name))
    own = set(sys.stdlib_module_names)
    return sorted(n for n in found if n not in own and not n.startswith(("pyimod", "pyi_", "_pyi")))


def needed_files() -> list[str]:
    """Files the engine reads by path (under _internal): no import notices when the build loses one."""
    data = ROOT / "squigmatch" / "data"
    own = sorted(f.relative_to(ROOT).as_posix() for f in data.rglob("*") if f.is_file())
    return ["certifi/cacert.pem", "THIRD_PARTY_NOTICES.md", *own]   # certifi's: without it every download fails


def check(folder: Path, *, allowed=ALLOWED, max_mb: float = MAX_MB, archive=archive_modules) -> list[str]:
    """What is wrong with the engine folder; empty when nothing is."""
    folder = Path(folder)
    if not (folder / ENGINE_EXE).is_file() or not (folder / "_internal").is_dir():
        return [f"not an engine folder ({ENGINE_EXE} and _internal expected): {folder}"]
    problems = []
    for name in packages(folder, archive):
        if name.lower().startswith(NEVER):
            problems.append(f"{name}: the engine must never contain Qt")
        elif name not in allowed and not name.endswith("__mypyc"):
            problems.append(f"{name}: not on the list of allowed packages")
    for entry in (folder / "_internal").iterdir():
        low = entry.name.lower()
        if entry.is_file() and low.endswith(".dll") and not any(fnmatch.fnmatch(low, p) for p in ALLOWED_DLLS):
            problems.append(f"{entry.name}: a library no listed package brings")
    for name in needed_files():
        target = folder / "_internal" / name
        if not target.is_file() or target.stat().st_size == 0:
            problems.append(f"{name}: missing or empty")
    size = sum(f.stat().st_size for f in folder.rglob("*") if f.is_file()) / (1024 * 1024)
    if size > max_mb:
        problems.append(f"the folder is {size:.0f} MB, over the limit of {max_mb} MB")
    return problems


# Modules of the Qt app and the command line that the engine never imports, so they are not frozen in.
NOT_IN_ENGINE = ("squigmatch.__main__", "squigmatch.cli", "squigmatch.ui")


def import_modules() -> list[str]:
    """The engine's own modules (from the source tree) and the libraries it uses."""
    names = ["squigmatch_mobile.bridge", "squigmatch_mobile.session", *THIRD_PARTY_IMPORTS]
    for py in sorted((ROOT / "squigmatch").rglob("*.py")):
        parts = list(py.relative_to(ROOT).with_suffix("").parts)
        if parts[-1] == "__init__":
            parts.pop()
        name = ".".join(parts)
        if not any(name == skip or name.startswith(skip + ".") for skip in NOT_IN_ENGINE):
            names.append(name)
    return names


def run_import_check(folder: Path) -> list[str]:
    """Import every module in the frozen engine. Imports only: no scan, no device, a home that is thrown away."""
    with tempfile.TemporaryDirectory(prefix="squigmatch-import-check-") as tmp:
        home = Path(tmp) / "squigmatch-test"
        home.mkdir()
        env = dict(os.environ, SQUIGMATCH_NO_DEVICE_SCAN="1", SQUIGMATCH_HOME=str(home), TEMP=tmp, TMP=tmp)
        done = subprocess.run([str(Path(folder) / ENGINE_EXE), "--home", str(home), "--import-check", *import_modules()],
                              env=env, cwd=tmp, capture_output=True, text=True, timeout=300)
    try:
        report = json.loads(done.stdout.strip().splitlines()[-1])
        failed = [f"{name} does not import: {why}" for name, why in report["failed"].items()]
    except (IndexError, ValueError, KeyError):
        failed = []
    if done.returncode != 0 and not failed:
        failed = [f"the import check did not finish (exit {done.returncode}): {done.stderr.strip()[-600:]}"]
    return failed


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Check a built desktop engine folder")
    ap.add_argument("folder", type=Path)
    ap.add_argument("--list", action="store_true", help="print the packages found")
    a = ap.parse_args(argv)
    problems = check(a.folder)
    if not problems:
        problems = run_import_check(a.folder)
    if a.list:
        print("Packages:", " ".join(packages(a.folder)))
    for p in problems:
        print("PROBLEM:", p)
    if not problems:
        size = sum(f.stat().st_size for f in a.folder.rglob("*") if f.is_file()) / (1024 * 1024)
        print(f"Engine folder OK: {size:.1f} MB, {len(import_modules())} modules import")
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
