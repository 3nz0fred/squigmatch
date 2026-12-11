"""The Glass style on Windows: a painted, cached backdrop behind every top-level window.

The Glass style sheet makes windows and dialogs transparent, so this paints what shows through: the window colour
with soft colour blobs (values in squigmatch/data/styles.json). The pixmap is drawn from an event filter on the
window's own Paint event, so the native window is never made translucent (WA_TranslucentBackground can make a
Windows window click-through or frameless). Child widgets paint over it as usual.
"""
from __future__ import annotations

from PyQt6.QtCore import QEvent, QObject, QPointF, QRectF, QSize, Qt, QTimer
from PyQt6.QtGui import QBrush, QColor, QImage, QLinearGradient, QPainter, QPen, QPixmap, QRadialGradient
from PyQt6.QtWidgets import QDialog, QMainWindow, QWidget

from . import style

_CACHE_MAX = 4
_cache: dict[tuple, QPixmap] = {}
_SETTLE_MS = 150      # a resize drag re-renders at most once per this long
# Blob roles map to the Windows palette: primary = ACCENT, secondary = TEAL, tertiary = PINK.
_ROLE_COLOUR = {"primary": "ACCENT", "secondary": "TEAL", "tertiary": "PINK"}
_KEYS = ("ACCENT", "TEAL", "PINK", "BG")


def blob_colour_key(role: str) -> str:
    """The palette key a backdrop blob role maps to (unknown roles use ACCENT)."""
    return _ROLE_COLOUR.get(role, "ACCENT")


def _key(w: int, h: int, colours: dict, values: dict) -> tuple:
    return (w, h, tuple(colours[k] for k in _KEYS), values["blur_px"])
_MARK = "_glass_backdrop"


def _window_colours() -> dict[str, str]:
    p = style.palette(style.THEME_ID)
    return {k: p[k] for k in (*_KEYS, "CARD", "INK")}


def _blur(img: QImage, radius: float) -> QImage:
    """A Gaussian blur of `img` (with transparency) by `radius` pixels, through a graphics effect."""
    from PyQt6.QtWidgets import QGraphicsBlurEffect, QGraphicsPixmapItem, QGraphicsScene
    scene = QGraphicsScene()
    item = QGraphicsPixmapItem(QPixmap.fromImage(img))
    effect = QGraphicsBlurEffect()
    effect.setBlurRadius(radius)
    effect.setBlurHints(QGraphicsBlurEffect.BlurHint.QualityHint)
    item.setGraphicsEffect(effect)
    scene.addItem(item)
    out = QImage(img.size(), QImage.Format.Format_ARGB32_Premultiplied)
    out.fill(0)
    p = QPainter(out)
    scene.render(p, QRectF(out.rect()), QRectF(img.rect()))
    p.end()
    return out


def _render(size: QSize, colours: dict, values: dict) -> QPixmap:
    """The window colour with the blob field, blurred once at blur_px * 4 (logical pixels). The blobs (radial gradients,
    strongest at the centre, clear at their radius) are drawn at 1/scale size, scale = clamp(radius / 9, 2, 16), blurred there by radius / scale, then smoothly scaled up."""
    w, h = max(1, size.width()), max(1, size.height())
    radius = float(values["blur_px"]) * 4
    scale = min(16.0, max(2.0, radius / 9))
    sw, sh = max(1, round(w / scale)), max(1, round(h / scale))
    blobs = QImage(sw, sh, QImage.Format.Format_ARGB32_Premultiplied)
    blobs.fill(0)
    p = QPainter(blobs)
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    p.setPen(Qt.PenStyle.NoPen)
    reach = max(sw, sh)
    for role, fx, fy, fr in values["backdrop_blobs"]:
        c = QColor(colours[_ROLE_COLOUR.get(role, "ACCENT")])
        centre, rad = QPointF(fx * sw, fy * sh), fr * reach
        g = QRadialGradient(centre, rad)
        for stop, a in ((0.0, 0.55), (0.5, 0.30), (1.0, 0.0)):
            c.setAlphaF(a)
            g.setColorAt(stop, QColor(c))
        p.setBrush(QBrush(g))
        p.drawEllipse(centre, rad, rad)
    p.end()
    blobs = _blur(blobs, radius / scale)
    small = QImage(sw, sh, QImage.Format.Format_ARGB32_Premultiplied)
    small.fill(QColor(colours["BG"]))
    p = QPainter(small)
    p.drawImage(0, 0, blobs)
    p.end()
    big = small.scaled(w, h, Qt.AspectRatioMode.IgnoreAspectRatio, Qt.TransformationMode.SmoothTransformation)
    return QPixmap.fromImage(big)


def backdrop_pixmap(size: QSize, colours: dict, values: dict) -> QPixmap:
    """The backdrop for a window of `size`, cached by (width, height, colours); the cache holds at most 4 sizes."""
    key = _key(size.width(), size.height(), colours, values)
    pm = _cache.get(key)
    if pm is None:
        pm = _render(size, colours, values)
        _cache[key] = pm
        while len(_cache) > _CACHE_MAX:
            _cache.pop(next(iter(_cache)))
    return pm


