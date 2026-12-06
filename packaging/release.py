"""Release helper: keeps the version number, CHANGELOG.md and git tags in step.

    python packaging/release.py cut 7.2.0           bump the version, date the changelog, commit and tag
    python packaging/release.py cut 7.2.0 --push    ...and push; GitHub then builds the exes and publishes the release
    python packaging/release.py cut 7.2.0 --dry-run show what would happen, change nothing
    python packaging/release.py cut 8.2.0-beta.1 --push   a beta: cut from the beta branch, published as a pre-release
    python packaging/release.py check [--tag v7.2.0]   verify version, changelog (and tag) agree   (used by CI)
    python packaging/release.py notes 7.2.0         print that version's changelog section          (used by CI)

Two channels. Stable releases (7.2.0) are cut from `main`; betas (8.2.0-beta.1) are cut from `beta`, and
`cut` refuses the wrong combination. A release pushes the branch it was cut from, plus its tag.

Day to day: describe each change under "## [Unreleased]" in CHANGELOG.md as you make it. When you want a
release, run `cut` with the new number. The version lives in exactly one place: squigmatch/__init__.py.
"""
from __future__ import annotations

import argparse
import datetime
import os
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPO_URL = "https://github.com/3nz0fred/squigmatch"          # public: releases only (exe, installer, apk), no source
SOURCE_URL = "https://github.com/3nz0fred/squigmatch-src"    # private: the source; its Actions build the releases
VERSION_FILE = Path("squigmatch") / "__init__.py"
PYPROJECT_FILE = Path("pyproject.toml")  # kept in step too if a pyproject.toml is ever added (optional)
CHANGELOG_FILE = Path("CHANGELOG.md")
UNRELEASED = "Unreleased"

_VERSION_RE = re.compile(r'^__version__ = "([^"]*)"[ \t]*$', re.M)
_PYPROJECT_VERSION_RE = re.compile(r'^version = "([^"]*)"[ \t]*$', re.M)  # the first one
_HEADING_RE = re.compile(r"^## \[([^\]]+)\](?: - (\d{4}-\d{2}-\d{2}))?[ \t]*$", re.M)
_LINK_RE = re.compile(r"^\[[^\]]+\]: \S+[ \t]*$", re.M)
_SEMVER_RE = re.compile(r"^(\d+)\.(\d+)\.(\d+)(?:-beta\.([1-9]\d*))?$")
STABLE_BRANCH = "main"
BETA_BRANCH = "beta"


class ReleaseError(Exception):
    """A problem the person running the release can fix; shown without a traceback."""


# ------------------------------------------------------------------------------------------
# Pure text helpers (unit tested in tests/test_release.py)
# ------------------------------------------------------------------------------------------

def parse_version(version: str) -> tuple:
    """A sort key (major, minor, patch, pre) for '7.2.0' or '8.2.0-beta.1'.

    A beta sorts before its stable release (pre = (0, N)) and stable versions use pre = (1,), so
    8.2.0-beta.1 < 8.2.0-beta.2 < 8.2.0 < 8.2.1, and 8.1.0 < 8.2.0-beta.1.
    """
    m = _SEMVER_RE.match(version.strip())
    if not m:
        raise ReleaseError(f"'{version}' is not a version number like 7.2.0 or 8.2.0-beta.1")
    major, minor, patch, beta = m.groups()
    pre = (1,) if beta is None else (0, int(beta))
    return (int(major), int(minor), int(patch), pre)


def is_beta(version: str) -> bool:
    if not _SEMVER_RE.match(version.strip()):
        raise ReleaseError(f"'{version}' is not a version number like 7.2.0 or 8.2.0-beta.1")
    return parse_version(version)[3][0] == 0


def read_version(init_text: str) -> str:
    m = _VERSION_RE.search(init_text)
    if not m:
        raise ReleaseError(f'no line of the form __version__ = "x.y.z" in {VERSION_FILE.as_posix()}')
    return m.group(1)


def set_version(init_text: str, version: str) -> str:
    new, n = _VERSION_RE.subn(f'__version__ = "{version}"', init_text)
    if n != 1:
        raise ReleaseError(f"expected exactly one __version__ line in {VERSION_FILE.as_posix()}, found {n}")
    return new


def read_pyproject_version(text: str) -> str:
    m = _PYPROJECT_VERSION_RE.search(text)
    if not m:
        raise ReleaseError(f'no line of the form version = "x.y.z" in {PYPROJECT_FILE.as_posix()}')
    return m.group(1)


