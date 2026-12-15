"""Publish a build LOCALLY (no GitHub): one labelled folder per release, for comparing builds side by side.

Usage:  py -3.10 tools/publish_local.py LABEL [--dist dist] [--compare-to PREVIOUS_FOLDER_NAME]

Writes  <Documents>/SquigMatch Local Releases/<LABEL>_<sha>/  containing:
  binaries/          the release files found in --dist (SquigMatch.exe, squigmatch-cli.exe, SquigMatch-Setup.exe,
                     SquigMatch.apk), copied as they are
  source.zip         `git archive` of HEAD (exactly the committed code the binaries were built from)
  README.md, CHANGELOG.md, LICENSE, THIRD_PARTY_NOTICES.md   as of HEAD
  BUILD_INFO.md      commit, branch, version, date, file sizes; refuses to publish with uncommitted changes
  SHA256SUMS         checksum of every file in the folder
  compare/           with --compare-to: code diff (git diff old..new), commit list and a binary size/hash table
The folder index is <root>/INDEX.md. Nothing is signed here (the release keys are only in CI); a locally built APK
is signed with this machine's debug key and won't install over a published one.
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import shutil
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
ROOT = Path.home() / "Documents" / "SquigMatch Local Releases"
FILES = ("SquigMatch-Setup.exe", "SquigMatch.exe", "squigmatch-cli.exe", "SquigMatch.apk")
DOCS = ("README.md", "CHANGELOG.md", "LICENSE", "THIRD_PARTY_NOTICES.md")


def git(*args: str) -> str:
    r = subprocess.run(["git", "-C", str(REPO), *args], capture_output=True, text=True, encoding="utf-8",
                       errors="replace")
    if r.returncode != 0:
        raise SystemExit(f"git {' '.join(args)} failed:\n{r.stderr}")
    return r.stdout


def sha256(p: Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("label")
    ap.add_argument("--dist", type=Path, default=REPO / "dist")
    ap.add_argument("--compare-to", help="folder name of an earlier local release to diff against")
    a = ap.parse_args()

    if git("status", "--porcelain", "--untracked-files=no").strip():
        raise SystemExit("Uncommitted changes: commit first, so the binaries match an exact commit.")
    sha = git("rev-parse", "--short", "HEAD").strip()
    full_sha = git("rev-parse", "HEAD").strip()
    out = ROOT / f"{a.label}_{sha}"
    if out.exists():
        raise SystemExit(f"{out} already exists")
    found = [a.dist / f for f in FILES if (a.dist / f).is_file()]
    if not found:
        raise SystemExit(f"No release files in {a.dist}")
    (out / "binaries").mkdir(parents=True)
    for f in found:
        shutil.copy2(f, out / "binaries" / f.name)
    git("archive", "--format=zip", "-o", str(out / "source.zip"), "HEAD")
    for d in DOCS:
        (out / d).write_bytes(subprocess.run(["git", "-C", str(REPO), "show", f"HEAD:{d}"], capture_output=True,
                                             check=True).stdout)
    version = ""
    for line in git("show", "HEAD:squigmatch/__init__.py").splitlines():
        if line.startswith("__version__"):
            version = line.split("=", 1)[1].strip().strip('"')
    rows = "\n".join(f"| `{p.name}` | {p.stat().st_size / 1e6:.1f} MB | `{sha256(p)[:16]}…` |"
                     for p in sorted((out / "binaries").iterdir()))
    missing = [f for f in FILES if not (a.dist / f).is_file()]
    (out / "BUILD_INFO.md").write_text(f"""# SquigMatch local release: {a.label}

- Version in the code: **{version}**
- Commit: `{full_sha}` on `{git('rev-parse', '--abbrev-ref', 'HEAD').strip()}`
  ({git('log', '-1', '--format=%s').strip()})
- Published locally: {dt.datetime.now():%Y-%m-%d %H:%M}, from `{a.dist}`
- Not included: {', '.join(missing) or 'nothing'}
- Not signed: SHA256SUMS here is plain (no .sig); the APK is signed with this PC's debug key.

| Binary | Size | SHA-256 (start) |
|---|---|---|
{rows}

`source.zip` is `git archive` of the commit above: the exact code these binaries were built from.
""", encoding="utf-8")

    if a.compare_to:
        prev = ROOT / a.compare_to
        if not prev.is_dir():
            raise SystemExit(f"No earlier release folder {prev}")
        old_sha = prev.name.rsplit("_", 1)[-1]
        cmp_dir = out / "compare"
        cmp_dir.mkdir()
        (cmp_dir / "code.diff").write_text(git("diff", f"{old_sha}..{sha}"), encoding="utf-8")
        (cmp_dir / "commits.txt").write_text(git("log", "--format=%h %ad %s", "--date=short", f"{old_sha}..{sha}"),
                                             encoding="utf-8")
        (cmp_dir / "files-changed.txt").write_text(git("diff", "--stat", f"{old_sha}..{sha}"), encoding="utf-8")
        lines = ["| Binary | Before | After | Same bytes? |", "|---|---|---|---|"]
        for f in FILES:
            o, n = prev / "binaries" / f, out / "binaries" / f
            if o.is_file() or n.is_file():
                os_ = f"{o.stat().st_size / 1e6:.1f} MB" if o.is_file() else "-"
                ns = f"{n.stat().st_size / 1e6:.1f} MB" if n.is_file() else "-"
                same = "yes" if o.is_file() and n.is_file() and sha256(o) == sha256(n) else "no"
                lines.append(f"| `{f}` | {os_} | {ns} | {same} |")
        (cmp_dir / "BINARIES.md").write_text(f"# {prev.name} -> {out.name}\n\n" + "\n".join(lines) + "\n",
                                             encoding="utf-8")

    sums = [f"{sha256(p)}  {p.relative_to(out).as_posix()}" for p in sorted(out.rglob("*")) if p.is_file()]
    (out / "SHA256SUMS").write_bytes(("\n".join(sums) + "\n").encode("utf-8"))
    index = ROOT / "INDEX.md"
    if not index.exists():
        index.write_text("# SquigMatch local releases\n\n| When | Folder | Version | Commit |\n|---|---|---|---|\n",
                         encoding="utf-8")
    with index.open("a", encoding="utf-8") as f:
        f.write(f"| {dt.datetime.now():%Y-%m-%d %H:%M} | `{out.name}` | {version} | {sha} |\n")
    print(f"Published locally: {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
