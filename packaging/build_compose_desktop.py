"""Build the Compose Desktop Windows distributable with a bundled Python sidecar (Phase 8).

Usage:
    py -3.10 packaging/build_compose_desktop.py --dry-run
    py -3.10 packaging/build_compose_desktop.py --sidecar-only
    py -3.10 packaging/build_compose_desktop.py --sidecar-only --out <dir>   # build there and stage nothing
    py -3.10 packaging/build_compose_desktop.py              # builds sidecar + :desktop:createDistributable
    py -3.10 packaging/build_compose_desktop.py --full-icons        # diagnostic comparison only
    py -3.10 packaging/build_compose_desktop.py --msi        # builds sidecar + :desktop:packageMsi

The engine is never frozen with the Python that runs this script: a fresh environment is made outside the repository
(--env-dir, by default in the temporary folder), only requirements-engine.txt is installed into it, and the built
folder has to pass packaging/check_bundle.py before it is staged.

This script does NOT touch any signing keys or retire the shipping Qt build.
"""
from __future__ import annotations

import argparse
import os
import shutil
import stat
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / "android"
SIDECAR_DIST = ROOT / "dist" / "sidecar"
SIDECAR_WORK = ROOT / "build" / "sidecar"
APP_RES_WINDOWS = ANDROID / "desktop" / "app-resources" / "windows" / "sidecar"
GRADLE_DIST_OUT = ANDROID / "desktop" / "build" / "compose" / "binaries" / "main" / "app" / "SquigMatch"
GRADLE_MSI_OUT = ANDROID / "desktop" / "build" / "compose" / "binaries" / "main" / "msi"
ENGINE_LOCK = ROOT / "requirements-engine.txt"
DEFAULT_ENV = Path(tempfile.gettempdir()) / "squigmatch-engine-env"
ENV_MARKER = ".squigmatch-engine-env"   # written into a build environment: only a folder that has it is emptied

# winrt packages are namespace packages PyInstaller cannot follow from the lazy imports, so each is named.
WINRT_MODULES = (
    "winrt.windows.devices.bluetooth",
    "winrt.windows.devices.bluetooth.advertisement",
    "winrt.windows.devices.bluetooth.genericattributeprofile",
    "winrt.windows.devices.bluetooth.rfcomm",
    "winrt.windows.devices.enumeration",
    "winrt.windows.devices.radios",
    "winrt.windows.foundation",
    "winrt.windows.foundation.collections",
    "winrt.windows.networking",
    "winrt.windows.networking.sockets",
    "winrt.windows.storage.streams",
)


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


def _env_python(env_dir: Path) -> Path:
    return env_dir / ("Scripts/python.exe" if os.name == "nt" else "bin/python")


def clean_env(env_dir: Path) -> dict:
    """The process environment of the build: no PYTHONPATH, no user packages, and a PATH with only the fresh
    environment and Windows, because PyInstaller takes libraries from whatever PATH offers."""
    env = {k: v for k, v in os.environ.items() if k.upper() not in ("PYTHONPATH", "PYTHONHOME", "PATH", "VIRTUAL_ENV")}
    path = [str(_env_python(env_dir).parent)]
    if os.name == "nt":
        windows = os.environ.get("SystemRoot", r"C:\Windows")
        path += [str(Path(windows) / "System32"), windows]
    else:
        path += ["/usr/bin", "/bin"]
    env["PATH"] = os.pathsep.join(path)
    env["PYTHONNOUSERSITE"] = "1"
    return env


