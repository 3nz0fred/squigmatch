"""The desktop worker process (squigmatch_mobile/sidecar.py): run for real as a subprocess with a temp home."""
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class SidecarTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.home = tempfile.mkdtemp(prefix="squigmatch-sidecar-")
        env = {**os.environ, "PYTHONIOENCODING": "utf-8"}
        env.pop("SQUIGMATCH_HOME", None)
        cls.proc = subprocess.Popen([sys.executable, "-m", "squigmatch_mobile.sidecar", "--home", cls.home], cwd=ROOT, env=env,
                                    stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        cls._n = 0

    @classmethod
    def tearDownClass(cls):
        cls.proc.stdin.close()
        try:
            cls.proc.wait(timeout=20)
        except subprocess.TimeoutExpired:
            cls.proc.kill()
        cls.proc.stdout.close()
        shutil.rmtree(cls.home, ignore_errors=True)

    def ask(self, fn, *args, raw=None):
        type(self)._n += 1
        line = raw if raw is not None else json.dumps({"id": self._n, "fn": fn, "args": list(args)}, ensure_ascii=False)
        self.proc.stdin.write(line.encode("utf-8") + b"\n")
        self.proc.stdin.flush()
        reply = json.loads(self.proc.stdout.readline().decode("utf-8"))
        if raw is None:
            self.assertEqual(reply["id"], self._n)
        return reply

    def test_start_is_safe_to_repeat_and_search_answers(self):
        r = self.ask("start", self.home)
        self.assertTrue(r["ok"], r)
        r = self.ask("search", "iem", "Blessing 2")
        self.assertTrue(r["ok"], r)
        self.assertIsInstance(json.loads(r["result"]), list)   # no index loaded in a temp home: an empty list, not an error

    def test_non_ascii_round_trips(self):
        name = "Thieaudio Monarch MkIV \u2014 [Bass Audio] caf\u00e9 \u30a4\u30e4\u30db\u30f3"
        r = self.ask("eq_from_text", f"# {name}\nPreamp: -3.0 dB\nFilter 1: ON PK Fc 100 Hz Gain 2.0 dB Q 1.0\n")
        self.assertTrue(r["ok"], r)
        self.assertEqual(json.loads(r["result"])["bands"][0]["fc"], 100)
        r = self.ask("presets_save", name, r["result"], "iem")
        self.assertTrue(r["ok"], r)
        self.assertEqual(json.loads(r["result"])["name"], name)

    def test_unknown_and_private_functions_fail_cleanly(self):
        for fn in ("no_such_function", "_kind", "start_x", "json", "os"):
            r = self.ask(fn)
            self.assertFalse(r["ok"], fn)
            self.assertIn("unknown function", r["error"])

    def test_engine_error_message_comes_back(self):
        r = self.ask("search", "toaster", "x")
        self.assertFalse(r["ok"])
        self.assertIn("unknown kind", r["error"])

    def test_bad_line_is_answered_and_the_worker_lives_on(self):
        r = self.ask(None, raw="this is not json")
        self.assertFalse(r["ok"])
        self.assertIsNone(r["id"])
        self.assertTrue(self.ask("progress", "iem")["ok"])


if __name__ == "__main__":
    unittest.main()
