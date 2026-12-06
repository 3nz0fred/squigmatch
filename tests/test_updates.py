"""The updater's pure logic: version order, channels, asset lookup, downloads (mocked) and the replace script.

No network and no Qt: fetch_releases and requests.get are replaced by fakes.
"""
import os
import sys
import types
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from squigmatch import updates

RELEASES = [
    {"tag_name": "v8.2.0-beta.2", "prerelease": True, "draft": False, "assets": []},
    {"tag_name": "v8.2.0", "prerelease": False, "draft": False,
     "html_url": "https://example.test/v8.2.0",
     "assets": [{"name": "squigmatch-cli.exe", "browser_download_url": "https://example.test/cli.exe"},
                {"name": "SquigMatch.exe", "browser_download_url": "https://example.test/SquigMatch.exe"},
                {"name": "SquigMatch.py", "browser_download_url": "https://example.test/SquigMatch.py"}]},
    {"tag_name": "v8.2.0-beta.3", "prerelease": True, "draft": False,
     "assets": [{"name": "SquigMatch.exe", "browser_download_url": "https://example.test/beta3.exe"}]},
    {"tag_name": "v8.1.0", "prerelease": False, "draft": False, "assets": []},
    {"tag_name": "v9.0.0", "prerelease": False, "draft": True, "assets": []},
    {"tag_name": "nightly", "prerelease": True, "draft": False, "assets": []},
]


class VersionTests(unittest.TestCase):
    def test_ordering_of_betas_and_releases(self):
        pv = updates.parse_version
        self.assertLess(pv("8.1.0"), pv("8.2.0-beta.1"))
        self.assertLess(pv("8.2.0-beta.1"), pv("8.2.0-beta.2"))
        self.assertLess(pv("8.2.0-beta.2"), pv("8.2.0"))
        self.assertLess(pv("8.2.0-beta.9"), pv("8.2.0-beta.10"))      # numbers compare as numbers
        self.assertLess(pv("8.2.0-alpha"), pv("8.2.0-beta"))          # text parts compare as text
        self.assertLess(pv("8.2.0-beta.3"), pv("8.10.0"))             # minor versions are numbers too
        self.assertEqual(pv("v8.2.0"), pv("8.2.0"))                   # a leading v is ignored
        self.assertEqual(pv(" 8.2.0+build.7 "), pv("8.2.0"))          # build metadata is ignored

    def test_beta_3_parses_as_expected(self):
        self.assertEqual(updates.parse_version("8.2.0-beta.3")[:3], (8, 2, 0))

    def test_bad_versions_raise(self):
        for bad in ("nightly", "8.2", "", "v", "8.2.0-"):
            with self.assertRaises(ValueError, msg=bad):
                updates.parse_version(bad)