def fresh_env(env_dir: Path, dry_run: bool = False) -> Path:
    """A new environment holding only the engine lock. Returns its Python. An existing folder is emptied only if
    this script made it."""
    env_dir = env_dir.resolve()
    if env_dir == ROOT or ROOT in env_dir.parents:
        raise SystemExit(f"The build environment must be outside the repository: {env_dir}")
    if env_dir in ROOT.parents:
        raise SystemExit(f"The build environment is emptied first, and this folder holds the repository: {env_dir}")
    if env_dir.exists() and any(env_dir.iterdir()) and not (env_dir / ENV_MARKER).is_file():
        raise SystemExit(f"{env_dir} is not empty and was not made by this script: choose another --env-dir, "
                         "or delete the folder yourself if it is an old build environment")
    python = _env_python(env_dir)
    if not dry_run:
        _rm_tree(env_dir)
        env_dir.mkdir(parents=True)
        (env_dir / ENV_MARKER).write_text("", encoding="utf-8")   # first, so a half-built one can be built again
    run([sys.executable, "-m", "venv", str(env_dir)], dry_run=dry_run)
    env = clean_env(env_dir)
    # --no-deps: the lock names everything, and `pip check` fails the build if it does not
    run([str(python), "-m", "pip", "install", "--disable-pip-version-check", "--no-deps", "-r", str(ENGINE_LOCK)],
        dry_run=dry_run, env=env)
    run([str(python), "-m", "pip", "check", "--disable-pip-version-check"], dry_run=dry_run, env=env)
    return python


def _has_tool(env: dict, name: str) -> bool:
    exe = name + (".exe" if os.name == "nt" else "")
    home = env.get("JAVA_HOME")
    if home:
        return (Path(home) / "bin" / exe).is_file()
    return shutil.which(name, path=env.get("PATH", "")) is not None


def _sdk_from_properties(android_dir: Path) -> str | None:
    props = android_dir / "local.properties"
    if not props.is_file():
        return None
    for line in props.read_text(encoding="utf-8", errors="replace").splitlines():
        key, sep, value = line.partition("=")
        if sep and key.strip() == "sdk.dir":
            return value.strip().replace("\\:", ":").replace("\\\\", "\\")
    return None


def missing_toolchain(env: dict | None = None, android_dir: Path = ANDROID) -> str | None:
    """Why Gradle could not build the app here, or None. Asked before the long engine build."""
    env = dict(os.environ) if env is None else env
    if not (_has_tool(env, "java") and _has_tool(env, "jpackage")):
        return "Java is missing: set JAVA_HOME to a JDK 17 or newer (it must include jpackage)."
    sdk = env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT") or _sdk_from_properties(android_dir)
    if not sdk or not Path(sdk).is_dir():
        return "The Android SDK is missing: set ANDROID_HOME, or sdk.dir in android/local.properties."
    return None


