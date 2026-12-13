"""The Settings window: appearance, start-up defaults, profiles, and about & updates.

Opened from the gear button in the main window. Everything is saved to ui.json as it changes. Themes and
start-up defaults are read at start-up, so changing them asks for (or waits for) a restart.
"""
from __future__ import annotations

import os
import sys
import webbrowser

from PyQt6.QtCore import QProcess, Qt, pyqtSignal
from PyQt6.QtWidgets import (
    QApplication, QComboBox, QDialog, QGridLayout, QHBoxLayout, QInputDialog, QListWidget, QListWidgetItem, QMessageBox,
    QProgressBar, QPushButton, QScrollArea, QSpinBox, QVBoxLayout, QWidget,
)

from .. import __version__, apo_outputs, export, updates
from ..hwpeq import catalogue
from . import glass_spec, style, ui_settings
from .rig_converter import ConverterCard
from .tasks import TaskRunner
from .widgets import Card, Segmented, Switch, label, separator
from .workspace import MAX_BANDS, current_assignments, find_apo_config_dir, write_assignments

CHANNEL_LABELS = ("Stable", "Beta")
CHANNEL_KEYS = ("stable", "beta")


def devices_line(status: dict) -> str:
    """The "Supported devices" line from catalogue.status()."""
    if status.get("version"):
        text = f"Supported devices: list v{status['version']}"
        if status.get("checked"):
            text += f" (downloaded {str(status['checked'])[:10]})"
    else:
        text = "Supported devices: built-in list"
    if status.get("error"):
        text += f". {status['error']}"
    return text


def restart_app(main_window=None) -> None:
    """Start this same SquigMatch again, then close this copy (used after a theme change)."""
    program, args = updates.relaunch_command()
    os.environ.update(updates.independent_env())  # startDetached passes this process's environment on
    QProcess.startDetached(program, args)
    if main_window is not None:
        main_window.close()
    QApplication.quit()


