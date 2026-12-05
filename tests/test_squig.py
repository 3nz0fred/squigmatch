import tempfile
import unittest
from pathlib import Path
from unittest import mock

import numpy as np

from squigmatch import squig


class DirectoryTests(unittest.TestCase):
    """Real squigsites.json shapes, as of 2026-11."""

    def test_url_rules_per_url_type(self):
        cases = [
            ({"username": "precog", "urlType": "subdomain"}, {"folder": "/"}, "https://precog.squig.link/data/"),
            ({"username": "aden", "urlType": "subdomain"}, {"folder": "/headphones/"}, "https://aden.squig.link/headphones/data/"),
            ({"username": "hana", "urlType": "labFolder"}, {"folder": "/"}, "https://squig.link/lab/hana/data/"),
            ({"username": "crinacle", "urlType": "altDomain", "altDomain": "https://graph.hangout.audio"},
             {"folder": "/iem/711/"}, "https://graph.hangout.audio/iem/711/data/"),
            ({"username": "superreview", "urlType": "root"}, {"folder": "/"}, "https://squig.link/data/"),
            ({"username": "x", "urlType": "somethingNew"}, {"folder": "/"}, None),
        ]
        for site, db, want in cases:
            self.assertEqual(squig.build_db_base_url(site, db), want)

    def test_parse_directory_filters_types_and_detects_rig(self):
        sites = [
            {"username": "a", "name": "A", "urlType": "subdomain",
             "dbs": [{"type": "IEMs", "folder": "/"}, {"type": "Headphones", "folder": "/headphones/"}]},
            {"username": "b", "name": "B", "urlType": "subdomain",
             "dbs": [{"type": "5128", "folder": "/5128/"}, {"type": "IEMs", "folder": "/"}]},
            {"username": "a", "name": "A again", "urlType": "subdomain", "dbs": [{"type": "IEMs", "folder": "/"}]},
        ]
        got = squig.parse_directory(sites)
        self.assertEqual([t.base_url for t in got], ["https://a.squig.link/data/", "https://b.squig.link/5128/data/",
                                                    "https://b.squig.link/data/"])
        self.assertEqual([t.rig for t in got], ["711", "5128", "711"])
        self.assertEqual(got[1].reviewer, "B (5128)")


class KindTests(unittest.TestCase):
    SITES = [
        {"username": "a", "name": "A", "urlType": "subdomain",
         "dbs": [{"type": "IEMs", "folder": "/"}, {"type": "Headphones", "folder": "/headphones/"}]},
        {"username": "ea", "name": "Earphones Archive (headphones)", "urlType": "subdomain",
         "dbs": [{"type": "5128", "folder": "/headphones/"}]},
        {"username": "hz", "name": "Headphone Zone", "urlType": "subdomain", "dbs": [{"type": "IEMs", "folder": "/"}]},
        {"username": "b", "name": "B", "urlType": "subdomain", "dbs": [{"type": "5128", "folder": "/5128/"}]},
    ]

    def test_headphone_databases_are_split_out(self):
        iem = squig.parse_directory(self.SITES, squig.KIND_IEM)
        hp = squig.parse_directory(self.SITES, squig.KIND_HEADPHONE)
        self.assertEqual([t.base_url for t in iem], ["https://a.squig.link/data/", "https://hz.squig.link/data/",
                                                    "https://b.squig.link/5128/data/"])
        self.assertEqual([t.base_url for t in hp], ["https://a.squig.link/headphones/data/",
                                                   "https://ea.squig.link/headphones/data/"])
        self.assertEqual([t.rig for t in hp], [squig.HEADPHONE_RIG, "5128"])
        self.assertTrue(all(t.kind == squig.KIND_HEADPHONE for t in hp))

    def test_entries_carry_brand_and_short_name(self):
        db = squig.DBTarget("Rev", "711", "https://r.squig.link/data/")
        book = [{"name": "ThieAudio", "phones": [{"name": "Monarch MkIV", "file": "Monarch"}]},
                {"name": "Moondrop", "phones": [{"name": "Moondrop Blessing 2", "file": "B2"}]}]
        got = {e["model"]: e for e in squig.parse_phonebook(book, db)}
        self.assertEqual(got["ThieAudio Monarch MkIV"]["short"], "Monarch MkIV")
        self.assertEqual(got["ThieAudio Monarch MkIV"]["brand"], "ThieAudio")
        self.assertEqual(got["Moondrop Blessing 2"]["short"], "Blessing 2")
        self.assertEqual(squig.short_name("Hexa", "Truthear"), "Hexa")


