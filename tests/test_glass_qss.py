"""The Glass style on Windows: the setting, the style sheet and the contrast-safe panel alpha (no widgets built)."""
import unittest
from pathlib import Path

from squigmatch.ui import glass_spec, style, themes, ui_settings

DATA = Path(__file__).resolve().parent / "data"


def _golden(theme: str) -> str:
    return (DATA / f"qss_current_{theme}.txt").read_bytes().decode("utf-8").replace("\r\n", "\n")


class _RestoreTheme(unittest.TestCase):
    def setUp(self):
        self._theme, self._style = style.THEME_ID, style.STYLE_ID

    def tearDown(self):
        style.set_theme(self._theme)
        style.set_style(self._style)


class CurrentStyleTests(unittest.TestCase):
    def test_current_qss_is_byte_identical(self):
        for t in style.THEMES:
            p = style.palette(t)
            golden = _golden(t)
            self.assertEqual(style.stylesheet(p, "current"), golden, t)
            self.assertEqual(style.stylesheet(p), golden, t)


class GlassQssTests(_RestoreTheme):
    def test_glass_qss_for_every_theme(self):
        for t in style.THEMES:
            style.set_theme(t)
            qss = style.stylesheet(style.palette(t), "glass")
            self.assertNotEqual(qss, _golden(t))
            card = next(l for l in qss.splitlines() if l.startswith("QFrame#card"))
            self.assertIn("rgba(", card)
            self.assertIn("border-radius: 18px", card)
            win = next(l for l in qss.splitlines() if l.startswith("QMainWindow > QWidget"))
            self.assertIn("background: transparent", win)

    def test_dialogs_are_transparent_so_the_backdrop_shows(self):
        for t in style.THEMES:
            style.set_theme(t)
            qss = style.stylesheet(style.palette(t), "glass")
            line = next(l for l in qss.splitlines() if l.startswith("QMessageBox, QInputDialog"))
            self.assertIn("background: transparent", line, t)
            self.assertNotIn("QMessageBox, QInputDialog { background: %s" % style.palette(t)["CARD"], qss)

    def test_edge_colour_follows_family(self):
        for t, want in (("dark", "#FFFFFF"), ("black", "#FFFFFF"), ("light", style.palette("light")["INK"])):
            style.set_theme(t)
            qss = style.stylesheet(style.palette(t), "glass")
            card = next(l for l in qss.splitlines() if l.startswith("QFrame#card"))
            edge = style.rgba(want, glass_spec.glass_values()["edge_alpha"])
            self.assertIn(f"border: 1px solid {edge}", card, t)

    def test_glass_falls_back_when_values_missing(self):
        real = glass_spec.glass_values
        glass_spec.glass_values = lambda: None
        try:
            style.set_style("glass")
            self.assertEqual(style.STYLE_ID, "flat")
            self.assertFalse(style.is_glass())
            p = style.palette("dark")
            self.assertEqual(style.stylesheet(p, "glass"), _golden("dark"))
        finally:
            glass_spec.glass_values = real

    def test_set_style(self):
        style.set_style("glass")
        self.assertTrue(style.is_glass())
        style.set_style("weird")
        self.assertEqual(style.STYLE_ID, "flat")
        self.assertFalse(style.is_glass())


def _all_cases():
    """(label, theme id, family) for the built-in themes, every preset in each family it allows, two extreme seeds."""
    cases = [(t, t, t) for t in style.THEMES]
    specs = list(themes.load_presets())
    specs += [themes.clean_spec({"name": n, "seed": s}) for n, s in (("white", "#FAFAFA"), ("black", "#050505"))]
    for spec in specs:
        seen = set()
        for choice in ("dark", "black", "light"):
            drawn = themes.resolve_family(spec, choice)
            if drawn in seen:
                continue
            seen.add(drawn)
            cases.append((f"{spec['name']}@{drawn}", f"test-{spec['name']}@{drawn}", drawn, spec))
    return cases


