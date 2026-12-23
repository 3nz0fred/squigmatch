"""The manual EQ editor: the third tab. Edit up to 12 bands by hand and watch the curve follow.

The model is squigmatch.manual_eq.ManualEq. This widget shows it and changes it only through the model's own
methods, so every change is an undo step (a drag or a knob turn is one step: begin/end). Layout and feel follow
docs/manual-eq.md ("Look"); colours come from style.py so the editor follows the theme.
"""
from __future__ import annotations

import math
from dataclasses import replace
from functools import lru_cache
from pathlib import Path

import numpy as np
import pyqtgraph as pg
from PyQt6.QtCore import QPointF, QRectF, QSize, Qt, QTimer, pyqtSignal
from PyQt6.QtGui import (
    QBrush, QColor, QFont, QGuiApplication, QKeySequence, QLinearGradient, QPainter, QPainterPath, QPen, QPixmap,
    QRadialGradient, QShortcut,
)
from PyQt6.QtWidgets import (
    QCheckBox, QComboBox, QDoubleSpinBox, QFileDialog, QFrame, QGridLayout, QHBoxLayout, QHeaderView, QInputDialog,
    QLabel,
    QMenu, QMessageBox, QPushButton, QScrollArea, QSizePolicy, QStackedWidget, QTableWidget,
    QTableWidgetItem, QToolButton, QVBoxLayout, QWidget,
)

from .. import __version__, dsp, export, presets, squig
from .. import band_colours as bcol
from ..dsp import FREQ_GRID
from ..manual_eq import (
    COLLIDE_OCTAVES, FC_RANGE, GAIN_RANGE, MAX_BANDS, PREAMP_RANGE, Q_RANGE, ManualEq, next_set_point, q_for_octaves,
    strongest_filters,
)
from . import glass_paint, glass_spec, plot_style, style, ui_settings
from .band_colours import ColourSchemePicker
from .graph import MAJOR_HZ, MINOR_HZ, RANGES, X_MAX, X_MIN
from .widgets import (
    Card, GrabSlider, RaisedFrame, Segmented, Switch, button, glass_edge, is_light, label, mix, plain, repolish,
)
from .workspace import push_profile, shield_icon

# the original band palette of docs/manual-eq.md (the "Spectrum" scheme's stops). The editor colours bands by
# frequency rank with the chosen scheme (squigmatch.band_colours); band_colour(i) is the plain fallback.
BAND_COLOURS = bcol.BUILTIN_SCHEMES[bcol.DEFAULT_SCHEME]
BADGE_INK = bcol.INK_DARK  # dark digits; ink_for() picks white on the darker band colours
SHAPES = (("PK", "Peak"), ("LSC", "Low shelf"), ("HSC", "High shelf"))
SHAPE_NAME = dict(SHAPES)
GRID = np.geomspace(FC_RANGE[0], FC_RANGE[1], 256)   # the curve grid used while editing (fast during drags)
BALL_SIZE = 22       # a ball's diameter, px (Android: NODE_RADIUS 11 dp); the ball list below keeps the literal 22 (GlassControlsTest)
HALO_SCALE = 1.7     # the selected ball's halo: the band colour at HALO_ALPHA, 1.7 x the ball (Android EqGraph.kt)
HALO_ALPHA = 0.28
BYPASS_RING_ALPHA = 0.7    # a bypassed ball: the graph's fill with a 2 px ring in the band colour at 0.7, the number at 0.8
BYPASS_TEXT_ALPHA = 0.8
HIT_PX = 12          # a node is grabbed within this many pixels
SELECT_WHEEL_PX = 40  # the wheel changes Q of the selected band within this distance
Q_PER_NOTCH = 1.05
MAX_BANDS_TEXT = f"A manual EQ holds at most {MAX_BANDS} bands."
ADD_TEXT = ("Add a flat band (0 dB, one octave wide) at the lowest of the 12 set points that has no band near it: "
            "20, 32, 63, 125, 250, 500 Hz, 1, 2, 4, 8, 12, 16 kHz. Bands are kept in frequency order.")
REMOVE_TEXT = "Remove the highest-numbered band (one undo step)"
RESET_TEXT = ("Reset every band but keep how many there are: flat peaks (0 dB) spread evenly from 20 Hz to 20 kHz, "
              "low to high, with a matching Q; preamp 0 dB (asks first, one undo step)")
CARD_MIN_W, CARD_MAX_W = 176, 252      # a Knobs card (shadow margins included)
FADER_MIN_W, FADER_MAX_W = 72, 180


def band_colour(i: int) -> str:
    return BAND_COLOURS[i % len(BAND_COLOURS)]


@lru_cache(maxsize=512)
def ink_for(colour: str) -> str:
    """The digit colour on a band colour (dark on light colours, white on dark ones)."""
    return bcol.ink_for(colour)


def _qcolour(hex_colour: str, alpha: float = 1.0) -> QColor:
    """A QColor from '#RRGGBB' and an alpha (style.hexa() makes a form Qt reads in the wrong order)."""
    c = QColor(hex_colour)
    c.setAlphaF(alpha)
    return c


def _oklab_mix(a: str, b: str, t: float) -> QColor:
    """The colour t of the way from hex a to hex b, mixed in Oklab: what Compose's `lerp(Color, Color, t)` (Android's
    `mix` in EqBandViews.kt) does. An sRGB mix comes out lighter in the dark stops."""
    la, lb = bcol.rgb_to_oklab(bcol.hex_to_rgb(a)), bcol.rgb_to_oklab(bcol.hex_to_rgb(b))
    return QColor(bcol.rgb_to_hex(bcol.oklab_to_rgb(tuple(x + (y - x) * t for x, y in zip(la, lb)))))


def _component_stops(gradient, stops, steps: int = 24) -> None:
    """Colour stops that interpolate each of R, G, B and A on its own between `stops` [(position, QColor)], as Skia and
    Compose do. Qt interpolates premultiplied, which differs wherever a stop fades to a transparent colour of another
    hue (a rim from white at 0 to black, say); the in-between stops give Android's result."""
    for (p0, c0), (p1, c1) in zip(stops, stops[1:]):
        for k in range(steps + 1):
            f = k / steps
            gradient.setColorAt(p0 + (p1 - p0) * f, QColor(*(int(round(a + (b - a) * f))
                                                           for a, b in zip(c0.getRgb(), c1.getRgb()))))


def _pen(colour, width):
    pen = pg.mkPen(colour, width=width)
    pen.setCapStyle(Qt.PenCapStyle.RoundCap)
    pen.setJoinStyle(Qt.PenJoinStyle.RoundJoin)
    return pen


@lru_cache(maxsize=256)
def _node_brush(colour: str):
    return pg.mkBrush(colour)


@lru_cache(maxsize=256)
def _node_pen(colour: str, width: float):
    return pg.mkPen(colour, width=width)


def _glass_ball_text() -> str:
    """The band number on a glass ball: white on the dark family, the theme text on the light one."""
    return style.TEXT if style.THEME == "light" else "#FFFFFF"


@lru_cache(maxsize=256)
def _glass_ball_brush(colour: str, fill_alpha: float):
    return pg.mkBrush(_qcolour(colour, fill_alpha))


@lru_cache(maxsize=64)
def _glass_ball_pen(light: bool, width: float, disabled_band_colour: str | None = None):
    ball = glass_spec.glass_values()["ball"]
    rim_alpha = float(ball["rim_alpha_light" if light else "rim_alpha_dark"])
    c = _qcolour(disabled_band_colour, rim_alpha) if disabled_band_colour else glass_edge(rim_alpha)
    return pg.mkPen(c, width=width)


@lru_cache(maxsize=1)
def _highlight_symbol() -> QPainterPath:
    """A small dot at the upper left of a ball (a scatter symbol is drawn in a -0.5..0.5 square)."""
    path = QPainterPath()
    path.addEllipse(QPointF(-0.17, -0.2), 0.12, 0.12)
    return path


def _db_tick(v: float) -> str:
    if abs(v - round(v)) < 1e-9:
        return "0" if round(v) == 0 else f"{int(round(v)):+d}"
    return f"{v:+.1f}"


def _hz_text(f: float) -> str:
    return f"{f:.0f}"


def _clamp(v, lo, hi):
    return min(hi, max(lo, v))


def largest_gap_fc(fcs) -> float:
    """The frequency in the middle (on the log axis) of the widest empty stretch between 20 Hz, the bands and
    20 kHz. 1 kHz when there are no bands."""
    fcs = sorted(_clamp(float(f), FC_RANGE[0], FC_RANGE[1]) for f in fcs)
    if not fcs:
        return 1000.0
    pts = [math.log10(FC_RANGE[0])] + [math.log10(f) for f in fcs] + [math.log10(FC_RANGE[1])]
    gap, mid = max((hi - lo, (hi + lo) / 2) for lo, hi in zip(pts, pts[1:]))
    return 10.0 ** mid


# ---------------------------------------------------------------------------------------------- the graph
class _EqViewBox(pg.ViewBox):
    """All mouse work on the graph: grab and drag a node, wheel = Q, double-click = add, right-click = menu."""

    def __init__(self, graph: "EqGraph"):
        super().__init__()
        self._g = graph
        self._drag = None

    def mousePressEvent(self, ev):
        ev.accept()
        scene_pos = ev.scenePos()
        i = self._g.node_at(scene_pos)
        if ev.button() == Qt.MouseButton.LeftButton:
            if i is not None:
                self._g.band_selected.emit(i)
                self._drag = i
                self._g.drag_started.emit()
        elif ev.button() == Qt.MouseButton.RightButton and i is not None:
            self._g.band_selected.emit(i)
            self._g.band_menu.emit(i, ev.screenPos())

    def mouseMoveEvent(self, ev):
        ev.accept()
        if self._drag is not None:
            p = self.mapSceneToView(ev.scenePos())
            self._g.band_dragged.emit(self._drag, 10.0 ** p.x(), p.y())

    def mouseReleaseEvent(self, ev):
        ev.accept()
        if self._drag is not None and ev.button() == Qt.MouseButton.LeftButton:
            self._drag = None
            self._g.drag_finished.emit()

    def mouseDoubleClickEvent(self, ev):
        ev.accept()
        if ev.button() != Qt.MouseButton.LeftButton or self._g.node_at(ev.scenePos()) is not None:
            return
        p = self.mapSceneToView(ev.scenePos())
        self._g.band_added.emit(10.0 ** p.x(), p.y())

    def wheelEvent(self, ev, axis=None):
        ev.accept()
        i = self._g.selected_near(ev.scenePos(), SELECT_WHEEL_PX)
        if i is not None and ev.delta():
            self._g.q_wheel.emit(i, Q_PER_NOTCH ** (ev.delta() / 120.0))


