"""The Appearance gallery: Material (Flat / Glass), Mode (Dark / Black / Light), theme cards from subtle to colourful, and
"Make your own" (a wheel of 20 colours and a Subtle-to-Colourful feel).

Every click applies at once (style.apply_look: no restart) and is saved. A card is drawn from that theme's own palette in
the chosen material and mode (it is a preview of the theme, not of the current look) and is hidden where the theme would
not read there (themes.readable).
"""
from __future__ import annotations

import math

from PyQt6.QtCore import QPointF, QRectF, QSize, Qt, pyqtSignal
from PyQt6.QtGui import QBrush, QColor, QLinearGradient, QPainter, QPainterPath, QPen, QPixmap, QRadialGradient
from PyQt6.QtWidgets import (
    QApplication, QDialog, QGridLayout, QHBoxLayout, QInputDialog, QLineEdit, QMessageBox, QPushButton, QSizePolicy, QVBoxLayout,
    QWidget,
)

from . import glass_spec, style, themes, ui_settings
from .widgets import Segmented, label

MATERIAL_LABELS = ("Flat", "Glass")
MODE_LABELS = ("Dark", "Black", "Light")
SLATE_ID = "default"                      # the preset the standard colours ("" in ui.json) are shown as
COLUMNS = 4
THUMB_H = 76                              # the thumbnail's height (its width is the card's)
CARD_H = 112
MAX_THUMBS = 256

# The wheel: 20 hues 18 degrees apart, all at HSL saturation 65% and lightness 50% (red at the top, then clockwise).
# Every one reads in all six looks (Flat / Glass x Dark / Black / Light) at each of the four feels (tests/test_appearance).
SEEDS = ("#D22D2D", "#D25E2D", "#D2902D", "#D2C22D", "#B1D22D", "#80D22D", "#4ED22D", "#2DD23D", "#2DD26F", "#2DD2A1",
         "#2DD2D2", "#2DA1D2", "#2D6FD2", "#2D3DD2", "#4E2DD2", "#7F2DD2", "#B12DD2", "#D22DC2", "#D22D90", "#D22D5E")
# Feel: (variant, colourfulness) for Subtle, Soft, Rich, Colourful (the spec's call 5)
FEEL = (("standard", 0), ("standard", 1), ("standard", 2), ("colourful", 3))
FEEL_LABELS = ("Subtle", "Soft", "Rich", "Colourful")
DEFAULT_SEED = SEEDS[12]                  # a blue
PAIRS = tuple((m, f) for m in themes.MATERIALS for f in themes.FAMILIES)       # the six looks


def pair_name(material: str, mode: str) -> str:
    return f"{MATERIAL_LABELS[themes.MATERIALS.index(material)]} {MODE_LABELS[themes.FAMILIES.index(mode)]}"


def failing_pairs(spec: dict | None) -> list[str]:
    """The looks ("Glass Light"...) in which `spec` does not read; empty when it reads in all six."""
    return [pair_name(m, f) for m, f in PAIRS if not themes.readable(spec, m, f)]


# ---------------------------------------------------------------- thumbnails
THUMB_RENDERS = 0                         # counts real renders (tests: a repaint with the same key must not render again)
_thumbs: dict[tuple, QPixmap] = {}
_thumbs_quit_hooked = False


def _hook_thumbs_quit() -> None:
    """Drop cached thumbnail QPixmaps before QApplication teardown."""
    global _thumbs_quit_hooked
    if _thumbs_quit_hooked:
        return
    app = QApplication.instance()
    if app is not None:
        app.aboutToQuit.connect(_thumbs.clear)
        _thumbs_quit_hooked = True


