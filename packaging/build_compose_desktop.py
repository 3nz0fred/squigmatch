"""Build the Compose Desktop Windows distributable with a bundled Python sidecar (Phase 8).

Usage:
    py -3.10 packaging/build_compose_desktop.py --dry-run
    py -3.10 packaging/build_compose_desktop.py --sidecar-only
    py -3.10 packaging/build_compose_desktop.py              # builds sidecar + :desktop:createDistributable
    py -3.10 packaging/build_compose_desktop.py --msi        # builds sidecar + :desktop:packageMsi

This script does NOT touch any signing keys or retire the shipping Qt build.
"""
from __future__ import annotations

import argparse
import os
import shutil
import stat
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / "android"
SIDECAR_DIST = ROOT / "dist" / "sidecar"
SIDECAR_WORK = ROOT / "build" / "sidecar"
APP_RES_WINDOWS = ANDROID / "desktop" / "app-resources" / "windows" / "sidecar"
GRADLE_DIST_OUT = ANDROID / "desktop" / "build" / "compose" / "binaries" / "main" / "app" / "SquigMatch"
GRADLE_MSI_OUT = ANDROID / "desktop" / "build" / "compose" / "binaries" / "main" / "msi"


def dir_size_mb(path: Path) -> float:
    total = sum(f.stat().st_size for f in path.rglob("*") if f.is_file())
    return total / (1024 * 1024)


def run(cmd: list[str], cwd: Path = ROOT, dry_run: bool = False, env: dict | None = None) -> None:
    print("$", " ".join(cmd))
    if dry_run:
        return
    subprocess.run(cmd, cwd=cwd, env=env, check=True)


def _rm_tree(path: Path) -> None:
    def _on_err(func, p, _exc):
        os.chmod(p, stat.S_IWRITE)
        func(p)
    if path.exists():
        shutil.rmtree(path, onerror=_on_err)


def build_sidecar(dry_run: bool = False) -> Path:
    """Freeze squigmatch_mobile/sidecar.py with PyInstaller.

    Note: run from a clean venv built from requirements-lock.txt so unrelated global packages (e.g. torch/CUDA DLLs)
    are not swept into Extra DLL search directories.
    """
    cmd = [
        sys.executable, "-m", "PyInstaller",
        "--noconfirm",
        "--clean",
        "--onedir",
        "--console",
        "--name", "squigmatch-sidecar",
        "--paths", str(ROOT),
        "--distpath", str(SIDECAR_DIST),
        "--workpath", str(SIDECAR_WORK),
        "--specpath", str(SIDECAR_WORK),
        "--add-data", f"{ROOT / 'squigmatch' / 'data'}{os.pathsep}squigmatch/data",
        "--exclude-module", "matplotlib",
        "--exclude-module", "PyQt6",
        "--exclude-module", "PySide6",
        "--exclude-module", "pyqtgraph",
        "--exclude-module", "pytest",
        "--exclude-module", "tkinter",
        "--exclude-module", "IPython",
        "--exclude-module", "PIL",
        "--exclude-module", "torch",
        "--exclude-module", "torchvision",
        "--exclude-module", "torchaudio",
        "--exclude-module", "cupy",
        "--exclude-module", "cupy_backends",
        "--exclude-module", "llvmlite",
        "--exclude-module", "numba",
        "--exclude-module", "cv2",
        "--exclude-module", "nvidia",
        "--exclude-module", "transformers",
        "--exclude-module", "tokenizers",
        "--exclude-module", "pandas",
        "--exclude-module", "lxml",
        "--exclude-module", "pyarrow",
        "--exclude-module", "scipy.spatial.tests",
        "--exclude-module", "numpy.tests",
        "--hidden-import", "squigmatch_mobile.bridge",
        "--hidden-import", "hid",
        "--hidden-import", "sounddevice",
        "--hidden-import", "soundfile",
        "--collect-submodules", "squigmatch.hwpeq",
    ]
    for pkg in (
        "bleak",
        "winrt.windows.devices.bluetooth",
        "winrt.windows.devices.bluetooth.rfcomm",
        "winrt.windows.devices.bluetooth.genericattributeprofile",
        "winrt.windows.enumeration",
        "winrt.windows.foundation",
        "winrt.windows.foundation.collections",
        "winrt.windows.networking",
        "winrt.windows.networking.sockets",
        "winrt.windows.storage.streams",
    ):
        cmd += ["--hidden-import", pkg]
    cmd += ["--collect-submodules", "bleak", "--collect-binaries", "winrt", "--collect-submodules", "winrt"]
    cmd.append(str(ROOT / "squigmatch_mobile" / "sidecar.py"))
    run(cmd, dry_run=dry_run)
    built = SIDECAR_DIST / "squigmatch-sidecar"
    if not dry_run:
        if not (built / "squigmatch-sidecar.exe").is_file():
            raise FileNotFoundError(f"Expected sidecar binary missing: {built / 'squigmatch-sidecar.exe'}")
        _rm_tree(APP_RES_WINDOWS)
        APP_RES_WINDOWS.parent.mkdir(parents=True, exist_ok=True)
        shutil.copytree(built, APP_RES_WINDOWS)
        print(f"Staged sidecar ({dir_size_mb(APP_RES_WINDOWS):.1f} MB) -> {APP_RES_WINDOWS}")
    return built


def build_desktop(msi: bool = False, dry_run: bool = False) -> None:
    task = ":desktop:packageMsi" if msi else ":desktop:createDistributable"
    gradlew = ANDROID / ("gradlew.bat" if os.name == "nt" else "gradlew")
    env = dict(os.environ)
    if not dry_run:
        # Force jpackage to re-copy newly staged app-resources/windows/sidecar (Gradle can otherwise mark it UP-TO-DATE).
        out_dir = GRADLE_MSI_OUT if msi else GRADLE_DIST_OUT
        if out_dir.exists():
            _rm_tree(out_dir)
    run([str(gradlew), "--no-daemon", task], cwd=ANDROID, dry_run=dry_run, env=env)
    if not dry_run and not msi and GRADLE_DIST_OUT.exists():
        print(f"Distributable ready ({dir_size_mb(GRADLE_DIST_OUT):.1f} MB) -> {GRADLE_DIST_OUT}")
    elif not dry_run and msi and GRADLE_MSI_OUT.exists():
        print(f"MSI output ready ({dir_size_mb(GRADLE_MSI_OUT):.1f} MB) -> {GRADLE_MSI_OUT}")


def main() -> int:
    ap = argparse.ArgumentParser(description="Build Compose Desktop app with bundled Python sidecar")
    ap.add_argument("--dry-run", action="store_true", help="Print commands without building")
    ap.add_argument("--sidecar-only", action="store_true", help="Only freeze and stage the Python sidecar")
    ap.add_argument("--msi", action="store_true", help="Build an MSI installer instead of a distributable folder")
    args = ap.parse_args()

    build_sidecar(dry_run=args.dry_run)
    if not args.sidecar_only:
        build_desktop(msi=args.msi, dry_run=args.dry_run)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
