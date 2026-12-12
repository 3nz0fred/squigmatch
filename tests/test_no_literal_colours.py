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
OLD_KEYS = "GREEN ORANGE YELLOW RED PINK PURPLE TEAL INDIGO".split()
HEX = re.compile(r"#[0-9A-Fa-f]{6}(?:[0-9A-Fa-f]{2})?\b")
OLD = re.compile(r"(?:\b(?:style|c|p|colours|pal|palette|self\._palette)\.|\[[\"'])(%s)\b" % "|".join(OLD_KEYS))


class NoLiteralColours(unittest.TestCase):
    def _files(self):
        return [f for f in sorted(UI.glob("*.py")) if f.name not in SKIP and f.name not in ALLOW]

    def test_no_hex_literals_outside_the_allow_list(self):
        bad = []
        for f in self._files():
            for n, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
                for m in HEX.findall(line):
                    if m.lower() not in SHADING:
                        bad.append(f"{f.name}:{n}: {m}")
        self.assertEqual(bad, [], "hex literals; use a palette key")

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
