"""Online presets (squigmatch/online_presets.py): parsing of inline OPRA / AutoEq samples, URLs, cache, search, fetch.

No network: requests is mocked, and the cache lives in a temporary CONFIG_DIR."""
import json
import shutil
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

import requests

from squigmatch import online_presets as op
from squigmatch import squig

def _rec(kind, rid, data):
    return json.dumps({"type": kind, "id": rid, "data": data})


# The real database_v1.jsonl shape: vendor / product / eq records linked by ids, in any order.
OPRA_LINES = [
    _rec("eq", "sennheiser:hd650::oratory1990", {
        "author": "oratory1990", "details": "Harman Target", "type": "parametric_eq", "product_id": "sennheiser::hd650",
        "parameters": {"gain_db": -6.0, "bands": [
            {"type": "low_shelf", "frequency": 105, "gain_db": 4.1, "q": 0.7},
            {"type": "peak_dip", "frequency": 2795, "gain_db": -2.3, "q": 1.4},
            {"type": "high_shelf", "frequency": 8000, "gain_db": -1.5, "q": 0.7}]}}),
    _rec("vendor", "sennheiser", {"name": "Sennheiser"}),
    _rec("product", "sennheiser::hd650", {"name": "HD 650", "type": "headphones", "subtype": "over_the_ear",
                                          "vendor_id": "sennheiser"}),
    _rec("vendor", "truthear", {"name": "Truthear"}),
    _rec("product", "truthear::hexa", {"name": "Hexa", "type": "headphones", "subtype": "in_ear",
                                       "vendor_id": "truthear"}),
    _rec("eq", "truthear:hexa::autoeq", {
        "author": "AutoEQ", "details": "Measured by crinacle", "type": "parametric_eq", "product_id": "truthear::hexa",
        "parameters": {"gain_db": -3.0, "bands": [
            {"type": "peak_dip", "frequency": 1000, "gain_db": 2.0, "q": 1.0},
            {"type": "low_pass", "frequency": 9000, "gain_db": 0, "q": 0.7}]}}),
    "this line is not json",
    _rec("eq", "orphan::eq", {"author": "x", "type": "parametric_eq", "product_id": "missing::product",
                              "parameters": {"gain_db": 0, "bands": [{"type": "peak_dip", "frequency": 100,
                                                                      "gain_db": 1, "q": 1}]}}),
]

# The real INDEX.md shape: URL-encoded links, "on <rig>" only when a source has several rigs.
AUTOEQ_MD = """# AutoEq results
- [Sennheiser HD 650](./oratory1990/over-ear/Sennheiser%20HD%20650) by oratory1990
- [HIFIMAN Sundara [Crinacle]](./crinacle/GRAS%2043AG-7%20over-ear/HIFIMAN%20Sundara%20[Crinacle]) by crinacle on GRAS 43AG-7
- [Truthear Hexa](./Super%20Review/711%20in-ear/Truthear%20Hexa) by Super Review on 711
- [1MORE Aero (ANC Off)](./HypetheSonics/GRAS%20RA0045%20in-ear/1MORE%20Aero%20(ANC%20Off)) by HypetheSonics on GRAS RA0045
Some text that is not an entry.
"""

EQ_FILE = "Preamp: -3.2 dB\nFilter 1: ON PK Fc 500 Hz Gain -1.5 dB Q 2.00\n"


class FakeResponse:
    def __init__(self, body):
        self.content = body.encode("utf-8") if isinstance(body, str) else body

    def raise_for_status(self):
        return None


