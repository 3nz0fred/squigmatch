"""The preset and EQ export calls the Android app's editor and preset library use (squigmatch_mobile/bridge.py).

Like tests/test_bridge.py: bridge.start() must run in a fresh interpreter, so the real tests (PresetBridgeTests) run
in a child process started by PresetBridgeInSubprocess."""
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CHILD = "SQUIGMATCH_BRIDGE_PRESETS_TEST_CHILD"

EQ = {"preamp": -3.0, "bands": [{"type": "PK", "fc": 1000, "gain": 3.0, "q": 1.0, "enabled": True},
                                {"type": "LSC", "fc": 105, "gain": 4.0, "q": 0.7, "enabled": True}]}


class PresetBridgeInSubprocess(unittest.TestCase):
    def test_in_a_fresh_interpreter(self):
        env = {**os.environ, CHILD: "1", "PYTHONIOENCODING": "utf-8"}
        r = subprocess.run([sys.executable, "-m", "unittest", "-v", "tests.test_bridge_presets.PresetBridgeTests"],
                           cwd=ROOT, capture_output=True, text=True, timeout=600, env=env, encoding="utf-8",
                           errors="replace")
        self.assertEqual(r.returncode, 0, r.stdout[-3000:] + r.stderr[-4000:])


@unittest.skipUnless(os.environ.get(CHILD), "runs in a subprocess (see PresetBridgeInSubprocess)")
class PresetBridgeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        from squigmatch_mobile import bridge
        cls.bridge = bridge
        bridge.start(tempfile.mkdtemp(prefix="sm-bridge-presets-"))

    def test_named_export_uses_the_pc_file_names(self):
        for fmt, name in (("apo", "HD 650.txt"), ("autoeq", "HD 650.txt"), ("wavelet", "HD 650 (Wavelet).txt")):
            out = json.loads(self.bridge.eq_export_named(json.dumps(EQ), "HD 650", fmt))
            self.assertEqual(out["name"], name)
            self.assertTrue(out["text"].strip())

    def test_named_export_text_is_the_plain_export(self):
        for fmt in ("apo", "autoeq", "wavelet"):
            plain = json.loads(self.bridge.eq_export(json.dumps(EQ), fmt))["text"]
            named = json.loads(self.bridge.eq_export_named(json.dumps(EQ), "x", fmt))["text"]
            self.assertEqual(plain, named)

    def test_named_export_cleans_the_name(self):
        out = json.loads(self.bridge.eq_export_named(json.dumps(EQ), 'A/B: "C"?', "apo"))
        self.assertEqual(out["name"], "AB C.txt")
        blank = json.loads(self.bridge.eq_export_named(json.dumps(EQ), "  ", "apo"))
        self.assertEqual(blank["name"], "SquigMatch profile.txt")

    def test_a_preset_with_more_than_12_bands_exports_in_each_format(self):
        band = {"type": "PK", "fc": 1000, "gain": 1.0, "q": 1.0, "enabled": True}
        eq = json.dumps({"preamp": -3.0, "bands": [{**band, "fc": 100 * (i + 1)} for i in range(15)]})
        for fmt in ("apo", "autoeq", "wavelet"):
            self.assertTrue(json.loads(self.bridge.eq_export_named(eq, "big", fmt))["text"].strip())
        self.assertEqual(json.loads(self.bridge.eq_export_named(eq, "big", "apo"))["text"].count("Filter "), 15)

    def test_named_export_rejects_an_unknown_format(self):
        with self.assertRaises(ValueError):
            self.bridge.eq_export_named(json.dumps(EQ), "x", "csv")

    def test_favourites_export_only_has_the_starred_presets(self):
        lib = self.bridge
        a = json.loads(lib.presets_save("Starred", json.dumps(EQ), "iem"))
        b = json.loads(lib.presets_save("Plain", json.dumps(EQ), "headphone"))
        lib.presets_favourite(a["id"], True)
        names = [p["name"] for p in json.loads(json.loads(lib.presets_export_all("favourites"))["text"])["presets"]]
        self.assertEqual(names, ["Starred"])
        everything = [p["name"] for p in json.loads(json.loads(lib.presets_export_all("all"))["text"])["presets"]]
        self.assertIn("Plain", everything)
        self.assertEqual({p["kind"] for p in json.loads(lib.presets_list("all", "")) if p["id"] in (a["id"], b["id"])},
                         {"iem", "headphone"})

    def test_a_library_file_brings_the_same_presets_back_and_never_takes_any_away(self):
        lib = self.bridge
        lib.presets_save("Round trip", json.dumps(EQ), "iem")
        keys = ("name", "eq", "kind", "author", "source", "favourite")
        def mine():
            return sorted(json.dumps({k: p[k] for k in keys}, sort_keys=True) for p in json.loads(lib.presets_list("all", "")))
        before = mine()
        text = json.loads(lib.presets_export_all("all"))["text"]
        for p in json.loads(lib.presets_list("all", "")):
            lib.presets_delete(p["id"])
        lib.presets_save("Added later", json.dumps(EQ), "")
        done = json.loads(lib.presets_import_all(text))
        self.assertEqual((done["added"], done["skipped"]), (len(before), 0))
        after = mine()
        self.assertEqual([p for p in after if '"Added later"' not in p], before)
        self.assertEqual(len(after), len(before) + 1)

    def test_a_bad_library_file_changes_nothing(self):
        lib = self.bridge
        lib.presets_save("Kept", json.dumps(EQ), "iem")
        before = lib.presets_list("all", "")
        for bad in ("", "not json", "{}", '{"presets": 3}', "\x00\x01"):
            with self.assertRaises(ValueError):
                lib.presets_import_all(bad)
        self.assertEqual(lib.presets_list("all", ""), before)

    def test_import_reports_added_skipped_and_warnings(self):
        lib = self.bridge
        text = json.loads(lib.presets_export_all("all"))["text"]
        again = json.loads(lib.presets_import_all(text))
        self.assertEqual(set(again), {"added", "skipped", "warnings"})
        self.assertEqual(again["added"], 0)
        self.assertGreater(again["skipped"], 0)
        done = json.loads(lib.presets_import_text("Noisy", "Preamp: -2 dB\nFilter 1: ON PK Fc 100 Hz Gain 2 dB Q 1\n"
                                                           "Filter 2: ON ZZ Fc 200 Hz Gain 1 dB Q 1\n"))
        self.assertEqual(done["preset"]["name"], "Noisy")
        self.assertTrue(done["warnings"])


if __name__ == "__main__":
    unittest.main()
