"""Neighbouring panels never touch: every pair of cards side by side (or one above the other) on every main tab and
in the Presets window is at least style.GAP apart, in Flat and Glass. (The QSS width of a QSplitter handle is ignored
by Qt, so the graph and Fit EQ cards once sat about 2 px apart.)"""
import json
import os
import textwrap
import unittest

from tests.test_audio_and_ui import _run_qt_script
from tests.test_settings_ui import HEADER

SCRIPT = HEADER + textwrap.dedent("""
    import json, os
    from PyQt6.QtCore import QPoint
    from PyQt6.QtWidgets import QFrame
    us.save_style(os.environ["LOOK"])
    us.set_setting("theme", "dark")
    win = MainWindow()
    win.resize(1720, 1040)
    win.show()

    def settle():
        for _ in range(40):
            app.processEvents()
            time.sleep(0.01)

    def cards(top):
        out = []
        for w in top.findChildren(QFrame):
            if w.objectName() == "card" and w.isVisible() and w.width() > 0 and w.height() > 0:
                p = w.mapTo(top, QPoint(0, 0))
                out.append([p.x(), p.y(), w.width(), w.height()])
        return out

    result = {"gap": style.GAP, "tabs": {}}
    for i in range(win.tabs.count()):
        win.tabs.setCurrentIndex(i)
        settle()
        result["tabs"][win.tabs.tabText(i)] = cards(win)
    win.open_presets() if hasattr(win, "open_presets") else None
    pw = getattr(win, "presets_window", None)
    if pw is not None:
        pw.resize(1200, 800)
        pw.show()
        settle()
        result["tabs"]["Presets window"] = cards(pw)
    print(json.dumps(result))
""")


def _pairs_too_close(rects, gap):
    """Pairs of cards that are side by side (their vertical spans overlap) or stacked (their horizontal spans
    overlap) with less than `gap` between them. A card inside another card is not a neighbour."""
    bad = []
    for i, a in enumerate(rects):
        for b in rects[i + 1:]:
            ax0, ay0, ax1, ay1 = a[0], a[1], a[0] + a[2], a[1] + a[3]
            bx0, by0, bx1, by1 = b[0], b[1], b[0] + b[2], b[1] + b[3]
            nested = (ax0 <= bx0 and ay0 <= by0 and ax1 >= bx1 and ay1 >= by1) or \
                     (bx0 <= ax0 and by0 <= ay0 and bx1 >= ax1 and by1 >= ay1)
            if nested:
                continue
            v_overlap = min(ay1, by1) - max(ay0, by0) > 0
            h_overlap = min(ax1, bx1) - max(ax0, bx0) > 0
            if v_overlap and not h_overlap:
                if max(ax0, bx0) - min(ax1, bx1) < gap - 1:
                    bad.append((a, b, "side by side"))
            elif h_overlap and not v_overlap:
                if max(ay0, by0) - min(ay1, by1) < gap - 1:
                    bad.append((a, b, "stacked"))
            elif h_overlap and v_overlap:
                bad.append((a, b, "overlapping"))
    return bad


class CardGapTests(unittest.TestCase):
    def _check(self, look):
        r = _run_qt_script(SCRIPT, LOOK=look)
        self.assertEqual(r.returncode, 0, r.stderr[-2000:])
        data = json.loads(r.stdout.strip().splitlines()[-1])
        self.assertGreaterEqual(len(data["tabs"]), 5)
        for tab, rects in data["tabs"].items():
            with self.subTest(look=look, tab=tab):
                self.assertEqual(_pairs_too_close(rects, data["gap"]), [], f"{tab}: cards closer than {data['gap']} px")

    def test_flat(self):
        self._check("flat")

    def test_glass(self):
        self._check("glass")


if __name__ == "__main__":
    unittest.main()
