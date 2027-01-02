"""Build all distributables into dist/.

    python packaging/build.py              script + both exes
    python packaging/build.py --script     only dist/SquigMatch.py
    python packaging/build.py --headless-cli   only dist/squigmatch-cli-headless.exe (no Qt or gui command)
    python packaging/build.py --onedir     exes as folders (faster start-up, not a single file)
    python packaging/build.py --dist DIR   build somewhere else (e.g. while the old exe is still running)

Outputs:
    dist/SquigMatch.py        single-file script (needs Python + the packages in requirements.txt)
    dist/SquigMatch.exe       Windows app, no console, nothing to install
    dist/squigmatch-cli.exe   Windows command line (same commands as `python -m squigmatch ...`)
"""
from __future__ import annotations

import re
import argparse
import os
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DIST = ROOT / "dist"
BUILD = ROOT / "build"
sys.path.insert(0, str(ROOT))

# Optional imports of pyqtgraph/scipy that would otherwise bloat the exe by hundreds of MB.
EXCLUDES = [
    "torch", "torchvision", "tensorflow", "cupy", "cupyx", "cupy_backends", "numba", "llvmlite", "OpenGL",
    "pyqtgraph.opengl", "pyqtgraph.examples", "pyqtgraph.jupyter", "jupyter_rfb",
    "matplotlib", "pandas", "IPython", "jupyter", "notebook", "tkinter", "_tkinter",
    # the app uses PyQt6; never let another Qt binding that happens to be installed get bundled
    "PyQt5", "PySide2", "PySide6", "shiboken6", "h5py", "sklearn", "skimage", "cv2", "sympy", "PIL",
    "pytest", "psutil", "pynvml", "serial",
    # Qt modules the app never uses (PyQt6 pulls these in only if something imports them)
    "PyQt6.QtWebEngineCore", "PyQt6.QtWebEngineWidgets", "PyQt6.QtWebEngineQuick", "PyQt6.QtWebChannel",
    "PyQt6.Qt3DCore", "PyQt6.Qt3DRender", "PyQt6.Qt3DInput", "PyQt6.Qt3DLogic", "PyQt6.Qt3DAnimation",
    "PyQt6.Qt3DExtras", "PyQt6.QtMultimedia", "PyQt6.QtMultimediaWidgets", "PyQt6.QtQml", "PyQt6.QtQuick",
    "PyQt6.QtQuickWidgets", "PyQt6.QtQuick3D", "PyQt6.QtPdf", "PyQt6.QtPdfWidgets", "PyQt6.QtCharts",
    "PyQt6.QtDataVisualization", "PyQt6.QtDesigner", "PyQt6.QtHelp", "PyQt6.QtSql", "PyQt6.QtTest",
    "PyQt6.QtBluetooth", "PyQt6.QtNfc", "PyQt6.QtPositioning", "PyQt6.QtLocation", "PyQt6.QtSensors",
    "PyQt6.QtSerialPort", "PyQt6.QtSerialBus", "PyQt6.QtRemoteObjects", "PyQt6.QtScxml",
    "PyQt6.QtSpatialAudio", "PyQt6.QtTextToSpeech", "PyQt6.QtWebSockets", "PyQt6.QtWebView",
    "PyQt6.QtGraphs", "PyQt6.QtGraphsWidgets", "PyQt6.QtHttpServer", "PyQt6.QtStateMachine",
]

VERSION_TEMPLATE = """VSVersionInfo(
  ffi=FixedFileInfo(filevers={vt}, prodvers={vt}, mask=0x3f, flags=0x0, OS=0x40004,
                    fileType=0x1, subtype=0x0, date=(0, 0)),
  kids=[
    StringFileInfo([StringTable('040904B0', [
      StringStruct('FileDescription', {desc!r}),
      StringStruct('FileVersion', {ver!r}),
      StringStruct('InternalName', {name!r}),
      StringStruct('OriginalFilename', {name!r} + '.exe'),
      StringStruct('ProductName', 'SquigMatch'),
      StringStruct('ProductVersion', {ver!r})])]),
    VarFileInfo([VarStruct('Translation', [1033, 1200])])
  ]
)
"""


def app_version() -> str:
    from squigmatch import __version__
    return __version__


def make_icon(path: Path) -> Path:
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    from PyQt6.QtGui import QGuiApplication
    _app = QGuiApplication.instance() or QGuiApplication(["build"])  # noqa: F841 - keeps Qt alive
    from squigmatch.ui.icon import write_ico
    path.parent.mkdir(parents=True, exist_ok=True)
    write_ico(path)
    return path


DPI_MANIFEST = (
    '<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0">'
    '<application xmlns="urn:schemas-microsoft-com:asm.v3"><windowsSettings>'
    '<dpiAware xmlns="http://schemas.microsoft.com/SMI/2005/WindowsSettings">true/pm</dpiAware>'
    '<dpiAwareness xmlns="http://schemas.microsoft.com/SMI/2016/WindowsSettings">PerMonitorV2</dpiAwareness>'
    '</windowsSettings></application></assembly>')


def make_splash(path: Path) -> Path:
    """The picture the GUI exe shows while it unpacks, drawn by the app's own loading-window code."""
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    from PyQt6.QtGui import QGuiApplication
    _app = QGuiApplication.instance() or QGuiApplication(["build"])  # noqa: F841 - keeps Qt alive
    from squigmatch import __version__
    from squigmatch.ui.loading import splash_image
    path.parent.mkdir(parents=True, exist_ok=True)
    if not splash_image(__version__).save(str(path)):
        raise RuntimeError(f"Couldn't write {path}")
    return path