class PickTests(unittest.TestCase):
    def test_stable_channel_skips_prereleases_and_drafts(self):
        version, rel, _url = updates.pick_update(RELEASES, "8.1.0", "stable")
        self.assertEqual(version, "8.2.0")
        self.assertEqual(rel["tag_name"], "v8.2.0")

    def test_beta_channel_takes_the_newest_of_all(self):
        version, rel, _url = updates.pick_update(RELEASES, "8.1.0", "beta")
        self.assertEqual(version, "8.2.0")                    # the stable 8.2.0 is newer than beta.3
        self.assertEqual(rel["tag_name"], "v8.2.0")

    def test_beta_channel_offers_a_beta_newer_than_the_last_stable(self):
        releases = [{"tag_name": "v8.2.0-beta.3", "prerelease": True, "assets": [
            {"name": "SquigMatch.exe", "browser_download_url": "https://example.test/beta3.exe"}]},
            {"tag_name": "v8.1.0", "prerelease": False}]
        version, rel, url = updates.pick_update(releases, "8.1.0", "beta", "SquigMatch.exe")
        self.assertEqual((version, rel["tag_name"]), ("8.2.0-beta.3", "v8.2.0-beta.3"))
        self.assertEqual(url, "https://example.test/beta3.exe")
        self.assertIsNone(updates.pick_update(releases, "8.1.0", "stable"))

    def test_beta_channel_still_prefers_a_later_stable(self):
        releases = [{"tag_name": "v8.2.0-beta.3", "prerelease": True}, {"tag_name": "v8.2.0", "prerelease": False}]
        self.assertEqual(updates.pick_update(releases, "8.1.0", "beta")[0], "8.2.0")

    def test_not_newer_gives_none(self):
        self.assertIsNone(updates.pick_update(RELEASES, "8.2.0", "stable"))
        self.assertIsNone(updates.pick_update(RELEASES, "8.2.1", "beta"))
        self.assertIsNone(updates.pick_update([], "8.1.0", "stable"))
        self.assertIsNone(updates.pick_update(None, "8.1.0", "beta"))

    def test_only_drafts_and_non_versions_gives_none(self):
        releases = [{"tag_name": "v9.0.0", "draft": True}, {"tag_name": "nightly", "prerelease": True}]
        self.assertIsNone(updates.pick_update(releases, "8.1.0", "beta"))

    def test_asset_url_is_looked_up_by_name(self):
        _v, _rel, url = updates.pick_update(RELEASES, "8.1.0", "stable", "SquigMatch.exe")
        self.assertEqual(url, "https://example.test/SquigMatch.exe")
        _v, _rel, url = updates.pick_update(RELEASES, "8.1.0", "stable", "SquigMatch.py")
        self.assertEqual(url, "https://example.test/SquigMatch.py")
        _v, _rel, url = updates.pick_update(RELEASES, "8.1.0", "stable", "missing.exe")
        self.assertIsNone(url)
        _v, _rel, url = updates.pick_update(RELEASES, "8.1.0", "stable")
        self.assertIsNone(url)

    def test_asset_name_match_ignores_case_when_exact_fails(self):
        rel = {"assets": [{"name": "squigmatch.exe", "browser_download_url": "https://example.test/low.exe"}]}
        self.assertEqual(updates.asset_url(rel, "SquigMatch.exe"), "https://example.test/low.exe")

    def test_unknown_channel_is_an_error(self):
        with self.assertRaises(ValueError):
            updates.pick_update(RELEASES, "8.1.0", "nightly")


class FetchTests(unittest.TestCase):
    def test_fetch_uses_the_repo_and_user_agent(self):
        resp = mock.Mock()
        resp.json.return_value = RELEASES
        with mock.patch.object(updates.requests, "get", return_value=resp) as get:
            self.assertEqual(updates.fetch_releases(), RELEASES)
        args, kwargs = get.call_args
        self.assertEqual(args[0], "https://api.github.com/repos/3nz0fred/squigmatch/releases")
        self.assertEqual(kwargs["headers"]["User-Agent"], "SquigMatch-updater")
        self.assertEqual(kwargs["timeout"], 15)

    def test_unexpected_reply_is_an_error(self):
        resp = mock.Mock()
        resp.json.return_value = {"message": "rate limited"}
        with mock.patch.object(updates.requests, "get", return_value=resp):
            with self.assertRaises(ValueError):
                updates.fetch_releases()

    def test_check_for_update_uses_the_fetched_list(self):
        with mock.patch.object(updates, "fetch_releases", return_value=RELEASES):
            found = updates.check_for_update("beta", "SquigMatch.exe", current="8.1.0")
        self.assertEqual(found[0], "8.2.0")
        with mock.patch.object(updates, "fetch_releases", return_value=RELEASES):
            self.assertIsNone(updates.check_for_update("stable", None, current="8.2.0"))


class FakeResponse:
    def __init__(self, body: bytes, headers=None, fail=None):
        self.body = body
        self.headers = headers if headers is not None else {"Content-Length": str(len(body))}
        self.fail = fail
        self.closed = False

    def raise_for_status(self):
        if self.fail:
            raise self.fail

    def iter_content(self, chunk_size=1):
        for i in range(0, len(self.body), 7):
            yield self.body[i:i + 7]

    def close(self):
        self.closed = True


class DownloadTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory(prefix="sm-updates-")
        self.dir = Path(self._tmp.name)

    def tearDown(self):
        self._tmp.cleanup()

    def test_download_streams_then_renames(self):
        body = b"x" * 100
        seen = []
        resp = FakeResponse(body)
        with mock.patch.object(updates.requests, "get", return_value=resp):
            out = updates.download("https://example.test/a.exe", self.dir / "SquigMatch.exe.new",
                                   progress=lambda done, total: seen.append((done, total)))
        self.assertEqual(out.read_bytes(), body)
        self.assertFalse((self.dir / "SquigMatch.exe.new.part").exists())
        self.assertEqual(seen[-1], (100, 100))
        self.assertTrue(resp.closed)

    def test_failed_download_leaves_no_partial_file(self):
        resp = FakeResponse(b"short", headers={"Content-Length": "50"})
        with mock.patch.object(updates.requests, "get", return_value=resp):
            with self.assertRaises(OSError):
                updates.download("https://example.test/a.exe", self.dir / "a.exe")
        self.assertEqual(sorted(p.name for p in self.dir.iterdir()), [])

    def test_http_error_propagates(self):
        resp = FakeResponse(b"", fail=RuntimeError("404"))
        with mock.patch.object(updates.requests, "get", return_value=resp):
            with self.assertRaises(RuntimeError):
                updates.download("https://example.test/a.exe", self.dir / "a.exe")
        self.assertEqual(list(self.dir.iterdir()), [])

    def test_cancel_stops_and_cleans_up(self):
        calls = {"n": 0}

        def stop():
            calls["n"] += 1
            return calls["n"] > 2
        resp = FakeResponse(b"y" * 100)
        with mock.patch.object(updates.requests, "get", return_value=resp):
            with self.assertRaises(updates.DownloadCancelled):
                updates.download("https://example.test/a.exe", self.dir / "a.exe", should_stop=stop)
        self.assertEqual(list(self.dir.iterdir()), [])


