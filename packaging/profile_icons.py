"""Compare two otherwise identical Windows Compose images using only synthetic data."""
import argparse
import csv
import hashlib
from pathlib import Path
from statistics import median
import tempfile

import profile_windows as profile
from trim_preview_icons import LIBS, jar_name, verify_mode


def fingerprint(folder, reduced):
    files = {}
    verify_mode(folder, full=not reduced)
    for path in folder.rglob("*"):
        if not path.is_file():
            continue
        name = path.relative_to(folder).as_posix()
        if path.suffix == ".jar" and jar_name(path) in LIBS:
            continue
        elif name == "app/SquigMatch.cfg":
            lines = path.read_bytes().splitlines()
            files[name] = [line for line in lines if not line.startswith(b"app.classpath=$APPDIR\\material-icons-")]
        else:
            files[name] = hashlib.sha256(path.read_bytes()).digest()
    return files


def compare(full, reduced, output, pairs, idle_pairs):
    folders = {"full": full.resolve(), "reduced": reduced.resolve()}
    if fingerprint(full, False) != fingerprint(reduced, True):
        raise ValueError("The two images differ outside the icon libraries")
    rows = []
    with output.open("x", encoding="utf-8", newline="") as stream:
        for pair in range(pairs + 1):
            # Exclude a warm-up pair. Alternate which build starts first.
            seconds = 25 if pair > pairs - idle_pairs else 8
            order = ("full", "reduced") if pair % 2 else ("reduced", "full")
            for position, name in enumerate(order, 1):
                with tempfile.TemporaryDirectory(prefix="squigmatch-icons-") as tmp:
                    home = Path(tmp)
                    profile.synthetic(home)
                    (home / "settings.json").write_text('{"squigmatch_settings":{"check_updates_on_start":false}}')
                    (home / "ui.json").write_text('{"check_updates":false}')
                    metrics = profile.run(folders[name], "Compose", home, idle_seconds=seconds)
                row = dict(pair=pair, position=position, variant=name, **metrics)
                if not rows:
                    keys = list(row) + ["ws25", "private25", "worker_ws25"]
                    writer = csv.DictWriter(stream, fieldnames=keys)
                    writer.writeheader()
                writer.writerow(row)
                stream.flush()
                rows.append(row)
                print(pair, name, row["ready"], row["private8"], flush=True)
    for key in ("frame", "ready", "ws8", "private8", "peak_ws", "peak_private", "ws25", "private25"):
        by_pair = {}
        for row in rows:
            if row["pair"] and key in row:
                by_pair.setdefault(row["pair"], {})[row["variant"]] = row[key]
        if by_pair:
            changes = [p["reduced"] - p["full"] for p in by_pair.values()]
            print(key, "medians", *(median(p[v] for p in by_pair.values()) for v in folders),
                  "paired delta", round(median(changes), 2), "lower", sum(d < 0 for d in changes), "/", len(changes))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("full", type=Path)
    parser.add_argument("reduced", type=Path)
    parser.add_argument("csv", type=Path)
    parser.add_argument("--pairs", type=int, default=12)
    parser.add_argument("--idle-pairs", type=int, default=4)
    args = parser.parse_args()
    if not 0 <= args.idle_pairs < args.pairs or args.pairs % 2 or args.idle_pairs % 2:
        parser.error("Use even counts, with fewer idle pairs than total pairs")
    compare(args.full, args.reduced, args.csv, args.pairs, args.idle_pairs)