def paint_thumbnail(p: QPainter, rect: QRectF, spec: dict | None, material: str, mode: str) -> None:
    """A mini app in `spec`'s own palette (`mode`): the window, a card with two text bars, a primary pill and a tonal pill;
    in Glass the window carries the colour wash at the theme's capped peak and the card is frosted."""
    pal = themes.palette_for(spec, mode)
    family = themes.family_for(spec, mode)
    values = glass_spec.glass_values() if material == "glass" else None
    p.save()
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    clip = QPainterPath()
    clip.addRoundedRect(rect, style.RADIUS["menu"], style.RADIUS["menu"])
    p.setClipPath(clip)
    p.fillRect(rect, QColor(pal["BG"]))
    level = themes.colourfulness(spec)
    if values is not None:
        stops = values["backdrop"]["stops"]
        peak = style.backdrop_peak_alpha_for(pal, level)
        reach = max(rect.width(), rect.height())
        for role, fx, fy, fr in values["backdrop"]["blobs"]:
            c = QColor(pal[glass_spec.blob_colour_key(role)])
            centre = QPointF(rect.left() + fx * rect.width(), rect.top() + fy * rect.height())
            g = QRadialGradient(centre, fr * reach)
            for i, a in enumerate(stops):
                c.setAlphaF(peak * a / stops[0] if stops[0] else 0.0)
                g.setColorAt(i / (len(stops) - 1), QColor(c))
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QBrush(g))
            p.drawEllipse(centre, fr * reach, fr * reach)
    card = QRectF(rect.left() + 10, rect.top() + 10, rect.width() - 20, rect.height() - 20)
    radius = 8.0
    p.setPen(Qt.PenStyle.NoPen)
    if values is not None:
        fill = QColor(pal["CARD"])
        fill.setAlphaF(style.glass_panel_alpha_for(pal, family == "light", level))
        edge = QColor(pal["INK"] if family == "light" else "#FFFFFF")
        edge.setAlphaF(values["edge_alpha"])
        p.setBrush(fill)
        p.drawRoundedRect(card, radius, radius)
        p.setBrush(Qt.BrushStyle.NoBrush)
        p.setPen(QPen(edge, 1.0))
        p.drawRoundedRect(card.adjusted(0.5, 0.5, -0.5, -0.5), radius, radius)
        top = QColor("#FFFFFF")
        top.setAlphaF(values["top_highlight_alpha"])
        g = QLinearGradient(card.topLeft(), QPointF(card.left(), card.top() + 2 * radius))
        clear = QColor(top)
        clear.setAlpha(0)
        g.setColorAt(0.0, top)
        g.setColorAt(1.0, clear)
        p.setPen(QPen(QBrush(g), 1.0))
        p.drawRoundedRect(card.adjusted(0.5, 0.5, -0.5, -0.5), radius, radius)
    else:
        p.setBrush(QColor(pal["CARD"]))
        p.setPen(QPen(QColor(pal["CARD_BORDER"]), 1.0))
        p.drawRoundedRect(card.adjusted(0.5, 0.5, -0.5, -0.5), radius, radius)
    p.setPen(Qt.PenStyle.NoPen)
    x, y = card.left() + 9, card.top() + 9
    for width, h, key, alpha in ((card.width() * 0.55, 5, "TEXT", 1.0), (card.width() * 0.38, 4, "TEXT_2", 1.0)):
        c = QColor(pal[key])
        c.setAlphaF(alpha)
        p.setBrush(c)
        p.drawRoundedRect(QRectF(x, y, width, h), h / 2, h / 2)
        y += h + 5
    pill_y = card.bottom() - 9 - 12
    p.setBrush(QColor(pal["ACCENT"]))
    p.drawRoundedRect(QRectF(x, pill_y, 36, 12), 6, 6)
    p.setBrush(QColor(pal["SECONDARY_CONTAINER"]))
    p.drawRoundedRect(QRectF(x + 42, pill_y, 30, 12), 6, 6)
    p.restore()


