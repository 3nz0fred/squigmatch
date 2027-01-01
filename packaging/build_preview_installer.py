"""Build and test the installer of the new Windows app's preview (packaging/installer-preview.iss), after
packaging/build_compose_desktop.py. Nothing is uploaded.

    py -3.10 packaging/build_preview_installer.py                  -> dist/SquigMatch-Desktop-Setup.exe
    py -3.10 packaging/build_preview_installer.py --app <folder> --out <folder>
    py -3.10 packaging/build_preview_installer.py --test-only <setup.exe> [--app <matching build folder>]

With --test or an explicit matching --app, compare every delivered program file with the build. An installer
from another machine can be checked without its build folder. In that case only the three documents are
compared with source, alongside the installed notice checks, self-tests and lifecycle checks.

The test installs into a temporary folder, runs the self-test on the installed files, upgrades and uninstalls while the
app is open and after it was closed, and checks that the current SquigMatch and the user's data stayed as they were.
"""
from __future__ import annotations

import argparse
import ctypes
import os
import re
import subprocess
import sys
import tempfile
import time
import winreg
from ctypes import wintypes
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "packaging"))
APP = ROOT / "android" / "desktop" / "build" / "compose" / "binaries" / "main" / "app" / "SquigMatch"
SCRIPT = ROOT / "packaging" / "installer-preview.iss"
UNINSTALL = r"Software\Microsoft\Windows\CurrentVersion\Uninstall"
SILENT = ["/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART"]


def app_key(script: Path) -> str:
    """The name under which an installer script's app is listed in Windows' installed apps."""
    return re.search(r"^AppId=\{(\{[0-9A-F-]+\})", script.read_text(encoding="utf-8"), re.M).group(1) + "_is1"


def build(app: Path, out: Path) -> Path:
    import build as appbuild
    from build_installer import find_iscc
    from squigmatch import __version__
    for need in ("SquigMatch.exe", "app/SquigMatch.cfg", "app/resources/sidecar/squigmatch-sidecar.exe", "runtime/bin/java.dll"):
        if not (app / need).is_file():
            raise SystemExit(f"{app / need} is missing: run packaging/build_compose_desktop.py first.")
    options = (app / "app" / "SquigMatch.cfg").read_text(encoding="utf-8").splitlines()
    if f"java-options=-Dsquigmatch.version={__version__}" not in options:
        raise SystemExit(f"{app} is not version {__version__}: build it again.")
    from check_preview_notices import check_notices
    check_notices(app)
    nums = ".".join(str(n) for n in appbuild.file_version(__version__))
    out.mkdir(parents=True, exist_ok=True)
    subprocess.run([str(find_iscc()), "/Q", f"/DAppVersion={__version__}", f"/DFileVersion={nums}", f"/DRoot={ROOT}",
                    f"/DApp={app}", f"/DOut={out}", str(SCRIPT)], check=True, cwd=ROOT)
    setup = out / "SquigMatch-Desktop-Setup.exe"
    print(f"{setup} ({setup.stat().st_size / 1e6:.0f} MB)", flush=True)
    return setup


def listed(key: str) -> dict | None:
    """What Windows' installed apps say about `key`."""
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, rf"{UNINSTALL}\{key}") as k:
            return {name: value for name, value, _ in (winreg.EnumValue(k, i) for i in range(winreg.QueryInfoKey(k)[1]))}
    except FileNotFoundError:
        return None


def files_of(folder: Path) -> dict:
    return {str(p.relative_to(folder)): (p.stat().st_size, p.stat().st_mtime_ns) for p in folder.rglob("*") if p.is_file()} \
        if folder.is_dir() else {}


def bystanders() -> dict:
    """Everything that setup, upgrade and uninstall must leave alone."""
    current = listed(app_key(ROOT / "packaging" / "installer.iss"))
    where = Path(current["InstallLocation"]) if current else Path(os.environ["LOCALAPPDATA"], "Programs", "SquigMatch")
    return {"entry": current, "program": files_of(where), "qt data": files_of(Path.home() / ".squigmatch"),
            "data": files_of(Path(os.environ["APPDATA"], "SquigMatch"))}


