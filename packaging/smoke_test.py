"""Smoke-test the files produced by packaging/build.py before they are released.

    python packaging/smoke_test.py [dist-folder]
    python packaging/smoke_test.py --headless-cli [dist-folder]  (script and standalone console build only)

Checks, without touching the network or your settings:
  * SquigMatch.py runs from a folder that contains nothing else, reports the right version and fits an EQ
  * squigmatch-cli.exe does the same and produces exactly the same EQ as the script
  * SquigMatch.exe starts, builds its window, loads an index and has working audio libraries
"""
from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))


def run(cmd, env, cwd=None, timeout=300):
    return subprocess.run([str(c) for c in cmd], capture_output=True, text=True, encoding="utf-8", errors="replace",
                          env=env, cwd=cwd, timeout=timeout)


def write_fixtures(folder: Path):
    """Two synthetic measurements whose difference is a known 3-filter EQ, and a fake cached index."""
    from squigmatch import dsp, squig
    from squigmatch.dsp import PEQFilter
    from tests.util import fr_text, iem_like_curve

    src = iem_like_curve(1)
    tgt = src + dsp.cascade_db([PEQFilter("LSC", 100, 4, 0.7), PEQFilter("PK", 2500, -3, 1.2), PEQFilter("PK", 5000, 2, 3)])
    (folder / "source.txt").write_text(fr_text(dsp.FREQ_GRID, src), encoding="utf-8")
    (folder / "target.txt").write_text(fr_text(dsp.FREQ_GRID, tgt), encoding="utf-8")

    home = folder / "home"
    home.mkdir()
    entries = [{"model": f"Test IEM {i}", "brand": "Test", "short": f"IEM {i}", "reviewer": "Smoke", "rig": "711",
                "kind": squig.KIND_IEM, "base_url": "https://example.invalid/data/",
                "variants": [{"name": squig.DEFAULT_VARIANT, "file": f"Test IEM {i}"}],
                "label": f"Test IEM {i}  —  [Smoke | 711]"} for i in range(60)]
    (home / squig.index_cache_path(squig.KIND_IEM).name).write_text(json.dumps(entries), encoding="utf-8")
    return home


def main(argv=None) -> int:
    argv = sys.argv[1:] if argv is None else argv
    headless = argv[:1] == ["--headless-cli"]
    if headless:
        argv = argv[1:]
    dist = Path(argv[0] if argv else ROOT / "dist").resolve()
    from squigmatch import __version__

    failures = []

    def expect(ok, what, detail=""):
        print(("  ok    " if ok else "  FAIL  ") + what, flush=True)
        if not ok:
            failures.append(what)
            if detail:
                print("        " + detail.strip().replace("\n", "\n        ")[-1500:], flush=True)

    with tempfile.TemporaryDirectory(prefix="squigmatch-smoke-", ignore_cleanup_errors=True) as tmp_name:
        tmp = Path(tmp_name)
        home = write_fixtures(tmp)
        env = {k: v for k, v in os.environ.items() if k != "PYTHONPATH"}
        env.update(SQUIGMATCH_HOME=str(home), QT_QPA_PLATFORM="offscreen", PYTHONIOENCODING="utf-8")
        match = ["match", "--src-file", tmp / "source.txt", "--tgt-file", tmp / "target.txt", "--bands", "6"]

        print(f"SquigMatch.py ({dist / 'SquigMatch.py'})")
        alone = tmp / "alone"
        alone.mkdir()
        shutil.copy(dist / "SquigMatch.py", alone / "SquigMatch.py")
        r = run([sys.executable, "SquigMatch.py", "--version"], env, cwd=alone)
        expect(r.returncode == 0 and r.stdout.strip() == __version__, f"reports version {__version__}", r.stdout + r.stderr)
        script = run([sys.executable, "SquigMatch.py", *match], env, cwd=alone)
        expect(script.returncode == 0 and "Filter 1:" in script.stdout, "fits an EQ from local files", script.stderr)

        if sys.platform != "win32":
            print("Not on Windows: skipping the exe checks.")
            return 1 if failures else 0

        cli = dist / ("squigmatch-cli-headless.exe" if headless else "squigmatch-cli.exe")
        print(f"{cli.name} ({cli})")
        r = run([cli, "--version"], env)
        expect(r.returncode == 0 and r.stdout.strip() == __version__, f"reports version {__version__}", r.stdout + r.stderr)
        r = run([cli, "devices"], env)
        expect(r.returncode == 0 and "Equalizer APO" in r.stdout, "lists device profiles", r.stdout + r.stderr)
        exe = run([cli, *match], env)
        expect(exe.returncode == 0 and "Filter 1:" in exe.stdout, "fits an EQ from local files", exe.stderr)
        expect(exe.stdout == script.stdout, "produces exactly the same EQ as SquigMatch.py",
               f"--- exe ---\n{exe.stdout}\n--- script ---\n{script.stdout}")

        if headless:
            from PyInstaller.archive.readers import CArchiveReader
            from check_bundle import archive_modules

            names = list(CArchiveReader(str(cli)).toc) + archive_modules(cli)
            forbidden = ("pyqt", "pyside", "pyqtgraph", "squigmatch.ui", "qt6", "qt5")
            qt = [n for n in names if n.lower().replace("\\", ".").replace("/", ".").startswith(forbidden)]
            expect(not qt, "contains no Qt libraries or legacy UI", str(qt))
            return 1 if failures else 0

        from squigmatch import audio
        from squigmatch.hwpeq.registry import FAMILY_MODULES
        gui = dist / "SquigMatch.exe"
        print(f"SquigMatch.exe ({gui})")
        report_file = tmp / "self-test.json"
        try:
            r = run([gui, "--self-test", report_file], env, timeout=180)
            report = json.loads(report_file.read_text(encoding="utf-8")) if report_file.exists() else {}
        except subprocess.TimeoutExpired:
            r, report = None, {}
        expect(r is not None and r.returncode == 0 and report.get("ok") is True, "starts, builds its window and loads an index",
               f"exit code {getattr(r, 'returncode', 'timeout')}, report {report}")
        expect(report.get("version") == __version__, f"is version {__version__}", str(report))
        expect(report.get("tabs") == ["IEMs", "Headphones", "Compare", "EQ editor", "Device EQ"], "has the IEMs, Headphones, Compare, EQ editor and Device EQ tabs",
               str(report))
        expect(report.get("device_families") == list(FAMILY_MODULES), "bundles every Device EQ family",
               str(report))
        expect(report.get("iems") == 60, "read the cached index (no network needed)", str(report))
        expect(report.get("colour_presets", 0) > 0, "bundles the colour presets (squigmatch/data/themes.json)", str(report))
        expect(report.get("glass_values") is True, "bundles the Glass values (squigmatch/data/styles.json)", str(report))
        if audio.AUDIO_AVAILABLE:
            expect(report.get("audio") is True, "bundles working audio libraries", str(report))
        expect(not (home / "error.log").exists(), "logged no errors",
               (home / "error.log").read_text(encoding="utf-8", errors="replace") if (home / "error.log").exists() else "")

    print(f"\n{'FAILED: ' + '; '.join(failures) if failures else 'All smoke tests passed.'}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
