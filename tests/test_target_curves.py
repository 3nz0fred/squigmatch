"""Target curves from squig.link config.js files: parsing, classification, merging, caching, downloads.
No network: every request is mocked."""
import json
import os
import tempfile
import time
import unittest
from unittest import mock

import requests

from squigmatch import dsp, library, squig, target_curves as tc
from tests.util import fr_text, iem_like_curve

# Real shapes seen on squig.link sites (2026-12): hbb, squig.link (Super* Review), timmyv (assets/js), headphones.
HBB_JS = """
const targets = [
    { type:"Δ" , files:["Δ 10dB","IEF Comp"] },
    { type:"Reference Targets" , files:["Bad Guy 2022","Crinacle 2023 Adjusted","Super 2022 Adjusted"] },
    { type:"Reviewer Targets", files:["Bad Guy","MRS","IEF","Timmy", "Antdroid", "RikudouGoku","Diffuse Field","Etymotic","Free Field", "Precog", "Redeyes"]    }
];
// Parse fr text data
function tsvParse(fr) { return fr.split(/[\\r\\n]/); }
"""
SUPER_JS = """
let tiltableTargets = ["Δ JM-1 DF"];
targets = [
    {
        type:"Δ" ,
        files: [
            "∆ 5128DF",
            "∆ JM-1 - 10dB Tilt"
//            "∆ Harman MoA 2025",
//            "IEF Comp"
        ]
    },
//    { type:"Δ" , files:["Δ 10dB","IEF Comp"] },
    { type:"Reference" , files:[
        "Super 22",
//        "Crinacle 2023 Adjusted",
        "Harman IE 2019"] }
//    ,{ type:"Reviewer",   files:["Antdroid","Bad Guy"] }
    /* ,{ type:"Old", files:["Super 21"] } */
];
const watermark_text = "https://squig.link // not a comment";
"""
HP_JS = """
targets = [
    {
        type: "Reference",
        files: [
            "KEMAR DF (KB006x) 10dB Tilt",
            'Harman 2015',
            "Sennheiser HD 600",
        ],
    },
    {
        type: "Compensations",
        files: ["43AG Comp", "AutoEQ Comp"]
    },
    { "type": "Legacy", "files": ["711 to 5128", "KEMAR DF (KB006x) 10dB Tilt V1"] },
];
"""


def db(name, base, rig="711", kind=squig.KIND_IEM):
    return squig.DBTarget(name, rig, base, kind)


HBB = db("HBB", "https://hbb.squig.link/data/")
SUPER = db("Super* Review", "https://squig.link/data/")
PRECOG = db("Precogvision", "https://precog.squig.link/data/")
TIMMY = db("Timmy (Gizaudio)", "https://timmyv.squig.link/data/")


class Resp:
    def __init__(self, status=200, text=""):
        self.status_code, self.text = status, text

    def raise_for_status(self):
        if self.status_code >= 400:
            raise requests.HTTPError(str(self.status_code))


class FakeHTTP:
    """squig.http() stand-in: url -> Resp (or an exception to raise); everything else is a 404."""

    def __init__(self, pages):
        self.pages, self.calls = pages, []

    def _answer(self, url, **_kw):
        self.calls.append(url)
        got = self.pages.get(url, Resp(404))
        if isinstance(got, Exception):
            raise got
        return got

    get = head = _answer


