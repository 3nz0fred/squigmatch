import tempfile
import unittest
from pathlib import Path
from unittest import mock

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


if __name__ == "__main__":
    unittest.main()
