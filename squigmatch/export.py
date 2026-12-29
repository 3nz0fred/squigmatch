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
# The per-output form of the block (Device: sections) starts with the same marker prefix and ends here.
APO_MARKER_MULTI = ("# SquigMatch active profile (managed by SquigMatch: the lines from here to "
                    "'# End of SquigMatch block' are replaced on each push)")
APO_END_MARKER = "# End of SquigMatch block"
# written above the "all other outputs" lines when they name a single output, which would otherwise read back as that
# output's own profile
APO_OTHERS_COMMENT = "# SquigMatch: all other outputs"
# remembers the default while every known output has its own profile, so that freeing one brings it back
APO_DEFAULT_COMMENT = "# SquigMatch: default for outputs without a profile:"
_RESET_LINE = re.compile(r"(device|channel)\s*:\s*all", re.IGNORECASE)
_SELECTOR_LINE = re.compile(r"\s*(device|channel)\s*:", re.IGNORECASE)
APO_MAIN_CONFIG = "config.txt"
PROFILE_SIGNATURE = "# SquigMatch "  # first line of every profile SquigMatch writes


def _is_marker(line: str) -> bool:
    return line.strip().lower().startswith(_MARKER_PREFIX)


def _command(line: str, name: str) -> str | None:
    """The value of a `name:` line ("Include : a.txt" is one too), or None."""
    key, colon, value = line.partition(":")
    return value.strip() if colon and key.strip().lower() == name else None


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
            end = next((j for j in range(i + 1, len(lines)) if lines[j].strip().lower() == APO_END_MARKER.lower()), None)
            if end is not None:  # the multi-line (per-output) form
                i = end + 1
                if out and not out[-1].strip():
                    out.pop()
                continue
            i += 1
            while i < len(lines) and _RESET_LINE.fullmatch(lines[i].strip()):
                i += 1
            if i < len(lines) and _command(lines[i], "include") is not None:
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


def apo_managed_default(config_text: str) -> str | None:
    """The profile file of a single-include SquigMatch block (the form before per-output profiles), if any."""
    lines = [ln.strip() for ln in config_text.splitlines()]
    for i, ln in enumerate(lines):
        if ln.lower() == _LEGACY_INCLUDE:
            return "squigmatch.txt"
        if _is_marker(ln):
            if any(x.lower() == APO_END_MARKER.lower() for x in lines[i + 1:]):
                return None
            j = i + 1
            while j < len(lines) and _RESET_LINE.fullmatch(lines[j]):
                j += 1
            if j < len(lines) and _command(lines[j], "include") is not None:
                return _command(lines[j], "include") or None
    return None


def apo_set_assignments(config_text: str, default_file: str | None, per_output: dict[str, str],
                        all_guids: list[str]) -> str:
    """Return config.txt text with SquigMatch's block assigning a profile to each output device.

    `per_output` maps an endpoint GUID to its profile file; `default_file` goes to every other output in
    `all_guids` (every known render endpoint). Without per-output entries this is exactly the single-include
    block of apo_set_active_include. Equalizer APO has no "not this device", so the default is written as a
    Device list of every known endpoint that has no profile of its own.
    """
    if not per_output:
        if default_file:
            return apo_set_active_include(config_text, default_file)
        return "".join(_without_managed_block(config_text))
    nl = _newline_of(config_text)
    user = _without_managed_block(config_text)
    body = "".join(user)
    if body and not body.endswith(("\n", "\r")):
        body += nl
    block = [APO_MARKER_MULTI, "Device: all"]
    if any((m := _SELECTOR_LINE.match(ln)) and m.group(1).lower() == "channel" for ln in user):
        block.append("Channel: all")
    assigned = {g.casefold() for g in per_output}
    others = [g for g in dict.fromkeys(all_guids) if g.casefold() not in assigned]
    if default_file and not others:
        block.append(f"{APO_DEFAULT_COMMENT} {default_file}")
    for guid, file in per_output.items():
        block += [f"Device: {guid}", f"Include: {file}"]
    if default_file and others:
        if len(others) == 1:
            block.append(APO_OTHERS_COMMENT)
        block += ["Device: " + "; ".join(others), f"Include: {default_file}"]
    block += ["Device: all", APO_END_MARKER]
    return body + (nl if body else "") + nl.join(block) + nl


