"""Run one snippet in two Python processes at once, for the files two SquigMatch apps share."""
import os
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

_WAIT = """
import sys, time
from pathlib import Path
from squigmatch import squig
folder, tag = Path(sys.argv[1]), sys.argv[2]
squig.CONFIG_DIR = folder
(folder / ("ready-" + tag)).touch()
while not (folder / "go").exists():
    time.sleep(0.005)
"""


def run_two(folder, code: str) -> None:
    """`code` sees `folder` (the config folder) and `tag` ("a" or "b"). Both start together; both must succeed."""
    folder = Path(folder)
    env = {**os.environ, "SQUIGMATCH_NO_DEVICE_SCAN": "1", "SQUIGMATCH_HOME": str(folder)}
    procs = [subprocess.Popen([sys.executable, "-c", _WAIT + code, str(folder), tag], cwd=ROOT, env=env,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) for tag in ("a", "b")]
    deadline = time.monotonic() + 60
    while not all((folder / ("ready-" + t)).exists() for t in "ab"):
        assert time.monotonic() < deadline and all(p.poll() is None for p in procs), [p.communicate() for p in procs]
        time.sleep(0.01)
    (folder / "go").touch()
    for p in procs:
        _out, err = p.communicate(timeout=60)
        assert p.returncode == 0, err
