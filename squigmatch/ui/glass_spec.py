"""The optional "Glass" visual style: shared values and contrast helpers (pure Python, no Qt).

The values live in `squigmatch/data/styles.json`, which the Android app copies into its assets and mirrors.
"""
from __future__ import annotations

import json
import logging
from functools import lru_cache
from pathlib import Path

from .. import data_files

# One luminance / contrast formula for the whole app (sRGB threshold 0.04045), defined in themes.py.
from .themes import contrast_ratio, luminance  # noqa: F401

log = logging.getLogger(__name__)

STYLES = ("current", "glass")
DATA_FILE = Path(__file__).resolve().parent.parent / "data" / "styles.json"
SCHEMA = 1
MAX_ALPHA = 0.85
MIN_CONTRAST = 4.5

_SCALARS = ("panel_alpha_dark", "panel_alpha_light", "blur_px", "radius_px", "edge_alpha", "top_highlight_alpha",
            "shadow_alpha", "shadow_blur_px", "plot_alpha_min", "chip_alpha_min")
_GROUPS = {
    "knob": ("track_alpha", "arc_width_px", "cap_top_alpha", "cap_bottom_alpha", "design_px", "arc_min_px",
             "arc_radius", "cap_radius", "arc_start_deg", "arc_sweep_deg", "track_light_factor", "cap_rim_px",
             "cap_rim_alpha_dark", "cap_rim_alpha_light", "hover_alpha", "drag_alpha", "highlight_alpha",
             "highlight_dy", "highlight_rx", "highlight_ry", "pointer_radius", "pointer_dot_px",
             "pointer_dot_min_px"),
    "ball": ("fill_alpha", "rim_px", "highlight_alpha", "highlight_x", "highlight_y", "highlight_radius",
             "disabled_fill_alpha", "rim_alpha_dark", "rim_alpha_light", "chip_rim_alpha", "chip_highlight_factor")}
# Backdrop blob roles -> the Glass palette keys (style.py: GLASS_PRIMARY / _SECONDARY / _TERTIARY). The one mapping.
BLOB_COLOUR_KEYS = {"primary": "GLASS_PRIMARY", "secondary": "GLASS_SECONDARY", "tertiary": "GLASS_TERTIARY"}


def blob_colour_key(role: str) -> str:
    """The palette key a backdrop blob role maps to (an unknown role uses GLASS_PRIMARY)."""
    return BLOB_COLOUR_KEYS.get(role, "GLASS_PRIMARY")


def _num(v) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool)


def _valid_backdrop(b) -> bool:
    if not isinstance(b, dict):
        return False
    blobs, stops = b.get("blobs"), b.get("stops")
    return (isinstance(blobs, list) and bool(blobs)
            and all(isinstance(x, list) and len(x) == 4 and isinstance(x[0], str) and all(_num(n) for n in x[1:])
                    for x in blobs)
            and isinstance(stops, list) and len(stops) == 3 and all(_num(n) for n in stops)
            and isinstance(b.get("wash_cap"), list) and len(b["wash_cap"]) == 4 and all(_num(n) for n in b["wash_cap"])
            and isinstance(b.get("radius_basis"), str) and _num(b.get("blur_factor")))


def _valid_glass(g) -> bool:
    if not isinstance(g, dict) or not all(_num(g.get(k)) for k in _SCALARS):
        return False
    for name, keys in _GROUPS.items():
        sub = g.get(name)
        if not isinstance(sub, dict) or not all(_num(sub.get(k)) for k in keys):
            return False
    return _valid_backdrop(g.get("backdrop"))


def load_styles(path: Path | None = None) -> dict:
    """{"current": {}, "glass": {...}}; on any problem, log a warning and return {"current": {}}."""
    p = path or DATA_FILE
    try:
        text = Path(path).read_text(encoding="utf-8") if path else data_files.read_text("styles.json")
        data = json.loads(text)
        if data.get("schema") != SCHEMA:
            raise ValueError(f"unsupported schema {data.get('schema')!r}")
        glass = data["styles"]["glass"]
        if not _valid_glass(glass):
            raise ValueError("glass values are incomplete")
        return {"current": {}, "glass": glass}
    except (OSError, ValueError, KeyError, TypeError, AttributeError) as e:
        log.warning("Glass style unavailable (%s: %s); using the current style", p, e)
        return {"current": {}}


