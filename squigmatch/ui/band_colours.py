"""The band colour controls of the EQ editor: a scheme drop-down (built-ins, the user's saved schemes, Custom), a
small menu beside it (edit custom colours, save, delete) and the swatch picker dialog for custom colour stops.

The colour maths and the scheme file are in squigmatch.band_colours (no Qt). The picker emits `changed` only when
the scheme really changes; the editor then computes the band colours once (never per frame).
"""
from __future__ import annotations

from PyQt6.QtCore import QRectF, QSize, Qt, pyqtSignal
from PyQt6.QtGui import QBrush, QColor, QIcon, QPainter, QPen, QPixmap
from PyQt6.QtWidgets import (
    QColorDialog, QComboBox, QDialog, QDialogButtonBox, QHBoxLayout, QInputDialog, QMenu, QMessageBox, QToolButton,
    QVBoxLayout, QWidget,
)

from .. import band_colours as bc
from . import glass_paint, style
from .widgets import button, glass_edge, is_light, label


def _glass_chip(p: QPainter, rect: QRectF, colour: str, radius: float) -> None:
    """A glass colour chip: the colour at the ball fill alpha, a rim (white; INK on the light family) and a soft
    highlight along the top."""
    from . import glass_spec
    values = glass_spec.glass_values()
    ball = values["ball"]
    fill = QColor(colour)
    fill.setAlphaF(max(float(ball["fill_alpha"]), float(values["chip_alpha_min"])))     # a swatch is a colour to read, so it stays strong
    p.save()
    p.setPen(QPen(glass_edge(float(ball["chip_rim_alpha"])), float(ball["rim_px"])))
    p.setBrush(fill)
    p.drawRoundedRect(rect, radius, radius)
    top = QRectF(rect.left() + 2, rect.top() + 1.5, rect.width() - 4, max(2.0, rect.height() * 0.3))
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QColor(255, 255, 255, int(255 * float(ball["highlight_alpha"]) * float(ball["chip_highlight_factor"]))))
    p.drawRoundedRect(top, radius * 0.6, radius * 0.6)
    p.restore()

PREVIEW_BANDS = 12


def gradient_icon(stops, w: int = 44, h: int = 14) -> QIcon:
    """A small strip of the colours a scheme gives 12 bands, for the drop-down."""
    colours = bc.gradient_colours(stops, PREVIEW_BANDS, is_light())
    pm = QPixmap(w, h)
    pm.fill(Qt.GlobalColor.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    p.setPen(Qt.PenStyle.NoPen)
    seg = w / len(colours)
    for k, c in enumerate(colours):
        p.setBrush(QColor(c))
        p.drawRect(QRectF(k * seg, 0, seg + 0.6, h))
    p.end()
    rounded = QPixmap(w, h)
    rounded.fill(Qt.GlobalColor.transparent)
    p = QPainter(rounded)
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QBrush(pm))
    p.drawRoundedRect(QRectF(0, 0, w, h), style.RADIUS["chip"], style.RADIUS["chip"])
    p.end()
    return QIcon(rounded)


class Swatch(QWidget):
    """One clickable colour stop."""

    clicked = pyqtSignal()

    def __init__(self, colour: str, parent=None):
        super().__init__(parent)
        self.colour = colour
        self.setFixedSize(34, 34)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self.setToolTip("Click to choose this colour")

    def set_colour(self, colour: str) -> None:
        self.colour = colour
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
        r = QRectF(self.rect()).adjusted(2, 2, -2, -2)
        _glass_chip(p, r, self.colour, style.RADIUS["chip"])

    def _paint_current(self, p) -> None:
        r = QRectF(self.rect()).adjusted(2, 2, -2, -2)
        p.setPen(QColor(style.SEPARATOR))
        p.setBrush(QColor(self.colour))
        p.drawRoundedRect(r, style.RADIUS["chip"], style.RADIUS["chip"])


class RampPreview(QWidget):
    """The colours the stops give n bands, darkest (lowest) on the left."""

    def __init__(self, parent=None):
        super().__init__(parent)
        self.colours: list[str] = []
        self.setMinimumSize(300, 26)

    def set_stops(self, stops, n: int = PREVIEW_BANDS) -> None:
        self.colours = bc.gradient_colours(stops, n, is_light())
        self.update()

    def paintEvent(self, _ev):
        if not self.colours:
            return
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        if style.is_glass():
            self._paint_glass(p)
        else:
            self._paint_current(p)
        p.end()

    def _paint_glass(self, p) -> None:
        n = len(self.colours)
        gap = 4.0
        w = (self.width() - gap * (n - 1)) / n
        for k, c in enumerate(self.colours):
            _glass_chip(p, QRectF(k * (w + gap), 2, w, self.height() - 4), c, style.RADIUS["chip"])

    def _paint_current(self, p) -> None:
        p.setPen(Qt.PenStyle.NoPen)
        n = len(self.colours)
        gap = 4.0
        w = (self.width() - gap * (n - 1)) / n
        for k, c in enumerate(self.colours):
            p.setBrush(QColor(c))
            p.drawRoundedRect(QRectF(k * (w + gap), 2, w, self.height() - 4), style.RADIUS["chip"], style.RADIUS["chip"])


