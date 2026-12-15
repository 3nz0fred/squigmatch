"""The frequency-response graph.

Two charts share one frequency axis:
  * the response: target, source and source + EQ (the curve that should sit on the target),
  * underneath, what the EQ does (filled) and the error that remains, on their own scale.
Keeping the EQ and the error off the main chart is what makes it readable: the three response curves no
longer fight with curves that live around 0 dB. Each scale fits itself to the data, so even a ±30 dB
difference stays on screen. Click a legend chip to hide a curve; hover for exact values.

Zoom: the mouse wheel zooms the frequency axis, Ctrl+wheel zooms the response's dB axis, dragging pans, and
double-click (or "Reset view") returns to the full range. Once you have zoomed, autoscaling leaves your view
alone. "Colours…" re-colours the curves (remembered in ui.json); "Full screen" moves the graph into its own
window and back again.
"""
from __future__ import annotations

import math

import numpy as np
import pyqtgraph as pg
from PyQt6.QtCore import Qt
from PyQt6.QtGui import QColor, QIcon, QKeySequence, QPainter, QPixmap, QShortcut
from PyQt6.QtWidgets import (
    QColorDialog, QDialog, QGridLayout, QHBoxLayout, QLabel, QPushButton, QVBoxLayout, QWidget,
)

from ..dsp import FREQ_GRID, LOG2_GRID
from . import plot_style, glass_paint, style, ui_settings

LX = np.log10(FREQ_GRID)
X_MIN, X_MAX = math.log10(20), math.log10(20000)
MAJOR_HZ = [(20, "20"), (50, "50"), (100, "100"), (200, "200"), (500, "500"), (1000, "1k"), (2000, "2k"),
            (5000, "5k"), (10000, "10k"), (20000, "20k")]
MINOR_HZ = [m * d for d in (10, 100, 1000) for m in (3, 4, 6, 7, 8, 9) if 20 <= m * d <= 20000]
RANGES = [("Sub-bass", 20, 60), ("Bass", 60, 250), ("Low mids", 250, 500), ("Mids", 500, 2000),
          ("Presence", 2000, 4000), ("Treble", 4000, 10000), ("Air", 10000, 20000)]

def _legend() -> list:
    """legend key -> (label, colour) for the active theme (a function: the theme can change before the graph is built)."""
    return [("target", "Target", style.TARGET), ("source", "Source", style.SOURCE), ("post", "Source + EQ", style.POST),
            ("target_raw", "Target before preferences", style.OUTLINE), ("spread", "Reviewer spread", style.TEXT_2),
            ("eq", "EQ", style.EQ), ("error", "Error", style.CURVE_ERROR)]
# the curves whose colour the user can change, in the order the Colours dialog shows them
CURVE_NAMES = [("target", "Target"), ("source", "Source"), ("post", "Source + EQ"), ("eq", "EQ"), ("error", "Error")]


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


def _plain_button(text, tip, slot):
    b = QPushButton(text)
    b.setObjectName("plain")
    b.setCursor(Qt.CursorShape.PointingHandCursor)
    b.setToolTip(tip)
    b.clicked.connect(lambda _checked=False: slot())
    return b


class _GraphViewBox(pg.ViewBox):
    """Wheel zooms the frequency axis (Ctrl+wheel the dB axis, on the response chart); a double-click
    resets the view. Dragging pans the frequency axis, as set up in ResponseGraph._style_plot."""

    def __init__(self, graph, y_zoom: bool):
        super().__init__()
        self._graph = graph
        self._y_zoom = y_zoom

    def wheelEvent(self, ev, axis=None):
        ev.accept()
        delta = ev.delta()
        if not delta:
            return
        scale = 0.88 ** (delta / 120.0)          # one notch in = 12% narrower
        pos = self.mapSceneToView(ev.scenePos())
        (x0, x1), (y0, y1) = self.viewRange()
        if self._y_zoom and bool(ev.modifiers() & Qt.KeyboardModifier.ControlModifier):
            lo, hi = pos.y() - (pos.y() - y0) * scale, pos.y() + (y1 - pos.y()) * scale
            if 1.0 <= hi - lo <= 200.0:
                self.setYRange(lo, hi, padding=0.0)
        else:
            lo, hi = pos.x() - (pos.x() - x0) * scale, pos.x() + (x1 - pos.x()) * scale
            self.setXRange(lo, hi, padding=0.0)
        self._graph._mark_zoomed()

    def mouseClickEvent(self, ev):
        if ev.button() == Qt.MouseButton.LeftButton and ev.double():
            ev.accept()
            self._graph.reset_view()
            return
        super().mouseClickEvent(ev)


