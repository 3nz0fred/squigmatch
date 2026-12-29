"""The preset library (squigmatch/presets.py): CRUD, favourites, search, import / export, damaged files, stats."""
import json
import shutil
import tempfile
import unittest

import pytest
from pathlib import Path

from squigmatch import presets
from squigmatch.manual_eq import ManualEq

APO_TEXT = ("Preamp: -5.8 dB\r\n"
            "Filter 1: ON LS Fc 105 Hz Gain 4.1 dB Q 0.70\r\n"
            "Filter 2: OFF PK Fc 2795 Hz Gain -2.3 dB Q 1.40\r\n"
            "Filter 3: ON HS Fc 8000 Hz Gain -1.5 dB Q 0.70\r\n")
AUTOEQ_TEXT = "# AutoEq\nPreamp: -3.2 dB\nFilter 1: ON PK Fc 500 Hz Gain -1.5 dB Q 2.00\n"


def band(i, gain=1.0, enabled=True):
    return {"type": "PK", "fc": 100.0 * (i + 1), "gain": gain, "q": 1.0, "enabled": enabled}


def eq_with(n, gain=1.0, preamp=-3.0):
    return {"preamp": preamp, "bands": [band(i, gain) for i in range(n)]}


class LibraryTests(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp(prefix="sm-presets-"))
        self.path = self.dir / "presets.json"
        self.lib = presets.Library(self.path)

    def tearDown(self):
        shutil.rmtree(self.dir, ignore_errors=True)

    def reopen(self):
        return presets.Library(self.path)

    def test_default_path_is_config_dir(self):
        from unittest import mock
        from squigmatch import squig
        with mock.patch.object(squig, "CONFIG_DIR", self.dir):
            self.assertEqual(presets.Library().path, self.dir / "presets.json")

    def test_save_get_and_persist(self):
        p = self.lib.save("  My   Sundara ", eq_with(3), kind="headphone")
        self.assertRegex(p.id, r"^[0-9a-f]{12}$")
        self.assertEqual((p.name, p.source, p.kind, p.favourite), ("My Sundara", "mine", "headphone", False))
        self.assertEqual(self.lib.get(p.id).eq, p.eq)
        again = self.reopen().get(p.id)
        self.assertEqual(again.to_dict(), p.to_dict())
        self.assertEqual(len(json.loads(self.path.read_text(encoding="utf-8"))["presets"]), 1)

    def test_save_needs_a_name_and_known_kind_and_source(self):
        with self.assertRaisesRegex(ValueError, "name"):
            self.lib.save("   ", eq_with(1))
        with self.assertRaises(ValueError):
            self.lib.save("x", eq_with(1), kind="speaker")
        with self.assertRaises(ValueError):
            self.lib.save("x", eq_with(1), source="web")

    def test_save_accepts_a_manual_eq(self):
        eq = ManualEq.from_dict(eq_with(2))
        p = self.lib.save("from editor", eq)
        self.assertEqual(p.eq, eq.to_dict())

    def test_ids_are_unique(self):
        ids = {self.lib.save(f"p{i}", eq_with(1)).id for i in range(30)}
        self.assertEqual(len(ids), 30)

    def test_rename_update_eq_duplicate_delete(self):
        p = self.lib.save("one", eq_with(2))
        self.assertEqual(self.lib.rename(p.id, "renamed").name, "renamed")
        self.assertEqual(len(self.lib.update_eq(p.id, eq_with(4)).eq["bands"]), 4)
        d = self.lib.duplicate(p.id)
        self.assertNotEqual(d.id, p.id)
        self.assertEqual((d.name, d.eq), ("renamed (copy)", self.lib.get(p.id).eq))
        self.lib.delete(p.id)
        self.assertEqual([x.id for x in self.lib.list()], [d.id])
        with self.assertRaisesRegex(ValueError, "no preset"):
            self.lib.get(p.id)
        with self.assertRaises(ValueError):
            self.lib.rename("nope", "x")

    def test_favourites_and_list_filters(self):
        a = self.lib.save("alpha", eq_with(1))
        b = self.lib.save("beta", eq_with(1))
        self.lib.set_favourite(b.id, True)
        self.assertEqual([p.name for p in self.lib.list()], ["alpha", "beta"])
        self.assertEqual([p.name for p in self.lib.list("favourites")], ["beta"])
        self.lib.set_favourite(b.id, False)
        self.assertEqual(self.lib.list("favourites"), [])
        self.assertTrue(self.reopen().get(a.id) is not None)
        with self.assertRaises(ValueError):
            self.lib.list("mine")

    def test_text_search_every_word_over_name_author_details(self):
        self.lib.save("Sundara EQ", eq_with(1), author="crinacle", details="Measured on 711")
        self.lib.save("HD 650", eq_with(1), author="oratory1990", details="over-ear")
        self.assertEqual([p.name for p in self.lib.list(query="sundara")], ["Sundara EQ"])
        self.assertEqual([p.name for p in self.lib.list(query="CRINACLE 711")], ["Sundara EQ"])
        self.assertEqual([p.name for p in self.lib.list(query="crinacle oratory")], [])
        self.assertEqual(len(self.lib.list(query="  ")), 2)

    def test_save_copy_reuses_an_identical_online_preset(self):
        src = presets.Preset(id="x", name="HD 650", eq=eq_with(2), source="autoeq", author="oratory1990")
        first = self.lib.save_copy(src)
        again = self.lib.save_copy(src)
        self.assertEqual(first.id, again.id)
        self.assertEqual(len(self.lib.list()), 1)
        self.assertEqual(first.source, "autoeq")

    def test_more_than_twelve_bands_are_kept(self):
        p = self.lib.save("big", eq_with(20), source="opra")
        self.assertEqual(len(self.reopen().get(p.id).eq["bands"]), 20)


