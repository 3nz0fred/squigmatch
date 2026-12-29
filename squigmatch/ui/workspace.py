"""One complete matching workspace (search, plot, preferences, fit, listen, export).

The main window shows two of these: one for IEMs and one for headphones.
"""
from __future__ import annotations

import os
import threading
import urllib.parse
from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
from pathlib import Path

import numpy as np
import pyqtgraph as pg
from PyQt6.QtCore import QEventLoop, QPointF, Qt, QStringListModel, QTimer, pyqtSignal
from PyQt6.QtGui import QColor, QGuiApplication, QIcon, QPainter, QPainterPath, QPixmap
from PyQt6.QtWidgets import (
    QComboBox, QCompleter, QDialog, QDialogButtonBox, QDoubleSpinBox, QFileDialog, QFrame, QGridLayout, QHBoxLayout, QHeaderView, QInputDialog,
    QLabel, QLineEdit, QListWidget, QMessageBox, QPlainTextEdit, QProgressBar, QPushButton, QScrollArea, QSpinBox,
    QSplitter, QTableWidget, QTableWidgetItem, QTabWidget, QToolButton, QVBoxLayout, QWidget,
)

from .. import __version__, apo_outputs, apo_push, audio, dsp, elevate, eq_history, export, library, measurements, optimizer, prefs, rigs, squig
from .. import target_curves
from ..dsp import FREQ_GRID, PEQFilter
from ..problems import EngineProblem
from . import plot_style, glass_paint, rig_converter, style
from .graph import ResponseGraph
from .tasks import TaskRunner
from .widgets import Card, Segmented, StatTile, Switch, control_height, glass_strip, label, plain, repolish, toolbar_frame

SIDES = ("source", "target")
ACOUSTIC_RANGES = [
    ("Sub-bass", 20.0, 60.0),
    ("Bass", 60.0, 250.0),
    ("Low mids", 250.0, 500.0),
    ("Mids", 500.0, 2000.0),
    ("Presence", 2000.0, 4000.0),
    ("Treble", 4000.0, 10000.0),
    ("Air", 10000.0, 20000.0),
]
TRUSTED_MAX_HZ = 8000.0
MAX_BANDS = 100
BAND_PRESETS = (5, 8, 10, 15, 20, 30, 50, 100)
AUDIO_MODES = ("bypass", "eq", "delta")
APO_CONFIG_DIRS = (Path(r"C:\Program Files\EqualizerAPO\config"), Path(r"C:\Program Files\Equalizer APO\config"))

PLACEBO_LINES = [
    (80, "🧪🧪🧪 Maximum placebo: {n} bands. Audiophile-grade confidence, homeopathic-grade effect."),
    (50, "🧪🧪 Extra-strength placebo: each band now corrects about a tenth of an octave of microphone noise."),
    (optimizer.PLACEBO_BANDS, "🧪 Placebo mode: past 30 bands you're EQing the measurement rig, not the "
                              "{noun}. Your ears won't notice — the graph will look amazing."),
]

NOUNS = {squig.KIND_IEM: ("IEM", "IEMs", "e.g. Blessing 2, Monarch MkIV"),
         squig.KIND_HEADPHONE: ("headphone", "headphones", "e.g. HD 600, Sundara, DT 880")}


def _button(text, slot, name=None, tip=None):
    b = QPushButton(text)
    b.setCursor(Qt.CursorShape.PointingHandCursor)
    if name:
        b.setObjectName(name)
    if tip:
        b.setToolTip(tip)
    b.clicked.connect(slot)
    return b


def _hz(f) -> str:
    f = float(f)
    return f"{f / 1000:g}k" if f >= 1000 else f"{f:g}"


def style_small_plot(p):
    """The look of the small charts (error by number of bands)."""
    glass_paint.set_plot_background(p)
    p.setMenuEnabled(False)
    p.setMouseEnabled(x=False, y=False)
    p.hideButtons()
    p.showGrid(x=False, y=True, alpha=0.09)
    font = style.font("caption")
    plot_style.style_axes(p)
    for name in ("left", "bottom"):
        ax = p.getAxis(name)
        ax.setTickFont(font)
        ax.setStyle(tickLength=0, tickTextOffset=6)
    p.getAxis("left").setWidth(30)


def shield_icon(size=18) -> QIcon:
    """A small white shield (Windows marks buttons that ask for admin rights with one)."""
    pm = QPixmap(size * 2, size * 2)
    pm.setDevicePixelRatio(2.0)
    pm.fill(QColor(0, 0, 0, 0))
    p = QPainter(pm)
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    s = float(size)
    path = QPainterPath()
    path.moveTo(QPointF(s * 0.5, s * 0.08))
    path.lineTo(QPointF(s * 0.86, s * 0.22))
    path.cubicTo(QPointF(s * 0.86, s * 0.62), QPointF(s * 0.70, s * 0.80), QPointF(s * 0.5, s * 0.94))
    path.cubicTo(QPointF(s * 0.30, s * 0.80), QPointF(s * 0.14, s * 0.62), QPointF(s * 0.14, s * 0.22))
    path.closeSubpath()
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QColor(style.ON_ACCENT))      # ink on the primary button
    p.drawPath(path)
    half = QPainterPath()
    half.moveTo(QPointF(s * 0.5, s * 0.2))
    half.lineTo(QPointF(s * 0.76, s * 0.3))
    half.cubicTo(QPointF(s * 0.75, s * 0.6), QPointF(s * 0.64, s * 0.72), QPointF(s * 0.5, s * 0.82))
    half.closeSubpath()
    p.setBrush(QColor(style.ACCENT))
    p.drawPath(half)
    p.end()
    return QIcon(pm)


def find_apo_config_dir() -> Path | None:
    """The Equalizer APO config folder at a known install location, without asking anything."""
    return next((d for d in APO_CONFIG_DIRS if d.exists()), None)


def apo_config_dir(parent) -> Path | None:
    """The Equalizer APO config folder: a known install location, or the folder the user picks."""
    found = find_apo_config_dir()
    if found is not None:
        return found
    chosen = QFileDialog.getExistingDirectory(parent, "Select the Equalizer APO 'config' folder")
    return Path(chosen) if chosen else None


def _run_keeping_ui_alive(fn):
    """Run fn() in a worker thread while the window keeps repainting (a local event loop), then return its result
    or raise its exception. Used for the admin write: the UAC prompt can stay open for up to two minutes."""
    box: dict = {}

    def work():
        try:
            box["result"] = fn()
        except BaseException as e:  # noqa: BLE001 - handed back to the caller below
            box["error"] = e
    thread = threading.Thread(target=work, name="squigmatch-admin-write", daemon=True)
    loop = QEventLoop()
    timer = QTimer()
    timer.setInterval(50)
    timer.timeout.connect(lambda: loop.quit() if not thread.is_alive() else None)
    thread.start()
    timer.start()
    loop.exec(QEventLoop.ProcessEventsFlag.ExcludeUserInputEvents)
    timer.stop()
    thread.join()
    if "error" in box:
        raise box["error"]
    return box.get("result")


def _put_back(written, keep) -> list[Path]:
    """Undo [(path, what it held or None, what was written)], newest first; the dated copies in `keep` go last, once nothing needs
    them. Returns the files that couldn't be put back."""
    stuck = []
    for path, old, data in sorted(reversed(written), key=lambda w: w[0] in keep):
        if path in keep and stuck:
            continue
        try:
            if old is None:
                apo_push._delete(path, data)
            else:
                apo_push._replace(path, old, expected=data)
        except (OSError, elevate.DestinationChanged):
            stuck.append(path)
    return stuck


def write_protected(parent, status, files: dict, folder: Path, expected=None, keep=()) -> bool:
    """Write {path: bytes}, in order, each swapped in whole; if one can't be, those before it are put back. Where
    Windows refuses (Program Files), ask for admin rights once and write them all that way. `expected` is {path: the
    bytes read from it, or None}, for elevate.DestinationChanged (raised here too), and `keep` names the dated
    copies among `files`. Returns False (with the reason shown) if nothing could be written."""
    def saved() -> str:
        copies = [str(p) for p in keep if p.exists()]
        return f" The earlier file is saved as {', '.join(copies)}." if copies else ""

    written = []
    try:
        for path, data in files.items():
            old = path.read_bytes() if path.exists() else None
            apo_push._replace(path, data, expected=(expected or {}).get(path, old))
            written.append((path, old, data))
        return True
    except (OSError, elevate.DestinationChanged) as e:
        stuck = _put_back(written, keep)
        if isinstance(e, elevate.DestinationChanged) and not stuck:
            raise
        if stuck:
            why = f"{', '.join(map(str, stuck))} could not be put back.{saved()}"
        elif not isinstance(e, PermissionError):
            why = f"{e.strerror or e}. Nothing was changed."
        elif apo_push.only_held(e):     # admin rights wouldn't help
            why = f"{Path(e.filename).name} may be open in another program. Nothing was changed."
        elif not elevate.available():
            why = f"there is no permission to write to {folder}. Nothing was changed."
        else:
            why = ""
        if why:
            status(f"Not pushed: {why}")
            QMessageBox.warning(parent, "Could not write", f"Could not write to {folder}: {why}")
            return False
    status("Waiting for admin permission to write to Equalizer APO's folder…")
    try:
        _run_keeping_ui_alive(lambda: elevate.write_files_as_admin(files, expected=expected, keep=keep))
        return True
    except elevate.ElevationCancelled:
        status("Not pushed: admin permission was declined, so nothing was changed.")
    except elevate.DestinationChanged:
        raise
    except elevate.ElevationFailed as e:
        status("Not pushed: the admin write failed.")
        QMessageBox.warning(parent, "Could not write with admin rights",
                            f"Writing to {folder} with admin rights failed:\n\n{e}{saved()}\n\n"
                            "You can save the file with “Save APO / ParametricEQ…” and copy it there yourself.")
    return False


APO_NO_APO_HINT = "Equalizer APO isn't installed on this output — run its Configurator"
ADMIN_TRIES = 3     # how often a write starts again when a file changes under it (admin prompt, held file)
KEPT_CHANGING = "a file in Equalizer APO's folder kept changing while SquigMatch was writing it. Try again."


def output_choices(outputs, assignments) -> list[tuple[str, str, bool, str]]:
    """The "Use it for:" entries as (text, key, connected, tooltip). key is "" for the default entry (all
    outputs, or all the others once some output has its own profile) or an endpoint GUID."""
    first = "All other outputs" if assignments.get("outputs") else "All outputs"
    rows = [(first, "", True, "")]
    for o in apo_outputs.pickable(outputs, assignments):
        text, tip = o.label, ""
        if not o.active:
            text += " (not connected)"
        if o.apo_installed is False:
            text += f" ({APO_NO_APO_HINT})"
            tip = APO_NO_APO_HINT
        rows.append((text, o.guid, o.active, tip))
    return rows


def _push_dialog(parent, default_name: str, outputs, assignments):
    """Profile name + where to use it. Returns (name, key) or None; key as in output_choices."""
    dlg = QDialog(parent)
    dlg.setWindowTitle("Push to Equalizer APO")
    lay = QVBoxLayout(dlg)
    lbl = QLabel("Profile name (saved as '<name>.txt' in Equalizer APO's config folder):")
    lbl.setTextFormat(Qt.TextFormat.PlainText)  # '<name>' would otherwise be read as an HTML tag
    lay.addWidget(lbl)
    edit = QLineEdit(default_name)
    lay.addWidget(edit)
    lay.addWidget(QLabel("Use it for:"))
    combo = QComboBox()
    for text, key, connected, tip in output_choices(outputs, assignments):
        combo.addItem(text, key)
        i = combo.count() - 1
        if not connected:
            dim = QColor(style.TEXT)
            dim.setAlphaF(0.38)      # Material's disabled-text opacity
            combo.setItemData(i, dim, Qt.ItemDataRole.ForegroundRole)
        if tip:
            combo.setItemData(i, tip, Qt.ItemDataRole.ToolTipRole)
    lay.addWidget(combo)
    hint = QLabel("Only connected outputs are listed: plug one in to give it its own profile.")
    hint.setWordWrap(True)
    hint.setObjectName("caption")
    lay.addWidget(hint)
    buttons = QDialogButtonBox(QDialogButtonBox.StandardButton.Ok | QDialogButtonBox.StandardButton.Cancel)
    buttons.accepted.connect(dlg.accept)
    buttons.rejected.connect(dlg.reject)
    lay.addWidget(buttons)
    dlg.setMinimumWidth(460)
    if dlg.exec() != QDialog.DialogCode.Accepted:
        return None
    return edit.text(), combo.currentData()


def current_assignments(old_cfg: bytes) -> tuple[dict, list[str]]:
    """(assignments, the outputs the default is written for) as config.txt has them now, read exactly as the Compose
    app reads them (the block wins over this app's record). ValueError when the block can't be understood."""
    return apo_push.current_assignments(old_cfg, apo_outputs.load_assignments())


def unreadable_block(main_cfg: Path, error: ValueError) -> str:
    return (f"SquigMatch can't read its own block in {main_cfg}: {error}. Nothing was changed. Fix or remove the "
            "block by hand.")


def _all_guids(outputs, others) -> list[str]:
    """Every output the default is written for: the ones listed, plus any config.txt names that can't be seen now."""
    listed = [o.guid for o in outputs]
    seen = {g.casefold() for g in listed}
    return listed + [g for g in others if g.casefold() not in seen]


def _assign(assignments: dict, choice, filename: str, label: str) -> dict:
    if choice:      # keep config.txt's own spelling, so one output is never listed twice
        choice = next((g for g in assignments["outputs"] if g.casefold() == choice.casefold()), choice)
    return apo_outputs.apply_choice(assignments, choice or None, filename, label)


RECORD_UNSAVED = apo_push.RECORD_UNSAVED


