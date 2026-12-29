"""Library window: browse every IEM/headphone or just your lists, filter by brand, model, tips and nozzles,
and send any row to the source or target side."""
from __future__ import annotations

from PyQt6.QtCore import QAbstractTableModel, QModelIndex, Qt, QTimer
from PyQt6.QtGui import QColor
from PyQt6.QtWidgets import (
    QAbstractItemView, QCheckBox, QComboBox, QDialog, QGridLayout, QHBoxLayout, QHeaderView, QLabel, QLineEdit,
    QPushButton, QTableView, QVBoxLayout,
)

from .. import library, squig
from . import style
from .widgets import Card, label

SCOPE_ALL = "all"
COLUMNS = ("★", "Mine", "Brand", "Model", "Variant", "Reviewer", "Rig")


class _Rows(QAbstractTableModel):
    """Rows are (LibraryItem, variant_label, whole_model). Built in Python, displayed virtually: 20k+ rows stay
    snappy. A whole-model row ("3 variants") stands for every variant of that entry; any other row is one
    exact variant."""

    def __init__(self):
        super().__init__()
        self.rows: list[tuple[library.LibraryItem, str, bool]] = []
        self.fav_keys: set = set()
        self.mine_keys: set = set()

    def set_rows(self, rows, fav_keys, mine_keys):
        self.beginResetModel()
        self.rows, self.fav_keys, self.mine_keys = rows, fav_keys, mine_keys
        self.endResetModel()

    def rowCount(self, parent=QModelIndex()):  # noqa: N802 - Qt API
        return 0 if parent.isValid() else len(self.rows)

    def columnCount(self, parent=QModelIndex()):  # noqa: N802
        return 0 if parent.isValid() else len(COLUMNS)

    def headerData(self, section, orientation, role=Qt.ItemDataRole.DisplayRole):  # noqa: N802
        if role == Qt.ItemDataRole.DisplayRole and orientation == Qt.Orientation.Horizontal:
            return COLUMNS[section]
        return None

    @staticmethod
    def entry_key(item):
        return f"{item.base_url}|{item.model.lower()}" if not item.path else item.key

    @classmethod
    def row_key(cls, row):
        """The key a row is marked by: the whole entry for a whole-model row, the exact variant otherwise."""
        item, _label, whole = row
        return cls.entry_key(item) if whole else item.key

    def marked(self, row, keys) -> bool:
        return self.row_key(row) in keys

    def _cell(self, r, c):
        row = self.rows[r]
        item, variant_label, _whole = row
        if c == 0:
            return "★" if self.marked(row, self.fav_keys) else ""
        if c == 1:
            return "✓" if self.marked(row, self.mine_keys) else ""
        return (item.brand, item.model, variant_label, item.reviewer, item.rig)[c - 2]

    def data(self, index, role=Qt.ItemDataRole.DisplayRole):
        if not index.isValid():
            return None
        if role == Qt.ItemDataRole.DisplayRole:
            return self._cell(index.row(), index.column())
        if role == Qt.ItemDataRole.ForegroundRole and index.column() in (0, 1):
            return QColor(style.TERTIARY_TEXT) if index.column() == 0 else QColor(style.ACCENT_TEXT)
        if role == Qt.ItemDataRole.TextAlignmentRole and index.column() in (0, 1):
            return Qt.AlignmentFlag.AlignCenter
        return None

    def sort(self, column, order=Qt.SortOrder.AscendingOrder):
        if column < 0:
            return

        def key(row):
            item, label, _whole = row
            if column in (0, 1):
                keys = self.fav_keys if column == 0 else self.mine_keys
                return (0 if self.marked(row, keys) else 1, item.model.casefold())
            return str((item.brand, item.model, label, item.reviewer, item.rig)[column - 2]).casefold()

        self.layoutAboutToBeChanged.emit()
        # Keep the selection on the same item, not the same row number, while the rows move.
        old = self.persistentIndexList()
        held = [self.rows[i.row()] if i.isValid() and i.row() < len(self.rows) else None for i in old]
        self.rows.sort(key=key, reverse=order == Qt.SortOrder.DescendingOrder)
        where = {id(r): n for n, r in enumerate(self.rows)}
        self.changePersistentIndexList(old, [self.index(where[id(r)], i.column()) if r is not None else QModelIndex()
                                             for r, i in zip(held, old)])
        self.layoutChanged.emit()


