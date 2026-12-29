"""Band colours of the manual EQ editor: gradients, the dark-to-light ramp, distinct colours, the scheme file."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from squigmatch import band_colours as bc
from tests.two_procs import run_two

KOTLIN_TWIN = Path(__file__).resolve().parents[1] / "android/app/src/main/java/app/squigmatch/android/eq/BandColours.kt"


class NoBrownTests(unittest.TestCase):
    def test_default_is_sunrise(self):
        self.assertEqual(bc.DEFAULT_SCHEME, "Sunrise")
        self.assertEqual(next(iter(bc.BUILTIN_SCHEMES)), "Sunrise")
        self.assertEqual(bc.default_state()["scheme"], "Sunrise")

    def test_rule_detects_brown(self):
        for c in ("#8B5A2B", "#6B4F1D", "#808000", "#B8860B"):
            self.assertTrue(bc.is_brownish(c), c)
        for c in ("#FF7A45", "#FFC93C", "#5B3FD6", "#FF4D8D", "#E4AF03", "#808080"):
            self.assertFalse(bc.is_brownish(c), c)

    def test_no_builtin_stop_is_brown(self):
        for name, stops in bc.BUILTIN_SCHEMES.items():
            for c in stops:
                self.assertFalse(bc.is_brownish(c), (name, c))

    def test_no_rendered_colour_is_brown(self):
        for name, stops in bc.BUILTIN_SCHEMES.items():
            for light in (False, True):
                for n in (5, 12):
                    for c in bc.gradient_colours(stops, n, light):
                        self.assertFalse(bc.is_brownish(c), (name, light, n, c))

    def test_random_stops_constraints(self):
        import colorsys
        import random
        for seed in range(300):
            stops = bc.random_stops(random.Random(seed))
            self.assertTrue(2 <= len(stops) <= 4, stops)
            for c in stops:
                self.assertFalse(bc.is_brownish(c), (seed, c))
                _h, l, s = colorsys.rgb_to_hls(*bc.hex_to_rgb(c))
                self.assertTrue(0.58 <= s <= 0.92 and 0.48 <= l <= 0.72, (seed, c, s, l))
            self.assertEqual(stops, bc.random_stops(random.Random(seed)))     # seeded: repeatable
            self.assertEqual(len(bc.clean_stops(stops, bc.MIN_STOPS)), len(stops))

    @unittest.skipUnless(KOTLIN_TWIN.exists(), "the Android source is only present in a repository checkout")
    def test_kotlin_twin_lists_the_same_schemes(self):
        import re
        src = KOTLIN_TWIN.read_text(encoding="utf-8")
        block = src[src.index("val BUILTIN_SCHEMES"):src.index("/** OKLab lightness")]
        kt = {m.group(1): re.findall(r"#[0-9A-Fa-f]{6}", m.group(2))
              for m in re.finditer(r'"([^"]+)" to listOf\(([^)]*)\)', block)}
        self.assertEqual(kt, {k: list(v) for k, v in bc.BUILTIN_SCHEMES.items()})
        self.assertEqual(list(kt), list(bc.BUILTIN_SCHEMES))
        self.assertIn(f'const val DEFAULT_SCHEME = "{bc.DEFAULT_SCHEME}"', src)


class RampTests(unittest.TestCase):
    def test_lightness_rises_with_frequency_rank(self):
        for name, stops in bc.BUILTIN_SCHEMES.items():
            for light in (False, True):
                lo, hi = bc.L_RAMP_LIGHT if light else bc.L_RAMP_DARK
                for n in (2, 5, 10, 12, 30):
                    ls = [bc.lightness(c) for c in bc.gradient_colours(stops, n, light)]
                    self.assertTrue(all(b > a for a, b in zip(ls, ls[1:])), (name, light, n, ls))
                    self.assertGreaterEqual(ls[0], lo - 0.01)   # warm colours are lifted out of brown
                    self.assertGreaterEqual(ls[-1], hi - 0.01)
                for n in (60, 100):                    # tiny steps: monotonic within 8-bit rounding
                    ls = [bc.lightness(c) for c in bc.gradient_colours(stops, n, light)]
                    self.assertTrue(all(b > a - 0.004 for a, b in zip(ls, ls[1:])), (name, light, n))

    def test_ramp_applies_to_any_colours_even_reversed(self):
        # a light-to-dark custom gradient still comes out dark-to-light
        cols = bc.gradient_colours(["#FFFFAA", "#220044"], 8)
        ls = [bc.lightness(c) for c in cols]
        self.assertEqual(ls, sorted(ls))

    def test_distinct_colours_for_every_count(self):
        for name, stops in list(bc.BUILTIN_SCHEMES.items()) + [("grey", ("#808080", "#808080"))]:
            for light in (False, True):
                for n in range(1, 101):
                    cols = bc.gradient_colours(stops, n, light)
                    self.assertEqual(len(cols), n)
                    self.assertEqual(len(set(cols)), n, (name, light, n))
                    self.assertTrue(all(c.startswith("#") and len(c) == 7 for c in cols))

    def test_neighbours_differ_visibly_for_a_normal_band_count(self):
        for name, stops in bc.BUILTIN_SCHEMES.items():
            for light in (False, True):
                for n in range(2, 13):
                    cols = bc.gradient_colours(stops, n, light)
                    gap = min(bc.delta_e(a, b) for a, b in zip(cols, cols[1:]))
                    self.assertGreater(gap, 0.025, (name, light, n))

    def test_custom_stops_shape_the_hues(self):
        cols = bc.gradient_colours(["#FF0000", "#0000FF"], 3)
        r0, _g0, b0 = bc.hex_to_rgb(cols[0])
        r2, _g2, b2 = bc.hex_to_rgb(cols[-1])
        self.assertGreater(r0, b0)                          # the low end is red
        self.assertGreater(b2, r2)                          # the high end is blue
        self.assertNotEqual(bc.gradient_colours(["#FF0000", "#0000FF"], 6),
                            bc.gradient_colours(["#00FF00", "#FF00FF"], 6))

    def test_one_band_and_zero_bands(self):
        self.assertEqual(bc.gradient_colours(bc.BUILTIN_SCHEMES["Ocean"], 0), [])
        (one,) = bc.gradient_colours(bc.BUILTIN_SCHEMES["Ocean"], 1)
        self.assertAlmostEqual(bc.lightness(one), sum(bc.L_RAMP_DARK) / 2, delta=0.01)

    def test_colours_by_rank_follow_frequency_not_list_order(self):
        stops = bc.BUILTIN_SCHEMES["Sunset"]
        ramp = bc.gradient_colours(stops, 4)
        self.assertEqual(bc.colours_by_rank(stops, [8000, 50, 900, 120]), [ramp[3], ramp[0], ramp[2], ramp[1]])
        self.assertEqual(bc.colours_by_rank(stops, [100, 100]), bc.gradient_colours(stops, 2))   # ties: list order

    def test_contrast_against_the_graph_background(self):
        dark_card, light_card = bc.lightness("#1C1C1E"), bc.lightness("#FFFFFF")
        for stops in bc.BUILTIN_SCHEMES.values():
            for c in bc.gradient_colours(stops, 12, False):
                self.assertGreater(bc.lightness(c) - dark_card, 0.3)
            for c in bc.gradient_colours(stops, 12, True):
                self.assertGreater(light_card - bc.lightness(c), 0.12)   # warm yellows are lifted out of brown

    def test_badge_ink(self):
        self.assertEqual(bc.ink_for("#FFFFFF"), bc.INK_DARK)
        self.assertEqual(bc.ink_for("#000000"), bc.INK_LIGHT)

    def test_bad_stops(self):
        for bad in ([], ["#12345"], ["red", "blue"], "#FF0000", None, ["#000000"] * 6):
            with self.assertRaises(ValueError):
                bc.clean_stops(bad, bc.MIN_STOPS)
        self.assertEqual(bc.clean_stops([" #abcdef", "#000000"]), ("#ABCDEF", "#000000"))


class SchemeFileTests(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp(prefix="sm-band-colours-"))
        self.path = self.dir / "band-colours.json"

    def test_missing_or_corrupt_file_gives_the_defaults(self):
        self.assertEqual(bc.load_state(self.path), bc.default_state())
        for junk in ("{not json", "[1, 2]", '"text"', json.dumps({"scheme": 5, "custom": ["x"], "saved": [1]})):
            self.path.write_text(junk, encoding="utf-8")
            self.assertEqual(bc.load_state(self.path), bc.default_state(), junk)
        self.path.write_bytes(b"\xff\xfe\x00garbage")
        self.assertEqual(bc.load_state(self.path), bc.default_state())

    def test_round_trip_and_partly_bad_entries(self):
        state = bc.default_state()
        self.assertEqual(bc.save_scheme(state, "  My   blues ", ["#000080", "#00FFFF"]), "My blues")
        bc.save_scheme(state, "Warm", ["#FF0000", "#FFFF00", "#FF8800"])
        state["custom"] = ["#111111", "#EEEEEE"]
        state["scheme"] = "Warm"
        self.assertTrue(bc.save_state(state, self.path))
        self.assertFalse((self.dir / "band-colours.json.tmp").exists())
        loaded = bc.load_state(self.path)
        self.assertEqual(loaded, state)
        self.assertEqual(bc.stops_for(loaded), ("#FF0000", "#FFFF00", "#FF8800"))
        self.assertEqual(bc.scheme_names(loaded)[-3:], ["My blues", "Warm", bc.CUSTOM])
        # one bad saved scheme is dropped, the rest kept; an unknown current scheme falls back to the default
        raw = json.loads(self.path.read_text(encoding="utf-8"))
        raw["saved"]["Broken"] = ["#GGGGGG", "#000000"]
        raw["scheme"] = "Gone"
        self.path.write_text(json.dumps(raw), encoding="utf-8")
        loaded = bc.load_state(self.path)
        self.assertNotIn("Broken", loaded["saved"])
        self.assertIn("Warm", loaded["saved"])
        self.assertEqual(loaded["scheme"], bc.DEFAULT_SCHEME)

    def test_names_and_delete(self):
        state = bc.default_state()
        for bad in ("", "   ", "Spectrum", "custom"):
            with self.assertRaises(ValueError):
                bc.save_scheme(state, bad, ["#000000", "#FFFFFF"])
        bc.save_scheme(state, "A", ["#000000", "#FFFFFF"])
        bc.save_scheme(state, "A", ["#111111", "#FFFFFF"])          # same name replaces
        self.assertEqual(state["saved"], {"A": ["#111111", "#FFFFFF"]})
        self.assertEqual(state["scheme"], "A")
        self.assertTrue(bc.delete_scheme(state, "A"))
        self.assertFalse(bc.delete_scheme(state, "A"))
        self.assertEqual(state["scheme"], bc.DEFAULT_SCHEME)

    def test_stops_for_editing_are_two_to_five(self):
        state = bc.default_state()
        self.assertEqual(len(bc.stops_for_editing(state)), bc.MAX_STOPS)           # Spectrum has 10 stops
        state["scheme"] = "Mono accent"
        self.assertEqual(len(bc.stops_for_editing(state)), bc.MIN_STOPS)           # one stop, doubled
        self.assertEqual(bc.stops_for_editing(state)[0], bc.BUILTIN_SCHEMES["Mono accent"][0])

    def test_unwritable_folder_returns_false(self):
        blocker = self.dir / "file"
        blocker.write_text("x", encoding="utf-8")
        self.assertFalse(bc.save_state(bc.default_state(), blocker / "sub" / "band-colours.json"))


class ChangeInsideTheLockTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = Path(self.tmp.name) / "band-colours.json"

    def test_a_change_reads_the_file_as_it_is_and_a_refused_one_writes_nothing(self):
        bc.change_state(lambda s: bc.save_scheme(s, "One", ["#111111", "#222222"]), self.path)
        state = bc.change_state(lambda s: bc.save_scheme(s, "Two", ["#333333", "#444444"]), self.path)
        self.assertEqual(list(state["saved"]), ["One", "Two"])
        before = self.path.read_bytes()
        with self.assertRaises(ValueError):
            bc.change_state(lambda s: bc.save_scheme(s, "Ocean", ["#111111", "#222222"]), self.path)
        self.assertEqual(self.path.read_bytes(), before)

    def test_a_busy_file_is_said_and_left_alone(self):
        from squigmatch import safe_file
        bc.change_state(lambda s: s.update(scheme="Ocean"), self.path)
        before = self.path.read_bytes()
        with safe_file.locked(self.path), self.assertRaisesRegex(OSError, "busy with the band colours"):
            bc.change_state(lambda s: s.update(scheme="Ember"), self.path)
        self.assertEqual(self.path.read_bytes(), before)

    def test_what_this_version_cannot_parse_is_kept_in_a_copy(self):
        self.path.write_text(json.dumps({"scheme": "Ocean", "from a newer version": 1}), encoding="utf-8")
        before = self.path.read_bytes()
        bc.change_state(lambda s: s.update(scheme="Ember"), self.path)
        self.assertEqual([p.read_bytes() for p in Path(self.tmp.name).glob("*.bak")], [before])


class SharedFileTests(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.dir = Path(d.name)
        self.path = self.dir / "band-colours.json"

    def test_two_processes_both_keep_their_schemes(self):
        run_two(self.dir, """
