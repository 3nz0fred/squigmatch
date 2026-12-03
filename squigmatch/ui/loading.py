"""Start-up: the loading window shown while the app loads, and the splash image the exe shows before Python runs.

The single-file exe first unpacks itself (a couple of seconds with no window). PyInstaller's splash covers that
with `splash_image()`, drawn here so it matches. As soon as Qt is up, LoadingWindow takes its place at the same
size and position: a progress bar and a short checklist whose lines fade in and get a tick as each part loads.
When everything is ready the main window opens underneath it and it fades away.
"""
from __future__ import annotations

import time

from PyQt6.QtCore import QEasingCurve, QPointF, QPropertyAnimation, QRectF, Qt, QTimer
from PyQt6.QtGui import QColor, QFont, QGuiApplication, QImage, QPainter, QPen
from PyQt6.QtWidgets import QApplication, QGraphicsOpacityEffect, QHBoxLayout, QLabel, QVBoxLayout, QWidget

WIDTH, HEIGHT = 520, 340
STEPS = (
    ("start", "Starting up"),
    ("engine", "Loading the maths and audio engine"),
    ("settings", "Reading your settings and devices"),
    ("workspaces", "Building the IEM and headphone tabs"),
    ("editor", "Setting up the EQ editor and Device EQ"),
    ("index", "Loading the IEM database"),
)
DARK = {"bg": "#1C1C1E", "edge": "#38383A", "text": "#F5F5F7", "text2": "#AEAEB2", "text3": "#7C7C80",
        "track": "#3A3A3C", "accent": "#0A84FF", "done": "#30D158"}
LIGHT = {"bg": "#FFFFFF", "edge": "#D1D1D6", "text": "#1D1D1F", "text2": "#6E6E73", "text3": "#8E8E93",
         "track": "#E5E5EA", "accent": "#007AFF", "done": "#34C759"}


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


def _colours(theme: str | None) -> dict:
    return LIGHT if theme == "light" else DARK


def _paint_header(p: QPainter, c: dict, version: str, subtitle: str) -> None:
    """The part shared by the splash image and the loading window: card, icon, name, version."""
    from .icon import render
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    p.setPen(QPen(QColor(c["edge"]), 1.0))
    p.setBrush(QColor(c["bg"]))
    p.drawRoundedRect(QRectF(0.5, 0.5, WIDTH - 1, HEIGHT - 1), 18, 18)
    p.drawImage(QRectF(32, 30, 64, 64), render(128))
    f = QFont("Segoe UI", 20)
    f.setWeight(QFont.Weight.DemiBold)
    p.setFont(f)
    p.setPen(QColor(c["text"]))
    p.drawText(QRectF(112, 32, WIDTH - 140, 34), Qt.AlignmentFlag.AlignLeft | Qt.AlignmentFlag.AlignVCenter,
               "SquigMatch")
    p.setFont(QFont("Segoe UI", 10))
    p.setPen(QColor(c["text3"]))
    p.drawText(QRectF(112, 66, WIDTH - 140, 22), Qt.AlignmentFlag.AlignLeft | Qt.AlignmentFlag.AlignVCenter,
               f"{version}  ·  {subtitle}")


def splash_image(version: str) -> QImage:
    """The picture PyInstaller's splash shows while the exe unpacks: the loading window's header, 'Unpacking…'.
    The splash can't follow the theme (it is drawn at build time), so it uses the dark look."""
    c = DARK
    img = QImage(WIDTH, HEIGHT, QImage.Format.Format_ARGB32)
    img.fill(Qt.GlobalColor.transparent)
    p = QPainter(img)
    _paint_header(p, c, version, "Starting")
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QColor(c["track"]))
    p.drawRoundedRect(QRectF(32, 118, WIDTH - 64, 4), 2, 2)
    p.setFont(QFont("Segoe UI", 10))
    p.setPen(QColor(c["text2"]))
    p.drawText(QRectF(32, 136, WIDTH - 64, 22), Qt.AlignmentFlag.AlignLeft | Qt.AlignmentFlag.AlignVCenter,
               "Unpacking…")
    p.end()
    return img


class _Bar(QWidget):
    """A thin progress bar that eases towards its value."""

    def __init__(self, c: dict):
        super().__init__()
        self.c = c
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
        p.setBrush(QColor(self.c["track"]))
        p.drawRoundedRect(QRectF(self.rect()), 2, 2)
        p.setBrush(QColor(self.c["accent"]))
        p.drawRoundedRect(QRectF(0, 0, self.width() * self._value, self.height()), 2, 2)
        p.end()


