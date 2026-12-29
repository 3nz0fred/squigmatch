"""The Appearance gallery and Make your own, and the readability rule behind them.

The pure checks (themes.readable, the stored colourfulness) run here; the widgets run in their own offscreen process
with SQUIGMATCH_HOME on a temp folder (the way the other Settings tests do), so style state never leaks.
"""
import textwrap
import unittest

from squigmatch.ui import glass_spec, style, themes, ui_settings
from tests.test_role_palette import PAIRS as FLAT_PAIRS
from tests.test_audio_and_ui import _run_qt_script
from tests.test_settings_ui import HEADER

MODES = ("dark", "black", "light")
MATERIALS = ("flat", "glass")
SEEDS = ("#D22D2D", "#D25E2D", "#D2902D", "#D2C22D", "#B1D22D", "#80D22D", "#4ED22D", "#2DD23D", "#2DD26F", "#2DD2A1",
         "#2DD2D2", "#2DA1D2", "#2D6FD2", "#2D3DD2", "#4E2DD2", "#7F2DD2", "#B12DD2", "#D22DC2", "#D22D90", "#D22D5E")


class ReadableTests(unittest.TestCase):
    def test_every_preset_readable_in_all_six(self):
        for spec in [None] + themes.load_presets():
            for material in MATERIALS:
                for mode in MODES:
                    with self.subTest(theme=spec and spec["id"], material=material, mode=mode):
                        self.assertEqual(themes.unreadable(spec, material, mode), [])
                        self.assertTrue(themes.readable(spec, material, mode))

    def test_the_flat_pairs_are_the_ones_the_palette_test_asserts(self):
        self.assertTrue(set(FLAT_PAIRS) <= set(themes.TEXT_PAIRS), set(FLAT_PAIRS) - set(themes.TEXT_PAIRS))

    def test_a_flat_text_failure_is_reported(self):
        real = themes.palette_for
        try:
            themes.palette_for = lambda spec, mode: dict(real(spec, mode), TEXT=real(spec, mode)["BG"])
            self.assertFalse(themes.readable(None, "flat", "dark"))
            self.assertIn("TEXT on BG", themes.unreadable(None, "flat", "dark"))
        finally:
            themes.palette_for = real

    def test_glass_text_on_fill_over_a_panel_is_checked(self):
        """Mid-grey text reads on black and on white (4.6 and 4.5), so Flat passes; but a white FILL at the panel's alpha over
        a black panel is grey, and the text on it does not. Only the FILL rule can say so."""
        real = themes.palette_for
        grey = "#767676"
        pal = dict(real(None, "dark"), FILL="#FFFFFF", CARD="#000000", BG="#000000", INK="#000000", TEXT=grey, TEXT_2=grey,
                   TEXT_3=grey, ACCENT_TEXT=grey, TERTIARY_TEXT=grey, ERROR_TEXT=grey, ACCENT=grey, ON_ACCENT="#000000",
                   TERTIARY=grey, ERROR=grey, GLASS_PRIMARY="#000000", GLASS_SECONDARY="#000000", GLASS_TERTIARY="#000000")
        try:
            themes.palette_for = lambda spec, mode: pal
            self.assertEqual(themes.unreadable(None, "flat", "dark"), [])
            glass = themes.unreadable(None, "glass", "dark")
            self.assertTrue(glass and all("input or fill" in g for g in glass), glass)
            self.assertFalse(themes.readable(None, "glass", "dark"))
        finally:
            themes.palette_for = real

    def test_glass_body_text_over_the_bare_wash_is_checked(self):
        """The wash peak bottoms out at the 0.10 floor when nothing passes; TEXT over it must still read."""
        real = themes.palette_for
        grey = "#767676"
        pal = dict(real(None, "dark"), FILL="#000000", CARD="#000000", BG="#000000", INK="#000000", TEXT=grey, TEXT_2=grey,
                   TEXT_3=grey, ACCENT_TEXT=grey, TERTIARY_TEXT=grey, ERROR_TEXT=grey, ACCENT=grey, ON_ACCENT="#000000",
                   TERTIARY=grey, ERROR=grey, GLASS_PRIMARY="#FFFFFF", GLASS_SECONDARY="#FFFFFF", GLASS_TERTIARY="#FFFFFF")
        try:
            themes.palette_for = lambda spec, mode: pal
            self.assertEqual(themes.unreadable(None, "flat", "dark"), [])
            glass = themes.unreadable(None, "glass", "dark")
            self.assertIn("TEXT over the Glass wash", glass)
            self.assertFalse(themes.readable(None, "glass", "dark"))
        finally:
            themes.palette_for = real

    def test_a_text_that_fails_on_the_plain_window_is_still_judged_in_glass(self):
        """ACCENT_TEXT black on a black window reads nowhere on it, but it passes the Flat pairs (CARD and FILL are white).
        The Glass solver skips it, so only an unskipped check can see it fail on a thin panel."""
        real, real_alphas = themes.palette_for, themes.glass_alphas
        grey = "#767676"
        pal = dict(real(None, "dark"), FILL="#FFFFFF", CARD="#FFFFFF", BG="#000000", INK="#FFFFFF", TEXT=grey, TEXT_2=grey,
                   TEXT_3=grey, ACCENT_TEXT="#000000", TERTIARY_TEXT=grey, ERROR_TEXT=grey, ACCENT=grey, ON_ACCENT="#000000",
                   TERTIARY=grey, ERROR=grey, GLASS_PRIMARY="#000000", GLASS_SECONDARY="#000000", GLASS_TERTIARY="#000000")
        try:
            themes.palette_for = lambda spec, mode: pal
            themes.glass_alphas = lambda p, light, level: {"peak": 0.1, "behind": ["#000000"], "panel": 0.3, "strip": 0.3, "pill": 1.0}
            self.assertEqual(themes.unreadable(None, "flat", "dark"), [])
            glass = themes.unreadable(None, "glass", "dark")
            self.assertIn("ACCENT_TEXT over a Glass panel", glass)
            self.assertFalse(themes.readable(None, "glass", "dark"))
        finally:
            themes.palette_for, themes.glass_alphas = real, real_alphas

    def test_the_glass_alphas_are_the_ones_style_works_out(self):
        for spec in themes.load_presets():
            for mode in MODES:
                p = themes.palette_for(spec, mode)
                level, light = themes.colourfulness(spec), mode == "light"
                a = themes.glass_alphas(p, light, level)
                self.assertEqual(a["peak"], style.backdrop_peak_alpha_for(p, level), (spec["id"], mode))
                self.assertEqual(a["panel"], style.glass_panel_alpha_for(p, light, level), (spec["id"], mode))
                self.assertEqual(a["strip"], style.glass_strip_alpha_for(p, light, level), (spec["id"], mode))
                self.assertEqual(a["pill"], style.glass_status_pill_alpha_for(p, light, level), (spec["id"], mode))

    def test_the_twenty_seeds_read_in_all_six_at_every_feel(self):
        from squigmatch.ui import appearance
        self.assertEqual(appearance.SEEDS, SEEDS)
        self.assertEqual(len(set(SEEDS)), 20)
        for seed in SEEDS:
            for variant, level in appearance.FEEL:
                spec = {"name": "x", "seed": seed, "variant": variant, "colourfulness": level}
                self.assertEqual(appearance.failing_pairs(spec), [], (seed, variant, level))

    def test_feel_steps_map_per_the_spec(self):
        from squigmatch.ui import appearance
        self.assertEqual(appearance.FEEL, (("standard", 0), ("standard", 1), ("standard", 2), ("colourful", 3)))

    def test_a_saved_custom_themes_colourfulness_survives_a_reload(self):
        import os
        import tempfile
        from squigmatch import squig
        old = squig.CONFIG_DIR
        squig.CONFIG_DIR = tempfile.mkdtemp(prefix="sm-appearance-")
        try:
            for level, variant in ((0, "standard"), (2, "standard"), (3, "colourful")):
                spec = {"seed": "#2D6FD2", "contrast": "standard", "mode": "system", "trueBlack": False,
                        "variant": variant, "colourfulness": level}
                self.assertEqual(ui_settings.store_custom_theme(f"T{level}", spec), "")
            raw = ui_settings.load_ui()["custom_themes"]
            self.assertEqual(raw["T2"]["colourfulness"], 2)
            for level in (0, 2, 3):
                found = ui_settings.find_theme(f"custom:T{level}")
                self.assertEqual(themes.colourfulness(found), level)
            self.assertEqual(ui_settings.resolve_theme("dark", "custom:T2"), "custom:T2@dark")
            self.assertEqual(style.colourfulness_of("custom:T2@dark"), 2)
            # an older theme (no level) still derives it
            ui_settings.set_setting("custom_themes", {"Old": {"seed": "#336699", "variant": "colourful"}, "Old2": {"seed": "#336699"}})
            self.assertEqual(themes.colourfulness(ui_settings.find_theme("custom:Old")), 3)
            self.assertEqual(themes.colourfulness(ui_settings.find_theme("custom:Old2")), 1)
            # a bad level is ignored
            ui_settings.set_setting("custom_themes", {"Bad": {"seed": "#336699", "colourfulness": 9}})
            self.assertEqual(themes.colourfulness(ui_settings.find_theme("custom:Bad")), 1)
        finally:
            squig.CONFIG_DIR = old