class SettingsWindow(QDialog):
    """Modal. `workspace` is the tab that profiles load into and save from; `pending_update` is an update the
    main window already found (shown at once, so the user does not need to press Check now)."""

    update_found = pyqtSignal(object)

    def __init__(self, devices, workspace, pending_update=None, parent=None):
        super().__init__(parent)
        self.setWindowTitle("SquigMatch Settings")
        self.setModal(True)
        self.resize(680, 860)
        self.devices = list(devices)
        self.workspace = workspace
        self.runner = TaskRunner(self)
        self._busy = False              # a check or a download is running (buttons are disabled)
        self._downloading = False       # only a download keeps the window from closing
        self._update = pending_update

        outer = QVBoxLayout(self)
        outer.setContentsMargins(16, 14, 16, 14)
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        scroll.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        column = QWidget()
        col = QVBoxLayout(column)
        col.setContentsMargins(0, 0, 8, 0)
        col.setSpacing(12)
        col.addWidget(self._build_appearance())
        col.addWidget(self._build_defaults())
        col.addWidget(ConverterCard())          # rig converter: load / build / remove (ui/rig_converter.py)
        col.addWidget(self._build_profiles())
        col.addWidget(self._build_apo_outputs())
        col.addWidget(self._build_about())
        col.addStretch(1)
        scroll.setWidget(column)
        outer.addWidget(scroll, stretch=1)
        close = QHBoxLayout()
        close.addStretch(1)
        done = QPushButton("Done")
        done.setObjectName("primary")
        done.clicked.connect(self.close)
        close.addWidget(done)
        outer.addLayout(close)

        if pending_update:
            self._show_update(pending_update)

    # ------------------------------------------------------------------ sections
    def _build_appearance(self):
        card = Card("Appearance")
        self.theme_seg = Segmented([style.THEME_LABELS[t] for t in style.THEMES])
        self.theme_seg.set_current(style.THEMES.index(ui_settings.load_theme()))
        self.theme_seg.clicked.connect(self._on_theme)
        card.add(self.theme_seg)
        style_row = QHBoxLayout()
        style_row.addWidget(label("Style", "secondary"))
        self.style_seg = Segmented(["Flat", "Glass"])
        self.style_seg.set_current(style.MATERIALS.index(ui_settings.load_style()))
        if glass_spec.glass_values() is None:
            glass_btn = self.style_seg.buttons[1]
            glass_btn.setEnabled(False)
            glass_btn.setToolTip("styles.json is missing or damaged")
        self.style_seg.clicked.connect(self._on_style)
        style_row.addWidget(self.style_seg, stretch=1)
        card.add(style_row)
        row = QHBoxLayout()
        row.addWidget(label("Colour theme", "secondary"))
        self.colour_theme_lbl = label(self._colour_theme_name(), "caption")
        row.addWidget(self.colour_theme_lbl, stretch=1)
        self.themes_btn = QPushButton("Themes...")
        self.themes_btn.setToolTip("Presets (Colourful, Ocean, Forest...) and your own colour themes: save, load, edit")
        self.themes_btn.clicked.connect(self._open_themes)
        row.addWidget(self.themes_btn)
        card.add(row)
        return card

    @staticmethod
    def _colour_theme_name() -> str:
        theme_id = ui_settings.load_theme_id()
        spec = ui_settings.find_theme(theme_id) if theme_id else None
        return spec["name"] if spec and not spec.get("legacy") else "Standard"

    def _build_defaults(self):
        card = Card("Start-up defaults", "used the next time SquigMatch starts")
        d = ui_settings.load_defaults()
        g = QGridLayout()
        g.setHorizontalSpacing(10)
        g.setVerticalSpacing(8)

        g.addWidget(label("Open tab", "secondary"), 0, 0)
        self.def_tab = Segmented(["IEMs", "Headphones"])
        self.def_tab.set_current(0 if d["tab"] == "iem" else 1)
        self.def_tab.clicked.connect(lambda _i: self._save_defaults())
        g.addWidget(self.def_tab, 0, 1)

        g.addWidget(label("Device", "secondary"), 1, 0)
        self.def_device = QComboBox()
        self.def_device.addItem("First in the list", "")
        for dev in self.devices:
            self.def_device.addItem(dev.name, dev.name)
        i = self.def_device.findData(d["device"])
        self.def_device.setCurrentIndex(i if i >= 0 else 0)
        self.def_device.currentIndexChanged.connect(lambda _i: self._save_defaults())
        g.addWidget(self.def_device, 1, 1)

        g.addWidget(label("Bands", "secondary"), 2, 0)
        self.def_bands = QSpinBox()
        self.def_bands.setRange(1, MAX_BANDS)
        self.def_bands.setValue(d["bands"])
        self.def_bands.setFixedWidth(70)
        self.def_bands.valueChanged.connect(lambda _v: self._save_defaults())
        g.addWidget(self.def_bands, 2, 1, alignment=Qt.AlignmentFlag.AlignLeft)
        g.setColumnStretch(1, 1)
        card.add(g)

        switches = QGridLayout()
        switches.setHorizontalSpacing(14)
        switches.setVerticalSpacing(6)
        self.def_max_out = Switch("Max out")
        self.def_max_out.setChecked(d["max_out"])
        self.def_shelves = Switch("Shelf filters")
        self.def_shelves.setChecked(d["shelves"])
        self.def_smooth = Switch("Smooth first")
        self.def_smooth.setChecked(d["smooth"])
        for chk in (self.def_max_out, self.def_shelves, self.def_smooth):
            chk.toggled.connect(lambda _on: self._save_defaults())
        switches.addWidget(self.def_max_out, 0, 0)
        switches.addWidget(self.def_shelves, 0, 1)
        switches.addWidget(self.def_smooth, 1, 0)
        card.add(switches)
        return card

    def _build_profiles(self):
        card = Card("Profiles", "saved fit settings and target preferences for the open tab")
        row = QHBoxLayout()
        row.setSpacing(12)
        self.profile_list = QListWidget()
        self.profile_list.setMinimumHeight(150)
        row.addWidget(self.profile_list, stretch=1)
        buttons = QVBoxLayout()
        buttons.setSpacing(6)
        for text, slot in (("Save current…", self._save_profile), ("Load", self._load_profile),
                           ("Rename…", self._rename_profile), ("Delete", self._delete_profile)):
            b = QPushButton(text)
            b.clicked.connect(slot)
            buttons.addWidget(b)
        buttons.addStretch(1)
        row.addLayout(buttons)
        card.add(row)
        self.profile_status = label("", "caption", wrap=True)
        card.add(self.profile_status)
        self._refresh_profiles()
        return card

    def _build_apo_outputs(self):
        card = Card("Equalizer APO outputs", "which profile each output device uses (set when you push a profile)")
        self.apo_box = QVBoxLayout()
        self.apo_box.setSpacing(6)
        card.add(self.apo_box)
        self.apo_status = label("", "caption", wrap=True)
        card.add(self.apo_status)
        self._refresh_apo()
        return card

    def _apo_state(self):
        cfg_dir = find_apo_config_dir()
        if cfg_dir is None:
            return None, None, None
        main_cfg = cfg_dir / export.APO_MAIN_CONFIG
        try:
            text = export.decode_config(main_cfg.read_bytes())[0] if main_cfg.exists() else ""
        except OSError:
            text = ""
        return cfg_dir, current_assignments(text), apo_outputs.list_outputs()

    def _refresh_apo(self) -> None:
        while self.apo_box.count():
            w = self.apo_box.takeAt(0).widget()
            if w is not None:
                w.deleteLater()
        cfg_dir, a, outputs = self._apo_state()
        if cfg_dir is None:
            self.apo_box.addWidget(label("Equalizer APO's config folder was not found.", "secondary"))
            return
        known = {o.guid: o for o in outputs}
        rows = [(None, "All outputs" if not a["outputs"] else "All other outputs", a["default"])]
        for o in apo_outputs.pickable(outputs, a):
            rows.append((o.guid, o.label + ("" if o.active else " (not connected)"), None))
        for guid, entry in a["outputs"].items():
            if guid not in known:
                rows.append((guid, entry["label"] + " (not connected)", None))
        for guid, name, default_file in rows:
            if guid is None:
                value = default_file or "none"
                removable = default_file is not None
            elif guid in a["outputs"]:
                value, removable = a["outputs"][guid]["file"], True
            elif guid in known and known[guid].apo_installed is False:
                value, removable = "Equalizer APO isn't installed on it", False
            else:
                value = "uses the all-outputs profile" if a["default"] else "none"
                removable = False
            row = QWidget()
            h = QHBoxLayout(row)
            h.setContentsMargins(0, 0, 0, 0)
            h.addWidget(label(name, "secondary"), stretch=1)
            h.addWidget(label(value, "caption"))
            btn = QPushButton("Remove")
            btn.setEnabled(removable)
            btn.clicked.connect(lambda _c=False, g=guid: self._remove_apo(g))
            h.addWidget(btn)
            self.apo_box.addWidget(row)

    def _remove_apo(self, guid) -> None:
        cfg_dir, a, outputs = self._apo_state()
        if cfg_dir is None:
            return
        new = apo_outputs.remove_assignment(a, guid)
        try:
            ok = write_assignments(self, self.apo_status.setText, new, cfg_dir, outputs)
        except UnicodeEncodeError:
            ok = False
            self.apo_status.setText("config.txt's encoding can't hold the remaining profile names; nothing changed.")
        except OSError as e:
            ok = False
            self.apo_status.setText(f"Could not update config.txt: {e}")
        if ok:
            self.apo_status.setText("Removed. Equalizer APO's config.txt was updated.")
        self._refresh_apo()

    def _build_about(self):
        card = Card("About & updates")
        head = QHBoxLayout()
        head.addWidget(label(f"SquigMatch {__version__}", "cardTitle"))
        head.addStretch(1)
        link = label('MIT licence · <a href="https://github.com/3nz0fred/squigmatch">GitHub</a>', "caption")
        link.setOpenExternalLinks(True)
        head.addWidget(link)
        card.add(head)
        card.add(separator())

        ch = QHBoxLayout()
        ch.addWidget(label("Update channel", "secondary"))
        self.channel_seg = Segmented(list(CHANNEL_LABELS))
        self.channel_seg.set_current(CHANNEL_KEYS.index(ui_settings.load_update_channel()))
        self.channel_seg.clicked.connect(lambda i: ui_settings.set_setting("update_channel", CHANNEL_KEYS[i]))
        ch.addWidget(self.channel_seg, stretch=1)
        card.add(ch)

        self.start_chk = Switch("Check for updates on start")
        self.start_chk.setChecked(ui_settings.check_updates_on_start())
        self.start_chk.toggled.connect(lambda on: ui_settings.set_setting("check_updates", bool(on)))
        card.add(self.start_chk)

        self.update_box = QWidget()
        ub = QHBoxLayout(self.update_box)
        ub.setContentsMargins(0, 0, 0, 0)
        self.update_lbl = label("", "secondary", wrap=True)
        ub.addWidget(self.update_lbl, stretch=1)
        self.update_btn = QPushButton("Update now")
        self.update_btn.setObjectName("primary")
        self.update_btn.clicked.connect(self._update_now)
        ub.addWidget(self.update_btn)
        self.update_box.setVisible(False)
        card.add(self.update_box)

        self.progress = QProgressBar()
        self.progress.setVisible(False)
        card.add(self.progress)

        check = QHBoxLayout()
        self.check_btn = QPushButton("Check now")
        self.check_btn.clicked.connect(self._check_now)
        check.addWidget(self.check_btn)
        self.check_lbl = label("", "caption", wrap=True)
        check.addWidget(self.check_lbl, stretch=1)
        card.add(check)

        devs = QHBoxLayout()
        self.devices_lbl = label(devices_line(catalogue.status()), "caption", wrap=True)
        devs.addWidget(self.devices_lbl, stretch=1)
        self.devices_btn = QPushButton("Check for new devices")
        self.devices_btn.clicked.connect(self._check_devices)
        devs.addWidget(self.devices_btn)
        card.add(devs)
        return card

    # ------------------------------------------------------------------ appearance
    def _ask_restart(self, what: str, title: str = "Theme saved") -> None:
        box = QMessageBox(self)
        box.setWindowTitle(title)
        box.setText(f"{what} shows when SquigMatch restarts.")
        now = box.addButton("Restart now", QMessageBox.ButtonRole.AcceptRole)
        box.addButton("Later", QMessageBox.ButtonRole.RejectRole)
        box.exec()
        if box.clickedButton() is now:
            restart_app(self.parent())

    def _apply_saved_look(self) -> None:
        """Switch the running app to the saved material, mode and colour theme (no restart)."""
        style.apply_look(QApplication.instance(), ui_settings.load_style(), ui_settings.load_theme(),
                         ui_settings.load_theme_id())
        self.colour_theme_lbl.setText(self._colour_theme_name())

    def _on_theme(self, index: int) -> None:
        name = style.THEMES[index]
        if name == ui_settings.load_theme():
            return
        ui_settings.set_setting("theme", name)
        self._apply_saved_look()

    def _on_style(self, index: int) -> None:
        name = style.MATERIALS[index]
        if name == ui_settings.load_style():
            return
        ui_settings.save_style(name)
        self._apply_saved_look()

    def _open_themes(self) -> None:
        from .theme_editor import ThemeEditor
        before = ui_settings.load_theme_id()
        editor = ThemeEditor(self, before)
        editor.chosen.connect(self._on_colour_theme)
        editor.exec()
        self._apply_saved_look()              # also covers a renamed or deleted theme that was the chosen one

    def _on_colour_theme(self, theme_id: str) -> None:
        self._apply_saved_look()

    # ------------------------------------------------------------------ defaults
    def _save_defaults(self) -> None:
        ui_settings.save_defaults({
            "tab": "iem" if self.def_tab.current() == 0 else "headphone",
            "device": self.def_device.currentData() or "",
            "bands": self.def_bands.value(),
            "max_out": self.def_max_out.isChecked(),
            "shelves": self.def_shelves.isChecked(),
            "smooth": self.def_smooth.isChecked(),
        })

    # ------------------------------------------------------------------ profiles
    def _profiles(self) -> dict:
        return ui_settings.load_profiles()

    def _refresh_profiles(self, select: str | None = None) -> None:
        self.profile_list.clear()
        profiles = self._profiles()
        for name in sorted(profiles, key=str.lower):
            snap = profiles[name]
            item = QListWidgetItem(f"{name}   ·   {snap.get('bands', '?')} bands · {snap.get('device', '')}")
            item.setData(Qt.ItemDataRole.UserRole, name)
            self.profile_list.addItem(item)
            if select == name:
                self.profile_list.setCurrentItem(item)
        if self.profile_list.count() and self.profile_list.currentRow() < 0:
            self.profile_list.setCurrentRow(0)

    def _selected_name(self) -> str | None:
        item = self.profile_list.currentItem()
        return item.data(Qt.ItemDataRole.UserRole) if item is not None else None

    def _say(self, text: str) -> None:
        self.profile_status.setText(text)

    def _save_profile(self) -> None:
        profiles = self._profiles()
        name, ok = QInputDialog.getText(self, "Save profile", "Name for these settings:", text=f"{self.workspace.noun_plural} profile")
        name = (name or "").strip()
        if not ok or not name:
            return
        if name in profiles:
            if QMessageBox.question(self, "Replace profile", f"Replace the profile “{name}”?") != QMessageBox.StandardButton.Yes:
                return
        profiles[name] = self.workspace.settings_snapshot()
        if ui_settings.save_profiles(profiles):
            self._refresh_profiles(select=name)
            self._say(f"Saved “{name}”.")
        else:
            self._say("Could not write ui.json; the profile was not saved.")

    def _load_profile(self) -> None:
        name = self._selected_name()
        if name is None:
            self._say("Choose a profile first.")
            return
        try:
            self.workspace.apply_snapshot(self._profiles()[name])
        except (KeyError, TypeError, ValueError) as e:
            QMessageBox.warning(self, "Profile could not be loaded", f"“{name}” is damaged ({e}).")
            return
        self._say(f"Loaded “{name}” into the {self.workspace.noun_plural} tab.")

    def _rename_profile(self) -> None:
        name = self._selected_name()
        if name is None:
            self._say("Choose a profile first.")
            return
        profiles = self._profiles()
        new, ok = QInputDialog.getText(self, "Rename profile", "New name:", text=name)
        new = (new or "").strip()
        if not ok or not new or new == name:
            return
        if new in profiles:
            QMessageBox.warning(self, "Rename profile", f"There is already a profile called “{new}”.")
            return
        renamed = {(new if k == name else k): v for k, v in profiles.items()}
        if ui_settings.save_profiles(renamed):
            self._refresh_profiles(select=new)
            self._say(f"Renamed to “{new}”.")

    def _delete_profile(self) -> None:
        name = self._selected_name()
        if name is None:
            self._say("Choose a profile first.")
            return
        if QMessageBox.question(self, "Delete profile", f"Delete the profile “{name}”? This cannot be undone.") \
                != QMessageBox.StandardButton.Yes:
            return
        profiles = self._profiles()
        profiles.pop(name, None)
        if ui_settings.save_profiles(profiles):
            self._refresh_profiles()
            self._say(f"Deleted “{name}”.")

    # ------------------------------------------------------------------ updates
    def _set_busy(self, busy: bool) -> None:
        self._busy = busy
        self.check_btn.setEnabled(not busy)
        self.update_btn.setEnabled(not busy)

    def _check_now(self) -> None:
        if self._busy:
            return
        self._set_busy(True)
        self.check_lbl.setText("Checking…")
        channel = ui_settings.load_update_channel()
        asset = updates.running_asset_name()
        self.runner.start("update", lambda _report, _stop: updates.check_for_update(channel, asset),
                          self._on_checked, self._on_check_failed)

    def _on_checked(self, found) -> None:
        self._set_busy(False)
        if found is None:
            self._update = None
            self.update_box.setVisible(False)
            self.check_lbl.setText(f"SquigMatch {__version__} is the newest {CHANNEL_LABELS[self.channel_seg.current()].lower()} version.")
            return
        self._show_update(found)
        self.update_found.emit(found)

    def _check_devices(self) -> None:
        self.devices_btn.setEnabled(False)
        self.devices_lbl.setText("Supported devices: checking…")
        self.runner.start("devices", lambda _report, _stop: catalogue.refresh(force=True),
                          self._on_devices_checked, self._on_devices_failed)

    def _on_devices_checked(self, status) -> None:
        self.devices_btn.setEnabled(True)
        self.devices_lbl.setText(devices_line(status))

    def _on_devices_failed(self, message: str) -> None:
        self.devices_btn.setEnabled(True)
        self.devices_lbl.setText(f"Supported devices: could not check: {message}")

    def _on_check_failed(self, message: str) -> None:
        self._set_busy(False)
        self.check_lbl.setText(f"Could not check for updates: {message}")

    def _show_update(self, found) -> None:
        self._update = found
        version = found[0]
        self.update_lbl.setText(f"SquigMatch {version} is available.")
        self.update_btn.setText("Update now" if found[2] else "Open release page")
        self.update_box.setVisible(True)
        self.check_lbl.setText("")

    def _update_now(self) -> None:
        if self._busy or self._update is None:
            return
        version, release, url = self._update
        asset = updates.running_asset_name()
        if not url or asset is None:
            webbrowser.open(release.get("html_url") or updates.RELEASE_PAGE)
            return
        if QMessageBox.question(self, "Update SquigMatch",
                                f"Download SquigMatch {version} ({asset}) and restart now?") != QMessageBox.StandardButton.Yes:
            return
        dest = self._target_path() + ".new"
        self._downloading = True
        self._set_busy(True)
        self.progress.setVisible(True)
        self.progress.setRange(0, 0)
        self.check_lbl.setText(f"Downloading {asset}…")
        self.runner.start("download",
                          lambda report, stop: updates.download_verified(release, asset, dest,
                                                                         progress=lambda d, t: report((d, t)),
                                                                         should_stop=stop),
                          lambda _path: self._on_downloaded(), self._on_download_failed,
                          on_progress=self._on_download_progress)

    def _target_path(self) -> str:
        if getattr(sys, "frozen", False):
            return sys.executable
        return os.path.abspath(sys.modules["__main__"].__file__)

    def _on_download_progress(self, info) -> None:
        done, total = info
        if total:
            self.progress.setRange(0, total)
            self.progress.setValue(done)
        else:
            self.progress.setRange(0, 0)

    def _on_downloaded(self) -> None:
        self._downloading = False
        self._set_busy(False)
        self.progress.setVisible(False)
        target = self._target_path()
        program, args = updates.relaunch_command()
        try:
            updates.start_replacement(target, target + ".new", [program, *args])
        except OSError as e:
            QMessageBox.warning(self, "Update failed", f"Could not start the update: {e}")
            return
        main = self.parent()
        if main is not None:
            main.close()
        QApplication.quit()

    def _on_download_failed(self, message: str) -> None:
        self._downloading = False
        self._set_busy(False)
        self.progress.setVisible(False)
        self.check_lbl.setText("The download did not finish.")
        QMessageBox.warning(self, "Update failed", f"The update could not be downloaded.\n\n{message}")

    # ------------------------------------------------------------------ window
    def showEvent(self, event):
        super().showEvent(event)
        style.dark_title_bar(self)

    def reject(self):
        """Escape, the title-bar close button and Done all end here (QDialog.closeEvent calls reject).
        A download in progress keeps the window open, since the worker thread writes into it."""
        if self._downloading:
            self.check_lbl.setText("Please wait for the download to finish.")
            return
        self.runner.shutdown(timeout_ms=16000)     # a running check finishes or is abandoned before the window goes
        super().reject()
