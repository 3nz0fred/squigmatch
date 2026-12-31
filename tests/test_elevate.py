"""Admin writes for Equalizer APO's protected folder: the staged copy script, run here without elevation."""
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from squigmatch import elevate


def run_unelevated(exe, params, timeout_s):
    """Stand-in for the UAC launch: run the same PowerShell command as the current user."""
    return subprocess.run(f'"{exe}" {params}', timeout=timeout_s, shell=False).returncode


@unittest.skipUnless(sys.platform == "win32", "Windows only")
class ElevateTests(unittest.TestCase):
    def test_copies_exact_bytes_to_every_destination(self):
        with tempfile.TemporaryDirectory() as d:
            # every character PowerShell takes for a quote must survive, in a folder or a file name
            dest = Path(d) / "it's a \u2018folder\u2019 \u201a\u201b $(x)"
            dest.mkdir()
            files = {dest / "Performer 8s to Monarch MkIV.txt": b"Preamp: -3 dB\r\nFilter 1: ON PK\r\n",
                     dest / "config.txt": "# Kopfhörer\r\n".encode("cp1252")}
            elevate.write_files_as_admin(files, runner=run_unelevated)
            for path, data in files.items():
                self.assertEqual(path.read_bytes(), data)

    def test_no_quote_in_a_name_ends_the_path(self):
        """PowerShell also takes the curly quotes as quotes: a profile name must never run as a command."""
        for q in ("'", "\u2018", "\u2019", "\u201a", "\u201b", "\u201c", "\u201d"):
            for name in (f"Bob{q}s IEM", f"x{q}+$(sc marker ran)+{q}", f"x{q}); sc marker ran; ({q}", "a $(sc marker ran) `b"):
                with self.subTest(name=name), tempfile.TemporaryDirectory() as td:
                    dest = Path(td) / f"{name}.txt"

                    def run_here(exe, params, _timeout):
                        return subprocess.run([exe, *params.split(" ")], cwd=td, capture_output=True, timeout=60).returncode

                    elevate.write_files_as_admin({dest: b"ok"}, runner=run_here)
                    self.assertEqual([p.name for p in Path(td).iterdir()], [dest.name])
                    self.assertEqual(dest.read_bytes(), b"ok")

    def test_a_failed_copy_reports_why(self):
        with tempfile.TemporaryDirectory() as d:
            missing = Path(d) / "no such folder" / "x.txt"
            with self.assertRaises(elevate.ElevationFailed) as ctx:
                elevate.write_files_as_admin({missing: b"x"}, runner=run_unelevated)
            self.assertTrue(str(ctx.exception))
            self.assertFalse(missing.exists())

    def test_a_staged_file_changed_after_staging_is_refused(self):
        """Another program rewriting a staged file while the UAC prompt is open must not get its bytes copied."""
        with tempfile.TemporaryDirectory() as d:
            # Never modify staging files belonging to the app or a parallel test run.
            stage = Path(tempfile.mkdtemp(dir=d))
            target = Path(d) / "profile.txt"

            def tamper_then_run(exe, params, timeout_s):
                staged, = stage.glob("*.bin")
                staged.write_bytes(b"changed test data")
                return run_unelevated(exe, params, timeout_s)

            with mock.patch.object(elevate, "tempfile") as temp, self.assertRaises(elevate.ElevationFailed) as ctx:
                temp.mkdtemp.return_value = str(stage)
                elevate.write_files_as_admin({target: b"Preamp: -3 dB"}, runner=tamper_then_run)
            self.assertIn("changed", str(ctx.exception))
            self.assertFalse(target.exists())

    def test_no_script_file_is_run(self):
        """The commands go on the command line (-EncodedCommand), not in a file another program could edit."""
        seen = []
        with tempfile.TemporaryDirectory() as d:
            elevate.write_files_as_admin({Path(d) / "x.txt": b"x"},
                                         runner=lambda exe, params, t: seen.append(params) or 0)
        self.assertIn("-EncodedCommand", seen[0])
        self.assertNotIn("-File", seen[0])

    def test_declined_prompt_is_reported_as_cancelled(self):
        def declined(exe, params, timeout_s):
            raise elevate.ElevationCancelled()
        with tempfile.TemporaryDirectory() as d:
            with self.assertRaises(elevate.ElevationCancelled):
                elevate.write_files_as_admin({Path(d) / "x.txt": b"x"}, runner=declined)
            self.assertEqual(os.listdir(d), [])


if __name__ == "__main__":
    unittest.main()
