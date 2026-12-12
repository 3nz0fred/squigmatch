"""Every Windows colour comes from a Material role: no hex literals and no iOS colour keys in the widgets."""
import re
import unittest
from pathlib import Path

from squigmatch.ui import style

UI = Path(__file__).resolve().parent.parent / "squigmatch" / "ui"
SKIP = {"style.py", "themes.py"}   # the palette itself
ALLOW = {
    "icon.py": "the app icon's own brand colours (not part of any theme)",
    "theme_editor.py": "SWATCHES: the seed-colour picks offered in the theme editor",
}
# Pure white and pure black are light and shadow shading (always with an alpha) or the "white ink on a dark
# surface"; they are not theme colours.
SHADING = {"#ffffff", "#000000"}
# An opaque white or black QColor (no alpha) is ink or a fill, not shading: it must be a role, unless listed here.
OPAQUE = re.compile(r'QColor\([^()]*"#(?:FFFFFF|000000)"[^()]*\)')
OPAQUE_ALLOW = {   # (file, text of the line) -> reason
    ("eq_editor.py", 'stops = (QColor("#FFFFFF"), QColor("#F1F1F5"), QColor("#C9C9D0"))'): "mirrors Android knob body (EqBandViews.kt)",
    ("eq_editor.py", 'QColor(style.TEXT) if light else QColor("#FFFFFF")'): "the dot on the dark knob cap (Glass painter)",
    ("eq_editor.py", 'p.setPen(QColor(style.TEXT if light else "#FFFFFF"))'): "the ball number: Android's Color.White (GlassControlsTest)",
    ("glass_paint.py", 'edge = QColor(colours["INK"] if light else "#FFFFFF")'): "Glass edge: alpha is set on the next line",
    ("glass_paint.py", 'top = QColor("#FFFFFF")'): "Glass top highlight: alpha is set on the next line",
    ("loading.py", 'col = QColor(c["text"] if c["light"] else "#FFFFFF")'): "Glass ring: alpha is set on the next line",
    ("loading.py", 'top = QColor("#FFFFFF")'): "Glass top highlight: alpha is set on the next line",
    ("widgets.py", 'c = QColor(style.INK if style.THEME == "light" else "#FFFFFF")'): "glass_edge: alpha is set on the next line",
}
HEX_ALLOW = {   # (file, literal) -> reason
    ("eq_editor.py", "#F1F1F5"): "mirrors Android knob body (EqBandViews.kt)",
    ("eq_editor.py", "#C9C9D0"): "mirrors Android knob body (EqBandViews.kt)",
}
OLD_KEYS = "GREEN ORANGE YELLOW RED PINK PURPLE TEAL INDIGO".split()
HEX = re.compile(r"#[0-9A-Fa-f]{6}(?:[0-9A-Fa-f]{2})?\b")
OLD = re.compile(r"(?:\b(?:style|c|p|colours|pal|palette|self\._palette)\.|\[[\"'])(%s)\b" % "|".join(OLD_KEYS))


@unittest.skipUnless((UI / "style.py").exists(), "the UI sources are only present in a repository checkout")
class NoLiteralColours(unittest.TestCase):
    def _files(self):
        return [f for f in sorted(UI.glob("*.py")) if f.name not in SKIP and f.name not in ALLOW]

    def test_no_hex_literals_outside_the_allow_list(self):
        bad, used = [], set()
        for f in self._files():
            for n, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
                for m in HEX.findall(line):
                    if (f.name, m.upper()) in HEX_ALLOW:
                        used.add((f.name, m.upper()))
                    elif m.lower() not in SHADING:
                        bad.append(f"{f.name}:{n}: {m}")
        self.assertEqual(bad, [], "hex literals; use a palette key")
        self.assertEqual(set(HEX_ALLOW) - used, set(), "stale hex allow-list entries")

    def test_the_scan_sees_the_files(self):
        self.assertGreater(len(self._files()), 15)

    def test_no_opaque_white_or_black_outside_the_list(self):
        bad, used = [], set()
        for f in self._files():
            for n, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
                if not OPAQUE.search(line):
                    continue
                key = next((k for k in OPAQUE_ALLOW if k[0] == f.name and k[1] in line), None)
                if key:
                    used.add(key)
                else:
                    bad.append(f"{f.name}:{n}: {line.strip()}")
        self.assertEqual(bad, [], "opaque white/black ink or fill; use a role (ON_ACCENT, ...)")
        self.assertEqual(set(OPAQUE_ALLOW) - used, set(), "stale allow-list entries")

    def test_allow_list_entries_have_reasons_and_exist(self):
        for name, why in ALLOW.items():
            self.assertTrue((UI / name).exists(), name)
            self.assertTrue(why)

    def test_no_reads_of_the_old_ios_keys(self):
        bad = []
        for f in sorted(UI.glob("*.py")):
            for n, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
                if OLD.search(line):
                    bad.append(f"{f.name}:{n}: {line.strip()[:80]}")
        self.assertEqual(bad, [])

    def test_old_keys_are_gone_from_every_palette(self):
        for t in style.THEMES:
            p = style.palette(t)
            self.assertFalse([k for k in OLD_KEYS if k in p], t)
        for k in OLD_KEYS:
            self.assertFalse(hasattr(style, k), k)


if __name__ == "__main__":
    unittest.main()
