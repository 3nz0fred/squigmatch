"""Colour themes: the generator, the shared presets file, saved themes, and applying one through the style sheet."""
import json
import textwrap
import unittest

from squigmatch.ui import themes
from tests.test_audio_and_ui import _run_qt_script
from tests.test_settings_ui import HEADER

PAIRS = [("onSurface", "surface"), ("onSurface", "surfaceContainerHighest"), ("onSurfaceVariant", "surface"),
         ("onSurfaceVariant", "surfaceContainerHighest"), ("onPrimary", "primary"),
         ("onPrimaryContainer", "primaryContainer"), ("onSecondary", "secondary"),
         ("onSecondaryContainer", "secondaryContainer"), ("onTertiary", "tertiary"),
         ("onTertiaryContainer", "tertiaryContainer"), ("onError", "error"), ("onErrorContainer", "errorContainer"),
         ("inverseOnSurface", "inverseSurface"), ("primary", "surface")]


class GeneratorTests(unittest.TestCase):
    def test_tone_is_the_requested_lightness(self):
        for hue, sat in ((0, 0.8), (130, 0.5), (250, 1.0), (300, 0.3)):
            for tone in (10, 30, 50, 80, 95):
                colour = themes.tone_hex(hue, sat, tone)
                self.assertAlmostEqual(themes.lstar(themes.luminance(colour)), tone, delta=0.8, msg=(hue, sat, tone))
        self.assertEqual(themes.tone_hex(10, 1, 0), "#000000")
        self.assertEqual(themes.tone_hex(10, 1, 100), "#FFFFFF")
        # a grey palette: tone 50 of any hue with no saturation is the L* 50 grey
        self.assertEqual(themes.tone_hex(0, 0.0, 50), "#777777")

    def test_golden_values_in_the_shared_file(self):
        from squigmatch import data_files
        data = json.loads(data_files.read_text("themes.json"))
        self.assertGreaterEqual(len(data["golden"]), 6)
        for case in data["golden"]:
            roles = themes.generate_roles(case["spec"], case["dark"])
            self.assertEqual(roles, case["roles"], case["spec"])

    def test_text_contrast_for_every_preset_in_light_and_dark(self):
        presets = themes.load_presets()
        self.assertTrue({"default", "colourful", "ocean", "forest", "sunset", "mono", "high-contrast"} <=
                        {p["id"] for p in presets})
        for p in presets:
            for dark in (False, True):
                for black in ((False, True) if dark else (False,)):
                    roles = themes.generate_roles(p, dark, black)
                    for fg, bg in PAIRS:
                        if (fg, bg) == ("primary", "surface") and False:
                            continue
                        ratio = themes.contrast_ratio(roles[fg], roles[bg])
                        self.assertGreaterEqual(ratio, 4.5, f"{p['id']} dark={dark} black={black} {fg}/{bg} {ratio:.2f}")

    def test_true_black_and_colourful_surfaces(self):
        spec = {"name": "x", "seed": "#6D3FE0", "variant": "colourful", "trueBlack": True}
        self.assertEqual(themes.generate_roles(spec, True)["surface"], "#000000")
        self.assertNotEqual(themes.generate_roles(spec, False)["surface"], "#000000")
        light = themes.generate_roles(spec, False)
        for role, least in (("surface", 0.04), ("surfaceContainerHighest", 0.1)):
            r, g, b = themes.hex_to_rgb(light[role])
            self.assertGreater(max(r, g, b) - min(r, g, b), least, role)   # visibly tinted, not grey
        mono = themes.generate_roles({"name": "m", "seed": "#FF0000", "variant": "mono"}, False)
        self.assertEqual(mono["primary"][1:3], mono["primary"][3:5])  # grey: r == g

    def test_clean_spec_rejects_bad_input(self):
        self.assertIsNone(themes.clean_spec(None))
        self.assertIsNone(themes.clean_spec({"name": "a", "seed": "red"}))
        self.assertIsNone(themes.clean_spec({"name": " ", "seed": "#112233"}))
        spec = themes.clean_spec({"name": "a", "seed": "#abcdef", "contrast": "ultra", "mode": 5, "tertiary": "nope",
                                  "secondary": "#123456", "trueBlack": "yes"})
        self.assertEqual(spec, {"name": "a", "seed": "#ABCDEF", "contrast": "standard", "mode": "system",
                                "trueBlack": False, "variant": "standard", "secondary": "#123456"})

    def test_presets_have_colourfulness_in_gallery_order(self):
        presets = themes.load_presets()
        self.assertEqual([p["id"] for p in presets],
                         ["mono", "high-contrast", "default", "ocean", "forest", "sunset", "colourful"])
        self.assertEqual([themes.colourfulness(p) for p in presets], [0, 0, 1, 1, 2, 3, 3])

    def test_names(self):
        names = {p["id"]: p["name"] for p in themes.load_presets()}
        self.assertEqual(names["mono"], "Graphite")
        self.assertEqual(names["default"], "Slate")

    def test_wash_cap_bounds_the_peak(self):
        from squigmatch.ui import glass_spec, style
        glass = glass_spec.glass_values()
        caps = glass["backdrop"]["wash_cap"]
        self.assertEqual(caps, [0.20, 0.32, 0.44, 0.55])
        for spec in themes.load_presets():
            level = themes.colourfulness(spec)
            for family in ("dark", "light"):
                p = themes.to_windows_palette(spec, family, style.PALETTES[family])
                self.assertLessEqual(style.backdrop_peak_alpha_for(p, level), caps[level], (spec["id"], family))

    def test_custom_theme_colourfulness_default(self):
        self.assertEqual(themes.colourfulness(themes.clean_spec({"name": "a", "seed": "#112233"})), 1)
        self.assertEqual(themes.colourfulness(
            themes.clean_spec({"name": "a", "seed": "#112233", "variant": "colourful"})), 3)
        self.assertEqual(themes.colourfulness(
            themes.clean_spec({"name": "a", "seed": "#112233", "variant": "mono"})), 1)
        # a stored value is never read from a custom theme's JSON
        self.assertEqual(themes.colourfulness(
            themes.clean_spec({"name": "a", "seed": "#112233", "colourfulness": 0})), 1)

    def test_family_resolution(self):
        self.assertEqual(themes.resolve_family({"mode": "system"}, "light"), "light")
        self.assertEqual(themes.resolve_family({"mode": "system"}, "dark"), "dark")
        self.assertEqual(themes.resolve_family({"mode": "system", "trueBlack": True}, "dark"), "black")
        self.assertEqual(themes.resolve_family({"mode": "light"}, "black"), "light")
        self.assertEqual(themes.resolve_family({"mode": "dark"}, "light"), "dark")

    def test_missing_presets_file_gives_no_presets(self):
        from pathlib import Path
        self.assertEqual(themes.load_presets(Path("does-not-exist.json")), [])


