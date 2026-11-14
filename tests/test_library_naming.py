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

    def test_valid_json_of_the_wrong_shape_never_stops_the_app(self):
        good = {"model": "Truthear Hexa", "base_url": "https://r.squig.link/data/", "file": "Hexa"}
        shapes = ["null", "[]", '"text"', "42", '{"items": null}', '{"items": []}', '{"items": {"iem": []}}',
                  '{"items": {"iem": null}}', '{"items": {"iem": {"owned": "x"}}}', '{"items": {"iem": {"owned": [1, null]}}}',
                  '{"items": {"iem": {"owned": [{"model": 7}, {"model": "X", "variants": "oops"}, {"brand": "no model"}]}}}']
        for text in shapes:
            with open(self.path, "w") as f:
                f.write(text)
            lib = Library(self.path)  # must not raise
            self.assertLessEqual(len(lib.get("iem", library.OWNED)), 1, text)
        import json
        with open(self.path, "w") as f:  # an item saved without "kind" takes it from the list it is in
            json.dump({"items": {"headphone": {"owned": [good, {"model": 3}], "favourites": None}}}, f)
        owned = Library(self.path).get("headphone", library.OWNED)
        self.assertEqual([(i.kind, i.model, i.file) for i in owned], [("headphone", "Truthear Hexa", "Hexa")])

    def test_variants_with_the_same_name_are_separate_items(self):
        e = entry("ArpegEar Hane", "ArpegEar")
        e["variants"] = [{"name": "switch: 0111", "file": "Hane (0111)"}, {"name": "switch: 0111", "file": "Hane (1000)"}]
        a, b = library.item_from_entry(e, e["variants"][0]), library.item_from_entry(e, e["variants"][1])
        self.assertNotEqual(a.key, b.key)
        self.assertTrue(self.lib.add("iem", library.OWNED, a))
        self.assertTrue(self.lib.add("iem", library.OWNED, b))
        saved = Library(self.path).get("iem", library.OWNED)[1]
        self.assertEqual(saved.variant_dict()["file"], "Hane (1000)")
        self.assertEqual(saved.variant_index(e["variants"]), 1)

    def test_item_from_a_downloaded_measurement_is_loadable(self):
        import numpy as np
        from squigmatch.measurements import Measurement
        m = Measurement(spl=np.zeros(3), valid=np.ones(3, bool), label="x", model="Moondrop Blessing 2", reviewer="Other",
                        rig="711", variant="tips: E-type", brand="Moondrop", short="Blessing 2",
                        base_url="https://other.squig.link/data/", file="Moondrop Blessing 2 tips: E-type")
        alone = library.item_from_measurement(m, "iem")
        self.assertEqual((alone.base_url, alone.file, alone.reviewer), (m.base_url, m.file, "Other"))
        self.assertEqual(alone.entry()["variants"], [{"name": "tips: E-type", "file": m.file}])
        other = entry("Moondrop Blessing 2", "Moondrop", ("no filter", "tips: E-type"), reviewer="Other", base=m.base_url)
        with_entry = library.item_from_measurement(m, "iem", other)
        self.assertEqual((with_entry.variant, len(with_entry.variants)), ("tips: E-type", 2))
        self.assertEqual(alone.key, with_entry.key)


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
    USER_CONFIG = "Preamp: -3 dB\nInclude: example.txt\n"
    OLD_MARKER = "# SquigMatch active profile (managed by SquigMatch: this line and the next are replaced on each push)"

    def test_first_push_appends_marked_include(self):
        out = export.apo_set_active_include(self.USER_CONFIG, "Performer 8s to Monarch MkIV.txt")
        self.assertEqual(out, f"{self.USER_CONFIG}\n{export.APO_MARKER}\nInclude: Performer 8s to Monarch MkIV.txt\n")
        self.assertTrue(export.apo_has_managed_include(out))
        self.assertFalse(export.apo_has_managed_include(self.USER_CONFIG))

    def test_profile_applies_to_every_device_and_channel(self):
        """A Device:/Channel: line applies to everything after it, so the block must reset the selection."""
        scoped = "Device: Speakers\nPreamp: -3 dB\nChannel: L\nFilter 1: ON PK Fc 100 Hz Gain 2 dB Q 1\n"
        out = export.apo_set_active_include(scoped, "A to B.txt")
        self.assertEqual(out, f"{scoped}\n{export.APO_MARKER}\nDevice: all\nChannel: all\nInclude: A to B.txt\n")
        only_channel = export.apo_set_active_include("# Device: commented out\nChannel: R\nPreamp: -1 dB\n", "A.txt")
        self.assertTrue(only_channel.endswith(f"{export.APO_MARKER}\nChannel: all\nInclude: A.txt\n"))
        again = export.apo_set_active_include(out, "C to D.txt")  # the whole block is replaced, not stacked up
        self.assertEqual(again, out.replace("A to B.txt", "C to D.txt"))

    def test_the_rest_of_config_txt_is_kept_byte_for_byte(self):
        text = "\r\n# my setup - Kopfh\u00f6rer\r\nPreamp: -4 dB\r\n\r\nInclude: peace.txt\r\n\r\n\r\n"
        for raw in (text.encode("utf-8"), b"\xef\xbb\xbf" + text.encode("utf-8"), text.encode("cp1252"),
                    b"\xff\xfe" + text.encode("utf-16-le"), text.replace("\r\n", "\n").encode("utf-8"),
                    b"Preamp: -4 dB", b""):
            once = export.apo_updated_config(raw, "A to B.txt")
            _text, enc, bom = export.decode_config(raw)
            nl = "\n" if (b"\n" in raw and b"\r" not in raw) else "\r\n"
            kept = raw + (nl.encode(enc) if raw and not raw.endswith(nl.encode(enc)) else b"")
            self.assertTrue(once.startswith(kept), raw)                      # nothing of the user's is altered...
            added = once[len(kept):].decode(enc)
            self.assertEqual(added, (nl if raw else "") + export.APO_MARKER + nl + "Include: A to B.txt" + nl, raw)
            self.assertEqual(once.startswith(b"\xef\xbb\xbf"), raw.startswith(b"\xef\xbb\xbf"))  # ...no BOM appears
            twice = export.apo_updated_config(once, "C to D.txt")
            self.assertEqual(twice, once.replace("A to B".encode(enc), "C to D".encode(enc)), raw)
            self.assertEqual(export.apo_updated_config(twice, "C to D.txt"), twice)  # pushing again changes nothing

    def test_name_that_does_not_fit_the_config_encoding_is_refused(self):
        ansi = "# Kopfh\u00f6rer\r\nPreamp: -4 dB\r\n".encode("cp1252")
        with self.assertRaises(UnicodeEncodeError):
            export.apo_updated_config(ansi, "HD 600 to 300\u03a9 target.txt")
        self.assertIn("300\u03a9".encode("utf-8"), export.apo_updated_config(b"Preamp: -4 dB\r\n", "300\u03a9.txt"))

    def test_reserved_names_and_foreign_files(self):
        for name in ("config", "Config", " CONFIG "):
            self.assertTrue(export.is_reserved_apo_name(export.safe_filename(name)), name)
        self.assertFalse(export.is_reserved_apo_name("config 2"))
        ours = export.apo_text([], 0.0, ["SquigMatch 7.1.1 \u2014 5-filter match"]).encode("utf-8")
        self.assertTrue(export.is_squigmatch_profile(ours))
        self.assertFalse(export.is_squigmatch_profile(b"# Peace's own file\r\nPreamp: -2 dB\r\n"))
        self.assertFalse(export.is_squigmatch_profile(b""))

    def test_block_written_by_710_is_recognised_and_replaced(self):
        old = f"{self.USER_CONFIG}\n{self.OLD_MARKER}\nInclude: Old profile.txt\n"
        self.assertTrue(export.apo_has_managed_include(old))
        out = export.apo_set_active_include(old, "New.txt")
        self.assertEqual(out, f"{self.USER_CONFIG}\n{export.APO_MARKER}\nInclude: New.txt\n")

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
