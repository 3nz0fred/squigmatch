"""Colour themes generated from a seed colour: one algorithm shared with the Android app.

The preset themes and golden test values live in `squigmatch/data/themes.json`; the Android app copies that file
into its assets at build time and has the same generator (TonalPalette.kt), checked against the golden values.

The algorithm ("HSL tonal palettes"; a documented simplification of Material 3's HCT):

* A tonal palette has a hue and an HSL saturation. Its colour at tone T (0 black .. 100 white) is the colour of that
  hue and saturation whose CIE L* equals T, found by bisection on the HSL lightness. So a tone is a real perceptual
  lightness: tone 40 on tone 100 gives about 5.7:1 contrast, which is what the role tables below rely on.
* The roles (primary, containers, surfaces, outline...) are fixed tones of five palettes (primary, secondary,
  tertiary, neutral, neutral variant) plus the error palette, with the tone tables for light and dark and the
  contrast level (standard, medium, high) below.
* The seed colour gives the primary hue and saturation; a secondary or tertiary seed replaces those palettes'
  hue and saturation. "colourful" saturates the palettes and tints the neutrals (so surfaces are visibly coloured),
  "mono" has no saturation at all.

This module must not import Qt (it is read before the interface loads).
"""
from __future__ import annotations

import json
import re
from pathlib import Path

from .. import data_files

DATA_FILE = Path(__file__).resolve().parent.parent / "data" / "themes.json"
HEX = re.compile(r"^#[0-9a-fA-F]{6}$")
CONTRASTS = ("standard", "medium", "high")
MODES = ("system", "light", "dark")
VARIANTS = ("standard", "colourful", "mono")

ROLE_NAMES = (
    "primary onPrimary primaryContainer onPrimaryContainer secondary onSecondary secondaryContainer "
    "onSecondaryContainer tertiary onTertiary tertiaryContainer onTertiaryContainer error onError errorContainer "
    "onErrorContainer background onBackground surface onSurface surfaceVariant onSurfaceVariant outline "
    "outlineVariant surfaceDim surfaceBright surfaceContainerLowest surfaceContainerLow surfaceContainer "
    "surfaceContainerHigh surfaceContainerHighest inverseSurface inverseOnSurface inversePrimary surfaceTint scrim"
).split()


# ---- colour maths
def hex_to_rgb(h: str) -> tuple[float, float, float]:
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) / 255 for i in (0, 2, 4))


def rgb_to_hex(r: float, g: float, b: float) -> str:
    return "#{:02X}{:02X}{:02X}".format(*(max(0, min(255, int(round(c * 255)))) for c in (r, g, b)))


def hsl_to_rgb(h: float, s: float, l: float) -> tuple[float, float, float]:
    """h in degrees, s and l in 0..1."""
    h = (h % 360.0) / 360.0
    q = l * (1 + s) if l < 0.5 else l + s - l * s
    p = 2 * l - q

    def channel(t: float) -> float:
        t %= 1.0
        if t < 1 / 6:
            return p + (q - p) * 6 * t
        if t < 1 / 2:
            return q
        if t < 2 / 3:
            return p + (q - p) * (2 / 3 - t) * 6
        return p

    return channel(h + 1 / 3), channel(h), channel(h - 1 / 3)


def rgb_to_hsl(r: float, g: float, b: float) -> tuple[float, float, float]:
    mx, mn = max(r, g, b), min(r, g, b)
    l = (mx + mn) / 2
    if mx == mn:
        return 0.0, 0.0, l
    d = mx - mn
    s = d / (2 - mx - mn) if l > 0.5 else d / (mx + mn)
    if mx == r:
        h = (g - b) / d + (6 if g < b else 0)
    elif mx == g:
        h = (b - r) / d + 2
    else:
        h = (r - g) / d + 4
    return h * 60.0, s, l


def _linear(c: float) -> float:
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def luminance(hex_colour: str) -> float:
    r, g, b = (_linear(c) for c in hex_to_rgb(hex_colour))
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def lstar(y: float) -> float:
    return 116 * (y ** (1 / 3)) - 16 if y > 216 / 24389 else y * 24389 / 27


def contrast_ratio(a: str, b: str) -> float:
    la, lb = luminance(a), luminance(b)
    hi, lo = max(la, lb), min(la, lb)
    return (hi + 0.05) / (lo + 0.05)