class ContrastTests(_RestoreTheme):
    def _register(self, case):
        if len(case) == 4:
            label, tid, family, spec = case
            style.register_theme(tid, family, themes.to_windows_palette(spec, family, style.PALETTES[family]),
                                 themes.colourfulness(spec))
        else:
            label, tid, family = case
        style.set_theme(tid)
        return label, tid

    def test_every_theme_readable_in_glass(self):
        n = 0
        for case in _all_cases():
            label, tid = self._register(case)
            a = style.glass_panel_alpha()
            self.assertLessEqual(a, glass_spec.MAX_ALPHA)
            p = style.palette(tid)
            for b in style.glass_backdrop_colours():
                ok = glass_spec.contrast_ratio(p["TEXT"], glass_spec.composite(p["CARD"], a, b)) >= 4.5
                self.assertTrue(ok or a == 0.85, (label, a, b))
            n += 1
        self.assertGreater(n, 10)

    PANEL_TEXTS = ("TEXT", "TEXT_2", "TEXT_3", "ACCENT_TEXT", "TERTIARY_TEXT", "ERROR_TEXT")

    def test_every_text_colour_reads_on_panels_strips_and_the_toolbar(self):
        """Every text colour the app draws on panels (body, secondary, caption, link, warning, error) reaches 4.5:1 over
        the panel / strip fill composited on every painted backdrop colour, unless it already fails on the plain window
        (skipped) or the alpha is at its 0.85 cap. The toolbar is painted at the strip alpha."""
        n = 0
        for case in _all_cases():
            label, tid = self._register(case)
            p = style.palette(tid)
            backs = style.glass_backdrop_colours()
            for what, a in (("panel", style.glass_panel_alpha()), ("strip/toolbar", style.glass_strip_alpha())):
                self.assertLessEqual(a, glass_spec.MAX_ALPHA)
                for key in self.PANEL_TEXTS:
                    if glass_spec.contrast_ratio(p[key], p["BG"]) < 4.5:
                        continue
                    for b in backs:
                        ok = glass_spec.contrast_ratio(p[key], glass_spec.composite(p["CARD"], a, b)) >= 4.5
                        self.assertTrue(ok or a == glass_spec.MAX_ALPHA, (label, what, key, b, a))
            self.assertGreaterEqual(style.glass_strip_alpha(), style.glass_panel_alpha())
            qss = style.stylesheet(p, "glass")
            toolbar = next(l for l in qss.splitlines() if l.startswith("QFrame#toolbar"))
            self.assertIn(style.rgba(p["CARD"], style.glass_strip_alpha()), toolbar, label)
            n += 1
        self.assertGreater(n, 10)

    def test_disabled_inputs_keep_the_input_fill_and_read_dimmer(self):
        """A disabled input is drawn on the same fill as an enabled one (Flat: FILL; Glass: FILL at the panel alpha over
        the panel over every backdrop colour); its text (TEXT_3) keeps at least 2.0:1 there and is dimmer than TEXT."""
        for case in _all_cases():
            label, tid = self._register(case)
            p = style.palette(tid)
            for look in ("flat", "glass"):
                qss = style.stylesheet(p, look)
                rule = next(l for l in qss.splitlines() if l.startswith("QLineEdit:disabled"))
                self.assertNotIn("background", rule, (label, look))
                self.assertIn(f"color: {p['TEXT_3']}", rule)
            fills = [p["FILL"]]
            a = style.glass_panel_alpha()
            for b in style.glass_backdrop_colours():
                panel = glass_spec.composite(p["CARD"], a, b)
                fills.append(glass_spec.composite(p["FILL"], a, panel))
            for f in fills:
                dim = glass_spec.contrast_ratio(p["TEXT_3"], f)
                self.assertGreaterEqual(dim, 2.0, (label, f))
                self.assertLess(dim, glass_spec.contrast_ratio(p["TEXT"], f), (label, f))

    def test_text_on_the_backdrop_reads_over_every_painted_blob(self):
        """D1b: body text (TEXT) keeps 4.5:1 over every blob at its peak (links and captions sit on frosted strips)."""
        n = 0
        for case in _all_cases():
            label, tid = self._register(case)
            p = style.palette(tid)
            peak = style.backdrop_peak_alpha()
            self.assertTrue(0.10 <= peak <= glass_spec.glass_values()["backdrop"]["stops"][0], (label, peak))
            for key in ("TEXT",):
                if glass_spec.contrast_ratio(p[key], p["BG"]) < 4.5:
                    continue
                for b in style.glass_blob_colours():
                    ok = glass_spec.contrast_ratio(p[key], glass_spec.composite(b, peak, p["BG"])) >= 4.5
                    self.assertTrue(ok or peak == 0.10, (label, key, b, peak))
            n += 1
        self.assertGreater(n, 10)

    def test_panel_alpha_is_checked_against_the_blob_as_painted(self):
        """D3: the panel alpha is solved over every text colour (TEXT_3 sets the dark ones), against the blob as painted
        (not at full strength)."""
        style.set_theme("dark")
        self.assertEqual(style.glass_panel_alpha(), 0.49)
        style.set_theme("black")
        self.assertEqual(style.glass_panel_alpha(), 0.44)
        style.set_theme("light")
        self.assertEqual(style.glass_panel_alpha(), 0.55)

    def test_colour_themes_have_their_own_blob_colours(self):
        """D2: a colour theme's blobs are its own primary / secondary / tertiary, not the system teal and pink."""
        base = style.PALETTES["dark"]
        for pid in ("forest", "mono"):
            spec = next(p for p in themes.load_presets() if p["id"] == pid)
            fam = themes.resolve_family(spec, "dark")
            pal = themes.to_windows_palette(spec, fam, style.PALETTES[fam])
            roles = themes.generate_roles(spec, fam != "light", true_black=(fam == "black"))
            self.assertEqual((pal["GLASS_PRIMARY"], pal["GLASS_SECONDARY"], pal["GLASS_TERTIARY"]),
                             (roles["primary"], roles["secondary"], roles["tertiary"]), pid)
            self.assertEqual(pal["GLASS_PRIMARY"], pal["ACCENT"])
        forest = next(p for p in themes.load_presets() if p["id"] == "forest")
        pal = themes.to_windows_palette(forest, "dark", base)
        self.assertNotEqual(pal["GLASS_SECONDARY"], base["GLASS_SECONDARY"])
        self.assertNotEqual(pal["GLASS_TERTIARY"], base["GLASS_TERTIARY"])

    def test_default_dark_blob_field_is_the_level_one_cap(self):
        style.set_theme("dark")
        self.assertEqual(style.backdrop_peak_alpha(), 0.32)   # the built-in dark is colourfulness 1: the wash cap 0.32 (it read 0.45 uncapped)

    def test_glass_strip_rule_is_a_frosted_panel_and_absent_in_current(self):
        for t in style.THEMES:
            style.set_theme(t)
            p = style.palette(t)
            a = style.glass_strip_alpha()
            qss = style.stylesheet(p, "glass")
            rule = next(l for l in qss.splitlines() if l.startswith("#glassStrip {"))
            self.assertIn(style.rgba(p["CARD"], a), rule)
            self.assertIn(f"border-radius: {style.RADIUS['chip']}px", rule)
            self.assertIn(f"color: {p['TEXT_2']}", next(l for l in qss.splitlines() if l.startswith("#glassStrip QLabel#caption")))
            self.assertIn("1px solid", rule)
            self.assertNotIn("glassStrip", style.stylesheet(p, "current"))

    def test_strip_text_reads_on_the_strip(self):
        """D1c: every colour a strip carries that reads on the plain window reads 4.5:1 on the strip (or it is capped)."""
        n = 0
        for case in _all_cases():
            label, tid = self._register(case)
            p = style.palette(tid)
            a = style.glass_strip_alpha()
            self.assertGreaterEqual(a, style.glass_panel_alpha())
            self.assertLessEqual(a, glass_spec.MAX_ALPHA)
            for key in ("TEXT", "TEXT_2", "ACCENT", "ACCENT_TEXT"):
                if glass_spec.contrast_ratio(p[key], p["BG"]) < 4.5:
                    continue
                for b in style.glass_backdrop_colours():
                    ok = glass_spec.contrast_ratio(p[key], glass_spec.composite(p["CARD"], a, b)) >= 4.5
                    self.assertTrue(ok or a == 0.85, (label, key, b, a))
            n += 1
        self.assertGreater(n, 10)

    def test_every_colour_strips_and_pills_carry_reads_as_painted(self):
        """N1/N1b: TEXT, TEXT_2, ACCENT, ACCENT_HOVER on strips reach 4.5:1 over the as-painted composite (blobs at the
        peak, and BG), unless the colour already fails on plain BG (skipped) or the strip alpha is at its 0.85 cap.
        TERTIARY (warning) and ERROR (danger) on the BG-filled status pill reach 4.5:1, or at least their own contrast on
        the plain window (Current), rounded to 2 dp; the pill alpha is at most 1.0 and has no other escape."""
        n = 0
        for case in _all_cases():
            label, tid = self._register(case)
            p = style.palette(tid)
            backs = style.glass_backdrop_colours()
            a = style.glass_strip_alpha()
            self.assertLessEqual(a, glass_spec.MAX_ALPHA)
            for key in ("TEXT", "TEXT_2", "ACCENT", "ACCENT_TEXT"):
                if glass_spec.contrast_ratio(p[key], p["BG"]) < 4.5:
                    continue
                for b in backs:
                    ok = glass_spec.contrast_ratio(p[key], glass_spec.composite(p["CARD"], a, b)) >= 4.5
                    self.assertTrue(ok or a == 0.85, (label, key, b, a))
            # the status pill is filled with BG and may go to 1.00: each colour reaches 4.5, or at least its own
            # contrast on the plain window (what Current gives it), rounded to 2 dp
            pa = style.glass_status_pill_alpha()
            self.assertLessEqual(pa, 1.0)
            for key in ("TERTIARY", "ERROR"):
                own = round(glass_spec.contrast_ratio(p[key], p["BG"]), 2)
                for b in backs:
                    got = round(glass_spec.contrast_ratio(p[key], glass_spec.composite(p["BG"], pa, b)), 2)
                    self.assertTrue(got >= 4.5 or got >= own, (label, key, b, pa, got, own))
            n += 1
        self.assertGreater(n, 10)

    def test_status_pill_rule_and_red_on_apple_dark(self):
        style.set_theme("dark")
        p = style.palette("dark")
        a = style.glass_status_pill_alpha()
        self.assertEqual(a, 0.14)                      # the family start: ERROR reads its plain-window contrast over the capped (0.32) blobs already
        own = glass_spec.contrast_ratio(p["ERROR"], p["BG"])
        for b in style.glass_backdrop_colours():
            self.assertGreaterEqual(round(glass_spec.contrast_ratio(p["ERROR"], glass_spec.composite(p["BG"], a, b)), 2),
                                    min(4.5, round(own, 2)))
        qss = style.stylesheet(p, "glass")
        rule = next(l for l in qss.splitlines() if l.startswith('QLabel[glassPill="true"]'))
        self.assertIn(style.rgba(p["BG"], a), rule)
        self.assertIn(f"border-radius: {style.RADIUS['chip']}px", rule)
        self.assertIn("1px solid", rule)
        self.assertNotIn("glassPill", style.stylesheet(p, "current"))
        style.set_theme("light")
        self.assertLessEqual(style.glass_status_pill_alpha(), 1.0)

    def test_peak_is_cached_per_palette(self):
        style._peak_cached.cache_clear()
        style.set_theme("dark")
        first = style.backdrop_peak_alpha()
        for _ in range(50):
            self.assertEqual(style.backdrop_peak_alpha(), first)
        info = style._peak_cached.cache_info()
        self.assertEqual((info.misses, info.hits), (1, 50))
        style.set_theme("light")
        style.backdrop_peak_alpha()
        self.assertEqual(style._peak_cached.cache_info().misses, 2)

    def test_built_in_themes_blobs_are_primary_secondary_tertiary(self):
        for t in style.THEMES:
            p = style.palette(t)
            self.assertEqual((p["GLASS_PRIMARY"], p["GLASS_SECONDARY"], p["GLASS_TERTIARY"]),
                             (p["ACCENT"], themes.default_roles(t)["secondary"], p["TERTIARY"]), t)

    def test_current_style_sheet_never_mentions_the_glass_keys(self):
        for t in style.THEMES:
            qss = style.stylesheet(style.palette(t), "current")
            for hexa in ("GLASS_PRIMARY", "GLASS_SECONDARY", "GLASS_TERTIARY"):
                self.assertNotIn(hexa, qss)
            self.assertEqual(qss, _golden(t))

    def test_start_alpha_follows_family(self):
        g = glass_spec.glass_values()
        style.set_theme("dark")
        self.assertGreaterEqual(style.glass_panel_alpha(), g["panel_alpha_dark"])
        style.set_theme("light")
        self.assertGreaterEqual(style.glass_panel_alpha(), g["panel_alpha_light"])


class SettingTests(unittest.TestCase):
    def test_style_setting_round_trip(self):
        # tests/__init__.py points SQUIGMATCH_HOME (hence ui.json) at a temp folder
        self.assertIn("squigmatch-test", str(ui_settings.ui_path()))
        before = ui_settings.get_setting("style", None)
        try:
            self.assertTrue(ui_settings.save_style("glass"))
            self.assertEqual(ui_settings.load_style(), "glass")
            ui_settings.set_setting("style", "weird")
            self.assertEqual(ui_settings.load_style(), "flat")
            ui_settings.set_setting("style", 7)
            self.assertEqual(ui_settings.load_style(), "flat")
            self.assertFalse(ui_settings.save_style("weird") and ui_settings.load_style() == "weird")
        finally:
            ui_settings.set_setting("style", before if before is not None else "current")

    def test_default_is_current(self):
        data = ui_settings.load_ui()
        data.pop("style", None)
        self.assertTrue(ui_settings.save_ui(data))
        self.assertEqual(ui_settings.load_style(), "flat")


if __name__ == "__main__":
    unittest.main()
