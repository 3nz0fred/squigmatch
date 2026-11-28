"""The frequency-response graph, drawn on a Toga Canvas in the Material 3 Expressive dark style.

Like the PC app it is two charts stacked on one rounded surface:

* the response chart (about 70 %): the target as a wide translucent band with a thin core, the source,
  and source + EQ on top;
* the "EQ & error" chart (about 30 %): the EQ as a filled area around 0 dB with a dot at each filter's
  centre frequency, and the residual error as a thin line, on its own symmetric +/-N dB scale.

The bottom chart only exists when there are filters or an error curve; otherwise the response chart
takes the whole height. The frequency labels sit under the bottom chart only.

The geometry (scales, ticks, polylines, the two frames) is plain Python so it is tested without any
interface; draw() only turns it into canvas calls. Toga's canvas has no line-join setting, so joins
use the platform default; colours with transparency are written as "#rrggbbaa".
"""
from __future__ import annotations

import math
from dataclasses import dataclass

import numpy as np

from squigmatch.dsp import FREQ_GRID, LOG2_GRID
from squigmatch_mobile import theme

F_LO, F_HI = 20.0, 20000.0
X_TICKS = ((50, "50"), (100, "100"), (200, "200"), (500, "500"), (1000, "1k"), (2000, "2k"),
           (5000, "5k"), (10000, "10k"))
# key -> legend label; the curves the graph knows about
SERIES = (("tgt", "Target"), ("src", "Source"), ("post", "Source + EQ"), ("eq", "EQ"), ("err", "Error"))
RESPONSE_SHARE = 0.7  # of the canvas height, when the EQ & error chart is shown
LABEL_PX = 10
GRID_ALPHA, BAND_ALPHA, AREA_ALPHA = 0.55, 0.25, 0.22
TARGET_BAND_PX, TARGET_CORE_PX, SOURCE_PX, POST_PX, EQ_PX, ERR_PX = 7.0, 1.5, 1.8, 2.4, 1.6, 1.2
NODE_RADIUS = 3.5


@dataclass(frozen=True)
class Frame:
    width: float
    height: float
    db_lo: float
    db_hi: float
    left: float = 30.0
    right: float = 6.0
    top: float = 6.0
    bottom: float = 18.0
    offset: float = 0.0  # where this chart starts on the canvas

    @property
    def plot_w(self):
        return max(self.width - self.left - self.right, 1.0)

    @property
    def plot_h(self):
        return max(self.height - self.top - self.bottom, 1.0)

    def x(self, f):
        return self.left + self.plot_w * (math.log10(f) - math.log10(F_LO)) / (math.log10(F_HI) - math.log10(F_LO))

    def y(self, db):
        return self.offset + self.top + self.plot_h * (self.db_hi - db) / (self.db_hi - self.db_lo)


def db_range(curves, min_span=20.0, step=5.0):
    """A y-range on 5 dB steps that holds every curve shown (at least `min_span` dB)."""
    vals = [np.asarray(c, float) for c in curves if c is not None]
    if not vals:
        return -10.0, 10.0
    lo = min(float(np.nanmin(v)) for v in vals)
    hi = max(float(np.nanmax(v)) for v in vals)
    lo, hi = math.floor(lo / step) * step, math.ceil(hi / step) * step
    if hi - lo < min_span:
        mid = (hi + lo) / 2
        lo, hi = math.floor((mid - min_span / 2) / step) * step, math.ceil((mid + min_span / 2) / step) * step
    return lo, hi


def symmetric_range(curves, step=3.0, min_lim=6.0):
    """+/-limit around 0 dB that holds every curve, on a multiple of `step`."""
    peaks = [float(np.nanmax(np.abs(c))) for c in curves if c is not None and np.size(c)]
    lim = max(min_lim, math.ceil((max(peaks, default=0.0) + 1.0) / step) * step)
    return -lim, lim


def polyline(frame: Frame, curve, max_points=None):
    """Pixel points of a curve on FREQ_GRID, thinned to about one point per 2 px."""
    curve = np.asarray(curve, float)
    n = max_points or max(int(frame.plot_w / 2), 16)
    idx = np.unique(np.linspace(0, curve.size - 1, min(n, curve.size)).round().astype(int))
    return [(frame.x(FREQ_GRID[i]), frame.y(curve[i])) for i in idx if math.isfinite(curve[i])]


def y_ticks(frame: Frame, step=None):
    span = frame.db_hi - frame.db_lo
    step = step or (5.0 if span <= 30 else 10.0)
    first = math.ceil(frame.db_lo / step) * step
    return [first + k * step for k in range(int((frame.db_hi - first) / step) + 1)]


def shown_curves(c: dict) -> dict:
    """The curves to draw from Session.curves(); EQ is dropped when there are no filters."""
    return {key: c[key] for key, _label in SERIES
            if c.get(key) is not None and (key != "eq" or c.get("filters"))}


