"""SquigMatch for Android: pick a source and a target, fit an EQ, save it for Wavelet, Poweramp or a device app.

A single scrolling page in the order you use it: what you have, what you want, the fit, the graph, export.
All the work is done by session.Session (shared engine, no interface code); this file only lays out widgets
and runs slow calls on a worker thread so the screen never freezes.
"""
from __future__ import annotations

import asyncio
import functools
import os
import threading
import traceback

import toga
from toga.constants import COLUMN
from toga.style import Pack

from . import m3
from . import theme as t

SIDES = ("source", "target")
PLACEHOLDER = "—"
KINDS = ("IEMs", "Headphones")


def _use_app_storage(app):
    """On a phone, keep caches and lists in the app's private storage (must run before squigmatch.squig loads)."""
    if "SQUIGMATCH_HOME" not in os.environ and toga.platform.current_platform == "android":
        os.environ["SQUIGMATCH_HOME"] = str(app.paths.data / "squigmatch")


class SquigMatchMobile(toga.App):
    def startup(self):
        _use_app_storage(self)
        from squigmatch import devices, library, squig

        from . import session as sm

        self.sm, self.squig = sm, squig
        self.library = library.Library(squig.CONFIG_DIR / "library.json")
        self.device_list = devices.load_devices()
        self.sessions = {kind: sm.Session(kind, self.library, self.device_list) for kind in squig.KINDS}
        self.kind = squig.KIND_IEM
        self._quiet = 0                          # >0 while the code itself changes widgets
        self._search_seq = {s: 0 for s in SIDES}
        self._load_seq = {s: 0 for s in SIDES}
        self._index_tasks = {}
        self._stop = None
        self._hits = {s: [] for s in SIDES}
        self._quick = {s: [] for s in SIDES}

        # ---- header: title, IEMs / Headphones, status
        header = m3.column(m3.text("SquigMatch", t.DISPLAY, bold=True),
                           m3.text("Make one sound like another", t.BODY, t.ON_SURFACE_VARIANT),
                           gap=2, margin=(18, 22, 8, 22))
        self.kind_box, self.kind_btns = m3.group(KINDS, self.on_kind_index, selected=0, height=48)
        self.kind_box.style.margin = (4, 16, 8, 16)
        self.status = m3.text("", t.BODY, t.ON_SECONDARY_CONTAINER)
        status_wrap = m3.tonal(self.status, tone=t.SECONDARY_CONTAINER, pad=(12, 18, 12, 18), margin=(4, 12, 6, 12))

        self.w = {side: self._side_widgets(side) for side in SIDES}
        swap = m3.button("⇅", self.on_swap, "tertiary", height=56, width=72, font_size=t.HEADLINE)
        swap_row = m3.row(m3.spacer(), swap, m3.spacer(), margin=(2, 0))

        # ---- fit
        self.bands = m3.field(toga.NumberInput(min=1, max=sm.MAX_BANDS, step=1, value=10, on_change=self.on_bands,
                                               style=Pack(width=96)))
        half = len(sm.BAND_PRESETS) // 2
        top_row, top_btns = m3.group([str(n) for n in sm.BAND_PRESETS[:half]],
                                     lambda i: self.on_preset(sm.BAND_PRESETS[i], None), height=44)
        low_row, low_btns = m3.group([str(n) for n in sm.BAND_PRESETS[half:]],
                                     lambda i: self.on_preset(sm.BAND_PRESETS[half + i], None), height=44)
        self.preset_btns = top_btns + low_btns
        self.placebo = m3.text("", t.LABEL, t.TERTIARY)
        self.device = m3.field(toga.Selection(items=[d.name for d in self.device_list], on_change=self.on_settings,
                                              style=Pack(flex=1)))
        self.shelves = m3.switch(toga.Switch("Shelf filters", value=True, on_change=self.on_settings))
        self.max_out = m3.switch(toga.Switch("Max out", value=False, on_change=self.on_settings))
        max_out_hint = m3.text("Follow the target as closely as the device\nallows: full range, most gain and Q.",
                               t.LABEL, t.ON_SURFACE_VARIANT)
        self.pref = {}
        prefs_grid = []
        for key, label, step, lo, hi in (("tilt", "Tilt dB/oct", 0.1, -2, 2), ("bass", "Bass dB", 0.5, -12, 12),
                                         ("treble", "Treble dB", 0.5, -12, 12), ("eargain", "Ear gain dB", 0.5, -10, 10)):
            self.pref[key] = m3.field(toga.NumberInput(step=step, min=lo, max=hi, value=0, on_change=self.on_prefs,
                                                       style=Pack(flex=1)))
            prefs_grid.append(m3.column(m3.text(label, t.LABEL, t.ON_SURFACE_VARIANT), self.pref[key], gap=4,
                                        flex=1))
        self.layer = m3.switch(toga.Switch("Add as separate filters", value=True, on_change=self.on_prefs))
        self.fit_btn = m3.button("Fit EQ", self.on_fit, "filled", height=56, flex=1, font_weight="bold")
        self.stop_btn = m3.button("Stop", self.on_stop, "danger", height=56, width=96)
        m3.set_enabled(self.stop_btn, False)
        self.progress = m3.progress(toga.ProgressBar(max=100, value=0))
        fit = m3.card(
            m3.text("Fit EQ", t.HEADLINE, bold=True),
            m3.row(m3.text("Bands", t.BODY, t.ON_SURFACE_VARIANT, flex=1), self.bands),
            top_row, low_row, self.placebo,
            m3.text("Device", t.LABEL, t.ON_SURFACE_VARIANT), self.device,
            self.shelves, m3.column(self.max_out, max_out_hint, gap=2),
            m3.text("Your preferences", t.TITLE, bold=True, margin_top=6),
            m3.row(prefs_grid[0], prefs_grid[1], gap=10, align="end"),
            m3.row(prefs_grid[2], prefs_grid[3], gap=10, align="end"),
            self.layer,
            m3.row(self.fit_btn, self.stop_btn, gap=8, margin_top=6), self.progress)

        # ---- graph and results
        self.canvas = toga.Canvas(style=Pack(height=320, flex=1), on_resize=self.on_canvas_resize)
        graph_box = m3.tonal(self.canvas, tone=t.SURFACE_CONTAINER, pad=(6, 4, 6, 4))
        legend = m3.row(*[m3.row(m3.text("●", t.LABEL, colour), m3.text(name, t.LABEL, t.ON_SURFACE_VARIANT), gap=4)
                          for name, colour in (("Target", t.TARGET), ("Source", t.SOURCE), ("Source + EQ", t.POST),
                                               ("EQ", t.EQ))], gap=12)
        self.tiles = {}
        tile_boxes = []
        for key, label in (("after", "Error up to 8 kHz, before → after"),):
            value = m3.text("–", t.HEADLINE, t.ON_SURFACE, bold=True)
            self.tiles[key] = value
            tile_boxes.append(m3.tonal(value, m3.text(label, t.LABEL, t.ON_SURFACE_VARIANT), tone=t.SURFACE_HIGH,
                                       pad=(12, 14, 12, 14), gap=2, flex=1))
        self.summary = m3.text("", t.BODY, t.ON_SURFACE_VARIANT)
        self.filters_lbl = toga.Label("", style=Pack(font_family="monospace", font_size=10, color=t.ON_SURFACE))
        self.filters_box = m3.tonal(self.filters_lbl, tone=t.SURFACE_HIGH, pad=(12, 14, 12, 14))
        graph = m3.card(m3.text("Result", t.HEADLINE, bold=True), graph_box, legend,
                        m3.row(*tile_boxes, gap=10), self.summary, self.filters_box, tone=t.SURFACE_LOW)

        # ---- export
        self.fmt = m3.field(toga.Selection(items=[label for label, _suffix in sm.FORMATS.values()]))
        export = m3.card(
            m3.text("Save the EQ", t.HEADLINE, bold=True), self.fmt,
            m3.row(m3.button("Save…", self.on_save, "filled", flex=1),
                   m3.button("Share", self.on_share, "tonal", flex=1),
                   m3.button("Copy", self.on_copy, "tonal", flex=1)),
            m3.text("Then import the file in Wavelet, Poweramp\nor your device's EQ app.", t.LABEL, t.ON_SURFACE_VARIANT))

        content = toga.Box(children=[header, self.kind_box, status_wrap, self.w["source"]["card"], swap_row,
                                     self.w["target"]["card"], fit, graph, export],
                           style=Pack(direction=COLUMN, margin_bottom=32, background_color=t.BACKGROUND))
        self.main_window = toga.MainWindow(title="SquigMatch")
        self.main_window.content = toga.ScrollContainer(content=content, horizontal=False,
                                                        style=Pack(background_color=t.BACKGROUND))
        self.main_window.show()
        m3.window(self)
        self.refresh_all()
        self.ensure_index()

    # ------------------------------------------------------------------ building
    def _side_widgets(self, side):
        w = {}
        colour = t.SIDE_COLOUR[side]
        w["quick"] = m3.field(toga.Selection(items=[PLACEHOLDER], on_change=functools.partial(self.on_quick, side)))
        w["search"] = m3.field(toga.TextInput(placeholder="Search: model, brand or reviewer",
                                              on_change=functools.partial(self.on_search_text, side)))
        w["results"] = m3.field(toga.Selection(items=[PLACEHOLDER], on_change=functools.partial(self.on_pick, side)))
        w["variant"] = m3.field(toga.Selection(items=[PLACEHOLDER], on_change=functools.partial(self.on_variant, side),
                                               enabled=False))
        w["every"] = m3.switch(toga.Switch("Every reviewer (median)", on_change=functools.partial(self.on_every, side)))
        w["fav"] = m3.button("☆ Favourite", functools.partial(self.on_list, side, "favourites"), "surface", flex=1)
        w["mine"] = m3.button("+ Mine", functools.partial(self.on_list, side, "owned"), "surface", flex=1)
        w["info"] = m3.text("", t.BODY, colour)
        title = m3.row(m3.text("●", t.TITLE, colour), m3.text("What you have" if side == "source" else "What you want",
                                                              t.HEADLINE, bold=True),
                       m3.text(side.title(), t.LABEL, colour), gap=8)
        w["card"] = m3.card(title, w["info"], w["quick"], w["search"], w["results"],
                            m3.column(m3.text("Variant", t.LABEL, t.ON_SURFACE_VARIANT), w["variant"], gap=4),
                            w["every"], m3.row(w["fav"], w["mine"]))
        return w

    @property
    def session(self):
        return self.sessions[self.kind]

    def say(self, text):
        self.status.text = text

    async def run(self, fn, *args):
        """Run a blocking call on a worker thread."""
        return await asyncio.get_running_loop().run_in_executor(None, functools.partial(fn, *args))

    async def show_error(self, title, err):
        traceback.print_exception(type(err), err, err.__traceback__)
        self.say(f"{title}: {err}")
        await self.main_window.dialog(toga.ErrorDialog(title, f"{type(err).__name__}: {err}"))

    def _set_items(self, sel, items, value=None):
        self._quiet += 1
        try:
            sel.items = items or [PLACEHOLDER]
            if value is not None and value in (items or []):
                sel.value = value
        finally:
            self._quiet -= 1

    # ------------------------------------------------------------------ index
    def ensure_index(self):
        if not self.session.index and self.kind not in self._index_tasks:
            self._index_tasks[self.kind] = self.loop.create_task(self.load_index(self.kind))

    async def load_index(self, kind, force=False):
        s = self.sessions[kind]
        loop = asyncio.get_running_loop()

        def progress(msg):
            if kind == self.kind:
                loop.call_soon_threadsafe(self.say, msg)

        self.say(f"Loading the squig.link {s.noun_plural} index (the first time takes about a minute)…")
        try:
            await self.run(s.load_index, force, progress)
            if kind == self.kind:
                self.say(f"{len(s.index):,} {s.noun_plural} ready. Search for one below.")
                for side in SIDES:
                    if self.w[side]["search"].value.strip():
                        await self._search(side, self._search_seq[side])
        except Exception as e:  # noqa: BLE001 - no network, etc.
            if kind == self.kind:
                await self.show_error("Could not load the index", e)
        finally:
            self._index_tasks.pop(kind, None)

    # ------------------------------------------------------------------ choosing IEMs
    def on_search_text(self, side, widget):
        if self._quiet:
            return
        self._search_seq[side] += 1
        self.loop.create_task(self._search(side, self._search_seq[side], delay=0.35))

    async def _search(self, side, seq, delay=0.0):
        if delay:
            await asyncio.sleep(delay)  # wait until the typing pauses
        if seq != self._search_seq[side]:
            return
        text = self.w[side]["search"].value
        hits = await self.run(self.session.search, text) if self.session.index else []
        if seq != self._search_seq[side]:
            return
        self._hits[side] = hits
        if hits:
            items = [f"Pick one of {len(hits)}{'+' if len(hits) >= 40 else ''} matches…"] + [h["label"] for h in hits]
        elif not self.session.index:
            items = ["Index still loading…"]
        else:
            items = ["No matches" if len(text.strip()) >= 2 else PLACEHOLDER]
        self._set_items(self.w[side]["results"], items)

    def on_pick(self, side, widget):
        if self._quiet:
            return
        hit = next((h for h in self._hits[side] if h["label"] == widget.value), None)
        if hit is not None:
            from . import share
            share.hide_keyboard(self)  # Android brings the keyboard back for the search box otherwise
            self.loop.create_task(self.load(side, hit, 0))

    def on_variant(self, side, widget):
        if self._quiet:
            return
        s = self.session.sides[side]
        if s.entry is None:
            return
        names = [v["name"] for v in s.entry["variants"]]
        if widget.value in names:
            self.loop.create_task(self.load(side, s.entry, names.index(widget.value)))

    def on_every(self, side, widget):
        if self._quiet:
            return
        s = self.session.sides[side]
        if s.entry is not None:
            self.loop.create_task(self.load(side, s.entry, s.variant))

    def on_quick(self, side, widget):
        if self._quiet:
            return
        pick = next((it for label, it in self._quick[side] if label == widget.value), None)
        if pick is None:
            return
        if pick.is_local:
            self.say("Local measurement files can only be used in the PC app.")
            return
        entry, vi = self.session.entry_for_item(pick)
        self._quiet += 1
        try:
            self.w[side]["search"].value = entry["model"]
        finally:
            self._quiet -= 1
        self.loop.create_task(self.load(side, entry, vi))

    async def load(self, side, entry, variant_index):
        session = self.session
        every = bool(self.w[side]["every"].value)
        self._load_seq[side] += 1
        seq = self._load_seq[side]
        what = "every reviewer's measurement of " if every else ""
        self.say(f"Downloading {what}{entry['model']}…")
        try:
            ms, skipped = await self.run(session.download, entry, variant_index, every)
        except Exception as e:  # noqa: BLE001
            if seq == self._load_seq[side]:
                await self.show_error("Download failed", e)
            return
        if seq != self._load_seq[side] or session is not self.session:
            return  # the user picked something else meanwhile
        cleared = session.set_side(side, entry, variant_index, every, ms, skipped)
        self.say(f"{side.title()} loaded." + ("\nThe previous EQ was for another pair: fit again." if cleared else ""))
        self.refresh_side(side)
        self.refresh_result()

    def on_swap(self, widget):
        cleared = self.session.swap()
        for side in SIDES:
            self._load_seq[side] += 1
        self.say("Swapped." + ("\nThe previous EQ was for the other direction: fit again." if cleared else ""))
        self.refresh_all()

    def on_list(self, side, name, widget):
        now = self.session.toggle_list(side, name)
        if now is None:
            self.say(f"Load a {side} {self.session.noun} first.")
            return
        title = "Favourites" if name == "favourites" else f"My {self.session.noun_plural}"
        self.say(f"{'Added to' if now else 'Removed from'} {title}: {self.session.describe(side)}")
        self.refresh_lists()

    # ------------------------------------------------------------------ settings
    def on_kind_index(self, index):
        self.set_kind(KINDS[index])

    def set_kind(self, name):
        """Switch between the IEM and headphone databases ("IEMs" / "Headphones")."""
        m3.select(self.kind_btns, KINDS.index(name))
        kind = self.squig.KIND_HEADPHONE if name == "Headphones" else self.squig.KIND_IEM
        if kind == self.kind:
            return
        self.kind = kind
        self.refresh_all()
        self.ensure_index()
        if self.session.index:
            self.say(f"{len(self.session.index):,} {self.session.noun_plural} ready.")

    def on_bands(self, widget):
        n = int(widget.value or 1)
        self.session.n_bands = n
        self.placebo.text = self.sm.placebo_line(n, self.session.noun)
        self.fit_btn.text = "Fit EQ · placebo strength" if n > 30 else "Fit EQ"
        presets = self.sm.BAND_PRESETS
        m3.select(self.preset_btns, presets.index(n) if n in presets else None)

    def on_preset(self, n, widget):
        self.bands.value = n

    def on_settings(self, widget):
        if self._quiet:
            return
        s = self.session
        s.device = next((d for d in self.device_list if d.name == self.device.value), self.device_list[0])
        s.use_shelves = bool(self.shelves.value)
        s.max_out = bool(self.max_out.value)
        self.refresh_result()

    def on_prefs(self, widget):
        if self._quiet:
            return
        from squigmatch import prefs
        v = {k: float(w.value or 0) for k, w in self.pref.items()}
        s = self.session
        s.prefs = prefs.Preferences(v["tilt"], v["bass"], v["treble"], v["eargain"])
        s.layer_prefs = bool(self.layer.value)
        self.refresh_result()

    # ------------------------------------------------------------------ fitting
    async def on_fit(self, widget):
        s = self.session
        self.on_settings(None)
        self.on_prefs(None)
        s.n_bands = int(self.bands.value or 10)
        try:
            job = s.prepare_fit()
        except self.sm.NotReady as e:
            self.say(str(e))
            await self.main_window.dialog(toga.InfoDialog("Not ready yet", str(e)))
            return
        loop = asyncio.get_running_loop()
        stop = threading.Event()
        self._stop = stop
        n_total = job["cfg"].n_bands

        def progress(info):
            def show():
                self.progress.value = min(100, int(100 * info["bands"] / max(n_total, 1)))
                self.say(f"Fitting: {info['stage']}, error {info['rmse']:.2f} dB ({info['elapsed']:.1f} s)")
            loop.call_soon_threadsafe(show)

        m3.set_enabled(self.fit_btn, False)
        m3.set_enabled(self.stop_btn, True)
        self.progress.value = 0
        try:
            res = await self.run(s.run_fit, job, progress, stop.is_set)
        except Exception as e:  # noqa: BLE001
            await self.show_error("Fit failed", e)
            return
        finally:
            m3.set_enabled(self.fit_btn, True)
            m3.set_enabled(self.stop_btn, False)
            self._stop = None
        if not s.apply_fit(job, res):
            self.progress.value = 0
            self.say("Fit discarded: the source or target\nchanged while it ran. Fit again.")
            return
        self.progress.value = 100
        state = "Stopped early (kept the best so far)" if res.stopped else "Done"
        extra = f", {res.dropped_bands} under 0.1 dB dropped" if res.dropped_bands else ""
        self.say(f"{state}: {len(res.filters)} filters in {res.seconds:.1f} s{extra}.")
        if s is self.session:
            self.refresh_result()

    def on_stop(self, widget):
        if self._stop is not None:
            self._stop.set()
            self.say("Stopping…")

    # ------------------------------------------------------------------ export
    def _export(self):
        labels = [label for label, _suffix in self.sm.FORMATS.values()]
        fmt = list(self.sm.FORMATS)[labels.index(self.fmt.value)] if self.fmt.value in labels else "wavelet"
        return self.session.export(fmt)

    async def _with_export(self, action):
        try:
            name, text = self._export()
        except self.sm.NotReady as e:
            self.say(str(e))
            await self.main_window.dialog(toga.InfoDialog("Nothing to save yet", str(e)))
            return
        try:
            await action(name, text)
        except Exception as e:  # noqa: BLE001
            await self.show_error("Could not export", e)

    async def on_save(self, widget):
        from . import share

        async def save(name, text):
            where = await share.save_text(self, name, text)
            self.say(f"Saved {where}." if where else "Not saved.")
        await self._with_export(save)

    async def on_share(self, widget):
        from . import share

        async def send(name, text):
            if not share.share_text(self, name, text):
                self.say("Sharing works on Android; use Save here.")
        await self._with_export(send)

    async def on_copy(self, widget):
        from . import share

        async def copy(name, text):
            ok = share.copy_text(self, name, text)
            self.say(f"Copied {name} to the clipboard." if ok else "Copy works on Android; use Save here.")
        await self._with_export(copy)

    # ------------------------------------------------------------------ showing the state
    def refresh_all(self):
        s = self.session
        self._quiet += 1
        try:
            for side in SIDES:
                self.w[side]["search"].value = ""
                self._hits[side] = []
                self._set_items(self.w[side]["results"], [PLACEHOLDER])
                self.w[side]["search"].placeholder = f"Search {side} {s.noun_plural}: model, brand or reviewer"
            self.bands.value = s.n_bands
            self.device.value = s.device.name
            self.shelves.value = s.use_shelves
            self.max_out.value = s.max_out
            for key, val in (("tilt", s.prefs.tilt_db_oct), ("bass", s.prefs.bass_db),
                             ("treble", s.prefs.treble_db), ("eargain", s.prefs.eargain_db)):
                self.pref[key].value = val
            self.layer.value = s.layer_prefs
        finally:
            self._quiet -= 1
        self.on_bands(self.bands)
        for side in SIDES:
            self.refresh_side(side)
        self.refresh_lists()
        self.refresh_result()

    def refresh_side(self, side):
        s = self.session.sides[side]
        w = self.w[side]
        names = [v["name"] for v in s.entry["variants"]] if s.entry else []
        self._set_items(w["variant"], names, names[s.variant] if names else None)
        w["variant"].enabled = len(names) > 1
        self._quiet += 1
        try:
            w["every"].value = s.every_reviewer
        finally:
            self._quiet -= 1
        w["info"].text = self.session.describe(side).replace(" by ", "\nby ", 1)  # labels don't wrap on Android
        self.refresh_list_buttons()

    def refresh_lists(self):
        items = self.session.saved_items()
        for side in SIDES:
            order = items if side == "source" else sorted(items, key=lambda t: t[0] != "Favourites")
            self._quick[side] = [(f"{'★' if title == 'Favourites' else '✓'} {it.display()}", it) for title, it in order]
            head = f"Quick pick: My {self.session.noun_plural} & Favourites" if order else \
                f"Quick pick (use ☆ or + Mine to save {self.session.noun_plural} here)"
            self._set_items(self.w[side]["quick"], [head] + [label for label, _it in self._quick[side]])
        self.refresh_list_buttons()

    def refresh_list_buttons(self):
        for side in SIDES:
            fav = self.session.in_list(side, "favourites")
            mine = self.session.in_list(side, "owned")
            self.w[side]["fav"].text = "★ Favourite" if fav else "☆ Favourite"
            self.w[side]["mine"].text = "✓ Mine" if mine else "+ Mine"
            m3.paint(self.w[side]["fav"], "tertiary" if fav else "surface")
            m3.paint(self.w[side]["mine"], "tonal" if mine else "surface")

    def refresh_result(self):
        s = self.session
        c = s.curves()
        warn = c.get("warn", "")
        self.summary.text = s.summary_text() + (f"\n⚠ {warn}" if warn else "")
        self.filters_lbl.text = s.filter_lines()
        self.filters_box.style.visibility = "visible" if c.get("filters") else "hidden"
        self.filters_box.style.display = "pack" if c.get("filters") else "none"
        if "err" in c and c.get("filters"):
            after = c["error_after"]
            self.tiles["after"].text = f"{c['error_before']:.2f} → {after:.2f} dB"
            self.tiles["after"].style.color = t.POST if after < 1 else t.TARGET
        elif "err" in c:
            self.tiles["after"].text = f"{c['error_before']:.2f} dB"
            self.tiles["after"].style.color = t.ON_SURFACE
        else:
            self.tiles["after"].text = "–"
            self.tiles["after"].style.color = t.ON_SURFACE

        self._last_curves = c
        self.draw_graph()

    def on_canvas_resize(self, widget, width, height, **kw):
        # The backend reports the canvas size in the same units drawing uses (it scales to screen pixels itself)
        self._canvas_size = (width, height)
        self.draw_graph()

    def draw_graph(self, size=None):
        from . import plot
        c = getattr(self, "_last_curves", None)
        width, height = size or getattr(self, "_canvas_size", (0, 0))
        if c is None or width < 50 or height < 50:
            return
        return plot.draw(self.canvas, c, width, height)


def main():
    return SquigMatchMobile(formal_name="SquigMatch", app_id="app.squigmatch.squigmatch_mobile")