class ParserTests(unittest.TestCase):
    def test_hbb_groups_and_delta_skipping(self):
        groups = tc.parse_config_targets(HBB_JS)
        self.assertEqual([g for g, _ in groups], ["Δ", "Reference Targets", "Reviewer Targets"])
        self.assertEqual(groups[2][1][:4], ["Bad Guy", "MRS", "IEF", "Timmy"])
        names = [n for _g, n in tc.usable_targets(groups)]
        self.assertNotIn("Δ 10dB", names)
        self.assertNotIn("IEF Comp", names)
        self.assertEqual(names[:3], ["Bad Guy 2022", "Crinacle 2023 Adjusted", "Super 2022 Adjusted"])
        self.assertEqual(len(names), 14)

    def test_comments_commented_entries_and_other_arrays(self):
        groups = tc.parse_config_targets(SUPER_JS)
        self.assertEqual(groups, [("Δ", ["∆ 5128DF", "∆ JM-1 - 10dB Tilt"]), ("Reference", ["Super 22", "Harman IE 2019"])])
        self.assertEqual(tc.usable_targets(groups), [("Reference", "Super 22"), ("Reference", "Harman IE 2019")])

    def test_trailing_commas_quotes_compensations_and_rig_conversions(self):
        names = [n for _g, n in tc.usable_targets(tc.parse_config_targets(HP_JS))]
        self.assertEqual(names, ["KEMAR DF (KB006x) 10dB Tilt", "Harman 2015", "Sennheiser HD 600",
                                 "KEMAR DF (KB006x) 10dB Tilt V1"])

    def test_no_targets_or_garbage(self):
        for js in ("", "var x = 1;", "targets = [ { type:'A', files:['B'", None, "<html>404</html>"):
            got = tc.parse_config_targets(js)
            self.assertIsInstance(got, list)
        self.assertEqual(tc.parse_config_targets("targets = [ { type:'A', files:['B'"), [("A", ["B"])])

    def test_comment_stripper_keeps_strings(self):
        self.assertEqual(tc.strip_js_comments('a = "x // y"; // gone\nb = 1 /* gone */;'), 'a = "x // y"; \nb = 1 ;')


class UrlAndClassTests(unittest.TestCase):
    def test_url_building_and_quoting(self):
        self.assertEqual(tc.curve_url("https://hbb.squig.link/data/", "Bad Guy"),
                         "https://hbb.squig.link/data/Bad%20Guy%20Target.txt")
        self.assertEqual(tc.curve_url("https://squig.link/data/", "Super 22"),
                         "https://squig.link/data/Super%2022%20Target.txt")
        self.assertEqual(tc.curve_url("https://a.squig.link/data/", "KEMAR DF (KB006x)"),
                         "https://a.squig.link/data/KEMAR%20DF%20%28KB006x%29%20Target.txt")
        self.assertEqual(tc.site_url("https://squig.link/headphones/data/"), "https://squig.link/headphones/")

    def test_classification(self):
        standard = ["Harman IE 2019", "Harman 2019v2", "Harman OE 2018", "Diffuse Field", "Free Field", "Etymotic",
                    "IEF Neutral 2023", "KEMAR DF (KB006x) 10dB Tilt", "5128 DF", "ISO 11904-2 DF", "Sennheiser HD 600",
                    "Generic JM-1 10dB"]
        reviewer = ["Super 22", "Bad Guy", "Timmy", "Precog", "Antdroid", "IEF 2023", "Crinacle 2023 Adjusted",
                    "RikudouGoku", "HBB"]
        for n in standard:
            self.assertEqual(tc.classify(n), tc.STANDARD, n)
        for n in reviewer:
            self.assertEqual(tc.classify(n), tc.REVIEWER, n)


