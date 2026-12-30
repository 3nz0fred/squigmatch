"""Make a local Windows preview with a Java class archive. Use a new, permanent output folder.

    py -3.10 packaging/prepare_startup_archive.py dist/Preview-CDS

Requires a packaged Compose app and psutil. Training uses the offline package test.
The original package, installed apps and user data are never modified.
"""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "android/desktop/build/compose/binaries/main/app/SquigMatch"


def exercise(folder, *options):
    import profile_windows as profile
    with tempfile.TemporaryDirectory(prefix="squigmatch-test-") as tmp:
        home = Path(tmp)
        profile.synthetic(home)
        (home / "settings.json").write_text('{"squigmatch_settings":{"check_updates_on_start":false}}')
        return profile.run(folder, "Compose", home, profile.FIT_EQ, jvm_options=options, launch_dir=home)


def prepare(source, dest):
    import profile_windows as profile
    from check_preview_notices import check_notices
    check_notices(source)
    if source in dest.parents or dest.exists():
        raise ValueError("Choose a new folder outside the source package.")
    cfg = Path("app/SquigMatch.cfg")
    original = (source / cfg).read_text(encoding="utf-8")
    if "SharedArchiveFile" in original or "[JavaOptions]" not in original:
        raise ValueError("Use a plain Compose distributable.")
    shutil.copytree(source, dest)
    for name in ("LICENSE", "PRIVACY.md", "THIRD_PARTY_NOTICES.md"):
        shutil.copyfile(ROOT / name, dest / name)
    archive = dest / "app/startup.jsa"
    with tempfile.TemporaryDirectory(prefix="squigmatch-test-") as tmp:
        home = Path(tmp)
        classes = home / "classes.lst"
        exercise(dest, f"-XX:DumpLoadedClassList={classes}")
        env = profile.environment(home)
        env["JAVA_TOOL_OPTIONS"] += f' -Xshare:dump "-XX:SharedClassListFile={classes}" "-XX:SharedArchiveFile={archive}"'
        start = time.monotonic()
        subprocess.run([dest / "SquigMatch.exe"], cwd=home, env=env, timeout=120, check=True)
        print(f"Created {archive.stat().st_size / 1048576:.1f} MiB archive in {time.monotonic() - start:.1f} s")
    # Resolve the archive relative to the launcher even if a shortcut starts in another directory.
    config = dest / cfg
    text = original.rstrip() + "\njava-options=-XX:SharedArchiveFile=$APPDIR/startup.jsa\n"
    try:
        config.write_text(text + "java-options=-Xshare:on\n", encoding="utf-8")
        exercise(dest)  # strict mode fails if the JVM cannot actually map this archive
        config.write_text(text + "java-options=-Xshare:auto\n", encoding="utf-8")
        parked = archive.with_suffix(".test")
        archive.rename(parked)
        try:
            exercise(dest)  # missing archive must still launch
        finally:
            parked.rename(archive)
        result = exercise(dest)
        print(f"Verified offline fit, fallback and shutdown. Ready in {result['ready']} ms.")
    except BaseException:
        config.write_text(original, encoding="utf-8")
        raise


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("dest", type=Path)
    parser.add_argument("--app", type=Path, default=APP)
    args = parser.parse_args()
    prepare(args.app.resolve(), args.dest.resolve())
