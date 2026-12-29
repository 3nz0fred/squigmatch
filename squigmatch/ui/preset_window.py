"""The Preset library window (spec: docs/presets.md, "UI"): saved EQs and favourites, ready-made EQs found online,
import and export, and a read-only preview of the selected preset. Non-modal, like the library window.

The window works on the editor's preset library (presets.Library) and calls online_presets for search and
downloads. Those run in a TaskRunner; while they run, the status line shows online_presets.progress().
"""
from __future__ import annotations

from pathlib import Path

from PyQt6.QtCore import QRectF, QSize, Qt, QTimer, pyqtSignal
from PyQt6.QtGui import QColor, QFont, QFontMetrics, QGuiApplication, QPainter, QPen
from PyQt6.QtWidgets import (
    QAbstractItemView, QDialog, QFileDialog, QHBoxLayout, QHeaderView, QInputDialog, QLineEdit, QListWidget,
    QListWidgetItem, QMenu, QMessageBox, QPushButton, QSplitter, QStackedWidget, QStyle, QStyledItemDelegate,
    QTabBar, QTableWidget, QTableWidgetItem, QToolButton, QVBoxLayout, QWidget, QLabel,
)

from .. import export, online_presets
from ..manual_eq import MAX_BANDS
from ..presets import Preset
from . import style
from .eq_editor import EqGraph
from .tasks import TaskRunner
from .widgets import Card, Segmented, StatTile, button, label, plain, refresh_links, repolish

ROLE_FIELDS = Qt.ItemDataRole.UserRole + 1   # (title, detail, badge, starred): read by the row delegate
ROLE_TOKEN = Qt.ItemDataRole.UserRole + 2    # ("local", preset id) or ("online", result key)
MY, FAVOURITES, ONLINE = 0, 1, 2
TAB_LABELS = ("My Library", "Favourites", "Discover online")
SOURCE_CHIPS = (("All", "all"), ("AutoEQ", "autoeq"), ("OPRA", "opra"))
KIND_CHIPS = (("All", ""), ("IEMs", "iem"), ("Headphones", "headphone"))
ROW_HEIGHT = 62
NO_SELECTION = "Select a preset to see its curve and bands."
EMPTY_TEXT = {
    MY: "Nothing saved yet. Save an EQ from the EQ editor (Tools > Save as preset...) or import a file.",
    FAVOURITES: "No favourites yet. Use the star on a preset to add it here.",
    ONLINE: "Search AutoEQ and OPRA for your headphone or IEM.",
}
ONLINE_CREDITS = ('Online presets from <a href="https://github.com/jaakkopasanen/AutoEq">AutoEQ</a> (MIT) and '
                  '<a href="https://github.com/opra-project/OPRA">OPRA</a> (CC BY-SA 4.0)')
FIT_TIP = (f"The EQ editor holds {MAX_BANDS} bands. Opening a preset with more keeps the {MAX_BANDS} strongest "
           "and says so.")


def _badge(source: str) -> str:
    return "Mine" if source == "mine" else online_presets.LABELS.get(source, source)


def _online_key(result: dict) -> str:
    return f"{result['source']}|{result['id']}|{result['label']}"


def _local_fields(p: Preset) -> tuple:
    detail = " · ".join(x for x in (p.author, p.details) if x) or "Saved by you"
    return (p.name, detail, _badge(p.source), p.favourite)


def _online_fields(r: dict) -> tuple:
    return (r["label"], " · ".join(x for x in (r.get("author"), r.get("details")) if x), _badge(r["source"]), False)


def _export_text(preset: Preset, fmt: str) -> tuple[str, str]:
    """(file name, text) of a preset as "apo", "autoeq" or "wavelet". Same naming as
    presets.Library.export_preset, which needs a preset that is already in the library; online results are not
    saved until the user asks for it, so the text is made here."""
    eq = preset.manual_eq()
    stem = export.safe_filename(preset.name)
    if fmt == "apo":
        return f"{stem}.txt", eq.to_apo_text()
    if fmt == "autoeq":
        return f"{stem}.txt", eq.to_autoeq_text()
    return f"{stem} (Wavelet).txt", export.wavelet_from_filters(eq.to_filters())


