"""The Android app's side stacks, local-file import and library browser (squigmatch_mobile/session.py).

Stacking mirrors the PC app's workspace.py (_add_measurements, _remove_selected): the side's curve is
measurements.summarize() of the members, a stack never mixes rigs or repeats a curve, and a target curve is
replaced, not averaged."""
import os
import tempfile
import unittest
from unittest import mock

import numpy as np

from squigmatch import devices, dsp, library, measurements, squig
from squigmatch.dsp import FREQ_GRID, PEQFilter
from squigmatch_mobile import session as sm
from tests.test_mobile import HEXA, INDEX, MK4, P8, Z1R_5128, entry
from tests.util import fr_text, iem_like_curve


def varied_download(e, variant=None, use_cache=True):
    """A different curve per (reviewer, variant), so averaging them is visible."""
    variant = variant or e["variants"][0]
    seed = sum(map(ord, e["reviewer"] + variant["name"]))
    spl = iem_like_curve(seed % 50) + dsp.cascade_db([PEQFilter("PK", 3000 + seed % 7 * 400, 3, 1.5)])
    return measurements.Measurement(spl=spl, valid=np.ones(FREQ_GRID.size, bool), label=f"{e['model']} — {e['reviewer']}",
                                    model=e["model"], reviewer=e["reviewer"], rig=e["rig"], variant=variant["name"],
                                    brand=e["brand"], short=e["short"], base_url=e["base_url"], file=variant["file"])


GOLDEN_REW = "\n".join(
    ["* Measurement data saved by REW", "* Source: golden", "* Freq(Hz), SPL(dB), Phase(degrees)", ""]
    + [f"{f:.3f}, {90 + 3 * np.sin(np.log2(f)):.3f}, 0.0" for f in np.geomspace(20, 20000, 60)])
GOLDEN_COMMA_DECIMALS = "Frequency;dB\n" + "\n".join(
    f"{f:.2f};{88 + 2 * np.cos(np.log2(f)):.2f}".replace(".", ",") for f in np.geomspace(20, 20000, 40))


class LocalFileTests(unittest.TestCase):
    def test_rew_header_lines_are_skipped(self):
        m = squig.local_measurement_from_text(GOLDEN_REW, "My IEM", "tag")
        self.assertEqual((m.model, m.label, m.reviewer, m.rig, m.source_path),
                         ("My IEM", "My IEM [local file]", "Local file", "unknown", "tag"))
        self.assertTrue(m.valid[(FREQ_GRID > 100) & (FREQ_GRID < 10000)].all())
        want = 90 + 3 * np.sin(np.log2(1000.0))
        self.assertAlmostEqual(float(np.interp(1000, FREQ_GRID, m.spl)), want, delta=0.3)

    def test_csv_with_semicolons_and_decimal_commas(self):
        m = squig.local_measurement_from_text(GOLDEN_COMMA_DECIMALS, "csv")
        self.assertAlmostEqual(float(np.interp(1000, FREQ_GRID, m.spl)), 88 + 2 * np.cos(np.log2(1000.0)), delta=0.3)

    def test_too_few_points_raise(self):
        with self.assertRaises(ValueError):
            squig.local_measurement_from_text("Freq,SPL\n100,80\n200,81\n", "short")

    def test_the_file_path_api_still_works(self):
        d = tempfile.mkdtemp()
        p = os.path.join(d, "Left ear.txt")
        with open(p, "w", encoding="utf-8") as f:
            f.write(GOLDEN_REW)
        m = squig.load_local_measurement(p)
        self.assertEqual((m.model, m.source_path), ("Left ear", p))


