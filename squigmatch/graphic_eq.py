"""Read a Wavelet (GraphicEQ) line as parametric bands, with the engine's own band fitter.

The line holds the whole sound, its headroom included (Wavelet has no preamp). So the bands take its shape and the
preamp takes its level: preamp + bands is the line again. Preamp + bands never goes above 0 dB: where the line does,
everything is lowered until it cannot clip, and the message says by how much.

"Within X dB" is the largest difference between the line and the fitted bands from 20 Hz to 16 kHz (the lowering left
out), looked at on the engine's frequency grid, at each of the line's own points and at each band's centre. The line is
read as straight between its points (log frequency) and level before and after them.
"""
from __future__ import annotations

import math
import re
import threading
import time

import numpy as np

from . import dsp, manual_eq, optimizer

MAX_CHARS = 200_000
MAX_POINTS = 5_000
FIT_RANGE = (20.0, 16000.0)  # above this the fitter is mostly chasing detail nobody hears
GOOD_DB = 0.25               # stop adding bands once this close
MAX_SECONDS = 20.0

_GRID = dsp.FREQ_GRID[(dsp.FREQ_GRID >= FIT_RANGE[0]) & (dsp.FREQ_GRID <= FIT_RANGE[1])]
# A line after a GraphicEQ line is more of that curve when it holds only numbers and separators, with a digit. One that
# starts like a point and its ";" is too (a curve with units in it, say): it is then refused, never half used.
_NUMBERS = re.compile(r"(?=.*\d)[\d\s;,.+\-eE]+")
_SEPARATORS = re.compile(r"[\s;,]+")
_POINT = re.compile(r"[+-]?[\d.,]+\s+[+-]?[\d.,]+[^;]*;")
# 10,000 or 10.000,5: the thousands mark, then the other one for any decimals
_THOUSANDS = {a: re.compile(rf"\+?\d{{1,3}}(\{a}\d{{3}})+(\{b}\d+)?") for a, b in (",.", ".,")}

# Only the newest fit runs: an older one gives up as soon as a newer one starts or stop() is called.
_latest = 0
_latest_lock = threading.Lock()


def stop() -> int:
    """End any fit that is running; returns the number a fit starting now goes by."""
    global _latest
    with _latest_lock:
        _latest += 1
        return _latest


def eq_from_text(text: str):
    """(ManualEq, warnings) like ManualEq.from_text, which it uses; a text with a GraphicEQ line and no switched-on
    Filter band is fitted. Warnings about the curve itself start with "Wavelet"."""
    text = str(text).replace("\ufeff", "").replace("\u2212", "-")     # a true minus sign, as some pages write it
    if len(text) > MAX_CHARS and "graphiceq" in text.lower():
        return _filters_of_a_long_text(text)
    curves, used_lines = _curves(text)
    eq, warnings = manual_eq.ManualEq.from_text(text)
    if not curves:
        return eq, warnings
    skipped = {f"line {n}" for n in used_lines}
    warnings = [w for w in warnings if w.partition(":")[0] not in skipped and w != "no preamp or filters found"]
    if any(b.enabled for b in eq.bands):
        return eq, warnings + [f"line {c[0]}: GraphicEQ line skipped, the Filter lines were used" for c in curves]

    read = [(c, *_points(c[1])) for c in curves]     # (curve, points or None, unreadable pieces)
    good = [r for r in read if r[1] is not None and len(r[1]) >= 2]
    # an empty or hopeless line never hides a good one; with none good, say what is wrong with the first that has text
    (line, body, wrapped), points, bad = (good or [r for r in read if r[0][1].strip()] or read)[0]
    if wrapped and bad:
        return manual_eq.ManualEq(), ["Wavelet curve not read: it is broken over several lines and part of it could "
                                      "not be read. Copy it as one line."]
    if points is None:
        return manual_eq.ManualEq(), ["Wavelet curve not read: it has too many points."]
    if len(points) < 2:
        return manual_eq.ManualEq(), ["Wavelet curve not read: it needs at least two points, like “20 -1.2; 1000 0”."]
    fitted, said = _fit(points, eq.preamp)
    if fitted is None:
        return manual_eq.ManualEq(), ["Wavelet curve not read: stopped before it was finished."]
    if bad:
        said.append(f"{bad} {'point' if bad == 1 else 'points'} could not be read and {'was' if bad == 1 else 'were'} "
                    "left out.")
    if len(good) > 1:
        said.append("There is more than one curve: only the first was used.")
    if eq.bands:
        said.append("Switched-off Filter lines were left out.")
    return fitted, said + warnings


def _curves(text: str):
    """([(line number, body, broken over lines)], the numbers of all the lines that belong to a curve)."""
    curves, used, current = [], [], None
    for n, raw in enumerate(text.splitlines(), start=1):
        line = raw.split("#", 1)[0].strip()
        if line.lower().startswith("graphiceq") and ":" in line:
            current = [n, [line.split(":", 1)[1]], False]
            curves.append(current)
            used.append(n)
        elif current is not None and line and not _SEPARATORS.fullmatch(line):
            if _NUMBERS.fullmatch(line) or _POINT.match(line):
                current[2] = True
                current[1].append(line)
                used.append(n)
            else:
                current = None
    return [(n, " ".join(parts), wrapped) for n, parts, wrapped in curves], used