def write_assignments(parent, status, assignments: dict, cfg_dir: Path, outputs, extra_files=None, others=(),
                      replaced=None, copies=(), notes=None) -> bool:
    """Regenerate SquigMatch's block in config.txt for `assignments` and write it (plus `extra_files`) in one
    write_protected call, keeping a dated copy of a config.txt that changes, then remember the assignments. `replaced`
    is {path: what it holds now or None} for the extra files, `copies` the dated copies among them. Call it holding
    apo_push.apo_lock(), so no dialog is opened for what can wait: it goes into `notes`. Raises UnicodeEncodeError like apo_updated_config, and elevate.DestinationChanged."""
    main_cfg = cfg_dir / export.APO_MAIN_CONFIG
    exists = main_cfg.exists()
    old_cfg = main_cfg.read_bytes() if exists else b""
    new_cfg = export.apo_updated_config_assignments(
        old_cfg, assignments["default"], apo_outputs.per_output_files(assignments), _all_guids(outputs, others))
    changed = new_cfg != old_cfg
    files = {apo_push.backup_path(main_cfg): old_cfg} if changed and exists else {}     # written first
    keep = [*files, *copies]
    files.update(extra_files or {})
    if changed:
        files[main_cfg] = new_cfg
    expected = {**dict.fromkeys(keep), **(replaced or {}), main_cfg: old_cfg if exists else None}
    if files and not write_protected(parent, status, files, cfg_dir, expected, tuple(keep)):
        return False
    if not apo_outputs.save_assignments(assignments) and notes is not None:
        notes.append(RECORD_UNSAVED)
    return True


def _describe_active(assignments: dict, choice, filename: str, label: str) -> str:
    if choice:
        return f"Active in Equalizer APO for {label}: {filename}"
    if assignments["outputs"]:
        return f"Active in Equalizer APO for all other outputs: {filename}"
    return f"Active in Equalizer APO: {filename}"


def push_profile(parent, status, filters, preamp: float, header_for, default_name: str) -> bool:
    """Save a profile in Equalizer APO's config folder and, if the user agrees, make it the active one
    for all outputs or for one output device.

    Shared by the workspaces and the manual EQ editor. `header_for(stem)` gives the comment lines of the
    profile called `stem`; `status(text)` reports the outcome. Returns True when the profile file was written.
    """
    cfg_dir = apo_config_dir(parent)
    if cfg_dir is None:
        return False
    main_cfg = cfg_dir / export.APO_MAIN_CONFIG
    try:
        old_cfg = main_cfg.read_bytes() if main_cfg.exists() else b""
    except OSError as e:
        status(f"Not pushed: {e}")
        QMessageBox.critical(parent, "Could not read config.txt", str(e))
        return False
    def unreadable(error: ValueError) -> bool:
        status(f"Not pushed: {unreadable_block(main_cfg, error)}")
        QMessageBox.warning(parent, "Could not read config.txt", unreadable_block(main_cfg, error))
        return False

    try:
        assignments, others = current_assignments(old_cfg)
    except ValueError as e:
        return unreadable(e)
    outputs = apo_outputs.list_outputs()
    picked = _push_dialog(parent, default_name, outputs, assignments)
    if picked is None:
        return False
    name, choice = picked
    stem = export.safe_filename(name)
    filename = f"{stem}.txt"
    target = cfg_dir / filename
    if export.is_reserved_apo_name(stem):
        QMessageBox.warning(parent, "Choose another name", apo_push.reserved_name())
        status("Not pushed: choose a profile name other than 'config'.")
        return False
    label = next((o.label for o in outputs if o.guid == choice), choice or "")
    activate = None         # the answer to "Activate…", once it has been asked
    confirmed = None        # what the user agreed to change: (a file of their own, the other outputs using the name)
    changed_under_us = 0
    notes: list[str] = []
    succeeded = False
    try:
        # the profile as a text-mode write would store it (the platform's line endings)
        data = export.apo_text(filters, preamp, header_for(stem)).replace("\n", os.linesep).encode("utf-8")
        # Everything that can fail or needs an answer happens before the first byte is written. The dialogs can stay
        # open a long time, so each pass starts from what the files say now, under the lock; questions are asked
        # outside it and then everything is looked at again.
        while True:
            with apo_push.apo_lock():
                exists = main_cfg.exists()
                old_cfg = main_cfg.read_bytes() if exists else b""
                try:
                    assignments, others = current_assignments(old_cfg)
                except ValueError as e:
                    return unreadable(e)
                old = target.read_bytes() if target.exists() else None
                foreign = old is not None and not export.is_squigmatch_profile(old)
                also = [] if old is None else apo_push.also_uses(assignments, outputs, choice or None, filename)
                risk = (old if foreign else None, also) if foreign or also else None
                new_assign = _assign(assignments, choice, filename, label)
                try:
                    new_cfg = export.apo_updated_config_assignments(
                        old_cfg, new_assign["default"], apo_outputs.per_output_files(new_assign),
                        _all_guids(outputs, others))
                except UnicodeEncodeError:
                    refusal = ("Choose another name", "Not pushed: the profile name doesn't fit config.txt's encoding.",
                               f"{main_cfg} is saved in an encoding that can't hold some characters of '{stem}'. Use "
                               "a name with plain letters and digits, or re-save config.txt as UTF-8. Nothing was "
                               "changed.")
                    break
                if activate is not False and not apo_push.reaches(new_cfg, choice or None, filename):
                    why = apo_push.nothing_plays(filename)
                    refusal = ("Choose an output", f"Not pushed: {why}", why)
                    break
                managed = export.apo_has_managed_include(export.decode_config(old_cfg)[0])
                asking = "replace" if risk and risk != confirmed else (
                    "activate" if activate is None and not managed else "")
                if not asking:
                    copies = {apo_push.backup_path(target): old} if foreign else {}
                    files = {**copies, target: data}
                    try:
                        if activate is not False:
                            if not write_assignments(parent, status, new_assign, cfg_dir, outputs, files, others,
                                                     {target: old}, tuple(copies), notes):
                                return False
                            done = _describe_active(new_assign, choice, filename, label)
                            if not notes:
                                status(done)
                                return True
                            succeeded = True
                            refusal = ("Equalizer APO", f"{done}. {notes[0]}", notes[0])     # said once the lock is free
                            break
                        named = [assignments["default"], *apo_outputs.per_output_files(assignments).values()]
                        if any(f and f.casefold() == filename.casefold() for f in named):
                            status(f"Not pushed: config.txt uses {filename} now, so it was left as it is.")
                            return False
                        if not write_protected(parent, status, files, cfg_dir,
                                               {**dict.fromkeys(copies), target: old}, tuple(copies)):
                            return False
                        status(f"Wrote {target} — not active (config.txt unchanged).")
                        return True
                    except elevate.DestinationChanged:
                        changed_under_us += 1
                        if changed_under_us >= ADMIN_TRIES:
                            status(f"Not pushed: {KEPT_CHANGING}")
                            QMessageBox.warning(parent, "Could not write", f"Not pushed: {KEPT_CHANGING}")
                            return False
            if asking == "replace":
                shared = f"{', '.join(also)} also uses {filename}, so that EQ changes too." if also else ""
                if foreign:
                    title = "Replace this file?"
                    text = (f"{target} already exists and was not written by SquigMatch.\n\nReplace it? A dated "
                            f"copy is kept. {shared}").rstrip()
                else:
                    title, text = "Change other outputs too?", f"{shared}\n\nReplace it?"
                if QMessageBox.question(parent, title, text) != QMessageBox.StandardButton.Yes:
                    status(f"Not pushed: {filename} was left as it is.")
                    return False
                confirmed = risk
            elif asking == "activate":
                ans = QMessageBox.question(
                    parent, "Activate in Equalizer APO?",
                    f"The profile will be saved as {target}.\n\nEqualizer APO only loads it if config.txt includes "
                    "it. Let SquigMatch manage one marked block at the end of config.txt? Each push updates that "
                    "block, which includes your profile for all outputs or for the output you picked (different "
                    "outputs can have different profiles); nothing else in config.txt is changed.")
                activate = ans == QMessageBox.StandardButton.Yes
        title, line, text = refusal         # the loop only ends this way; said once the lock is free
        status(line)
        QMessageBox.warning(parent, title, text)
        return succeeded
    except EngineProblem as e:      # another SquigMatch window holds the lock
        status(f"Not pushed: {e}")
        QMessageBox.warning(parent, "Could not write", str(e))
        return False
    except UnicodeEncodeError:
        status("Not pushed: config.txt's encoding can't hold the profile names; nothing changed.")
        return False
    except OSError as e:
        status(f"Not pushed: {e}")
        QMessageBox.critical(parent, "Could not write", str(e))
        return False


