"""What the phone app is doing, with no interface code: picking IEMs, fitting, and building export files.

The Toga interface (app.py) only displays this and forwards taps to it, so everything here runs and is tested
on a PC (tests/test_mobile.py). Slow calls (index, download, fit) are plain blocking functions; the interface
runs them on a worker thread.
"""
from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field, replace

import numpy as np

from squigmatch import __version__, devices, dsp, export, library, measurements, optimizer, prefs, rigs, squig
from squigmatch.dsp import FREQ_GRID

SIDES = ("source", "target")
TRUSTED_MAX_HZ = 8000.0
MAX_BANDS = 100
BAND_PRESETS = (5, 8, 10, 15, 20, 30, 50, 100)
NOUNS = {squig.KIND_IEM: ("IEM", "IEMs"), squig.KIND_HEADPHONE: ("headphone", "headphones")}

# id -> (menu label, file-name suffix)
FORMATS = {
    "wavelet": ("Wavelet (GraphicEQ)", "Wavelet"),
    "wavelet-clone": ("Wavelet, smoothed clone", "Wavelet clone"),
    "apo": ("ParametricEQ: Poweramp, Equalizer APO, Peace", ""),
    "device": ("Device PEQ table (Qudelix, dongle apps)", "device"),
}

PLACEBO_LINES = [
    (80, "🧪🧪🧪 Maximum placebo: {n} bands. Audiophile-grade confidence, homeopathic-grade effect."),
    (50, "🧪🧪 Extra-strength placebo: each band now corrects about a tenth of an octave of microphone noise."),
    (optimizer.PLACEBO_BANDS, "🧪 Placebo mode: past 30 bands you're EQing the measurement rig, not the {noun}."),
]


def placebo_line(n: int, noun: str) -> str:
    return next((t for lim, t in PLACEBO_LINES if n > lim), "").format(n=n, noun=noun)


@dataclass
class Side:
    entry: dict | None = None
    variant: int = 0
    every_reviewer: bool = False
    measurements: list = field(default_factory=list)
    summary: measurements.StackSummary | None = None
    skipped: int = 0  # reviewers whose files couldn't be downloaded when stacking


class NotReady(Exception):
    """The user has to do something first; the message says what."""