class _BackdropFilter(QObject):
    """Paints the backdrop under a window's content. After a resize it scales the last pixmap until the size has
    been still for 150 ms, then renders the exact size once (so a resize drag does not re-blur on every event)."""

    def __init__(self, window: QWidget):
        super().__init__(window)
        self._window = window
        self._last: QPixmap | None = None
        self._ready = False
        self._timer = QTimer(self)
        self._timer.setSingleShot(True)
        self._timer.setInterval(_SETTLE_MS)
        self._timer.timeout.connect(self._settle)

    def _settle(self) -> None:
        self._ready = True
        self._window.update()

    def eventFilter(self, obj, event):
        if obj is getattr(self, "_window", None) and event.type() == QEvent.Type.Paint and style.is_glass():
            from . import glass_spec
            values = glass_spec.glass_values()
            if values is not None:
                self._paint(values)
        return False

    def _paint(self, values: dict) -> None:
        w = self._window
        colours = _window_colours()
        key = _key(w.width(), w.height(), colours, values)
        pm = _cache.get(key)
        if pm is None and (self._last is None or self._ready):
            pm = backdrop_pixmap(w.size(), colours, values)
        p = QPainter(w)
        try:
            if pm is not None:
                self._last = pm
                self._ready = False
                p.drawPixmap(0, 0, pm)
            else:
                p.drawPixmap(w.rect(), self._last)
                self._timer.start()          # restarts while the window is still being resized
        finally:
            p.end()


def has_backdrop(window: QWidget) -> bool:
    return bool(window.property(_MARK))


def install_backdrop(window: QWidget) -> None:
    """Paint the Glass backdrop under `window`'s content. Does nothing unless the Glass style is active, and only once."""
    if not style.is_glass() or has_backdrop(window):
        return
    window.setProperty(_MARK, True)
    window.installEventFilter(_BackdropFilter(window))
    window.update()


class _AppFilter(QObject):
    """Gives every top-level QMainWindow / QDialog (QMessageBox, non-native file dialogs, ad-hoc dialogs) the backdrop
    the first time it is shown."""

    def eventFilter(self, obj, event):
        if event.type() == QEvent.Type.Show and isinstance(obj, (QMainWindow, QDialog)) and obj.isWindow()                 and style.is_glass():
            install_backdrop(obj)
        return False


def install_app_backdrops(app) -> None:
    """Install the application-level filter (once), only in Glass (a style change restarts the app)."""
    if style.is_glass() and getattr(app, "_squigmatch_backdrops", None) is None:
        app._squigmatch_backdrops = _AppFilter(app)
        app.installEventFilter(app._squigmatch_backdrops)


def paint_frosted(p: QPainter, rect: QRectF, colours: dict, values: dict, radius: float | None = None) -> None:
    """A frosted panel for custom painters: translucent fill, glass edge and a brighter top highlight.
    `colours` needs CARD and INK (as in the palette)."""
    r = float(values["radius_px"] if radius is None else radius)
    a = style.glass_panel_alpha()
    light = style.THEME == "light"
    fill = QColor(colours["CARD"])
    fill.setAlphaF(a)
    edge = QColor(colours["INK"] if light else "#FFFFFF")
    edge.setAlphaF(values["edge_alpha"])
    top = QColor("#FFFFFF")
    top.setAlphaF(values["top_highlight_alpha"])
    p.save()
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    body = rect.adjusted(0.5, 0.5, -0.5, -0.5)
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(fill)
    p.drawRoundedRect(body, r, r)
    p.setBrush(Qt.BrushStyle.NoBrush)
    p.setPen(QPen(edge, 1.0))
    p.drawRoundedRect(body, r, r)
    # the highlight: the same outline, fading out down the sides, so only the top edge is bright
    g = QLinearGradient(body.topLeft(), QPointF(body.left(), body.top() + min(body.height(), 2 * r)))
    g.setColorAt(0.0, top)
    clear = QColor(top)
    clear.setAlpha(0)
    g.setColorAt(1.0, clear)
    p.setPen(QPen(QBrush(g), 1.0))
    p.drawRoundedRect(body, r, r)
    p.restore()


def plot_background():
    """The fill behind a graph's grid and curves: exactly style.CARD in Current; in Glass the CARD colour at the
    panel alpha, raised to at least 0.80 so curves and grid stay legible (the backdrop is only faintly visible)."""
    if not style.is_glass():
        return style.CARD
    c = QColor(style.CARD)
    c.setAlphaF(max(0.80, style.glass_panel_alpha()))
    return c


def set_plot_background(view) -> None:
    """Give a pyqtgraph GraphicsView / PlotWidget its background. In Glass the translucent colour must tint the
    backdrop, so the view must not paint an opaque base: pyqtgraph's GraphicsView caches its background in an
    opaque pixmap (CacheBackground), which hid whatever is behind it, so Glass turns that cache off (a solid
    fill is cheap to repaint) and keeps the viewport from auto-filling."""
    view.setBackground(plot_background())
    if style.is_glass():
        from PyQt6.QtWidgets import QGraphicsView
        view.setCacheMode(QGraphicsView.CacheModeFlag.CacheNone)
        view.viewport().setAutoFillBackground(False)
