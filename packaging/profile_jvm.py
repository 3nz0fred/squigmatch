"""Offline Windows Compose launcher comparisons and repeated chart/fit checks.

Use the same packaged image for all variants. Only a temporary copy's JVM options change.
"""
import argparse
import csv
import re
import shutil
import tempfile
from pathlib import Path

import profile_windows as profile

HEAP = "-Xms32m"
C1 = "-XX:TieredStopAtLevel=1"
OPTIONS = {"original": [], "heap": [HEAP], "compiler": [C1], "both": [HEAP, C1]}


def configure(original, variant):
    lines = original.splitlines()
    for option in (HEAP, C1):
        if "java-options=" + option in lines:
            lines.remove("java-options=" + option)
    if "[JavaOptions]" not in lines or any(line.startswith(("java-options=-Xms", "java-options=-XX:TieredStopAtLevel=")) for line in lines):
        raise ValueError("Expected the standard SquigMatch launcher options")
    return "\n".join(lines + ["java-options=" + opt for opt in OPTIONS[variant]]) + "\n"


def measure(folder, cycles):
    with tempfile.TemporaryDirectory(prefix="squigmatch-test-") as tmp:
        home = Path(tmp)
        profile.synthetic(home)
        (home / "settings.json").write_text('{"squigmatch_settings":{"check_updates_on_start":false}}')
        (home / "ui.json").write_text('{"check_updates":false}')
        options = ["-Xlog:gc:file=gc.log:uptime"]
        samples = []
        if cycles:
            options.append(f"-Dsquigmatch.profileFits={cycles}")
        row = profile.run(folder, "Compose", home, profile.FIT_EQ if cycles else None,
                          jvm_options=options, launch_dir=home,
                          timeout=100 + 35 * cycles if cycles else 45, samples=samples if cycles else None)
        gc = (home / "gc.log").read_text()
        pauses = re.findall(r"\[([\d.]+)s\].*?Pause .*?->(\d+)M\((\d+)M\) ([\d.]+)ms", gc)
        if not pauses:
            raise ValueError("No GC pauses recorded")
        summary = {key: row[key] for key in ("main", "composition", "frame", "engine", "index", "ready")}
        summary.update(max_pause=max(float(p[3]) for p in pauses),
                       max_heap=max(int(p[2]) for p in pauses), last_live=int(pauses[-1][1]))
        if not cycles:
            return [dict(summary, **{key: row[key] for key in ("ws8", "private8", "peak_ws", "peak_private")})]
        result = []
        for i in range(cycles + 1):
            idle = i == cycles
            start = row["idle" if idle else f"start{i}"]
            end = row["settled" if idle else "idle" if i + 1 == cycles else f"start{i + 1}"]
            if not idle and not start < row[f"fitted{i}"] < row[f"edited{i}"] <= end:
                raise ValueError(f"Incomplete fit and edit cycle {i}")
            period = [s for s in samples if start <= s[0] <= end]
            if not period:
                raise ValueError(f"No memory samples between {start} and {end} ms")
            result.append(dict(summary, cycle="idle" if idle else i + 1, end_ms=end,
                               fit_ms=0 if idle else row[f"fitted{i}"] - start,
                               peak_ws=max(s[1] for s in period), peak_private=max(s[2] for s in period),
                               ws=period[-1][1], private=period[-1][2], worker_ws=period[-1][3],
                               frontend_cpu_s=round(period[-1][4] - period[0][4], 3)))
        print(row["fit_digest"], flush=True)
        return result


def compare(source, output, variants, rounds, cycles):
    with tempfile.TemporaryDirectory(prefix="squigmatch-jvm-") as tmp, output.open("x", newline="") as stream:
        folder = Path(tmp) / "Compose"
        shutil.copytree(source, folder)
        config = folder / "app/SquigMatch.cfg"
        original = config.read_text(encoding="utf8")
        writer = None
        for run in range(0 if not cycles else 1, rounds + 1):
            order = variants if run % 2 else variants[::-1]
            for variant in order:
                config.write_text(configure(original, variant), encoding="utf8")
                rows = measure(folder, cycles)
                for row in rows:
                    data = dict(run=run, variant=variant, **row)
                    if writer is None:
                        writer = csv.DictWriter(stream, fieldnames=list(data))
                        writer.writeheader()
                    writer.writerow(data)
                stream.flush()
                print(run, variant, rows[-1], flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("image", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--variants", choices=OPTIONS, nargs="+", default=["original", "both"])
    parser.add_argument("--rounds", type=int, default=6)
    parser.add_argument("--cycles", type=int, default=0, help="fit and edit cycles per launch, or 0 for startup only (exclude warm-up run 0)")
    args = parser.parse_args()
    if not 0 <= args.cycles <= 100 or args.rounds < 1:
        parser.error("Specify 0-100 cycles and at least one round")
    compare(args.image.resolve(), args.output, args.variants, args.rounds, args.cycles)