class EqGraph(QWidget):
    """The response graph: total curve, the selected band's own curve, numbered nodes, optional pair overlay."""

    band_selected = pyqtSignal(int)
    drag_started = pyqtSignal()
    band_dragged = pyqtSignal(int, float, float)   # index, fc (Hz), gain (dB)
    drag_finished = pyqtSignal()
    q_wheel = pyqtSignal(int, float)               # index, factor
    band_added = pyqtSignal(float, float)          # fc, gain at the double-click
    band_menu = pyqtSignal(int, object)            # index, global QPoint

    def __init__(self, parent=None, curve_colour: str | None = None):
        """`curve_colour` is the total curve's colour (the EQ colour unless a screen draws its shown slot differently)."""
        super().__init__(parent)
        pg.setConfigOptions(antialias=True)
        v = QVBoxLayout(self)
        v.setContentsMargins(0, 0, 0, 0)
        self.view = pg.GraphicsLayoutWidget()
        glass_paint.set_plot_background(self.view)
        self.view.setMinimumHeight(270)
        self.plot = self.view.addPlot(viewBox=_EqViewBox(self))
        self.plot.setLogMode(x=True, y=False)
        self.plot.setMenuEnabled(False)
        self.plot.setMouseEnabled(x=False, y=False)   # the view does not pan or zoom: the nodes are the handles
        self.plot.hideButtons()
        self.plot.showGrid(x=True, y=True, alpha=0.09)
        self.plot.disableAutoRange()
        self.plot.setXRange(X_MIN, X_MAX, padding=0.0)
        font = style.font("caption")
        plot_style.style_axes(self.plot)
        for name in ("left", "bottom"):
            ax = self.plot.getAxis(name)
            ax.setTickFont(font)
            ax.setStyle(tickLength=0, tickTextOffset=8)
        self.plot.getAxis("left").setWidth(44)
        self.plot.getAxis("bottom").setTicks([[(math.log10(f), s) for f, s in MAJOR_HZ],
                                              [(math.log10(f), "") for f in MINOR_HZ]])
        self._zero_line = pg.InfiniteLine(pos=0, angle=0, pen=plot_style.zero_pen())
        self.plot.addItem(self._zero_line, ignoreBounds=True)

        self._regions = []
        region_font = style.font("caption")
        for name, f1, _f2 in RANGES:
            t = pg.TextItem(name, color=style.TEXT_3, anchor=(0.0, 0.0))
            t.textItem.setFont(region_font)
            self.plot.addItem(t, ignoreBounds=True)
            self._regions.append((t, math.log10(f1)))

        self.pair_items = {}
        for key, colour in (("target", style.TARGET), ("source", style.SOURCE), ("post", style.POST)):
            item = pg.PlotDataItem(FREQ_GRID, np.zeros_like(FREQ_GRID), pen=_pen(colour, 2))
            item.setZValue(1)
            item.setVisible(False)
            self.plot.addItem(item)
            self.pair_items[key] = item
        zeros = np.zeros_like(GRID)
        self.sel_curve = pg.PlotDataItem(GRID, zeros, pen=_pen(style.TEXT, 2))
        self.sel_curve.setZValue(2)
        self.sel_curve.setFillLevel(0)
        self.sel_curve.setVisible(False)
        self.plot.addItem(self.sel_curve)
        self._curve_colour = curve_colour          # a colour, or a function giving it (it follows a look change)
        self.curve = pg.PlotDataItem(GRID, zeros, pen=_pen(self._total_colour(), 3.5))
        self.curve.setZValue(3)
        self.plot.addItem(self.curve)
        self.halo = pg.ScatterPlotItem(pxMode=True)
        self.halo.setZValue(4)
        self.plot.addItem(self.halo)
        self.nodes = pg.ScatterPlotItem(pxMode=True)
        self.nodes.setZValue(5)
        self.plot.addItem(self.nodes)
        self.shine = pg.ScatterPlotItem(pxMode=True, symbol=_highlight_symbol(), pen=pg.mkPen(None))   # Glass only
        self.shine.setZValue(5.5)
        self.plot.addItem(self.shine)
        self._labels: list[pg.TextItem] = []
        self._nodes: list[tuple[int, float, float]] = []   # (index, log10 fc, gain) as last drawn
        self._selected = -1
        self._sel_colour = None
        self._label_font = style.font("caption")
        self._label_font.setBold(True)
        self._label_state: list = []
        self._last_redraw = None
        self._shine_on = False
        self._lim = 12
        self.set_limit(12)
        v.addWidget(self.view)
        style.on_look(self, self.restyle)

    def _total_colour(self) -> str:
        c = self._curve_colour() if callable(self._curve_colour) else self._curve_colour
        return c or style.EQ

    def restyle(self) -> None:
        """The look changed: the axes, grid, region names, curves and band balls take the new theme's colours."""
        plot_style.style_axes(self.plot)
        self._zero_line.setPen(plot_style.zero_pen())
        for t, _lx in self._regions:
            t.setColor(style.TEXT_3)
        for key, colour in (("target", style.TARGET), ("source", style.SOURCE), ("post", style.POST)):
            self.pair_items[key].setPen(_pen(colour, 2))
        self.sel_curve.setPen(_pen(style.TEXT, 2))
        self.curve.setPen(_pen(self._total_colour(), 3.5))
        _glass_ball_pen.cache_clear()          # keyed on light/dark only; the rim colour is the theme's INK
        self._sel_colour = None
        self._label_state = [None] * len(self._labels)
        if self._last_redraw is not None:
            self.redraw(*self._last_redraw)

    # ------------------------------------------------------------------ drawing
    def set_limit(self, lim: float) -> None:
        """The dB scale: ±lim (12 dB, growing to 24 or 30 when a band needs it)."""
        self._lim = lim
        self.plot.setYRange(-lim, lim, padding=0.0)
        step = lim / 2
        self.plot.getAxis("left").setTicks([[(v, _db_tick(v)) for v in (-lim, -step, 0.0, step, lim)]])
        for t, lx in self._regions:
            t.setPos(lx + 0.012, lim - 0.5)

    def redraw(self, model, selected: int, pair: dict | None, colours=None) -> None:
        self._last_redraw = (model, selected, pair, colours)
        bands = model.bands
        if colours is None or len(colours) != len(bands):
            colours = [band_colour(i) for i in range(len(bands))]
        total = model.response_db(GRID)
        peak = float(np.max(np.abs(total))) if total.size else 0.0
        m = max([peak] + [abs(b.gain) for b in bands])
        lim = 12 if m <= 11.5 else 24 if m <= 23.5 else 30
        if lim != self._lim:
            self.set_limit(lim)
        self.curve.setData(GRID, total)
        self._selected = selected if 0 <= selected < len(bands) else -1
        if self._selected >= 0:
            b = bands[self._selected]
            c = colours[self._selected]
            self.sel_curve.setData(GRID, model.band_response_db(self._selected, GRID))
            if c != self._sel_colour:                # pens and brushes only when the band colour changes
                self._sel_colour = c
                self.sel_curve.setPen(_pen(c, 2))
                self.sel_curve.setFillBrush(_node_brush(style.hexa(c, 0.25)))
            self.sel_curve.setVisible(True)
            self.halo.setData(x=[math.log10(b.fc)], y=[b.gain], size=[BALL_SIZE * HALO_SCALE],
                              brush=[pg.mkBrush(_qcolour(c, HALO_ALPHA))], pen=[pg.mkPen(None)])
        else:
            self.sel_curve.setVisible(False)
            self.halo.setData(x=[], y=[])

        xs, ys, sizes, brushes, pens = [], [], [], [], []
        glass = glass_spec.glass_values() if style.is_glass() else None
        light = style.THEME == "light"
        shines: list[int] = []
        self._nodes = []
        for i, b in enumerate(bands):
            c = colours[i]
            lx = math.log10(b.fc)
            self._nodes.append((i, lx, b.gain))
            xs.append(lx)
            ys.append(b.gain)
            sizes.append(22)
            if glass:
                ball = glass["ball"]
                rim = float(ball["rim_px"])
                brushes.append(_glass_ball_brush(c, ball["fill_alpha"] if b.enabled else ball["disabled_fill_alpha"]))
                pens.append(_glass_ball_pen(light, rim * (1.5 if i == self._selected else 1.0),
                                            None if b.enabled else c))
                if b.enabled:
                    shines.append(i)
                continue
            if b.enabled:          # Android: filled when on (no outline), hollow when bypassed (a band-colour ring)
                brushes.append(_node_brush(c))
                pens.append(pg.mkPen(None))
            else:
                brushes.append(_node_brush(style.CARD))
                pens.append(_node_pen(style.hexa(c, BYPASS_RING_ALPHA), 2))
        if glass:
            self._shine_on = True
            self.shine.setData(x=[xs[i] for i in shines], y=[ys[i] for i in shines], size=[sizes[i] for i in shines],
                               brush=[pg.mkBrush(_qcolour("#FFFFFF", glass["ball"]["highlight_alpha"]))] * len(shines))
        elif self._shine_on:                         # back from Glass: the highlights go
            self._shine_on = False
            self.shine.setData(x=[], y=[])
        self.nodes.setData(x=xs, y=ys, size=sizes, brush=brushes, pen=pens)
        self._sync_labels(bands, colours)

        for key, item in self.pair_items.items():
            if pair and key in pair:
                item.setData(FREQ_GRID, pair[key])
                item.setVisible(True)
            else:
                item.setVisible(False)

    def _sync_labels(self, bands, colours) -> None:
        while len(self._labels) < len(bands):
            t = pg.TextItem("", anchor=(0.5, 0.5))
            t.textItem.setFont(self._label_font)
            t.setZValue(6)
            self.plot.addItem(t, ignoreBounds=True)
            self._labels.append(t)
            self._label_state.append(None)
        while len(self._labels) > len(bands):
            self.plot.removeItem(self._labels.pop())
            self._label_state.pop()
        for i, (b, t) in enumerate(zip(bands, self._labels)):
            c = colours[i]
            state = (i, b.enabled, c, b.fc, b.gain)
            old = self._label_state[i]
            if old == state:
                continue
            self._label_state[i] = state
            if old is None or old[:3] != state[:3]:      # the text and colour only change with number / bypass / colour
                t.setText(str(i + 1))
                if style.is_glass():
                    t.setColor(c if not b.enabled else _glass_ball_text())
                else:
                    t.setColor(_qcolour(c, BYPASS_TEXT_ALPHA) if not b.enabled else ink_for(c))
            t.setPos(math.log10(b.fc), b.gain)

    # ------------------------------------------------------------------ hit tests
    def _scene_of(self, lx: float, gain: float) -> QPointF:
        return self.plot.vb.mapViewToScene(QPointF(lx, gain))

    def node_at(self, scene_pos) -> int | None:
        best, best_d = None, float(HIT_PX)
        for i, lx, g in self._nodes:
            p = self._scene_of(lx, g)
            d = math.hypot(p.x() - scene_pos.x(), p.y() - scene_pos.y())
            if d <= best_d:
                best, best_d = i, d
        return best

    def selected_near(self, scene_pos, radius: float) -> int | None:
        if self._selected < 0 or self._selected >= len(self._nodes):
            return None
        _i, lx, g = self._nodes[self._selected]
        p = self._scene_of(lx, g)
        return self._selected if math.hypot(p.x() - scene_pos.x(), p.y() - scene_pos.y()) <= radius else None