def _filters_of_a_long_text(text: str):
    """Too long to be read as a curve: its Filter lines, if it has any, are still good."""
    lines = [line for line in text.splitlines()
             if len(line) <= 500 and line.lstrip()[:6].lower() in ("filter", "preamp")]
    eq, _ = manual_eq.ManualEq.from_text("\n".join(lines))
    if any(b.enabled for b in eq.bands):
        return eq, ["The text is too long for a GraphicEQ curve: the Filter lines were used."]
    return manual_eq.ManualEq(), ["Wavelet curve not read: the text is too long."]


def _points(body: str):
    """({frequency: dB}, how many pieces were unreadable), or (None, 0) when there are too many. A comma is read
    as a decimal point, except in a frequency like 10,000 when no other number uses a decimal comma. A repeated
    frequency keeps its last value."""
    pieces = [p.split() for p in body.split(";") if p.strip()]
    if len(pieces) > MAX_POINTS:
        return None, 0
    pairs = [p for p in pieces if len(p) == 2]
    decimal_comma = any("," in g for _, g in pairs) or any("," in f and not _THOUSANDS[","].fullmatch(f)
                                                           for f, _ in pairs)
    points, bad = {}, len(pieces) - len(pairs)
    for f, g in pairs:
        if decimal_comma and _THOUSANDS["."].fullmatch(f):
            f = f.replace(".", "")
        elif not decimal_comma and _THOUSANDS[","].fullmatch(f):
            f = f.replace(",", "")
        try:
            f, g = float(f.replace(",", ".")), float(g.replace(",", "."))
        except ValueError:
            bad += 1
            continue
        if 1.0 <= f <= 100_000.0 and -60.0 <= g <= 60.0:  # also refuses nan and inf
            points[f] = g
        else:
            bad += 1
    return points, bad


def _fit(points: dict, preamp: float):
    """(ManualEq, messages), or (None, []) when a newer fit or stop() ended this one."""
    mine = stop()
    freqs = sorted(points)
    values = [points[f] for f in freqs]

    def line_at(at):
        return np.interp(np.log(at), np.log(freqs), values)

    own = [f for f in freqs if FIT_RANGE[0] <= f <= FIT_RANGE[1]]
    looked_at = np.unique(np.concatenate([_GRID, own, FIT_RANGE]))
    line = line_at(looked_at)

    def level_and_error(filters):
        """The preamp that puts these filters closest to the line, and the largest difference left."""
        at, want = looked_at, line
        if filters:
            centres = np.clip([f.fc for f in filters], *FIT_RANGE)
            at, want = np.concatenate([at, centres]), np.concatenate([want, line_at(centres)])
        left = want - dsp.cascade_db(filters, at)
        return float(left.max() + left.min()) / 2.0, float(left.max() - left.min()) / 2.0

    # What the fitter aims at: the line on its grid, except where a point of the line sticks out between two grid
    # frequencies; the grid frequency next to it then takes that value, so the fitter sees it.
    target = line_at(dsp.FREQ_GRID)
    seen = target.copy()
    for f in own:
        i = int(np.argmin(np.abs(dsp.FREQ_GRID - f)))
        if abs(points[f] - seen[i]) > abs(target[i] - seen[i]):
            target[i] = points[f]

    filters = []
    if level_and_error(filters)[1] > 0.1:
        # refine_rounds 0 and 150 last steps: on real curves the same accuracy in about half the time
        cfg = optimizer.OptimizerConfig(
            n_bands=manual_eq.MAX_BANDS, min_freq=FIT_RANGE[0], max_freq=FIT_RANGE[1], max_boost_db=30.0,
            max_cut_db=-30.0, min_q=0.1, max_q=10.0, smoothing=False, treble_rolloff_hz=20000.0,
            treble_boost_cap_db=60.0, gain_penalty=1e-5, refine_rounds=0, final_iters=150)
        close, deadline = [False], time.monotonic() + MAX_SECONDS

        def progress(info):
            # not at the last band: stopping there would cut the fitter's own tidying up short
            if info["bands"] < cfg.n_bands and level_and_error(info["filters"])[1] <= GOOD_DB:
                close[0] = True

        filters = optimizer.fit(np.zeros_like(target), target, cfg, progress=progress,
                                should_stop=lambda: close[0] or _latest != mine or time.monotonic() > deadline).filters
    if _latest != mine:
        return None, []

    eq = manual_eq.ManualEq.from_filters(filters)
    level, error = level_and_error(eq.to_filters())
    level += preamp                              # what the preamp should be to play as loud as the line
    used = level
    if used + eq.curve_peak_db() > 0.005:        # never above 0 dB
        used = math.floor(-eq.curve_peak_db() * 100.0) / 100.0
    used = max(manual_eq.PREAMP_RANGE[0], min(0.0, used))
    eq.preamp = round(used, 2)
    error = math.ceil(error * 10.0 - 1e-6) / 10.0
    n = len(eq.bands)
    said = [f"Wavelet fit within {error:.1f} dB: {n} {'band' if n == 1 else 'bands'} (20 Hz to 16 kHz)." if n
            else f"Wavelet curve is flat (within {error:.1f} dB): no bands needed."]
    clips = eq.preamp + eq.curve_peak_db() > 0.005      # only when the preamp is at its floor
    floor = f"the preamp stops at {manual_eq.PREAMP_RANGE[0]:g} dB"
    if level - used >= 0.05:
        said.append(f"It plays {level - used:.1f} dB quieter than the line"
                    + (f", but it can still clip: {floor}." if clips else " so that it cannot clip."))
    elif used - level >= 0.05:
        said.append(f"It plays {used - level:.1f} dB louder than the line: {floor}." + (" It can still clip." if clips else ""))
    elif clips:
        said.append(f"It can still clip: {floor}.")
    return eq, said