class ParseTests(unittest.TestCase):
    def test_parse_opra_lines(self):
        entries = op.parse_opra_lines(OPRA_LINES)
        self.assertEqual([e["label"] for e in entries], ["Sennheiser HD 650", "Truthear Hexa"])  # orphan left out
        hd = entries[0]
        self.assertEqual((hd["source"], hd["kind"], hd["author"], hd["details"]),
                         ("opra", "headphone", "oratory1990", "Harman Target"))
        self.assertEqual(hd["eq"]["preamp"], -6.0)
        self.assertEqual([b["type"] for b in hd["eq"]["bands"]], ["LSC", "PK", "HSC"])
        self.assertEqual(hd["notes"], "")
        hexa = entries[1]
        self.assertEqual(hexa["kind"], "iem")
        self.assertEqual(len(hexa["eq"]["bands"]), 1)
        self.assertIn("low_pass", hexa["notes"])
        self.assertEqual([e["id"] for e in entries], ["0", "1"])

    def test_low_pass_band_gives_a_warning(self):
        eq, warnings = op.opra_eq_to_manual({"parameters": {"gain_db": -1}, "bands": [
            {"type": "low_pass", "frequency": 9000, "gain_db": 0, "q": 0.7}]})
        self.assertEqual(eq.bands, [])
        self.assertEqual(len(warnings), 1)
        self.assertIn("low_pass", warnings[0])
        eq2, warnings2 = op.opra_eq_to_manual(json.dumps({"parameters": {"gain_db": -2.5}, "bands": []}))
        self.assertEqual((eq2.preamp, warnings2), (-2.5, []))

    def test_opra_subtypes(self):
        for subtype, kind in (("in_ear", "iem"), ("earbuds", "iem"), ("on_ear", "headphone"), ("x", "")):
            lines = [_rec("vendor", "v", {"name": "V"}),
                     _rec("product", "v::p", {"name": "P", "subtype": subtype, "vendor_id": "v"}),
                     _rec("eq", "v:p::e", {"product_id": "v::p", "type": "parametric_eq", "parameters": {
                         "gain_db": 0, "bands": [{"type": "peak_dip", "frequency": 100, "gain_db": 1, "q": 1}]}})]
            self.assertEqual(op.parse_opra_lines(lines)[0]["kind"], kind, subtype)

    def test_parse_autoeq_index_with_brackets_and_parentheses(self):
        entries = op.parse_autoeq_index(AUTOEQ_MD)
        self.assertEqual([e["label"] for e in entries], [
            "Sennheiser HD 650", "HIFIMAN Sundara [Crinacle]", "Truthear Hexa", "1MORE Aero (ANC Off)"])
        hd = entries[0]   # no "on <rig>"
        self.assertEqual((hd["path"], hd["details"], hd["kind"]),
                         ("oratory1990/over-ear/Sennheiser HD 650", "Measured by oratory1990", "headphone"))
        sundara = entries[1]
        self.assertEqual(sundara["path"], "crinacle/GRAS 43AG-7 over-ear/HIFIMAN Sundara [Crinacle]")   # decoded
        self.assertEqual((sundara["author"], sundara["details"], sundara["kind"]),
                         ("crinacle", "Measured by crinacle on GRAS 43AG-7", "headphone"))
        self.assertEqual((entries[2]["author"], entries[2]["kind"]), ("Super Review", "iem"))
        self.assertEqual(entries[3]["path"], "HypetheSonics/GRAS RA0045 in-ear/1MORE Aero (ANC Off)")
        self.assertEqual(entries[3]["kind"], "iem")

    def test_autoeq_url_encodes_each_part(self):
        entry = {"path": "oratory1990/over-ear/Sennheiser HD 650 (edition)"}
        self.assertEqual(
            op.autoeq_url(entry),
            "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/oratory1990/over-ear/"
            "Sennheiser%20HD%20650%20%28edition%29/Sennheiser%20HD%20650%20%28edition%29%20ParametricEQ.txt")


class CacheTestBase(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp(prefix="sm-online-"))
        self.cfg = mock.patch.object(squig, "CONFIG_DIR", self.dir)
        self.cfg.start()

    def tearDown(self):
        self.cfg.stop()
        shutil.rmtree(self.dir, ignore_errors=True)

    def put_cache(self, source, entries, age_s=0.0):
        path = self.dir / "cache" / f"{source}_index.json"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps({"fetched": time.time() - age_s, "source": source, "entries": entries}),
                        encoding="utf-8")

    def synthetic(self):
        return [
            {"source": "autoeq", "id": "0", "label": "Edition HD 650", "author": "x", "details": "",
             "kind": "headphone", "path": "x/over-ear/Edition HD 650", "name": "Edition HD 650", "eq": {}},
            {"source": "autoeq", "id": "1", "label": "HD 650 Special", "author": "y", "details": "",
             "kind": "headphone", "path": "y/over-ear/HD 650 Special", "name": "HD 650 Special", "eq": {}},
            {"source": "autoeq", "id": "2", "label": "Truthear Hexa", "author": "z", "details": "",
             "kind": "iem", "path": "z/in-ear/Truthear Hexa", "name": "Truthear Hexa", "eq": {}},
        ]