def apo_read_block(config_text: str) -> dict | None:
    """What SquigMatch's block in config.txt assigns: {"default": file | None, "outputs": {guid: file},
    "others": [the guids the default is written for], "maybe_others": guid | None}; None when there is no block.
    "maybe_others" is a lone last output in a block without APO_OTHERS_COMMENT: its own profile, or the default.
    ValueError when the block holds anything SquigMatch didn't write, so rewriting it would lose something."""
    lines = [ln.strip() for ln in config_text.splitlines()]
    out = {"default": None, "outputs": {}, "others": [], "maybe_others": None}
    markers = [i for i, ln in enumerate(lines) if _is_marker(ln)]
    if len(markers) > 1:
        raise ValueError("it has more than one SquigMatch block")
    if not markers:
        if any(ln.lower() == _LEGACY_INCLUDE for ln in lines):
            return {**out, "default": "squigmatch.txt"}
        return None
    start = markers[0]
    end = next((j for j in range(start + 1, len(lines)) if lines[j].lower() == APO_END_MARKER.lower()), None)

    if end is None:
        if "end of squigmatch block" in lines[start].lower():
            raise ValueError(f"the line '{APO_END_MARKER}' is missing")
        j = start + 1
        while j < len(lines) and _RESET_LINE.fullmatch(lines[j]):
            j += 1
        include = _command(lines[j], "include") if j < len(lines) else None
        if include is None and any(_command(ln, "include") is not None for ln in lines[j:]):
            raise ValueError("it was edited between SquigMatch's marker and its Include line")
        out["default"] = include or None
        return out

    body = [ln for ln in lines[start + 1:end] if ln]
    resets = 0
    while resets < len(body) and _RESET_LINE.fullmatch(body[resets]):
        resets += 1
    body = body[resets:]
    if not resets or not body or not _RESET_LINE.fullmatch(body[-1]):
        raise ValueError("it doesn't start and end with 'Device: all'")
    body = body[:-1]
    marked = False
    i = 0
    while i < len(body):
        if body[i].lower() == APO_OTHERS_COMMENT.lower():
            marked = True
            i += 1
            continue
        if body[i].lower().startswith(APO_DEFAULT_COMMENT.lower()):
            out["default"] = body[i][len(APO_DEFAULT_COMMENT):].strip() or None
            i += 1
            continue
        device = _command(body[i], "device")
        file = _command(body[i + 1], "include") if i + 1 < len(body) else None
        guids = [g.strip() for g in (device or "").split(";") if g.strip()]
        if not file or not guids or not all(g.startswith("{") and g.endswith("}") for g in guids):
            raise ValueError(f"it has a line SquigMatch didn't write: '{body[i]}'")
        if out["others"]:
            raise ValueError("it has lines after the ones for all other outputs")
        if marked or len(guids) > 1:
            out["default"], out["others"] = file, guids
        elif guids[0].casefold() in {g.casefold() for g in out["outputs"]}:
            raise ValueError(f"it names the output {guids[0]} twice")
        else:
            out["outputs"][guids[0]] = file
            out["maybe_others"] = guids[0] if i + 2 == len(body) else None
        i += 2
    if out["others"]:
        out["maybe_others"] = None
    return out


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


def apo_updated_config_assignments(raw: bytes, default_file: str | None, per_output: dict[str, str],
                                   all_guids: list[str]) -> bytes:
    """Like apo_updated_config, for the per-output block. Raises UnicodeEncodeError the same way."""
    text, encoding, bom = decode_config(raw)
    return bom + apo_set_assignments(text, default_file, per_output, all_guids).encode(encoding)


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