class ImportExportTests(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp(prefix="sm-presets-io-"))
        self.lib = presets.Library(self.dir / "presets.json")

    def tearDown(self):
        shutil.rmtree(self.dir, ignore_errors=True)

    def test_import_apo_text(self):
        p, warnings = self.lib.import_text("Performer 8", APO_TEXT)
        self.assertEqual((p.name, p.source), ("Performer 8", "mine"))
        self.assertEqual(len(p.eq["bands"]), 3)
        self.assertFalse(p.eq["bands"][1]["enabled"])
        self.assertAlmostEqual(p.eq["preamp"], -5.8)
        self.assertEqual(warnings, [])

    def test_import_autoeq_text_and_unknown_lines_are_reported(self):
        text = AUTOEQ_TEXT + "Filter 2: ON LP Fc 9000 Hz Gain 0 dB Q 0.7\n"
        p, warnings = self.lib.import_text("file", text)
        self.assertEqual(len(p.eq["bands"]), 1)
        self.assertTrue(any("'LP'" in w for w in warnings))

    def test_import_text_without_an_eq_raises(self):
        with self.assertRaises(ValueError):
            self.lib.import_text("empty", "")
        with self.assertRaises(ValueError):
            self.lib.import_text("junk", "hello world\n")
        self.assertEqual(self.lib.list(), [])

    def test_export_formats(self):
        p, _ = self.lib.import_text("Performer 8", APO_TEXT)
        name, apo = self.lib.export_preset(p.id, "apo")
        self.assertEqual(name, "Performer 8.txt")
        self.assertIn("Preamp: -5.80 dB", apo)
        self.assertIn("Filter 2: OFF PK Fc 2795 Hz Gain -2.30 dB Q 1.400", apo)
        name, auto = self.lib.export_preset(p.id, "autoeq")
        self.assertIn("Filter 1: ON LSC Fc 105 Hz Gain 4.10 dB Q 0.70", auto)
        name, wav = self.lib.export_preset(p.id, "wavelet")
        self.assertEqual(name, "Performer 8 (Wavelet).txt")
        self.assertTrue(wav.startswith("GraphicEQ: "))
        with self.assertRaises(ValueError):
            self.lib.export_preset(p.id, "csv")

    def test_export_apo_text_reads_back(self):
        p, _ = self.lib.import_text("round", APO_TEXT)
        _, text = self.lib.export_preset(p.id, "apo")
        back, warnings = ManualEq.from_text(text)
        self.assertEqual(warnings, [])
        self.assertEqual([b.type for b in back.bands], [b["type"] for b in p.eq["bands"]])

    def test_library_json_export_and_merge_with_id_collisions(self):
        a = self.lib.save("alpha", eq_with(1))
        b = self.lib.save("beta", eq_with(2))
        self.lib.set_favourite(b.id, True)
        name, text = self.lib.export_library("all")
        self.assertEqual(name, "SquigMatch presets.json")
        other = presets.Library(self.dir / "other.json")
        # identical content comes back: same ids, so both are skipped
        r = other.import_library(text)
        self.assertEqual((r["added"], r["skipped"]), (2, 0))
        again = other.import_library(text)
        self.assertEqual((again["added"], again["skipped"]), (0, 2))
        # same id, different content: kept as a new preset with a new id
        clash = json.dumps({"presets": [{"id": a.id, "name": "other alpha", "eq": eq_with(1)}]})
        r = other.import_library(clash)
        self.assertEqual(r["added"], 1)
        ids = [p.id for p in other.list()]
        self.assertEqual(len(ids), len(set(ids)))
        self.assertEqual(sorted(p.name for p in other.list()), ["alpha", "beta", "other alpha"])
        # a damaged entry is reported and the rest imports
        bad = json.dumps({"presets": [{"name": "no eq"}, {"name": "fine", "eq": eq_with(1)}]})
        r = other.import_library(bad)
        self.assertEqual(r["added"], 1)
        self.assertEqual(len(r["warnings"]), 1)

    def test_importing_the_same_file_again_adds_nothing_after_a_rename_or_without_ids(self):
        ear = self.lib.save("Ear", eq_with(1))
        _name, text = self.lib.export_library("all")
        self.lib.rename(ear.id, "Ear edited")
        results = [self.lib.import_library(text) for _ in range(3)]
        self.assertEqual([(r["added"], r["skipped"]) for r in results], [(1, 0), (0, 1), (0, 1)])
        self.assertEqual(sorted(p.name for p in self.lib.list()), ["Ear", "Ear edited"])
        bare = json.dumps([{"name": "bare", "eq": eq_with(2)}])
        self.assertEqual([self.lib.import_library(bare)["added"] for _ in range(2)], [1, 0])
        # another author's preset of the same name and EQ is its own preset
        other = json.dumps([{"name": "bare", "eq": eq_with(2), "author": "someone"}])
        self.assertEqual(self.lib.import_library(other)["added"], 1)

    def test_favourites_export_and_bare_list_import(self):
        p = self.lib.save("fav", eq_with(1))
        self.lib.save("plain", eq_with(1))
        self.lib.set_favourite(p.id, True)
        name, text = self.lib.export_library("favourites")
        self.assertIn("favourite", name)
        self.assertEqual([x["name"] for x in json.loads(text)["presets"]], ["fav"])
        other = presets.Library(self.dir / "bare.json")
        self.assertEqual(other.import_library(json.dumps([{"name": "bare", "eq": eq_with(1)}]))["added"], 1)
        with self.assertRaises(ValueError):
            other.import_library("not json")
        with self.assertRaises(ValueError):
            other.import_library(json.dumps({"hello": 1}))