def ask_to_close(pid: int) -> bool:
    """What a click on the window's X does; False when no window is up yet."""
    user32 = ctypes.windll.user32
    found = []

    @ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)
    def each(hwnd, _):
        owner = wintypes.DWORD()
        user32.GetWindowThreadProcessId(hwnd, ctypes.byref(owner))
        if owner.value == pid and user32.IsWindowVisible(hwnd) and user32.GetWindowTextLengthW(hwnd):
            found.append(hwnd)
        return True
    user32.EnumWindows(each, 0)
    for hwnd in found:
        user32.PostMessageW(wintypes.HWND(hwnd), 0x10, 0, 0)
    return bool(found)


def wait_for(what, seconds: float, message: str) -> None:
    end = time.monotonic() + seconds
    while not what():
        assert time.monotonic() < end, message
        time.sleep(0.2)


def test(setup: Path, built: Path | None = None, *, repair: bool = False) -> None:
    import psutil

    import profile_windows
    key = app_key(SCRIPT)
    if listed(key):
        raise SystemExit("SquigMatch Preview is installed on this PC: the test would take its place. Uninstall it first.")
    before = bystanders()

    def step(text):
        print("  ok:", text, flush=True)

    with tempfile.TemporaryDirectory(prefix="squigmatch-test-", ignore_cleanup_errors=True) as tmp:
        tmp = Path(tmp)
        folder = tmp / "Compose"        # the name profile_windows' self-test looks for
        exe, own = folder / "SquigMatch.exe", folder / "notes.txt"
        stale = (folder / "app/stale.jar", folder / "runtime/bin/stale.dll",
                 folder / "runtime/legal/obsolete-module/LICENSE")

        def install(wait=60, to=folder) -> int:
            return subprocess.run([str(setup), *SILENT, f"/DIR={to}", f"/WAITSECONDS={wait}", f"/LOG={tmp / 'setup.log'}"], timeout=300).returncode

        def self_test():
            from check_preview_notices import check_installed
            count = check_installed(folder, built)
            step(f"{count} files match their inputs and installed notices cover the preview")
            report = profile_windows.desk_self_test(tmp)
            assert report["ok"], report

        def open_app(home: Path):
            home.mkdir()
            profile_windows.synthetic(home)
            (home / "settings.json").write_text('{"squigmatch_settings":{"check_updates_on_start":false}}')
            env = profile_windows.environment(home)
            env["SQUIGMATCH_STARTUP_TRACE"] = str(home / "trace")
            app = subprocess.Popen([str(exe)], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            running.append(app)
            wait_for(lambda: (home / "trace").exists() and "usable" in (home / "trace").read_text(), 60, "the app didn't start")
            return app

        def close(app):
            wait_for(lambda: ask_to_close(app.pid) or any(ask_to_close(c.pid) for c in psutil.Process(app.pid).children(recursive=True)), 10, "no window")
            app.wait(30)

        other = tmp / "other"
        other.mkdir()
        (other / "SquigMatch.exe").write_text("the current app")
        assert install(to=other) != 0 and [p.name for p in other.iterdir()] == ["SquigMatch.exe"]
        assert (other / "SquigMatch.exe").read_text() == "the current app" and listed(key) is None
        step("a folder with the current app is refused")

        running: list[subprocess.Popen] = []
        try:
            assert install() == 0, (tmp / "setup.log").read_text(errors="replace")[-2000:]
            from squigmatch import __version__
            entry = listed(key)
            assert entry and entry["DisplayName"] == f"SquigMatch Preview {__version__}" and entry["DisplayVersion"] == __version__, entry
            self_test()
            step(f"installed as {entry['DisplayName']}, self-test of the installed files")

            for path in stale:
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("from an older version")
            own.write_text("the user's")
            app = open_app(tmp / "home1")
            held = files_of(folder)
            assert install(wait=2) != 0 and files_of(folder) == held and app.poll() is None
            step("an upgrade while the app is open gives up without changing or closing anything")
            upgrade = subprocess.Popen([str(setup), *SILENT, f"/DIR={folder}", "/WAITSECONDS=60"])
            time.sleep(4)
            assert upgrade.poll() is None and app.poll() is None and all(path.exists() for path in stale)
            close(app)
            assert upgrade.wait(180) == 0
            leftovers = [path.relative_to(folder) for path in stale if path.exists()]
            assert not leftovers, f"Obsolete files after upgrade: {leftovers}"
            assert own.read_text() == "the user's"
            self_test()
            step("an upgrade waits until the app is closed, removes obsolete app and runtime files and passes the self-test")

            if repair:
                # Simulate partial extraction in this disposable installation only. No process
                # is killed and no real installed program or profile is renamed.
                settings = tmp / "home1" / "settings.json"
                saved = settings.read_bytes()
                (folder / "runtime").rename(tmp / "old-runtime")
                assert install() == 0
                self_test()
                assert own.read_text() == "the user's" and settings.read_bytes() == saved
                step("running setup again repairs a missing runtime")

                (folder / "app").rename(tmp / "old-app")
                held = files_of(folder)
                assert install() != 0 and files_of(folder) == held
                step("a launcher without the preview configuration is protected")
                damaged = tmp / "damaged"
                folder.rename(damaged)
                assert install() == 0
                self_test()
                assert files_of(damaged) == held and settings.read_bytes() == saved
                assert (damaged / own.name).read_text() == "the user's"
                own.write_text("the user's")
                step("a fresh install works with the damaged folder set aside and preserves its contents")

            app = open_app(tmp / "home2")
            uninstaller = str(folder / "unins000.exe")
            held = files_of(folder)
            subprocess.run([uninstaller, *SILENT, "/WAITSECONDS=2"], timeout=60)
            time.sleep(2)
            assert files_of(folder) == held and app.poll() is None and listed(key)
            close(app)
            step("an uninstall while the app is open changes nothing")
        finally:
            for app in running:
                if app.poll() is None:
                    app.kill()
            uninstaller = folder / "unins000.exe"
            if uninstaller.exists():
                subprocess.run([str(uninstaller), *SILENT], timeout=120)
                end = time.monotonic() + 60     # it finishes in a copy of itself
                while (exe.exists() or listed(key)) and time.monotonic() < end:
                    time.sleep(0.5)
        wait_for(lambda: not uninstaller.exists(), 20, "the uninstaller stayed")
        assert listed(key) is None and [p.name for p in folder.iterdir()] == ["notes.txt"], list(folder.iterdir())
        assert (tmp / "home1" / "settings.json").exists()
        step("uninstalled; a file of the user's in the folder and the data stay")
    after = bystanders()
    assert after == before, [k for k in before if after[k] != before[k]]
    step("the current SquigMatch and its data are as they were")


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--app", type=Path, help="packaged app folder, also enables byte comparison with --test-only")
    ap.add_argument("--out", type=Path, default=ROOT / "dist")
    ap.add_argument("--test", action="store_true", help="build, then test")
    ap.add_argument("--test-only", type=Path, metavar="SETUP", help="test this installer")
    ap.add_argument("--repair", action="store_true", help="also simulate missing runtime and app folders")
    a = ap.parse_args()
    if a.repair and not (a.test or a.test_only):
        ap.error("--repair requires --test or --test-only")
    if a.test_only:
        test(a.test_only.resolve(), a.app.resolve() if a.app else None, repair=a.repair)
    else:
        app = (a.app or APP).resolve()
        setup = build(app, a.out.resolve())
        if a.test:
            test(setup.resolve(), app, repair=a.repair)
    return 0


if __name__ == "__main__":
    sys.exit(main())
