"""The "Device EQ" tab: read and write the parametric EQ stored inside USB DACs and dongles (docs/device-peq.md).

All device I/O runs on the TaskRunner channel "device", one operation at a time (a busy flag stops a new one, or the
2 s poll, from superseding a running one). The safety rules (fit, back up, verify) live in hwpeq.service; this tab
only asks for confirmation and shows the outcome in plain words.

Protocols ported from devicePEQ by Jerome O'Flaherty (0BSD) and fiio-k13-control by SmookeyDev (MIT).
"""
from __future__ import annotations

import importlib.util
import json
import os
from pathlib import Path

from PyQt6.QtCore import QTimer, Qt
from PyQt6.QtWidgets import (
    QAbstractItemView, QApplication, QComboBox, QHBoxLayout, QHeaderView, QInputDialog, QListWidget,
    QListWidgetItem, QMenu, QMessageBox, QStackedWidget, QTableWidget, QTableWidgetItem, QToolButton, QVBoxLayout,
    QWidget,
)

from .. import squig
from ..dsp import PEQFilter
from ..hwpeq import discovery, service
from ..hwpeq.driver import driver_for
from ..hwpeq.model import DeviceError, DeviceTimeout, HwEq
from ..hwpeq.transport import HidapiTransport, packet_report
from .eq_editor import EqGraph
from .widgets import Card, Segmented, StatTile, button, label

CHANNEL = "device"
FAMILY_NAMES = {"fiio": "FiiO", "walkplay": "WalkPlay", "ktmicro": "KT Micro", "unsupported": "Unknown"}
HID_MISSING = ("Device EQ needs the 'hidapi' package, which isn't installed. Install it with "
               "'py -m pip install hidapi' and restart SquigMatch. (The SquigMatch exe already includes it.)")
DAC_LABELS = {"filter": "DAC filter", "gain_mode": "Gain mode"}
DAC_OPTIONS = {"filter": [(i, f"Filter {i}") for i in range(1, 6)], "gain_mode": [(0, "Mode 0"), (1, "Mode 1")]}


def hid_installed() -> bool:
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
def names_path() -> Path:
    return Path(squig.CONFIG_DIR) / "device-slot-names.json"


def load_slot_names() -> dict:
    try:
        data = json.loads(names_path().read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    return data if isinstance(data, dict) else {}


def save_slot_name(key: str, slot_id: int, name: str) -> None:
    data = load_slot_names()
    names = data.setdefault(key, {})
    if name:
        names[str(slot_id)] = name
    else:
        names.pop(str(slot_id), None)
    path = names_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, indent=2), encoding="utf-8")
    os.replace(tmp, path)


