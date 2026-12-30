"""Check the preview installer inputs against the module tables in its notices."""
import re
from pathlib import Path

from check_bundle import ALLOWED, ROOT

NOTICES = ROOT / "THIRD_PARTY_NOTICES.md"


def jar_name(path: Path) -> str:
    # Compose appends a content hash even to local modules without a version.
    stem = re.sub(r"-[0-9a-f]{20,}$", "", path.stem)
    return re.split(r"-\d+\.\d+", stem, maxsplit=1)[0]


def check_notices(app: Path, notices: Path = NOTICES) -> None:
    section = notices.read_text(encoding="utf-8").partition("## Windows preview (")[2].split("\n## ", 1)[0]
    listed = set()
    for row in section.splitlines():
        if row.startswith("| ") and row.count("|") == 4:
            _, component, names, licence, _ = row.split("|")
            if component.strip() and licence.strip():
                listed.update(re.findall(r"`([\w.-]+)`", names))

    jars = {jar_name(path) for path in (app / "app").rglob("*.jar")}
    if not jars:
        raise ValueError("No preview JARs found")
    runtime = app / "runtime"
    release = (runtime / "release").read_text(encoding="utf-8")
    modules = re.search(r'^MODULES="([^"]+)"', release, re.M)
    if not modules:
        raise ValueError("Missing Java module list")
    java = set(modules[1].split())
    for name in sorted(java):
        if not (runtime / "legal" / name / "LICENSE").is_file():
            raise ValueError(f"Missing Java licence for {name}")
    engine = ALLOWED - {"squigmatch", "squigmatch_mobile"}
    missing = (jars - {"desktop-desktop", "shared-desktop"} | java | engine) - listed
    if missing:
        raise ValueError("Missing preview notices for " + ", ".join(sorted(missing)))