from squigmatch import band_colours as bc
from tests.two_procs import run_two
state = bc.load_state()
for i in range(8):
    bc.save_scheme(state, f"{tag}-{i}", ["#000000", "#FFFFFF"])
    assert bc.save_state(state)
""")
        self.assertEqual(set(bc.load_state(self.path)["saved"]), {f"{t}-{i}" for t in "ab" for i in range(8)})

    def test_a_delete_stays_deleted_and_the_other_apps_scheme_stays(self):
        first = bc.default_state()
        bc.save_scheme(first, "Old", ["#000000", "#FFFFFF"])
        self.assertTrue(bc.save_state(first, self.path))
        mine, theirs = bc.load_state(self.path), bc.load_state(self.path)
        bc.save_scheme(theirs, "Theirs", ["#111111", "#FFFFFF"])
        self.assertTrue(bc.save_state(theirs, self.path))
        self.assertTrue(bc.delete_scheme(mine, "Old"))
        self.assertTrue(bc.save_state(mine, self.path))
        self.assertEqual(set(bc.load_state(self.path)["saved"]), {"Theirs"})
        self.assertEqual(set(mine["saved"]), {"Theirs"})

    def test_an_unreadable_file_is_not_saved_over(self):
        self.path.write_text(json.dumps({"saved": {"A": ["#000000", "#FFFFFF"]}}), encoding="utf-8")
        before = self.path.read_bytes()
        with mock.patch.object(Path, "read_bytes", side_effect=PermissionError(13, "Access is denied")), \
                mock.patch.object(Path, "read_text", side_effect=PermissionError(13, "Access is denied")):
            self.assertFalse(bc.save_state(bc.default_state(), self.path))
        self.assertEqual(self.path.read_bytes(), before)

    def test_a_damaged_file_is_moved_aside_and_kept(self):
        self.path.write_bytes(b"{not json")
        self.assertTrue(bc.save_state(bc.default_state(), self.path))
        self.assertEqual((self.dir / "band-colours.json.bak").read_bytes(), b"{not json")

    def test_what_this_version_cannot_parse_is_kept_in_a_copy(self):
        ok = ["#000000", "#FFFFFF"]
        self.path.write_text(json.dumps({"scheme": "Mine", "saved": {"Mine": ok, "New format": {"stops": ok}},
                                         "extra": 1}), encoding="utf-8")
        before = self.path.read_bytes()
        state = bc.load_state(self.path)
        state["scheme"] = bc.CUSTOM
        self.assertTrue(bc.save_state(state, self.path))
        self.assertEqual((self.dir / "band-colours.json.bak").read_bytes(), before)
        state["scheme"] = "Mine"
        self.assertTrue(bc.save_state(state, self.path))    # nothing left out now: no second copy
        self.assertEqual(len(list(self.dir.glob("*.bak"))), 1)

    def test_a_scheme_chosen_here_that_another_app_deleted_comes_back(self):
        first = bc.default_state()
        bc.save_scheme(first, "Old", ["#000000", "#FFFFFF"])
        first["scheme"] = bc.DEFAULT_SCHEME
        self.assertTrue(bc.save_state(first, self.path))
        mine, theirs = bc.load_state(self.path), bc.load_state(self.path)
        bc.delete_scheme(theirs, "Old")
        self.assertTrue(bc.save_state(theirs, self.path))
        mine["scheme"] = "Old"
        self.assertTrue(bc.save_state(mine, self.path))
        self.assertEqual((mine["scheme"], mine["saved"]["Old"]), ("Old", ["#000000", "#FFFFFF"]))
        self.assertEqual(bc.load_state(self.path)["scheme"], "Old")

    def test_the_drop_down_shows_what_is_on_disk_after_choosing(self):
        try:
            from PyQt6.QtWidgets import QApplication
        except ImportError:
            self.skipTest("no PyQt6")
        from squigmatch import squig
        from squigmatch.ui.band_colours import ColourSchemePicker
        app = QApplication.instance() or QApplication([])
        with mock.patch.object(squig, "CONFIG_DIR", self.dir):
            picker = ColourSchemePicker()
            theirs = bc.load_state()
            bc.save_scheme(theirs, "Theirs", ["#111111", "#FFFFFF"])
            self.assertTrue(bc.save_state(theirs))
            picker.choose(bc.CUSTOM)
            self.assertGreaterEqual(picker.combo.findData("Theirs"), 0)
            self.assertEqual(picker.combo.currentData(), bc.CUSTOM)
            picker.deleteLater()
        del app


if __name__ == "__main__":
    unittest.main()
