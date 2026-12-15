import unittest
from pathlib import Path
from unittest import mock

from squigmatch import data_files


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


if __name__ == "__main__":
    unittest.main()