def set_pyproject_version(text: str, version: str) -> str:
    read_pyproject_version(text)
    return _PYPROJECT_VERSION_RE.sub(f'version = "{version}"', text, count=1)


def sections(changelog: str) -> list:
    """[(name, date or None, body)] for each '## [name]' heading, in file order. Link definitions are not body."""
    heads = list(_HEADING_RE.finditer(changelog))
    out = []
    for i, m in enumerate(heads):
        end = heads[i + 1].start() if i + 1 < len(heads) else len(changelog)
        body = _LINK_RE.sub("", changelog[m.end():end]).strip()
        out.append((m.group(1), m.group(2), body))
    return out


def latest_release(changelog: str):
    for name, _date, _body in sections(changelog):
        if name != UNRELEASED:
            return name
    return None


def notes_for(changelog: str, version: str) -> str:
    for name, _date, body in sections(changelog):
        if name == version:
            if not body:
                raise ReleaseError(f"the changelog section for {version} is empty")
            return body
    raise ReleaseError(f"CHANGELOG.md has no section '## [{version}]'")


def cut(changelog: str, version: str, date: str, repo_url: str = REPO_URL) -> str:
    """Rename [Unreleased] to [version] - date, start a fresh empty [Unreleased], refresh the link list."""
    parse_version(version)
    by_name = {name: body for name, _d, body in sections(changelog)}
    if UNRELEASED not in by_name:
        raise ReleaseError("CHANGELOG.md has no '## [Unreleased]' section")
    if not by_name[UNRELEASED]:
        raise ReleaseError("nothing to release: describe the changes under '## [Unreleased]' in CHANGELOG.md first")
    if version in by_name:
        raise ReleaseError(f"CHANGELOG.md already has a section for {version}")

    head = next(m for m in _HEADING_RE.finditer(changelog) if m.group(1) == UNRELEASED)
    text = changelog[:head.start()] + f"## [{UNRELEASED}]\n\n## [{version}] - {date}" + changelog[head.end():]

    unreleased_link = f"[{UNRELEASED}]: {repo_url}/releases"   # the public repo has no source to compare
    version_link = f"[{version}]: {repo_url}/releases/tag/v{version}"
    link = re.search(rf"^\[{UNRELEASED}\]: \S+[ \t]*$", text, re.M)
    if link:
        text = text[:link.start()] + unreleased_link + "\n" + version_link + text[link.end():]
    else:
        text = text.rstrip("\n") + f"\n\n{unreleased_link}\n{version_link}\n"
    return text


# ------------------------------------------------------------------------------------------
# Commands
# ------------------------------------------------------------------------------------------

def _read(root: Path, rel: Path) -> str:
    return (root / rel).read_text(encoding="utf-8")


