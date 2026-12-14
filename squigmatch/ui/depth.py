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
    t = c + m                      # logical corner extent; physical tiles snap to exact integer pixels
    tp = max(1, round(t * dpr))
    sp = max(1, round(dpr))
    t_draw = tp / dpr
    s_draw = sp / dpr
    phys = 2 * tp + sp
    ref = QPixmap(phys, phys)
    ref.setDevicePixelRatio(dpr)
    ref.fill(Qt.GlobalColor.transparent)
    q = QPainter(ref)
    q.setRenderHint(QPainter.RenderHint.Antialiasing)
    body = QRectF(m, m, 2 * t_draw + s_draw - 2 * m, 2 * t_draw + s_draw - 2 * m)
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
    pix = {
        "tl": ref.copy(0, 0, tp, tp),
        "tr": ref.copy(tp + sp, 0, tp, tp),
        "bl": ref.copy(0, tp + sp, tp, tp),
        "br": ref.copy(tp + sp, tp + sp, tp, tp),
        "top": ref.copy(tp, 0, sp, tp),
        "bottom": ref.copy(tp, tp + sp, sp, tp),
        "left": ref.copy(0, tp, tp, sp),
        "right": ref.copy(tp + sp, tp, tp, sp),
    }
    for pm in pix.values():
        pm.setDevicePixelRatio(dpr)
    return {"t": t_draw, "tp": tp, "sp": sp, "dpr": dpr, "pix": pix}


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
    t_draw, tp, pix = ts["t"], ts["tp"], ts["pix"]
    X, Y, W, H = x - m, y - m, w + 2 * m, h + 2 * m
    if W <= 0 or H <= 0:
        return
    # Draw corners using exact logical extent t_draw = tp / dpr so tiles align to integer device pixels.
    # When W < 2 * t_draw or H < 2 * t_draw, crop the inner edge of the source tile instead of squashing it.
    tx = min(t_draw, W / 2)
    ty = min(t_draw, H / 2)
    sx = tp if tx >= t_draw else tx * dpr
    sy = tp if ty >= t_draw else ty * dpr

    def put(rect, pm, src):
        painter.drawPixmap(QRectF(*rect), pm, QRectF(*src))

    put((X, Y, tx, ty), pix["tl"], (0, 0, sx, sy))
    put((X + W - tx, Y, tx, ty), pix["tr"], (tp - sx, 0, sx, sy))
    put((X, Y + H - ty, tx, ty), pix["bl"], (0, tp - sy, sx, sy))
    put((X + W - tx, Y + H - ty, tx, ty), pix["br"], (tp - sx, tp - sy, sx, sy))
    if W - 2 * tx > 0:
        put((X + tx, Y, W - 2 * tx, ty), pix["top"], (0, 0, pix["top"].width(), sy))
        put((X + tx, Y + H - ty, W - 2 * tx, ty), pix["bottom"], (0, tp - sy, pix["bottom"].width(), sy))
    if H - 2 * ty > 0:
        put((X, Y + ty, tx, H - 2 * ty), pix["left"], (0, 0, sx, pix["left"].height()))
        put((X + W - tx, Y + ty, tx, H - 2 * ty), pix["right"], (tp - sx, 0, sx, pix["right"].height()))


def paint_edge_light(painter: QPainter, width: float, radius: float, left: float = 0.0, top: float = 0.0) -> None:
    """The 1 px top inner line of a panel `width` wide whose top-left is (left, top): row 1 below the panel's border."""
    c = QColor(255, 255, 255, 255)           # white shading (alpha is set on the next line)
    c.setAlphaF(params().edge_light)
    painter.save()
    painter.setPen(QPen(c, 1.0))
    painter.drawLine(QPointF(left + radius * 0.6, top + 1.5), QPointF(left + width - radius * 0.6, top + 1.5))
    painter.restore()
