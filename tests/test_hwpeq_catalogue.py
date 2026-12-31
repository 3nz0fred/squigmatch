"""The signed device catalogue: verification, validation, overrides, caching, refresh rules, the repo's own list."""
import base64
import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from squigmatch import ed25519, squig, updates
from squigmatch import file_lock
from squigmatch.hwpeq import catalogue, fiio, ktmicro, walkplay
from squigmatch.hwpeq.discovery import UsbCandidate
from squigmatch.hwpeq.registry import identify

SEED = bytes(range(32))
PUB_B64 = base64.b64encode(ed25519.public_key(SEED)).decode()
NEW = {"family": "walkplay", "vid": 0x3302, "pid": 0x7777, "name": "Test Dongle", "scheme": 16}


def cand(vid, pid, product=""):
    return UsbCandidate(vid, pid, product, "", "", "p", 0, 0xFF00)


def doc(devices, version=1, schema=1, min_app="9.0.0"):
    return json.dumps({"schema": schema, "version": version, "min_app": min_app, "devices": devices}).encode()


def sign(raw: bytes, seed=SEED) -> str:
    return base64.b64encode(ed25519.sign(seed, raw)).decode()


class CatalogueCase(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp(prefix="sm-cat-"))
        for p in (mock.patch.object(squig, "CONFIG_DIR", self.dir),
                  mock.patch.object(updates, "UPDATE_PUBLIC_KEY", PUB_B64),
                  mock.patch.object(updates, "__version__", "9.0.4")):
            p.start()
            self.addCleanup(p.stop)
        catalogue.reset()
        self.addCleanup(catalogue.reset)

    def install(self, raw: bytes, sig: str | None = None) -> None:
        (self.dir / catalogue.FILE_NAME).write_bytes(raw)
        (self.dir / catalogue.SIG_NAME).write_text(sign(raw) if sig is None else sig)


