"""The 711 <-> 5128 rig converter on Windows: the acknowledgement, loading a converter file, building one from two
databases, removing it, and the settings card. The rules live in squigmatch/rigs.py (validate_compensation,
install_converter, remove_converter, converter_info); this file is only the dialogs.

Wording matters here: a conversion is an average difference between two rigs, so the user is told so before it is used.
"""
from __future__ import annotations

import json
from pathlib import Path

from PyQt6.QtCore import Qt
from PyQt6.QtWidgets import (
    QDialog, QFileDialog, QFormLayout, QHBoxLayout, QLabel, QLineEdit, QMessageBox, QPushButton, QVBoxLayout,
)

from .. import rigs
from .tasks import TaskRunner
from .widgets import Card, button, label

ACK_TITLE = "Use a rig converter?"
ACK_BUTTON = "I understand, use it"
CANCEL_BUTTON = "Cancel"


def acknowledge(parent=None) -> bool:
    """The plain-words dialog. True only for "I understand, use it". Replaced in tests."""
    box = QMessageBox(parent)
    box.setIcon(QMessageBox.Icon.Warning)
    box.setWindowTitle(ACK_TITLE)
    box.setText(rigs.ACK_TEXT)
    ok = box.addButton(ACK_BUTTON, QMessageBox.ButtonRole.AcceptRole)
    box.addButton(CANCEL_BUTTON, QMessageBox.ButtonRole.RejectRole)
    box.setDefaultButton(box.buttons()[-1])
    box.exec()
    return box.clickedButton() is ok


def _error(parent, text: str) -> None:
    QMessageBox.warning(parent, "Rig converter", text)


def install_file(parent, path, ask=None) -> bool:
    """Validate the JSON file at `path`, show the acknowledgement, install. True when it is now installed.
    Problems are shown to the user (never raised)."""
    try:
        text = Path(path).read_text(encoding="utf-8-sig")
        data = json.loads(text)
        rigs.validate_compensation(data)             # explain a bad file before asking anything
    except (OSError, UnicodeDecodeError) as e:
        _error(parent, f"Could not read that file: {e}")
        return False
    except (json.JSONDecodeError, RecursionError):
        _error(parent, "That file is not valid JSON.")
        return False
    except ValueError as e:
        _error(parent, str(e))
        return False
    if not (ask or acknowledge)(parent):
        return False
    try:
        rigs.install_converter(data, True, source=f"{data.get('source', 'file')} ({Path(path).name})"[:200])
    except (ValueError, OSError) as e:
        _error(parent, str(e))
        return False
    return True


def load_converter(parent=None, ask=None) -> bool:
    """File picker, then install_file. True when a converter was installed."""
    path, _ = QFileDialog.getOpenFileName(parent, "Load a rig converter (JSON)", "", "Converter (*.json)")
    return bool(path) and install_file(parent, path, ask)


def remove_converter(parent=None, confirm=True) -> bool:
    if confirm and QMessageBox.question(parent, "Remove converter", "Stop converting between 711 and 5128 rigs?",
                                        ) != QMessageBox.StandardButton.Yes:
        return False
    try:
        return rigs.remove_converter()
    except OSError as e:
        _error(parent, str(e))
        return False


class DeriveDialog(QDialog):
    """Build a converter from the IEMs one reviewer measured on both rigs (downloads; shows progress)."""

    def __init__(self, parent=None, ask=None):
        super().__init__(parent)
        self.setWindowTitle("Build a converter from two databases")
        self.resize(560, 220)
        self._ask = ask
        self.runner = TaskRunner(self)
        v = QVBoxLayout(self)
        v.addWidget(label("Give the data folder of the same reviewer's 711 and 5128 databases. SquigMatch downloads the IEMs "
                          "measured on both (up to 60) and takes the median difference.", "caption", wrap=True))
        form = QFormLayout()
        self.url711 = QLineEdit()
        self.url711.setPlaceholderText("https://reviewer.squig.link/data/")
        self.url5128 = QLineEdit()
        self.url5128.setPlaceholderText("https://reviewer.squig.link/5128/data/")
        form.addRow("711 data URL", self.url711)
        form.addRow("5128 data URL", self.url5128)
        v.addLayout(form)
        self.status = QLabel("")
        self.status.setTextFormat(Qt.TextFormat.PlainText)
        self.status.setWordWrap(True)
        v.addWidget(self.status)
        row = QHBoxLayout()
        row.addStretch(1)
        self.cancel_btn = button(CANCEL_BUTTON, self.reject)
        self.go_btn = button("Build…", self.start, "primary")
        row.addWidget(self.cancel_btn)
        row.addWidget(self.go_btn)
        v.addLayout(row)
        self.installed = False

    def start(self):
        a, b = self.url711.text().strip(), self.url5128.text().strip()
        if not (a.startswith("http") and b.startswith("http")):
            self.status.setText("Both addresses must start with http.")
            return
        self.go_btn.setEnabled(False)
        self.status.setText("Working…")
        self.runner.start("derive", lambda report, _s: rigs.derive_rig_compensation(a, b, progress=report),
                          self._derived, self._failed, lambda m: self.status.setText(str(m)))

    def _failed(self, msg):
        self.go_btn.setEnabled(True)
        self.status.setText(f"Could not build it: {msg}")

    def _derived(self, result):
        freqs, db, n = result
        self.go_btn.setEnabled(True)
        if not (self._ask or acknowledge)(self):
            self.status.setText("Not used.")
            return
        try:
            rigs.install_converter({"freqs": list(freqs), "db": list(db)}, True,
                                   source=f"median of {n} pairs: {self.url711.text().strip()} vs {self.url5128.text().strip()}"[:200])
        except (ValueError, OSError) as e:
            self.status.setText(str(e))
            return
        self.installed = True
        self.accept()

    def done(self, r):  # noqa: N802 - Qt API
        self.runner.shutdown()
        super().done(r)


class ConverterCard(Card):
    """Settings: what is installed, Load / Build / Remove."""

    def __init__(self, parent=None, ask=None):
        super().__init__("Rig converter (711 ↔ 5128)", "optional; for rough matching between the two IEM rigs")
        self._ask = ask
        self.status = label("", "caption", wrap=True)
        self.add(self.status)
        row = QHBoxLayout()
        self.load_btn = button("Load converter…", self._load, None, "Load a JSON file {freqs, db} (5128 minus 711)")
        self.build_btn = button("Build from two databases…", self._build, None,
                                "Download the IEMs one reviewer measured on both rigs and take the median difference")
        self.remove_btn = button("Remove converter", self._remove, "plain")
        for b in (self.load_btn, self.build_btn, self.remove_btn):
            row.addWidget(b)
        row.addStretch(1)
        self.add(row)
        self.refresh()

    def refresh(self):
        info = rigs.converter_info()
        if info["installed"]:
            self.status.setText(f"Installed: {info['source']} ({info['points']} points). Curves converted with it carry a "
                                "“converted 711→5128” badge.")
        else:
            self.status.setText("None installed: IEM measurements from different rigs are not matched, and target curves "
                                "from another rig are used as they are.")
        self.remove_btn.setEnabled(info["installed"])

    def _load(self):
        load_converter(self, self._ask)
        self.refresh()

    def _build(self):
        dlg = DeriveDialog(self, self._ask)
        dlg.exec()
        self.refresh()

    def _remove(self):
        remove_converter(self, confirm=self._ask is None)
        self.refresh()
