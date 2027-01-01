"""Generate paired offscreen desktop views using a disposable library and one engine fit.

Run py -3.10 packaging/check_preview_views.py from the repository root.
"""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time

from build_preview_installer import ROOT
from profile_windows import environment, synthetic


def render(home, out):
    os.environ.update(environment(home), QT_QPA_PLATFORM="offscreen", QT_SCALE_FACTOR="1")
    synthetic(home)
    (home / "ui.json").write_text('{"check_updates":false}')
    from squigmatch_mobile import bridge
    bridge.start(str(home))
    from squigmatch import squig, target_curves
    assert squig.CONFIG_DIR == home
    rows = json.loads((home / "index_v9_iem.json").read_text())
    squig.build_index = lambda *a, kind="iem", **kw: rows if kind == "iem" else []
    target_curves.build_index = lambda *a, **kw: []
    bridge.load_index("iem")
    for side, index in (("source", 743), ("target", 786)):
        bridge.load("iem", side, index)
        bridge.cmp_add("iem", {"id": index})
    bridge.set_settings("iem", '{"n_bands":11}')
    fit = json.loads(bridge.fit("iem"))
    assert fit["ok"]
    session = bridge._kind("iem").session
    eq = json.loads(bridge.eq_from_fit("iem"))
    replies = dict(state=bridge.state("iem"), browse=bridge.browse("iem", {"limit": 100}),
                   browse_brands=bridge.browse_brands("iem"), cmp_get=bridge.cmp_get(),
                   cmp_render=bridge.cmp_render(), eq=bridge.eq_from_fit("iem"))
    assert json.loads(replies["cmp_get"])["count"] == 2
    assert json.loads(replies["browse"])["total"] == len(rows)
    from PyQt6.QtGui import QFontDatabase
    from PyQt6.QtWidgets import QApplication
    from squigmatch.ui.main_window import MainWindow

    app = QApplication([])
    for name in ("segoeui", "segoeuib", "seguisb", "consola", "arial"):
        assert QFontDatabase.addApplicationFont(str(Path(os.environ["WINDIR"]) / "Fonts" / (name + ".ttf"))) >= 0
    win = MainWindow()

    def wait(condition):
        end = time.monotonic() + 30
        while not condition():
            app.processEvents()
            assert time.monotonic() < end, "Qt fixture did not settle"
            time.sleep(0.02)

    def capture(widget, name):
        widget.resize(1440, 1152)
        widget.show()
        for _ in range(20):
            app.processEvents()
            time.sleep(0.02)
        assert (widget.width(), widget.height()) == (1440, 1152)
        assert widget.grab().save(str(out / f"qt-{name}.png"))

    try:
        win.show()
        ws = win.workspaces["iem"]
        wait(lambda: ws.index)
        for side, index in (("source", 743), ("target", 786)):
            ws.load_entry(side, rows[index])
            wait(lambda: ws.stacks[side])
        ws.bands_spin.setValue(11)
        ws._pending_fit = (ws.prefs, ws._layering())
        ws._fit_generation = dict(ws.generation)
        ws._on_fit_done(session.result)
        capture(win, "match")
        ws.open_library()
        capture(ws.library_window, "browse")
        ws.library_window.close()
        win.tabs.setCurrentIndex(2)
        for index in (743, 786):
            win.compare_tab.add_entry(rows[index])
        wait(lambda: len(win.compare_tab.loaded) == 2)
        capture(win, "compare")
        win.tabs.setCurrentIndex(3)
        win.eq_editor.load_fit("iem")
        capture(win, "editor")
        saved = win.eq_editor.model.to_dict()
        assert saved["bands"] == eq["bands"] and saved["preamp"] == eq["preamp"], (saved, eq)
        print("Matched editor bands and preamp", len(eq["bands"]), eq["preamp"])
        for name, data in replies.items():
            (out / (name + ".json")).write_text(data, encoding="utf-8")
    finally:
        win.close()
        app.processEvents()


if __name__ == "__main__":
    gradle_env = dict(os.environ, SQUIGMATCH_REVIEW_VIEWS="1", SQUIGMATCH_NO_DEVICE_SCAN="1")
    with tempfile.TemporaryDirectory(prefix="squigmatch-views-") as tmp:
        out = ROOT / "android/build/preview-views"
        out.mkdir(exist_ok=True)
        render(Path(tmp), out)
    subprocess.run([str(ROOT / "android/gradlew.bat"), "--offline", "--no-build-cache",
                    ":desktop:desktopTest", "--rerun", "--tests", "*DesktopMatchWiringTest.populatedViewsUseTheSameFitAsQt*"],
                   cwd=ROOT / "android", check=True, env=gradle_env)
    print("Paired views in", out)