class _FullScreenWindow(QWidget):
    """The window the graph is moved into; closing it (the title-bar X) gives the graph back to its card."""

    def __init__(self, on_close):
        super().__init__()
        self._on_close = on_close

    def paintEvent(self, _event):
        """The theme's window colour (the app style sheet makes a plain QWidget transparent); Glass paints its backdrop."""
        if not style.is_glass():
            p = QPainter(self)
            p.fillRect(self.rect(), QColor(style.BG))
            p.end()

    def closeEvent(self, ev):
        ev.accept()
        self._on_close()


class ColoursDialog(QDialog):
    """One swatch per curve (QColorDialog to change it), plus Random and Reset. Changes apply at once."""

    def __init__(self, graph, parent=None):
        super().__init__(parent)
        self.graph = graph
        self.setWindowTitle("Curve colours")
        self.setModal(True)
        v = QVBoxLayout(self)
        v.setContentsMargins(18, 18, 18, 18)
        v.setSpacing(12)
        note = QLabel("Changes apply at once and are remembered for next time.")
        note.setObjectName("caption")
        v.addWidget(note)
        grid = QGridLayout()
        grid.setHorizontalSpacing(14)
        grid.setVerticalSpacing(8)
        self._swatches: dict[str, QPushButton] = {}
        self._names = dict(CURVE_NAMES)
        for row, (key, text) in enumerate(CURVE_NAMES):
            lbl = QLabel(text)
            lbl.setObjectName("secondary")
            sw = QPushButton()
            sw.setObjectName("swatch")
            sw.setFixedSize(64, 26)
            sw.setCursor(Qt.CursorShape.PointingHandCursor)
            sw.setToolTip(f"Pick a colour for {text}")
            sw.clicked.connect(lambda _checked=False, k=key: self._pick(k))
            grid.addWidget(lbl, row, 0)
            grid.addWidget(sw, row, 1)
            self._swatches[key] = sw
        v.addLayout(grid)
        bar = QHBoxLayout()
        bar.addWidget(_plain_button("Random", "Five random colours, evenly spread round the colour wheel",
                                    lambda: self._apply(ui_settings.random_graph_colours())))
        bar.addWidget(_plain_button("Reset", "Back to the default colours",
                                    lambda: self._apply(ui_settings.default_graph_colours())))
        bar.addStretch(1)
        done = QPushButton("Done")
        done.setObjectName("primary")
        done.clicked.connect(lambda _checked=False: self.accept())
        bar.addWidget(done)
        v.addLayout(bar)
        self._refresh()

    def _pick(self, key):
        picked = QColorDialog.getColor(QColor(self.graph.colours()[key]), self, f"{self._names[key]} colour")
        if picked.isValid():
            self._apply({**self.graph.colours(), key: picked.name()})

    def _apply(self, colours):
        self.graph.set_colours(colours)
        self._refresh()

    def _refresh(self):
        current = self.graph.colours()
        for key, sw in self._swatches.items():
            sw.setStyleSheet(f"QPushButton#swatch {{ background: {current[key]}; border: 1px solid {style.SEPARATOR}; "
                             f"border-radius: {style.RADIUS['chip']}px; }}")


