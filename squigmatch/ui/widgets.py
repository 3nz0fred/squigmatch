"""Small building blocks for the macOS / iOS look: cards, switches, segmented controls and stat tiles."""
from __future__ import annotations

from PyQt6.QtCore import QCoreApplication, QEasingCurve, QEvent, QObject, QPointF, QPropertyAnimation, QRectF, QSize, Qt, pyqtProperty, pyqtSignal
from PyQt6.QtGui import QColor, QLinearGradient, QPainter, QPen, QPixmap
from PyQt6.QtWidgets import (
    QButtonGroup, QCheckBox, QFrame, QHBoxLayout, QLabel, QPushButton, QSizePolicy, QSlider, QStyle,
    QStyleOptionButton, QStylePainter, QVBoxLayout, QWidget,
)

from . import style


# ---- a hint of depth: soft card shadows -------------------------------------------------------------------------------
# A card's shadow is painted by its parent (ShadowHost, an event filter on the parent's Paint event, so it lands behind
# every child), never by a graphics effect and never by the card itself: no card geometry changes, and a plot inside a
# card repainting under a dragged ball does not touch it (a repaint wholly inside a card draws no shadow at all). The
# shadow is one pixmap per (size, look), built once; a repaint is a blit.

_shadow_cache: dict[tuple, QPixmap] = {}
_SHADOW_CACHE_MAX = 48
_shadow_serial = -1
SHADOW_STATS = {"builds": 0, "draws": 0}      # tests read these: builds should stay put, draws stay out of a drag


def shadow_params() -> tuple[float, float, float]:
    """(alpha, blur px, offset px) of the card shadow in the current look. Glass keeps styles.json's alpha and blur."""
    d = style.DEPTH
    if style.is_glass():
        from . import glass_spec
        v = glass_spec.glass_values()
        if v is not None:
            return float(v["shadow_alpha"]), float(v["shadow_blur_px"]), float(d["shadow_offset"])
    return d["shadow_alpha"]["light" if is_light() else "dark"], float(d["shadow_blur"]), float(d["shadow_offset"])


def card_radius() -> float:
    if style.is_glass():
        from . import glass_spec
        v = glass_spec.glass_values()
        if v is not None:
            return float(v["radius_px"])
    return float(style.RADIUS["panel"])


def shadow_margin() -> int:
    """How far the shadow reaches beyond the card on the left and right (blur / 2); below it adds the offset."""
    _, blur, off = shadow_params()
    return int(blur / 2 + off + 1.5)


def shadow_pixmap(w: int, h: int, dpr: float) -> QPixmap:
    """The shadow of a w x h card (padded by shadow_margin() on every side), with the card's own body cleared so a
    translucent Glass card shows no shadow through itself. Cached per size, look and pixel ratio."""
    global _shadow_serial
    if _shadow_serial != style.LOOK_SERIAL:
        _shadow_cache.clear()
        _shadow_serial = style.LOOK_SERIAL
    a, blur, off = shadow_params()
    r = card_radius()
    key = (w, h, dpr, a, blur, off, r)
    pm = _shadow_cache.get(key)
    if pm is not None:
        return pm
    SHADOW_STATS["builds"] += 1
    m = shadow_margin()
    pm = QPixmap(max(1, int((w + 2 * m) * dpr)), max(1, int((h + 2 * m) * dpr)))
    pm.setDevicePixelRatio(dpr)
    pm.fill(Qt.GlobalColor.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    body = QRectF(m, m, w, h)
    shadow_body = body.translated(0, off)
    layers = 14
    p.setCompositionMode(QPainter.CompositionMode.CompositionMode_Plus)      # layers add up to a linear ramp
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QColor(0, 0, 0, int(round(255 * a / layers))))
    for k in range(layers):
        grow = -blur / 2 + blur * (k + 0.5) / layers
        p.drawRoundedRect(shadow_body.adjusted(-grow, -grow, grow, grow), max(0.0, r + grow), max(0.0, r + grow))
    p.setCompositionMode(QPainter.CompositionMode.CompositionMode_Clear)
    p.setBrush(Qt.GlobalColor.black)
    p.drawRoundedRect(body, r, r)
    p.end()
    if len(_shadow_cache) >= _SHADOW_CACHE_MAX:
        _shadow_cache.pop(next(iter(_shadow_cache)))
    _shadow_cache[key] = pm
    return pm


