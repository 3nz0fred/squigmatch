"""The Compare tab: squig.link-style comparison of many curves on one graph (spec: docs/plans/squig-compare.md 3.1).

All the maths is squigmatch/compare.py (CompareSet, render, share codes, saved sets). This file is the screen:
a search box and a curve list on the left, a toolbar and the CompareGraph on the right, and the hand-offs that put
curves into the IEMs / Headphones workspaces. Downloads run in worker threads (TaskRunner), one channel per curve, so
a slow file never blocks the screen and shows as "loading…" on its row, or an error with a Retry button.
"""
from __future__ import annotations

import html
import threading
import urllib.parse
from pathlib import Path

import numpy as np
from PyQt6.QtCore import QSize, QThread, Qt, QTimer, pyqtSignal
from PyQt6.QtGui import QColor, QGuiApplication
from PyQt6.QtWidgets import (
    QAbstractItemView, QApplication, QCheckBox, QColorDialog, QComboBox, QDialog, QDoubleSpinBox, QFileDialog,
    QGridLayout, QHBoxLayout, QHeaderView, QInputDialog, QLabel, QLineEdit, QListWidget, QListWidgetItem, QMenu,
    QMessageBox, QPlainTextEdit, QProgressBar, QPushButton, QSizePolicy, QSpinBox, QTableWidget, QTableWidgetItem,
    QToolButton, QVBoxLayout, QWidget,
)

from .. import compare, rigs, similar, squig, target_curves
from . import rig_converter, style, ui_settings
from .compare_graph import CompareGraph
from .compare_refs import RefRow, TiltPanel
from .tasks import TaskRunner
from .widgets import Card, button, glass_strip, label, plain, repolish, toolbar_frame

LAST_KEY = "compare_last"          # the working comparison, kept in ui.json (curves and settings, never downloads)
KIND_TITLES = ((squig.KIND_IEM, "IEMs"), (squig.KIND_HEADPHONE, "Headphones"))
NORM_ITEMS = (("band", "Loudness 300–3000 Hz"), ("hz", "At frequency"), ("phon", "Phon (squig)"))
SMOOTH_ITEMS = ((0.0, "Off"), (1 / 24, "1/24 oct"), (1 / 12, "1/12 oct"), (1 / 6, "1/6 oct"), (1 / 3, "1/3 oct"))
CHANNEL_ITEMS = (("avg", "Average"), ("L", "Left"), ("R", "Right"))
OFFSET_LIMIT = 20.0


def measurement_label(entry: dict, variant: dict) -> str:
    """The label squig.download_measurement gives a download, so a row reads the same before and after loading."""
    vname = variant.get("name", squig.DEFAULT_VARIANT)
    return entry["model"] + (f" [{vname}]" if vname != squig.DEFAULT_VARIANT else "") + f" — {entry['reviewer']}"


def ref_for_entry(entry: dict, variant_index: int = 0) -> compare.CurveRef:
    variant = entry["variants"][max(0, min(variant_index, len(entry["variants"]) - 1))]
    return compare.CurveRef(id="", kind="measurement", label=measurement_label(entry, variant), rig=entry["rig"],
                            base_url=entry["base_url"], model=entry["model"], variant=variant.get("name", ""),
                            file=str(variant["file"]).strip(), reviewer=entry.get("reviewer", ""))


# ------------------------------------------------------------------------------------------ small dialogs
def _guarded(download):
    """A worker job for a ref with no index entry: its address may come from a share code."""
    def job(_report, _stop):
        with squig.untrusted():
            return download()
    return job


class ShareDialog(QDialog):
    """Shows the SquigMatch code (always) and the squig.link link (when every curve is on one site), with Copy."""

    def __init__(self, code: str, link: str | None, parent=None):
        super().__init__(parent)
        self.setWindowTitle("Share this comparison")
        self.resize(560, 220)
        v = QVBoxLayout(self)
        v.setSpacing(8)
        self.code_edit = self._row(v, "SquigMatch code (holds the whole comparison; paste it into Import…)", code)
        self.link_edit = None
        if link:
            self.link_edit = self._row(v, "squig.link link (opens the same curves on that site's graph)", link)
        else:
            note = label("A squig.link link needs every measurement to come from one site, so only the code is "
                         "offered here.", "caption", wrap=True)
            v.addWidget(note)
        v.addStretch(1)
        close = button("Close", self.accept, "primary")
        row = QHBoxLayout()
        row.addStretch(1)
        row.addWidget(close)
        v.addLayout(row)

    def _row(self, v, title, text):
        v.addWidget(label(title, "secondary"))
        row = QHBoxLayout()
        edit = QLineEdit(text)
        edit.setReadOnly(True)
        row.addWidget(edit, stretch=1)
        row.addWidget(button("Copy", lambda e=edit: QApplication.clipboard().setText(e.text()), None, "Copy to the clipboard"))
        v.addLayout(row)
        return edit


class ImportDialog(QDialog):
    """Paste a SquigMatch code or a squig.link link that has ?share= in it."""

    def __init__(self, parent=None):
        super().__init__(parent)
        self.setWindowTitle("Import a comparison")
        self.resize(520, 260)
        v = QVBoxLayout(self)
        v.addWidget(label("Paste a SquigMatch share code (sm2:…) or a squig.link link with ?share= in it.", "secondary", wrap=True))
        self.text = QPlainTextEdit()
        v.addWidget(self.text, stretch=1)
        self.mode = QComboBox()
        self.mode.addItem("Replace the current comparison", "replace")
        self.mode.addItem("Add to the current comparison", "add")
        v.addWidget(self.mode)
        row = QHBoxLayout()
        row.addStretch(1)
        row.addWidget(button("Cancel", self.reject))
        row.addWidget(button("Import", self.accept, "primary"))
        v.addLayout(row)


class TargetPickerDialog(QDialog):
    """The target curves of one kind (standard targets, then reviewers' own), with a filter box."""

    def __init__(self, curves: list, parent=None, title: str = "Add target curves"):
        super().__init__(parent)
        self.setWindowTitle(title)
        self.resize(520, 520)
        v = QVBoxLayout(self)
        self.filter = QLineEdit()
        self.filter.setPlaceholderText("Filter (Harman, Super 22, diffuse…)")
        self.filter.setClearButtonEnabled(True)
        self.filter.textChanged.connect(self._fill)
        v.addWidget(self.filter)
        self.list = QListWidget()
        self.list.setSelectionMode(QAbstractItemView.SelectionMode.ExtendedSelection)
        self.list.itemDoubleClicked.connect(lambda _i: self.accept())
        v.addWidget(self.list, stretch=1)
        row = QHBoxLayout()
        row.addStretch(1)
        row.addWidget(button("Cancel", self.reject))
        row.addWidget(button("Add", self.accept, "primary"))
        v.addLayout(row)
        self._curves = curves
        self._fill()

    def _fill(self, *_):
        words = self.filter.text().lower().split()
        self.list.clear()
        groups = target_curves.by_category(self._curves)
        for cat in (target_curves.STANDARD, target_curves.REVIEWER):
            rows = [c for c in groups.get(cat, []) if all(w in c["label"].lower() for w in words)]
            if not rows:
                continue
            head = QListWidgetItem(f"— {target_curves.CATEGORY_TITLE[cat]} ({len(rows)}) —")
            head.setFlags(Qt.ItemFlag.NoItemFlags)
            self.list.addItem(head)
            for c in rows:
                item = QListWidgetItem(c["label"])
                item.setData(Qt.ItemDataRole.UserRole, c)
                self.list.addItem(item)
        if not self._curves:
            empty = QListWidgetItem("No target curves available yet (offline? open the IEMs tab and re-index).")
            empty.setFlags(Qt.ItemFlag.NoItemFlags)
            self.list.addItem(empty)

    def chosen(self) -> list[dict]:
        return [i.data(Qt.ItemDataRole.UserRole) for i in self.list.selectedItems()
                if isinstance(i.data(Qt.ItemDataRole.UserRole), dict)]


SIMILAR_ENTIRE = (
    ("10k", "20 Hz – 10 kHz (default)"),
    ("full", "20 Hz – 20 kHz (full)"),
)
SIMILAR_BANDS = (
    ("sub_bass", "Sub-bass (20 – 60 Hz)"),
    ("bass", "Bass (60 – 250 Hz)"),
    ("low_mids", "Low mids (250 – 500 Hz)"),
    ("mids", "Mids (500 Hz – 2 kHz)"),
    ("presence", "Presence (2 – 4 kHz)"),
    ("treble", "Treble (4 – 10 kHz)"),
    ("air", "Air (10 – 20 kHz)"),
)


class _SimilarWorker(QThread):
    progress_update = pyqtSignal(str, float)
    finished_ok = pyqtSignal(dict)
    failed = pyqtSignal(str)

    def __init__(self, kwargs: dict, parent=None):
        super().__init__(parent)
        self._kwargs = dict(kwargs)
        self._stop = threading.Event()

    def stop(self):
        self._stop.set()

    def run(self):
        try:
            res = similar.find_similar(
                progress=lambda msg, frac: self.progress_update.emit(str(msg), float(frac)),
                should_stop=self._stop.is_set,
                **self._kwargs,
            )
            self.finished_ok.emit(res)
        except Exception as e:  # noqa: BLE001 - shown in dialog log
            self.failed.emit(str(e) or type(e).__name__)


