"""Per-user interface settings, kept in CONFIG_DIR/ui.json (pure Python, no Qt).

A missing or corrupt file means defaults; writes go to a temp file that then replaces ui.json, so a crash
mid-write never leaves a half-written file behind.
"""
from __future__ import annotations

import colorsys
import json
import os
import random
import re
import tempfile
from pathlib import Path

from .. import squig
from . import style

GRAPH_KEYS = ("target", "source", "post", "eq", "error")
_HEX = re.compile(r"^#[0-9a-fA-F]{6}$")


def ui_path() -> Path:
    return Path(squig.CONFIG_DIR) / "ui.json"


def load_ui() -> dict:
    """The whole ui.json as a dict; anything unreadable or not a JSON object gives {}."""
    try:
        data = json.loads(ui_path().read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    return data if isinstance(data, dict) else {}


def save_ui(data: dict) -> bool:
    """Write ui.json atomically (temp file, then os.replace). Returns False if the disk refused."""
    path = ui_path()
    tmp = None
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        fd, tmp = tempfile.mkstemp(dir=str(path.parent), prefix=".ui-", suffix=".tmp")
        with os.fdopen(fd, "w", encoding="utf-8") as fh:
            json.dump(data, fh, indent=2)
        os.replace(tmp, path)
        return True
    except OSError:
        if tmp is not None:
            try:
                os.remove(tmp)
            except OSError:
                pass
        return False


# ---- graph curve colours
def default_graph_colours() -> dict:
    """The colours from style.py, as lower-case '#rrggbb' (the form the settings file uses)."""
    return {k: c.lower() for k, c in (("target", style.TARGET), ("source", style.SOURCE), ("post", style.POST),
                                      ("eq", style.EQ), ("error", style.ERROR))}


def clean_graph_colours(raw) -> dict:
    """Keep every valid '#rrggbb' entry; anything else falls back to the default for that curve."""
    base = default_graph_colours()
    if not isinstance(raw, dict):
        return base
    for key in GRAPH_KEYS:
        value = raw.get(key)
        if isinstance(value, str) and _HEX.match(value):
            base[key] = value.lower()
    return base


def load_graph_colours() -> dict:
    return clean_graph_colours(load_ui().get("graph_colours"))


def save_graph_colours(colours: dict) -> bool:
    data = load_ui()
    data["graph_colours"] = clean_graph_colours(colours)
    return save_ui(data)


def random_graph_colours(rng: random.Random | None = None) -> dict:
    """Five pleasant colours: hues spaced 0.2 apart round the wheel (with a little jitter), fixed
    lightness and saturation for a dark background, handed out to the curves in random order."""
    rng = rng or random.Random()
    start = rng.random()
    hues = [(start + i / len(GRAPH_KEYS) + rng.uniform(-0.04, 0.04)) % 1.0 for i in range(len(GRAPH_KEYS))]
    rng.shuffle(hues)
    out = {}
    for key, hue in zip(GRAPH_KEYS, hues):
        r, g, b = colorsys.hls_to_rgb(hue, 0.65, 0.8)
        out[key] = "#{:02x}{:02x}{:02x}".format(round(r * 255), round(g * 255), round(b * 255))
    return out
