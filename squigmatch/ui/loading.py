"""Start-up: the loading window shown while the app loads, and the splash image the exe shows before Python runs.

The single-file exe first unpacks itself (a couple of seconds before Python runs). PyInstaller's splash covers
that with `splash_image()`: just the app icon, large, in the middle of the screen. As soon as Qt is up,
LoadingWindow opens with the icon at exactly the same size and place, so the hand-over can't be seen; then the
icon glides up and shrinks into the header while the card, the progress bar and the checklist fade in around it.
Each checklist line fades in and gets a tick as that part loads. When everything is ready the main window opens
underneath and the loading window fades away.
"""
from __future__ import annotations

import threading
import time

from PyQt6.QtCore import QEasingCurve, QPointF, QPropertyAnimation, QRectF, Qt, QTimer, QVariantAnimation
from PyQt6.QtGui import QBrush, QColor, QFont, QGuiApplication, QImage, QLinearGradient, QPainter, QPainterPath, QPen, QRadialGradient
from PyQt6.QtWidgets import QApplication, QGraphicsOpacityEffect, QHBoxLayout, QLabel, QVBoxLayout, QWidget

def _glass_ink(c: dict, a: float) -> QColor:
    """The Glass track / ring colour: white on the dark window, INK-like on the light one, at alpha `a`."""
    col = QColor(c["text"] if c["light"] else "#FFFFFF")
    col.setAlphaF(a)
    return col


WIDTH, HEIGHT = 520, 450
SPLASH_ICON = 256          # the splash icon's size in screen pixels (the exe is DPI-aware, so 1:1)
ICON_END = 96              # the icon's size in the finished header (logical px)
ICON_END_TOP = 28
INTRO_MS = 520
STEPS = (
    ("start", "Starting up"),
    ("engine", "Loading the maths and audio engine"),
    ("settings", "Reading your settings and devices"),
    ("workspaces", "Building the IEM and headphone tabs"),
    ("editor", "Setting up the EQ editor and Device EQ"),
    ("index", "Loading the IEM database"),
)


def _from_palette(p: dict, light: bool) -> dict:
    """The loader's colours from a style palette (Material roles): the card is the window colour, the ticks and the
    bar are the primary role, the done tick's mark is the colour on it."""
    return {"bg": p["BG"], "edge": p["CARD_BORDER"], "text": p["TEXT"], "text2": p["TEXT_2"], "text3": p["TEXT_3"],
            "track": p["FILL_HOVER"], "accent": p["ACCENT"], "done": p["ACCENT"], "tick": p["ON_ACCENT"],
            "light": light}


def _default_colours(family: str) -> dict:
    """The loader's colours for a built-in family ("dark", "black" or "light"): Android's default scheme through the
    shared mapper, from the Qt-free themes module (style.py is not needed to paint the loader)."""
    from . import themes
    fam = family if family in ("dark", "black", "light") else "dark"
    return _from_palette(themes.roles_to_palette(themes.default_roles(fam), fam, themes.default_chart(fam == "light")),
                         fam == "light")


_FONT = "font-family: 'Segoe UI'; background: transparent;"


def peek_style() -> str:
    """The saved style ("current" or "glass"), read straight from ui.json like peek_theme. Anything unreadable or
    unknown is "current". The loading window decides once, from this, and never asks the style module later (the
    style is only applied when the main window is built, after this window has played its intro)."""
    import json
    import os
    from pathlib import Path
    home = Path(os.environ.get("SQUIGMATCH_HOME", Path.home() / ".squigmatch"))
    try:
        value = json.loads((home / "ui.json").read_text(encoding="utf-8")).get("style")
    except (OSError, ValueError, AttributeError):
        return "current"
    return "glass" if value == "glass" else "current"


