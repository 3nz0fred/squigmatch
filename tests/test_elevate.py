"""Admin writes for Equalizer APO's protected folder: the staged copy script, run here without elevation."""
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from squigmatch import elevate


def run_unelevated(exe, params, timeout_s):
    """Stand-in for the UAC launch: run the same PowerShell command as the current user."""
    return subprocess.run(f'"{exe}" {params}', timeout=timeout_s, shell=False).returncode


@unittest.skipUnless(sys.platform == "win32", "Windows only")
class ElevateTests(unittest.TestCase):
    def test_copies_exact_bytes_to_every_destination(self):
        with tempfile.TemporaryDirectory() as d:
            dest = Path(d) / "it's a folder"  # a quote in the path must survive PowerShell quoting
            dest.mkdir()
            files = {dest / "Performer 8s to Monarch MkIV.txt": b"Preamp: -3 dB\r\nFilter 1: ON PK\r\n",
                     dest / "config.txt": "# Kopfhörer\r\n".encode("cp1252")}
            elevate.write_files_as_admin(files, runner=run_unelevated)
            for path, data in files.items():
                self.assertEqual(path.read_bytes(), data)

    def test_a_failed_copy_reports_why(self):
        with tempfile.TemporaryDirectory() as d:
            missing = Path(d) / "no such folder" / "x.txt"
            with self.assertRaises(elevate.ElevationFailed) as ctx:
                elevate.write_files_as_admin({missing: b"x"}, runner=run_unelevated)
            self.assertTrue(str(ctx.exception))
            self.assertFalse(missing.exists())

    def test_declined_prompt_is_reported_as_cancelled(self):
        def declined(exe, params, timeout_s):
            raise elevate.ElevationCancelled()
        with tempfile.TemporaryDirectory() as d:
            with self.assertRaises(elevate.ElevationCancelled):
                elevate.write_files_as_admin({Path(d) / "x.txt": b"x"}, runner=declined)
            self.assertEqual(os.listdir(d), [])


if __name__ == "__main__":
    unittest.main()
