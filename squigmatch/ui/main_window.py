"""SquigMatch main window: an IEM tab and a headphone tab, each a full Workspace."""
from __future__ import annotations

from PyQt6.QtWidgets import QMainWindow, QTabWidget

from .. import __version__, audio, devices, library, squig
from .workspace import Workspace

STYLE = """
QMainWindow, QDialog, QWidget { background-color: #0f172a; color: #f1f5f9; font-family: 'Segoe UI', sans-serif; font-size: 12px; }
QGroupBox { border: 1px solid #334155; border-radius: 6px; margin-top: 8px; padding-top: 10px; font-weight: bold; color: #38bdf8; }
QGroupBox::title { subcontrol-origin: margin; left: 10px; padding: 0 5px; }
QLineEdit, QComboBox, QSpinBox, QDoubleSpinBox, QPlainTextEdit, QListWidget {
    background-color: #1e293b; border: 1px solid #475569; border-radius: 4px; padding: 3px 6px; color: #f8fafc; }
QComboBox QAbstractItemView { background-color: #1e293b; color: #f8fafc; selection-background-color: #2563eb; }
QPushButton { background-color: #2563eb; color: #ffffff; border: none; border-radius: 4px; padding: 5px 10px; font-weight: 600; }
QPushButton:hover { background-color: #3b82f6; }
QPushButton:disabled { background-color: #1e293b; color: #64748b; }
QPushButton#start { background-color: #059669; font-size: 13px; padding: 7px 14px; }
QPushButton#start:hover { background-color: #10b981; }
QPushButton#stop { background-color: #dc2626; font-size: 13px; padding: 7px 14px; }
QPushButton#secondary { background-color: #334155; }
QPushButton#secondary:hover { background-color: #475569; }
QPushButton#active { background-color: #059669; }
QPushButton#placebo { background-color: #86198f; }
QPushButton#placebo:hover { background-color: #a21caf; }
QToolButton { background-color: #334155; color: #f1f5f9; border: none; border-radius: 4px; padding: 4px 8px; font-weight: 600; }
QToolButton:hover { background-color: #475569; }
QToolButton:disabled { color: #64748b; }
QTableWidget, QTableView { background-color: #1e293b; gridline-color: #334155; border: 1px solid #334155;
    selection-background-color: #1d4ed8; }
QHeaderView::section { background-color: #0f172a; color: #94a3b8; padding: 4px; border: 1px solid #334155; font-weight: bold; }
QProgressBar { border: 1px solid #334155; border-radius: 4px; text-align: center; background-color: #1e293b; color: #f8fafc; }
QProgressBar::chunk { background-color: #0284c7; }
QTabWidget::pane { border: 1px solid #334155; }
QTabBar::tab { background: #1e293b; color: #cbd5e1; padding: 7px 18px; border: 1px solid #334155; border-bottom: none;
    border-top-left-radius: 6px; border-top-right-radius: 6px; margin-right: 2px; font-weight: 600; }
QTabBar::tab:selected { background: #0f172a; color: #38bdf8; }
"""


class MainWindow(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle(f"SquigMatch {__version__} — IEM & headphone frequency-response matcher")
        self.resize(1680, 1000)
        self.setStyleSheet(STYLE)

        self.audio = audio.AudioEngine()               # one sound device, shared by both tabs
        self.devices = devices.load_devices()
        self.library = library.Library(squig.CONFIG_DIR / "library.json")

        self.tabs = QTabWidget()
        self.tabs.setDocumentMode(True)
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

    def closeEvent(self, event):
        for ws in self.workspaces.values():
            ws.shutdown()
        try:
            self.audio.stop()
        finally:
            super().closeEvent(event)