class ResponseGraph(QWidget):
    def __init__(self, parent=None):
        super().__init__(parent)
        pg.setConfigOptions(antialias=True)
        self._colours = ui_settings.load_graph_colours()
        self.zoomed = False
        self._fs_window = None
        self._home = None
        v = QVBoxLayout(self)
        v.setContentsMargins(0, 0, 0, 0)
        v.setSpacing(8)

        # legend chips (click to hide a curve), then the view buttons
        chips = QHBoxLayout()
        chips.setSpacing(6)
        self.chips: dict[str, QPushButton] = {}
        for key, text, colour in _legend():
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
        self.btn_reset_view = _plain_button("Reset view", "Show the full frequency range again (or double-click the plot)",
                                            self.reset_view)
        self.btn_colours = _plain_button("Colours…", "Change the colour of each curve", self._open_colours)
        self.btn_fullscreen = _plain_button("Full screen", "Show the graph alone in a window (Esc to return)",
                                            self.toggle_fullscreen)
        for b in (self.btn_reset_view, self.btn_colours, self.btn_fullscreen):
            chips.addWidget(b)
        v.addLayout(chips)
        self._chip_colour = {k: c for k, _t, c in _legend()}
        self._chip_colour.update(self._colours)
        for key, b in self.chips.items():
            self._paint_chip(key, b)

        self.view = pg.GraphicsLayoutWidget()
        glass_paint.set_plot_background(self.view)
        self.view.ci.layout.setSpacing(6)
        self.view.ci.setContentsMargins(0, 0, 6, 0)
        self.top = self.view.addPlot(row=0, col=0, viewBox=_GraphViewBox(self, y_zoom=True))
        self.bottom = self.view.addPlot(row=1, col=0, viewBox=_GraphViewBox(self, y_zoom=False))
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
        for p in (self.top, self.bottom):
            p.vb.sigRangeChangedManually.connect(lambda *_: self._mark_zoomed())
        self.top.vb.sigYRangeChanged.connect(lambda *_: self._sync_ticks())
        self.bottom.vb.sigYRangeChanged.connect(lambda *_: self._sync_ticks())
        self._apply_visibility()

    # ------------------------------------------------------------------ construction
    def _paint_chip(self, key, b):
        """A coloured dot as the chip's icon (buttons can't show rich text)."""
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
        p.setMouseEnabled(x=True, y=False)  # drag pans the frequency axis only
        p.vb.setLimits(xMin=X_MIN, xMax=X_MAX, minXRange=0.1, maxXRange=X_MAX - X_MIN)
        p.hideButtons()
        p.showGrid(x=True, y=True, alpha=0.09)
        p.setXRange(X_MIN, X_MAX, padding=0.0)
        tick_font = style.font("caption")
        plot_style.style_axes(p)
        for name in ("left", "bottom"):
            ax = p.getAxis(name)
            ax.setTickFont(tick_font)
            ax.setStyle(tickLength=0, tickTextOffset=8)
        p.getAxis("left").setWidth(42)
        p.getAxis("bottom").setTicks([[(math.log10(f), s) for f, s in MAJOR_HZ], [(math.log10(f), "") for f in MINOR_HZ]])

    def _build_items(self):
        top, bot = self.top, self.bottom
        c = self._colours
        # every other frequency range is faintly lit, so the regions read at a glance
        for i, (_name, f1, f2) in enumerate(RANGES):
            if i % 2:
                for p in (top, bot):
                    shade = pg.LinearRegionItem(values=(math.log10(f1), math.log10(f2)), movable=False,
                                                brush=pg.mkBrush(255, 255, 255, 7), pen=pg.mkPen(None))
                    shade.setZValue(-10)
                    p.addItem(shade, ignoreBounds=True)
        # frequency-range names along the top, with faint dividers
        self.range_labels = []
        self._dividers = []
        label_font = style.font("caption")
        for name, f1, f2 in RANGES:
            t = pg.TextItem(name, color=style.TEXT_3, anchor=(0.5, 0.0))
            t.setFont(label_font)
            top.addItem(t, ignoreBounds=True)
            self.range_labels.append((t, math.log10(math.sqrt(f1 * f2))))
            if f1 > 20:
                for p in (top, bot):
                    line = pg.InfiniteLine(pos=math.log10(f1), angle=90, pen=plot_style.divider_pen())
                    self._dividers.append(line)
                    p.addItem(line, ignoreBounds=True)
        # outside the match range is dimmed
        self.outside = []
        for p in (top, bot):
            pair = []
            for _ in range(2):
                r = pg.LinearRegionItem(values=(X_MIN, X_MIN), movable=False, brush=pg.mkBrush(0, 0, 0, 22 if style.THEME == "light" else 70),
                                        pen=pg.mkPen(None))
                r.setZValue(-5)
                p.addItem(r, ignoreBounds=True)
                pair.append(r)
            self.outside.append(pair)
        self._zero_line = pg.InfiniteLine(pos=0, angle=0, pen=plot_style.zero_pen())
        bot.addItem(self._zero_line, ignoreBounds=True)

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
            "target_glow": top.plot(FREQ_GRID, z, pen=_pen(c["target"], 9, 0.22)),
            "target_raw": top.plot(FREQ_GRID, z, pen=_pen(style.OUTLINE, 1.3, dash=True)),
            "source": top.plot(FREQ_GRID, z, pen=_pen(c["source"], 2.0, 0.9)),
            "target": top.plot(FREQ_GRID, z, pen=_pen(c["target"], 1.8)),
            "post": top.plot(FREQ_GRID, z, pen=_pen(c["post"], 2.6)),
            "eq": bot.plot(FREQ_GRID, z, pen=_pen(c["eq"], 2.2), fillLevel=0.0,
                           brush=pg.mkBrush(style.hexa(c["eq"], 0.16))),
            "error": bot.plot(FREQ_GRID, z, pen=_pen(c["error"], 1.4, 0.95)),
        }
        self.nodes = pg.ScatterPlotItem(size=9, brush=pg.mkBrush(c["eq"]), pen=pg.mkPen(style.CARD, width=2))
        self.nodes.setZValue(10)
        bot.addItem(self.nodes)

        # hover: a line through both charts and a dot on each curve
        self.vlines = []
        for p in (top, bot):
            line = pg.InfiniteLine(angle=90, movable=False, pen=pg.mkPen(style.hexa(style.INK, 0.35), width=1))
            line.setVisible(False)
            p.addItem(line, ignoreBounds=True)
            self.vlines.append(line)
        self.hover_top = pg.ScatterPlotItem(size=8, pen=pg.mkPen(style.CARD, width=2))
        self.hover_bot = pg.ScatterPlotItem(size=8, pen=pg.mkPen(style.CARD, width=2))
        for item, p in ((self.hover_top, top), (self.hover_bot, bot)):
            item.setZValue(20)
            p.addItem(item, ignoreBounds=True)
        style.on_look(self, self.restyle)

    def restyle(self) -> None:
        """The look changed: every colour fixed when the graph was built, again (axes, grid lines, labels, spread bands,
        the user's curve colours -- the theme's own where they were never changed -- and the legend dots)."""
        for p in (self.top, self.bottom):
            plot_style.style_axes(p)
        for t, _lx in self.range_labels:
            t.setColor(style.TEXT_3)
        for line in self._dividers:
            line.setPen(plot_style.divider_pen())
        self._zero_line.setPen(plot_style.zero_pen())
        for line in self.vlines:
            line.setPen(pg.mkPen(style.hexa(style.INK, 0.35), width=1))
        shade = pg.mkBrush(0, 0, 0, 22 if style.THEME == "light" else 70)
        for pair in self.outside:
            for r in pair:
                r.setBrush(shade)
        for side, (_lo, _hi, fill) in self.spread.items():
            fill.setBrush(pg.mkBrush(style.hexa(style.SIDE_COLOUR[side], 0.13)))
        self.curves["target_raw"].setPen(_pen(style.OUTLINE, 1.3, dash=True))
        for item in (self.nodes, self.hover_top, self.hover_bot):
            item.setPen(pg.mkPen(style.CARD, width=2))
        self._chip_colour = {k: c for k, _t, c in _legend()}
        self.set_colours(ui_settings.load_graph_colours(), save=False)
        self._chip_colour.update(self._colours)
        for key, b in self.chips.items():                  # the legend dots, the two that are not user colours too
            self._paint_chip(key, b)

    # ------------------------------------------------------------------ colours
    def colours(self) -> dict:
        """The current colour of each curve ('#rrggbb', keyed by target/source/post/eq/error)."""
        return dict(self._colours)

    def set_colours(self, colours: dict, save: bool = True):
        """Re-colour the curves, nodes, legend dots and hover dots now; remember the choice in ui.json."""
        self._colours = ui_settings.clean_graph_colours({**self._colours, **colours})
        c = self._colours
        cv = self.curves
        cv["target_glow"].setPen(_pen(c["target"], 9, 0.22))
        cv["target"].setPen(_pen(c["target"], 1.8))
        cv["source"].setPen(_pen(c["source"], 2.0, 0.9))
        cv["post"].setPen(_pen(c["post"], 2.6))
        cv["eq"].setPen(_pen(c["eq"], 2.2))
        cv["eq"].setBrush(pg.mkBrush(style.hexa(c["eq"], 0.16)))
        cv["error"].setPen(_pen(c["error"], 1.4, 0.95))
        self.nodes.setBrush(pg.mkBrush(c["eq"]))
        for key in ui_settings.GRAPH_KEYS:
            self._chip_colour[key] = c[key]
            self._paint_chip(key, self.chips[key])
        if save:
            ui_settings.save_graph_colours(c)

    def _open_colours(self):
        ColoursDialog(self, self).exec()

    # ------------------------------------------------------------------ zoom
    def _mark_zoomed(self):
        self.zoomed = True

    def reset_view(self):
        """Back to the full 20 Hz to 20 kHz range, autoscaled to the data."""
        self.zoomed = False
        self._autoscale()

    # ------------------------------------------------------------------ fullscreen
    def is_fullscreen(self) -> bool:
        return self._fs_window is not None

    def toggle_fullscreen(self):
        if self._fs_window is None:
            self._enter_fullscreen()
        else:
            self._leave_fullscreen()

    def _enter_fullscreen(self):
        home = self.parentWidget()
        layout = home.layout() if home is not None else None
        index = layout.indexOf(self) if layout is not None else -1
        if index < 0:
            layout = None
        win = _FullScreenWindow(self._leave_fullscreen)
        win.setWindowTitle("Frequency response")
        win.resize(1200, 800)
        inner = QVBoxLayout(win)
        inner.setContentsMargins(16, 16, 16, 16)
        if layout is not None:
            layout.removeWidget(self)
        inner.addWidget(self)           # reparents the graph into the window
        self._home = (home, layout, index)
        self._fs_window = win
        escape = QShortcut(QKeySequence(Qt.Key.Key_Escape), win)
        escape.activated.connect(self._leave_fullscreen)
        self.btn_fullscreen.setText("Exit full screen")
        self.btn_fullscreen.setToolTip("Return the graph to its card (Esc)")
        win.showMaximized()
        style.dark_title_bar(win)

    def _leave_fullscreen(self):
        win = self._fs_window
        if win is None:
            return
        self._fs_window = None
        home, layout, index = self._home
        self._home = None
        win.layout().removeWidget(self)
        if layout is not None:
            layout.insertWidget(index, self)   # back into the card, where it was
        else:
            self.setParent(home)
        self.show()
        self.btn_fullscreen.setText("Full screen")
        self.btn_fullscreen.setToolTip("Show the graph alone in a window (Esc to return)")
        win.hide()
        win.deleteLater()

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
        """Fit both scales to the visible curves, unless the user has zoomed: then their view stays put."""
        if not self.zoomed:
            c = self._data
            visible = [c.get(k) for k, key in (("src", "source"), ("tgt", "target"), ("post", "post"),
                                                 ("tgt_raw", "target_raw")) if self._shown(key) and k in c]
            lo, hi = nice_range(visible)
            bottom = [c.get(k) for k, key in (("eq", "eq"), ("err", "error")) if self._shown(key) and k in c]
            if self.curves["eq"].isVisible() and "eq" not in c:
                bottom.append(self.curves["eq"].yData)
            blo, bhi = symmetric_range(bottom)
            self.top.setXRange(X_MIN, X_MAX, padding=0.0)
            self.top.setYRange(lo, hi, padding=0.0)
            self.bottom.setYRange(blo, bhi, padding=0.0)
        self._sync_ticks()

    def _sync_ticks(self):
        """Axis ticks and range names follow whatever range the charts show now (fitted or zoomed)."""
        lo, hi = self.top.viewRange()[1]
        self.top.getAxis("left").setTicks([y_ticks(lo, hi), []])
        for t, x in self.range_labels:
            t.setPos(x, hi - (hi - lo) * 0.015)
        blo, bhi = self.bottom.viewRange()[1]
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
        for key, name, colour_key, curve, signed in (("tgt", "Target", "target", "target", False),
                                                      ("src", "Source", "source", "source", False),
                                                      ("post", "Source + EQ", "post", "post", False),
                                                      ("eq", "EQ", "eq", "eq", True),
                                                      ("err", "Error", "error", "error", True)):
            if key not in c or not self._shown(curve):
                continue
            colour = self._colours[colour_key]
            val = float(c[key][i])
            parts.append(f"<span style='color:{colour}'>●</span> {name} "
                         f"<span style='color:{style.TEXT}'>{val:+.1f} dB</span>")
            (bot_pts if signed else top_pts).append({"pos": (lx, val), "brush": pg.mkBrush(colour)})
        self.hover_top.setData(top_pts)
        self.hover_bot.setData(bot_pts)
        self.readout.setText("&nbsp;&nbsp;&nbsp;".join(parts))
