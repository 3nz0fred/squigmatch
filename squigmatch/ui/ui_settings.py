"""Per-user interface settings, kept in CONFIG_DIR/ui.json (pure Python, no Qt).

A missing or unreadable file means defaults. Every change locks the file, re-reads it and replaces it in one step
(safe_file): a file that can't be read is never saved over, and a damaged one is moved aside first.
"""
from __future__ import annotations

import colorsys
import json
import random
import re
import time
from pathlib import Path

from .. import safe_file, squig
from . import style, themes

GRAPH_KEYS = ("target", "source", "post", "eq", "error")
_HEX = re.compile(r"^#[0-9a-fA-F]{6}$")


def ui_path() -> Path:
    return Path(squig.CONFIG_DIR) / "ui.json"


def _parse(raw: bytes) -> dict:
    data = safe_file.parse_json(raw)
    if not isinstance(data, dict):
        raise ValueError("not a settings file")
    return data


# A window reads and saves on its own thread, many times for one click: after a read that failed or a save that was
# refused, further tries within RETRY_QUIET_S try once and don't wait.
RETRY_QUIET_S = 2.0
_failed: dict = {}       # path -> when it last failed


def _wait(normal):
    return 0.0 if time.monotonic() - _failed.get(ui_path(), float("-inf")) < RETRY_QUIET_S else normal


def read_ui() -> dict | None:
    """load_ui(), but None when the file is there and can't be read (so "nothing saved" is not assumed)."""
    try:
        raw = safe_file.read_bytes(ui_path(), _wait(safe_file.READ_WAIT_S))
        return {} if raw is None else _parse(raw)
    except OSError:
        _failed[ui_path()] = time.monotonic()
        return None
    except ValueError:
        return {}


def load_ui() -> dict:
    """The whole ui.json as a dict; anything unreadable or not a JSON object gives {}."""
    return read_ui() or {}


def keep_copy() -> bool:
    """Keep a numbered copy of ui.json as it is now. False when that couldn't be done."""
    try:
        raw = safe_file.read_bytes(ui_path(), _wait(safe_file.READ_WAIT_S))
        if raw is not None:
            safe_file.keep_copy(ui_path(), raw)
        return True
    except OSError:
        return False


def update_ui(change) -> bool:
    """Apply `change(data)` to what ui.json holds now and save it. False (nothing changed) when it couldn't."""
    try:
        with safe_file.editing(ui_path(), "ui.json", _parse, _wait(None)) as (data, _raw):
            data = {} if data is None else data
            change(data)
            safe_file.save(ui_path(), "ui.json", json.dumps(data, indent=2).encode("utf-8"),
                           _wait(safe_file.REPLACE_WAIT_S))
        return True
    except OSError:
        _failed[ui_path()] = time.monotonic()
        return False


def save_ui(data: dict) -> bool:
    """Replace the whole of ui.json. Returns False if it couldn't."""
    def change(current):
        current.clear()
        current.update(data)
    return update_ui(change)


# ---- graph curve colours
def default_graph_colours() -> dict:
    """The colours from style.py, as lower-case '#rrggbb' (the form the settings file uses)."""
    return {k: c.lower() for k, c in (("target", style.TARGET), ("source", style.SOURCE), ("post", style.POST),
                                      ("eq", style.EQ), ("error", style.CURVE_ERROR))}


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
    return set_setting("graph_colours", clean_graph_colours(colours))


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


# ---- theme, start-up defaults, profiles and updates (all in ui.json, next to the graph colours)
DEFAULT_KIND = "iem"
MAX_BANDS = 100          # the same limit as workspace.MAX_BANDS (ui_settings must not import Qt)


def get_setting(key: str, default=None):
    return load_ui().get(key, default)


def set_setting(key: str, value) -> bool:
    return update_ui(lambda data: data.__setitem__(key, value))


def load_theme() -> str:
    theme = get_setting("theme", style.DEFAULT_THEME)
    return theme if theme in style.THEMES else style.DEFAULT_THEME


def load_style() -> str:
    """The material: "flat" (default; also for anything unknown, and for the "current" saved before it was renamed) or "glass"."""
    return "glass" if get_setting("style", "flat") == "glass" else "flat"


def save_style(name: str) -> bool:
    """Save the material ("flat" or "glass"; "current" is the old name of "flat")."""
    return name in ("flat", "current", "glass") and set_setting("style", "glass" if name == "glass" else "flat")