def peek_theme() -> str | None:
    """The saved theme name, read straight from ui.json. ui_settings would give the same answer, but importing it
    loads squig and scipy (over a second), and the loading window has to appear before all that."""
    import json
    import os
    from pathlib import Path
    home = Path(os.environ.get("SQUIGMATCH_HOME", Path.home() / ".squigmatch"))
    try:
        theme = json.loads((home / "ui.json").read_text(encoding="utf-8")).get("theme")
    except (OSError, ValueError, AttributeError):
        return None
    return theme if isinstance(theme, str) else None


def peek_colour_theme() -> tuple[str, dict, int] | None:
    """The saved colour theme ("theme_id" in ui.json) as (family, Windows palette, colourfulness), built the way
    ui_settings.active_theme() builds it but from the raw files: themes.py and style.py are Qt-free and light,
    whereas ui_settings would load squig and scipy. None when there is no colour theme (none chosen, the legacy
    Default, an unknown id) or anything cannot be read: the loader then uses the plain family palette."""
    import json
    import os
    from pathlib import Path
    try:
        from . import style, themes
        home = Path(os.environ.get("SQUIGMATCH_HOME", Path.home() / ".squigmatch"))
        data = json.loads((home / "ui.json").read_text(encoding="utf-8"))
        theme_id = data.get("theme_id")
        if not isinstance(theme_id, str) or not theme_id:
            return None
        family = data.get("theme") if data.get("theme") in style.THEMES else style.DEFAULT_THEME
        if theme_id.startswith("custom:"):
            name = theme_id[len("custom:"):]
            custom = data.get("custom_themes")
            item = custom.get(name) if isinstance(custom, dict) else None
            spec = themes.clean_spec(dict(item, name=name)) if isinstance(item, dict) else None
        else:
            spec = next((p for p in themes.load_presets() if p["id"] == theme_id), None)
        if spec is None or spec.get("legacy"):
            return None
        drawn = themes.resolve_family(spec, family)
        return drawn, themes.to_windows_palette(spec, drawn, style.PALETTES[drawn]), themes.colourfulness(spec)
    except Exception:  # noqa: BLE001 - the loader must never fail on a damaged settings file
        return None


def _colours(theme: str | None, colour_theme: tuple[str, dict] | None = None) -> dict:
    """The card's colours: the peeked colour theme's palette (its family decides light or dark), otherwise the
    built-in family's defaults."""
    if colour_theme:
        return _from_palette(colour_theme[1], colour_theme[0] == "light")
    return _default_colours(theme)


def splash_image(_version: str = "") -> QImage:
    """The picture PyInstaller's splash shows while the exe unpacks: the app icon at SPLASH_ICON pixels.

    The Windows splash keys out one colour for transparency (no soft edges: half-transparent pixels would show a
    magenta fringe), so the icon's edge pixels are made fully opaque or fully clear."""
    from .icon import render
    img = render(SPLASH_ICON).convertToFormat(QImage.Format.Format_ARGB32)
    for y in range(img.height()):
        for x in range(img.width()):
            c = img.pixelColor(x, y)
            a = c.alpha()
            if 0 < a < 255:
                if a >= 128:
                    c.setAlpha(255)
                    img.setPixelColor(x, y, c)
                else:
                    img.setPixelColor(x, y, QColor(0, 0, 0, 0))
    return img


def _lerp(a: float, b: float, t: float) -> float:
    return a + (b - a) * t


