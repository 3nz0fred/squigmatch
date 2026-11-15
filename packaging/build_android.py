"""Build the Android app: dist/SquigMatch.apk.

    python packaging/build_android.py            build (and update) the APK
    python packaging/build_android.py --clean    start again from a fresh Android project

Needs Python 3.10 (Chaquopy, which runs Python on Android, only has scipy for 3.10) and Briefcase:

    pip install -r requirements-android.txt

The first build downloads Java 17, the Android SDK and Gradle (a few GB, cached afterwards) and asks you to
accept Google's Android SDK licence. Later builds take a few minutes.

Every APK is signed with packaging/android/debug.keystore, so a new build installs over the old one and keeps
your saved IEMs. It is a standard Android debug key (password "android"): fine for installing the app
yourself; Google Play would need a real release key.
"""
from __future__ import annotations

import argparse
import glob
import os
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = "squigmatch_mobile"
KEYSTORE = ROOT / "packaging" / "android" / "debug.keystore"
OUT_NAME = "SquigMatch.apk"


def run_briefcase(*args, env):
    cmd = [sys.executable, "-m", "briefcase", *args, "--no-input"]
    print("\n$ briefcase " + " ".join(args), flush=True)
    subprocess.run(cmd, cwd=ROOT, env=env, check=True)


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--clean", action="store_true", help="recreate the Android project from scratch")
    ap.add_argument("--dist", default=str(ROOT / "dist"), help="where to put SquigMatch.apk (default: dist)")
    a = ap.parse_args(argv)

    if sys.version_info[:2] != (3, 10):
        print(f"The Android build needs Python 3.10 (this is {sys.version.split()[0]}): Chaquopy only publishes "
              "scipy for Python 3.10.", file=sys.stderr)
        return 1
    try:
        import briefcase  # noqa: F401
    except ImportError:
        print("Briefcase is not installed: pip install -r requirements-android.txt", file=sys.stderr)
        return 1

    env = {**os.environ, "SQUIGMATCH_DEBUG_KEYSTORE": str(KEYSTORE), "PYTHONIOENCODING": "utf-8"}
    project = ROOT / "build" / APP / "android"
    if a.clean and project.exists():
        shutil.rmtree(project)
    if not project.exists():
        run_briefcase("create", "android", env=env)
    run_briefcase("build", "android", "--update", "--update-requirements", "--update-resources", env=env)
    run_briefcase("package", "android", "--packaging-format", "debug-apk", env=env)

    built = sorted(glob.glob(str(ROOT / "dist" / "*.apk")), key=os.path.getmtime)
    if not built:
        print("Briefcase finished but no .apk was found in dist/", file=sys.stderr)
        return 1
    dest = Path(a.dist) / OUT_NAME
    dest.parent.mkdir(parents=True, exist_ok=True)
    if Path(built[-1]).resolve() != dest.resolve():
        shutil.move(built[-1], dest)
    print(f"\nWrote {dest} ({dest.stat().st_size / 1e6:.0f} MB)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
