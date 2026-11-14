import os
import tempfile
import unittest

from squigmatch import export, library
from squigmatch.library import Filter, Library, LibraryItem


def entry(model, brand, variants=("Default",), reviewer="Rev", rig="711", base="https://r.squig.link/data/"):
    return {"model": model, "brand": brand, "short": model[len(brand):].strip(), "reviewer": reviewer, "rig": rig,
            "kind": "iem", "base_url": base, "variants": [{"name": v, "file": f"{model} {v}"} for v in variants],
            "label": f"{model} — [{reviewer} | {rig}]"}


MONARCH = entry("ThieAudio Monarch MkIV", "ThieAudio", ("mode: standard", "mode: rumble", "insert: deep"))
BLESSING = entry("Moondrop Blessing 2", "Moondrop", ("no filter", "tips: E-type", "tips: Spinfit W1"))
HEXA = entry("Truthear Hexa", "Truthear")
HEXA_CAPS = entry("TRUTHEAR Zero", "TRUTHEAR")


class LibraryTests(unittest.TestCase):
    def setUp(self):
        self.path = os.path.join(tempfile.mkdtemp(), "library.json")
        self.lib = Library(self.path)

    def test_add_toggle_and_persist(self):
        item = library.item_from_entry(MONARCH, MONARCH["variants"][1])
        self.assertTrue(self.lib.add("iem", library.OWNED, item))
        self.assertFalse(self.lib.add("iem", library.OWNED, item))  # no duplicates
        self.assertTrue(self.lib.toggle("iem", library.FAVOURITES, item))
        reloaded = Library(self.path)
        owned = reloaded.get("iem", library.OWNED)
        self.assertEqual(len(owned), 1)
        self.assertEqual(owned[0].variant, "mode: rumble")
        self.assertTrue(reloaded.contains("iem", library.FAVOURITES, item))
        self.assertFalse(reloaded.toggle("iem", library.FAVOURITES, item))
        self.assertEqual(Library(self.path).get("iem", library.FAVOURITES), [])

    def test_kinds_are_separate(self):
        item = library.item_from_entry(HEXA)
        self.lib.add("iem", library.OWNED, item)
        self.assertEqual(self.lib.get("headphone", library.OWNED), [])

    def test_variants_are_distinct_items_and_local_files_work(self):
        a = library.item_from_entry(BLESSING, BLESSING["variants"][0])
        b = library.item_from_entry(BLESSING, BLESSING["variants"][1])
        self.lib.add("iem", library.OWNED, a)
        self.lib.add("iem", library.OWNED, b)
        local = LibraryItem(kind="iem", model="My measurement", path=os.path.join(self.path + "_dir", "m.txt"))
        self.lib.add("iem", library.OWNED, local)
        self.assertEqual(len(self.lib.get("iem", library.OWNED)), 3)
        self.assertTrue(Library(self.path).get("iem", library.OWNED)[2].is_local)

    def test_item_rebuilds_a_loadable_entry(self):
        item = library.item_from_entry(MONARCH, MONARCH["variants"][2])
        e = item.entry()
        self.assertEqual(e["base_url"], MONARCH["base_url"])
        self.assertEqual(item.variant_dict()["file"], "ThieAudio Monarch MkIV insert: deep")

    def test_corrupt_file_is_ignored(self):
        with open(self.path, "w") as f:
            f.write("{not json")
        self.assertEqual(Library(self.path).get("iem", library.OWNED), [])


class FilterTests(unittest.TestCase):
    def test_brand_text_tips_nozzle_rig(self):
        self.assertIsNotNone(library.match_entry(MONARCH, Filter(brand="thieaudio")))
        self.assertIsNone(library.match_entry(MONARCH, Filter(brand="Moondrop")))
        self.assertIsNotNone(library.match_entry(BLESSING, Filter(text="moondrop 2")))
        self.assertIsNone(library.match_entry(BLESSING, Filter(text="moondrop 3")))
        self.assertEqual(library.match_entry(BLESSING, Filter(tips="spinfit")), [2])
        self.assertEqual(library.match_entry(BLESSING, Filter(tips="tips")), [1, 2])
        self.assertEqual(library.match_entry(MONARCH, Filter(nozzle="rumble")), [1])
        self.assertIsNone(library.match_entry(HEXA, Filter(nozzle="rumble")))
        self.assertIsNone(library.match_entry(MONARCH, Filter(rig="5128")))
        self.assertIsNone(library.match_entry(HEXA, Filter(variants_only=True)))
        self.assertIsNotNone(library.match_entry(MONARCH, Filter(variants_only=True)))

    def test_saved_items_filter_on_their_own_variant(self):
        rumble = library.item_from_entry(MONARCH, MONARCH["variants"][1])
        standard = library.item_from_entry(MONARCH, MONARCH["variants"][0])
        self.assertTrue(library.match_item(rumble, Filter(nozzle="rumble")))
        self.assertFalse(library.match_item(standard, Filter(nozzle="rumble")))

    def test_brands_merge_case_variants(self):
        many = [HEXA, HEXA, HEXA_CAPS, MONARCH]
        self.assertEqual(library.brands(many), ["ThieAudio", "Truthear"])


class NamingTests(unittest.TestCase):
    def test_profile_name(self):
        self.assertEqual(export.profile_name("Performer 8s", "Monarch MkIV"), "Performer 8s to Monarch MkIV")

    def test_safe_filename(self):
        self.assertEqual(export.safe_filename('Blessing 2: "Dusk" to Hexa/2?'), "Blessing 2 Dusk to Hexa2")
        self.assertEqual(export.safe_filename("CON"), "_CON")
        self.assertEqual(export.safe_filename("  ...  "), "SquigMatch profile")
        self.assertTrue(len(export.safe_filename("x" * 500)) <= 120)


class ApoConfigTests(unittest.TestCase):
    USER_CONFIG = "Device: Speakers\nPreamp: -3 dB\nInclude: example.txt\n"

    def test_first_push_appends_marked_include(self):
        out = export.apo_set_active_include(self.USER_CONFIG, "Performer 8s to Monarch MkIV.txt")
        self.assertTrue(out.startswith(self.USER_CONFIG.rstrip("\n")))
        self.assertTrue(out.endswith(f"{export.APO_MARKER}\nInclude: Performer 8s to Monarch MkIV.txt\n"))
        self.assertTrue(export.apo_has_managed_include(out))
        self.assertFalse(export.apo_has_managed_include(self.USER_CONFIG))

    def test_next_push_replaces_only_our_include(self):
        first = export.apo_set_active_include(self.USER_CONFIG, "A to B.txt")
        second = export.apo_set_active_include(first, "C to D.txt")
        self.assertNotIn("A to B.txt", second)
        self.assertIn("Include: example.txt", second)  # the user's own include survives
        self.assertEqual(second.count(export.APO_MARKER), 1)
        self.assertEqual(export.apo_set_active_include(second, "C to D.txt"), second)  # idempotent

    def test_legacy_70_include_is_migrated(self):
        legacy = self.USER_CONFIG + "\nInclude: squigmatch.txt\n"
        self.assertTrue(export.apo_has_managed_include(legacy))
        out = export.apo_set_active_include(legacy, "New.txt")
        self.assertNotIn("squigmatch.txt", out)
        self.assertIn("Include: New.txt", out)


if __name__ == "__main__":
    unittest.main()
