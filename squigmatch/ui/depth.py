"""A hint of depth for every panel (Flat and Glass): one soft shadow and one top edge-light.

The shadow is a nine-slice: four corner tiles and four 1-px edge strips, built once per (radius, blur, alpha, offset,
pixel ratio) and flushed when the look changes (style.LOOK_SERIAL). Any panel size is painted by drawing the corners
and stretching the edges, so a resize builds nothing and the cache is a few KiB whatever the sizes. The panel's own
body is cleared in the tiles, so a translucent Glass panel shows no shadow through itself.
"""
from __future__ import annotations

from PyQt6.QtCore import QPointF, QRectF, Qt
from PyQt6.QtGui import QColor, QPainter, QPen, QPixmap

from . import style

STATS = {"builds": 0, "draws": 0, "passes": 0}      # tests read these: builds stay put on a resize, draws stay out of a drag


class Params:
    """The depth values of the current look, worked out once per look."""
    __slots__ = ("alpha", "blur", "offset", "radius_card", "margin", "edge_light")

    def __init__(self):
        d = style.DEPTH
        light = style.THEME == "light"
        self.alpha = d["shadow_alpha"]["light" if light else "dark"]
        self.blur = float(d["shadow_blur"])
        self.offset = float(d["shadow_offset"])
        self.radius_card = float(style.RADIUS["panel"])
        if style.is_glass():
            from . import glass_spec
            v = glass_spec.glass_values()
            if v is not None:                       # Glass keeps styles.json's alpha and blur (and its corner radius)
                self.alpha, self.blur, self.radius_card = float(v["shadow_alpha"]), float(v["shadow_blur_px"]), float(v["radius_px"])
        self.margin = int(self.blur / 2 + self.offset + 1.5)
        self.edge_light = d["edge_light"]["light" if light else "dark"]


_params: tuple | None = None


def params() -> Params:
    """The current look's values, recomputed only when the look changes (not on every paint)."""
    global _params
    key = (style.LOOK_SERIAL, style.STYLE_ID, style.THEME_ID)
    if _params is None or _params[0] != key:
        _params = (key, Params())
    return _params[1]


_tiles: dict[tuple, dict] = {}
_serial = -1


def cache_bytes() -> int:
    return sum(pm.width() * pm.height() * 4 for t in _tiles.values() for pm in t["pix"].values())


def _build(radius: float, p: Params, dpr: float) -> dict:
    """Corner and edge tiles of the shadow of a panel of 2c x 2c, c just past where the corners end."""
    STATS["builds"] += 1
    m = p.margin
    c = int(radius + p.blur / 2) + 2
    size = 2 * c + 2 * m
    ref = QPixmap(max(1, round(size * dpr)), max(1, round(size * dpr)))
    ref.setDevicePixelRatio(dpr)
    ref.fill(Qt.GlobalColor.transparent)
    q = QPainter(ref)
    q.setRenderHint(QPainter.RenderHint.Antialiasing)
    body = QRectF(m, m, 2 * c, 2 * c)
    shadow = body.translated(0, p.offset)
    layers = 14
    total = int(round(255 * p.alpha))
    q.setCompositionMode(QPainter.CompositionMode.CompositionMode_Plus)      # layers add up to a linear ramp
    q.setPen(Qt.PenStyle.NoPen)
    for k in range(layers):                                                  # the 8-bit alphas sum to `total` exactly
        a = round(total * (k + 1) / layers) - round(total * k / layers)
        q.setBrush(QColor(0, 0, 0, a))
        grow = -p.blur / 2 + p.blur * (k + 0.5) / layers
        q.drawRoundedRect(shadow.adjusted(-grow, -grow, grow, grow), max(0.0, radius + grow), max(0.0, radius + grow))
    q.setCompositionMode(QPainter.CompositionMode.CompositionMode_Clear)
    q.setBrush(Qt.GlobalColor.black)
    q.drawRoundedRect(body, radius, radius)
    q.end()
    t = c + m                      # a corner tile is t x t logical px; an edge strip is 1 px across the middle
    def cut(x, y, w, h):
        return ref.copy(round(x * dpr), round(y * dpr), max(1, round(w * dpr)), max(1, round(h * dpr)))
    pix = {"tl": cut(0, 0, t, t), "tr": cut(size - t, 0, t, t), "bl": cut(0, size - t, t, t), "br": cut(size - t, size - t, t, t),
           "top": cut(t, 0, 1, t), "bottom": cut(t, size - t, 1, t), "left": cut(0, t, t, 1), "right": cut(size - t, t, t, 1)}
    for pm in pix.values():
        pm.setDevicePixelRatio(dpr)
    return {"t": t, "pix": pix}


def _tile_set(radius: float, dpr: float) -> dict:
    global _serial
    if _serial != style.LOOK_SERIAL or len(_tiles) > 16:
        _tiles.clear()
        _serial = style.LOOK_SERIAL
    p = params()
    key = (radius, p.blur, p.alpha, p.offset, dpr, style.STYLE_ID, style.THEME_ID)
    ts = _tiles.get(key)
    if ts is None:
        ts = _tiles[key] = _build(radius, p, dpr)
    return ts


def paint_shadow(painter: QPainter, x: int, y: int, w: int, h: int, radius: float, dpr: float) -> None:
    """The shadow of the panel at (x, y, w, h) in the painter's coordinates (it reaches params().margin around it)."""
    STATS["draws"] += 1
    p = params()
    m = p.margin
    ts = _tile_set(radius, dpr)
    t, pix = ts["t"], ts["pix"]
    X, Y, W, H = x - m, y - m, w + 2 * m, h + 2 * m
    if W < 2 * t or H < 2 * t:
        # a panel smaller than two tiles: shrink the tile drawn (rare; the tiles overlap by less than a corner)
        t = min(W // 2, H // 2)
    def put(rect, pm):
        painter.drawPixmap(QRectF(*rect), pm, QRectF(0, 0, pm.width(), pm.height()))
    put((X, Y, t, t), pix["tl"]); put((X + W - t, Y, t, t), pix["tr"])
    put((X, Y + H - t, t, t), pix["bl"]); put((X + W - t, Y + H - t, t, t), pix["br"])
    if W - 2 * t > 0:
        put((X + t, Y, W - 2 * t, t), pix["top"]); put((X + t, Y + H - t, W - 2 * t, t), pix["bottom"])
    if H - 2 * t > 0:
        put((X, Y + t, t, H - 2 * t), pix["left"]); put((X + W - t, Y + t, t, H - 2 * t), pix["right"])


def paint_edge_light(painter: QPainter, width: float, radius: float, left: float = 0.0, top: float = 0.0) -> None:
    """The 1 px top inner line of a panel `width` wide whose top-left is (left, top): row 1 below the panel's border."""
    c = QColor(255, 255, 255, 255)           # white shading (alpha is set on the next line)
    c.setAlphaF(params().edge_light)
    painter.save()
    painter.setPen(QPen(c, 1.0))
    painter.drawLine(QPointF(left + radius * 0.6, top + 1.5), QPointF(left + width - radius * 0.6, top + 1.5))
    painter.restore()
