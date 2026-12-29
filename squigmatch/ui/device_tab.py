"""The "Device EQ" tab: read and write the parametric EQ stored inside USB DACs and dongles (docs/device-peq.md).

All device I/O runs on the TaskRunner channel "device", one operation at a time (a busy flag stops a new one, or the
2 s poll, from superseding a running one). The safety rules (fit, back up, verify) live in hwpeq.service; this tab
only asks for confirmation and shows the outcome in plain words.

Most devices can only read the active slot, so SquigMatch remembers what it last saw in each slot
(service.remember_slot / known_slots) and shows that when a slot card is clicked.

Protocols ported from devicePEQ by Jerome O'Flaherty (0BSD) and fiio-k13-control by SmookeyDev (MIT).
"""
from __future__ import annotations

import dataclasses
import functools
import importlib.util
import logging
import os
import threading
from datetime import datetime

import numpy as np
import pyqtgraph as pg
from PyQt6.QtCore import QPointF, QRectF, QSize, QTimer, Qt, pyqtSignal
from PyQt6.QtGui import QAction, QColor, QIcon, QPainter, QPainterPath, QPen, QPixmap
from PyQt6.QtWidgets import (
    QAbstractItemView, QApplication, QComboBox, QDialog, QFileDialog, QFrame, QGridLayout, QHBoxLayout, QHeaderView,
    QInputDialog, QLabel, QLineEdit, QListWidget, QListWidgetItem, QMenu, QMessageBox, QPlainTextEdit, QPushButton,
    QScrollArea, QSizePolicy, QStackedLayout, QStackedWidget, QTableWidget, QTableWidgetItem, QToolButton,
    QVBoxLayout, QWidget,
)

from .. import dsp, eq_history, presets, squig
from ..dsp import PEQFilter
from ..hwpeq import discovery, probe, service
from ..hwpeq.driver import driver_for
from ..hwpeq.model import DeviceError, DeviceTimeout, HwBand, HwEq
from ..hwpeq.transport import HidapiTransport, packet_report
from ..manual_eq import BAND_TYPES
from . import glass_paint, style, ui_settings
from .eq_editor import EqGraph
from .fit_dialog import EDITOR, WRITE, FitDialog, SlotRenameDialog
from .widgets import Card, Segmented, StatTile, Switch, button, label, plain, repolish

CHANNEL = "device"
SCAN_CHANNEL = "device-scan"  # the background device scan, apart from device operations
FAMILY_NAMES = {"fiio": "FiiO", "fiio_bt": "FiiO Bluetooth", "moondrop": "Moondrop",
                "moondrop_bt": "Moondrop Bluetooth", "qudelix": "Qudelix", "tanchjim_bt": "Tanchjim Bluetooth",
                "walkplay": "WalkPlay", "ktmicro": "KT Micro", "gaia1": "FiiO Bluetooth",
                "gaia3": "FiiO Bluetooth", "unsupported": "Unknown"}
HID_MISSING = ("Device EQ needs the 'hidapi' package, which isn't installed. Install it with "
               "'py -m pip install hidapi' and restart SquigMatch. (The SquigMatch exe already includes it.)")
NO_DAC = "No USB DAC with a built-in EQ found. Plug one in, or show all USB devices."
DAC_LABELS, DAC_OPTIONS = service.DAC_LABELS, service.DAC_OPTIONS
SHOW_ALL_KEY = "device_show_all_usb"
LEFT_WIDTH = 372
DUMP_TIP = ("Collects what is needed to add this device (USB ids, HID report descriptor, and what it answers to a few "
            "read-only questions) and shows it as text to copy or save. It only reads from the device: nothing is "
            "written, saved or reset.")


_ORIG_INPUT_GET_TEXT = QInputDialog.getText


def open_device(cand, stop=None):
    """The transport of a listed device: Bluetooth (a candidate with a "bt:" path) or USB HID."""
    from ..hwpeq import bt_windows
    if bt_windows.is_bluetooth(cand):
        return bt_windows.open_transport(cand, stop=stop)
    return HidapiTransport(cand.path)


def is_bluetooth(info) -> bool:
    return info.key.startswith("bt:")


def ids_text(info) -> str:
    """Where the device is connected: its USB ids, or Bluetooth."""
    return "Bluetooth" if is_bluetooth(info) else f"{info.vid:04X}:{info.pid:04X}"


@functools.lru_cache(maxsize=1)
def hid_installed() -> bool:
    """Whether hidapi is importable. Looked up once: the search costs ~3 ms and _sync asks on every click."""
    return importlib.util.find_spec("hid") is not None


def plain_error(e: Exception, bluetooth: bool = False) -> str:
    """An error as one or two plain sentences for the status line and the dialog."""
    if isinstance(e, DeviceTimeout):
        if bluetooth:
            return f"{e} Make sure the device is powered on, within Bluetooth range, and not busy with another app."
        return f"{e} Check the cable, and that no other program is using the device."
    if isinstance(e, DeviceError):
        return str(e)
    if isinstance(e, OSError):
        if bluetooth:
            return f"The Bluetooth connection was lost ({e}). Reconnect the device and press Refresh."
        return f"The device stopped responding ({e}). Unplug it, plug it in again and press Refresh."
    return f"{type(e).__name__}: {e}"


# ---------------------------------------------------------------------------------------- local slot names
# The store lives in hwpeq.service (the Android app shares it); these names stay for the tab and its tests.
names_path = service.slot_names_path
load_slot_names = service.load_slot_names
save_slot_name = service.save_slot_name


# ---------------------------------------------------------------------------------------- small helpers
def eq_filters(eq: HwEq) -> list:
    return [PEQFilter(b.type, b.fc, b.gain, b.q) for b in eq.bands if b.enabled]


def eq_curve(eq: HwEq) -> np.ndarray:
    """The response of a device EQ on dsp.FREQ_GRID (flat when it has no usable band). Cached: HwEq is frozen, and
    the same few slots are drawn again on every click."""
    try:
        return _eq_curve_cached(eq)
    except TypeError:  # unhashable (shouldn't happen): compute it directly
        return _eq_curve(eq)


@functools.lru_cache(maxsize=64)
def _eq_curve_cached(eq: HwEq) -> np.ndarray:
    curve = _eq_curve(eq)
    curve.setflags(write=False)   # shared between callers: nobody may change it
    return curve


def _eq_curve(eq: HwEq) -> np.ndarray:
    filters = eq_filters(eq)
    if not filters:
        return np.zeros_like(dsp.FREQ_GRID)
    try:
        return np.asarray(dsp.cascade_db(filters), dtype=float)
    except Exception:  # noqa: BLE001 - a band type the cascade doesn't know must not break the tab
        return np.zeros_like(dsp.FREQ_GRID)


def db_text(v: float) -> str:
    return f"{v:+.1f} dB".replace("-", "−")


def meta_text(eq: HwEq | None) -> str:
    if eq is None:
        return "not read yet"
    n = len(eq.bands)
    return f"{n} band{'s' if n != 1 else ''} · {db_text(eq.pregain)}"


def stamp_text(iso: str) -> str:
    try:
        t = datetime.fromisoformat(iso)
    except (TypeError, ValueError):
        return ""
    return t.strftime("%H:%M") if t.date() == datetime.now().date() else t.strftime("%d %b %H:%M")


def compare_colours() -> list:
    """The compared slots' colours: Android's CompareColours, same order (the shown slot is ACCENT, never in this list)."""
    return list(style.COMPARE_COLOURS)


