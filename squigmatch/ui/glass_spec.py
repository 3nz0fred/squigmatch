"""The optional "Glass" visual style: shared values and contrast helpers (pure Python, no Qt).

The values live in `squigmatch/data/styles.json`, which the Android app copies into its assets and mirrors.
"""
from __future__ import annotations

import json
import logging
from functools import lru_cache
from pathlib import Path

log = logging.getLogger(__name__)

STYLES = ("current", "glass")
DATA_FILE = Path(__file__).resolve().parent.parent / "data" / "styles.json"
SCHEMA = 1
MAX_ALPHA = 0.85
MIN_CONTRAST = 4.5

_SCALARS = ("panel_alpha_dark", "panel_alpha_light", "blur_px", "radius_px", "edge_alpha", "top_highlight_alpha",
            "shadow_alpha", "shadow_blur_px")
_GROUPS = {"knob": ("track_alpha", "arc_width_px", "cap_top_alpha", "cap_bottom_alpha"),
           "ball": ("fill_alpha", "rim_px", "highlight_alpha")}


def _num(v) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool)


def _valid_glass(g) -> bool:
    if not isinstance(g, dict) or not all(_num(g.get(k)) for k in _SCALARS):
        return False
    for name, keys in _GROUPS.items():
        sub = g.get(name)
        if not isinstance(sub, dict) or not all(_num(sub.get(k)) for k in keys):
            return False
    blobs = g.get("backdrop_blobs")
    return (isinstance(blobs, list) and bool(blobs)
            and all(isinstance(b, list) and len(b) == 4 and isinstance(b[0], str) and all(_num(x) for x in b[1:])
                    for b in blobs))


def load_styles(path: Path | None = None) -> dict:
    """{"current": {}, "glass": {...}}; on any problem, log a warning and return {"current": {}}."""
    p = path or DATA_FILE
    try:
        data = json.loads(Path(p).read_text(encoding="utf-8"))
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


def _lin(c: float) -> float:
    return c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4


def _luminance(hex_: str) -> float:
    r, g, b = (_lin(c) for c in _rgb(hex_))
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def contrast_ratio(fg_hex: str, bg_hex: str) -> float:
    """WCAG 2.x contrast ratio, 1..21."""
    a, b = _luminance(fg_hex), _luminance(bg_hex)
    hi, lo = max(a, b), min(a, b)
    return (hi + 0.05) / (lo + 0.05)


def composite(top_hex: str, alpha: float, under_hex: str) -> str:
    """`top` at `alpha` over opaque `under`, as #RRGGBB."""
    t, u = _rgb(top_hex), _rgb(under_hex)
    return "#" + "".join(f"{round((a * alpha + b * (1 - alpha)) * 255):02X}" for a, b in zip(t, u))


def safe_panel_alpha(text_hex: str, panel_hex: str, backdrop_hexes: list[str], start: float) -> float:
    """Raise the panel alpha in 0.05 steps (max 0.85) until the text reads at 4.5:1 over every backdrop colour."""
    a = start
    while a < MAX_ALPHA - 1e-9:
        if all(contrast_ratio(text_hex, composite(panel_hex, a, b)) >= MIN_CONTRAST for b in backdrop_hexes):
            return a
        a = round(a + 0.05, 2)
    return MAX_ALPHA