class _Bar(QWidget):
    """A thin progress bar that eases towards its value."""

    def __init__(self, c: dict, glass: bool = False, parent=None):
        super().__init__(parent)
        self.c = c
        self.glass = glass
        self._value = 0.0
        self._target = 0.0
        self.setFixedHeight(4)
        self._timer = QTimer(self)
        self._timer.setInterval(16)
        self._timer.timeout.connect(self._tick)

    def set_target(self, v: float) -> None:
        self._target = max(0.0, min(1.0, v))
        self._timer.start()

    def _tick(self):
        self._value += (self._target - self._value) * 0.25
        if abs(self._target - self._value) < 0.002:
            self._value = self._target
            self._timer.stop()
        self.update()

    def paintEvent(self, _ev):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        p.setPen(Qt.PenStyle.NoPen)
        if self.glass:
            self._paint_glass(p)
        else:
            self._paint_current(p)
        p.end()

    def _paint_glass(self, p) -> None:
        p.setBrush(_glass_ink(self.c, 0.25))
        p.drawRoundedRect(QRectF(self.rect()), 2, 2)
        p.setBrush(QColor(self.c["accent"]))
        p.drawRoundedRect(QRectF(0, 0, self.width() * self._value, self.height()), 2, 2)

    def _paint_current(self, p) -> None:
        p.setBrush(QColor(self.c["track"]))
        p.drawRoundedRect(QRectF(self.rect()), 2, 2)
        p.setBrush(QColor(self.c["accent"]))
        p.drawRoundedRect(QRectF(0, 0, self.width() * self._value, self.height()), 2, 2)


class _Mark(QWidget):
    """The checklist bullet: a hollow ring while waiting, an accent dot while running, a tick when done."""

    def __init__(self, c: dict, glass: bool = False, parent=None):
        super().__init__(parent)
        self.c = c
        self.glass = glass
        self.state = "wait"
        self.setFixedSize(16, 16)

    def set_state(self, state: str) -> None:
        self.state = state
        self.update()

    def paintEvent(self, _ev):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        if self.glass:
            self._paint_glass(p)
        else:
            self._paint_current(p)
        p.end()

    def _paint_glass(self, p) -> None:
        """The bullet as a glass bead: the done tick on a translucent green bead with a rim, a ring with a dot
        while running, a faint ring while waiting."""
        centre = QPointF(8, 8)
        if self.state == "done":
            done = QColor(self.c["done"])
            done.setAlphaF(0.80)
            p.setPen(QPen(_glass_ink(self.c, 0.55), 1.0))
            p.setBrush(done)
            p.drawEllipse(centre, 6.8, 6.8)
            pen = QPen(QColor(self.c["tick"]), 1.8)
            pen.setCapStyle(Qt.PenCapStyle.RoundCap)
            pen.setJoinStyle(Qt.PenJoinStyle.RoundJoin)
            p.setPen(pen)
            p.drawPolyline([QPointF(4.6, 8.2), QPointF(7.1, 10.6), QPointF(11.4, 5.6)])
        elif self.state == "run":
            halo = QColor(self.c["accent"])
            halo.setAlphaF(0.28)
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(halo)
            p.drawEllipse(centre, 7.6, 7.6)
            p.setPen(QPen(QColor(self.c["accent"]), 1.6))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawEllipse(centre, 6.0, 6.0)
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor(self.c["accent"]))
            p.drawEllipse(centre, 3, 3)
        else:
            p.setPen(QPen(_glass_ink(self.c, 0.40), 1.2))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawEllipse(centre, 6.2, 6.2)

    def _paint_current(self, p) -> None:
        centre = QPointF(8, 8)
        if self.state == "done":
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor(self.c["done"]))
            p.drawEllipse(centre, 7, 7)
            pen = QPen(QColor(self.c["tick"]), 1.8)
            pen.setCapStyle(Qt.PenCapStyle.RoundCap)
            pen.setJoinStyle(Qt.PenJoinStyle.RoundJoin)
            p.setPen(pen)
            p.drawPolyline([QPointF(4.6, 8.2), QPointF(7.1, 10.6), QPointF(11.4, 5.6)])
        elif self.state == "run":
            p.setPen(QPen(QColor(self.c["accent"]), 1.6))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawEllipse(centre, 6.2, 6.2)
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor(self.c["accent"]))
            p.drawEllipse(centre, 3, 3)
        else:
            p.setPen(QPen(QColor(self.c["text3"]), 1.2))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawEllipse(centre, 6.2, 6.2)


