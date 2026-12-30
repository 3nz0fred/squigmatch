"""Band colours for the manual EQ editor (pure Python, no Qt).

A colour scheme is a gradient: 1 to 5 colour stops, low frequency to high. The n bands of an EQ get n colours
sampled evenly along it by frequency rank (the lowest band the first colour, the highest the last), so the colours
run along the spectrum. Whatever the stops are, the lightness is then replaced by a ramp in OKLab (perceptual
lightness): low bands darker, high bands lighter, inside a range that keeps contrast against the graph on the
dark and the light themes. Hue and chroma come from the gradient (chroma is reduced where the colour would fall
outside sRGB). The ramp also keeps the colours apart; any two that still round to the same #RRGGBB are nudged.

The chosen scheme, the custom stops and the user's saved schemes live in CONFIG_DIR/band-colours.json.
"""
from __future__ import annotations

import json
import math
import re
from functools import lru_cache
from pathlib import Path

from . import safe_file

DEFAULT_SCHEME = "Sunrise"
CUSTOM = "Custom"
MIN_STOPS, MAX_STOPS = 2, 5            # for custom and saved schemes (built-ins may have one stop)
MAX_NAME = 40

# low -> high. The stops' own lightness hardly matters: the ramp replaces it.
# The Kotlin twin (eq/BandColours.kt) must list the same names and hex stops (a Kotlin test parses this block).
# No brown: no stop is an HSL hue 20-60 with lightness < 45% or saturation < 40% (is_brownish); the ramp below also
# lifts any rendered colour that would be.
BUILTIN_SCHEMES: dict[str, tuple[str, ...]] = {
    "Sunrise": ("#5B3FD6", "#C026D3", "#FF4D8D", "#FF7A45", "#FFC93C"),
    "Spectrum": ("#FF6B6B", "#FF9F43", "#FECA57", "#A3E635", "#34D399", "#22D3EE", "#60A5FA", "#818CF8",
                 "#C084FC", "#F472B6"),
    "Ocean": ("#1D4ED8", "#0284C7", "#06B6D4", "#14B8A6", "#6EE7B7"),
    "Sunset": ("#7C3AED", "#DB2777", "#F43F5E", "#F97316", "#FACC15"),
    "Aurora": ("#7C3AED", "#3B82F6", "#06B6D4", "#10B981", "#A3E635"),
    "Ember": ("#B91C1C", "#EA580C", "#F59E0B", "#FDE047"),
    "Orchid": ("#9333EA", "#C026D3", "#EC4899", "#FDA4AF"),
    "Mono accent": ("#0A84FF",),
}

# OKLab lightness of the lowest and the highest band, per theme family
L_RAMP_DARK = (0.58, 0.90)
L_RAMP_LIGHT = (0.40, 0.76)
INK_DARK, INK_LIGHT = "#16161A", "#FFFFFF"   # digits on a band badge

BROWN_HUE = (20.0, 60.0)
BROWN_MIN_L, BROWN_MIN_S = 0.45, 0.40
_HEX_RE = re.compile(r"^#[0-9A-Fa-f]{6}$")


# ---------------------------------------------------------------------------------------------- colour maths
def _to_linear(c: float) -> float:
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def _to_srgb(c: float) -> float:
    return 12.92 * c if c <= 0.0031308 else 1.055 * c ** (1 / 2.4) - 0.055


def hex_to_rgb(h: str) -> tuple[float, float, float]:
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) / 255.0 for i in (0, 2, 4))


def rgb_to_hex(rgb) -> str:
    return "#" + "".join(f"{int(round(min(1.0, max(0.0, c)) * 255)):02X}" for c in rgb)