class MergeTests(unittest.TestCase):
    def test_same_curve_merges_owner_first_rigs_apart(self):
        curves = (tc.db_curves(HBB, 'targets=[{type:"R",files:["Precog","Harman IE 2019","Super 22"]}]')
                  + tc.db_curves(PRECOG, 'targets=[{type:"P",files:["Precog","harman ie  2019"]}]')
                  + tc.db_curves(SUPER, 'targets=[{type:"R",files:["Super 22","Harman IE 2019"]}]')
                  + tc.db_curves(db("X 5128", "https://x.squig.link/5128/data/", "5128"),
                                 'targets=[{type:"R",files:["Harman IE 2019"]}]'))
        merged = tc.merge_curves(curves)
        by = {(c["name"].lower().replace("  ", " "), c["rig"]): c for c in merged}
        self.assertEqual(len(merged), 4)
        self.assertEqual(by[("precog", "711")]["reviewer"], "Precogvision")       # its author's own site
        self.assertEqual(by[("super 22", "711")]["reviewer"], "Super* Review")
        h = by[("harman ie 2019", "711")]
        self.assertEqual(h["reviewer"], "Super* Review")                          # standard: a well-known site
        self.assertEqual([s["reviewer"] for s in h["sources"]], ["Super* Review", "HBB", "Precogvision"])
        self.assertEqual(by[("harman ie 2019", "5128")]["reviewer"], "X 5128")    # a 5128 version stays its own
        lone = tc.merge_curves(tc.db_curves(db("A", "https://a.squig.link/data/"), 'targets=[{type:"R",files:["Harman"]}]')
                               + tc.db_curves(db("B", "https://b.squig.link/data/"), 'targets=[{type:"R",files:["Harman"]}]'))
        self.assertEqual(lone[0]["reviewer"], "A")                                # otherwise the first site
        self.assertEqual([c["category"] for c in merged], ["standard", "standard", "reviewer", "reviewer"])
        self.assertIn("+2", h["label"])

    def test_bad_guy_belongs_to_hbb(self):
        curves = (tc.db_curves(PRECOG, 'targets=[{type:"P",files:["Bad Guy"]}]')
                  + tc.db_curves(HBB, 'targets=[{type:"R",files:["Bad Guy"]}]'))
        self.assertEqual(tc.merge_curves(curves)[0]["reviewer"], "HBB")


class NetworkTests(unittest.TestCase):
    def setUp(self):
        self.home = tempfile.mkdtemp(prefix="sm-tc-")
        p1 = mock.patch.object(squig, "CONFIG_DIR", squig.Path(self.home))
        p2 = mock.patch.object(squig, "MEASUREMENT_CACHE", squig.Path(self.home) / "measurements")
        p1.start()
        p2.start()
        self.addCleanup(p1.stop)
        self.addCleanup(p2.stop)
        self.curve_text = fr_text(dsp.FREQ_GRID, iem_like_curve(2))

    def fake(self, pages):
        f = FakeHTTP(pages)
        p = mock.patch.object(squig, "http", lambda: f)
        p.start()
        self.addCleanup(p.stop)
        return f

    def test_both_config_locations_and_never_raises(self):
        f = self.fake({"https://hbb.squig.link/config.js": Resp(200, HBB_JS),
                       "https://timmyv.squig.link/config.js": Resp(404),
                       "https://timmyv.squig.link/assets/js/config.js": Resp(200, SUPER_JS),
                       "https://precog.squig.link/config.js": requests.ConnectionError("offline"),
                       "https://precog.squig.link/assets/js/config.js": Resp(200, "<html>sign in</html> targets = []")})
        self.assertEqual(len(tc.fetch_db_curves(HBB)), 14)
        got = tc.fetch_db_curves(TIMMY)
        self.assertEqual([c["name"] for c in got], ["Super 22", "Harman IE 2019"])
        self.assertEqual(got[0]["url"], "https://timmyv.squig.link/data/Super%2022%20Target.txt")
        self.assertEqual(tc.fetch_db_curves(PRECOG), [])
        self.assertIn("https://precog.squig.link/assets/js/config.js", f.calls)

    def test_build_index_caches_verifies_and_survives_offline(self):
        pages = {"https://hbb.squig.link/config.js": Resp(200, 'targets=[{type:"R",files:["Bad Guy","Coming Soon","Harman IE 2019"]}]'),
                 "https://squig.link/config.js": Resp(200, SUPER_JS),
                 "https://hbb.squig.link/data/Bad%20Guy%20Target.txt": Resp(200),
                 "https://squig.link/data/Super%2022%20Target.txt": Resp(200),
                 "https://squig.link/data/Harman%20IE%202019%20Target.txt": Resp(200)}  # hbb's Harman is missing
        self.fake(pages)
        curves = tc.build_index(squig.KIND_IEM, force_refresh=True, dbs=[HBB, SUPER])
        self.assertEqual(sorted(c["name"] for c in curves), ["Bad Guy", "Harman IE 2019", "Super 22"])
        harman = next(c for c in curves if c["name"] == "Harman IE 2019")
        self.assertEqual(harman["reviewer"], "Super* Review")         # moved to the site that really has it
        self.assertEqual(harman["sources"][-1]["reviewer"], "HBB")
        self.assertTrue(tc.cache_path().exists())
        self.assertEqual(tc.load_cached(), json.loads(json.dumps(curves)))
        self.assertEqual(tc.build_index(squig.KIND_IEM, dbs=[]), tc.load_cached())  # served from the cache

        self.fake({k: requests.ConnectionError("offline") for k in pages})
        self.assertEqual(len(tc.build_index(squig.KIND_IEM, force_refresh=True, dbs=[HBB, SUPER])), 3)  # stale kept
        os.remove(tc.cache_path())
        self.assertEqual(tc.build_index(squig.KIND_IEM, force_refresh=True, dbs=[HBB, SUPER]), [])
        with mock.patch.object(squig, "fetch_directory", side_effect=RuntimeError("boom")):
            self.assertEqual(tc.build_index(squig.KIND_HEADPHONE, force_refresh=True), [])

    def test_old_cache_expires(self):
        tc.cache_path().parent.mkdir(parents=True, exist_ok=True)
        tc.cache_path().write_text(json.dumps([{"name": "A", "url": "u"}]), encoding="utf-8")
        self.assertIsNotNone(tc.load_cached())
        old = time.time() - squig.INDEX_TTL_S - 10
        os.utime(tc.cache_path(), (old, old))
        self.assertIsNone(tc.load_cached())
        self.assertIsNotNone(tc.load_cached(max_age_s=float("inf")))

    def test_download_falls_back_to_other_sites(self):
        self.fake({"https://squig.link/data/Harman%20IE%202019%20Target.txt": Resp(200, self.curve_text)})
        curve = tc.merge_curves(tc.db_curves(HBB, 'targets=[{type:"R",files:["Harman IE 2019"]}]')
                                + tc.db_curves(SUPER, 'targets=[{type:"R",files:["Harman IE 2019"]}]'))[0]
        m = tc.download_curve(curve)
        self.assertEqual((m.model, m.reviewer, m.rig, m.file), ("Harman IE 2019", "Super* Review", "711",
                                                               "Harman IE 2019 Target.txt"))
        self.assertTrue(m.valid.any())
        self.fake({})
        bad = dict(curve, name="Nope", sources=curve["sources"][:1])
        with self.assertRaises(FileNotFoundError):
            tc.download_curve(bad, use_cache=False)

    def test_saved_curve_round_trip(self):
        saved = tc.curve_from_saved("Super 22", "Super* Review", "711", "https://squig.link/data/", "iem")
        self.assertEqual(saved["url"], "https://squig.link/data/Super%2022%20Target.txt")
        index = tc.merge_curves(tc.db_curves(SUPER, SUPER_JS))
        self.assertIs(tc.find_curve(index, "super 22", "711", "https://squig.link/data/"), index[1])
        self.assertIsNone(tc.find_curve(index, "Super 22", "5128"))


