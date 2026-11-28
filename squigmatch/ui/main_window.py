"""SquigMatch main window: an IEM tab and a headphone tab, each a full Workspace."""
from __future__ import annotations

from PyQt6.QtWidgets import QApplication, QMainWindow, QTabWidget

from .. import __version__, audio, devices, library, squig
from . import style
from .workspace import Workspace

class MainWindow(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle(f"SquigMatch {__version__}")
        self.resize(1720, 1040)
        style.apply(QApplication.instance())

        self.audio = audio.AudioEngine()               # one sound device, shared by both tabs
        self.devices = devices.load_devices()
        self.library = library.Library(squig.CONFIG_DIR / "library.json")

        self.tabs = QTabWidget()
        self.setCentralWidget(self.tabs)
        self.workspaces: dict[str, Workspace] = {}
        for kind, title in ((squig.KIND_IEM, "IEMs"), (squig.KIND_HEADPHONE, "Headphones")):
            ws = Workspace(kind, self.audio, self.devices, self.library, is_current=lambda k=kind: self.current_kind() == k)
            self.workspaces[kind] = ws
            self.tabs.addTab(ws, title)
        self.tabs.currentChanged.connect(self._on_tab_changed)
        self.workspaces[squig.KIND_IEM].ensure_index()  # headphones index on first visit

    def current_kind(self) -> str:
        ws = self.tabs.currentWidget() if hasattr(self, "tabs") else None
        return ws.kind if isinstance(ws, Workspace) else squig.KIND_IEM

    def _on_tab_changed(self, _idx):
        ws = self.tabs.currentWidget()
        if isinstance(ws, Workspace):
            ws.ensure_index()
            ws.activate()

    def showEvent(self, event):
        super().showEvent(event)
        style.dark_title_bar(self)

    def closeEvent(self, event):
        for ws in self.workspaces.values():
            ws.shutdown()
        try:
            self.audio.stop()
        finally:
            super().closeEvent(event)