def save_look(material: str, mode: str, theme_id: str) -> bool:
    """The material, the mode and the colour theme, saved in one write."""
    material = "glass" if material == "glass" else "flat"
    return update_ui(lambda data: data.update(style=material, theme=mode, theme_id=theme_id))


# ---- colour themes: the choice is "theme_id" ("" = the standard colours, a preset's id, or "custom:<name>");
# custom themes are saved in ui.json under "custom_themes" as {name: spec} (see themes.clean_spec)
CUSTOM_PREFIX = "custom:"
MAX_CUSTOM_THEMES = 50


def load_custom_themes(problems: list | None = None) -> dict:
    """The saved custom themes {name: spec}. Entries that cannot be read are skipped (their names are appended to
    `problems`, if given), so a damaged file gives the themes that are fine, or none."""
    raw = get_setting("custom_themes", {})
    if not isinstance(raw, dict):
        if problems is not None:
            problems.append("custom themes")
        return {}
    out = {}
    for name, item in raw.items():
        spec = themes.clean_spec(dict(item, name=name) if isinstance(item, dict) else None)
        if spec is None:
            if problems is not None:
                problems.append(str(name))
            continue
        out[spec["name"]] = {k: v for k, v in spec.items() if k not in ("name", "id")}
        if len(out) >= MAX_CUSTOM_THEMES:
            break
    return out


def save_custom_themes(custom: dict) -> bool:
    return set_setting("custom_themes", custom)


PREVIEW_ID = "preview:make-your-own"
_preview: dict | None = None


def set_preview_theme(spec: dict | None) -> None:
    """Make Make your own's unsaved theme findable as PREVIEW_ID (so style.apply_look can show it live); None clears it."""
    global _preview
    _preview = dict(spec) if spec else None


def find_theme(theme_id: str) -> dict | None:
    """The spec (with 'name') of a preset id or "custom:<name>", or None."""
    if theme_id == PREVIEW_ID:
        return dict(_preview, name="Preview") if _preview else None
    if theme_id.startswith(CUSTOM_PREFIX):
        name = theme_id[len(CUSTOM_PREFIX):]
        spec = load_custom_themes().get(name)
        return dict(spec, name=name) if spec else None
    return next((p for p in themes.load_presets() if p["id"] == theme_id), None)


def _edit_dict(key: str, change) -> bool:
    """change(the dict saved under `key`), as it is in the file now; entries we can't read stay in it."""
    def apply(data):
        value = data.get(key)
        value = value if isinstance(value, dict) else {}
        change(value)
        data[key] = value
    return update_ui(apply)


NOT_SAVED = "The theme could not be saved (the disk refused the write)."


def store_custom_theme(name: str, spec: dict) -> str:
    """Save `spec` as the custom theme `name` (replacing one of that name); every field is kept, "colourfulness" (the
    level Make your own chose) included. Returns "" or a plain reason it was refused."""
    known = load_custom_themes()
    if name not in known and len(known) >= MAX_CUSTOM_THEMES:
        return "That is the most themes SquigMatch keeps. Delete one first."
    kept = {k: v for k, v in spec.items() if k not in ("name", "id", "legacy")}
    return "" if _edit_dict("custom_themes", lambda custom: custom.__setitem__(name, kept)) else NOT_SAVED


def _keys_of(custom: dict, name: str) -> list:
    """The keys in the file that are listed as `name` (themes.clean_spec trims and cuts a name)."""
    return [key for key in custom if str(key).strip()[:40] == name]


def rename_custom_theme(old: str, new: str) -> str:
    """Rename a custom theme (and the saved choice when it was the chosen one). Returns "" or a plain reason."""
    custom = load_custom_themes()
    if old not in custom:
        return "That theme no longer exists."
    if new != old and new in custom:
        return f'A theme called "{new}" already exists. Pick another name.'

    def change(themes_):
        items = [(key, themes_.pop(key)) for key in _keys_of(themes_, old)]
        shown = [item for key, item in items
                 if isinstance(item, dict) and themes.clean_spec(dict(item, name=key))]
        if items:
            themes_[new] = shown[-1] if shown else items[-1][1]      # the one the list showed
    if not _edit_dict("custom_themes", change):
        return NOT_SAVED
    if get_setting("theme_id") == CUSTOM_PREFIX + old:
        save_theme_id(CUSTOM_PREFIX + new)
    return ""