def tone_hex(hue: float, sat: float, tone: float) -> str:
    """The colour of `hue` and HSL saturation `sat` whose CIE L* is `tone`."""
    if tone <= 0:
        return "#000000"
    if tone >= 100:
        return "#FFFFFF"
    lo, hi = 0.0, 1.0
    for _ in range(40):
        mid = (lo + hi) / 2
        r, g, b = hsl_to_rgb(hue, sat, mid)
        y = 0.2126 * _linear(r) + 0.7152 * _linear(g) + 0.0722 * _linear(b)
        if lstar(y) < tone:
            lo = mid
        else:
            hi = mid
    return rgb_to_hex(*hsl_to_rgb(hue, sat, (lo + hi) / 2))


# ---- the role tables: index = contrast level (standard, medium, high)
_LIGHT = {"primary": (40, 32, 24), "primaryContainer": (90, 86, 82), "onContainer": (10, 8, 4),
          "onSurface": (10, 8, 2), "onSurfaceVariant": (30, 25, 15), "outline": (50, 42, 30)}
_DARK = {"primary": (80, 85, 92), "primaryContainer": (30, 26, 22), "onContainer": (90, 94, 98),
         "onSurface": (90, 94, 98), "onSurfaceVariant": (80, 85, 92), "outline": (60, 70, 80)}
# Surface tones: surface, lowest, low, container, high, highest, dim, bright
_SURF = {
    ("standard", False): (98, 100, 96, 94, 92, 90, 87, 98),
    ("colourful", False): (95, 98, 92, 89, 85, 81, 80, 96),
    ("standard", True): (6, 4, 10, 12, 17, 22, 6, 24),
    ("colourful", True): (12, 8, 16, 20, 26, 32, 10, 34),
}
_BLACK = (0, 0, 4, 8, 12, 16, 0, 20)


def clean_hex(value, default: str | None = None) -> str | None:
    return value.upper() if isinstance(value, str) and HEX.match(value) else default


def clean_spec(raw) -> dict | None:
    """A theme spec from untrusted JSON: {name, seed, secondary?, tertiary?, contrast, mode, trueBlack, variant}.
    Returns None when there is no usable seed colour; other bad fields fall back to their defaults."""
    if not isinstance(raw, dict):
        return None
    seed = clean_hex(raw.get("seed"))
    name = raw.get("name")
    if seed is None or not isinstance(name, str) or not name.strip():
        return None
    spec = {"name": name.strip()[:40], "seed": seed,
            "contrast": raw.get("contrast") if raw.get("contrast") in CONTRASTS else "standard",
            "mode": raw.get("mode") if raw.get("mode") in MODES else "system",
            "trueBlack": raw.get("trueBlack") is True,
            "variant": raw.get("variant") if raw.get("variant") in VARIANTS else "standard"}
    for key in ("secondary", "tertiary"):
        value = clean_hex(raw.get(key))
        if value:
            spec[key] = value
    if isinstance(raw.get("id"), str) and raw["id"]:
        spec["id"] = raw["id"][:40]
    level = raw.get("colourfulness")
    if isinstance(level, int) and not isinstance(level, bool) and 0 <= level <= 3:
        spec["colourfulness"] = level          # a preset's level, or one a custom theme saved on purpose (Make your own)
    return spec


def _palettes(spec: dict) -> dict:
    variant = spec.get("variant", "standard")
    h, s, _ = rgb_to_hsl(*hex_to_rgb(spec["seed"]))
    if variant == "mono":
        z = (h, 0.0)
        return {"p": z, "s": z, "t": z, "n": z, "nv": z, "e": (4.0, 0.0)}
    colourful = variant == "colourful"
    p_sat = min(1.0, max(0.6 if colourful else 0.25, s)) if colourful else min(0.9, max(0.25, s))
    out = {"p": (h, p_sat),
           "s": (h + (40 if colourful else 0), p_sat * (0.8 if colourful else 0.4)),
           "t": (h + (-80 if colourful else 60), p_sat * (1.0 if colourful else 0.7)),
           "n": (h, 0.55 if colourful else 0.06),
           "nv": (h, 0.50 if colourful else 0.10),
           "e": (4.0, 0.8)}
    for key, name in (("s", "secondary"), ("t", "tertiary")):
        if name in spec:
            sh, ss, _ = rgb_to_hsl(*hex_to_rgb(spec[name]))
            out[key] = (sh, min(1.0, max(0.6 if colourful else 0.25, ss)) if colourful else min(0.9, max(0.25, ss)))
    return out