class SearchTests(CacheTestBase):
    def setUp(self):
        super().setUp()
        self.put_cache("autoeq", self.synthetic())
        self.put_cache("opra", [{"source": "opra", "id": "0", "label": "Sennheiser HD 650", "vendor": "Sennheiser",
                                 "name": "HD 650", "author": "oratory1990", "details": "GRAS", "kind": "headphone",
                                 "notes": "", "eq": {"preamp": 0, "bands": []}}])

    def test_ranking_puts_names_that_start_with_the_query_first(self):
        hits = op.search("hd 650", source="autoeq")
        self.assertEqual([h["label"] for h in hits], ["HD 650 Special", "Edition HD 650"])

    def test_every_word_must_match_order_does_not_matter(self):
        # neither label starts with "650 hd": equal rank, so shorter first, then alphabetical
        self.assertEqual([h["label"] for h in op.search("650 hd", source="autoeq")],
                         ["Edition HD 650", "HD 650 Special"])
        self.assertEqual(op.search("hd 600", source="autoeq"), [])
        self.assertEqual([h["label"] for h in op.search("oratory1990 sennheiser", source="opra")],
                         ["Sennheiser HD 650"])

    def test_source_all_merges_both_and_kind_narrows(self):
        both = op.search("hd 650", source="all")
        self.assertEqual({h["source"] for h in both}, {"autoeq", "opra"})
        self.assertEqual(len(both), 3)
        iem = op.search("", source="all", kind="iem")
        self.assertEqual([h["label"] for h in iem], ["Truthear Hexa"])
        self.assertEqual(len(op.search("", source="autoeq", kind="headphone", limit=1)), 1)

    def test_results_carry_no_eq_and_bad_arguments_raise(self):
        for h in op.search("hd", source="all"):
            self.assertNotIn("eq", h)
        with self.assertRaises(ValueError):
            op.search("hd", source="spotify")
        with self.assertRaises(ValueError):
            op.search("hd", kind="speaker")


class FetchTests(CacheTestBase):
    def setUp(self):
        super().setUp()
        self.opra_entries = op.parse_opra_lines(OPRA_LINES)
        self.put_cache("opra", self.opra_entries)
        self.put_cache("autoeq", op.parse_autoeq_index(AUTOEQ_MD))

    def test_fetch_opra_from_the_cached_index_without_network(self):
        with mock.patch("requests.Session.get", side_effect=AssertionError("no network")):
            hit = op.search("hd 650", source="opra")[0]
            preset = op.fetch(hit)
        self.assertEqual((preset.source, preset.name, preset.author, preset.kind), (
            "opra", "Sennheiser HD 650", "oratory1990", "headphone"))
        self.assertEqual(len(preset.eq["bands"]), 3)
        self.assertEqual(preset.eq["preamp"], -6.0)
        self.assertRegex(preset.id, r"^[0-9a-f]{12}$")

    def test_fetch_opra_with_the_bands_sent_back_as_json(self):
        hexa = [h for h in op.search("hexa", source="opra")][0]
        preset = op.fetch(json.dumps(hexa))
        self.assertEqual(len(preset.eq["bands"]), 1)
        self.assertIn("low_pass", preset.notes)

    def test_fetch_opra_detects_a_changed_index(self):
        hit = op.search("hd 650", source="opra")[0]
        hit["label"] = "Something else"
        with self.assertRaisesRegex(op.OnlineError, "Search again"):
            op.fetch(hit)

    def test_fetch_autoeq_downloads_the_parametric_eq_file(self):
        hit = op.search("sundara", source="autoeq")[0]
        with mock.patch("requests.Session.get", return_value=FakeResponse(EQ_FILE)) as get:
            preset = op.fetch(hit)
        self.assertEqual(get.call_args[0][0], op.autoeq_url(hit))
        self.assertIn("%5B", get.call_args[0][0])  # the brackets in the name are encoded
        self.assertEqual((preset.source, preset.name, preset.author, preset.details, preset.kind),
                         ("autoeq", "HIFIMAN Sundara [Crinacle]", "crinacle", "Measured by crinacle on GRAS 43AG-7",
                          "headphone"))
        self.assertEqual(preset.eq["preamp"], -3.2)
        self.assertEqual(len(preset.eq["bands"]), 1)

    def test_fetch_autoeq_network_error_and_empty_file(self):
        hit = op.search("hexa", source="autoeq")[0]
        with mock.patch("requests.Session.get", side_effect=requests.ConnectionError("offline")):
            with self.assertRaisesRegex(op.OnlineError, "Could not download this preset"):
                op.fetch(hit)
        with mock.patch("requests.Session.get", return_value=FakeResponse("<html>nothing</html>")):
            with self.assertRaisesRegex(op.OnlineError, "no EQ"):
                op.fetch(hit)

    def test_fetch_rejects_unknown_sources(self):
        with self.assertRaises(ValueError):
            op.fetch({"source": "spotify", "label": "x"})


