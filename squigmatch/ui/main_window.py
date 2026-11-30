"""SquigMatch main window: an IEM tab and a headphone tab, each a full Workspace."""
from __future__ import annotations

from PyQt6.QtCore import Qt
from PyQt6.QtWidgets import QApplication, QHBoxLayout, QMainWindow, QPushButton, QTabWidget, QWidget

from .. import __version__, audio, devices, library, squig, updates
from . import style, ui_settings
from .settings_window import SettingsWindow
from .tasks import TaskRunner
from .workspace import Workspace


class MainWindow(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle(f"SquigMatch {__version__}")
        self.resize(1720, 1040)
        style.apply(QApplication.instance(), ui_settings.load_theme())   # before any widget is built

        self.audio = audio.AudioEngine()               # one sound device, shared by both tabs
        self.devices = devices.load_devices()
        self.library = library.Library(squig.CONFIG_DIR / "library.json")

        self.tabs = QTabWidget()
        self.tabs.setObjectName("root")
        self.tabs.setAttribute(Qt.WidgetAttribute.WA_StyledBackground, True)  # paint the theme's window colour
        self.setCentralWidget(self.tabs)
        self.workspaces: dict[str, Workspace] = {}
        for kind, title in ((squig.KIND_IEM, "IEMs"), (squig.KIND_HEADPHONE, "Headphones")):
            ws = Workspace(kind, self.audio, self.devices, self.library, is_current=lambda k=kind: self.current_kind() == k)
            self.workspaces[kind] = ws
            self.tabs.addTab(ws, title)
        self.tabs.currentChanged.connect(self._on_tab_changed)
        self.workspaces[squig.KIND_IEM].ensure_index()  # headphones index on first visit

        defaults = ui_settings.load_defaults()
        for ws in self.workspaces.values():
            ws.apply_defaults(defaults)
        self.tabs.setCurrentIndex(0 if defaults["tab"] == squig.KIND_IEM else 1)

        self.pending_update = None
        self.update_runner = TaskRunner(self)
        self._build_corner()
        if ui_settings.check_updates_on_start():
            self._check_for_update()

    # ------------------------------------------------------------------ tabs and the top-right corner
    def current_kind(self) -> str:
        ws = self.tabs.currentWidget() if hasattr(self, "tabs") else None
        return ws.kind if isinstance(ws, Workspace) else squig.KIND_IEM

    def _on_tab_changed(self, _idx):
        ws = self.tabs.currentWidget()
        if isinstance(ws, Workspace):
            ws.ensure_index()
            ws.activate()

    def _build_corner(self):
        box = QWidget()
        row = QHBoxLayout(box)
        row.setContentsMargins(0, 8, 12, 0)
        row.setSpacing(8)
        self.update_btn = QPushButton("")
        self.update_btn.setObjectName("tinted")
        self.update_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.update_btn.setToolTip("A new version is available. Open Settings to update.")
        self.update_btn.setVisible(False)
        self.update_btn.clicked.connect(self.open_settings)
        row.addWidget(self.update_btn)
        self.settings_btn = QPushButton("⚙ Settings")
        self.settings_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.settings_btn.clicked.connect(self.open_settings)
        row.addWidget(self.settings_btn)
        self.tabs.setCornerWidget(box, Qt.Corner.TopRightCorner)

    def open_settings(self):
        dlg = SettingsWindow(self.devices, self.tabs.currentWidget(), pending_update=self.pending_update, parent=self)
        dlg.update_found.connect(self._set_pending_update)
        dlg.exec()
        dlg.deleteLater()

    # ------------------------------------------------------------------ updates (checked in the background)
    def _check_for_update(self):
        channel = ui_settings.load_update_channel()
        asset = updates.running_asset_name()
        self.update_runner.start("update", lambda _report, _stop: updates.check_for_update(channel, asset),
                                 self._set_pending_update, lambda _msg: None)

    def _set_pending_update(self, found):
        if not found:
            return
        self.pending_update = found
        self.update_btn.setText(f"Update to {found[0]}")
        self.update_btn.setVisible(True)

    # ------------------------------------------------------------------ window
    def showEvent(self, event):
        super().showEvent(event)
        style.dark_title_bar(self)

    def closeEvent(self, event):
        self.update_runner.shutdown(timeout_ms=16000)
        for ws in self.workspaces.values():
            ws.shutdown()
        try:
            self.audio.stop()
        finally:
            super().closeEvent(event)
