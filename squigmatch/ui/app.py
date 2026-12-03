"""GUI entry point."""
from __future__ import annotations

import sys

from .errors import install_exception_hooks

SELF_TEST_FLAG = "--self-test"


def main(argv=None) -> int:
    argv = sys.argv[1:] if argv is None else list(argv)
    report_path = None
    if SELF_TEST_FLAG in argv[:-1]:
        report_path = argv[argv.index(SELF_TEST_FLAG) + 1]
    install_exception_hooks()  # before Qt starts, so slot exceptions never abort the process
    if sys.platform == "win32":
        try:  # own taskbar identity, so Windows shows our icon rather than python.exe's
            import ctypes
            ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID("SquigMatch.App")
        except (AttributeError, OSError):
            pass
    from PyQt6.QtWidgets import QApplication
    from .icon import app_icon
    from .main_window import MainWindow

    app = QApplication(sys.argv)
    app.setApplicationName("SquigMatch")
    app.setWindowIcon(app_icon())
    win = MainWindow()
    if report_path is not None:
        return _self_test(app, win, report_path)
    win.show()
    return app.exec()


def _device_families() -> list:
    """The Device EQ families this build can load, so the smoke test catches a family PyInstaller left out."""
    try:
        from ..hwpeq import registry
        return [m.FAMILY for m in registry.families()]
    except Exception as e:  # report it rather than fail the whole self-test
        return [f"error: {e}"]


def _self_test(app, win, report_path: str, timeout_s: float = 60.0) -> int:
    """`SquigMatch.exe --self-test report.json`: start up without showing a window, wait for the IEM index,
    write what was found as JSON and exit. packaging/smoke_test.py runs this on every built exe, because a
    windowed exe has no console to print to and a missing bundled library only shows up when it starts.
    """
    import json
    import time

    from .. import __version__, audio

    ws = win.workspaces["iem"]
    deadline = time.monotonic() + timeout_s
    while not ws.index and time.monotonic() < deadline:
        app.processEvents()
        time.sleep(0.02)
    report = {"ok": bool(ws.index), "version": __version__, "iems": len(ws.index),
              "tabs": [win.tabs.tabText(i) for i in range(win.tabs.count())],
              "audio": audio.AUDIO_AVAILABLE, "audio_error": audio.AUDIO_ERROR,
              "device_families": _device_families()}
    with open(report_path, "w", encoding="utf-8") as f:
        json.dump(report, f)
    win.close()
    return 0 if report["ok"] else 1