class DamagedFileTests(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp(prefix="sm-presets-bad-"))
        self.path = self.dir / "presets.json"

    def tearDown(self):
        shutil.rmtree(self.dir, ignore_errors=True)

    def test_damaged_file_is_kept_as_bak_and_library_starts_empty(self):
        self.path.write_text("{ this is not json", encoding="utf-8")
        lib = presets.Library(self.path)
        self.assertEqual(lib.list(), [])
        bak = self.dir / "presets.json.bak"
        self.assertEqual(bak.read_text(encoding="utf-8"), "{ this is not json")
        self.assertFalse(self.path.exists())
        lib.save("fresh", {"preamp": 0, "bands": []})
        self.assertEqual([p.name for p in presets.Library(self.path).list()], ["fresh"])

    def test_wrong_shape_is_damaged_and_an_old_bak_is_not_overwritten(self):
        (self.dir / "presets.json.bak").write_text("old", encoding="utf-8")
        self.path.write_text(json.dumps({"presets": "nope"}), encoding="utf-8")
        self.assertEqual(presets.Library(self.path).list(), [])
        self.assertEqual((self.dir / "presets.json.bak").read_text(encoding="utf-8"), "old")
        baks = [p for p in self.dir.iterdir() if p.name.startswith("presets.json.") and p.name.endswith(".bak")]
        self.assertEqual(len(baks), 2)

    def test_one_bad_preset_does_not_lose_the_others(self):
        good = {"id": "aaa", "name": "good", "eq": {"preamp": -1, "bands": [band(0)]}}
        bad = {"id": "bbb", "name": "bad", "eq": {"bands": [{"type": "LP", "fc": 1, "gain": 0, "q": 1}]}}
        self.path.write_text(json.dumps({"presets": [bad, good]}), encoding="utf-8")
        lib = presets.Library(self.path)
        self.assertEqual([p.name for p in lib.list()], ["good"])


