"""The Windows palettes are Material roles through one mapper (themes.roles_to_palette)."""
import unittest
from pathlib import Path

from squigmatch.ui import style, themes

MAPPED = {  # palette key -> role
    "BG": "surface", "CARD": "surfaceContainerLow", "FILL": "surfaceContainerHigh",
    "FILL_HOVER": "surfaceContainerHighest", "CARD_BORDER": "outlineVariant", "SEPARATOR": "outlineVariant",
    "TEXT": "onSurface", "TEXT_2": "onSurfaceVariant", "ACCENT": "primary",
    "ON_ACCENT": "onPrimary", "SEGMENT_ON": "secondaryContainer", "SEGMENT_ON_TEXT": "onSecondaryContainer",
    "GLASS_PRIMARY": "primary", "GLASS_SECONDARY": "secondary", "GLASS_TERTIARY": "tertiary",
    "PRIMARY_CONTAINER": "primaryContainer", "ON_PRIMARY_CONTAINER": "onPrimaryContainer",
    "SECONDARY_CONTAINER": "secondaryContainer", "ON_SECONDARY_CONTAINER": "onSecondaryContainer",
    "TERTIARY": "tertiary", "TERTIARY_CONTAINER": "tertiaryContainer", "ON_TERTIARY_CONTAINER": "onTertiaryContainer",
    "ERROR": "error", "ERROR_CONTAINER": "errorContainer", "ON_ERROR_CONTAINER": "onErrorContainer",
    "OUTLINE": "outline",
}
OLD_KEYS = "GREEN ORANGE YELLOW RED PINK PURPLE TEAL INDIGO".split()
EVERY_KEY = (set(MAPPED) | {"FILL_PRESSED", "ACCENT_HOVER", "INK", "SOURCE", "TARGET", "POST", "EQ",
                                           "CURVE_ERROR", "TEXT_3", "SIDE_COLOUR", "ACCENT_TEXT", "TERTIARY_TEXT", "ERROR_TEXT"})
PAIRS = (("TEXT", "BG"), ("TEXT", "CARD"), ("TEXT", "FILL"), ("TEXT_2", "BG"), ("TEXT_2", "CARD"),
         ("TEXT_3", "BG"), ("TEXT_3", "CARD"), ("TEXT_3", "FILL"), ("TEXT_3", "BAND_TOP"),
         ("ON_ACCENT", "ACCENT"), ("SEGMENT_ON_TEXT", "SEGMENT_ON"),
         ("ON_SECONDARY_CONTAINER", "SECONDARY_CONTAINER"), ("ON_TERTIARY_CONTAINER", "TERTIARY_CONTAINER"),
         ("ON_ERROR_CONTAINER", "ERROR_CONTAINER"), ("ERROR", "CARD"),
         ("ON_PRIMARY_CONTAINER", "PRIMARY_CONTAINER"), ("ON_ERROR_CONTAINER", "ERROR_CONTAINER"),
         ("ACCENT_TEXT", "FILL"), ("TERTIARY_TEXT", "FILL"), ("ERROR_TEXT", "FILL"),
         ("ACCENT_TEXT", "CARD"), ("TERTIARY_TEXT", "CARD"), ("ERROR_TEXT", "CARD"),
         ("ACCENT", "CARD"), ("TERTIARY", "CARD"), ("TERTIARY", "BG"), ("ERROR", "BG"), ("ACCENT", "BG"))


def _all_palettes():
    out = [(t, style.palette(t)) for t in style.THEMES]
    specs = list(themes.load_presets())
    specs.append(themes.clean_spec({"name": "old light", "seed": "#3366CC", "mode": "light"}))
    specs.append(themes.clean_spec({"name": "old dark", "seed": "#CC3366", "mode": "dark"}))
    for spec in specs:
        seen = set()
        for choice in style.THEMES:
            fam = themes.resolve_family(spec, choice)
            if fam in seen:
                continue
            seen.add(fam)
            out.append((f"{spec['name']}@{fam}", themes.to_windows_palette(spec, fam, style.PALETTES[fam])))
    return out