class _Mark(QWidget):
    """The checklist bullet: a hollow ring while waiting, an accent dot while running, a tick when done."""

    def __init__(self, c: dict):
        super().__init__()
        self.c = c
        self.state = "wait"
        self.setFixedSize(16, 16)

    def set_state(self, state: str) -> None:
        self.state = state
        self.update()

    def paintEvent(self, _ev):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        centre = QPointF(8, 8)
        if self.state == "done":
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor(self.c["done"]))
            p.drawEllipse(centre, 7, 7)
            pen = QPen(QColor("#FFFFFF"), 1.8)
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
        p.end()


class LoadingWindow(QWidget):
    """The start-up window: header, progress bar, a status line and the checklist (see STEPS).

    begin(key) marks a step as running (its line fades in), done(key) ticks it. Between steps the caller's code
    runs on this thread, so `pump()` gives Qt a moment to paint and animate."""

    def __init__(self, version: str, theme: str | None = None):
        super().__init__(None, Qt.WindowType.FramelessWindowHint | Qt.WindowType.WindowStaysOnTopHint
                         | Qt.WindowType.SplashScreen)
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground, True)
        self.setFixedSize(WIDTH, HEIGHT)
        self.setWindowTitle("SquigMatch")
        self.c = _colours(theme)
        self.version = version
        self._anims: list = []
        v = QVBoxLayout(self)
        v.setContentsMargins(32, 118, 32, 26)
        v.setSpacing(0)
        self.bar = _Bar(self.c)
        v.addWidget(self.bar)
        v.addSpacing(12)
        self.status = QLabel("Starting…")
        self.status.setStyleSheet(f"color: {self.c['text2']}; font-family: 'Segoe UI'; font-size: 10pt; background: transparent;")
        v.addWidget(self.status)
        v.addSpacing(10)
        self.rows: dict[str, tuple[QWidget, _Mark, QLabel, QGraphicsOpacityEffect]] = {}
        for key, text in STEPS:
            row = QWidget()
            h = QHBoxLayout(row)
            h.setContentsMargins(0, 3, 0, 3)
            h.setSpacing(10)
            mark = _Mark(self.c)
            h.addWidget(mark)
            lbl = QLabel(text)
            lbl.setStyleSheet(f"color: {self.c['text3']}; font-family: 'Segoe UI'; font-size: 9.5pt; background: transparent;")
            h.addWidget(lbl, stretch=1)
            fx = QGraphicsOpacityEffect(row)
            fx.setOpacity(0.0)
            row.setGraphicsEffect(fx)
            v.addWidget(row)
            self.rows[key] = (row, mark, lbl, fx)
        v.addStretch(1)
        self._done: set[str] = set()

    def paintEvent(self, _ev):
        p = QPainter(self)
        _paint_header(p, self.c, self.version, "Starting")
        p.end()

    def centre_on_screen(self) -> None:
        screen = QGuiApplication.primaryScreen()
        if screen is not None:
            g = screen.availableGeometry()
            self.move(g.center().x() - WIDTH // 2, g.center().y() - HEIGHT // 2)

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
        lbl.setStyleSheet(f"color: {self.c['text']}; font-family: 'Segoe UI'; font-size: 9.5pt; background: transparent;")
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
        lbl.setStyleSheet(f"color: {self.c['text2']}; font-family: 'Segoe UI'; font-size: 9.5pt; background: transparent;")
        self.bar.set_target(len(self._done) / len(STEPS))
        self.pump()

    def step(self, key: str) -> None:
        """Finish the running step (if any) and begin `key`: what MainWindow's progress callback calls."""
        keys = [k for k, _ in STEPS]
        for k in keys[:keys.index(key)]:
            self.done(k)
        self.begin(key)

    @staticmethod
    def pump(ms: int = 30) -> None:
        """Let Qt paint and run the fades for a moment (the loading work runs on this thread)."""
        app = QApplication.instance()
        end = time.monotonic() + ms / 1000.0
        while True:
            app.processEvents()
            if time.monotonic() >= end:
                break
            time.sleep(0.005)

    def finish(self, main_window, fade_ms: int = 260) -> None:
        """Tick everything, show the main window underneath and fade this one out on top of it. (The main window
        itself isn't faded: a window with an opacity becomes a layered window on Windows, which costs smoothness.)"""
        for k, _ in STEPS:
            self.done(k)
        self.status.setText("Ready")
        self.pump(120)
        main_window.show()
        main_window.activateWindow()
        self.raise_()
        self._fade(self, b"windowOpacity", 0.0, fade_ms)
        QTimer.singleShot(fade_ms + 40, self.close)
