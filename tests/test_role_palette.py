"""The Windows palettes are Material roles through one mapper (themes.roles_to_palette)."""
import unittest

from squigmatch.ui import style, themes

MAPPED = {  # palette key -> role
    "BG": "surface", "CARD": "surfaceContainerLow", "FILL": "surfaceContainerHigh",
    "FILL_HOVER": "surfaceContainerHighest", "CARD_BORDER": "outlineVariant", "SEPARATOR": "outlineVariant",
    "TEXT": "onSurface", "TEXT_2": "onSurfaceVariant", "TEXT_3": "outline", "ACCENT": "primary",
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
                                           "CURVE_ERROR", "SIDE_COLOUR"})
PAIRS = (("TEXT", "BG"), ("TEXT", "CARD"), ("TEXT", "FILL"), ("TEXT_2", "BG"), ("TEXT_2", "CARD"),
         ("ON_ACCENT", "ACCENT"), ("SEGMENT_ON_TEXT", "SEGMENT_ON"),
         ("ON_SECONDARY_CONTAINER", "SECONDARY_CONTAINER"), ("ON_TERTIARY_CONTAINER", "TERTIARY_CONTAINER"),
         ("ON_ERROR_CONTAINER", "ERROR_CONTAINER"), ("ERROR", "CARD"),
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

    def test_unchecked_placebo_segment_reads_on_the_segmented_fill(self):
        """The unchecked placebo segment is TERTIARY pulled 30% toward TEXT, drawn on FILL."""
        for label, p in _all_palettes():
            self.assertGreaterEqual(themes.contrast_ratio(themes.mix(p["TERTIARY"], p["TEXT"], 0.3), p["FILL"]), 4.5, label)

    def test_text_pairs_readable(self):
        for label, p in _all_palettes():
            for fg, bg in PAIRS:
                self.assertGreaterEqual(themes.contrast_ratio(p[fg], p[bg]), 4.5, (label, fg, bg))


if __name__ == "__main__":
    unittest.main()