def generate_roles(spec: dict, dark: bool, true_black: bool | None = None) -> dict:
    """All colour roles ('#RRGGBB') of `spec` in light or dark. `true_black` defaults to spec['trueBlack']."""
    pal = _palettes(spec)
    c = CONTRASTS.index(spec.get("contrast", "standard"))
    black = (spec.get("trueBlack", False) if true_black is None else true_black) and dark
    t = _DARK if dark else _LIGHT
    variant = "colourful" if spec.get("variant") == "colourful" else "standard"
    surf = _BLACK if black else _SURF[(variant, dark)]
    tone = lambda key, i: t[key][i]  # noqa: E731
    r: dict = {}

    def accent(name, key):
        r[name] = tone_hex(*pal[key], tone("primary", c))
        r["on" + name[0].upper() + name[1:]] = tone_hex(*pal[key], 20 if dark else 100)
        r[name + "Container"] = tone_hex(*pal[key], tone("primaryContainer", c))
        r["on" + name[0].upper() + name[1:] + "Container"] = tone_hex(*pal[key], tone("onContainer", c))

    accent("primary", "p")
    accent("secondary", "s")
    accent("tertiary", "t")
    accent("error", "e")
    n, nv = pal["n"], pal["nv"]
    s_tone, lowest, low, mid, high, highest, dim, bright = surf
    r["background"] = r["surface"] = tone_hex(*n, s_tone)
    r["onBackground"] = r["onSurface"] = tone_hex(*n, tone("onSurface", c))
    r["surfaceVariant"] = tone_hex(*nv, 30 if dark else 90)
    r["onSurfaceVariant"] = tone_hex(*nv, tone("onSurfaceVariant", c))
    r["outline"] = tone_hex(*nv, tone("outline", c))
    r["outlineVariant"] = tone_hex(*nv, 30 if dark else 80)
    r["surfaceDim"] = tone_hex(*n, dim)
    r["surfaceBright"] = tone_hex(*n, bright)
    r["surfaceContainerLowest"] = tone_hex(*n, lowest)
    r["surfaceContainerLow"] = tone_hex(*n, low)
    r["surfaceContainer"] = tone_hex(*n, mid)
    r["surfaceContainerHigh"] = tone_hex(*n, high)
    r["surfaceContainerHighest"] = tone_hex(*n, highest)
    r["inverseSurface"] = tone_hex(*n, 90 if dark else 20)
    r["inverseOnSurface"] = tone_hex(*n, 20 if dark else 95)
    r["inversePrimary"] = tone_hex(*pal["p"], 40 if dark else 80)
    r["surfaceTint"] = r["primary"]
    r["scrim"] = "#000000"
    return r


# ---- presets and the Windows palette
def load_presets(path: Path | None = None) -> list[dict]:
    """The built-in themes from themes.json (each a clean spec with an 'id'; 'legacy' marks the app default)."""
    try:
        text = path.read_text(encoding="utf-8") if path else data_files.read_text("themes.json")
        data = json.loads(text)
        raw = data["presets"]
    except (OSError, ValueError, KeyError, TypeError):
        return []
    out = []
    for item in raw if isinstance(raw, list) else []:
        spec = clean_spec(item)
        if spec and isinstance(item.get("id"), str):
            spec["id"] = item["id"]
            spec["legacy"] = item.get("legacy") is True
            out.append(spec)
    return out


def colourfulness(spec: dict | None) -> int:
    """How colourful a theme is, 0-3 (it only sets how strong the Glass wash may be). A preset says so in themes.json;
    a custom theme (or none) is 1, or 3 when its variant is "colourful"."""
    if not spec:
        return 1
    level = spec.get("colourfulness")
    if isinstance(level, int) and not isinstance(level, bool) and 0 <= level <= 3:
        return level
    return 3 if spec.get("variant") == "colourful" else 1


