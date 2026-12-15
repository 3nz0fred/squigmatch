"""Run the whole test suite against the generated single-file script instead of the package.

    python packaging/test_single_file.py

SquigMatch.py embeds every module of the package. This proves the generated file behaves exactly like the
package: it builds the script into a temporary folder that contains no `squigmatch/` directory, makes Python
load the embedded modules, and runs the same tests there.
"""
from __future__ import annotations

import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))


def main() -> int:
    import make_single_file

    with tempfile.TemporaryDirectory(prefix="squigmatch-single-", ignore_cleanup_errors=True) as tmp_name:
        tmp = Path(tmp_name)
        make_single_file.build(tmp / "smsingle.py")
        shutil.copytree(ROOT / "tests", tmp / "tests", ignore=shutil.ignore_patterns("__pycache__"))
        # the Android app's interface is a separate package; here it runs on the engine embedded in the script
        shutil.copytree(ROOT / "squigmatch_mobile", tmp / "squigmatch_mobile", ignore=shutil.ignore_patterns("__pycache__"))
        # repository files some tests read as fixtures (the device lists and the signing tool), not package code
        shutil.copytree(ROOT / "devices", tmp / "devices")
        (tmp / "packaging").mkdir()
        shutil.copy2(ROOT / "packaging" / "sign_catalogue.py", tmp / "packaging" / "sign_catalogue.py")
        # Python imports `sitecustomize` at start-up; importing the script installs its embedded-module importer,
        # in this process and in every subprocess the tests start.
        (tmp / "sitecustomize.py").write_text("import smsingle  # serves the embedded squigmatch package\n", encoding="utf-8")
        env = {**os.environ, "PYTHONPATH": str(tmp), "QT_QPA_PLATFORM": "offscreen"}

        probe = subprocess.run([sys.executable, "-c", "import squigmatch; print(squigmatch.__file__)"],
                               cwd=tmp, env=env, capture_output=True, text=True)
        if "SquigMatch.py::" not in probe.stdout:
            print("The tests would not be running against the single-file script:\n"
                  f"squigmatch was loaded from {probe.stdout.strip() or probe.stderr.strip()}", file=sys.stderr)
            return 1
        print(f"Testing the single-file script ({probe.stdout.strip()})", flush=True)
        return subprocess.run([sys.executable, "-m", "unittest", "discover", "-s", "tests", "-t", "."],
                              cwd=tmp, env=env).returncode


if __name__ == "__main__":
    sys.exit(main())
