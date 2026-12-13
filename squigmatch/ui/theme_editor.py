"""The colour-theme editor: pick a seed colour (and optional secondary and tertiary colours), see the theme in light
and dark, and save, load, rename, duplicate and delete your own themes next to the built-in presets.

A theme is shown after SquigMatch restarts (the interface is built once, with one set of colours), so "Use this
theme" saves the choice and the Settings window offers the restart.
"""
from __future__ import annotations

from PyQt6.QtCore import Qt, pyqtSignal
from PyQt6.QtGui import QColor
from PyQt6.QtWidgets import (
    QCheckBox, QColorDialog, QComboBox, QDialog, QFrame, QGridLayout, QHBoxLayout, QInputDialog, QLabel, QLineEdit,
    QMessageBox, QPushButton, QSlider, QVBoxLayout, QWidget,
)

from . import style, themes, ui_settings
from .widgets import label

SWATCHES = ("#0B79C4", "#1D4ED8", "#6D3FE0", "#A83FD1", "#E8467C", "#E03E52", "#E8590C", "#E5A100", "#2E8B57",
            "#00A3A3", "#3B82F6", "#808080")
STANDARD_ID = ""


def theme_choices() -> list[tuple[str, str]]:
    """(id, label) for the standard colours, the presets and the custom themes."""
    out = [(STANDARD_ID, "Standard")]
    out += [(p["id"], p["name"]) for p in themes.load_presets() if not p.get("legacy")]
    out += [(ui_settings.CUSTOM_PREFIX + n, n + " (yours)") for n in sorted(ui_settings.load_custom_themes())]
    return out


def default_spec() -> dict:
    return {"name": "My theme", "seed": "#0B79C4", "contrast": "standard", "mode": "system", "trueBlack": False,
            "variant": "standard"}


class Preview(QFrame):
    """A small mock-up of the interface in one colour set."""

    def __init__(self, title: str):
        super().__init__()
        lay = QVBoxLayout(self)
        lay.setContentsMargins(10, 10, 10, 10)
        self.title = QLabel(title)
        self.card = QFrame()
        cl = QVBoxLayout(self.card)
        self.text = QLabel("Card title")
        self.sub = QLabel("Secondary text on a card")
        self.button = QPushButton("Button")
        self.chip = QLabel("  Selected  ")
        row = QHBoxLayout()
        row.addWidget(self.button)
        row.addWidget(self.chip)
        row.addStretch(1)
        for w in (self.text, self.sub):
            cl.addWidget(w)
        cl.addLayout(row)
        lay.addWidget(self.title)
        lay.addWidget(self.card)
        self.swatches = QHBoxLayout()
        self._sw: list[QLabel] = []
        for _ in range(4):
            s = QLabel()
            s.setFixedSize(26, 18)
            self.swatches.addWidget(s)
            self._sw.append(s)
        self.swatches.addStretch(1)
        lay.addLayout(self.swatches)

    def show_roles(self, r: dict) -> None:
        self.setStyleSheet(f"Preview {{ background: {r['surface']}; border-radius: {style.RADIUS['menu']}px; }}"
                           f"QLabel {{ background: transparent; color: {r['onSurface']}; }}")
        self.card.setStyleSheet(f"QFrame {{ background: {r['surfaceContainerHigh']}; border-radius: {style.RADIUS['menu']}px; }}")
        self.sub.setStyleSheet(f"color: {r['onSurfaceVariant']};")
        self.button.setStyleSheet(f"background: {r['primary']}; color: {r['onPrimary']}; border-radius: {style.RADIUS['input']}px; "
                                  f"padding: 4px 12px;")
        self.chip.setStyleSheet(f"background: {r['secondaryContainer']}; color: {r['onSecondaryContainer']}; "
                                f"border-radius: {style.RADIUS['chip']}px;")
        for sw, key in zip(self._sw, ("primary", "secondary", "tertiary", "surfaceContainerHighest")):
            sw.setStyleSheet(f"background: {r[key]}; border-radius: {style.RADIUS['chip']}px;")