def file_version(ver: str) -> tuple:
    """The exe's four-number file version: 8.2.0 -> (8, 2, 0, 0); a beta keeps its number in the last place,
    8.2.0-beta.3 -> (8, 2, 0, 3). (The full text, beta included, goes in the product version string.)"""
    m = re.match(r"^(\d+)\.(\d+)\.(\d+)(?:-beta\.(\d+))?$", ver.strip())
    if not m:
        raise ValueError(f"unexpected version {ver!r}")
    return tuple(int(g or 0) for g in m.groups())


def version_file(name: str, desc: str) -> Path:
    ver = app_version()
    nums = file_version(ver)
    p = BUILD / f"version_{name}.txt"
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(VERSION_TEMPLATE.format(vt=nums, ver=ver, name=name, desc=desc), encoding="utf-8")
    return p


def pyinstaller(entry: str, name: str, windowed: bool, icon: Path, desc: str, onedir: bool, dist: Path = DIST,
                splash: Path | None = None, *, headless: bool = False):
    cmd = [sys.executable, "-m", "PyInstaller", "--noconfirm", "--clean", "--log-level", "WARN",
           "--onedir" if onedir else "--onefile", "--windowed" if windowed else "--console",
           "--name", name, "--icon", str(icon), "--version-file", str(version_file(name, desc)),
           "--paths", str(ROOT), "--distpath", str(dist), "--workpath", str(BUILD / "pyinstaller"),
           "--specpath", str(BUILD / "pyinstaller")]
    for m in EXCLUDES:
        cmd += ["--exclude-module", m]
    # the notices (Qt, PyQt6 etc.) travel inside the exe, next to the unpacked libraries
    cmd += ["--add-data", f"{ROOT / 'THIRD_PARTY_NOTICES.md'}{os.pathsep}."]
    # themes.json / styles.json sit beside the code (squigmatch/data) and are read by path at run time
    cmd += ["--add-data", f"{ROOT / 'squigmatch' / 'data'}{os.pathsep}squigmatch/data"]
    if headless:
        for module in ("squigmatch.ui", "PyQt6", "PySide6", "pyqtgraph"):
            cmd += ["--exclude-module", module]
    else:
        cmd += ["--hidden-import", "hid"]   # hidapi (Device EQ) is imported lazily, so name it
        cmd += ["--collect-submodules", "squigmatch.hwpeq"]  # every Device EQ family, however it is imported
        # Bluetooth device EQ (Windows): bleak and the winrt projections are imported lazily, and the winrt packages
        # are namespace packages PyInstaller can't follow, so collect them whole.
        for pkg in ("bleak", "winrt.windows.devices.bluetooth", "winrt.windows.devices.bluetooth.rfcomm",
                    "winrt.windows.devices.bluetooth.genericattributeprofile", "winrt.windows.devices.enumeration",
                    "winrt.windows.foundation", "winrt.windows.foundation.collections", "winrt.windows.networking",
                    "winrt.windows.networking.sockets", "winrt.windows.storage.streams"):
            cmd += ["--hidden-import", pkg]
        cmd += ["--collect-submodules", "bleak", "--collect-binaries", "winrt", "--collect-submodules", "winrt"]
    if splash is not None:
        cmd += ["--splash", str(splash)]   # shown by the bootloader while the exe unpacks, before Python starts
        # DPI-aware from the start (Qt makes itself so anyway), so the splash is drawn sharp at 1:1 instead of
        # being stretched by Windows on a scaled display, and lines up with the loading window
        cmd += ["--manifest", DPI_MANIFEST]
    cmd.append(str(ROOT / "packaging" / entry))
    t = time.perf_counter()
    print(f"\n=== PyInstaller: {name} ({'windowed' if windowed else 'console'}, {'onedir' if onedir else 'onefile'})", flush=True)
    subprocess.run(cmd, check=True, cwd=ROOT)
    out = dist / (f"{name}/{name}.exe" if onedir else f"{name}.exe")
    print(f"    -> {out} ({out.stat().st_size / 1e6:.0f} MB, {time.perf_counter() - t:.0f}s)", flush=True)
    return out


def main(argv=None) -> int:
    ap = argparse.ArgumentParser()
    mode = ap.add_mutually_exclusive_group()
    mode.add_argument("--headless-cli", action="store_true", help="only build a separate console executable without Qt")
    mode.add_argument("--script", action="store_true", help="only build the single-file script")
    ap.add_argument("--onedir", action="store_true", help="build exe folders instead of single-file exes")
    ap.add_argument("--dist", default=str(DIST), help="output folder (default: dist)")
    a = ap.parse_args(argv)
    dist = Path(a.dist).resolve()

    sys.path.insert(0, str(ROOT / "packaging"))
    if a.headless_cli:
        if sys.platform != "win32":
            print("The exe must be built on Windows.")
            return 1
        icon = ROOT / "android/desktop/src/desktopMain/resources/squigmatch.ico"
        pyinstaller("entry_headless.py", "squigmatch-cli-headless", False, icon, "SquigMatch command line",
                    a.onedir, dist, headless=True)
        return 0

    import make_single_file
    out = make_single_file.build(dist / "SquigMatch.py")
    print(f"Wrote {out} ({out.stat().st_size / 1024:.0f} KB)")
    if a.script:
        return 0
    if sys.platform != "win32":
        print("The exes must be built on Windows.")
        return 1
    icon = make_icon(BUILD / "squigmatch.ico")
    pyinstaller("entry_gui.py", "SquigMatch", True, icon, "SquigMatch - IEM & headphone frequency-response matcher",
                a.onedir, dist, splash=make_splash(BUILD / "splash.png"))
    pyinstaller("entry_cli.py", "squigmatch-cli", False, icon, "SquigMatch command line", a.onedir, dist)
    return 0


if __name__ == "__main__":
    sys.exit(main())
