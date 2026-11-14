"""Export formats: Equalizer APO / AutoEq ParametricEQ text, Wavelet GraphicEQ, device tables,
plus profile naming ("Performer 8s to Monarch MkIV") and Equalizer APO config.txt management."""
from __future__ import annotations

import codecs
import re

import numpy as np

from . import dsp

_ILLEGAL = re.compile(r'[<>:"/\\|?*\x00-\x1f]')
_RESERVED = {"CON", "PRN", "AUX", "NUL", *(f"COM{i}" for i in range(1, 10)), *(f"LPT{i}" for i in range(1, 10))}


def profile_name(source_short: str, target_short: str) -> str:
    """'Performer 8s' + 'Monarch MkIV' -> 'Performer 8s to Monarch MkIV'."""
    return f"{source_short.strip() or 'Source'} to {target_short.strip() or 'Target'}"


def safe_filename(name: str, max_len: int = 120) -> str:
    """A Windows-safe file name stem: no illegal characters, no reserved names, no trailing dots/spaces."""
    s = _ILLEGAL.sub("", name)
    s = re.sub(r"\s+", " ", s).strip().rstrip(". ")
    s = s[:max_len].rstrip(". ")
    if not s:
        s = "SquigMatch profile"
    if s.split(".")[0].upper() in _RESERVED:
        s = f"_{s}"
    return s


# Equalizer APO only loads files that config.txt includes. SquigMatch owns exactly one block at the end of
# config.txt, starting at this marker comment, and swaps it on each push. Every other byte of config.txt
# (its text, its encoding, its byte-order mark and its line endings) is left exactly as it was.
APO_MARKER = ("# SquigMatch active profile (managed by SquigMatch: the lines from here to the next Include "
              "are replaced on each push)")
_MARKER_PREFIX = "# squigmatch active profile (managed by squigmatch"  # also matches the 7.1.0 wording
_LEGACY_INCLUDE = "include: squigmatch.txt"  # what SquigMatch 7.0 wrote
_RESET_LINE = re.compile(r"(device|channel)\s*:\s*all", re.IGNORECASE)
_SELECTOR_LINE = re.compile(r"\s*(device|channel)\s*:", re.IGNORECASE)
APO_MAIN_CONFIG = "config.txt"
PROFILE_SIGNATURE = "# SquigMatch "  # first line of every profile SquigMatch writes


def _is_marker(line: str) -> bool:
    return line.strip().lower().startswith(_MARKER_PREFIX)


def apo_has_managed_include(config_text: str) -> bool:
    lines = [ln.strip() for ln in config_text.splitlines()]
    return any(_is_marker(ln) or ln.lower() == _LEGACY_INCLUDE for ln in lines)


def _without_managed_block(config_text: str) -> list[str]:
    """The user's own lines (each with its original line ending), with SquigMatch's block removed."""
    lines = config_text.splitlines(keepends=True)
    out, i = [], 0
    while i < len(lines):
        s = lines[i].strip()
        if _is_marker(s):
            i += 1
            while i < len(lines) and _RESET_LINE.fullmatch(lines[i].strip()):
                i += 1
            if i < len(lines) and lines[i].strip().lower().startswith("include:"):
                i += 1
            if out and not out[-1].strip():  # the blank separator line SquigMatch put before its block
                out.pop()
        elif s.lower() == _LEGACY_INCLUDE:
            i += 1
        else:
            out.append(lines[i])
            i += 1
    return out


def _newline_of(text: str) -> str:
    crlf = text.count("\r\n")
    lf = text.count("\n") - crlf
    return "\n" if lf > crlf else "\r\n"  # Windows style for a new or one-line file