# ---------------------------------------------------------------------------------------------- knobs
class Knob(QWidget):
    """A raised rotary control: drag up or down, wheel, double-click = default. The value arc (band colour, with a
    glow) runs from the start of the sweep, or from the centre for the gain knob (bipolar). The shadow, body, bevel and highlight are painted once per size and theme into a
    cached pixmap; a repaint while turning only draws the arc and the pointer."""

    def __init__(self, lo, hi, default, colour, size, log=False, parent=None, bipolar=False):
        super().__init__(parent)
        self.lo, self.hi, self.default, self.colour, self.log = lo, hi, default, colour, log
        self.bipolar = bipolar         # the gain knob: its arc runs from the centre; the others from the start (as Android)
        self._v = default
        self._dragging = False
        self._hover = False
        self._y = 0.0
        self._static = None
        self._static_key = None
        self.on_begin = self.on_value = self.on_end = None
        self.setFixedSize(size, size)
        self.setCursor(Qt.CursorShape.SizeVerCursor)

    def _to_t(self, v: float) -> float:
        if self.log:
            return (math.log(v) - math.log(self.lo)) / (math.log(self.hi) - math.log(self.lo))
        return (v - self.lo) / (self.hi - self.lo)

    def _from_t(self, t: float) -> float:
        t = _clamp(t, 0.0, 1.0)
        if self.log:
            return math.exp(math.log(self.lo) + t * (math.log(self.hi) - math.log(self.lo)))
        return self.lo + t * (self.hi - self.lo)

    def set_value(self, v: float) -> None:
        v = _clamp(float(v), self.lo, self.hi)
        if v != self._v:
            self._v = v
            self.update()

    def set_colour(self, colour: str) -> None:
        if colour != self.colour:
            self.colour = colour
            self.update()

    def value(self) -> float:
        return self._v

    def _emit(self, v: float) -> None:
        v = _clamp(v, self.lo, self.hi)
        if v != self._v:
            self._v = v
            self.update()
        if self.on_value:
            self.on_value(self._v)

    # ------------------------------------------------------------------ painting
    def _geometry(self):
        s = float(self.width())
        m = max(4.0, s * 0.075)                      # room for the glow and the shadow
        w = max(3.4, s * 0.07)                       # the track and arc width
        r_arc = s / 2 - m - w / 2
        r_body = r_arc - w / 2 - max(2.0, s * 0.04)
        return s, w, r_arc, r_body

    def _build_static(self, dpr: float) -> QPixmap:
        """The static layer, step for step as Android's drawKnobBody (EqBandViews.kt): the plate's shadow and well, the
        well's lit lower lip, the track groove, the body's shadow, the body, its rim, the dished face and ring, the gloss.
        Gradients that fade to a transparent colour of another hue interpolate component-wise, as Compose and Skia do
        (Qt interpolates premultiplied), so those are built by _component_stops."""
        s, w, r_arc, rb = self._geometry()
        c = s / 2
        light = is_light()
        ink = style.TEXT                                  # Android: MaterialTheme.colorScheme.onSurface
        base = style.FILL_HOVER                           # Android: surfaceContainerHighest
        white, black = "#FFFFFF", "#000000"
        pm = QPixmap(max(1, int(s * dpr)), max(1, int(s * dpr)))
        pm.setDevicePixelRatio(dpr)
        pm.fill(Qt.GlobalColor.transparent)
        p = QPainter(pm)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        p.setPen(Qt.PenStyle.NoPen)
        # the plate under the whole control: a soft shadow, then a recessed well the track runs in
        r_well = r_arc + w / 2 + 1.5
        for k in range(6, 0, -1):
            p.setBrush(_qcolour(black, 0.035 if light else 0.09))
            p.drawEllipse(QPointF(c, c + s * 0.03), r_well + k * s * 0.008, r_well + k * s * 0.008)
        well = QLinearGradient(0, c - r_well, 0, c + r_well)
        well.setColorAt(0.0, _qcolour(black, 0.10 if light else 0.55))
        well.setColorAt(1.0, _qcolour(black, 0.02 if light else 0.18))
        p.setBrush(well)
        p.drawEllipse(QPointF(c, c), r_well, r_well)
        lip = QLinearGradient(0, c - r_well, 0, c + r_well)       # the lower edge of the well catches light
        _component_stops(lip, [(0.0, QColor(0, 0, 0, 0)),
                               (1.0, _qcolour(white if light else ink, 0.9 if light else 0.14))])
        p.setBrush(Qt.BrushStyle.NoBrush)
        p.setPen(QPen(QBrush(lip), 1.0))
        p.drawEllipse(QPointF(c, c), r_well, r_well)
        # the groove of the track
        rect = QRectF(c - r_arc, c - r_arc, 2 * r_arc, 2 * r_arc)
        groove = QPen(_qcolour(black, 0.11 if light else 0.5), w)
        groove.setCapStyle(Qt.PenCapStyle.RoundCap)
        p.setPen(groove)
        p.drawArc(rect, 225 * 16, -270 * 16)
        # the body: its own shadow, then a radial gradient lit from the top left
        p.setPen(Qt.PenStyle.NoPen)
        for k in range(7, 0, -1):
            p.setBrush(_qcolour(black, 0.05 if light else 0.15))
            p.drawEllipse(QPointF(c, c + s * 0.028), rb + k * s * 0.0075, rb + k * s * 0.0075)
        body = QRadialGradient(QPointF(c - rb * 0.38, c - rb * 0.5), rb * 1.75)
        if light:       # mirrors Android knob body (EqBandViews.kt): its own light greys, not a role
            stops = (QColor("#FFFFFF"), QColor("#F1F1F5"), QColor("#C9C9D0"))
        else:
            stops = (_oklab_mix(base, white, 0.30), _oklab_mix(base, white, 0.08), _oklab_mix(base, black, 0.7))
        for at, colour in zip((0.0, 0.45, 1.0), stops):
            body.setColorAt(at, colour)
        p.setBrush(body)
        p.drawEllipse(QPointF(c, c), rb, rb)
        bevel = QLinearGradient(c - rb, c - rb, c + rb, c + rb)   # the rim: bright top left, dark bottom right
        _component_stops(bevel, [(0.0, _qcolour(white, 1.0 if light else 0.5)), (0.5, _qcolour(white, 0.0)),
                                 (1.0, _qcolour(black, 0.28 if light else 0.6))])
        p.setBrush(Qt.BrushStyle.NoBrush)
        p.setPen(QPen(QBrush(bevel), max(1.2, s * 0.018)))
        p.drawEllipse(QPointF(c, c), rb - 0.6, rb - 0.6)
        rf = rb * 0.8                                              # a slightly dished face inside the rim
        face = QLinearGradient(c - rf, c - rf, c + rf, c + rf)
        _component_stops(face, [(0.0, _qcolour(black, 0.06 if light else 0.14)),
                                (1.0, _qcolour(white, 0.7 if light else 0.08))])
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(face)
        p.drawEllipse(QPointF(c, c), rf, rf)
        ring = QLinearGradient(c - rf, c - rf, c + rf, c + rf)
        _component_stops(ring, [(0.0, _qcolour(black, 0.18 if light else 0.5)),
                                (1.0, _qcolour(white, 0.9 if light else 0.16))])
        p.setBrush(Qt.BrushStyle.NoBrush)
        p.setPen(QPen(QBrush(ring), 1.0))
        p.drawEllipse(QPointF(c, c), rf, rf)
        # the gloss: a soft light patch at the top left
        gc = QPointF(c - rb * 0.34, c - rb * 0.46)
        spec = QRadialGradient(gc, rb * 0.62)
        spec.setColorAt(0.0, _qcolour(white, 0.85 if light else 0.30))
        spec.setColorAt(1.0, _qcolour(white, 0.0))
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(spec)
        p.drawEllipse(gc, rb * 0.62, rb * 0.62)
        p.end()
        return pm

    def paintEvent(self, _ev):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        if style.is_glass():
            self._paint_glass(p)
        else:
            self._paint_current(p)
        p.end()

    def _paint_glass(self, p) -> None:
        """A glass ring knob: a faint track ring, the value arc in the band colour from the default, a clear glass
        cap with a rim and a soft highlight, and one dot as the pointer. Nothing is cached: it is a few strokes."""
        v = glass_spec.glass_values()["knob"]
        s = float(self.width())
        c = s / 2
        k = s / float(v["design_px"])                   # the approved design is drawn on a 120 px square
        w = max(float(v["arc_min_px"]), float(v["arc_width_px"]) * k)
        r_arc = float(v["arc_radius"]) * k
        rc = float(v["cap_radius"]) * k
        start, sweep = float(v["arc_start_deg"]), float(v["arc_sweep_deg"])
        light = style.THEME == "light"
        rect = QRectF(c - r_arc, c - r_arc, 2 * r_arc, 2 * r_arc)
        track = QPen(glass_edge(float(v["track_alpha"]) * (float(v["track_light_factor"]) if light else 1.0)), w)
        track.setCapStyle(Qt.PenCapStyle.RoundCap)
        p.setPen(track)
        p.setBrush(Qt.BrushStyle.NoBrush)
        p.drawArc(rect, int(start * 16), int(-sweep * 16))
        t, td = _clamp(self._to_t(self._v), 0.0, 1.0), (0.5 if self.bipolar else 0.0)
        span = int(round(-sweep * (t - td) * 16))
        if span:
            arc = QPen(QColor(self.colour), w)
            arc.setCapStyle(Qt.PenCapStyle.RoundCap)
            p.setPen(arc)
            p.drawArc(rect, int((start - sweep * td) * 16), span)
        cap = QLinearGradient(0, c - rc, 0, c + rc)
        cap.setColorAt(0.0, _qcolour("#FFFFFF", float(v["cap_top_alpha"])))
        cap.setColorAt(1.0, _qcolour("#FFFFFF", float(v["cap_bottom_alpha"])))
        p.setBrush(cap)
        p.setPen(QPen(glass_edge(float(v["cap_rim_alpha_light" if light else "cap_rim_alpha_dark"])),
                      max(1.0, float(v["cap_rim_px"]) * k)))
        p.drawEllipse(QPointF(c, c), rc, rc)
        if self._hover or self._dragging:
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(_qcolour("#FFFFFF", float(v["drag_alpha" if self._dragging else "hover_alpha"])))
            p.drawEllipse(QPointF(c, c), rc, rc)
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(_qcolour("#FFFFFF", float(v["highlight_alpha"])))
        p.drawEllipse(QPointF(c, c + float(v["highlight_dy"]) * k), float(v["highlight_rx"]) * k,
                      float(v["highlight_ry"]) * k)
        ang = math.radians(start - sweep * t)
        rp = float(v["pointer_radius"]) * k
        tip = QPointF(c + rp * math.cos(ang), c - rp * math.sin(ang))
        p.setBrush(QColor(style.TEXT) if light else QColor("#FFFFFF"))
        dot = max(float(v["pointer_dot_min_px"]), float(v["pointer_dot_px"]) * k)
        p.drawEllipse(tip, dot, dot)

    def _paint_current(self, p):
        """The dynamic layer, as Android's drawKnobValue: the value arc in the band colour with two glow strokes under
        it (alpha 0.10 and 0.22, or 0.20 and 0.40 while turning), then the pointer with its shadow, the lit dot at the
        tip and a small cap. The arc is the band colour, never the accent."""
        dpr = self.devicePixelRatioF()
        key = (self.width(), style.THEME_ID, style.LOOK_SERIAL, dpr)
        if key != self._static_key:
            self._static = self._build_static(dpr)
            self._static_key = key
        p.drawPixmap(0, 0, self._static)
        s, w, r_arc, rb = self._geometry()
        c = s / 2
        ink = style.TEXT
        t, td = _clamp(self._to_t(self._v), 0.0, 1.0), (0.5 if self.bipolar else 0.0)
        span = int(round(-270 * (t - td) * 16))
        colour = QColor(self.colour)
        rect = QRectF(c - r_arc, c - r_arc, 2 * r_arc, 2 * r_arc)
        if span:
            for width, a_idle, a_drag in ((w * 2.6, 0.10, 0.20), (w * 1.6, 0.22, 0.40)):
                pen = QPen(_qcolour(self.colour, a_drag if self._dragging else a_idle), width)
                pen.setCapStyle(Qt.PenCapStyle.RoundCap)
                p.setPen(pen)
                p.drawArc(rect, int((225 - 270 * td) * 16), span)
            arc = QPen(colour, w)
            arc.setCapStyle(Qt.PenCapStyle.RoundCap)
            p.setPen(arc)
            p.drawArc(rect, int((225 - 270 * td) * 16), span)
        ang = math.radians(225 - 270 * t)
        ca, sa = math.cos(ang), -math.sin(ang)                  # Android's y axis points down
        inner = QPointF(c + rb * 0.18 * ca, c + rb * 0.18 * sa)
        tip = QPointF(c + rb * 0.70 * ca, c + rb * 0.70 * sa)
        shadow = QPen(_qcolour("#000000", 0.25), w * 0.62)
        shadow.setCapStyle(Qt.PenCapStyle.RoundCap)
        p.setPen(shadow)
        p.drawLine(inner + QPointF(0, 1.2), tip + QPointF(0, 1.2))
        line = QPen(_qcolour(ink, 0.85), w * 0.5)
        line.setCapStyle(Qt.PenCapStyle.RoundCap)
        p.setPen(line)
        p.drawLine(inner, tip)
        p.setPen(Qt.PenStyle.NoPen)                              # the lit dot at the tip
        p.setBrush(_qcolour(self.colour, 0.55 if self._dragging else 0.32))
        p.drawEllipse(tip, w * 1.25, w * 1.25)
        p.setBrush(colour)
        p.drawEllipse(tip, w * 0.62, w * 0.62)
        p.setBrush(_qcolour("#FFFFFF", 0.8))
        p.drawEllipse(tip + QPointF(-w * 0.16, -w * 0.16), w * 0.22, w * 0.22)
        p.setBrush(_qcolour(ink, 0.35))                          # the pointer's pivot: a tiny cap
        p.drawEllipse(QPointF(c, c), w * 0.3, w * 0.3)

    # ------------------------------------------------------------------ mouse
    def enterEvent(self, ev):
        self._hover = True
        self.update()
        super().enterEvent(ev)

    def leaveEvent(self, ev):
        self._hover = False
        self.update()
        super().leaveEvent(ev)

    def mousePressEvent(self, ev):
        if ev.button() != Qt.MouseButton.LeftButton:
            return
        self._dragging = True
        self._y = ev.position().y()
        self.update()
        if self.on_begin:
            self.on_begin()

    def mouseMoveEvent(self, ev):
        if not self._dragging:
            return
        y = ev.position().y()
        t = self._to_t(self._v) + (self._y - y) / 180.0
        self._y = y
        self._emit(self._from_t(t))

    def mouseReleaseEvent(self, ev):
        if self._dragging and ev.button() == Qt.MouseButton.LeftButton:
            self._dragging = False
            self.update()
            if self.on_end:
                self.on_end()

    def mouseDoubleClickEvent(self, _ev):
        if self.on_begin:
            self.on_begin()
        self._emit(self.default)
        if self.on_end:
            self.on_end()

    def wheelEvent(self, ev):
        steps = ev.angleDelta().y() / 120.0
        if not steps:
            return
        if self.on_begin:
            self.on_begin()
        self._emit(self._from_t(self._to_t(self._v) + 0.01 * steps))
        if self.on_end:
            self.on_end()


