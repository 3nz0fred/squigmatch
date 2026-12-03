"""Build the Windows installer dist/SquigMatch-Setup.exe with Inno Setup, after packaging/build.py.

    python packaging/build_installer.py           build it (needs Inno Setup 6: ISCC.exe on PATH, in its default
                                                  folder, or named by the ISCC environment variable)
    python packaging/build_installer.py --test    ...then install it silently into a temp folder, run the installed
                                                  SquigMatch.exe --self-test, and uninstall it again

The installer (packaging/installer.iss) installs for the current user only, with no admin prompt.
"""
from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DIST = ROOT / "dist"
SETUP = DIST / "SquigMatch-Setup.exe"


def find_iscc() -> Path:
    candidates = [os.environ.get("ISCC"), shutil.which("ISCC"), shutil.which("iscc")]
    for base in (os.environ.get("ProgramFiles(x86)"), os.environ.get("ProgramFiles"), os.environ.get("LOCALAPPDATA")):
        if base:
            candidates.append(str(Path(base) / "Inno Setup 6" / "ISCC.exe"))
            candidates.append(str(Path(base) / "Programs" / "Inno Setup 6" / "ISCC.exe"))
    for c in candidates:
        if c and Path(c).is_file():
            return Path(c)
    raise SystemExit("Inno Setup 6 (ISCC.exe) wasn't found. Install it, or set ISCC to its full path.")


def build() -> Path:
    sys.path.insert(0, str(ROOT))
    sys.path.insert(0, str(ROOT / "packaging"))
    from squigmatch import __version__
    import build as appbuild
    for need in (DIST / "SquigMatch.exe", DIST / "squigmatch-cli.exe"):
        if not need.is_file():
            raise SystemExit(f"{need} is missing: run packaging/build.py first.")
    icon = ROOT / "build" / "squigmatch.ico"
    if not icon.is_file():
        appbuild.make_icon(icon)
    nums = ".".join(str(n) for n in appbuild.file_version(__version__))
    cmd = [str(find_iscc()), "/Q", f"/DAppVersion={__version__}", f"/DFileVersion={nums}", f"/DRoot={ROOT}",
           str(ROOT / "packaging" / "installer.iss")]
    print("=== Inno Setup:", " ".join(cmd[1:]), flush=True)
    subprocess.run(cmd, check=True, cwd=ROOT)
    print(f"    -> {SETUP} ({SETUP.stat().st_size / 1e6:.0f} MB)", flush=True)
    return SETUP


def test(setup: Path) -> None:
    """Silent per-user install into a temp folder, self-test the installed exe, silent uninstall."""
    folder = Path(tempfile.mkdtemp(prefix="sm-install-test-")) / "SquigMatch"
    log = folder.parent / "install.log"
    subprocess.run([str(setup), "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/CURRENTUSER",
                    "/NOICONS", f"/DIR={folder}", f"/LOG={log}"], check=True, timeout=300)
    exe = folder / "SquigMatch.exe"
    for f in ("SquigMatch.exe", "squigmatch-cli.exe", "LICENSE.txt"):
        assert (folder / f).is_file(), f"{f} wasn't installed"
    report = folder.parent / "self-test.json"
    sys.path.insert(0, str(ROOT / "packaging"))
    from smoke_test import write_fixtures   # a cached 60-IEM index, so no network and not your own settings
    env = dict(os.environ, SQUIGMATCH_HOME=str(write_fixtures(folder.parent)))
    subprocess.run([str(exe), "--self-test", str(report)], check=True, timeout=180, env=env)
    data = json.loads(report.read_text(encoding="utf-8"))
    from squigmatch import __version__
    assert data.get("ok") and data.get("version") == __version__ and data.get("iems") == 60, data
    print(f"    installed copy self-test ok: version {data['version']}, {data['iems']} IEMs", flush=True)
    uninstaller = next(folder.glob("unins*.exe"))
    subprocess.run([str(uninstaller), "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART"], check=True, timeout=300)
    for _ in range(60):   # the uninstaller finishes in a copy of itself
        if not exe.exists():
            break
        time.sleep(1)
    assert not exe.exists(), "the uninstaller left SquigMatch.exe behind"
    print("    uninstall ok", flush=True)


def main(argv=None) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--test", action="store_true", help="install, self-test and uninstall the built installer")
    a = ap.parse_args(argv)
    setup = build()
    if a.test:
        test(setup)
    return 0


if __name__ == "__main__":
    sys.exit(main())