def apo_set_active_include(config_text: str, filename: str) -> str:
    """Return config.txt text with SquigMatch's block pointing at `filename` (the previous block removed).

    The user's lines keep their exact text and line endings. If the user's config selects a device or
    channel, the block first resets that selection: in Equalizer APO a `Device:` / `Channel:` line applies
    to everything after it, so without the reset the profile would only reach the last one selected.
    """
    nl = _newline_of(config_text)
    user = _without_managed_block(config_text)
    body = "".join(user)
    if body and not body.endswith(("\n", "\r")):
        body += nl
    block = [APO_MARKER]
    for selector in ("Device", "Channel"):
        if any((m := _SELECTOR_LINE.match(ln)) and m.group(1).lower() == selector.lower() for ln in user):
            block.append(f"{selector}: all")
    block.append(f"Include: {filename}")
    return body + (nl if body else "") + nl.join(block) + nl


def decode_config(raw: bytes) -> tuple[str, str, bytes]:
    """config.txt as (text, encoding, byte-order mark): UTF-8 or UTF-16 with a BOM, UTF-8 without, else ANSI."""
    for bom, enc in ((codecs.BOM_UTF8, "utf-8"), (codecs.BOM_UTF16_LE, "utf-16-le"), (codecs.BOM_UTF16_BE, "utf-16-be")):
        if raw.startswith(bom):
            try:
                return raw[len(bom):].decode(enc), enc, bom
            except UnicodeDecodeError:
                break
    for enc in ("utf-8", "cp1252"):
        try:
            return raw.decode(enc), enc, b""
        except UnicodeDecodeError:
            continue
    return raw.decode("latin-1"), "latin-1", b""


def apo_updated_config(raw: bytes, filename: str) -> bytes:
    """The new bytes of config.txt after making `filename` the active profile.

    Raises UnicodeEncodeError when config.txt's own encoding cannot hold the file name (an ANSI config and a
    name with, say, Chinese characters) - the caller must then leave config.txt alone.
    """
    text, encoding, bom = decode_config(raw)
    return bom + apo_set_active_include(text, filename).encode(encoding)


def is_reserved_apo_name(stem: str) -> bool:
    """True for a profile name whose file would be Equalizer APO's own config.txt."""
    return f"{stem.strip().casefold()}.txt" == APO_MAIN_CONFIG


def is_squigmatch_profile(raw: bytes) -> bool:
    """Did SquigMatch write this file? (Anything else in the config folder belongs to the user.)"""
    return decode_config(raw)[0].lstrip().startswith(PROFILE_SIGNATURE)


WAVELET_FREQS = np.array([
    20, 21, 22, 23, 24, 26, 27, 29, 30, 32, 34, 36, 38, 40, 43, 45, 48, 50, 53, 56, 59, 63, 66, 70, 74, 78, 83, 87, 92, 97,
    103, 109, 115, 121, 128, 136, 143, 151, 160, 169, 178, 188, 199, 210, 222, 235, 248, 262, 277, 292, 309, 326, 345, 364,
    385, 406, 429, 453, 479, 506, 534, 565, 596, 630, 665, 703, 743, 784, 829, 875, 924, 977, 1032, 1090, 1151, 1216, 1284,
    1357, 1433, 1514, 1599, 1689, 1784, 1885, 1991, 2103, 2221, 2347, 2479, 2618, 2766, 2921, 3086, 3260, 3443, 3637, 3842,
    4058, 4287, 4528, 4783, 5052, 5337, 5637, 5955, 6290, 6644, 7018, 7414, 7831, 8272, 8738, 9230, 9749, 10298, 10878,
    11490, 12137, 12821, 13543, 14305, 15110, 15961, 16860, 17809, 18812, 19871
], dtype=np.float64)


def apo_text(filters, preamp_db: float, header_lines=()) -> str:
    """Equalizer APO config (also the AutoEq 'ParametricEQ.txt' format read by Peace, Poweramp, etc.)."""
    lines = [f"# {h}" for h in header_lines]
    lines.append(f"Preamp: {preamp_db:.2f} dB")
    for i, f in enumerate(filters, start=1):
        lines.append(f"Filter {i}: ON {f.type} Fc {f.fc:g} Hz Gain {f.gain:.2f} dB Q {f.q:.3f}")
    return "\n".join(lines) + "\n"


