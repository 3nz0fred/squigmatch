"""The fit preview: shows what a write to a USB DAC will really store (hwpeq.service.FitPlan) before anything is sent.

The device has its own limits (band count, gain, Q and frequency steps, filter types), so an EQ is often adjusted on
the way. This dialog draws the original and the device version together, says in plain words what changed, and lets
the user write it, open the device version in the EQ editor, or cancel.
"""
from __future__ import annotations

import math

import numpy as np
import pyqtgraph as pg
from PyQt6.QtCore import Qt
from PyQt6.QtWidgets import (
    QAbstractItemView, QDialog, QHBoxLayout, QHeaderView, QLabel, QTableWidget, QTableWidgetItem, QVBoxLayout,
)

from .. import dsp
from . import plot_style, glass_paint, style
from .graph import MAJOR_HZ, MINOR_HZ, RANGES, X_MAX, X_MIN
from .widgets import button, label

WRITE, EDITOR = "write", "editor"


def hz_text(hz: float) -> str:
    return f"{hz / 1000:.1f} kHz".replace(".0 kHz", " kHz") if hz >= 1000 else f"{hz:.0f} Hz"


def summary_text(plan) -> str:
    if plan.max_db < 0.05:
        return "The device stores this EQ exactly as it is."
    return (f"Within {plan.rms_db:.1f} dB on average, worst {plan.max_db:.1f} dB at {hz_text(plan.max_at_hz)}")


class FitDialog(QDialog):
    """`choice` is WRITE, EDITOR or None after exec()."""

    def __init__(self, plan, info, slot_name: str, parent=None):
        super().__init__(parent)
        self.plan, self.info, self.slot_name = plan, info, slot_name
        self.choice: str | None = None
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

        row = QHBoxLayout()
        row.setSpacing(8)
        self.cancel_btn = button("Cancel", self.reject)
        self.editor_btn = button("Open device version in EQ editor", lambda: self._pick(EDITOR), None,
                                 "Load what the device would store into the EQ editor instead of writing it")
        self.write_btn = button(f"Write to {slot_name}", lambda: self._pick(WRITE), "primary")
        self.write_btn.setDefault(True)
        row.addWidget(self.editor_btn)
        row.addStretch(1)
        row.addWidget(self.cancel_btn)
        row.addWidget(self.write_btn)
        v.addSpacing(4)
        v.addLayout(row)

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