def make_icon(kind: str, colour: str, size: int = 18) -> QIcon:
    """Tiny line icons ('refresh', 'pencil') so no font has to provide the glyphs."""
    scale = 3
    pm = QPixmap(size * scale, size * scale)
    pm.fill(Qt.GlobalColor.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    pen = QPen(QColor(colour), 1.5 * scale)
    pen.setCapStyle(Qt.PenCapStyle.RoundCap)
    pen.setJoinStyle(Qt.PenJoinStyle.RoundJoin)
    p.setPen(pen)
    s = size * scale
    if kind == "refresh":
        r = QRectF(s * 0.2, s * 0.2, s * 0.6, s * 0.6)
        p.drawArc(r, 40 * 16, 280 * 16)
        # arrow head at the arc's start (upper right)
        tip = QPointF(s * 0.5 + s * 0.3 * 0.766, s * 0.5 - s * 0.3 * 0.643)
        p.drawLine(tip, QPointF(tip.x() + s * 0.02, tip.y() - s * 0.17))
        p.drawLine(tip, QPointF(tip.x() - s * 0.17, tip.y() - s * 0.03))
    else:
        path = QPainterPath()
        path.moveTo(s * 0.24, s * 0.76)
        path.lineTo(s * 0.30, s * 0.56)
        path.lineTo(s * 0.62, s * 0.24)
        path.lineTo(s * 0.76, s * 0.38)
        path.lineTo(s * 0.44, s * 0.70)
        path.closeSubpath()
        p.drawPath(path)
    p.end()
    return QIcon(pm)


def _qss() -> str:
    c = style
    if c.is_glass():
        from . import glass_spec
        g = glass_spec.glass_values()
        a = c.glass_panel_alpha()
        edge_colour = c.INK if c.THEME == "light" else "#FFFFFF"
        edge = c.rgba(edge_colour, g["edge_alpha"]) if g else c.SEPARATOR
        fill = c.rgba(c.FILL, a)
        fill_hover = c.rgba(c.FILL_HOVER, a)
        icon_btn_bg = f"background: {fill}; border: 1px solid {edge};"
        icon_btn_hover = f"background: {fill_hover};"
        conn_pill_bg = f"background: {fill}; border: 1px solid {edge};"
    else:
        icon_btn_bg = f"background: {c.FILL};"
        icon_btn_hover = f"background: {c.FILL_HOVER};"
        conn_pill_bg = f"background: {c.FILL};"
    return f"""
QFrame#slotCard {{ background: {c.CARD}; border: 1px solid {c.CARD_BORDER}; border-radius: {style.RADIUS['menu']}px; }}
QFrame#slotCard:hover {{ border: 1px solid {c.SEPARATOR}; }}
QFrame#slotCard[selected="true"] {{ background: {style.rgba(c.ACCENT, 0.09)}; border: 1px solid {c.ACCENT}; }}
QFrame#slotCard[readonly="true"] {{ background: transparent; }}
QFrame#slotCard[readonly="true"][selected="true"] {{ background: {style.rgba(c.ACCENT, 0.09)}; }}
QLabel#slotBadge {{ background: {c.FILL}; color: {c.TEXT_2}; border-radius: {style.RADIUS['chip']}px; padding: 2px 6px; {style.type_css('caption', 700)}
    font-family: '{c.FONT_MONO}', Consolas, monospace; }}
QLabel#slotBadge[active="true"] {{ background: {c.PRIMARY_CONTAINER}; color: {c.ON_PRIMARY_CONTAINER}; }}
QLabel#slotName {{ {style.type_css('body', 600)} }}
QLabel#slotMeta {{ color: {c.TEXT_3}; {style.type_css('caption')} }}
QLabel#chipActive {{ background: {c.ACCENT}; color: {c.ON_ACCENT}; border-radius: {style.RADIUS['chip']}px; padding: 1px 8px; {style.type_css('caption', 700)} }}
QLabel#chipShown {{ border: 1px solid {style.rgba(c.ACCENT, 0.7)}; color: {c.ACCENT_TEXT}; border-radius: {style.RADIUS['chip']}px;
    padding: 0 7px; {style.type_css('caption', 700)} }}
QPushButton#linkBtn {{ background: transparent; color: {c.TEXT_2}; {style.type_css('caption', 700)}
    padding: 3px 8px; border-radius: {style.BUTTON_HEIGHT['linkBtn'] // 2}px; }}
QPushButton#linkBtn:hover {{ background: {style.rgba(c.TEXT, style.STATE['hover'])}; color: {c.TEXT}; }}
QPushButton#linkBtn:checked {{ background: {c.SECONDARY_CONTAINER}; color: {c.ON_SECONDARY_CONTAINER}; }}
QPushButton#linkBtn:checked:hover {{ background: {style.state(c.SECONDARY_CONTAINER, c.ON_SECONDARY_CONTAINER, 'hover')}; }}
QPushButton#linkBtn:disabled {{ background: transparent; color: {style.rgba(c.TEXT, style.STATE['disabled_text'])}; }}
QToolButton#iconBtn {{ {icon_btn_bg} border-radius: {style.RADIUS['chip']}px; padding: 6px; }}
QToolButton#iconBtn:hover {{ {icon_btn_hover} }}
QToolButton#tinyIcon {{ background: transparent; border-radius: {style.RADIUS['chip']}px; padding: 2px; }}
QToolButton#tinyIcon:hover {{ background: {c.FILL}; }}
QToolButton#sectionToggle {{ background: transparent; color: {c.TEXT_2}; font-weight: 600; padding: 4px 2px; }}
QToolButton#sectionToggle:hover {{ color: {c.TEXT}; background: transparent; }}
QLabel#connPill {{ {conn_pill_bg} color: {c.TEXT_3}; border-radius: {style.RADIUS['chip']}px; padding: 3px 10px; {style.type_css('label', 600)} }}
QLabel#connPill[state="ok"] {{ background: {c.PRIMARY_CONTAINER}; color: {c.ON_PRIMARY_CONTAINER}; }}
QLabel#connPill[state="warn"] {{ background: {c.TERTIARY_CONTAINER}; color: {c.ON_TERTIARY_CONTAINER}; }}
QFrame#legendChip {{ background: transparent; border: 1px solid {c.SEPARATOR}; border-radius: {style.RADIUS['menu']}px; }}
QLabel#legendText {{ {style.type_css('label', 400)} }}
QPushButton#legendX {{ background: transparent; color: {c.TEXT_3}; padding: 0 5px; {style.type_css('caption', 700)}
    border-radius: {style.BUTTON_HEIGHT['legendX'] // 2}px; }}
QPushButton#legendX:hover {{ color: {c.TEXT}; background: {c.FILL}; }}
QPushButton#showAll {{ background: transparent; border: 1px solid {c.OUTLINE}; border-radius: {style.BUTTON_HEIGHT['showAll'] // 2}px;
    padding: 4px 12px; color: {c.TEXT_2}; {style.type_css('label')} }}
QPushButton#showAll:hover {{ background: {style.rgba(c.TEXT, style.STATE['hover'])}; }}
QPushButton#showAll:checked {{ background: {c.SECONDARY_CONTAINER}; border: 1px solid {c.SECONDARY_CONTAINER};
    color: {c.ON_SECONDARY_CONTAINER}; }}
QPushButton#showAll:checked:hover {{ background: {style.state(c.SECONDARY_CONTAINER, c.ON_SECONDARY_CONTAINER, 'hover')}; }}
QPushButton#showAll:disabled {{ background: transparent; color: {style.rgba(c.TEXT, style.STATE['disabled_text'])}; }}
QLabel#eqLabel {{ color: {c.TEXT_2}; {style.type_css('label', 700)} }}
QLabel#bigHeading {{ font-family: '{c.FONT_DISPLAY}', '{c.FONT}', 'Segoe UI'; {style.type_css('heading', 700)} }}
QLabel#emptyTitle {{ {style.type_css('title')} }}
QWidget#slotScrollBody {{ background: transparent; }}
QFrame#errorBanner {{ background: {c.ERROR_CONTAINER}; border: 1px solid {c.ERROR}; border-radius: {style.RADIUS['menu']}px; }}
QLabel#errorBannerText {{ color: {c.ON_ERROR_CONTAINER}; {style.type_css('label', 500)} }}
QPushButton#errorBannerDismiss {{ background: {c.ERROR_CONTAINER}; color: {c.ON_ERROR_CONTAINER}; padding: 6px 8px; font-weight: 600; }}
QPushButton#errorBannerDismiss:hover {{ background: {style.state(c.ERROR_CONTAINER, c.ON_ERROR_CONTAINER, 'hover')}; }}
QPushButton#errorBannerDismiss:pressed {{ background: {style.state(c.ERROR_CONTAINER, c.ON_ERROR_CONTAINER, 'pressed')}; }}
QFrame#quickRow {{ background: {c.FILL}; border-radius: {style.RADIUS['menu']}px; }}
QLabel#quickTitle {{ {style.type_css('label', 600)} }}
QLabel#quickMeta {{ color: {c.TEXT_3}; {style.type_css('caption')} }}
"""


# ---------------------------------------------------------------------------------------- slot widgets
class SlotThumb(QWidget):
    """The slot's curve in miniature, or a dashed line while nothing is known about it."""

    def __init__(self, curve: np.ndarray | None, colour: str, parent=None):
        super().__init__(parent)
        self.curve, self.colour = curve, colour
        self.setFixedSize(112, 30)

    def paintEvent(self, _event):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        if style.is_glass():
            self._paint_glass(p)
        else:
            self._paint_current(p)
        p.end()

    def _paint_glass(self, p) -> None:
        """A small frosted chip behind the same curve, so the line never sits straight on the backdrop."""
        from . import glass_spec
        values = glass_spec.glass_values()
        glass_paint.paint_frosted(p, QRectF(self.rect()), {"CARD": style.CARD, "INK": style.INK}, values, 8)
        self._paint_current(p)

    def _paint_current(self, p) -> None:
        w, h = self.width(), self.height()
        mid = h / 2
        base = QColor(style.INK)
        base.setAlphaF(0.14)
        if self.curve is None:
            pen = QPen(QColor(style.OUTLINE), 1.2, Qt.PenStyle.DashLine)
            p.setPen(pen)
            p.drawLine(QPointF(2, mid), QPointF(w - 2, mid))
            return
        p.setPen(QPen(base, 1))
        p.drawLine(QPointF(0, mid), QPointF(w, mid))
        lim = max(6.0, float(np.max(np.abs(self.curve))) * 1.1)
        n = len(self.curve)
        xs = np.linspace(0, n - 1, int(w / 2)).astype(int)
        path = QPainterPath()
        for i, k in enumerate(xs):
            y = mid - float(self.curve[k]) / lim * (mid - 3)
            x = i * (w - 1) / max(len(xs) - 1, 1)
            if i == 0:
                path.moveTo(x, y)
            else:
                path.lineTo(x, y)
        pen = QPen(QColor(self.colour), 1.7)
        pen.setJoinStyle(Qt.PenJoinStyle.RoundJoin)
        pen.setCapStyle(Qt.PenCapStyle.RoundCap)
        p.setPen(pen)
        p.drawPath(path)


class SlotCard(QFrame):
    """One slot: number badge, name, ACTIVE / SHOWN chips, a thumbnail of its curve and COMPARE / ACTIVATE / PASTE."""

    clicked = pyqtSignal(int)
    compare_toggled = pyqtSignal(int, bool)
    activate_clicked = pyqtSignal(int)
    paste_clicked = pyqtSignal(int)
    rename_requested = pyqtSignal(int)

    def __init__(self, slot_id: int, number: str, name: str, eq: HwEq | None, *, active: bool, selected: bool,
                 compared: bool, writable: bool, can_activate: bool, can_paste: bool, parent=None):
        super().__init__(parent)
        self.slot_id = slot_id
        self.setObjectName("slotCard")
        self.setProperty("selected", selected)
        self.setProperty("readonly", not writable)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        v = QVBoxLayout(self)
        v.setSpacing(5)
        top = QHBoxLayout()
        top.setSpacing(8)
        self.badge = label(number, "slotBadge")
        self.badge.setProperty("active", active)
        self.name_lbl = label(name, "slotName")
        # hide() only, never setVisible(True) here: a label shown before the layout adopts it opens as a tiny window
        self.shown_chip = label("SHOWN", "chipShown")
        if not selected:
            self.shown_chip.hide()
        self.active_chip = label("ACTIVE", "chipActive")
        if not active:
            self.active_chip.hide()
        self.activate_btn = QPushButton("ACTIVATE")
        self.activate_btn.setObjectName("linkBtn")
        self.activate_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.activate_btn.setToolTip("Make this slot the one that plays")
        self.activate_btn.setEnabled(can_activate)
        self.activate_btn.clicked.connect(lambda _c=False: self.activate_clicked.emit(self.slot_id))
        self.compare_btn = self.paste_btn = self.pencil = self.thumb = self.meta_lbl = None
        if writable:
            self.pencil = QToolButton()
            self.pencil.setObjectName("tinyIcon")
            self.pencil.setIcon(make_icon("pencil", style.TEXT_3, 14))
            self.pencil.setIconSize(QSize(14, 14))
            self.pencil.setCursor(Qt.CursorShape.PointingHandCursor)
            self.pencil.setToolTip("Rename (kept on this computer only: most devices can't store names)")
            self.pencil.clicked.connect(lambda _c=False: self.rename_requested.emit(self.slot_id))
            top.addWidget(self.badge)
            top.addWidget(self.name_lbl)
            top.addWidget(self.pencil)
            top.addStretch(1)
            top.addWidget(self.shown_chip)
            top.addWidget(self.active_chip)
            v.setContentsMargins(12, 10, 12, 8)
            v.addLayout(top)
            mid = QHBoxLayout()
            mid.setSpacing(10)
            colour = style.ACCENT if active else style.TEXT if selected else style.TEXT_2
            self.thumb = SlotThumb(eq_curve(eq) if eq is not None else None, colour)
            self.meta_lbl = label(meta_text(eq), "slotMeta")
            mid.addWidget(self.thumb)
            mid.addWidget(self.meta_lbl)
            mid.addStretch(1)
            v.addLayout(mid)
            btns = QHBoxLayout()
            btns.setSpacing(2)
            self.compare_btn = QPushButton("COMPARE")
            self.compare_btn.setObjectName("linkBtn")
            self.compare_btn.setCheckable(True)
            self.compare_btn.setChecked(compared)
            self.compare_btn.setCursor(Qt.CursorShape.PointingHandCursor)
            self.compare_btn.setToolTip("Draw this slot's EQ over the graph")
            self.compare_btn.toggled.connect(lambda on: self.compare_toggled.emit(self.slot_id, on))
            self.paste_btn = QPushButton("PASTE")
            self.paste_btn.setObjectName("linkBtn")
            self.paste_btn.setCursor(Qt.CursorShape.PointingHandCursor)
            self.paste_btn.setToolTip("Write the copied EQ to this slot")
            self.paste_btn.setEnabled(can_paste)
            self.paste_btn.clicked.connect(lambda _c=False: self.paste_clicked.emit(self.slot_id))
            btns.addWidget(self.compare_btn)
            btns.addWidget(self.activate_btn)
            btns.addWidget(self.paste_btn)
            btns.addStretch(1)
            v.addLayout(btns)
        else:   # a compact, read-only factory preset
            v.setContentsMargins(12, 5, 8, 5)
            top.addWidget(self.name_lbl)
            top.addStretch(1)
            top.addWidget(self.shown_chip)
            top.addWidget(self.active_chip)
            top.addWidget(self.activate_btn)
            v.addLayout(top)

    def restyle(self, selected: bool, active: bool) -> None:
        """The look changed: the pencil icon and the thumbnail's line take the new theme's colours."""
        if self.pencil is not None:
            self.pencil.setIcon(make_icon("pencil", style.TEXT_3, 14))
        if self.thumb is not None:
            self.thumb.colour = style.ACCENT if active else style.TEXT if selected else style.TEXT_2
            self.thumb.update()

    def set_selected(self, selected: bool, active: bool) -> None:
        """Update the selection look in place (cheap: no rebuild)."""
        if bool(self.property("selected")) != selected:
            self.setProperty("selected", selected)
            repolish(self)
        self.shown_chip.setVisible(selected)
        if self.thumb is not None:
            colour = style.ACCENT if active else style.TEXT if selected else style.TEXT_2
            if self.thumb.colour != colour:
                self.thumb.colour = colour
                self.thumb.update()

    def mouseReleaseEvent(self, event):
        if event.button() == Qt.MouseButton.LeftButton and self.rect().contains(event.position().toPoint()):
            self.clicked.emit(self.slot_id)
        super().mouseReleaseEvent(event)

    def mouseDoubleClickEvent(self, event):
        if self.pencil is not None:
            self.rename_requested.emit(self.slot_id)


class LegendChip(QFrame):
    """A coloured entry of the graph legend; `removed` fires from its x (compared slots only)."""

    removed = pyqtSignal()

    def __init__(self, text: str, colour: str, dashed: bool = False, removable: bool = False, parent=None):
        super().__init__(parent)
        self.setObjectName("legendChip")
        row = QHBoxLayout(self)
        row.setContentsMargins(9, 2, 4 if removable else 9, 2)
        row.setSpacing(6)
        mark = QLabel("- -" if dashed else "●")
        mark.setStyleSheet(f"color: {colour}; {style.type_css('caption', 700)}")
        row.addWidget(mark)
        row.addWidget(label(text, "legendText"))
        if removable:
            x = QPushButton("HIDE")
            x.setObjectName("legendX")
            x.setCursor(Qt.CursorShape.PointingHandCursor)
            x.setToolTip("Stop comparing this slot")
            x.clicked.connect(lambda _c=False: self.removed.emit())
            row.addWidget(x)


class DumpDialog(QDialog):
    """The support dump as read-only monospace text, with Copy and Save."""

    def __init__(self, text: str, default_name: str, parent=None):
        super().__init__(parent)
        self.setWindowTitle("Dump for support")
        self.resize(760, 520)
        self.default_name = default_name
        col = QVBoxLayout(self)
        col.addWidget(label("Read-only dump of this device. Copy it into a bug report, or save it as a file and "
                            "attach it.", wrap=True))
        self.box = QPlainTextEdit(text)
        self.box.setReadOnly(True)
        self.box.setLineWrapMode(QPlainTextEdit.LineWrapMode.NoWrap)
        font = self.box.font()
        font.setFamily("Consolas")
        font.setStyleHint(font.StyleHint.Monospace)
        self.box.setFont(font)
        col.addWidget(self.box, 1)
        row = QHBoxLayout()
        row.addStretch(1)
        self.copy_btn = QPushButton("Copy")
        self.copy_btn.clicked.connect(self.copy)
        self.save_btn = QPushButton("Save…")
        self.save_btn.clicked.connect(self.save)
        close = QPushButton("Close")
        close.clicked.connect(self.accept)
        for b in (self.copy_btn, self.save_btn, close):
            row.addWidget(b)
        col.addLayout(row)

    def copy(self) -> None:
        QApplication.clipboard().setText(self.box.toPlainText())

    def save(self) -> None:
        path, _ = QFileDialog.getSaveFileName(self, "Save the dump", self.default_name, "Text (*.txt)")
        if path:
            with open(path, "w", encoding="utf-8", newline="\n") as f:
                f.write(self.box.toPlainText() + "\n")


class DeviceTab(QWidget):
    # The selected supported device with a writable slot (a DeviceInfo), or None. Emitted only when its key changes.
    connected_changed = pyqtSignal(object)

    def __init__(self, eq_editor, workspaces: dict, open_editor=None, discover=None, open_transport=None,
                 hid_available=None, poll_ms: int = 2000, list_interfaces=None, parent=None,
                 discover_presence=None, hidden_poll_ms: int = 5000):
        super().__init__(parent)
        from .tasks import TaskRunner
        self.eq_editor = eq_editor
        self.workspaces = workspaces
        self.open_editor = open_editor or (lambda: None)
        if discover is None and os.environ.get("SQUIGMATCH_NO_DEVICE_SCAN"):
            discover, hid_available = (lambda: []), hid_available or hid_installed   # tests: never look for, or read, a real device
        self._discover = discover or discovery.list_all_desktop
        self._open = open_transport or open_device
        self._discover_presence = discover_presence or (discovery.list_presence_desktop if discover is None else self._discover)
        self._list_interfaces = list_interfaces or probe.desktop_interfaces
        if hid_available is None:
            hid_available = (lambda: True) if discover is not None else hid_installed
        self._hid_available = hid_available
        self.runner = TaskRunner(self)
        self.entries: list = []          # [(UsbCandidate, DeviceInfo)]
        self._connected_key = None
        self.current: HwEq | None = None
        self.active_slot: int | None = None
        self.clipboard: HwEq | None = None
        self.busy = False
        self._scanning = False   # a background scan is running (it never sets busy)
        self._known_cache = None  # (device key, known_slots) while the slot cards are up to date
        self._undo: list = []     # [("write", key, (backup_path, slot_id, then_slot, label)) | ("action", key, label, fn)]
        self._dac: dict = {}      # the DAC settings as last read (an undo needs the old value)
        self._populating = False
        self._scanned = False
        self._user_picked = False        # the user chose the selected entry (an automatic move must not undo it)
        self._shut = False               # shutdown() ran: no timer may start again
        self._needs_read = False         # a device was picked while the tab was hidden: read it when it is shown
        self._hidden = 0                 # devices left out of the list as not audio
        self._pkt_lock = threading.Lock()
        self._packets: dict[str, str] = {}
        self._live = None   # (key, transport) of the operation in progress
        self._retry_fn = None
        self.selected_id: int | None = None
        self.compare: list[int] = []     # slot ids drawn over the graph
        self.slot_cards: dict[int, SlotCard] = {}
        self._read_at = ""
        self._over_items: list = []
        self.show_all = bool(ui_settings.load_ui().get(SHOW_ALL_KEY, False))
        self.setStyleSheet(_qss())
        self._build()
        style.on_look(self, self.restyle)
        self.hid_lbl.setVisible(not self._hid_available())
        self.timer = QTimer(self)
        self.timer.setInterval(poll_ms)
        self.timer.timeout.connect(self._poll)
        # While Device EQ is hidden, a slow quiet look keeps Fit EQ's connected device current (a device switched off or
        # unplugged drops out, a new one appears). It only enumerates and reads Windows' Bluetooth status.
        self.hidden_timer = QTimer(self)
        self.hidden_timer.setInterval(hidden_poll_ms)
        self.hidden_timer.timeout.connect(self._poll_hidden)
        if hidden_poll_ms > 0 and (discover is not None or not os.environ.get("SQUIGMATCH_NO_DEVICE_SCAN")):
            self.hidden_timer.start()
        self._update_empty()
        self.refresh_quick_load()
        self._sync()

    # ------------------------------------------------------------------ layout
    def _build(self):
        root = QVBoxLayout(self)
        root.setContentsMargins(16, 12, 16, 14)
        root.setSpacing(style.GAP)
        root.addWidget(self._build_header())
        self.hid_lbl = label(HID_MISSING, "caption", wrap=True)
        root.addWidget(self.hid_lbl)
        self.error_banner = self._build_banner()
        self.error_banner.setVisible(False)
        root.addWidget(self.error_banner)

        self.body = QStackedWidget()
        content = QWidget()
        cols = QHBoxLayout(content)
        cols.setContentsMargins(0, 0, 0, 0)
        cols.setSpacing(14)
        cols.addWidget(self._build_left())
        cols.addLayout(self._build_right(), 1)
        self.body.addWidget(content)
        self.body.addWidget(self._build_empty())
        root.addWidget(self.body, 1)

    def _build_banner(self) -> QFrame:
        banner = QFrame()
        banner.setObjectName("errorBanner")
        row = QHBoxLayout(banner)
        row.setContentsMargins(12, 8, 12, 8)
        row.setSpacing(8)
        self.banner_lbl = label("", "errorBannerText", wrap=True)
        self.banner_retry_btn = button("Retry", self._retry_banner, "tinted", "Try reading the device again")
        self.banner_dismiss_btn = button("Dismiss", self._hide_banner, "plain", "Hide this notice")
        self.banner_dismiss_btn.setObjectName("errorBannerDismiss")
        row.addWidget(self.banner_lbl, 1)
        row.addWidget(self.banner_retry_btn)
        row.addWidget(self.banner_dismiss_btn)
        return banner

    def _build_header(self) -> Card:
        card = Card()
        row = QHBoxLayout()
        row.setSpacing(10)
        self.device_combo = QComboBox()
        self.device_combo.setMinimumWidth(230)
        # a width that does not depend on which devices were listed when the tab was first shown (the default policy
        # measures the entries once, then again whenever the style sheet is applied: a look change widened it)
        self.device_combo.setSizeAdjustPolicy(QComboBox.SizeAdjustPolicy.AdjustToMinimumContentsLengthWithIcon)
        self.device_combo.setMinimumContentsLength(10)   # 230 px wide, as before; long names elide
        self.device_combo.setMinimumHeight(24)
        self.device_combo.currentIndexChanged.connect(self._select)
        self.device_combo.activated.connect(lambda _i: setattr(self, "_user_picked", True))   # a click, not code
        self.conn_lbl = label("", "connPill")
        self.connect_read_btn = button("Connect", self.read, "primary",
                                       "Connect to this Bluetooth device and read its active slot")
        self.connect_read_btn.setVisible(False)
        self.refresh_btn = QToolButton()
        self.refresh_btn.setObjectName("iconBtn")
        self.refresh_btn.setIcon(make_icon("refresh", style.TEXT_2, 18))
        self.refresh_btn.setIconSize(QSize(18, 18))
        self.refresh_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.refresh_btn.setToolTip("Look for devices and read every slot again")
        self.refresh_btn.clicked.connect(lambda _c=False: self.refresh())
        for w in (self.device_combo, self.conn_lbl, self.connect_read_btn, self.refresh_btn):
            row.addWidget(w)
        row.addStretch(1)
        row.addWidget(label("EQ", "eqLabel"))
        self.eq_switch = Switch()
        self.eq_switch.setToolTip("Turn the device's EQ on or off")
        self.eq_switch.toggled.connect(self._eq_switch_toggled)
        row.addWidget(self.eq_switch)
        row.addSpacing(6)
        self.more_btn = QToolButton()
        self.more_btn.setObjectName("tonalTool")
        self.more_btn.setMinimumHeight(37)
        style.pill(self.more_btn, 37)
        self.more_btn.setText("More ▾")
        self.more_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.more_btn.setPopupMode(QToolButton.ToolButtonPopupMode.InstantPopup)
        menu = QMenu(self.more_btn)
        self.act_read = self._action(menu, "Read all slots again", self.read_all)
        self.act_show_all = menu.addAction("Show all USB devices")
        self.act_show_all.setCheckable(True)
        self.act_show_all.setChecked(self.show_all)
        self.act_show_all.setToolTip("Also list USB devices that don't look like a DAC or headset")
        self.act_show_all.toggled.connect(self._set_show_all)
        self.show_all_chk = self.act_show_all
        menu.addSeparator()
        self.act_report = self._action(menu, "Copy device report", self.copy_report)
        self.act_dump = self._action(menu, "Dump for support…", self.dump_for_support)
        self.act_dump.setToolTip(DUMP_TIP)
        menu.setToolTipsVisible(True)
        self.more_btn.setMenu(menu)
        row.addWidget(self.more_btn)
        card.add(row)
        card.body.setContentsMargins(14, 10, 14, 10)
        return card

    @staticmethod
    def _action(menu: QMenu, text: str, slot) -> QAction:
        act = menu.addAction(text)
        act.triggered.connect(lambda _c=False: slot())
        return act

    def _build_left(self) -> QWidget:
        wrap = QWidget()
        wrap.setFixedWidth(LEFT_WIDTH)
        col = QVBoxLayout(wrap)
        col.setContentsMargins(2, 6, 0, 0)
        col.setSpacing(3)
        col.addWidget(label("Your slots", "bigHeading"))
        col.addWidget(label("Click a slot to see its EQ. Active slot is read on connect; Refresh reads every slot.",
                            "caption", wrap=True))
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        scroll.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        scroll.setFrameShape(QFrame.Shape.NoFrame)
        scroll.viewport().setAutoFillBackground(False)
        self.slot_body = QWidget()
        self.slot_body.setObjectName("slotScrollBody")
        self.slot_lay = QVBoxLayout(self.slot_body)
        self.slot_lay.setContentsMargins(0, 8, 6, 8)
        self.slot_lay.setSpacing(8)
        scroll.setWidget(self.slot_body)
        self.slot_scroll = scroll
        col.addWidget(scroll, 1)
        return wrap

    def _build_right(self) -> QVBoxLayout:
        right = QVBoxLayout()
        right.setSpacing(style.GAP)
        self.eq_card = Card("Slot", "")
        self.view_seg = Segmented(["Curve", "Bands"])
        self.view_seg.setFixedWidth(170)
        self.view_seg.set_current(0)
        self.view_seg.clicked.connect(lambda i: self.views.setCurrentIndex(i))
        self.eq_card.header.addWidget(self.view_seg)
        self.legend_box = QWidget()
        self.legend_row = QHBoxLayout(self.legend_box)
        self.legend_row.setContentsMargins(0, 0, 0, 0)
        self.legend_row.setSpacing(6)
        self.eq_card.add(self.legend_box)

        self.views = QStackedWidget()
        graph_wrap = QWidget()
        stack = QStackedLayout(graph_wrap)
        stack.setStackingMode(QStackedLayout.StackingMode.StackAll)
        self.graph = EqGraph(curve_colour=lambda: style.ACCENT)   # read-only here: nothing connects to its edit signals; the shown slot is ACCENT
        stack.addWidget(self.graph)
        self.empty_overlay = QWidget()
        ov = QVBoxLayout(self.empty_overlay)
        ov.setAlignment(Qt.AlignmentFlag.AlignCenter)
        ov.setSpacing(6)
        self.empty_title = label("", "emptyTitle")
        self.empty_title.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.empty_text = label("", "caption", wrap=True)
        self.empty_text.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.empty_text.setMaximumWidth(380)
        self.read_slot_btn = button("Activate and read", self.activate, "primary",
                                    "Switch the device to this slot and read its EQ")
        ov.addWidget(self.empty_title, 0, Qt.AlignmentFlag.AlignCenter)
        ov.addWidget(self.empty_text, 0, Qt.AlignmentFlag.AlignCenter)
        ov.addSpacing(6)
        ov.addWidget(self.read_slot_btn, 0, Qt.AlignmentFlag.AlignCenter)
        stack.addWidget(self.empty_overlay)
        stack.setCurrentIndex(1)
        self.empty_overlay.raise_()
        self.views.addWidget(graph_wrap)
        self.bands_tbl = QTableWidget(0, 6)
        self.bands_tbl.setHorizontalHeaderLabels(["#", "Type", "Frequency", "Gain", "Q", "On"])
        self.bands_tbl.setEditTriggers(QAbstractItemView.EditTrigger.NoEditTriggers)
        self.bands_tbl.setSelectionMode(QAbstractItemView.SelectionMode.NoSelection)
        self.bands_tbl.verticalHeader().setVisible(False)
        self.bands_tbl.horizontalHeader().setSectionResizeMode(QHeaderView.ResizeMode.Stretch)
        self.views.addWidget(self.bands_tbl)
        self.eq_card.add(self.views, 1)
        tiles = QHBoxLayout()
        tiles.setSpacing(8)
        self.tile_pre = StatTile("Pre-gain")
        self.tile_bands = StatTile("Bands")
        self.tile_slot = StatTile("Active slot")
        for t in (self.tile_pre, self.tile_bands, self.tile_slot):
            tiles.addWidget(t, 1)
        self.eq_card.add(tiles)

        actions = QHBoxLayout()
        actions.setSpacing(8)
        self.open_editor_btn = button("Edit in EQ editor", self.open_in_editor, "tinted",
                                      "Load this slot's EQ into the EQ editor")
        self.copy_btn = button("Copy EQ", self.copy_eq, None, "Copy this slot's EQ to paste into another slot")
        self.paste_btn = button("Paste EQ", self.paste_eq, None, "Fit and write the copied EQ into this slot")
        self.reset_btn = button("Reset to flat", self.reset_slot, None,
                                "Make this USER slot flat (backs up its current EQ first)")
        self.undo_btn = button("Undo", self.undo, None, "Nothing to undo yet")
        self.restore_btn = button("Restore backup", self.restore, None,
                                  "Write the backup taken before the last write back into its slot")
        for w in (self.open_editor_btn, self.copy_btn, self.paste_btn, self.reset_btn):
            actions.addWidget(w)
        actions.addStretch(1)
        actions.addWidget(self.undo_btn)
        actions.addWidget(self.restore_btn)
        self.eq_card.add(actions)
        right.addWidget(self.eq_card, 1)

        self.quick_card = self._build_quick_load()
        right.addWidget(self.quick_card)

        self.dac_card = Card("DAC settings", "Stored in the device")
        self.dac_row = QHBoxLayout()
        self.dac_card.add(self.dac_row)
        self.dac_card.setVisible(False)
        self.dac_boxes: dict[str, QComboBox] = {}
        right.addWidget(self.dac_card)

        self.status_lbl = label("", "caption", wrap=True)
        right.addWidget(self.status_lbl)
        return right

    def _build_quick_load(self) -> Card:
        card = Card("Load EQ to slot", "")
        self.naming_mode_lbl = label("Slot name", "caption")
        self.naming_mode_combo = QComboBox()
        self.naming_mode_combo.setToolTip(
            "How slots are named when writing an EQ: Auto (shorten model/preset to fit device limit), "
            "Manual (type in the write dialog), or Off (keep current slot name)"
        )
        cur_mode = ui_settings.load_slot_naming_mode()
        sel_idx = 0
        for i, (mkey, mlabel) in enumerate((("auto", "Auto"), ("manual", "Manual"), ("off", "Off"))):
            self.naming_mode_combo.addItem(mlabel, mkey)
            if mkey == cur_mode:
                sel_idx = i
        self.naming_mode_combo.setCurrentIndex(sel_idx)
        self.naming_mode_combo.currentIndexChanged.connect(
            lambda _i: self._set_slot_naming_mode(str(self.naming_mode_combo.currentData() or "auto"))
        )
        card.header.addWidget(self.naming_mode_lbl)
        card.header.addWidget(self.naming_mode_combo)
        self.quick_seg = Segmented(["Current", "Saved Presets", "Recent"])
        self.quick_seg.setFixedWidth(300)
        self.quick_seg.set_current(0)
        self.quick_seg.clicked.connect(self._on_quick_tab)
        card.header.addWidget(self.quick_seg)

        self.quick_stack = QStackedWidget()
        self.quick_stack.setFixedHeight(178)

        # Page 0: Current sources
        cur_page = QWidget()
        cur_lay = QVBoxLayout(cur_page)
        cur_lay.setContentsMargins(0, 0, 0, 0)
        cur_lay.setSpacing(6)

        def make_row(title_text: str, btn_text: str, slot, btn_name: str = "tinted"):
            fr = QFrame()
            fr.setObjectName("quickRow")
            r = QHBoxLayout(fr)
            r.setContentsMargins(10, 4, 8, 4)
            r.setSpacing(8)
            tl = label(title_text, "quickTitle")
            tl.setMinimumWidth(130)
            desc = label("", "quickMeta")
            desc.setMinimumWidth(0)
            btn = button(btn_text, slot, btn_name)
            r.addWidget(tl)
            r.addWidget(desc, 1)
            r.addWidget(btn)
            cur_lay.addWidget(fr)
            return desc, btn

        self.ql_editor_desc, self.write_btn = make_row(
            "EQ Editor", "Write to slot", self.write_editor, "primary")
        self.ql_iem_desc, self.ql_iem_btn = make_row(
            "Last IEM fit", "Write to slot", lambda: self.write_fit(squig.KIND_IEM))
        self.ql_hp_desc, self.ql_hp_btn = make_row(
            "Last Headphone fit", "Write to slot", lambda: self.write_fit(squig.KIND_HEADPHONE))
        self.ql_clip_desc, self.ql_clip_btn = make_row(
            "Clipboard", "Write to slot", self.paste_eq)
        cur_lay.addStretch(1)
        self.quick_stack.addWidget(cur_page)

        # Page 1: Saved Presets
        pre_page = QWidget()
        pre_lay = QVBoxLayout(pre_page)
        pre_lay.setContentsMargins(0, 0, 0, 0)
        pre_lay.setSpacing(6)
        pre_top = QHBoxLayout()
        pre_top.setSpacing(8)
        self.preset_search = QLineEdit()
        self.preset_search.setObjectName("search")
        self.preset_search.setClearButtonEnabled(True)
        self.preset_search.setPlaceholderText("Search saved presets…")
        self.preset_search.textChanged.connect(lambda _t: self._populate_presets_list())
        self.preset_write_btn = button("Write to slot", self._write_selected_preset, "primary",
                                       "Fit the selected preset and write it to the selected slot")
        pre_top.addWidget(self.preset_search, 1)
        pre_top.addWidget(self.preset_write_btn)
        pre_lay.addLayout(pre_top)
        self.preset_list = QListWidget()
        self.preset_list.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.preset_list.currentItemChanged.connect(lambda _c, _p: self._sync_quick_buttons())
        self.preset_list.itemDoubleClicked.connect(lambda _it: self._write_selected_preset())
        pre_lay.addWidget(self.preset_list, 1)
        self.quick_stack.addWidget(pre_page)

        # Page 2: Recent (from eq_history)
        rec_page = QWidget()
        rec_lay = QVBoxLayout(rec_page)
        rec_lay.setContentsMargins(0, 0, 0, 0)
        rec_lay.setSpacing(6)
        self.recent_list = QListWidget()
        self.recent_list.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.recent_list.itemDoubleClicked.connect(self._on_recent_double_click)
        rec_lay.addWidget(self.recent_list, 1)
        self.quick_stack.addWidget(rec_page)

        card.add(self.quick_stack)
        return card

    def _build_empty(self) -> QWidget:
        page = QWidget()
        v = QVBoxLayout(page)
        v.setAlignment(Qt.AlignmentFlag.AlignCenter)
        v.setSpacing(8)
        self.empty_page_title = label("", "emptyTitle")
        self.empty_page_title.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.empty_page_text = label("", "caption", wrap=True)
        self.empty_page_text.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.empty_page_text.setMaximumWidth(460)
        self.empty_show_all_btn = button("Show all USB devices", lambda: self.show_all_chk.setChecked(True), "tinted")
        v.addWidget(self.empty_page_title, 0, Qt.AlignmentFlag.AlignCenter)
        v.addWidget(self.empty_page_text, 0, Qt.AlignmentFlag.AlignCenter)
        v.addSpacing(6)
        v.addWidget(self.empty_show_all_btn, 0, Qt.AlignmentFlag.AlignCenter)
        return page

    # ------------------------------------------------------------------ helpers
    def status(self, text: str) -> None:
        self.status_lbl.setText(text)

    def info(self):
        row = self.device_combo.currentIndex()
        return self.entries[row][1] if 0 <= row < len(self.entries) else None

    def candidate(self):
        row = self.device_combo.currentIndex()
        return self.entries[row][0] if 0 <= row < len(self.entries) else None

    def selected_slot(self):
        info = self.info()
        if info is None or self.selected_id is None:
            return None
        return info.slot(self.selected_id)

    def slot_name(self, info, slot) -> str:
        return load_slot_names().get(info.key, {}).get(str(slot.id)) or slot.name

    def slot_number(self, info, slot) -> str:
        users = [s for s in info.slots if s.writable]
        return f"{users.index(slot) + 1:02d}" if slot in users else ""

    # ---- remembered slots
    def _remember(self, info, slot_id, eq: HwEq, source: str) -> None:
        if info is None or slot_id is None or eq is None:
            return
        self._known_cache = None
        try:
            service.remember_slot(info, slot_id, eq, source)
        except OSError:   # remembering is a convenience, never a reason to fail
            pass

    def _known(self, info) -> dict:
        """What SquigMatch remembers about the device's slots; read from disk once per card rebuild."""
        if info is None:
            return {}
        cached = self._known_cache
        if cached is not None and cached[0] == info.key:
            return cached[1]
        try:
            got = dict(service.known_slots(info))
        except OSError:
            got = {}
        self._known_cache = (info.key, got)
        return got

    def _slot_eq(self, info, slot_id):
        """(eq, subtitle) for what is known about a slot, or None."""
        if info is None or slot_id is None:
            return None
        if slot_id == self.active_slot and self.current is not None:
            return self.current, "Active" + (f" · read {self._read_at}" if self._read_at else "")
        got = self._known(info).get(slot_id)
        if not got:
            return None
        eq, iso, source = got
        when = stamp_text(iso)
        text = {"written": f"Remembered from your write at {when}",
                "restored": f"Remembered from your restore at {when}"}.get(source, f"Last read at {when}")
        return eq, text

    def _selected_eq(self, info=None) -> HwEq | None:
        info = self.info() if info is None else info
        if info is None or self.selected_id is None:
            return None
        if self.selected_id == info.disabled_slot:
            return None
        known = self._slot_eq(info, self.selected_id)
        if known is not None:
            return known[0]
        if self.selected_id == self.active_slot and self.current is not None and self.active_slot != info.disabled_slot:
            return self.current
        return None

    def _sync(self):
        """Enable only what makes sense now."""
        info = self.info()
        ok = info is not None and info.supported and not self.busy
        slot = self.selected_slot()
        writable = ok and slot is not None and slot.writable
        has_eq = ok and self._selected_eq(info) is not None
        bt_unread = bool(info is not None and info.supported and is_bluetooth(info) and self.current is None)
        self.connect_read_btn.setVisible(bt_unread)
        self.connect_read_btn.setEnabled(ok and bt_unread)
        if bt_unread:
            offline = info.params.get("connected") is False
            self.connect_read_btn.setText("Connect" if offline else "Read")
            self.connect_read_btn.setToolTip(
                "Connect to this Bluetooth device and read its active slot" if offline
                else "Read the active EQ from this Bluetooth device"
            )
        self.refresh_btn.setEnabled(not self.busy)
        self.show_all_chk.setEnabled(not self.busy)
        self.device_combo.setEnabled(not self.busy and self.device_combo.count() > 0)
        self.act_read.setEnabled(ok)
        self.open_editor_btn.setEnabled(has_eq)
        self.copy_btn.setEnabled(has_eq)
        self.paste_btn.setEnabled(writable and self.clipboard is not None)
        self.reset_btn.setEnabled(writable)
        self.restore_btn.setEnabled(ok)
        undo = self._undo_top(info)
        self.undo_btn.setEnabled(ok and undo is not None)
        self.undo_btn.setToolTip(f"Undo: {undo[1]}" if undo else "Nothing to undo yet")
        self.act_report.setEnabled(info is not None)
        self.act_dump.setEnabled(info is not None and not self.busy)
        self.more_btn.setEnabled(info is not None)
        self.write_btn.setEnabled(writable)
        name = self.slot_name(info, slot) if info is not None and slot is not None else "slot"
        writable_slot = info is not None and info.supported and slot is not None and slot.writable
        self.write_btn.setText(f"Write to {name}" if writable_slot else "Write to slot")
        if info is not None and info.supported and slot is not None and not slot.writable:
            self.write_btn.setToolTip(f"{name} is a built-in preset and can't be overwritten. Pick a USER slot.")
        else:
            self.write_btn.setToolTip("Fit the EQ editor's EQ to this device and write it to the selected slot")
        on = (self.active_slot is not None and not (info is not None and info.disabled_slot is not None
                                                    and self.active_slot == info.disabled_slot))
        self.eq_switch.blockSignals(True)
        self.eq_switch.setChecked(on)
        self.eq_switch.blockSignals(False)
        has_off = info is not None and (info.disabled_slot is not None or info.params.get("switch_cmd") is not None)
        can_disable = bool(info is not None and info.params.get("can_disable", has_off))
        switch_enabled = ok and self.active_slot is not None and (can_disable or not on)
        self.eq_switch.setEnabled(switch_enabled)
        if info is not None and info.supported and not can_disable:
            if info.params.get("can_disable") is False:
                self.eq_switch.setToolTip(
                    f"{info.model} can't turn EQ off from here — switch to a flat preset or use the device controls."
                )
            else:
                self.eq_switch.setToolTip(
                    f"{info.model} doesn't have an EQ-off switch — write a flat EQ instead."
                )
        else:
            self.eq_switch.setToolTip("Turn the device's EQ on or off")
        for box in self.dac_boxes.values():
            box.setEnabled(ok)
        self._update_cards_enabled()
        self._sync_quick_buttons()

    def _update_cards_enabled(self):
        info = self.info()
        ok = info is not None and info.supported and not self.busy
        for sid, card in self.slot_cards.items():
            card.activate_btn.setEnabled(ok)
            if card.paste_btn is not None:
                card.paste_btn.setEnabled(ok and self.clipboard is not None)

    def _show_busy_window(self, title: str, message: str = "") -> None:
        self._close_busy_window()
        if not self.isVisible():
            return
        from . import loading
        self._busy_win = loading.BusyWindow(title, message, parent=self.window())
        self._busy_win.show_now()

    def _update_busy_window(self, message: str) -> None:
        win = getattr(self, "_busy_win", None)
        if win is not None:
            win.set_message(message)

    def _close_busy_window(self) -> None:
        win = getattr(self, "_busy_win", None)
        self._busy_win = None
        if win is not None:
            win.finish()

    def _run(self, work, done, *, modal_errors: bool = True, pass_ctx: bool = False, retry=None,
             on_error=None, busy_title: str | None = None) -> None:
        """Run work(driver) on the device channel; done(result) in the GUI thread. Errors are shown, not raised."""
        info, cand = self.info(), self.candidate()
        if info is None or cand is None or self.busy:
            return
        self.busy = True
        self._sync()
        bt = is_bluetooth(info)

        def job(report, stop):
            tr = None
            lock = service.device_lock(info.key)
            locked = False
            try:
                lock.acquire()      # held for the whole operation, against other SquigMatch windows too
                locked = True
                try:
                    tr = self._open(cand, stop=stop)
                except TypeError:
                    tr = self._open(cand)
                with self._pkt_lock:
                    self._live = (info.key, tr)
                drv = driver_for(info, tr)
                return ("ok", work(drv, report, stop) if pass_ctx else work(drv))
            except (DeviceError, OSError) as e:
                return ("error", plain_error(e, bluetooth=bt))
            finally:
                try:
                    rep = packet_report(tr) if tr is not None else ""
                    with self._pkt_lock:
                        self._live = None
                        if tr is not None:
                            self._packets[info.key] = rep
                    if tr is not None:
                        try:
                            tr.close()
                        except Exception:  # noqa: BLE001 - closing must not turn a finished write into a failure
                            logging.getLogger(__name__).warning("Closing the device failed", exc_info=True)
                finally:        # whatever closing does, the device must not stay locked
                    if locked:
                        lock.release()

        def handle_error(msg: str) -> None:
            if on_error is not None:
                on_error(msg)
            if modal_errors:
                self._fail(msg)
            else:
                self.status(msg)
                self._show_banner(msg, retry_fn=retry)

        def finished(result):
            self._close_busy_window()
            self.busy = False
            kind, value = result
            if kind == "error":
                handle_error(value)
            else:
                self._hide_banner()
                done(value)
            self._sync()

        def crashed(msg):
            self._close_busy_window()
            self.busy = False
            handle_error(msg)
            self._sync()

        def on_progress(msg: str) -> None:
            self.status(msg)
            self._update_busy_window(msg)

        if busy_title:
            self._show_busy_window(busy_title, f"Connecting to {info.model}…")

        self.runner.start(CHANNEL, job, finished, crashed, on_progress)

    def _fail(self, message: str) -> None:
        self.status(message)
        QMessageBox.warning(self, "Device EQ", plain(message))

    def _show_banner(self, message: str, retry_fn=None) -> None:
        self._retry_fn = retry_fn
        self.banner_lbl.setText(message)
        self.banner_retry_btn.setVisible(retry_fn is not None)
        self.error_banner.setVisible(True)

    def _hide_banner(self) -> None:
        self._retry_fn = None
        if hasattr(self, "error_banner"):
            self.error_banner.setVisible(False)

    def _retry_banner(self) -> None:
        fn = self._retry_fn
        self._hide_banner()
        if fn is not None and not self.busy:
            fn()

    # ------------------------------------------------------------------ devices
    def refresh(self) -> None:
        """The refresh button: look for devices, then read every slot of the selected one again."""
        self._refresh_pending = True
        self._scan(quiet=False)

    def _poll(self) -> None:
        if (self.isVisible() and not self.busy
                and QApplication.activeModalWidget() is None
                and QApplication.activePopupWidget() is None):
            self._scan(quiet=True)

    def _poll_hidden(self) -> None:
        if (not self._shut and not self.isVisible() and not self.busy and not self._scanning
                and not self.window().isMinimized()
                and QApplication.activeModalWidget() is None
                and QApplication.activePopupWidget() is None):
            self._scan(quiet=True, presence=True)

    def _set_show_all(self, on: bool) -> None:
        self.show_all = bool(on)
        ui_settings.set_setting(SHOW_ALL_KEY, self.show_all)
        self._scan(quiet=True)

    def _scan(self, quiet: bool, after=None, dropped=None, presence: bool = False) -> None:
        """Look for devices off the GUI thread. `after()` runs once the new list has been shown (not when it failed)."""
        hid_ok = self._hid_available()
        self.hid_lbl.setVisible(not hid_ok)
        if self.busy:
            if dropped is not None:
                dropped()
            return
        if quiet:
            # The 2 s background poll: its own channel and flag, and no _sync(). Marking the tab busy greyed
            # every control and closed any open menu or list every two seconds (the "blinking").
            if self._scanning:
                return
            self._scanning = True
            channel = SCAN_CHANNEL
        else:
            self.busy = True
            self._sync()
            channel = CHANNEL
        show_all = self.show_all
        discover = self._discover_presence if presence else self._discover

        def job(_report, _stop):
            try:
                found = list(discover())
                if show_all:
                    return ("ok", (found, 0))
                names, ids = discovery.audio_output_names(), discovery.audio_usb_ids()
                kept = [(c, i) for c, i in found if discovery.looks_like_audio(c, i, names, ids)]
                return ("ok", (kept, len(found) - len(kept)))
            except Exception as e:  # noqa: BLE001 - a scan must never break the tab
                return ("error", plain_error(e))

        def finished(result):
            if quiet:
                self._scanning = False
                # Leave the screen alone while a menu, list or the device picker is open, or an operation runs:
                # the next poll picks the change up.
                if self.busy or QApplication.activePopupWidget() is not None or QApplication.activeModalWidget() is not None:
                    if dropped is not None:
                        dropped()
                    return
            else:
                self.busy = False
            reread, self._refresh_pending = (not quiet and getattr(self, "_refresh_pending", False)), False
            kind, value = result
            changed = False
            if kind == "ok":
                was_scanned, self._scanned = self._scanned, True
                self._hidden = value[1]
                changed = self._set_devices(value[0], quiet, presence=presence) or not was_scanned
                if not hid_ok and not self.entries:
                    self.status(HID_MISSING)
            elif not quiet:
                self._fail(value)
            if not quiet or changed:
                self._sync()
            if reread and kind == "ok" and not changed:   # a new device is read by _select already
                self.read_all(modal_errors=False)
            if after is not None and kind == "ok":
                after()

        def crashed(msg):
            if quiet:
                self._scanning = False
                return
            self.busy = False
            self._fail(msg)
            self._sync()

        self.runner.start(channel, job, finished, crashed)

    @staticmethod
    def _signature(entries):
        return [(i.key, i.family, i.model, c.path, i.params.get("connected")) for c, i in entries]

    def _update_empty(self) -> None:
        if self.entries:
            self.body.setCurrentIndex(0)
            return
        self.body.setCurrentIndex(1)
        self.empty_show_all_btn.setVisible(False)
        if not self._hid_available():
            self.empty_page_title.setText("Device EQ isn't available")
            self.empty_page_text.setText(HID_MISSING)
        elif not self._scanned:
            self.empty_page_title.setText("Looking for devices…")
            self.empty_page_text.setText("")
        elif self.show_all:
            self.empty_page_title.setText("No USB devices found")
            self.empty_page_text.setText("Plug one in; this page updates by itself.")
        else:
            self.empty_page_title.setText("No USB DAC with a built-in EQ found")
            self.empty_page_text.setText(NO_DAC)
            self.empty_show_all_btn.setVisible(True)

    def _merge_presence(self, entries) -> list:
        """A presence-only look finds devices without reading their HID descriptors, so it may pick another interface of
        a device than the full scan did. A device already in the list keeps its entry (and its resolved slots); only
        its Bluetooth connection flag is updated."""
        old = {i.key: (c, i) for c, i in self.entries}
        out = []
        for c, i in entries:
            if i.key in old:
                oc, oi = old[i.key]
                if "connected" in i.params:
                    oi = dataclasses.replace(oi, params={**oi.params, "connected": i.params["connected"]})
                out.append((oc, oi))
            else:
                out.append((c, i))
        return out

    def _set_devices(self, entries, quiet: bool, presence: bool = False) -> bool:
        """Show a new device list. False (and nothing redrawn) when it's the same as before.
        `presence`: the hidden-tab look. It never reads the device: a newly picked one is read when the tab is shown."""
        if presence:
            entries = self._merge_presence(entries)
        entries = [(c, service.resolve_info(None, i) if i.supported else i) for c, i in entries]
        if self._signature(entries) == self._signature(self.entries):
            if not quiet:
                self.status("No change: " + (f"{len(entries)} device(s) found." if entries else
                                              "no USB devices with a HID interface found."))
            self._update_empty()
            return False
        prev = self.info().key if self.info() else None
        if {i.key for _c, i in entries} != {i.key for _c, i in self.entries}:
            self._user_picked = False           # devices came or went: the next real choice is the user's again
        self.entries = list(entries)
        self._populating = True
        self.device_combo.clear()
        for _c, info in self.entries:
            fam = FAMILY_NAMES.get(info.family, info.family)
            mark = "  (Bluetooth)" if is_bluetooth(info) else ""
            if info.supported:
                self.device_combo.addItem(info.model + mark)
                tip = f"{ids_text(info)}  {info.product}  ({fam})"
            else:
                self.device_combo.addItem(f"{info.model}{mark}  (not supported)")
                self.device_combo.setItemData(self.device_combo.count() - 1, QColor(style.TEXT_3),
                                              Qt.ItemDataRole.ForegroundRole)
                tip = f"Not supported: {info.note}\n{ids_text(info)}  {info.product}"
            self.device_combo.setItemData(self.device_combo.count() - 1, tip, Qt.ItemDataRole.ToolTipRole)
        self._populating = False
        keys = [i.key for _c, i in self.entries]
        if prev in keys:
            row = keys.index(prev)
            if not self._present(self.entries[row][1]) and not self._user_picked:
                # The selected Bluetooth device is switched off: move to a device that is here, so Fit EQ is offered it.
                alive = next((n for n, (_c, i) in enumerate(self.entries) if i.supported and self._present(i)), None)
                if alive is not None:
                    row = alive
        else:
            row = next((n for n, (_c, i) in enumerate(self.entries) if i.supported), 0 if self.entries else -1)
        if not self.entries:
            self.status("No devices found. Plug one in; this list updates by itself.")
        self._update_empty()
        self._populating = True
        self.device_combo.setCurrentIndex(row)
        self._populating = False
        self._emit_connected()
        if row >= 0 and keys[row] == prev:
            self._update_conn(self.info())
            self._show_selected()   # same device still selected: keep what it shows
            self._sync()
        else:
            self._select(row, read=not presence)
        return True

    @staticmethod
    def _present(info) -> bool:
        """Here right now: USB devices enumerate only while plugged in; a paired Bluetooth one must also be connected."""
        return not (is_bluetooth(info) and info.params.get("connected") is False)

    def _emit_connected(self) -> None:
        """Tell the Fit EQ tabs which device (if any) they may fit for: supported and with a writable slot."""
        info = self.info()
        if info is not None and not (info.supported and any(sl.writable for sl in info.slots)):
            info = None
        if info is not None and not self._present(info):
            info = None      # paired but switched off or out of range: not a device Fit EQ can fit for
        key = (info.key, info.profile, any(sl.writable for sl in info.slots)) if info is not None else None
        if key == self._connected_key:
            return
        self._connected_key = key
        self.connected_changed.emit(info)

    def _select(self, row: int, read: bool = True) -> None:
        if self._populating:
            return
        self._emit_connected()
        self.current = None
        self.active_slot = None
        self.selected_id = None
        self.compare = []
        self._read_at = ""
        self._hide_banner()
        self._fill_dac({})
        info = self.info()
        self._fill_slots(follow_active=True)
        self._update_conn(info)
        if info is None:
            self._sync()
            return
        if not info.supported:
            self.status(f"{info.model} can't be used: {info.note}")
            self._sync()
            return
        if is_bluetooth(info) and info.params.get("connected") is False:
            self.status(f"{info.model} is paired over Bluetooth (offline). Power it on and press Connect.")
            self._sync()
            return
        self.status(f"{info.model}: {ids_text(info)}, {len(self.slots_of(info))} slot(s), up to "
                    f"{info.profile.max_bands} bands.")
        self._sync()
        if not read:
            self._needs_read = True     # picked while hidden: nothing is sent to it until the tab is shown
            return
        self._needs_read = False
        self.read(modal_errors=False)   # fast initial connect: read active slot without switching live audio

    def _update_conn(self, info) -> None:
        if info is None:
            self.conn_lbl.setText("")
            self.conn_lbl.setVisible(False)
            return
        self.conn_lbl.setVisible(True)
        if not info.supported:
            self.conn_lbl.setText("● Not supported")
            self.conn_lbl.setProperty("state", "warn")
            self.conn_lbl.setToolTip(info.note)
        elif is_bluetooth(info):
            if info.params.get("connected") is False:
                self.conn_lbl.setText("● BT Paired (offline)")
                self.conn_lbl.setProperty("state", "warn")
                self.conn_lbl.setToolTip("Paired over Bluetooth, currently offline. Power on the device and press Connect.")
            else:
                self.conn_lbl.setText("● BT Connected")
                self.conn_lbl.setProperty("state", "ok")
                self.conn_lbl.setToolTip(f"Bluetooth · {info.params.get('address', '')}, {len(info.slots)} slot(s), "
                                         f"up to {info.profile.max_bands} bands")
        else:
            self.conn_lbl.setText("● USB")
            self.conn_lbl.setProperty("state", "ok")
            self.conn_lbl.setToolTip(f"{ids_text(info)}, {len(info.slots)} slot(s), up to "
                                     f"{info.profile.max_bands} bands")
        self.conn_lbl.style().unpolish(self.conn_lbl)
        self.conn_lbl.style().polish(self.conn_lbl)

    # ------------------------------------------------------------------ reading
    def read(self, modal_errors: bool = True) -> None:
        info = self.info()
        if info is None or not info.supported:
            return
        self.status(f"Reading {info.model}…")

        def work(drv):
            r = service.read_active_slot(drv, info)
            service.remember_slots(r.get("info", info), r["eqs"], "read")
            return r

        self._run(work, self._read_done, modal_errors=modal_errors, retry=lambda: self.read(modal_errors=False),
                  busy_title=f"Reading {info.model}")

    def slots_of(self, info) -> list:
        """The device's slots, without those this unit refused when read (see service.read_all_slots)."""
        if info is None:
            return []
        try:
            missing = service.missing_slots(info)
        except OSError:
            missing = set()
        return [s for s in info.slots if s.id not in missing]

    def read_all(self, modal_errors: bool = True) -> None:
        """Read every slot (each is selected in turn; the playing one is put back), and learn which slots this
        unit really has."""
        info = self.info()
        if info is None or not info.supported:
            return
        self.status(f"Reading every slot of {info.model}…")
        known = set(self._known(info))

        def work(drv, report, stop):
            r = service.read_all_slots(drv, info, known, report=report, should_stop=stop)
            service.remember_slots(r.get("info", info), r["eqs"], "read", missing=r["missing"])
            return r

        def done(r):
            self._known_cache = None
            self.active_slot = None   # so _read_done follows the playing slot
            self._read_done(r)
            resolved = r.get("info", info)
            hidden = [m for m in r["missing"] if resolved.slot(m) is not None]
            gone = f" {len(hidden)} listed slot(s) aren't on this unit and are hidden." if hidden else ""
            self.status(f"Read {len(r['eqs'])} slot(s) from {resolved.model}.{gone}")

        self._run(work, done, modal_errors=modal_errors, pass_ctx=True,
                  retry=lambda: self.read_all(modal_errors=False),
                  busy_title=f"Reading slots — {info.model}")

    def _read_single_slot(self, slot_id: int) -> None:
        """Lazily read one unread slot on click without permanently changing the playing slot."""
        info = self.info()
        if info is None or not info.supported or self.busy:
            return
        slot = info.slot(slot_id)
        if slot is None:
            return
        self.status(f"Reading {self.slot_name(info, slot)}…")

        def work(drv):
            r = service.read_slot_eq(drv, info, slot_id)
            resolved = r.get("info", info)
            missing = None
            if r["missing"]:
                missing = service.missing_slots(resolved) | set(r["missing"])
            service.remember_slots(resolved, r["eqs"], "read", missing=missing)
            return r

        def done(r):
            self._known_cache = None
            self._read_done(r)

        self._run(work, done, modal_errors=False, retry=lambda sid=slot_id: self._read_single_slot(sid),
                  busy_title=f"Reading {self.slot_name(info, slot)}")

    def _read_done(self, r: dict) -> None:
        resolved = r.get("info")
        idx = self.device_combo.currentIndex()
        if resolved is not None and 0 <= idx < len(self.entries) and self.entries[idx][1].key == resolved.key:
            self.entries[idx] = (self.entries[idx][0], resolved)
        changed = r["slot"] != self.active_slot
        self.current, self.active_slot = r["eq"], r["slot"]
        self._read_at = datetime.now().strftime("%H:%M")
        self._known_cache = None
        info = self.info()
        self._fill_slots(follow_active=changed)
        if r.get("slot_names") and info is not None:
            self._refresh_workspace_slots(info)
        self._dac = dict(r.get("dac") or {})
        self._fill_dac(r["dac"])
        off = info is not None and info.disabled_slot is not None and self.active_slot == info.disabled_slot
        model = info.model if info is not None else "device"
        self.status("The device's EQ is off." if off else f"Read {len(self.current.bands)} bands from {model}.")

    def restyle(self) -> None:
        """The look changed: this tab's own style sheet, its icons, the greyed-out entries of the device list, the slot
        cards and the curves drawn over the graph (the graph itself restyles on its own)."""
        self.setStyleSheet(_qss())
        self.refresh_btn.setIcon(make_icon("refresh", style.TEXT_2, 18))
        for i, (_c, info) in enumerate(self.entries):
            if not info.supported and i < self.device_combo.count():
                self.device_combo.setItemData(i, QColor(style.TEXT_3), Qt.ItemDataRole.ForegroundRole)
        for sid, card in self.slot_cards.items():
            card.restyle(sid == self.selected_id, sid == self.active_slot)
        self._show_selected()

    # ------------------------------------------------------------------ slot cards
    def _fill_slots(self, follow_active: bool = False) -> None:
        info = self.info()
        slots = self.slots_of(info) if info is not None and info.supported else []
        ids = [s.id for s in slots]
        if self.selected_id not in ids or follow_active:
            if self.active_slot in ids:
                self.selected_id = self.active_slot
            elif self.selected_id not in ids:
                self.selected_id = next((s.id for s in slots if s.writable), ids[0] if ids else None)
        self.compare = [i for i in self.compare if i in ids]
        self._known_cache = None   # a rebuild follows reads and writes: pick up what they remembered
        while self.slot_lay.count():
            item = self.slot_lay.takeAt(0)
            w = item.widget()
            if w is not None:
                w.setParent(None)
                w.deleteLater()
        self.slot_cards = {}
        known = self._known(info)
        users = [s for s in slots if s.writable]
        presets = [s for s in slots if not s.writable]
        for s in users:
            self._add_card(info, s, known)
        if presets:
            self._add_presets(info, presets, known)
        self.slot_lay.addStretch(1)
        self._show_selected()

    def _card_eq(self, sid, known):
        if sid == self.active_slot and self.current is not None:
            return self.current
        got = known.get(sid)
        return got[0] if got else None

    def _add_card(self, info, s, known, parent_lay=None) -> SlotCard:
        writable = s.writable
        ok = info.supported and not self.busy
        card = SlotCard(s.id, self.slot_number(info, s), self.slot_name(info, s), self._card_eq(s.id, known),
                        active=s.id == self.active_slot, selected=s.id == self.selected_id,
                        compared=s.id in self.compare, writable=writable, can_activate=ok,
                        can_paste=ok and self.clipboard is not None)
        card.clicked.connect(self.select_slot)
        card.compare_toggled.connect(self.set_compare)
        card.activate_clicked.connect(self.activate)
        card.paste_clicked.connect(self._paste_into)
        card.rename_requested.connect(self.rename)
        (self.slot_lay if parent_lay is None else parent_lay).addWidget(card)
        self.slot_cards[s.id] = card
        return card

    def _add_presets(self, info, presets, known) -> None:
        open_now = any(s.id == self.active_slot or s.id == self.selected_id for s in presets)
        toggle = QToolButton()
        toggle.setObjectName("sectionToggle")
        toggle.setCursor(Qt.CursorShape.PointingHandCursor)
        toggle.setToolButtonStyle(Qt.ToolButtonStyle.ToolButtonTextOnly)
        box = QWidget()
        lay = QVBoxLayout(box)
        lay.setContentsMargins(0, 0, 0, 0)
        lay.setSpacing(6)
        for s in presets:
            self._add_card(info, s, known, lay)
        if not open_now:          # a layout shows it; showing it before then flashes it as its own window
            box.hide()

        def sync_text():
            toggle.setText(("▾  " if box.isVisible() or box.isVisibleTo(self.slot_body) else "▸  ")
                           + f"Built-in presets ({len(presets)})")

        def flip():
            box.setVisible(not box.isVisibleTo(self.slot_body))
            sync_text()

        toggle.clicked.connect(lambda _c=False: flip())
        sync_text()
        self.preset_toggle, self.preset_box = toggle, box
        self.slot_lay.addWidget(toggle, 0, Qt.AlignmentFlag.AlignLeft)
        self.slot_lay.addWidget(box)

    def select_slot(self, slot_id: int) -> None:
        if slot_id == self.selected_id:
            return
        old, self.selected_id = self.selected_id, slot_id
        for sid in (old, slot_id):
            card = self.slot_cards.get(sid)
            if card is not None:
                card.set_selected(sid == slot_id, sid == self.active_slot)
        if slot_id not in self.slot_cards:
            self._fill_slots()
        else:
            self._show_selected()
        self._sync()
        info = self.info()
        if (info is not None and info.supported and not self.busy and self.current is not None
                and not (is_bluetooth(info) and info.params.get("connected") is False)
                and self._slot_eq(info, slot_id) is None):
            self._read_single_slot(slot_id)

    def set_compare(self, slot_id: int, on: bool) -> None:
        if on and slot_id not in self.compare:
            self.compare.append(slot_id)
        elif not on and slot_id in self.compare:
            self.compare.remove(slot_id)
        card = self.slot_cards.get(slot_id)
        if card is not None and card.compare_btn is not None and card.compare_btn.isChecked() != on:
            card.compare_btn.blockSignals(True)
            card.compare_btn.setChecked(on)
            card.compare_btn.blockSignals(False)
        self._show_selected()

    # ------------------------------------------------------------------ the selected slot on the right
    def _show_selected(self) -> None:
        info = self.info()
        slot = self.selected_slot()
        known = self._slot_eq(info, slot.id) if slot is not None else None
        eq = known[0] if known else None
        # title and subtitle
        if info is None:
            self.eq_card.setTitle("Slot")
            self.eq_card.caption_lbl.setVisible(False)
        elif slot is None:
            self.eq_card.setTitle(info.model)
            self.eq_card.caption_lbl.setVisible(False)
        else:
            num = self.slot_number(info, slot)
            name = self.slot_name(info, slot)
            self.eq_card.setTitle(f"Slot {num} · {name}" if num else f"{name} · built-in preset")
            sub = known[1] if known else ("Not read yet — activate it to read it from the device"
                                          if info.supported else "")
            self.eq_card.caption_lbl.setText(sub)
            self.eq_card.caption_lbl.setVisible(bool(sub))
        # empty overlay
        unusable = info is None or not info.supported
        show_empty = eq is None
        self.empty_overlay.setVisible(show_empty)
        if show_empty:
            if info is None:
                self.empty_title.setText("No device selected")
                self.empty_text.setText("")
            elif not info.supported:
                self.empty_title.setText(f"{info.model} isn't supported")
                self.empty_text.setText(info.note)
            else:
                if is_bluetooth(info) and self.current is None:
                    self.empty_title.setText("Bluetooth device not read yet")
                    self.empty_text.setText(
                        "Power on the device and press Connect to read its active EQ."
                        if info.params.get("connected") is False
                        else "Press Read to read its active EQ from the device."
                    )
                else:
                    self.empty_title.setText("This slot hasn't been read yet")
                    self.empty_text.setText("Click this slot or use More ▾ → Read all slots again to read it.")
            self.read_slot_btn.setVisible(not unusable and slot is not None
                                          and not (is_bluetooth(info) and self.current is None))
        # the graph and the table
        shown = eq if eq is not None else HwEq(())
        manual = service.to_manual_eq(shown)
        self.graph.redraw(manual, -1, None)
        self._draw_overlays(info, slot)
        bands = shown.bands
        self.bands_tbl.setRowCount(len(bands))
        for r, b in enumerate(bands):
            for c, text in enumerate((str(r + 1), b.type, f"{b.fc:.0f} Hz", f"{b.gain:+.1f} dB", f"{b.q:.2f}",
                                      "on" if b.enabled else "off")):
                self.bands_tbl.setItem(r, c, QTableWidgetItem(text))
        self.tile_pre.set(f"{shown.pregain:+.1f} dB" if eq is not None else "–")
        self.tile_bands.set(str(len(bands)) if eq is not None else "–")
        act = info.slot(self.active_slot) if info and self.active_slot is not None else None
        if act is not None:
            self.tile_slot.set(self.slot_name(info, act))
        elif info is not None and self.active_slot is not None and self.active_slot == info.disabled_slot:
            self.tile_slot.set("EQ off")
        else:
            self.tile_slot.set("–" if self.active_slot is None else str(self.active_slot))

    def _draw_overlays(self, info, slot) -> None:
        """Compared slots as thin coloured curves, the active slot dashed while another one is shown."""
        curves = []   # (ydata, colour, dashed, width)
        legend = []
        if info is not None and slot is not None:
            legend.append(LegendChip(self.slot_name(info, slot), style.ACCENT))
            if self.active_slot is not None and self.active_slot != slot.id and self.current is not None:
                act = info.slot(self.active_slot)
                curves.append((eq_curve(self.current), style.TEXT_2, True, 1.8))
                legend.append(LegendChip(f"{self.slot_name(info, act) if act else 'Active'} (active)",
                                         style.TEXT_2, dashed=True))
            palette = compare_colours()
            ids = [s.id for s in info.slots]
            for sid in self.compare:
                if sid == slot.id or sid == self.active_slot:
                    continue  # already drawn: the shown slot solid, the active one dashed
                got = self._slot_eq(info, sid)
                if got is None:
                    continue
                colour = palette[ids.index(sid) % len(palette)]
                curves.append((eq_curve(got[0]), colour, False, 1.6))
                chip = LegendChip(self.slot_name(info, info.slot(sid)), colour, removable=True)
                chip.removed.connect(lambda _c=False, sid=sid: self.set_compare(sid, False))
                legend.append(chip)
        while len(self._over_items) < len(curves):
            item = pg.PlotDataItem()
            item.setZValue(2.5)
            self.graph.plot.addItem(item)
            self._over_items.append(item)
        for i, item in enumerate(self._over_items):
            if i < len(curves):
                y, colour, dashed, width = curves[i]
                pen = pg.mkPen(colour, width=width, style=Qt.PenStyle.DashLine if dashed else Qt.PenStyle.SolidLine)
                item.setData(dsp.FREQ_GRID, y)
                item.setPen(pen)
                item.setVisible(True)
            else:
                item.setVisible(False)
        while self.legend_row.count():
            w = self.legend_row.takeAt(0).widget()
            if w is not None:
                w.setParent(None)
                w.deleteLater()
        for chip in legend:
            self.legend_row.addWidget(chip)
        self.legend_row.addStretch(1)
        self.legend_box.setVisible(len(legend) > 1)

    def _fill_dac(self, dac: dict) -> None:
        while self.dac_row.count():
            item = self.dac_row.takeAt(0)
            if item.widget() is not None:
                item.widget().deleteLater()
        self.dac_boxes = {}
        self.dac_card.setVisible(bool(dac))
        for name, value in dac.items():
            self.dac_row.addWidget(label(DAC_LABELS.get(name, name)))
            box = QComboBox()
            options = DAC_OPTIONS.get(name) or [(value, str(value))]
            for v, text in options:
                box.addItem(text, v)
            idx = box.findData(value)
            if idx < 0:
                box.addItem(str(value), value)
                idx = box.count() - 1
            box.setCurrentIndex(idx)
            box.currentIndexChanged.connect(lambda _i, n=name, b=box: self._set_dac(n, b.currentData()))
            self.dac_row.addWidget(box)
            self.dac_boxes[name] = box
        self.dac_row.addStretch(1)

    def _set_dac(self, name: str, value, record: bool = True, on_success=None) -> None:
        info = self.info()
        if info is None or not info.supported:
            return
        what = DAC_LABELS.get(name, name)
        self.status(f"Setting {what}…")
        old = self._dac.get(name, {}).get("value") if isinstance(self._dac.get(name), dict) else self._dac.get(name)

        def work(drv):
            with service.device_lock(info.key):
                drv.set_dac_setting(name, value)
                r = service.read_active_slot(drv, info)
                service.remember_slots(r.get("info", info), r["eqs"], "read")
                return r

        def done(r):
            if on_success is not None:
                on_success()
            self._read_done(r)
            self.status(f"{what} changed.")
            if record and old is not None and old != value:
                self._push_undo(f"set {what} back",
                                lambda on_success=None: self._set_dac(name, old, record=False, on_success=on_success))

        def revert(_msg):
            box = self.dac_boxes.get(name)
            if box is not None and old is not None:
                idx = box.findData(old)
                if idx >= 0:
                    box.blockSignals(True)
                    box.setCurrentIndex(idx)
                    box.blockSignals(False)

        self._run(work, done, on_error=revert)

    # ------------------------------------------------------------------ slots
    def activate(self, slot_id: int | None = None, record: bool = True, on_success=None) -> None:
        info = self.info()
        slot = info.slot(slot_id) if info is not None and slot_id is not None else self.selected_slot()
        if info is None or slot is None or self.busy:
            return
        self.status(f"Activating {slot.name}…")
        prev = self.active_slot
        slot_labels = {s.id: self.slot_name(info, s) for s in info.slots}
        if info.disabled_slot is not None:
            slot_labels[info.disabled_slot] = "EQ off"

        def work(drv):
            with service.device_lock(info.key):
                drv.select_slot(slot.id)
                got = drv.read_slot()
                if got is not None and got != slot.id:
                    stayed = slot_labels.get(got) or (
                        drv.info.slot(got).name if drv.info.slot(got) else f"slot {got}"
                    )
                    raise DeviceError(f"{drv.info.model} didn't switch to {slot.name}: it stayed on {stayed}.")
                r = service.read_active_slot(drv, info)
                service.remember_slots(r.get("info", info), r["eqs"], "read")
                return r

        def done(r):
            if on_success is not None:
                on_success()
            self.selected_id = slot.id
            self._read_done(r)
            if record and prev is not None and prev != slot.id and not info.params.get("no_select_back"):
                self._push_undo(self._back_to_text(info, prev),
                                lambda on_success=None: self._go_back_to(prev, on_success=on_success))

        self._run(work, done)

    def _back_to_text(self, info, slot_id) -> str:
        return "turn the EQ back off" if slot_id == info.disabled_slot else \
            f"switch back to {self.slot_label(info, slot_id)}"

    def _go_back_to(self, slot_id, on_success=None) -> None:
        """Undo a slot change: re-select the slot that was playing (the "EQ off" slot included)."""
        info = self.info()
        if info is None:
            return
        if slot_id == info.disabled_slot:
            self.set_enabled(False, record=False, on_success=on_success)
        else:
            self.activate(slot_id, record=False, on_success=on_success)

    def slot_label(self, info, slot_id: int) -> str:
        if slot_id == info.disabled_slot:
            return "EQ off"
        s = info.slot(slot_id)
        return self.slot_name(info, s) if s else f"slot {slot_id}"

    def _eq_switch_toggled(self, on: bool) -> None:
        if not self.busy:
            self.set_enabled(on)

    def set_enabled(self, on: bool, record: bool = True, on_success=None) -> None:
        self.status("Turning the EQ " + ("on…" if on else "off…"))
        info, prev = self.info(), self.active_slot

        def work(drv):
            service.set_enabled(drv, info, on)
            r = service.read_active_slot(drv, info)
            service.remember_slots(r.get("info", info), r["eqs"], "read")
            return r

        def done(r):
            if on_success is not None:
                on_success()
            self._read_done(r)
            if record and info is not None and prev is not None and prev != r["slot"]:
                self._push_undo(self._back_to_text(info, prev),
                                lambda on_success=None: self._go_back_to(prev, on_success=on_success))

        self._run(work, done)

    def _refresh_workspace_slots(self, info) -> None:
        for ws in (self.workspaces or {}).values():
            fn = getattr(ws, "_refresh_device_slots", None)
            if callable(fn):
                fn()

    def _set_slot_naming_mode(self, mode: str) -> None:
        clean = mode if mode in ui_settings.SLOT_NAMING_MODES else "auto"
        ui_settings.save_slot_naming_mode(clean)
        combo = getattr(self, "naming_mode_combo", None)
        if combo is not None:
            idx = combo.findData(clean)
            if idx >= 0 and combo.currentIndex() != idx:
                combo.blockSignals(True)
                combo.setCurrentIndex(idx)
                combo.blockSignals(False)

    def _prompt_slot_name(self, info, slot, current: str) -> tuple[str, bool]:
        if QInputDialog.getText is not _ORIG_INPUT_GET_TEXT:
            hw_limit = service.hardware_slot_name_limit(info)
            prompt = (
                f"Name for {slot.name} on {info.model} (saved to device, up to {hw_limit} chars; empty = default):"
                if hw_limit > 0
                else f"Name for {slot.name} on {info.model} (kept on this computer only; empty = default):"
            )
            return QInputDialog.getText(self, "Rename slot", prompt, text=current)
        dlg = SlotRenameDialog(info, slot, current, self)
        if dlg.exec() == QDialog.DialogCode.Accepted:
            return dlg.entered_name, True
        return "", False

    def rename(self, slot_id: int | None = None) -> None:
        info = self.info()
        slot = info.slot(slot_id) if info is not None and slot_id is not None else self.selected_slot()
        if info is None or slot is None:
            return
        hw_limit = service.hardware_slot_name_limit(info)
        text, ok = self._prompt_slot_name(info, slot, self.slot_name(info, slot))
        if not ok:
            return
        wanted = service.sanitize_slot_name(text, info)
        try:
            save_slot_name(info.key, slot.id, wanted)
        except OSError as e:
            self.status(str(e))
            return
        self._fill_slots()
        self._sync()
        self._refresh_workspace_slots(info)
        can_reach = (info.params.get("connected", True) is not False or self.current is not None
                     or info.params.get("bt") == "ble")
        if hw_limit > 0 and slot.writable and not self.busy and can_reach:
            self.status(f"Saving name for {slot.name} on {info.model}…")

            def work(drv):
                return service.write_slot_name(drv, info, slot.id, wanted)

            def done(res):
                stored, pushed = res
                self._fill_slots()
                self._sync()
                self._refresh_workspace_slots(info)
                if pushed:
                    label_txt = stored or slot.name
                    self.status(f"Saved slot name '{label_txt}' on {info.model}.")

            def failed(msg):
                self.status(f"Saved name locally; couldn't push to {info.model}: {msg}")

            self._run(work, done, on_error=failed)

    def _on_quick_tab(self, idx: int) -> None:
        self.quick_stack.setCurrentIndex(idx)
        if idx == 1:
            self._populate_presets_list(reload_disk=True)
        elif idx == 2:
            self._populate_recent_list()
        self._sync_quick_buttons()

    def _preset_library(self) -> presets.Library:
        lib = getattr(self.eq_editor, "presets", None)
        if lib is None:
            if not hasattr(self, "_own_presets"):
                self._own_presets = presets.Library()
            lib = self._own_presets
        return lib

    def refresh_quick_load(self) -> None:
        """Reload Saved Presets and Recent EQ history lists and refresh Current source labels."""
        if not hasattr(self, "quick_stack"):
            return
        self._populate_presets_list(reload_disk=True)
        self._populate_recent_list()
        self._sync_quick_buttons()

    def _populate_presets_list(self, reload_disk: bool = False) -> None:
        prev_item = self.preset_list.currentItem()
        prev_preset = prev_item.data(Qt.ItemDataRole.UserRole) if prev_item is not None else None
        prev_id = getattr(prev_preset, "id", None)
        lib = self._preset_library()
        if reload_disk and not getattr(lib, "_blocked", None):
            lib.load()
        query = self.preset_search.text()
        items = lib.list("all", query)
        items.sort(key=lambda p: (not p.favourite, p.name.casefold(), p.name))
        self.preset_list.clear()
        selected_row = 0
        for idx, p in enumerate(items):
            star = "★ " if p.favourite else ""
            nb = len(p.eq.get("bands", []))
            pre = float(p.eq.get("preamp", 0.0))
            it = QListWidgetItem(f"{star}{p.name}  ·  {nb} band{'s' if nb != 1 else ''} · {db_text(pre)}")
            it.setData(Qt.ItemDataRole.UserRole, p)
            self.preset_list.addItem(it)
            if prev_id is not None and p.id == prev_id:
                selected_row = idx
        if items:
            self.preset_list.setCurrentRow(selected_row)
        else:
            msg = ("No saved presets match." if query.strip()
                   else "No saved presets yet — save one in the EQ editor or Preset library.")
            empty = QListWidgetItem(msg)
            empty.setData(Qt.ItemDataRole.UserRole, None)
            empty.setFlags(empty.flags() & ~Qt.ItemFlag.ItemIsEnabled & ~Qt.ItemFlag.ItemIsSelectable)
            self.preset_list.addItem(empty)
        self._sync_quick_buttons()

    def _populate_recent_list(self) -> None:
        entries = eq_history.load_history()
        self.recent_list.clear()
        self._recent_write_btns: list[QPushButton] = []
        source_labels = {"match": "Match", "device_write": "DAC write", "editor": "Editor"}
        for entry in entries:
            it = QListWidgetItem()
            it.setData(Qt.ItemDataRole.UserRole, entry)
            row_w = QWidget()
            hl = QHBoxLayout(row_w)
            hl.setContentsMargins(6, 4, 6, 4)
            hl.setSpacing(8)
            txt = QVBoxLayout()
            txt.setContentsMargins(0, 0, 0, 0)
            txt.setSpacing(1)
            title_lbl = label(entry.label, "quickTitle")
            title_lbl.setMinimumWidth(0)
            txt.addWidget(title_lbl)
            when = stamp_text(entry.created)
            src = source_labels.get(entry.source, entry.source)
            meta_parts = [p for p in (src, when, f"{entry.band_count} band{'s' if entry.band_count != 1 else ''}") if p]
            meta_lbl = label(" · ".join(meta_parts), "quickMeta")
            meta_lbl.setMinimumWidth(0)
            txt.addWidget(meta_lbl)
            hl.addLayout(txt, 1)
            wbtn = button("Write to slot", lambda e=entry: self._write_recent_entry(e), "tinted",
                          "Fit this recent EQ and write it to the selected slot")
            hl.addWidget(wbtn)
            self._recent_write_btns.append(wbtn)
            it.setSizeHint(row_w.sizeHint())
            self.recent_list.addItem(it)
            self.recent_list.setItemWidget(it, row_w)
        if not entries:
            empty = QListWidgetItem("No recent matches or DAC writes yet.")
            empty.setData(Qt.ItemDataRole.UserRole, None)
            empty.setFlags(empty.flags() & ~Qt.ItemFlag.ItemIsEnabled & ~Qt.ItemFlag.ItemIsSelectable)
            self.recent_list.addItem(empty)
        self._sync_quick_buttons()

    def _sync_quick_buttons(self) -> None:
        if not hasattr(self, "quick_card"):
            return
        info = self.info()
        slot = self.selected_slot()
        ok = info is not None and info.supported and not self.busy
        writable_slot = info is not None and info.supported and slot is not None and slot.writable
        writable = ok and slot is not None and slot.writable
        name = self.slot_name(info, slot) if info is not None and slot is not None else "slot"
        btn_text = f"Write to {name}" if writable_slot else "Write to slot"
        num = self.slot_number(info, slot) if info is not None and slot is not None else ""
        if info is None or not info.supported:
            self.quick_card.caption_lbl.setText("Connect a supported device to write")
        elif slot is None or not slot.writable:
            self.quick_card.caption_lbl.setText("Pick a USER slot to write")
        else:
            self.quick_card.caption_lbl.setText(f"Target: Slot {num} · {name}" if num else f"Target: {name}")
        self.quick_card.caption_lbl.setVisible(True)

        ed = self.eq_editor.model
        nb = len(ed.bands)
        has_editor = nb > 0 or abs(ed.preamp) > 1e-6
        self.ql_editor_desc.setText(
            f"{nb} band{'s' if nb != 1 else ''} · {db_text(ed.preamp)}" if nb
            else (f"Preamp {db_text(ed.preamp)}" if has_editor else "Empty")
        )
        self.write_btn.setEnabled(writable and has_editor)
        if info is not None and info.supported and slot is not None and not slot.writable:
            self.write_btn.setToolTip(f"{name} is a built-in preset and can't be overwritten. Pick a USER slot.")
        elif not has_editor:
            self.write_btn.setToolTip("Add bands in the EQ editor first (or use Reset to flat)")
        else:
            self.write_btn.setToolTip("Fit the EQ editor's EQ to this device and write it to the selected slot")

        iem_ws = self.workspaces.get(squig.KIND_IEM)
        iem_f = iem_ws.active_filters() if iem_ws is not None else []
        ni = len(iem_f)
        self.ql_iem_desc.setText(f"{iem_ws.profile_name()} · {ni} band{'s' if ni != 1 else ''}" if iem_f else "No IEM fit yet")
        self.ql_iem_btn.setEnabled(writable and bool(iem_f))
        self.ql_iem_btn.setText(btn_text)

        hp_ws = self.workspaces.get(squig.KIND_HEADPHONE)
        hp_f = hp_ws.active_filters() if hp_ws is not None else []
        nh = len(hp_f)
        self.ql_hp_desc.setText(f"{hp_ws.profile_name()} · {nh} band{'s' if nh != 1 else ''}" if hp_f else "No headphone fit yet")
        self.ql_hp_btn.setEnabled(writable and bool(hp_f))
        self.ql_hp_btn.setText(btn_text)

        cb = self.clipboard
        self.ql_clip_desc.setText(meta_text(cb) if cb is not None else "Empty")
        self.ql_clip_btn.setEnabled(writable and cb is not None)
        self.ql_clip_btn.setText(btn_text)

        cur = self.preset_list.currentItem()
        has_preset = cur is not None and cur.data(Qt.ItemDataRole.UserRole) is not None
        self.preset_write_btn.setEnabled(writable and has_preset)
        self.preset_write_btn.setText(btn_text)

        for btn in getattr(self, "_recent_write_btns", ()):
            btn.setEnabled(writable)
            btn.setText(btn_text)

    @staticmethod
    def _eq_for_fit(eq_dict: dict):
        bands = eq_dict.get("bands", [])
        if all(b.get("type") in service.TYPE_WORDS for b in bands):
            return HwEq(
                tuple(HwBand(str(b["type"]), float(b["fc"]), float(b["gain"]), float(b["q"]),
                             bool(b.get("enabled", True))) for b in bands),
                float(eq_dict.get("preamp", eq_dict.get("pregain", 0.0))),
            )
        return [PEQFilter(b["type"], float(b["fc"]), float(b["gain"]), float(b["q"]))
                for b in bands if b.get("enabled", True)]

    def _write_selected_preset(self) -> None:
        item = self.preset_list.currentItem()
        preset = item.data(Qt.ItemDataRole.UserRole) if item is not None else None
        if preset is None:
            return
        self._write(preset.manual_eq(), preset.name)

    def _on_recent_double_click(self, item: QListWidgetItem) -> None:
        entry = item.data(Qt.ItemDataRole.UserRole) if item is not None else None
        if entry is not None:
            self._write_recent_entry(entry)

    def _write_recent_entry(self, entry: eq_history.HistoryEntry) -> None:
        self._write(self._eq_for_fit(entry.eq), entry.label)

    # ------------------------------------------------------------------ EQ transfer
    def open_in_editor(self) -> None:
        eq = self._selected_eq()
        if eq is None:
            return
        dropped = [b for b in eq.bands if b.type not in ("PK", "LSC", "HSC")]
        self.eq_editor._replace(service.to_manual_eq(eq))
        self.open_editor()
        extra = f" ({len(dropped)} low-pass/high-pass/other band(s) can't be edited there and were left out)" \
            if dropped else ""
        self.status("Opened the device's EQ in the EQ editor." + extra)

    def copy_eq(self) -> None:
        eq = self._selected_eq()
        if eq is not None:
            self.clipboard = eq
            self.status(f"Copied {len(eq.bands)} bands. Select a slot and press Paste.")
            self._sync()

    def paste_eq(self) -> None:
        if self.clipboard is None:
            return
        self._write(self.clipboard, "Copied EQ")

    def _paste_into(self, slot_id: int) -> None:
        self.selected_id = slot_id
        self._fill_slots()
        self._sync()
        self.paste_eq()

    def write_editor(self) -> None:
        self._write(self.eq_editor.model, "EQ editor")

    def send_editor_eq(self) -> None:
        """Entry point for the Preset library's Send to DAC: the editor already holds the EQ. With a supported device
        this is the usual Write flow (fit preview, confirm, write, read back); without one it only says where the EQ is."""
        info = self.info()
        if info is None or not info.supported:
            self.status("The EQ is in the EQ editor, ready to write. Connect a supported device, "
                        "then press Write to slot.")
            return
        self.write_editor()

    def write_fit(self, kind: str, slot_id: int | None = None) -> None:
        """Write a workspace's fit to the selected device. Looks for the device again first, and writes only if the same
        device is still selected and writable; the fit is read after that look, so the one on screen is the one written."""
        ws = self.workspaces.get(kind)
        name = "IEM" if kind == squig.KIND_IEM else "headphone"
        if self.busy:
            self.status("Device EQ is busy. Try again in a moment.")
            return

        def identity(info):
            return (info.key, any(sl.writable for sl in info.slots)) if info is not None else None

        before = self.info()
        before_id = identity(before)
        before_name = before.model if before is not None else "The device"

        def write_now():
            info = self.info()
            if before_id is None or identity(info) != before_id:
                if before_id is not None and info is None:
                    self.status(f"{before_name} is no longer connected. Nothing was written.")
                else:
                    self.status("The connected device changed \u2014 check Fit EQ's Device list and press Send to device again.")
                return
            if self.busy:
                self.status("Device EQ is busy. Try again in a moment.")
                return
            filters = ws.active_filters() if ws is not None else []
            if not filters:
                self.status(f"No {name} fit yet: fit an EQ on the {name} tab first.")
                return
            if not info.supported or not before_id[1]:
                self.status(f"{info.model} has no slot that can be written. Nothing was written.")
                return
            target_slot = info.slot(slot_id) if slot_id is not None else None
            if target_slot is not None and target_slot.writable:
                self.selected_id = target_slot.id
                self._fill_slots()
            self._write(list(filters), ws.profile_name() if ws is not None else f"Last {name} fit", slot=target_slot)

        self.status("Looking for the device\u2026")
        self._scan(quiet=False, after=write_now)

    @staticmethod
    def _has_bands(eq) -> bool:
        return bool(getattr(eq, "bands", eq))

    def _write(self, eq, what: str, slot=None) -> None:
        """Plan the fit of `eq` (a ManualEq, HwEq, or a list of PEQFilters) off the GUI thread, preview it, then write."""
        info, slot = self.info(), slot or self.selected_slot()
        if self.busy:
            self.status("Device EQ is busy. Try again in a moment.")
            return
        if info is None or not info.supported:
            self.status("No supported device is selected. Nothing was written.")
            return
        if slot is None:
            self.status("Pick a slot on the device first. Nothing was written.")
            return
        if not slot.writable:
            self.status(f"{self.slot_name(info, slot)} is read-only. Pick another slot.")
            return
        if not self._has_bands(eq):
            self.status("There is nothing to write: add a band first.")
            return
        self.busy = True
        self._sync()
        self.status("Fitting to the device…")
        bt = is_bluetooth(info)
        current_eq = self.current

        def job(_report, should_stop):
            try:
                return ("ok", service.plan_fit(eq, info, should_stop, current_eq=current_eq))
            except DeviceError as e:
                return ("error", plain_error(e, bluetooth=bt))

        def finished(result):
            self.busy = False
            kind, value = result
            self._sync()
            if kind == "error":
                self._fail(value)
            else:
                self._preview(value, slot, what)

        def crashed(msg):
            self.busy = False
            self._fail(msg)
            self._sync()

        self.runner.start(CHANNEL, job, finished, crashed)

    def _preview(self, plan, slot, what: str) -> None:
        info = self.info()
        if info is None:
            return
        if not plan.device.bands:
            self.status("There is nothing to write: add a band first.")
            return
        name = self.slot_name(info, slot)
        writable_slots = [(s.id, self.slot_name(info, s)) for s in self.slots_of(info) if s.writable]
        dlg = FitDialog(
            plan, info, name, self, slots=writable_slots, selected_slot_id=slot.id,
            suggested_name=what, naming_mode=ui_settings.load_slot_naming_mode(),
            on_naming_mode_changed=self._set_slot_naming_mode,
        )
        dlg.exec()
        chosen = info.slot(dlg.selected_slot_id) if dlg.selected_slot_id is not None else slot
        if chosen is None or not chosen.writable:
            chosen = slot
        if dlg.choice == EDITOR:
            self.eq_editor._replace(service.to_manual_eq(plan.device))
            self.open_editor()
            self.status("Opened the device version in the EQ editor. Nothing was written.")
        elif dlg.choice == WRITE:
            if chosen.id != self.selected_id:
                self.selected_id = chosen.id
                self._fill_slots()
            self._do_write(plan.device, chosen, what=what, new_slot_name=dlg.chosen_slot_name)
        else:
            self.status("Nothing was written.")

    def _do_write(self, fitted: HwEq, slot, what: str = "", new_slot_name: str | None = None) -> None:
        info = self.info()
        if info is None or not info.supported:
            return
        self.status(f"Writing to {info.model}…")

        def work(drv):
            with service.device_lock(info.key):
                res = service.write_with_backup(drv, info, fitted, slot.id)
                if new_slot_name is not None:
                    try:
                        stored, pushed = service.write_slot_name(drv, info, slot.id, new_slot_name)
                        res["renamed_to"] = stored
                        res["renamed_hw"] = pushed
                    except Exception as e:  # noqa: BLE001 - EQ write already succeeded
                        res["rename_error"] = str(e)
                res.update(service.state_after_write(drv, info, slot.id, res["read_back"]))
                return res

        prev = self.active_slot

        def done(r):
            self._known_cache = None
            self._write_done(r)
            if "renamed_to" in r:
                self._refresh_workspace_slots(info)
            name = self.slot_name(info, slot)
            undo_label = f"put back what {name} held before the write"
            self._push_write_undo(r["backup"], slot.id, prev, undo_label)
            if r["verified"] and what != "Reset to flat":
                base = what.split(" → ", 1)[0].strip() if what else ""
                hist_label = f"{base} → {info.model} ({name})" if base else f"{info.model} ({name})"
                try:
                    eq_history.record_eq(hist_label, fitted, source="device_write")
                except OSError:
                    pass
                self.refresh_quick_load()

        self._run(work, done)

    def _write_done(self, r: dict) -> None:
        self._read_done(r)
        if r["verified"]:
            if r.get("rename_error"):
                self.status(f"Written and checked, but couldn't rename slot on device: {r['rename_error']}. "
                            f"Backup: {r['backup']}")
            elif r.get("renamed_hw") and r.get("renamed_to"):
                self.status(f"Written and checked · slot renamed to '{r['renamed_to']}' on device. "
                            f"Backup: {r['backup']}")
            elif r.get("renamed_to"):
                self.status(f"Written and checked · slot labelled '{r['renamed_to']}'. Backup: {r['backup']}")
            else:
                self.status(f"Written and checked: the device stores what was sent. Backup: {r['backup']}")
        else:
            msg = ("The EQ was written, but the device reports different values:\n- " + "\n- ".join(r["diffs"])
                   + f"\n\nThe previous EQ is saved in {r['backup']} (use Restore backup).")
            self.status("Written, but the check found differences.")
            QMessageBox.warning(self, "Device EQ", plain(msg))
        if not r.get("state_available", True):
            self.status("The EQ was written, but the device's state couldn't be read afterwards. Press Refresh. "
                        f"Backup: {r['backup']}")

    def restore(self, confirm: bool = True, then_slot: int | None = None, backup_path: str | None = None,
                on_success=None) -> None:
        """Write a backup back into its slot. `then_slot`: the slot to make active afterwards (an undo of a
        write puts back the one that was playing before it)."""
        info = self.info()
        if info is None or not info.supported:
            return
        if confirm:
            answer = QMessageBox.question(self, "Restore backup",
                                          f"Write the last backup of {info.model} back to the slot it came from?",
                                          QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
                                          QMessageBox.StandardButton.No)
            if answer != QMessageBox.StandardButton.Yes:
                return
        self.status("Restoring…")

        def work(drv):
            with service.device_lock(info.key):
                if backup_path is not None:
                    res = service.restore_backup_file(drv, info, backup_path, then_slot=then_slot)
                else:
                    res = service.restore_last_backup(drv, info)
                    if then_slot is not None and then_slot != res.get("slot"):
                        try:
                            if then_slot == info.disabled_slot:
                                service.set_enabled(drv, info, False)
                            elif info.slot(then_slot) is not None:
                                drv.select_slot(then_slot)
                            else:
                                drv.put_back(then_slot)    # a factory preset (BTR17 over Bluetooth)
                        except (DeviceError, OSError) as e:     # the restore itself is done
                            res["warnings"].append(f"The previous slot couldn't be selected again: {e}")
                res["restored_slot"] = res["slot"]
                res.update(service.state_after_write(drv, info, res["slot"], res["read_back"]))
                return res

        def done(r):
            if on_success is not None:
                on_success()
            self._known_cache = None
            self._read_done(r)
            if r["verified"]:
                restored_name = self.slot_label(info, r["restored_slot"])
                self.status(f"Restored the backup into {restored_name} and checked it.")
            else:
                QMessageBox.warning(self, "Device EQ", "The backup was written, but the device reports different "
                                    "values:\n- " + "\n- ".join(r["diffs"]))
            if not r.get("state_available", True):
                self.status("The backup was written, but the device's state couldn't be read afterwards. "
                            "Press Refresh.")
            elif r.get("warnings"):
                self.status(" ".join(r["warnings"]))

        self._run(work, done)

    # ------------------------------------------------------------------ undo / reset
    def _push_undo(self, text: str, fn) -> None:
        info = self.info()
        if info is None:
            return
        self._undo.append((info.key, text, fn))
        del self._undo[:-20]
        self._sync()

    def _push_write_undo(self, backup_path: str, slot_id: int, then_slot: int | None, text: str) -> None:
        info = self.info()
        if info is None:
            return
        self._undo.append((info.key, text, (str(backup_path), slot_id, then_slot, text)))
        del self._undo[:-20]
        self._sync()

    def _undo_top(self, info):
        if info is None:
            return None
        return next((u for u in reversed(self._undo) if u[0] == info.key), None)

    def _pop_undo(self, entry) -> None:
        if entry in self._undo:
            self._undo.remove(entry)

    def undo(self) -> None:
        """Undo the last device action on this device (switching slots, EQ on/off, a DAC setting, a write)."""
        info = self.info()
        top = self._undo_top(info)
        if top is None or self.busy:
            return
        self.status(f"Undo: {top[1]}…")
        payload = top[2]
        if isinstance(payload, tuple):
            backup_path, _slot_id, then_slot, _label = payload
            self.restore(confirm=False, then_slot=then_slot, backup_path=backup_path,
                         on_success=lambda t=top: self._pop_undo(t))
        else:
            payload(on_success=lambda t=top: self._pop_undo(t))

    def reset_slot(self) -> None:
        """Write a flat EQ (no boost or cut) to the selected USER slot, after a confirmation. Undo puts it back."""
        info, slot = self.info(), self.selected_slot()
        if info is None or slot is None or not slot.writable or self.busy:
            return
        name = self.slot_name(info, slot)
        answer = QMessageBox.question(self, "Reset slot", f"Make {name} flat (no EQ)? Its current EQ is backed up "
                                      "first, and Undo puts it back.",
                                      QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
                                      QMessageBox.StandardButton.No)
        if answer != QMessageBox.StandardButton.Yes:
            return
        self._do_write(HwEq((HwBand("PK", 1000.0, 0.0, 1.0),), 0.0), slot, what="Reset to flat")

    # ------------------------------------------------------------------ report
    def device_report(self) -> str:
        info, cand = self.info(), self.candidate()
        if info is None or cand is None:
            return "No device selected."
        if is_bluetooth(info):
            bt_kind = str(info.params.get("bt") or "bt").upper()
            conn = info.params.get("connected")
            conn_str = "Connected" if conn is True else ("Paired (offline)" if conn is False else "Paired")
            addr = info.params.get("address") or cand.serial
            lines = [f"Device: {info.model}", f"Connection: Bluetooth ({bt_kind})",
                     f"Address: {addr}", f"Status: {conn_str}",
                     f"Product: {info.product}", f"Family: {info.family}",
                     f"Supported: {'yes' if info.supported else 'no'}" + (f" ({info.note})" if info.note else ""),
                     f"Key: {info.key}", f"Active slot: {self.active_slot}", ""]
        else:
            lines = [f"Device: {info.model}", f"VID:PID: {ids_text(info)}", f"Product: {info.product}",
                     f"Manufacturer: {cand.manufacturer}", f"Family: {info.family}",
                     f"Supported: {'yes' if info.supported else 'no'}" + (f" ({info.note})" if info.note else ""),
                     f"HID interface: {cand.interface}, usage page 0x{cand.usage_page:04X}",
                     f"Key: {info.key}", f"Active slot: {self.active_slot}", ""]
        with self._pkt_lock:
            live = self._live
            recorded = self._packets.get(info.key)
        if live is not None and live[0] == info.key:
            lines.append("(still running)\n" + packet_report(live[1]))
        else:
            lines.append(recorded or "No packets recorded yet (press Read).")
        return "\n".join(lines)

    def dump_for_support(self) -> None:
        """Gather the support dump of the selected device (supported or not) off the UI thread and show it."""
        cand = self.candidate()
        if cand is None or self.busy:
            return
        if cand.path.startswith("bt:"):
            self.status("The support dump is for USB devices. Use Copy device report for a Bluetooth device.")
            return
        self.busy = True
        self.status("Reading the device for a support dump (a few seconds)...")
        self._sync()

        def job(_report, _stop):
            tr, problem = None, ""
            try:
                ifaces = self._list_interfaces(cand.vid, cand.pid)
                chosen = probe.choose_interface(ifaces, cand.vid, cand.path)
                for i in ifaces:
                    i["probed"] = i is chosen
                data = {"vid": cand.vid, "pid": cand.pid, "product": cand.product, "manufacturer": cand.manufacturer,
                        "serial": cand.serial, "interface": cand.interface, "usage_page": cand.usage_page,
                        "interfaces": [{k: i.get(k) for k in ("interface", "usage_page", "usage", "descriptor",
                                                              "probed")} for i in ifaces]}
                try:
                    tr = self._open(dataclasses.replace(cand, path=chosen["path"]) if chosen else cand)
                except (DeviceError, OSError) as e:
                    problem = f"The device could not be opened for probing ({e}). Is another program using it?\n\n"
                out = probe.dump(data, chosen.get("descriptor") if chosen else None, tr)
                return ("ok", {**out, "text": problem + out["text"], "vid": cand.vid, "pid": cand.pid})
            except Exception as e:  # noqa: BLE001 - shown as a message, never a crash
                return ("error", f"The support dump failed: {type(e).__name__}: {e}")
            finally:
                if tr is not None:
                    tr.close()

        def finished(result):
            self.busy = False
            kind, value = result
            if kind == "error":
                self._fail(value)
            else:
                self.status("Support dump ready.")
                DumpDialog(value["text"], f"squigmatch-dump-{value['vid']:04x}-{value['pid']:04x}.txt", self).exec()
            self._sync()

        def crashed(msg):
            self.busy = False
            self._fail(msg)
            self._sync()

        self.runner.start(CHANNEL, job, finished, crashed)

    def copy_report(self) -> None:
        QApplication.clipboard().setText(self.device_report())
        self.status("Device report copied. Paste it into a bug report.")

    # ------------------------------------------------------------------ visibility and shutdown
    def showEvent(self, event):
        super().showEvent(event)
        self.hidden_timer.stop()
        if self.timer.interval() > 0:
            self.timer.start()
        if self._needs_read and not self.busy:
            self._needs_read = False
            info = self.info()
            if info is not None and info.supported and not (is_bluetooth(info) and info.params.get("connected") is False):
                self.read(modal_errors=False)
        self.refresh_quick_load()
        if not self.entries:
            self._scan(quiet=True)
        elif not self._hid_available():
            self.hid_lbl.setVisible(True)

    def hideEvent(self, event):
        super().hideEvent(event)
        self.timer.stop()
        if self.hidden_timer.interval() > 0 and not self._shut:
            self.hidden_timer.start()

    def shutdown(self) -> None:
        self._shut = True
        self.timer.stop()
        self.hidden_timer.stop()
        self.runner.shutdown(timeout_ms=3000)
