"""Local backup of SquigMatch: code (every branch, full history), progress notes, design files and a transition log.

Usage:  py -3.10 tools/backup_local.py [--dest "C:/Users/Freddie/Documents/SquigMatch Backups"] [--builds]

Each run makes one folder  <dest>/<YYYY-MM-DD_HHMM>_<branch>-<sha>/  laid out as:

  README.md                      what is in this backup, the state at the time, how to restore
  01-code/
    squigmatch-all-branches.bundle   git bundle of EVERY branch and tag (full history, includes agent branches)
    source-<branch>.zip              plain source of the current branch (no git needed to read it)
    uncommitted.patch                changes not yet committed (empty if clean)
    untracked-files.zip              new files not yet committed (ignored files excluded)
  02-progress/
    next.md, plans/, CHANGELOG.md, README.md      hand-off notes, plans and release notes as of this backup
    claude-memory/                               Claude's memory notes for this project
  03-design/                     .design (user-supplied design references, git-ignored)
  04-builds/                     only with --builds: the latest local build in dist/new
  05-logs/
    TRANSITIONS.md               every commit on every branch in time order, releases, merges, branch heads,
                                 worktrees, remotes, and the reflog (every checkout/merge/commit/reset)
  MANIFEST.sha256                checksum of every file in the backup

<dest>/INDEX.md gets one line per backup.

Never copied: the signing keys (C:/Users/Freddie/.squigmatch-signing), bundle_*.txt, build caches, worktrees' build output.
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
MEMORY = Path.home() / ".claude/projects/C--Users-Freddie-Documents-Claude-Squig/memory"
DEFAULT_DEST = Path.home() / "Documents" / "SquigMatch Backups"


def git(*args: str, check: bool = True) -> str:
    r = subprocess.run(["git", "-C", str(REPO), *args], capture_output=True, text=True, encoding="utf-8",
                       errors="replace")
    if check and r.returncode != 0:
        raise SystemExit(f"git {' '.join(args)} failed:\n{r.stderr}")
    return r.stdout


def section(title: str, body: str) -> str:
    return f"## {title}\n\n```\n{body.rstrip()}\n```\n\n"


def transitions() -> str:
    out = ["# Transition log", "",
           f"Generated {dt.datetime.now():%Y-%m-%d %H:%M} from `{REPO}`.", "",
           "Read top to bottom for the history. Branch names in (brackets) show where each commit sits now.", ""]
    out.append(section("Remotes (where pushes go)", git("remote", "-v")))
    out.append(section("Branch heads (local and remote), newest first",
                       git("for-each-ref", "--sort=-committerdate",
                           "--format=%(committerdate:iso)  %(refname:short)  %(objectname:short)  %(subject)",
                           "refs/heads", "refs/remotes")))
    out.append(section("Branches not yet merged into beta",
                       git("branch", "--no-merged", "beta", check=False) or "(none)"))
    out.append(section("Releases (tags), newest first",
                       git("for-each-ref", "--sort=-creatordate",
                           "--format=%(creatordate:iso)  %(refname:short)  %(subject)", "refs/tags")))
    out.append(section("Worktrees", git("worktree", "list")))
    out.append(section("Merges into beta (first-parent), newest first",
                       git("log", "beta", "--first-parent", "--merges", "--date=iso",
                           "--format=%ad  %h  %s")))
    out.append(section("Every commit on every branch, in time order (oldest first)",
                       git("log", "--all", "--reverse", "--date-order", "--date=iso",
                           "--format=%ad  %h  %an  %s%d")))
    out.append(section("Reflog of HEAD (every checkout, commit, merge, reset), newest first",
                       git("reflog", "--date=iso", "-n", "500")))
    return "\n".join(out)


def zip_paths(zpath: Path, root: Path, rel_paths) -> int:
    n = 0
    with zipfile.ZipFile(zpath, "w", zipfile.ZIP_DEFLATED) as z:
        for rel in rel_paths:
            p = root / rel
            if p.is_file():
                z.write(p, rel)
                n += 1
    return n


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--dest", type=Path, default=DEFAULT_DEST)
    ap.add_argument("--builds", action="store_true", help="also copy dist/new (the latest local build, ~170 MB)")
    a = ap.parse_args()

    branch = git("rev-parse", "--abbrev-ref", "HEAD").strip()
    sha = git("rev-parse", "--short", "HEAD").strip()
    stamp = dt.datetime.now()
    out = a.dest / f"{stamp:%Y-%m-%d_%H%M}_{branch}-{sha}"
    if out.exists():
        raise SystemExit(f"{out} already exists")
    code, prog, design, builds, logs = (out / d for d in ("01-code", "02-progress", "03-design", "04-builds",
                                                          "05-logs"))
    for d in (code, prog, logs):
        d.mkdir(parents=True)

    # 01 code
    bundle = code / "squigmatch-all-branches.bundle"
    git("bundle", "create", str(bundle), "--all")
    git("bundle", "verify", str(bundle))
    git("archive", "--format=zip", "-o", str(code / f"source-{branch}.zip"), "HEAD")
    (code / "uncommitted.patch").write_text(git("diff", "HEAD"), encoding="utf-8")
    untracked = [p for p in git("ls-files", "--others", "--exclude-standard").splitlines() if p]
    n_untracked = zip_paths(code / "untracked-files.zip", REPO, untracked)

    # 02 progress
    for name in ("CHANGELOG.md", "README.md"):
        if (REPO / name).exists():
            shutil.copy2(REPO / name, prog / name)
    shutil.copytree(REPO / "docs" / "plans", prog / "plans")
    if (REPO / "docs/plans/next.md").exists():
        shutil.copy2(REPO / "docs/plans/next.md", prog / "next.md")
    if MEMORY.exists():
        shutil.copytree(MEMORY, prog / "claude-memory")

    # 03 design, 04 builds
    if (REPO / ".design").exists():
        shutil.copytree(REPO / ".design", design)
    if a.builds and (REPO / "dist/new").exists():
        shutil.copytree(REPO / "dist/new", builds)

    # 05 logs
    (logs / "TRANSITIONS.md").write_text(transitions(), encoding="utf-8")

    # README
    status = git("status", "--short")
    unmerged = git("branch", "--no-merged", "beta", check=False).strip() or "(none)"
    readme = f"""# SquigMatch backup, {stamp:%Y-%m-%d %H:%M}