class LoadingWindow(QWidget):
    """The start-up window: the icon (from splash size into the header), name and version, progress bar, status
    line and the checklist (see STEPS).

    begin(key) marks a step as running (its line fades in), done(key) ticks it. Work that would hold the thread
    (the big imports) goes through run(fn), which runs it on a worker thread while the window keeps animating."""

    def __init__(self, version: str, theme: str | None = None, style_name: str = "current",
                 colour_theme: tuple[str, dict, int] | None = None):
        super().__init__(None, Qt.WindowType.FramelessWindowHint | Qt.WindowType.WindowStaysOnTopHint
                         | Qt.WindowType.SplashScreen)
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground, True)
        self.setFixedSize(WIDTH, HEIGHT)
        self.setWindowTitle("SquigMatch")
        # colour_theme = peek_colour_theme(): (family, palette) of the saved colour theme; its family picks the card
        self.c = _colours(theme, colour_theme)
        # Glass is decided here, once, from the peeked style and theme; the window never asks the style module later
        self._glass_values = None
        self._palette = None
        self._level = colour_theme[2] if colour_theme and len(colour_theme) > 2 else 1   # colourfulness: caps the wash
        if style_name == "glass":
            from . import glass_spec, style
            self._glass_values = glass_spec.glass_values()
            if self._glass_values is not None:
                self._palette = colour_theme[1] if colour_theme else style.palette(
                    theme if theme in style.THEMES else style.DEFAULT_THEME)
        glass = self._glass_values is not None
        self.version = version
        self._anims: list = []
        self._t = 0.0                      # intro progress: 0 = just the splash icon, 1 = the full card
        from .icon import render
        self._icon = render(512)           # drawn scaled down, so it stays sharp at every size and DPI
        self.content = QWidget(self)
        v = QVBoxLayout(self.content)
        v.setContentsMargins(36, 0, 36, 0)
        v.setSpacing(0)
        self.bar = _Bar(self.c, glass, self.content)
        v.addWidget(self.bar)
        v.addSpacing(12)
        self.status = QLabel("Starting…", self.content)
        self.status.setStyleSheet(f"color: {self.c['text2']}; font-size: 10pt; {_FONT}")
        v.addWidget(self.status)
        v.addSpacing(10)
        self.rows: dict[str, tuple[QWidget, _Mark, QLabel, QGraphicsOpacityEffect]] = {}
        for key, text in STEPS:
            row = QWidget(self.content)
            h = QHBoxLayout(row)
            h.setContentsMargins(0, 3, 0, 3)
            h.setSpacing(10)
            mark = _Mark(self.c, glass, row)
            h.addWidget(mark)
            lbl = QLabel(text, row)
            lbl.setStyleSheet(f"color: {self.c['text3']}; font-size: 9.5pt; {_FONT}")
            h.addWidget(lbl, stretch=1)
            fx = QGraphicsOpacityEffect(row)
            fx.setOpacity(0.0)
            row.setGraphicsEffect(fx)
            v.addWidget(row)
            self.rows[key] = (row, mark, lbl, fx)
        v.addStretch(1)
        top = ICON_END_TOP + ICON_END + 76
        self.content.setGeometry(0, top, WIDTH, HEIGHT - top - 16)
        self._content_fx = QGraphicsOpacityEffect(self.content)
        self._content_fx.setOpacity(0.0)
        self.content.setGraphicsEffect(self._content_fx)
        self._done: set[str] = set()

    # ---- the intro: splash icon -> full card
    def _start_icon_size(self) -> float:
        """The splash icon's size in this window's (logical) pixels: SPLASH_ICON screen pixels."""
        screen = self.screen() or QGuiApplication.primaryScreen()
        dpr = screen.devicePixelRatio() if screen is not None else 1.0
        return SPLASH_ICON / max(dpr, 0.5)

    def _set_t(self, t) -> None:
        self._t = float(t)
        if self._content_fx is not None:
            if self._t >= 1.0:   # done: drop it, so the checklist lines' own fades aren't nested inside it
                self.content.setGraphicsEffect(None)
                self._content_fx = None
            else:
                self._content_fx.setOpacity(max(0.0, min(1.0, (self._t - 0.6) / 0.4)))
        self.update()

    def intro(self) -> None:
        """Start the icon's glide into the header. Returns at once; pump() or run() let it play."""
        a = QVariantAnimation(self)
        a.setStartValue(0.0)
        a.setEndValue(1.0)
        a.setDuration(INTRO_MS)
        a.setEasingCurve(QEasingCurve.Type.InOutCubic)
        a.valueChanged.connect(self._set_t)
        a.start()
        self._anims.append(a)

    def paintEvent(self, _ev):
        t, c = self._t, self.c
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        p.setRenderHint(QPainter.RenderHint.SmoothPixmapTransform)
        card = max(0.0, min(1.0, t * 1.4))
        if card > 0:
            p.setOpacity(card)
            if self._glass_values is not None:
                self._paint_glass_card(p)
            else:
                self._paint_current_card(p)
            p.setOpacity(1.0)
        size = _lerp(self._start_icon_size(), ICON_END, t)
        cy = _lerp(HEIGHT / 2, ICON_END_TOP + ICON_END / 2, t)
        p.drawImage(QRectF(WIDTH / 2 - size / 2, cy - size / 2, size, size), self._icon)
        text = max(0.0, min(1.0, (t - 0.7) / 0.3))   # once the icon has mostly cleared the title's place
        if text > 0:
            p.setOpacity(text)
            base = ICON_END_TOP + ICON_END + 10
            f = QFont("Segoe UI", 20)
            f.setWeight(QFont.Weight.DemiBold)
            p.setFont(f)
            p.setPen(QColor(c["text"]))
            p.drawText(QRectF(0, base, WIDTH, 34), Qt.AlignmentFlag.AlignCenter, "SquigMatch")
            p.setFont(QFont("Segoe UI", 10))
            p.setPen(QColor(c["text3"]))
            p.drawText(QRectF(0, base + 34, WIDTH, 20), Qt.AlignmentFlag.AlignCenter, self.version)
        p.end()

    def _paint_current_card(self, p) -> None:
        c = self.c
        p.setPen(QPen(QColor(c["edge"]), 1.0))
        p.setBrush(QColor(c["bg"]))
        p.drawRoundedRect(QRectF(0.5, 0.5, WIDTH - 1, HEIGHT - 1), 18, 18)

    def _paint_glass_card(self, p) -> None:
        """The card as a glass panel: the window colour with the soft backdrop blobs inside it (this window sits
        on the desktop, not on a backdrop, so it carries its own), a glass edge and a bright top edge."""
        from . import glass_paint, style
        values, pal = self._glass_values, self._palette
        bd = values["backdrop"]
        # the same peak the window's backdrop uses for this palette, scaled to the loader card (the middle stop)
        tint_alpha = style.backdrop_peak_alpha_for(pal, self._level) * float(bd["stops"][1]) / float(bd["stops"][0])
        body = QRectF(0.5, 0.5, WIDTH - 1, HEIGHT - 1)
        r = float(values["radius_px"])
        clip = QPainterPath()
        clip.addRoundedRect(body, r, r)
        p.save()
        p.setClipPath(clip)
        p.fillRect(body, QColor(self.c["bg"]))
        p.setPen(Qt.PenStyle.NoPen)
        reach = max(WIDTH, HEIGHT)
        for name, fx, fy, fr in bd["blobs"]:
            centre = QPointF(fx * WIDTH, fy * HEIGHT)
            rad = fr * reach * 0.8
            g = QRadialGradient(centre, rad)
            tint = QColor(pal[glass_paint.blob_colour_key(name)])
            tint.setAlphaF(tint_alpha)
            g.setColorAt(0.0, tint)
            tint.setAlpha(0)
            g.setColorAt(1.0, tint)
            p.setBrush(g)
            p.drawEllipse(centre, rad, rad)
        p.restore()
        edge = _glass_ink(self.c, float(values["edge_alpha"]))
        p.setBrush(Qt.BrushStyle.NoBrush)
        p.setPen(QPen(edge, 1.0))
        p.drawRoundedRect(body, r, r)
        top = QColor("#FFFFFF")
        top.setAlphaF(float(values["top_highlight_alpha"]))
        g = QLinearGradient(body.topLeft(), QPointF(body.left(), body.top() + 2 * r))
        g.setColorAt(0.0, top)
        top.setAlpha(0)
        g.setColorAt(1.0, top)
        p.setPen(QPen(QBrush(g), 1.0))
        p.drawRoundedRect(body, r, r)

    def centre_on_screen(self) -> None:
        """The window's centre on the screen's centre: where the splash put the icon."""
        screen = QGuiApplication.primaryScreen()
        if screen is not None:
            g = screen.geometry()
            self.move(g.center().x() - WIDTH // 2, g.center().y() - HEIGHT // 2)

    # ---- steps
    def _fade(self, target, prop: bytes, end: float, ms: int) -> None:
        a = QPropertyAnimation(target, prop, self)
        a.setDuration(ms)
        a.setEndValue(end)
        a.setEasingCurve(QEasingCurve.Type.OutCubic)
        a.start()
        self._anims.append(a)

    def begin(self, key: str, status: str | None = None) -> None:
        _row, mark, lbl, fx = self.rows[key]
        mark.set_state("run")
        lbl.setStyleSheet(f"color: {self.c['text']}; font-size: 9.5pt; {_FONT}")
        self._fade(fx, b"opacity", 1.0, 220)
        self.status.setText(status or dict(STEPS)[key] + "…")
        self.pump()

    def done(self, key: str) -> None:
        if key in self._done:
            return
        self._done.add(key)
        _row, mark, lbl, fx = self.rows[key]
        fx.setOpacity(1.0)
        mark.set_state("done")
        lbl.setStyleSheet(f"color: {self.c['text2']}; font-size: 9.5pt; {_FONT}")
        self.bar.set_target(len(self._done) / len(STEPS))
        self.pump()

    def step(self, key: str) -> None:
        """Finish the steps before `key` and begin it: what MainWindow's progress callback calls."""
        keys = [k for k, _ in STEPS]
        for k in keys[:keys.index(key)]:
            self.done(k)
        self.begin(key)

    def run(self, fn) -> None:
        """Run `fn` on a worker thread while this window keeps painting and animating; re-raise its error here.
        Only for work that touches no widgets (imports, file reading)."""
        box: dict = {}

        def work():
            try:
                fn()
            except BaseException as e:  # noqa: BLE001 - handed back to the GUI thread below
                box["error"] = e
        th = threading.Thread(target=work, name="loading", daemon=True)
        th.start()
        while th.is_alive():
            self.pump(15)
        if "error" in box:
            raise box["error"]

    @staticmethod
    def pump(ms: int = 30) -> None:
        """Let Qt paint and run the animations for a moment (the loading work runs on this thread)."""
        app = QApplication.instance()
        end = time.monotonic() + ms / 1000.0
        while True:
            app.processEvents()
            if time.monotonic() >= end:
                break
            time.sleep(0.005)

    def wait_intro(self) -> None:
        while self._t < 1.0 and any(a.state() == a.State.Running for a in self._anims):
            self.pump(15)

    def finish(self, main_window, fade_ms: int = 260) -> None:
        """Tick everything, show the main window underneath and fade this one out on top of it. (The main window
        itself isn't faded: a window with an opacity becomes a layered window on Windows, which costs smoothness.)"""
        self.wait_intro()
        for k, _ in STEPS:
            self.done(k)
        self.status.setText("Ready")
        self.pump(120)
        main_window.show()
        main_window.activateWindow()
        self.raise_()
        self._fade(self, b"windowOpacity", 0.0, fade_ms)
        QTimer.singleShot(fade_ms + 40, self.close)


class _BusyBar(QWidget):
    """Compact animated indeterminate progress bar for BusyWindow."""

    def __init__(self, accent: str, track: str, parent=None):
        super().__init__(parent)
        self._accent = QColor(accent)
        self._track = QColor(track)
        self._phase = 0.0
        self.setFixedHeight(4)

    def advance(self) -> None:
        self._phase = (self._phase + 0.035) % 1.0
        self.update()

    def paintEvent(self, _e):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        w, h = float(self.width()), float(self.height())
        r = h / 2.0
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(self._track)
        p.drawRoundedRect(QRectF(0, 0, w, h), r, r)
        seg = max(48.0, w * 0.36)
        x = (w + seg) * self._phase - seg
        x0, x1 = max(0.0, x), min(w, x + seg)
        if x1 > x0:
            p.setBrush(self._accent)
            p.drawRoundedRect(QRectF(x0, 0, x1 - x0, h), r, r)


class BusyWindow(QWidget):
    """Small floating info card shown while pulling data off a device or switching themes.

    Frameless, theme-aware, non-blocking, and safe in headless/offscreen tests (only displays when
    its parent window is visible). Call `set_message()` to update progress text and `finish()` to close.
    """

    def __init__(self, title: str, message: str = "", parent: QWidget | None = None):
        flags = (Qt.WindowType.Tool | Qt.WindowType.FramelessWindowHint
                 | Qt.WindowType.WindowDoesNotAcceptFocus)
        super().__init__(parent, flags)
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground, True)
        self.setAttribute(Qt.WidgetAttribute.WA_ShowWithoutActivating, True)
        self.setFixedSize(344, 96)
        self._parent_win = parent.window() if parent is not None else None
        self._closed = False
        from . import style
        self._bg = QColor(style.CARD)
        if style.is_glass():
            self._bg.setAlpha(232)
        self._border = QColor(style.CARD_BORDER)
        self._accent = style.ACCENT
        self._track = style.FILL
        v = QVBoxLayout(self)
        v.setContentsMargins(20, 16, 20, 16)
        v.setSpacing(6)
        self.title_lbl = QLabel(title, self)
        self.title_lbl.setStyleSheet(f"color: {style.TEXT}; font-size: 10.5pt; font-weight: 600; {_FONT}")
        self.msg_lbl = QLabel(message, self)
        self.msg_lbl.setStyleSheet(f"color: {style.TEXT_2}; font-size: 9pt; {_FONT}")
        self.msg_lbl.setWordWrap(False)
        self.bar = _BusyBar(self._accent, self._track, self)
        v.addWidget(self.title_lbl)
        v.addWidget(self.msg_lbl)
        v.addSpacing(2)
        v.addWidget(self.bar)
        self._timer = QTimer(self)
        self._timer.setInterval(24)
        self._timer.timeout.connect(self.bar.advance)

    def _center_over_parent(self) -> None:
        if self._parent_win is not None and self._parent_win.isVisible():
            geo = self._parent_win.frameGeometry()
            x = geo.x() + (geo.width() - self.width()) // 2
            y = geo.y() + (geo.height() - self.height()) // 2
            self.move(x, y)

    def show_now(self) -> None:
        """Show the card (if parent is visible) and flush one paint so it appears immediately."""
        if self._closed:
            return
        if self._parent_win is not None and not self._parent_win.isVisible():
            return
        self._center_over_parent()
        self.show()
        self.raise_()
        if not self._timer.isActive():
            self._timer.start()
        app = QApplication.instance()
        if app is not None:
            app.processEvents()

    def set_message(self, text: str) -> None:
        if self._closed:
            return
        self.msg_lbl.setText(str(text or ""))
        if self.isVisible():
            self.msg_lbl.repaint()

    def finish(self) -> None:
        if self._closed:
            return
        self._closed = True
        self._timer.stop()
        self.hide()
        self.close()
        self.deleteLater()

    def paintEvent(self, _e):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        rect = QRectF(1.5, 1.5, self.width() - 3.0, self.height() - 3.0)
        p.setPen(QPen(self._border, 1.2))
        p.setBrush(self._bg)
        p.drawRoundedRect(rect, 14.0, 14.0)