class ShadowHost(QObject):
    """Paints the shadows of the Cards that are direct children of the widget it watches, behind them."""

    def eventFilter(self, obj, event):
        if event.type() == QEvent.Type.Paint and obj.isVisible():
            dirty = event.rect()
            m = shadow_margin()
            todo = []
            for child in obj.children():
                if isinstance(child, Card) and child.isVisible():
                    g = child.geometry()
                    if g.contains(dirty) or not g.adjusted(-m, -m, m, m).intersects(dirty):
                        continue          # wholly inside the card (a plot repainting), or nowhere near it
                    todo.append(child)
            if todo:
                p = QPainter(obj)
                p.setClipRegion(event.region())
                dpr = obj.devicePixelRatioF()
                for card in todo:
                    SHADOW_STATS["draws"] += 1
                    g = card.geometry()
                    p.drawPixmap(g.x() - m, g.y() - m, shadow_pixmap(g.width(), g.height(), dpr))
                p.end()
        return False


_shadow_host: ShadowHost | None = None


def _attach_shadow_host(parent: QWidget | None) -> None:
    global _shadow_host
    if parent is None or parent.property("_shadow_host"):
        return
    if _shadow_host is None:
        _shadow_host = ShadowHost(QCoreApplication.instance())
    parent.setProperty("_shadow_host", True)
    parent.installEventFilter(_shadow_host)
    parent.update()


class Card(QFrame):
    """A rounded panel with a title (and optional caption and header widgets on the right)."""

    def __init__(self, title: str = "", caption: str = "", parent=None):
        super().__init__(parent)
        self.setObjectName("card")
        self.body = QVBoxLayout(self)
        self.body.setContentsMargins(16, 14, 16, 16)
        self.body.setSpacing(10)
        self.header = QHBoxLayout()
        self.header.setSpacing(8)
        # parented to the card from the start: a parentless label that is made visible opens as its own little
        # window for a moment (the flicker during start-up), before the layout adopts it
        self.title_lbl = QLabel(title, self)
        self.title_lbl.setObjectName("cardTitle")
        self.header.addWidget(self.title_lbl)
        self.caption_lbl = QLabel(caption, self)
        self.caption_lbl.setObjectName("caption")
        self.caption_lbl.setVisible(bool(caption))
        self.header.addWidget(self.caption_lbl)
        self.header.addStretch(1)
        if title:
            self.body.addLayout(self.header)

    def showEvent(self, event):
        super().showEvent(event)
        _attach_shadow_host(self.parentWidget())

    def paintEvent(self, event):
        super().paintEvent(event)
        if event.rect().top() > 2:
            return                      # the edge-light is the top row: a repaint below it (a plot inside) skips it
        p = QPainter(self)
        r = card_radius()
        p.setPen(QPen(alpha("#FFFFFF", style.DEPTH["edge_light"]["light" if is_light() else "dark"]), 1.0))
        p.drawLine(QPointF(r * 0.6, 1.5), QPointF(self.width() - r * 0.6, 1.5))
        p.end()

    def setTitle(self, text: str):  # QGroupBox-compatible
        self.title_lbl.setText(text)

    def add(self, item, stretch=0):
        if isinstance(item, QWidget):
            self.body.addWidget(item, stretch)
        else:
            self.body.addLayout(item, stretch)
        return item


def glass_edge(a: float) -> QColor:
    """The Glass rim / track colour: white on the dark family, INK (black) on the light one, at alpha `a`."""
    c = QColor(style.INK if style.THEME == "light" else "#FFFFFF")
    c.setAlphaF(max(0.0, min(1.0, a)))
    return c


def _glass_thumb(p: QPainter, centre: QPointF, r: float, enabled: bool = True) -> None:
    """A round glass bead: soft shadow, white gradient (bright on top), a rim."""
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QColor(0, 0, 0, 55))
    p.drawEllipse(QPointF(centre.x(), centre.y() + max(1.5, r * 0.3)), r, r)
    g = QLinearGradient(0, centre.y() - r, 0, centre.y() + r)
    g.setColorAt(0.0, QColor(255, 255, 255, 217 if enabled else 120))
    g.setColorAt(1.0, QColor(255, 255, 255, 89 if enabled else 50))
    p.setBrush(g)
    p.setPen(QPen(glass_edge(0.9 if style.THEME != "light" else 0.45), 1.0))
    p.drawEllipse(centre, r, r)