@lru_cache(maxsize=1)
def glass_values() -> dict | None:
    """The Glass values, or None when styles.json is missing or broken."""
    return load_styles().get("glass")


def _rgb(hex_: str) -> tuple[float, float, float]:
    h = hex_.lstrip("#")
    return tuple(int(h[i:i + 2], 16) / 255 for i in (0, 2, 4))


def composite(top_hex: str, alpha: float, under_hex: str) -> str:
    """`top` at `alpha` over opaque `under`, as #RRGGBB."""
    t, u = _rgb(top_hex), _rgb(under_hex)
    return "#" + "".join(f"{round((a * alpha + b * (1 - alpha)) * 255):02X}" for a, b in zip(t, u))


def wash_start(backdrop: dict, level: int) -> float:
    """Where the backdrop peak search starts for colourfulness `level` (0-3): the first stop, capped by wash_cap[level]."""
    caps = backdrop["wash_cap"]
    return min(float(backdrop["stops"][0]), float(caps[max(0, min(len(caps) - 1, int(level)))]))


def backdrop_peak_alpha(text_hexes: list[str], blob_hexes: list[str], bg_hex: str, start: float = 0.55,
                        floor: float = 0.10) -> float:
    """The strongest blob alpha (from `start` down in 0.05 steps, rounded to 2 dp, to `floor`) at which every text
    colour reads at 4.5:1 over every blob painted at that alpha on `bg_hex`. A text colour that already fails on
    plain `bg` is skipped (that predates the style); `floor` if nothing passes."""
    texts = [t for t in text_hexes if contrast_ratio(t, bg_hex) >= MIN_CONTRAST]
    a = start
    while a > floor + 1e-9:
        if all(contrast_ratio(t, composite(b, a, bg_hex)) >= MIN_CONTRAST for t in texts for b in blob_hexes):
            return a
        a = round(a - 0.05, 2)
    return floor


def strip_alpha(text_hexes: list[str], panel_hex: str, backdrop_hexes: list[str], bg_hex: str, start: float) -> float:
    """The alpha of a frosted strip (a row of text drawn on the window): the largest safe_panel_alpha over every text
    colour the strip carries, so each reads 4.5:1 over every backdrop colour. A text colour that already fails 4.5:1 on
    plain `bg_hex` is skipped (that predates the style); if every colour is skipped the result is `start`."""
    texts = [t for t in text_hexes if contrast_ratio(t, bg_hex) >= MIN_CONTRAST]
    return max([safe_panel_alpha(t, panel_hex, backdrop_hexes, start) for t in texts] + [start])


def status_pill_alpha(text_hexes: list[str], bg_hex: str, backdrop_hexes: list[str], start: float) -> float:
    """The alpha of the pill (filled with the window colour `bg_hex`) behind a status label drawn on a strip. Each text
    colour needs min(4.5, its contrast on plain bg) over every backdrop colour, so it is never worse than on the plain
    window (Current); the alpha rises from `start` in 0.05 steps (each step rounded to 2 dp) until every text colour
    has it. At 1.00 the pill is the plain window colour, so the loop stops there and returns 1.0 untested."""
    need = [(t, min(MIN_CONTRAST, contrast_ratio(t, bg_hex))) for t in text_hexes]
    a = start
    while a < 1.0 - 1e-9:
        if all(contrast_ratio(t, composite(bg_hex, a, b)) >= n for t, n in need for b in backdrop_hexes):
            return a
        a = round(a + 0.05, 2)
    return 1.0


def safe_panel_alpha(text_hex: str, panel_hex: str, backdrop_hexes: list[str], start: float) -> float:
    """Raise the panel alpha in 0.05 steps (max 0.85) until the text reads at 4.5:1 over every backdrop colour."""
    a = start
    while a < MAX_ALPHA - 1e-9:
        if all(contrast_ratio(text_hex, composite(panel_hex, a, b)) >= MIN_CONTRAST for b in backdrop_hexes):
            return a
        a = round(a + 0.05, 2)
    return MAX_ALPHA
