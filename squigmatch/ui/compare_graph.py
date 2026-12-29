"""The Compare tab's graph: any number of curves on one chart, drawn from `compare.render()['series']`.

It reuses ResponseGraph's axis style (log frequency axis, the same ticks, shaded range names, theme colours) and its
zoom view box; ResponseGraph itself is untouched. Targets are dashed, hidden curves are not drawn. Hovering shows a
vertical line and a small panel with every visible curve's value at the cursor; with a baseline set the values are
differences ("vs <baseline>").
"""
from __future__ import annotations

import html
import math

import numpy as np
import pyqtgraph as pg
from PyQt6.QtCore import Qt
from PyQt6.QtWidgets import QVBoxLayout, QWidget

from . import plot_style, glass_paint, style
from .graph import RANGES, X_MAX, X_MIN, ResponseGraph, _GraphViewBox, _pen, y_ticks


class CompareGraph(QWidget):
    def __init__(self, parent=None):
        super().__init__(parent)
        pg.setConfigOptions(antialias=True)
        self.zoomed = False
        self._result: dict = {}
        self._phon = False
        self._freqs = np.array([])
        self._lx = np.array([])
        self.items: dict[str, pg.PlotDataItem] = {}      # series id -> its curve (visible series only)
        self._series: dict[str, dict] = {}
        v = QVBoxLayout(self)
        v.setContentsMargins(0, 0, 0, 0)
        self.view = pg.GraphicsLayoutWidget()
        glass_paint.set_plot_background(self.view)
        self.view.ci.setContentsMargins(0, 0, 6, 0)
        self.plot = self.view.addPlot(row=0, col=0, viewBox=_GraphViewBox(self, y_zoom=True))
        ResponseGraph._style_plot(self, self.plot)     # only uses `p`: the same axes, grid and ticks as Match
        self.plot.vb.sigRangeChangedManually.connect(lambda *_: self._mark_zoomed())
        self.plot.vb.sigYRangeChanged.connect(lambda *_: self._sync_ticks())
        self.plot.getAxis("left").setWidth(52)
        v.addWidget(self.view, stretch=1)

        for i, (_name, f1, f2) in enumerate(RANGES):
            if i % 2:
                shade = pg.LinearRegionItem(values=(math.log10(f1), math.log10(f2)), movable=False,
                                            brush=pg.mkBrush(255, 255, 255, 7), pen=pg.mkPen(None))
                shade.setZValue(-10)
                self.plot.addItem(shade, ignoreBounds=True)
        self.range_labels = []
        self._dividers = []
        font = style.font("caption")
        for name, f1, f2 in RANGES:
            t = pg.TextItem(name, color=style.TEXT_3, anchor=(0.5, 0.0))
            t.setFont(font)
            self.plot.addItem(t, ignoreBounds=True)
            self.range_labels.append((t, math.log10(math.sqrt(f1 * f2))))
            if f1 > 20:
                line = pg.InfiniteLine(pos=math.log10(f1), angle=90, pen=plot_style.divider_pen())
                self._dividers.append(line)
                self.plot.addItem(line, ignoreBounds=True)
        self.zero_line = pg.InfiniteLine(pos=0, angle=0, pen=pg.mkPen(style.hexa(style.INK, 0.2), width=1))
        self.plot.addItem(self.zero_line, ignoreBounds=True)
        self.vline = pg.InfiniteLine(angle=90, movable=False, pen=pg.mkPen(style.hexa(style.INK, 0.35), width=1))
        self.vline.setVisible(False)
        self.plot.addItem(self.vline, ignoreBounds=True)
        self.dots = pg.ScatterPlotItem(size=8, pen=pg.mkPen(style.CARD, width=2))
        self.dots.setZValue(20)
        self.plot.addItem(self.dots, ignoreBounds=True)
        self.panel = pg.TextItem(anchor=(0.0, 0.0), fill=pg.mkBrush(style.hexa(style.CARD, 0.92)),
                                 border=pg.mkPen(style.SEPARATOR))
        self.panel.setZValue(30)
        self.panel.setVisible(False)
        self.plot.addItem(self.panel, ignoreBounds=True)
        self.view.scene().sigMouseMoved.connect(self._on_mouse)
        self._sync_ticks()
        style.on_look(self, self.restyle)

    def restyle(self) -> None:
        """The look changed: the axes, grid lines, labels, hover items and the left axis label, again; the curves
        keep their own colours (they belong to the data)."""
        plot_style.style_axes(self.plot)
        for t, _lx in self.range_labels:
            t.setColor(style.TEXT_3)
        for line in self._dividers:
            line.setPen(plot_style.divider_pen())
        self.zero_line.setPen(pg.mkPen(style.hexa(style.INK, 0.2), width=1))
        self.vline.setPen(pg.mkPen(style.hexa(style.INK, 0.35), width=1))
        self.dots.setPen(pg.mkPen(style.CARD, width=2))
        self.panel.fill = pg.mkBrush(style.hexa(style.CARD, 0.92))
        self.panel.border = pg.mkPen(style.SEPARATOR)
        self.panel.update()
        self.plot.getAxis("left").setLabel(html.escape(self.y_label()), color=style.TEXT_3)

    # ------------------------------------------------------------------ view
    def _mark_zoomed(self):
        self.zoomed = True

    def reset_view(self):
        self.zoomed = False
        self._autoscale()

    # ------------------------------------------------------------------ data
    def set_result(self, result: dict, phon: bool = False):
        """Draw a `compare.render()` result (any number of series; hidden ones are skipped)."""
        self._result = result or {}
        self._phon = phon
        for item in self.items.values():
            self.plot.removeItem(item)
        self.items = {}
        self._freqs = np.asarray(self._result.get("freqs", []), dtype=np.float64)
        self._lx = np.log10(self._freqs) if self._freqs.size else np.array([])
        self._series = {}
        for s in self._result.get("series", []):
            if s.get("hidden"):
                continue
            db = np.asarray([np.nan if v is None else v for v in s["db"]], dtype=np.float64)
            self._series[s["id"]] = dict(s, db=db)
            pen = _pen(s["colour"], 2.0, dash=bool(s.get("dashed")))
            item = self.plot.plot(self._freqs, db, pen=pen, connect="finite")
            item.setZValue(5)
            self.items[s["id"]] = item
        self.zero_line.setValue(float(self._result.get("y_center", 0.0)))
        self.plot.getAxis("left").setLabel(html.escape(self.y_label()), color=style.TEXT_3)
        self.vline.setVisible(False)
        self.dots.clear()
        self.panel.setVisible(False)
        self._autoscale()

    def baseline_label(self) -> str:
        bid = self._result.get("baseline_id")
        for s in self._result.get("series", []):
            if s["id"] == bid:
                return s["label"]
        return ""

    def y_label(self) -> str:
        if self._result.get("baseline_id"):
            return f"dB vs {self.baseline_label()}"
        return "dB (phon)" if self._phon else "dB"

    def plotted(self, cid: str):
        """The y data drawn for a curve (None when it is hidden or missing)."""
        item = self.items.get(cid)
        return None if item is None else np.asarray(item.yData)

    def is_dashed(self, cid: str) -> bool:
        item = self.items.get(cid)
        return item is not None and item.opts["pen"].style() == Qt.PenStyle.DashLine

    def _autoscale(self):
        if not self.zoomed:
            lo, hi = self._result.get("y_range") or (-15.0, 15.0)
            self.plot.setXRange(X_MIN, X_MAX, padding=0.0)
            self.plot.setYRange(lo, hi, padding=0.0)
        self._sync_ticks()

    def _sync_ticks(self):
        lo, hi = self.plot.viewRange()[1]
        ticks = y_ticks(lo, hi)
        if not self._result.get("baseline_id"):
            ticks = [(v, s.lstrip("+")) for v, s in ticks]
        self.plot.getAxis("left").setTicks([ticks, []])
        for t, x in self.range_labels:
            t.setPos(x, hi - (hi - lo) * 0.015)

    # ------------------------------------------------------------------ hover
    def values_at(self, freq_hz: float) -> list[tuple[str, str, float]]:
        """(label, colour, dB) of every visible curve at the grid point nearest `freq_hz`. With a baseline the dB are
        already differences from it (the render result is baseline-subtracted)."""
        if not self._freqs.size:
            return []
        i = int(np.clip(np.searchsorted(self._lx, math.log10(max(freq_hz, 1.0))), 0, self._freqs.size - 1))
        return [(s["label"], s["colour"], float(s["db"][i])) for s in self._series.values()
                if math.isfinite(float(s["db"][i]))]

    def hover_html(self, freq_hz: float) -> str:
        f = float(self._freqs[int(np.clip(np.searchsorted(self._lx, math.log10(max(freq_hz, 1.0))),
                                          0, self._freqs.size - 1))]) if self._freqs.size else freq_hz
        head = f"{f / 1000:.2f} kHz" if f >= 1000 else f"{f:.0f} Hz"
        base = self.baseline_label()
        if base:
            head += f" &nbsp;<span style='color:{style.TEXT_3}'>vs {html.escape(base)}</span>"
        rows = [f"<div style='color:{style.TEXT}; font-weight:600'>{head}</div>"]
        for label, colour, db in self.values_at(f):
            rows.append(f"<div><span style='color:{colour}'>●</span> "
                        f"<span style='color:{style.TEXT}'>{db:+.1f} dB</span> "
                        f"<span style='color:{style.TEXT_3}'>{html.escape(label)}</span></div>")
        return "".join(rows)

    def _on_mouse(self, pos):
        inside = self.plot.sceneBoundingRect().contains(pos) and bool(self._series)
        self.vline.setVisible(inside)
        self.panel.setVisible(inside)
        if not inside:
            self.dots.clear()
            return
        pt = self.plot.vb.mapSceneToView(pos)
        x = float(np.clip(pt.x(), X_MIN, X_MAX))
        f = 10 ** x
        i = int(np.clip(np.searchsorted(self._lx, x), 0, self._freqs.size - 1))
        lx = float(self._lx[i])
        self.vline.setPos(lx)
        self.dots.setData([{"pos": (lx, float(s["db"][i])), "brush": pg.mkBrush(s["colour"])}
                           for s in self._series.values() if math.isfinite(float(s["db"][i]))])
        self.panel.setHtml(self.hover_html(f))
        (x0, x1), (y0, y1) = self.plot.viewRange()
        right_half = lx > (x0 + x1) / 2
        self.panel.setAnchor((1.0 if right_half else 0.0, 0.0))
        self.panel.setPos(lx + (-0.02 if right_half else 0.02) * (x1 - x0), y1 - (y1 - y0) * 0.06)

    def leaveEvent(self, ev):  # noqa: N802 - Qt API
        self.vline.setVisible(False)
        self.panel.setVisible(False)
        self.dots.clear()
        super().leaveEvent(ev)