def parse_apo_text(text: str) -> tuple[float, list]:
    """Read back an APO/ParametricEQ file (used by tests and for re-importing)."""
    preamp, filters = 0.0, []
    for line in text.splitlines():
        s = line.strip()
        if s.lower().startswith("preamp:"):
            preamp = float(s.split(":")[1].split()[0])
        elif s.lower().startswith("filter") and " ON " in f" {s} ":
            t = s.split()
            i = t.index("ON")
            vals = {t[k]: t[k + 1] for k in range(i + 2, len(t) - 1) if t[k] in ("Fc", "Gain", "Q")}
            filters.append(dsp.PEQFilter(t[i + 1], float(vals["Fc"]), float(vals["Gain"]), float(vals["Q"])))
    return preamp, filters


def _graphic_eq_line(gains) -> str:
    gains = np.asarray(gains, dtype=np.float64)
    gains = gains - max(0.0, float(np.max(gains))) - 0.2  # Wavelet applies no preamp: keep every point <= -0.2 dB
    return "GraphicEQ: " + "; ".join(f"{int(f)} {g:.1f}" for f, g in zip(WAVELET_FREQS, gains)) + "\n"


def wavelet_from_filters(filters) -> str:
    return _graphic_eq_line(dsp.cascade_db(filters, freqs=WAVELET_FREQS))


def clone_curve(source_spl, target_spl, valid=None, max_boost_db=12.0, treble_cap_from_hz=10000.0,
                treble_boost_cap_db=6.0) -> np.ndarray:
    """Smoothed, boost-limited (target - source) for graphic-EQ 'exact clone' export.

    Smoothing is 1/12 oct, widening to 1/3 oct above 5 kHz; treble boosts above 10 kHz are capped
    relative to the mid-band level, and regions without measurement data hold the nearest measured value.
    """
    d = np.asarray(target_spl, float) - np.asarray(source_spl, float)
    if valid is not None and np.any(valid) and not np.all(valid):
        idx = np.flatnonzero(valid)
        d = np.interp(np.arange(d.size), idx, d[idx])  # mask *before* smoothing so gaps can't bleed in
    d = dsp.smooth_variable(d)
    mid = dsp.band_mean(d, 300.0, 3000.0)
    cap = np.where(dsp.FREQ_GRID >= treble_cap_from_hz, mid + treble_boost_cap_db, mid + max_boost_db)
    return np.minimum(d, cap) - mid


def wavelet_clone(source_spl, target_spl, valid=None, **kw) -> str:
    curve = clone_curve(source_spl, target_spl, valid, **kw)
    return _graphic_eq_line(np.interp(np.log2(WAVELET_FREQS), dsp.LOG2_GRID, curve))


def device_table_text(filters, device, preamp_db: float, header_lines=()) -> str:
    """Plain table to type into a device's PEQ app, quantized to that device's steps."""
    q = device.quantize(filters)
    lines = [f"# {h}" for h in header_lines]
    lines.append(f"# Device profile: {device.name}" + ("" if device.verified else " (limits unverified - check your app)"))
    lines.append(f"Preamp / global gain: {preamp_db:.1f} dB")
    lines.append(f"{'Band':>4}  {'Type':<4} {'Freq (Hz)':>10} {'Gain (dB)':>10} {'Q':>7}")
    for i, f in enumerate(q, start=1):
        lines.append(f"{i:>4}  {f.type:<4} {f.fc:>10g} {f.gain:>10.2f} {f.q:>7.3f}")
    for p in device.problems(filters):  # the filters as designed: quantizing must not hide what doesn't fit
        lines.append(f"# WARNING: {p}")
    return "\n".join(lines) + "\n"
