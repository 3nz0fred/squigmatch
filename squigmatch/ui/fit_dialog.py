"""The fit preview: shows what a write to a USB DAC will really store (hwpeq.service.FitPlan) before anything is sent.

The device has its own limits (band count, gain, Q and frequency steps, filter types), so an EQ is often adjusted on
the way. This dialog draws the original and the device version together, says in plain words what changed, and lets
the user write it, open the device version in the EQ editor, or cancel.
"""
from __future__ import annotations

import math

import numpy as np
import pyqtgraph as pg
from PyQt6.QtCore import QRegularExpression, Qt
from PyQt6.QtGui import QRegularExpressionValidator, QValidator
from PyQt6.QtWidgets import (
    QAbstractItemView, QComboBox, QDialog, QHBoxLayout, QHeaderView, QLabel, QLineEdit, QTableWidget,
    QTableWidgetItem, QVBoxLayout,
)

from .. import dsp
from ..hwpeq import service as hw_service
from . import plot_style, glass_paint, style
from .graph import MAJOR_HZ, MINOR_HZ, RANGES, X_MAX, X_MIN
from .widgets import button, label

WRITE, EDITOR = "write", "editor"
NAMING_MODES = (("auto", "Auto"), ("manual", "Manual"), ("off", "Off"))


class _Utf8ByteValidator(QValidator):
    """Hard-blocks typing past `max_bytes` UTF-8 bytes (e.g. Qudelix 32-byte slot names)."""

    def __init__(self, max_bytes: int, parent=None):
        super().__init__(parent)
        self._max_bytes = max(1, int(max_bytes))

    def validate(self, text: str, pos: int):  # noqa: N802 - Qt API
        if len(text.encode("utf-8")) <= self._max_bytes:
            return (QValidator.State.Acceptable, text, pos)
        return (QValidator.State.Invalid, text, pos)


def configure_slot_name_edit(edit: QLineEdit, info) -> tuple[int, str, str]:
    """Enforce the device's hard character/byte limit & allowed character set on `edit`.

    Returns `(max_len, charset, advice)`.
    """
    max_len, charset, advice = hw_service.hardware_slot_name_rule(info)
    edit.setMaxLength(max_len)
    if charset == "word":
        edit.setValidator(QRegularExpressionValidator(QRegularExpression(r"[A-Za-z0-9_]*"), edit))
    elif charset == "ascii":
        edit.setValidator(QRegularExpressionValidator(QRegularExpression(r"[\x20-\x7E]*"), edit))
    elif charset == "utf8":
        edit.setValidator(_Utf8ByteValidator(max_len, edit))
    else:
        edit.setValidator(None)
    return max_len, charset, advice


def slot_name_usage_text(text: str, max_len: int, charset: str, advice: str, *, suffix: str = "") -> str:
    used = len(text.encode("utf-8")) if charset == "utf8" else len(text)
    unit = "bytes" if charset == "utf8" else "chars"
    extra = f" · {suffix}" if suffix else ""
    return f"{used} / {max_len} {unit} · {advice}{extra}"


