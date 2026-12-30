"""SquigMatch main window: an IEM tab and a headphone tab, each a full Workspace."""
from __future__ import annotations

import os

from PyQt6.QtCore import QEvent, QTimer, Qt
from PyQt6.QtWidgets import QApplication, QHBoxLayout, QMainWindow, QMessageBox, QPushButton, QTabBar, QTabWidget, QVBoxLayout, QWidget

from .. import __version__, audio, devices, library, squig, updates
from ..hwpeq import catalogue
from . import style, ui_settings
from .compare_tab import CompareTab
from .device_tab import DeviceTab
from .eq_editor import EqEditor
from .preset_window import PresetWindow
from .settings_window import SettingsWindow
from .tasks import TaskRunner
from .widgets import plain
from .workspace import Workspace


def _quiet_update_check(channel, asset):
    """The start-up update check: offline, rate-limited (GitHub's 403) or any other failure just means no update
    button. It is not an error, so it is kept out of error.log."""
    try:
        return updates.check_for_update(channel, asset)
    except Exception:  # noqa: BLE001 - a background check must never be reported as a fault
        return None


_exit_cleanup_registered = False


def destroy_windows() -> None:
    """Close and delete every top-level widget while Qt is still fully alive. Qt can crash the
    process at interpreter exit if widgets are still around when the QApplication is torn down."""
    from .tasks import end_all_tasks
    end_all_tasks()
    app = QApplication.instance()
    if app is None:
        return
    try:
        widgets = QApplication.topLevelWidgets()
    except RuntimeError:   # the application is already being torn down (second call, from atexit)
        return
    for w in widgets:
        try:
            w.close()
            w.deleteLater()
        except RuntimeError:  # already deleted on the C++ side
            pass
    app.processEvents()
    from .tasks import end_all_tasks
    end_all_tasks()   # anything started while the windows were closing


class _PillTabBar(QTabBar):
    """The root tab bar. In Glass it is a frosted strip, and a strip around pills is a pill: its corner radius is half its
    height (kept as it resizes). In Flat no rule draws it, so the radius changes nothing."""

    def __init__(self):
        super().__init__()
        self._radius = -1

    def resizeEvent(self, event):
        super().resizeEvent(event)
        r = self.height() // 2
        if r != self._radius and self.height() > 0:
            self._radius = r
            self.setStyleSheet(f"QTabBar#glassStrip {{ border-radius: {r}px; }}")