class RolePaletteTests(unittest.TestCase):
    def test_builtins_equal_android(self):
        for fam in style.THEMES:
            roles, p = themes.default_roles(fam), style.palette(fam)
            for key, role in MAPPED.items():
                self.assertEqual(p[key], roles[role], (fam, key))
            self.assertFalse(set(OLD_KEYS) & set(p), fam)

    def test_curves_follow_chart(self):
        for fam in style.THEMES:
            chart, p = themes.default_chart(fam == "light"), style.palette(fam)
            self.assertEqual((p["SOURCE"], p["TARGET"], p["POST"], p["EQ"], p["CURVE_ERROR"]),
                             (chart["source"], chart["target"], chart["post"], chart["eq"], chart["error"]), fam)
            self.assertEqual(p["SIDE_COLOUR"], {"source": p["SOURCE"], "target": p["TARGET"]})

    def test_generated_theme_uses_the_same_mapper(self):
        spec = next(p for p in themes.load_presets() if p["id"] == "forest")
        roles = themes.generate_roles(spec, True, true_black=False)
        self.assertEqual(themes.to_windows_palette(spec, "dark", style.PALETTES["dark"]),
                         themes.roles_to_palette(roles, "dark", themes.default_chart(False)))

    def test_every_palette_has_every_key(self):
        cases = _all_palettes()
        self.assertGreater(len(cases), 20)
        for label, p in cases:
            self.assertFalse(EVERY_KEY - set(p), (label, EVERY_KEY - set(p)))
            self.assertFalse(set(OLD_KEYS) & set(p), label)

    def test_text_variants_equal_the_role_when_it_already_reads(self):
        for label, p in _all_palettes():
            for key, role in (("ACCENT_TEXT", "ACCENT"), ("TERTIARY_TEXT", "TERTIARY"), ("ERROR_TEXT", "ERROR")):
                if themes.contrast_ratio(p[role], p["FILL"]) >= 4.5:
                    self.assertEqual(p[key], p[role], (label, key))

    @unittest.skipUnless((Path(__file__).resolve().parent.parent / "android/shared/src/commonMain/kotlin/app/squigmatch/"
                          "shared/device/ui/SharedDeviceParts.kt").exists(), "the Android source is only present in a repository checkout")
    def test_compare_colours_are_androids_in_order_and_never_accent(self):
        import re
        from pathlib import Path
        kt = (Path(__file__).resolve().parent.parent / "android/shared/src/commonMain/kotlin/app/squigmatch/shared/"
              "device/ui/SharedDeviceParts.kt").read_text(encoding="utf-8")
        block = kt[kt.index("fun comparePalette"):]
        want = ["#" + h for h in re.findall(r"Color\(0xFF([0-9A-Fa-f]{6})\)", block[:300])][:6]
        self.assertEqual([c.upper() for c in style.COMPARE_COLOURS], [c.upper() for c in want])
        for _, p in _all_palettes():
            self.assertNotIn(p["ACCENT"], style.COMPARE_COLOURS)

    def test_text_3_is_distinct_from_text_2(self):
        for label, p in _all_palettes():
            self.assertGreaterEqual(themes.contrast_ratio(p["TEXT_3"], p["TEXT_2"]), 1.1, label)

    def test_pill_and_stop_hover_pairs(self):
        for label, p in _all_palettes():
            hover = themes.mix(p["ERROR_CONTAINER"], p["ON_ERROR_CONTAINER"], 0.08)
            self.assertGreaterEqual(themes.contrast_ratio(p["ON_ERROR_CONTAINER"], hover), 4.5, label)

    def test_text_pairs_readable(self):
        for label, p in _all_palettes():
            p = dict(p, BAND_TOP=themes.mix(p["CARD"], p["INK"], 0.10))
            for fg, bg in PAIRS:
                self.assertGreaterEqual(themes.contrast_ratio(p[fg], p[bg]), 4.5, (label, fg, bg))


if __name__ == "__main__":
    unittest.main()