class StackTests(unittest.TestCase):
    def setUp(self):
        self.lib = library.Library(os.path.join(tempfile.mkdtemp(), "library.json"))
        self.s = sm.Session(squig.KIND_IEM, self.lib, devices.BUILTIN_DEVICES)
        self.s.index = INDEX
        p = mock.patch.object(squig, "download_measurement", varied_download)
        p.start()
        self.addCleanup(p.stop)

    def load(self, side, e, vi=0, every=False):
        ms, skipped = self.s.download(e, vi, every)
        return self.s.set_side(side, e, vi, every, ms, skipped)

    def expect(self, *pairs):
        """What the PC app would show for these (entry, variant index) members: summarize() of the downloads."""
        return measurements.summarize([varied_download(e, e["variants"][vi]) for e, vi in pairs]).spl

    def test_first_stack_is_a_normal_load_then_members_are_averaged(self):
        out = self.s.stack_download("source", MK4, 0)
        self.assertEqual(out["added"], 1)
        self.assertEqual(self.s.sides["source"].entry, MK4)   # keeps its variant dropdown
        self.assertFalse(self.s.sides["source"].stacked)
        out = self.s.stack_download("source", MK4, 1)         # another variant of the same model
        self.assertEqual(out["added"], 1)
        sd = self.s.sides["source"]
        self.assertTrue(sd.stacked and not sd.every_reviewer)
        np.testing.assert_allclose(sd.summary.spl, self.expect((MK4, 0), (MK4, 1)))
        self.assertEqual(self.s.describe("source"), "ThieAudio Monarch MkIV: median of 2 measurements (711)")
        self.s.stack_download("source", HEXA[0], 0)
        np.testing.assert_allclose(self.s.sides["source"].summary.spl, self.expect((MK4, 0), (MK4, 1), (HEXA[0], 0)))
        self.assertEqual([m["variant"] for m in self.s.members("source")], ["mode: standard", "mode: rumble", ""])

    def test_duplicates_and_other_rigs_are_not_added(self):
        self.s.stack_download("source", P8)
        again = self.s.stack_download("source", P8)
        self.assertEqual(again["added"], 0)
        self.assertIn("already in the source average", again["notes"][0])
        other = self.s.stack_download("source", Z1R_5128)
        self.assertEqual(other["added"], 0)
        self.assertIn("Averaging across rigs", other["notes"][0])
        self.assertEqual(len(self.s.sides["source"].measurements), 1)

    def test_local_file_takes_the_stack_rig_and_duplicates_are_by_tag(self):
        self.s.stack_download("source", P8)
        m = squig.local_measurement_from_text(GOLDEN_REW, "mine", "imported:mine:abc")
        self.assertEqual(self.s.add_measurements("source", [m], replace=False)["added"], 1)
        self.assertEqual(self.s.sides["source"].summary.rig, "711")
        self.assertEqual(self.s.add_measurements("source", [m], replace=False)["added"], 0)
        self.assertEqual(self.s.members("source")[-1]["local"], True)

    def test_replace_discards_the_stack_and_a_target_curve_is_not_averaged(self):
        self.s.stack_download("source", P8)
        self.s.stack_download("source", HEXA[0])
        m = squig.local_measurement_from_text(GOLDEN_REW, "mine", "imported:mine:abc")
        self.s.add_measurements("source", [m], replace=True)
        self.assertEqual([x["name"] for x in self.s.members("source")], ["mine"])
        self.assertIsNone(self.s.sides["source"].entry)
        self.s.set_target_curve({"name": "Harman", "category": "standard"}, varied_download(P8))
        out = self.s.add_measurements("target", [m], replace=False)
        self.assertTrue(out["replaced_curve"])
        self.assertIsNone(self.s.target_curve)
        self.assertEqual(len(self.s.sides["target"].measurements), 1)

    def test_remove_member_and_clear_match_the_remaining_median(self):
        for e in (P8, HEXA[0], HEXA[1]):
            self.s.stack_download("source", e)
        self.s.stack_download("target", MK4)
        self.s.filters = [PEQFilter("PK", 1000, 1, 1)]
        gen = self.s.generation["source"]
        removed = self.s.remove_member("source", 0)
        self.assertEqual(removed.model, P8["model"])
        np.testing.assert_allclose(self.s.sides["source"].summary.spl, self.expect((HEXA[0], 0), (HEXA[1], 0)))
        self.assertEqual(self.s.filters, [])           # the EQ was for another pair
        self.assertEqual(self.s.generation["source"], gen + 1)
        self.assertEqual(self.s.remove_member("source", 0).reviewer, "R0")
        self.assertEqual(len(self.s.sides["source"].measurements), 1)
        self.s.remove_member("source", 0)              # the last one leaves the side empty
        self.assertFalse(self.s.loaded("source"))
        with self.assertRaises(ValueError):
            self.s.remove_member("source", 0)
        self.assertEqual(self.s.clear_stack("target"), 1)
        self.assertEqual(self.s.clear_stack("target"), 0)
        self.assertFalse(self.s.loaded("target"))

    def test_stack_all_is_the_median_of_every_reviewer(self):
        self.load("source", HEXA[1], every=True)       # what Stack all does (bridge.stack_all)
        self.assertEqual(len(self.s.sides["source"].measurements), 5)
        np.testing.assert_allclose(self.s.sides["source"].summary.spl,
                                   self.expect(*[(e, 0) for e in HEXA]))

    def test_download_that_arrives_after_the_side_changed_is_refused(self):
        real = varied_download

        def slow(e, variant=None, use_cache=True):
            self.s.generation["source"] += 1
            return real(e, variant, use_cache)
        with mock.patch.object(squig, "download_measurement", slow):
            with self.assertRaises(ValueError):
                self.s.stack_download("source", P8)
        self.assertFalse(self.s.loaded("source"))

    def test_imported_files_cannot_be_favourited(self):
        m = squig.local_measurement_from_text(GOLDEN_REW, "mine", "imported:mine:abc")
        self.s.add_measurements("source", [m], replace=True)
        with self.assertRaises(sm.NotReady):
            self.s.toggle_list("source", library.FAVOURITES)