class Switch(QCheckBox):
    """An iOS-style toggle. Same API as QCheckBox (isChecked, setChecked, toggled)."""

    TRACK_W, TRACK_H = 38, 22

    def __init__(self, text: str = "", parent=None):
        super().__init__(text, parent)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self._pos = 0.0
        self._anim = QPropertyAnimation(self, b"knob", self)
        self._anim.setDuration(160)
        self._anim.setEasingCurve(QEasingCurve.Type.OutCubic)
        self.toggled.connect(self._animate)

    def _get_knob(self):
        return self._pos

    def _set_knob(self, v):
        self._pos = v
        self.update()

    knob = pyqtProperty(float, _get_knob, _set_knob)

    def _animate(self, on):
        self._anim.stop()
        self._anim.setStartValue(self._pos)
        self._anim.setEndValue(1.0 if on else 0.0)
        self._anim.start()

    def setChecked(self, on):
        super().setChecked(on)
        if not self.signalsBlocked():
            return
        self._pos = 1.0 if on else 0.0  # blocked signals skip the animation: jump straight there
        self.update()

    def sizeHint(self):
        fm = self.fontMetrics()
        w = self.TRACK_W + (10 + fm.horizontalAdvance(self.text()) if self.text() else 0)
        return QSize(w + 2, max(self.TRACK_H + 4, fm.height() + 6))

    def minimumSizeHint(self):
        return self.sizeHint()

    def hitButton(self, pos):
        return self.rect().contains(pos)

    def paintEvent(self, _event):
        if self.isChecked() != (self._pos > 0.5) and self._anim.state() != QPropertyAnimation.State.Running:
            self._pos = 1.0 if self.isChecked() else 0.0
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        if style.is_glass():
            self._paint_glass(p)
        else:
            self._paint_current(p)
        p.end()

    def _paint_glass(self, p):
        y = (self.height() - self.TRACK_H) / 2
        track = QRectF(1, y, self.TRACK_W, self.TRACK_H)
        t = self._pos
        on = QColor(style.ACCENT)
        on.setAlphaF((0.9 if self.isEnabled() else 0.4) * t)
        p.setPen(QPen(glass_edge(0.35 if self.isEnabled() else 0.18), 1.0))
        p.setBrush(glass_edge((0.22 if self.isEnabled() else 0.1) * (1 - t * 0.5)))
        p.drawRoundedRect(track.adjusted(0.5, 0.5, -0.5, -0.5), self.TRACK_H / 2, self.TRACK_H / 2)
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(on)
        p.drawRoundedRect(track, self.TRACK_H / 2, self.TRACK_H / 2)
        d = self.TRACK_H - 4
        x = track.left() + 2 + t * (self.TRACK_W - d - 4)
        _glass_thumb(p, QPointF(x + d / 2, y + 2 + d / 2), d / 2, self.isEnabled())
        self._paint_text(p)

    def _paint_text(self, p):
        if self.text():
            p.setPen(QColor(style.TEXT if self.isEnabled() else style.TEXT_3))
            p.setFont(self.font())
            p.drawText(QRectF(self.TRACK_W + 11, 0, self.width() - self.TRACK_W - 11, self.height()),
                       Qt.AlignmentFlag.AlignVCenter | Qt.AlignmentFlag.AlignLeft, self.text())

    def _paint_current(self, p):
        """Android's Material switch: on = ACCENT track and ON_ACCENT thumb; off = FILL_HOVER track, an OUTLINE border
        and an OUTLINE thumb. Disabled is Material's 0.38 / 0.12 of the text colour; the on thumb takes the surface."""
        y = (self.height() - self.TRACK_H) / 2
        track = QRectF(1, y, self.TRACK_W, self.TRACK_H)
        t = self._pos
        if self.isEnabled():
            fill = mix(style.FILL_HOVER, style.ACCENT, t)
            thumb = mix(style.OUTLINE, style.ON_ACCENT, t)
            edge = alpha(style.OUTLINE, 1.0 - t)
        else:
            # Material would draw the on track at 0.12 with a surface thumb and the off outline at 0.12 (about 1.2:1 between
            # thumb and track). The lead ruled disabled controls must still read at 2.0:1, so the on track, the off outline
            # and the off thumb take 0.38 and only the off track keeps 0.12.
            ink, dim, faint = style.TEXT, style.STATE["disabled_text"], style.STATE["disabled_fill"]
            fill = alpha(ink, faint + (dim - faint) * t)
            thumb = _lerp(alpha(ink, dim), QColor(style.CARD), t)
            edge = alpha(ink, dim * (1.0 - t))
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(fill)
        p.drawRoundedRect(track, self.TRACK_H / 2, self.TRACK_H / 2)
        if edge.alpha():
            p.setPen(QPen(edge, 1.5))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawRoundedRect(track.adjusted(0.75, 0.75, -0.75, -0.75), self.TRACK_H / 2 - 0.75, self.TRACK_H / 2 - 0.75)
        d = self.TRACK_H - 4
        x = track.left() + 2 + t * (self.TRACK_W - d - 4)
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(alpha("#000000", style.DEPTH["thumb_shadow"] if self.isEnabled() else 0.0))     # a 1 px shadow
        p.drawEllipse(QRectF(x, y + 3, d, d))
        p.setBrush(thumb)
        p.drawEllipse(QRectF(x, y + 2, d, d))
        self._paint_text(p)