def rgb_to_oklab(rgb) -> tuple[float, float, float]:
    r, g, b = (_to_linear(c) for c in rgb)
    l_ = math.copysign(abs(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b) ** (1 / 3), 1)
    m_ = math.copysign(abs(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b) ** (1 / 3), 1)
    s_ = math.copysign(abs(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b) ** (1 / 3), 1)
    return (0.2104542553 * l_ + 0.7936177850 * m_ - 0.0040720468 * s_,
            1.9779984951 * l_ - 2.4285922050 * m_ + 0.4505937099 * s_,
            0.0259040371 * l_ + 0.7827717662 * m_ - 0.8086757660 * s_)


def oklab_to_linear(lab) -> tuple[float, float, float]:
    L, a, b = lab
    l_ = L + 0.3963377774 * a + 0.2158037573 * b
    m_ = L - 0.1055613458 * a - 0.0638541728 * b
    s_ = L - 0.0894841775 * a - 1.2914855480 * b
    l, m, s = l_ ** 3, m_ ** 3, s_ ** 3
    return (4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
            -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
            -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s)


def oklab_to_rgb(lab) -> tuple[float, float, float]:
    return tuple(_to_srgb(min(1.0, max(0.0, c))) for c in oklab_to_linear(lab))


def is_brownish(hex_colour: str) -> bool:
    """True for the muddy brown/olive range: HSL hue 20-60 degrees with lightness < 45% or saturation < 40%."""
    r, g, b = hex_to_rgb(hex_colour)
    hi, lo = max(r, g, b), min(r, g, b)
    light = (hi + lo) / 2
    d = hi - lo
    if d == 0:
        return False
    sat = d / (1 - abs(2 * light - 1)) if 0 < light < 1 else 0.0
    if hi == r:
        hue = 60 * (((g - b) / d) % 6)
    elif hi == g:
        hue = 60 * ((b - r) / d + 2)
    else:
        hue = 60 * ((r - g) / d + 4)
    return BROWN_HUE[0] <= hue <= BROWN_HUE[1] and (light < BROWN_MIN_L or sat < BROWN_MIN_S)


def lightness(hex_colour: str) -> float:
    """OKLab lightness, 0 (black) .. 1 (white)."""
    return rgb_to_oklab(hex_to_rgb(hex_colour))[0]


def delta_e(h1: str, h2: str) -> float:
    """Distance in OKLab (about 0.02 is just noticeable)."""
    a, b = rgb_to_oklab(hex_to_rgb(h1)), rgb_to_oklab(hex_to_rgb(h2))
    return math.dist(a, b)


def _in_gamut(lab, eps: float = 1e-4) -> bool:
    return all(-eps <= c <= 1 + eps for c in oklab_to_linear(lab))


def _with_lightness(lab, L: float) -> tuple[float, float, float]:
    """`lab` with lightness L; chroma reduced (hue kept) until it fits in sRGB."""
    _l, a, b = lab
    if _in_gamut((L, a, b)):
        return (L, a, b)
    lo, hi = 0.0, 1.0
    for _ in range(22):
        mid = (lo + hi) / 2
        if _in_gamut((L, a * mid, b * mid)):
            lo = mid
        else:
            hi = mid
    return (L, a * lo, b * lo)


def _hex_at(lab, L: float) -> str:
    """The colour of `lab` at lightness L; warm colours that would come out brown or olive are made lighter."""
    h = rgb_to_hex(oklab_to_rgb(_with_lightness(lab, L)))
    while is_brownish(h) and L < 0.98:
        L += 0.01
        h = rgb_to_hex(oklab_to_rgb(_with_lightness(lab, L)))
    return h


def _sample(labs, t: float):
    """The gradient through the stops (in OKLab) at t in 0..1."""
    if len(labs) == 1:
        return labs[0]
    x = min(1.0, max(0.0, t)) * (len(labs) - 1)
    k = min(int(x), len(labs) - 2)
    f = x - k
    return tuple(p + (q - p) * f for p, q in zip(labs[k], labs[k + 1]))


