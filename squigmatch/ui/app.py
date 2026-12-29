"""GUI entry point."""
from __future__ import annotations

import os
import sys

from .errors import install_exception_hooks

SELF_TEST_FLAG = "--self-test"


def _mark(stage):
    trace = os.environ.get("SQUIGMATCH_STARTUP_TRACE")
    if trace:
        import time
        try:
            with open(trace, "a", encoding="utf-8") as stream:
                print(time.time_ns() // 1_000_000, stage, file=stream)
        except OSError:
            pass


def main(argv=None) -> int:
    # Small EQ fits favour one BLAS thread. Set this before Qt loads the numerical engine.
    if sys.platform == "win32":
        os.environ.setdefault("OPENBLAS_NUM_THREADS", "1")
    _mark("main")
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

    app = QApplication(sys.argv)
    app.setApplicationName("SquigMatch")
    app.setWindowIcon(app_icon())
    if report_path is not None:
        _close_splash()
        from .main_window import MainWindow
        code = _self_test(app, MainWindow(), report_path)
        from . import tasks
        tasks.exit_code = code   # kept if the exit hook has to end the process around a stuck download
        return code
    win = _start_with_loading_window(app)
    code = app.exec()
    from .main_window import destroy_windows
    destroy_windows()   # Qt can crash at exit if widgets outlive the QApplication
    from . import tasks
    tasks.exit_code = code   # kept if the exit hook has to end the process around a stuck download
    return code


def _close_splash() -> None:
    """Close the exe's unpacking splash (PyInstaller's pyi_splash), if there is one."""
    try:
        import pyi_splash  # only exists inside an exe built with --splash
        pyi_splash.close()
    except Exception:  # noqa: BLE001 - not frozen, no splash, or already closed
        pass


def _start_with_loading_window(app, index_wait_s: float = 12.0):
    """Show the loading window (taking over from the exe's splash), build the main window while ticking the
    checklist, wait a little for the IEM database, then open the main window as the loading window fades."""
    import time

    from PyQt6.QtCore import QTimer

    from .. import __version__
    from . import loading

    loader = loading.LoadingWindow(__version__, loading.peek_theme(), loading.peek_style(),
                                   loading.peek_colour_theme())
    loader.centre_on_screen()
    loader.show()
    _mark("loader")
    loader.pump(40)
    _close_splash()                       # the loading window shows the same icon in the same place: hand over
    loader.intro()                        # the icon glides into the header as the card fades in
    loader.done("start")
    loader.begin("engine")
    import importlib                      # numpy, scipy, sound device, pyqtgraph: the slow imports, on a worker
    loader.run(lambda: importlib.import_module("squigmatch.ui.main_window"))   # thread while the intro plays
    from .main_window import MainWindow
    _mark("engine")
    loader.wait_intro()
    _mark("intro")
    win = MainWindow(progress=loader.step)
    _mark("built")
    loader.step("index")
    ws = win.workspaces.get("iem")
    deadline = time.monotonic() + index_wait_s
    while ws is not None and ws.runner.is_running("index") and time.monotonic() < deadline:
        loader.pump(30)                   # offline or a slow first download: carry on, it finishes in the tab
    if ws is not None and ws.index:
        _mark("index")
    if os.environ.get("SQUIGMATCH_STARTUP_TRACE"):
        from PyQt6.QtCore import QObject, QEvent

        class FirstPaint(QObject):
            def eventFilter(self, obj, event):
                if event.type() == QEvent.Type.Paint:
                    obj.removeEventFilter(self)
                    _mark("frame")
                return False

        observer = FirstPaint(win)
        win.installEventFilter(observer)
    loader.finish(win)
    if os.environ.get("SQUIGMATCH_STARTUP_TRACE"):
        def usable():
            if loader.isVisible() or not ws.index:
                QTimer.singleShot(20, usable)
            else:
                _mark("usable")
        QTimer.singleShot(0, usable)
    QTimer.singleShot(400, win.show_start_notices)   # after the fade: the loading window stays on top until then
    _warm_up_later()
    return win


def _warm_up_later() -> None:
    """Import what playback needs in the background once the window is open, so pressing Play isn't slow."""
    import threading

    def run():
        try:
            from .. import audio
            audio.load_signal()
        except Exception:  # noqa: BLE001 - Play imports it again and reports any real problem
            pass
    threading.Thread(target=run, name="warm-up", daemon=True).start()


def _device_families() -> list:
    """The Device EQ families this build can load, so the smoke test catches a family PyInstaller left out."""
    try:
        from ..hwpeq import registry
        return [m.FAMILY for m in registry.families()]
    except Exception as e:  # report it rather than fail the whole self-test
        return [f"error: {e}"]


def _data_files_report() -> dict:
    """What the bundled squigmatch/data folder holds, so the smoke test catches a build that left it out: how many
    colour presets loaded (themes.json) and whether the Glass values loaded (styles.json)."""
    try:
        from . import glass_spec, themes
        return {"colour_presets": len(themes.load_presets()), "glass_values": glass_spec.glass_values() is not None}
    except Exception as e:  # report it rather than fail the whole self-test
        return {"colour_presets": 0, "glass_values": False, "data_error": str(e)}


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
              "device_families": _device_families(), **_data_files_report()}
    with open(report_path, "w", encoding="utf-8") as f:
        json.dump(report, f)
    win.close()
    return 0 if report["ok"] else 1