class GalleryTests(unittest.TestCase):
    """Each case runs in its own process (HEADER builds the app and a temp SQUIGMATCH_HOME)."""

    def _check(self, body, pre=""):
        # end like the app does (os._exit): the interpreter's own shutdown sometimes crashes Qt after the script is done
        end = "\nsys.stdout.flush(); os._exit(0)\n"
        r = _run_qt_script(HEADER + pre + textwrap.dedent(body) + end)
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    PRE = textwrap.dedent("""
        from squigmatch.ui import appearance, themes
        from squigmatch.ui.appearance import AppearanceGallery, MakeYourOwn, ThemeCard, MakeCard
        calls = []
        _real_apply = style.apply_look
        def counting(*a, **k):
            calls.append(a[1:])
            return _real_apply(*a, **k)
        style.apply_look = counting
        seen_boxes = []
        from PyQt6.QtWidgets import QMessageBox
        QMessageBox.exec = lambda self: seen_boxes.append(self.text()) or 0
        QMessageBox.information = staticmethod(lambda *a, **k: seen_boxes.append(a[2]) or 0)
        QMessageBox.question = staticmethod(lambda *a, **k: seen_boxes.append(a[2]) or QMessageBox.StandardButton.Yes)
    """)

    def test_gallery_order_and_dots(self):
        self._check("""
            from squigmatch.ui import ui_settings
            ui_settings.store_custom_theme("Zed", {"seed": "#2D6FD2", "variant": "standard", "colourfulness": 2})
            ui_settings.store_custom_theme("Amy", {"seed": "#D22D2D", "variant": "colourful"})
            g = AppearanceGallery(); g.show(); app.processEvents()
            ids = [c.theme_id for c in g.cards]
            assert ids == ["mono", "high-contrast", "default", "ocean", "forest", "sunset", "colourful",
                           "custom:Amy", "custom:Zed"], ids
            assert [c.title() for c in g.cards[:7]] == ["Graphite", "High contrast", "Slate", "Ocean", "Forest", "Sunset", "Colourful"]
            assert [c.dots() for c in g.cards] == [1, 1, 2, 2, 3, 4, 4, 4, 3], [c.dots() for c in g.cards]
            assert all(1 <= c.dots() <= 4 for c in g.cards)
            assert isinstance(g.make_card, MakeCard) and g.make_card.title() == "Make your own"
            order = [g.grid.itemAt(i).widget() for i in range(g.grid.count())]
            assert order[-1] is g.make_card and order[:-1] == g.cards
            assert [b.text() for b in g.material_seg.buttons] == ["Flat", "Glass"]
            assert [b.text() for b in g.mode_seg.buttons] == ["Dark", "Black", "Light"]
            assert g.visible_ids() == ids
            # the selected card is Slate (the standard colours) and it is drawn with an ACCENT ring 2 px wide
            assert [c.theme_id for c in g.cards if c.selected] == ["default"]
            slate = next(c for c in g.cards if c.theme_id == "default")
            img = slate.grab().toImage()
            dpr = img.devicePixelRatio()
            y = img.height() // 2
            ring = [img.pixelColor(x, y).name().upper() for x in range(0, 6)]
            assert ring.count(style.ACCENT.upper()) >= 2, (ring, style.ACCENT)
            print("OK")
        """, pre=self.PRE)

    def test_click_applies_live_and_saves(self):
        self._check("""
            g = AppearanceGallery(); g.show(); app.processEvents()
            n = len(calls)
            card = next(c for c in g.cards if c.theme_id == "forest")
            card.clicked.emit("forest")
            assert len(calls) == n + 1, calls
            assert us.load_theme_id() == "forest" and style.THEME_ID == "forest@dark"
            assert [c.theme_id for c in g.cards if c.selected] == ["forest"]
            g.material_seg.clicked.emit(1)
            assert len(calls) == n + 2 and us.load_style() == "glass" and style.is_glass()
            g.mode_seg.clicked.emit(2)
            assert len(calls) == n + 3 and us.load_theme() == "light" and style.THEME == "light"
            assert style.THEME_ID == "forest@light", style.THEME_ID
            g.mode_seg.clicked.emit(2)                         # the same choice again does nothing
            assert len(calls) == n + 3
            assert (g.material_seg.current(), g.mode_seg.current()) == (1, 2)
            # a restart is never asked for
            assert not seen_boxes, seen_boxes
            print("OK")
        """, pre=self.PRE)

    def test_every_preset_card_is_shown_in_all_six_looks(self):
        self._check("""
            g = AppearanceGallery(); g.show(); app.processEvents()
            want = [p["id"] for p in themes.load_presets()]
            for material in ("flat", "glass"):
                for mode in ("dark", "black", "light"):
                    g.apply(material=material, mode=mode)
                    assert g.visible_ids()[:len(want)] == want, (material, mode, g.visible_ids())
            print("OK")
        """, pre=self.PRE)

    def test_a_theme_that_does_not_read_is_hidden_and_a_chosen_one_falls_back_to_slate(self):
        self._check("""
            us.store_custom_theme("Odd", {"seed": "#2D6FD2", "variant": "standard", "colourfulness": 1})
            g = AppearanceGallery(); g.show(); app.processEvents()
            real = themes.readable
            themes.readable = lambda spec, material, mode: not (spec and spec.get("name") == "Odd" and material == "glass")
            g.apply(theme_id="custom:Odd")
            assert us.load_theme_id() == "custom:Odd" and "custom:Odd" in g.visible_ids()
            g.apply(material="glass")
            assert "custom:Odd" not in g.visible_ids() and us.load_theme_id() == "default", us.load_theme_id()
            assert style.THEME_ID == "dark"
            g.apply(material="flat"); assert "custom:Odd" in g.visible_ids()
            print("OK")
        """, pre=self.PRE)

    def test_thumbnails_are_painted_cached_and_follow_material_and_mode(self):
        self._check("""
            g = AppearanceGallery(); g.show(); app.processEvents()
            def shot(card):                               # the thumbnail part only (the name and dots use the app's colours)
                img = card.grab().toImage()
                return img.copy(0, 0, img.width(), int(80 * img.devicePixelRatio()))
            sunset = next(c for c in g.cards if c.theme_id == "sunset")
            mono = next(c for c in g.cards if c.theme_id == "mono")
            painted = appearance.THUMB_RENDERS
            assert painted >= 7, painted                          # showing the gallery painted every card once
            shot(sunset); shot(mono); shot(sunset)
            assert appearance.THUMB_RENDERS == painted, "a repaint with the same key must not render again"
            g.apply(material="glass"); app.processEvents()
            assert appearance.THUMB_RENDERS == painted + 7, "a look change draws each visible card once more"
            shot(sunset); shot(mono)
            assert appearance.THUMB_RENDERS == painted + 7
            g.apply(material="flat"); app.processEvents()
            # the thumbnail previews that theme: switching the chosen theme changes none of them
            ocean = next(c for c in g.cards if c.theme_id == "ocean")
            before = shot(mono)
            ocean.clicked.emit("ocean")
            assert style.LOOK_SERIAL > 0
            # (a look change is part of the key, so each card is drawn again, but to the same picture)
            assert shot(mono) == before
            # Glass changes the picture (the colour wash); Light changes it again
            flat_dark = shot(sunset)
            g.apply(material="glass")
            glass_dark = shot(sunset)
            assert glass_dark != flat_dark
            g.apply(mode="light")
            glass_light = shot(sunset)
            assert glass_light != glass_dark
            # the thumbnail is the theme's own palette: the primary pill is its ACCENT, in the chosen mode
            pal = themes.palette_for(next(p for p in themes.load_presets() if p["id"] == "sunset"), "light")
            found = {glass_light.pixelColor(x, y).name().upper() for x in range(0, glass_light.width(), 2) for y in range(0, 80, 2)}
            assert pal["ACCENT"].upper() in found, pal["ACCENT"]
            print("OK")
        """, pre=self.PRE)

    def test_make_your_own_feel_mapping(self):
        self._check("""
            dlg = MakeYourOwn(); dlg.show(); app.processEvents()
            assert [b.text() for b in dlg.feel.buttons] == ["Subtle", "Soft", "Rich", "Colourful"]
            assert len(appearance.SEEDS) == 20 and len(set(appearance.SEEDS)) == 20
            assert dlg.feel.current() == 1                               # new themes start Soft
            want = [("standard", 0), ("standard", 1), ("standard", 2), ("colourful", 3)]
            for step, (variant, level) in enumerate(want):
                dlg.feel.clicked.emit(step)
                spec = dlg.current_spec()
                assert (spec["variant"], spec["colourfulness"]) == (variant, level), (step, spec)
                assert style.colourfulness_of() == level and style.THEME_ID == "preview:make-your-own@dark"
            dlg.wheel.pick(5)
            assert dlg.current_spec()["seed"] == appearance.SEEDS[5]
            dlg.feel.clicked.emit(2); dlg.name_edit.setText("Moss")
            assert dlg.save()
            stored = us.load_custom_themes()["Moss"]
            assert stored["seed"] == appearance.SEEDS[5] and stored["colourfulness"] == 2 and stored["variant"] == "standard"
            assert us.load_theme_id() == "custom:Moss" and style.THEME_ID == "custom:Moss@dark" and style.colourfulness_of() == 2
            assert us.find_theme("custom:Moss") and us.PREVIEW_ID not in str(style.THEME_ID)
            # the card for it appears, with 3 dots, ahead of Make your own
            g = AppearanceGallery()
            assert [c.theme_id for c in g.cards][-1] == "custom:Moss" and g.cards[-1].dots() == 3
            print("OK")
        """, pre=self.PRE)

    def test_old_custom_theme_keeps_fields(self):
        self._check("""
            old = {"seed": "#123456", "secondary": "#AA5500", "tertiary": "#00AA55", "contrast": "high", "trueBlack": True,
                   "mode": "dark", "variant": "standard"}
            assert us.store_custom_theme("Vintage", old) == ""
            dlg = MakeYourOwn(None, "Vintage"); dlg.show(); app.processEvents()
            assert dlg.kept and dlg.kept_lbl.isVisible() and dlg.kept_lbl.text() == "Custom colour kept"
            assert dlg.wheel.index() == -1
            spec = dlg.current_spec()
            for key in ("seed", "secondary", "tertiary", "contrast", "trueBlack", "mode"):
                assert spec[key] == old[key], (key, spec)
            assert spec["colourfulness"] == 1
            # nothing touched: Save keeps every field
            assert dlg.save()
            kept = us.load_custom_themes()["Vintage"]
            for key in ("seed", "secondary", "tertiary", "contrast", "trueBlack", "mode"):
                assert kept[key] == old[key], (key, kept)
            # changing Feel keeps the colours too
            dlg = MakeYourOwn(None, "Vintage"); dlg.show(); app.processEvents()
            dlg.feel.clicked.emit(3)
            spec = dlg.current_spec()
            assert spec["seed"] == "#123456" and spec["secondary"] == "#AA5500" and spec["variant"] == "colourful" and dlg.kept_lbl.isVisible()
            # picking a wheel colour replaces them and hides the note
            dlg.wheel.pick(12)
            spec = dlg.current_spec()
            assert not dlg.kept and not dlg.kept_lbl.isVisible()
            assert spec["seed"] == appearance.SEEDS[12] and "secondary" not in spec and "tertiary" not in spec
            assert spec["contrast"] == "standard" and spec["trueBlack"] is False and spec["variant"] == "colourful"
            dlg.reject()
            print("OK")
        """, pre=self.PRE)

    def test_cancel_restores_look(self):
        self._check("""
            g = AppearanceGallery(); g.apply(material="glass"); g.apply(theme_id="ocean"); g.apply(mode="black")
            want = (style.THEME_ID, style.STYLE_ID, style.BG, style.ACCENT, style.colourfulness_of(), app.styleSheet())
            saved = us.load_ui()
            n = len(calls)
            dlg = MakeYourOwn(); dlg.show(); app.processEvents()
            dlg.wheel.pick(0); dlg.feel.clicked.emit(3)
            assert style.THEME_ID == "preview:make-your-own@black" and style.ACCENT != want[3]
            before_cancel = len(calls)
            dlg.btn_cancel.click()
            assert len(calls) == before_cancel + 1, "Cancel restores with exactly one apply_look"
            got = (style.THEME_ID, style.STYLE_ID, style.BG, style.ACCENT, style.colourfulness_of(), app.styleSheet())
            assert got == want, (got[:5], want[:5])
            assert us.load_ui() == saved, "Cancel saves nothing"
            assert calls[-1] == ("glass", "black", "ocean"), calls[-1]
            # closing the window (Esc, X) is a Cancel too, and only once
            dlg = MakeYourOwn(); dlg.wheel.pick(3)
            k = len(calls); dlg.close(); dlg.reject()
            assert len(calls) == k + 1 and style.THEME_ID == want[0]
            print("OK")
        """, pre=self.PRE)

    def test_save_refuses_a_theme_that_does_not_read(self):
        self._check("""
            dlg = MakeYourOwn(); dlg.show(); app.processEvents()
            real = appearance.failing_pairs
            appearance.failing_pairs = lambda spec: ["Glass Light", "Flat Black"]
            dlg.name_edit.setText("Nope")
            assert dlg.save() is False
            assert "Glass Light" in dlg.status.text() and "Flat Black" in dlg.status.text(), dlg.status.text()
            assert "Nope" not in us.load_custom_themes() and dlg.isVisible()
            appearance.failing_pairs = real
            assert dlg.save() and "Nope" in us.load_custom_themes()
            # a name that is taken is refused, plainly
            dlg = MakeYourOwn(); dlg.name_edit.setText("Nope")
            assert dlg.save() is False and "already exists" in dlg.status.text()
            dlg.reject()
            print("OK")
        """, pre=self.PRE)

    def test_edit_rename_and_delete_a_custom_theme(self):
        self._check("""
            us.store_custom_theme("Berry", {"seed": appearance.SEEDS[18], "variant": "standard", "colourfulness": 1,
                                            "contrast": "standard", "mode": "system", "trueBlack": False})
            us.save_theme_id("custom:Berry")
            g = AppearanceGallery(); g.show(); app.processEvents()
            assert g.edit_btn.isVisible()
            dlg = MakeYourOwn(None, "Berry"); dlg.show(); app.processEvents()
            assert dlg.btn_delete.isVisible() and dlg.btn_rename.isVisible() and not dlg.kept
            assert dlg.wheel.index() == 18
            QInputDialog.getText = staticmethod(lambda *a, **k: ("Plum", True))
            dlg.rename()
            assert "Plum" in us.load_custom_themes() and "Berry" not in us.load_custom_themes()
            assert us.load_theme_id() == "custom:Plum" and dlg.name_edit.text() == "Plum"
            dlg.delete()
            assert "Plum" not in us.load_custom_themes() and us.load_theme_id() == ""
            assert style.THEME_ID == "dark", style.THEME_ID
            g.rebuild()
            assert all(not c.theme_id.startswith("custom:") for c in g.cards) and not g.edit_btn.isVisible()
            # a new theme has neither button
            dlg = MakeYourOwn(); assert not dlg.btn_delete.isVisible() and not dlg.btn_rename.isVisible(); dlg.reject()
            print("OK")
        """, pre=self.PRE)

    def test_make_your_own_opens_no_stray_windows(self):
        self._check("""
            us.store_custom_theme("Vintage", {"seed": "#123456", "secondary": "#AA5500", "variant": "standard"})
            us.store_custom_theme("Berry", {"seed": appearance.SEEDS[18], "variant": "standard", "colourfulness": 1})
            for material in ("flat", "glass"):
                us.save_style(material); style.apply_look(app, material, "dark", "")
                for name in (None, "Berry", "Vintage"):
                    before = set(QApplication.topLevelWidgets())
                    dlg = MakeYourOwn(None, name); dlg.show(); app.processEvents()
                    extra = [w for w in QApplication.topLevelWidgets() if w not in before and w is not dlg]
                    assert not extra, (material, name, [type(w).__name__ + ":" + (w.text() if hasattr(w, "text") else "") for w in extra])
                    from squigmatch.ui import glass_paint
                    assert not any(glass_paint.has_backdrop(w) for w in dlg.findChildren(QPushButton)), (material, name)
                    dlg.reject()
                    dlg.deleteLater(); app.processEvents()
            print("OK")
        """, pre=self.PRE + "from PyQt6.QtWidgets import QApplication, QPushButton\n")

    def test_delete_asks_first_and_unreadable_saved_themes_are_mentioned(self):
        self._check("""
            us.store_custom_theme("Berry", {"seed": appearance.SEEDS[18], "variant": "standard", "colourfulness": 1})
            dlg = MakeYourOwn(None, "Berry")
            QMessageBox.question = staticmethod(lambda *a, **k: seen_boxes.append(a[2]) or QMessageBox.StandardButton.No)
            dlg.delete()
            assert "Berry" in us.load_custom_themes() and seen_boxes == ["Delete the theme Berry? This can't be undone."], seen_boxes
            QMessageBox.question = staticmethod(lambda *a, **k: QMessageBox.StandardButton.Yes)
            dlg.delete()
            assert "Berry" not in us.load_custom_themes()
            us.set_setting("custom_themes", {"Fine": {"seed": "#336699"}, "Broken": {"seed": "blue"}})
            g = AppearanceGallery(); g.show(); app.processEvents()
            assert g.problem_lbl.isVisible() and "Broken" in g.problem_lbl.text()
            us.set_setting("custom_themes", {"Fine": {"seed": "#336699"}}); g.rebuild()
            assert not g.problem_lbl.isVisible()
            print("OK")
        """, pre=self.PRE)

    def test_restart_prompt_gone_for_appearance(self):
        self._check("""
            win = MainWindow()
            dlg = SettingsWindow(win.devices, win.workspaces["iem"], parent=win)
            dlg.show(); app.processEvents()
            g = dlg.gallery
            assert not hasattr(dlg, "style_seg") and not hasattr(dlg, "theme_seg") and not hasattr(dlg, "themes_btn")
            g.material_seg.clicked.emit(1); g.mode_seg.clicked.emit(2)
            next(c for c in g.cards if c.theme_id == "sunset").clicked.emit("sunset")
            g.material_seg.clicked.emit(0)
            assert style.THEME == "light" and not style.is_glass() and style.THEME_ID == "sunset@light"
            assert not seen_boxes, seen_boxes
            # the rest of Settings is as it was
            assert dlg.def_tab.current() == 0 and dlg.channel_seg.current() == 0
            dlg.close(); win.close()
            print("OK")
        """, pre=self.PRE)

    def test_startup_unreadable_theme_falls_back_to_default(self):
        self._check("""
            us.store_custom_theme("Odd", {"seed": "#2D6FD2", "variant": "standard", "colourfulness": 1})
            us.save_style("glass")
            us.set_setting("theme", "dark")
            us.save_theme_id("custom:Odd")
            real = themes.readable
            themes.readable = lambda spec, material, mode: not (spec and spec.get("name") == "Odd" and material == "glass")
            try:
                assert us.active_theme() == "dark"
                assert us.load_theme_id() == "default"
            finally:
                themes.readable = real
            print("OK")
        """, pre=self.PRE)


if __name__ == "__main__":
    unittest.main()
