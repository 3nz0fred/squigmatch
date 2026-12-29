import json
import tempfile
import unittest
from contextlib import contextmanager
from pathlib import Path
from unittest import mock

from squigmatch import data_files, rigs, squig
from tests.two_procs import run_two


class _FakeLoader:
    def __init__(self, files):
        self.files = files

    def get_data(self, path):
        if path not in self.files:
            raise FileNotFoundError(path)
        return self.files[path].encode("utf-8")


class DataFilesTests(unittest.TestCase):
    def test_reads_the_real_file_in_a_checkout(self):
        if not (data_files.DATA_DIR / "styles.json").is_file():
            self.skipTest("running from the single-file script")
        self.assertEqual(data_files.read_text("styles.json"),
                         (data_files.DATA_DIR / "styles.json").read_text(encoding="utf-8"))

    def test_falls_back_to_the_embedded_copy(self):
        """The single-file script has no data folder; its importer serves the files through get_data."""
        loader = _FakeLoader({"squigmatch/data/themes.json": '{"presets": []}'})
        with mock.patch.object(data_files, "DATA_DIR", Path("no-such-folder")), \
                mock.patch.dict(data_files.__dict__, {"__loader__": loader}):
            self.assertEqual(data_files.read_text("themes.json"), '{"presets": []}')
            with self.assertRaises(OSError):
                data_files.read_text("missing.json")

    def test_presets_and_glass_values_load(self):
        """Both the package and the single-file script have the colour presets and the Glass values."""
        from squigmatch.ui import glass_spec, themes
        self.assertGreater(len(themes.load_presets()), 5)
        self.assertIsNotNone(glass_spec.load_styles().get("glass"))


CURVE = {"freqs": [20, 50, 100, 500, 1000, 5000, 10000, 20000], "db": [0, 1, 1, 0, 0, 2, 3, 1]}


class RigFileTests(unittest.TestCase):
    """The rig converter and its acknowledgement: files two apps share."""

    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.dir = Path(d.name)
        p = mock.patch.object(squig, "CONFIG_DIR", self.dir)
        p.start()
        self.addCleanup(p.stop)
        self.curve = self.dir / rigs.USER_FILE_NAME
        self.ack = self.dir / rigs.ACK_FILE_NAME
        self.previous = self.dir / "rig_comp_5128_minus_711.previous.json"

    @contextmanager
    def unreadable(self, name):
        real_bytes, real_text = Path.read_bytes, Path.read_text

        def refuse(real):
            def read(path, *a, **kw):
                if path.name == name:
                    raise PermissionError(13, "Access is denied")
                return real(path, *a, **kw)
            return read

        with mock.patch.object(Path, "read_bytes", refuse(real_bytes)), \
                mock.patch.object(Path, "read_text", refuse(real_text)):
            yield

    def test_a_replaced_converter_is_kept_once(self):
        rigs.install_converter(CURVE, True, "first")
        self.assertFalse(self.previous.exists())
        first = self.curve.read_bytes()
        rigs.install_converter(CURVE, True, "second")
        self.assertEqual(self.previous.read_bytes(), first)
        second = self.curve.read_bytes()
        rigs.install_converter(CURVE, True, "second")       # the same again replaces nothing
        self.assertEqual(self.previous.read_bytes(), first)
        rigs.install_converter(CURVE, True, "third")
        self.assertEqual(self.previous.read_bytes(), second)
        self.assertEqual(len(list(self.dir.glob("rig_comp_5128*previous*"))), 1)
        self.assertEqual(set(json.loads(self.curve.read_text(encoding="utf-8"))), {"source", "freqs", "db"})

    def test_an_unreadable_converter_is_not_saved_over(self):
        rigs.install_converter(CURVE, True, "first")
        before = self.curve.read_bytes()
        with self.unreadable(rigs.USER_FILE_NAME), self.assertRaisesRegex(OSError, "not saving over it"):
            rigs.save_user_curve(CURVE["freqs"], CURVE["db"], "second")
        self.assertEqual(self.curve.read_bytes(), before)

    def test_removing_a_busy_converter_says_so_without_folder_names(self):
        rigs.install_converter(CURVE, True, "first")

        def unlink(path, *a, **kw):
            raise PermissionError(13, "The file is in use", str(path))

        with mock.patch.object(Path, "unlink", unlink), self.assertRaises(OSError) as e:
            rigs.remove_converter()
        self.assertEqual(str(e.exception), f"Could not remove {rigs.CONVERTER_WHAT} (The file is in use).")

    def test_a_damaged_converter_is_moved_aside_and_kept(self):
        self.curve.write_bytes(b"{not json")
        rigs.save_user_curve(CURVE["freqs"], CURVE["db"], "new")
        self.assertEqual((self.dir / (rigs.USER_FILE_NAME + ".bak")).read_bytes(), b"{not json")
        self.assertTrue(rigs.compensation_available())

    def test_an_unreadable_acknowledgement_is_not_saved_over(self):
        self.ack.write_bytes(b'{"acknowledged": true, "kept": 1}')
        with self.unreadable(rigs.ACK_FILE_NAME), self.assertRaises(OSError):
            rigs.set_acknowledged(True)
        self.assertEqual(self.ack.read_bytes(), b'{"acknowledged": true, "kept": 1}')

    def test_a_damaged_acknowledgement_is_moved_aside_and_kept(self):
        self.ack.write_bytes(b"{not json")
        rigs.set_acknowledged(True)
        self.assertEqual((self.dir / (rigs.ACK_FILE_NAME + ".bak")).read_bytes(), b"{not json")
        self.assertTrue(rigs.acknowledged())

    def test_two_processes_both_keep_a_converter(self):
        # one installs while the other replaces it: the file is always whole and the other one is kept
        run_two(self.dir, """
from squigmatch import rigs
for i in range(10):
    rigs.save_user_curve([20, 20000], [i, i], tag)
""")
        sources = {json.loads(p.read_text(encoding="utf-8"))["source"] for p in (self.curve, self.previous)}
        self.assertTrue(sources <= {"a", "b"})


if __name__ == "__main__":
    unittest.main()