class QtThemeTests(unittest.TestCase):
    def _check(self, body):
        r = _run_qt_script(HEADER + textwrap.dedent(body))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_custom_themes_save_load_and_survive_damage(self):
        self._check("""
            from squigmatch.ui import themes
            assert us.load_custom_themes() == {} and us.load_theme_id() == ""
            us.save_custom_themes({"Mine": {"seed": "#336699"}, "Bad": {"seed": "blue"}, "Worse": 5})
            problems = []
            got = us.load_custom_themes(problems)
            assert list(got) == ["Mine"] and sorted(problems) == ["Bad", "Worse"], (got, problems)
            us.set_setting("custom_themes", ["not", "a", "dict"])
            problems = []
            assert us.load_custom_themes(problems) == {} and problems
            us.save_custom_themes({"Copy": {"seed": "#2E8B57", "colourfulness": 0}, "Hot": {"seed": "#2E8B57", "variant": "colourful", "colourfulness": 0}})
            assert themes.colourfulness(us.find_theme("custom:Copy")) == 1   # a copied preset never keeps its level
            assert themes.colourfulness(us.find_theme("custom:Hot")) == 3
            us.save_custom_themes({"Mine": {"seed": "#336699"}})
            us.save_theme_id("custom:Mine"); assert us.load_theme_id() == "custom:Mine"
            us.save_theme_id("custom:Gone"); assert us.load_theme_id() == ""
            us.save_theme_id("ocean"); assert us.load_theme_id() == "ocean"
            us.save_theme_id("nonsense"); assert us.load_theme_id() == ""
            print("OK")
        """)

    def test_a_generated_theme_applies_through_the_style_sheet(self):
        self._check("""
            from squigmatch.ui import themes
            us.set_setting("theme", "dark"); us.save_theme_id("colourful")
            name = us.active_theme()
            assert name == "colourful@dark", name
            style.apply(app, name)
            spec = us.find_theme("colourful")
            roles = themes.generate_roles(spec, True)
            assert style.THEME == "dark" and style.THEME_ID == name
            assert style.ACCENT == roles["primary"] and style.BG == roles["surface"], (style.ACCENT, style.BG)
            assert style.ON_ACCENT == roles["onPrimary"]
            sheet = app.styleSheet()
            assert roles["primary"] in sheet and roles["surface"] in sheet
            from PyQt6.QtGui import QPalette
            assert app.palette().color(QPalette.ColorRole.Highlight).name().upper() == roles["primary"]
            # "default" keeps the original palette; a light base follows the Settings choice
            us.save_theme_id("default"); assert us.active_theme() == "dark"
            us.set_setting("theme", "light"); us.save_theme_id("ocean")
            assert us.active_theme() == "ocean@light"
            us.set_setting("theme", "black"); assert us.active_theme() == "ocean@black"
            assert style.palette("ocean@black")["BG"] == "#000000"
            print("OK")
        """)

    def test_theme_editor_save_rename_duplicate_delete(self):
        self._check("""
            from squigmatch.ui.theme_editor import ThemeEditor
            ed = ThemeEditor()
            ids = [ed.chooser.itemData(i) for i in range(ed.chooser.count())]
            assert ids[0] == "" and "colourful" in ids and "default" not in ids, ids
            ed.chooser.setCurrentIndex(ids.index("ocean"))
            assert ed.spec["seed"] == "#0B79C4" and not ed.btn_delete.isEnabled()
            ed._set_colour("seed", "#AA3355"); ed.contrast.setCurrentIndex(2); ed.black.setChecked(True)
            assert ed.spec["contrast"] == "high" and ed.spec["trueBlack"] is True
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Berry", True))
            assert ed.save_as()
            assert us.load_custom_themes()["Berry"]["seed"] == "#AA3355"
            assert ed.selected_id() == "custom:Berry" and ed.btn_delete.isEnabled()
            ed.duplicate(); assert "Berry copy" in us.load_custom_themes()
            ed.chooser.setCurrentIndex([ed.chooser.itemData(i) for i in range(ed.chooser.count())].index("custom:Berry"))
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Plum", True))
            ed.rename(); assert "Plum" in us.load_custom_themes() and "Berry" not in us.load_custom_themes()
            got = []
            ed.chosen.connect(got.append); ed.use()
            assert got == ["custom:Plum"] and us.load_theme_id() == "custom:Plum"
            ed2 = ThemeEditor(current_id="custom:Plum"); ed2.delete()
            assert "Plum" not in us.load_custom_themes() and us.load_theme_id() == ""
            print("OK")
        """)

    def test_settings_window_has_theme_button(self):
        self._check("""
            win = MainWindow()
            dlg = SettingsWindow(win.devices, win.workspaces["iem"], parent=win)
            assert dlg.colour_theme_lbl.text() == "Standard" and dlg.themes_btn.text().startswith("Themes")
            us.save_theme_id("forest")
            assert dlg._colour_theme_name() == "Forest"
            dlg.close(); win.close()
            print("OK")
        """)


if __name__ == "__main__":
    unittest.main()