class Badge(QWidget):
    """The numbered colour dot of a band. Clicking it emits `clicked`. Repaints only when its state changes."""

    clicked = pyqtSignal()

    def __init__(self, size: int = 26, parent=None):
        super().__init__(parent)
        self._text = "–"
        self._colour = None
        self._enabled = True
        self.setFixedSize(size, size)
        self.setCursor(Qt.CursorShape.PointingHandCursor)

    def set_state(self, text: str, colour: str | None, enabled: bool = True) -> None:
        """`enabled` False (a bypassed band) draws the badge as a ring with the number in the band colour, as Android."""
        if text != self._text or colour != self._colour or enabled != self._enabled:
            self._text, self._colour, self._enabled = text, colour, enabled
            self.update()

    def mousePressEvent(self, ev):
        if ev.button() == Qt.MouseButton.LeftButton:
            self.clicked.emit()

    def paintEvent(self, _ev):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        if style.is_glass():
            self._paint_glass(p)
        else:
            self._paint_current(p)
        p.end()

    def _paint_glass(self, p) -> None:
        """A tinted glass bead: the band colour at the ball fill alpha, a rim, a small highlight, the number."""
        ball = glass_spec.glass_values()["ball"]
        light = style.THEME == "light"
        r = QRectF(self.rect()).adjusted(1, 1, -1, -1)
        rim = float(ball["rim_px"])
        if self._colour:
            rim_alpha = float(ball["rim_alpha_light" if light else "rim_alpha_dark"])
            p.setPen(QPen(glass_edge(rim_alpha) if self._enabled else _qcolour(self._colour, rim_alpha), rim))
            p.setBrush(_qcolour(self._colour, float(ball["fill_alpha" if self._enabled else "disabled_fill_alpha"])))
            p.drawEllipse(r)
            if self._enabled:                          # the shine only on a live band
                p.setPen(Qt.PenStyle.NoPen)
                p.setBrush(_qcolour("#FFFFFF", float(ball["highlight_alpha"])))
                d = r.width() * float(ball["highlight_radius"])
                p.drawEllipse(QPointF(r.left() + r.width() * float(ball["highlight_x"]),
                                      r.top() + r.height() * float(ball["highlight_y"])), d, d)
            p.setPen(QColor(style.TEXT if light else "#FFFFFF"))
            if not self._enabled:
                p.setPen(QColor(self._colour))         # a bypassed band: the number in the band colour
        else:
            p.setPen(QPen(glass_edge(0.35), 1.0))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawEllipse(r)
            p.setPen(QColor(style.TEXT_3))
        font = QFont(self.font())
        font.setPixelSize(max(10, int(self.height() * 0.46)))
        font.setWeight(QFont.Weight.Bold if self._colour else QFont.Weight.DemiBold)
        p.setFont(font)
        p.drawText(r, Qt.AlignmentFlag.AlignCenter, self._text)

    def _paint_current(self, p) -> None:
        """Android's BandBadge: a flat circle in the band colour with the number in the ink that reads on it; bypassed,
        a 1.5 px ring in the band colour with the number in the band colour."""
        r = QRectF(self.rect()).adjusted(1, 1, -1, -1)
        if self._colour and not self._enabled:
            p.setPen(QPen(QColor(self._colour), 1.5))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawEllipse(r.adjusted(0.75, 0.75, -0.75, -0.75))
            p.setPen(QColor(self._colour))
        elif self._colour:
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor(self._colour))
            p.drawEllipse(r)
            p.setPen(QColor(ink_for(self._colour)))
        else:
            p.setPen(QPen(_qcolour(style.INK, 0.2), 1.0))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawEllipse(r)
            p.setPen(QColor(style.TEXT_3))
        font = QFont(self.font())
        font.setPixelSize(max(10, int(self.height() * 0.46)))
        font.setWeight(QFont.Weight.DemiBold)
        p.setFont(font)
        p.drawText(r, Qt.AlignmentFlag.AlignCenter, self._text)