def build_sidecar(dry_run: bool = False, env_dir: Path = DEFAULT_ENV, out: Path | None = None) -> Path:
    """Freeze squigmatch_mobile/sidecar.py with PyInstaller in a fresh environment, check the result, and stage it
    for the app (unless it was built into [out])."""
    dist, work = (out / "dist", out / "work") if out else (SIDECAR_DIST, SIDECAR_WORK)
    python = fresh_env(env_dir, dry_run=dry_run)
    cmd = [
        str(python), "-m", "PyInstaller",
        "--noconfirm",
        "--clean",
        "--onedir",
        "--console",
        "--name", "squigmatch-sidecar",
        "--paths", str(ROOT),
        "--distpath", str(dist),
        "--workpath", str(work),
        "--specpath", str(work),
        "--add-data", f"{ROOT / 'squigmatch' / 'data'}{os.pathsep}squigmatch/data",
        # the licences of the libraries in the engine travel with it, as in the Qt exes
        "--add-data", f"{ROOT / 'THIRD_PARTY_NOTICES.md'}{os.pathsep}.",
        "--exclude-module", "matplotlib",
        # build tools that would otherwise ride along, and the repository's own android/ folder, which PyInstaller
        # would take for bleak's Android backend
        "--exclude-module", "setuptools",
        "--exclude-module", "pkg_resources",
        "--exclude-module", "_distutils_hack",
        "--exclude-module", "packaging",
        "--exclude-module", "android",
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
    for pkg in ("bleak", *WINRT_MODULES):
        cmd += ["--hidden-import", pkg]
    cmd += ["--collect-submodules", "bleak", "--collect-binaries", "winrt", "--collect-submodules", "winrt"]
    cmd.append(str(ROOT / "squigmatch_mobile" / "sidecar.py"))
    run(cmd, dry_run=dry_run, env=clean_env(env_dir.resolve()))
    built = dist / "squigmatch-sidecar"
    run([str(python), str(ROOT / "packaging" / "check_bundle.py"), str(built), "--list"], dry_run=dry_run,
        env=clean_env(env_dir.resolve()))
    if not dry_run and out is None:
        _rm_tree(APP_RES_WINDOWS)
        APP_RES_WINDOWS.parent.mkdir(parents=True, exist_ok=True)
        shutil.copytree(built, APP_RES_WINDOWS)
        print(f"Staged sidecar ({dir_size_mb(APP_RES_WINDOWS):.1f} MB) -> {APP_RES_WINDOWS}")
    return built


def build_desktop(msi: bool = False, dry_run: bool = False, full_icons: bool = False) -> None:
    task = ":desktop:packageMsi" if msi else ":desktop:createDistributable"
    gradlew = ANDROID / ("gradlew.bat" if os.name == "nt" else "gradlew")
    env = dict(os.environ, SQUIGMATCH_BUILD_PYTHON=sys.executable)
    if not dry_run:
        # Force jpackage to re-copy newly staged app-resources/windows/sidecar (Gradle can otherwise mark it UP-TO-DATE).
        if GRADLE_DIST_OUT.exists():
            _rm_tree(GRADLE_DIST_OUT)
        if msi and GRADLE_MSI_OUT.exists():
            _rm_tree(GRADLE_MSI_OUT)
    run([str(gradlew), "--no-daemon", f"-PfullIcons={str(full_icons).lower()}", task], cwd=ANDROID, dry_run=dry_run, env=env)
    if dry_run:
        return
    from trim_preview_icons import verify_mode
    verify_mode(GRADLE_DIST_OUT, full_icons)
    if not msi:
        print(f"Distributable ready ({dir_size_mb(GRADLE_DIST_OUT):.1f} MB) -> {GRADLE_DIST_OUT}")
    elif GRADLE_MSI_OUT.exists():
        print(f"MSI output ready ({dir_size_mb(GRADLE_MSI_OUT):.1f} MB) -> {GRADLE_MSI_OUT}")


def audit_preview(env_dir: Path, dry_run: bool = False) -> None:
    run([str(_env_python(env_dir)), str(ROOT / "packaging/check_preview_notices.py"), str(GRADLE_DIST_OUT)],
        dry_run=dry_run, env=clean_env(env_dir))


def main() -> int:
    ap = argparse.ArgumentParser(description="Build Compose Desktop app with bundled Python sidecar")
    ap.add_argument("--dry-run", action="store_true", help="Print commands without building")
    ap.add_argument("--sidecar-only", action="store_true", help="Only freeze and stage the Python sidecar")
    ap.add_argument("--full-icons", action="store_true", help="diagnostic build with the complete Material libraries")
    ap.add_argument("--msi", action="store_true", help="Build an MSI installer instead of a distributable folder")
    ap.add_argument("--env-dir", type=Path, default=DEFAULT_ENV, help="the throwaway build environment (emptied first; a new or empty folder, or one made by this script)")
    ap.add_argument("--out", type=Path, help="with --sidecar-only: build into this folder and stage nothing")
    args = ap.parse_args()
    if args.out and not args.sidecar_only:
        ap.error("--out only goes with --sidecar-only")

    if not args.sidecar_only:
        problem = missing_toolchain()
        if problem and not args.dry_run:
            raise SystemExit(problem)
    build_sidecar(dry_run=args.dry_run, env_dir=args.env_dir, out=args.out.resolve() if args.out else None)
    if not args.sidecar_only:
        build_desktop(msi=args.msi, dry_run=args.dry_run, full_icons=args.full_icons)
        if not args.msi:
            # Inspect the archive that jpackage actually copied, using the locked PyInstaller.
            audit_preview(args.env_dir.resolve(), args.dry_run)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