class SlotRenameDialog(QDialog):
    """Rename a slot with live character/byte counter and hard enforcement of device limits."""

    def __init__(self, info, slot, current_name: str, parent=None):
        super().__init__(parent)
        self.info, self.slot = info, slot
        self.setWindowTitle("Rename slot")
        self.setMinimumWidth(420)
        v = QVBoxLayout(self)
        v.setContentsMargins(20, 18, 20, 16)
        v.setSpacing(10)

        hw_limit = hw_service.hardware_slot_name_limit(info)
        where = f"saved to {info.model}" if hw_limit > 0 else "kept on this computer only"
        v.addWidget(label(f"Name for {slot.name} ({where}):", "secondary", wrap=True))

        self.name_edit = QLineEdit()
        self._max_len, self._charset, self._advice = configure_slot_name_edit(self.name_edit, info)
        initial = hw_service.sanitize_slot_name(current_name, info)
        self.name_edit.setText(initial)
        self.name_edit.selectAll()
        self.name_edit.setPlaceholderText(f"Leave empty for default ({slot.name})")
        v.addWidget(self.name_edit)

        self.counter_lbl = label("", "caption", wrap=True)
        v.addWidget(self.counter_lbl)
        self.name_edit.textChanged.connect(self._update_counter)
        self._update_counter(self.name_edit.text())

        row = QHBoxLayout()
        row.setSpacing(8)
        row.addStretch(1)
        self.cancel_btn = button("Cancel", self.reject)
        self.ok_btn = button("Save", self.accept, "primary")
        self.ok_btn.setDefault(True)
        row.addWidget(self.cancel_btn)
        row.addWidget(self.ok_btn)
        v.addSpacing(2)
        v.addLayout(row)

    def _update_counter(self, text: str) -> None:
        self.counter_lbl.setText(
            slot_name_usage_text(text, self._max_len, self._charset, self._advice, suffix="empty = default")
        )

    @property
    def entered_name(self) -> str:
        return hw_service.sanitize_slot_name(self.name_edit.text(), self.info)

    def showEvent(self, event):  # noqa: N802 - Qt API
        super().showEvent(event)
        style.dark_title_bar(self)
        self.name_edit.setFocus()


def hz_text(hz: float) -> str:
    return f"{hz / 1000:.1f} kHz".replace(".0 kHz", " kHz") if hz >= 1000 else f"{hz:.0f} Hz"


def summary_text(plan) -> str:
    if plan.max_db < 0.05:
        return "The device stores this EQ exactly as it is."
    return (f"Within {plan.rms_db:.1f} dB on average, worst {plan.max_db:.1f} dB at {hz_text(plan.max_at_hz)}")