class Session:
    """One tab's worth of state: the IEM session or the headphone session."""

    def __init__(self, kind: str, lib: library.Library, device_list=None):
        self.kind = kind
        self.noun, self.noun_plural = NOUNS[kind]
        self.library = lib
        self.devices = list(device_list or devices.load_devices())
        self.device = self.devices[0]
        self.index: list[dict] = []
        self.sides = {s: Side() for s in SIDES}
        self.generation = {s: 0 for s in SIDES}
        self.prefs = prefs.Preferences()
        self.layer_prefs = True
        self.n_bands = 10
        self.use_shelves = True
        self.max_out = False      # fit as closely as the device allows (optimizer.max_out)
        self.result: optimizer.OptimizeResult | None = None
        self.filters: list = []      # fitted filters (preference filters are added on top when layering)

    # ------------------------------------------------------------------ index & search
    def load_index(self, force=False, progress=None) -> list[dict]:
        self.index = squig.build_index(force, progress=progress, kind=self.kind)
        return self.index

    def search(self, text: str, limit=40) -> list[dict]:
        return squig.search_index(self.index, text, limit=limit) if len(text.strip()) >= 2 else []

    # ------------------------------------------------------------------ loading
    def download(self, entry: dict, variant_index=0, every_reviewer=False):
        """Blocking: the measurement(s) for one side -> (measurements, number skipped)."""
        variant = entry["variants"][max(0, min(variant_index, len(entry["variants"]) - 1))]
        if not every_reviewer:
            return [squig.download_measurement(entry, variant)], 0
        same = squig.same_model_entries(self.index, entry)
        with ThreadPoolExecutor(max_workers=6) as pool:
            futures = [pool.submit(squig.download_measurement, e, variant if e is entry else None) for e in same]
        got = []
        for f in futures:
            try:
                got.append(f.result())
            except Exception:  # noqa: BLE001 - a reviewer whose files are missing or blocked is skipped
                pass
        if not got:
            raise FileNotFoundError(f"None of the {len(same)} reviewers' files could be downloaded.")
        return got, len(same) - len(got)

    def set_side(self, side: str, entry: dict, variant_index: int, every_reviewer: bool, ms, skipped=0) -> bool:
        """Install downloaded measurements. Returns True if an EQ fitted for the previous pair was cleared."""
        self.sides[side] = Side(entry=entry, variant=variant_index, every_reviewer=every_reviewer,
                                measurements=list(ms), summary=measurements.summarize(list(ms)), skipped=skipped)
        self.generation[side] += 1
        had_fit = bool(self.filters)
        self.filters, self.result = [], None
        return had_fit

    def swap(self) -> bool:
        a, b = SIDES
        self.sides[a], self.sides[b] = self.sides[b], self.sides[a]
        for s in SIDES:
            self.generation[s] += 1
        had_fit = bool(self.filters)
        self.filters, self.result = [], None
        return had_fit

    def loaded(self, side) -> bool:
        return bool(self.sides[side].measurements)

    def describe(self, side) -> str:
        s = self.sides[side]
        if not s.measurements:
            return f"No {side} {self.noun} yet"
        m = s.measurements[0]
        name = m.model + (f" [{m.variant}]" if m.variant and m.variant != squig.DEFAULT_VARIANT else "")
        if len(s.measurements) > 1:
            more = f", {s.skipped} unavailable" if s.skipped else ""
            return f"{name}: median of {len(s.measurements)} reviewers{more} ({s.summary.rig})"
        return f"{name} by {m.reviewer} ({m.rig})"

    # ------------------------------------------------------------------ My IEMs / Favourites
    def current_item(self, side) -> library.LibraryItem | None:
        s = self.sides[side]
        if not s.measurements:
            return None
        m = s.measurements[0]
        entry = s.entry if s.entry is not None and s.entry.get("base_url") == m.base_url else None
        return library.item_from_measurement(m, self.kind, entry)

    def in_list(self, side, name) -> bool:
        item = self.current_item(side)
        return item is not None and self.library.contains(self.kind, name, item)

    def toggle_list(self, side, name) -> bool | None:
        """True if now in the list, False if removed, None if nothing is loaded."""
        item = self.current_item(side)
        return None if item is None else self.library.toggle(self.kind, name, item)

    def saved_items(self) -> list[tuple[str, library.LibraryItem]]:
        """Quick-pick entries: (list title, item), My IEMs first."""
        titles = {library.OWNED: f"My {self.noun_plural}", library.FAVOURITES: "Favourites"}
        return [(titles[name], it) for name in (library.OWNED, library.FAVOURITES)
                for it in self.library.get(self.kind, name)]

    def entry_for_item(self, item: library.LibraryItem) -> tuple[dict, int]:
        """The live index entry for a saved item (or its own snapshot) and the saved variant's position."""
        entry = next((e for e in self.index if e.get("base_url") == item.base_url
                      and e["model"].lower() == item.model.lower()), None) or item.entry()
        return entry, item.variant_index(entry["variants"])

    # ------------------------------------------------------------------ the fit
    def rig_state(self):
        """(compensation to add to the target, warning, fit allowed?)"""
        s, t = self.sides["source"].summary, self.sides["target"].summary
        zero = np.zeros_like(FREQ_GRID)
        if s is None or t is None:
            return zero, "", True
        if "mixed" in (s.rig, t.rig):
            return zero, "The average mixes rigs.", False
        if rigs.rigs_compatible(s.rig, t.rig):
            return zero, "", True
        if self.kind == squig.KIND_IEM and rigs.compensation_available():
            return rigs.compensation_db(t.rig, s.rig), f"{s.rig} vs {t.rig} rig: approximate compensation applied.", True
        return zero, (f"The source was measured on a {s.rig} rig and the target on a {t.rig} rig. They differ by "
                      "several dB in the treble, so pick measurements from the same rig."), False

    def all_filters(self) -> list:
        return self.filters + (prefs.preference_filters(self.prefs) if self.layer_prefs else [])

    def curves(self) -> dict:
        """Everything the graph, the numbers and the exports need, level-aligned on 300 Hz - 3 kHz."""
        s, t = self.sides["source"].summary, self.sides["target"].summary
        comp, warn, ok = self.rig_state()
        out = {"warn": warn, "fit_ok": ok and s is not None and t is not None}
        valid = np.ones_like(FREQ_GRID, dtype=bool)
        if s is not None:
            out["src"] = s.spl - dsp.band_mean(s.spl, 300.0, 3000.0, s.valid)
            valid &= s.valid
        if t is not None:
            tb = t.spl + comp
            out["tgt_raw"] = tb - dsp.band_mean(tb, 300.0, 3000.0, t.valid)
            out["tgt"] = out["tgt_raw"] + prefs.preference_contour_db(self.prefs)
            out["tgt_fit"] = out["tgt_raw"] if self.layer_prefs else out["tgt"]
            valid &= t.valid
        out["valid"] = valid
        out["filters"] = self.all_filters()
        out["eq"] = dsp.cascade_db(out["filters"])
        if s is not None and t is not None:
            m = valid & (FREQ_GRID >= 20) & (FREQ_GRID <= 16000)
            out["mask"] = m if m.any() else valid
            out["level"] = float(np.mean((out["tgt"] - out["src"] - out["eq"])[out["mask"]]))
            out["post"] = out["src"] + out["eq"] + out["level"]
            out["err"] = out["post"] - out["tgt"]
            trusted = out["mask"] & (FREQ_GRID <= TRUSTED_MAX_HZ)
            out["error_before"] = dsp.match_rmse(out["src"] - out["tgt"], trusted)
            out["error_after"] = dsp.match_rmse(out["err"], trusted)
        return out

    def config(self) -> optimizer.OptimizerConfig:
        cfg = optimizer.OptimizerConfig(n_bands=max(1, min(int(self.n_bands), MAX_BANDS)), use_shelves=self.use_shelves)
        if self.max_out:
            cfg = optimizer.max_out(cfg)
        cfg = self.device.apply(cfg)
        if self.layer_prefs:  # leave room on the device for the preference filters
            n_pref = len(prefs.preference_filters(self.prefs))
            cfg = replace(cfg, n_bands=max(1, min(cfg.n_bands, self.device.max_bands - n_pref)))
        return cfg

    def prepare_fit(self):
        """Everything a fit needs, captured now (the user may change things while it runs)."""
        c = self.curves()
        if "err" not in c:
            missing = [s for s in SIDES if not self.loaded(s)]
            raise NotReady(f"Load a {' and a '.join(missing)} {self.noun} first.")
        if not c["fit_ok"]:
            raise NotReady(c["warn"])
        weights = measurements.agreement_weights(self.sides["source"].summary, self.sides["target"].summary)
        return {"src": c["src"], "tgt": c["tgt_fit"], "valid": c["valid"], "weights": weights, "cfg": self.config(),
                "generation": dict(self.generation)}

    @staticmethod
    def run_fit(job, progress=None, should_stop=None) -> optimizer.OptimizeResult:
        """Blocking: the fit itself (safe to run on a worker thread)."""
        return optimizer.fit(job["src"], job["tgt"], job["cfg"], valid=job["valid"], extra_weights=job["weights"],
                             progress=progress, should_stop=should_stop)

    def apply_fit(self, job, result) -> bool:
        """Keep a finished fit, unless the source or target changed while it ran. Returns whether it was kept."""
        if job["generation"] != self.generation:
            return False
        self.result, self.filters = result, list(result.filters)
        return True

    # ------------------------------------------------------------------ naming & export
    def short(self, side) -> str:
        ms = self.sides[side].measurements
        return (ms[0].short or ms[0].model) if ms else side.title()

    def profile_name(self) -> str:
        return export.profile_name(self.short("source"), self.short("target"))

    def _header(self, c) -> list[str]:
        def name(side):
            ms = self.sides[side].measurements
            if not ms:
                return side.title()
            m = ms[0]
            base = m.model + (f" [{m.variant}]" if m.variant and m.variant != squig.DEFAULT_VARIANT else "")
            return base if len(ms) == 1 else f"{base} ({len(ms)}-reviewer median)"
        lines = [f"SquigMatch {__version__} (Android) — {len(c['filters'])}-filter match",
                 f"Profile: {self.profile_name()}", f"Source: {name('source')}", f"Target: {name('target')}",
                 f"Preferences: {self.prefs.summary()}"
                 + (" (as separate filters)" if self.layer_prefs else " (fitted into target)")]
        if "error_after" in c:
            lines.append(f"Level-matched error <=8 kHz: {c['error_after']:.2f} dB")
        return lines

    def export(self, fmt: str) -> tuple[str, str]:
        """(file name, text) for one of FORMATS."""
        c = self.curves()
        if fmt == "wavelet-clone":
            if "err" not in c:
                raise NotReady(f"Load a source and a target {self.noun} first.")
            text = export.wavelet_clone(c["src"], c["tgt"], c["valid"])
        else:
            if not c["filters"]:
                raise NotReady("Fit an EQ first.")
            if fmt == "wavelet":
                text = export.wavelet_from_filters(c["filters"])
            elif fmt == "apo":
                text = export.apo_text(c["filters"], dsp.preamp_for(c["filters"]), self._header(c))
            elif fmt == "device":
                q = self.device.quantize(c["filters"])
                text = export.device_table_text(c["filters"], self.device, dsp.preamp_for(q), self._header(c))
            else:
                raise ValueError(f"unknown format {fmt!r}")
        suffix = FORMATS[fmt][1] if fmt != "device" else self.device.name.split(" (")[0]
        stem = export.safe_filename(self.profile_name() + (f" ({suffix})" if suffix else ""))
        return f"{stem}.txt", text

    def summary_text(self) -> str:
        """The numbers under the graph."""
        c = self.curves()
        if "err" not in c:
            return f"Load a source and a target {self.noun} to begin."
        txt = f"Error up to 8 kHz: {c['error_before']:.2f} dB"
        if c["filters"]:
            txt += (f" → {c['error_after']:.2f} dB\n{len(c['filters'])} filters, "
                    f"preamp {dsp.preamp_for(c['filters']):.1f} dB")
        return txt

    def filter_lines(self) -> str:
        c = self.curves()
        if not c["filters"]:
            return ""
        lines = [f"Preamp {dsp.preamp_for(c['filters']):+.2f} dB"]
        n_fit = len(self.filters)
        for i, f in enumerate(c["filters"], start=1):
            tag = "" if i <= n_fit else "  (preference)"
            lines.append(f"{i:>2}. {f.type:<3} {f.fc:>8.1f} Hz {f.gain:+6.2f} dB  Q {f.q:.2f}{tag}")
        problems = self.device.problems(c["filters"])
        return "\n".join(lines + [f"⚠ {p}" for p in problems])