class Workspace(QWidget):
    fit_finished = pyqtSignal()

    def __init__(self, kind: str, audio_engine, device_list, lib: library.Library, is_current, parent=None):
        super().__init__(parent)
        self.kind = kind
        self.noun, self.noun_plural, self.example = NOUNS[kind]
        self.audio = audio_engine
        self.devices = device_list
        self.library = lib
        self.is_current = is_current
        self.runner = TaskRunner(self)
        self.library_window = None

        self.index: list[dict] = []
        self.label_to_entry: dict[str, dict] = {}
        self._index_started = False
        self.curves: list[dict] = []              # target curves (standard and reviewer) from the squig sites
        self.curves_loaded = False
        # (curve entry, its Measurement) while the target is a target curve. It stops counting as soon as the
        # target stack is anything else, so every other way of loading a target returns to normal by itself.
        self._target_curve: tuple[dict, measurements.Measurement] | None = None
        self.stacks: dict[str, list] = {s: [] for s in SIDES}
        # Bumped whenever a side's measurements change. Downloads and fits remember the numbers they started
        # with, so a result that arrives after the user moved on is dropped instead of applied to the wrong pair.
        self.generation: dict[str, int] = {s: 0 for s in SIDES}
        self.entries: dict[str, dict | None] = {s: None for s in SIDES}
        self.summaries: dict[str, measurements.StackSummary | None] = {s: None for s in SIDES}
        self.prefs = prefs.Preferences()
        self.fit_prefs = prefs.Preferences()      # preferences baked into the last fit's target
        self.fit_layered = True                   # was the last fit done with layering on?
        self.base_filters: list[PEQFilter] = []
        self.fit_result: optimizer.OptimizeResult | None = None
        self._curves: dict = {}
        self._last: dict = {}
        self._pending_fit = (self.prefs, True)

        self._build_ui()
        self._on_device_changed()
        self._on_bands_changed(self.bands_spin.value())
        self.refresh_library_views()
        self._refresh()
        style.on_look(self, self.restyle)

    # ------------------------------------------------------------------ lifecycle (called by MainWindow)
    def ensure_index(self):
        if not self._index_started:
            self._index_started = True
            self._start_index(force=False)

    def activate(self):
        """This tab became visible: hand it the shared audio engine."""
        if self._last:
            self.audio.set_filters(self._last.get("filters", []))
        self._sync_audio_ui()

    def shutdown(self):
        self.runner.shutdown()
        if self.library_window is not None:
            self.library_window.close()

    # ------------------------------------------------------------------ start-up defaults and profiles (Settings)
    def _device_index(self, name) -> int | None:
        for i in range(self.device_combo.count()):
            if self.device_combo.itemData(i).name == name:
                return i
        return None

    def apply_defaults(self, d: dict) -> None:
        """Start-up defaults from ui.json: device, max out, bands and the three switches."""
        idx = self._device_index(d.get("device"))
        if idx is not None:
            self.device_combo.setCurrentIndex(idx)      # runs _on_device_changed (band and gain limits)
        self.max_out_chk.setChecked(bool(d.get("max_out", False)))
        self._release_locks()                           # a default is the user's wish, whatever the device does with it
        self.bands_spin.setValue(int(d.get("bands", 10)))
        self.shelves_chk.setChecked(bool(d.get("shelves", True)))
        self._hold_shelves(bool(d.get("shelves", True)))
        self._apply_device_locks()
        self.smooth_chk.setChecked(bool(d.get("smooth", True)))

    def settings_snapshot(self) -> dict:
        """The fit settings and target preferences as a plain dict (what a profile stores)."""
        return {
            "device": self._device().name,
            "bands": self._wish_value("bands"),
            "max_out": self.max_out_chk.isChecked(),
            "limits": {k: self._wish_value(k) for k in self._limit_spins()},
            "switches": {"shelves": self._shelves_wish(), "smooth": self.smooth_chk.isChecked(),
                         "agree": self.agree_chk.isChecked()},
            "prefs": {k: s.value() for k, s in self.pref_spins.items()},
            "layered": self.layer_chk.isChecked(),
            # The chosen target curve (None when the target is an IEM, which a profile doesn't store).
            "target_curve": ({k: c.get(k, "") for k in ("name", "reviewer", "rig", "base_url", "url")}
                             if (c := self.target_curve()) is not None else None),
        }

    def apply_snapshot(self, snap: dict) -> None:
        """Set this workspace to a profile. Raises ValueError/TypeError/KeyError for a damaged profile."""
        def number(spin, value):
            return int(value) if isinstance(spin, QSpinBox) else float(value)

        def quietly(widget, action):
            widget.blockSignals(True)
            try:
                action()
            finally:
                widget.blockSignals(False)

        idx = self._device_index(snap.get("device"))
        if idx is not None and idx != self.device_combo.currentIndex():
            self.device_combo.setCurrentIndex(idx)
        max_out = bool(snap.get("max_out", False))
        if self.max_out_chk.isChecked() != max_out:
            self.max_out_chk.setChecked(max_out)        # runs _on_max_out, which may restore saved limits
        self._release_locks()                           # the profile's values go in as they are; the device limits them after
        limits = snap.get("limits") or {}
        if not max_out:
            for key, spin in self._limit_spins().items():
                if key in limits:
                    quietly(spin, lambda s=spin, v=limits[key]: s.setValue(number(s, v)))
        self.bands_spin.setValue(int(snap.get("bands", self.bands_spin.value())))
        switches = snap.get("switches") or {}
        wish = bool(switches["shelves"]) if "shelves" in switches else self._shelves_wish()
        for key, chk in (("shelves", self.shelves_chk), ("smooth", self.smooth_chk), ("agree", self.agree_chk)):
            if key in switches:
                quietly(chk, lambda c=chk, v=bool(switches[key]): c.setChecked(v))
        prefs_in = snap.get("prefs") or {}
        for key, spin in self.pref_spins.items():
            if key in prefs_in:
                quietly(spin, lambda s=spin, v=prefs_in[key]: s.setValue(number(s, v)))
        if "layered" in snap:
            quietly(self.layer_chk, lambda: self.layer_chk.setChecked(bool(snap["layered"])))
        self._hold_shelves(wish)
        self._apply_device_locks()
        self._update_send_btn()
        self._on_prefs_changed()                        # also refreshes the graph and the metrics
        self._refresh()
        saved = snap.get("target_curve")
        if isinstance(saved, dict) and saved.get("name"):  # profiles from before target curves have none
            fields = {k: saved.get(k, "") for k in ("name", "reviewer", "rig", "base_url", "url")}
            if not all(isinstance(v, str) for v in fields.values()):
                raise ValueError("the saved target curve is damaged")
            current = self.target_curve()
            if current is None or target_curves.curve_key(current["name"]) != target_curves.curve_key(fields["name"]) \
                    or current.get("rig") != fields["rig"]:
                self.load_curve(self._resolve_curve(**fields))

    def list_title(self, name: str) -> str:
        return f"My {self.noun_plural}" if name == library.OWNED else "Favourites"

    # ------------------------------------------------------------------ UI construction
    def _build_ui(self):
        root = QVBoxLayout(self)
        root.setContentsMargins(16, 4, 16, 10)
        root.setSpacing(12)
        root.addLayout(self._build_selection())
        root.addWidget(self._toolbar_frame())

        split = QSplitter(Qt.Orientation.Horizontal)
        split.setChildrenCollapsible(False)
        split.setHandleWidth(style.GAP)   # the QSS handle width is ignored by Qt; without this the cards touch
        left = QWidget()
        lv = QVBoxLayout(left)
        lv.setContentsMargins(0, 0, 0, 0)
        lv.setSpacing(12)
        lv.addWidget(self._build_plot(), stretch=1)
        lower = QHBoxLayout()
        lower.setSpacing(12)
        lower.addWidget(self._build_prefs(), 2)
        lower.addWidget(self._build_range_table(), 3)
        lv.addLayout(lower)
        split.addWidget(left)

        column = QWidget()
        rv = QVBoxLayout(column)
        rv.setContentsMargins(0, 0, 6, 0)
        rv.setSpacing(12)
        rv.addWidget(self._build_optimizer())
        rv.addWidget(self._build_tabs())
        rv.addWidget(self._build_audio())
        rv.addWidget(self._build_export())
        rv.addStretch(1)
        scroll = QScrollArea()
        scroll.setWidget(column)
        scroll.setWidgetResizable(True)
        scroll.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        scroll.setMinimumWidth(470)
        split.addWidget(scroll)
        split.setStretchFactor(0, 3)
        split.setStretchFactor(1, 1)
        split.setSizes([1120, 500])
        root.addWidget(split, stretch=1)

        status = QHBoxLayout()
        status.setSpacing(12)
        self.status_lbl = label("Starting…", "caption")
        self.progress = QProgressBar()
        self.progress.setRange(0, 100)
        self.progress.setTextVisible(False)
        self.progress.setFixedWidth(220)
        status.addWidget(self.status_lbl, stretch=1)
        status.addWidget(self.progress)
        root.addWidget(glass_strip(status))

    def _side_title(self, side: str) -> str:
        return (f"<span style='color:{style.SIDE_COLOUR[side]}'>●</span>&nbsp; {side.title()} "
                f"<span style='color:{style.TEXT_3}; font-weight:400'>{self.noun}</span>")

    @staticmethod
    def _completer_qss() -> str:
        return (f"QListView {{ background: {style.FILL}; border: 1px solid {style.SEPARATOR}; "
                f"border-radius: {style.RADIUS['menu']}px; padding: 4px; }} QListView::item {{ padding: 5px 8px; "
                f"border-radius: {style.RADIUS['chip']}px; }} QListView::item:selected {{ background: {style.SECONDARY_CONTAINER}; color: {style.ON_SECONDARY_CONTAINER}; }}")

    def _build_selection(self):
        row = QHBoxLayout()
        row.setSpacing(10)
        self.search, self.completer, self.variant_combo, self.rig_lbl = {}, {}, {}, {}
        self.fav_btn, self.mine_btn, self.quick, self.side_cards = {}, {}, {}, {}
        self._side_titles, self._completer_popups = {}, []
        for side in SIDES:
            card = Card()
            self._side_titles[side] = card.title_lbl
            card.title_lbl.setTextFormat(Qt.TextFormat.RichText)
            card.title_lbl.setText(self._side_title(side))
            card.body.addLayout(card.header)
            rig = label("", "pill")
            rig.setVisible(False)
            card.header.insertWidget(1, rig)

            fav = self._tonal_tool()
            fav.setText("☆")
            fav.setToolTip(f"Add or remove this {self.noun} (and variant) in your Favourites")
            fav.clicked.connect(lambda _=False, s=side: self._toggle_list(s, library.FAVOURITES))
            mine = self._tonal_tool()
            mine.setText("+ Mine")
            mine.setToolTip(f"Add or remove this {self.noun} in My {self.noun_plural} (the ones you own)")
            mine.clicked.connect(lambda _=False, s=side: self._toggle_list(s, library.OWNED))
            quick = QComboBox()
            quick.setMinimumWidth(170)
            quick.setToolTip(f"Load straight from My {self.noun_plural} or Favourites")
            quick.activated.connect(lambda idx, s=side: self._on_quick_pick(s, idx))
            for w in (fav, mine, quick):
                card.header.addWidget(w)

            edit = QLineEdit()
            edit.setObjectName("search")
            edit.setClearButtonEnabled(True)
            edit.setPlaceholderText(f"Search {self.noun_plural}  ·  {self.example}")
            comp = QCompleter()
            comp.setCaseSensitivity(Qt.CaseSensitivity.CaseInsensitive)
            comp.setFilterMode(Qt.MatchFlag.MatchContains)
            comp.setMaxVisibleItems(15)
            comp.popup().setStyleSheet(self._completer_qss())
            self._completer_popups.append(comp.popup())
            edit.setCompleter(comp)
            comp.activated.connect(lambda text, s=side: self._choose(s, text))
            edit.returnPressed.connect(lambda s=side: self._choose(s, self.search[s].text()))
            combo = QComboBox()
            combo.setMinimumWidth(150)
            combo.setToolTip("Tips, nozzles, filters or modes this reviewer measured")
            combo.setEnabled(False)
            combo.hide()                                    # shown while it has items (_fill_variants)
            combo.currentIndexChanged.connect(lambda idx, s=side: self._on_variant_changed(s, idx))
            line = QHBoxLayout()
            line.setSpacing(8)
            line.addWidget(edit, stretch=1)
            line.addWidget(combo)
            card.add(line)
            if side == "target":
                card.add(self._build_curve_picker())
            else:
                card.add(self._curve_row_gap())        # the row the target card holds here, so the rows below line up

            acts = QHBoxLayout()
            acts.setSpacing(6)
            acts.addWidget(_button("Load", lambda _=False, s=side: self._choose(s, self.search[s].text()), "tinted"))
            acts.addWidget(_button("+ Stack", lambda _=False, s=side: self._stack_one(s), None,
                                   "Add this measurement to the average"))
            acts.addWidget(_button("Stack all", lambda _=False, s=side: self._stack_all(s), None,
                                   "Average every reviewer's measurement of this model (same rig only)"))
            acts.addStretch(1)
            acts.addWidget(_button("Import file…", lambda _=False, s=side: self._import_file(s), "plain",
                                   "Load a frequency response from a .txt or .csv file"))
            card.add(acts)

            self.search[side], self.completer[side], self.variant_combo[side], self.rig_lbl[side] = edit, comp, combo, rig
            self.fav_btn[side], self.mine_btn[side], self.quick[side] = fav, mine, quick
            self.side_cards[side] = card
            row.addWidget(card, stretch=1)
            if side == "source":
                swap = _button("⇄", self._swap, "round", "Swap source and target")
                row.addWidget(swap, alignment=Qt.AlignmentFlag.AlignVCenter)
        return row

    @staticmethod
    def _curve_row_gap():
        """An empty row as tall as the Target curve row: it keeps the Source and Target cards' rows level. It is built from
        the same widgets and never shown, so it follows whatever height the style gives them."""
        gap = QWidget()
        line = QHBoxLayout(gap)
        line.setContentsMargins(0, 0, 0, 0)
        line.setSpacing(8)
        line.addWidget(label("Target curve", "secondary"))
        line.addWidget(QComboBox(), stretch=1)
        policy = gap.sizePolicy()
        policy.setRetainSizeWhenHidden(True)
        gap.setSizePolicy(policy)
        gap.hide()
        return gap

    def _tonal_tool(self) -> QToolButton:
        """A ☆ / Mine button: a tonal pill as tall as the row's combo (the style marks it `on` when the item is in the list)."""
        b = QToolButton()
        b.setObjectName("tonalTool")
        b.setCursor(Qt.CursorShape.PointingHandCursor)
        h = control_height()
        b.setMinimumHeight(h)
        b.setMaximumHeight(h)
        style.pill(b, h)
        return b

    def _build_curve_picker(self):
        """The target card's second dropdown: tune to a standard target or a reviewer's own curve."""
        line = QHBoxLayout()
        line.setSpacing(8)
        lbl = label("Target curve", "secondary")
        combo = QComboBox()
        combo.setEditable(True)                          # type to search: the list runs to a few hundred
        combo.setInsertPolicy(QComboBox.InsertPolicy.NoInsert)
        combo.setMaxVisibleItems(20)
        combo.setMinimumContentsLength(18)
        combo.setSizeAdjustPolicy(QComboBox.SizeAdjustPolicy.AdjustToMinimumContentsLengthWithIcon)
        combo.lineEdit().setPlaceholderText("Standard or reviewer target (Harman, Super 22, Bad Guy…)")
        combo.setToolTip(f"Use a target curve instead of a target {self.noun}: standard references (Harman, "
                         "diffuse field, Etymotic…) and reviewers' own preference curves, from the squig.link sites")
        comp = QCompleter(combo)
        comp.setCaseSensitivity(Qt.CaseSensitivity.CaseInsensitive)
        comp.setFilterMode(Qt.MatchFlag.MatchContains)
        comp.setCompletionMode(QCompleter.CompletionMode.PopupCompletion)
        comp.setMaxVisibleItems(15)
        comp.setModel(QStringListModel([], comp))
        combo.setCompleter(comp)
        comp.activated.connect(self._on_curve_text)
        combo.activated.connect(self._on_curve_index)
        combo.lineEdit().returnPressed.connect(lambda: self._on_curve_text(combo.currentText()))
        self.curve_combo, self.curve_completer = combo, comp
        self._curve_by_label: dict[str, dict] = {}
        line.addWidget(lbl)
        line.addWidget(combo, stretch=1)
        self._fill_curve_combo()
        return line

    def _toolbar_frame(self) -> QFrame:
        """The toolbar row as one bar: a card-coloured frame (the frosted strip in Glass) with every control at one height."""
        return toolbar_frame(self._build_toolbar(), plain_first=True)

    def _build_toolbar(self):
        bar = QHBoxLayout()
        bar.setSpacing(8)
        bar.addWidget(_button(f"{self.noun[0].upper() + self.noun[1:]} library…", self.open_library, "plain",
                              f"Browse and filter every {self.noun} by brand, model, tips and nozzles; "
                              f"manage My {self.noun_plural} and Favourites"))
        bar.addWidget(_button("Re-index", lambda: self._start_index(force=True), "plain",
                              "Download squig.link's list of measurements again"))
        self.rig_warn = label("", "warning", wrap=True)
        bar.addWidget(self.rig_warn, stretch=1)
        # Rig converter (ui/rig_converter.py): the badge shows when a conversion is applied, the button when one would help.
        self.rig_badge_lbl = label("", "caption")
        self.rig_badge_lbl.setVisible(False)
        bar.addWidget(self.rig_badge_lbl)
        self.converter_btn = _button("Load converter\u2026", self._load_converter, "plain",
                                     "Load a 711\u21945128 conversion (a rough average, not a measurement)")
        self.converter_btn.setVisible(False)
        bar.addWidget(self.converter_btn)
        bar.addWidget(label("Level match", "secondary"))
        self.norm_combo = QComboBox()
        self.norm_combo.addItems(["Average 300 Hz – 3 kHz", "At a frequency"])
        self.norm_combo.currentIndexChanged.connect(self._on_norm_changed)
        bar.addWidget(self.norm_combo)
        self.norm_spin = QSpinBox()
        self.norm_spin.setRange(100, 5000)
        self.norm_spin.setValue(1000)
        self.norm_spin.setSuffix(" Hz")
        self.norm_spin.setEnabled(False)
        self.norm_spin.valueChanged.connect(lambda _v: self._refresh())
        bar.addWidget(self.norm_spin)
        self.comp_chk = Switch("711 ↔ 5128 compensation")
        self.comp_chk.setChecked(True)
        self.comp_chk.setToolTip("Correct for the difference between the two IEM measurement rigs (approximate)")
        self.comp_chk.toggled.connect(lambda _c: self._refresh())
        if self.kind != squig.KIND_IEM:   # hide() only: showing a widget before it has a parent flashes a window
            self.comp_chk.hide()
        bar.addSpacing(6)
        bar.addWidget(self.comp_chk)
        return bar

    def _build_plot(self):
        card = Card("Frequency response", "level-matched · hover for values · click a label to hide a curve")
        self.graph = ResponseGraph()
        card.add(self.graph, stretch=1)
        card.setMinimumHeight(500)
        self._curves = self.graph.curves
        self.nodes = self.graph.nodes
        self.spread = self.graph.spread
        self.plot = self.graph.top
        self.cursor_lbl = self.graph.readout
        return card

    def _build_prefs(self):
        card = Card("Target preferences", "on top of the target")
        card.header.addWidget(_button("Reset", self._reset_prefs, "plain"))
        g = QGridLayout()
        g.setHorizontalSpacing(10)
        g.setVerticalSpacing(8)
        self.pref_spins = {}
        specs = [("tilt", "Tilt", " dB/oct", -3.0, 3.0, 0.1, "Pivots around 1 kHz"),
                 ("bass", "Bass", " dB", -12.0, 12.0, 0.5, "Low shelf at 105 Hz"),
                 ("treble", "Treble", " dB", -12.0, 12.0, 0.5, "High shelf at 4.5 kHz"),
                 ("eargain", "Ear gain", " dB", -8.0, 8.0, 0.5, "Peak at 2.75 kHz")]
        for i, (key, text, suffix, lo, hi, step, tip) in enumerate(specs):
            s = QDoubleSpinBox()
            s.setRange(lo, hi)
            s.setSingleStep(step)
            s.setDecimals(2 if key == "tilt" else 1)
            s.setSuffix(suffix)
            s.setToolTip(tip)
            s.valueChanged.connect(self._on_prefs_changed)
            self.pref_spins[key] = s
            lbl = label(text, "secondary")
            lbl.setToolTip(tip)
            g.addWidget(lbl, i // 2, (i % 2) * 2)
            g.addWidget(s, i // 2, (i % 2) * 2 + 1)
        g.setColumnStretch(1, 1)
        g.setColumnStretch(3, 1)
        card.add(g)
        self.layer_chk = Switch("Add as separate filters")
        self.layer_chk.setChecked(True)
        self.layer_chk.setToolTip("On: preferences are extra filters, so they change instantly (up to 7 filters).\n"
                                  "Off: they're fitted into the target, using the fit's bands; changing them needs a re-fit.")
        self.layer_chk.toggled.connect(self._on_prefs_changed)
        card.add(self.layer_chk)
        card.body.addStretch(1)
        return card

    def _build_range_table(self):
        card = Card("By frequency range", "average level, level-matched")
        t = QTableWidget(len(ACOUSTIC_RANGES), 6)
        t.setHorizontalHeaderLabels(["RANGE", "HZ", "SOURCE", "TARGET", "NEEDED", "ERROR AFTER EQ"])
        t.horizontalHeader().setSectionResizeMode(QHeaderView.ResizeMode.Stretch)
        t.horizontalHeader().setDefaultAlignment(Qt.AlignmentFlag.AlignLeft | Qt.AlignmentFlag.AlignVCenter)
        t.verticalHeader().setVisible(False)
        t.verticalHeader().setDefaultSectionSize(27)
        t.setShowGrid(False)
        t.setEditTriggers(QTableWidget.EditTrigger.NoEditTriggers)
        t.setSelectionMode(QTableWidget.SelectionMode.NoSelection)
        t.setFocusPolicy(Qt.FocusPolicy.NoFocus)
        t.setVerticalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        t.setFixedHeight(27 * len(ACOUSTIC_RANGES) + 40)
        card.add(t)
        self.range_table = t
        return card

    def _build_optimizer(self):
        card = Card("Fit EQ")
        self._connected_info = None          # the connected USB/Bluetooth EQ device, shown as combo entry 0
        self._after_connected = None         # name of the entry selected before it arrived
        self._shelves_saved = None           # the shelves switch as the user had it, while a no-shelf device is chosen
        self._locking = False                # the device is fitting the controls: their changes are not the user's
        self._seg_tips: list = []            # the band chips' own tooltips, to put back
        self._wish: dict = {}                # the user's own value of each setting the chosen device overrides (key -> value)
        self._lock_tips: dict = {}           # the tooltips of the controls the device greyed out, to put back
        self.send_to_device = None           # callback(kind, slot id or None), given by the main window
        g = QGridLayout()
        g.setHorizontalSpacing(10)
        g.setVerticalSpacing(8)
        g.addWidget(label("Device", "secondary"), 0, 0)
        self.device_combo = QComboBox()
        for d in self.devices:
            self.device_combo.addItem(d.name + ("" if d.verified else " *"), d)
        self.device_combo.currentIndexChanged.connect(self._on_device_changed)
        g.addWidget(self.device_combo, 0, 1)
        self.slot_lbl = label("Slot", "secondary")
        self.slot_combo = QComboBox()
        self.slot_combo.setToolTip("Choose which writable slot on the connected device to send this fit to")
        self.slot_combo.currentIndexChanged.connect(lambda _i: self._update_send_btn())
        self.slot_lbl.hide()
        self.slot_combo.hide()
        g.addWidget(self.slot_lbl, 1, 0)
        g.addWidget(self.slot_combo, 1, 1)
        g.addWidget(label("Bands", "secondary"), 2, 0)
        bands = QHBoxLayout()
        bands.setSpacing(8)
        self.bands_spin = QSpinBox()
        self.bands_spin.setRange(1, MAX_BANDS)
        self.bands_spin.setValue(10)
        self.bands_spin.setFixedWidth(58)
        self.bands_spin.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.bands_spin.setToolTip("Beyond about 10–20 bands you fit measurement noise, not sound. Up to 100 allowed anyway.")
        self.bands_spin.valueChanged.connect(self._on_bands_changed)
        self.bands_spin.valueChanged.connect(self._on_bands_edited)
        bands.addWidget(self.bands_spin)
        self.bands_seg = Segmented([str(n) for n in BAND_PRESETS])
        for n, b in zip(BAND_PRESETS, self.bands_seg.buttons):
            if n > optimizer.PLACEBO_BANDS:
                b.setProperty("placebo", True)
                b.setToolTip("Placebo mode. Works exactly as well as you believe it does.")
        self.bands_seg.clicked.connect(lambda i: self.bands_spin.setValue(BAND_PRESETS[i]))
        bands.addWidget(self.bands_seg, stretch=1)
        g.addLayout(bands, 2, 1)
        g.setColumnStretch(1, 1)
        card.add(g)
        self.placebo_lbl = label("", "placebo", wrap=True)
        self.placebo_lbl.setVisible(False)
        card.add(self.placebo_lbl)

        self.max_out_chk = Switch("Max out")
        self.max_out_chk.setToolTip("Uses 20 Hz – 16 kHz and the most gain and Q the device allows, trusts every "
                                    "frequency in that range equally and drops the soft limits, so the EQ follows even "
                                    "extreme differences as closely as it can. Above 16 kHz measurements are mostly "
                                    "the test coupler, so no bands are spent there.")
        self.max_out_chk.toggled.connect(self._on_max_out)
        mo = QHBoxLayout()
        mo.addWidget(self.max_out_chk)
        mo.addWidget(label("follow the target as closely as the device allows", "caption"), stretch=1)
        card.add(mo)

        def spin(lo, hi, val, step, suffix, dec=1, integer=False):
            s = QSpinBox() if integer else QDoubleSpinBox()
            s.setRange(lo, hi)
            s.setValue(val)
            s.setSingleStep(step)
            s.setSuffix(suffix)
            if not integer:
                s.setDecimals(dec)
            return s

        self.min_spin = spin(20, 1000, 20, 10, " Hz", integer=True)
        self.max_spin = spin(2000, 20000, 16000, 500, " Hz", integer=True)
        self.boost_spin = spin(1.0, optimizer.MAX_OUT_GAIN_DB, 12.0, 1.0, " dB")
        self.cut_spin = spin(-optimizer.MAX_OUT_GAIN_DB, -1.0, -18.0, 1.0, " dB")
        self.q_spin = spin(1.0, optimizer.MAX_OUT_Q, 10.0, 0.5, "")
        self.rolloff_spin = spin(4000, 20000, 8000, 500, " Hz", integer=True)
        self.cap_spin = spin(0.0, optimizer.MAX_OUT_GAIN_DB, 6.0, 1.0, " dB")
        for s in (self.min_spin, self.max_spin):
            s.valueChanged.connect(lambda _v: self._refresh())
        self._static_ranges = {key: (sp.minimum(), sp.maximum()) for key, sp in
                               (("bands", self.bands_spin), ("min", self.min_spin), ("max", self.max_spin),
                                ("boost", self.boost_spin), ("cut", self.cut_spin), ("q", self.q_spin))}
        self.limits_box = QWidget()
        lg = QGridLayout(self.limits_box)
        lg.setContentsMargins(0, 0, 0, 0)
        lg.setHorizontalSpacing(10)
        lg.setVerticalSpacing(8)
        rows = [("Match from", self.min_spin, "to", self.max_spin),
                ("Max boost", self.boost_spin, "Max cut", self.cut_spin),
                ("Max Q", self.q_spin, "Trust less above", self.rolloff_spin),
                ("Treble boost cap", self.cap_spin, None, None)]
        for i, (l1, w1, l2, w2) in enumerate(rows):
            lg.addWidget(label(l1, "secondary"), i, 0)
            lg.addWidget(w1, i, 1)
            if l2:
                lg.addWidget(label(l2, "secondary"), i, 2)
                lg.addWidget(w2, i, 3)
        self.cap_spin.setToolTip("Most a boost above 10 kHz may rise over the EQ's mid level")
        self.rolloff_spin.setToolTip("Measurements are less reliable in the treble, so errors above this count for less")
        lg.setColumnStretch(1, 1)
        lg.setColumnStretch(3, 1)
        card.add(self.limits_box)

        self.shelves_chk = Switch("Shelf filters")
        self.shelves_chk.setChecked(True)
        self.agree_chk = Switch("Weight by reviewer agreement")
        self.agree_chk.setChecked(True)
        self.agree_chk.setToolTip("With stacked measurements, trust frequencies where reviewers agree more.")
        self.smooth_chk = Switch("Smooth first")
        self.smooth_chk.setChecked(True)
        self.smooth_chk.setToolTip("1/24 octave, widening to 1/3 octave above 5 kHz (1/48 → 1/12 with Max out).")
        sw = QGridLayout()
        sw.setHorizontalSpacing(14)
        sw.setVerticalSpacing(6)
        sw.addWidget(self.shelves_chk, 0, 0)
        sw.addWidget(self.smooth_chk, 0, 1)
        sw.addWidget(self.agree_chk, 1, 0, 1, 2)
        card.add(sw)

        btns = QHBoxLayout()
        btns.setSpacing(8)
        self.start_btn = _button("Fit EQ", self._start_fit, "start")
        self.stop_btn = _button("Stop", lambda: self.runner.stop("optimizer"), "stop", "Stop and keep the best fit so far")
        self.stop_btn.setEnabled(False)
        btns.addWidget(self.start_btn, stretch=3)
        btns.addWidget(self.stop_btn, stretch=1)
        self.send_btn = _button("Send to device", self._send_to_device, "tinted")
        self.send_btn.hide()
        btns.addWidget(self.send_btn, stretch=2)
        card.add(btns)

        tiles = QGridLayout()
        tiles.setSpacing(8)
        self.stats = {}
        for i, (key, text) in enumerate((("err", "Error 20 Hz – 16 kHz"), ("trusted", "Error up to 8 kHz"),
                                         ("filters", "Filters"), ("preamp", "Preamp"))):
            tile = StatTile(text)
            self.stats[key] = tile
            tiles.addWidget(tile, i // 2, i % 2)
        card.add(tiles)
        self.metrics_lbl = label(f"Load a source and a target {self.noun} to begin.", "caption", wrap=True)
        card.add(self.metrics_lbl)

        self.hist_plot = pg.PlotWidget()
        style_small_plot(self.hist_plot)
        self.hist_plot.setFixedHeight(120)
        self._set_hist_title()
        self.hist_curve = self.hist_plot.plot([], [], pen=pg.mkPen(style.ACCENT, width=2), symbol="o", symbolSize=5,
                                              symbolBrush=style.ACCENT, symbolPen=None)
        self.hist_placebo = pg.InfiniteLine(pos=optimizer.PLACEBO_BANDS, angle=90,
                                            pen=pg.mkPen(style.hexa(style.TERTIARY, 0.7), width=1, style=Qt.PenStyle.DashLine),
                                            label="placebo →", labelOpts={"color": style.TERTIARY, "position": 0.85})
        self.hist_plot.addItem(self.hist_placebo)
        self.hist_placebo.label.textItem.setFont(style.font("caption"))
        card.add(self.hist_plot)
        return card

    def _set_hist_title(self):
        self.hist_plot.setTitle(f"<span style='color:{style.TEXT_3}; font-family:\"{style.FONT}\", \"Segoe UI\"; font-size:{style.TYPE['caption'][0]}px'>Error by number of bands — "
                                "where more bands stop helping</span>")

    def restyle(self) -> None:
        """The look changed: titles, the search lists, the small chart and the colours chosen for the numbers on show."""
        for side, lbl in self._side_titles.items():
            lbl.setText(self._side_title(side))
        for popup in self._completer_popups:
            popup.setStyleSheet(self._completer_qss())
        plot_style.style_axes(self.hist_plot)
        self._set_hist_title()
        self.hist_curve.setPen(pg.mkPen(style.ACCENT, width=2))
        self.hist_curve.setSymbolBrush(style.ACCENT)
        self.hist_placebo.setPen(pg.mkPen(style.hexa(style.TERTIARY, 0.7), width=1, style=Qt.PenStyle.DashLine))
        self.hist_placebo.label.setColor(style.TERTIARY)
        self._on_bands_changed(self.bands_spin.value())
        self.push_btn.setIcon(shield_icon())       # a fresh icon: Qt keeps the pictures it derived from the old palette
        c = self._last
        if c:
            self._update_metrics(c)
            self._update_range_table(c)
            self._update_filter_table()

    def _build_tabs(self):
        card = Card()
        tabs = QTabWidget()
        tabs.setObjectName("inner")
        tabs.setDocumentMode(True)
        tabs.tabBar().setDrawBase(False)
        w = QWidget()
        v = QVBoxLayout(w)
        v.setContentsMargins(0, 0, 0, 0)
        self.peq_table = QTableWidget(0, 5)
        self.peq_table.setHorizontalHeaderLabels(["TYPE", "FREQ (HZ)", "GAIN (DB)", "Q", "ROLE"])
        self.peq_table.horizontalHeader().setSectionResizeMode(QHeaderView.ResizeMode.Stretch)
        self.peq_table.horizontalHeader().setDefaultAlignment(Qt.AlignmentFlag.AlignLeft | Qt.AlignmentFlag.AlignVCenter)
        self.peq_table.verticalHeader().setDefaultSectionSize(26)
        self.peq_table.verticalHeader().setVisible(False)
        self.peq_table.setShowGrid(False)
        self.peq_table.setMinimumHeight(220)
        self.peq_table.cellChanged.connect(self._on_table_edited)
        v.addWidget(self.peq_table)
        v.addWidget(label("Double-click a fitted value to edit it (type: PK, LSC or HSC). "
                          "Preference rows follow the controls.", "caption", wrap=True))
        tabs.addTab(w, "Filters")

        w2 = QWidget()
        g = QGridLayout(w2)
        g.setContentsMargins(0, 0, 0, 0)
        self.stack_list = {}
        for col, side in enumerate(SIDES):
            g.addWidget(label(f"{side.title()} (median of these)", "sectionLabel"), 0, col)
            lw = QListWidget()
            lw.setMinimumHeight(160)
            self.stack_list[side] = lw
            g.addWidget(lw, 1, col)
            g.addWidget(_button("Remove selected", lambda _=False, s=side: self._remove_selected(s)), 2, col)
        tabs.addTab(w2, "Stacks")

        self.export_view = QPlainTextEdit()
        self.export_view.setReadOnly(True)
        self.export_view.setMinimumHeight(220)
        tabs.addTab(self.export_view, "APO text")
        card.add(tabs)
        return card

    def _build_audio(self):
        card = Card("Listen", "A/B with test sounds or your music")
        self.play_btn = _button("▶  Play", self._toggle_play, "primary")
        card.header.addWidget(self.play_btn)
        row = QHBoxLayout()
        row.setSpacing(8)
        self.signal_combo = QComboBox()
        self.signal_combo.addItems(["Pink noise", "Bass transients", "Harmonic pad", "Log sine sweep", "Your audio file"])
        self.signal_combo.currentIndexChanged.connect(self._on_signal_changed)
        row.addWidget(self.signal_combo, stretch=1)
        row.addWidget(_button("Choose file…", self._load_audio_file, "plain"))
        card.add(row)
        self.mode_seg = Segmented(["A · Bypass", "B · EQ", "C · Difference"])
        self.mode_btns = dict(zip(AUDIO_MODES, self.mode_seg.buttons))
        self.mode_btns["delta"].setToolTip("Plays only what the EQ changes: the EQ'd signal minus the original. "
                                           "This includes the EQ's phase shift, so it is not silent where the "
                                           "frequency response is flat.")
        self.mode_seg.clicked.connect(lambda i: self._set_mode(AUDIO_MODES[i]))
        card.add(self.mode_seg)
        self.loud_chk = Switch("Match loudness (K-weighted)")
        self.loud_chk.setChecked(True)
        self.loud_chk.setToolTip("Bypass is played at the same K-weighted loudness as the EQ'd signal (worked out for "
                                 "the test signal or file that is playing), so louder doesn't win.")
        self.loud_chk.toggled.connect(lambda c: setattr(self.audio, "loudness_match", c))
        card.add(self.loud_chk)
        if not self.audio.available:
            for i in range(card.body.count()):
                item = card.body.itemAt(i)
                if item.widget() is not None and item.widget() is not card.title_lbl:
                    item.widget().setEnabled(False)
            self.play_btn.setEnabled(False)
            self.signal_combo.setEnabled(False)
            card.setTitle("Listen — unavailable")
            card.caption_lbl.setText("install sounddevice and soundfile")
        self._set_mode("eq")
        return card

    def _build_export(self):
        card = Card("Export")
        self.push_btn = _button("Push to Equalizer APO", self._push_apo, "primary",
                                "Saves '<source> to <target>.txt' in Equalizer APO's config folder and makes it the "
                                "active profile. Windows asks for admin permission if the folder is protected.")
        self.push_btn.setIcon(shield_icon())
        self.push_btn.setMinimumHeight(40)
        style.pill(self.push_btn, 40)
        card.add(self.push_btn)
        g = QGridLayout()
        g.setSpacing(8)
        g.addWidget(_button("Save APO / ParametricEQ…", self._export_apo), 0, 0)
        g.addWidget(_button("Copy APO text", self._copy_apo), 0, 1)
        g.addWidget(_button("Wavelet (from filters)…", lambda: self._export_wavelet(False)), 1, 0)
        g.addWidget(_button("Wavelet (smoothed clone)…", lambda: self._export_wavelet(True)), 1, 1)
        g.addWidget(_button("Device table…", self._export_device), 2, 0)
        card.add(g)
        return card

    # ------------------------------------------------------------------ index & loading
    def _start_index(self, force):
        self.status_lbl.setText(f"Indexing squig.link {self.noun_plural}...")
        self.runner.start("index", lambda report, _stop: squig.build_index(force, progress=report, kind=self.kind),
                          self._on_index, self._fail("Indexing failed"), self.status_lbl.setText)
        if not self.curves:
            self.curves_loaded = False
            self._fill_curve_combo()
        # build_index never raises; offline it returns [] and the dropdown says so
        self.runner.start("curves", lambda _r, _s: target_curves.build_index(self.kind, force_refresh=force),
                          self._on_curves, lambda _msg: self._on_curves([]))

    def _on_curves(self, curves):
        self.curves = list(curves or [])
        self.curves_loaded = True
        self._fill_curve_combo()

    # ------------------------------------------------------------------ target curves
    def _fill_curve_combo(self):
        combo = self.curve_combo
        current = self.target_curve()
        combo.blockSignals(True)
        combo.clear()
        combo.addItem("", None)                          # nothing chosen: shows the placeholder
        self._curve_by_label = {}
        groups = target_curves.by_category(self.curves)
        for cat in (target_curves.STANDARD, target_curves.REVIEWER):
            if not groups[cat]:
                continue
            combo.addItem(f"— {target_curves.CATEGORY_TITLE[cat]} ({len(groups[cat])}) —", None)
            combo.model().item(combo.count() - 1).setEnabled(False)
            for c in groups[cat]:
                combo.addItem(c["label"], c)
                others = [s["reviewer"] for s in c.get("sources", [])[1:]]
                tip = f"{c['name']} — {target_curves.CATEGORY_TITLE[cat][:-1].lower()} from {c['reviewer']} " \
                      f"({c['rig']} rig)" + (f"; also offered by {', '.join(others[:8])}"
                                             + ("…" if len(others) > 8 else "") if others else "")
                combo.setItemData(combo.count() - 1, tip, Qt.ItemDataRole.ToolTipRole)
                self._curve_by_label[c["label"]] = c
        if not self.curves:
            text = "Loading target curves…" if not self.curves_loaded else "No target curves available (offline?)"
            combo.addItem(text, None)
            combo.model().item(combo.count() - 1).setEnabled(False)
        self.curve_completer.model().setStringList(list(self._curve_by_label))
        self._select_curve_in_combo(current, force=True)
        combo.blockSignals(False)

    def _select_curve_in_combo(self, curve, force=False):
        """Show the current target curve in the dropdown (or nothing). Only when that changed, so a refresh
        doesn't wipe a search being typed."""
        key = (target_curves.curve_key(curve["name"]), curve.get("rig"), curve.get("reviewer")) if curve else None
        if not force and key == getattr(self, "_curve_combo_key", "unset"):
            return
        self._curve_combo_key = key
        combo = self.curve_combo
        combo.blockSignals(True)
        idx = 0
        if curve is not None:
            key = (target_curves.curve_key(curve["name"]), curve.get("rig"))
            for i in range(1, combo.count()):
                c = combo.itemData(i)
                if isinstance(c, dict) and (target_curves.curve_key(c["name"]), c.get("rig")) == key:
                    idx = i
                    break
        combo.setCurrentIndex(idx)
        if idx == 0:
            combo.setEditText(f"◎ {curve['name']}  ·  {curve['reviewer']} | {curve['rig']}" if curve else "")
        combo.blockSignals(False)

    def _on_curve_index(self, idx):
        c = self.curve_combo.itemData(idx)
        if isinstance(c, dict):
            self.load_curve(c)

    def _on_curve_text(self, text):
        c = self._curve_by_label.get(str(text).strip())
        if c is None:
            hits = [c for label_, c in self._curve_by_label.items()
                    if all(t in label_.lower() for t in str(text).lower().split())] if str(text).strip() else []
            c = hits[0] if hits else None
        if c is None:
            self.status_lbl.setText(f"No target curve matches '{text}'." if self.curves else
                                    "No target curves are available (offline?). Re-index to try again.")
            return
        self.load_curve(c)

    def target_curve(self) -> dict | None:
        """The target curve entry when the target is a target curve, else None."""
        tc, st = self._target_curve, self.stacks["target"]
        if tc is not None and len(st) == 1 and st[0] is tc[1]:
            return dict(tc[0], reviewer=tc[1].reviewer, rig=tc[1].rig, base_url=tc[1].base_url,
                        url=tc[1].base_url + urllib.parse.quote(tc[1].file))
        return None

    def _resolve_curve(self, name, reviewer="", rig="", base_url="", url=""):
        """The index entry for a saved curve (fresh fallbacks), or one rebuilt from what was saved."""
        return (target_curves.find_curve(self.curves, name, rig or None, base_url or None)
                or target_curves.curve_from_saved(name, reviewer, rig, base_url, self.kind, url))

    def load_curve(self, curve: dict, side="target"):
        """Make a target curve the target (a single-channel response, like an imported file)."""
        if side != "target":
            self.status_lbl.setText(f"A target curve can only be the target — load a {self.noun} as the source.")
            return
        self.status_lbl.setText(f"Downloading target curve {curve['name']} — {curve['reviewer']}...")

        def done(m):
            self.entries["target"] = None
            self._fill_variants("target", None, 0)
            self._target_curve = (curve, m)
            self.search["target"].setText(self._curve_text(m))
            self._add_measurements("target", [m], True)

        def failed(msg):
            self._select_curve_in_combo(self.target_curve(), force=True)  # show what the target really is
            self._fail("Target curve download failed")(msg)

        self.runner.start("target", lambda _r, _s: target_curves.download_curve(curve), done, failed)

    @staticmethod
    def _curve_text(m) -> str:
        return f"◎ {m.model}  ·  {m.reviewer} target"

    def _on_index(self, entries):
        self.index = entries
        self.label_to_entry = {e["label"]: e for e in entries}
        model = QStringListModel([e["label"] for e in entries])
        for side in SIDES:
            self.completer[side].setModel(model)
        self.progress.setValue(100)
        if self.library_window is not None:
            self.library_window.index_changed()

    def _fail(self, title):
        def handler(msg):
            self.status_lbl.setText(f"{title}: {msg}")
            QMessageBox.warning(self, title, plain(msg))
        return handler

    def _resolve(self, text):
        text = text.strip()
        if text in self.label_to_entry:
            return self.label_to_entry[text]
        hits = squig.search_index(self.index, text, limit=1)
        return hits[0] if hits else None

    def _choose(self, side, text):
        if side == "target" and self.target_curve() is not None and text.strip() == self.search[side].text().strip() \
                and text.strip().startswith("◎"):
            self.status_lbl.setText(f"The target is the target curve {self.stacks['target'][0].model}. "
                                    f"Search for a {self.noun} to use one instead.")
            return
        entry = self._resolve(text)
        if entry is None:
            self.status_lbl.setText(f"No {self.noun} matches '{text}'." if self.index else "Index still loading...")
            return
        self.load_entry(side, entry, 0)

    def load_entry(self, side, entry, variant_index=0):
        self.entries[side] = entry
        self.search[side].setText(entry["label"])
        variant_index = max(0, min(variant_index, len(entry["variants"]) - 1))
        self._fill_variants(side, entry, variant_index)
        self._fetch(side, entry, entry["variants"][variant_index], replace=True)

    def _find_entry(self, item: library.LibraryItem) -> dict:
        """The live index entry for a saved item (fresh variant list), or the item's own snapshot."""
        for e in self.index:
            if e.get("base_url") == item.base_url and e["model"].lower() == item.model.lower():
                return e
        return item.entry()

    def load_item(self, side, item: library.LibraryItem):
        """Quick-select from My IEMs / Favourites / the library window."""
        if item.is_curve:
            if side != "target":
                self.load_curve({}, side)                # says why not
                return
            self.load_curve(self._resolve_curve(item.model, item.reviewer, item.rig, item.base_url,
                                                item.base_url + urllib.parse.quote(item.file) if item.file else ""))
            return
        if item.is_local:
            self.entries[side] = None
            self.search[side].setText(item.display())
            self._fill_variants(side, None, 0)
            self.status_lbl.setText(f"Loading {side}: {item.path}")
            self.runner.start(side, lambda _r, _s: squig.load_local_measurement(item.path),
                              lambda m: self._add_measurements(side, [m], True), self._fail("Could not load file"))
            return
        entry = self._find_entry(item)
        self.load_entry(side, entry, item.variant_index(entry["variants"]))

    def _fill_variants(self, side, entry, index):
        combo = self.variant_combo[side]
        combo.blockSignals(True)
        combo.clear()
        if entry is not None:
            for v in entry["variants"]:
                combo.addItem(v["name"], v)
            combo.setCurrentIndex(index)
        combo.setEnabled(entry is not None and len(entry["variants"]) > 1)
        combo.setVisible(combo.count() > 0)
        combo.blockSignals(False)

    def _on_variant_changed(self, side, idx):
        entry = self.entries[side]
        variant = self.variant_combo[side].itemData(idx)
        if entry is not None and isinstance(variant, dict):
            self._fetch(side, entry, variant, replace=True)

    def _fetch(self, side, entry, variant, replace):
        self.status_lbl.setText(f"Downloading {side}: {entry['model']} [{variant['name']}] — {entry['reviewer']}...")
        channel = side if replace else f"{side}-stack-{id(variant)}-{len(self.stacks[side])}"
        started = self.generation[side]

        def done(m):
            if not replace and self.generation[side] != started:
                self.status_lbl.setText(f"Not added: {m.label} arrived after the {side} had changed.")
                return
            self._add_measurements(side, [m], replace)

        self.runner.start(channel, lambda _r, _s: squig.download_measurement(entry, variant), done,
                          self._fail("Download failed"))

    def _stack_one(self, side):
        entry = self._resolve(self.search[side].text())
        if entry is None:
            return
        variant = self.variant_combo[side].currentData() if self.entries[side] is entry else None
        self._fetch(side, entry, variant if isinstance(variant, dict) else entry["variants"][0], replace=not self.stacks[side])

    def _stack_all(self, side):
        entry = self._resolve(self.search[side].text())
        if entry is None:
            return
        matches = squig.same_model_entries(self.index, entry)
        self.status_lbl.setText(f"Downloading {len(matches)} measurements of {entry['model']} ({entry['rig']} rig)...")

        def work(_report, _stop):
            with ThreadPoolExecutor(max_workers=6) as pool:
                futures = [pool.submit(squig.download_measurement, e) for e in matches]
            got = []
            for f in futures:
                try:
                    got.append(f.result())
                except Exception:  # noqa: BLE001 - skip reviewers whose files are missing/blocked
                    pass
            if not got:
                raise FileNotFoundError("None of the reviewers' files could be downloaded.")
            return got

        def done(ms):
            self._add_measurements(side, ms, True)
            skipped = len(matches) - len(ms)
            self.status_lbl.setText(f"{side.title()}: median of {len(ms)} reviewers' measurements of {entry['model']}"
                                    + (f" ({skipped} more could not be downloaded)" if skipped else "") + ".")

        self.entries[side] = entry
        self._fill_variants(side, entry, 0)
        self.runner.start(side, work, done, self._fail("Download failed"))

    def _import_file(self, side):
        path, _ = QFileDialog.getOpenFileName(self, f"Import {side} frequency response", "", "Text/CSV (*.txt *.csv)")
        if not path:
            return
        try:
            m = squig.load_local_measurement(path)
        except (OSError, ValueError) as e:
            QMessageBox.critical(self, "Import failed", plain(str(e)))
            return
        replace_stack = True
        if self.stacks[side] and not (side == "target" and self.target_curve() is not None):
            ans = QMessageBox.question(self, "Import", f"Replace the current {side}, or add this file to the {side} average?",
                                       QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No | QMessageBox.StandardButton.Cancel)
            if ans == QMessageBox.StandardButton.Cancel:
                return
            replace_stack = ans == QMessageBox.StandardButton.Yes
        if replace_stack:
            self.entries[side] = None
            self.search[side].setText(m.label)
            self._fill_variants(side, None, 0)
        self._add_measurements(side, [m], replace_stack)

    @staticmethod
    def _identity(m):
        """What makes two measurements the same curve (None: can't tell, so never treated as a duplicate)."""
        if m.source_path:
            return ("file", m.source_path)
        return ("squig", m.base_url, m.file) if m.base_url and m.file else None

    def _add_measurements(self, side, ms, replace_stack):
        notes, replaced_curve = [], False
        if not replace_stack and side == "target" and self.target_curve() is not None:
            replace_stack = replaced_curve = True        # a target curve isn't averaged with measurements
        stack = [] if replace_stack else list(self.stacks[side])
        for m in ms:
            rigs_in = {x.rig for x in stack} - {"unknown"}
            if rigs_in and m.rig != "unknown" and m.rig not in rigs_in:
                QMessageBox.warning(self, "Different rig", plain(f"{m.label} was measured on a {m.rig} rig, but the {side} "
                                    f"average uses {rigs_in.pop()}. Averaging across rigs would smear the treble, so it was not added."))
                continue
            ident = self._identity(m)
            if ident is not None and any(self._identity(x) == ident for x in stack):
                notes.append(f"{m.label} is already in the {side} average")
                continue
            stack.append(m)
        if not replace_stack and len(stack) == len(self.stacks[side]):
            self.status_lbl.setText("; ".join(notes) + "." if notes else f"Nothing was added to the {side}.")
            return
        self.stacks[side] = stack
        status = f"{side.title()}: {ms[0].label}" + (f" (+{len(ms) - 1} more)" if len(ms) > 1 else "")
        if replaced_curve:
            status += " (it replaces the target curve: a curve isn't averaged with measurements)"
        self.status_lbl.setText(status + self._measurements_changed(side))
        self._refresh()

    def _measurements_changed(self, *sides) -> str:
        """Call after a side's measurements change. Returns a note for the status bar if an EQ was dropped."""
        for s in sides:
            self.generation[s] += 1
        if self.runner.is_running("optimizer"):
            self.runner.stop("optimizer")  # its result is for the old pair; _on_fit_done drops it
            return " — the running fit was for the previous pair and was stopped; fit again."
        if self.base_filters:
            self.base_filters, self.fit_result = [], None
            self._update_send_btn()
            return " — the previous EQ was fitted for a different pair and was cleared; fit again."
        return ""

    def _remove_selected(self, side):
        row = self.stack_list[side].currentRow()
        if 0 <= row < len(self.stacks[side]):
            removed = self.stacks[side].pop(row)
            self.status_lbl.setText(f"Removed {removed.label}." + self._measurements_changed(side))
            self._refresh()

    def _swap(self):
        if self.target_curve() is not None:
            self.status_lbl.setText(f"Not swapped: the target is a target curve, which can't be the source "
                                    f"(there is no {self.noun} to EQ).")
            return
        a, b = SIDES
        self.stacks[a], self.stacks[b] = self.stacks[b], self.stacks[a]
        self.entries[a], self.entries[b] = self.entries[b], self.entries[a]
        idx = {s: self.variant_combo[s].currentIndex() for s in SIDES}
        ta, tb = self.search[a].text(), self.search[b].text()
        self.search[a].setText(tb)
        self.search[b].setText(ta)
        self._fill_variants(a, self.entries[a], max(idx[b], 0))
        self._fill_variants(b, self.entries[b], max(idx[a], 0))
        self.status_lbl.setText("Swapped source and target" + self._measurements_changed(a, b))
        self._refresh()

    # ------------------------------------------------------------------ My IEMs / Favourites
    def current_item(self, side) -> library.LibraryItem | None:
        st = self.stacks[side]
        if not st:
            return None
        m = st[0]
        if m.source_path:
            return library.item_from_measurement(m, self.kind)
        if side == "target" and (curve := self.target_curve()) is not None:
            return library.LibraryItem(kind=self.kind, model=m.model, short=m.model, reviewer=m.reviewer, rig=m.rig,
                                       base_url=m.base_url, file=m.file,
                                       curve=curve.get("category") or target_curves.classify(m.model))
        entry = self.entries[side]
        if entry is not None and entry["model"] != m.model:
            entry = None
        if m.base_url and (entry is None or entry.get("base_url") != m.base_url):
            # After "Stack all" (or a swap) the first curve can come from another reviewer than the one searched for.
            entry = next((e for e in self.index if e.get("base_url") == m.base_url and e["model"] == m.model), None)
        return library.item_from_measurement(m, self.kind, entry)

    def _toggle_list(self, side, name):
        item = self.current_item(side)
        if item is None:
            self.status_lbl.setText(f"Load a {side} {self.noun} first.")
            return
        if item.is_curve and name == library.OWNED:
            self.status_lbl.setText(f"A target curve can be a favourite (☆), not one of {self.list_title(name)}.")
            return
        try:
            button = (self.fav_btn if name == library.FAVOURITES else self.mine_btn)[side]
            now_in = self.library.toggle(self.kind, name, item, shown=button.property("on"))
        except OSError as e:
            self.status_lbl.setText(str(e))
            return
        self.status_lbl.setText(f"{'Added' if now_in else 'Removed'} {item.display()} "
                                f"{'to' if now_in else 'from'} {self.list_title(name)}.")
        self.refresh_library_views()

    def refresh_library_views(self):
        """Quick-pick menus, the ☆ / Mine buttons and the library window, after any list change."""
        for side in SIDES:
            combo = self.quick[side]
            combo.blockSignals(True)
            combo.clear()
            combo.addItem("⚡ Quick pick…", None)
            order = (library.OWNED, library.FAVOURITES) if side == "source" else (library.FAVOURITES, library.OWNED)
            for name in order:
                items = [i for i in self.library.get(self.kind, name) if side == "target" or not i.is_curve]
                if not items:
                    continue
                combo.addItem(f"— {self.list_title(name)} —", None)
                combo.model().item(combo.count() - 1).setEnabled(False)
                for it in items:
                    combo.addItem(it.display(), it)
            if combo.count() == 1:
                combo.addItem(f"(use ☆ or + Mine to save {self.noun_plural} here)", None)
                combo.model().item(1).setEnabled(False)
            combo.setCurrentIndex(0)
            combo.blockSignals(False)
        self._update_list_buttons()
        if self.library_window is not None:
            self.library_window.lists_changed()

    def _update_list_buttons(self):
        for side in SIDES:
            item = self.current_item(side)
            fav = item is not None and self.library.contains(self.kind, library.FAVOURITES, item)
            mine = item is not None and self.library.contains(self.kind, library.OWNED, item)
            self.fav_btn[side].setText("★" if fav else "☆")
            self.fav_btn[side].setProperty("on", fav)
            self.mine_btn[side].setText("✓ Mine" if mine else "+ Mine")
            self.mine_btn[side].setProperty("on", mine)
            repolish(self.fav_btn[side])
            repolish(self.mine_btn[side])
            self.fav_btn[side].setEnabled(item is not None)
            self.mine_btn[side].setEnabled(item is not None and not item.is_curve)

    def _on_quick_pick(self, side, idx):
        item = self.quick[side].itemData(idx)
        self.quick[side].setCurrentIndex(0)
        if isinstance(item, library.LibraryItem):
            self.load_item(side, item)

    def open_library(self):
        from .library_window import LibraryWindow
        if self.library_window is None:
            self.library_window = LibraryWindow(self)
        self.library_window.show()
        self.library_window.raise_()
        self.library_window.activateWindow()

    # ------------------------------------------------------------------ derived curves
    def _device(self):
        return self.device_combo.currentData() or self.devices[0]

    def _display_offset(self, spl, valid):
        if self.norm_combo.currentIndex() == 0:
            return dsp.band_mean(spl, 300.0, 3000.0, valid)
        return dsp.level_at(spl, float(self.norm_spin.value()))

    def _rig_state(self):
        """(compensation curve to add to the target, warning text, fit allowed?)"""
        s, t = self.summaries["source"], self.summaries["target"]
        zero = np.zeros_like(FREQ_GRID)
        self.rig_badge = ""
        if s is None or t is None:
            return zero, "", True
        if "mixed" in (s.rig, t.rig):
            return zero, "A stack mixes rigs — remove the odd one out.", False
        if self.target_curve() is not None:
            # A TARGET CURVE never blocks a fit over its rig (rigs.target_curve_state): converted when a converter
            # is installed (711 / 5128), otherwise used as it is with a one-line note.
            comp, note, self.rig_badge = rigs.target_curve_state(s.rig, t.rig, self.kind == squig.KIND_IEM,
                                                                 self.comp_chk.isChecked())
            return comp, note, True
        if rigs.rigs_compatible(s.rig, t.rig):
            if self.kind == squig.KIND_HEADPHONE and s.rig == squig.HEADPHONE_RIG:
                rs = {m.reviewer for m in self.stacks["source"]}
                rt = {m.reviewer for m in self.stacks["target"]}
                if not (rs & rt) and len(rs) == 1 and len(rt) == 1:
                    return zero, ("Note: headphone rigs differ between reviewers (GRAS, EARS, …). Best results come from "
                                  "the same reviewer for both, or from stacking several reviewers."), True
            return zero, "", True
        if self.kind == squig.KIND_IEM and self.comp_chk.isChecked() and rigs.compensation_available():
            self.rig_badge = rigs.badge(t.rig, s.rig) if rigs.convertible(t.rig, s.rig) else ""
            return rigs.compensation_db(t.rig, s.rig), f"Source {s.rig} vs target {t.rig}: rig compensation applied (approximate).", True
        if self.kind == squig.KIND_IEM:
            why = "no compensation curve installed" if not rigs.compensation_available() else "compensation is off"
        else:
            why = "there is no correction between headphone rigs"
        return zero, (f"Source is {s.rig}, target is {t.rig} — these rigs differ by several dB in the treble and {why}. "
                      "Pick measurements from the same rig."), False

    def _load_converter(self):
        if rig_converter.load_converter(self):
            self._refresh()

    def _layering(self):
        return self.layer_chk.isChecked()

    def active_filters(self):
        return self.base_filters + (prefs.preference_filters(self.prefs) if self._layering() else [])

    def _curves_now(self):
        """Everything the plot, tables and exports need, computed in one place."""
        s, t = self.summaries["source"], self.summaries["target"]
        comp, warn, ok = self._rig_state()
        out = {"warn": warn, "fit_ok": ok and s is not None and t is not None, "converted": self.rig_badge}
        contour = prefs.preference_contour_db(self.prefs)
        valid = np.ones_like(FREQ_GRID, dtype=bool)
        if s is not None:
            out["src"] = s.spl - self._display_offset(s.spl, s.valid)
            valid &= s.valid
        if t is not None:
            tb = t.spl + comp
            out["tgt_raw"] = tb - self._display_offset(tb, t.valid)
            out["tgt"] = out["tgt_raw"] + contour
            out["tgt_fit"] = out["tgt"] if not self._layering() else out["tgt_raw"]
            valid &= t.valid
        out["valid"] = valid
        out["mask"] = (FREQ_GRID >= self.min_spin.value()) & (FREQ_GRID <= self.max_spin.value()) & valid
        filters = self.active_filters()
        out["filters"] = filters
        out["eq"] = dsp.cascade_db(filters)
        if s is not None and t is not None:
            m = out["mask"] if out["mask"].any() else valid
            out["level"] = float(np.mean((out["tgt"] - out["src"] - out["eq"])[m]))
            out["post"] = out["src"] + out["eq"] + out["level"]
            out["err"] = out["post"] - out["tgt"]
        return out

    # ------------------------------------------------------------------ refresh
    def _refresh(self):
        for side in SIDES:
            self.summaries[side] = measurements.summarize(self.stacks[side])
            lw = self.stack_list[side]
            lw.clear()
            for m in self.stacks[side]:
                lw.addItem(f"{m.label}  [{m.rig}]")
            s = self.summaries[side]
            self.rig_lbl[side].setText((f"{s.rig} rig" + (f" · {s.n} reviewers" if s.n > 1 else "")) if s else "")
            self.rig_lbl[side].setVisible(s is not None)
        curve = self.target_curve()
        if curve is not None:
            self.rig_lbl["target"].setText(f"target curve · {curve['rig']} rig")
        self._select_curve_in_combo(curve)
        c = self._curves_now()
        self._last = c
        self.rig_warn.setText(c["warn"])
        self.rig_warn.setObjectName("danger" if not c["fit_ok"] and c["warn"] else "warning")
        self.rig_warn.setProperty("glassPill", bool(c["warn"]))      # Glass: a pill only while there is a message
        repolish(self.rig_warn)
        # rig converter badge / button (see rig_converter.py): offered when IEM measurements on 711 and 5128 are blocked
        self.rig_badge_lbl.setText(f"\u2022 {c['converted']}" if c.get("converted") else "")
        self.rig_badge_lbl.setVisible(bool(c.get("converted")))
        self.converter_btn.setVisible(bool(self.kind == squig.KIND_IEM and not c["fit_ok"] and c["warn"]
                                           and not rigs.compensation_available()
                                           and {self.summaries["source"].rig, self.summaries["target"].rig} == {"711", "5128"}))
        self.graph.set_data(c, self.summaries, self.min_spin.value(), self.max_spin.value())

        pre = dsp.preamp_for(c["filters"])  # one peak search per refresh, shared below
        self._update_metrics(c, pre)
        self._update_range_table(c)
        self._update_filter_table()
        self._update_list_buttons()
        self.export_view.setPlainText(self._apo_text(c, preamp=pre))
        if self.is_current():
            self.audio.set_filters(c["filters"], preamp_db=pre)

    def _update_metrics(self, c, preamp=None):
        if "err" not in c:
            for tile in self.stats.values():
                tile.set("–")
            self.metrics_lbl.setText(f"Load a source and a target {self.noun} to begin.")
            self.metrics_lbl.setVisible(True)
            return
        m = c["mask"]
        trusted = m & (FREQ_GRID <= TRUSTED_MAX_HZ)
        pre = dsp.match_rmse(c["src"] - c["tgt"], m)
        post = dsp.match_rmse(c["err"], m)
        post_t = dsp.match_rmse(c["err"], trusted)
        pre_t = dsp.match_rmse(c["src"] - c["tgt"], trusted)
        self.stats["err"].label.setText(f"ERROR {_hz(self.min_spin.value())} HZ – {_hz(self.max_spin.value())} HZ".upper())

        def quality(v):
            return style.ACCENT_TEXT if v < 1.0 else style.TERTIARY_TEXT if v < 2.0 else style.ERROR_TEXT

        have_eq = bool(c["filters"])
        self.stats["err"].set(f"{pre:.2f} → {post:.2f} dB" if have_eq else f"{pre:.2f} dB",
                              quality(post) if have_eq else None, "RMS difference before → after the EQ")
        self.stats["trusted"].set(f"{pre_t:.2f} → {post_t:.2f} dB" if have_eq else f"{pre_t:.2f} dB",
                                  quality(post_t) if have_eq else None,
                                  "Up to 8 kHz the measurements are most trustworthy")
        self.stats["filters"].set(str(len(c["filters"])) if have_eq else "–")
        if have_eq and preamp is None:
            preamp = dsp.preamp_for(c["filters"])
        self.stats["preamp"].set(f"{preamp:.1f} dB" if have_eq else "–", None,
                                 "Lowers the volume so boosts can't clip")
        notes = []
        if not have_eq:
            notes.append("Press Fit EQ to match the source to the target.")
        if not self._layering() and self.base_filters and self.prefs != self.fit_prefs:
            notes.append("Preferences changed since the fit: press Fit EQ to apply them.")
        elif self._layering() and self.base_filters and not self.fit_layered and not self.fit_prefs.is_flat():
            notes.append("This fit already includes preferences: fit again before adding them as filters.")
        self.metrics_lbl.setText("  ".join(notes))
        self.metrics_lbl.setVisible(bool(notes))

    def _update_range_table(self, c):
        have = "err" in c
        for row, (name, f1, f2) in enumerate(ACOUSTIC_RANGES):
            m = (FREQ_GRID >= f1) & (FREQ_GRID <= f2)
            vals = [name, f"{_hz(f1)}–{_hz(f2)}"]
            if have:
                s_avg, t_avg = float(np.mean(c["src"][m])), float(np.mean(c["tgt"][m]))
                vals += [f"{s_avg:+.1f} dB", f"{t_avg:+.1f} dB", f"{t_avg - s_avg:+.1f} dB",
                         f"{float(np.sqrt(np.mean(c['err'][m] ** 2))):.2f} dB"]
            else:
                vals += ["–"] * 4
            for col, v in enumerate(vals):
                item = QTableWidgetItem(v)
                if col == 1:
                    item.setForeground(QColor(style.TEXT_3))
                if col == 5 and have:
                    e = float(np.sqrt(np.mean(c["err"][m] ** 2)))
                    item.setForeground(QColor(style.ACCENT_TEXT if e < 1 else style.TERTIARY_TEXT if e < 2 else style.ERROR_TEXT)
                                       if c["filters"] else QColor(style.TEXT_2))
                self.range_table.setItem(row, col, item)

    def _update_filter_table(self):
        t = self.peq_table
        t.blockSignals(True)
        pref_rows = prefs.preference_filters(self.prefs) if self._layering() else []
        rows = [(f, "fitted") for f in self.base_filters] + [(f, "preference") for f in pref_rows]
        t.setRowCount(len(rows))
        for r, (f, role) in enumerate(rows):
            for col, v in enumerate((f.type, f"{f.fc:.1f}", f"{f.gain:.2f}", f"{f.q:.3f}", role)):
                item = QTableWidgetItem(v)
                if role == "preference" or col == 4:
                    item.setFlags(item.flags() & ~Qt.ItemFlag.ItemIsEditable)
                    item.setForeground(QColor(style.TEXT_3))
                t.setItem(r, col, item)
        t.blockSignals(False)

    def _on_table_edited(self, row, col):
        if row >= len(self.base_filters) or col > 3:
            return
        f = self.base_filters[row]
        text = self.peq_table.item(row, col).text().strip()
        try:
            if col == 0:
                v = text.upper()
                if v not in dsp.TYPE_CODE:
                    raise ValueError("type must be PK, LSC or HSC")
                f = replace(f, type=v)
            else:
                x = float(text)
                if col == 1 and not 10 <= x <= 22000:
                    raise ValueError("frequency must be 10–22000 Hz")
                if col == 2 and not -30 <= x <= 30:
                    raise ValueError("gain must be within ±30 dB")
                if col == 3 and not 0.05 <= x <= 50:
                    raise ValueError("Q must be 0.05–50")
                f = replace(f, **{("fc", "gain", "q")[col - 1]: x})
        except ValueError as e:
            self.status_lbl.setText(f"Edit ignored: {e}")
            self._update_filter_table()
            return
        self.base_filters[row] = f
        self._refresh()

    # ------------------------------------------------------------------ preferences / controls
    def _on_prefs_changed(self, *_):
        sp = self.pref_spins
        self.prefs = prefs.Preferences(sp["tilt"].value(), sp["bass"].value(), sp["treble"].value(), sp["eargain"].value())
        self._refresh()

    def _reset_prefs(self):
        for s in self.pref_spins.values():
            s.blockSignals(True)
            s.setValue(0.0)
            s.blockSignals(False)
        self._on_prefs_changed()

    def _on_norm_changed(self, idx):
        self.norm_spin.setEnabled(idx == 1)
        self._refresh()

    # ------------------------------------------------------------------ the connected USB / Bluetooth device
    def _connected_selected(self) -> bool:
        return self._connected_info is not None and self.device_combo.currentIndex() == 0

    def _connected_shelves_ok(self) -> bool:
        types = self._connected_info.types if self._connected_info is not None else ()
        return "LSC" in types and "HSC" in types

    def _shelves_blocked(self) -> bool:
        """True while a connected device without both shelf types is the selected one."""
        return self._connected_selected() and not self._connected_shelves_ok()

    def _shelves_wish(self) -> bool:
        """The shelves setting as asked for: while a device forces it off, the remembered wish, not the forced value."""
        if self._shelves_blocked() and self._shelves_saved is not None:
            return self._shelves_saved
        return self.shelves_chk.isChecked()

    def set_connected_device(self, info) -> None:
        """Show the connected EQ device at the top of the Device list (None removes it)."""
        combo = self.device_combo
        if info is None:
            if self._connected_info is None:
                return
            was_selected = self._connected_selected()
            combo.blockSignals(True)
            combo.removeItem(0)
            self._connected_info = None
            idx = self._device_index(self._after_connected) if self._after_connected else None
            if was_selected:                          # a user who already moved to another entry keeps it
                combo.setCurrentIndex(idx if idx is not None else 0)
            combo.blockSignals(False)
            self._after_connected = None
            self._on_device_changed()
            return
        text = f"{info.profile.name} (connected)"
        combo.blockSignals(True)
        if self._connected_info is None:
            self._after_connected = combo.currentData().name if combo.currentData() is not None else None
            combo.insertItem(0, text, info.profile)
        else:
            combo.setItemText(0, text)
            combo.setItemData(0, info.profile)
        self._connected_info = info
        combo.setCurrentIndex(0)
        combo.blockSignals(False)
        self._on_device_changed()

    def _hold_shelves(self, wish: bool) -> None:
        """A no-shelf connected device keeps the switch off whatever a default or profile asked for; the wish is kept."""
        if self._shelves_blocked():
            self._shelves_saved = bool(wish)
            self._set_shelves(False)

    def _set_shelves(self, on: bool) -> None:
        """Change the switch because of the device, not the user: no animation (the knob jumps)."""
        self.shelves_chk.blockSignals(True)
        self.shelves_chk.setChecked(on)
        self.shelves_chk.blockSignals(False)

    def _refresh_device_slots(self) -> None:
        """List all writable slots in the Fit section whenever a multi-slot connected device is selected."""
        info = self._connected_info if self._connected_selected() else None
        if info is None:
            self.slot_combo.blockSignals(True)
            self.slot_combo.clear()
            self.slot_combo.blockSignals(False)
            self.slot_lbl.hide()
            self.slot_combo.hide()
            return
        from ..hwpeq import service
        try:
            missing = service.missing_slots(info)
        except OSError:
            missing = set()
        try:
            all_names = service.load_slot_names()
            names = all_names.get(info.key, {}) if isinstance(all_names, dict) else {}
        except OSError:
            names = {}
        writable = [s for s in info.slots if s.writable and s.id not in missing]
        if len(writable) <= 1:
            self.slot_combo.blockSignals(True)
            self.slot_combo.clear()
            self.slot_combo.blockSignals(False)
            self.slot_lbl.hide()
            self.slot_combo.hide()
            return
        prev_id = self.slot_combo.currentData()
        self.slot_combo.blockSignals(True)
        self.slot_combo.clear()
        sel = 0
        for i, s in enumerate(writable):
            custom = str(names.get(str(s.id), "") or "").strip()
            text = f"{s.name} — {custom}" if custom else s.name
            self.slot_combo.addItem(text, s.id)
            if prev_id is not None and s.id == prev_id:
                sel = i
        self.slot_combo.setCurrentIndex(sel)
        self.slot_combo.blockSignals(False)
        self.slot_lbl.show()
        self.slot_combo.show()

    def selected_device_slot_id(self) -> int | None:
        if self.slot_combo.isVisible() and self.slot_combo.count() > 0:
            data = self.slot_combo.currentData()
            return int(data) if data is not None else None
        return None

    def _update_send_btn(self) -> None:
        show = self._connected_selected() and bool(self.base_filters)
        if show:
            slot_txt = f" ({self.slot_combo.currentText()})" if self.slot_combo.isVisible() else ""
            self.send_btn.setToolTip(f"Write this fit to {self._connected_info.profile.name}{slot_txt} (shows a preview first)")
        self.send_btn.setVisible(show)

    def _send_to_device(self) -> None:
        if self.send_to_device is not None:
            self.send_to_device(self.kind, self.selected_device_slot_id())

    def _on_device_changed(self, *_):
        d = self._device()
        self._relock()
        if self._shelves_blocked():
            if self._shelves_saved is None:
                self._shelves_saved = self.shelves_chk.isChecked()
            self._set_shelves(False)
            self.shelves_chk.setEnabled(False)
        else:
            if self._shelves_saved is not None:
                self._set_shelves(self._shelves_saved)
                self._shelves_saved = None
            self.shelves_chk.setEnabled(d.shelves)
        self._refresh_device_slots()
        self._update_send_btn()
        if self.max_out_chk.isChecked():
            self._show_max_limits()
        from .. import devices as _devices
        self.device_combo.setToolTip(d.note + f"\n\n* = limits unverified. Add/edit devices in {_devices.user_devices_path()}")

    # ---- what the chosen device fixes: the control shows the device's value and is greyed out; the user's own value is
    # remembered (self._wish) and comes back when a device that constrains less is chosen
    def _lock_spin(self, key):
        return self.bands_spin if key == "bands" else self._limit_spins()[key]

    def _device_bounds(self, d) -> dict:
        """(lowest, highest) the device allows for each setting it can constrain, inside the control's own range."""
        import math

        def inside(key, lo, hi):
            slo, shi = self._static_ranges[key]
            lo, hi = max(slo, lo), min(shi, hi)
            return (lo, hi) if lo <= hi else (hi, hi)

        return {"bands": inside("bands", 1, d.max_bands),
                "min": inside("min", math.ceil(d.fc_min), math.floor(d.fc_max)),
                "max": inside("max", math.ceil(d.fc_min), math.floor(d.fc_max)),
                "boost": inside("boost", 1.0, d.gain_max),
                "cut": inside("cut", d.gain_min, -1.0),
                "q": inside("q", 1.0, d.q_max)}

    def _wish_value(self, key):
        """A setting as the user asked for it: while a device overrides it, the remembered value, not the forced one."""
        if key in self._wish:
            return self._wish[key]
        spin = self._lock_spin(key) if key in self._static_ranges else self._limit_spins()[key]
        return spin.value()

    def locked_settings(self) -> dict:
        """{key: the device's name} for every setting the chosen device overrides (shown greyed out)."""
        name = self._device().name
        return {k: name for k in self._wish if k != "bands"}

    def _release_locks(self) -> None:
        """Give the controls back to the user: wide ranges, enabled, with the remembered values."""
        for key, (lo, hi) in self._static_ranges.items():
            spin = self._lock_spin(key)
            spin.blockSignals(True)
            spin.setRange(lo, hi)
            if key in self._wish:
                spin.setValue(type(spin.value())(self._wish[key]))
            spin.blockSignals(False)
            spin.setEnabled(True)
            if key in self._lock_tips:
                spin.setToolTip(self._lock_tips.pop(key))
        self._wish.clear()
        for b, tip in zip(self.bands_seg.buttons, self._seg_tips):
            b.setEnabled(True)
            b.setToolTip(tip)

    def _relock(self) -> None:
        """The device or Max out changed: put the user's values back, then fit them to the device again."""
        old = {k: self._lock_spin(k).value() for k in self._static_ranges}
        self._release_locks()
        self._apply_device_locks(emit=False)
        self._emit_changes(old)

    def _emit_changes(self, old: dict) -> None:
        """Tell the rest of the window about the values the device changed (once each, and not as the user's edit)."""
        self._locking = True
        try:
            for key, was in old.items():
                spin = self._lock_spin(key)
                if spin.value() != was:
                    spin.valueChanged.emit(spin.value())
        finally:
            self._locking = False

    def _on_bands_edited(self, _n) -> None:
        """The user changed the band count while the device caps it: the new value is their wish now."""
        if not self._locking:
            self._wish.pop("bands", None)

    def _apply_device_locks(self, emit: bool = True) -> None:
        """Fit the controls to the chosen device (call after _release_locks): a value inside the device's range stays
        and the control's range narrows; a value outside it is replaced by the nearest one the device has, the control
        is greyed out and the user's value is remembered. Bands: the value is clamped, the chips above it are greyed."""
        d = self._device()
        max_out = self.max_out_chk.isChecked()
        before = {k: self._lock_spin(k).value() for k in self._static_ranges}
        for key, (lo, hi) in self._device_bounds(d).items():
            spin = self._lock_spin(key)
            wish = spin.value()
            clamped = min(max(wish, lo), hi)
            spin.blockSignals(True)
            spin.setRange(type(wish)(lo), type(wish)(hi))
            spin.setValue(type(wish)(clamped))
            spin.blockSignals(False)
            if max_out and key != "bands":
                continue                              # Max out shows the device's limits itself and greys the box
            if clamped != wish:
                self._wish[key] = wish
                if key != "bands":
                    self._lock_tips[key] = spin.toolTip()
                    spin.setEnabled(False)
                    spin.setToolTip(f"Set by {d.name}")
        top = self._device_bounds(d)["bands"][1]
        if not self._seg_tips:
            self._seg_tips = [b.toolTip() for b in self.bands_seg.buttons]
        for n, b in zip(BAND_PRESETS, self.bands_seg.buttons):
            if n > top:
                b.setEnabled(False)
                b.setToolTip(f"Set by {d.name}: up to {top} bands")
        if emit:                                       # what the old setMaximum did: tell the rest of the window
            self._emit_changes(before)

    def _limit_spins(self):
        return {"min": self.min_spin, "max": self.max_spin, "boost": self.boost_spin, "cut": self.cut_spin,
                "q": self.q_spin, "rolloff": self.rolloff_spin, "cap": self.cap_spin}

    def _show_max_limits(self):
        """Max out: show the values the fit will really use (the device's limits, capped by max_out's)."""
        d = self._device()
        cfg = d.apply(optimizer.max_out(optimizer.OptimizerConfig()))
        values = {"min": cfg.min_freq, "max": cfg.max_freq, "boost": cfg.max_boost_db, "cut": cfg.max_cut_db,
                  "q": cfg.max_q, "rolloff": 20000, "cap": optimizer.MAX_OUT_GAIN_DB}
        for key, spin in self._limit_spins().items():
            spin.blockSignals(True)
            spin.setValue(type(spin.value())(values[key]))
            spin.blockSignals(False)

    def _on_max_out(self, on):
        self._release_locks()                           # the user's own limits are what Max out saves and gives back
        if on:
            self._saved_limits = {k: s.value() for k, s in self._limit_spins().items()}
            self._show_max_limits()
        elif getattr(self, "_saved_limits", None):
            for key, spin in self._limit_spins().items():
                spin.blockSignals(True)
                spin.setValue(self._saved_limits[key])
                spin.blockSignals(False)
        self._apply_device_locks()
        self.limits_box.setEnabled(not on)
        self._refresh()

    def _on_bands_changed(self, n):
        placebo = n > optimizer.PLACEBO_BANDS
        line = next((t for lim, t in PLACEBO_LINES if n > lim), "")
        self.placebo_lbl.setText(line.format(n=n, noun=self.noun))
        self.placebo_lbl.setVisible(placebo)
        self.start_btn.setText("Fit EQ  ·  placebo strength" if placebo else "Fit EQ")
        self.bands_spin.setStyleSheet(f"color: {style.TERTIARY_TEXT}; font-weight: 600;" if placebo else "")
        self.bands_seg.set_current(BAND_PRESETS.index(n) if n in BAND_PRESETS else None)

    # ------------------------------------------------------------------ fitting
    def _config(self) -> optimizer.OptimizerConfig:
        cfg = optimizer.OptimizerConfig(
            n_bands=self.bands_spin.value(), min_freq=float(self.min_spin.value()), max_freq=float(self.max_spin.value()),
            max_boost_db=self.boost_spin.value(), max_cut_db=self.cut_spin.value(), max_q=self.q_spin.value(),
            use_shelves=self.shelves_chk.isChecked() and not self._shelves_blocked(),
            treble_rolloff_hz=float(self.rolloff_spin.value()),
            treble_boost_cap_db=self.cap_spin.value(), smoothing=self.smooth_chk.isChecked())
        if self.max_out_chk.isChecked():
            cfg = optimizer.max_out(cfg)
        cfg = self._device().apply(cfg)
        if self._layering():  # leave room on the device for the preference filters
            n_pref = len(prefs.preference_filters(self.prefs))
            cfg = replace(cfg, n_bands=max(1, min(cfg.n_bands, self._device().max_bands - n_pref)))
        return cfg

    def _start_fit(self):
        c = self._curves_now()
        if "err" not in c:
            QMessageBox.information(self, f"Load both {self.noun_plural}", f"Load a source and a target {self.noun} first.")
            return
        if not c["fit_ok"]:
            QMessageBox.warning(self, "Different rigs", plain(c["warn"]))
            return
        cfg = self._config()
        src, tgt, valid = c["src"], c["tgt_fit"], c["valid"]
        weights = measurements.agreement_weights(self.summaries["source"], self.summaries["target"]) \
            if self.agree_chk.isChecked() else None
        self._pending_fit = (self.prefs, self._layering())
        self._fit_generation = dict(self.generation)
        self.start_btn.setEnabled(False)
        self.stop_btn.setEnabled(True)
        self.progress.setValue(0)
        self.hist_curve.setData([], [])
        self.runner.start("optimizer",
                          lambda report, stop: optimizer.fit(src, tgt, cfg, valid=valid, extra_weights=weights,
                                                             progress=report, should_stop=stop),
                          self._on_fit_done, self._on_fit_failed, lambda info: self._on_fit_progress(info, cfg.n_bands))

    def _on_fit_progress(self, info, n_total):
        self.progress.setValue(int(100 * info["bands"] / max(n_total, 1)))
        self.status_lbl.setText(f"Fitting: {info['stage']} — error {info['rmse']:.2f} dB ({info['elapsed']:.1f}s)")
        hist = info["history"]
        self.hist_curve.setData([h[0] for h in hist], [h[1] for h in hist])
        self.graph.preview_eq(info["eq_db"])

    def _on_fit_done(self, res: optimizer.OptimizeResult):
        self.start_btn.setEnabled(True)
        self.stop_btn.setEnabled(False)
        if getattr(self, "_fit_generation", None) != self.generation:
            self.progress.setValue(0)
            self.status_lbl.setText("Fit discarded: the source or target changed while it was running — fit again.")
            self._refresh()
            return
        self.progress.setValue(100)
        self.fit_result = res
        self.base_filters = list(res.filters)
        self.fit_prefs, self.fit_layered = self._pending_fit
        if self.fit_layered:
            self.fit_prefs = prefs.Preferences()
        self.hist_curve.setData([h[0] for h in res.history], [h[1] for h in res.history])
        state = "Stopped early (kept best)" if res.stopped else "Done"
        msg = (f"{state}: {len(res.filters)} filters in {res.seconds:.2f}s ({res.evaluations} evaluations) "
               f"— weighted error {res.rmse_db:.2f} dB")
        if res.requested_bands > optimizer.PLACEBO_BANDS:
            msg = (f"🧪 Placebo fit complete: kept {len(res.filters)} of {res.requested_bands} bands"
                   + (f" ({res.dropped_bands} were under 0.1 dB — too subtle even for placebo)" if res.dropped_bands else "")
                   + f", {res.seconds:.1f}s — weighted error {res.rmse_db:.2f} dB")
        elif res.dropped_bands:
            msg += f" ({res.dropped_bands} inaudible band(s) under 0.1 dB dropped)"
        self.status_lbl.setText(msg)
        self._refresh()
        self._update_send_btn()
        filters = self.active_filters()
        if filters:
            try:
                eq_history.record_eq(
                    self.profile_name(),
                    {
                        "preamp": round(dsp.preamp_for(filters), 2),
                        "bands": [
                            {"type": f.type, "fc": float(f.fc), "gain": float(f.gain),
                             "q": float(f.q), "enabled": True}
                            for f in filters
                        ],
                    },
                    source="match",
                    kind=self.kind,
                )
            except OSError:
                pass
            self.fit_finished.emit()

    def _on_fit_failed(self, msg):
        self.start_btn.setEnabled(True)
        self.stop_btn.setEnabled(False)
        self._fail("Fit failed")(msg)

    # ------------------------------------------------------------------ audio (one engine shared by both tabs)
    def _toggle_play(self):
        try:
            if self.audio.is_playing:
                self.audio.stop()
            else:
                self.audio.set_filters(self._last.get("filters", []))
                self.audio.start()
        except Exception as e:  # noqa: BLE001 - device errors come in many types
            QMessageBox.critical(self, "Audio error", str(e))
        self._sync_audio_ui()

    def _sync_audio_ui(self):
        self.play_btn.setText("■  Stop" if self.audio.is_playing else "▶  Play")
        self.mode_seg.set_current(AUDIO_MODES.index(self.audio.mode) if self.audio.mode in AUDIO_MODES else None)
        self.loud_chk.blockSignals(True)
        self.loud_chk.setChecked(self.audio.loudness_match)
        self.loud_chk.blockSignals(False)
        if self.audio.source in audio.SOURCES:
            self.signal_combo.blockSignals(True)
            self.signal_combo.setCurrentIndex(audio.SOURCES.index(self.audio.source))
            self.signal_combo.blockSignals(False)

    def _on_signal_changed(self, idx):
        name = audio.SOURCES[idx]
        if name == "custom_file" and self.audio.custom_audio is None:
            self._load_audio_file()
            return
        self.audio.set_source(name)

    def _load_audio_file(self):
        path, _ = QFileDialog.getOpenFileName(self, "Choose an audio file", "", "Audio (*.wav *.flac *.mp3 *.ogg)")
        if not path:
            self._sync_audio_ui()
            return
        try:
            self.audio.load_file(path)
        except Exception as e:  # noqa: BLE001 - soundfile raises several types
            QMessageBox.critical(self, "Could not load audio", str(e))
        self._sync_audio_ui()

    def _set_mode(self, mode):
        self.audio.mode = mode
        self._sync_audio_ui()

    # ------------------------------------------------------------------ naming & export
    def _short(self, side) -> str:
        st = self.stacks[side]
        if not st:
            return side.title()
        return st[0].short or st[0].model

    def profile_name(self) -> str:
        """'Performer 8s to Monarch MkIV' - used for Equalizer APO pushes and default export names."""
        return export.profile_name(self._short("source"), self._short("target"))

    def _names(self):
        def name(side):
            st = self.stacks[side]
            if not st:
                return side.title()
            m = st[0]
            if side == "target" and self.target_curve() is not None:
                return f"{m.model} target curve ({m.reviewer}, {m.rig})"
            base = m.model + (f" [{m.variant}]" if m.variant and m.variant != squig.DEFAULT_VARIANT else "")
            return base if len(st) == 1 else f"{base} ({len(st)}-reviewer median)"
        return name("source"), name("target")

    def _header(self, c, profile=None):
        s, t = self._names()
        lines = [f"SquigMatch {__version__} — {len(c['filters'])}-filter match", f"Profile: {profile or self.profile_name()}",
                 f"Source: {s}", f"Target: {t}",
                 f"Preferences: {self.prefs.summary()}" + (" (as separate filters)" if self._layering() else " (fitted into target)")]
        if "err" in c:
            trusted = c["mask"] & (FREQ_GRID <= TRUSTED_MAX_HZ)
            lines.append(f"Level-matched error <=8 kHz: {dsp.match_rmse(c['err'], trusted):.2f} dB")
        return lines

    def _apo_text(self, c=None, profile=None, preamp=None):
        c = c or self._curves_now()
        if preamp is None:
            preamp = dsp.preamp_for(c["filters"])
        return export.apo_text(c["filters"], preamp, self._header(c, profile))

    def _file_stem(self, suffix=""):
        return export.safe_filename(self.profile_name() + (f" ({suffix})" if suffix else ""))

    def _save_text(self, title, default_name, text):
        path, _ = QFileDialog.getSaveFileName(self, title, default_name, "Text (*.txt)")
        if not path:
            return
        try:
            Path(path).write_text(text, encoding="utf-8")
            self.status_lbl.setText(f"Saved {path}")
        except OSError as e:
            QMessageBox.critical(self, "Could not save", str(e))

    def _export_apo(self):
        if not self.active_filters():
            QMessageBox.information(self, "Nothing to export", "Fit an EQ first.")
            return
        self._save_text("Export Equalizer APO / ParametricEQ", f"{self._file_stem()}.txt", self._apo_text())

    def _copy_apo(self):
        QGuiApplication.clipboard().setText(self._apo_text())
        self.status_lbl.setText("Equalizer APO text copied to the clipboard.")

    def _push_apo(self):
        c = self._curves_now()
        if not c["filters"]:
            QMessageBox.information(self, "Nothing to export", "Fit an EQ first.")
            return
        push_profile(self, self.status_lbl.setText, c["filters"], dsp.preamp_for(c["filters"]),
                     lambda stem: self._header(c, stem), self.profile_name())

    def _export_wavelet(self, clone):
        c = self._curves_now()
        if clone:
            if "err" not in c:
                QMessageBox.information(self, f"Load both {self.noun_plural}", "Load a source and a target first.")
                return
            text = export.wavelet_clone(c["src"], c["tgt"], c["valid"], max_boost_db=self.boost_spin.value(),
                                        treble_boost_cap_db=self.cap_spin.value())
        else:
            if not c["filters"]:
                QMessageBox.information(self, "Nothing to export", "Fit an EQ first.")
                return
            text = export.wavelet_from_filters(c["filters"])
        suffix = "Wavelet clone" if clone else "Wavelet"
        self._save_text("Export Wavelet GraphicEQ", f"{self._file_stem(suffix)}.txt", text)

    def _export_device(self):
        c = self._curves_now()
        if not c["filters"]:
            QMessageBox.information(self, "Nothing to export", "Fit an EQ first.")
            return
        d = self._device()
        problems = d.problems(c["filters"])
        if problems:
            QMessageBox.warning(self, "Doesn't fit this device", "\n".join(problems) +
                                "\n\nTurn off 'Layer preferences as separate filters' or lower the band count, then re-fit.")
        text = export.device_table_text(c["filters"], d, dsp.preamp_for(d.quantize(c["filters"])), self._header(c))
        self._save_text("Export device table", f"{self._file_stem(d.name.split(' (')[0])}.txt", text)