class PhonebookTests(unittest.TestCase):
    def test_variants_from_file_and_suffix_lists(self):
        v = squig.extract_phone_variants("Blessing 2", ["Moondrop Blessing 2", "Moondrop Blessing 2 (E-type)"],
                                         ["(no filter)", "(tips: E-type)"])
        self.assertEqual([x["name"] for x in v], ["no filter", "tips: E-type"])
        self.assertEqual(v[1]["file"], "Moondrop Blessing 2 (E-type)")

    def test_left_right_pair_is_one_variant(self):
        v = squig.extract_phone_variants("X", ["X L.txt", "X R.txt"], None)
        self.assertEqual(v, [{"name": squig.DEFAULT_VARIANT, "file": "X"}])

    def test_sibling_entries_merge_into_variants(self):
        db = squig.DBTarget("Rev", "711", "https://r.squig.link/data/")
        book = [{"name": "Acme", "phones": [{"name": "Nova Bass", "file": "Nova Bass"},
                                            {"name": "Nova Treble", "file": "Nova Treble"},
                                            {"name": "Nova Switch On", "file": "Nova SwOn"}]}]
        entries = squig.parse_phonebook(book, db)
        self.assertEqual(len(entries), 1)
        self.assertEqual(entries[0]["model"], "Acme Nova")
        self.assertEqual(sorted(v["name"] for v in entries[0]["variants"]), ["Bass", "Switch On", "Treble"])

    def test_a_trailing_word_is_only_a_variant_when_the_model_has_siblings(self):
        db = squig.DBTarget("Rev", "711", "https://r.squig.link/data/")
        book = [{"name": "CrinEar", "phones": [{"name": "Reference", "file": "CrinEar Reference"},
                                               {"name": "Meta", "file": "CrinEar Meta"}]},
                {"name": "Truthear", "phones": [{"name": "Zero", "file": "Zero"}, {"name": "Zero:RED", "file": "Zero RED"},
                                                {"name": "Hola Foam", "file": "Hola Foam"}]},
                {"name": "Origami", "phones": [{"name": "Silver", "file": "Origami Silver"}]},
                {"name": "Acme", "phones": [{"name": "Nova Red", "file": "Nova Red"}, {"name": "Nova", "file": "Nova"}]}]
        got = {e["model"]: [v["name"] for v in e["variants"]] for e in squig.parse_phonebook(book, db)}
        self.assertEqual(got, {"CrinEar Reference": ["Default"], "CrinEar Meta": ["Default"],  # a product name, not a variant
                               "Truthear Zero": ["Default"], "Truthear Zero:RED": ["Default"],  # a different product
                               "Truthear Hola Foam": ["Default"],                               # no sibling to belong to
                               "Origami Silver": ["Default"],
                               "Acme Nova": ["Default", "Red"]})                                # plain model listed first

    def test_duplicate_phonebook_lines_get_distinct_variant_names(self):
        db = squig.DBTarget("Rev", "711", "https://r.squig.link/data/")
        book = [{"name": "HBB", "phones": [{"name": "Sample Qb", "file": "Qb A"}, {"name": "Sample Qb", "file": "Qb B"},
                                           {"name": "Hane", "file": ["H1", "H2", "H1"], "suffix": ["0111", "0111", "x"]}]}]
        got = {e["model"]: e["variants"] for e in squig.parse_phonebook(book, db)}
        self.assertEqual(got["HBB Sample Qb"], [{"name": "Default", "file": "Qb A"}, {"name": "Default (2)", "file": "Qb B"}])
        self.assertEqual(got["HBB Hane"], [{"name": "0111", "file": "H1"}, {"name": "0111 (2)", "file": "H2"}])

    def test_suffix_brackets(self):
        clean = squig._clean_suffix
        self.assertEqual(clean("(tips: E-type)"), "tips: E-type")
        self.assertEqual(clean(" [[Stock]] "), "Stock")
        self.assertEqual(clean("(nozzle: reference) [yellow]"), "(nozzle: reference) [yellow]")
        self.assertEqual(clean("(Pre-2019) (Tips: Stock)"), "(Pre-2019) (Tips: Stock)")
        self.assertEqual(clean("S3 (Crin's)"), "S3 (Crin's)")
        self.assertEqual(clean(None), "")

    def test_search_matches_fields_not_the_display_label(self):
        def e(model, brand, variants=("Default",), reviewer="Rev"):
            n = len(variants)
            return {"model": model, "brand": brand, "short": squig.short_name(model, brand), "reviewer": reviewer, "rig": "711",
                    "variants": [{"name": v, "file": v} for v in variants],
                    "label": f"{model}{f' ({n} variants)' if n > 1 else ''}  \u2014  [{reviewer} | 711]"}
        idx = [e("Recode 1", "Recode", ("a", "b", "c", "d")), e("Moondrop Aria", "Moondrop"),
               e("Moondrop Blessing2", "Moondrop", reviewer="Animagus"), e("Moondrop Blessing 2", "Moondrop", ("no filter", "x", "y")),
               e("Moondrop Blessing 3", "Moondrop"), e("Truthear Zero", "Truthear", ("Default", "Red")),
               e("Truthear Zero:RED", "Truthear")]
        models = lambda q, **kw: [x["model"] for x in squig.search_index(idx, q, **kw)]
        self.assertEqual(models("aria"), ["Moondrop Aria"])                      # not "(4 v-aria-nts)"
        self.assertEqual(models("blessing 3"), ["Moondrop Blessing 3"])          # not "Blessing 2 (3 variants)"
        self.assertEqual(models("blessing 2")[0], "Moondrop Blessing 2")         # the name without its brand is exact too
        self.assertEqual(models("zero red"), ["Truthear Zero:RED", "Truthear Zero"])  # by variant name, ranked last
        self.assertEqual(models("moondrop animagus"), ["Moondrop Blessing2"])
        self.assertEqual(models(idx[3]["label"]), ["Moondrop Blessing 2"])       # a label pasted from `search`
        self.assertEqual(models("blessing", rig="5128"), [])

    def test_stack_all_finds_every_spelling_once_per_database(self):
        def e(model, base, rig="711"):
            return {"model": model, "rig": rig, "base_url": base, "reviewer": base, "label": model}
        picked = e("Moondrop Blessing 2", "c")
        idx = [e("MOONDROP Blessing2", "a"), e("Moondrop Blessing 2", "b"), picked, e("Moondrop Blessing-2", "c"),
               e("Moondrop Blessing 2", "d", rig="5128"), e("Moondrop Blessing 2 Dusk", "e")]
        idx += [e("Moondrop Blessing 2", f"r{i}") for i in range(20)]
        got = squig.same_model_entries(idx, picked)
        self.assertIs(got[0], picked)
        self.assertEqual([x["base_url"] for x in got], ["c", "a", "b"] + [f"r{i}" for i in range(20)])  # no cap at 12

    def test_search_ranks_exact_model_first(self):
        idx = [{"model": "Moondrop Blessing 2 Dusk", "label": "Moondrop Blessing 2 Dusk — [A | 711]", "rig": "711"},
               {"model": "Moondrop Blessing 2", "label": "Moondrop Blessing 2 — [A | 711]", "rig": "711"}]
        self.assertEqual(squig.search_index(idx, "moondrop blessing 2")[0]["model"], "Moondrop Blessing 2")
        self.assertEqual(len(squig.search_index(idx, "blessing dusk")), 1)


class DownloadTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.patch = mock.patch.object(squig, "MEASUREMENT_CACHE", Path(self.tmp))
        self.patch.start()

    def tearDown(self):
        self.patch.stop()

    def _session(self, status, text=""):
        resp = mock.Mock(status_code=status, text=text)
        resp.raise_for_status = mock.Mock()
        sess = mock.Mock()
        sess.get = mock.Mock(return_value=resp)
        return sess

    def test_forbidden_database_gives_a_clear_error(self):
        with mock.patch.object(squig, "http", return_value=self._session(403)):
            with self.assertRaises(PermissionError):
                squig.cached_get_text("https://example.test/data/x L.txt")

    def test_hits_and_misses_are_cached(self):
        body = "\n".join(f"{f} 90" for f in range(20, 20000, 200))
        sess = self._session(200, body)
        with mock.patch.object(squig, "http", return_value=sess):
            self.assertEqual(squig.cached_get_text("https://example.test/a.txt"), body)
            self.assertEqual(squig.cached_get_text("https://example.test/a.txt"), body)
        self.assertEqual(sess.get.call_count, 1)
        sess404 = self._session(404)
        with mock.patch.object(squig, "http", return_value=sess404):
            self.assertIsNone(squig.cached_get_text("https://example.test/missing.txt"))
            self.assertIsNone(squig.cached_get_text("https://example.test/missing.txt"))
        self.assertEqual(sess404.get.call_count, 1)

    def test_an_error_page_served_as_200_is_not_remembered_as_missing(self):
        body = "\n".join(f"{f} 90" for f in range(20, 20000, 200))
        portal = self._session(200, "<html><body>Please sign in to the hotel Wi-Fi</body></html>" + " " * 100)
        with mock.patch.object(squig, "http", return_value=portal):
            self.assertIsNone(squig.cached_get_text("https://example.test/b.txt"))
        with mock.patch.object(squig, "http", return_value=self._session(200, body)):
            self.assertEqual(squig.cached_get_text("https://example.test/b.txt"), body)  # found as soon as it is served

    def test_measurement_remembers_where_it_came_from(self):
        body = "\n".join(f"{f} 90" for f in range(20, 20000, 150))
        entry = {"model": "Brand X", "brand": "Brand", "short": "X", "reviewer": "R", "rig": "711",
                 "base_url": "https://example.test/data/", "variants": [{"name": "Default", "file": "X"}, {"name": "Foam", "file": "X Foam"}]}
        with mock.patch.object(squig, "cached_get_text", side_effect=lambda url, use_cache=True: body if "Foam%20L" in url else None):
            m = squig.download_measurement(entry, entry["variants"][1])
        self.assertEqual((m.base_url, m.file, m.variant), ("https://example.test/data/", "X Foam", "Foam"))

    def test_multi_seating_files_are_found_and_averaged(self):
        """Headphone graph tools store 'X L1.txt', 'X L2.txt', ... instead of 'X L.txt'."""
        body = {f"X {ch}{i}.txt": "\n".join(f"{f} {90 + i}" for f in range(20, 20000, 150))
                for ch in "LR" for i in (1, 2, 3)}

        def fake_get(url, use_cache=True):
            import urllib.parse
            return body.get(urllib.parse.unquote(url.rsplit("/", 1)[1]))

        entry = {"model": "Brand X", "brand": "Brand", "short": "X", "reviewer": "R", "rig": "hp",
                 "base_url": "https://example.test/headphones/data/", "variants": [{"name": "Default", "file": "X"}]}
        with mock.patch.object(squig, "cached_get_text", side_effect=fake_get):
            m = squig.download_measurement(entry)
        self.assertEqual(m.channels, 6)
        self.assertAlmostEqual(float(m.spl.mean()), 92.0, places=6)  # mean of seatings 91, 92, 93
        self.assertEqual(m.short, "X")
        self.assertEqual(m.channel_names, ["L1", "L2", "L3", "R1", "R2", "R3"])
        self.assertEqual(len(m.channels_db), 6)
        self.assertAlmostEqual(float(m.channels_db[3].mean()), 91.0, places=6)    # R1

    def test_channels_are_kept_but_spl_is_still_the_db_mean(self):
        """Fits depend on `spl` being the plain dB mean of the files; Compare reads the separate channels."""
        def text(db):
            return "\n".join(f"{f} {db}" for f in range(20, 20000, 150))
        files = {"X L.txt": text(80), "X R.txt": text(86)}
        entry = {"model": "Brand X", "brand": "Brand", "short": "X", "reviewer": "R", "rig": "711",
                 "base_url": "https://example.test/data/", "variants": [{"name": "Default", "file": "X"}]}
        import urllib.parse
        with mock.patch.object(squig, "cached_get_text",
                               side_effect=lambda url, use_cache=True: files.get(urllib.parse.unquote(url.rsplit("/", 1)[1]))):
            m = squig.download_measurement(entry)
        np.testing.assert_allclose(m.spl, 83.0, atol=1e-9)             # (80 + 86) / 2 in dB, not 20*log10(mean(amplitude))
        self.assertEqual((m.channel_names, m.channels), (["L", "R"], 2))
        np.testing.assert_allclose(m.channels_db[0], 80.0, atol=1e-9)
        np.testing.assert_allclose(m.channels_db[1], 86.0, atol=1e-9)
        # a single combined file has one unnamed channel; local files have none
        with mock.patch.object(squig, "cached_get_text",
                               side_effect=lambda url, use_cache=True: text(90) if url.endswith("X.txt") else None):
            one = squig.download_measurement(entry)
        self.assertEqual((one.channel_names, len(one.channels_db)), ([""], 1))
        self.assertIsNone(squig.local_measurement_from_text(text(90), "mine").channels_db)


if __name__ == "__main__":
    unittest.main()