def layout(c: dict, width: float, height: float):
    """The (response frame, EQ & error frame or None) for a canvas of this size."""
    curves = shown_curves(c)
    response = db_range([curves[k] for k in ("tgt", "src", "post") if k in curves])
    below = [curves[k] for k in ("eq", "err") if k in curves]
    if not below:
        return Frame(width, height, *response), None
    split = round(height * RESPONSE_SHARE)
    top = Frame(width, split, *response, bottom=6.0)
    bottom = Frame(width, height - split, *symmetric_range(below), top=6.0, offset=split)
    return top, bottom


def eq_nodes(frame: Frame, eq, filters):
    """Pixel points on the EQ curve at each filter's centre frequency."""
    eq = np.asarray(eq, float)
    nodes = []
    for flt in filters:
        fc = min(max(float(flt.fc), F_LO), F_HI)
        nodes.append((frame.x(fc), frame.y(float(np.interp(math.log2(fc), LOG2_GRID, eq)))))
    return nodes


def with_alpha(colour: str, alpha: float) -> str:
    """'#rrggbb' as '#rrggbbaa', the form Toga's colour parser reads."""
    return f"{colour}{round(alpha * 255):02x}"


# ---- canvas drawing

def _trace(canvas, pts):
    canvas.move_to(*pts[0])
    for p in pts[1:]:
        canvas.line_to(*p)


def _line(canvas, frame, curve, colour, width_px):
    pts = polyline(frame, curve)
    if len(pts) >= 2:
        with canvas.stroke(color=colour, line_width=width_px):
            _trace(canvas, pts)
    return pts


def _area(canvas, frame, curve, colour):
    """The curve filled down (or up) to the 0 dB line."""
    pts = polyline(frame, curve)
    if len(pts) < 2:
        return
    zero = frame.y(0)
    with canvas.fill(color=colour):
        canvas.move_to(pts[0][0], zero)
        for p in pts:
            canvas.line_to(*p)
        canvas.line_to(pts[-1][0], zero)


def _ticks(frame):
    """Response chart: every 5 or 10 dB. The short EQ chart: just -N, 0 and +N, so the labels never crowd."""
    if frame.offset > 0:
        return [frame.db_lo, 0.0, frame.db_hi]
    return y_ticks(frame)


def _grid(canvas, frame):
    with canvas.stroke(color=with_alpha(theme.OUTLINE_VARIANT, GRID_ALPHA), line_width=1):
        for f, _label in X_TICKS:
            canvas.move_to(frame.x(f), frame.y(frame.db_hi))
            canvas.line_to(frame.x(f), frame.y(frame.db_lo))
        for db in _ticks(frame):
            canvas.move_to(frame.left, frame.y(db))
            canvas.line_to(frame.left + frame.plot_w, frame.y(db))


def _y_labels(canvas, frame, font):
    with canvas.state(fill_style=theme.ON_SURFACE_VARIANT):
        for db in _ticks(frame):
            canvas.fill_text(f"{db:+.0f}" if db else "0", 2, frame.y(db) + 3, font=font)


def _x_labels(canvas, frame, font):
    with canvas.state(fill_style=theme.ON_SURFACE_VARIANT):
        for f, label in X_TICKS:
            canvas.fill_text(label, frame.x(f) - 3 * len(label), frame.offset + frame.height - 4, font=font)


def _draw_response(canvas, frame, curves):
    if "tgt" in curves:
        _line(canvas, frame, curves["tgt"], with_alpha(theme.TARGET, BAND_ALPHA), TARGET_BAND_PX)
        _line(canvas, frame, curves["tgt"], theme.TARGET, TARGET_CORE_PX)
    if "src" in curves:
        _line(canvas, frame, curves["src"], theme.SOURCE, SOURCE_PX)
    if "post" in curves:
        _line(canvas, frame, curves["post"], theme.POST, POST_PX)


def _draw_eq_error(canvas, frame, curves, filters):
    if "eq" in curves:
        _area(canvas, frame, curves["eq"], with_alpha(theme.EQ, AREA_ALPHA))
        _line(canvas, frame, curves["eq"], theme.EQ, EQ_PX)
    if "err" in curves:
        _line(canvas, frame, curves["err"], theme.ERR, ERR_PX)
    if "eq" in curves:
        with canvas.fill(color=theme.EQ):
            for x, y in eq_nodes(frame, curves["eq"], filters):
                canvas.move_to(x + NODE_RADIUS, y)
                canvas.arc(x, y, NODE_RADIUS)


def draw(canvas, c: dict, width: float, height: float):
    """Redraw the canvas for the curves `c`; returns the response chart's Frame."""
    import toga
    from toga.fonts import SANS_SERIF

    curves = shown_curves(c)
    top, bottom = layout(c, width, height)
    font = toga.Font(SANS_SERIF, LABEL_PX)
    canvas.root_state.drawing_actions.clear()
    with canvas.fill(color=theme.SURFACE_CONTAINER):
        canvas.rect(0, 0, width, height)
    for frame in (top, bottom):
        if frame is not None:
            _grid(canvas, frame)
            _y_labels(canvas, frame, font)
    _x_labels(canvas, bottom or top, font)
    if bottom is not None:
        _draw_eq_error(canvas, bottom, curves, c.get("filters") or [])
    _draw_response(canvas, top, curves)
    canvas.redraw()
    return top
