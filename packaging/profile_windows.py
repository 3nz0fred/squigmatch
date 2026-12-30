"""Windows packaged diagnostics. See docs/plans/engine-beta.md for fixtures and timing definitions."""
import argparse
import csv
import ctypes as ct
import hashlib
import json
import math
import os
from pathlib import Path
import shutil
import statistics
import subprocess
import sys
import tempfile
import time
from ctypes import wintypes as wt

import psutil

if not getattr(sys, "frozen", False):
    import check_bundle


def manifest():
    if getattr(sys, "frozen", False):
        return json.loads(Path(__file__).with_name("package-check.json").read_text())
    version = next(line for line in (check_bundle.ROOT / "squigmatch/__init__.py").read_text(encoding="utf8").splitlines()
                   if line.startswith("__version__ ="))
    return dict(version=json.loads(version.split("=", 1)[1]), files=check_bundle.needed_files(),
                modules=check_bundle.import_modules())


def synthetic(home):
    """Generate an offline fixture so the package check needs no private catalogue."""
    base = "http://127.0.0.1:1/"
    rows = []
    for i in range(800):
        name = f"Test {i}"
        rows.append(dict(model=name, brand="Test", short=str(i), reviewer="Test", rig="711",
                         kind="iem", base_url=base, label=name,
                         variants=[dict(name="Default", file=str(i))]))
    (home / "index_v9_iem.json").write_text(json.dumps(rows))
    (home / "index_v9_iem.info.json").write_text('{"answered":1,"total":1}')
    for kind in ("iem", "headphone"):
        (home / f"target_curves_v1_{kind}.json").write_text("[]")
    (home / "index_v9_headphone.json").write_text("[]")
    (home / "measurements").mkdir()
    for i in (743, 786):
        points = []
        for j in range(401):
            hz = 20 * 1000 ** (j / 400)
            db = 80 + (3 if i == 743 else -2) * math.sin(j / 37)
            points.append(f"{hz:.6f}\t{db:.6f}")
        for channel in ("L", "R"):
            url = base + f"{i}%20{channel}.txt"
            key = hashlib.sha1(url.encode()).hexdigest()
            (home / "measurements" / f"{key}.txt").write_text("\n".join(points))


def prepare(seed, home):
    for name in ("index_v9_iem.json", "index_v9_iem.info.json", "index_v9_headphone.json",
                 "target_curves_v1_iem.json", "target_curves_v1_headphone.json"):
        shutil.copyfile(seed / name, home / name)
    (home / "settings.json").write_text('{"squigmatch_settings":{"check_updates_on_start":false}}')
    (home / "ui.json").write_text('{"check_updates":false}')
    shutil.copytree(seed / "measurements", home / "measurements")