class _SegmentButton(QPushButton):
    """One segment. The checked word segment draws "✓ " before its label, as Android's SegmentedButton does; the text
    itself (what text() returns) never changes. A word segment reserves room for the tick in its size hint, so checking
    it never resizes it and the tick never clips. Number segments (the band counts) never draw one; the fill marks them."""

    TICK = "\u2713 "

    def _is_number(self) -> bool:
        return self.text().strip().replace(".", "", 1).isdigit()

    def sizeHint(self):
        hint = super().sizeHint()
        if not self._is_number():
            hint.setWidth(hint.width() + self.fontMetrics().horizontalAdvance(self.TICK))
        return hint

    def paintEvent(self, event):
        label = self.TICK + self.text()
        if (not self.isChecked() or self._is_number()
                or self.fontMetrics().horizontalAdvance(label) > self.width() - 2 * style.SEGMENT_PADDING):
            return super().paintEvent(event)
        opt = QStyleOptionButton()
        self.initStyleOption(opt)
        opt.text = label
        QStylePainter(self).drawControl(QStyle.ControlElement.CE_PushButton, opt)


class Segmented(QFrame):
    """A row of mutually exclusive segments. `clicked(index)` fires when the user picks one."""

    clicked = pyqtSignal(int)

    def __init__(self, labels, parent=None, exclusive=True):
        super().__init__(parent)
        self.setObjectName("segmented")
        row = QHBoxLayout(self)
        row.setContentsMargins(2, 2, 2, 2)
        row.setSpacing(2)
        self.group = QButtonGroup(self)
        self.group.setExclusive(exclusive)
        self.buttons = []
        for i, text in enumerate(labels):
            b = _SegmentButton(text)
            b.setObjectName("segment")
            b.setCheckable(True)
            b.setCursor(Qt.CursorShape.PointingHandCursor)
            b.setSizePolicy(QSizePolicy.Policy.Expanding, QSizePolicy.Policy.Fixed)
            self.group.addButton(b, i)
            row.addWidget(b)
            self.buttons.append(b)
        self.group.idClicked.connect(self.clicked.emit)

    def set_current(self, index):
        """Check segment `index` (None or -1: none checked), without emitting `clicked`."""
        self.group.setExclusive(False)
        for i, b in enumerate(self.buttons):
            b.setChecked(i == index)
        self.group.setExclusive(True)

    def current(self) -> int:
        return self.group.checkedId()


class StatTile(QFrame):
    """A big number with a small label under it."""

    def __init__(self, label: str, parent=None):
        super().__init__(parent)
        self.setObjectName("stat")
        v = QVBoxLayout(self)
        v.setContentsMargins(12, 8, 12, 9)
        v.setSpacing(0)
        self.value = QLabel("–")
        self.value.setObjectName("statValue")
        self.label = QLabel(label.upper())
        self.label.setObjectName("statLabel")
        v.addWidget(self.value)
        v.addWidget(self.label)

    def set(self, text: str, colour: str | None = None, tip: str = ""):
        self.value.setText(text)
        self.value.setStyleSheet(f"color: {colour};" if colour else "")
        self.setToolTip(tip)


def refresh_links(lbl: QLabel) -> None:
    """A label with <a> links lays its text out once, in the palette's link colour of that moment. After a look change
    its text is set again (cleared first: the same text is a no-op) so the links take the new colour."""
    html = lbl.text()
    lbl.setText("")
    lbl.setText(html)


def separator() -> QFrame:
    f = QFrame()
    f.setObjectName("separator")
    return f