def mix(a: str, b: str, amount: float) -> str:
    """`a` moved `amount` (0..1) of the way to `b`."""
    ra, rb = hex_to_rgb(a), hex_to_rgb(b)
    return rgb_to_hex(*(x + (y - x) * amount for x, y in zip(ra, rb)))


def resolve_family(spec: dict, family: str) -> str:
    """Which base theme ("dark", "black", "light") a generated theme is drawn in. `family` is the Dark / True black /
    Light choice in Settings; it decides unless the theme itself says light or dark."""
    mode = spec.get("mode", "system")
    if mode == "light" or (mode == "system" and family == "light"):
        return "light"
    return "black" if spec.get("trueBlack") or family == "black" else "dark"


def text_safe(colour: str, text: str, fill: str, ratio: float = 4.5) -> str:
    """`colour` itself when it reads `ratio`:1 on `fill`; otherwise `colour` mixed toward `text` in 0.05 steps until it
    does (so a role keeps its hue where it can, and only the weak ones move)."""
    amount = 0.0
    while amount < 1.0 and contrast_ratio(mix(colour, text, amount), fill) < ratio:
        amount = round(amount + 0.05, 2)
    return mix(colour, text, amount) if amount else colour


def roles_to_palette(roles: dict, family: str, chart: dict) -> dict:
    """The style.py colours for a set of Material `roles` (default_roles or generate_roles) drawn in `family`
    ("dark" / "black" / "light"), with the curve colours from `chart` (default_chart). The one mapper for the
    built-in themes and for every generated theme."""
    r = roles
    dark = family != "light"
    p = dict(
        BG=r["surface"], CARD=r["surfaceContainerLow"], CARD_BORDER=r["outlineVariant"], FILL=r["surfaceContainerHigh"],
        FILL_HOVER=r["surfaceContainerHighest"], FILL_PRESSED=mix(r["surfaceContainerHighest"], r["outline"], 0.3),
        SEPARATOR=r["outlineVariant"], TEXT=r["onSurface"], TEXT_2=r["onSurfaceVariant"], TEXT_3=r["outline"],  # replaced below by a text-safe mix
        ACCENT=r["primary"], ACCENT_HOVER=mix(r["primary"], r["onSurface"], 0.18),
        SEGMENT_ON=r["secondaryContainer"], SEGMENT_ON_TEXT=r["onSecondaryContainer"],
        INK="#FFFFFF" if dark else "#000000", ON_ACCENT=r["onPrimary"],
        GLASS_PRIMARY=r["primary"], GLASS_SECONDARY=r["secondary"], GLASS_TERTIARY=r["tertiary"],   # Glass blobs
        PRIMARY_CONTAINER=r["primaryContainer"], ON_PRIMARY_CONTAINER=r["onPrimaryContainer"],
        SECONDARY_CONTAINER=r["secondaryContainer"], ON_SECONDARY_CONTAINER=r["onSecondaryContainer"],
        TERTIARY=r["tertiary"], TERTIARY_CONTAINER=r["tertiaryContainer"],
        ON_TERTIARY_CONTAINER=r["onTertiaryContainer"], ERROR=r["error"], ERROR_CONTAINER=r["errorContainer"],
        ON_ERROR_CONTAINER=r["onErrorContainer"], OUTLINE=r["outline"],
        SOURCE=chart["source"], TARGET=chart["target"], POST=chart["post"], EQ=chart["eq"],
        CURVE_ERROR=chart["error"],
    )
    # Text-safe variants: the role colour, or the least mix toward TEXT that reads 4.5:1 on FILL (the harder of FILL
    # and CARD). Use these where an accent, warning or error colour draws text or a glyph on FILL or CARD.
    for key, role in (("ACCENT_TEXT", "ACCENT"), ("TERTIARY_TEXT", "TERTIARY"), ("ERROR_TEXT", "ERROR")):
        p[key] = text_safe(p[role], p["TEXT"], p["FILL"])
    # TEXT_3 draws captions, headers and tick labels: the outline role mixed toward TEXT until it reads 4.5:1 on the
    # harder of FILL and the dark band-card top (borders and marks keep the raw role as OUTLINE).
    band_top = mix(p["CARD"], p["INK"], 0.10)
    harder = min((p["FILL"], band_top), key=lambda bg: contrast_ratio(r["outline"], bg))
    p["TEXT_3"] = text_safe(r["outline"], p["TEXT"], harder)
    p["SIDE_COLOUR"] = {"source": p["SOURCE"], "target": p["TARGET"]}
    return p


