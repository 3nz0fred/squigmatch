"""Check the preview installer inputs against the module tables in its notices."""
import argparse
import filecmp
import json
import hashlib
import re
from pathlib import Path

from check_bundle import ALLOWED, ROOT, check, packages

NOTICES = ROOT / "THIRD_PARTY_NOTICES.md"
DOCUMENTS = {"THIRD_PARTY_NOTICES.md": NOTICES, "PRIVACY.md": ROOT / "PRIVACY.md", "LICENSE.txt": ROOT / "LICENSE"}
SKIKO = "skiko-windows-x64.dll"


def jar_name(path: Path) -> str:
    # Compose appends a content hash even to local modules without a version.
    stem = re.sub(r"-[0-9a-f]{20,}$", "", path.stem)
    return re.split(r"-\d+\.\d+", stem, maxsplit=1)[0]


def check_notices(app: Path, notices: Path = NOTICES, *, exact: bool = False) -> dict:
    """The exact audit additionally reads the frozen Python archive with the build environment's PyInstaller."""
    section = notices.read_text(encoding="utf-8").partition("## Windows preview (")[2].split("\n## ", 1)[0]
    listed = set()
    for row in section.splitlines():
        if row.startswith("| ") and row.count("|") == 4:
            _, component, names, licence, _ = row.split("|")
            if component.strip() and licence.strip():
                listed.update(re.findall(r"`([\w.-]+)`", names))

    jar_files = sorted((app / "app").rglob("*.jar"))
    jars = {jar_name(path) for path in jar_files}
    if not jars:
        raise ValueError("No preview JARs found")
    runtime = app / "runtime"
    release = (runtime / "release").read_text(encoding="utf-8")
    modules = re.search(r'^MODULES="([^"]+)"', release, re.M)
    if not modules:
        raise ValueError("Missing Java module list")
    java = set(modules[1].split())
    if "java.base" not in java:
        raise ValueError("Missing Java base module")
    # Older trial installers are still valid rollback fixtures. Enforce this on new builds.
    if exact or "jdk.accessibility" in java:
        if "jdk.accessibility" not in java:
            raise ValueError("Missing jdk.accessibility module")
        for dll in ("javaaccessbridge.dll", "windowsaccessbridge-64.dll"):
            path = runtime / "bin" / dll
            if not path.is_file() or not path.stat().st_size:
                raise ValueError(f"Missing Java Access Bridge library {dll}")
    for name in sorted(java):
        licence = runtime / "legal" / name / "LICENSE"
        if not licence.is_file() or not licence.stat().st_size:
            raise ValueError(f"Missing Java licence for {name}")
    native = {p.name for p in (app / "app").iterdir() if p.suffix.lower() in (".dll", ".dat")}
    for name in (SKIKO, "icudtl.dat"):
        if name not in native or not (app / "app" / name).stat().st_size:
            raise ValueError(f"Missing native file {name}")
    digest = (app / "app" / (SKIKO + ".sha256")).read_text().strip().lower()
    if hashlib.sha256((app / "app" / SKIKO).read_bytes()).hexdigest() != digest:
        raise ValueError("Skiko DLL differs from its bundled checksum")
    sidecar = app / "app/resources/sidecar"
    if exact:
        problems = check(sidecar)
        if problems:
            raise ValueError(", ".join(problems))
    engine = set(packages(sidecar) if exact else ALLOWED) - {"squigmatch", "squigmatch_mobile"}
    expected = (jars - {"desktop-desktop", "shared-desktop"}) | java | engine | native
    missing = expected - listed
    if missing:
        raise ValueError("Missing preview notices for " + ", ".join(sorted(missing)))
    if exact and listed - expected:
        raise ValueError("Unused preview notice entries: " + ", ".join(sorted(listed - expected)))
    embedded = sidecar / "_internal/THIRD_PARTY_NOTICES.md"
    if not embedded.is_file() or embedded.read_bytes() != notices.read_bytes():
        raise ValueError("Engine notices are missing or stale. Rebuild the preview engine.")
    return {"jars": [p.name for p in jar_files], "java_modules": sorted(java),
            "native_files": sorted(native), "engine_imports": sorted(engine)}


def check_installed(folder: Path, built: Path | None = None) -> int:
    """Check the files setup actually delivered, before first launch and again after upgrade."""
    # Inno restores timestamps. Read every byte again even when a replacement has the same size and date.
    filecmp.clear_cache()
    expected = {}
    if built is not None:
        if not (built / "SquigMatch.exe").is_file():
            raise ValueError("Expected the matching build folder containing SquigMatch.exe")
        expected = {p.relative_to(built).as_posix(): p for p in built.rglob("*") if p.is_file()}
        # Setup creates its own uninstaller. Upgrades must also preserve unrelated user files.
        for sub in ("app", "runtime"):
            for path in (folder / sub).rglob("*"):
                name = path.relative_to(folder).as_posix()
                if path.is_file() and name not in expected:
                    raise ValueError(f"Unexpected installed program file: {name}")
    expected.update(DOCUMENTS)
    for name, source in expected.items():
        target = folder / name
        if not target.is_file() or not filecmp.cmp(source, target, shallow=False):
            raise ValueError(f"Missing or changed installed file: {name}")
    check_notices(folder, folder / NOTICES.name)
    return len(expected)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Compare the complete preview with its notices. Requires PyInstaller.")
    parser.add_argument("app", type=Path, help="SquigMatch distributable or installed folder")
    args = parser.parse_args()
    installed = args.app / NOTICES.name
    print(json.dumps(check_notices(args.app, installed if installed.is_file() else NOTICES, exact=True), indent=2))
