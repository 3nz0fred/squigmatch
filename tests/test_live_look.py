"""The live theme engine: style.apply_look switches material, mode and colour theme in the running app.

Each case runs in its own process (as the Glass tests do: building the real main window must not leak style state).
`test_live_switch_matches_fresh_build` is the test that pins it: a main window built in look A and switched live to
look B must grab as the same picture as a window built fresh in B (each channel within 2, on >= 99.9% of pixels).
"""
import os
import tempfile
import textwrap
import unittest

from tests.test_audio_and_ui import _run_qt_script
from tests.test_settings_ui import HEADER

TOLERANCE = 2
MIN_FRACTION = 0.999

# (look A, look B): "material:mode:colour theme id"
PAIRS = [
    ("flat:dark:", "glass:light:"),
    ("glass:light:", "flat:black:"),
    ("flat:black:", "glass:dark:"),
    ("flat:dark:", "glass:dark:sunset"),
]

BUILD = HEADER + textwrap.dedent("""
    import os
    from PyQt6.QtWidgets import QApplication

    def settle(rounds=40):
        for _ in range(rounds):
            app.processEvents()
            time.sleep(0.01)

    def look_of(text):
        material, mode, theme_id = text.split(":")
        return material, mode, theme_id

    def save_look(text):
        material, mode, theme_id = look_of(text)
        us.save_style(material)
        us.set_setting("theme", mode)
        us.save_theme_id(theme_id)
""")

GRAB = BUILD + textwrap.dedent("""
    import numpy as np
    from squigmatch import measurements, dsp
    from squigmatch.dsp import PEQFilter
    from tests.util import iem_like_curve
    start, switch_to, out = os.environ["LOOK_START"], os.environ.get("LOOK_SWITCH", ""), os.environ["LOOK_OUT"]
    save_look(start)
    win = MainWindow()
    win.resize(1720, 1040)
    win.show()
    settle()

    def meas(model, seed, reviewer):
        return measurements.Measurement(spl=iem_like_curve(seed), valid=np.ones(dsp.FREQ_GRID.size, bool),
                                        label=model + " - " + reviewer, model=model, reviewer=reviewer, rig="711",
                                        variant="Default", brand="Brand", short=model, base_url="https://x.test/", file=model)
    if os.environ.get("LOADED"):               # curves, a spread band, fitted filters and a table full of numbers
        ws = win.workspaces["iem"]
        ws.stacks["source"] = [meas("Alpha", 1, "R1"), meas("Alpha", 2, "R2")]
        ws.stacks["target"] = [meas("Beta", 3, "R3"), meas("Beta", 4, "R4")]
        ws.base_filters = [PEQFilter("PK", 2800, -4.0, 1.2), PEQFilter("LSC", 120, 2.5, 0.7), PEQFilter("PK", 6000, -3.0, 3.0)]
        ws._refresh()
        from squigmatch.manual_eq import Band, ManualEq
        ed = win.eq_editor
        ed.model = ManualEq([Band("PK", 120, 3.0, 1.0), Band("PK", 1000, -4.5, 1.41), Band("PK", 3000, 5.0, 2.0),
                             Band("PK", 8000, -2.0, 1.0, False)])
        ed.refresh()
        settle()
    if switch_to:
        save_look(switch_to)
        style.apply_look(app, *look_of(switch_to))
        settle()
    for i in range(win.tabs.count()):          # every tab: a window grabs only the one that shows
        win.tabs.setCurrentIndex(i)
        settle(15)
        assert win.grab().save(f"{out}-{i}.png", "PNG")
    win.close()
    print("OK", flush=True)
    os._exit(0)        # not the interpreter's own shutdown: a garbage collection there can crash Qt/pyqtgraph in Glass
""")