def to_windows_palette(spec: dict, family: str, base: dict | None = None) -> dict:
    """The style.py colours for `spec` drawn in `family`: generate_roles, then roles_to_palette. `base` is ignored (the
    palette comes from roles alone); it stays in the signature only for the callers that still pass a base palette."""
    roles = generate_roles(spec, family != "light", true_black=(family == "black"))
    return roles_to_palette(roles, family, default_chart(family == "light"))


_DEFAULT_SCHEME: dict | None = None


def _default_scheme() -> dict:
    """squigmatch/data/default_scheme.json (Android's resolved default colours), read once."""
    global _DEFAULT_SCHEME
    if _DEFAULT_SCHEME is None:
        _DEFAULT_SCHEME = json.loads(data_files.read_text("default_scheme.json"))
    return _DEFAULT_SCHEME


def default_roles(family: str) -> dict:
    """The colour roles of Android's default scheme for `family` ("dark", "black" or "light"): the same keys as
    generate_roles. A new dict each call. KeyError for another family."""
    return dict(_default_scheme()["roles"][family])


def default_chart(light: bool) -> dict:
    """Android's default curve colours (target, source, post, eq, error) for a light or a dark surface."""
    return dict(_default_scheme()["chart"]["light" if light else "dark"])


# ---- is a look readable? (pure Python: the gallery hides a theme where this is False, Make your own refuses to save it)
# Every text pair the app paints on Flat surfaces: (text colour, surface colour), palette keys. BAND_TOP is the dark
# band-card top (CARD mixed 10% toward INK).
TEXT_PAIRS = (("TEXT", "BG"), ("TEXT", "CARD"), ("TEXT", "FILL"), ("TEXT_2", "BG"), ("TEXT_2", "CARD"),
              ("TEXT_3", "BG"), ("TEXT_3", "CARD"), ("TEXT_3", "FILL"), ("TEXT_3", "BAND_TOP"),
              ("ON_ACCENT", "ACCENT"), ("SEGMENT_ON_TEXT", "SEGMENT_ON"),
              ("ON_SECONDARY_CONTAINER", "SECONDARY_CONTAINER"), ("ON_TERTIARY_CONTAINER", "TERTIARY_CONTAINER"),
              ("ON_ERROR_CONTAINER", "ERROR_CONTAINER"), ("ERROR", "CARD"),
              ("ON_PRIMARY_CONTAINER", "PRIMARY_CONTAINER"),
              ("ACCENT_TEXT", "FILL"), ("TERTIARY_TEXT", "FILL"), ("ERROR_TEXT", "FILL"),
              ("ACCENT_TEXT", "CARD"), ("TERTIARY_TEXT", "CARD"), ("ERROR_TEXT", "CARD"),
              ("ACCENT", "CARD"), ("TERTIARY", "CARD"), ("TERTIARY", "BG"), ("ERROR", "BG"), ("ACCENT", "BG"))
MATERIALS = ("flat", "glass")
FAMILIES = ("dark", "black", "light")
MIN_TEXT = 4.5
# the text colours drawn on panels, strips and inputs in Glass (style.glass_panel_texts)
_PANEL_TEXTS = ("TEXT", "TEXT_2", "TEXT_3", "ACCENT_TEXT", "TERTIARY_TEXT", "ERROR_TEXT")


def family_for(spec: dict | None, mode: str) -> str:
    """The base ("dark", "black" or "light") `spec` is drawn in for the Mode choice `mode`: the built-in colours (None, or
    the legacy Slate) follow `mode`; a generated theme goes through resolve_family."""
    if not spec or spec.get("legacy"):
        return mode if mode in FAMILIES else "dark"
    return resolve_family(spec, mode)


def palette_for(spec: dict | None, mode: str) -> dict:
    """The style.py palette of `spec` drawn in `mode` ("dark", "black" or "light"): None (or the app's own Slate, the
    "legacy" preset) is the built-in palette, anything else is generated. A theme that says light or dark itself
    (spec["mode"]) is drawn that way whatever `mode` is (resolve_family)."""
    mode = mode if mode in FAMILIES else "dark"
    if not spec or spec.get("legacy"):
        return roles_to_palette(default_roles(mode), mode, default_chart(mode == "light"))
    return to_windows_palette(spec, resolve_family(spec, mode))


