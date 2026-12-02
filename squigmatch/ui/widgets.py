"""Small building blocks for the macOS / iOS look: cards, switches, segmented controls and stat tiles."""
from __future__ import annotations

from PyQt6.QtCore import QEasingCurve, QPropertyAnimation, QRectF, QSize, Qt, pyqtProperty, pyqtSignal
from PyQt6.QtGui import QColor, QPainter
from PyQt6.QtWidgets import (
    QButtonGroup, QCheckBox, QFrame, QHBoxLayout, QLabel, QPushButton, QSizePolicy,
    QVBoxLayout, QWidget,
)

from . import style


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
        self.title_lbl = QLabel(title)
        self.title_lbl.setObjectName("cardTitle")
        self.header.addWidget(self.title_lbl)
        self.caption_lbl = QLabel(caption)
        self.caption_lbl.setObjectName("caption")
        self.caption_lbl.setVisible(bool(caption))
        self.header.addWidget(self.caption_lbl)
        self.header.addStretch(1)
        if title:
            self.body.addLayout(self.header)

    def setTitle(self, text: str):  # QGroupBox-compatible
        self.title_lbl.setText(text)

    def add(self, item, stretch=0):
        if isinstance(item, QWidget):
            self.body.addWidget(item, stretch)
        else:
            self.body.addLayout(item, stretch)
        return item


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
        y = (self.height() - self.TRACK_H) / 2
        track = QRectF(1, y, self.TRACK_W, self.TRACK_H)
        off, on = QColor(style.FILL_HOVER), QColor(style.GREEN)
        t = self._pos
        colour = QColor(int(off.red() + (on.red() - off.red()) * t), int(off.green() + (on.green() - off.green()) * t),
                        int(off.blue() + (on.blue() - off.blue()) * t))
        if not self.isEnabled():
            colour.setAlpha(110)
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(colour)
        p.drawRoundedRect(track, self.TRACK_H / 2, self.TRACK_H / 2)
        d = self.TRACK_H - 4
        x = track.left() + 2 + t * (self.TRACK_W - d - 4)
        p.setBrush(QColor(0, 0, 0, 50))
        p.drawEllipse(QRectF(x, y + 3, d, d))
        p.setBrush(QColor("#FFFFFF") if self.isEnabled() else QColor("#9A9A9E"))
        p.drawEllipse(QRectF(x, y + 2, d, d))
        if self.text():
            p.setPen(QColor(style.TEXT if self.isEnabled() else style.TEXT_3))
            p.setFont(self.font())
            p.drawText(QRectF(self.TRACK_W + 11, 0, self.width() - self.TRACK_W - 11, self.height()),
                       Qt.AlignmentFlag.AlignVCenter | Qt.AlignmentFlag.AlignLeft, self.text())
        p.end()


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
            b = QPushButton(text)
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


def separator() -> QFrame:
    f = QFrame()
    f.setObjectName("separator")
    return f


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
    widget.style().unpolish(widget)
    widget.style().polish(widget)
