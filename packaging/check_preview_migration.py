"""Exercise the packaged Windows launch path with two disposable data folders and no device scans.

Run from the checkout with py -3.10 packaging/check_preview_migration.py [path to app image].
The Qt input is synthetic. Add --with-qt to keep the old app open offscreen during an additional launch.
Use --previous-image with a compatible earlier app folder to check a round trip before that launch.
No real catalogue or installer registration is needed.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import threading

import psutil

from build_preview_installer import APP, ROOT, ask_to_close, wait_for
from profile_windows import environment, synthetic


def launch(exe, home, user, step, restore=False):
    trace = user / f"launch-{step}.txt"
    if trace.exists():
        raise RuntimeError("Each launch requires a fresh startup trace")
    env = environment(home)
    # Explicit SquigMatch homes disable migration. Redirect both default locations instead.
    env.pop("SQUIGMATCH_HOME")
    env.update(USERPROFILE=str(user), APPDATA=str(home.parent), LOCALAPPDATA=str(user / "Local"),
               JAVA_TOOL_OPTIONS=f'"-Duser.home={user}"', SQUIGMATCH_STARTUP_TRACE=str(trace))
    app = subprocess.Popen([str(exe)], env=env, cwd=user, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        if restore:
            # The restore status dialog blocks startup before the main window exists.
            wait_for(lambda: ask_to_close(app.pid) or any(ask_to_close(c.pid) for c in
                     psutil.Process(app.pid).children(recursive=True)), 30, "No restore notice")

        def ready():
            if app.poll() is not None:
                raise RuntimeError(f"Preview exited during launch {step}")
            return trace.exists() and "usable" in trace.read_text(encoding="utf-8")
        wait_for(ready, 60, "Preview did not reach usable search")
        wait_for(lambda: ask_to_close(app.pid) or any(ask_to_close(c.pid) for c in
                 psutil.Process(app.pid).children(recursive=True)), 10, "No preview window")
        assert app.wait(30) == 0
    finally:
        if app.poll() is None:
            app.kill()
            app.wait(10)


def save_edited_fit(image, home):
    """Use the shipped worker protocol while the window is closed, on the same disposable data."""
    worker = image / "app/resources/sidecar/squigmatch-sidecar.exe"
    with subprocess.Popen([str(worker), "--home", str(home)], cwd=worker.parent, env=environment(home),
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as proc:
        timeout = threading.Timer(90, proc.kill)
        timeout.start()
        try:
            def call(fn, *args):
                request = {"id": 1, "fn": fn, "args": args}
                proc.stdin.write(json.dumps(request).encode() + b"\n")
                proc.stdin.flush()
                reply = json.loads(proc.stdout.readline())
                assert reply["ok"], (fn, reply.get("error"))
                return json.loads(reply["result"])

            call("load_index", "iem")
            pages = [call("browse", "iem", json.dumps({"limit": 300, "offset": offset}))
                     for offset in (0, 300, 600)]
            assert [len(page["rows"]) for page in pages] == [300, 300, 200]
            assert all(page["matched"] == 800 for page in pages)
            ids = [row["id"] for page in pages for row in page["rows"]]
            assert ids == sorted(range(800), key=lambda i: f"Test {i}")
            print("Bundled engine returned all 800 rows in sorted order across three pages", flush=True)
            for side, index in (("source", 743), ("target", 786)):
                call("load", "iem", side, index)
            call("set_settings", "iem", '{"n_bands": 11}')
            fit = call("fit", "iem")
            assert fit["ok"]
            curves = fit["state"]["curves"]
            assert curves["history"] == call("fit_progress", "iem")["history"]
            gain = -2.5 if curves["filters"][0]["gain"] > 0 else 2.5
            edited = call("fit_edit", "iem", 0, "gain", str(gain), curves["fit_revision"])
            assert edited["curves"]["eq"] != curves["eq"]
            document = call("eq_from_fit", "iem")
            assert document["bands"][0]["gain"] == gain
            saved = call("presets_save", "Edited fit", json.dumps(document), "iem")
            proc.stdin.close()
            assert proc.wait(30) == 0
            return saved["eq"]
        finally:
            timeout.cancel()
            if proc.poll() is None:
                proc.kill()


def qt_window(qt, ready, stop):
    """Spawned separately so the two engines resolve independent folders before first import."""
    os.environ.update(environment(qt), QT_QPA_PLATFORM="offscreen")
    from PyQt6.QtWidgets import QApplication
    from squigmatch import squig, target_curves
    from squigmatch.ui.main_window import MainWindow
    assert squig.CONFIG_DIR == qt
    squig.build_index = lambda *a, **kw: []
    target_curves.build_index = lambda *a, **kw: []
    app = QApplication([])
    window = MainWindow()
    try:
        window.show()
        app.processEvents()
        assert window.isVisible()
        assert [i.model for i in window.library.get("iem", "favourites")] == ["Test"]
        expected = json.loads((qt / "ui.json").read_text(encoding="utf-8"))["manual_eq"]
        assert window.eq_editor.model.to_dict() == expected
        ready.set()
        while not stop.wait(0.025):
            app.processEvents()
    finally:
        window.close()
        app.processEvents()


def alongside_qt(exe, home, qt, user):
    import multiprocessing
    ctx = multiprocessing.get_context("spawn")
    ready, stop = ctx.Event(), ctx.Event()
    old = ctx.Process(target=qt_window, args=(qt, ready, stop))
    old.start()
    try:
        wait_for(lambda: ready.is_set() or not old.is_alive(), 60, "Qt did not open")
        assert ready.is_set() and old.is_alive()
        launch(exe, home, user, "alongside-qt")
        assert old.is_alive(), "Qt exited during the Compose run"
    finally:
        stop.set()
        old.join(30)
        if old.is_alive():
            old.terminate()
            old.join(10)
    assert old.exitcode == 0, "Qt did not close normally"


def check_library(image, user):
    """Use real storage APIs to populate both homes. Exercise restore startup without touching live data."""
    import shutil
    qt = user / ".squigmatch"
    home = user / "Roaming" / "SquigMatch"
    qt.mkdir()
    home.mkdir(parents=True)
    (user / "Local").mkdir()
    synthetic(home)
    os.environ.update(SQUIGMATCH_HOME=str(home), SQUIGMATCH_NO_DEVICE_SCAN="1")
    from squigmatch import compare, eq_history, library, presets

    def saved(root):
        return presets.Library(root / "presets.json")

    eq = {"preamp": -3.0, "bands": [{"type": "PK", "fc": 1000.0, "gain": 3.0, "q": 1.0, "enabled": True}]}
    (home / "settings.json").write_text('{"squigmatch_settings":{"check_updates_on_start":false}}')
    local = saved(home).save("Local only", eq)
    old = saved(qt)
    lists = library.Library(qt / "library.json")
    sets = compare.SetStore(qt / "compare-sets.json")
    for i in range(128):
        kind = "iem" if i % 2 else "headphone"
        name = f"Studio \u03a9 {i}"
        item = old.save(name, eq, kind=kind, notes=f"Note {i}")
        if i % 3 == 0:
            old.set_favourite(item.id)
        for page in library.LISTS:
            assert lists.add(kind, page, library.LibraryItem(
                kind=kind, model=name, base_url="http://127.0.0.1:1/", file=str(i)))
        if i < eq_history.MAX_ENTRIES:
            eq_history.record_eq(name, eq, "match", kind, path=qt / "eq_history.json")
        if i < 16:
            group = compare.CompareSet()
            group.add(compare.CurveRef(id=str(i), kind="measurement", label=name, model=name,
                                       base_url="http://127.0.0.1:1/", variant="Default", file=str(i)))
            sets.save(name, group)

    def snapshot():
        return {p.name: (p.read_bytes(), p.stat().st_mtime_ns) for p in qt.iterdir()}

    before = snapshot()
    expected = {p.id: p.to_dict() for p in old.list() + [local]}
    exe = image / "SquigMatch.exe"
    for step in (1, 2):
        launch(exe, home, user, step)
        assert snapshot() == before
        imported = saved(home).list()
        assert len(imported) == len(expected) and {p.id: p.to_dict() for p in imported} == expected
        copied = library.Library(home / "library.json")
        for kind in ("iem", "headphone"):
            for page in library.LISTS:
                assert copied.get(kind, page) == lists.get(kind, page)
        assert eq_history.load_history(home / "eq_history.json") == eq_history.load_history(qt / "eq_history.json")
        current = compare.SetStore(home / "compare-sets.json")
        assert current.list() == sets.list()
        for row in sets.list():
            assert current.load(row["id"]).to_dict() == sets.load(row["id"]).to_dict()
        if step == 1:
            marker = home / "data-folder.json"
            marker.write_text(json.dumps({**json.loads(marker.read_text()), "app": "previous"}))
    print("Mixed library passed twice with 129 presets, 256 list entries, 30 history entries and 16 sets", flush=True)

    # Stage the same files as the restore dialog. The UI's queue and cancel paths have JVM tests.
    backup = home / "backups/previous"
    pending = home / ".restore-pending"
    saved(home).delete(local.id)
    edited = (home / "presets.json").read_bytes()
    shutil.copytree(backup, pending)
    (pending / "library.json").unlink()
    launch(exe, home, user, 3, restore=True)
    assert pending.is_dir() and (home / "presets.json").read_bytes() == edited
    shutil.copyfile(backup / "library.json", pending / "library.json")
    launch(exe, home, user, 4, restore=True)
    assert not pending.exists() and {p.id: p.to_dict() for p in saved(home).list()} == expected
    undo, = (home / "backups").glob("before-restore-*")
    assert (undo / "presets.json").read_bytes() == edited
    shutil.copytree(undo, home / ".restore-applying")
    launch(exe, home, user, 5, restore=True)
    assert not (home / ".restore-applying").exists()
    assert (home / "presets.json").read_bytes() == edited and snapshot() == before
    print("Incomplete restore refused, repaired copy restored and interrupted undo resumed", flush=True)


def check(image, user, with_qt, previous_image=None):
    qt = user / ".squigmatch"
    home = user / "Roaming" / "SquigMatch"
    qt.mkdir()
    home.mkdir(parents=True)
    (user / "Local").mkdir()
    synthetic(home)
    os.environ.update(SQUIGMATCH_HOME=str(home), SQUIGMATCH_NO_DEVICE_SCAN="1")
    from squigmatch import compare, eq_history, library, presets

    eq = {"preamp": -3.0, "bands": [{"type": "PK", "fc": 1000.0, "gain": 3.0, "q": 1.0, "enabled": True}]}
    source = presets.Library(qt / "presets.json")
    source.set_favourite(source.save("Warm", eq, kind="iem").id, True)
    library.Library(qt / "library.json").add("iem", "favourites",
        library.LibraryItem(kind="iem", model="Test", base_url="http://127.0.0.1:1/", file="1"))
    eq_history.record_eq("Test EQ", eq, "match", "iem", path=qt / "eq_history.json")
    curves = compare.CompareSet()
    curves.add(compare.CurveRef(id="one", kind="measurement", label="Test", model="Test",
                                base_url="http://127.0.0.1:1/", variant="Default", file="1"))
    compare.SetStore(qt / "compare-sets.json").save("Saved", curves)
    ui = json.loads((ROOT / "tests/data/qt_ui.json").read_text(encoding="utf-8"))
    ui["compare_last"] = curves.to_dict()
    custom = {"name": "Studio", "max_bands": 7, "gain_step": 0.25}
    (qt / "devices.json").write_text(json.dumps([custom]), encoding="utf-8")
    ui["device_show_all_usb"] = True
    ui["graph_colours"] = {"target": "#123abc", "source": "#fedcba", "error": "#010203"}
    (qt / "ui.json").write_text(json.dumps(ui), encoding="utf-8")

    def snapshot():
        return {p.name: (p.read_bytes(), p.stat().st_mtime_ns) for p in qt.iterdir()}

    before = snapshot()
    exe = image / "SquigMatch.exe"
    mark = home / "qt-import.json"
    folder = home / "data-folder.json"
    def check_editor():
        settings = json.loads((home / "settings.json").read_text(encoding="utf-8"))
        colours = settings["squigmatch_ui"]["graph_colours"]
        assert set(colours.split(";")) == {"tgt=#FF123ABC", "src=#FFFEDCBA", "err=#FF010203"}
        editor = json.loads(settings["eq_editor"]["state"])
        assert editor["eq"]["bands"] == ui["manual_eq"]["bands"]
        assert editor["eq"]["preamp"] == ui["manual_eq"]["preamp"]

    for step in range(1, 4):
        launch(exe, home, user, step)
        assert snapshot() == before, "Qt data changed"
        settings = json.loads((home / "settings.json").read_text(encoding="utf-8"))
        check_editor()
        prefs = settings["squigmatch_settings"]
        assert settings["qt_import"]["done"] and prefs["default_bands"] == 13
        assert prefs["device_show_all_usb"] is True
        assert json.loads((home / "devices.json").read_text(encoding="utf-8"))["devices"] == [custom]
        assert prefs["theme_id"] == "custom:Dusk" and not prefs["check_updates_on_start"]
        assert [p["name"] for p in json.loads(prefs["profiles"])] == ["Night"]
        assert [i.model for i in library.Library(home / "library.json").get("iem", "favourites")] == ["Test"]
        assert len(eq_history.load_history(home / "eq_history.json")) == (1 if step == 1 else 2)
        assert {s["name"] for s in compare.SetStore(home / "compare-sets.json").list()} == {"Saved", compare.LAST_SET_NAME}
        saved = presets.Library(home / "presets.json")
        if step == 1:
            preset, = saved.list()
            assert preset.name == "Warm" and preset.favourite
            saved.delete(preset.id)
            edited_eq = save_edited_fit(image, home)
            record = mark.read_bytes()
            assert "presets" in json.loads(record)["done"]
            # Simulate a version transition without modifying the app.
            data = json.loads(folder.read_text())
            data["app"] = "previous"
            folder.write_text(json.dumps(data))
        else:
            edited, = saved.list()
            assert edited.name == "Edited fit" and edited.to_dict()["eq"] == edited_eq
            assert (home / "backups/previous/qt-import.json").read_bytes() == record
            if step == 2:
                assert mark.read_bytes() == record
                mark.write_text("{")
            else:
                assert mark.read_text() == "{", "Damaged record was overwritten"
        print(f"Launch {step} passed", flush=True)

    if previous_image is not None:
        # Use a healthy marker for this independent round trip. Only the disposable
        # profile is shared between launches, and each app closes before the next.
        mark.write_bytes(record)
        for step, build in enumerate((previous_image, image), start=4):
            launch(build / "SquigMatch.exe", home, user, step)
            assert snapshot() == before, "A preview changed the Qt source"
            assert mark.read_bytes() == record, "The import record changed across previews"
            check_editor()
            settings = json.loads((home / "settings.json").read_text(encoding="utf-8"))
            assert settings["squigmatch_settings"]["device_show_all_usb"] is True
            assert json.loads((home / "devices.json").read_text(encoding="utf-8"))["devices"] == [custom]
            edited, = presets.Library(home / "presets.json").list()
            assert edited.name == "Edited fit" and edited.to_dict()["eq"] == edited_eq
        print("Previous preview and return preserved edits, settings and one-time import", flush=True)

    if with_qt:
        mark.write_bytes(record)
        alongside_qt(exe, home, qt, user)
        check_editor()
        assert [p.name for p in presets.Library(qt / "presets.json").list()] == ["Warm"]
        edited, = presets.Library(home / "presets.json").list()
        assert edited.name == "Edited fit" and edited.to_dict()["eq"] == edited_eq
        assert mark.read_bytes() == record
        print("Qt and Compose opened together and retained separate preset lists", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("image", nargs="?", type=Path, default=APP)
    parser.add_argument("--with-qt", action="store_true")
    parser.add_argument("--library", action="store_true", help="also exercise a larger library, restore and undo")
    parser.add_argument("--previous-image", type=Path, help="also reopen the test profile with an earlier compatible preview and return")
    args = parser.parse_args()
    previous = args.previous_image.resolve() if args.previous_image else None
    if previous and (previous == args.image.resolve() or not (previous / "SquigMatch.exe").is_file()):
        parser.error("--previous-image needs a different preview folder containing SquigMatch.exe")
    with tempfile.TemporaryDirectory(prefix="squigmatch-migration-") as tmp:
        check(args.image.resolve(), Path(tmp), args.with_qt, previous)
    if args.library:
        with tempfile.TemporaryDirectory(prefix="squigmatch-library-") as tmp:
            check_library(args.image.resolve(), Path(tmp))