def thumbnail(theme_id: str, spec: dict | None, material: str, mode: str, size: QSize, dpr: float) -> QPixmap:
    """The painted thumbnail of a theme, cached per (theme, material, mode, look serial, size)."""
    global THUMB_RENDERS
    _hook_thumbs_quit()
    key = (theme_id, material, mode, style.LOOK_SERIAL, size.width(), size.height(), dpr)
    pm = _thumbs.get(key)
    if pm is None:
        THUMB_RENDERS += 1
        pm = QPixmap(max(1, round(size.width() * dpr)), max(1, round(size.height() * dpr)))
        pm.setDevicePixelRatio(dpr)
        pm.fill(Qt.GlobalColor.transparent)
        p = QPainter(pm)
        paint_thumbnail(p, QRectF(0, 0, size.width(), size.height()), spec, material, mode)
        p.end()
        _thumbs[key] = pm
        while len(_thumbs) > MAX_THUMBS:
            _thumbs.pop(next(iter(_thumbs)))
    return pm


# ---------------------------------------------------------------- cards
class ThemeCard(QWidget):
    """One theme: its thumbnail in the chosen material and mode, its name and 1-4 dots (how colourful it is)."""

    clicked = pyqtSignal(str)

    def __init__(self, theme_id: str, material: str = "flat", mode: str = "dark", parent=None):
        super().__init__(parent)
        self.theme_id = theme_id
        self.material, self.mode = material, mode
        self.selected = False
        self._hover = False
        self.setFixedHeight(CARD_H)
        self.setSizePolicy(QSizePolicy.Policy.Expanding, QSizePolicy.Policy.Fixed)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self.setFocusPolicy(Qt.FocusPolicy.StrongFocus)
        self.setMouseTracking(True)
        self._spec = self._find()
        self.setAccessibleName(self.title())
        self.setToolTip(f"{self.title()}: {self.dots()} of 4 colourfulness")

    def _find(self) -> dict | None:
        return ui_settings.find_theme(self.theme_id) if self.theme_id else None

    @property
    def spec(self) -> dict | None:
        return self._spec

    def title(self) -> str:
        return self._spec["name"] if self._spec else "Standard"

    def dots(self) -> int:
        return themes.colourfulness(self._spec) + 1

    def set_look(self, material: str, mode: str) -> None:
        self.material, self.mode = material, mode
        self.update()

    def set_selected(self, on: bool) -> None:
        if on != self.selected:
            self.selected = on
            self.update()

    def is_readable(self) -> bool:
        return themes.readable(self._spec, self.material, self.mode)

    def sizeHint(self) -> QSize:
        return QSize(132, CARD_H)

    def enterEvent(self, event):
        self._hover = True
        self.update()

    def leaveEvent(self, event):
        self._hover = False
        self.update()

    def mouseReleaseEvent(self, event):
        if event.button() == Qt.MouseButton.LeftButton and self.rect().contains(event.position().toPoint()):
            self.clicked.emit(self.theme_id)

    def keyPressEvent(self, event):
        if event.key() in (Qt.Key.Key_Space, Qt.Key.Key_Return, Qt.Key.Key_Enter):
            self.clicked.emit(self.theme_id)
        else:
            super().keyPressEvent(event)

    def _paint_body(self, p: QPainter, thumb: QRectF) -> None:
        pm = thumbnail(self.theme_id, self._spec, self.material, self.mode, QSize(int(thumb.width()), int(thumb.height())),
                       self.devicePixelRatioF())
        p.drawPixmap(thumb.topLeft(), pm)

    def paintEvent(self, event):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        r = QRectF(self.rect()).adjusted(1, 1, -1, -1)
        radius = style.RADIUS["menu"] + 2
        if self._hover and not self.selected:
            p.setPen(Qt.PenStyle.NoPen)
            c = QColor(style.TEXT)
            c.setAlphaF(style.STATE["hover"])
            p.setBrush(c)
            p.drawRoundedRect(r, radius, radius)
        thumb = QRectF(r.left() + 4, r.top() + 4, r.width() - 8, THUMB_H)
        self._paint_body(p, thumb)
        # name on the left, dots on the right
        p.setFont(style.font("label"))
        p.setPen(QColor(style.TEXT))
        text_y = thumb.bottom() + 4
        dots_w = self.dots() * 11
        name_rect = QRectF(thumb.left() + 2, text_y, thumb.width() - dots_w - 8, r.bottom() - text_y - 2)
        name = p.fontMetrics().elidedText(self.title(), Qt.TextElideMode.ElideRight, int(name_rect.width()))
        p.drawText(name_rect, int(Qt.AlignmentFlag.AlignVCenter | Qt.AlignmentFlag.AlignLeft), name)
        self._paint_dots(p, QRectF(thumb.right() - dots_w, text_y, dots_w, name_rect.height()))
        if self.selected or self.hasFocus():
            pen = QPen(QColor(style.ACCENT if self.selected else style.TEXT_2), 2.0 if self.selected else 1.0)
            p.setPen(pen)
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawRoundedRect(r.adjusted(1, 1, -1, -1), radius, radius)
        p.end()

    def _paint_dots(self, p: QPainter, rect: QRectF) -> None:
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(QColor(style.ACCENT_TEXT))
        for i in range(self.dots()):
            p.drawEllipse(QPointF(rect.right() - 4 - (self.dots() - 1 - i) * 11, rect.center().y()), 3.5, 3.5)