class LoadTests(CatalogueCase):
    def test_no_file_is_built_in(self):
        st = catalogue.status()
        self.assertEqual((st["version"], st["source"], st["devices"], st["error"]), (0, "built-in", 0, None))

    def test_valid_catalogue_adds_a_device(self):
        self.assertFalse(identify(cand(0x3302, 0x7777)).supported)
        self.install(doc([NEW], version=4))
        info = identify(cand(0x3302, 0x7777, "x"))
        self.assertEqual((info.family, info.model, info.params["scheme"]), ("walkplay", "Test Dongle", 16))
        self.assertEqual(info.profile.max_bands, 10)
        st = catalogue.status()
        self.assertEqual((st["version"], st["source"], st["devices"], st["skipped"]), (4, "downloaded", 1, []))

    def test_vid_outside_the_builtin_list_works_too(self):
        self.install(doc([dict(NEW, vid=0x1234)]))
        self.assertTrue(identify(cand(0x1234, 0x7777)).supported)

    def test_override_of_a_builtin_pid(self):
        before = identify(cand(0x3302, 0x43CC))
        self.assertEqual(before.params["scheme"], 16)
        self.install(doc([dict(NEW, pid=0x43CC, name="Renamed", scheme=15, verified=True)]))
        after = identify(cand(0x3302, 0x43CC))
        self.assertEqual((after.model, after.params["scheme"], after.profile.verified), ("Renamed", 15, True))
        self.assertEqual(identify(cand(0x3302, 0x4367)).model, "Tanchjim Space Pro")   # others untouched

    def test_reload_when_the_file_changes(self):
        self.install(doc([NEW], version=1))
        self.assertTrue(identify(cand(0x3302, 0x7777)).supported)
        self.install(doc([dict(NEW, pid=0x7778)], version=2))
        self.assertFalse(identify(cand(0x3302, 0x7777)).supported)
        self.assertTrue(identify(cand(0x3302, 0x7778)).supported)

    def test_fiio_and_ktmicro_entries(self):
        self.install(doc([
            {"family": "fiio", "vid": 0x2972, "pid": 0x9999, "name": "FiiO Test", "report_id": 2, "bands": 5,
             "gain": [-6, 6], "types": "TYPES_7", "users": [[1, "A"], [2, "B"]], "factory": [[0, "Flat"]],
             "off": 9, "save": "v2", "pregain_step": 1.0, "slot_echo": True, "tokens": ["FT9"]},
            {"family": "ktmicro", "vid": 0x31B2, "pid": 0x9998, "name": "KT Test", "bands": 2, "types": "PK",
             "q": [0.2, 4], "pregain_reg": True, "pregain": [-12, 0], "regs": [[0x30, 0x31], [0x32, 0x33]]},
        ]))
        self.assertEqual(catalogue.status()["skipped"], [])
        f = identify(cand(0x2972, 0x9999, "FiiO FT9"))
        self.assertEqual((f.family, f.model, f.params["report_id"], f.params["save_cmd"], f.disabled_slot),
                         ("fiio", "FiiO Test", 2, fiio.CMD_SAVE, 9))
        self.assertEqual([s.id for s in f.slots], [0, 1, 2])
        self.assertEqual(f.pregain_range, (-6.0, 6.0))
        by_name = identify(cand(0x2972, 0x1, "FiiO FT9 Dongle"))
        self.assertEqual(by_name.model, "FiiO Test")
        k = identify(cand(0x31B2, 0x9998, ""))
        self.assertEqual((k.family, k.profile.max_bands, k.types), ("ktmicro", 2, ("PK",)))
        self.assertEqual(k.params["model"].band_regs(1), (0x32, 0x33))
        self.assertEqual(catalogue.status()["skipped"], [])

    def test_identify_unchanged_without_catalogue(self):
        for c in (cand(0x2972, 0x0104, "FiiO KA15"), cand(0x3302, 0x43CC), cand(0x31B2, 0x0113),
                  cand(0x1234, 0x5678, "Mystery")):
            with self.subTest(c=c):
                self.assertEqual(identify(c), identify(c))
        self.assertEqual(identify(cand(0x2972, 0x0104, "FiiO KA15")).model, "FiiO KA15")
        self.assertFalse(identify(cand(0x1234, 0x5678, "Mystery")).supported)

    def test_unrelated_catalogue_leaves_other_devices_alone(self):
        plain = identify(cand(0x2972, 0x0104, "FiiO KA15"))
        self.install(doc([NEW]))
        self.assertEqual(identify(cand(0x2972, 0x0104, "FiiO KA15")), plain)


