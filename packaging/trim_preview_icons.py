"""Trim Material icons in a newly built Windows image or make a separate smaller copy.

    py -3.10 packaging/trim_preview_icons.py --app dist/Full/Compose dist/C12/Compose

The desktop app uses compiled Material icon getters. Read JVM names from the actual
packaged classes, including dependencies. Keep support classes and all non-class
resources. Dynamically assembling icon names is not supported by this build.
"""
from __future__ import annotations

import argparse
from contextlib import ExitStack
import hashlib
import json
import re
import shutil
import tempfile
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

from build_compose_desktop import GRADLE_DIST_OUT
from check_preview_notices import check_notices, jar_name

PREFIX = "androidx/compose/material/icons/"
LIBS = {"material-icons-core-desktop", "material-icons-extended-desktop"}
VECTOR = re.compile(PREFIX + r"(?:automirrored/)?(?:filled|outlined|rounded|sharp|twotone)/\w+Kt")
NAME = re.compile(rb"androidx/compose/material/icons/[A-Za-z0-9_$/]+")
CHANGE = "META-INF/SquigMatch-icon-subset.txt"


def references(data: bytes) -> set[str]:
    # Include descriptors, method handles and literal fully-qualified class names.
    if b"androidx/compose/material/icons/" not in data and b"androidx.compose.material.icons." not in data:
        return set()
    data = data.replace(b".", b"/")
    return {m.decode() for m in NAME.findall(data)}


def selection(jars: list[Path]) -> tuple[dict[Path, set[str]], set[str]]:
    libraries = {}
    keep = set()
    definitions = {}
    for jar in jars:
        library = jar_name(jar) in LIBS
        with ZipFile(jar) as src:
            if library:
                libraries[jar] = set()
                if CHANGE in src.namelist() or any(re.fullmatch(r"META-INF/.*\.(SF|RSA|DSA|EC)", n, re.I)
                                                   for n in src.namelist()):
                    raise ValueError(f"Expected an original unsigned library: {jar.name}")
            for entry in src.infolist():
                if not entry.filename.endswith(".class"):
                    continue
                name = entry.filename[:-6]
                if not library:
                    keep.update(references(src.read(entry)))
                    continue
                if name in definitions:
                    raise ValueError(f"Duplicate class: {name}")
                definitions[name] = jar
                libraries[jar].add(name)
                if not VECTOR.fullmatch(name):
                    keep.add(name)
    if len(libraries) != 2 or {jar_name(j) for j in libraries} != LIBS:
        raise ValueError("Expected exactly one core and one extended Material icon library")
    if not any(VECTOR.fullmatch(n) for n in keep):
        raise ValueError("Found no icon references. Check the compiled app before trimming.")
    # Follow references from every retained class, including adapter methods and shared helpers.
    pending = list(keep)
    with ExitStack() as stack:
        opened = {jar: stack.enter_context(ZipFile(jar)) for jar in libraries}
        while pending:
            name = pending.pop()
            if name not in definitions:
                raise ValueError(f"Unresolved icon class: {name}")
            deps = references(opened[definitions[name]].read(name + ".class")) - keep
            pending.extend(deps)
            keep.update(deps)
    return libraries, keep


def subset(jar: Path, directory: Path, keep: set[str]) -> Path:
    tmp = directory / jar.name
    with ZipFile(jar) as src, ZipFile(tmp, "x", ZIP_DEFLATED, compresslevel=9) as dst:
        for entry in src.infolist():
            name = entry.filename
            if name.endswith(".class") and name[:-6] not in keep:
                continue
            dst.writestr(entry, src.read(entry))
        dst.writestr(ZipInfo(CHANGE), "SquigMatch desktop subset. Unused Material icon getters removed. Retained classes unchanged.\n",
                     compress_type=ZIP_DEFLATED, compresslevel=9)
    # Match the content identifier used by Compose's launcher, not a security check.
    digest = hashlib.md5(tmp.read_bytes(), usedforsecurity=False).hexdigest()
    path = tmp.with_name(re.sub(r"-[0-9a-f]{20,}\.jar$", "-" + digest + ".jar", jar.name))
    if path == tmp:
        raise ValueError(f"Expected a content-labelled Compose JAR: {jar.name}")
    with ZipFile(jar) as src, ZipFile(tmp) as dst:
        for name in src.namelist():
            if name.endswith(".class") and name[:-6] not in keep:
                continue
            if src.read(name) != dst.read(name):
                raise ValueError(f"Changed library entry: {name}")
    tmp.rename(path)
    return path