class FindSimilarDialog(QDialog):
    """Rank cached/online measurements by weighted RMS closeness to a loaded Compare curve."""

    def __init__(self, tab: "CompareTab", parent=None):
        super().__init__(parent or tab)
        self.tab = tab
        self.setWindowTitle("Find similar")
        self.resize(780, 640)
        self._worker: _SimilarWorker | None = None
        self._last_index: list[dict] = []
        self._last_kind: str = tab._kind()

        v = QVBoxLayout(self)
        v.setSpacing(10)

        cfg = Card("Search settings")
        grid = QGridLayout()
        grid.setHorizontalSpacing(10)
        grid.setVerticalSpacing(8)

        self.base_combo = QComboBox()
        bases = [(ref, tab.loaded[ref.id]) for ref in tab.cset.curves if ref.kind != "target" and ref.id in tab.loaded]
        for ref, m in bases:
            title = ref.label or ref.model or getattr(m, "label", "") or ref.id
            if ref.rig:
                title += f" ({ref.rig})"
            self.base_combo.addItem(title, ref.id)

        self.scope_combo = QComboBox()
        self.scope_combo.addItem("Entire range", "entire")
        self.scope_combo.addItem("Specific band", "band")
        self.scope_combo.addItem("Custom Hz", "custom")

        self.entire_combo = QComboBox()
        for key, text in SIMILAR_ENTIRE:
            self.entire_combo.addItem(text, key)

        self.band_combo = QComboBox()
        for key, text in SIMILAR_BANDS:
            self.band_combo.addItem(text, key)

        self.lo_spin = QSpinBox()
        self.lo_spin.setRange(20, 19999)
        self.lo_spin.setValue(60)
        self.lo_spin.setSuffix(" Hz")
        self.hi_spin = QSpinBox()
        self.hi_spin.setRange(21, 20000)
        self.hi_spin.setValue(250)
        self.hi_spin.setSuffix(" Hz")
        self.custom_row = QWidget()
        crow = QHBoxLayout(self.custom_row)
        crow.setContentsMargins(0, 0, 0, 0)
        crow.addWidget(label("Lo", "secondary"))
        crow.addWidget(self.lo_spin)
        crow.addWidget(label("Hi", "secondary"))
        crow.addWidget(self.hi_spin)
        crow.addStretch(1)

        self.rig_combo = QComboBox()
        self.rig_combo.addItem("Same rig", "same")
        self.rig_combo.addItem("Compensated if available", "compensated")

        self.treble_half_chk = QCheckBox("Treble ½ weight above 6 kHz")
        self.treble_half_chk.setChecked(True)
        self.fetch_online_chk = QCheckBox("Fetch online fallback when local cache is small")
        self.fetch_online_chk.setChecked(True)

        grid.addWidget(label("Base curve", "secondary"), 0, 0)
        grid.addWidget(self.base_combo, 0, 1, 1, 3)
        grid.addWidget(label("Range", "secondary"), 1, 0)
        grid.addWidget(self.scope_combo, 1, 1)
        range_stack = QHBoxLayout()
        range_stack.setContentsMargins(0, 0, 0, 0)
        range_stack.addWidget(self.entire_combo, stretch=1)
        range_stack.addWidget(self.band_combo, stretch=1)
        range_stack.addWidget(self.custom_row, stretch=1)
        grid.addLayout(range_stack, 1, 2, 1, 2)
        grid.addWidget(label("Rig policy", "secondary"), 2, 0)
        grid.addWidget(self.rig_combo, 2, 1)
        opts = QHBoxLayout()
        opts.addWidget(self.treble_half_chk)
        opts.addWidget(self.fetch_online_chk)
        opts.addStretch(1)
        grid.addLayout(opts, 2, 2, 1, 2)
        grid.setColumnStretch(2, 1)
        cfg.add(grid)

        act = QHBoxLayout()
        self.status_lbl = label(
            "Ready." if bases else "Load a measurement in Compare first to search for similar curves.",
            "caption", wrap=True,
        )
        act.addWidget(self.status_lbl, stretch=1)
        self.stop_btn = button("Stop", self.stop_search, "stop")
        self.stop_btn.setEnabled(False)
        self.run_btn = button("Search", self.start_search, "primary")
        self.run_btn.setEnabled(bool(bases))
        act.addWidget(self.stop_btn)
        act.addWidget(self.run_btn)
        cfg.add(act)
        v.addWidget(cfg)

        prog_card = Card("Progress")
        self.progress_bar = QProgressBar()
        self.progress_bar.setRange(0, 1000)
        self.progress_bar.setValue(0)
        prog_card.add(self.progress_bar)
        self.log_box = QPlainTextEdit()
        self.log_box.setReadOnly(True)
        self.log_box.setMaximumHeight(110)
        self.log_box.setPlaceholderText("Progress steps will appear here when a search runs…")
        prog_card.add(self.log_box)
        v.addWidget(prog_card)

        res_card = Card("Results")
        self.table = QTableWidget(0, 6)
        self.table.setHorizontalHeaderLabels(("Model", "Reviewer", "Rig", "RMS", "Bands", "Residual"))
        self.table.setSelectionBehavior(QAbstractItemView.SelectionBehavior.SelectRows)
        self.table.setSelectionMode(QAbstractItemView.SelectionMode.SingleSelection)
        self.table.setEditTriggers(QAbstractItemView.EditTrigger.NoEditTriggers)
        self.table.verticalHeader().setVisible(False)
        hh = self.table.horizontalHeader()
        hh.setSectionResizeMode(0, QHeaderView.ResizeMode.Stretch)
        for c in (1, 2, 3, 4, 5):
            hh.setSectionResizeMode(c, QHeaderView.ResizeMode.ResizeToContents)
        self.table.itemSelectionChanged.connect(self._sync_result_buttons)
        self.table.cellDoubleClicked.connect(lambda _r, _c: self.add_selected_to_compare())
        res_card.add(self.table, stretch=1)

        rbtns = QHBoxLayout()
        self.note_lbl = label("", "caption", wrap=True)
        rbtns.addWidget(self.note_lbl, stretch=1)
        self.add_btn = button("Add to Compare", self.add_selected_to_compare)
        self.target_btn = button("Use as target in Match", self.use_selected_as_target, "tinted")
        self.close_btn = button("Close", self.accept)
        rbtns.addWidget(self.add_btn)
        rbtns.addWidget(self.target_btn)
        rbtns.addWidget(self.close_btn)
        res_card.add(rbtns)
        v.addWidget(res_card, stretch=1)

        self.scope_combo.currentIndexChanged.connect(self._sync_range_widgets)
        self._sync_range_widgets()
        self._sync_result_buttons()

    def _sync_range_widgets(self):
        scope = self.scope_combo.currentData()
        self.entire_combo.setVisible(scope == "entire")
        self.band_combo.setVisible(scope == "band")
        self.custom_row.setVisible(scope == "custom")

    def _sync_result_buttons(self):
        has_sel = self._selected_payload() is not None
        self.add_btn.setEnabled(has_sel)
        self.target_btn.setEnabled(has_sel)

    def _append_log(self, msg: str):
        self.log_box.appendPlainText(msg)
        sb = self.log_box.verticalScrollBar()
        if sb is not None:
            sb.setValue(sb.maximum())

    def start_search(self):
        if self._worker is not None and self._worker.isRunning():
            return
        cid = self.base_combo.currentData()
        if not cid or cid not in self.tab.loaded:
            self.status_lbl.setText("Pick a loaded measurement first.")
            return
        ref = self.tab.cset.get(cid)
        base_m = self.tab.loaded[cid]
        kind = self.tab._kind_of(ref) if ref is not None else self.tab._kind()
        ws = self.tab.workspaces[kind]
        index = list(ws.index or [])
        if not index:
            self.status_lbl.setText(f"The {ws.noun} index is still loading. Wait a moment and try again.")
            return

        scope = self.scope_combo.currentData()
        range_key = "10k"
        lo_hz = None
        hi_hz = None
        if scope == "entire":
            range_key = self.entire_combo.currentData() or "10k"
        elif scope == "band":
            range_key = self.band_combo.currentData() or "bass"
        else:
            lo_hz = float(self.lo_spin.value())
            hi_hz = float(self.hi_spin.value())
            if lo_hz >= hi_hz:
                QMessageBox.warning(self, "Find similar", "Custom Lo Hz must be lower than Hi Hz.")
                return

        base_id = -1
        if ref is not None and ref.kind == "measurement":
            found = compare.find_entry(index, ref)
            if found is not None:
                try:
                    base_id = index.index(found[0])
                except ValueError:
                    base_id = -1

        self._last_index = index
        self._last_kind = kind
        self.table.setRowCount(0)
        self.note_lbl.setText("")
        self.log_box.clear()
        self.progress_bar.setValue(0)
        self.status_lbl.setText("Searching…")
        self.run_btn.setEnabled(False)
        self.stop_btn.setEnabled(True)
        self._sync_result_buttons()

        kwargs = dict(
            base_curve=base_m,
            index=index,
            n=25,
            range_key=range_key,
            rig_policy=self.rig_combo.currentData() or "same",
            treble_half=self.treble_half_chk.isChecked(),
            base_id=base_id,
            lo_hz=lo_hz,
            hi_hz=hi_hz,
            fetch_online=self.fetch_online_chk.isChecked(),
        )
        self._worker = _SimilarWorker(kwargs, self)
        self._worker.progress_update.connect(self._on_progress)
        self._worker.finished_ok.connect(self._on_done)
        self._worker.failed.connect(self._on_failed)
        self._worker.start()

    def stop_search(self):
        if self._worker is not None and self._worker.isRunning():
            self._worker.stop()
            self.stop_btn.setEnabled(False)
            self.status_lbl.setText("Stopping…")

    def _on_progress(self, msg: str, frac: float):
        self.progress_bar.setValue(max(0, min(1000, int(round(frac * 1000)))))
        self.status_lbl.setText(msg)
        self._append_log(msg)

    def _on_done(self, res: dict):
        self.run_btn.setEnabled(self.base_combo.count() > 0)
        self.stop_btn.setEnabled(False)
        rows = res.get("similar") or []
        self.table.setRowCount(len(rows))
        for r_i, row in enumerate(rows):
            idx = row.get("id", -1)
            entry = self._last_index[idx] if isinstance(idx, int) and 0 <= idx < len(self._last_index) else None
            payload = (entry, row, self._last_kind)
            item0 = QTableWidgetItem(str(row.get("model", "")))
            item0.setData(Qt.ItemDataRole.UserRole, payload)
            self.table.setItem(r_i, 0, item0)
            self.table.setItem(r_i, 1, QTableWidgetItem(str(row.get("reviewer", ""))))
            self.table.setItem(r_i, 2, QTableWidgetItem(str(row.get("rig", ""))))
            self.table.setItem(r_i, 3, QTableWidgetItem(f"{float(row.get('rms', 0.0)):.2f} dB"))
            bands = int(row.get("bands", 0))
            self.table.setItem(r_i, 4, QTableWidgetItem(f"{bands}" if bands > 0 else "–"))
            self.table.setItem(r_i, 5, QTableWidgetItem(f"{float(row.get('residual', 0.0)):.2f} dB"))
        note = res.get("note") or ""
        summary = f"Checked {res.get('checked', 0)} · {len(rows)} match{'es' if len(rows) != 1 else ''}"
        if res.get("fetched_online"):
            summary += f" · fetched {res['fetched_online']} online"
        if res.get("stopped"):
            summary += " (stopped)"
        self.status_lbl.setText(summary)
        self.note_lbl.setText(note or summary)
        if not res.get("stopped"):
            self.progress_bar.setValue(1000)
        if note:
            self._append_log(note)
        self._sync_result_buttons()

    def _on_failed(self, msg: str):
        self.run_btn.setEnabled(self.base_combo.count() > 0)
        self.stop_btn.setEnabled(False)
        self.status_lbl.setText(f"Search failed: {msg}")
        self._append_log(f"Error: {msg}")

    def _selected_payload(self):
        row = self.table.currentRow()
        if row < 0:
            return None
        it = self.table.item(row, 0)
        if it is None:
            return None
        return it.data(Qt.ItemDataRole.UserRole)

    def add_selected_to_compare(self):
        payload = self._selected_payload()
        if payload is None:
            return
        entry, row, _kind = payload
        if entry is None:
            QMessageBox.information(self, "Find similar", "This result is no longer in the loaded index.")
            return
        self.tab.add_entry(entry, int(row.get("variant", 0)))
        self.note_lbl.setText(f"Added {row.get('model', '')} to Compare.")

    def use_selected_as_target(self):
        payload = self._selected_payload()
        if payload is None:
            return
        entry, row, kind = payload
        if entry is None:
            QMessageBox.information(self, "Find similar", "This result is no longer in the loaded index.")
            return
        vidx = int(row.get("variant", 0))
        self.tab.add_entry(entry, vidx)
        ws = self.tab.workspaces[kind]
        ws.load_entry("target", entry, vidx)
        self.tab.show_workspace(kind)
        self.accept()

    def _shutdown_worker(self):
        if self._worker is not None and self._worker.isRunning():
            self._worker.stop()
            self._worker.wait(1500)

    def accept(self):
        self._shutdown_worker()
        super().accept()

    def reject(self):
        self._shutdown_worker()
        super().reject()

    def closeEvent(self, ev):  # noqa: N802 - Qt API
        self._shutdown_worker()
        super().closeEvent(ev)


