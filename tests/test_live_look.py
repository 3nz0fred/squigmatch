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
# the same mode and material, another colour theme: the switch the theme gallery makes most often
SAME_MODE_PAIRS = [
    ("flat:dark:ocean", "flat:dark:sunset"),
    ("glass:dark:default", "glass:dark:forest"),
    ("flat:light:ocean", "flat:light:colourful"),
    ("flat:dark:", "flat:dark:ocean"),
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
    win.device_tab._discover = lambda: []      # no real USB device: one plugged in would change the Fit EQ card mid-run
    win.device_tab._discover_presence = lambda: []   # nor the presence scan (bound at construction, so set it too)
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
    ed = win.eq_editor

    def paint_every_tab():
        for i in range(win.tabs.count()):      # each tab, and the EQ editor's three views, are painted (and cached)
            win.tabs.setCurrentIndex(i)
            if i == 3:
                for view in (1, 2, 0):
                    ed.view_seg.set_current(view)
                    ed._show_view(view)
                    settle(10)
            settle(15)
            win.grab()
        win.tabs.setCurrentIndex(0)
        settle(10)
    paint_every_tab()                          # in look A, in the fresh run too: only then can a stale cache show
    if switch_to:
        save_look(switch_to)
        style.apply_look(app, *look_of(switch_to))
        settle()
    def settled_grab(path):
        # grab until two grabs in a row are identical (Glass backdrops, caches and queued repaints settle at their own
        # pace under load), then save: the picture must not depend on how busy the machine is
        previous = None
        for _ in range(150):
            app.processEvents()
            time.sleep(0.02)
            img = win.grab().toImage()
            if previous is not None and img == previous:
                break
            previous = img
        assert img.save(path, "PNG")

    n = win.tabs.count()
    for i in range(n):                         # every tab: a window grabs only the one that shows
        win.tabs.setCurrentIndex(i)
        settle(15)
        settled_grab(f"{out}-{i}.png")
    win.tabs.setCurrentIndex(3)                # and the EQ editor's Faders view
    ed.view_seg.set_current(1)
    ed._show_view(1)
    settle(15)
    settled_grab(f"{out}-{n}.png")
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
    TABS = 6         # the five tabs, then the EQ editor in its Faders view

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
            for a, b in PAIRS + SAME_MODE_PAIRS:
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

    def test_links_stay_readable_after_a_live_switch(self):
        r = _run_qt_script(BUILD + textwrap.dedent("""
            from PyQt6.QtGui import QColor, QImage
            from PyQt6.QtWidgets import QLabel
            import numpy as np
            from squigmatch.ui.settings_window import SettingsWindow
            from squigmatch.ui.preset_window import PresetWindow

            def lum(c):
                ch = [v / 255 for v in (c.red(), c.green(), c.blue())]
                ch = [v / 12.92 if v <= 0.03928 else ((v + 0.055) / 1.055) ** 2.4 for v in ch]
                return 0.2126 * ch[0] + 0.7152 * ch[1] + 0.0722 * ch[2]

            def contrast(a, b):
                hi, lo = sorted((lum(QColor(a)), lum(QColor(b))), reverse=True)
                return (hi + 0.05) / (lo + 0.05)

            def link_pixel(label):
                # the pixel nearest the palette's link colour in the label's grab, and the background beside it
                img = label.grab().toImage().convertToFormat(QImage.Format.Format_RGB32)
                want = QColor(style.ACCENT_TEXT)
                best, where = 10 ** 9, None
                for y in range(img.height()):
                    for x in range(img.width()):
                        c = QColor(img.pixel(x, y))
                        d = abs(c.red() - want.red()) + abs(c.green() - want.green()) + abs(c.blue() - want.blue())
                        if d < best:
                            best, where = d, (x, y)
                return QColor(img.pixel(*where)), best

            def check(tag):
                for name, label in (("settings link", dlg.about_link), ("presets credits", pw.credits_lbl)):
                    colour, dist = link_pixel(label)
                    ratio = contrast(colour.name(), style.BG)
                    assert dist <= 24 and ratio >= 4.5, (tag, name, colour.name(), dist, round(ratio, 2))

            save_look("flat:dark:")
            win = MainWindow()
            win.resize(1500, 900); win.show(); settle()
            ws = win.workspaces["iem"]
            dlg = SettingsWindow(win.devices, ws, parent=win)
            dlg.show()
            pw = PresetWindow(win.eq_editor, win.show_editor_tab, parent=win)
            pw.show()
            settle()
            check("dark at start")
            style.apply_look(app, "flat", "light", ""); settle()
            check("dark -> light")
            style.apply_look(app, "flat", "dark", ""); settle()
            check("light -> dark")
            style.apply_look(app, "glass", "light", "ocean"); settle()
            check("dark -> glass light ocean")
            dlg.close(); pw.close(); win.close()
            print("OK", flush=True)
            os._exit(0)
        """))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_look_listeners_do_not_leak(self):
        r = _run_qt_script(BUILD + textwrap.dedent("""
            from PyQt6.QtWidgets import QWidget
            base_listeners, base_receivers = style.listener_count(), style.LOOK.receivers(style.LOOK.changed)
            calls = []

            class W(QWidget):
                def restyle(self):
                    calls.append(self)
            widgets = []
            for _ in range(500):
                w = W()
                style.on_look(w, w.restyle)
                widgets.append(w)
            style.apply_look(app, "flat", "dark", ""); settle(2)
            assert len(calls) == 500 and style.listener_count() == base_listeners + 500
            kept = widgets[0]
            for w in widgets[1:]:
                w.deleteLater()
            del widgets, w
            settle(5)
            calls.clear()
            style.apply_look(app, "flat", "light", ""); settle(2)
            assert calls == [kept], len(calls)                   # the destroyed ones are never called
            assert style.listener_count() == base_listeners + 1, style.listener_count()
            kept.deleteLater(); del kept, calls[:]
            settle(5)
            style.apply_look(app, "flat", "dark", ""); settle(2)
            assert style.listener_count() == base_listeners, style.listener_count()
            assert style.LOOK.receivers(style.LOOK.changed) == base_receivers
            print("OK", flush=True)
            os._exit(0)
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