class SwatchDialog(QDialog):
    """Pick 2 to 5 colour stops, low frequencies first. The preview shows the result with the lightness ramp."""

    def __init__(self, stops, parent=None):
        super().__init__(parent)
        self.setWindowTitle("Custom band colours")
        self.setMinimumWidth(420)
        self.stops = list(stops)[:bc.MAX_STOPS]
        while len(self.stops) < bc.MIN_STOPS:
            self.stops.append(self.stops[-1] if self.stops else style.ACCENT)
        v = QVBoxLayout(self)
        v.setContentsMargins(18, 16, 18, 14)
        v.setSpacing(10)
        v.addWidget(label("Pick 2 to 5 colours, low frequencies on the left. Low bands are drawn darker and high "
                          "bands lighter whatever you pick, and no two bands share a colour.", "secondary",
                          wrap=True))
        row = QHBoxLayout()
        row.setSpacing(6)
        self.swatch_row = QHBoxLayout()
        self.swatch_row.setSpacing(6)
        row.addLayout(self.swatch_row)
        row.addStretch(1)
        self.minus_btn = button("−", self._remove_stop, "plain", "One colour fewer")
        self.plus_btn = button("+", self._add_stop, "plain", "One colour more")
        row.addWidget(self.minus_btn)
        row.addWidget(self.plus_btn)
        v.addLayout(row)
        self.random_btn = button("Randomise", self._randomise, "plain", "A random gradient (never brown)")
        row.insertWidget(row.count() - 2, self.random_btn)
        v.addWidget(label("Preview (12 bands)", "caption"))
        self.preview = RampPreview()
        v.addWidget(self.preview)
        box = QDialogButtonBox(QDialogButtonBox.StandardButton.Ok | QDialogButtonBox.StandardButton.Cancel)
        box.accepted.connect(self.accept)
        box.rejected.connect(self.reject)
        v.addWidget(box)
        self.swatches: list[Swatch] = []
        self._sync()

    def _sync(self) -> None:
        while len(self.swatches) > len(self.stops):
            w = self.swatches.pop()
            self.swatch_row.removeWidget(w)
            w.deleteLater()
        while len(self.swatches) < len(self.stops):
            k = len(self.swatches)
            s = Swatch(self.stops[k])
            s.clicked.connect(lambda k=k: self.pick(k))
            self.swatch_row.addWidget(s)
            self.swatches.append(s)
        for s, c in zip(self.swatches, self.stops):
            s.set_colour(c)
        self.minus_btn.setEnabled(len(self.stops) > bc.MIN_STOPS)
        self.plus_btn.setEnabled(len(self.stops) < bc.MAX_STOPS)
        self.preview.set_stops(self.stops)

    def pick(self, k: int) -> None:
        c = QColorDialog.getColor(QColor(self.stops[k]), self, f"Colour {k + 1}")
        if c.isValid():
            self.set_stop(k, c.name().upper())

    def set_stop(self, k: int, colour: str) -> None:
        self.stops[k] = colour.upper()
        self._sync()

    def _randomise(self) -> None:
        self.stops = bc.random_stops()
        self._sync()

    def _add_stop(self) -> None:
        if len(self.stops) < bc.MAX_STOPS:
            self.stops.append(self.stops[-1])
            self._sync()

    def _remove_stop(self) -> None:
        if len(self.stops) > bc.MIN_STOPS:
            self.stops.pop()
            self._sync()