class SetsDialog(QDialog):
    """Saved comparison sets: Open or Delete."""

    def __init__(self, store: compare.SetStore, parent=None):
        super().__init__(parent)
        self.setWindowTitle("Open a saved comparison")
        self.resize(420, 360)
        self.store = store
        self.chosen: str | None = None
        v = QVBoxLayout(self)
        self.list = QListWidget()
        self.list.itemDoubleClicked.connect(lambda _i: self._open())
        v.addWidget(self.list, stretch=1)
        row = QHBoxLayout()
        row.addWidget(button("Delete", self._delete, "plain"))
        row.addStretch(1)
        row.addWidget(button("Cancel", self.reject))
        row.addWidget(button("Open", self._open, "primary"))
        v.addLayout(row)
        self._fill()

    def _fill(self):
        self.list.clear()
        try:
            rows = self.store.list()
        except OSError as e:
            QMessageBox.warning(self, "Saved comparisons", plain(str(e)))
            rows = []
        for r in rows:
            item = QListWidgetItem(f"{r['name']}  ·  {r['curves']} curve{'s' if r['curves'] != 1 else ''}")
            item.setData(Qt.ItemDataRole.UserRole, r["id"])
            self.list.addItem(item)
        if not rows:
            empty = QListWidgetItem("Nothing saved yet. Use Save set… to keep a comparison.")
            empty.setFlags(Qt.ItemFlag.NoItemFlags)
            self.list.addItem(empty)

    def _current_id(self):
        item = self.list.currentItem()
        return item.data(Qt.ItemDataRole.UserRole) if item is not None else None

    def _open(self):
        self.chosen = self._current_id()
        if self.chosen:
            self.accept()

    def _delete(self):
        sid = self._current_id()
        if sid:
            try:
                self.store.delete(sid)
            except ValueError:
                pass
            except OSError as e:
                QMessageBox.warning(self, "Saved comparisons", plain(str(e)))
            self._fill()