def glass_strip(layout) -> QWidget:
    """A row of controls drawn straight on the window, as a widget named "glassStrip": in Glass the style sheet frosts it
    like a card so the text on it stays readable; in Current the name matches no rule and it is invisible. It adds no
    margin, so the row keeps its size and position."""
    strip = _Strip()
    strip.setObjectName("glassStrip")
    strip.setAttribute(Qt.WidgetAttribute.WA_StyledBackground, True)
    layout.setContentsMargins(0, 0, 0, 0)
    strip.setLayout(layout)
    strip.watch_children()
    return strip


def control_height() -> int:
    """The height the style gives an input (a combo box's size hint, which a spin box and a line edit share)."""
    from PyQt6.QtWidgets import QComboBox
    probe = QComboBox()
    probe.ensurePolished()
    return probe.sizeHint().height()


def toolbar_frame(layout, plain_first: bool = False) -> QFrame:
    """A row of controls as one bar: a QFrame named "toolbar" (card-coloured with the panel radius in Flat, the frosted
    strip in Glass) around `layout`. Every button, drop-down, number box and switch in it gets the input height, and
    the buttons are pills of that height, so the row shares one centre line. `plain_first`: the row starts with a plain
    (text) button, whose own 8 px padding is taken off the left margin so both ends of the row have the same inset."""
    from PyQt6.QtWidgets import QAbstractSpinBox, QComboBox, QToolButton
    frame = QFrame()
    frame.setObjectName("toolbar")
    layout.setContentsMargins(6 if plain_first else 14, 8, 14, 8)
    frame.setLayout(layout)
    h = control_height()
    for w in frame.findChildren(QWidget):
        if isinstance(w, (QPushButton, QToolButton)):
            w.setMinimumHeight(h)
            w.setMaximumHeight(h)
            style.pill(w, h)
        elif isinstance(w, (QComboBox, QAbstractSpinBox, QCheckBox)):
            w.setFixedHeight(h)
    return frame


class _Strip(QWidget):
    """A glass strip that is hidden while every widget in it is hidden (as an empty row layout takes no room), and
    shown again when one of them is shown."""

    def watch_children(self) -> None:
        self._kids = [i.widget() for i in (self.layout().itemAt(n) for n in range(self.layout().count())) if i.widget()]
        for w in self._kids:
            w.installEventFilter(self)
        self._sync()

    def _sync(self) -> None:
        if any(w.isVisibleTo(self) for w in self._kids) or not self._kids:
            if self.parentWidget() is not None and self.isHidden():     # never show a strip that has no parent yet
                self.show()
        else:
            self.hide()

    def eventFilter(self, obj, ev):
        if ev.type() in (QEvent.Type.ShowToParent, QEvent.Type.HideToParent):
            self._sync()
        return False


def label(text: str = "", name: str | None = None, wrap=False) -> QLabel:
    lbl = QLabel(text)
    if name:
        lbl.setObjectName(name)
    lbl.setWordWrap(wrap)
    return lbl


def button(text: str, slot, name: str | None = None, tip: str | None = None) -> QPushButton:
    """A push button with a pointing-hand cursor that calls `slot()` (the clicked argument is dropped)."""
    b = QPushButton(text)
    b.setCursor(Qt.CursorShape.PointingHandCursor)
    if name:
        b.setObjectName(name)
    if tip:
        b.setToolTip(tip)
    b.clicked.connect(lambda _checked=False: slot())
    return b


def repolish(widget):
    """Apply the style sheet rules a changed property now selects. A frame also needs a StyleChange to take in a new
    border and padding (without it a label that becomes a bordered pill keeps its old, zero padding)."""
    widget.style().unpolish(widget)
    widget.style().polish(widget)
    QCoreApplication.sendEvent(widget, QEvent(QEvent.Type.StyleChange))
    widget.updateGeometry()


def is_light() -> bool:
    return style.THEME == "light"


def mix(a: str, b: str, t: float) -> QColor:
    """The colour t of the way from hex colour a to hex colour b."""
    ca, cb = QColor(a), QColor(b)
    return QColor(int(ca.red() + (cb.red() - ca.red()) * t), int(ca.green() + (cb.green() - ca.green()) * t),
                  int(ca.blue() + (cb.blue() - ca.blue()) * t))


def _lerp(a: QColor, b: QColor, t: float) -> QColor:
    """The colour t of the way from a to b, alpha included."""
    return QColor(*(int(round(x + (y - x) * t)) for x, y in zip(a.getRgb(), b.getRgb())))


