"""GUI entry point."""
from __future__ import annotations

import sys

from .errors import install_exception_hooks


def main() -> int:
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
    win.show()
    return app.exec()
