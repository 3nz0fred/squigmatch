"""Compare tab pieces for references and the tilt: the References list rows and the Tilt panel.

References are target curves (or a measurement added "as reference") drawn dashed in muted colours, independent of the
compared curves. The tilt is squig.link's Preference Adjustments (tilt dB/oct, bass shelf, treble shelf, ear gain) applied
to references and to compared target curves; the formulas are in compare.py (tilt_response_db)."""
from __future__ import annotations

from PyQt6.QtCore import Qt, pyqtSignal
from PyQt6.QtWidgets import (
    QDoubleSpinBox, QFrame, QGridLayout, QHBoxLayout, QLabel, QPushButton, QSizePolicy, QSlider, QToolButton, QVBoxLayout,
    QWidget,
)

from .. import compare
from . import style
from .widgets import button, label

TILT_FIELDS = (("tilt_db_oct", "Tilt", " dB/oct", 0.1), ("bass_db", "Bass", " dB", 0.5),
               ("treble_db", "Treble", " dB", 0.5), ("ear_db", "Ear gain", " dB", 0.5))


class RefRow(QWidget):
    """Swatch, name (with the tilt in the legend text), reviewer · rig, hide and remove."""

    def __init__(self, tab, ref: compare.CurveRef, state, legend: str, converted: str):
        super().__init__()
        self.cid = ref.id
        cid = ref.id
        v = QVBoxLayout(self)
        v.setContentsMargins(6, 3, 6, 3)
        v.setSpacing(1)
        top = QHBoxLayout()
        top.setSpacing(6)
        self.swatch = QPushButton()
        self.swatch.setObjectName("swatch")
        self.swatch.setFixedSize(16, 16)
        self.swatch.setCursor(Qt.CursorShape.PointingHandCursor)
        self.swatch.setToolTip("Change this reference's colour")
        self._colour = ref.colour
        self.swatch.setStyleSheet(self._swatch_qss())
        self.swatch.clicked.connect(lambda _=False: tab.pick_ref_colour(cid))
        top.addWidget(self.swatch)
        self.name_lbl = QLabel(legend or ref.label or ref.name)
        self.name_lbl.setToolTip(legend or ref.label or ref.name)
        self.name_lbl.setMinimumWidth(40)
        self.name_lbl.setSizePolicy(QSizePolicy.Policy.Ignored, QSizePolicy.Policy.Preferred)
        top.addWidget(self.name_lbl, stretch=1)
        self.hide_btn = QToolButton()
        self.hide_btn.setText("\U0001F441")
        self.hide_btn.setCheckable(True)
        self.hide_btn.setChecked(not ref.hidden)
        self.hide_btn.setToolTip("Show or hide this reference")
        self.hide_btn.toggled.connect(lambda on: tab.set_reference(cid, hidden=not on))
        top.addWidget(self.hide_btn)
        self.remove_btn = QToolButton()
        self.remove_btn.setText("×")
        self.remove_btn.setToolTip("Remove this reference")
        self.remove_btn.clicked.connect(lambda _=False: tab.remove_curve(cid))
        top.addWidget(self.remove_btn)
        v.addLayout(top)
        who = " · ".join(x for x in (ref.reviewer, ref.rig) if x)
        text = state if state and state != "loading" else ("loading…" if state else who)
        if converted and not state:
            text += f" · {converted}"
        self.state_lbl = QLabel(text)
        self.state_lbl.setObjectName("caption")
        self._failed = bool(state and state != "loading")
        if self._failed:
            self.state_lbl.setStyleSheet(f"color: {style.ERROR_TEXT};")
        v.addWidget(self.state_lbl)
        style.on_look(self, self.restyle)

    def _swatch_qss(self) -> str:
        return (f"QPushButton#swatch {{ background: {self._colour}; border: 1px dashed {style.SEPARATOR}; "
                f"border-radius: {16 // 2}px; padding: 0; }}")

    def restyle(self) -> None:
        """The look changed: the swatch rim and a failure message take the new theme's colours."""
        self.swatch.setStyleSheet(self._swatch_qss())
        if self._failed:
            self.state_lbl.setStyleSheet(f"color: {style.ERROR_TEXT};")


class TiltPanel(QFrame):
    """Four sliders with number boxes and Reset. Emits `changed(dict)` with the changed field(s) only."""

    changed = pyqtSignal(dict)
    reset = pyqtSignal()

    def __init__(self, parent=None):
        super().__init__(parent)
        self.setObjectName("card")
        self._busy = False
        outer = QVBoxLayout(self)
        outer.setContentsMargins(12, 8, 12, 8)
        outer.setSpacing(4)
        head = QHBoxLayout()
        self.title = label("Tilt", "cardTitle")
        head.addWidget(self.title)
        head.addWidget(label("squig.link's preference adjustments; applies to references and target curves", "caption"))
        head.addStretch(1)
        self.reset_btn = button("Reset", self.reset.emit, "plain", "Set every adjustment back to 0")
        head.addWidget(self.reset_btn)
        outer.addLayout(head)
        grid = QGridLayout()
        grid.setHorizontalSpacing(10)
        grid.setVerticalSpacing(2)
        self.sliders: dict[str, QSlider] = {}
        self.spins: dict[str, QDoubleSpinBox] = {}
        for col, (key, title, suffix, step) in enumerate(TILT_FIELDS):
            lo, hi = compare.TILT_RANGES[key]
            grid.addWidget(label(title, "secondary"), 0, col * 2)
            spin = QDoubleSpinBox()
            spin.setRange(lo, hi)
            spin.setSingleStep(step)
            spin.setDecimals(1)
            spin.setSuffix(suffix)
            spin.setFixedWidth(96)
            slider = QSlider(Qt.Orientation.Horizontal)
            slider.setRange(int(round(lo * 10)), int(round(hi * 10)))
            slider.setSingleStep(max(1, int(round(step * 10))))
            slider.setMinimumWidth(80)
            slider.valueChanged.connect(lambda v, k=key: self._from_slider(k, v))
            spin.valueChanged.connect(lambda v, k=key: self._from_spin(k, v))
            grid.addWidget(spin, 0, col * 2 + 1)
            grid.addWidget(slider, 1, col * 2, 1, 2)
            self.sliders[key], self.spins[key] = slider, spin
        outer.addLayout(grid)

    def _from_slider(self, key, v):
        if self._busy:
            return
        self._busy = True
        self.spins[key].setValue(v / 10.0)
        self._busy = False
        self.changed.emit({key: v / 10.0})

    def _from_spin(self, key, v):
        if self._busy:
            return
        self._busy = True
        self.sliders[key].setValue(int(round(v * 10)))
        self._busy = False
        self.changed.emit({key: float(v)})

    def set_values(self, tilt: dict):
        """Show `tilt` without emitting."""
        self._busy = True
        for key, spin in self.spins.items():
            v = float(tilt.get(key, 0.0))
            spin.setValue(v)
            self.sliders[key].setValue(int(round(v * 10)))
        self._busy = False

    def values(self) -> dict:
        return {k: s.value() for k, s in self.spins.items()}