class RejectTests(CatalogueCase):
    def rejected(self, error_part):
        st = catalogue.status()
        self.assertEqual((st["version"], st["source"], st["devices"]), (0, "built-in", 0))
        self.assertIn(error_part, st["error"])
        self.assertFalse(identify(cand(0x3302, 0x7777)).supported)

    def test_tampered_file(self):
        raw = doc([NEW])
        self.install(raw, sign(raw))
        (self.dir / catalogue.FILE_NAME).write_bytes(raw.replace(b"Test Dongle", b"Evil Dongle"))
        self.rejected("not signed")

    def test_wrong_key_missing_and_garbage_signature(self):
        raw = doc([NEW])
        for sig, part in ((sign(raw, bytes(32)), "not signed"), ("!!not base64", "not signed")):
            with self.subTest(sig=sig[:6]):
                catalogue.reset()
                self.install(raw, sig)
                self.rejected(part)
        catalogue.reset()
        self.install(raw)
        (self.dir / catalogue.SIG_NAME).unlink()
        self.rejected("no signature")

    def test_schema_2(self):
        self.install(doc([NEW], schema=2))
        self.rejected("format")

    def test_min_app_too_new(self):
        self.install(doc([NEW], min_app="9.0.5"))
        self.rejected("needs SquigMatch 9.0.5")

    def test_min_app_equal_is_fine(self):
        self.install(doc([NEW], min_app="9.0.4"))
        self.assertTrue(identify(cand(0x3302, 0x7777)).supported)

    def test_too_large_and_not_json(self):
        self.install(b"x" * (catalogue.MAX_BYTES + 1))
        self.rejected("256 KB")
        catalogue.reset()
        self.install(b"[1, 2")
        self.rejected("JSON")
        catalogue.reset()
        self.install(b"[]")
        self.rejected("object")

    def test_invalid_entries_are_skipped_with_reasons(self):
        good = dict(NEW, pid=0x7000)
        bad = [
            dict(NEW, family="mystery"),
            dict(NEW, scheme=99),
            {"family": "fiio", "vid": 0x2972, "pid": 1, "name": "G", "gain": [-30, 12]},
            {k: v for k, v in NEW.items() if k != "vid"},
            dict(NEW, pid=True),
            dict(NEW, name="x" * 61),
            dict(NEW, note="n" * 301),
            dict(NEW, tokens=["lower"]),
            {"family": "ktmicro", "vid": 0x31B2, "pid": 2, "name": "K", "bands": 11},
            {"family": "ktmicro", "vid": 0x31B2, "pid": 2, "name": "K", "bands": 2, "regs": [[1, 2]]},
            {"family": "fiio", "vid": 0x2972, "pid": 1, "name": "G", "pregain_step": True},
            {"family": "fiio", "vid": 0x2972, "pid": 1, "name": "G", "users": "USERS_Z"},
            {"family": "fiio", "vid": 0x2972, "pid": 1, "name": "G", "gain": [float("nan"), 3]},
            "just a string",
        ]
        self.install(doc([good] + bad))
        st = catalogue.status()
        self.assertEqual((st["devices"], len(st["skipped"])), (1, len(bad)))
        self.assertIn("unknown family", st["skipped"][0])
        self.assertIn("unknown scheme 99", st["skipped"][1])
        self.assertIn("gain", st["skipped"][2])
        self.assertIn("vid", st["skipped"][3])
        self.assertTrue(identify(cand(0x3302, 0x7000)).supported)

    def test_from_catalogue_raises_value_error(self):
        for fam, entry in ((walkplay, dict(NEW, scheme=99)), (fiio, {"vid": 1, "pid": 1, "name": "x", "bands": 99}),
                           (ktmicro, {"vid": 1, "pid": 1, "name": "x", "q": [5, 1]})):
            with self.subTest(fam=fam.FAMILY), self.assertRaises(ValueError):
                fam.from_catalogue(entry)