class ThemeEditor(QDialog):
    """Edit, save and choose colour themes. Emits `chosen(theme_id)` when the user presses "Use this theme"."""

    chosen = pyqtSignal(str)

    def __init__(self, parent=None, current_id: str = ""):
        super().__init__(parent)
        self.setWindowTitle("Colour themes")
        self.setMinimumWidth(620)
        self.custom_id: str | None = None      # "custom:<name>" while editing a saved theme, else None
        self.spec = default_spec()
        self.message = ""

        outer = QVBoxLayout(self)
        outer.setSpacing(10)
        outer.addWidget(label("Colour themes", "title"))
        note = label("Pick a seed colour and SquigMatch builds the whole theme from it. Presets can't be changed; "
                     "Save as... keeps your own version. A theme shows after SquigMatch restarts.", "caption", wrap=True)
        outer.addWidget(note)
        self.status = label("", "caption", wrap=True)
        outer.addWidget(self.status)
        problems: list = []
        ui_settings.load_custom_themes(problems)
        if problems:
            self.status.setText("Some saved themes could not be read and were skipped: " + ", ".join(problems[:5]))

        top = QHBoxLayout()
        self.chooser = QComboBox()
        self.chooser.setObjectName("themeChooser")
        top.addWidget(self.chooser, stretch=1)
        self.btn_save = QPushButton("Save as...")
        self.btn_rename = QPushButton("Rename")
        self.btn_dup = QPushButton("Duplicate")
        self.btn_delete = QPushButton("Delete")
        for b in (self.btn_save, self.btn_rename, self.btn_dup, self.btn_delete):
            top.addWidget(b)
        outer.addLayout(top)

        grid = QGridLayout()
        grid.setHorizontalSpacing(8)
        grid.setVerticalSpacing(6)
        outer.addLayout(grid)
        grid.addWidget(label("Seed colour", "secondary"), 0, 0)
        sw = QHBoxLayout()
        sw.setSpacing(4)
        for colour in SWATCHES:
            b = QPushButton()
            b.setFixedSize(22, 22)
            b.setToolTip(colour)
            b.setStyleSheet(f"background: {colour}; border-radius: {22 // 2}px; padding: 0;")
            b.clicked.connect(lambda _c=False, c=colour: self._set_colour("seed", c))
            sw.addWidget(b)
        sw.addStretch(1)
        grid.addLayout(sw, 0, 1, 1, 2)

        self.hex_edits: dict[str, QLineEdit] = {}
        self.use_boxes: dict[str, QCheckBox] = {}
        for row, (key, text) in enumerate((("seed", "Primary"), ("secondary", "Secondary"), ("tertiary", "Tertiary")), 1):
            grid.addWidget(label(text, "secondary"), row, 0)
            edit = QLineEdit()
            edit.setMaximumWidth(100)
            edit.setPlaceholderText("#RRGGBB")
            edit.editingFinished.connect(lambda k=key: self._hex_typed(k))
            self.hex_edits[key] = edit
            line = QHBoxLayout()
            line.addWidget(edit)
            pick = QPushButton("Pick...")
            pick.clicked.connect(lambda _c=False, k=key: self._pick(k))
            line.addWidget(pick)
            if key != "seed":
                box = QCheckBox("Use")
                box.toggled.connect(lambda on, k=key: self._optional_toggled(k, on))
                self.use_boxes[key] = box
                line.addWidget(box)
            line.addStretch(1)
            grid.addLayout(line, row, 1, 1, 2)

        grid.addWidget(label("Hue", "secondary"), 4, 0)
        self.hue = QSlider(Qt.Orientation.Horizontal)
        self.hue.setRange(0, 359)
        self.hue.valueChanged.connect(self._hs_moved)
        grid.addWidget(self.hue, 4, 1, 1, 2)
        grid.addWidget(label("Saturation", "secondary"), 5, 0)
        self.sat = QSlider(Qt.Orientation.Horizontal)
        self.sat.setRange(0, 100)
        self.sat.valueChanged.connect(self._hs_moved)
        grid.addWidget(self.sat, 5, 1, 1, 2)

        grid.addWidget(label("Style", "secondary"), 6, 0)
        self.variant = QComboBox()
        for v, text in (("standard", "Standard"), ("colourful", "Colourful (tinted surfaces)"), ("mono", "Mono")):
            self.variant.addItem(text, v)
        grid.addWidget(self.variant, 6, 1)
        grid.addWidget(label("Contrast", "secondary"), 7, 0)
        self.contrast = QComboBox()
        for v in themes.CONTRASTS:
            self.contrast.addItem(v.capitalize(), v)
        grid.addWidget(self.contrast, 7, 1)
        grid.addWidget(label("Light or dark", "secondary"), 8, 0)
        self.mode = QComboBox()
        for v, text in (("system", "Follow Settings"), ("light", "Always light"), ("dark", "Always dark")):
            self.mode.addItem(text, v)
        grid.addWidget(self.mode, 8, 1)
        self.black = QCheckBox("True black background (dark)")
        grid.addWidget(self.black, 9, 1, 1, 2)
        for w in (self.variant, self.contrast, self.mode):
            w.currentIndexChanged.connect(self._options_changed)
        self.black.toggled.connect(self._options_changed)

        pv = QHBoxLayout()
        self.preview_light = Preview("Light")
        self.preview_dark = Preview("Dark")
        pv.addWidget(self.preview_light)
        pv.addWidget(self.preview_dark)
        outer.addLayout(pv)

        bottom = QHBoxLayout()
        bottom.addStretch(1)
        self.btn_use = QPushButton("Use this theme")
        self.btn_use.setObjectName("primary")
        close = QPushButton("Close")
        bottom.addWidget(close)
        bottom.addWidget(self.btn_use)
        outer.addLayout(bottom)

        self.btn_save.clicked.connect(self.save_as)
        self.btn_rename.clicked.connect(self.rename)
        self.btn_dup.clicked.connect(self.duplicate)
        self.btn_delete.clicked.connect(self.delete)
        self.btn_use.clicked.connect(self.use)
        close.clicked.connect(self.accept)

        self._fill_chooser(current_id)
        self.chooser.currentIndexChanged.connect(self._loaded)
        self._loaded()

    # ------------------------------------------------------------------ the list
    def _fill_chooser(self, select_id: str) -> None:
        self.chooser.blockSignals(True)
        self.chooser.clear()
        for theme_id, text in theme_choices():
            self.chooser.addItem(text, theme_id)
        index = max(0, self.chooser.findData(select_id))
        self.chooser.setCurrentIndex(index)
        self.chooser.blockSignals(False)

    def selected_id(self) -> str:
        return self.chooser.currentData() or STANDARD_ID

    def _loaded(self) -> None:
        theme_id = self.selected_id()
        spec = ui_settings.find_theme(theme_id) if theme_id else \
            next((p for p in themes.load_presets() if p.get("legacy")), None)
        self.custom_id = theme_id if theme_id.startswith(ui_settings.CUSTOM_PREFIX) else None
        self.spec = dict(spec) if spec else default_spec()
        self.spec.pop("legacy", None)
        self._to_widgets()
        self._update_buttons()

    def _update_buttons(self) -> None:
        custom = self.custom_id is not None
        self.btn_rename.setEnabled(custom)
        self.btn_delete.setEnabled(custom)
        self.btn_dup.setEnabled(True)

    # ------------------------------------------------------------------ spec <-> widgets
    def _to_widgets(self) -> None:
        self._busy = True
        for key, edit in self.hex_edits.items():
            edit.setText(self.spec.get(key, ""))
        for key, box in self.use_boxes.items():
            box.setChecked(key in self.spec)
            self.hex_edits[key].setEnabled(key in self.spec)
        h, s, _ = themes.rgb_to_hsl(*themes.hex_to_rgb(self.spec["seed"]))
        self.hue.setValue(int(round(h)) % 360)
        self.sat.setValue(int(round(s * 100)))
        self.variant.setCurrentIndex(max(0, self.variant.findData(self.spec.get("variant", "standard"))))
        self.contrast.setCurrentIndex(max(0, self.contrast.findData(self.spec.get("contrast", "standard"))))
        self.mode.setCurrentIndex(max(0, self.mode.findData(self.spec.get("mode", "system"))))
        self.black.setChecked(bool(self.spec.get("trueBlack")))
        self._busy = False
        self._refresh()

    _busy = False

    def _set_colour(self, key: str, colour: str) -> None:
        self.spec[key] = colour.upper()
        self._to_widgets()

    def _hex_typed(self, key: str) -> None:
        value = themes.clean_hex(self.hex_edits[key].text().strip())
        if value:
            self._set_colour(key, value)
        else:
            self.hex_edits[key].setText(self.spec.get(key, ""))

    def _pick(self, key: str) -> None:
        colour = QColorDialog.getColor(QColor(self.spec.get(key, self.spec["seed"])), self, "Pick a colour")
        if colour.isValid():
            self._set_colour(key, colour.name().upper())

    def _optional_toggled(self, key: str, on: bool) -> None:
        if self._busy:
            return
        if on:
            self.spec[key] = self.spec["seed"]
        else:
            self.spec.pop(key, None)
        self._to_widgets()

    def _hs_moved(self) -> None:
        if self._busy:
            return
        _, _, l = themes.rgb_to_hsl(*themes.hex_to_rgb(self.spec["seed"]))
        l = min(0.7, max(0.3, l))
        self.spec["seed"] = themes.rgb_to_hex(*themes.hsl_to_rgb(self.hue.value(), self.sat.value() / 100, l))
        self._busy = True
        self.hex_edits["seed"].setText(self.spec["seed"])
        self._busy = False
        self._refresh()

    def _options_changed(self) -> None:
        if self._busy:
            return
        self.spec.update(variant=self.variant.currentData(), contrast=self.contrast.currentData(),
                         mode=self.mode.currentData(), trueBlack=self.black.isChecked())
        self._refresh()

    def _refresh(self) -> None:
        self.preview_light.show_roles(themes.generate_roles(self.spec, False))
        self.preview_dark.show_roles(themes.generate_roles(self.spec, True))

    # ------------------------------------------------------------------ save / load / rename / duplicate / delete
    def _ask_name(self, title: str, initial: str) -> str | None:
        while True:
            name, ok = QInputDialog.getText(self, title, "Name", text=initial)
            name = name.strip()[:40]
            if not ok or not name:
                return None
            if name in ui_settings.load_custom_themes() and self.custom_id != ui_settings.CUSTOM_PREFIX + name:
                QMessageBox.information(self, title, f'A theme called "{name}" already exists. Pick another name.')
                initial = name
                continue
            return name

    def _store(self, name: str, spec: dict) -> bool:
        custom = ui_settings.load_custom_themes()
        if name not in custom and len(custom) >= ui_settings.MAX_CUSTOM_THEMES:
            QMessageBox.information(self, "Colour themes", "That is the most themes SquigMatch keeps. Delete one first.")
            return False
        custom[name] = {k: v for k, v in spec.items() if k not in ("name", "id", "legacy", "colourfulness")}
        if not ui_settings.save_custom_themes(custom):
            QMessageBox.warning(self, "Colour themes", "The theme could not be saved (the disk refused the write).")
            return False
        return True

    def save_as(self) -> bool:
        initial = self.custom_id[len(ui_settings.CUSTOM_PREFIX):] if self.custom_id else self.spec.get("name", "My theme")
        name = self._ask_name("Save theme as", initial)
        if name is None or not self._store(name, self.spec):
            return False
        self.custom_id = ui_settings.CUSTOM_PREFIX + name
        self._fill_chooser(self.custom_id)
        self._update_buttons()
        return True

    def rename(self) -> None:
        if not self.custom_id:
            return
        old = self.custom_id[len(ui_settings.CUSTOM_PREFIX):]
        name = self._ask_name("Rename theme", old)
        if name is None or name == old:
            return
        custom = ui_settings.load_custom_themes()
        custom[name] = custom.pop(old, {k: v for k, v in self.spec.items() if k != "name"})
        ui_settings.save_custom_themes(custom)
        if ui_settings.get_setting("theme_id") == self.custom_id:
            ui_settings.save_theme_id(ui_settings.CUSTOM_PREFIX + name)
        self.custom_id = ui_settings.CUSTOM_PREFIX + name
        self._fill_chooser(self.custom_id)

    def duplicate(self) -> None:
        base = self.custom_id[len(ui_settings.CUSTOM_PREFIX):] if self.custom_id else self.spec.get("name", "My theme")
        names = ui_settings.load_custom_themes()
        name, n = f"{base} copy"[:40], 2
        while name in names:
            name = f"{base} copy {n}"[:40]
            n += 1
        if self._store(name, self.spec):
            self.custom_id = ui_settings.CUSTOM_PREFIX + name
            self._fill_chooser(self.custom_id)
            self._update_buttons()

    def delete(self) -> None:
        if not self.custom_id:
            return
        name = self.custom_id[len(ui_settings.CUSTOM_PREFIX):]
        custom = ui_settings.load_custom_themes()
        custom.pop(name, None)
        ui_settings.save_custom_themes(custom)
        if ui_settings.get_setting("theme_id") == self.custom_id:
            ui_settings.save_theme_id("")
        self._fill_chooser(STANDARD_ID)
        self._loaded()

    def use(self) -> None:
        """Choose the theme on screen. Edits to a saved theme are kept; an edited preset must be saved as your own
        theme first."""
        theme_id = self.selected_id()
        if self.custom_id is not None:
            if not self._store(self.custom_id[len(ui_settings.CUSTOM_PREFIX):], self.spec):
                return
            theme_id = self.custom_id
        elif theme_id:
            preset = ui_settings.find_theme(theme_id) or {}
            keys = ("seed", "secondary", "tertiary", "contrast", "mode", "trueBlack", "variant")
            if any(preset.get(k) != self.spec.get(k) for k in keys):
                if not self.save_as():
                    return
                theme_id = self.custom_id or theme_id
        ui_settings.save_theme_id(theme_id)
        self.chosen.emit(theme_id)
        self.accept()
