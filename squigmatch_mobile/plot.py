"""The frequency-response graph, drawn on a Toga Canvas.

The geometry (scales, ticks, polylines) is plain Python so it is tested without any interface; draw() only
turns it into canvas calls.
"""
from __future__ import annotations

import math
from dataclasses import dataclass

import numpy as np

from squigmatch.dsp import FREQ_GRID

F_LO, F_HI = 20.0, 20000.0
X_TICKS = ((20, "20"), (50, "50"), (100, "100"), (200, "200"), (500, "500"), (1000, "1k"), (2000, "2k"),
           (5000, "5k"), (10000, "10k"), (20000, "20k"))
BG, GRID, TEXT = "#0f172a", "#334155", "#94a3b8"
# key -> (colour, line width, legend label); drawn in this order
SERIES = (
    ("tgt", "#fbbf24", 2.0, "Target"),
    ("src", "#38bdf8", 1.5, "Source"),
    ("post", "#10b981", 2.0, "Source + EQ"),
    ("eq", "#e879f9", 1.5, "EQ"),
)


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

    @property
    def plot_w(self):
        return max(self.width - self.left - self.right, 1.0)

    @property
    def plot_h(self):
        return max(self.height - self.top - self.bottom, 1.0)

    def x(self, f):
        return self.left + self.plot_w * (math.log10(f) - math.log10(F_LO)) / (math.log10(F_HI) - math.log10(F_LO))

    def y(self, db):
        return self.top + self.plot_h * (self.db_hi - db) / (self.db_hi - self.db_lo)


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
    """The curves to draw from Session.curves(): EQ is drawn around 0 dB, the others as measured."""
    return {key: c[key] for key, *_ in SERIES if key in c and (key != "eq" or c.get("filters"))}


def draw(canvas, c: dict, width: float, height: float):
    import toga
    from toga.fonts import SANS_SERIF

    curves = shown_curves(c)
    lo, hi = db_range(curves.values())
    fr = Frame(width, height, lo, hi)
    font = toga.Font(SANS_SERIF, 9)
    canvas.root_state.drawing_actions.clear()
    with canvas.fill(color=BG):
        canvas.rect(0, 0, width, height)
    with canvas.stroke(color=GRID, line_width=1):
        for f, _label in X_TICKS:
            canvas.move_to(fr.x(f), fr.top)
            canvas.line_to(fr.x(f), fr.top + fr.plot_h)
        for db in y_ticks(fr):
            canvas.move_to(fr.left, fr.y(db))
            canvas.line_to(fr.left + fr.plot_w, fr.y(db))
    with canvas.state(fill_style=TEXT):
        for f, label in X_TICKS[:-1]:
            canvas.fill_text(label, fr.x(f) + 2, height - 4, font=font)
        for db in y_ticks(fr):
            canvas.fill_text(f"{db:+.0f}" if db else "0", 2, fr.y(db) + 3, font=font)
    for key, colour, width_px, _label in SERIES:
        if key not in curves:
            continue
        pts = polyline(fr, curves[key])
        if len(pts) < 2:
            continue
        with canvas.stroke(color=colour, line_width=width_px):
            canvas.move_to(*pts[0])
            for p in pts[1:]:
                canvas.line_to(*p)
    canvas.redraw()
    return fr