class FitDialog(QDialog):
    """`choice` is WRITE, EDITOR or None after exec()."""

    def __init__(self, plan, info, slot_name: str, parent=None, *, slots=None, selected_slot_id: int | None = None,
                 suggested_name: str = "", naming_mode: str = "off", on_naming_mode_changed=None):
        super().__init__(parent)
        self.plan, self.info, self.slot_name = plan, info, slot_name
        self.selected_slot_id: int | None = selected_slot_id
        self.choice: str | None = None
        self._on_naming_mode_changed = on_naming_mode_changed
        self.setWindowTitle(f"Write to {slot_name}")
        self.setMinimumWidth(640)
        v = QVBoxLayout(self)
        v.setContentsMargins(22, 20, 22, 18)
        v.setSpacing(10)

        exact = bool(getattr(plan, "exact", False))
        self.heading = label("Ready to write" if exact else f"Fitted to the {info.model}'s limits")
        self.heading.setStyleSheet(f"font-family: '{style.FONT_DISPLAY}', '{style.FONT}'; {style.type_css('heading', 700)}")   # no colour in it: nothing to restyle
        v.addWidget(self.heading)
        self.summary = label(summary_text(plan), "secondary")
        v.addWidget(self.summary)

        self.plot = self._build_plot()
        v.addWidget(self.plot)

        self.reasons_lbl = QLabel()
        self.reasons_lbl.setWordWrap(True)
        reasons = list(getattr(plan, "reasons", []) or [])
        if reasons:
            items = "".join(f"<li style='margin-bottom:3px'>{_esc(r)}</li>" for r in reasons)
            self.reasons_lbl.setText(f"<ul style='margin:0; padding-left:16px'>{items}</ul>")
        self.reasons_lbl.setVisible(bool(reasons))
        v.addWidget(self.reasons_lbl)

        eq = plan.device
        caption = label(f"On the device: {len(eq.bands)} band(s), pre-gain {eq.pregain:+.1f} dB", "sectionLabel")
        v.addWidget(caption)
        self.table = QTableWidget(len(eq.bands), 5)
        self.table.setHorizontalHeaderLabels(["#", "Type", "Frequency", "Gain", "Q"])
        self.table.setEditTriggers(QAbstractItemView.EditTrigger.NoEditTriggers)
        self.table.setSelectionMode(QAbstractItemView.SelectionMode.NoSelection)
        self.table.verticalHeader().setVisible(False)
        self.table.verticalHeader().setDefaultSectionSize(24)
        self.table.horizontalHeader().setSectionResizeMode(QHeaderView.ResizeMode.Stretch)
        for r, b in enumerate(eq.bands):
            for c, text in enumerate((str(r + 1), b.type, f"{b.fc:.0f} Hz", f"{b.gain:+.1f} dB", f"{b.q:.2f}")):
                self.table.setItem(r, c, QTableWidgetItem(text))
        self.table.setFixedHeight(min(max(len(eq.bands), 1), 6) * 24 + 34)
        v.addWidget(self.table)

        self.note = label(f"{slot_name}'s current EQ is backed up first, and the write is read back to check it.",
                          "caption", wrap=True)
        v.addWidget(self.note)

        self.slot_combo: QComboBox | None = None
        slot_items = list(slots or [])
        if len(slot_items) > 1:
            srow = QHBoxLayout()
            srow.setSpacing(8)
            srow.addWidget(label("Target slot", "secondary"))
            self.slot_combo = QComboBox()
            sel_idx = 0
            for i, (sid, sname) in enumerate(slot_items):
                self.slot_combo.addItem(sname, sid)
                if selected_slot_id is not None and sid == selected_slot_id:
                    sel_idx = i
            self.slot_combo.setCurrentIndex(sel_idx)
            self.selected_slot_id = self.slot_combo.currentData()
            self.slot_name = self.slot_combo.currentText()
            self.slot_combo.currentIndexChanged.connect(self._on_slot_changed)
            srow.addWidget(self.slot_combo, stretch=1)
            v.addLayout(srow)

        self.naming_mode_combo: QComboBox | None = None
        self.name_edit: QLineEdit | None = None
        self.name_counter_lbl: QLabel | None = None
        self._auto_slot_name: str = hw_service.suggest_slot_name(suggested_name, info)
        self._name_max_len, self._name_charset, self._name_advice = hw_service.hardware_slot_name_rule(info)
        if any(s.writable for s in info.slots):
            nrow = QHBoxLayout()
            nrow.setSpacing(8)
            nrow.addWidget(label("Slot name", "secondary"))
            self.naming_mode_combo = QComboBox()
            mode_clean = naming_mode if naming_mode in ("auto", "manual", "off") else "off"
            sel_mode_idx = 0
            for idx, (mkey, mlabel) in enumerate(NAMING_MODES):
                self.naming_mode_combo.addItem(mlabel, mkey)
                if mkey == mode_clean:
                    sel_mode_idx = idx
            self.naming_mode_combo.setCurrentIndex(sel_mode_idx)
            self.naming_mode_combo.setToolTip(
                "Auto: shorten the match/preset name to fit the device limit · "
                "Manual: type your own name · Off: keep the slot's current name"
            )
            self.name_edit = QLineEdit()
            configure_slot_name_edit(self.name_edit, info)
            if self._auto_slot_name:
                self.name_edit.setText(self._auto_slot_name)
            self.name_edit.textEdited.connect(self._on_name_edited)
            self.name_edit.textChanged.connect(self._sync_name_counter)
            self.naming_mode_combo.currentIndexChanged.connect(self._on_naming_mode_changed_ui)
            nrow.addWidget(self.naming_mode_combo)
            nrow.addWidget(self.name_edit, stretch=1)
            v.addLayout(nrow)
            self.name_counter_lbl = label("", "caption", wrap=True)
            v.addWidget(self.name_counter_lbl)
            self._apply_naming_mode(notify=False)

        row = QHBoxLayout()
        row.setSpacing(8)
        self.cancel_btn = button("Cancel", self.reject)
        self.editor_btn = button("Open device version in EQ editor", lambda: self._pick(EDITOR), None,
                                 "Load what the device would store into the EQ editor instead of writing it")
        self.write_btn = button(f"Write to {self.slot_name}", lambda: self._pick(WRITE), "primary")
        self.write_btn.setDefault(True)
        row.addWidget(self.editor_btn)
        row.addStretch(1)
        row.addWidget(self.cancel_btn)
        row.addWidget(self.write_btn)
        v.addSpacing(4)
        v.addLayout(row)

    @property
    def naming_mode(self) -> str:
        if self.naming_mode_combo is None:
            return "off"
        return str(self.naming_mode_combo.currentData() or "off")

    @property
    def chosen_slot_name(self) -> str | None:
        if self.name_edit is None:
            return None
        mode = self.naming_mode
        if mode == "off":
            return None
        val = hw_service.sanitize_slot_name(self.name_edit.text(), self.info)
        return val if val else None

    def _on_name_edited(self, _txt: str) -> None:
        if self.naming_mode_combo is not None and self.naming_mode != "manual":
            idx = self.naming_mode_combo.findData("manual")
            if idx >= 0:
                self.naming_mode_combo.setCurrentIndex(idx)
        self._sync_name_counter()

    def _on_naming_mode_changed_ui(self, _idx: int) -> None:
        self._apply_naming_mode(notify=True)

    def _apply_naming_mode(self, *, notify: bool) -> None:
        if self.name_edit is None:
            return
        mode = self.naming_mode
        if mode == "off":
            self.name_edit.setEnabled(False)
            self.name_edit.setPlaceholderText("Off — keeping current slot name")
        elif mode == "auto":
            self.name_edit.setEnabled(True)
            self.name_edit.blockSignals(True)
            self.name_edit.setText(self._auto_slot_name)
            self.name_edit.blockSignals(False)
            self.name_edit.setPlaceholderText(
                f"Auto-shortened (max {self._name_max_len}) — or type to switch to Manual"
                if self._auto_slot_name else "No match/preset name — keeping current slot name (or type for Manual)"
            )
        else:
            self.name_edit.setEnabled(True)
            unit = "bytes" if self._name_charset == "utf8" else "chars"
            self.name_edit.setPlaceholderText(f"Type slot name (max {self._name_max_len} {unit})")
        self._sync_name_counter()
        if notify and callable(self._on_naming_mode_changed):
            self._on_naming_mode_changed(mode)

    def _sync_name_counter(self, *_args) -> None:
        if self.name_counter_lbl is None or self.name_edit is None:
            return
        mode = self.naming_mode
        if mode == "off":
            self.name_counter_lbl.setText(f"Off · Keeps current slot name ({self._name_advice})")
            return
        txt = self.name_edit.text()
        if mode == "auto":
            suffix = "auto-shortened" if txt.strip() else "no match/preset name, keeps current name"
        else:
            suffix = "manual"
        self.name_counter_lbl.setText(
            slot_name_usage_text(txt, self._name_max_len, self._name_charset, self._name_advice, suffix=suffix)
        )

    def _on_slot_changed(self, _idx: int) -> None:
        if self.slot_combo is None:
            return
        self.selected_slot_id = self.slot_combo.currentData()
        self.slot_name = self.slot_combo.currentText()
        self.setWindowTitle(f"Write to {self.slot_name}")
        self.note.setText(f"{self.slot_name}'s current EQ is backed up first, and the write is read back to check it.")
        self.write_btn.setText(f"Write to {self.slot_name}")

    def _pick(self, choice: str) -> None:
        self.choice = choice
        self.accept()

    def _build_plot(self):
        plan = self.plan
        w = pg.PlotWidget()
        glass_paint.set_plot_background(w)
        w.setFixedHeight(230)
        plot = w.getPlotItem()
        plot.setMenuEnabled(False)
        plot.setMouseEnabled(x=False, y=False)
        plot.hideButtons()
        plot.showGrid(x=True, y=True, alpha=0.09)
        font = style.font("caption")
        plot_style.style_axes(plot)
        for name in ("left", "bottom"):
            ax = plot.getAxis(name)
            ax.setTickFont(font)
            ax.setStyle(tickLength=0, tickTextOffset=8)
        plot.getAxis("left").setWidth(40)
        plot.getAxis("bottom").setTicks([[(math.log10(f), s) for f, s in MAJOR_HZ],
                                         [(math.log10(f), "") for f in MINOR_HZ]])
        x = np.log10(dsp.FREQ_GRID)
        a = np.asarray(plan.original_db, dtype=float)
        b = np.asarray(plan.device_db, dtype=float)
        if a.size and b.size:
            b = b - float(np.mean(b - a))   # the plan compares the shapes: the overall level is the pre-gain's job
        peak = float(max(np.max(np.abs(a)), np.max(np.abs(b)))) if a.size and b.size else 0.0
        lim = 12 if peak <= 11.5 else 24 if peak <= 23.5 else 30
        plot.disableAutoRange()
        plot.setXRange(X_MIN, X_MAX, padding=0.0)
        plot.setYRange(-lim, lim, padding=0.0)
        step = lim / 2
        plot.getAxis("left").setTicks([[(t, f"{t:+.0f}" if t else "0") for t in (-lim, -step, 0.0, step, lim)]])
        self._zero_line = pg.InfiniteLine(pos=0, angle=0, pen=plot_style.zero_pen())
        plot.addItem(self._zero_line)
        self._dividers, self._region_labels = [], []
        # frequency regions: every other one faintly lit, names along the top (same look as the main graph)
        label_font = style.font("caption")   # along the bottom edge: the legend owns the top right
        for i, (name, f1, f2) in enumerate(RANGES):
            if i % 2:
                shade = pg.LinearRegionItem(values=(math.log10(f1), math.log10(f2)), movable=False,
                                            brush=pg.mkBrush(255, 255, 255, 7), pen=pg.mkPen(None))
                shade.setZValue(-10)
                plot.addItem(shade, ignoreBounds=True)
            if f1 > 20:
                line = pg.InfiniteLine(pos=math.log10(f1), angle=90, pen=plot_style.divider_pen())
                self._dividers.append(line)
                plot.addItem(line, ignoreBounds=True)
            t = pg.TextItem(name, color=style.TEXT_3, anchor=(0.5, 1.0))
            self._region_labels.append(t)
            t.setFont(label_font)
            t.setPos(math.log10(math.sqrt(f1 * f2)), -lim * 0.97)
            plot.addItem(t, ignoreBounds=True)
        ca, cb = pg.PlotCurveItem(x, a), pg.PlotCurveItem(x, b)
        self._fill = pg.FillBetweenItem(ca, cb, brush=pg.mkBrush(style.hexa(style.TERTIARY, 0.28)))
        plot.addItem(self._fill)
        self._ca, self._cb = ca, cb
        ca.setPen(pg.mkPen(style.TEXT_2, width=2, style=Qt.PenStyle.DashLine))
        cb.setPen(pg.mkPen(style.ACCENT, width=3))
        ca.setZValue(2)
        cb.setZValue(3)
        plot.addItem(ca)
        plot.addItem(cb)
        legend = pg.LegendItem(offset=(-10, 8), labelTextColor=style.TEXT_2, brush=pg.mkBrush(style.hexa(style.CARD, 0.8)),
                               pen=pg.mkPen(None))
        legend.setParentItem(plot.vb)
        legend.addItem(ca, "Your EQ")
        legend.addItem(cb, "On the device")
        self.legend = legend
        self._plot_widget = w
        style.on_look(self, self.restyle)
        return w

    def restyle(self) -> None:
        """The look changed: the chart's axes, lines, fill and legend take the new theme's colours."""
        plot = self._plot_widget.getPlotItem()
        plot_style.style_axes(plot)
        self._zero_line.setPen(plot_style.zero_pen())
        for line in self._dividers:
            line.setPen(plot_style.divider_pen())
        for t in self._region_labels:
            t.setColor(style.TEXT_3)
        self._fill.setBrush(pg.mkBrush(style.hexa(style.TERTIARY, 0.28)))
        self._ca.setPen(pg.mkPen(style.TEXT_2, width=2, style=Qt.PenStyle.DashLine))
        self._cb.setPen(pg.mkPen(style.ACCENT, width=3))
        self.legend.setBrush(pg.mkBrush(style.hexa(style.CARD, 0.8)))
        self.legend.setLabelTextColor(style.TEXT_2)

    def showEvent(self, event):  # noqa: N802 - Qt API
        super().showEvent(event)
        style.dark_title_bar(self)


def _esc(text: str) -> str:
    return str(text).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
