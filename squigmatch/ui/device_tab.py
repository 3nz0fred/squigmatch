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
import importlib.util
import functools
from datetime import datetime

import numpy as np
import pyqtgraph as pg
from PyQt6.QtCore import QPointF, QRectF, QSize, QTimer, Qt, pyqtSignal
from PyQt6.QtGui import QAction, QColor, QIcon, QPainter, QPainterPath, QPen, QPixmap
from PyQt6.QtWidgets import (
    QAbstractItemView, QApplication, QComboBox, QDialog, QFileDialog, QFrame, QHBoxLayout, QHeaderView, QInputDialog, QLabel, QMenu,
    QMessageBox, QPlainTextEdit, QPushButton, QScrollArea, QSizePolicy, QStackedLayout, QStackedWidget, QTableWidget,
    QTableWidgetItem, QToolButton, QVBoxLayout, QWidget,
)

from .. import dsp, squig
from ..dsp import PEQFilter
from ..hwpeq import discovery, probe, service
from ..hwpeq.driver import driver_for
from ..hwpeq.model import DeviceError, DeviceTimeout, HwBand, HwEq
from ..hwpeq.transport import HidapiTransport, packet_report
from . import glass_paint, style, ui_settings
from .eq_editor import EqGraph
from .fit_dialog import EDITOR, WRITE, FitDialog
from .widgets import Card, Segmented, StatTile, Switch, button, label, repolish

