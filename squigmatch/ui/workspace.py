"""One complete matching workspace (search, plot, preferences, fit, listen, export).

The main window shows two of these: one for IEMs and one for headphones.
"""
from __future__ import annotations

import math
from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
from pathlib import Path

import numpy as np
import pyqtgraph as pg
from PyQt6.QtCore import Qt, QStringListModel
from PyQt6.QtGui import QColor, QFont, QGuiApplication
from PyQt6.QtWidgets import (
    QCheckBox, QComboBox, QCompleter, QDoubleSpinBox, QFileDialog, QGridLayout, QGroupBox, QHBoxLayout,
    QHeaderView, QInputDialog, QLabel, QLineEdit, QListWidget, QMessageBox, QPlainTextEdit, QProgressBar,
    QPushButton, QSpinBox, QSplitter, QTableWidget, QTableWidgetItem, QTabWidget, QToolButton, QVBoxLayout, QWidget,
)

from .. import __version__, audio, dsp, export, library, measurements, optimizer, prefs, rigs, squig
from ..dsp import FREQ_GRID, PEQFilter
from .tasks import TaskRunner

SIDES = ("source", "target")
ACOUSTIC_RANGES = [
    ("Sub-bass", 20.0, 60.0, "#3b82f622"),
    ("Mid-bass", 60.0, 250.0, "#10b98122"),
    ("Lower mids", 250.0, 500.0, "#eab30822"),
    ("Upper mids", 500.0, 2000.0, "#f9731622"),
    ("Presence / ear gain", 2000.0, 4000.0, "#ec489922"),
    ("Treble", 4000.0, 20000.0, "#8b5cf622"),
]
TRUSTED_MAX_HZ = 8000.0
MAX_BANDS = 100
BAND_PRESETS = (5, 8, 10, 15, 20)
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
    if name:
        b.setObjectName(name)
    if tip:
        b.setToolTip(tip)
    b.clicked.connect(slot)
    return b


def _lx(f):
    return np.log10(np.asarray(f, dtype=np.float64))