class _RowDelegate(QStyledItemDelegate):
    """One result row: the name, a grey detail line, a source badge and a star for favourites."""

    def __init__(self, parent=None):
        super().__init__(parent)
        self._title_font = style.font("body")
        self._title_font.setWeight(QFont.Weight.DemiBold)
        self._detail_font = style.font("caption")
        self._badge_font = style.font("caption")
        self._badge_font.setWeight(QFont.Weight.DemiBold)

    def sizeHint(self, option, index):  # noqa: N802 - Qt API
        return QSize(0, ROW_HEIGHT)   # the view stretches each row to its width

    def paint(self, p, option, index):  # noqa: N802 - Qt API
        title, detail, badge, starred = index.data(ROLE_FIELDS)
        selected = bool(option.state & QStyle.StateFlag.State_Selected)
        r = QRectF(option.rect).adjusted(6, 4, -6, -4)
        p.save()
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        if selected:
            p.setPen(QPen(QColor(style.ACCENT), 1.5))
            p.setBrush(QColor(style.FILL))
        else:
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(Qt.BrushStyle.NoBrush)
        p.drawRoundedRect(r, style.RADIUS["menu"], style.RADIUS["menu"])

        p.setFont(self._badge_font)
        badge_w = QFontMetrics(self._badge_font).horizontalAdvance(badge) + 16
        badge_rect = QRectF(r.right() - 12 - badge_w, r.center().y() - 10, badge_w, 20)
        colour = QColor(style.TEXT_2 if badge == "Mine" else style.ACCENT_TEXT)
        p.setPen(QPen(colour, 1))
        p.setBrush(Qt.BrushStyle.NoBrush)
        p.drawRoundedRect(badge_rect, badge_rect.height() / 2, badge_rect.height() / 2)
        p.drawText(badge_rect, Qt.AlignmentFlag.AlignCenter, badge)
        if starred:
            p.setFont(self._title_font)
            p.setPen(QColor(style.TERTIARY_TEXT))
            p.drawText(QRectF(badge_rect.left() - 22, r.top(), 18, r.height()), Qt.AlignmentFlag.AlignCenter, "★")

        text_w = r.width() - badge_w - 52
        x = r.left() + 12
        p.setFont(self._title_font)
        p.setPen(QColor(style.TEXT))
        p.drawText(QRectF(x, r.top() + 8, text_w, 20), Qt.AlignmentFlag.AlignVCenter,
                   QFontMetrics(self._title_font).elidedText(title, Qt.TextElideMode.ElideRight, int(text_w)))
        p.setFont(self._detail_font)
        p.setPen(QColor(style.TEXT_3))
        p.drawText(QRectF(x, r.top() + 30, text_w, 18), Qt.AlignmentFlag.AlignVCenter,
                   QFontMetrics(self._detail_font).elidedText(detail, Qt.TextElideMode.ElideRight, int(text_w)))
        p.restore()


