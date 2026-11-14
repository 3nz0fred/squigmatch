import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import numpy as np

from squigmatch import cli, devices, dsp, export, measurements, squig
from squigmatch.dsp import PEQFilter
from tests.util import fr_text, iem_like_curve


def run_cli(*argv):
    """Run the command line in-process -> (exit code, stdout, stderr)."""
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        try:
            code = cli.main([str(a) for a in argv])
        except SystemExit as e:  # argparse errors and our own usage errors
            code = e.code if isinstance(e.code, int) else 1
            if isinstance(e.code, str):
                err.write(e.code)
    return code, out.getvalue(), err.getvalue()


class CliTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = Path(tempfile.mkdtemp(prefix="squigmatch-cli-"))
        src = iem_like_curve(1)
        cls.truth = [PEQFilter("LSC", 100, 4, 0.7), PEQFilter("PK", 2500, -3, 1.2), PEQFilter("PK", 5000, 2, 3)]
        (cls.tmp / "a.txt").write_text(fr_text(dsp.FREQ_GRID, src), encoding="utf-8")
        (cls.tmp / "b.txt").write_text(fr_text(dsp.FREQ_GRID, src + dsp.cascade_db(cls.truth)), encoding="utf-8")
        cls.files = ("--src-file", cls.tmp / "a.txt", "--tgt-file", cls.tmp / "b.txt")

    def test_match_from_local_files_recovers_the_eq(self):
        code, out, err = run_cli("match", *self.files, "--bands", 6)
        self.assertEqual(code, 0, err)
        _preamp, filters = export.parse_apo_text(out)
        diff = dsp.cascade_db(filters) - dsp.cascade_db(self.truth)
        self.assertLess(dsp.match_rmse(diff, dsp.FREQ_GRID < 8000), 0.3)  # level-matched, like the fit itself
        self.assertIn("# Profile: a to b", out)

    def test_every_format_produces_output(self):
        for fmt, marker in (("apo", "Filter 1:"), ("wavelet", "GraphicEQ:"), ("wavelet-clone", "GraphicEQ:"), ("device", "Band")):
            code, out, err = run_cli("match", *self.files, "--bands", 3, "--format", fmt)
            self.assertEqual(code, 0, err)
            self.assertIn(marker, out, fmt)

    def test_band_count_must_be_positive(self):
        for bad in ("0", "-3"):
            code, _out, err = run_cli("match", *self.files, "--bands", bad)
            self.assertEqual(code, 2)
            self.assertIn("--bands", err)

    def test_missing_side_is_reported_with_the_real_flag_before_any_indexing(self):
        with mock.patch.object(squig, "build_index", side_effect=AssertionError("the index must not be built")):
            code, _out, err = run_cli("match", "--src-file", self.tmp / "a.txt")
            self.assertEqual(code, 1)
            self.assertIn("Give a target search query or --tgt-file.", err)
            code, _out, err = run_cli("match", "--tgt-file", self.tmp / "b.txt")
            self.assertIn("Give a source search query or --src-file.", err)

    def test_one_name_next_to_a_source_file_is_the_target(self):
        index = [{"model": "Truthear Hexa", "brand": "Truthear", "short": "Hexa", "reviewer": "Rev", "rig": "unknown",
                  "base_url": "u/", "variants": [{"name": "Default", "file": "Hexa"}], "label": "Truthear Hexa  —  [Rev | 711]"}]
        target = squig.load_local_measurement(self.tmp / "b.txt")
        with mock.patch.object(squig, "build_index", return_value=index), \
                mock.patch.object(squig, "download_measurement", return_value=target) as download:
            code, out, err = run_cli("match", "--src-file", self.tmp / "a.txt", "hexa", "--bands", 3)
        self.assertEqual(code, 0, err)
        self.assertIs(download.call_args[0][0], index[0])
        self.assertIn("Filter 1:", out)

    def test_stack_all_uses_every_reviewer_and_says_how_many(self):
        def entry(i, model="Truthear Hexa"):
            return {"model": model, "brand": "Truthear", "short": "Hexa", "reviewer": f"Rev{i:02d}", "rig": "711",
                    "base_url": f"https://r{i}.test/data/", "label": f"{model}  —  [Rev{i:02d} | 711]",
                    "variants": [{"name": "Default", "file": "Hexa"}, {"name": "Foam", "file": "Hexa Foam"}]}
        index = [entry(i) for i in range(30)] + [entry(99, "TRUTHEAR  Hexa")]
        calls = []

        def download(e, variant=None, use_cache=True):
            calls.append((e["reviewer"], (variant or e["variants"][0])["name"]))
            if e["reviewer"] == "Rev07":
                raise PermissionError("blocked")
            return measurements.Measurement(spl=iem_like_curve(3), valid=np.ones(dsp.FREQ_GRID.size, bool), label="x",
                                            model=e["model"], reviewer=e["reviewer"], rig="711", short="Hexa")

        with mock.patch.object(squig, "build_index", return_value=index), mock.patch.object(squig, "download_measurement", download):
            code, _out, err = run_cli("match", "hexa rev12", "--tgt-file", self.tmp / "b.txt", "--rig", "711", "--stack-all",
                                      "--src-variant", "foam", "--bands", 2)
        self.assertEqual(code, 0, err)
        self.assertEqual(len(calls), 31)                        # every reviewer, both spellings; no cap at 12
        self.assertEqual(calls[0], ("Rev12", "Foam"))           # the one that was asked for, with its variant
        self.assertIn("skipped Rev07: blocked", err)
        self.assertIn("stacked 30 of 31 reviewers", err)

    def test_device_limits_are_reported_for_apo_output_too(self):
        home = Path(tempfile.mkdtemp(prefix="squigmatch-dev-"))
        (home / "devices.json").write_text(json.dumps({"devices": [{"name": "NoShelf DAC", "max_bands": 4, "shelves": False}]}),
                                           encoding="utf-8")
        with mock.patch.object(devices, "user_devices_path", return_value=home / "devices.json"):
            code, out, err = run_cli("match", *self.files, "--bands", 3, "--bass", 6, "--tilt", 1, "--device", "noshelf")
            self.assertEqual(code, 0, err)
            self.assertIn("WARNING: 6 filters but NoShelf DAC has 4 bands", err)
            self.assertIn("WARNING: NoShelf DAC has no shelf filters", err)
            code, out, err = run_cli("match", *self.files, "--bands", 3, "--bass", 6, "--device", "noshelf", "--format", "device")
            self.assertIn("LSC", out)                           # shown as the shelf it is...
            self.assertIn("# WARNING: NoShelf DAC has no shelf filters", out)  # ...with the warning in the file itself


if __name__ == "__main__":
    unittest.main()