def prepare(app: Path, destination: Path):
    """Stage both replacement JARs and the matching launcher configuration before touching the image."""
    libraries, keep = selection(sorted(app.rglob("*.jar")))
    if any(jar.parent != app for jar in libraries):
        raise ValueError("Expected icon libraries beside the launcher configuration")
    config = (app / "SquigMatch.cfg").read_bytes()
    stats = {}
    for jar, names in libraries.items():
        if config.count(jar.name.encode()) != 1:
            raise ValueError(f"Expected exactly one launcher entry for {jar.name}")
        new = subset(jar, destination, keep)
        config = config.replace(jar.name.encode(), new.name.encode())
        stats[jar_name(jar)] = dict(before=jar.stat().st_size, after=new.stat().st_size,
                                    classes=len(names), retained=len(names & keep))
    (destination / "SquigMatch.cfg").write_bytes(config)
    report = {"libraries": stats, "icons": sorted(n.replace("/", ".") for n in keep if VECTOR.fullmatch(n))}
    return set(libraries), report


def verify_mode(image: Path, full: bool) -> None:
    """Reject missing libraries and stale outputs from the opposite build mode."""
    found = []
    for jar in (image / "app").glob("material-icons-*.jar"):
        with ZipFile(jar) as src:
            if (CHANGE in src.namelist()) == full:
                raise ValueError(f"Wrong Material icon build mode: {jar.name}")
        found.append(jar_name(jar))
    if sorted(found) != sorted(LIBS):
        raise ValueError("Expected exactly one core and one extended Material icon library")


def trim_build() -> dict:
    """Gradle post-processing. Only operate on the generated image, never the input dependencies."""
    app = GRADLE_DIST_OUT / "app"
    with tempfile.TemporaryDirectory(dir=GRADLE_DIST_OUT.parent) as td:
        stage = Path(td)
        originals, report = prepare(app, stage)
        # Keep the complete original set recoverable until all three files have been installed.
        replacements = list(stage.iterdir())
        with ExitStack() as rollback:
            for file in sorted(originals | {app / "SquigMatch.cfg"}):
                saved = file.rename(stage / ("original-" + file.name))
                rollback.callback(saved.rename, file)
            for file in replacements:
                installed = file.rename(app / file.name)
                rollback.callback(installed.rename, file)
            verify_mode(GRADLE_DIST_OUT, full=False)
            rollback.pop_all()
        return report


def trim(source: Path, output: Path) -> dict:
    source, output = source.resolve(), output.resolve()
    if output.exists() or source in output.parents:
        raise ValueError("Choose a new output folder outside the input image")
    check_notices(source)
    app = source / "app"
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as td:
        image = Path(td) / "image"
        (image / "app").mkdir(parents=True)
        libs, report = prepare(app, image / "app")
        omit = [jar.name for jar in libs] + ["SquigMatch.cfg"]
        shutil.copytree(source, image, dirs_exist_ok=True, ignore=lambda path, names: omit if Path(path) == app else [])
        check_notices(image)
        image.rename(output)
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, nargs="?")
    parser.add_argument("--app", type=Path, default=GRADLE_DIST_OUT)
    parser.add_argument("--gradle-image", action="store_true", help="finish the standard Gradle image in place")
    args = parser.parse_args()
    if args.gradle_image:
        if args.output or args.app != GRADLE_DIST_OUT:
            parser.error("--gradle-image only operates on the standard build output")
        result = trim_build()
        print(f"Windows image: kept {len(result['icons'])} Material icons")
    elif args.output:
        print(json.dumps(trim(args.app, args.output), indent=2))
    else:
        parser.error("specify a new output folder")