def _write(root: Path, rel: Path, text: str):
    with open(root / rel, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def _git(root: Path, *args: str) -> str:
    r = subprocess.run(["git", *args], cwd=root, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if r.returncode != 0:
        raise ReleaseError(f"git {' '.join(args)} failed:\n{(r.stderr or r.stdout).strip()}")
    return r.stdout.strip()


def check(root: Path = ROOT, tag: str | None = None) -> str:
    """The app version must equal the newest released version in the changelog (and the tag, if given)."""
    version = read_version(_read(root, VERSION_FILE))
    parse_version(version)
    newest = latest_release(_read(root, CHANGELOG_FILE))
    if newest != version:
        raise ReleaseError(f"version mismatch: {VERSION_FILE.as_posix()} says {version} but the newest release in "
                           f"CHANGELOG.md is {newest}. Use `python packaging/release.py cut <version>` to release.")
    if (root / PYPROJECT_FILE).exists():
        android = read_pyproject_version(_read(root, PYPROJECT_FILE))
        if android != version:
            raise ReleaseError(f"version mismatch: {PYPROJECT_FILE.as_posix()} (the Android app) says {android} but "
                               f"{VERSION_FILE.as_posix()} says {version}")
    if tag is not None and tag != f"v{version}":
        raise ReleaseError(f"tag {tag} does not match the app version {version} (expected v{version})")
    return version


def run_tests(root: Path) -> None:
    env = {**os.environ, "QT_QPA_PLATFORM": "offscreen"}
    r = subprocess.run([sys.executable, "-m", "unittest", "discover", "-s", "tests", "-t", "."], cwd=root, env=env)
    if r.returncode != 0:
        raise ReleaseError("the tests failed; nothing was changed")


def cut_release(version: str, root: Path = ROOT, push: bool = False, skip_tests: bool = False,
                dry_run: bool = False, today: str | None = None, say=print) -> str:
    current = read_version(_read(root, VERSION_FILE))
    latest = latest_release(_read(root, CHANGELOG_FILE))  # may be a beta section
    last = max((v for v in (current, latest) if v), key=parse_version)
    if parse_version(version) <= parse_version(last):
        raise ReleaseError(f"{version} is not newer than the last release, {last}")
    branch = _git(root, "rev-parse", "--abbrev-ref", "HEAD")
    beta = is_beta(version)
    if branch == STABLE_BRANCH and beta:
        raise ReleaseError(f"{version} is a beta: beta versions are cut from '{BETA_BRANCH}', not '{STABLE_BRANCH}'")
    if branch == BETA_BRANCH and not beta:
        raise ReleaseError(f"{version} is a stable version: stable releases are cut from {STABLE_BRANCH}, not '{BETA_BRANCH}'")
    if branch not in (STABLE_BRANCH, BETA_BRANCH):
        raise ReleaseError(f"releases are cut from '{STABLE_BRANCH}' (stable) or '{BETA_BRANCH}' (betas), "
                           f"but you are on '{branch}'")
    push_cmd = f"git push --atomic origin {branch} v{version}"
    dirty = _git(root, "status", "--porcelain")
    if dirty:
        raise ReleaseError("commit or discard your changes first; uncommitted files:\n" + dirty)
    tag = f"v{version}"
    if _git(root, "tag", "--list", tag):
        raise ReleaseError(f"the tag {tag} already exists")
    date = today or datetime.date.today().isoformat()
    new_changelog = cut(_read(root, CHANGELOG_FILE), version, date)
    new_init = set_version(_read(root, VERSION_FILE), version)

    if not skip_tests:
        say("Running the tests...")
        run_tests(root)
    if dry_run:
        say(f"Dry run: would release {last} -> {version} dated {date} from '{branch}', commit 'Release {version}' "
            f"and tag {tag}" + (", then push." if push else "."))
        return tag

    _write(root, CHANGELOG_FILE, new_changelog)
    _write(root, VERSION_FILE, new_init)
    changed = [VERSION_FILE.as_posix(), CHANGELOG_FILE.as_posix()]
    if (root / PYPROJECT_FILE).exists():
        _write(root, PYPROJECT_FILE, set_pyproject_version(_read(root, PYPROJECT_FILE), version))
        changed.append(PYPROJECT_FILE.as_posix())
    _git(root, "add", *changed)
    _git(root, "commit", "-m", f"Release {version}")
    _git(root, "tag", "-a", tag, "-m", f"SquigMatch {version}")
    say(f"Committed 'Release {version}' and created the tag {tag}.")
    if push:
        _git(root, "push", "--atomic", "origin", branch, tag)
        say(f"Pushed. GitHub is now building the release: {SOURCE_URL}/actions (published on {REPO_URL}/releases)")
    else:
        say(f"To publish it, run:  {push_cmd}")
    return tag


def main(argv=None) -> int:
    for stream in (sys.stdout, sys.stderr):  # changelog text has characters cp1252 pipes can't encode
        try:
            stream.reconfigure(encoding="utf-8")
        except (AttributeError, ValueError):
            pass
    ap = argparse.ArgumentParser(prog="python packaging/release.py", description=__doc__.split("\n\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("cut", help="bump the version, date the changelog, commit and tag")
    c.add_argument("version", help="the new version, e.g. 7.2.0 (from main) or 8.2.0-beta.1 (from beta)")
    c.add_argument("--push", action="store_true", help="also push the commit and tag (publishes the release)")
    c.add_argument("--skip-tests", action="store_true")
    c.add_argument("--dry-run", action="store_true", help="check everything but change nothing")
    k = sub.add_parser("check", help="verify the version, the changelog and (optionally) a tag agree")
    k.add_argument("--tag")
    n = sub.add_parser("notes", help="print the changelog section of a version")
    n.add_argument("version")
    a = ap.parse_args(argv)
    try:
        if a.cmd == "cut":
            cut_release(a.version, push=a.push, skip_tests=a.skip_tests, dry_run=a.dry_run)
        elif a.cmd == "check":
            print(f"OK: version {check(tag=a.tag)} matches the changelog" + (f" and the tag {a.tag}" if a.tag else ""))
        else:
            print(notes_for(_read(ROOT, CHANGELOG_FILE), a.version))
    except ReleaseError as e:
        print(f"Error: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