# ------------------------------------------------------------------------------------------ one row of the list
class CurveRow(QWidget):
    """Colour swatch, name, reviewer · rig, the imbalance "!", variant dropdown, hide, pin, offset and remove."""

    def _swatch_qss(self) -> str:
        return (f"QPushButton#swatch {{ background: {self._colour}; border: 1px solid {style.SEPARATOR}; "
                f"border-radius: {18 // 2}px; padding: 0; }}")

    @staticmethod
    def _flag_qss() -> str:
        return f"color: {style.ERROR_TEXT}; font-weight: 800;"

    @staticmethod
    def _error_html(state) -> str:
        return f"<span style='color:{style.ERROR_TEXT}'>{html.escape(str(state))}</span>"

    def restyle(self) -> None:
        """The look changed: the swatch rim, the "!" and an error message take the new theme's colours."""
        self.swatch.setStyleSheet(self._swatch_qss())
        self.flag.setStyleSheet(self._flag_qss())
        if self._state and self._state != "loading":
            self.state_lbl.setText(self._error_html(self._state))

    def __init__(self, tab: "CompareTab", ref: compare.CurveRef, state, entry, variant_index, imbalance, converted=""):
        super().__init__()
        self.cid = ref.id
        cid = ref.id
        v = QVBoxLayout(self)
        v.setContentsMargins(6, 4, 6, 4)
        v.setSpacing(2)
        top = QHBoxLayout()
        top.setSpacing(6)
        self.swatch = QPushButton()
        self.swatch.setObjectName("swatch")
        self.swatch.setFixedSize(18, 18)
        self.swatch.setCursor(Qt.CursorShape.PointingHandCursor)
        self.swatch.setToolTip("Change this curve's colour")
        self._colour = ref.colour
        self.swatch.setStyleSheet(self._swatch_qss())
        self.swatch.clicked.connect(lambda _=False: tab.pick_colour(cid))
        top.addWidget(self.swatch)
        name = ref.model or ref.name or ref.label
        if ref.variant and ref.variant != squig.DEFAULT_VARIANT and ref.kind == "measurement":
            name += f" [{ref.variant}]"
        self.name_lbl = label(name + ("  (target)" if ref.kind == "target" else ""))
        self.name_lbl.setToolTip(plain(ref.label or name))
        self.name_lbl.setMinimumWidth(40)
        self.name_lbl.setSizePolicy(QSizePolicy.Policy.Ignored, QSizePolicy.Policy.Preferred)
        top.addWidget(self.name_lbl, stretch=1)
        self.flag = QLabel("!")
        self.flag.setStyleSheet(self._flag_qss())
        self.flag.setVisible(bool(imbalance and imbalance.get("flag")))
        if imbalance and imbalance.get("flag"):
            self.flag.setToolTip(f"Left and right differ by about {imbalance['worst_db']:.1f} dB between "
                                 f"{imbalance['lo_hz']:.0f} Hz and {imbalance['hi_hz']:.0f} Hz. One channel may be a "
                                 "poor seal or a faulty unit; the average hides it.")
        top.addWidget(self.flag)
        self.remove_btn = QToolButton()
        self.remove_btn.setText("×")
        self.remove_btn.setToolTip("Remove this curve")
        self.remove_btn.clicked.connect(lambda _=False: tab.remove_curve(cid))
        top.addWidget(self.remove_btn)
        v.addLayout(top)

        who = " · ".join(x for x in (ref.reviewer, ref.rig) if x)
        if converted:
            who += f" · {converted}"      # the rig converter was applied to this curve
        self.state_lbl = label("", "caption")
        if state == "loading":
            self.state_lbl.setText("loading…")
        elif state:
            self.state_lbl.setTextFormat(Qt.TextFormat.RichText)
            self.state_lbl.setText(self._error_html(state))
            self.state_lbl.setToolTip(plain(state))
        else:
            self.state_lbl.setText(who)
        self._state = state
        self.state_lbl.setMinimumWidth(40)
        style.on_look(self, self.restyle)
        sub = QHBoxLayout()
        sub.addWidget(self.state_lbl, stretch=1)
        self.retry_btn = None
        if state and state != "loading":
            self.retry_btn = QToolButton()
            self.retry_btn.setText("Retry")
            self.retry_btn.clicked.connect(lambda _=False: tab.retry(cid))
            sub.addWidget(self.retry_btn)
        v.addLayout(sub)

        ctl = QHBoxLayout()
        ctl.setSpacing(4)
        self.hide_btn = QToolButton()
        self.hide_btn.setText("👁")
        self.hide_btn.setCheckable(True)
        self.hide_btn.setChecked(not ref.hidden)
        self.hide_btn.setToolTip("Show or hide this curve")
        self.hide_btn.toggled.connect(lambda on: tab.set_curve(cid, hidden=not on))
        self.pin_btn = QToolButton()
        self.pin_btn.setText("📌")
        self.pin_btn.setCheckable(True)
        self.pin_btn.setChecked(ref.pinned)
        self.pin_btn.setToolTip("Pinned curves stay when you use Clear")
        self.pin_btn.toggled.connect(lambda on: tab.set_curve(cid, pinned=on))
        ctl.addWidget(self.hide_btn)
        ctl.addWidget(self.pin_btn)
        self.variant_combo = None
        if entry is not None and len(entry["variants"]) > 1:
            combo = QComboBox()
            combo.setToolTip("Tips, nozzles, filters or modes this reviewer measured")
            for vv in entry["variants"]:
                combo.addItem(vv["name"])
            combo.setCurrentIndex(max(0, variant_index))
            combo.currentIndexChanged.connect(lambda idx: tab.switch_variant(cid, idx))
            combo.setMinimumWidth(60)
            ctl.addWidget(combo, stretch=1)
            self.variant_combo = combo
        else:
            ctl.addStretch(1)
        self.offset = QDoubleSpinBox()
        self.offset.setRange(-OFFSET_LIMIT, OFFSET_LIMIT)
        self.offset.setSingleStep(0.5)
        self.offset.setDecimals(1)
        self.offset.setSuffix(" dB")
        self.offset.setValue(ref.offset_db)
        self.offset.setToolTip("Move this curve up or down on the graph")
        self.offset.setFixedWidth(82)
        self.offset.valueChanged.connect(lambda val: tab.set_curve(cid, offset_db=val, rows=False))
        ctl.addWidget(self.offset)
        v.addLayout(ctl)