class BrowseTests(unittest.TestCase):
    def setUp(self):
        self.lib = library.Library(os.path.join(tempfile.mkdtemp(), "library.json"))
        self.s = sm.Session(squig.KIND_IEM, self.lib, devices.BUILTIN_DEVICES)
        self.s.index = INDEX + [entry("Moondrop Blessing 2", "Moondrop", ("tips: foam", "tips: spinfit", "nozzle: red"),
                                      reviewer="Zed")]

    def models(self, **flt):
        return [r["model"] for r in self.s.browse(flt)["rows"]]

    def test_unfiltered_lists_everything_sorted_by_model(self):
        out = self.s.browse({})
        self.assertEqual((out["total"], out["matched"]), (len(self.s.index), len(self.s.index)))
        models = [r["model"].casefold() for r in out["rows"]]
        self.assertEqual(models, sorted(models))
        blessing = next(r for r in out["rows"] if r["brand"] == "Moondrop")
        self.assertEqual((blessing["variant_label"], blessing["whole"], blessing["variants"]), ("3 variants", True, 3))
        self.assertEqual(self.s.index[blessing["id"]]["model"], "Moondrop Blessing 2")

    def test_filters_brand_text_rig_variants(self):
        self.assertEqual(self.models(brand="moondrop"), ["Moondrop Blessing 2"])
        self.assertEqual(self.models(text="kiwi performer"), ["Kiwi Ears Performer 8s"])
        self.assertEqual(self.models(text="zed"), ["Moondrop Blessing 2"])          # reviewer is searched
        self.assertEqual(self.models(rig="5128"), ["Sony IER-Z1R"])
        self.assertEqual(sorted(self.models(variants_only=True)), ["Moondrop Blessing 2", "ThieAudio Monarch MkIV"])
        self.assertEqual(self.s.browse({"text": "nonexistent"})["matched"], 0)

    def test_tips_and_nozzle_filters_list_the_matching_variants(self):
        rows = self.s.browse({"tips": "spin"})["rows"]
        self.assertEqual([(r["model"], r["variant_label"], r["variant"], r["whole"]) for r in rows],
                         [("Moondrop Blessing 2", "tips: spinfit", 1, False)])
        rows = self.s.browse({"nozzle": "red", "brand": "Moondrop"})["rows"]
        self.assertEqual(rows[0]["variant"], 2)
        self.assertEqual(self.s.browse({"tips": "spin", "nozzle": "red"})["matched"], 0)  # both must match one variant

    def test_sorting_and_limit(self):
        self.assertEqual(self.models(sort="brand")[0], "Kiwi Ears Performer 8s")
        self.assertEqual(self.models(sort="brand", desc=True)[0], "Truthear Hexa")
        self.assertEqual(self.models(sort="rig")[0], "Sony IER-Z1R")
        out = self.s.browse({"limit": 3})
        self.assertEqual((len(out["rows"]), out["matched"]), (3, len(self.s.index)))
        with self.assertRaises(ValueError):
            self.s.browse({"sort": "colour"})

    def test_favourites_and_mine_marks_and_sorting(self):
        item = library.item_from_entry(HEXA[2])
        self.lib.toggle(squig.KIND_IEM, library.FAVOURITES, item)
        self.lib.toggle(squig.KIND_IEM, library.OWNED, library.item_from_entry(P8))
        rows = self.s.browse({"sort": "fav"})["rows"]
        self.assertEqual((rows[0]["model"], rows[0]["fav"]), ("Truthear Hexa", True))
        self.assertTrue(rows[0]["reviewer"] == "R2" and sum(r["fav"] for r in rows) == 1)
        rows = self.s.browse({"sort": "mine"})["rows"]
        self.assertEqual((rows[0]["model"], rows[0]["mine"]), ("Kiwi Ears Performer 8s", True))

    def test_saved_scopes_give_saved_ids_in_state_order(self):
        self.lib.toggle(squig.KIND_IEM, library.FAVOURITES, library.item_from_entry(HEXA[2]))
        self.lib.toggle(squig.KIND_IEM, library.OWNED, library.item_from_entry(P8))
        self.lib.toggle(squig.KIND_IEM, library.OWNED, library.item_from_entry(MK4, MK4["variants"][1]))
        owned = self.s.browse({"scope": "owned"})
        self.assertEqual(owned["total"], 2)
        self.assertEqual({r["saved_id"]: r["model"] for r in owned["rows"]},
                         {0: "Kiwi Ears Performer 8s", 1: "ThieAudio Monarch MkIV"})
        fav = self.s.browse({"scope": "favourites"})["rows"]
        self.assertEqual([(r["saved_id"], r["model"]) for r in fav], [(2, "Truthear Hexa")])
        saved = self.s.saved_items()   # the ids the bridge's load_saved takes
        self.assertEqual(saved[2][1].model, "Truthear Hexa")
        self.assertEqual(self.s.browse({"scope": "owned", "text": "monarch"})["matched"], 1)
        self.assertEqual(self.s.browse_brands("owned"), ["Kiwi Ears", "ThieAudio"])
        self.assertIn("Moondrop", self.s.browse_brands())
        with self.assertRaises(ValueError):
            self.s.browse({"scope": "nope"})


if __name__ == "__main__":
    unittest.main()