def _load(path):
    import numpy as np
    from PyQt6.QtGui import QImage
    img = QImage(path).convertToFormat(QImage.Format.Format_RGBA8888)
    w, h = img.width(), img.height()
    ptr = img.constBits()
    ptr.setsize(h * img.bytesPerLine())
    arr = np.frombuffer(ptr, dtype=np.uint8).reshape(h, img.bytesPerLine() // 4, 4)[:, :w, :]
    return arr.astype(np.int16)


def compare_images(live_png, fresh_png):
    """(max channel difference, fraction of pixels within TOLERANCE on every channel)."""
    import numpy as np
    a, b = _load(live_png), _load(fresh_png)
    assert a.shape == b.shape, (a.shape, b.shape)
    d = np.abs(a - b).max(axis=2)
    return int(d.max()), float((d <= TOLERANCE).mean())


class LiveSwitchTests(unittest.TestCase):
    TABS = 5

    def _grab(self, start, switch_to, out, loaded=False):
        r = _run_qt_script(GRAB, LOOK_START=start, LOOK_SWITCH=switch_to, LOOK_OUT=out, LOADED="1" if loaded else "")
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def _check_pair(self, a, b, tmp, loaded):
        tag = "loaded" if loaded else "empty"
        live, fresh = os.path.join(tmp, f"live-{tag}"), os.path.join(tmp, f"fresh-{tag}")
        self._grab(a, b, live, loaded)
        self._grab(b, "", fresh, loaded)
        results = []
        for tab in range(self.TABS):
            worst, frac = compare_images(f"{live}-{tab}.png", f"{fresh}-{tab}.png")
            print(f"live-equals-fresh {tag} tab {tab}  {a} -> {b}: max diff {worst}, {frac * 100:.3f}% within {TOLERANCE}")
            results.append((tab, worst, frac))
            if os.environ.get("LIVE_LOOK_KEEP"):
                import shutil
                keep = os.environ["LIVE_LOOK_KEEP"]
                os.makedirs(keep, exist_ok=True)
                name = f"{tag}-{a.replace(':', '_')}-to-{b.replace(':', '_')}-tab{tab}"
                shutil.copy(f"{live}-{tab}.png", os.path.join(keep, f"{name}-live.png"))
                shutil.copy(f"{fresh}-{tab}.png", os.path.join(keep, f"{name}-fresh.png"))
        for tab, worst, frac in results:
            self.assertGreaterEqual(frac, MIN_FRACTION, f"{tag} tab {tab}: {a} -> {b}: max diff {worst}, {frac * 100:.3f}% within {TOLERANCE}")

    def test_live_switch_matches_fresh_build(self):
        with tempfile.TemporaryDirectory() as tmp:
            for a, b in PAIRS:
                self._check_pair(a, b, tmp, loaded=False)

    def test_live_switch_matches_fresh_build_with_curves_loaded(self):
        with tempfile.TemporaryDirectory() as tmp:
            for a, b in PAIRS:
                self._check_pair(a, b, tmp, loaded=True)

    def test_open_settings_and_graph_window_restyle(self):
        r = _run_qt_script(BUILD + textwrap.dedent("""
            from PyQt6.QtWidgets import QLabel
            from squigmatch.ui.settings_window import SettingsWindow
            import numpy as np
            save_look("flat:dark:")
            win = MainWindow()
            win.resize(1500, 900); win.show(); settle()
            ws = win.workspaces["iem"]
            dlg = SettingsWindow(win.devices, ws, parent=win)
            dlg.show()
            ws.graph.toggle_fullscreen()
            fs = ws.graph._fs_window
            settle()

            def colours(img):
                a = np.frombuffer(img.constBits().asstring(img.sizeInBytes()), dtype=np.uint8)
                return a.reshape(img.height(), img.bytesPerLine() // 4, 4)[:, :img.width(), :3].astype(int)

            def nearest(widget, hex_colour):
                img = widget.grab().toImage().convertToFormat(__import__("PyQt6.QtGui", fromlist=["QImage"]).QImage.Format.Format_RGBA8888)
                want = np.array([int(hex_colour[i:i + 2], 16) for i in (1, 3, 5)])
                return int(np.abs(colours(img) - want).sum(axis=2).min())

            def corner(widget):
                c = widget.grab().toImage().pixelColor(2, 2)
                return "#%02X%02X%02X" % (c.red(), c.green(), c.blue())

            title = next(l for l in dlg.findChildren(QLabel) if l.text() == "Appearance")
            old = style.palette("dark")
            assert corner(dlg) == old["BG"].upper() and corner(fs) == old["BG"].upper(), (corner(dlg), corner(fs))
            assert nearest(title, old["TEXT"]) <= 30

            style.apply_look(app, "flat", "light", "")
            settle()
            new = style.palette("light")
            assert new["BG"] != old["BG"]
            assert corner(dlg) == new["BG"].upper(), ("settings background", corner(dlg), new["BG"])
            assert corner(fs) == new["BG"].upper(), ("graph window background", corner(fs), new["BG"])
            assert nearest(title, new["TEXT"]) <= 30 < nearest(title, old["TEXT"]), "settings text colour"
            assert nearest(ws.graph.view, new["TEXT_3"]) < nearest(ws.graph.view, old["TEXT_3"]), "graph window axis text"
            assert win.grab().toImage().pixelColor(2, 2).name().upper() != old["BG"].upper()
            dlg.close(); win.close()
            print("OK")
        """))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_saved_current_reads_as_flat(self):
        r = _run_qt_script(HEADER + textwrap.dedent("""
            us.set_setting("style", "current")
            assert us.load_style() == "flat"
            style.set_style("current")
            assert style.STYLE_ID == "flat" and not style.is_glass()
            assert style.stylesheet(style.palette("dark"), "current") == style.stylesheet(style.palette("dark"), "flat")
            us.set_setting("style", "glass"); assert us.load_style() == "glass"
            us.save_style("current"); assert us.get_setting("style") == "flat"
            us.set_setting("style", "weird"); assert us.load_style() == "flat"
            win = MainWindow()
            assert style.STYLE_ID == "flat"
            win.close()
            print("OK")
        """))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout)

    def test_glass_installs_and_uninstalls_live(self):
        r = _run_qt_script(BUILD + textwrap.dedent("""
            from PyQt6.QtWidgets import QGraphicsView
            from squigmatch.ui import glass_paint
            save_look("flat:dark:")
            win = MainWindow()
            win.resize(1200, 800); win.show(); settle()
            ws = win.workspaces["iem"]
            view = ws.graph.view
            assert not glass_paint.has_backdrop(win) and getattr(app, "_squigmatch_backdrops", None) is None
            assert view.cacheMode() == QGraphicsView.CacheModeFlag.CacheBackground
            for _ in range(2):          # twice: Glass and back must leave nothing behind, however often it is switched
                style.apply_look(app, "glass", "dark", "ocean"); settle()
                assert style.is_glass() and glass_paint.has_backdrop(win)
                assert app._squigmatch_backdrops is not None
                assert view.cacheMode() == QGraphicsView.CacheModeFlag.CacheNone and not view.viewport().autoFillBackground()
                assert "glassStrip" in app.styleSheet()
                style.apply_look(app, "flat", "dark", "ocean"); settle()
                assert not style.is_glass() and not glass_paint.has_backdrop(win)
                assert app._squigmatch_backdrops is None
                assert not win.findChildren(glass_paint._BackdropFilter)
                assert view.cacheMode() == QGraphicsView.CacheModeFlag.CacheBackground and not view.viewport().autoFillBackground()
                assert "glassStrip" not in app.styleSheet() and "glassPill" not in app.styleSheet()
            win.close()
            print("OK")
        """))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])


if __name__ == "__main__":
    unittest.main()