class PresetWindow(QDialog):
    """The Preset library. `editor` is the EqEditor: its presets.Library is the library, and Open in editor loads
    into it. `show_editor` raises the main window's EQ editor tab."""

    presets_changed = pyqtSignal()

    def __init__(self, editor, show_editor, parent=None, send_to_dac=None):
        super().__init__(parent)
        self.editor = editor
        self._show_editor = show_editor
        self._send_to_dac = send_to_dac
        self.setWindowTitle("Preset library")
        self.setModal(False)
        self.resize(1060, 740)
        self._runner = TaskRunner(self)
        self._poll = QTimer(self)
        self._poll.setInterval(250)
        self._poll.timeout.connect(self._tick)
        self._results: list[dict] = []            # the last online search
        self._online_by_key: dict[str, dict] = {}
        self._online_query = ""                   # the last query searched online ("" = none yet)
        self._fetched: dict[str, Preset] = {}     # online presets already downloaded, by result key
        self._shown: Preset | None = None         # the preset in the right pane
        style.on_look(self, self.restyle)
        self._build()
        self._on_tab(MY)

    # ------------------------------------------------------------------ building
    def _build(self) -> None:
        outer = QVBoxLayout(self)
        outer.setContentsMargins(16, 14, 16, 12)
        outer.setSpacing(10)
        outer.addLayout(self._build_header())
        self.tabs = QTabBar()
        self.tabs.setDrawBase(False)    # Fusion draws a white base line under the tabs in dark themes
        for text in TAB_LABELS:
            self.tabs.addTab(text)
        outer.addWidget(self.tabs, 0, Qt.AlignmentFlag.AlignLeft)
        split = QSplitter(Qt.Orientation.Horizontal)
        split.setChildrenCollapsible(False)
        split.setHandleWidth(style.GAP)   # the QSS handle width is ignored by Qt
        split.addWidget(self._build_left())
        split.addWidget(self._build_right())
        split.setStretchFactor(0, 2)
        split.setStretchFactor(1, 3)
        outer.addWidget(split, stretch=1)
        self.status_lbl = label("", "caption", wrap=True)
        outer.addWidget(self.status_lbl)
        credits = label(ONLINE_CREDITS, "caption", rich=True)
        credits.setOpenExternalLinks(True)
        self.credits_lbl = credits
        outer.addWidget(credits)
        # connected last: adding tabs and filling the widgets above must not reach the handlers below
        self.tabs.currentChanged.connect(self._on_tab)

    def _build_header(self) -> QHBoxLayout:
        row = QHBoxLayout()
        row.setSpacing(8)
        col = QVBoxLayout()
        col.setSpacing(2)
        title = QLabel("Preset library")
        title.setObjectName("cardTitle")   # the title token (style.py QLabel#cardTitle)
        self.count_head = label("", "caption")
        col.addWidget(title)
        col.addWidget(self.count_head)
        row.addLayout(col, 1)
        self.import_btn = button("Import…", self.import_file, None, "Import an EQ text file or a SquigMatch library")
        self.export_btn_head = QToolButton()
        self.export_btn_head.setObjectName("tonalTool")
        self.export_btn_head.setMinimumHeight(29)
        style.pill(self.export_btn_head, 29)
        self.export_btn_head.setText("Export  ▾")
        self.export_btn_head.setCursor(Qt.CursorShape.PointingHandCursor)
        self.export_btn_head.setPopupMode(QToolButton.ToolButtonPopupMode.InstantPopup)
        menu = QMenu(self.export_btn_head)
        menu.addAction("Whole library…", lambda _c=False: self.export_library("all"))
        menu.addAction("Favourites only…", lambda _c=False: self.export_library("favourites"))
        self.export_btn_head.setMenu(menu)
        self.export_btn_head.setToolTip("Save the library (or the favourites) as a SquigMatch .json file")
        close = button("✕", self.close, "round", "Close")
        for w in (self.import_btn, self.export_btn_head, close):
            row.addWidget(w)
        return row

    def _build_left(self) -> QWidget:
        box = QWidget()
        v = QVBoxLayout(box)
        v.setContentsMargins(0, 0, 8, 0)
        v.setSpacing(10)
        row = QHBoxLayout()
        row.setSpacing(8)
        self.search = QLineEdit()
        self.search.setObjectName("search")
        self.search.setClearButtonEnabled(True)
        self.search.textChanged.connect(self._on_search_text)
        self.search.returnPressed.connect(self._on_enter)
        self.search_btn = button("Search", self.search_online, "primary", "Search AutoEQ and OPRA")
        row.addWidget(self.search, 1)
        row.addWidget(self.search_btn)
        v.addLayout(row)
        self.source_seg = Segmented([text for text, _ in SOURCE_CHIPS])
        self.source_seg.set_current(0)
        self.source_seg.clicked.connect(lambda _i: self._chips_changed())
        self.kind_seg = Segmented([text for text, _ in KIND_CHIPS])
        self.kind_seg.set_current(0)
        self.kind_seg.clicked.connect(lambda _i: self._chips_changed())
        v.addWidget(self.source_seg)
        v.addWidget(self.kind_seg)
        self.results = QListWidget()
        self.results.setItemDelegate(_RowDelegate(self.results))
        self.results.setSelectionMode(QAbstractItemView.SelectionMode.SingleSelection)
        self.results.setUniformItemSizes(True)
        # rows fit the width (the badge sits at the right edge), so never scroll sideways
        self.results.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.results.currentItemChanged.connect(lambda cur, _prev: self._on_select(cur))
        v.addWidget(self.results, 1)
        self.count_lbl = label("", "caption", wrap=True)
        v.addWidget(self.count_lbl)
        return box

    def _build_right(self) -> QWidget:
        box = QWidget()
        v = QVBoxLayout(box)
        v.setContentsMargins(8, 0, 0, 0)
        v.setSpacing(10)
        self.placeholder = label(NO_SELECTION, "caption", wrap=True)
        self.placeholder.setAlignment(Qt.AlignmentFlag.AlignCenter)
        v.addWidget(self.placeholder, 1)

        self.detail = QWidget()
        dv = QVBoxLayout(self.detail)
        dv.setContentsMargins(0, 0, 0, 0)
        dv.setSpacing(10)
        head = QHBoxLayout()
        names = QVBoxLayout()
        names.setSpacing(2)
        self.name_lbl = label("", "cardTitle", wrap=True)
        self.author_lbl = label("", "caption", wrap=True)
        names.addWidget(self.name_lbl)
        names.addWidget(self.author_lbl)
        head.addLayout(names, 1)
        self.view_seg = Segmented(["Curve", "Bands"])
        self.view_seg.setFixedWidth(170)
        self.view_seg.set_current(0)
        self.view_seg.clicked.connect(lambda i: self.views.setCurrentIndex(i))
        head.addWidget(self.view_seg, 0, Qt.AlignmentFlag.AlignTop)
        dv.addLayout(head)

        self.views = QStackedWidget()
        graph_card = Card()
        self.graph = EqGraph()   # read-only here: nothing connects to its edit signals
        graph_card.add(self.graph, stretch=1)
        self.views.addWidget(graph_card)
        self.bands_tbl = QTableWidget(0, 6)
        self.bands_tbl.setHorizontalHeaderLabels(["#", "Type", "Frequency", "Gain", "Q", "On"])
        self.bands_tbl.setEditTriggers(QAbstractItemView.EditTrigger.NoEditTriggers)
        self.bands_tbl.setSelectionMode(QAbstractItemView.SelectionMode.NoSelection)
        self.bands_tbl.verticalHeader().setVisible(False)
        self.bands_tbl.horizontalHeader().setSectionResizeMode(QHeaderView.ResizeMode.Stretch)
        self.views.addWidget(self.bands_tbl)
        dv.addWidget(self.views, 1)

        tiles = QHBoxLayout()
        tiles.setSpacing(8)
        self.tile_preamp = StatTile("Preamp")
        self.tile_filters = StatTile("Filters")
        self.tile_fits = StatTile(f"Fits {MAX_BANDS} bands")
        self.tile_source = StatTile("Source")
        for tile in (self.tile_preamp, self.tile_filters, self.tile_fits, self.tile_source):
            tiles.addWidget(tile, 1)
        dv.addLayout(tiles)
        self.online_note = label("Opening or saving an online preset also saves a copy to My Library.", "caption",
                                 wrap=True)
        dv.addWidget(self.online_note)

        secondary = QHBoxLayout()
        secondary.setSpacing(8)
        self.rename_btn = button("Rename…", self.rename)
        self.dup_btn = button("Duplicate", self.duplicate)
        self.delete_btn = button("Delete", self.delete)
        self.fav_btn = button("☆ Favourite", self.toggle_favourite)
        self.copy_btn = button("Copy as APO", self.copy_apo)
        self.export_btn = QToolButton()
        self.export_btn.setObjectName("tonalTool")
        self.export_btn.setMinimumHeight(29)
        style.pill(self.export_btn, 29)
        self.export_btn.setText("Export…  ▾")
        self.export_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.export_btn.setPopupMode(QToolButton.ToolButtonPopupMode.InstantPopup)
        menu = QMenu(self.export_btn)
        menu.addAction("Equalizer APO (.txt)…", lambda _c=False: self.export_preset("apo"))
        menu.addAction("AutoEQ text (.txt)…", lambda _c=False: self.export_preset("autoeq"))
        menu.addAction("Wavelet (.txt)…", lambda _c=False: self.export_preset("wavelet"))
        self.export_btn.setMenu(menu)
        for w in (self.rename_btn, self.dup_btn, self.delete_btn, self.fav_btn, self.copy_btn, self.export_btn):
            secondary.addWidget(w)
        secondary.addStretch(1)
        dv.addLayout(secondary)

        primary = QHBoxLayout()
        primary.setSpacing(8)
        self.open_btn = button("Open in editor", self.open_in_editor, "primary",
                               "Load these bands into the EQ editor")
        self.save_btn = button("Save to My Library", self.save_to_library, None,
                               "Keep a copy of this online preset in My Library")
        self.send_btn = button("Send to DAC…", self.send_to_dac, None,
                               "Load this preset into the EQ editor, then write it to your DAC's EQ slot from the "
                               "Device EQ tab (you see a fit preview and confirm first)")
        self.send_btn.setEnabled(False)
        for w in (self.open_btn, self.save_btn, self.send_btn):
            primary.addWidget(w)
        primary.addStretch(1)
        dv.addLayout(primary)

        self.detail.setVisible(False)
        v.addWidget(self.detail, 1)
        return box

    # ------------------------------------------------------------------ showing and the list
    def present(self) -> None:
        """Show the window (or raise it) with the library as it is now."""
        self.reload()
        self.show()
        self.raise_()
        self.activateWindow()

    def reload(self, keep=None) -> None:
        """Re-read the library and redraw the list. `keep` is the token of the row to select, if it is still there."""
        n = len(self.editor.presets.list("all"))
        self.count_head.setText(f"{n} in My Library · find more under Discover online")
        self._fill_list(keep)
        self.presets_changed.emit()

    def _on_tab(self, index: int) -> None:
        online = index == ONLINE
        self.source_seg.setVisible(online)
        self.search_btn.setVisible(online)
        self.search.setPlaceholderText("Search AutoEQ and OPRA, e.g. HD 650" if online
                                       else "Filter by name, author or details")
        self.search.clear()   # each tab starts unfiltered: an online query must not hide the library, and back
        self.reload()

    def _on_search_text(self) -> None:
        if self.tabs.currentIndex() != ONLINE:
            self._fill_list()

    def _on_enter(self) -> None:
        if self.tabs.currentIndex() == ONLINE:
            self.search_online()

    def _chips_changed(self) -> None:
        if self.tabs.currentIndex() == ONLINE and self._online_query:
            self.search_online()
        else:
            self._fill_list()

    def _rows(self) -> list[tuple[tuple, tuple]]:
        """(token, row fields) for the visible list."""
        if self.tabs.currentIndex() == ONLINE:
            return [(("online", _online_key(r)), _online_fields(r)) for r in self._results]
        kind = KIND_CHIPS[self.kind_seg.current()][1]
        which = "favourites" if self.tabs.currentIndex() == FAVOURITES else "all"
        found = [p for p in self.editor.presets.list(which, self.search.text()) if not kind or p.kind == kind]
        return [(("local", p.id), _local_fields(p)) for p in found]

    def _fill_list(self, keep=None) -> None:
        keep = keep or self._token()
        self.results.clear()     # selects nothing: the handler below shows the placeholder
        rows = self._rows()
        for token, fields in rows:
            item = QListWidgetItem()
            item.setData(ROLE_FIELDS, fields)
            item.setData(ROLE_TOKEN, token)
            self.results.addItem(item)
        row = next((i for i, (token, _f) in enumerate(rows) if token == keep), 0 if rows else -1)
        self.results.setCurrentRow(row)
        if row < 0:
            self._on_select(None)
        if not rows:
            self.count_lbl.setText(self._empty_text())
        elif self.tabs.currentIndex() == ONLINE:
            self.count_lbl.setText(f"{len(rows):,} results")
        else:
            self.count_lbl.setText(f"{len(rows):,} shown")

    def _empty_text(self) -> str:
        if self.tabs.currentIndex() == ONLINE:
            return "No results for that search." if self._online_query else EMPTY_TEXT[ONLINE]
        if self.search.text().strip():
            return "No presets match the filter."
        return EMPTY_TEXT[self.tabs.currentIndex()]

    def _token(self):
        item = self.results.currentItem()
        return item.data(ROLE_TOKEN) if item is not None else None

    def _local_id(self) -> str | None:
        token = self._token()
        return token[1] if token is not None and token[0] == "local" else None

    def _on_select(self, item) -> None:
        if item is None:
            self._show(None)
            return
        kind, value = item.data(ROLE_TOKEN)
        if kind == "local":
            try:
                self._show(self.editor.presets.get(value))
            except ValueError:          # deleted in the meantime
                self._show(None)
            return
        if value in self._fetched:
            self._show(self._fetched[value])
            return
        result = self._online_by_key.get(value)
        if result is None:   # a result from the previous search, selected while the list is being refilled
            self._show(None)
            return
        self._show(None, f"Downloading {result['label']}…")
        self._run("detail", lambda _report, _stop: online_presets.fetch(result),
                  lambda preset: self._fetch_done(value, preset))

    def _fetch_done(self, key: str, preset: Preset) -> None:
        self._fetched[key] = preset
        if self._token() == ("online", key):
            self._show(preset)

    def _show(self, preset: Preset | None, note: str = NO_SELECTION) -> None:
        self._shown = preset
        self.placeholder.setText(note)
        self.placeholder.setVisible(preset is None)
        self.detail.setVisible(preset is not None)
        if preset is not None:
            self._fill_detail(preset)
        self._sync_buttons()

    def restyle(self) -> None:
        """The look changed: the numbers coloured by meaning (Fits) take the new theme's colours; the list and the
        graph restyle on their own."""
        refresh_links(self.credits_lbl)
        if self._shown is not None:
            self._fill_detail(self._shown)

    def _fill_detail(self, preset: Preset) -> None:
        eq = preset.manual_eq()
        self.name_lbl.setText(preset.name)
        self.author_lbl.setText(" · ".join(x for x in (preset.author, preset.details) if x) or "In My Library")
        self.graph.redraw(eq, -1, None)
        self.bands_tbl.setRowCount(len(eq.bands))
        for r, b in enumerate(eq.bands):
            cells = (str(r + 1), b.type, f"{b.fc:.0f} Hz", f"{b.gain:+.2f} dB", f"{b.q:.2f}",
                     "on" if b.enabled else "off")
            for c, text in enumerate(cells):
                self.bands_tbl.setItem(r, c, QTableWidgetItem(text))
        stats = self.editor.presets.stats(preset, MAX_BANDS)
        self.tile_preamp.set(f"{stats['preamp']:.1f} dB")
        self.tile_filters.set(str(stats["filters"]))
        fits = stats["fits"]
        self.tile_fits.set("Yes" if fits else "No", style.ACCENT_TEXT if fits else style.ERROR_TEXT,
                           FIT_TIP if fits else f"This preset has {len(eq.bands)} bands. {FIT_TIP}")
        self.tile_source.set(stats["source_label"])
        self.online_note.setVisible(self._local_id() is None)

    def _sync_buttons(self) -> None:
        preset = self._shown
        have = preset is not None
        local = self._local_id() is not None
        self.open_btn.setEnabled(have)
        self.send_btn.setEnabled(have and self._send_to_dac is not None)
        self.save_btn.setVisible(not local)
        self.save_btn.setEnabled(have and not local)
        for w in (self.rename_btn, self.dup_btn, self.delete_btn, self.fav_btn):
            w.setEnabled(have and local)
        self.fav_btn.setText("★ Favourite" if have and preset.favourite else "☆ Favourite")
        self.copy_btn.setEnabled(have)
        self.export_btn.setEnabled(have)

    # ------------------------------------------------------------------ background work
    def _run(self, channel: str, fn, on_done) -> None:
        self._runner.start(channel, fn, on_done, self._failed)
        self._poll.start()

    def _tick(self) -> None:
        if self._runner.is_running("search") or self._runner.is_running("detail"):
            text = online_presets.progress()
            if text:
                self._say(text)
        else:
            self._poll.stop()

    def _failed(self, message: str) -> None:
        text = message.removeprefix("OnlineError: ")
        self._say(text, error=True)
        QMessageBox.warning(self, "Preset library", plain(text))

    def _say(self, text: str, error: bool = False) -> None:
        self.status_lbl.setText(text)
        self.status_lbl.setObjectName("danger" if error else "caption")
        repolish(self.status_lbl)

    def search_online(self) -> None:
        query = self.search.text().strip()
        if not query:
            self._say("Type a name to search, e.g. HD 650.")
            return
        self._online_query = query
        source = SOURCE_CHIPS[self.source_seg.current()][1]
        kind = KIND_CHIPS[self.kind_seg.current()][1] or None
        self._say("Searching…")
        self._run("search", lambda _report, _stop: online_presets.search(query, source=source, kind=kind),
                  self._search_done)

    def _search_done(self, results: list[dict]) -> None:
        self._results = results
        self._online_by_key = {_online_key(r): r for r in results}
        self._fill_list()
        self._say("")   # the count label already shows how many results there are

    # ------------------------------------------------------------------ actions
    def open_in_editor(self, show: bool = True) -> bool:
        preset = self._shown
        if preset is None:
            return False
        if self._local_id() is None:
            try:
                self.editor.presets.save_copy(preset)
            except OSError as e:
                self._failed(str(e))
                return False
            self.reload()
        self.editor.load_preset(preset)    # one undo step in the editor
        if show:
            self._show_editor()
        return True

    def send_to_dac(self) -> None:
        if self._send_to_dac is not None and self.open_in_editor(show=False):
            self._send_to_dac()

    def save_to_library(self) -> None:
        preset = self._shown
        if preset is None or self._local_id() is not None:
            return
        try:
            copy = self.editor.presets.save_copy(preset)
        except OSError as e:
            self._failed(str(e))
            return
        self.reload()
        self._say(f"Saved “{copy.name}” to My Library.")

    def rename(self) -> None:
        pid, preset = self._local_id(), self._shown
        if pid is None or preset is None:
            return
        name, ok = QInputDialog.getText(self, "Rename preset", "New name:", text=preset.name)
        if not ok:
            return
        try:
            self.editor.presets.rename(pid, name)
        except ValueError as e:
            self._failed(str(e))
            return
        self.reload()

    def duplicate(self) -> None:
        pid = self._local_id()
        if pid is None:
            return
        copy = self.editor.presets.duplicate(pid)
        self.reload(("local", copy.id))

    def delete(self) -> None:
        pid, preset = self._local_id(), self._shown
        if pid is None or preset is None:
            return
        answer = QMessageBox.question(
            self, "Delete preset", plain(f"Delete “{preset.name}” from My Library? This cannot be undone."),
            QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No, QMessageBox.StandardButton.No)
        if answer != QMessageBox.StandardButton.Yes:
            return
        self.editor.presets.delete(pid)
        self.reload()

    def toggle_favourite(self) -> None:
        pid, preset = self._local_id(), self._shown
        if pid is None or preset is None:
            return
        self.editor.presets.set_favourite(pid, not preset.favourite)
        self.reload()

    def copy_apo(self) -> None:
        if self._shown is None:
            return
        QGuiApplication.clipboard().setText(_export_text(self._shown, "apo")[1])
        self._say("Equalizer APO text copied to the clipboard.")

    def export_preset(self, fmt: str) -> None:
        if self._shown is None:
            return
        name, text = _export_text(self._shown, fmt)
        path, _ = QFileDialog.getSaveFileName(self, "Export preset", name, "Text (*.txt)")
        if path:
            self._write(path, text, f"Saved {path}")

    def export_library(self, which: str) -> None:
        name, text = self.editor.presets.export_library(which)
        path, _ = QFileDialog.getSaveFileName(self, "Export presets", name, "SquigMatch presets (*.json)")
        if path:
            self._write(path, text, f"Exported to {path}")

    def _write(self, path: str, text: str, done: str) -> None:
        try:
            Path(path).write_text(text, encoding="utf-8")
        except OSError as e:
            self._failed(f"Could not save the file ({e.strerror or e}).")
            return
        self._say(done)

    def import_file(self) -> None:
        path, _ = QFileDialog.getOpenFileName(self, "Import presets", "",
                                              "Presets (*.txt *.json);;All files (*)")
        if not path:
            return
        file = Path(path)
        try:
            text = file.read_text(encoding="utf-8-sig", errors="replace")
        except OSError as e:
            self._failed(f"Could not read the file ({e.strerror or e}).")
            return
        select = None
        try:
            if file.suffix.lower() == ".json":
                r = self.editor.presets.import_library(text)
                msg = f"Imported {r['added']} preset(s); {r['skipped']} were already in My Library."
                warnings = r["warnings"]
            elif file.suffix.lower() == ".txt":
                preset, warnings = self.editor.presets.import_text(file.stem, text)
                msg = f"Imported “{preset.name}” into My Library."
                select = ("local", preset.id)
            else:
                self._failed("Choose a .txt file (Equalizer APO or AutoEQ) or a .json SquigMatch library.")
                return
        except ValueError as e:
            self._failed(str(e))
            return
        self.tabs.setCurrentIndex(MY)
        self.reload(select)
        self._say(msg + (f" {warnings[0]}" if warnings else ""))

    # ------------------------------------------------------------------ window
    def showEvent(self, event):  # noqa: N802 - Qt API
        super().showEvent(event)
        style.dark_title_bar(self)

    def shutdown(self) -> None:
        """Wait (briefly) for background downloads; called when the main window closes."""
        self._runner.shutdown(timeout_ms=16000)