class LibraryWindow(QDialog):
    def __init__(self, workspace):
        super().__init__(workspace)
        self.ws = workspace
        self.kind = workspace.kind
        self.setWindowTitle(f"SquigMatch — {workspace.noun} library")
        self.resize(1100, 680)
        self.setModal(False)

        v = QVBoxLayout(self)
        filters = Card()
        g = QGridLayout()
        self.scope = QComboBox()
        self.scope.addItem(f"All {workspace.noun_plural} on squig.link", SCOPE_ALL)
        self.scope.addItem(workspace.list_title(library.OWNED), library.OWNED)
        self.scope.addItem(workspace.list_title(library.FAVOURITES), library.FAVOURITES)
        self.brand = QComboBox()
        self.brand.setMinimumWidth(170)
        self.text = QLineEdit()
        self.text.setClearButtonEnabled(True)
        self.text.setPlaceholderText("Model, brand or reviewer (all words must match)")
        self.tips = QLineEdit()
        self.tips.setClearButtonEnabled(True)
        self.tips.setPlaceholderText("e.g. spinfit, foam, e-type")
        self.nozzle = QLineEdit()
        self.nozzle.setClearButtonEnabled(True)
        self.nozzle.setPlaceholderText("e.g. rumble, red, deep, bass")
        self.rig = QComboBox()
        rigs = ("711", "5128") if self.kind == squig.KIND_IEM else ("5128", squig.HEADPHONE_RIG)
        self.rig.addItem("Any rig", "")
        for r in rigs:
            self.rig.addItem(r, r)
        self.variants_only = QCheckBox("Only models with variants (tips / nozzles / modes)")
        g.addWidget(label("Show:", "secondary"), 0, 0)
        g.addWidget(self.scope, 0, 1)
        g.addWidget(label("Brand:", "secondary"), 0, 2)
        g.addWidget(self.brand, 0, 3)
        g.addWidget(label("Search:", "secondary"), 0, 4)
        g.addWidget(self.text, 0, 5)
        g.addWidget(label("Tips contain:", "secondary"), 1, 0)
        g.addWidget(self.tips, 1, 1)
        g.addWidget(label("Nozzle / filter / mode:", "secondary"), 1, 2)
        g.addWidget(self.nozzle, 1, 3)
        g.addWidget(label("Rig:", "secondary"), 1, 4)
        row = QHBoxLayout()
        row.addWidget(self.rig)
        row.addWidget(self.variants_only)
        row.addStretch()
        g.addLayout(row, 1, 5)
        clear = QPushButton("Clear filters")
        clear.clicked.connect(self.clear_filters)
        g.addWidget(clear, 0, 6, 2, 1)
        g.setColumnStretch(5, 1)
        filters.add(g)
        v.addWidget(filters)

        self.model = _Rows()
        self.table = QTableView()
        self.table.setModel(self.model)
        self.table.setSelectionBehavior(QAbstractItemView.SelectionBehavior.SelectRows)
        self.table.setSelectionMode(QAbstractItemView.SelectionMode.SingleSelection)
        self.table.setSortingEnabled(True)
        self.table.sortByColumn(3, Qt.SortOrder.AscendingOrder)  # by model
        self.table.verticalHeader().setVisible(False)
        self.table.setAlternatingRowColors(False)
        hh = self.table.horizontalHeader()
        for c in range(len(COLUMNS)):
            hh.setSectionResizeMode(c, QHeaderView.ResizeMode.Fixed if c < 2 else QHeaderView.ResizeMode.Interactive)
        hh.setStretchLastSection(True)
        for c, width in enumerate((34, 46, 130, 280, 270, 190)):
            self.table.setColumnWidth(c, width)
        self.table.doubleClicked.connect(lambda _i: self.send("source"))
        v.addWidget(self.table, stretch=1)

        btns = QHBoxLayout()
        self.count_lbl = QLabel("")
        self.count_lbl.setTextFormat(Qt.TextFormat.PlainText)
        btns.addWidget(self.count_lbl, stretch=1)
        for text, slot, name in (("→ Source", lambda: self.send("source"), None),
                                 ("→ Target", lambda: self.send("target"), None),
                                 ("☆ Favourite on/off", lambda: self.toggle(library.FAVOURITES), "secondary"),
                                 (f"+ / − {workspace.list_title(library.OWNED)}", lambda: self.toggle(library.OWNED), "secondary")):
            b = QPushButton(text)
            if name:
                b.setObjectName(name)
            b.clicked.connect(slot)
            btns.addWidget(b)
        v.addLayout(btns)
        v.addWidget(QLabel("Double-click a row to load it as the source. Saved items remember the exact variant "
                           "(tips / nozzle / mode) you picked."))

        self._debounce = QTimer(self)
        self._debounce.setSingleShot(True)
        self._debounce.setInterval(180)
        self._debounce.timeout.connect(self.apply)
        for w in (self.text, self.tips, self.nozzle):
            w.textChanged.connect(lambda _t: self._debounce.start())
        for w in (self.brand, self.rig):
            w.currentIndexChanged.connect(lambda _i: self.apply())
        self.variants_only.toggled.connect(lambda _c: self.apply())
        self.scope.currentIndexChanged.connect(lambda _i: (self._fill_brands(), self.apply()))
        self._fill_brands()
        self.apply()

    # ------------------------------------------------------------------ data
    def _scope(self):
        return self.scope.currentData()

    def _source_entries(self):
        if self._scope() == SCOPE_ALL:
            return self.ws.index
        return self.ws.library.get(self.kind, self._scope())

    def _fill_brands(self):
        current = self.brand.currentData() or ""
        self.brand.blockSignals(True)
        self.brand.clear()
        self.brand.addItem("Any brand", "")
        for b in library.brands(self._source_entries()):
            self.brand.addItem(b, b)
        i = self.brand.findData(current)
        self.brand.setCurrentIndex(max(i, 0))
        self.brand.blockSignals(False)

    def current_filter(self) -> library.Filter:
        return library.Filter(text=self.text.text().strip(), brand=self.brand.currentData() or "",
                              tips=self.tips.text().strip(), nozzle=self.nozzle.text().strip(),
                              rig=self.rig.currentData() or "", variants_only=self.variants_only.isChecked())

    def apply(self):
        f = self.current_filter()
        rows = []
        scope = self._scope()
        if scope == SCOPE_ALL:
            per_variant = bool(f.tips or f.nozzle)
            for e in self.ws.index:
                keep = library.match_entry(e, f)
                if keep is None:
                    continue
                variants = e.get("variants") or [{"name": squig.DEFAULT_VARIANT, "file": ""}]
                if per_variant or len(variants) == 1:
                    for i in (keep if per_variant else [0]):
                        rows.append((library.item_from_entry(e, variants[i]), variants[i]["name"], False))
                else:
                    rows.append((library.item_from_entry(e, variants[0]), f"{len(variants)} variants", True))
            total = len(self.ws.index)
        else:
            items = self.ws.library.get(self.kind, scope)
            rows = [(it, "target curve" if it.is_curve else it.variant or squig.DEFAULT_VARIANT, False)
                    for it in items if library.match_item(it, f)]
            total = len(items)

        fav = self.ws.library.get(self.kind, library.FAVOURITES)
        mine = self.ws.library.get(self.kind, library.OWNED)
        fav_keys = {i.key for i in fav} | {_Rows.entry_key(i) for i in fav}
        mine_keys = {i.key for i in mine} | {_Rows.entry_key(i) for i in mine}
        selected = self._selected_row()
        self.model.set_rows(rows, fav_keys, mine_keys)
        hh = self.table.horizontalHeader()
        self.model.sort(hh.sortIndicatorSection(), hh.sortIndicatorOrder())
        if selected is not None:  # keep the same item selected after a filter change or a list toggle
            want = (_Rows.row_key(selected), selected[1])
            for n, r in enumerate(self.model.rows):
                if (_Rows.row_key(r), r[1]) == want:
                    self.table.selectRow(n)
                    break
        loading = " (index still loading…)" if scope == SCOPE_ALL and not self.ws.index else ""
        self.count_lbl.setText(f"Showing {len(rows):,} of {total:,}{loading}")

    def clear_filters(self):
        for w in (self.text, self.tips, self.nozzle):
            w.blockSignals(True)
            w.clear()
            w.blockSignals(False)
        for w in (self.brand, self.rig):
            w.blockSignals(True)
            w.setCurrentIndex(0)
            w.blockSignals(False)
        self.variants_only.setChecked(False)
        self.apply()

    def index_changed(self):
        self._fill_brands()
        self.apply()

    def lists_changed(self):
        if self._scope() != SCOPE_ALL:
            self._fill_brands()
        self.apply()

    # ------------------------------------------------------------------ actions
    def _selected_row(self):
        sel = self.table.selectionModel().selectedRows() if self.table.selectionModel() else []
        if not sel or sel[0].row() >= len(self.model.rows):
            return None
        return self.model.rows[sel[0].row()]

    def selected_item(self) -> library.LibraryItem | None:
        row = self._selected_row()
        return row[0] if row is not None else None

    def send(self, side):
        item = self.selected_item()
        if item is None:
            self.count_lbl.setText("Select a row first.")
            return
        self.ws.load_item(side, item)
        self.count_lbl.setText(f"Loading {item.display()} as {side}…")

    def toggle(self, name):
        row = self._selected_row()
        if row is None:
            self.count_lbl.setText("Select a row first.")
            return
        item, _label, whole = row
        title = self.ws.list_title(name)
        if item.is_curve and name == library.OWNED:
            self.count_lbl.setText(f"A target curve can be a favourite, not one of {title}.")
            return
        saved = [i for i in self.ws.library.get(self.kind, name) if _Rows.entry_key(i) == _Rows.entry_key(item)]
        try:
            if whole and saved:
                # The row is marked because some variant of it is saved: switching it off removes them all.
                for i in saved:
                    self.ws.library.remove(self.kind, name, i)
                what = saved[0].display() if len(saved) == 1 else f"{len(saved)} variants of {item.model}"
                self.ws.status_lbl.setText(f"Removed {what} from {title}.")
            else:
                now_in = self.ws.library.toggle(self.kind, name, item)
                self.ws.status_lbl.setText(f"{'Added' if now_in else 'Removed'} {item.display()} "
                                           f"{'to' if now_in else 'from'} {title}.")
        except OSError as e:
            self.count_lbl.setText(str(e))
            self.ws.status_lbl.setText(str(e))
        self.ws.refresh_library_views()

    def showEvent(self, event):  # noqa: N802 - Qt API
        super().showEvent(event)
        style.dark_title_bar(self)