Taken from `{REPO}` on branch **{branch}** at commit **{sha}** ({git('log', '-1', '--format=%s').strip()}).

## What is where
| Folder | Contents |
|---|---|
| `01-code/squigmatch-all-branches.bundle` | The whole git repository: every branch (including unmerged agent branches), every tag, full history |
| `01-code/source-{branch}.zip` | Plain source of `{branch}` at {sha}, readable without git |
| `01-code/uncommitted.patch` | Uncommitted changes at backup time ({'none' if not status.strip() else 'see below'}) |
| `01-code/untracked-files.zip` | {n_untracked} new, not-yet-committed files |
| `02-progress/next.md` | **Start here:** the hand-off notes (what's done, what's in flight, what to do next) |
| `02-progress/plans/` | All plan and research documents |
| `02-progress/CHANGELOG.md`, `README.md` | Release notes and the project README |
| `02-progress/claude-memory/` | Claude's memory notes for this project |
| `03-design/` | Design reference images (git-ignored in the repo) |
| `04-builds/` | {'Latest local build (dist/new)' if a.builds else 'Not included (run with --builds)'} |
| `05-logs/TRANSITIONS.md` | Every commit, merge, release, branch head, worktree, remote and reflog entry |
| `MANIFEST.sha256` | Checksums of every file here |

## State at backup time
Uncommitted changes:
```
{status.strip() or '(clean)'}
```
Branches not yet merged into beta:
```
{unmerged}
```
Remotes:
```
{git('remote', '-v').strip()}
```

## How to restore
```
git clone "01-code/squigmatch-all-branches.bundle" SquigMatch
cd SquigMatch
git branch -a                                     # every branch is there under origin/
git checkout -b beta origin/beta                  # then any agent branch the same way
git remote set-url origin https://github.com/3nz0fred/squigmatch-src.git   # the private source repo
git apply ../01-code/uncommitted.patch            # if it isn't empty
```
Unzip `untracked-files.zip` into the clone, copy `03-design/` back to `.design/`, and copy
`02-progress/claude-memory/` to `%USERPROFILE%/.claude/projects/C--Users-Freddie-Documents-Claude-Squig/memory/`.

## Not included on purpose
- The release signing keys in `C:/Users/Freddie/.squigmatch-signing/`. Back those up separately, offline,
  and never regenerate them (installed apps only trust updates signed with them).
- `bundle_*.txt`, build caches and worktree build output.
"""
    (out / "README.md").write_text(readme, encoding="utf-8")

    # manifest
    lines = []
    for p in sorted(out.rglob("*")):
        if p.is_file():
            lines.append(f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.relative_to(out).as_posix()}")
    (out / "MANIFEST.sha256").write_bytes(("\n".join(lines) + "\n").encode("utf-8"))  # LF, for sha256sum -c

    size = sum(p.stat().st_size for p in out.rglob("*") if p.is_file())
    index = a.dest / "INDEX.md"
    if not index.exists():
        index.write_text("# SquigMatch backups\n\n| When | Folder | Branch | Commit | Size |\n|---|---|---|---|---|\n",
                         encoding="utf-8")
    with index.open("a", encoding="utf-8") as f:
        f.write(f"| {stamp:%Y-%m-%d %H:%M} | `{out.name}` | {branch} | {sha} | {size / 1e6:.1f} MB |\n")
    print(f"Backup written to {out} ({size / 1e6:.1f} MB, {len(lines)} files)")


if __name__ == "__main__":
    sys.exit(main())
