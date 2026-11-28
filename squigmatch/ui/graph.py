"""The frequency-response graph.

Two charts share one frequency axis:
  * the response: target, source and source + EQ (the curve that should sit on the target),
  * underneath, what the EQ does (filled) and the error that remains, on their own scale.
Keeping the EQ and the error off the main chart is what makes it readable: the three response curves no
longer fight with curves that live around 0 dB. Each scale fits itself to the data, so even a ±30 dB
difference stays on screen. Click a legend chip to hide a curve; hover for exact values.
"""
from __future__ import annotations

import math

import numpy as np
import pyqtgraph as pg
from PyQt6.QtCore import Qt
from PyQt6.QtGui import QFont
from PyQt6.QtWidgets import QHBoxLayout, QLabel, QPushButton, QVBoxLayout, QWidget

from ..dsp import FREQ_GRID, LOG2_GRID
from . import style

LX = np.log10(FREQ_GRID)
X_MIN, X_MAX = math.log10(20), math.log10(20000)
MAJOR_HZ = [(20, "20"), (50, "50"), (100, "100"), (200, "200"), (500, "500"), (1000, "1k"), (2000, "2k"),
            (5000, "5k"), (10000, "10k"), (20000, "20k")]
MINOR_HZ = [m * d for d in (10, 100, 1000) for m in (3, 4, 6, 7, 8, 9) if 20 <= m * d <= 20000]
RANGES = [("Sub-bass", 20, 60), ("Bass", 60, 250), ("Low mids", 250, 500), ("Mids", 500, 2000),
          ("Presence", 2000, 4000), ("Treble", 4000, 20000)]

# legend key -> (label, colour)
LEGEND = [("target", "Target", style.TARGET), ("source", "Source", style.SOURCE), ("post", "Source + EQ", style.POST),
          ("target_raw", "Target before preferences", style.TEXT_3), ("spread", "Reviewer spread", style.TEXT_2),
          ("eq", "EQ", style.EQ), ("error", "Error", style.ERROR)]


def _pen(colour, width, alpha=1.0, dash=False):
    pen = pg.mkPen(style.hexa(colour, alpha) if alpha < 1 else colour, width=width)
    pen.setCapStyle(Qt.PenCapStyle.RoundCap)
    pen.setJoinStyle(Qt.PenJoinStyle.RoundJoin)
    if dash:
        pen.setStyle(Qt.PenStyle.DashLine)
    return pen


def nice_range(arrays, pad=3.0, step=5.0, min_span=30.0):
    """A y range that holds every array (plus padding), on a multiple of `step`, at least `min_span` tall."""
    vals = [np.asarray(a)[np.isfinite(a)] for a in arrays if a is not None]
    vals = [v for v in vals if v.size]
    if not vals:
        return -15.0, 15.0
    lo, hi = min(float(v.min()) for v in vals) - pad, max(float(v.max()) for v in vals) + pad
    if hi - lo < min_span:
        mid = (hi + lo) / 2
        lo, hi = mid - min_span / 2, mid + min_span / 2
    return math.floor(lo / step) * step, math.ceil(hi / step) * step


def symmetric_range(arrays, step=3.0, min_lim=6.0):
    """±limit around 0 dB holding every array, on a multiple of `step`."""
    m = max([float(np.max(np.abs(a))) for a in arrays if a is not None and np.size(a)] + [0.0])
    lim = max(min_lim, math.ceil((m + 1.0) / step) * step)
    return -lim, lim


def y_ticks(lo, hi):
    span = hi - lo
    step = 5 if span <= 45 else 10 if span <= 90 else 20
    first = math.ceil(lo / step) * step
    return [(v, f"{v:+d}" if v else "0") for v in range(int(first), int(hi) + 1, step)]


