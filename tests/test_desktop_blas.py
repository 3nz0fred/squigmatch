"""Check the desktop thread setting before the first engine or UI imports."""
import os
import sys

import pytest

from squigmatch.ui import app
from squigmatch_mobile import sidecar


@pytest.mark.parametrize("entry", ["qt", "compose"])
@pytest.mark.parametrize("platform,initial,expected", [
    ("win32", None, "1"),
    ("win32", "4", "4"),
    ("linux", None, None),
])
def test_desktop_blas_startup(monkeypatch, tmp_path, entry, platform, initial, expected):
    key = "OPENBLAS_NUM_THREADS"
    if initial is None:
        monkeypatch.delenv(key, raising=False)
    else:
        monkeypatch.setenv(key, initial)
    monkeypatch.setattr(sys, "platform", platform)
    monkeypatch.setenv("SQUIGMATCH_HOME", str(tmp_path))

    class StartupChecked(Exception):
        pass

    def check(*args):
        assert os.environ.get(key) == expected
        raise StartupChecked

    with pytest.raises(StartupChecked):
        if entry == "qt":
            monkeypatch.setattr(app, "install_exception_hooks", check)
            app.main([])
        else:
            monkeypatch.setattr(sidecar, "import_check", check)
            sidecar.main(["--home", str(tmp_path), "--import-check", "numpy"])
