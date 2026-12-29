"""Crash-proofing. PyQt6 aborts the whole process (qFatal) on an unhandled exception in a slot
(on Windows: exit code 0xC0000409, no traceback). These hooks log and show it instead."""
from __future__ import annotations

import datetime
import sys
import threading
import traceback


def _log_path():
    from ..squig import CONFIG_DIR
    return CONFIG_DIR / "error.log"


def log_exception(exc_type, exc, tb):
    text = "".join(traceback.format_exception(exc_type, exc, tb))
    if sys.stderr is not None:  # None in a windowed (no-console) exe
        sys.stderr.write(text)
    try:
        p = _log_path()
        p.parent.mkdir(parents=True, exist_ok=True)
        with open(p, "a", encoding="utf-8") as f:
            f.write(f"\n[{datetime.datetime.now().isoformat(timespec='seconds')}]\n{text}")
    except OSError:
        pass
    return text


def show_error(title: str, message: str):
    try:
        from PyQt6.QtWidgets import QApplication, QMessageBox
        if isinstance(QApplication.instance(), QApplication):  # widgets need a QApplication, not QCoreApplication
            from .widgets import plain
            QMessageBox.critical(QApplication.activeWindow(), title, plain(message))
    except Exception:  # noqa: BLE001 - the error dialog itself must never raise
        pass


def install_exception_hooks():
    def excepthook(exc_type, exc, tb):
        if issubclass(exc_type, KeyboardInterrupt):
            sys.__excepthook__(exc_type, exc, tb)
            return
        log_exception(exc_type, exc, tb)
        show_error("Unexpected error",
                   f"{exc_type.__name__}: {exc}\n\nThe app is still running. Details were written to {_log_path()}")

    def thread_hook(args):
        log_exception(args.exc_type, args.exc_value, args.exc_traceback)

    sys.excepthook = excepthook
    threading.excepthook = thread_hook