class StatsTests(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp(prefix="sm-presets-stats-"))
        self.lib = presets.Library(self.dir / "presets.json")

    def tearDown(self):
        shutil.rmtree(self.dir, ignore_errors=True)

    def test_stats_counts_enabled_and_fit(self):
        bands = [band(i) for i in range(10)] + [band(10, enabled=False)]
        p = self.lib.save("eleven", {"preamp": -4.5, "bands": bands})
        s = self.lib.stats(p)
        self.assertEqual(s, {"preamp": -4.5, "filters": 10, "fits": True, "source_label": "My Library"})
        self.assertTrue(self.lib.stats(p, band_limit=11)["fits"])
        self.assertFalse(self.lib.stats(p, band_limit=10)["fits"])

    def test_stats_for_a_big_online_preset(self):
        p = self.lib.save("opra", eq_with(20), source="opra", author="someone")
        s = self.lib.stats(p)
        self.assertFalse(s["fits"])
        self.assertEqual(s["filters"], 20)
        self.assertEqual(s["source_label"], "OPRA · someone")
        m = self.lib.save("auto", eq_with(3), source="autoeq", author="oratory1990")
        self.assertEqual(self.lib.stats(m)["source_label"], "AutoEQ · oratory1990")


if __name__ == "__main__":
    unittest.main()


def test_non_utf8_library_is_moved_aside(tmp_path):
    path = tmp_path / "presets.json"
    path.write_bytes(b"\xff\xfe\x00garbage")
    lib = presets.Library(path)
    assert lib.presets == []
    assert (tmp_path / "presets.json.bak").exists()
    lib.save("New", {"preamp": 0, "bands": []})
    assert path.exists()


def test_damaged_library_that_cannot_be_moved_is_not_overwritten(tmp_path, monkeypatch):
    path = tmp_path / "presets.json"
    path.write_text("{not json", encoding="utf-8")

    def refuse(*_a, **_k):
        raise PermissionError(13, "in use")
    monkeypatch.setattr(presets.os, "replace", refuse)
    lib = presets.Library(path)
    monkeypatch.undo()
    with pytest.raises(OSError):
        lib.save("New", {"preamp": 0, "bands": []})
    assert path.read_text(encoding="utf-8") == "{not json"