class LibraryTests(unittest.TestCase):
    def test_curve_items_star_and_old_files_still_load(self):
        path = os.path.join(tempfile.mkdtemp(prefix="sm-lib-"), "library.json")
        with open(path, "w", encoding="utf-8") as f:  # a library.json from before target curves
            json.dump({"version": 1, "items": {"iem": {"favourites": [
                {"kind": "iem", "model": "Moondrop Blessing 2", "reviewer": "R", "rig": "711",
                 "base_url": "https://r/data/", "variant": "Default", "file": "Blessing 2", "variants": []}]}}}, f)
        lib = library.Library(path)
        self.assertFalse(lib.get("iem", library.FAVOURITES)[0].is_curve)
        item = library.LibraryItem(kind="iem", model="Super 22", reviewer="Super* Review", rig="711",
                                   base_url="https://squig.link/data/", file="Super 22 Target.txt", curve="reviewer")
        self.assertTrue(lib.toggle("iem", library.FAVOURITES, item))
        again = library.Library(path).get("iem", library.FAVOURITES)
        self.assertEqual([i.is_curve for i in again], [False, True])
        self.assertIn("◎ Super 22", again[1].display())
        self.assertTrue(library.Library(path).contains("iem", library.FAVOURITES, item))


if __name__ == "__main__":
    unittest.main()