class MakeCard(ThemeCard):
    """The last card: opens Make your own."""

    def __init__(self, parent=None):
        super().__init__("", parent=parent)
        self.setAccessibleName("Make your own")
        self.setToolTip("Make your own: pick a colour and how colourful it feels")

    def title(self) -> str:
        return "Make your own"

    def dots(self) -> int:
        return 0

    def _find(self):
        return None

    def is_readable(self) -> bool:
        return True

    def _paint_body(self, p: QPainter, thumb: QRectF) -> None:
        p.setPen(QPen(QColor(style.OUTLINE), 1.5, Qt.PenStyle.DashLine))
        p.setBrush(Qt.BrushStyle.NoBrush)
        p.drawRoundedRect(thumb.adjusted(1, 1, -1, -1), style.RADIUS["menu"], style.RADIUS["menu"])
        c = thumb.center()
        p.setPen(QPen(QColor(style.ACCENT_TEXT), 2.5, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
        p.drawLine(QPointF(c.x() - 9, c.y()), QPointF(c.x() + 9, c.y()))
        p.drawLine(QPointF(c.x(), c.y() - 9), QPointF(c.x(), c.y() + 9))


# ---------------------------------------------------------------- the gallery
class AppearanceGallery(QWidget):
    """Material and Mode switches over a grid of theme cards (presets in order, then your own, then Make your own)."""

    def __init__(self, parent=None):
        super().__init__(parent)
        outer = QVBoxLayout(self)
        outer.setContentsMargins(0, 0, 0, 0)
        outer.setSpacing(10)
        self.material_seg = Segmented(list(MATERIAL_LABELS))
        self.mode_seg = Segmented(list(MODE_LABELS))
        for text, seg in (("Material", self.material_seg), ("Mode", self.mode_seg)):
            row = QHBoxLayout()
            lbl = label(text, "secondary")
            lbl.setFixedWidth(64)
            row.addWidget(lbl)
            row.addWidget(seg, stretch=1)
            outer.addLayout(row)
        if glass_spec.glass_values() is None:
            glass_btn = self.material_seg.buttons[1]
            glass_btn.setEnabled(False)
            glass_btn.setToolTip("styles.json is missing or damaged")
        self.material_seg.clicked.connect(lambda i: self.apply(material=themes.MATERIALS[i]))
        self.mode_seg.clicked.connect(lambda i: self.apply(mode=themes.FAMILIES[i]))
        self.grid = QGridLayout()
        self.grid.setHorizontalSpacing(style.GAP)
        self.grid.setVerticalSpacing(style.GAP)
        outer.addLayout(self.grid)
        self.edit_btn = QPushButton("Edit this theme...")
        self.edit_btn.setToolTip("Change the colour or the feel of your own theme, rename it or delete it")
        self.edit_btn.clicked.connect(self.edit_selected)
        edit_row = QHBoxLayout()
        edit_row.addWidget(self.edit_btn)
        edit_row.addStretch(1)
        outer.addLayout(edit_row)
        self.problem_lbl = label("", "caption", wrap=True)
        outer.addWidget(self.problem_lbl)
        self.problem_lbl.setVisible(False)
        self.cards: list[ThemeCard] = []
        self.make_card: MakeCard | None = None
        self.rebuild()

    # ---- state
    @staticmethod
    def current() -> tuple[str, str, str]:
        """The saved (material, mode, theme id); the standard colours ("") are the Slate card."""
        return ui_settings.load_style(), ui_settings.load_theme(), ui_settings.load_theme_id() or SLATE_ID

    def rebuild(self) -> None:
        """Make the cards again (after your own themes changed)."""
        for card in self.cards + ([self.make_card] if self.make_card else []):
            self.grid.removeWidget(card)
            card.setParent(None)
            card.deleteLater()
        material, mode, _ = self.current()
        ids = [p["id"] for p in themes.load_presets()]
        problems: list = []
        ids += [ui_settings.CUSTOM_PREFIX + n for n in sorted(ui_settings.load_custom_themes(problems))]
        self.problem_lbl.setText("Some saved themes could not be read and were skipped: " + ", ".join(problems[:5]))
        self.problem_lbl.setVisible(bool(problems))
        self.cards = [ThemeCard(i, material, mode) for i in ids]
        for card in self.cards:
            card.clicked.connect(lambda theme_id: self.apply(theme_id=theme_id))
        self.make_card = MakeCard()
        self.make_card.clicked.connect(lambda _id: self.open_make_your_own())
        for i, card in enumerate(self.cards + [self.make_card]):
            self.grid.addWidget(card, i // COLUMNS, i % COLUMNS)
        for c in range(COLUMNS):
            self.grid.setColumnStretch(c, 1)
        self.sync()

    def sync(self) -> None:
        """Show the saved choice: the segments, the selected card, which cards read in this material and mode."""
        material, mode, theme_id = self.current()
        self.material_seg.set_current(themes.MATERIALS.index(material))
        self.mode_seg.set_current(themes.FAMILIES.index(mode))
        for card in self.cards:
            card.set_look(material, mode)
            card.set_selected(card.theme_id == theme_id)
            card.setVisible(card.is_readable())
        self.edit_btn.setVisible(theme_id.startswith(ui_settings.CUSTOM_PREFIX))

    def visible_ids(self) -> list[str]:
        return [c.theme_id for c in self.cards if not c.isHidden()]

    # ---- the one way a choice is made: save it, apply it once
    def apply(self, material: str | None = None, mode: str | None = None, theme_id: str | None = None) -> None:
        cur_material, cur_mode, cur_id = self.current()
        material, mode = material or cur_material, mode or cur_mode
        theme_id = cur_id if theme_id is None else theme_id
        if (material, mode, theme_id) == (cur_material, cur_mode, cur_id):
            return
        if not themes.readable(ui_settings.find_theme(theme_id), material, mode):
            theme_id = SLATE_ID                                   # the chosen theme does not read in this look
        from . import loading
        spec = ui_settings.find_theme(theme_id)
        tname = (spec.get("name") if isinstance(spec, dict) else None) or theme_id.replace("custom:", "")
        busy = loading.BusyWindow(
            "Switching theme",
            f"Applying {tname} ({material}, {mode})…",
            parent=self.window(),
        )
        busy.show_now()
        try:
            saved = ui_settings.save_look(material, mode, theme_id)
            style.apply_look(QApplication.instance(), material, mode, theme_id)
            self.sync()
        finally:
            busy.finish()
        if not saved:
            QMessageBox.warning(self, "Appearance", "The look could not be saved: ui.json is busy or cannot be "
                                "written. It lasts until SquigMatch is closed.")

    # ---- Make your own
    def open_make_your_own(self, name: str | None = None) -> None:
        dlg = MakeYourOwn(self.window(), name)
        dlg.exec()
        self.rebuild()

    def edit_selected(self) -> None:
        theme_id = self.current()[2]
        if theme_id.startswith(ui_settings.CUSTOM_PREFIX):
            self.open_make_your_own(theme_id[len(ui_settings.CUSTOM_PREFIX):])


# ---------------------------------------------------------------- Make your own
class SeedWheel(QWidget):
    """20 curated colours as a ring of swatches. The middle shows the colour in use (an older theme's own colour too)."""

    picked = pyqtSignal(str)
    SIZE = 208
    RING = 78
    SWATCH = 28

    def __init__(self, seed: str, parent=None):
        super().__init__(parent)
        self.seed = seed.upper()
        self.setFixedSize(self.SIZE, self.SIZE)
        self.setFocusPolicy(Qt.FocusPolicy.StrongFocus)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self.setAccessibleName("Colour wheel")

    def centre_of(self, index: int) -> QPointF:
        angle = -math.pi / 2 + index * 2 * math.pi / len(SEEDS)
        return QPointF(self.SIZE / 2 + self.RING * math.cos(angle), self.SIZE / 2 + self.RING * math.sin(angle))

    def index(self) -> int:
        return SEEDS.index(self.seed) if self.seed in SEEDS else -1

    def set_seed(self, seed: str) -> None:
        self.seed = seed.upper()
        self.update()

    def pick(self, index: int) -> None:
        self.seed = SEEDS[index % len(SEEDS)]
        self.update()
        self.picked.emit(self.seed)

    def swatch_at(self, pos: QPointF) -> int:
        for i in range(len(SEEDS)):
            c = self.centre_of(i)
            if math.hypot(pos.x() - c.x(), pos.y() - c.y()) <= self.SWATCH / 2 + 3:
                return i
        return -1

    def mousePressEvent(self, event):
        i = self.swatch_at(event.position())
        if i >= 0:
            self.pick(i)

    def keyPressEvent(self, event):
        step = {Qt.Key.Key_Right: 1, Qt.Key.Key_Down: 1, Qt.Key.Key_Left: -1, Qt.Key.Key_Up: -1}.get(event.key())
        if step is None:
            super().keyPressEvent(event)
        else:
            self.pick((self.index() if self.index() >= 0 else 0) + step)

    def paintEvent(self, event):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        mid = QPointF(self.SIZE / 2, self.SIZE / 2)
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(QColor(self.seed))
        p.drawEllipse(mid, 26, 26)
        for i, colour in enumerate(SEEDS):
            c = self.centre_of(i)
            p.setBrush(QColor(colour))
            p.drawEllipse(c, self.SWATCH / 2, self.SWATCH / 2)
            if i == self.index():
                p.setBrush(Qt.BrushStyle.NoBrush)
                p.setPen(QPen(QColor(style.TEXT), 2.5))
                p.drawEllipse(c, self.SWATCH / 2 + 4, self.SWATCH / 2 + 4)
                p.setPen(Qt.PenStyle.NoPen)
        if self.hasFocus():
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.setPen(QPen(QColor(style.TEXT_2), 1.0, Qt.PenStyle.DotLine))
            p.drawEllipse(mid, self.RING + self.SWATCH / 2 + 7, self.RING + self.SWATCH / 2 + 7)
        p.end()


class MakeYourOwn(QDialog):
    """Pick a colour on the wheel, a feel, a name. The whole app shows it as you go; Cancel puts the look back.

    `name` is an existing custom theme to edit (Rename and Delete are offered), or None for a new one. An older custom
    theme keeps every field it has (a hex seed off the wheel, secondary, tertiary, contrast, true black) until a wheel
    colour is picked; the panel says "Custom colour kept" while that is so.
    """

    def __init__(self, parent=None, name: str | None = None):
        super().__init__(parent)
        self.setWindowTitle("Make your own")
        self.setMinimumWidth(380)
        self._orig_name = name
        self._material, self._mode, self._theme_id = ui_settings.load_style(), ui_settings.load_theme(), ui_settings.load_theme_id()
        self._finished = False
        orig = ui_settings.find_theme(ui_settings.CUSTOM_PREFIX + name) if name else None
        self._orig = dict(orig) if orig else None
        self._feel_touched = False
        if self._orig:
            self._base = {k: v for k, v in self._orig.items() if k != "name"}
            self.kept = not self._on_rails(self._orig)
            level = themes.colourfulness(self._orig)
            step = 3 if self._orig.get("variant") == "colourful" else min(level, 2)
            seed = self._orig["seed"]
        else:
            self._base = {"seed": DEFAULT_SEED, "contrast": "standard", "mode": "system", "trueBlack": False,
                          "variant": "standard"}
            self.kept, step, seed = False, 1, DEFAULT_SEED

        outer = QVBoxLayout(self)
        outer.setContentsMargins(20, 18, 20, 16)
        outer.setSpacing(10)
        outer.addWidget(label("Make your own", "title"))
        outer.addWidget(label("Pick a colour and how colourful it feels. The whole app shows it as you go.", "caption", wrap=True))
        self.wheel = SeedWheel(seed)
        self.wheel.picked.connect(self._on_colour)
        outer.addWidget(self.wheel, alignment=Qt.AlignmentFlag.AlignHCenter)
        self.kept_lbl = label("Custom colour kept", "caption")
        self.kept_lbl.setAlignment(Qt.AlignmentFlag.AlignHCenter)
        outer.addWidget(self.kept_lbl)
        self.kept_lbl.setVisible(self.kept)
        outer.addWidget(label("Feel", "secondary"))
        self.feel = Segmented(list(FEEL_LABELS))
        self.feel.set_current(step)
        self.feel.clicked.connect(self._on_feel)
        outer.addWidget(self.feel)
        outer.addWidget(label("Name", "secondary"))
        self.name_edit = QLineEdit(name or ui_settings.unique_custom_name("My theme"))
        self.name_edit.setMaxLength(40)
        outer.addWidget(self.name_edit)
        self.status = label("", "caption", wrap=True)
        outer.addWidget(self.status)
        row = QHBoxLayout()
        self.btn_delete = QPushButton("Delete")
        self.btn_rename = QPushButton("Rename")
        for b in (self.btn_delete, self.btn_rename):
            row.addWidget(b)
        row.addStretch(1)
        self.btn_cancel = QPushButton("Cancel")
        self.btn_save = QPushButton("Save")
        self.btn_save.setObjectName("primary")
        row.addWidget(self.btn_cancel)
        row.addWidget(self.btn_save)
        outer.addLayout(row)
        for b in (self.btn_delete, self.btn_rename):      # only now that they have the dialog as parent (a parentless
            b.setVisible(name is not None)                # widget made visible opens as its own window)
        self.btn_cancel.clicked.connect(self.reject)
        self.btn_save.clicked.connect(self.save)
        self.btn_delete.clicked.connect(self.delete)
        self.btn_rename.clicked.connect(self.rename)
        self._preview()

    # ---- the working theme
    @staticmethod
    def _on_rails(spec: dict) -> bool:
        """True when `spec` is what the panel itself makes: a wheel colour and nothing else to keep."""
        return (spec.get("seed") in SEEDS and "secondary" not in spec and "tertiary" not in spec
                and spec.get("contrast", "standard") == "standard" and not spec.get("trueBlack")
                and spec.get("mode", "system") == "system" and spec.get("variant", "standard") in ("standard", "colourful"))

    def current_spec(self) -> dict:
        """The theme as it stands (no name): the kept fields, the wheel colour and the feel."""
        spec = {k: v for k, v in self._base.items() if k != "colourfulness"}
        spec["seed"] = self.wheel.seed
        if self._feel_touched or not self._orig:
            spec["variant"], spec["colourfulness"] = FEEL[self.feel.current()]
        else:
            spec["colourfulness"] = themes.colourfulness(self._orig)
        return spec

    def _on_colour(self, seed: str) -> None:
        if self.kept:                                        # a wheel colour replaces what an older theme carried
            self._base = {"seed": seed, "contrast": "standard", "mode": "system", "trueBlack": False,
                          "variant": FEEL[self.feel.current()][0]}
            self._feel_touched = True
            self.kept = False
            self.kept_lbl.setVisible(False)
        self._base["seed"] = seed
        self._preview()

    def _on_feel(self, step: int) -> None:
        self.feel.set_current(step)
        self._feel_touched = True
        self._preview()

    def _preview(self) -> None:
        """Show the working theme in the whole app (one apply_look), and say if it can't be saved."""
        spec = self.current_spec()
        ui_settings.set_preview_theme(dict(spec, name="Preview"))
        style.apply_look(QApplication.instance(), self._material, self._mode, ui_settings.PREVIEW_ID)
        self.status.setText(self._problem(spec))

    @staticmethod
    def _problem(spec: dict) -> str:
        bad = failing_pairs(spec)
        if not bad:
            return ""
        return "This can't be saved: its text would be hard to read in " + ", ".join(bad) + "."

    def showEvent(self, event):  # noqa: N802 - Qt API
        super().showEvent(event)
        style.dark_title_bar(self)

    # ---- leaving
    def _restore(self) -> None:
        ui_settings.set_preview_theme(None)
        style.apply_look(QApplication.instance(), self._material, self._mode, self._theme_id)

    def reject(self) -> None:
        if not self._finished:
            self._finished = True
            self._restore()
        super().reject()

    def save(self) -> bool:
        spec = self.current_spec()
        problem = self._problem(spec)
        if problem:
            self.status.setText(problem)
            return False
        name = self.name_edit.text().strip()[:40].strip()
        if not name:
            self.status.setText("Give your theme a name.")
            return False
        if name in ui_settings.load_custom_themes() and name != self._orig_name:
            self.status.setText(f'A theme called "{name}" already exists. Pick another name.')
            return False
        problem = ui_settings.store_custom_theme(name, spec)
        if problem:
            self.status.setText(problem)
            return False
        if self._orig_name and name != self._orig_name:
            ui_settings.delete_custom_theme(self._orig_name)
        theme_id = ui_settings.CUSTOM_PREFIX + name
        ui_settings.save_theme_id(theme_id)
        ui_settings.set_preview_theme(None)
        self._finished = True
        style.apply_look(QApplication.instance(), self._material, self._mode, theme_id)
        self.accept()
        return True

    def rename(self) -> None:
        if not self._orig_name:
            return
        new, ok = QInputDialog.getText(self, "Rename theme", "Name", text=self._orig_name)
        new = new.strip()[:40].strip()
        if not ok or not new or new == self._orig_name:
            return
        problem = ui_settings.rename_custom_theme(self._orig_name, new)
        if problem:
            self.status.setText(problem)
            return
        if self._theme_id == ui_settings.CUSTOM_PREFIX + self._orig_name:
            self._theme_id = ui_settings.CUSTOM_PREFIX + new
        self._orig_name = new
        self.name_edit.setText(new)

    def delete(self) -> None:
        if not self._orig_name:
            return
        ask = QMessageBox.question(self, "Delete theme", f"Delete the theme {self._orig_name}? This can't be undone.",
                                   QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
                                   QMessageBox.StandardButton.No)
        if ask != QMessageBox.StandardButton.Yes:
            return
        ui_settings.delete_custom_theme(self._orig_name)
        if self._theme_id == ui_settings.CUSTOM_PREFIX + self._orig_name:
            self._theme_id = ""
        self._orig_name = None
        self.reject()