class Workspace(QWidget):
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

    def list_title(self, name: str) -> str:
        return f"My {self.noun_plural}" if name == library.OWNED else "Favourites"

    # ------------------------------------------------------------------ UI construction
    def _build_ui(self):
        root = QVBoxLayout(self)
        root.setContentsMargins(8, 8, 8, 8)
        root.setSpacing(6)
        root.addWidget(self._build_selection())

        split = QSplitter(Qt.Orientation.Horizontal)
        left = QWidget()
        lv = QVBoxLayout(left)
        lv.setContentsMargins(0, 0, 0, 0)
        lv.addWidget(self._build_plot(), stretch=5)
        self.cursor_lbl = QLabel("Hover over the graph to read exact values.")
        self.cursor_lbl.setStyleSheet("color: #94a3b8; font-family: Consolas, monospace;")
        lv.addWidget(self.cursor_lbl)
        lv.addWidget(self._build_prefs())
        lv.addWidget(self._build_range_table(), stretch=2)
        split.addWidget(left)

        right = QWidget()
        rv = QVBoxLayout(right)
        rv.setContentsMargins(4, 0, 0, 0)
        rv.addWidget(self._build_optimizer())
        rv.addWidget(self._build_tabs(), stretch=1)
        rv.addWidget(self._build_audio())
        rv.addWidget(self._build_export())
        split.addWidget(right)
        split.setSizes([960, 640])
        root.addWidget(split, stretch=1)

        status = QHBoxLayout()
        self.status_lbl = QLabel("Starting...")
        self.progress = QProgressBar()
        self.progress.setRange(0, 100)
        self.progress.setFixedWidth(280)
        status.addWidget(self.status_lbl, stretch=1)
        status.addWidget(self.progress)
        root.addLayout(status)

    def _build_selection(self):
        box = QGroupBox(f"1. Source and target {self.noun_plural}")
        g = QGridLayout(box)
        g.setColumnStretch(1, 1)
        self.search, self.completer, self.variant_combo, self.rig_lbl = {}, {}, {}, {}
        self.fav_btn, self.mine_btn, self.quick = {}, {}, {}
        for row, side in enumerate(SIDES):
            color = "#38bdf8" if side == "source" else "#fbbf24"
            lbl = QLabel(f"{side.title()} {self.noun}:")
            lbl.setStyleSheet(f"color: {color}; font-weight: bold;")
            edit = QLineEdit()
            edit.setPlaceholderText(f"Search {side} {self.noun} ({self.example})...")
            comp = QCompleter()
            comp.setCaseSensitivity(Qt.CaseSensitivity.CaseInsensitive)
            comp.setFilterMode(Qt.MatchFlag.MatchContains)
            comp.setMaxVisibleItems(15)
            edit.setCompleter(comp)
            comp.activated.connect(lambda text, s=side: self._choose(s, text))
            edit.returnPressed.connect(lambda s=side: self._choose(s, self.search[s].text()))
            combo = QComboBox()
            combo.setMinimumWidth(170)
            combo.setEnabled(False)
            combo.currentIndexChanged.connect(lambda idx, s=side: self._on_variant_changed(s, idx))

            fav = QToolButton()
            fav.setText("☆")
            fav.setToolTip(f"Add/remove this {self.noun} (and variant) in your Favourites")
            fav.clicked.connect(lambda _=False, s=side: self._toggle_list(s, library.FAVOURITES))
            mine = QToolButton()
            mine.setText("+ Mine")
            mine.setToolTip(f"Add/remove this {self.noun} in My {self.noun_plural} (the ones you own)")
            mine.clicked.connect(lambda _=False, s=side: self._toggle_list(s, library.OWNED))
            quick = QComboBox()
            quick.setMinimumWidth(190)
            quick.setToolTip(f"Load straight from My {self.noun_plural} or Favourites")
            quick.activated.connect(lambda idx, s=side: self._on_quick_pick(s, idx))
            rig = QLabel("")
            rig.setMinimumWidth(60)
            self.search[side], self.completer[side], self.variant_combo[side], self.rig_lbl[side] = edit, comp, combo, rig
            self.fav_btn[side], self.mine_btn[side], self.quick[side] = fav, mine, quick

            g.addWidget(lbl, row, 0)
            g.addWidget(edit, row, 1)
            g.addWidget(combo, row, 2)
            g.addWidget(_button("Load", lambda _=False, s=side: self._choose(s, self.search[s].text())), row, 3)
            g.addWidget(_button("+ Stack", lambda _=False, s=side: self._stack_one(s), "secondary",
                                "Add this measurement to the average"), row, 4)
            g.addWidget(_button("Stack all", lambda _=False, s=side: self._stack_all(s), "secondary",
                                "Average every reviewer's measurement of this model (same rig only)"), row, 5)
            g.addWidget(_button("Import .txt", lambda _=False, s=side: self._import_file(s), "secondary"), row, 6)
            g.addWidget(fav, row, 7)
            g.addWidget(mine, row, 8)
            g.addWidget(quick, row, 9)
            g.addWidget(rig, row, 10)

        ctrl = QHBoxLayout()
        ctrl.addWidget(QLabel("Display level:"))
        self.norm_combo = QComboBox()
        self.norm_combo.addItems(["Average 300 Hz – 3 kHz", "At frequency (1/3-oct average)"])
        self.norm_combo.currentIndexChanged.connect(self._on_norm_changed)
        ctrl.addWidget(self.norm_combo)
        self.norm_spin = QSpinBox()
        self.norm_spin.setRange(100, 5000)
        self.norm_spin.setValue(1000)
        self.norm_spin.setSuffix(" Hz")
        self.norm_spin.setEnabled(False)
        self.norm_spin.valueChanged.connect(lambda _v: self._refresh())
        ctrl.addWidget(self.norm_spin)
        ctrl.addWidget(_button("⇄ Swap", self._swap, "secondary"))
        ctrl.addWidget(_button(f"📚 {self.noun[0].upper() + self.noun[1:]} library…", self.open_library, "secondary",
                               f"Browse and filter every {self.noun} by brand, model, tips and nozzles; "
                               f"manage My {self.noun_plural} and Favourites"))
        ctrl.addWidget(_button("↻ Re-index", lambda: self._start_index(force=True), "secondary"))
        self.comp_chk = QCheckBox("Compensate 711↔5128")
        self.comp_chk.setChecked(True)
        self.comp_chk.toggled.connect(lambda _c: self._refresh())
        self.comp_chk.setVisible(self.kind == squig.KIND_IEM)
        ctrl.addWidget(self.comp_chk)
        self.rig_warn = QLabel("")
        self.rig_warn.setStyleSheet("color: #f87171; font-weight: bold;")
        self.rig_warn.setWordWrap(True)
        ctrl.addWidget(self.rig_warn, stretch=1)
        g.addLayout(ctrl, 2, 0, 1, 11)
        return box

    def _build_plot(self):
        pg.setConfigOptions(antialias=True)
        p = pg.PlotWidget(title="Frequency response — source + EQ vs target (level-matched)")
        p.setBackground("#090d16")
        p.showGrid(x=True, y=True, alpha=0.25)
        p.setLogMode(x=True, y=False)  # PlotDataItems log-transform themselves; other items get log10 x
        p.setXRange(math.log10(20), math.log10(20000), padding=0.01)
        p.setYRange(-20, 15, padding=0.05)
        p.setLabel("bottom", "Frequency (Hz)")
        p.setLabel("left", "dB")
        major = [(20, "20"), (50, "50"), (100, "100"), (200, "200"), (500, "500"), (1000, "1k"), (2000, "2k"),
                 (5000, "5k"), (10000, "10k"), (20000, "20k")]
        minor = [m * d for d in (10, 100, 1000) for m in (3, 4, 6, 7, 8, 9)] + [30000]
        p.getAxis("bottom").setTicks([[(math.log10(f), s) for f, s in major],
                                      [(math.log10(f), "") for f in minor if 20 <= f <= 20000]])
        for name, f1, f2, col in ACOUSTIC_RANGES:
            p.addItem(pg.LinearRegionItem(values=(math.log10(f1), math.log10(f2)), brush=pg.mkBrush(col),
                                          pen=pg.mkPen("#334155", width=1, style=Qt.PenStyle.DotLine), movable=False))
            t = pg.TextItem(name, color="#94a3b8", anchor=(0.5, 0.0))
            t.setPos(math.log10(math.sqrt(f1 * f2)), 14.5)
            p.addItem(t)
        p.addItem(pg.InfiniteLine(pos=0, angle=0, pen=pg.mkPen("#475569", style=Qt.PenStyle.DashLine)))
        self.min_line = pg.InfiniteLine(angle=90, pen=pg.mkPen("#38bdf888", width=1.4, style=Qt.PenStyle.DashDotLine))
        self.max_line = pg.InfiniteLine(angle=90, pen=pg.mkPen("#38bdf888", width=1.4, style=Qt.PenStyle.DashDotLine))
        p.addItem(self.min_line)
        p.addItem(self.max_line)

        # reviewer spread bands (drawn in log10-x coordinates; pyqtgraph reads #RRGGBBAA)
        self.spread = {}
        for side, col in (("source", "#38bdf833"), ("target", "#fbbf2433")):
            lo, hi = pg.PlotCurveItem(pen=None), pg.PlotCurveItem(pen=None)
            fill = pg.FillBetweenItem(lo, hi, brush=pg.mkBrush(col))
            p.addItem(lo)
            p.addItem(hi)
            p.addItem(fill)
            self.spread[side] = (lo, hi, fill)

        p.addLegend(offset=(15, 35))
        z = np.zeros_like(FREQ_GRID)
        self._curves = {
            "source": p.plot(FREQ_GRID, z, pen=pg.mkPen("#38bdf8", width=2.4), name="Source"),
            "target_raw": p.plot(FREQ_GRID, z, pen=pg.mkPen("#94a3b8", width=1.2, style=Qt.PenStyle.DotLine), name="Target (measured)"),
            "target": p.plot(FREQ_GRID, z, pen=pg.mkPen("#fbbf24", width=2.4, style=Qt.PenStyle.DashLine), name="Target (+ preferences)"),
            "post": p.plot(FREQ_GRID, z, pen=pg.mkPen("#10b981", width=2.8), name="Source + EQ"),
            "eq": p.plot(FREQ_GRID, z, pen=pg.mkPen("#c084fc", width=1.6, style=Qt.PenStyle.DotLine), name="EQ curve"),
            "error": p.plot(FREQ_GRID, z, pen=pg.mkPen("#f87171", width=1.2), name="Residual error"),
        }
        self.nodes = pg.ScatterPlotItem(size=8, brush=pg.mkBrush("#c084fc"), pen=pg.mkPen("#ffffff", width=1))
        p.addItem(self.nodes)
        self.vline = pg.InfiniteLine(angle=90, movable=False, pen=pg.mkPen("#64748b"))
        p.addItem(self.vline, ignoreBounds=True)
        p.scene().sigMouseMoved.connect(self._on_mouse)
        self.plot = p
        return p

    def _build_prefs(self):
        box = QGroupBox(f"Target preferences (layered on top of the target {self.noun})")
        g = QGridLayout(box)
        self.pref_spins = {}
        specs = [("tilt", "Tilt (dB/oct, pivot 1 kHz)", -3.0, 3.0, 0.1),
                 ("bass", "Bass shelf @105 Hz (dB)", -12.0, 12.0, 0.5),
                 ("treble", "Treble shelf @4.5 kHz (dB)", -12.0, 12.0, 0.5),
                 ("eargain", "Ear gain @2.75 kHz (dB)", -8.0, 8.0, 0.5)]
        for i, (key, label, lo, hi, step) in enumerate(specs):
            s = QDoubleSpinBox()
            s.setRange(lo, hi)
            s.setSingleStep(step)
            s.setDecimals(2 if key == "tilt" else 1)
            s.valueChanged.connect(self._on_prefs_changed)
            self.pref_spins[key] = s
            g.addWidget(QLabel(label), i // 2, (i % 2) * 2)
            g.addWidget(s, i // 2, (i % 2) * 2 + 1)
        self.layer_chk = QCheckBox("Layer preferences as separate filters (instant; adds up to 7 filters)")
        self.layer_chk.setChecked(True)
        self.layer_chk.setToolTip("Off: preferences are fitted into the target, so they use the optimizer's band budget.\n"
                                  "Changing them then needs a re-fit.")
        self.layer_chk.toggled.connect(self._on_prefs_changed)
        g.addWidget(self.layer_chk, 2, 0, 1, 3)
        g.addWidget(_button("Reset", self._reset_prefs, "secondary"), 2, 3)
        return box

    def _build_range_table(self):
        box = QGroupBox("Per-range breakdown (level-matched)")
        v = QVBoxLayout(box)
        t = QTableWidget(len(ACOUSTIC_RANGES), 6)
        t.setHorizontalHeaderLabels(["Range", "Frequencies", "Source avg", "Target avg", "Needed", "Error after EQ"])
        t.horizontalHeader().setSectionResizeMode(QHeaderView.ResizeMode.Stretch)
        t.verticalHeader().setVisible(False)
        t.setEditTriggers(QTableWidget.EditTrigger.NoEditTriggers)
        t.setFixedHeight(150)
        v.addWidget(t)
        self.range_table = t
        return box

    def _build_optimizer(self):
        box = QGroupBox("2. Fit a parametric EQ")
        g = QGridLayout(box)
        g.addWidget(QLabel("Device:"), 0, 0)
        self.device_combo = QComboBox()
        for d in self.devices:
            self.device_combo.addItem(d.name + ("" if d.verified else " *"), d)
        self.device_combo.currentIndexChanged.connect(self._on_device_changed)
        g.addWidget(self.device_combo, 0, 1, 1, 3)

        g.addWidget(QLabel("Bands:"), 1, 0)
        self.bands_spin = QSpinBox()
        self.bands_spin.setRange(1, MAX_BANDS)
        self.bands_spin.setValue(10)
        self.bands_spin.setToolTip("Beyond ~10–20 bands you fit measurement noise, not sound. Up to 100 allowed anyway.")
        self.bands_spin.valueChanged.connect(self._on_bands_changed)
        g.addWidget(self.bands_spin, 1, 1)
        row = QHBoxLayout()
        for n in BAND_PRESETS:
            row.addWidget(_button(str(n), lambda _=False, v=n: self.bands_spin.setValue(v), "secondary"))
        row.addWidget(_button("🧪 100", lambda: self.bands_spin.setValue(MAX_BANDS), "placebo",
                              "Placebo mode. Works exactly as well as you believe it does."))
        g.addLayout(row, 1, 2, 1, 2)
        self.placebo_lbl = QLabel("")
        self.placebo_lbl.setWordWrap(True)
        self.placebo_lbl.setStyleSheet("color: #e879f9; font-weight: bold; padding: 2px;")
        self.placebo_lbl.setVisible(False)
        g.addWidget(self.placebo_lbl, 2, 0, 1, 4)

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
        self.boost_spin = spin(1.0, 24.0, 12.0, 1.0, " dB")
        self.cut_spin = spin(-30.0, -1.0, -18.0, 1.0, " dB")
        self.q_spin = spin(1.0, 30.0, 6.0, 0.5, "")
        self.rolloff_spin = spin(4000, 20000, 8000, 500, " Hz", integer=True)
        self.cap_spin = spin(0.0, 24.0, 6.0, 1.0, " dB")
        for s in (self.min_spin, self.max_spin):
            s.valueChanged.connect(lambda _v: self._refresh())
        rows = [("Match from:", self.min_spin, "to:", self.max_spin),
                ("Max boost:", self.boost_spin, "Max cut:", self.cut_spin),
                ("Max Q:", self.q_spin, "Trust treble less above:", self.rolloff_spin),
                ("Treble boost cap (>10 kHz):", self.cap_spin, None, None)]
        for i, (l1, w1, l2, w2) in enumerate(rows, start=3):
            g.addWidget(QLabel(l1), i, 0)
            g.addWidget(w1, i, 1)
            if l2:
                g.addWidget(QLabel(l2), i, 2)
                g.addWidget(w2, i, 3)
        self.shelves_chk = QCheckBox("Low/high shelves")
        self.shelves_chk.setChecked(True)
        self.agree_chk = QCheckBox("Weight by reviewer agreement")
        self.agree_chk.setChecked(True)
        self.agree_chk.setToolTip("With stacked measurements, trust frequencies where reviewers agree more.")
        self.smooth_chk = QCheckBox("Smooth before fitting")
        self.smooth_chk.setChecked(True)
        self.smooth_chk.setToolTip("1/12 octave, widening to 1/3 octave above 5 kHz.")
        g.addWidget(self.shelves_chk, 6, 2)
        g.addWidget(self.agree_chk, 7, 0, 1, 2)
        g.addWidget(self.smooth_chk, 7, 2, 1, 2)

        btns = QHBoxLayout()
        self.start_btn = _button("▶ Fit EQ", self._start_fit, "start")
        self.stop_btn = _button("⏹ Stop (keep best)", lambda: self.runner.stop("optimizer"), "stop")
        self.stop_btn.setEnabled(False)
        btns.addWidget(self.start_btn, stretch=3)
        btns.addWidget(self.stop_btn, stretch=2)
        g.addLayout(btns, 8, 0, 1, 4)

        self.metrics_lbl = QLabel(f"Load a source and a target {self.noun} to begin.")
        self.metrics_lbl.setStyleSheet("color: #10b981; font-weight: bold;")
        self.metrics_lbl.setWordWrap(True)
        g.addWidget(self.metrics_lbl, 9, 0, 1, 4)

        self.hist_plot = pg.PlotWidget()
        self.hist_plot.setBackground("#090d16")
        self.hist_plot.setFixedHeight(110)
        self.hist_plot.setLabel("bottom", "bands")
        self.hist_plot.setLabel("left", "error dB")
        self.hist_plot.setTitle("Error vs number of bands (where extra bands stop paying off)", size="8pt")
        self.hist_curve = self.hist_plot.plot([], [], pen=pg.mkPen("#38bdf8", width=2), symbol="o", symbolSize=5,
                                              symbolBrush="#38bdf8")
        self.hist_placebo = pg.InfiniteLine(pos=optimizer.PLACEBO_BANDS, angle=90,
                                            pen=pg.mkPen("#e879f9", width=1, style=Qt.PenStyle.DashLine),
                                            label="placebo →", labelOpts={"color": "#e879f9", "position": 0.85})
        self.hist_plot.addItem(self.hist_placebo)
        g.addWidget(self.hist_plot, 10, 0, 1, 4)
        return box

    def _build_tabs(self):
        tabs = QTabWidget()
        w = QWidget()
        v = QVBoxLayout(w)
        self.peq_table = QTableWidget(0, 5)
        self.peq_table.setHorizontalHeaderLabels(["Type", "Fc (Hz)", "Gain (dB)", "Q", "Role"])
        self.peq_table.horizontalHeader().setSectionResizeMode(QHeaderView.ResizeMode.Stretch)
        self.peq_table.cellChanged.connect(self._on_table_edited)
        v.addWidget(self.peq_table)
        v.addWidget(QLabel("Fitted rows are editable (type PK / LSC / HSC). Preference rows follow the sliders."))
        tabs.addTab(w, "Filters")

        w2 = QWidget()
        g = QGridLayout(w2)
        self.stack_list = {}
        for col, side in enumerate(SIDES):
            g.addWidget(QLabel(f"{side.title()} measurements (median-averaged):"), 0, col)
            lw = QListWidget()
            self.stack_list[side] = lw
            g.addWidget(lw, 1, col)
            g.addWidget(_button(f"Remove selected {side}", lambda _=False, s=side: self._remove_selected(s), "secondary"), 2, col)
        tabs.addTab(w2, "Stacks")

        self.export_view = QPlainTextEdit()
        self.export_view.setReadOnly(True)
        self.export_view.setFont(QFont("Consolas", 10))
        tabs.addTab(self.export_view, "Equalizer APO text")
        return tabs

    def _build_audio(self):
        box = QGroupBox("3. Listen (A/B)")
        g = QGridLayout(box)
        self.signal_combo = QComboBox()
        self.signal_combo.addItems(["Pink noise", "Bass transients", "Harmonic pad", "Log sine sweep", "Your audio file"])
        self.signal_combo.currentIndexChanged.connect(self._on_signal_changed)
        g.addWidget(QLabel("Signal:"), 0, 0)
        g.addWidget(self.signal_combo, 0, 1)
        g.addWidget(_button("Load file...", self._load_audio_file, "secondary"), 0, 2)
        self.play_btn = _button("▶ Play", self._toggle_play)
        g.addWidget(self.play_btn, 0, 3)
        self.loud_chk = QCheckBox("Loudness-match bypass (K-weighted)")
        self.loud_chk.setChecked(True)
        self.loud_chk.setToolTip("Bypass is played at the same K-weighted loudness as the EQ'd signal (worked out for "
                                 "the test signal or file that is playing), so louder doesn't win.")
        self.loud_chk.toggled.connect(lambda c: setattr(self.audio, "loudness_match", c))
        g.addWidget(self.loud_chk, 1, 0, 1, 2)
        self.mode_btns = {}
        row = QHBoxLayout()
        for mode, label in (("bypass", "A: Bypass"), ("eq", "B: EQ"), ("delta", "C: Difference")):
            b = _button(label, lambda _=False, m=mode: self._set_mode(m), "secondary")
            self.mode_btns[mode] = b
            row.addWidget(b)
        g.addLayout(row, 1, 2, 1, 2)
        if not self.audio.available:
            box.setEnabled(False)
            box.setTitle("3. Listen (A/B) — unavailable: install sounddevice + soundfile")
        self._set_mode("eq")
        return box

    def _build_export(self):
        box = QGroupBox("4. Export")
        g = QGridLayout(box)
        g.addWidget(_button("💾 Equalizer APO / ParametricEQ.txt", self._export_apo), 0, 0)
        g.addWidget(_button("🚀 Push to Equalizer APO", self._push_apo, "start",
                            "Saves '<source> to <target>.txt' in Equalizer APO's config folder and makes it the active profile"), 0, 1)
        g.addWidget(_button("📱 Wavelet (from filters)", lambda: self._export_wavelet(False)), 1, 0)
        g.addWidget(_button("📱 Wavelet (smoothed clone)", lambda: self._export_wavelet(True)), 1, 1)
        g.addWidget(_button("🎛 Device table (.txt)", self._export_device), 2, 0)
        g.addWidget(_button("📋 Copy APO text", self._copy_apo, "secondary"), 2, 1)
        return box

    # ------------------------------------------------------------------ index & loading
    def _start_index(self, force):
        self.status_lbl.setText(f"Indexing squig.link {self.noun_plural}...")
        self.runner.start("index", lambda report, _stop: squig.build_index(force, progress=report, kind=self.kind),
                          self._on_index, self._fail("Indexing failed"), self.status_lbl.setText)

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
            QMessageBox.warning(self, title, msg)
        return handler

    def _resolve(self, text):
        text = text.strip()
        if text in self.label_to_entry:
            return self.label_to_entry[text]
        hits = squig.search_index(self.index, text, limit=1)
        return hits[0] if hits else None

    def _choose(self, side, text):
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
            QMessageBox.critical(self, "Import failed", str(e))
            return
        replace_stack = True
        if self.stacks[side]:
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
        stack = [] if replace_stack else list(self.stacks[side])
        notes = []
        for m in ms:
            rigs_in = {x.rig for x in stack} - {"unknown"}
            if rigs_in and m.rig != "unknown" and m.rig not in rigs_in:
                QMessageBox.warning(self, "Different rig", f"{m.label} was measured on a {m.rig} rig, but the {side} "
                                    f"average uses {rigs_in.pop()}. Averaging across rigs would smear the treble, so it was not added.")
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
            return " — the previous EQ was fitted for a different pair and was cleared; fit again."
        return ""

    def _remove_selected(self, side):
        row = self.stack_list[side].currentRow()
        if 0 <= row < len(self.stacks[side]):
            removed = self.stacks[side].pop(row)
            self.status_lbl.setText(f"Removed {removed.label}." + self._measurements_changed(side))
            self._refresh()

    def _swap(self):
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
        now_in = self.library.toggle(self.kind, name, item)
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
                items = self.library.get(self.kind, name)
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
            self.fav_btn[side].setStyleSheet("color: #fbbf24; font-weight: bold;" if fav else "")
            self.mine_btn[side].setText("✓ Mine" if mine else "+ Mine")
            self.mine_btn[side].setStyleSheet("color: #10b981; font-weight: bold;" if mine else "")
            for b in (self.fav_btn[side], self.mine_btn[side]):
                b.setEnabled(item is not None)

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
        if s is None or t is None:
            return zero, "", True
        if "mixed" in (s.rig, t.rig):
            return zero, "A stack mixes rigs — remove the odd one out.", False
        if rigs.rigs_compatible(s.rig, t.rig):
            if self.kind == squig.KIND_HEADPHONE and s.rig == squig.HEADPHONE_RIG:
                rs = {m.reviewer for m in self.stacks["source"]}
                rt = {m.reviewer for m in self.stacks["target"]}
                if not (rs & rt) and len(rs) == 1 and len(rt) == 1:
                    return zero, ("Note: headphone rigs differ between reviewers (GRAS, EARS, …). Best results come from "
                                  "the same reviewer for both, or from stacking several reviewers."), True
            return zero, "", True
        if self.kind == squig.KIND_IEM and self.comp_chk.isChecked() and rigs.compensation_available():
            return rigs.compensation_db(t.rig, s.rig), f"Source {s.rig} vs target {t.rig}: rig compensation applied (approximate).", True
        if self.kind == squig.KIND_IEM:
            why = "no compensation curve installed" if not rigs.compensation_available() else "compensation is off"
        else:
            why = "there is no correction between headphone rigs"
        return zero, (f"Source is {s.rig}, target is {t.rig} — these rigs differ by several dB in the treble and {why}. "
                      "Pick measurements from the same rig."), False

    def _layering(self):
        return self.layer_chk.isChecked()

    def active_filters(self):
        return self.base_filters + (prefs.preference_filters(self.prefs) if self._layering() else [])

    def _curves_now(self):
        """Everything the plot, tables and exports need, computed in one place."""
        s, t = self.summaries["source"], self.summaries["target"]
        comp, warn, ok = self._rig_state()
        out = {"warn": warn, "fit_ok": ok and s is not None and t is not None}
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
            self.rig_lbl[side].setText(f"rig: {s.rig}" if s else "")
        c = self._curves_now()
        self._last = c
        self.rig_warn.setText(c["warn"])
        self.rig_warn.setStyleSheet("color: #f87171; font-weight: bold;" if not c["fit_ok"] and c["warn"]
                                    else "color: #fbbf24;")
        self.min_line.setPos(math.log10(self.min_spin.value()))
        self.max_line.setPos(math.log10(self.max_spin.value()))

        z = np.zeros_like(FREQ_GRID)
        self._curves["source"].setData(FREQ_GRID, c.get("src", z))
        self._curves["target_raw"].setData(FREQ_GRID, c.get("tgt_raw", z))
        self._curves["target"].setData(FREQ_GRID, c.get("tgt", z))
        self._curves["eq"].setData(FREQ_GRID, c["eq"])
        self._curves["post"].setData(FREQ_GRID, c.get("post", z))
        self._curves["error"].setData(FREQ_GRID, c.get("err", z))
        for side, key in (("source", "src"), ("target", "tgt_raw")):
            lo, hi, fill = self.spread[side]
            s = self.summaries[side]
            visible = s is not None and s.n > 1 and key in c
            fill.setVisible(visible)
            if visible:
                shift = c[key] - s.spl
                lo.setData(_lx(FREQ_GRID), s.lo + shift)
                hi.setData(_lx(FREQ_GRID), s.hi + shift)
        if c["filters"]:
            self.nodes.setData(_lx([f.fc for f in c["filters"]]), [f.gain for f in c["filters"]])
        else:
            self.nodes.clear()

        self._update_metrics(c)
        self._update_range_table(c)
        self._update_filter_table()
        self._update_list_buttons()
        self.export_view.setPlainText(self._apo_text(c))
        if self.is_current():
            self.audio.set_filters(c["filters"])

    def _update_metrics(self, c):
        if "err" not in c:
            self.metrics_lbl.setText(f"Load a source and a target {self.noun} to begin.")
            return
        m = c["mask"]
        trusted = m & (FREQ_GRID <= TRUSTED_MAX_HZ)
        pre = dsp.match_rmse(c["src"] - c["tgt"], m)
        post = dsp.match_rmse(c["err"], m)
        post_t = dsp.match_rmse(c["err"], trusted)
        pre_t = dsp.match_rmse(c["src"] - c["tgt"], trusted)
        txt = (f"Match error {int(self.min_spin.value())}–{int(self.max_spin.value())} Hz: {pre:.2f} → {post:.2f} dB   |   "
               f"≤8 kHz (trustworthy region): {pre_t:.2f} → {post_t:.2f} dB   |   {len(c['filters'])} filters, "
               f"preamp {dsp.preamp_for(c['filters']):.1f} dB")
        if not self._layering() and self.base_filters and self.prefs != self.fit_prefs:
            txt += "   |   preferences changed since the fit — press Fit to apply"
        elif self._layering() and self.base_filters and not self.fit_layered and not self.fit_prefs.is_flat():
            txt += "   |   this fit already includes preferences — re-fit before layering"
        self.metrics_lbl.setText(txt)

    def _update_range_table(self, c):
        have = "err" in c
        for row, (name, f1, f2, _col) in enumerate(ACOUSTIC_RANGES):
            m = (FREQ_GRID >= f1) & (FREQ_GRID <= f2)
            vals = [name, f"{int(f1)}–{int(f2)} Hz"]
            if have:
                s_avg, t_avg = float(np.mean(c["src"][m])), float(np.mean(c["tgt"][m]))
                vals += [f"{s_avg:+.2f} dB", f"{t_avg:+.2f} dB", f"{t_avg - s_avg:+.2f} dB",
                         f"{float(np.sqrt(np.mean(c['err'][m] ** 2))):.2f} dB"]
            else:
                vals += ["–"] * 4
            for col, v in enumerate(vals):
                self.range_table.setItem(row, col, QTableWidgetItem(v))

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
                    item.setForeground(QColor("#94a3b8"))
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

    def _on_device_changed(self, *_):
        d = self._device()
        self.bands_spin.setMaximum(min(MAX_BANDS, d.max_bands))
        self.boost_spin.setMaximum(max(1.0, d.gain_max))
        self.cut_spin.setMinimum(min(-1.0, d.gain_min))
        self.q_spin.setMaximum(max(1.0, d.q_max))
        self.shelves_chk.setEnabled(d.shelves)
        from .. import devices as _devices
        self.device_combo.setToolTip(d.note + f"\n\n* = limits unverified. Add/edit devices in {_devices.user_devices_path()}")

    def _on_bands_changed(self, n):
        placebo = n > optimizer.PLACEBO_BANDS
        line = next((t for lim, t in PLACEBO_LINES if n > lim), "")
        self.placebo_lbl.setText(line.format(n=n, noun=self.noun))
        self.placebo_lbl.setVisible(placebo)
        self.start_btn.setText("▶ Fit EQ (placebo strength)" if placebo else "▶ Fit EQ")
        self.bands_spin.setStyleSheet("color: #e879f9; font-weight: bold;" if placebo else "")

    # ------------------------------------------------------------------ fitting
    def _config(self) -> optimizer.OptimizerConfig:
        cfg = optimizer.OptimizerConfig(
            n_bands=self.bands_spin.value(), min_freq=float(self.min_spin.value()), max_freq=float(self.max_spin.value()),
            max_boost_db=self.boost_spin.value(), max_cut_db=self.cut_spin.value(), max_q=self.q_spin.value(),
            use_shelves=self.shelves_chk.isChecked(), treble_rolloff_hz=float(self.rolloff_spin.value()),
            treble_boost_cap_db=self.cap_spin.value(), smoothing=self.smooth_chk.isChecked())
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
            QMessageBox.warning(self, "Different rigs", c["warn"])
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
        self._curves["eq"].setData(FREQ_GRID, info["eq_db"])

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
        self.play_btn.setText("⏹ Stop" if self.audio.is_playing else "▶ Play")
        for m, b in self.mode_btns.items():
            b.setObjectName("active" if m == self.audio.mode else "secondary")
            b.style().unpolish(b)
            b.style().polish(b)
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

    def _apo_text(self, c=None, profile=None):
        c = c or self._curves_now()
        return export.apo_text(c["filters"], dsp.preamp_for(c["filters"]), self._header(c, profile))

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

    def _apo_config_dir(self):
        for d in APO_CONFIG_DIRS:
            if d.exists():
                return d
        chosen = QFileDialog.getExistingDirectory(self, "Select the Equalizer APO 'config' folder")
        return Path(chosen) if chosen else None

    def _push_apo(self):
        if not self.active_filters():
            QMessageBox.information(self, "Nothing to export", "Fit an EQ first.")
            return
        cfg_dir = self._apo_config_dir()
        if cfg_dir is None:
            return
        name, ok = QInputDialog.getText(self, "Push to Equalizer APO",
                                        "Profile name (saved as '<name>.txt' in Equalizer APO's config folder):",
                                        text=self.profile_name())
        if not ok:
            return
        stem = export.safe_filename(name)
        filename = f"{stem}.txt"
        target = cfg_dir / filename
        main_cfg = cfg_dir / export.APO_MAIN_CONFIG
        if export.is_reserved_apo_name(stem):
            QMessageBox.warning(self, "Choose another name",
                                f"{export.APO_MAIN_CONFIG} is Equalizer APO's own settings file, so a profile "
                                "can't be saved under that name. Nothing was changed.")
            self.status_lbl.setText("Not pushed: choose a profile name other than 'config'.")
            return
        try:
            # Everything that can fail or needs an answer happens before the first byte is written.
            if target.exists() and not export.is_squigmatch_profile(target.read_bytes()):
                ans = QMessageBox.question(self, "Replace this file?",
                                           f"{target} already exists and was not written by SquigMatch.\n\nReplace it?")
                if ans != QMessageBox.StandardButton.Yes:
                    self.status_lbl.setText(f"Not pushed: {filename} was left as it is.")
                    return
            old_cfg = main_cfg.read_bytes() if main_cfg.exists() else b""
            try:
                new_cfg = export.apo_updated_config(old_cfg, filename)
            except UnicodeEncodeError:
                QMessageBox.warning(self, "Choose another name",
                                    f"{main_cfg} is saved in an encoding that can't hold some characters of "
                                    f"'{stem}'. Use a name with plain letters and digits, or re-save config.txt "
                                    "as UTF-8. Nothing was changed.")
                self.status_lbl.setText("Not pushed: the profile name doesn't fit config.txt's encoding.")
                return
            allowed = export.apo_has_managed_include(export.decode_config(old_cfg)[0])
            if not allowed:
                ans = QMessageBox.question(
                    self, "Activate in Equalizer APO?",
                    f"The profile will be saved as {target}.\n\nEqualizer APO only loads it if config.txt includes "
                    "it. Let SquigMatch manage one marked block at the end of config.txt? Each push replaces that "
                    "block with the new profile, for every device and channel; nothing else in config.txt is changed.")
                allowed = ans == QMessageBox.StandardButton.Yes
            target.write_text(self._apo_text(profile=stem), encoding="utf-8")
            if not allowed:
                self.status_lbl.setText(f"Wrote {target} — not active (config.txt unchanged).")
                return
            if new_cfg != old_cfg:
                main_cfg.write_bytes(new_cfg)
            self.status_lbl.setText(f"Active in Equalizer APO: {filename}")
        except PermissionError:
            self.status_lbl.setText(f"Not pushed: Windows blocked writing to {cfg_dir}.")
            QMessageBox.warning(self, "Permission needed",
                                f"Windows blocked writing to {cfg_dir}. Run SquigMatch as administrator, "
                                "or export the file and copy it there yourself.")
        except OSError as e:
            self.status_lbl.setText(f"Not pushed: {e}")
            QMessageBox.critical(self, "Could not write", str(e))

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

    # ------------------------------------------------------------------ misc
    def _on_mouse(self, pos):
        if not self.plot.sceneBoundingRect().contains(pos):
            return
        mp = self.plot.plotItem.vb.mapSceneToView(pos)
        i = int(np.clip(np.searchsorted(dsp.LOG2_GRID, math.log2(10 ** np.clip(mp.x(), 1.3, 4.3))), 0, FREQ_GRID.size - 1))
        self.vline.setPos(math.log10(FREQ_GRID[i]))
        c = self._last
        if "err" in c:
            self.cursor_lbl.setText(f"{FREQ_GRID[i]:8.1f} Hz | source {c['src'][i]:+6.2f} | target {c['tgt'][i]:+6.2f} | "
                                    f"EQ {c['eq'][i]:+6.2f} | error {c['err'][i]:+5.2f} dB")