def glass_alphas(p: dict, light: bool, level: int) -> dict:
    """The Glass numbers the app works out for palette `p` (pure Python; style.py's *_alpha_for functions give the same):
    the wash peak (capped for colourfulness `level`), the colours text can sit over (`behind`), and the panel, strip and
    status-pill alphas solved over them. Needs the Glass values (styles.json)."""
    from . import glass_spec
    glass = glass_spec.glass_values()
    backdrop = glass["backdrop"]
    blobs = [p[glass_spec.blob_colour_key(b[0])] for b in backdrop["blobs"]]
    peak = glass_spec.backdrop_peak_alpha([p["TEXT"]], blobs, p["BG"], start=glass_spec.wash_start(backdrop, level))
    behind = [glass_spec.composite(b, peak, p["BG"]) for b in blobs] + [p["BG"]]
    start = glass["panel_alpha_light" if light else "panel_alpha_dark"]
    texts = [p[k] for k in _PANEL_TEXTS]
    return {"peak": peak, "behind": behind,
            "panel": glass_spec.strip_alpha(texts, p["CARD"], behind, p["BG"], start),
            "strip": glass_spec.strip_alpha(texts + [p["ACCENT"]], p["CARD"], behind, p["BG"], start),
            "pill": glass_spec.status_pill_alpha([p["TERTIARY"], p["ERROR"]], p["BG"], behind, start)}


def unreadable(spec: dict | None, material: str, mode: str) -> list[str]:
    """What does not read at 4.5:1 for `spec` in `material` ("flat" or "glass") and `mode`, as short plain phrases; an empty
    list means readable. It checks every text pair the app paints on Flat surfaces (TEXT_PAIRS); in Glass also the text
    over the frosted panel, the strips and the status pill at the alphas the app solves, and the text on inputs, segment
    tracks and other FILL surfaces drawn over a panel, each over every backdrop colour. Body text (TEXT) is also
    checked over the bare wash. No text is skipped."""
    from . import glass_spec
    p = palette_for(spec, mode)
    p = dict(p, BAND_TOP=mix(p["CARD"], p["INK"], 0.10))
    bad = [f"{fg} on {bg}" for fg, bg in TEXT_PAIRS if contrast_ratio(p[fg], p[bg]) < MIN_TEXT]
    glass = glass_spec.glass_values() if material == "glass" else None
    if glass is None:
        return bad
    family = family_for(spec, mode)
    a = glass_alphas(p, family == "light", colourfulness(spec))
    behind, panel, strip, pill = a["behind"], a["panel"], a["strip"], a["pill"]

    def over(surface: str, alpha: float, under: list[str]) -> list[str]:
        return [glass_spec.composite(surface, alpha, b) for b in under]

    def check(label: str, names, plain: str, surfaces: list[str], relative: bool = False):
        """Every text in `names` must read 4.5:1 on every one of `surfaces` (no text is skipped: they are text-safe
        colours). `relative` is the status-pill rule: min(4.5, the ratio on the plain window `plain`)."""
        for key in names:
            want = min(MIN_TEXT, contrast_ratio(p[key], plain)) if relative else MIN_TEXT
            if any(contrast_ratio(p[key], s) < want - 1e-9 for s in surfaces):
                bad.append(f"{key} {label}")

    check("over the Glass wash", ("TEXT",), p["BG"], behind)
    check("over a Glass panel", _PANEL_TEXTS, p["BG"], over(p["CARD"], panel, behind))
    check("over a Glass strip", _PANEL_TEXTS + ("ACCENT",), p["BG"], over(p["CARD"], strip, behind))
    check("on the Glass status pill", ("TERTIARY", "ERROR"), p["BG"], over(p["BG"], pill, behind), relative=True)
    fills = [glass_spec.composite(p["FILL"], panel, c) for c in over(p["CARD"], panel, behind)]
    check("on a Glass input or fill", _PANEL_TEXTS, p["FILL"], fills)
    return bad


def readable(spec: dict | None, material: str, mode: str) -> bool:
    """True when every text the app paints reads (4.5:1) for `spec` in `material` and `mode` (see unreadable)."""
    return not unreadable(spec, material, mode)