CHANNEL = "device"
SCAN_CHANNEL = "device-scan"  # the background device scan, apart from device operations
FAMILY_NAMES = {"fiio": "FiiO", "walkplay": "WalkPlay", "ktmicro": "KT Micro", "gaia1": "FiiO Bluetooth",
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


def open_device(cand):
    """The transport of a listed device: Bluetooth (a candidate with a "bt:" path) or USB HID."""
    from ..hwpeq import bt_windows
    if bt_windows.is_bluetooth(cand):
        return bt_windows.open_transport(cand)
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


def plain_error(e: Exception) -> str:
    """An error as one or two plain sentences for the status line and the dialog."""
    if isinstance(e, DeviceTimeout):
        return f"{e} Check the cable, and that no other program is using the device."
    if isinstance(e, DeviceError):
        return str(e)
    if isinstance(e, OSError):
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
QToolButton#iconBtn {{ background: {c.FILL}; border-radius: {style.RADIUS['chip']}px; padding: 6px; }}
QToolButton#iconBtn:hover {{ background: {c.FILL_HOVER}; }}
QToolButton#tinyIcon {{ background: transparent; border-radius: {style.RADIUS['chip']}px; padding: 2px; }}
QToolButton#tinyIcon:hover {{ background: {c.FILL}; }}
QToolButton#sectionToggle {{ background: transparent; color: {c.TEXT_2}; font-weight: 600; padding: 4px 2px; }}
QToolButton#sectionToggle:hover {{ color: {c.TEXT}; background: transparent; }}
QLabel#connPill {{ background: {c.FILL}; color: {c.TEXT_3}; border-radius: {style.RADIUS['chip']}px; padding: 3px 10px; {style.type_css('label', 600)} }}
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
    def __init__(self, eq_editor, workspaces: dict, open_editor=None, discover=None, open_transport=None,
                 hid_available=None, poll_ms: int = 2000, list_interfaces=None, parent=None):
        super().__init__(parent)
        from .tasks import TaskRunner
        self.eq_editor = eq_editor
        self.workspaces = workspaces
        self.open_editor = open_editor or (lambda: None)
        self._discover = discover or discovery.list_all_desktop
        self._open = open_transport or open_device
        self._list_interfaces = list_interfaces or probe.desktop_interfaces
        if hid_available is None:
            hid_available = (lambda: True) if discover is not None else hid_installed
        self._hid_available = hid_available
        self.runner = TaskRunner(self)
        self.entries: list = []          # [(UsbCandidate, DeviceInfo)]
        self.current: HwEq | None = None
        self.active_slot: int | None = None
        self.clipboard: HwEq | None = None
        self.busy = False
        self._scanning = False   # a background scan is running (it never sets busy)
        self._known_cache = None  # (device key, known_slots) while the slot cards are up to date
        self._undo: list = []     # [(device key, description, fn)] newest last: device actions that can be undone
        self._dac: dict = {}      # the DAC settings as last read (an undo needs the old value)
        self._populating = False
        self._scanned = False
        self._hidden = 0                 # devices left out of the list as not audio
        self._packets: dict[str, str] = {}
        self._live = None   # (key, transport) of the operation in progress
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
        self._update_empty()
        self._sync()

    # ------------------------------------------------------------------ layout
    def _build(self):
        root = QVBoxLayout(self)
        root.setContentsMargins(16, 12, 16, 14)
        root.setSpacing(12)
        root.addWidget(self._build_header())
        self.hid_lbl = label(HID_MISSING, "caption", wrap=True)
        root.addWidget(self.hid_lbl)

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
        self.conn_lbl = label("", "connPill")
        self.refresh_btn = QToolButton()
        self.refresh_btn.setObjectName("iconBtn")
        self.refresh_btn.setIcon(make_icon("refresh", style.TEXT_2, 18))
        self.refresh_btn.setIconSize(QSize(18, 18))
        self.refresh_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.refresh_btn.setToolTip("Look for devices and read every slot again")
        self.refresh_btn.clicked.connect(lambda _c=False: self.refresh())
        self.show_all_chk = QPushButton("Show all USB devices")
        self.show_all_chk.setObjectName("showAll")
        self.show_all_chk.setCheckable(True)
        self.show_all_chk.setChecked(self.show_all)
        self.show_all_chk.setCursor(Qt.CursorShape.PointingHandCursor)
        self.show_all_chk.setToolTip("Also list USB devices that don't look like a DAC or headset")
        self.show_all_chk.toggled.connect(self._set_show_all)
        for w in (self.device_combo, self.conn_lbl, self.refresh_btn, self.show_all_chk):
            row.addWidget(w)
        row.addStretch(1)
        self.undo_btn = button("Undo", self.undo, None, "Nothing to undo yet")
        self.restore_btn = button("Restore backup", self.restore, None,
                                  "Write the backup taken before the last write back into its slot")
        row.addWidget(self.undo_btn)
        row.addWidget(self.restore_btn)
        row.addSpacing(10)
        row.addWidget(label("EQ", "eqLabel"))
        self.eq_switch = Switch()
        self.eq_switch.setToolTip("Turn the device's EQ on or off")
        self.eq_switch.toggled.connect(self._eq_switch_toggled)
        row.addWidget(self.eq_switch)
        row.addSpacing(6)
        self.write_btn = button("Write to slot", self.write_editor, "start",
                                "Fit the EQ editor's EQ to this device and write it to the selected slot")
        self.more_btn = QToolButton()
        self.more_btn.setObjectName("tonalTool")
        self.more_btn.setMinimumHeight(37)
        style.pill(self.more_btn, 37)
        self.more_btn.setText("More ▾")
        self.more_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.more_btn.setPopupMode(QToolButton.ToolButtonPopupMode.InstantPopup)
        menu = QMenu(self.more_btn)
        self.act_fit_iem = self._action(menu, "Write last IEM fit", lambda: self.write_fit(squig.KIND_IEM))
        self.act_fit_hp = self._action(menu, "Write last headphone fit", lambda: self.write_fit(squig.KIND_HEADPHONE))
        menu.addSeparator()
        self.act_copy = self._action(menu, "Copy EQ", self.copy_eq)
        self.act_paste = self._action(menu, "Paste EQ to slot", self.paste_eq)
        self.act_open = self._action(menu, "Open in EQ editor", self.open_in_editor)
        menu.addSeparator()
        self.act_read = self._action(menu, "Read all slots again", self.read_all)
        self.act_restore = self._action(menu, "Restore last backup", self.restore)
        self.act_reset = self._action(menu, "Reset slot to flat…", self.reset_slot)
        self.act_report = self._action(menu, "Copy device report", self.copy_report)
        self.act_dump = self._action(menu, "Dump for support…", self.dump_for_support)
        self.act_dump.setToolTip(DUMP_TIP)
        menu.setToolTipsVisible(True)
        self.more_btn.setMenu(menu)
        row.addWidget(self.write_btn)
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
        col.addWidget(label("Click a slot to see its EQ. Every slot is read when the device connects; the refresh "
                            "button reads them all again.", "caption", wrap=True))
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
        right.setSpacing(12)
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
        right.addWidget(self.eq_card, 1)

        self.dac_card = Card("DAC settings", "Stored in the device")
        self.dac_row = QHBoxLayout()
        self.dac_card.add(self.dac_row)
        self.dac_card.setVisible(False)
        self.dac_boxes: dict[str, QComboBox] = {}
        right.addWidget(self.dac_card)

        self.status_lbl = label("", "caption", wrap=True)
        right.addWidget(self.status_lbl)
        return right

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

    def _sync(self):
        """Enable only what makes sense now."""
        info = self.info()
        ok = info is not None and info.supported and not self.busy
        slot = self.selected_slot()
        writable = ok and slot is not None and slot.writable
        has_eq = ok and self.current is not None
        self.refresh_btn.setEnabled(not self.busy and self._hid_available())
        self.show_all_chk.setEnabled(not self.busy)
        self.device_combo.setEnabled(not self.busy and self.device_combo.count() > 0)
        self.act_read.setEnabled(ok)
        self.act_restore.setEnabled(ok)
        self.restore_btn.setEnabled(ok)
        self.act_reset.setEnabled(writable)
        undo = self._undo_top(info)
        self.undo_btn.setEnabled(ok and undo is not None)
        self.undo_btn.setToolTip(f"Undo: {undo[1]}" if undo else "Nothing to undo yet")
        self.act_open.setEnabled(has_eq)
        self.act_copy.setEnabled(has_eq)
        self.act_paste.setEnabled(writable and self.clipboard is not None)
        self.act_fit_iem.setEnabled(writable)
        self.act_fit_hp.setEnabled(writable)
        self.act_report.setEnabled(info is not None)
        self.act_dump.setEnabled(info is not None and not self.busy)
        self.more_btn.setEnabled(info is not None)
        self.write_btn.setEnabled(writable)
        name = self.slot_name(info, slot) if info is not None and slot is not None else "slot"
        self.write_btn.setText(f"Write to {name}")
        if info is not None and info.supported and slot is not None and not slot.writable:
            self.write_btn.setToolTip(f"{name} is a built-in preset and can't be overwritten. Pick a USER slot.")
        else:
            self.write_btn.setToolTip("Fit the EQ editor's EQ to this device and write it to the selected slot")
        on = (self.active_slot is not None and not (info is not None and info.disabled_slot is not None
                                                    and self.active_slot == info.disabled_slot))
        self.eq_switch.blockSignals(True)
        self.eq_switch.setChecked(on)
        self.eq_switch.blockSignals(False)
        can_disable = bool(info is not None and info.params.get(
            "can_disable", info.disabled_slot is not None or info.params.get("switch_cmd") is not None))
        self.eq_switch.setEnabled(ok and self.active_slot is not None and (can_disable or not on))
        for box in self.dac_boxes.values():
            box.setEnabled(ok)
        self._update_cards_enabled()

    def _update_cards_enabled(self):
        info = self.info()
        ok = info is not None and info.supported and not self.busy
        for sid, card in self.slot_cards.items():
            card.activate_btn.setEnabled(ok)
            if card.paste_btn is not None:
                card.paste_btn.setEnabled(ok and self.clipboard is not None)

    def _run(self, work, done) -> None:
        """Run work(driver) on the device channel; done(result) in the GUI thread. Errors are shown, not raised."""
        info, cand = self.info(), self.candidate()
        if info is None or cand is None or self.busy:
            return
        self.busy = True
        self._sync()

        def job(_report, _stop):
            tr = None
            try:
                tr = self._open(cand)
                self._live = (info.key, tr)
                return ("ok", work(driver_for(info, tr)))
            except (DeviceError, OSError) as e:
                return ("error", plain_error(e))
            finally:
                self._live = None
                if tr is not None:
                    self._packets[info.key] = packet_report(tr)
                    tr.close()

        def finished(result):
            self.busy = False
            kind, value = result
            if kind == "error":
                self._fail(value)
            else:
                done(value)
            self._sync()

        def crashed(msg):
            self.busy = False
            self._fail(msg)
            self._sync()

        self.runner.start(CHANNEL, job, finished, crashed)

    def _fail(self, message: str) -> None:
        self.status(message)
        QMessageBox.warning(self, "Device EQ", message)

    # ------------------------------------------------------------------ devices
    def refresh(self) -> None:
        """The refresh button: look for devices, then read every slot of the selected one again."""
        self._refresh_pending = True
        self._scan(quiet=False)

    def _poll(self) -> None:
        if self.isVisible() and not self.busy:
            self._scan(quiet=True)

    def _set_show_all(self, on: bool) -> None:
        self.show_all = bool(on)
        data = ui_settings.load_ui()
        data[SHOW_ALL_KEY] = self.show_all
        ui_settings.save_ui(data)
        self._scan(quiet=True)

    def _scan(self, quiet: bool) -> None:
        if not self._hid_available():
            self.hid_lbl.setVisible(True)
            self.status(HID_MISSING)
            self._update_empty()
            self._sync()
            return
        self.hid_lbl.setVisible(False)
        if self.busy:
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

        def job(_report, _stop):
            try:
                found = list(self._discover())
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
                if self.busy or QApplication.activePopupWidget() is not None:
                    return
            else:
                self.busy = False
            reread, self._refresh_pending = (not quiet and getattr(self, "_refresh_pending", False)), False
            kind, value = result
            changed = False
            if kind == "ok":
                was_scanned, self._scanned = self._scanned, True
                self._hidden = value[1]
                changed = self._set_devices(value[0], quiet) or not was_scanned
            elif not quiet:
                self._fail(value)
            if not quiet or changed:
                self._sync()
            if reread and kind == "ok" and not changed:   # a new device is read by _select already
                self.read_all()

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
        return [(i.key, i.family, i.model) for _c, i in entries]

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

    def _set_devices(self, entries, quiet: bool) -> bool:
        """Show a new device list. False (and nothing redrawn) when it's the same as before."""
        if self._signature(entries) == self._signature(self.entries):
            if not quiet:
                self.status("No change: " + (f"{len(entries)} device(s) found." if entries else
                                              "no USB devices with a HID interface found."))
            self._update_empty()
            return False
        prev = self.info().key if self.info() else None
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
        else:
            row = next((n for n, (_c, i) in enumerate(self.entries) if i.supported), 0 if self.entries else -1)
        if not self.entries:
            self.status("No devices found. Plug one in; this list updates by itself.")
        self._update_empty()
        self._populating = True
        self.device_combo.setCurrentIndex(row)
        self._populating = False
        if row >= 0 and keys[row] == prev:
            self._show_selected()   # same device still selected: keep what it shows
            self._sync()
        else:
            self._select(row)
        return True

    def _select(self, row: int) -> None:
        if self._populating:
            return
        self.current = None
        self.active_slot = None
        self.selected_id = None
        self.compare = []
        self._read_at = ""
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
        self.status(f"{info.model}: {ids_text(info)}, {len(self.slots_of(info))} slot(s), up to "
                    f"{info.profile.max_bands} bands.")
        self._sync()
        self.read_all()   # a newly connected or chosen device: read every slot, not just the playing one

    def _update_conn(self, info) -> None:
        if info is None:
            self.conn_lbl.setText("")
            self.conn_lbl.setVisible(False)
            return
        self.conn_lbl.setVisible(True)
        if info.supported:
            self.conn_lbl.setText("● Connected")
            self.conn_lbl.setProperty("state", "ok")
            self.conn_lbl.setToolTip(f"{ids_text(info)}, {len(info.slots)} slot(s), up to "
                                     f"{info.profile.max_bands} bands")
        else:
            self.conn_lbl.setText("● Not supported")
            self.conn_lbl.setProperty("state", "warn")
            self.conn_lbl.setToolTip(info.note)
        self.conn_lbl.style().unpolish(self.conn_lbl)
        self.conn_lbl.style().polish(self.conn_lbl)

    # ------------------------------------------------------------------ reading
    def read(self) -> None:
        info = self.info()
        if info is None or not info.supported:
            return
        self.status(f"Reading {info.model}…")

        def work(drv):
            return service.read_active_slot(drv, info)

        self._run(work, self._read_done)

    def slots_of(self, info) -> list:
        """The device's slots, without those this unit refused when read (see service.read_all_slots)."""
        if info is None:
            return []
        try:
            missing = service.missing_slots(info)
        except OSError:
            missing = set()
        return [s for s in info.slots if s.id not in missing]

    def read_all(self) -> None:
        """Read every slot (each is selected in turn; the playing one is put back), and learn which slots this
        unit really has."""
        info = self.info()
        if info is None or not info.supported:
            return
        self.status(f"Reading every slot of {info.model}…")
        known = set(self._known(info))

        def work(drv):
            return service.read_all_slots(drv, info, known)

        def done(r):
            for sid, eq in r["eqs"].items():
                self._remember(info, sid, eq, "read")
            service.set_missing_slots(info, r["missing"])
            self.active_slot = None   # so _read_done follows the playing slot
            self._read_done(r)
            gone = f" {len(r['missing'])} listed slot(s) aren't on this unit and are hidden." if r["missing"] else ""
            self.status(f"Read {len(r['eqs'])} slot(s) from {info.model}.{gone}")

        self._run(work, done)

    def _read_done(self, r: dict) -> None:
        changed = r["slot"] != self.active_slot
        self.current, self.active_slot = r["eq"], r["slot"]
        self._read_at = datetime.now().strftime("%H:%M")
        info = self.info()
        if info is not None and r["slot"] is not None and r["slot"] != info.disabled_slot:
            self._remember(info, r["slot"], r["eq"], "read")
        self._fill_slots(follow_active=changed)
        self._dac = dict(r.get("dac") or {})
        self._fill_dac(r["dac"])
        off = info is not None and info.disabled_slot is not None and self.active_slot == info.disabled_slot
        self.status("The device's EQ is off." if off else f"Read {len(self.current.bands)} bands from {info.model}.")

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
                self.empty_title.setText("This slot hasn't been read yet")
                self.empty_text.setText("Press refresh to read every slot again, or Activate this one to switch to "
                                        "it and read what it holds.")
            self.read_slot_btn.setVisible(not unusable and slot is not None)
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
                chip.removed.connect(lambda sid=sid: self.set_compare(sid, False) or self._fill_slots())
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

    def _set_dac(self, name: str, value, record: bool = True) -> None:
        what = DAC_LABELS.get(name, name)
        self.status(f"Setting {what}…")
        old = self._dac.get(name, {}).get("value") if isinstance(self._dac.get(name), dict) else self._dac.get(name)

        def work(drv):
            drv.set_dac_setting(name, value)
            return {"slot": drv.read_slot(), "eq": drv.read_eq(), "dac": drv.dac_settings()}

        def done(r):
            self._read_done(r)
            self.status(f"{what} changed.")
            if record and old is not None and old != value:
                self._push_undo(f"set {what} back", lambda: self._set_dac(name, old, record=False))

        self._run(work, done)

    # ------------------------------------------------------------------ slots
    def activate(self, slot_id: int | None = None, record: bool = True) -> None:
        info = self.info()
        slot = info.slot(slot_id) if info is not None and slot_id is not None else self.selected_slot()
        if slot is None:
            return
        self.selected_id = slot.id
        self.status(f"Activating {slot.name}…")
        prev = self.active_slot

        def work(drv):
            drv.select_slot(slot.id)
            got = drv.read_slot()
            if got is not None and got != slot.id:
                raise DeviceError(f"{drv.info.model} didn't switch to {slot.name}: it stayed on "
                                  f"{self.slot_label(drv.info, got)}.")
            return {"slot": got, "eq": drv.read_eq(), "dac": drv.dac_settings()}

        def done(r):
            self._read_done(r)
            if record and prev is not None and prev != slot.id:
                self._push_undo(self._back_to_text(info, prev), lambda: self._go_back_to(prev))

        self._run(work, done)

    def _back_to_text(self, info, slot_id) -> str:
        return "turn the EQ back off" if slot_id == info.disabled_slot else \
            f"switch back to {self.slot_label(info, slot_id)}"

    def _go_back_to(self, slot_id) -> None:
        """Undo a slot change: re-select the slot that was playing (the "EQ off" slot included)."""
        info = self.info()
        if info is None:
            return
        if slot_id == info.disabled_slot:
            self.set_enabled(False, record=False)
        else:
            self.activate(slot_id, record=False)

    def slot_label(self, info, slot_id: int) -> str:
        if slot_id == info.disabled_slot:
            return "EQ off"
        s = info.slot(slot_id)
        return self.slot_name(info, s) if s else f"slot {slot_id}"

    def _eq_switch_toggled(self, on: bool) -> None:
        if not self.busy:
            self.set_enabled(on)

    def set_enabled(self, on: bool, record: bool = True) -> None:
        self.status("Turning the EQ " + ("on…" if on else "off…"))
        info, prev = self.info(), self.active_slot

        def work(drv):
            service.set_enabled(drv, info, on)
            return service.read_active_slot(drv, info)

        def done(r):
            self._read_done(r)
            if record and info is not None and prev is not None and prev != r["slot"]:
                self._push_undo(self._back_to_text(info, prev), lambda: self._go_back_to(prev))

        self._run(work, done)

    def rename(self, slot_id: int | None = None) -> None:
        info = self.info()
        slot = info.slot(slot_id) if info is not None and slot_id is not None else self.selected_slot()
        if info is None or slot is None:
            return
        text, ok = QInputDialog.getText(self, "Rename slot", f"Name for {slot.name} on {info.model} "
                                        "(kept on this computer only; empty = default):",
                                        text=self.slot_name(info, slot))
        if not ok:
            return
        save_slot_name(info.key, slot.id, text.strip())
        self._fill_slots()
        self._sync()

    # ------------------------------------------------------------------ EQ transfer
    def open_in_editor(self) -> None:
        eq = self.current
        known = self._slot_eq(self.info(), self.selected_id)
        if known is not None:
            eq = known[0]
        if eq is None:
            return
        dropped = [b for b in eq.bands if b.type not in ("PK", "LSC", "HSC")]
        self.eq_editor._replace(service.to_manual_eq(eq))
        self.open_editor()
        extra = f" ({len(dropped)} low-pass/high-pass/other band(s) can't be edited there and were left out)" \
            if dropped else ""
        self.status("Opened the device's EQ in the EQ editor." + extra)

    def copy_eq(self) -> None:
        eq = self.current
        known = self._slot_eq(self.info(), self.selected_id)
        if known is not None:
            eq = known[0]
        if eq is not None:
            self.clipboard = eq
            self.status(f"Copied {len(eq.bands)} bands. Select a slot and press Paste.")
            self._sync()

    def paste_eq(self) -> None:
        if self.clipboard is None:
            return
        filters = eq_filters(self.clipboard)
        self._write(filters, "the copied EQ")

    def _paste_into(self, slot_id: int) -> None:
        self.selected_id = slot_id
        self._fill_slots()
        self.paste_eq()

    def write_editor(self) -> None:
        self._write(self.eq_editor.model, "the EQ editor's EQ")

    def send_editor_eq(self) -> None:
        """Entry point for the Preset library's Send to DAC: the editor already holds the EQ. With a supported device
        this is the usual Write flow (fit preview, confirm, write, read back); without one it only says where the EQ is."""
        info = self.info()
        if info is None or not info.supported:
            self.status("The EQ is in the EQ editor, ready to write. Connect a supported device, "
                        "then press Write to slot.")
            return
        self.write_editor()

    def write_fit(self, kind: str) -> None:
        ws = self.workspaces.get(kind)
        filters = ws.active_filters() if ws is not None else []
        name = "IEM" if kind == squig.KIND_IEM else "headphone"
        if not filters:
            self.status(f"No {name} fit yet: fit an EQ on the {name} tab first.")
            return
        self._write(list(filters), f"the last {name} fit")

    @staticmethod
    def _has_bands(eq) -> bool:
        return bool(getattr(eq, "bands", eq))

    def _write(self, eq, what: str, slot=None) -> None:
        """Plan the fit of `eq` (a ManualEq or a list of PEQFilters) off the GUI thread, preview it, then write."""
        info, slot = self.info(), slot or self.selected_slot()
        if info is None or not info.supported or slot is None or self.busy:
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

        def job(_report, should_stop):
            try:
                return ("ok", service.plan_fit(eq, info, should_stop, current_eq=self.current))
            except DeviceError as e:
                return ("error", plain_error(e))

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
        dlg = FitDialog(plan, info, name, self)
        dlg.exec()
        if dlg.choice == EDITOR:
            self.eq_editor._replace(service.to_manual_eq(plan.device))
            self.open_editor()
            self.status("Opened the device version in the EQ editor. Nothing was written.")
        elif dlg.choice == WRITE:
            self._do_write(plan.device, slot)
        else:
            self.status("Nothing was written.")

    def _do_write(self, fitted: HwEq, slot) -> None:
        info = self.info()
        self.status(f"Writing to {info.model}…")

        def work(drv):
            res = service.write_with_backup(drv, info, fitted, slot.id)
            res.update(slot=drv.read_slot(), eq=drv.read_eq(), dac=drv.dac_settings())
            return res

        prev = self.active_slot

        def done(r):
            self._remember(info, slot.id, fitted, "written")
            self._write_done(r)
            name = self.slot_name(info, slot)
            self._push_undo(f"put back what {name} held before the write",
                            lambda: self.restore(confirm=False, then_slot=prev))

        self._run(work, done)

    def _write_done(self, r: dict) -> None:
        self._read_done(r)
        if r["verified"]:
            self.status(f"Written and checked: the device stores what was sent. Backup: {r['backup']}")
        else:
            msg = ("The EQ was written, but the device reports different values:\n- " + "\n- ".join(r["diffs"])
                   + f"\n\nThe previous EQ is saved in {r['backup']} (use Restore last backup).")
            self.status("Written, but the check found differences.")
            QMessageBox.warning(self, "Device EQ", msg)

    def restore(self, confirm: bool = True, then_slot: int | None = None) -> None:
        """Write the latest backup back into its slot. `then_slot`: the slot to make active afterwards (an undo of a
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
            res = service.restore_last_backup(drv, info)
            if then_slot is not None and then_slot != res.get("slot"):
                if then_slot == info.disabled_slot:
                    service.set_enabled(drv, info, False)
                elif info.slot(then_slot) is not None:
                    drv.select_slot(then_slot)
            res.update(slot=drv.read_slot(), eq=drv.read_eq(), dac=drv.dac_settings())
            return res

        def done(r):
            self._read_done(r)
            if r["verified"]:
                self.status(f"Restored the backup into slot {r['slot']} and checked it.")
            else:
                QMessageBox.warning(self, "Device EQ", "The backup was written, but the device reports different "
                                    "values:\n- " + "\n- ".join(r["diffs"]))

        self._run(work, done)

    # ------------------------------------------------------------------ undo / reset
    def _push_undo(self, text: str, fn) -> None:
        info = self.info()
        if info is None:
            return
        self._undo.append((info.key, text, fn))
        del self._undo[:-20]
        self._sync()

    def _undo_top(self, info):
        if info is None:
            return None
        return next((u for u in reversed(self._undo) if u[0] == info.key), None)

    def undo(self) -> None:
        """Undo the last device action on this device (switching slots, EQ on/off, a DAC setting, a write)."""
        info = self.info()
        top = self._undo_top(info)
        if top is None or self.busy:
            return
        self._undo.remove(top)
        self.status(f"Undo: {top[1]}…")
        top[2]()
        self._sync()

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
        self._do_write(HwEq((HwBand("PK", 1000.0, 0.0, 1.0),), 0.0), slot)

    # ------------------------------------------------------------------ report
    def device_report(self) -> str:
        info, cand = self.info(), self.candidate()
        if info is None or cand is None:
            return "No device selected."
        lines = [f"Device: {info.model}", f"VID:PID: {ids_text(info)}", f"Product: {info.product}",
                 f"Manufacturer: {cand.manufacturer}", f"Family: {info.family}",
                 f"Supported: {'yes' if info.supported else 'no'}" + (f" ({info.note})" if info.note else ""),
                 f"HID interface: {cand.interface}, usage page 0x{cand.usage_page:04X}",
                 f"Key: {info.key}", f"Active slot: {self.active_slot}", ""]
        live = self._live
        if live is not None and live[0] == info.key:
            lines.append("(still running)\n" + packet_report(live[1]))
        else:
            lines.append(self._packets.get(info.key) or "No packets recorded yet (press Read).")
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
        if self.timer.interval() > 0:
            self.timer.start()
        if not self.entries:
            self._scan(quiet=True)
        elif not self._hid_available():
            self.hid_lbl.setVisible(True)

    def hideEvent(self, event):
        super().hideEvent(event)
        self.timer.stop()

    def shutdown(self) -> None:
        self.timer.stop()
        self.runner.shutdown(timeout_ms=3000)