class ResponseGraph(QWidget):
    def __init__(self, parent=None):
        super().__init__(parent)
        pg.setConfigOptions(antialias=True)
        v = QVBoxLayout(self)
        v.setContentsMargins(0, 0, 0, 0)
        v.setSpacing(8)

        # legend chips (click to hide a curve)
        chips = QHBoxLayout()
        chips.setSpacing(6)
        self.chips: dict[str, QPushButton] = {}
        for key, text, colour in LEGEND:
            b = QPushButton(text)
            b.setObjectName("chip")
            b.setCheckable(True)
            b.setChecked(True)
            b.setCursor(Qt.CursorShape.PointingHandCursor)
            b.setToolTip("Show or hide this curve")
            b.toggled.connect(lambda _on, k=key: self._apply_visibility())
            self.chips[key] = b
            chips.addWidget(b)
            if key == "spread":
                chips.addSpacing(10)
        chips.addStretch(1)
        v.addLayout(chips)
        self._chip_colour = {k: c for k, _t, c in LEGEND}
        for key, b in self.chips.items():
            self._paint_chip(key, b)

        self.view = pg.GraphicsLayoutWidget()
        self.view.setBackground(style.CARD)
        self.view.ci.layout.setSpacing(6)
        self.view.ci.setContentsMargins(0, 0, 6, 0)
        self.top = self.view.addPlot(row=0, col=0)
        self.bottom = self.view.addPlot(row=1, col=0)
        self.view.ci.layout.setRowStretchFactor(0, 3)
        self.view.ci.layout.setRowStretchFactor(1, 1)
        self.bottom.setXLink(self.top)
        for p in (self.top, self.bottom):
            self._style_plot(p)
        self.top.getAxis("bottom").setStyle(showValues=False)
        v.addWidget(self.view, stretch=1)

        self.readout = QLabel(" ")
        self.readout.setObjectName("caption")
        self.readout.setTextFormat(Qt.TextFormat.RichText)
        self.readout.setMinimumHeight(18)
        v.addWidget(self.readout)

        self._data: dict = {}
        self._have: dict = {}
        self._spread_has: dict = {}
        self._build_items()
        self._have_prefs = False
        self._have_spread = False
        self.view.scene().sigMouseMoved.connect(self._on_mouse)
        self._apply_visibility()

    # ------------------------------------------------------------------ construction
    def _paint_chip(self, key, b):
        """A coloured dot as the chip's icon (buttons can't show rich text)."""
        from PyQt6.QtGui import QColor, QIcon, QPainter, QPixmap
        colour = self._chip_colour[key]
        pm = QPixmap(20, 20)
        pm.fill(QColor(0, 0, 0, 0))
        painter = QPainter(pm)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(QColor(colour))
        painter.drawEllipse(5, 5, 10, 10)
        painter.end()
        b.setIcon(QIcon(pm))

    def _style_plot(self, p):
        p.setLogMode(x=True, y=False)  # PlotDataItems log-transform themselves; other items get log10 x
        p.setMenuEnabled(False)
        p.setMouseEnabled(x=False, y=False)
        p.hideButtons()
        p.showGrid(x=True, y=True, alpha=0.09)
        p.setXRange(X_MIN, X_MAX, padding=0.0)
        tick_font = QFont(style.FONT)
        tick_font.setPixelSize(11)
        for name in ("left", "bottom"):
            ax = p.getAxis(name)
            ax.setPen(pg.mkPen(style.hexa("#FFFFFF", 0.07)))
            ax.setTextPen(pg.mkPen(style.TEXT_3))
            ax.setTickFont(tick_font)
            ax.setStyle(tickLength=0, tickTextOffset=8)
        p.getAxis("left").setWidth(42)
        p.getAxis("bottom").setTicks([[(math.log10(f), s) for f, s in MAJOR_HZ], [(math.log10(f), "") for f in MINOR_HZ]])

    def _build_items(self):
        top, bot = self.top, self.bottom
        # frequency-range names along the top, with faint dividers
        self.range_labels = []
        label_font = QFont(style.FONT)
        label_font.setPixelSize(11)
        for name, f1, f2 in RANGES:
            t = pg.TextItem(name, color=style.TEXT_3, anchor=(0.5, 0.0))
            t.setFont(label_font)
            top.addItem(t, ignoreBounds=True)
            self.range_labels.append((t, math.log10(math.sqrt(f1 * f2))))
            if f1 > 20:
                for p in (top, bot):
                    p.addItem(pg.InfiniteLine(pos=math.log10(f1), angle=90,
                                              pen=pg.mkPen(style.hexa("#FFFFFF", 0.08), width=1,
                                                           style=Qt.PenStyle.DotLine)), ignoreBounds=True)
        # outside the match range is dimmed
        self.outside = []
        for p in (top, bot):
            pair = []
            for _ in range(2):
                r = pg.LinearRegionItem(values=(X_MIN, X_MIN), movable=False, brush=pg.mkBrush(0, 0, 0, 70),
                                        pen=pg.mkPen(None))
                r.setZValue(-5)
                p.addItem(r, ignoreBounds=True)
                pair.append(r)
            self.outside.append(pair)
        bot.addItem(pg.InfiniteLine(pos=0, angle=0, pen=pg.mkPen(style.hexa("#FFFFFF", 0.25), width=1)), ignoreBounds=True)

        # reviewer spread (drawn in log10-x coordinates)
        self.spread = {}
        for side in ("source", "target"):
            lo, hi = pg.PlotCurveItem(pen=None), pg.PlotCurveItem(pen=None)
            fill = pg.FillBetweenItem(lo, hi, brush=pg.mkBrush(style.hexa(style.SIDE_COLOUR[side], 0.13)))
            for item in (lo, hi, fill):
                top.addItem(item)
            self.spread[side] = (lo, hi, fill)

        z = np.zeros_like(FREQ_GRID)
        # The target is a wide soft band with a thin core: the green "source + EQ" should run inside it.
        self.curves = {
            "target_glow": top.plot(FREQ_GRID, z, pen=_pen(style.TARGET, 9, 0.22)),
            "target_raw": top.plot(FREQ_GRID, z, pen=_pen(style.TEXT_3, 1.3, dash=True)),
            "source": top.plot(FREQ_GRID, z, pen=_pen(style.SOURCE, 2.0, 0.9)),
            "target": top.plot(FREQ_GRID, z, pen=_pen(style.TARGET, 1.8)),
            "post": top.plot(FREQ_GRID, z, pen=_pen(style.POST, 2.6)),
            "eq": bot.plot(FREQ_GRID, z, pen=_pen(style.EQ, 2.2), fillLevel=0.0,
                           brush=pg.mkBrush(style.hexa(style.EQ, 0.16))),
            "error": bot.plot(FREQ_GRID, z, pen=_pen(style.ERROR, 1.4, 0.95)),
        }
        self.nodes = pg.ScatterPlotItem(size=9, brush=pg.mkBrush(style.EQ), pen=pg.mkPen(style.CARD, width=2))
        self.nodes.setZValue(10)
        bot.addItem(self.nodes)

        # hover: a line through both charts and a dot on each curve
        self.vlines = []
        for p in (top, bot):
            line = pg.InfiniteLine(angle=90, movable=False, pen=pg.mkPen(style.hexa("#FFFFFF", 0.35), width=1))
            line.setVisible(False)
            p.addItem(line, ignoreBounds=True)
            self.vlines.append(line)
        self.hover_top = pg.ScatterPlotItem(size=8, pen=pg.mkPen(style.CARD, width=2))
        self.hover_bot = pg.ScatterPlotItem(size=8, pen=pg.mkPen(style.CARD, width=2))
        for item, p in ((self.hover_top, top), (self.hover_bot, bot)):
            item.setZValue(20)
            p.addItem(item, ignoreBounds=True)

    # ------------------------------------------------------------------ data
    def set_data(self, c: dict, summaries: dict, min_hz: float, max_hz: float):
        """c: the workspace's curves (src, tgt, tgt_raw, post, eq, err, filters); summaries: per-side stacks."""
        self._data = c
        z = np.zeros_like(FREQ_GRID)
        have_src, have_tgt = "src" in c, "tgt" in c
        self._have_prefs = have_tgt and not np.allclose(c["tgt"], c["tgt_raw"])
        self.curves["source"].setData(FREQ_GRID, c.get("src", z))
        for key in ("target", "target_glow"):
            self.curves[key].setData(FREQ_GRID, c.get("tgt", z))
        self.curves["target_raw"].setData(FREQ_GRID, c.get("tgt_raw", z))
        self.curves["post"].setData(FREQ_GRID, c.get("post", z))
        self.curves["eq"].setData(FREQ_GRID, c.get("eq", z))
        self.curves["error"].setData(FREQ_GRID, c.get("err", z))
        self._have = {"source": have_src, "target": have_tgt, "target_glow": have_tgt, "post": "post" in c,
                      "error": "err" in c, "eq": bool(c.get("filters")), "target_raw": self._have_prefs}

        self._have_spread = False
        for side, key in (("source", "src"), ("target", "tgt_raw")):
            lo, hi, fill = self.spread[side]
            s = summaries.get(side)
            show = s is not None and s.n > 1 and key in c
            fill.setVisible(show)
            if show:
                self._have_spread = True
                shift = c[key] - s.spl
                lo.setData(LX, s.lo + shift)
                hi.setData(LX, s.hi + shift)
            self._spread_has[side] = show

        filters = c.get("filters") or []
        if filters:
            fc = np.array([f.fc for f in filters])
            eq = c.get("eq", z)
            self.nodes.setData(np.log10(fc), np.interp(np.log2(fc), LOG2_GRID, eq))
        else:
            self.nodes.clear()

        lo_x, hi_x = math.log10(max(min_hz, 20.0)), math.log10(min(max_hz, 20000.0))
        for left, right in self.outside:
            left.setRegion((X_MIN, lo_x))
            right.setRegion((hi_x, X_MAX))
        self._apply_visibility()

    def preview_eq(self, eq_db):
        """Show the EQ while a fit is running."""
        self.curves["eq"].setData(FREQ_GRID, eq_db)
        self.curves["eq"].setVisible(self.chips["eq"].isChecked())
        self._autoscale()

    def _shown(self, key):
        chip = {"target_glow": "target"}.get(key, key)
        return self._have.get(key, False) and self.chips[chip].isChecked()

    def _apply_visibility(self):
        for key, item in self.curves.items():
            item.setVisible(self._shown(key))
        self.nodes.setVisible(self._shown("eq"))
        for side, (lo, hi, fill) in self.spread.items():
            fill.setVisible(self._spread_has.get(side, False) and self.chips["spread"].isChecked())
        self.chips["target_raw"].setVisible(self._have_prefs)
        self.chips["spread"].setVisible(self._have_spread)
        self._autoscale()

    def _autoscale(self):
        c = self._data
        visible = [c.get(k) for k, key in (("src", "source"), ("tgt", "target"), ("post", "post"),
                                             ("tgt_raw", "target_raw")) if self._shown(key) and k in c]
        lo, hi = nice_range(visible)
        self.top.setYRange(lo, hi, padding=0.0)
        self.top.getAxis("left").setTicks([y_ticks(lo, hi), []])
        for t, x in self.range_labels:
            t.setPos(x, hi - (hi - lo) * 0.015)
        bottom = [c.get(k) for k, key in (("eq", "eq"), ("err", "error")) if self._shown(key) and k in c]
        if self.curves["eq"].isVisible() and "eq" not in c:
            bottom.append(self.curves["eq"].yData)
        blo, bhi = symmetric_range(bottom)
        self.bottom.setYRange(blo, bhi, padding=0.0)
        step = 3 if bhi <= 12 else 6 if bhi <= 24 else 10
        self.bottom.getAxis("left").setTicks([[(v, f"{v:+d}" if v else "0")
                                               for v in range(int(blo), int(bhi) + 1, step)], []])

    # ------------------------------------------------------------------ hover
    def _on_mouse(self, pos):
        c = self._data
        inside = any(p.sceneBoundingRect().contains(pos) for p in (self.top, self.bottom))
        for line in self.vlines:
            line.setVisible(inside)
        if not inside:
            self.hover_top.clear()
            self.hover_bot.clear()
            self.readout.setText(" ")
            return
        x = self.top.vb.mapSceneToView(pos).x()
        i = int(np.clip(np.searchsorted(LOG2_GRID, math.log2(10 ** np.clip(x, X_MIN, X_MAX))), 0, FREQ_GRID.size - 1))
        lx = float(LX[i])
        for line in self.vlines:
            line.setPos(lx)
        f = FREQ_GRID[i]
        parts = [f"<span style='color:{style.TEXT}; font-weight:600'>"
                 f"{f / 1000:.2f} kHz</span>" if f >= 1000 else
                 f"<span style='color:{style.TEXT}; font-weight:600'>{f:.0f} Hz</span>"]
        top_pts, bot_pts = [], []
        for key, name, colour, curve, signed in (("tgt", "Target", style.TARGET, "target", False),
                                                  ("src", "Source", style.SOURCE, "source", False),
                                                  ("post", "Source + EQ", style.POST, "post", False),
                                                  ("eq", "EQ", style.EQ, "eq", True),
                                                  ("err", "Error", style.ERROR, "error", True)):
            if key not in c or not self._shown(curve):
                continue
            val = float(c[key][i])
            parts.append(f"<span style='color:{colour}'>●</span> {name} "
                         f"<span style='color:{style.TEXT}'>{val:+.1f} dB</span>")
            (bot_pts if signed else top_pts).append({"pos": (lx, val), "brush": pg.mkBrush(colour)})
        self.hover_top.setData(top_pts)
        self.hover_bot.setData(bot_pts)
        self.readout.setText("&nbsp;&nbsp;&nbsp;".join(parts))