def alpha(colour, a: float) -> QColor:
    """A copy of `colour` (hex string or QColor) with alpha 0..1."""
    c = QColor(colour)
    c.setAlphaF(max(0.0, min(1.0, a)))
    return c


class GrabSlider(QSlider):
    """A fader that does not need the handle hit exactly. It is drawn by hand: a centred track, a bar in its colour
    from `home` (0 dB) to the value, a 0 mark and a large round thumb. Pressing anywhere on it moves the thumb to the
    pointer and the drag carries on from there; holding Shift moves at a tenth of the speed for fine changes (and a
    Shift press does not jump); a double-click puts it back to `home`. Each press .. release is one sliderPressed ..
    sliderReleased pair, so the caller's undo step and live redraw work as with a normal handle drag."""

    FINE = 0.1
    THUMB = 10          # thumb radius, px
    TRACK = 6           # track thickness, px

    def __init__(self, orientation, parent=None, home: int = 0):
        super().__init__(orientation, parent)
        self.home = home
        self._colour = None          # None = the theme accent
        self._anchor = None          # (pointer position along the track, value) when a Shift fine-drag began
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        if orientation == Qt.Orientation.Vertical:
            self.setMinimumWidth(2 * self.THUMB + 8)
        else:
            self.setMinimumHeight(2 * self.THUMB + 8)

    def set_colour(self, colour) -> None:
        if colour != self._colour:
            self._colour = colour
            self.update()

    # ---- geometry: the thumb centre travels from `start` to `start + length` along the track
    def _vertical(self) -> bool:
        return self.orientation() == Qt.Orientation.Vertical

    def _along(self, pos) -> float:
        return pos.y() if self._vertical() else pos.x()

    def _span(self) -> tuple[float, float]:
        extent = self.height() if self._vertical() else self.width()
        m = self.THUMB + 2
        return float(m), max(1.0, extent - 2.0 * m)

    def _pos_of(self, value: int) -> float:
        start, length = self._span()
        lo, hi = self.minimum(), self.maximum()
        f = 0.0 if hi == lo else (value - lo) / (hi - lo)
        return start + (1.0 - f if self._vertical() else f) * length     # vertical: the top is the maximum

    def value_at(self, pos) -> int:
        start, length = self._span()
        f = min(1.0, max(0.0, (self._along(pos) - start) / length))
        if self._vertical():
            f = 1.0 - f
        return int(round(self.minimum() + f * (self.maximum() - self.minimum())))

    # ---- painting
    def paintEvent(self, _ev):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        if style.is_glass():
            self._paint_glass(p)
        else:
            self._paint_current(p)
        p.end()

    def _paint_glass(self, p):
        """A frosted pill track, an accent fill from `home` to the value and a round glass thumb."""
        colour = QColor(self._colour or style.ACCENT)
        colour.setAlphaF(0.9 if self.isEnabled() else 0.35)
        vert = self._vertical()
        mid = (self.width() if vert else self.height()) / 2.0
        start, length = self._span()

        def pt(a: float) -> QPointF:
            return QPointF(mid, a) if vert else QPointF(a, mid)

        half = self.TRACK / 2.0
        if vert:
            rect = QRectF(mid - half, start - half, self.TRACK, length + self.TRACK)
        else:
            rect = QRectF(start - half, mid - half, length + self.TRACK, self.TRACK)
        p.setPen(QPen(glass_edge(0.35), 1.0))
        p.setBrush(glass_edge(0.22))
        p.drawRoundedRect(rect, half, half)
        home = self._pos_of(max(self.minimum(), min(self.maximum(), self.home)))
        p.setPen(QPen(glass_edge(0.45), 1.5))
        tick = self.THUMB + 4
        if vert:
            p.drawLine(QPointF(mid - tick, home), QPointF(mid + tick, home))
        else:
            p.drawLine(QPointF(home, mid - tick), QPointF(home, mid + tick))
        at = self._pos_of(self.value())
        p.setPen(QPen(colour, self.TRACK, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
        p.drawLine(pt(home), pt(at))
        _glass_thumb(p, pt(at), self.THUMB + (2 if self.isSliderDown() else 0), self.isEnabled())

    def _paint_current(self, p):
        """Android's Material slider: the bar from `home` to the value and the thumb in the accent (or the fader's own
        colour) over a SECONDARY_CONTAINER track. Disabled is the text colour at 0.38 over 0.12."""
        enabled = self.isEnabled()
        colour = QColor(self._colour or style.ACCENT) if enabled else alpha(style.TEXT, style.STATE["disabled_text"])
        track = QColor(style.SECONDARY_CONTAINER) if enabled else alpha(style.TEXT, style.STATE["disabled_fill"])
        vert = self._vertical()
        mid = (self.width() if vert else self.height()) / 2.0
        start, length = self._span()

        def pt(a: float) -> QPointF:
            return QPointF(mid, a) if vert else QPointF(a, mid)

        p.setPen(QPen(track, self.TRACK, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
        p.drawLine(pt(start), pt(start + length))
        home = self._pos_of(max(self.minimum(), min(self.maximum(), self.home)))
        p.setPen(QPen(QColor(style.OUTLINE), 1.5))
        tick = self.THUMB + 4
        if vert:
            p.drawLine(QPointF(mid - tick, home), QPointF(mid + tick, home))
        else:
            p.drawLine(QPointF(home, mid - tick), QPointF(home, mid + tick))
        at = self._pos_of(self.value())
        p.setPen(QPen(colour, self.TRACK, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
        p.drawLine(pt(home), pt(at))
        r = self.THUMB + (2 if self.isSliderDown() else 0)
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(colour)
        p.drawEllipse(pt(at), r, r)

    # ---- mouse
    def _follow(self, ev) -> None:
        if ev.modifiers() & Qt.KeyboardModifier.ShiftModifier:
            if self._anchor is None:
                self._anchor = (self._along(ev.position()), self.value())
            start_pos, start_val = self._anchor
            _, length = self._span()
            per_px = (self.maximum() - self.minimum()) / length
            sign = -1 if self._vertical() else 1
            self.setValue(int(round(start_val + sign * (self._along(ev.position()) - start_pos) * per_px * self.FINE)))
        else:
            self._anchor = None
            self.setValue(self.value_at(ev.position()))

    def mousePressEvent(self, ev):
        if ev.button() != Qt.MouseButton.LeftButton:
            return super().mousePressEvent(ev)
        self._anchor = None
        self.setSliderDown(True)          # emits sliderPressed: the caller opens its undo step
        self._follow(ev)
        self.update()
        ev.accept()

    def mouseMoveEvent(self, ev):
        if not self.isSliderDown():
            return super().mouseMoveEvent(ev)
        self._follow(ev)
        ev.accept()

    def mouseReleaseEvent(self, ev):
        if ev.button() != Qt.MouseButton.LeftButton or not self.isSliderDown():
            return super().mouseReleaseEvent(ev)
        self._anchor = None
        self.setSliderDown(False)         # emits sliderReleased: the caller closes its undo step
        self.update()
        ev.accept()

    def mouseDoubleClickEvent(self, ev):
        if ev.button() != Qt.MouseButton.LeftButton:
            return super().mouseDoubleClickEvent(ev)
        self.setSliderDown(True)
        self.setValue(max(self.minimum(), min(self.maximum(), self.home)))
        self.setSliderDown(False)
        ev.accept()


class RaisedFrame(QFrame):
    """A raised panel painted by hand: soft drop shadow, a gentle top-lit gradient and a hairline edge that is
    lighter on top. The whole look is one pixmap cached per size, theme and pixel ratio, so a repaint (a knob
    turning inside) is a single blit. Leave PAD (plus the inset below) around the contents in the layout."""

    PAD = 9           # room for the shadow on the left, right and top
    TOP_INSET = 6     # the body starts this far from the top (the shadow falls downwards)
    BOTTOM_INSET = 12

    def __init__(self, radius: float = style.RADIUS["menu"], parent=None):
        super().__init__(parent)
        self._radius = radius
        self._accent = None
        self._cache = None
        self._cache_key = None

    def set_accent(self, colour) -> None:
        """Outline the panel in `colour` (None: no accent). Repaints only when it changed."""
        if colour != self._accent:
            self._accent = colour
            self.update()

    def body_rect(self) -> QRectF:
        return QRectF(self.PAD, self.TOP_INSET, self.width() - 2 * self.PAD,
                      self.height() - self.TOP_INSET - self.BOTTOM_INSET)

    def _build_glass(self, dpr: float) -> QPixmap:
        """The Glass panel: a faint soft shadow, then a frosted body (translucent CARD, glass edge, bright top
        edge). An accent outline is kept as in Current. Cached like the Current pixmap."""
        from . import glass_paint, glass_spec
        values = glass_spec.glass_values()
        w, h = self.width(), self.height()
        pm = QPixmap(max(1, int(w * dpr)), max(1, int(h * dpr)))
        pm.setDevicePixelRatio(dpr)
        pm.fill(Qt.GlobalColor.transparent)
        p = QPainter(pm)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        body = self.body_rect()
        r = self._radius
        p.setPen(Qt.PenStyle.NoPen)
        layers = 6
        each = float(values["shadow_alpha"]) / layers * 0.5
        for k in range(layers, 0, -1):
            p.setBrush(alpha("#000000", each))
            p.drawRoundedRect(body.translated(0, 3).adjusted(-k * 0.8, -k * 0.8, k * 0.8, k * 0.8), r + k * 0.8,
                              r + k * 0.8)
        # the shadow must not show through the translucent body: clear the body's area first
        p.setCompositionMode(QPainter.CompositionMode.CompositionMode_Clear)
        p.setBrush(Qt.GlobalColor.black)
        p.drawRoundedRect(body, r, r)
        p.setCompositionMode(QPainter.CompositionMode.CompositionMode_SourceOver)
        colours = {"CARD": style.CARD, "INK": style.INK}
        glass_paint.paint_frosted(p, body, colours, values, r)
        if self._accent:
            edge = body.adjusted(0.5, 0.5, -0.5, -0.5)
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.setPen(QPen(alpha(self._accent, 0.22), 5))
            p.drawRoundedRect(edge, r, r)
            p.setPen(QPen(QColor(self._accent), 1.6))
            p.drawRoundedRect(edge, r, r)
        p.end()
        return pm

    def _build(self, dpr: float) -> QPixmap:
        w, h = self.width(), self.height()
        pm = QPixmap(max(1, int(w * dpr)), max(1, int(h * dpr)))
        pm.setDevicePixelRatio(dpr)
        pm.fill(Qt.GlobalColor.transparent)
        p = QPainter(pm)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        body = self.body_rect()
        r = self._radius
        light = is_light()
        p.setPen(Qt.PenStyle.NoPen)
        layers = 9
        each = (0.03 if light else 0.085)
        for k in range(layers, 0, -1):          # the soft shadow: stacked, growing, faint rounded rectangles
            p.setBrush(alpha("#000000", each))
            p.drawRoundedRect(body.translated(0, 3).adjusted(-k * 0.8, -k * 0.8, k * 0.8, k * 0.8), r + k * 0.8,
                              r + k * 0.8)
        grad = QLinearGradient(body.topLeft(), body.bottomLeft())
        if light:
            grad.setColorAt(0.0, QColor(style.CARD))
            grad.setColorAt(1.0, QColor(style.BG))
        else:
            grad.setColorAt(0.0, mix(style.CARD, style.INK, 0.10))
            grad.setColorAt(1.0, mix(style.CARD, style.INK, 0.035))
        p.setBrush(grad)
        p.drawRoundedRect(body, r, r)
        edge = body.adjusted(0.5, 0.5, -0.5, -0.5)
        if self._accent:
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.setPen(QPen(alpha(self._accent, 0.22), 5))
            p.drawRoundedRect(edge, r, r)
            p.setPen(QPen(QColor(self._accent), 1.6))
            p.drawRoundedRect(edge, r, r)
        else:
            rim = QLinearGradient(body.topLeft(), body.bottomLeft())
            if light:
                rim.setColorAt(0.0, mix(style.CARD_BORDER, "#FFFFFF", 0.6))
                rim.setColorAt(1.0, QColor(style.SEPARATOR))
            else:
                rim.setColorAt(0.0, alpha(style.INK, 0.24))
                rim.setColorAt(0.45, alpha(style.INK, 0.07))
                rim.setColorAt(1.0, alpha(style.INK, 0.05))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.setPen(QPen(rim, 1.0))
            p.drawRoundedRect(edge, r, r)
        p.end()
        return pm

    def paintEvent(self, _event):
        dpr = self.devicePixelRatioF()
        glass = style.is_glass()
        key = (self.width(), self.height(), dpr, style.THEME_ID, style.LOOK_SERIAL, self._accent) + ((True,) if glass else ())
        if key != self._cache_key:
            self._cache = self._build_glass(dpr) if glass else self._build(dpr)
            self._cache_key = key
        p = QPainter(self)
        p.drawPixmap(0, 0, self._cache)
        p.end()