def clean_stops(stops, min_stops: int = 1, max_stops: int = MAX_STOPS) -> tuple[str, ...]:
    """Upper-case '#RRGGBB' stops; ValueError when there are too few, too many or one is not a colour."""
    if isinstance(stops, str) or not isinstance(stops, (list, tuple)):
        raise ValueError("colour stops must be a list")
    out = []
    for s in stops:
        if not isinstance(s, str) or not _HEX_RE.match(s.strip()):
            raise ValueError(f"not a #RRGGBB colour: {s!r}")
        out.append(s.strip().upper())
    if not min_stops <= len(out) <= max_stops:
        raise ValueError(f"a colour scheme has {min_stops} to {max_stops} colours (got {len(out)})")
    return tuple(out)


@lru_cache(maxsize=128)
def _gradient(stops: tuple, n: int, light: bool) -> tuple:
    labs = [rgb_to_oklab(hex_to_rgb(s)) for s in stops]
    l_lo, l_hi = L_RAMP_LIGHT if light else L_RAMP_DARK
    out: list[str] = []
    seen: set[str] = set()
    prev_l = None
    for i in range(n):
        t = 0.5 if n == 1 else i / (n - 1)
        L = l_lo + (l_hi - l_lo) * t
        if prev_l is not None:                         # a lifted (non-brown) colour keeps the ramp rising
            L = min(0.97, max(L, prev_l + 0.002))
        lab = _sample(labs, t)
        h = _hex_at(lab, L)
        # never two the same: step the lightness up a hair (keeps the ramp's direction), then try down
        step = 0
        while h in seen and step < 60:
            step += 1
            dL = 0.0015 * ((step + 1) // 2) * (1 if step % 2 else -1)
            h = _hex_at(lab, min(0.99, max(0.02, L + dL)))
        if h in seen:                                  # last resort: walk one channel by one step
            r, g, b = (int(h[k:k + 2], 16) for k in (1, 3, 5))
            options = (f"#{r:02X}{g:02X}{v:02X}" for d in range(1, 256) for v in (b + d, b - d) if 0 <= v <= 255)
            h = next(x for x in options if x not in seen)
        seen.add(h)
        out.append(h)
        prev_l = lightness(h)
    return tuple(out)


def gradient_colours(stops, n: int, light: bool = False) -> list[str]:
    """n distinct colours along the gradient, darkest first, with the lightness ramp of the theme."""
    n = int(n)
    if n <= 0:
        return []
    return list(_gradient(clean_stops(stops, 1, 16), n, bool(light)))


def colours_by_rank(stops, fcs, light: bool = False) -> list[str]:
    """One colour per band (in the bands' own order) by frequency rank: the lowest band the darkest colour.
    Equal frequencies keep their list order."""
    fcs = list(fcs)
    ramp = gradient_colours(stops, len(fcs), light)
    order = sorted(range(len(fcs)), key=lambda i: (fcs[i], i))
    out = [""] * len(fcs)
    for rank, i in enumerate(order):
        out[i] = ramp[rank]
    return out


def ink_for(hex_colour: str) -> str:
    """Dark or white digits, whichever reads better on the colour."""
    return INK_DARK if lightness(hex_colour) >= 0.66 else INK_LIGHT


# ---------------------------------------------------------------------------------------------- schemes on disk
def state_path() -> Path:
    from . import squig
    return Path(squig.CONFIG_DIR) / "band-colours.json"


def default_state() -> dict:
    return {"scheme": DEFAULT_SCHEME, "custom": list(BUILTIN_SCHEMES[DEFAULT_SCHEME][:MAX_STOPS:2]), "saved": {}}


def clean_name(name) -> str:
    name = " ".join(str(name).split())[:MAX_NAME]
    if not name:
        raise ValueError("give the colours a name")
    if name in BUILTIN_SCHEMES or name.casefold() == CUSTOM.casefold():
        raise ValueError(f"“{name}” is a built-in scheme: choose another name")
    return name


def clean_state(raw) -> dict:
    """A usable state from whatever was read: bad parts are replaced by the defaults."""
    state = default_state()
    if not isinstance(raw, dict):
        return state
    try:
        state["custom"] = list(clean_stops(raw.get("custom"), MIN_STOPS))
    except ValueError:
        pass
    saved = raw.get("saved")
    if isinstance(saved, dict):
        for name, stops in saved.items():
            try:
                state["saved"][clean_name(name)] = list(clean_stops(stops, MIN_STOPS))
            except ValueError:
                continue
    scheme = raw.get("scheme")
    if isinstance(scheme, str) and (scheme in BUILTIN_SCHEMES or scheme == CUSTOM or scheme in state["saved"]):
        state["scheme"] = scheme
    return state


WHAT = "the band colours"


class _State(dict):
    """A state that remembers what was on disk when it was read or saved (`base`), so saving it writes only what the
    user changed since: another app's saved schemes stay, and a deleted one stays deleted."""
    base: dict


def _copy(state: dict) -> dict:
    return json.loads(json.dumps(state))


def load_state(path=None) -> dict:
    p = Path(path) if path is not None else state_path()
    try:
        raw = safe_file.read_bytes(p)
        state = _State(default_state() if raw is None else clean_state(safe_file.parse_json(raw)))
    except (OSError, ValueError):
        state = _State(default_state())
    state.base = _copy(state)
    return state


def _parse(raw: bytes) -> tuple[dict, bool]:
    """(the state, whether saving it would leave out something the file holds)."""
    data = safe_file.parse_json(raw)
    if not isinstance(data, dict):
        raise ValueError("not a band colour file")
    state = clean_state(data)

    def text(value) -> str:     # colours may be written in either case
        return json.dumps(value).casefold()
    return state, any(k not in state or text(v) != text(state[k]) for k, v in data.items())


def _merge(disk: dict, mine: dict, base: dict) -> dict:
    out = _copy(disk)
    for key in ("scheme", "custom"):
        if mine[key] != base[key]:
            out[key] = mine[key]
    for name in base["saved"]:
        if name not in mine["saved"]:
            out["saved"].pop(name, None)
    for name, stops in mine["saved"].items():
        if base["saved"].get(name) != stops:
            out["saved"][name] = stops
    chosen = mine["scheme"]
    if chosen != base["scheme"] and chosen in mine["saved"]:     # just chosen here, though another app deleted it
        out["saved"].setdefault(chosen, mine["saved"][chosen])
    return clean_state(out)


def save_state(state: dict, path=None) -> bool:
    """Save what changed in `state` into the file as it is now, and bring `state` up to date with it. False (nothing
    raised) when the file cannot be read or written; it is then left as it was."""
    p = Path(path) if path is not None else state_path()
    mine = clean_state(state)
    try:
        with safe_file.editing(p, WHAT, _parse) as (found, raw):
            if found is not None:
                disk, left_out = found
                if left_out:        # from a newer version, or edited by hand
                    safe_file.keep_copy(p, raw)
                mine = _merge(disk, mine, getattr(state, "base", None) or default_state())
            safe_file.save(p, WHAT, json.dumps(mine, indent=1).encode("utf-8"))
    except OSError:
        return False
    state.update(_copy(mine))
    if isinstance(state, _State):
        state.base = mine
    return True


def change_state(change, path=None) -> dict:
    """Load, change and save inside the file's lock; returns the state as saved. `change(state)` edits it and raises
    ValueError to refuse (nothing is written); OSError with a message for people when the file can't be saved."""
    p = Path(path) if path is not None else state_path()

    def parse(raw):
        state, left_out = _parse(raw)
        return state, raw if left_out else None

    with safe_file.editing(p, WHAT, parse) as (found, _raw):
        state, keep = found if found is not None else (default_state(), None)
        before = _copy(state)
        change(state)
        if state != before:
            if keep is not None:        # from a newer version, or edited by hand
                safe_file.keep_copy(p, keep)
            safe_file.save(p, WHAT, json.dumps(state, indent=1).encode("utf-8"))
    return state


def merge(raw: bytes, path=None) -> tuple[int, int]:
    """Add another colour file's saved schemes under names that are free here; its chosen colours are taken over only
    when there is no colour file here yet. (1 when something changed, how many schemes could not be read); ValueError
    when it isn't a colour file."""
    p = Path(path) if path is not None else state_path()
    other = _parse(raw)[0]
    listed = safe_file.parse_json(raw).get("saved")
    bad = len(listed) - len(other["saved"]) if isinstance(listed, dict) else 0
    fresh = safe_file.read_bytes(p) is None
    changed = []

    def change(state):
        before = _copy(state)
        for name, stops in other["saved"].items():
            state["saved"].setdefault(name, stops)
        if fresh:
            state["scheme"], state["custom"] = other["scheme"], other["custom"]
        changed.append(state != before)
    change_state(change, p)
    return int(changed[0]), max(0, bad)


def scheme_names(state: dict) -> list[str]:
    """Built-ins, then the saved ones (in the order saved), then Custom."""
    return list(BUILTIN_SCHEMES) + list(state.get("saved", {})) + [CUSTOM]


def stops_for(state: dict, name: str | None = None) -> tuple[str, ...]:
    name = state.get("scheme", DEFAULT_SCHEME) if name is None else name
    if name in BUILTIN_SCHEMES:
        return BUILTIN_SCHEMES[name]
    if name == CUSTOM:
        return tuple(state.get("custom") or default_state()["custom"])
    if name in state.get("saved", {}):
        return tuple(state["saved"][name])
    return BUILTIN_SCHEMES[DEFAULT_SCHEME]


def save_scheme(state: dict, name, stops) -> str:
    """Store `stops` under `name` (replacing one of that name) and make it the current scheme; returns the name."""
    name = clean_name(name)
    state.setdefault("saved", {})[name] = list(clean_stops(stops, MIN_STOPS))
    state["scheme"] = name
    return name


def delete_scheme(state: dict, name: str) -> bool:
    """Forget a saved scheme; the current one falls back to the default when it was that one."""
    if name not in state.get("saved", {}):
        return False
    del state["saved"][name]
    if state.get("scheme") == name:
        state["scheme"] = DEFAULT_SCHEME
    return True


def stops_for_editing(state: dict) -> list[str]:
    """Starting stops for the custom picker: the current scheme's, thinned to at most MAX_STOPS (at least two)."""
    stops = list(stops_for(state))
    if len(stops) > MAX_STOPS:
        idx = [round(k * (len(stops) - 1) / (MAX_STOPS - 1)) for k in range(MAX_STOPS)]
        stops = [stops[k] for k in idx]
    if len(stops) < MIN_STOPS:
        stops = stops + stops
    return stops


# ---------------------------------------------------------------------------------------------- randomise
RANDOM_STOPS = (2, 4)
RANDOM_SAT = (0.60, 0.90)
RANDOM_LIGHT = (0.50, 0.70)
RANDOM_HUE_STEP = (40.0, 120.0)   # degrees between neighbouring stops, so the stops are spaced in hue


def random_stops(rng=None) -> list[str]:
    """A pleasant random gradient: 2-4 stops spaced in hue, HSL saturation 60-90%, lightness 50-70%, never brown
    (is_brownish). `rng` is a random.Random (seed it for a repeatable result)."""
    import colorsys
    import random as _random
    rng = rng or _random.Random()
    n = rng.randint(*RANDOM_STOPS)
    for _ in range(200):
        hue = rng.uniform(0, 360)
        sign = rng.choice((-1, 1))
        out = []
        for _k in range(n):
            s, l = rng.uniform(*RANDOM_SAT), rng.uniform(*RANDOM_LIGHT)
            r, g, b = colorsys.hls_to_rgb((hue % 360) / 360, l, s)
            out.append(rgb_to_hex((r, g, b)))
            hue += sign * rng.uniform(*RANDOM_HUE_STEP)
        if not any(is_brownish(c) for c in out):
            return out
    return list(BUILTIN_SCHEMES[DEFAULT_SCHEME])