def environment(home):
    env = dict(os.environ)
    for key in ("OPENBLAS_NUM_THREADS", "SQUIGMATCH_PACKAGE_TEST", "QT_QPA_PLATFORM",
                "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "PYTHONPATH", "PYTHONHOME"):
        env.pop(key, None)
    env.update(PYINSTALLER_RESET_ENVIRONMENT="1", SQUIGMATCH_NO_DEVICE_SCAN="1", SQUIGMATCH_HOME=str(home),
               SQUIGMATCH_STARTUP_TRACE=str(home / "startup.txt"),
               JAVA_TOOL_OPTIONS=f'"-Dsquigmatch.home={home}"',
               HTTP_PROXY="http://127.0.0.1:1", HTTPS_PROXY="http://127.0.0.1:1",
               ALL_PROXY="http://127.0.0.1:1", NO_PROXY="")
    return env


def imports(folder, home):
    engine = folder / "app/resources/sidecar"
    for name in manifest()['files']:
        if not (engine / "_internal" / name).is_file():
            raise FileNotFoundError(name)
    names = manifest()["modules"]
    done = subprocess.run([engine / "squigmatch-sidecar.exe", "--home", home, "--import-check", *names],
                          cwd=home, env=environment(home), capture_output=True, timeout=60, check=True)
    result = json.loads(done.stdout)
    if result["failed"] or result["sound_started"] or result["checked"] != len(names):
        raise RuntimeError(result)
    return len(names)


user = ct.windll.user32
callback = ct.WINFUNCTYPE(wt.BOOL, wt.HWND, wt.LPARAM)
user.SendMessageTimeoutW.argtypes = (wt.HWND, wt.UINT, wt.WPARAM, wt.LPARAM, wt.UINT, wt.UINT, ct.c_void_p)
user.PostMessageW.argtypes = (wt.HWND, wt.UINT, wt.WPARAM, wt.LPARAM)


def window(pids, qt):
    found = []

    @callback
    def check(hwnd, _):
        pid, box, title = wt.DWORD(), wt.RECT(), ct.create_unicode_buffer(256)
        user.GetWindowThreadProcessId(hwnd, ct.byref(pid))
        if pid.value in pids and user.IsWindowVisible(hwnd):
            user.GetWindowRect(hwnd, ct.byref(box))
            user.GetWindowTextW(hwnd, title, 256)
            if (box.right - box.left >= 750 and box.bottom - box.top >= 510
                    and title.value.startswith("SquigMatch 9." if qt else "SquigMatch")):
                found.append(hwnd)
                return False
        return True

    user.EnumWindows(check, 0)
    return found[0] if found else None


# The EQ of synthetic()'s fit in dB, at every tenth point of the engine's grid from 34 Hz to 13 kHz.
FIT_EQ = [
    -4.38, -5.39, -5.61, -4.91, -3.42, -1.47, 0.6, 2.46, 3.82, 4.39, 4.03, 2.84, 1.05, -1.0, -3.0,
    -4.61, -5.52, -5.54, -4.67, -3.1, -1.13, 0.94, 2.75,
]
FIT_CLOSE_DB = 0.3      # other processors round differently and pick other filters, up to 0.12 dB away; a broken engine is dB off


def verify_fit(home, expected):
    """`expected` is a digest of the exact filters, or FIT_EQ. The filters are the same only on the same kind of processor."""
    result = json.loads((home / "fit.json").read_text(encoding="utf8"))
    curves = result["state"]["curves"]
    if expected is FIT_EQ:
        got = curves["eq"][20:241:10]
        off = [abs(a - b) for a, b in zip(got, FIT_EQ)]
        good = len(got) == len(FIT_EQ) and all(d <= FIT_CLOSE_DB for d in off)     # "not a number" is not close
        if not result["ok"] or len(curves["filters"]) != 10 or not good:
            raise ValueError(f"Unexpected fit: {len(curves['filters'])} filters, dB off: {[round(d, 2) for d in off]}")
        return f"fit within {max(off):.2f} dB"
    preset = json.dumps([curves["filters"], curves["preamp"]], sort_keys=True).encode()
    digest = hashlib.sha256(preset).hexdigest()[:16]
    if not result["ok"] or len(curves["filters"]) != 10 or digest != expected:
        raise ValueError(f"Unexpected fit {digest}")
    return digest


def run(folder, app, home, test=None, *, jvm_options=(), launch_dir=None, idle_seconds=8, timeout=45, samples=None):
    env = environment(home)
    for option in jvm_options:
        env["JAVA_TOOL_OPTIONS"] += f' "{option}"'
    (home / "startup.txt").write_text("")
    if test:
        env["SQUIGMATCH_PACKAGE_TEST"] = "1"
    qt = app == "Qt6"
    row = dict(app=app)
    processes = set()
    peaks = [0, 0]
    hwnd = None
    started = time.time_ns() // 1_000_000
    clock = time.perf_counter()
    proc = subprocess.Popen([folder / "SquigMatch.exe"], cwd=launch_dir or folder, env=env)
    try:
        root = psutil.Process(proc.pid)
        processes.add(root)
        while proc.poll() is None:
            elapsed = time.perf_counter() - clock
            if elapsed > timeout:
                raise TimeoutError(row)
            processes.update(root.children(recursive=True))
            values = []
            worker = 0
            frontend_cpu = 0.0
            for p in processes:
                try:
                    mem = p.memory_info()
                    values.append((mem.rss, mem.private))
                    if p.name().lower() == "squigmatch-sidecar.exe":
                        row.setdefault("worker_launch", round(p.create_time()*1000) - started)
                        worker += mem.rss
                    elif samples is not None:
                        cpu = p.cpu_times()
                        frontend_cpu += cpu.user + cpu.system
                except psutil.NoSuchProcess:
                    pass
            if not values:
                break
            totals = list(map(sum, zip(*values)))
            if samples is not None:
                samples.append((round(elapsed * 1000), *(round(n / 1048576, 2) for n in totals + [worker]),
                                round(frontend_cpu, 3)))
            peaks = list(map(max, peaks, totals))
            if "responsive" not in row:
                hwnd = window({p.pid for p in processes}, qt)
                if hwnd:
                    row.setdefault("window", round((time.perf_counter()-clock)*1000))
                    if user.SendMessageTimeoutW(hwnd, 0, 0, 0, 2, 40, None):
                        row["responsive"] = round((time.perf_counter()-clock)*1000)
            if not test and elapsed >= 8 and hwnd and "responsive" in row:
                if "ws8" not in row:
                    for key, n in zip(("ws8", "private8", "peak_ws", "peak_private", "worker_ws8"), totals+peaks+[worker]):
                        row[key] = round(n / 1048576, 2)
                if elapsed < idle_seconds:
                    time.sleep(.1)
                    continue
                if idle_seconds > 8:
                    for key, n in zip(("ws", "private", "worker_ws"), totals + [worker]):
                        row[f"{key}{idle_seconds}"] = round(n / 1048576, 2)
                if not user.PostMessageW(hwnd, 0x10, 0, 0):
                    raise RuntimeError("Close request failed")
                break
            time.sleep(.04)
        if proc.wait(timeout=15) or psutil.wait_procs(list(processes), timeout=5)[1]:
            raise RuntimeError("Unclean exit")
        for line in (home / "startup.txt").read_text().splitlines():
            ms, key = line.split()
            row.setdefault(key, int(ms) - started)
        for key in ("main", "frame", "engine", "index", "usable", "responsive"):
            if key not in row or row[key] < 0:
                raise RuntimeError(row)
        row["ready"] = max(row[k] for k in ("responsive", "frame", "index", "usable", "engine"))
        if test:
            row["fit_digest"] = verify_fit(home, test)
        elif "ws8" not in row or (not qt and not row["worker_ws8"]):
            raise RuntimeError(row)
        return row
    finally:
        for p in processes:
            try:
                if p.is_running():
                    p.kill()
            except psutil.NoSuchProcess:
                pass
        psutil.wait_procs(list(processes), timeout=5)


def desk_self_test(pair, seed=None):
    checks = []
    stage = "fixture"
    try:
        with tempfile.TemporaryDirectory(prefix="squigmatch-test-") as tmp:
            home = Path(tmp)
            if seed:
                prepare(seed, home)
                expected = "0f45c6f5f00c8311"
            else:
                synthetic(home)
                (home / "settings.json").write_text('{"squigmatch_settings":{"check_updates_on_start":false}}')
                expected = FIT_EQ
            checks.append(dict(name=stage, ok=True, message="Temporary home, scans disabled"))
            stage = "data and imports"
            count = imports(pair / "Compose", home)
            checks.append(dict(name=stage, ok=True, message=f"{count} imports, audio idle"))
            stage = "window, catalogue, fit and shutdown"
            row = run(pair / "Compose", "Compose", home, expected)
            checks.append(dict(name=stage, ok=True, message=row["fit_digest"]))
            stage = "cleanup"
    except Exception as exc:
        checks.append(dict(name=stage, ok=False, message=str(exc)))
    return dict(ok=all(c["ok"] for c in checks), version=manifest()["version"], checks=checks)


def main():
    if getattr(sys, "frozen", False):
        ct.windll.kernel32.SetDllDirectoryW(None)
    default = Path(sys.executable).resolve().parent if getattr(sys, "frozen", False) else Path.cwd()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pair", nargs="?", type=Path, default=default)
    parser.add_argument("seed", nargs="?", type=Path)
    parser.add_argument("--runs", type=int, default=10, help="launches per app, alternating fresh and reused homes")
    parser.add_argument("--csv", type=Path, default=Path("startup.csv"))
    parser.add_argument("--self-test", "--test-only", action="store_true")
    args = parser.parse_args()
    if args.runs < 1:
        parser.error("--runs must be positive")
    pair = args.pair.resolve()
    report = desk_self_test(pair, args.seed)
    print(json.dumps(report), flush=True)
    if not report["ok"]:
        raise SystemExit(1)
    if args.self_test or not args.seed:
        return
    keys = "app round home main lock loader composition worker_launch engine intro built frame window responsive index usable ready ws8 private8 peak_ws peak_private worker_ws8".split()
    rows = []
    with args.csv.open("x", newline="") as out, tempfile.TemporaryDirectory(prefix="squigmatch-test-") as tmp:
        writer = csv.DictWriter(out, keys)
        writer.writeheader()
        for i in range(args.runs):
            for app in (("Qt6", "Compose") if i % 2 == 0 else ("Compose", "Qt6")):
                fresh = i % 2 == 0
                home = Path(tmp) / f"{app}-{i//2}"
                if fresh:
                    home.mkdir()
                    prepare(args.seed, home)
                row = run(pair / app, app, home)
                row.update(round=i+1, home="fresh" if fresh else "warm")
                rows.append(row)
                writer.writerow(row)
                out.flush()
                print(row, flush=True)
    for app in ("Compose", "Qt6"):
        for group in ("fresh", "warm", "all"):
            subset = [r for r in rows if r["app"] == app and group in ("all", r["home"])]
            for key in keys[3:]:
                values = [r[key] for r in subset if key in r]
                if values:
                    print(app, group, key, "median", statistics.median(values), "max", max(values))


if __name__ == "__main__":
    main()