class ColourSchemePicker(QWidget):
    """[scheme ▾] [⋯]: the scheme drop-down and the menu with Custom colours…, Save colours… and Delete."""

    changed = pyqtSignal()   # the stops changed: read `stops`

    def __init__(self, parent=None):
        super().__init__(parent)
        self.state = bc.load_state()
        self.stops = bc.stops_for(self.state)
        h = QHBoxLayout(self)
        h.setContentsMargins(0, 0, 0, 0)
        h.setSpacing(4)
        h.addWidget(label("Colours", "caption"))
        self.combo = QComboBox()
        self.combo.setIconSize(QSize(44, 14))
        self.combo.setMinimumWidth(170)
        self.combo.setToolTip("Band colours: a gradient along the bands from low to high frequency (low bands "
                              "darker, high bands lighter)")
        self.combo.activated.connect(self._activated)
        h.addWidget(self.combo)
        self.random_btn = QToolButton()
        self.random_btn.setText("🎲")
        self.random_btn.setToolTip("Randomise: a new random gradient, previewed live; use Save colours… to keep it")
        self.random_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.random_btn.clicked.connect(self.randomise)
        h.addWidget(self.random_btn)
        self.more_btn = QToolButton()
        self.more_btn.setText("⋯")
        self.more_btn.setToolTip("Custom colours, save and delete colour schemes")
        self.more_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.more_btn.setPopupMode(QToolButton.ToolButtonPopupMode.InstantPopup)
        self.menu = QMenu(self.more_btn)
        self.menu.aboutToShow.connect(self._fill_menu)
        self.more_btn.setMenu(self.menu)
        h.addWidget(self.more_btn)
        self._populate()
        style.on_look(self, self.restyle)

    def restyle(self) -> None:
        """The look changed: the drop-down's little gradients depend on light or dark, so they are drawn again."""
        self._populate()

    # ------------------------------------------------------------------ the drop-down
    def _populate(self) -> None:
        self.combo.blockSignals(True)
        self.combo.clear()
        for name in bc.scheme_names(self.state):
            self.combo.addItem(gradient_icon(bc.stops_for(self.state, name)), name, name)
        self.combo.insertSeparator(len(bc.BUILTIN_SCHEMES))
        self.combo.addItem("Custom…", "__edit__")
        self.combo.setCurrentIndex(max(0, self.combo.findData(self.state["scheme"])))
        self.combo.blockSignals(False)

    def current_name(self) -> str:
        return self.state["scheme"]

    def _activated(self, idx: int) -> None:
        data = self.combo.itemData(idx)
        if data == "__edit__":
            self.combo.setCurrentIndex(max(0, self.combo.findData(self.state["scheme"])))
            self.edit_custom()
            return
        if isinstance(data, str):
            self.choose(data)

    def choose(self, name: str) -> None:
        """Make `name` the scheme (saved to band-colours.json); emits `changed` when the colours change."""
        if name not in bc.scheme_names(self.state):
            return
        self.state["scheme"] = name
        self._save()
        self._populate()        # saving may have brought in another app's schemes, or lost this one
        self._set_stops(bc.stops_for(self.state))

    def _save(self) -> None:
        if not bc.save_state(self.state):
            QMessageBox.warning(self, "Band colours", "Your band colours could not be saved, so they last only until "
                                "SquigMatch is closed.")

    def _set_stops(self, stops) -> None:
        stops = tuple(stops)
        if stops != self.stops:
            self.stops = stops
            self.changed.emit()

    # ------------------------------------------------------------------ the menu
    def _fill_menu(self) -> None:
        m = self.menu
        m.clear()
        m.addAction("Randomise colours", self.randomise)
        m.addAction("Custom colours…", self.edit_custom)
        m.addAction("Save colours…", self.save_current)
        saved = list(self.state["saved"])
        delete = m.addMenu("Delete saved colours")
        delete.setEnabled(bool(saved))
        for name in saved:
            delete.addAction(name, lambda n=name: self.delete(n))

    def edit_custom(self) -> bool:
        dlg = SwatchDialog(bc.stops_for_editing(self.state), self)
        if dlg.exec() != QDialog.DialogCode.Accepted:
            return False
        return self.set_custom(dlg.stops)

    def randomise(self, _checked: bool = False, rng=None) -> list[str]:
        """A pleasant random gradient (never brown) as the Custom colours, shown live; Save colours… keeps it."""
        stops = bc.random_stops(rng)
        self.set_custom(stops)
        return stops

    def set_custom(self, stops) -> bool:
        try:
            self.state["custom"] = list(bc.clean_stops(stops, bc.MIN_STOPS))
        except ValueError:
            return False
        self.state["scheme"] = bc.CUSTOM
        self._save()
        self._populate()
        self._set_stops(bc.stops_for(self.state))
        return True

    def save_current(self) -> None:
        current = self.state["scheme"]
        default = current if current in self.state["saved"] else "My colours"
        name, ok = QInputDialog.getText(self, "Save colours", "Name for these band colours:", text=default)
        if not ok:
            return
        self.save_as(name)

    def save_as(self, name: str) -> str | None:
        stops = bc.stops_for_editing(self.state)
        try:
            name = bc.save_scheme(self.state, name, stops)
        except ValueError as e:
            QMessageBox.warning(self, "Save colours", str(e))
            return None
        self._save()
        self._populate()
        self._set_stops(bc.stops_for(self.state))
        return name

    def delete(self, name: str) -> None:
        if bc.delete_scheme(self.state, name):
            self._save()
            self._populate()
            self._set_stops(bc.stops_for(self.state))