class RelaunchAndScriptTests(unittest.TestCase):
    def test_relaunched_copy_unpacks_its_own_files(self):
        # A restart (theme change) or update crashed with "No module named PySide6.QtOpenGL": the new copy reused
        # the old copy's unpacked folder, which is deleted as the old copy exits.
        base = {"PATH": "x", "_PYI_APPLICATION_HOME_DIR": "C:\\t\\_MEI1"}
        env = updates.independent_env(base)
        self.assertEqual(env[updates.RESET_ENV], "1")
        self.assertEqual(env["PATH"], "x")
        self.assertNotIn(updates.RESET_ENV, base)

    def test_relaunch_for_each_way_of_running(self):
        self.assertEqual(updates._relaunch_for(True, r"C:\SquigMatch.exe", ["SquigMatch.exe", "--x"], ""),
                         (r"C:\SquigMatch.exe", ["--x"]))
        self.assertEqual(updates._relaunch_for(False, "python.exe", ["x:/m.py", "match"], "squigmatch.__main__"),
                         ("python.exe", ["-m", "squigmatch", "match"]))
        program, args = updates._relaunch_for(False, "python.exe", ["SquigMatch.py", "match"], "__main__")
        self.assertEqual(program, "python.exe")
        self.assertEqual(args[0], os.path.abspath("SquigMatch.py"))
        self.assertEqual(args[1:], ["match"])

    def test_running_asset_name(self):
        with mock.patch.object(sys, "frozen", True, create=True), \
                mock.patch.object(sys, "executable", r"C:\Apps\SquigMatch.exe"):
            self.assertEqual(updates.running_asset_name(), "SquigMatch.exe")
        with mock.patch.object(sys, "frozen", False, create=True):
            main = types.SimpleNamespace(__file__=r"C:\Users\x\SquigMatch.py")
            with mock.patch.dict(sys.modules, {"__main__": main}):
                self.assertEqual(updates.running_asset_name(), "SquigMatch.py")
            with mock.patch.dict(sys.modules, {"__main__": types.SimpleNamespace(__file__=r"C:\x\other.py")}):
                self.assertIsNone(updates.running_asset_name())

    def test_replacement_script_waits_moves_starts_and_deletes(self):
        text = updates.replacement_script(r"C:\Apps\SquigMatch.exe", r"C:\Apps\SquigMatch.exe.new", 4242,
                                          [r"C:\Apps\SquigMatch.exe"])
        self.assertIn('set "PID=4242"', text)
        self.assertIn('"%SystemRoot%\\System32\\tasklist.exe" /FI "PID eq %PID%"', text)
        self.assertIn('"%SystemRoot%\\System32\\find.exe"', text)   # never a Unix find from the PATH
        self.assertIn('move /Y "C:\\Apps\\SquigMatch.exe.new" "C:\\Apps\\SquigMatch.exe"', text)
        self.assertIn('start "" "C:\\Apps\\SquigMatch.exe"', text)
        self.assertIn('del "%~f0"', text)
        self.assertIn("GEQ 60", text)                       # gives up after a minute of retries
        self.assertTrue(text.endswith("\r\n"))
        self.assertEqual(text.count("\n"), text.count("\r\n"))   # every line ends in CRLF

    @unittest.skipUnless(sys.platform == "win32", "Windows only")
    def test_replacement_script_really_swaps_and_relaunches(self):
        """Run the batch file for real on dummy files: it waits for the 'app' to exit, swaps, relaunches."""
        import subprocess
        import tempfile
        import time
        from pathlib import Path
        d = Path(tempfile.mkdtemp(prefix="sm-upd-"))
        target, new, marker = d / "SquigMatch.exe", d / "SquigMatch.exe.new", d / "relaunched.txt"
        target.write_text("old")
        new.write_text("new")
        app = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(2)"])
        script = d / "replace.cmd"
        script.write_text(updates.replacement_script(
            target, new, app.pid, [sys.executable, "-c", f"open(r'{marker}', 'w').write('ok')"]),
            encoding="utf-8", newline="")
        t0 = time.monotonic()
        subprocess.run(["cmd.exe", "/c", str(script)], capture_output=True, timeout=120)
        self.assertGreaterEqual(time.monotonic() - t0, 1.5)   # it waited for the app to exit
        for _ in range(50):
            if marker.exists():
                break
            time.sleep(0.1)
        self.assertEqual(target.read_text(), "new")
        self.assertFalse(new.exists())
        self.assertTrue(marker.exists())
        self.assertFalse(script.exists())

    @unittest.skipUnless(sys.platform == "win32", "Windows only")
    def test_start_replacement_finishes_when_started_like_the_app_does(self):
        """start_replacement's own launch (no console of ours to share): the 9.0.1 flags (DETACHED_PROCESS) gave the
        script no console, so each command opened a window and the `tasklist | find` wait hung for ever."""
        import subprocess
        import time
        d = Path(tempfile.mkdtemp(prefix="sm-upd-"))
        target, new, marker = d / "SquigMatch.exe", d / "SquigMatch.exe.new", d / "relaunched.txt"
        target.write_text("old")
        new.write_text("new")
        app = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(1)"])
        script = updates.start_replacement(target, new, [sys.executable, "-c", f"open(r'{marker}', 'w').write('ok')"],
                                           pid=app.pid)
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline and not (marker.exists() and not script.exists()):
            time.sleep(0.2)
        app.wait()
        self.assertTrue(marker.exists(), "the script never got to the relaunch")
        self.assertEqual(target.read_text(), "new")
        self.assertFalse(script.exists())
        self.assertFalse(updates.REPLACEMENT_FLAGS & getattr(subprocess, "DETACHED_PROCESS", 0x8))

    def test_replacement_script_quotes_script_mode_relaunch(self):
        text = updates.replacement_script(r"C:\a\SquigMatch.py", r"C:\a\SquigMatch.py.new", 7,
                                          [r"C:\Py\python.exe", r"C:\a\SquigMatch.py"])
        self.assertIn('start "" "C:\\Py\\python.exe" "C:\\a\\SquigMatch.py"', text)


if __name__ == "__main__":
    unittest.main()