class BandRow(QWidget):
    """Lays its children out in one row that fills the width: each gets an equal share between `min_w` and `max_w`;
    when they do not fill the row they are centred. Narrower than the minimum, the scroll area scrolls."""

    def __init__(self, min_w: int, max_w: int, gap: int = 0, parent=None):
        super().__init__(parent)
        self.min_w, self.max_w, self.gap = min_w, max_w, gap
        self.items: list[QWidget] = []

    def add(self, widget: QWidget) -> None:
        widget.setParent(self)
        self.items.append(widget)
        widget.show()
        self.relayout()

    def clear(self) -> None:
        for w in self.items:
            w.hide()
            w.setParent(None)
            w.deleteLater()
        self.items = []

    def minimumSizeHint(self):
        n = len(self.items)
        return QSize(n * self.min_w + max(0, n - 1) * self.gap, 0)

    def sizeHint(self):
        n = len(self.items)
        return QSize(n * self.max_w + max(0, n - 1) * self.gap, 200)

    def resizeEvent(self, ev):
        super().resizeEvent(ev)
        self.relayout()

    def relayout(self) -> None:
        n = len(self.items)
        if not n:
            return
        avail = self.width()
        each = int(_clamp((avail - (n - 1) * self.gap) / n, self.min_w, self.max_w))
        x = max(0, (avail - (n * each + (n - 1) * self.gap)) // 2)
        for w in self.items:
            w.setGeometry(x, 0, each, self.height())
            x += each + self.gap


class BandCard(RaisedFrame):
    """One band in the Knobs view: badge, reset, bypass, shape, a large gain knob and small frequency and Q knobs.
    update_from() touches only the widgets whose value changed, so a drag costs almost nothing."""

    def __init__(self, editor: "EqEditor", index: int):
        super().__init__(14)
        self.setObjectName("bandCard")
        self.index = index
        self._editor = editor
        self._key = None
        self._last = {}
        pad = self.PAD + 9
        v = QVBoxLayout(self)
        v.setContentsMargins(pad, self.TOP_INSET + 9, pad, self.BOTTOM_INSET + 9)
        v.setSpacing(6)
        top = QHBoxLayout()
        top.setSpacing(4)
        self.badge = Badge(26)
        self.badge.setToolTip("Select this band")
        self.badge.clicked.connect(lambda: editor.select(self.index))
        top.addWidget(self.badge)
        self.reset_btn = button("↺", lambda: editor.reset_band(self.index), "plain",
                                "Reset this band: 0 dB and Q 1.0 (frequency and shape stay)")
        self.reset_btn.setFixedSize(26, 26)
        style.pill(self.reset_btn, 26)
        top.addWidget(self.reset_btn)
        top.addStretch(1)
        self.bypass = QCheckBox("Bypass")
        self.bypass.setToolTip("Leave this band out of the EQ")
        self.bypass.toggled.connect(lambda on: editor.bypass_band(self.index, on))
        top.addWidget(self.bypass)
        v.addLayout(top)

        self.shape = QComboBox()
        self.shape.addItems([name for _code, name in SHAPES])
        self.shape.activated.connect(lambda idx: editor.set_shape(self.index, SHAPES[idx][0]))
        v.addWidget(self.shape)

        gain_cap = label("Gain", "caption")
        gain_cap.setAlignment(Qt.AlignmentFlag.AlignCenter)
        v.addWidget(gain_cap)
        self.gain_knob = self._knob(editor, "gain", GAIN_RANGE, 0.0, 92, log=False)
        v.addWidget(self.gain_knob, alignment=Qt.AlignmentFlag.AlignCenter)
        self.gain_lbl = label("", "secondary")
        self.gain_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        v.addWidget(self.gain_lbl)

        small = QGridLayout()
        small.setHorizontalSpacing(4)
        small.setVerticalSpacing(2)
        self.fc_knob = self._knob(editor, "fc", FC_RANGE, 1000.0, 54, log=True)
        self.q_knob = self._knob(editor, "q", Q_RANGE, 1.0, 54, log=True)
        for col, (title, knob) in enumerate((("Freq (Hz)", self.fc_knob), ("Width (Q)", self.q_knob))):
            cap = label(title, "caption")
            cap.setAlignment(Qt.AlignmentFlag.AlignCenter)
            small.addWidget(cap, 0, col)
            small.addWidget(knob, 1, col, alignment=Qt.AlignmentFlag.AlignCenter)
        self.fc_lbl = label("", "secondary")
        self.q_lbl = label("", "secondary")
        for col, lbl in enumerate((self.fc_lbl, self.q_lbl)):
            lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
            small.addWidget(lbl, 2, col)
        v.addLayout(small)

    def _knob(self, editor, name, limits, default, size, log):
        knob = Knob(limits[0], limits[1], default, editor.colour(self.index), size, log=log, bipolar=(name == "gain"))
        knob.on_begin = editor.begin_edit
        knob.on_value = lambda val, n=name: editor.knob_value(self.index, n, val)
        knob.on_end = editor.end_edit
        return knob

    def _set_text(self, lbl: QLabel, text: str) -> None:
        if self._last.get(id(lbl)) != text:
            self._last[id(lbl)] = text
            lbl.setText(text)

    def update_from(self, i: int, b, selected: bool, colour: str | None = None) -> None:
        colour = colour or band_colour(i)
        key = (i, b.type, b.fc, b.gain, b.q, b.enabled, selected, colour)
        if key == self._key:
            return
        old, self._key = self._key, key
        self.index = i
        self.set_accent(colour if selected else None)
        self.badge.set_state(str(i + 1), colour, b.enabled)
        if old is None or old[3] != b.gain or old[4] != b.q:
            self.reset_btn.setEnabled(b.gain != 0.0 or b.q != 1.0)
        if self.bypass.isChecked() != (not b.enabled):
            self.bypass.setChecked(not b.enabled)
        shape = next(n for n, (code, _s) in enumerate(SHAPES) if code == b.type)
        if self.shape.currentIndex() != shape:
            self.shape.setCurrentIndex(shape)
        for knob, value in ((self.gain_knob, b.gain), (self.fc_knob, b.fc), (self.q_knob, b.q)):
            knob.set_colour(colour)
            knob.set_value(value)
        self._set_text(self.gain_lbl, f"{b.gain:+.1f} dB")
        self._set_text(self.fc_lbl, _hz_text(b.fc))
        self._set_text(self.q_lbl, f"{b.q:.2f}")


class FaderColumn(RaisedFrame):
    """One band in the Faders view: badge, gain, a vertical slider and the frequency."""

    def __init__(self, editor: "EqEditor", i: int):
        super().__init__(12)
        self._key = None
        pad = self.PAD + 4
        v = QVBoxLayout(self)
        v.setContentsMargins(pad, self.TOP_INSET + 8, pad, self.BOTTOM_INSET + 8)
        v.setSpacing(4)
        self.index = i
        self.badge = Badge(24)
        self.badge.clicked.connect(lambda: editor.select(self.index))
        v.addWidget(self.badge, alignment=Qt.AlignmentFlag.AlignHCenter)
        self.gain = label("", "secondary")
        self.gain.setAlignment(Qt.AlignmentFlag.AlignCenter)
        v.addWidget(self.gain)
        self.slider = GrabSlider(Qt.Orientation.Vertical)   # press anywhere on the column, no need to hit the handle
        self.slider.setRange(int(GAIN_RANGE[0] * 10), int(GAIN_RANGE[1] * 10))
        self.slider.setPageStep(10)
        self.slider.setMinimumHeight(180)
        self.slider.setMinimumWidth(48)
        self.slider.setSizePolicy(QSizePolicy.Policy.Expanding, QSizePolicy.Policy.Expanding)
        self.slider.setToolTip("Drag anywhere on the fader. Shift = fine, double-click = 0 dB")
        self.slider.valueChanged.connect(lambda val: editor._fader_moved(self.index, val))
        self.slider.sliderPressed.connect(editor.begin_edit)
        self.slider.sliderReleased.connect(editor.end_edit)
        v.addWidget(self.slider, stretch=1)   # the full column width takes presses
        self.fc = label("", "caption")
        self.fc.setAlignment(Qt.AlignmentFlag.AlignCenter)
        v.addWidget(self.fc)

    def __getitem__(self, name: str):
        """Dict-style access to the parts (frame, slider, gain, fc), as the Faders view once kept them."""
        return {"frame": self, "slider": self.slider, "gain": self.gain, "fc": self.fc}[name]

    def update_from(self, i: int, b, selected: bool, colour: str | None = None) -> None:
        colour = colour or band_colour(i)
        key = (i, b.gain, b.fc, selected, colour, b.enabled)
        if key == self._key:
            return
        self._key = key
        self.index = i
        self.set_accent(colour if selected else None)
        self.badge.set_state(str(i + 1), colour, b.enabled)
        self.slider.set_colour(colour)
        value = int(round(b.gain * 10))
        if self.slider.value() != value:
            self.slider.setValue(value)
        self.gain.setText(f"{b.gain:+.1f}")
        self.fc.setText(_hz_text(b.fc))


# ---------------------------------------------------------------------------------------------- editor
class EqEditor(QWidget):
    """The manual EQ tab: header (undo, load, tools, presets, push), graph and inspector, band views, preamp, status."""

    presets_requested = pyqtSignal()   # the Presets button was pressed: the main window opens the library window
    presets_changed = pyqtSignal()     # a preset was saved from here: an open library window should reload

    def __init__(self, audio_engine, workspaces: dict, pair_source, parent=None):
        super().__init__(parent)
        self.audio = audio_engine
        self.workspaces = workspaces               # kind -> Workspace (for "Load from fit" and the pair overlay)
        self._pair_source = pair_source            # () -> the Workspace whose pair is drawn
        self._unread = False                       # ui.json couldn't be read at start: read again before saving
        self._as_read = None                       # what was shown from the file afterwards: not saved back
        self.model = self._restore()
        self._pristine = self.model.to_dict()
        self.presets = presets.Library()           # My Library: shared with the Preset library window
        self.selected = 0 if self.model.bands else -1
        self._busy = 0                             # >0 while the widgets are being set from the model
        self._cards: list[BandCard] = []           # the Knobs view, one card per band
        self._faders: list[dict] = []              # the Faders view, one column per band
        self._txn = False                          # a drag / knob turn is open (one undo step)
        self._active = False                       # the tab is visible: the audio engine plays this EQ
        self._save_timer = QTimer(self)
        self._save_timer.setSingleShot(True)
        self._save_timer.setInterval(400)
        self._save_timer.timeout.connect(self.save_now)
        self._live_timer = QTimer(self)            # at most one heavy refresh per screen frame during a drag
        self._live_timer.setSingleShot(True)
        self._live_timer.setTimerType(Qt.TimerType.PreciseTimer)
        self._live_timer.timeout.connect(self._live_tick)
        self._live_dirty = False
        self._audio_timer = QTimer(self)           # the audio engine hears at most ~30 updates a second during a drag
        self._audio_timer.setSingleShot(True)
        self._audio_timer.setInterval(33)
        self._audio_timer.timeout.connect(self._audio_tick)
        self._audio_dirty = False
        self._loaded = self._snapshot()            # the EQ as last loaded (start, preset, fit, device, file): Restore
        self._last_counts = None
        self._colours: list[str] = []              # one per band, by frequency rank (see _update_colours)
        self._colour_key = None
        self._build()
        self.refresh()
        style.on_look(self, self.restyle)

    def restyle(self) -> None:
        """The look changed: band colours depend on light or dark, so they are drawn again (graph, balls, table, cards)."""
        self.push_btn.setIcon(shield_icon())       # a fresh icon: Qt keeps the pictures it derived from the old palette
        self.refresh()

    def _snapshot(self) -> tuple:
        return (self.model.preamp, [replace(b) for b in self.model.bands])

    def _differs_from_loaded(self) -> bool:
        return self.model.preamp != self._loaded[0] or self.model.bands != self._loaded[1]

    def colour(self, i: int) -> str:
        """Band i's colour in the chosen scheme (by frequency rank)."""
        return self._colours[i] if 0 <= i < len(self._colours) else band_colour(i)

    def _update_colours(self, live: bool = False) -> None:
        """Recompute the band colours, only when the band count, the frequency order or the scheme changed. While
        dragging (`live`) only a change of count does it: a band passing another swaps colours when the drag ends."""
        bands = self.model.bands
        if live and len(self._colours) == len(bands):
            return
        order = tuple(sorted(range(len(bands)), key=lambda k: (bands[k].fc, k)))
        key = (order, self.colour_picker.stops if hasattr(self, "colour_picker") else None, style.THEME)
        if key == self._colour_key:
            return
        self._colour_key = key
        stops = key[1] or bcol.BUILTIN_SCHEMES[bcol.DEFAULT_SCHEME]
        ramp = bcol.gradient_colours(stops, len(bands), style.THEME == "light")
        colours = [""] * len(bands)
        for rank, k in enumerate(order):
            colours[k] = ramp[rank]
        self._colours = colours

    def _scheme_changed(self) -> None:
        self.refresh()
        self._status(f"Band colours: {self.colour_picker.current_name()}.")

    def _live_interval(self) -> int:
        """Milliseconds between heavy redraws while dragging: one screen frame (4 ms on a 240 Hz monitor)."""
        try:
            rate = float(self.screen().refreshRate())
        except Exception:  # noqa: BLE001 - no screen yet (offscreen, being built): assume a fast one
            rate = 0.0
        return max(2, min(16, int(1000.0 / rate))) if rate >= 30 else 4

    # ------------------------------------------------------------------ persistence
    def _restore(self) -> ManualEq:
        try:
            stored = ui_settings.read_ui()
            self._unread = stored is None
            data = (stored or {}).get("manual_eq")
            if isinstance(data, dict):
                return ManualEq.from_dict(data)
        except Exception:  # noqa: BLE001 - a damaged entry must not stop the app; start empty instead
            pass
        return ManualEq()

    def _schedule_save(self) -> None:
        self._save_timer.start()

    def save_now(self) -> None:
        """Write the editor's state to ui.json (also runs a little after each change)."""
        self._save_timer.stop()
        if self._unread and not self._read_again():
            return
        data = self.model.to_dict()
        if data == self._as_read:
            return
        self._as_read = None
        ui_settings.set_setting("manual_eq", data)

    @property
    def unread(self) -> bool:
        """The saved EQ couldn't be read, so nothing is saved over it yet."""
        return self._unread

    def _read_again(self) -> bool:
        """The start-up read failed: read before the first save. True when the editor's EQ may be saved."""
        stored = ui_settings.read_ui()
        if stored is None:
            return False
        data = stored.get("manual_eq")
        if self.model.to_dict() != self._pristine:      # something new: keep a copy of what it replaces
            if data is not None and not ui_settings.keep_copy():
                return False
            self._unread = False
            return True
        self._unread = False
        if isinstance(data, dict):                      # nothing of the user's yet: show what the file holds
            try:
                self._replace(ManualEq.from_dict(data))
                self.model.forget_history()         # as after a normal start: Undo must not bring the empty editor back
                self.refresh()
            except Exception:  # noqa: BLE001 - a damaged entry, as in _restore
                pass
        self._as_read = self.model.to_dict()
        return False

    # ------------------------------------------------------------------ building the widgets
    def _build(self) -> None:
        outer = QVBoxLayout(self)
        outer.setContentsMargins(0, 0, 0, 0)
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        page = QWidget()
        body = QVBoxLayout(page)
        body.setContentsMargins(16, 14, 16, 14)
        body.setSpacing(12)
        scroll.setWidget(page)
        outer.addWidget(scroll)

        body.addLayout(self._build_header())

        graph_card = Card("EQ curve", "20 Hz to 20 kHz · drag a point to adjust")
        self.pair_chk = QCheckBox("Show pair")
        self.pair_chk.setToolTip("Draw the target and the source + this EQ, from the IEM or headphone tab "
                                 "(when both a source and a target are loaded there)")
        self.pair_chk.toggled.connect(lambda _on=False: self.refresh())
        self.colour_picker = ColourSchemePicker()
        self.colour_picker.changed.connect(self._scheme_changed)
        graph_card.header.addWidget(self.colour_picker)
        graph_card.header.addSpacing(10)
        graph_card.header.addWidget(self.pair_chk)
        self.graph = EqGraph()
        self.graph.band_selected.connect(self.select)
        self.graph.drag_started.connect(self.begin_edit)
        self.graph.band_dragged.connect(self._drag_band)
        self.graph.drag_finished.connect(self.end_edit)
        self.graph.q_wheel.connect(self._wheel_q)
        self.graph.band_added.connect(self._add_at)
        self.graph.band_menu.connect(self._band_menu)
        graph_card.add(self.graph, stretch=1)
        graph_card.add(self._build_inspector())
        body.addWidget(graph_card, stretch=1)

        body.addWidget(self._build_band_controls(), stretch=1)
        body.addWidget(self._build_preamp())
        self.status_lbl = label("", "caption", wrap=True)
        body.addWidget(self.status_lbl)

        for seq, slot in ((QKeySequence("Ctrl+Z"), self.undo), (QKeySequence("Ctrl+Y"), self.redo),
                          (QKeySequence("Ctrl+Shift+Z"), self.redo)):
            sc = QShortcut(seq, self)
            sc.setContext(Qt.ShortcutContext.WidgetWithChildrenShortcut)
            sc.activated.connect(slot)

    def _build_header(self) -> QHBoxLayout:
        row = QHBoxLayout()
        row.setSpacing(8)
        title = label("Manual EQ", "cardTitle")
        row.addWidget(title)
        row.addSpacing(10)
        self.undo_btn = button("↶  Undo", self.undo, None, "Undo the last change (Ctrl+Z)")
        self.redo_btn = button("↷  Redo", self.redo, None, "Redo the change you undid (Ctrl+Y or Ctrl+Shift+Z)")
        self.restore_btn = button("Restore", self.restore_loaded, None,
                                  "Bring back the EQ as it was when it was last loaded (start-up, a preset, a fit, "
                                  "the device or a file). One undo step. Disabled while nothing differs.")
        self.reset_btn = button("Reset", self.reset_all, None, RESET_TEXT)
        for b in (self.undo_btn, self.redo_btn, self.restore_btn, self.reset_btn):
            b.setMinimumHeight(32)
            style.pill(b, 32)
            row.addWidget(b)
        self.load_btn = QToolButton()
        self.load_btn.setObjectName("tonalTool")
        style.pill(self.load_btn, 32)
        self.load_btn.setMinimumHeight(32)
        self.load_btn.setText("Load from fit  ▾")
        self.load_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.load_btn.setPopupMode(QToolButton.ToolButtonPopupMode.InstantPopup)
        menu = QMenu(self.load_btn)
        menu.addAction("IEMs fit", lambda _c=False: self.load_fit(squig.KIND_IEM))
        menu.addAction("Headphones fit", lambda _c=False: self.load_fit(squig.KIND_HEADPHONE))
        self.load_btn.setMenu(menu)
        row.addWidget(self.load_btn)
        self.tools_btn = QToolButton()
        self.tools_btn.setObjectName("tonalTool")
        style.pill(self.tools_btn, 32)
        self.tools_btn.setMinimumHeight(32)
        self.tools_btn.setText("Tools  ▾")
        self.tools_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.tools_btn.setPopupMode(QToolButton.ToolButtonPopupMode.InstantPopup)
        self.tools_btn.setMenu(self._tools_menu())
        row.addWidget(self.tools_btn)
        row.addStretch(1)
        row.addWidget(button("Presets", self.presets_requested.emit, None,
                             "Browse saved EQs and favourites, find EQs online, import and export"))
        self.play_btn = button("▶  Play", self.toggle_play, None, "Play this EQ on the sound device (A/B)")
        self.play_btn.setEnabled(bool(getattr(self.audio, "available", False)))
        row.addWidget(self.play_btn)
        self.push_btn = button("Push to Equalizer APO", self.push, "primary",
                                "Saves 'Manual EQ.txt' in Equalizer APO's config folder and makes it the active profile.")
        self.push_btn.setIcon(shield_icon())
        self.push_btn.setMinimumHeight(36)
        style.pill(self.push_btn, 36)
        row.addWidget(self.push_btn)
        return row

    def _tools_menu(self) -> QMenu:
        m = QMenu(self)
        m.addAction("Flatten (all gains to 0 dB)", lambda _c=False: self._do(self.model.flatten))
        m.addAction("Zero all gains (keep frequencies)", lambda _c=False: self.zero_gains())
        m.addAction("Sort by frequency", lambda _c=False: self._do(self.model.sort))
        m.addAction("Clear all bands (no bands, preamp 0 dB)", lambda _c=False: self.clear_all())
        m.addSeparator()
        m.addAction("Save as preset…", lambda _c=False: self.save_as_preset())
        m.addSeparator()
        m.addAction("Import file…", lambda _c=False: self.import_file())
        m.addAction("Paste from clipboard", lambda _c=False: self.paste())
        m.addSeparator()
        m.addAction("Copy as APO text", lambda _c=False: self._copy(self.model.to_apo_text(), "Equalizer APO"))
        m.addAction("Copy as AutoEQ text", lambda _c=False: self._copy(self.model.to_autoeq_text(), "AutoEQ"))
        m.addAction("Export APO…", lambda _c=False: self._save_text(
            "Export Equalizer APO / ParametricEQ", "Manual EQ.txt", self.model.to_apo_text()))
        m.addAction("Export AutoEQ…", lambda _c=False: self._save_text(
            "Export AutoEQ ParametricEQ", "Manual EQ (AutoEQ).txt", self.model.to_autoeq_text()))
        m.addAction("Export Wavelet…", lambda _c=False: self.export_wavelet())
        return m

    def _build_inspector(self) -> QWidget:
        self.inspector = QWidget()
        row = QHBoxLayout(self.inspector)
        row.setContentsMargins(0, 4, 0, 0)
        row.setSpacing(12)
        row.addWidget(label("Band", "sectionLabel"))
        self.badge = Badge(30)
        row.addWidget(self.badge)
        self.prev_btn = button("‹", lambda: self.select(self.selected - 1), "plain", "Previous band")
        self.next_btn = button("›", lambda: self.select(self.selected + 1), "plain", "Next band")
        row.addWidget(self.prev_btn)
        row.addWidget(self.next_btn)
        row.addSpacing(8)

        row.addWidget(label("Shape", "sectionLabel"))
        self.shape_combo = QComboBox()
        self.shape_combo.addItems([name for _c, name in SHAPES])
        self.shape_combo.setMinimumWidth(150)
        self.shape_combo.activated.connect(lambda idx: self.set_shape(self.selected, SHAPES[idx][0]))
        row.addWidget(self.shape_combo)

        self.fc_spin = self._spin(FC_RANGE, 0, "Hz", lambda: self._spin_changed("fc", self.fc_spin),
                                  lambda d: self._step_fc(d))
        row.addWidget(label("Frequency", "sectionLabel"))
        row.addWidget(self.fc_spin)
        self.gain_spin = self._spin(GAIN_RANGE, 1, "dB", lambda: self._spin_changed("gain", self.gain_spin),
                                    lambda d: self._step("gain", 0.1 * d))
        row.addWidget(label("Gain", "sectionLabel"))
        row.addWidget(self.gain_spin)
        self.q_spin = self._spin(Q_RANGE, 2, "", lambda: self._spin_changed("q", self.q_spin),
                                 lambda d: self._step("q", 0.05 * d))
        row.addWidget(label("Width (Q)", "sectionLabel"))
        row.addWidget(self.q_spin)
        row.addStretch(1)
        self.bypass_switch = Switch("Bypass")
        self.bypass_switch.toggled.connect(lambda on: self.bypass_band(self.selected, on))
        row.addWidget(self.bypass_switch)
        return self.inspector

    def _spin(self, limits, decimals, unit, on_edit, on_step) -> QWidget:
        """− [value unit] + : the spin box takes typed values (applied on Enter or when it loses focus)."""
        box = QFrame()
        box.setObjectName("stat")
        h = QHBoxLayout(box)
        h.setContentsMargins(2, 2, 2, 2)
        h.setSpacing(0)
        minus = button("−", lambda: on_step(-1), "stepper", "Smaller")
        plus = button("+", lambda: on_step(1), "stepper", "Larger")
        spin = QDoubleSpinBox()
        spin.setRange(*limits)
        spin.setDecimals(decimals)
        spin.setButtonSymbols(QDoubleSpinBox.ButtonSymbols.NoButtons)
        spin.setAlignment(Qt.AlignmentFlag.AlignCenter)
        spin.setMinimumWidth(92)
        spin.editingFinished.connect(on_edit)
        h.addWidget(minus)
        h.addWidget(spin, stretch=1)
        h.addWidget(plus)
        if unit:
            h.addWidget(label(unit, "secondary"))
        box.spin = spin
        box.setMinimumWidth(190)
        return box

    def _build_band_controls(self) -> QWidget:
        self.band_card = Card("Band controls", "")
        self.count_lbl = self.band_card.caption_lbl
        self.count_lbl.setVisible(True)
        self.add_btn = button("+ Add band", self.add_band, "tinted", ADD_TEXT)
        self.band_card.header.addWidget(self.add_btn)
        self.remove_btn = button("− Remove band", self.remove_last_band, "tinted", REMOVE_TEXT)
        self.band_card.header.addWidget(self.remove_btn)
        self.view_seg = Segmented(["Knobs", "Faders", "Table"])
        self.view_seg.clicked.connect(self._show_view)
        self.band_card.header.addWidget(self.view_seg)

        self.stack = QStackedWidget()
        # Knobs: one raised card per band, sharing the full width
        self.knob_host = BandRow(CARD_MIN_W, CARD_MAX_W, gap=-2)
        knobs = QScrollArea()
        knobs.setFrameShape(QFrame.Shape.NoFrame)
        knobs.setWidgetResizable(True)
        knobs.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAsNeeded)
        knobs.setVerticalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        knobs.setWidget(self.knob_host)
        knobs.setMinimumHeight(372)
        self.stack.addWidget(knobs)
        # Faders: vertical sliders, the same way
        self.fader_host = BandRow(FADER_MIN_W, FADER_MAX_W, gap=-2)
        faders = QScrollArea()
        faders.setFrameShape(QFrame.Shape.NoFrame)
        faders.setWidgetResizable(True)
        faders.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAsNeeded)
        faders.setWidget(self.fader_host)
        faders.setMinimumHeight(372)
        self.stack.addWidget(faders)
        # Table
        self.table = QTableWidget(0, 7)
        self.table.setHorizontalHeaderLabels(["#", "Shape", "Freq (Hz)", "Gain (dB)", "Q", "Bypass", ""])
        self.table.horizontalHeader().setSectionResizeMode(QHeaderView.ResizeMode.Stretch)
        self.table.horizontalHeader().setDefaultAlignment(Qt.AlignmentFlag.AlignLeft | Qt.AlignmentFlag.AlignVCenter)
        self.table.verticalHeader().setVisible(False)
        self.table.verticalHeader().setDefaultSectionSize(34)
        self.table.setShowGrid(False)
        self.table.setMinimumHeight(260)
        self.table.cellChanged.connect(self._table_edited)
        self.table.cellPressed.connect(lambda r, _c: self.select(r))
        self.stack.addWidget(self.table)
        self.band_card.add(self.stack, stretch=1)
        self.view_seg.set_current(0)
        return self.band_card

    def _build_preamp(self) -> QWidget:
        card = Card("Preamp", "")
        row = QHBoxLayout()
        row.setSpacing(12)
        self.preamp_slider = GrabSlider(Qt.Orientation.Horizontal)
        self.preamp_slider.setToolTip("Drag anywhere on the slider. Shift = fine, double-click = 0 dB")
        self.preamp_slider.setRange(int(PREAMP_RANGE[0] * 10), int(PREAMP_RANGE[1] * 10))
        self.preamp_slider.setPageStep(10)
        self.preamp_slider.valueChanged.connect(self._preamp_moved)
        self.preamp_slider.sliderPressed.connect(self.begin_edit)
        self.preamp_slider.sliderReleased.connect(self.end_edit)
        row.addWidget(self.preamp_slider, stretch=1)
        self.preamp_value = label("", "statValue")
        self.preamp_value.setMinimumWidth(96)
        self.preamp_value.setAlignment(Qt.AlignmentFlag.AlignCenter)
        row.addWidget(self.preamp_value)
        self.clip_lbl = label("", "warning")
        self.clip_lbl.setVisible(False)
        row.addWidget(self.clip_lbl)
        self.avoid_btn = button("Avoid clipping", self.avoid_clipping, "primary",
                                 "Set the preamp so the curve + preamp peaks at 0 dB")
        row.addWidget(self.avoid_btn)
        card.add(row)
        return card

    # ------------------------------------------------------------------ refresh
    def refresh(self, live: bool = False) -> None:
        """Redraw everything from the model. `live` (during a drag) skips the less urgent bits and coalesces the
        expensive ones (graph, clipping search, audio) to one per frame; a non-live refresh does it all now."""
        self._busy += 1
        try:
            self._update_colours(live)
            self._clamp_selection()
            self._refresh_inspector()
            self._refresh_views(live)
            self._refresh_header()
        finally:
            self._busy -= 1
        if not live:
            self._live_timer.stop()
            self._live_dirty = False
            self._refresh_heavy(False)
        elif self._live_timer.isActive():
            self._live_dirty = True            # the timer's tick will draw the latest state
        else:
            self._refresh_heavy(True)
            self._live_timer.start(self._live_interval())

    def _live_tick(self) -> None:
        if self._live_dirty:
            self._live_dirty = False
            self._refresh_heavy(True)
            self._live_timer.start(self._live_interval())    # keep the cadence while the drag continues

    def _refresh_heavy(self, live: bool = False) -> None:
        """The costly part of a refresh: graph redraw, clipping search, audio publish. While dragging (`live`) the
        clipping search is skipped (the preamp readout catches up when the drag ends) and audio is coalesced."""
        self._busy += 1
        try:
            self.graph.redraw(self.model, self.selected, self._pair_curves(), self._colours)
            self._refresh_preamp(search=not live)
        finally:
            self._busy -= 1
        if self._active:
            if live:
                self._publish_audio_soon()
            else:
                self._audio_timer.stop()
                self._audio_dirty = False
                self._publish_audio()

    def _publish_audio_soon(self) -> None:
        if self._audio_timer.isActive():
            self._audio_dirty = True
        else:
            self._publish_audio()
            self._audio_timer.start()

    def _audio_tick(self) -> None:
        if self._audio_dirty:
            self._audio_dirty = False
            self._publish_audio()
            self._audio_timer.start()

    def _clamp_selection(self) -> None:
        n = len(self.model.bands)
        self.selected = -1 if n == 0 else _clamp(self.selected, 0, n - 1)

    def _refresh_inspector(self) -> None:
        bands = self.model.bands
        has = 0 <= self.selected < len(bands)
        self.inspector.setEnabled(has)
        self.prev_btn.setEnabled(self.selected > 0)
        self.next_btn.setEnabled(has and self.selected < len(bands) - 1)
        if not has:
            self.badge.set_state("–", None)
            return
        b = bands[self.selected]
        self.badge.set_state(str(self.selected + 1), self.colour(self.selected), b.enabled)
        shape = next(n for n, (c, _s) in enumerate(SHAPES) if c == b.type)
        if self.shape_combo.currentIndex() != shape:
            self.shape_combo.setCurrentIndex(shape)
        for box, value in ((self.fc_spin, b.fc), (self.gain_spin, b.gain), (self.q_spin, b.q)):
            spin = box.spin
            if spin.value() != round(value, spin.decimals()):
                spin.setValue(value)
        if self.bypass_switch.isChecked() != (not b.enabled):
            self.bypass_switch.setChecked(not b.enabled)

    def _refresh_views(self, live: bool) -> None:
        n = len(self.model.bands)
        if len(self._cards) != n or len(self._faders) != n:
            self._rebuild_views()
        for i, b in enumerate(self.model.bands):
            sel = i == self.selected
            c = self.colour(i)
            self._cards[i].update_from(i, b, sel, c)
            self._faders[i].update_from(i, b, sel, c)
        if not live:
            self._update_table()
        enabled = sum(1 for b in self.model.bands if b.enabled)
        if self._last_counts != (n, enabled):
            self._last_counts = (n, enabled)
            self.count_lbl.setText(f"{n} band{'s' if n != 1 else ''} · {enabled} enabled")
            full = n >= MAX_BANDS
            self.add_btn.setEnabled(not full)
            self.add_btn.setToolTip(MAX_BANDS_TEXT if full else ADD_TEXT)
            self.remove_btn.setEnabled(n > 0)

    def _rebuild_views(self) -> None:
        """The band views for the current band count (only when the count changes; values update in place)."""
        self.knob_host.clear()
        self.fader_host.clear()
        self._cards = []
        self._faders = []
        for i in range(len(self.model.bands)):
            card = BandCard(self, i)
            self.knob_host.add(card)
            self._cards.append(card)
            fader = FaderColumn(self, i)
            self.fader_host.add(fader)
            self._faders.append(fader)
        self._rebuild_table()

    def _rebuild_table(self) -> None:
        for r in range(self.table.rowCount()):
            for c in (1, 5, 6):
                w = self.table.cellWidget(r, c)
                if w is not None:
                    self.table.removeCellWidget(r, c)
                    w.deleteLater()
        self.table.setRowCount(0)
        self.table.setRowCount(len(self.model.bands))
        for r in range(len(self.model.bands)):
            num = QTableWidgetItem(str(r + 1))
            num.setFlags(Qt.ItemFlag.ItemIsEnabled)
            self.table.setItem(r, 0, num)
            shape = QComboBox()
            shape.addItems([name for _c, name in SHAPES])
            shape.activated.connect(lambda idx, n=r: self.set_shape(n, SHAPES[idx][0]))
            self.table.setCellWidget(r, 1, shape)
            for c in (2, 3, 4):
                self.table.setItem(r, c, QTableWidgetItem(""))
            bypass = QCheckBox()
            bypass.toggled.connect(lambda on, n=r: self.bypass_band(n, on))
            holder = QWidget()
            hl = QHBoxLayout(holder)
            hl.setContentsMargins(0, 0, 0, 0)
            hl.addWidget(bypass, alignment=Qt.AlignmentFlag.AlignCenter)
            self.table.setCellWidget(r, 5, holder)
            delete = QPushButton("✕")
            delete.setCursor(Qt.CursorShape.PointingHandCursor)
            delete.setToolTip("Delete this band")
            delete.clicked.connect(lambda _c=False, n=r: self.remove_band(n))
            self.table.setCellWidget(r, 6, delete)
        self._update_table()

    def _update_table(self) -> None:
        for r, b in enumerate(self.model.bands):
            if r >= self.table.rowCount():
                break
            shape = self.table.cellWidget(r, 1)
            shape.setCurrentIndex(next(n for n, (c, _s) in enumerate(SHAPES) if c == b.type))
            for c, text in ((2, f"{b.fc:.0f}"), (3, f"{b.gain:.1f}"), (4, f"{b.q:.2f}")):
                item = self.table.item(r, c)
                if item.text() != text:
                    item.setText(text)
            holder = self.table.cellWidget(r, 5)
            bypass = holder.findChild(QCheckBox)
            if bypass.isChecked() != (not b.enabled):
                bypass.setChecked(not b.enabled)
            self.table.item(r, 0).setBackground(_qcolour(self.colour(r), 0.18)
                                                if r == self.selected else QColor(0, 0, 0, 0))

    def _refresh_preamp(self, search: bool = True) -> None:
        pre = self.model.preamp
        if self.preamp_slider.value() != int(round(pre * 10)):
            self.preamp_slider.setValue(int(round(pre * 10)))
        text = f"{pre:.1f} dB"
        if self.preamp_value.text() != text:
            self.preamp_value.setText(text)
        if not search:
            return
        over = self.model.clipping_over_db()
        clipping = over > 0.05
        self.clip_lbl.setVisible(clipping)
        if clipping:
            self.clip_lbl.setText(f"! Clipping risk — {over:.1f} dB over")
            repolish(self.clip_lbl)

    def _refresh_header(self) -> None:
        self.undo_btn.setEnabled(self.model.can_undo)
        self.redo_btn.setEnabled(self.model.can_redo)
        self.restore_btn.setEnabled(self._differs_from_loaded())

    def _pair_curves(self) -> dict | None:
        """Target and source + this EQ from the workspace the overlay reads, when both are loaded."""
        if not self.pair_chk.isChecked():
            return None
        ws = self._pair_source()
        if ws is None:
            return None
        c = ws._curves_now()
        if "src" not in c or "tgt" not in c:
            return None
        eq = self.model.response_db(FREQ_GRID)
        m = c["mask"]
        level = float(np.mean((c["tgt"] - c["src"] - eq)[m])) if m.any() else 0.0
        return {"target": c["tgt"], "source": c["src"], "post": c["src"] + eq + level}

    def _publish_audio(self) -> None:
        try:
            self.audio.set_filters(self.model.to_filters(), preamp_db=self.model.preamp)
        except Exception:  # noqa: BLE001 - a device or DSP hiccup must not break editing
            pass

    # ------------------------------------------------------------------ one place for every change
    def begin_edit(self) -> None:
        """Start a change made of many small steps (a drag): one undo step in all."""
        if not self._txn:
            self._txn = True
            self.model.begin_change()

    def end_edit(self) -> None:
        if self._txn:
            self._txn = False
            self.model.end_change()
            self.refresh()
            self._schedule_save()

    def _do(self, fn, *args, live: bool = False):
        """Run one model change (one undo step unless a drag is open), then redraw and save."""
        result = None
        try:
            result = fn(*args)
        except (ValueError, IndexError) as e:
            self._status(str(e))
        self.refresh(live=live)
        if not live:
            self._schedule_save()
        return result

    def _status(self, text: str) -> None:
        self.status_lbl.setText(text)

    def select(self, i: int) -> None:
        n = len(self.model.bands)
        if n == 0:
            self.selected = -1
        elif 0 <= i < n:
            self.selected = i
        else:
            return
        self.refresh()

    def add_band(self) -> None:
        if len(self.model.bands) >= MAX_BANDS:
            self._status(MAX_BANDS_TEXT)
            return
        fc = next_set_point([b.fc for b in self.model.bands])
        if fc is None:                       # bands dragged over every set point: the widest gap instead
            fc = largest_gap_fc([b.fc for b in self.model.bands])
        i = self._do(self.model.insert_sorted, fc, "PK", 0.0, q_for_octaves(1.0))
        if i is not None:
            self.select(i)

    def remove_last_band(self) -> None:
        """"- Remove band": takes out the highest-numbered band (the last in the list), one undo step."""
        if self.model.bands:
            self.remove_band(len(self.model.bands) - 1)

    def _add_at(self, fc: float, gain: float) -> None:
        if len(self.model.bands) >= MAX_BANDS:
            self._status(MAX_BANDS_TEXT)
            return
        i = self._do(self.model.insert_sorted, fc, "PK", gain, 1.0)
        if i is not None:
            self.select(i)

    def remove_band(self, i: int) -> None:
        self._do(self.model.remove, i)
        self.selected = min(i, len(self.model.bands) - 1)
        self.refresh()

    def duplicate_band(self, i: int) -> None:
        j = self._do(self.model.duplicate, i)
        if j is not None:
            self.select(j)

    def bypass_band(self, i: int, on: bool) -> None:
        if self._busy or not (0 <= i < len(self.model.bands)):
            return
        if self.model.bands[i].enabled == (not on):
            return
        self._do(self.model.bypass, i, on)

    def set_shape(self, i: int, code: str) -> None:
        if self._busy or not (0 <= i < len(self.model.bands)):
            return
        self._do(self.model.set_field, i, "type", code)

    def knob_value(self, i: int, name: str, value: float) -> None:
        """A knob turned (during a turn, begin_edit/end_edit make it one step)."""
        self.selected = i
        self._do(self.model.set_field, i, name, value, live=True)

    def _drag_band(self, i: int, fc: float, gain: float) -> None:
        if not (0 <= i < len(self.model.bands)):
            return
        self.selected = i
        self._do(self.model.move, i, fc, gain, live=True)

    def _wheel_q(self, i: int, factor: float) -> None:
        if not (0 <= i < len(self.model.bands)):
            return
        self.begin_edit()
        self._do(self.model.set_field, i, "q", self.model.bands[i].q * factor, live=True)
        self.end_edit()

    def _band_menu(self, i: int, global_pos) -> None:
        if not (0 <= i < len(self.model.bands)):
            return
        b = self.model.bands[i]
        menu = QMenu(self)
        bypass = menu.addAction("Bypass")
        bypass.setCheckable(True)
        bypass.setChecked(not b.enabled)
        bypass.triggered.connect(lambda on: self.bypass_band(i, on))
        menu.addAction("Duplicate", lambda _c=False: self.duplicate_band(i))
        menu.addAction("Delete", lambda _c=False: self.remove_band(i))
        shape_menu = menu.addMenu("Shape")
        for code, name in SHAPES:
            act = shape_menu.addAction(name)
            act.setCheckable(True)
            act.setChecked(b.type == code)
            act.triggered.connect(lambda _c=False, c=code: self.set_shape(i, c))
        menu.exec(global_pos)

    def _step(self, name: str, delta: float) -> None:
        if self.selected < 0:
            return
        b = self.model.bands[self.selected]
        self._do(self.model.set_field, self.selected, name, getattr(b, name) + delta)

    def _step_fc(self, direction: int) -> None:
        if self.selected < 0:
            return
        fc = self.model.bands[self.selected].fc * 2.0 ** (direction / 12.0)
        self._do(self.model.set_field, self.selected, "fc", fc)

    def _spin_changed(self, name: str, box: QWidget) -> None:
        """Typed values: applied when committed; a value that only got rounded for display is ignored."""
        if self._busy or not (0 <= self.selected < len(self.model.bands)):
            return
        value = box.spin.value()
        current = getattr(self.model.bands[self.selected], name)
        tolerance = {"fc": 0.5, "gain": 0.05, "q": 0.005}[name]
        if abs(value - current) < tolerance:
            return
        self._do(self.model.set_field, self.selected, name, value)

    def _fader_moved(self, i: int, value: int) -> None:
        if self._busy or i >= len(self.model.bands):
            return
        self._do(self.model.set_field, i, "gain", value / 10.0, live=self._txn)

    def _preamp_moved(self, value: int) -> None:
        if self._busy:
            return
        self._do(self.model.set_preamp, value / 10.0, live=self._txn)

    def _table_edited(self, row: int, col: int) -> None:
        if self._busy or not (0 <= row < len(self.model.bands)) or col not in (2, 3, 4):
            return
        name = {2: "fc", 3: "gain", 4: "q"}[col]
        try:
            value = float(self.table.item(row, col).text().replace(",", "."))
        except ValueError:
            self.refresh()
            return
        self._do(self.model.set_field, row, name, value)

    def avoid_clipping(self) -> None:
        """Preamp to minus the curve's highest point (one undo step)."""
        self._do(self.model.avoid_clipping)
        self._status(f"Preamp set to {self.model.preamp:.1f} dB so the curve plus preamp stays at or below 0 dB.")

    def _show_view(self, index: int) -> None:
        self.stack.setCurrentIndex(index)

    # ------------------------------------------------------------------ header actions
    def undo(self) -> None:
        if self._txn:
            return
        if self.model.undo():
            self._clamp_selection()
            self.refresh()
            self._schedule_save()
        else:
            self._status("Nothing to undo.")

    def redo(self) -> None:
        if self._txn:
            return
        if self.model.redo():
            self._clamp_selection()
            self.refresh()
            self._schedule_save()
        else:
            self._status("Nothing to redo.")

    def _replace(self, new: ManualEq, remember: bool = True) -> None:
        """Make `new` the EQ: one undo step, so Undo brings the old one back. It also becomes what Restore brings
        back (every way of loading an EQ ends here), unless `remember` is False (Restore itself)."""
        if remember:
            self._loaded = (new.preamp, [replace(b) for b in new.bands])
        self.begin_edit()
        try:
            self.model.reset()
            for b in new.bands:
                self.model.add(b.fc, b.type, b.gain, b.q, b.enabled)
            self.model.set_preamp(new.preamp)
        finally:
            self.end_edit()
        self.selected = 0 if self.model.bands else -1
        self.refresh()

    def restore_loaded(self) -> None:
        """Back to the EQ as it was when last loaded (one undo step)."""
        if not self._differs_from_loaded():
            return
        preamp, bands = self._loaded
        self._replace(ManualEq(bands, preamp), remember=False)
        self._status("Restored the EQ as it was when you loaded it. Undo brings your edits back.")

    def reset_all(self) -> None:
        """The full reset: the same number of bands, all reset (flat peaks spread evenly across 20 Hz..20 kHz, low
        to high, with a matching Q; see ManualEq.full_reset), preamp 0 dB. Asks first; one undo step."""
        n = len(self.model.bands)
        if not n and self.model.preamp == 0.0:
            return
        answer = QMessageBox.question(
            self, "Reset the EQ", f"Reset all {n} band{'s' if n != 1 else ''}? They stay, but each becomes a flat "
            "peak (0 dB, on), spread evenly from 20 Hz to 20 kHz with a matching width, and the preamp goes to "
            "0 dB. You can undo this.")
        if answer != QMessageBox.StandardButton.Yes:
            return
        self._do(self.model.full_reset)
        self.selected = 0 if self.model.bands else -1
        self.refresh()
        q = f", Q {self.model.bands[0].q:.2f}" if self.model.bands else ""
        self._status(f"Reset {n} band{'s' if n != 1 else ''}: flat peaks spread from 20 Hz to 20 kHz{q}, "
                     "preamp 0 dB. Undo brings your settings back.")

    def zero_gains(self) -> None:
        """Every band to 0 dB with Q 1.0, preamp 0 dB; frequencies and shapes stay (after asking; one undo step)."""
        if not self.model.bands and self.model.preamp == 0.0:
            return
        answer = QMessageBox.question(
            self, "Zero all gains", "Set every band to 0 dB with Q 1.0, and the preamp to 0 dB? "
            "Frequencies and shapes stay. You can undo this.")
        if answer != QMessageBox.StandardButton.Yes:
            return
        self.begin_edit()
        try:
            for i in range(len(self.model.bands)):
                self.model.set_field(i, "gain", 0.0)
                self.model.set_field(i, "q", 1.0)
            self.model.set_preamp(0.0)
        finally:
            self.end_edit()
        self._status("Reset every band to 0 dB, Q 1.0 and the preamp to 0 dB.")

    def clear_all(self) -> None:
        """No bands, preamp 0 dB (one undo step)."""
        n = len(self.model.bands)
        self._do(self.model.reset)
        if n:
            self._status(f"Cleared {n} band{'s' if n != 1 else ''}. Undo brings them back.")

    def reset_band(self, i: int) -> None:
        """One band back to 0 dB and Q 1.0 (frequency, shape and bypass stay): one undo step."""
        if not (0 <= i < len(self.model.bands)):
            return
        self.begin_edit()
        try:
            self.model.set_field(i, "gain", 0.0)
            self.model.set_field(i, "q", 1.0)
        finally:
            self.end_edit()

    def load_fit(self, kind: str) -> None:
        ws = self.workspaces.get(kind)
        filters = ws.active_filters() if ws is not None else []
        name = "IEM" if kind == squig.KIND_IEM else "headphone"
        if not filters:
            self._status(f"No {name} fit yet: fit an EQ on the {name} tab first.")
            return
        kept = strongest_filters(filters)
        self._replace(ManualEq.from_filters(kept, dsp.preamp_for(kept)))
        if len(filters) > len(kept):
            self._status(f"Loaded the {len(kept)} strongest of {len(filters)} filters from the {name} fit; "
                         f"{len(filters) - len(kept)} dropped (a manual EQ holds {MAX_BANDS}).")
        else:
            self._status(f"Loaded {len(kept)} filters from the {name} fit.")

    def load_preset(self, preset) -> None:
        """Make a preset the EQ (one undo step). A preset can have more bands than the editor's 12: the 12 strongest
        are kept and the status line says how many were dropped."""
        eq = preset.manual_eq()
        kept = strongest_filters(eq.bands)
        self._replace(ManualEq(kept, eq.preamp))
        if len(kept) < len(eq.bands):
            self._status(f"Loaded the {len(kept)} strongest of {len(eq.bands)} bands from {preset.name}; "
                         f"{len(eq.bands) - len(kept)} dropped (a manual EQ holds {MAX_BANDS}).")
        else:
            self._status(f"Loaded {len(kept)} bands from {preset.name}.")

    def save_as_preset(self) -> None:
        """Save the current EQ to My Library. The kind (IEM or headphone) is guessed from the last workspace used."""
        if not self.model.bands:
            self._status("Add a band first.")
            return
        name, ok = QInputDialog.getText(self, "Save as preset", "Preset name:", text="My EQ")
        if not ok:
            return
        try:
            saved = self.presets.save(name, self.model, kind=self._pair_source().kind)
        except ValueError as e:
            self._status(str(e))
            return
        except OSError as e:
            QMessageBox.critical(self, "Could not save", str(e))
            return
        self._status(f"Saved “{saved.name}” to My Library.")
        self.presets_changed.emit()

    def _load_text(self, text: str, source: str) -> None:
        new, warnings = ManualEq.from_text(text)
        if not new.bands and not warnings:
            self._status(f"{source} has no EQ text in it.")
            return
        self._replace(new)
        note = f"Loaded {len(new.bands)} bands from {source}."
        if warnings:
            note += f" {len(warnings)} line(s) skipped: {warnings[0]}"
        self._status(note)

    def import_file(self) -> None:
        path, _ = QFileDialog.getOpenFileName(self, "Import an EQ file", "",
                                              "EQ text (*.txt *.csv);;All files (*)")
        if not path:
            return
        try:
            text = Path(path).read_text(encoding="utf-8-sig", errors="replace")
        except OSError as e:
            QMessageBox.critical(self, "Could not read", plain(str(e)))
            return
        self._load_text(text, Path(path).name)

    def paste(self) -> None:
        text = QGuiApplication.clipboard().text()
        if not text.strip():
            self._status("The clipboard has no text to read.")
            return
        self._load_text(text, "the clipboard")

    def _copy(self, text: str, what: str) -> None:
        QGuiApplication.clipboard().setText(text)
        self._status(f"{what} text copied to the clipboard.")

    def _save_text(self, title: str, default_name: str, text: str) -> None:
        path, _ = QFileDialog.getSaveFileName(self, title, default_name, "Text (*.txt)")
        if not path:
            return
        try:
            Path(path).write_text(text, encoding="utf-8")
            self._status(f"Saved {path}")
        except OSError as e:
            QMessageBox.critical(self, "Could not save", str(e))

    def export_wavelet(self) -> None:
        filters = self.model.to_filters()
        if not filters:
            self._status("Add an enabled band first.")
            return
        self._save_text("Export Wavelet GraphicEQ", "Manual EQ (Wavelet).txt", export.wavelet_from_filters(filters))

    def push(self) -> None:
        filters = self.model.to_filters()
        if not filters:
            self._status("Add an enabled band first.")
            return
        n = len(filters)
        push_profile(self, self._status, filters, self.model.preamp,
                     lambda stem: [f"SquigMatch {__version__} — manual EQ, {n} band{'s' if n != 1 else ''}",
                                   f"Profile: {stem}"],
                     "Manual EQ")

    # ------------------------------------------------------------------ listening
    def set_active(self, active: bool) -> None:
        """The tab became visible (True) or hidden: while visible, the audio engine plays this EQ."""
        self._active = active
        if active:
            if self._unread and self.model.to_dict() == self._pristine:
                self._read_again()
            self._publish_audio()
            self._sync_play()

    def toggle_play(self) -> None:
        try:
            if self.audio.is_playing:
                self.audio.stop()
            else:
                self._publish_audio()
                self.audio.start()
        except Exception as e:  # noqa: BLE001 - device errors come in many types
            QMessageBox.critical(self, "Audio error", str(e))
        self._sync_play()

    def _sync_play(self) -> None:
        self.play_btn.setText("■  Stop" if getattr(self.audio, "is_playing", False) else "▶  Play")

    def closeEvent(self, ev):
        self.save_now()
        super().closeEvent(ev)