class DeviceTab(QWidget):
    def __init__(self, eq_editor, workspaces: dict, open_editor=None, discover=None, open_transport=None,
                 hid_available=None, poll_ms: int = 2000, parent=None):
        super().__init__(parent)
        from .tasks import TaskRunner
        self.eq_editor = eq_editor
        self.workspaces = workspaces
        self.open_editor = open_editor or (lambda: None)
        self._discover = discover or discovery.list_desktop
        self._open = open_transport or (lambda cand: HidapiTransport(cand.path))
        if hid_available is None:
            hid_available = (lambda: True) if discover is not None else hid_installed
        self._hid_available = hid_available
        self.runner = TaskRunner(self)
        self.entries: list = []          # [(UsbCandidate, DeviceInfo)]
        self.current: HwEq | None = None
        self.active_slot: int | None = None
        self.clipboard: HwEq | None = None
        self.busy = False
        self._populating = False
        self._packets: dict[str, str] = {}
        self._live = None   # (key, transport) of the operation in progress
        self._build()
        self.hid_lbl.setVisible(not self._hid_available())
        self.timer = QTimer(self)
        self.timer.setInterval(poll_ms)
        self.timer.timeout.connect(self._poll)
        self._sync()

    # ------------------------------------------------------------------ layout
    def _build(self):
        root = QHBoxLayout(self)
        root.setContentsMargins(16, 12, 16, 16)
        root.setSpacing(14)

        left = QVBoxLayout()
        left.setSpacing(12)
        dev_card = Card("Devices", "USB DACs and dongles with a built-in EQ")
        self.refresh_btn = button("Refresh", self.refresh, None, "Look for devices now")
        dev_card.header.addWidget(self.refresh_btn)
        self.hid_lbl = label(HID_MISSING, "caption", wrap=True)
        dev_card.add(self.hid_lbl)
        self.dev_list = QListWidget()
        self.dev_list.setMinimumHeight(120)
        self.dev_list.currentRowChanged.connect(self._select)
        dev_card.add(self.dev_list, 1)
        self.reason_lbl = label("", "caption", wrap=True)
        dev_card.add(self.reason_lbl)
        left.addWidget(dev_card, 2)

        slot_card = Card("Slots", "The active one is marked")
        self.slot_list = QListWidget()
        self.slot_list.currentRowChanged.connect(lambda _r: self._sync())
        slot_card.add(self.slot_list, 1)
        row = QHBoxLayout()
        row.setSpacing(8)
        self.activate_btn = button("Activate", self.activate, None, "Make the selected slot the one that plays")
        self.rename_btn = button("Rename…", self.rename, None,
                                 "Names are kept on this computer only: most devices can't store them")
        self.on_btn = button("EQ on", lambda: self.set_enabled(True), None, "Turn the device's EQ on")
        self.off_btn = button("EQ off", lambda: self.set_enabled(False), None, "Turn the device's EQ off")
        for b in (self.activate_btn, self.rename_btn, self.on_btn, self.off_btn):
            row.addWidget(b)
        slot_card.add(row)
        left.addWidget(slot_card, 2)
        root.addLayout(left, 2)

        right = QVBoxLayout()
        right.setSpacing(12)
        self.eq_card = Card("Current EQ", "As stored on the device")
        self.view_seg = Segmented(["Curve", "Bands"])
        self.view_seg.setFixedWidth(170)
        self.view_seg.set_current(0)
        self.view_seg.clicked.connect(lambda i: self.views.setCurrentIndex(i))
        self.eq_card.header.addWidget(self.view_seg)
        self.views = QStackedWidget()
        self.graph = EqGraph()   # read-only here: nothing connects to its edit signals
        self.views.addWidget(self.graph)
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

        act = Card("Actions")
        r1 = QHBoxLayout()
        r1.setSpacing(8)
        self.read_btn = button("Read", self.read, None, "Read the active slot again")
        self.open_btn = button("Open in EQ editor", self.open_in_editor, None, "Load this EQ as the manual EQ")
        self.write_editor_btn = button("Write EQ editor → slot", self.write_editor, "primary",
                                       "Fit the EQ editor's EQ to this device and write it to the selected slot")
        self.fit_btn = QToolButton()
        self.fit_btn.setText("Write last fit → slot  ▾")
        self.fit_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.fit_btn.setPopupMode(QToolButton.ToolButtonPopupMode.InstantPopup)
        menu = QMenu(self.fit_btn)
        menu.addAction("IEMs fit", lambda _c=False: self.write_fit(squig.KIND_IEM))
        menu.addAction("Headphones fit", lambda _c=False: self.write_fit(squig.KIND_HEADPHONE))
        self.fit_btn.setMenu(menu)
        for w in (self.read_btn, self.open_btn, self.write_editor_btn, self.fit_btn):
            r1.addWidget(w)
        r1.addStretch(1)
        act.add(r1)
        r2 = QHBoxLayout()
        r2.setSpacing(8)
        self.copy_btn = button("Copy EQ", self.copy_eq, None, "Remember this EQ so it can be pasted into a slot")
        self.paste_btn = button("Paste → slot", self.paste_eq, None, "Write the copied EQ to the selected slot")
        self.restore_btn = button("Restore last backup", self.restore, None,
                                  "Write back what was in the slot before the last write")
        self.report_btn = button("Copy device report", self.copy_report, None,
                                 "Copies VID/PID, interfaces and the last packets, for bug reports")
        for w in (self.copy_btn, self.paste_btn, self.restore_btn, self.report_btn):
            r2.addWidget(w)
        r2.addStretch(1)
        act.add(r2)
        right.addWidget(act)

        self.dac_card = Card("DAC settings", "Stored in the device")
        self.dac_row = QHBoxLayout()
        self.dac_card.add(self.dac_row)
        self.dac_card.setVisible(False)
        self.dac_boxes: dict[str, QComboBox] = {}
        right.addWidget(self.dac_card)

        self.status_lbl = label("", "caption", wrap=True)
        right.addWidget(self.status_lbl)
        root.addLayout(right, 3)

    # ------------------------------------------------------------------ helpers
    def status(self, text: str) -> None:
        self.status_lbl.setText(text)

    def info(self):
        row = self.dev_list.currentRow()
        return self.entries[row][1] if 0 <= row < len(self.entries) else None

    def candidate(self):
        row = self.dev_list.currentRow()
        return self.entries[row][0] if 0 <= row < len(self.entries) else None

    def selected_slot(self):
        row = self.slot_list.currentRow()
        info = self.info()
        if info is None or not 0 <= row < len(info.slots):
            return None
        return info.slots[row]

    def slot_name(self, info, slot) -> str:
        return load_slot_names().get(info.key, {}).get(str(slot.id)) or slot.name

    def _sync(self):
        """Enable only what makes sense now."""
        info = self.info()
        ok = info is not None and info.supported and not self.busy
        slot = self.selected_slot()
        writable = ok and slot is not None and slot.writable
        has_eq = ok and self.current is not None
        self.refresh_btn.setEnabled(not self.busy and self._hid_available())
        self.read_btn.setEnabled(ok)
        self.activate_btn.setEnabled(ok and slot is not None)
        self.rename_btn.setEnabled(info is not None and info.supported and slot is not None)
        self.on_btn.setEnabled(ok)
        self.off_btn.setEnabled(ok)
        self.open_btn.setEnabled(has_eq)
        self.copy_btn.setEnabled(has_eq)
        self.paste_btn.setEnabled(writable and self.clipboard is not None)
        self.write_editor_btn.setEnabled(writable)
        self.fit_btn.setEnabled(writable)
        self.restore_btn.setEnabled(ok)
        self.report_btn.setEnabled(info is not None)
        for box in self.dac_boxes.values():
            box.setEnabled(ok)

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
        self._scan(quiet=False)

    def _poll(self) -> None:
        if self.isVisible() and not self.busy:
            self._scan(quiet=True)

    def _scan(self, quiet: bool) -> None:
        if not self._hid_available():
            self.hid_lbl.setVisible(True)
            self.status(HID_MISSING)
            self._sync()
            return
        self.hid_lbl.setVisible(False)
        if self.busy:
            return
        self.busy = True
        self._sync()

        def job(_report, _stop):
            try:
                return ("ok", list(self._discover()))
            except Exception as e:  # noqa: BLE001 - a scan must never break the tab
                return ("error", plain_error(e))

        def finished(result):
            self.busy = False
            kind, value = result
            if kind == "ok":
                self._set_devices(value, quiet)
            elif not quiet:
                self._fail(value)
            self._sync()

        def crashed(msg):
            self.busy = False
            if not quiet:
                self._fail(msg)
            self._sync()

        self.runner.start(CHANNEL, job, finished, crashed)

    @staticmethod
    def _signature(entries):
        return [(i.key, i.family, i.model) for _c, i in entries]

    def _set_devices(self, entries, quiet: bool) -> None:
        if self._signature(entries) == self._signature(self.entries):
            if not quiet:
                self.status("No change: " + (f"{len(entries)} device(s) found." if entries else
                                              "no USB devices with a HID interface found."))
            return
        prev = self.info().key if self.info() else None
        self.entries = list(entries)
        self._populating = True
        self.dev_list.clear()
        for _c, info in self.entries:
            fam = FAMILY_NAMES.get(info.family, info.family)
            text = f"{info.model}   ·   {fam}   ·   " + ("supported" if info.supported else
                                                          f"not supported: {info.note}")
            item = QListWidgetItem(text)
            item.setToolTip(f"{info.vid:04X}:{info.pid:04X}  {info.product}")
            self.dev_list.addItem(item)
        self._populating = False
        keys = [i.key for _c, i in self.entries]
        if prev in keys:
            row = keys.index(prev)
        else:
            row = next((n for n, (_c, i) in enumerate(self.entries) if i.supported), 0 if self.entries else -1)
        if not self.entries:
            self.status("No devices found. Plug one in; this list updates by itself.")
        self.dev_list.setCurrentRow(row)
        if row >= 0 and keys[row] == prev:
            self._sync()   # same device still selected: keep what it shows
        else:
            self._select(row)

    def _select(self, row: int) -> None:
        if self._populating:
            return
        self.current = None
        self.active_slot = None
        self._fill_slots()
        self._show_eq(None)
        self._fill_dac({})
        info = self.info()
        if info is None:
            self.reason_lbl.setText("")
            self._sync()
            return
        if not info.supported:
            self.reason_lbl.setText(f"Not supported: {info.note}")
            self.status(f"{info.model} can't be used: {info.note}")
            self._sync()
            return
        self.reason_lbl.setText(f"{info.model}: {info.vid:04X}:{info.pid:04X}, {len(info.slots)} slot(s), up to "
                                f"{info.profile.max_bands} bands.")
        self._sync()
        self.read()

    # ------------------------------------------------------------------ reading
    def read(self) -> None:
        info = self.info()
        if info is None or not info.supported:
            return
        self.status(f"Reading {info.model}…")

        def work(drv):
            return {"slot": drv.read_slot(), "eq": drv.read_eq(), "dac": drv.dac_settings()}

        self._run(work, self._read_done)

    def _read_done(self, r: dict) -> None:
        changed = r["slot"] != self.active_slot
        self.current, self.active_slot = r["eq"], r["slot"]
        self._fill_slots(follow_active=changed)
        self._show_eq(self.current)
        self._fill_dac(r["dac"])
        info = self.info()
        off = info is not None and info.disabled_slot is not None and self.active_slot == info.disabled_slot
        self.status("The device's EQ is off." if off else f"Read {len(self.current.bands)} bands from {info.model}.")

    def _fill_slots(self, follow_active: bool = False) -> None:
        info = self.info()
        keep = self.slot_list.currentRow()
        self.slot_list.blockSignals(True)
        self.slot_list.clear()
        for s in (info.slots if info else ()):
            text = self.slot_name(info, s)
            if s.id == self.active_slot:
                text += "   ● active"
            if not s.writable:
                text += "   (read-only)"
            self.slot_list.addItem(text)
        row = keep if 0 <= keep < self.slot_list.count() and not follow_active else -1
        if row < 0 and info is not None:
            row = next((n for n, s in enumerate(info.slots) if s.id == self.active_slot), 0 if info.slots else -1)
        self.slot_list.setCurrentRow(row)
        self.slot_list.blockSignals(False)

    def _show_eq(self, eq: HwEq | None) -> None:
        bands = eq.bands if eq else ()
        self.graph.redraw(service.to_manual_eq(eq) if eq else service.to_manual_eq(HwEq(())), -1, None)
        self.bands_tbl.setRowCount(len(bands))
        for r, b in enumerate(bands):
            for c, text in enumerate((str(r + 1), b.type, f"{b.fc:.0f} Hz", f"{b.gain:+.1f} dB", f"{b.q:.2f}",
                                      "on" if b.enabled else "off")):
                self.bands_tbl.setItem(r, c, QTableWidgetItem(text))
        self.tile_pre.set(f"{eq.pregain:+.1f} dB" if eq else "–")
        self.tile_bands.set(str(len(bands)) if eq else "–")
        info = self.info()
        slot = info.slot(self.active_slot) if info and self.active_slot is not None else None
        self.tile_slot.set(self.slot_name(info, slot) if slot else ("–" if self.active_slot is None else
                                                                    str(self.active_slot)))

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

    def _set_dac(self, name: str, value) -> None:
        self.status(f"Setting {DAC_LABELS.get(name, name)}…")

        def work(drv):
            drv.set_dac_setting(name, value)
            return {"slot": drv.read_slot(), "eq": drv.read_eq(), "dac": drv.dac_settings()}

        self._run(work, lambda r: (self._read_done(r), self.status(f"{DAC_LABELS.get(name, name)} changed.")))

    # ------------------------------------------------------------------ slots
    def activate(self) -> None:
        slot = self.selected_slot()
        if slot is None:
            return
        self.status(f"Activating {slot.name}…")

        def work(drv):
            drv.select_slot(slot.id)
            got = drv.read_slot()
            if got is not None and got != slot.id:
                raise DeviceError(f"{drv.info.model} didn't switch to {slot.name}: it stayed on "
                                  f"{self.slot_label(drv.info, got)}.")
            return {"slot": got, "eq": drv.read_eq(), "dac": drv.dac_settings()}

        self._run(work, self._read_done)

    def slot_label(self, info, slot_id: int) -> str:
        if slot_id == info.disabled_slot:
            return "EQ off"
        s = info.slot(slot_id)
        return self.slot_name(info, s) if s else f"slot {slot_id}"

    def set_enabled(self, on: bool) -> None:
        self.status("Turning the EQ " + ("on…" if on else "off…"))

        def work(drv):
            drv.set_enabled(on)
            return {"slot": drv.read_slot(), "eq": drv.read_eq(), "dac": drv.dac_settings()}

        self._run(work, self._read_done)

    def rename(self) -> None:
        info, slot = self.info(), self.selected_slot()
        if info is None or slot is None:
            return
        text, ok = QInputDialog.getText(self, "Rename slot", f"Name for {slot.name} on {info.model} "
                                        "(kept on this computer only; empty = default):",
                                        text=self.slot_name(info, slot))
        if not ok:
            return
        save_slot_name(info.key, slot.id, text.strip())
        self._fill_slots()
        self._show_eq(self.current)

    # ------------------------------------------------------------------ EQ transfer
    def open_in_editor(self) -> None:
        if self.current is None:
            return
        dropped = [b for b in self.current.bands if b.type not in ("PK", "LSC", "HSC")]
        self.eq_editor._replace(service.to_manual_eq(self.current))
        self.open_editor()
        extra = f" ({len(dropped)} low-pass/high-pass/other band(s) can't be edited there and were left out)" \
            if dropped else ""
        self.status("Opened the device's EQ in the EQ editor." + extra)

    def copy_eq(self) -> None:
        if self.current is not None:
            self.clipboard = self.current
            self.status(f"Copied {len(self.current.bands)} bands. Select a slot and press Paste.")
            self._sync()

    def paste_eq(self) -> None:
        if self.clipboard is None:
            return
        filters = [PEQFilter(b.type, b.fc, b.gain, b.q) for b in self.clipboard.bands if b.enabled]
        self._write(filters, "the copied EQ")

    def write_editor(self) -> None:
        self._write(self.eq_editor.model, "the EQ editor's EQ")

    def write_fit(self, kind: str) -> None:
        ws = self.workspaces.get(kind)
        filters = ws.active_filters() if ws is not None else []
        name = "IEM" if kind == squig.KIND_IEM else "headphone"
        if not filters:
            self.status(f"No {name} fit yet: fit an EQ on the {name} tab first.")
            return
        self._write(list(filters), f"the last {name} fit")

    def _write(self, eq, what: str) -> None:
        """Fit `eq` (a ManualEq or a list of PEQFilters) to the device, confirm, then back up, write and verify."""
        info, slot = self.info(), self.selected_slot()
        if info is None or not info.supported or slot is None or self.busy:
            return
        if not slot.writable:
            self.status(f"{self.slot_name(info, slot)} is read-only. Pick another slot.")
            return
        try:
            fitted, warnings = service.fit_for_device(eq, info)
        except DeviceError as e:
            self._fail(plain_error(e))
            return
        if not fitted.bands:
            self.status("There is nothing to write: add a band first.")
            return
        text = (f"Write {what} ({len(fitted.bands)} bands, pre-gain {fitted.pregain:+.1f} dB) to "
                f"{info.model}, slot {self.slot_name(info, slot)}?\n\nThe slot's current EQ is backed up first, "
                "and what the device stores is checked afterwards.")
        if warnings:
            text += "\n\nNote:\n- " + "\n- ".join(warnings)
        answer = QMessageBox.question(self, "Write to device", text,
                                      QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
                                      QMessageBox.StandardButton.No)
        if answer != QMessageBox.StandardButton.Yes:
            self.status("Nothing was written.")
            return
        self.status(f"Writing to {info.model}…")

        def work(drv):
            res = service.write_with_backup(drv, info, fitted, slot.id)
            res.update(slot=drv.read_slot(), eq=drv.read_eq(), dac=drv.dac_settings())
            return res

        self._run(work, self._write_done)

    def _write_done(self, r: dict) -> None:
        self._read_done(r)
        if r["verified"]:
            self.status(f"Written and checked: the device stores what was sent. Backup: {r['backup']}")
        else:
            msg = ("The EQ was written, but the device reports different values:\n- " + "\n- ".join(r["diffs"])
                   + f"\n\nThe previous EQ is saved in {r['backup']} (use Restore last backup).")
            self.status("Written, but the check found differences.")
            QMessageBox.warning(self, "Device EQ", msg)

    def restore(self) -> None:
        info = self.info()
        if info is None or not info.supported:
            return
        answer = QMessageBox.question(self, "Restore backup",
                                      f"Write the last backup of {info.model} back to the slot it came from?",
                                      QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
                                      QMessageBox.StandardButton.No)
        if answer != QMessageBox.StandardButton.Yes:
            return
        self.status("Restoring…")

        def work(drv):
            res = service.restore_last_backup(drv, info)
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

    # ------------------------------------------------------------------ report
    def device_report(self) -> str:
        info, cand = self.info(), self.candidate()
        if info is None or cand is None:
            return "No device selected."
        lines = [f"Device: {info.model}", f"VID:PID: {info.vid:04X}:{info.pid:04X}", f"Product: {info.product}",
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