class RefreshTests(CatalogueCase):
    def served(self, raw, sig=None):
        sig = sign(raw) if sig is None else sig

        def fetch(url, limit):
            if "catalogue-v2" in url:
                raise OSError("404: schema 2 isn't published")   # these tests are about the schema-1 file
            return raw if url == catalogue.CATALOGUE_URL else sig.encode()
        return fetch

    @staticmethod
    def v1_calls(f) -> int:
        return sum("catalogue-v2" not in c.args[0] for c in f.call_args_list)

    def refresh(self, raw, sig=None, force=True):
        with mock.patch.object(catalogue, "_fetch", side_effect=self.served(raw, sig)) as f:
            catalogue.refresh(force)
        return f

    def test_refresh_does_not_save_over_a_list_it_cannot_read(self):
        self.install(doc([NEW], version=5))
        before = (self.dir / catalogue.FILE_NAME).read_bytes()
        real = Path.read_bytes

        def refuse(path):
            if path.name == catalogue.FILE_NAME:
                raise PermissionError(13, "Access is denied")
            return real(path)

        with mock.patch.object(Path, "read_bytes", refuse):
            self.refresh(doc([NEW], version=2))
        self.assertEqual((self.dir / catalogue.FILE_NAME).read_bytes(), before)

    def test_refresh_does_not_save_over_a_list_whose_signature_it_cannot_read(self):
        self.install(doc([NEW], version=5))
        before = (self.dir / catalogue.FILE_NAME).read_bytes()

        def refuse(real):
            def read(path, *a, **kw):
                if path.name == catalogue.SIG_NAME:
                    raise PermissionError(13, "Access is denied")
                return real(path, *a, **kw)
            return read

        with mock.patch.object(Path, "read_bytes", refuse(Path.read_bytes)), \
                mock.patch.object(Path, "read_text", refuse(Path.read_text)):
            self.refresh(doc([NEW], version=2))
        self.assertEqual((self.dir / catalogue.FILE_NAME).read_bytes(), before)

    def test_a_list_that_could_not_be_saved_is_fetched_again_next_time(self):
        for failure in (PermissionError(13, "Access is denied"), file_lock.LockTimeout("busy")):
            with mock.patch.object(catalogue.safe_file, "write" if isinstance(failure, OSError) else "locked",
                                   side_effect=failure):
                self.refresh(doc([NEW], version=2), force=False)
            st = catalogue.status()
            self.assertIsNone(st["checked"])
            self.assertIn("device list", st["error"])
            self.assertNotIn("Could not check", st["error"])
        self.refresh(doc([NEW], version=2), force=False)
        self.assertEqual(catalogue.status()["version"], 2)

    def test_a_leftover_temporary_file_does_not_stop_a_refresh(self):
        (self.dir / (catalogue.FILE_NAME + ".part")).mkdir()     # the one fixed name every app used to write to
        self.refresh(doc([NEW], version=2))
        self.assertEqual(catalogue.status()["version"], 2)

    def test_refresh_downloads_verifies_and_caches(self):
        self.refresh(doc([NEW], version=2))
        st = catalogue.status()
        self.assertEqual((st["version"], st["source"], st["devices"], st["error"]), (2, "downloaded", 1, None))
        self.assertIsNotNone(st["checked"])
        self.assertTrue((self.dir / catalogue.FILE_NAME).exists() and (self.dir / catalogue.SIG_NAME).exists())
        catalogue.reset()   # survives a restart, and is verified again from disk
        self.assertEqual(catalogue.status()["version"], 2)
        self.assertTrue(identify(cand(0x3302, 0x7777)).supported)

    def test_bad_signature_writes_nothing(self):
        raw = doc([NEW])
        self.refresh(raw, sign(raw, bytes(32)))
        self.assertFalse((self.dir / catalogue.FILE_NAME).exists())
        self.assertIn("not signed", catalogue.status()["error"])

    def test_unusable_catalogue_writes_nothing(self):
        self.refresh(doc([NEW], schema=2))
        self.assertFalse((self.dir / catalogue.FILE_NAME).exists())
        self.assertIn("format", catalogue.status()["error"])

    def test_lower_version_never_replaces_a_cached_higher_one(self):
        self.refresh(doc([NEW], version=5))
        self.refresh(doc([dict(NEW, pid=0x7778)], version=4))
        self.refresh(doc([dict(NEW, pid=0x7778)], version=5))
        self.assertEqual(catalogue.status()["version"], 5)
        self.assertTrue(identify(cand(0x3302, 0x7777)).supported)
        self.assertFalse(identify(cand(0x3302, 0x7778)).supported)
        self.refresh(doc([dict(NEW, pid=0x7778)], version=6))
        self.assertTrue(identify(cand(0x3302, 0x7778)).supported)

    def test_throttled_to_once_a_day_unless_forced(self):
        raw = doc([NEW])
        f = self.refresh(raw, force=False)
        self.assertEqual(self.v1_calls(f), 2)       # catalogue + signature
        f = self.refresh(raw, force=False)
        self.assertEqual(f.call_count, 0)
        f = self.refresh(raw, force=True)
        self.assertEqual(self.v1_calls(f), 2)
        catalogue.reset()                           # the timestamp is kept on disk, so a restart is throttled too
        self.assertEqual(self.refresh(raw, force=False).call_count, 0)
        with mock.patch.object(catalogue.time, "time", return_value=__import__("time").time() + 25 * 3600):
            self.assertEqual(self.v1_calls(self.refresh(raw, force=False)), 2)

    def test_network_error_is_status_not_exception(self):
        with mock.patch.object(catalogue, "_fetch", side_effect=OSError("offline")):
            st = catalogue.refresh(force=True)
        self.assertIn("offline", st["error"])
        self.assertEqual(st["source"], "built-in")
        self.refresh(doc([NEW]))                    # the next good refresh clears it
        self.assertIsNone(catalogue.status()["error"])

    def test_oversized_download_refused(self):
        class Resp:
            def raise_for_status(self): pass
            def iter_content(self, chunk_size): return iter([b"x" * 20000] * 20)
            def close(self): pass
        with mock.patch("requests.get", return_value=Resp()):
            with self.assertRaises(catalogue.CatalogueError):
                catalogue._fetch(catalogue.CATALOGUE_URL, catalogue.MAX_BYTES)