class IndexCacheTests(CacheTestBase):
    def test_fresh_cache_is_used_without_download(self):
        self.put_cache("autoeq", op.parse_autoeq_index(AUTOEQ_MD), age_s=3600)
        with mock.patch.object(op, "download_autoeq_index_text", side_effect=AssertionError("no")):
            self.assertEqual(len(op.load_index("autoeq")), 4)

    def test_stale_cache_is_refreshed(self):
        self.put_cache("autoeq", op.parse_autoeq_index(AUTOEQ_MD)[:1], age_s=8 * 86400)
        with mock.patch.object(op, "download_autoeq_index_text", return_value=AUTOEQ_MD) as dl:
            self.assertEqual(len(op.load_index("autoeq")), 4)
        dl.assert_called_once()
        saved = json.loads((self.dir / "cache" / "autoeq_index.json").read_text(encoding="utf-8"))
        self.assertLess(time.time() - saved["fetched"], 60)
        self.assertEqual(len(saved["entries"]), 4)

    def test_failed_download_falls_back_to_a_stale_cache(self):
        self.put_cache("opra", op.parse_opra_lines(OPRA_LINES), age_s=30 * 86400)
        with mock.patch.object(op, "download_opra_lines", side_effect=requests.ConnectionError("offline")):
            entries = op.load_index("opra")
        self.assertEqual(len(entries), 2)
        self.assertIn("saved copy", op.progress())

    def test_failed_download_without_any_cache_raises_a_plain_message(self):
        with mock.patch.object(op, "download_autoeq_index_text", side_effect=requests.Timeout("slow")):
            with self.assertRaises(op.OnlineError) as cm:
                op.load_index("autoeq")
        self.assertIn("Could not download the AutoEQ index", str(cm.exception))
        self.assertIn("Check the internet connection", str(cm.exception))

    def test_empty_download_counts_as_failure(self):
        with mock.patch.object(op, "download_autoeq_index_text", return_value="# nothing here"):
            with self.assertRaises(op.OnlineError):
                op.load_index("autoeq")

    def test_download_functions_use_requests_with_the_user_agent(self):
        with mock.patch("requests.Session.get", return_value=FakeResponse(AUTOEQ_MD)) as get:
            text = op.download_autoeq_index_text()
        self.assertEqual(get.call_args[0][0], op.AUTOEQ_INDEX_URL)
        self.assertEqual(get.call_args[1]["timeout"], 30)
        self.assertIn("Sennheiser HD 650", text)
        self.assertEqual(op._session().headers["User-Agent"], squig.USER_AGENT)


if __name__ == "__main__":
    unittest.main()