class MainWindow(QMainWindow):
    def __init__(self, progress=None):
        """`progress(step)` (optional) is told as each part of start-up begins, for the loading window."""
        super().__init__()
        global _exit_cleanup_registered
        if not _exit_cleanup_registered:   # also covers scripts and tests that just fall off the end
            import atexit
            atexit.register(destroy_windows)
            _exit_cleanup_registered = True
        progress = progress or (lambda _step: None)
        self.setWindowTitle(f"SquigMatch {__version__}")
        self.resize(1720, 1040)
        style.apply(QApplication.instance(), ui_settings.active_theme(), ui_settings.load_style())   # before any widget is built
        from . import glass_paint
        glass_paint.install_app_backdrops(QApplication.instance())   # Glass: a painted backdrop behind every window
        glass_paint.install_backdrop(self)
        progress("settings")

        self.audio = audio.AudioEngine()               # one sound device, shared by both tabs
        self.devices = devices.load_devices()
        self._closing = False
        self._start_notices: list | None = []          # None once they have been shown
        self.library = library.Library(squig.CONFIG_DIR / "library.json")
        if self.library.problem:
            self._notice("Saved lists", self.library.problem)

        self.tabs = QTabWidget()
        self.tabs.setObjectName("root")
        self.tabs.setTabBar(_PillTabBar())
        self.tabs.tabBar().setDrawBase(False)
        self.tabs.tabBar().setObjectName("glassStrip")     # Glass: the tab bar is a frosted pill (no rule in Flat)
        self.tabs.setAttribute(Qt.WidgetAttribute.WA_StyledBackground, True)  # paint the theme's window colour
        holder = QWidget()                                # a little air above the Glass tab pill
        column = QVBoxLayout(holder)
        column.setContentsMargins(0, 3, 0, 0)
        column.setSpacing(0)
        column.addWidget(self.tabs)
        self.setCentralWidget(holder)
        self.workspaces: dict[str, Workspace] = {}
        progress("workspaces")
        for kind, title in ((squig.KIND_IEM, "IEMs"), (squig.KIND_HEADPHONE, "Headphones")):
            ws = Workspace(kind, self.audio, self.devices, self.library, is_current=lambda k=kind: self.current_kind() == k)
            self.workspaces[kind] = ws
            self.tabs.addTab(ws, title)
        self.compare_tab = CompareTab(self.workspaces, show_workspace=self.show_workspace_tab)
        self._said_unread = False
        self.compare_tab.settings_unread.connect(self._say_unread)
        self.tabs.addTab(self.compare_tab, "Compare")
        self._last_kind = squig.KIND_IEM            # the workspace the EQ editor's "Show pair" reads
        progress("editor")
        self.eq_editor = EqEditor(self.audio, self.workspaces, pair_source=lambda: self.workspaces[self._last_kind])
        self.tabs.addTab(self.eq_editor, "EQ editor")
        if self.eq_editor.unread:
            self._say_unread()
        self.device_tab = DeviceTab(self.eq_editor, self.workspaces, open_editor=self.show_editor_tab)
        self.tabs.addTab(self.device_tab, "Device EQ")
        for ws in self.workspaces.values():
            ws.fit_finished.connect(self.device_tab.refresh_quick_load)
            ws.send_to_device = self._send_fit_to_device
        self.device_tab.connected_changed.connect(
            lambda info: [ws.set_connected_device(info) for ws in self.workspaces.values()])
        QTimer.singleShot(0, self._startup_scan)
        self.presets_window: PresetWindow | None = None   # created on first use
        self.eq_editor.presets_requested.connect(self.open_presets)
        self.eq_editor.presets_changed.connect(self._presets_changed)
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
            # The signed device list, at most once a day. The Device EQ tab re-scans every 2 s while it shows, so a
            # new list is picked up by its next poll; nothing to call here.
            self.update_runner.start("devices", lambda _report, _stop: catalogue.refresh(force=False),
                                     lambda _status: None, lambda _msg: None)

    def _say_unread(self):
        """Once: ui.json couldn't be read, and nothing will be saved over it."""
        if self._said_unread:
            return
        self._said_unread = True
        self._notice("Settings", "SquigMatch could not read your settings (ui.json): another program may be using the "
                     "file. Your saved settings are safe: nothing will be saved over them while they can't be read.")

    def _notice(self, title: str, text: str):
        """A message for the user; one from the start-up waits for show_start_notices()."""
        if self._start_notices is None:
            QTimer.singleShot(0, lambda: self._closing or QMessageBox.warning(self, title, plain(text)))
        else:
            self._start_notices.append((title, text))

    # ------------------------------------------------------------------ tabs and the top-right corner
    def current_kind(self) -> str | None:
        """The kind of the visible workspace; None when another tab (the EQ editor) is showing."""
        ws = self.tabs.currentWidget() if hasattr(self, "tabs") else None
        return ws.kind if isinstance(ws, Workspace) else None

    def _on_tab_changed(self, _idx):
        ws = self.tabs.currentWidget()
        if isinstance(ws, Workspace):
            self._last_kind = ws.kind
            ws.ensure_index()
            ws.activate()
        self.eq_editor.set_active(ws is self.eq_editor)   # while its tab shows, the editor's EQ is what plays

    def _build_corner(self):
        box = QWidget()
        self._corner_box = box
        row = QHBoxLayout(box)
        row.setContentsMargins(0, 0, 12, 0)
        row.setSpacing(8)
        self.update_btn = QPushButton("")
        self.update_btn.setObjectName("tinted")
        self.update_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.update_btn.setToolTip("A new version is available. Open Settings to update.")
        self.update_btn.setVisible(False)
        self.update_btn.clicked.connect(self.open_settings)
        row.addWidget(self.update_btn)
        self.presets_btn = QPushButton("Presets")
        self.presets_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.presets_btn.setToolTip("Preset library: saved EQs, favourites and EQs found online")
        self.presets_btn.clicked.connect(self.open_presets)
        row.addWidget(self.presets_btn)
        self.settings_btn = QPushButton("⚙ Settings")
        self.settings_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.settings_btn.clicked.connect(self.open_settings)
        row.addWidget(self.settings_btn)
        # Presets and Settings sit over the right end of the tab row instead of in a corner widget: a corner widget takes
        # room from the tab bar's centring, which then centres on what is left, not on the window.
        box.setParent(self.tabs)
        box.installEventFilter(self)
        self.tabs.installEventFilter(self)
        self._place_corner()

    def _place_corner(self):
        box = self._corner_box
        w = box.sizeHint().width()
        box.setGeometry(self.tabs.width() - w, 0, w, self.tabs.tabBar().sizeHint().height())
        box.raise_()
        box.show()

    def eventFilter(self, obj, event):
        if (obj is getattr(self, "_corner_box", None) and event.type() == QEvent.Type.LayoutRequest) or \
                (obj is getattr(self, "tabs", None) and event.type() in (QEvent.Type.Resize, QEvent.Type.Show)):
            self._place_corner()
        return super().eventFilter(obj, event)

    def open_settings(self):
        # profiles load into and save from a workspace: the visible one, or the last one on the EQ editor tab
        ws = self.tabs.currentWidget() if isinstance(self.tabs.currentWidget(), Workspace) else self.workspaces[self._last_kind]
        dlg = SettingsWindow(self.devices, ws, pending_update=self.pending_update, parent=self)
        dlg.update_found.connect(self._set_pending_update)
        dlg.exec()
        dlg.deleteLater()

    # ------------------------------------------------------------------ preset library
    def open_presets(self):
        if self.presets_window is None:
            self.presets_window = PresetWindow(self.eq_editor, self.show_editor_tab, parent=self,
                                               send_to_dac=self.send_to_dac)
            self.presets_window.presets_changed.connect(self.device_tab.refresh_quick_load)
        self.presets_window.present()

    def send_to_dac(self):
        """Preset library > Send to DAC: the preset is already in the editor; show Device EQ and start the write."""
        self.tabs.setCurrentWidget(self.device_tab)
        self.raise_()
        self.activateWindow()
        self.device_tab.send_editor_eq()

    def _startup_scan(self, retry: bool = True) -> None:
        """One quiet look for a connected EQ device (off the UI thread), so Fit EQ knows it without opening Device EQ."""
        if not self.device_tab.entries and not os.environ.get("SQUIGMATCH_NO_DEVICE_SCAN"):   # set by the tests
            # A menu or dialog open at that moment drops the result: look once more in 3 s (never more than once).
            again = (lambda: QTimer.singleShot(3000, lambda: self._startup_scan(False))) if retry else None
            self.device_tab._scan(quiet=True, dropped=again)

    def _send_fit_to_device(self, kind: str, slot_id: int | None = None) -> None:
        self.tabs.setCurrentWidget(self.device_tab)
        self.device_tab.write_fit(kind, slot_id=slot_id)

    def show_workspace_tab(self, kind):
        """Compare's hand-offs: show the IEMs or Headphones workspace."""
        self.tabs.setCurrentWidget(self.workspaces[kind])
        self.raise_()
        self.activateWindow()

    def show_editor_tab(self):
        self.tabs.setCurrentWidget(self.eq_editor)
        self.raise_()
        self.activateWindow()

    def _presets_changed(self):
        if self.presets_window is not None:
            self.presets_window.reload()
        self.device_tab.refresh_quick_load()

    # ------------------------------------------------------------------ updates (checked in the background)
    def _check_for_update(self):
        channel = ui_settings.load_update_channel()
        asset = updates.running_asset_name()
        self.update_runner.start("update", lambda _report, _stop: _quiet_update_check(channel, asset),
                                 self._set_pending_update, lambda _msg: None)

    def _set_pending_update(self, found):
        if not found:
            return
        self.pending_update = found
        self.update_btn.setText(f"Update to {found[0]}")
        self.update_btn.setVisible(True)

    # ------------------------------------------------------------------ window
    def show_start_notices(self):
        """What went wrong while starting, once the window is up and the loading window (always on top) has gone."""
        notices, self._start_notices = self._start_notices or [], None
        for title, text in notices:
            if self._closing:        # a message now would keep the app running without a window
                return
            QMessageBox.warning(self, title, plain(text))

    def showEvent(self, event):
        super().showEvent(event)
        style.dark_title_bar(self)

    def closeEvent(self, event):
        self._closing = True
        self.eq_editor.save_now()   # first: nothing below may delay or prevent saving the user's edits
        # Startup checks may still be waiting on the network. TaskRunner retains unfinished
        # threads for exit cleanup, so don't block the window for the HTTP timeout.
        self.update_runner.shutdown(timeout_ms=250)
        if self.presets_window is not None:
            self.presets_window.shutdown()
        for ws in self.workspaces.values():
            ws.shutdown()
        self.device_tab.shutdown()
        self.compare_tab.shutdown()
        self.eq_editor.save_now()
        try:
            self.audio.stop()
        finally:
            super().closeEvent(event)