class RepoCatalogueTests(unittest.TestCase):
    PATH = Path(__file__).resolve().parents[1] / "devices" / "catalogue.json"

    def test_repo_catalogue_validates(self):
        version, entries, skipped = catalogue.parse(self.PATH.read_bytes(), check_app=False)
        self.assertEqual(skipped, [])
        self.assertGreaterEqual(version, 1)
        self.assertTrue(entries)

    def test_repo_catalogue_loads_once_the_app_is_new_enough(self):
        raw = self.PATH.read_bytes()
        needs = json.loads(raw)["min_app"]
        self.assertEqual(catalogue.parse(raw, app_version=needs)[2], [])
        with self.assertRaises(catalogue.CatalogueError):
            catalogue.parse(raw, app_version="0.0.1")

    def test_sign_tool_refuses_an_invalid_catalogue(self):
        import importlib.util
        spec = importlib.util.spec_from_file_location("sign_catalogue", self.PATH.parents[1] / "packaging" /
                                                      "sign_catalogue.py")
        tool = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(tool)
        tmp = Path(tempfile.mkdtemp(prefix="sm-sign-")) / "catalogue.json"
        tmp.write_bytes(doc([dict(NEW, scheme=99)]))
        with mock.patch("sys.stderr"):
            self.assertEqual(tool.main([str(tmp)]), 1)
        self.assertFalse(tmp.with_name("catalogue.json.sig").exists())
        tmp.write_bytes(doc([NEW]))
        # Restoring the whole process environment drops empty values on Windows.
        fake_os = mock.Mock(environ={"UPDATE_SIGNING_KEY": base64.b64encode(SEED).decode()})
        with mock.patch.object(tool, "os", fake_os), \
                mock.patch.object(tool, "UPDATE_PUBLIC_KEY", PUB_B64), mock.patch("builtins.print"):
            self.assertEqual(tool.main([str(tmp)]), 0)
        sig = tmp.with_name("catalogue.json.sig").read_text().strip()
        self.assertTrue(ed25519.verify(ed25519.public_key(SEED), tmp.read_bytes(), base64.b64decode(sig)))


class UpdaterIgnoresDeviceReleaseTests(unittest.TestCase):
    def test_devices_release_is_not_an_app_update(self):
        releases = [{"tag_name": "devices", "prerelease": True, "draft": False, "assets": []},
                    {"tag_name": "devices", "prerelease": False, "draft": False, "assets": []}]
        for channel in ("stable", "beta"):
            self.assertIsNone(updates.pick_update(releases, "9.0.3", channel))
        newer = releases + [{"tag_name": "v9.1.0", "prerelease": False, "draft": False, "assets": []}]
        self.assertEqual(updates.pick_update(newer, "9.0.3", "beta")[0], "9.1.0")


if __name__ == "__main__":
    unittest.main()
