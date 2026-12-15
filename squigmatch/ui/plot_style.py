"""The colours every pyqtgraph chart takes from the theme, in one place so a live look switch can re-apply them."""
from __future__ import annotations

import pyqtgraph as pg

from . import style


def style_axes(plot, names=("left", "bottom")) -> None:
    """The faint axis line and the axis text colour of `plot`'s axes."""
    for name in names:
        ax = plot.getAxis(name)
        ax.setPen(pg.mkPen(style.hexa(style.INK, 0.07)))
        ax.setTextPen(pg.mkPen(style.TEXT_3))


def zero_pen(alpha: float = 0.25):
    return pg.mkPen(style.hexa(style.INK, alpha), width=1)


def divider_pen():
    """The dotted line between two frequency ranges."""
    from PyQt6.QtCore import Qt
    return pg.mkPen(style.hexa(style.INK, 0.08), width=1, style=Qt.PenStyle.DotLine)