def delete_custom_theme(name: str) -> bool:
    """Delete a custom theme; when it was the chosen one the choice goes back to the standard colours."""
    def change(custom):
        for key in _keys_of(custom, name):
            del custom[key]
    if not _edit_dict("custom_themes", change):
        return False
    if get_setting("theme_id") == CUSTOM_PREFIX + name:
        save_theme_id("")
    return True


def unique_custom_name(base: str) -> str:
    """`base`, or `base 2`, `base 3`... the first not used by a custom theme."""
    names = load_custom_themes()
    name, n = base[:40], 2
    while name in names:
        name = f"{base[:36]} {n}"
        n += 1
    return name


def load_theme_id() -> str:
    value = get_setting("theme_id", "")
    return value if isinstance(value, str) and value and find_theme(value) else ""


def save_theme_id(theme_id: str) -> bool:
    return set_setting("theme_id", theme_id)


def resolve_theme(family: str, colour_theme: str) -> str:
    """The id style.set_theme takes for a mode (`family`: "dark", "black" or "light") and a colour theme id ("" is the
    standard colours): registers a generated theme with `style` first. An id that is not found is the standard colours."""
    spec = find_theme(colour_theme) if colour_theme else None
    if spec is None or spec.get("legacy"):
        return family
    drawn = themes.resolve_family(spec, family)
    theme_id = f"{colour_theme}@{drawn}"
    style.register_theme(theme_id, drawn, themes.to_windows_palette(spec, drawn, style.PALETTES[drawn]),
                         themes.colourfulness(spec))
    return theme_id


def active_theme() -> str:
    """The theme to start with: registers the chosen colour theme (if any) with `style` and returns the name for
    style.apply(). Without a colour theme (or with Default) this is the Dark / True black / Light choice. An
    unreadable saved theme falls back to "default" so startup never lands on illegible text."""
    family = load_theme()
    theme_id = load_theme_id()
    if theme_id:
        spec = find_theme(theme_id)
        if spec is not None and not spec.get("legacy") and not themes.readable(spec, load_style(), family):
            save_theme_id("default")
            theme_id = "default"
    return resolve_theme(family, theme_id)


def clean_defaults(raw) -> dict:
    """Start-up defaults: which tab opens, the device, bands and three switches. Bad entries fall back."""
    raw = raw if isinstance(raw, dict) else {}
    tab = raw.get("tab") if raw.get("tab") in (squig.KIND_IEM, squig.KIND_HEADPHONE) else DEFAULT_KIND
    device = raw.get("device") if isinstance(raw.get("device"), str) else ""
    bands = raw.get("bands")
    bands = bands if isinstance(bands, int) and not isinstance(bands, bool) and 1 <= bands <= MAX_BANDS else 10

    def flag(key, default):
        value = raw.get(key)
        return value if isinstance(value, bool) else default
    return {"tab": tab, "device": device, "bands": bands, "max_out": flag("max_out", False),
            "shelves": flag("shelves", True), "smooth": flag("smooth", True)}


def load_defaults() -> dict:
    return clean_defaults(get_setting("defaults"))


def save_defaults(defaults: dict) -> bool:
    return set_setting("defaults", clean_defaults(defaults))


def clean_profiles(raw) -> dict:
    """name -> settings snapshot. Only non-empty names with dict values are kept."""
    if not isinstance(raw, dict):
        return {}
    return {name: snap for name, snap in raw.items()
            if isinstance(name, str) and name.strip() and isinstance(snap, dict)}


def load_profiles() -> dict:
    return clean_profiles(get_setting("profiles"))


def save_profiles(profiles: dict) -> bool:
    return set_setting("profiles", clean_profiles(profiles))


def edit_profiles(change) -> bool:
    """change(profiles) on the profiles in the file now."""
    return _edit_dict("profiles", change)


def load_update_channel() -> str:
    channel = get_setting("update_channel", "stable")
    return channel if channel in ("stable", "beta") else "stable"


def check_updates_on_start() -> bool:
    value = get_setting("check_updates", True)
    return value if isinstance(value, bool) else True


SLOT_NAMING_MODES = ("auto", "manual", "off")


def load_slot_naming_mode() -> str:
    """How Fit / preset writes name hardware slots: 'auto' (shorten & apply), 'manual' (type), or 'off'."""
    value = get_setting("slot_naming_mode", "auto")
    return value if value in SLOT_NAMING_MODES else "auto"


def save_slot_naming_mode(mode: str) -> bool:
    clean = mode if mode in SLOT_NAMING_MODES else "auto"
    return set_setting("slot_naming_mode", clean)