# ------------------------------------------------------------------------------------------ the tab
class CompareTab(QWidget):
    settings_unread = pyqtSignal()   # the saved comparison couldn't be read

    def __init__(self, workspaces: dict, show_workspace=None, store: compare.SetStore | None = None, parent=None):
        super().__init__(parent)
        self.workspaces = workspaces                 # kind -> Workspace: indexes, target curves and the hand-offs
        self.show_workspace = show_workspace or (lambda _kind: None)
        self.store = store if store is not None else compare.SetStore()
        self.runner = TaskRunner(self)
        self.cset = compare.CompareSet()
        self.loaded: dict = {}                       # curve id -> Measurement (what render() draws)
        self.state: dict[str, str] = {}              # curve id -> "loading" or an error message
        self.result: dict = {}
        self._restored = False
        self._unread = False           # the saved comparison couldn't be read: read again before saving
        self._as_read = None           # what was shown from the file afterwards: not saved back
        self._index_sig = None
        self._build_ui()
        self.poll = QTimer(self)                     # picks up the workspaces' indexes when they finish loading
        self.poll.setInterval(1000)
        self.poll.timeout.connect(self._poll_index)
        self._render()

    # ------------------------------------------------------------------ layout
    def _build_ui(self):
        root = QHBoxLayout(self)
        root.setContentsMargins(16, 12, 16, 16)
        root.setSpacing(12)
        left = Card()
        left.setFixedWidth(300)
        root.addWidget(left)

        self.kind_combo = QComboBox()
        for kind, title in KIND_TITLES:
            self.kind_combo.addItem(title, kind)
        self.kind_combo.currentIndexChanged.connect(lambda _i: self._search())
        self.search_edit = QLineEdit()
        self.search_edit.setObjectName("search")
        self.search_edit.setPlaceholderText("Search to add")
        self.search_edit.setClearButtonEnabled(True)
        self.search_edit.textChanged.connect(lambda _t: self._search())
        self.search_edit.returnPressed.connect(self._add_first_result)
        row = QHBoxLayout()
        row.addWidget(self.search_edit, stretch=1)
        row.addWidget(self.kind_combo)
        left.add(row)
        self.results = QListWidget()
        self.results.setMaximumHeight(150)
        self.results.itemClicked.connect(self._result_clicked)
        left.add(self.results)
        self.search_note = label("", "caption", wrap=True)
        left.add(self.search_note)

        self.curve_list = QListWidget()
        self.curve_list.setSelectionMode(QAbstractItemView.SelectionMode.ExtendedSelection)
        self.curve_list.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        self.curve_list.customContextMenuRequested.connect(self._row_menu)
        self.curve_list.itemSelectionChanged.connect(self._update_handoff_buttons)
        self.curve_list.setSpacing(2)
        left.add(self.curve_list, stretch=1)
        self.empty_note = label("Search above and click a result to add it. Add a target to compare against.",
                                "caption", wrap=True)
        left.add(self.empty_note)

        # References: their own list, separate from the compared curves (not touched by Clear, not counted in any cap)
        left.add(label("References", "cardTitle"))
        self.ref_list = QListWidget()
        self.ref_list.setSpacing(2)
        self.ref_list.setMaximumHeight(150)
        self.ref_list.setSelectionMode(QAbstractItemView.SelectionMode.NoSelection)
        left.add(self.ref_list)
        self.ref_empty = label("Target curves drawn dashed behind your curves, with their own tilt. They stay when you "
                               "use Clear.", "caption", wrap=True)
        left.add(self.ref_empty)
        self.add_ref_btn = button("Add reference target…", self.add_reference_dialog, None,
                                  f"Add a target curve as a reference (up to {compare.MAX_REFERENCES})")
        left.add(self.add_ref_btn)

        bar = QHBoxLayout()
        bar.setSpacing(4)
        self.add_target_btn = button("Add target…", self.add_target_dialog, None, "Add a standard or reviewer target curve (drawn dashed)")
        self.add_file_btn = button("Add file…", self.add_file_dialog, None, "Add a local measurement (.txt or .csv)")
        bar.addWidget(self.add_target_btn)
        bar.addWidget(self.add_file_btn)
        left.add(bar)
        bar2 = QHBoxLayout()
        bar2.setSpacing(4)
        self.clear_btn = button("Clear", self.clear_curves, "plain", "Remove every curve that is not pinned (pinned curves stay)")
        self.save_btn = button("Save set…", self.save_set_dialog, "plain", "Keep this comparison under a name")
        self.open_btn = button("Open set…", self.open_set_dialog, "plain", "Open a saved comparison")
        for b in (self.clear_btn, self.save_btn, self.open_btn):
            bar2.addWidget(b)
        left.add(bar2)

        right = QVBoxLayout()
        right.setSpacing(style.GAP)
        root.addLayout(right, stretch=1)
        right.addWidget(toolbar_frame(self._build_toolbar()))
        self.rig_lbl = label("", "warning", wrap=True)
        self.rig_lbl.setProperty("glassPill", True)           # Glass: a frosted pill behind the status text
        self.rig_lbl.setVisible(False)
        rig_row = QHBoxLayout()
        rig_row.addWidget(self.rig_lbl, stretch=1)
        self.converter_btn = button("Load converter…", self.load_converter, "plain",
                                    "Load a 711↔5128 conversion (a rough average, not a measurement)")
        self.converter_btn.setVisible(False)
        rig_row.addWidget(self.converter_btn)
        right.addWidget(glass_strip(rig_row))
        self.note_lbl = label("", "caption", wrap=True)        # one-line notes: a target from another rig is shown as it is
        self.note_lbl.setVisible(False)
        note_row = QHBoxLayout()
        note_row.addWidget(self.note_lbl)
        right.addWidget(glass_strip(note_row))
        card = Card("Compare", "level-matched · hover for values · scroll to zoom · double-click to reset")
        self.graph = CompareGraph()
        card.add(self.graph, stretch=1)
        right.addWidget(card, stretch=1)
        self.tilt_panel = TiltPanel()
        self.tilt_panel.changed.connect(self._on_tilt)
        self.tilt_panel.reset.connect(self._on_tilt_reset)
        right.addWidget(self.tilt_panel)

        hand = QHBoxLayout()
        hand.setSpacing(6)
        hand.addWidget(label("Send to Match:", "secondary"))
        self.use_source_btn = button("Use as source", lambda: self.use_selected("source"), "tinted",
                                     "Load the selected curve as the source and show the workspace")
        self.use_target_btn = button("Use as target", lambda: self.use_selected("target"), "tinted",
                                     "Load the selected curve as the target and show the workspace")
        self.match_btn = button("Match A to B", self.match_selected, None,
                                "Select two curves: the first becomes the source, the second the target, then fit")
        self.stack_source_btn = button("Stack → source", lambda: self.stack_selected("source"), None,
                                       "Average the selected measurements into the source")
        self.stack_target_btn = button("Stack → target", lambda: self.stack_selected("target"), None,
                                       "Average the selected measurements into the target")
        self.similar_btn = button("Find similar…", self.find_similar_dialog, None,
                                  "Rank cached or online measurements by closeness to a loaded curve")
        for b in (self.use_source_btn, self.use_target_btn, self.match_btn, self.stack_source_btn, self.stack_target_btn):
            hand.addWidget(b)
        hand.addStretch(1)
        hand.addWidget(self.similar_btn)
        right.addWidget(glass_strip(hand))
        self._update_handoff_buttons()

    def _build_toolbar(self):
        bar = QHBoxLayout()
        bar.setSpacing(8)
        bar.addWidget(label("Normalise", "secondary"))
        self.norm_combo = QComboBox()
        for mode, text in NORM_ITEMS:
            self.norm_combo.addItem(text, mode)
        self.norm_combo.currentIndexChanged.connect(self._on_norm)
        bar.addWidget(self.norm_combo)
        self.hz_spin = QSpinBox()
        self.hz_spin.setRange(20, 20000)
        self.hz_spin.setValue(500)
        self.hz_spin.setSuffix(" Hz")
        self.hz_spin.valueChanged.connect(self._on_norm)
        self.phon_spin = QSpinBox()
        self.phon_spin.setRange(10, 100)
        self.phon_spin.setValue(int(compare.default_norm()["phon"]))
        self.phon_spin.setSuffix(" phon")
        self.phon_spin.valueChanged.connect(self._on_norm)
        bar.addWidget(self.hz_spin)
        bar.addWidget(self.phon_spin)
        bar.addWidget(label("Baseline", "secondary"))
        self.baseline_combo = QComboBox()
        self.baseline_combo.setMinimumWidth(130)
        self.baseline_combo.setMaximumWidth(220)
        self.baseline_combo.setToolTip("Show every curve relative to this one (it becomes the 0 dB line)")
        self.baseline_combo.currentIndexChanged.connect(self._on_baseline)
        bar.addWidget(self.baseline_combo)
        bar.addWidget(label("Smoothing", "secondary"))
        self.smooth_combo = QComboBox()
        for v, text in SMOOTH_ITEMS:
            self.smooth_combo.addItem(text, v)
        self.smooth_combo.currentIndexChanged.connect(self._on_smoothing)
        bar.addWidget(self.smooth_combo)
        bar.addWidget(label("Channels", "secondary"))
        self.channel_combo = QComboBox()
        for v, text in CHANNEL_ITEMS:
            self.channel_combo.addItem(text, v)
        self.channel_combo.currentIndexChanged.connect(self._on_channel)
        bar.addWidget(self.channel_combo)
        bar.addStretch(1)
        self.share_btn = button("Share…", self.share_dialog, None, "A code or link for this comparison")
        self.import_btn = button("Import…", self.import_dialog, None, "Paste a SquigMatch code or a squig.link link")
        self.export_btn = QToolButton()
        self.export_btn.setObjectName("tonalTool")
        self.export_btn.setText("Export ▾")
        self.export_btn.setPopupMode(QToolButton.ToolButtonPopupMode.InstantPopup)
        menu = QMenu(self.export_btn)
        menu.addAction("Graph as PNG…", self.export_png_dialog)
        menu.addAction("Curves as CSV…", self.export_csv_dialog)
        self.export_btn.setMenu(menu)
        for w in (self.share_btn, self.import_btn, self.export_btn):
            bar.addWidget(w)
        self._sync_norm_widgets()
        return bar

    # ------------------------------------------------------------------ lifecycle
    def showEvent(self, ev):  # noqa: N802 - Qt API
        super().showEvent(ev)
        for ws in self.workspaces.values():
            ws.ensure_index()
        self.ensure_restored()
        self.poll.start()
        self._search()

    def hideEvent(self, ev):  # noqa: N802
        self.poll.stop()
        super().hideEvent(ev)

    def shutdown(self):
        if self._unread and self.cset.to_dict() != self._pristine:
            self._save_last()          # not saved yet: the file couldn't be read when it was made
        self.poll.stop()
        self.runner.shutdown()

    def _poll_index(self):
        sig = tuple((len(ws.index), len(ws.curves)) for ws in self.workspaces.values())
        if sig != self._index_sig:
            self._index_sig = sig
            self._search()
            self._rebuild_rows()      # variant dropdowns appear once an entry can be found

    # ------------------------------------------------------------------ persistence
    def ensure_restored(self):
        """First time only: bring back the comparison from last time (curves and settings; the files are fetched
        again, from the 30-day cache when possible)."""
        if self._restored:
            if self._unread and self.cset.to_dict() == self._pristine:
                self._read_again()
            return
        self._restored = True
        stored = ui_settings.read_ui()
        if stored is None:
            self._unread, self._pristine = True, self.cset.to_dict()
            self.settings_unread.emit()
            return
        saved = self._saved_set(stored)
        if saved is not None and not self.cset.curves:
            self._install(saved, replace=True)

    @staticmethod
    def _saved_set(stored: dict) -> compare.CompareSet | None:
        """The comparison ui.json holds, or None when there is nothing in it to bring back."""
        raw = stored.get(LAST_KEY)
        if not isinstance(raw, dict):
            return None
        try:
            cset = compare.CompareSet.from_dict(raw)
        except ValueError:
            return None
        if cset.curves or cset.references or cset.baseline_id or compare.tilt_active(cset.tilt):
            return cset
        return None

    def _read_again(self) -> bool:
        """The first read failed: read before the first save. True when the comparison may be saved."""
        stored = ui_settings.read_ui()
        if stored is None:
            return False
        if self.cset.to_dict() != self._pristine:       # something new: keep a copy of what it replaces
            if LAST_KEY in stored and not ui_settings.keep_copy():
                return False
            self._unread = False
            return True
        self._unread = False
        saved = self._saved_set(stored)                 # nothing of the user's yet: show what the file holds
        self._as_read = self._to_save(saved or self.cset)
        if saved is not None:
            self._install(saved, replace=True)
        return False

    @staticmethod
    def _to_save(cset) -> dict:
        data = cset.to_dict()
        data["curves"] = [c for c in data["curves"] if c["kind"] != "local"]   # a local file cannot be found again
        if cset.baseline_id and not any(c["id"] == cset.baseline_id for c in data["curves"]):
            data["baseline_id"] = None
        return data

    def _save_last(self):
        if not self._restored or (self._unread and not self._read_again()):
            return
        data = self._to_save(self.cset)
        if data == self._as_read:
            return
        self._as_read = None
        ui_settings.set_setting(LAST_KEY, data)

    # ------------------------------------------------------------------ search and adding
    def _kind(self) -> str:
        return self.kind_combo.currentData()

    def _search(self):
        ws = self.workspaces[self._kind()]
        text = self.search_edit.text().strip()
        self.results.clear()
        if not ws.index:
            self.search_note.setText("Index still loading…")
            return
        self.search_note.setText("")
        if not text:
            return
        for e in squig.search_index(ws.index, text, limit=40):
            n = len(e["variants"])
            item = QListWidgetItem(e["label"] + (f"  ({n} variants)" if n > 1 else ""))
            item.setData(Qt.ItemDataRole.UserRole, e)
            self.results.addItem(item)
        if not self.results.count():
            self.search_note.setText(f"No {ws.noun} matches '{text}'.")

    def _result_clicked(self, item):
        e = item.data(Qt.ItemDataRole.UserRole)
        if isinstance(e, dict):
            self.add_entry(e)

    def _add_first_result(self):
        if self.results.count():
            self._result_clicked(self.results.item(0))

    def add_entry(self, entry: dict, variant_index: int = 0) -> compare.CurveRef:
        """Add one variant of an index entry (a squig measurement) and start downloading it."""
        self.ensure_restored()
        ref = ref_for_entry(entry, variant_index)
        return self._add_ref(ref, lambda r=ref: self._fetcher(r, entry, entry["variants"][max(0, min(variant_index, len(entry["variants"]) - 1))]))

    def _fetcher(self, ref, entry=None, variant=None):
        """A function for the worker thread that returns the Measurement for `ref` (everything it needs is resolved
        here, in the GUI thread)."""
        if ref.kind == "measurement":
            if entry is not None:
                return lambda _r, _s: squig.download_measurement(entry, variant or entry["variants"][0])
            saved = compare.entry_from_ref(ref)
            return _guarded(lambda: squig.download_measurement(saved, saved["variants"][0]))
        if ref.kind == "target":
            curve = self._target_entry(ref)
            return _guarded(lambda: target_curves.download_curve(curve))
        raise FileNotFoundError(f"'{ref.label or ref.name}' is a local file: add it again with Add file…")

    def _target_entry(self, ref) -> dict:
        for ws in self.workspaces.values():
            found = target_curves.find_curve(ws.curves, ref.name, ref.rig or None, ref.base_url or None)
            if found:
                return found
        return target_curves.curve_from_saved(ref.name, ref.reviewer, ref.rig, ref.base_url, self._kind(), ref.url)

    def _add_ref(self, ref, fetcher_factory=None, measurement=None) -> compare.CurveRef:
        existing = self.cset.find(ref)
        if existing is not None:
            self._select_ids([existing.id])
            return existing
        ref = self.cset.add(ref)
        if measurement is not None:
            self.loaded[ref.id] = measurement
        else:
            self._start_load(ref, fetcher_factory)
        self._changed()
        return ref

    def _start_load(self, ref, fetcher_factory=None):
        cid = ref.id
        self.state[cid] = "loading"
        try:
            fn = fetcher_factory() if fetcher_factory is not None else self._fetcher(ref)
        except Exception as e:  # noqa: BLE001 - shown on the row
            self.state[cid] = str(e) or type(e).__name__
            return
        self.runner.start(f"cmp-{cid}", fn, lambda m, c=cid: self._load_done(c, m),
                          lambda msg, c=cid: self._load_failed(c, msg))

    def _load_done(self, cid, m):
        ref = self.cset.get_any(cid)
        if ref is None:
            return
        self.state.pop(cid, None)
        self.loaded[cid] = m
        if getattr(m, "label", ""):
            ref.label = m.label
        if ref.kind != "measurement" or not ref.model:
            ref.model = ref.model or getattr(m, "model", "")
        self._changed()

    def _load_failed(self, cid, msg):
        if self.cset.get_any(cid) is None:
            return
        self.state[cid] = msg.split(": ", 1)[-1] if msg else "download failed"
        self._changed()

    def retry(self, cid):
        ref = self.cset.get_any(cid)
        if ref is not None:
            self._start_load(ref)
            self._changed()

    def add_target(self, curve: dict) -> compare.CurveRef:
        self.ensure_restored()
        ref = compare.ref_from_target(curve)
        return self._add_ref(ref, lambda r=ref, c=curve: (lambda _r, _s: target_curves.download_curve(c)))

    def add_reference(self, curve: dict) -> compare.CurveRef | None:
        """Add a target curve as a reference. Conversion / difference curves are refused (they are not targets)."""
        self.ensure_restored()
        if target_curves.is_rig_conversion(curve["name"]) or target_curves.is_delta(curve["name"]):
            QMessageBox.information(self, "Reference", plain(f"{curve['name']} is a conversion or difference curve, not a target. "
                                    "Use Load converter for a 711↔5128 conversion."))
            return None
        ref = compare.ref_from_target(curve)
        try:
            ref = self.cset.add_reference(ref)
        except ValueError as e:
            QMessageBox.information(self, "Reference", plain(str(e)))
            return None
        if ref.id not in self.loaded and self.state.get(ref.id) != "loading":
            self._start_load(ref, lambda c=curve: (lambda _r, _s: target_curves.download_curve(c)))
        self._changed()
        return ref

    def add_reference_dialog(self):
        ws = self.workspaces[self._kind()]
        dlg = TargetPickerDialog(ws.curves, self, "Add reference targets")
        if dlg.exec() == QDialog.DialogCode.Accepted:
            for c in dlg.chosen():
                if self.add_reference(c) is None:
                    break

    def set_reference(self, cid, rows=True, **fields):
        if self._patch({"references": {cid: fields}}):
            self._changed(rows=rows)

    def pick_ref_colour(self, cid):
        ref = self.cset.get_ref(cid)
        if ref is None:
            return
        picked = QColorDialog.getColor(QColor(ref.colour), self, "Reference colour")
        if picked.isValid():
            self.set_reference(cid, colour=picked.name().upper())

    def _on_tilt(self, change: dict):
        if self._patch({"tilt": change}):
            self._changed(rows=True, combos=False)

    def _on_tilt_reset(self):
        if self._patch({"tilt": {"reset": True}}):
            self.tilt_panel.set_values(self.cset.tilt)
            self._changed(rows=True, combos=False)

    def load_converter(self):
        if rig_converter.load_converter(self):
            self._changed()

    def add_local(self, m) -> compare.CurveRef:
        self.ensure_restored()
        return self._add_ref(compare.ref_from_local(m), measurement=m)

    def add_target_dialog(self):
        ws = self.workspaces[self._kind()]
        dlg = TargetPickerDialog(ws.curves, self)
        if dlg.exec() == QDialog.DialogCode.Accepted:
            for c in dlg.chosen():
                self.add_target(c)

    def add_file_dialog(self):
        paths, _ = QFileDialog.getOpenFileNames(self, "Add measurement files", "", "Text/CSV (*.txt *.csv)")
        for p in paths:
            try:
                self.add_local(squig.load_local_measurement(p))
            except (OSError, ValueError) as e:
                QMessageBox.critical(self, "Could not load file", plain(f"{Path(p).name}: {e}"))

    # ------------------------------------------------------------------ editing the set
    def _patch(self, patch: dict) -> bool:
        try:
            self.cset.apply_patch(patch)
        except ValueError as e:
            QMessageBox.warning(self, "Compare", plain(str(e)))
            return False
        return True

    def set_curve(self, cid, rows=True, **fields):
        """Change colour / offset_db / hidden / pinned / label of one curve and redraw."""
        if self._patch({"curves": {cid: fields}}):
            self._changed(rows=rows)

    def pick_colour(self, cid):
        ref = self.cset.get(cid)
        if ref is None:
            return
        picked = QColorDialog.getColor(QColor(ref.colour), self, "Curve colour")
        if picked.isValid():
            self.set_curve(cid, colour=picked.name().upper())

    def remove_curve(self, cid):
        if self.cset.get_any(cid) is None:
            return
        self.runner.stop(f"cmp-{cid}")
        if self.cset.get_ref(cid) is not None:
            self.cset.remove_reference(cid)
        else:
            self.cset.remove(cid)
        self.loaded.pop(cid, None)
        self.state.pop(cid, None)
        self._changed()

    def clear_curves(self):
        keep = {c.id for c in self.cset.curves if c.pinned}
        for c in list(self.cset.curves):
            if c.id not in keep:
                self.runner.stop(f"cmp-{c.id}")
        self.cset.clear(keep_pinned=True)
        keep |= {r.id for r in self.cset.references}          # Clear never touches the references
        self.loaded = {k: v for k, v in self.loaded.items() if k in keep}
        self.state = {k: v for k, v in self.state.items() if k in keep}
        self._changed()

    def entry_for(self, ref):
        """(index entry, variant position) for a measurement curve, or (None, 0) when the index lacks it."""
        if ref.kind != "measurement":
            return None, 0
        for ws in self.workspaces.values():
            found = compare.find_entry(ws.index, ref)
            if found is not None:
                return found
        return None, 0

    def switch_variant(self, cid, idx):
        """Another variant of the same measurement: same row, colour, offset and pin; the new file is fetched."""
        ref = self.cset.get(cid)
        entry, _pos = self.entry_for(ref) if ref is not None else (None, 0)
        if entry is None or not 0 <= idx < len(entry["variants"]):
            return
        new = ref_for_entry(entry, idx)
        if new.file == ref.file:
            return
        twin = self.cset.find(new)
        if twin is not None and twin is not ref:
            QMessageBox.information(self, "Compare", plain(f"{new.label} is already in the list."))
            self._rebuild_rows()
            return
        ref.variant, ref.file, ref.label = new.variant, new.file, new.label
        self.runner.stop(f"cmp-{cid}")
        self.loaded.pop(cid, None)
        self._start_load(ref, lambda e=entry, v=entry["variants"][idx]: (lambda _r, _s: squig.download_measurement(e, v)))
        self._changed()

    # ------------------------------------------------------------------ toolbar
    def _on_norm(self, *_):
        norm = {"mode": self.norm_combo.currentData(), "hz": float(self.hz_spin.value()),
                "phon": float(self.phon_spin.value())}
        self._sync_norm_widgets()
        if self._patch({"norm": norm}):
            self._changed(rows=False)

    def _sync_norm_widgets(self):
        mode = self.norm_combo.currentData()
        self.hz_spin.setVisible(mode == "hz")
        self.phon_spin.setVisible(mode == "phon")

    def _on_baseline(self, _i):
        bid = self.baseline_combo.currentData()
        if self._patch({"baseline_id": bid}):
            self._changed(rows=False, combos=False)

    def _on_smoothing(self, _i):
        if self._patch({"smoothing_oct": self.smooth_combo.currentData()}):
            self._changed(rows=False)

    def _on_channel(self, _i):
        if self._patch({"channel": self.channel_combo.currentData()}):
            self._changed(rows=False)

    def _sync_controls(self):
        """Make the toolbar show the set's settings (after an import, an opened set or a restore)."""
        n = self.cset.norm
        for w in (self.norm_combo, self.hz_spin, self.phon_spin, self.smooth_combo, self.channel_combo):
            w.blockSignals(True)
        self.norm_combo.setCurrentIndex(max(0, self.norm_combo.findData(n["mode"])))
        self.hz_spin.setValue(int(round(n["hz"])))
        self.phon_spin.setValue(int(round(n["phon"])))
        self.smooth_combo.setCurrentIndex(max(0, min(range(len(SMOOTH_ITEMS)),
                                                     key=lambda i: abs(SMOOTH_ITEMS[i][0] - self.cset.smoothing_oct))))
        self.channel_combo.setCurrentIndex(max(0, self.channel_combo.findData(self.cset.channel)))
        for w in (self.norm_combo, self.hz_spin, self.phon_spin, self.smooth_combo, self.channel_combo):
            w.blockSignals(False)
        self._sync_norm_widgets()

    def _sync_baseline_combo(self):
        combo = self.baseline_combo
        combo.blockSignals(True)
        combo.clear()
        combo.addItem("None", None)
        for c in self.cset.curves:
            combo.addItem(c.label or c.model or c.name, c.id)
        for c in self.cset.references:       # a reference is a baseline only when chosen here
            combo.addItem(f"{c.label or c.name} (reference)", c.id)
        combo.setCurrentIndex(max(0, combo.findData(self.cset.baseline_id)))
        combo.blockSignals(False)

    def _sync_channels(self):
        avail = any(s["channels_available"] for s in self.result.get("series", []) if not s["hidden"])
        model = self.channel_combo.model()
        for i in (1, 2):
            model.item(i).setEnabled(avail)
        self.channel_combo.setToolTip("" if avail else "Left and right need a measurement with separate left and "
                                      "right files; none of the visible curves has them, so every view shows the average.")

    # ------------------------------------------------------------------ drawing
    def _changed(self, rows=True, combos=True):
        self._render()
        if combos:
            self._sync_baseline_combo()
        if rows:
            self._rebuild_rows()
        self._save_last()

    def _render(self):
        try:
            self.result = compare.render(self.cset, self.loaded)
        except Exception as e:  # noqa: BLE001 - a bad curve must not blank the tab
            self.result = {"freqs": [], "series": [], "y_range": [-15, 15], "y_center": 0.0, "baseline_id": None,
                           "rig_warning": f"Could not draw the comparison: {e}", "missing": []}
        self.graph.set_result(self.result, phon=self.cset.norm["mode"] == "phon")
        warn = self.result.get("rig_warning", "")
        self.rig_lbl.setText(warn)
        self.rig_lbl.setVisible(bool(warn))
        notes = self.result.get("notes") or []
        self.note_lbl.setText("  ".join(notes))
        self.note_lbl.setVisible(bool(notes))
        self.converter_btn.setVisible(bool(warn) and not rigs.compensation_available() and "no compensation curve" in warn)
        self._sync_channels()
        self.empty_note.setVisible(not self.cset.curves)

    def _rebuild_rows(self):
        selected = self.selected_ids()
        self.curve_list.blockSignals(True)
        self.curve_list.clear()
        info = {s["id"]: s.get("imbalance") for s in self.result.get("series", [])}
        by_id = {s["id"]: s for s in self.result.get("series", [])}
        self._rebuild_references(by_id)
        for ref in self.cset.curves:
            entry, pos = self.entry_for(ref)
            row = CurveRow(self, ref, self.state.get(ref.id), entry, pos, info.get(ref.id),
                           by_id.get(ref.id, {}).get("converted", ""))
            item = QListWidgetItem()
            item.setData(Qt.ItemDataRole.UserRole, ref.id)
            item.setSizeHint(QSize(260, row.sizeHint().height() + 4))
            self.curve_list.addItem(item)
            self.curve_list.setItemWidget(item, row)
            item.setSelected(ref.id in selected)
        self.curve_list.blockSignals(False)
        self._update_handoff_buttons()

    def _rebuild_references(self, by_id: dict):
        self.ref_list.clear()
        for ref in self.cset.references:
            s = by_id.get(ref.id, {})
            row = RefRow(self, ref, self.state.get(ref.id), s.get("label", ref.label or ref.name), s.get("converted", ""))
            item = QListWidgetItem()
            item.setData(Qt.ItemDataRole.UserRole, ref.id)
            item.setSizeHint(QSize(260, row.sizeHint().height() + 2))
            self.ref_list.addItem(item)
            self.ref_list.setItemWidget(item, row)
        self.ref_empty.setVisible(not self.cset.references)
        self.add_ref_btn.setEnabled(len(self.cset.references) < compare.MAX_REFERENCES)

    def ref_widget(self, cid):
        for i in range(self.ref_list.count()):
            if self.ref_list.item(i).data(Qt.ItemDataRole.UserRole) == cid:
                return self.ref_list.itemWidget(self.ref_list.item(i))
        return None

    def row_widget(self, cid) -> CurveRow | None:
        for i in range(self.curve_list.count()):
            if self.curve_list.item(i).data(Qt.ItemDataRole.UserRole) == cid:
                return self.curve_list.itemWidget(self.curve_list.item(i))
        return None

    def selected_ids(self) -> list[str]:
        ids = [self.curve_list.item(i).data(Qt.ItemDataRole.UserRole) for i in range(self.curve_list.count())
               if self.curve_list.item(i).isSelected()]
        return ids

    def _select_ids(self, ids):
        for i in range(self.curve_list.count()):
            it = self.curve_list.item(i)
            it.setSelected(it.data(Qt.ItemDataRole.UserRole) in ids)

    # ------------------------------------------------------------------ share, import, export, saved sets
    def share_texts(self) -> tuple[str, str | None]:
        """(SquigMatch code, squig.link link or None)."""
        return compare.encode_share(self.cset), compare.squig_link(self.cset)

    def share_dialog(self):
        code, link = self.share_texts()
        ShareDialog(code, link, self).exec()

    def import_dialog(self):
        dlg = ImportDialog(self)
        if dlg.exec() == QDialog.DialogCode.Accepted and dlg.text.toPlainText().strip():
            try:
                notes = self.import_text(dlg.text.toPlainText(), dlg.mode.currentData())
            except ValueError as e:
                QMessageBox.warning(self, "Import", plain(str(e)))
                return
            if notes:
                QMessageBox.information(self, "Import", plain("\n".join(notes)))

    def import_text(self, text: str, mode: str = "replace") -> list[str]:
        """Load a SquigMatch code or a squig.link `?share=` link (names are looked up in the loaded indexes).
        Raises ValueError (message for people) for anything else. Returns notes for things that could not be used."""
        self.ensure_restored()
        t = str(text).strip()
        notes: list[str] = []
        if t.startswith(tuple(compare.SHARE_PREFIXES)):
            cset = compare.decode_share(t)
            for c in [c for c in cset.curves if c.kind == "local"]:
                cset.curves.remove(c)
                notes.append(f"'{c.label or c.name}' was a local file, which cannot be shared.")
            notes += compare.limit_curves(cset)
            if cset.baseline_id is not None and cset.get_any(cset.baseline_id) is None:
                cset.baseline_id = None
        else:
            link = compare.parse_squig_link(t)
            if link is None:
                raise ValueError("Paste a SquigMatch share code (sm2:…) or a squig.link link that has ?share= in it.")
            site, names = link
            cset = compare.CompareSet()
            if len(names) > compare.SHARE_CURVES:
                notes.append(f"Only the first {compare.SHARE_CURVES} of {len(names)} curves were kept.")
                names = names[:compare.SHARE_CURVES]
            for name in names:
                ref = self._resolve_name(site, name.strip())
                if ref is None:
                    notes.append(f"'{name.strip()}' was not found in the loaded index for {site}")
                else:
                    cset.add(ref)
            if not cset.curves:
                raise ValueError("None of the curves in that link could be found"
                                 + ("." if any(ws.index for ws in self.workspaces.values())
                                    else ": wait for the IEM / headphone index to load."))
        self._install(cset, replace=(mode != "add"))
        return notes

    def _resolve_name(self, site: str, name: str):
        key = name.casefold()
        for ws in self.workspaces.values():
            for e in ws.index:
                if compare.site_of(e.get("base_url", "")) != site:
                    continue
                for i, v in enumerate(e["variants"]):
                    if str(v["file"]).strip().casefold() == key or (i == 0 and e["model"].casefold() == key):
                        return ref_for_entry(e, i)
        return None

    def _install(self, cset: compare.CompareSet, replace: bool = True):
        """Make `cset` the comparison (or add its curves) and download every curve in it."""
        self._restored = True
        if replace:
            for c in self.cset.all_refs():
                self.runner.stop(f"cmp-{c.id}")
            self.cset, self.loaded, self.state = cset, {}, {}
            new = cset.all_refs()
        else:
            new = []
            for r in cset.curves:
                if self.cset.find(r) is None:
                    new.append(self.cset.add(r))
            for r in cset.references:
                try:
                    new.append(self.cset.add_reference(r))
                except ValueError:
                    break
        for ref in new:
            self._start_load(ref)
        self._sync_controls()
        self.tilt_panel.set_values(self.cset.tilt)
        self._changed()

    def export_png(self, path) -> bool:
        return self.graph.grab().save(str(path), "PNG")

    def export_csv(self, path) -> None:
        Path(path).write_text(compare.to_csv(self.result or compare.render(self.cset, self.loaded)), encoding="utf-8")

    def export_png_dialog(self):
        path, _ = QFileDialog.getSaveFileName(self, "Export graph", "comparison.png", "PNG image (*.png)")
        if path and not self.export_png(path):
            QMessageBox.warning(self, "Export", "The image could not be saved.")

    def export_csv_dialog(self):
        path, _ = QFileDialog.getSaveFileName(self, "Export curves", "comparison.csv", "CSV (*.csv)")
        if path:
            try:
                self.export_csv(path)
            except OSError as e:
                QMessageBox.warning(self, "Export", plain(str(e)))

    def save_set_dialog(self):
        name, ok = QInputDialog.getText(self, "Save set", "Name for this comparison:")
        if ok and name.strip():
            try:
                self.store.save(name, self.cset)
            except (ValueError, OSError) as e:
                QMessageBox.warning(self, "Save set", plain(str(e)))

    def open_set_dialog(self):
        dlg = SetsDialog(self.store, self)
        if dlg.exec() == QDialog.DialogCode.Accepted and dlg.chosen:
            try:
                self.open_set(dlg.chosen)
            except (ValueError, OSError) as e:
                QMessageBox.warning(self, "Open set", plain(str(e)))

    def find_similar_dialog(self):
        FindSimilarDialog(self, self).exec()

    def open_set(self, set_id: str):
        self._install(self.store.load(set_id), replace=True)

    # ------------------------------------------------------------------ hand-offs to the workspaces
    def _kind_of(self, ref) -> str:
        for kind, ws in self.workspaces.items():
            if ref.kind == "measurement" and compare.find_entry(ws.index, ref) is not None:
                return kind
            if ref.kind == "target" and target_curves.find_curve(ws.curves, ref.name, ref.rig or None,
                                                                 ref.base_url or None):
                return kind
        if ref.kind == "measurement" and ref.rig == squig.HEADPHONE_RIG:
            return squig.KIND_HEADPHONE
        return self._kind()

    def _handoff_ok(self, cid):
        ref, m = self.cset.get(cid), self.loaded.get(cid)
        if ref is None:
            return None
        if m is None:
            QMessageBox.information(self, "Compare", plain(f"{ref.label or ref.name} has not finished loading."))
            return None
        return ref, m

    def load_into(self, side: str, cid: str) -> str | None:
        """Put one curve on `side` of the matching workspace (what its own search + Load would do). Returns the
        workspace kind, or None when it could not be done."""
        got = self._handoff_ok(cid)
        if got is None:
            return None
        ref, m = got
        kind = self._kind_of(ref)
        ws = self.workspaces[kind]
        if ref.kind == "target":
            if side != "target":
                QMessageBox.information(self, "Compare", plain("A target curve can only be the target: there is no "
                                                         f"{ws.noun} to EQ."))
                return None
            ws.load_curve(ws._resolve_curve(ref.name, ref.reviewer, ref.rig, ref.base_url, ref.url))
            return kind
        self._put_on_side(ws, side, ref, m)
        ws._add_measurements(side, [m], True)
        return kind

    def _put_on_side(self, ws, side, ref, m):
        entry, vidx = (None, 0)
        if ref.kind == "measurement":
            found = compare.find_entry(ws.index, ref)
            entry, vidx = found if found else (compare.entry_from_ref(ref), 0)
        ws.entries[side] = entry
        ws.search[side].setText((entry.get("label") if entry else None) or m.label)
        ws._fill_variants(side, entry, vidx)

    def use_selected(self, side: str):
        ids = self.selected_ids()
        if not ids:
            QMessageBox.information(self, "Compare", "Select a curve in the list first.")
            return
        kind = self.load_into(side, ids[0])
        if kind:
            self.show_workspace(kind)

    def stack_selected(self, side: str) -> str | None:
        """Average the selected (same-kind) measurements into one side's stack of the workspace."""
        pairs = []
        for cid in self.selected_ids():
            ref, m = self.cset.get(cid), self.loaded.get(cid)
            if ref is not None and ref.kind != "target" and m is not None:
                pairs.append((ref, m))
        if len(pairs) < 2:
            QMessageBox.information(self, "Compare", "Select two or more loaded measurements to stack.")
            return None
        kind = self._kind_of(pairs[0][0])
        ws = self.workspaces[kind]
        self._put_on_side(ws, side, *pairs[0])
        ws._add_measurements(side, [m for _r, m in pairs], True)
        self.show_workspace(kind)
        return kind

    def match_selected(self) -> str | None:
        ids = self.selected_ids()
        if len(ids) != 2:
            QMessageBox.information(self, "Compare", "Select exactly two curves: the first becomes the source, "
                                                     "the second the target.")
            return None
        a, b = ids
        ref_a, ref_b = self.cset.get(a), self.cset.get(b)
        if ref_a.kind == "target":
            QMessageBox.information(self, "Compare", "The source has to be a measurement, not a target curve. "
                                                     "Select the measurement first, then the target.")
            return None
        if self._handoff_ok(a) is None or self._handoff_ok(b) is None:
            return None
        kind = self.load_into("source", a)
        if kind is None:
            return None
        if self.load_into("target", b) is None:
            return None
        ws = self.workspaces[kind]
        self.show_workspace(kind)
        self._fit_when_ready(ws)
        return kind

    def _fit_when_ready(self, ws, tries=0):
        """A target curve downloads in the workspace first; the fit starts when that has finished."""
        if ws.runner.is_running("target") and tries < 200:
            QTimer.singleShot(100, lambda: self._fit_when_ready(ws, tries + 1))
            return
        ws._start_fit()

    def _update_handoff_buttons(self):
        ids = self.selected_ids()
        refs = [self.cset.get(i) for i in ids]
        one = len(ids) == 1
        self.use_source_btn.setEnabled(one and refs[0] is not None and refs[0].kind != "target")
        self.use_target_btn.setEnabled(one)
        self.match_btn.setEnabled(len(ids) == 2 and refs[0] is not None and refs[0].kind != "target")
        stackable = len(ids) >= 2 and all(r is not None and r.kind != "target" for r in refs)
        self.stack_source_btn.setEnabled(stackable)
        self.stack_target_btn.setEnabled(stackable)

    def _row_menu(self, pos):
        item = self.curve_list.itemAt(pos)
        if item is None:
            return
        cid = item.data(Qt.ItemDataRole.UserRole)
        if cid not in self.selected_ids():
            self._select_ids([cid])
        ids = self.selected_ids()
        ref = self.cset.get(cid)
        menu = QMenu(self)
        a = menu.addAction("Use as source", lambda: self.use_selected("source"))
        a.setEnabled(len(ids) == 1 and ref.kind != "target")
        menu.addAction("Use as target", lambda: self.use_selected("target")).setEnabled(len(ids) == 1)
        menu.addAction("Match A to B (first = source, second = target)", self.match_selected).setEnabled(len(ids) == 2)
        stackable = len(ids) >= 2 and all(self.cset.get(i).kind != "target" for i in ids)
        menu.addAction("Stack these into the source", lambda: self.stack_selected("source")).setEnabled(stackable)
        menu.addAction("Stack these into the target", lambda: self.stack_selected("target")).setEnabled(stackable)
        menu.addSeparator()
        is_base = self.cset.baseline_id == cid
        menu.addAction("Clear baseline" if is_base else "Use as baseline",
                       lambda: self._set_baseline(None if is_base else cid))
        menu.addAction("Remove", lambda: [self.remove_curve(i) for i in ids])
        menu.exec(self.curve_list.viewport().mapToGlobal(pos))

    def _set_baseline(self, cid):
        if self._patch({"baseline_id": cid}):
            self._changed(rows=False)
