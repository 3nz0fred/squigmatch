"""Build the Android app: dist/SquigMatch.apk.

    python packaging/build_android.py

The app is a native Jetpack Compose interface (android/) on the same Python engine as the PC app, which
Chaquopy runs on the phone. This script runs its Gradle build and copies the APK to dist/.

Needs:
  * Java 17 or newer (JAVA_HOME, or Android Studio's bundled one is found automatically),
  * the Android SDK (ANDROID_HOME, or android/local.properties, or Android Studio's default location),
  * Python 3.10 on the PATH for Chaquopy to prepare the engine (it only publishes scipy for Python 3.10).

Published APKs are signed with the private SquigMatch release key, which only the release workflow has (set
SQUIGMATCH_KEYSTORE and SQUIGMATCH_KEYSTORE_PASSWORD to use it). A local build without them is signed with this
machine's own Android debug key: fine for testing, but it will not install over a published APK.
"""
from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PROJECT = ROOT / "android"
APK = PROJECT / "app" / "build" / "outputs" / "apk" / "release" / "app-release.apk"
OUT_NAME = "SquigMatch.apk"


def find_java() -> str | None:
    """JAVA_HOME if set, else a JDK that ships with Android Studio or an earlier Briefcase build."""
    if os.environ.get("JAVA_HOME"):
        return os.environ["JAVA_HOME"]
    local = Path(os.environ.get("LOCALAPPDATA", ""))
    for candidate in (Path(r"C:\Program Files\Android\Android Studio\jbr"),
                      local / "BeeWare" / "briefcase" / "Cache" / "tools" / "java17",
                      Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home")):
        if (candidate / "bin").exists():
            return str(candidate)
    return None


def find_sdk() -> str | None:
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(var):
            return os.environ[var]
    if (PROJECT / "local.properties").exists():
        return None  # Gradle reads sdk.dir from it
    default = Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk"
    return str(default) if default.exists() else None


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--dist", default=str(ROOT / "dist"), help="where to put SquigMatch.apk (default: dist)")
    ap.add_argument("--clean", action="store_true", help="run gradle clean first")
    a = ap.parse_args(argv)

    env = dict(os.environ)
    java = find_java()
    if java:
        env["JAVA_HOME"] = java
    sdk = find_sdk()
    if sdk:
        env["ANDROID_HOME"] = sdk
    gradlew = PROJECT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    tasks = (["clean"] if a.clean else []) + ["assembleRelease"]
    print(f"$ {gradlew.name} {' '.join(tasks)}", flush=True)
    subprocess.run([str(gradlew), "--no-daemon", *tasks], cwd=PROJECT, env=env, check=True)

    if not APK.exists():
        print(f"Gradle finished but {APK} is missing.", file=sys.stderr)
        return 1
    dest = Path(a.dist) / OUT_NAME
    dest.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(APK, dest)
    print(f"\nWrote {dest} ({dest.stat().st_size / 1e6:.0f} MB)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
