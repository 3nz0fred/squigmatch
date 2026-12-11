"""The look: a macOS / iOS style (system colours, rounded cards, pill controls) in three themes.

Every colour the interface uses is defined here, so the graph, the widgets and the style sheet agree.

Themes: "dark" (the original), "black" (true black, for OLED screens) and "light" (Apple light).
`set_theme()` makes one the active theme: the colours below become that theme's colours. It must run before
any window is built; SquigMatch restarts to change theme, so the windows never see a half-changed palette.
"""
from __future__ import annotations

import sys
from functools import lru_cache
from types import SimpleNamespace

THEMES = ("dark", "black", "light")
THEME_LABELS = {"dark": "Dark", "black": "True black", "light": "Light"}
DEFAULT_THEME = "dark"

# Colours shared by every theme (the accents are the same on dark and black; light has its own values).
_DARK = {
    "BG": "#0E0E11", "CARD": "#1C1C1E", "CARD_BORDER": "#2A2A2D", "FILL": "#2C2C2E", "FILL_HOVER": "#3A3A3C",
    "FILL_PRESSED": "#48484A", "SEPARATOR": "#38383A", "TEXT": "#F5F5F7", "TEXT_2": "#AEAEB2",
    "TEXT_3": "#7C7C80", "ACCENT": "#0A84FF", "ACCENT_HOVER": "#409CFF", "GREEN": "#30D158",
    "ORANGE": "#FF9F0A", "YELLOW": "#FFD60A", "RED": "#FF453A", "PINK": "#FF375F", "PURPLE": "#BF5AF2",
    "TEAL": "#64D2FF", "INDIGO": "#5E5CE6",
    "INK": "#FFFFFF",                 # overlays and hairlines: white on dark, black on light
    "SEGMENT_ON": "#636366", "SEGMENT_ON_TEXT": "#FFFFFF",   # the selected segment / tab
    "ON_ACCENT": "#FFFFFF",           # text on an accent-coloured button
    # the Glass backdrop's blob colours (Glass only; the Current style sheet never reads them). A generated colour
    # theme sets them to its own primary / secondary / tertiary roles (themes.to_windows_palette)
    "GLASS_PRIMARY": "#0A84FF", "GLASS_SECONDARY": "#64D2FF", "GLASS_TERTIARY": "#FF375F",
}
_BLACK = dict(_DARK, BG="#000000", CARD="#0A0A0A", CARD_BORDER="#1F1F1F", FILL="#1A1A1A", FILL_HOVER="#262626",
              FILL_PRESSED="#333336", SEPARATOR="#1F1F1F", SEGMENT_ON="#3A3A3C")
_LIGHT = {
    "BG": "#F2F2F7", "CARD": "#FFFFFF", "CARD_BORDER": "#E5E5EA", "FILL": "#E9E9EE", "FILL_HOVER": "#DCDCE1",
    "FILL_PRESSED": "#CFCFD6", "SEPARATOR": "#D1D1D6", "TEXT": "#1C1C1E", "TEXT_2": "#6C6C70",
    "TEXT_3": "#8E8E93", "ACCENT": "#007AFF", "ACCENT_HOVER": "#0064D6", "GREEN": "#34C759",
    "ORANGE": "#FF9500", "YELLOW": "#FFCC00", "RED": "#FF3B30", "PINK": "#FF2D55", "PURPLE": "#AF52DE",
    "TEAL": "#30B0C7", "INDIGO": "#5856D6", "INK": "#000000", "SEGMENT_ON": "#FFFFFF",
    "SEGMENT_ON_TEXT": "#1C1C1E", "ON_ACCENT": "#FFFFFF",
    "GLASS_PRIMARY": "#007AFF", "GLASS_SECONDARY": "#30B0C7", "GLASS_TERTIARY": "#FF2D55",
}
PALETTES = {"dark": _DARK, "black": _BLACK, "light": _LIGHT}
# Generated themes (a preset or a custom theme drawn from a seed colour): id -> (base theme it is drawn in, colours).
# ui/themes.py makes the colours; register_theme() adds them, then set_theme(id) works like for the three above.
_GENERATED: dict = {}


def register_theme(theme_id: str, family: str, colours: dict) -> None:
    """Add a generated theme. `family` ("dark", "black" or "light") is the base it is drawn in: code that only needs
    to know dark from light reads THEME, which is the family."""
    if family not in PALETTES:
        raise ValueError(f"unknown base theme {family!r}")
    _GENERATED[theme_id] = (family, dict(PALETTES[family], **colours))


def palette(name: str) -> dict:
    """All colours of one theme, including the curve colours derived from the accents."""
    if name in _GENERATED:
        p = dict(_GENERATED[name][1])
    elif name in PALETTES:
        p = dict(PALETTES[name])
    else:
        raise ValueError(f"unknown theme {name!r}")
    p.update(SOURCE=p["TEAL"], TARGET=p["ORANGE"], POST=p["GREEN"], EQ=p["PURPLE"], ERROR=p["RED"])
    p["SIDE_COLOUR"] = {"source": p["SOURCE"], "target": p["TARGET"]}
    return p


def set_theme(name: str) -> None:
    """Make `name` the active theme: the module-level colour names (BG, TEXT, ACCENT, ...) change to it."""
    global THEME, THEME_ID
    colours = palette(name)
    globals().update(colours)
    THEME = _GENERATED[name][0] if name in _GENERATED else name
    THEME_ID = name


THEME = DEFAULT_THEME     # the base theme in use: "dark", "black" or "light" (a generated theme reports its base)
THEME_ID = DEFAULT_THEME  # the theme itself: the same, or a generated theme's id
# The names the rest of the code reads. They start with the default theme's values; set_theme() overwrites them.
_NAMES = ("BG CARD CARD_BORDER FILL FILL_HOVER FILL_PRESSED SEPARATOR TEXT TEXT_2 TEXT_3 ACCENT ACCENT_HOVER "
          "GREEN ORANGE YELLOW RED PINK PURPLE TEAL INDIGO INK SEGMENT_ON SEGMENT_ON_TEXT ON_ACCENT "
          "SOURCE TARGET POST EQ ERROR").split()
_p = palette(DEFAULT_THEME)
(BG, CARD, CARD_BORDER, FILL, FILL_HOVER, FILL_PRESSED, SEPARATOR, TEXT, TEXT_2, TEXT_3, ACCENT, ACCENT_HOVER,
 GREEN, ORANGE, YELLOW, RED, PINK, PURPLE, TEAL, INDIGO, INK, SEGMENT_ON, SEGMENT_ON_TEXT, ON_ACCENT,
 SOURCE, TARGET, POST, EQ, ERROR) = (_p[k] for k in _NAMES)
SIDE_COLOUR = _p["SIDE_COLOUR"]

FONT = "Segoe UI Variable Text" if sys.platform == "win32" else "SF Pro Text"
FONT_DISPLAY = "Segoe UI Variable Display" if sys.platform == "win32" else "SF Pro Display"
FONT_MONO = "Cascadia Mono" if sys.platform == "win32" else "SF Mono"
FONT_STACK = f"'{FONT}', 'Segoe UI', 'Helvetica Neue', sans-serif"


def rgba(hex_colour: str, alpha: float) -> str:
    """'#RRGGBB' + 0..1 alpha -> 'rgba(r, g, b, a)' for style sheets."""
    h = hex_colour.lstrip("#")
    r, g, b = (int(h[i:i + 2], 16) for i in (0, 2, 4))
    return f"rgba({r}, {g}, {b}, {alpha:.3f})"


def hexa(hex_colour: str, alpha: float) -> str:
    """'#RRGGBB' + 0..1 alpha -> '#RRGGBBAA' (what pyqtgraph reads)."""
    return f"{hex_colour}{int(round(alpha * 255)):02x}"


def stylesheet(p: dict, style_name: str = "current") -> str:
    """The application style sheet for the colours in `p` (a dict from palette()). `style_name` "glass" gives the
    frosted-panel look (when its values are available); anything else gives the current look, unchanged."""
    qss = _current_qss(p)
    if style_name == "glass":
        glass = _glass_values()
        if glass is not None:
            return _glass_qss(qss, SimpleNamespace(**p), glass, glass_panel_alpha_for(p))
    return qss


def _current_qss(p: dict) -> str:
    c = SimpleNamespace(**p)
    return f"""
* {{ font-family: {FONT_STACK}; font-size: 13px; color: {c.TEXT}; }}
QMainWindow, QDialog {{ background: {c.BG}; }}
QWidget {{ background: transparent; }}
QMainWindow > QWidget, QDialog {{ background: {c.BG}; }}
QTabWidget#root, QTabWidget#root > QStackedWidget {{ background: {c.BG}; }}
QToolTip {{ background: {c.FILL}; color: {c.TEXT}; border: 1px solid {c.SEPARATOR}; border-radius: 6px; padding: 5px 8px; }}

/* cards */
QFrame#card {{ background: {c.CARD}; border: 1px solid {c.CARD_BORDER}; border-radius: 14px; }}
QLabel#cardTitle {{ font-family: '{FONT_DISPLAY}', '{FONT}', 'Segoe UI'; font-size: 15px; font-weight: 600; }}
QLabel#caption {{ color: {c.TEXT_3}; font-size: 12px; }}
QLabel#secondary {{ color: {c.TEXT_2}; }}
QLabel#sectionLabel {{ color: {c.TEXT_2}; font-size: 12px; font-weight: 600; }}
QLabel#pill {{ background: {c.FILL}; color: {c.TEXT_2}; border-radius: 9px; padding: 2px 9px; font-size: 11px; font-weight: 600; }}
QLabel#warning {{ color: {c.ORANGE}; }}
QLabel#danger {{ color: {c.RED}; font-weight: 600; }}
QLabel#placebo {{ color: {c.PURPLE}; font-weight: 600; }}
QLabel#statValue {{ font-family: '{FONT_DISPLAY}', '{FONT}', 'Segoe UI'; font-size: 20px; font-weight: 600; }}
QLabel#statLabel {{ color: {c.TEXT_3}; font-size: 11px; font-weight: 600; }}
QFrame#stat {{ background: {c.FILL}; border-radius: 10px; }}
QFrame#separator {{ background: {c.SEPARATOR}; max-height: 1px; min-height: 1px; border: none; }}

/* text fields and boxes */
QLineEdit, QComboBox, QSpinBox, QDoubleSpinBox {{
    background: {c.FILL}; border: 1px solid transparent; border-radius: 8px; padding: 5px 9px; min-height: 20px;
    selection-background-color: {c.ACCENT}; }}
QLineEdit:hover, QComboBox:hover, QSpinBox:hover, QDoubleSpinBox:hover {{ background: {c.FILL_HOVER}; }}
QLineEdit:focus, QSpinBox:focus, QDoubleSpinBox:focus {{ border: 1px solid {c.ACCENT}; background: {c.FILL}; }}
QLineEdit#search {{ border-radius: 10px; padding: 7px 12px; font-size: 14px; }}
QLineEdit:disabled, QComboBox:disabled, QSpinBox:disabled, QDoubleSpinBox:disabled {{ color: {c.TEXT_3}; background: {c.CARD}; }}
QComboBox::drop-down {{ border: none; width: 22px; }}
QComboBox::down-arrow {{ image: url(__CHEVRON__); width: 10px; height: 10px; margin-right: 8px; }}
QComboBox QAbstractItemView {{ background: {c.FILL}; border: 1px solid {c.SEPARATOR}; border-radius: 8px; padding: 4px;
    selection-background-color: {c.ACCENT}; outline: none; }}
QSpinBox::up-button, QSpinBox::down-button, QDoubleSpinBox::up-button, QDoubleSpinBox::down-button {{ width: 0; border: none; }}
QPlainTextEdit, QListWidget, QTableWidget, QTableView {{
    background: {c.FILL}; border: none; border-radius: 10px; padding: 4px; selection-background-color: {rgba(c.ACCENT, 0.45)};
    alternate-background-color: {rgba(c.INK, 0.025)}; }}
QPlainTextEdit {{ font-family: '{FONT_MONO}', Consolas, monospace; font-size: 12px; }}
QTableWidget, QTableView {{ gridline-color: transparent; }}
QTableWidget::item, QTableView::item {{ padding: 3px 6px; border-bottom: 1px solid {rgba(c.INK, 0.05)}; }}
QHeaderView {{ background: transparent; }}
QHeaderView::section {{ background: transparent; color: {c.TEXT_3}; padding: 5px 6px; border: none;
    border-bottom: 1px solid {c.SEPARATOR}; font-size: 11px; font-weight: 600; }}
QTableCornerButton::section {{ background: transparent; border: none; }}

/* buttons */
QPushButton, QToolButton {{ background: {c.FILL}; border: none; border-radius: 8px; padding: 6px 13px; font-weight: 500; }}
QPushButton:hover, QToolButton:hover {{ background: {c.FILL_HOVER}; }}
QPushButton:pressed, QToolButton:pressed {{ background: {c.FILL_PRESSED}; }}
QPushButton:disabled, QToolButton:disabled {{ color: {c.TEXT_3}; background: {rgba(c.FILL, 0.6)}; }}
QPushButton#primary, QPushButton#start {{ background: {c.ACCENT}; color: {c.ON_ACCENT}; font-weight: 600; }}
QPushButton#primary:hover, QPushButton#start:hover {{ background: {c.ACCENT_HOVER}; }}
QPushButton#primary:disabled, QPushButton#start:disabled {{ background: {rgba(c.ACCENT, 0.3)}; color: {rgba(c.ON_ACCENT, 0.5)}; }}
QPushButton#start {{ font-size: 14px; padding: 10px 18px; border-radius: 10px; }}
QPushButton#stop {{ background: {rgba(c.RED, 0.16)}; color: {c.RED}; font-weight: 600; font-size: 14px; padding: 10px 18px;
    border-radius: 10px; }}
QPushButton#stop:hover {{ background: {rgba(c.RED, 0.26)}; }}
QPushButton#stop:disabled {{ background: {rgba(c.FILL, 0.6)}; color: {c.TEXT_3}; }}
QPushButton#tinted {{ background: {rgba(c.ACCENT, 0.16)}; color: {c.ACCENT_HOVER}; font-weight: 600; }}
QPushButton#tinted:hover {{ background: {rgba(c.ACCENT, 0.26)}; }}
QPushButton#plain, QToolButton#plain {{ background: transparent; color: {c.ACCENT_HOVER}; padding: 6px 8px; }}
QPushButton#plain:hover, QToolButton#plain:hover {{ background: {rgba(c.ACCENT, 0.12)}; }}
QPushButton#round {{ background: {c.FILL}; border-radius: 17px; min-width: 34px; max-width: 34px; min-height: 34px;
    max-height: 34px; padding: 0; font-size: 16px; }}
QPushButton#round:hover {{ background: {c.FILL_HOVER}; }}
QToolButton#star[on="true"] {{ color: {c.YELLOW}; }}
QToolButton#mine[on="true"] {{ color: {c.GREEN}; }}
QPushButton#chip {{ background: transparent; border: 1px solid {c.SEPARATOR}; border-radius: 13px; padding: 3px 11px;
    color: {c.TEXT_2}; font-size: 12px; }}
QPushButton#chip:checked {{ background: {c.FILL}; border: 1px solid {c.FILL}; color: {c.TEXT}; }}
QPushButton#chip:hover {{ border: 1px solid {c.TEXT_3}; }}

/* segmented control */
QFrame#segmented {{ background: {c.FILL}; border-radius: 9px; }}
QPushButton#segment {{ background: transparent; border-radius: 7px; padding: 4px 10px; color: {c.TEXT_2}; font-weight: 500; }}
QPushButton#segment:hover {{ color: {c.TEXT}; }}
QPushButton#segment:checked {{ background: {c.SEGMENT_ON}; color: {c.SEGMENT_ON_TEXT}; font-weight: 600; }}
QPushButton#segment[placebo="true"] {{ color: {rgba(c.PURPLE, 0.85)}; }}
QPushButton#segment[placebo="true"]:checked {{ background: {c.PURPLE}; color: white; }}

/* top-level tabs: a centred segmented control */
QTabWidget::pane {{ border: none; }}
QTabWidget::tab-bar {{ alignment: center; }}
QTabBar {{ background: transparent; }}
QTabBar::tab {{ background: {c.FILL}; color: {c.TEXT_2}; padding: 6px 26px; margin: 8px 0 4px 0; border: none; font-weight: 600; }}
QTabBar::tab:first {{ border-top-left-radius: 9px; border-bottom-left-radius: 9px; }}
QTabBar::tab:last {{ border-top-right-radius: 9px; border-bottom-right-radius: 9px; }}
QTabBar::tab:only-one {{ border-radius: 9px; }}
QTabBar::tab:selected {{ background: {c.SEGMENT_ON}; color: {c.SEGMENT_ON_TEXT}; }}
QTabBar::tab:hover:!selected {{ color: {c.TEXT}; }}
QTabWidget#inner QTabBar::tab {{ padding: 4px 16px; margin: 0 0 8px 0; font-size: 12px; }}

/* progress, scroll bars, splitter */
QProgressBar {{ background: {c.FILL}; border: none; border-radius: 2px; max-height: 4px; min-height: 4px; }}
QProgressBar::chunk {{ background: {c.ACCENT}; border-radius: 2px; }}
QScrollArea {{ border: none; }}
QScrollBar:vertical {{ background: transparent; width: 10px; margin: 2px; }}
QScrollBar::handle:vertical {{ background: {rgba(c.INK, 0.18)}; border-radius: 3px; min-height: 30px; margin: 0 2px; }}
QScrollBar::handle:vertical:hover {{ background: {rgba(c.INK, 0.32)}; }}
QScrollBar:horizontal {{ background: transparent; height: 10px; margin: 2px; }}
QScrollBar::handle:horizontal {{ background: {rgba(c.INK, 0.18)}; border-radius: 3px; min-width: 30px; margin: 2px 0; }}
QScrollBar::add-line, QScrollBar::sub-line {{ width: 0; height: 0; }}
QScrollBar::add-page, QScrollBar::sub-page {{ background: transparent; }}
QSplitter::handle {{ background: transparent; width: 12px; }}
QMenu {{ background: {c.FILL}; border: 1px solid {c.SEPARATOR}; border-radius: 8px; padding: 4px; }}
QMenu::item {{ padding: 5px 14px; border-radius: 5px; }}
QMenu::item:selected {{ background: {c.ACCENT}; }}
QMessageBox, QInputDialog {{ background: {c.CARD}; }}
QCheckBox {{ spacing: 8px; }}
QCheckBox::indicator {{ width: 16px; height: 16px; border-radius: 5px; background: {c.FILL_HOVER}; }}
QCheckBox::indicator:checked {{ background: {c.ACCENT}; }}
"""


# ---- the optional Glass style (values: squigmatch/data/styles.json, via glass_spec)
STYLE_ID = "current"


def _glass_values() -> dict | None:
    from . import glass_spec
    return glass_spec.glass_values()


def set_style(name: str) -> None:
    """Make `name` ("current" or "glass") the active style; an unknown name, or Glass without its values, is "current"."""
    global STYLE_ID
    from . import glass_spec
    STYLE_ID = "glass" if name == "glass" and "glass" in glass_spec.STYLES and _glass_values() is not None else "current"


def is_glass() -> bool:
    return STYLE_ID == "glass"


def glass_blob_colours(p: dict | None = None) -> list[str]:
    """The backdrop blob colours of palette `p`, in the order of the blobs in styles.json (each role goes through
    glass_spec.blob_colour_key: GLASS_PRIMARY / _SECONDARY / _TERTIARY)."""
    from . import glass_spec
    p = p or palette(THEME_ID)
    return [p[glass_spec.blob_colour_key(b[0])] for b in _glass_values()["backdrop"]["blobs"]]


@lru_cache(maxsize=64)
def _peak_cached(text: str, blobs: tuple, bg: str, start: float) -> float:
    from . import glass_spec
    return glass_spec.backdrop_peak_alpha([text], list(blobs), bg, start=start)


def backdrop_peak_alpha_for(p: dict) -> float:
    """The strongest the blobs may be painted so body text (TEXT) keeps 4.5:1 over every blob; it starts at the first
    backdrop stop in styles.json. Other text on the window sits on frosted strips (#glassStrip), not on the blobs."""
    return _peak_cached(p["TEXT"], tuple(glass_blob_colours(p)), p["BG"], float(_glass_values()["backdrop"]["stops"][0]))


def backdrop_peak_alpha() -> float:
    """backdrop_peak_alpha_for the active theme."""
    return backdrop_peak_alpha_for(palette(THEME_ID))


def glass_backdrop_colours(p: dict | None = None) -> list[str]:
    """The colours text on a frosted panel can sit over: each blob as painted at its peak over the window colour,
    and the plain window colour."""
    from . import glass_spec
    p = p or palette(THEME_ID)
    peak = backdrop_peak_alpha_for(p)
    return [glass_spec.composite(b, peak, p["BG"]) for b in glass_blob_colours(p)] + [p["BG"]]


def glass_panel_alpha_for(p: dict, light: bool | None = None) -> float:
    """The panel alpha for palette `p`: the family's start value, raised until the text reads on every backdrop colour
    as painted. Light vs dark is the theme's own family (never computed from the colours); `light` overrides the
    active theme's family."""
    from . import glass_spec
    glass = _glass_values()
    if light is None:
        light = THEME == "light"
    start = glass["panel_alpha_light" if light else "panel_alpha_dark"]
    return glass_spec.safe_panel_alpha(p["TEXT"], p["CARD"], glass_backdrop_colours(p), start)


def glass_strip_alpha_for(p: dict, light: bool | None = None) -> float:
    """The alpha of the frosted strips (rows of text on the window) for palette `p`: like the panel alpha but for every
    colour the strips carry (TEXT, TEXT_2, ACCENT, ACCENT_HOVER; the caption is drawn in TEXT_2 on a strip), each
    skipped if it already fails 4.5:1 on the plain window colour."""
    from . import glass_spec
    glass = _glass_values()
    if light is None:
        light = THEME == "light"
    start = glass["panel_alpha_light" if light else "panel_alpha_dark"]
    return glass_spec.strip_alpha([p["TEXT"], p["TEXT_2"], p["ACCENT"], p["ACCENT_HOVER"]], p["CARD"],
                                  glass_backdrop_colours(p), p["BG"], start)


def glass_status_pill_alpha_for(p: dict, light: bool | None = None) -> float:
    """The alpha of the BG-coloured pill behind a status label on a strip (the rig warning: ORANGE, or RED when it is
    an error): each colour reads min(4.5, its contrast on the plain window) over every painted blob, so it is never
    worse than in Current; the cap is 1.00 (the plain window colour)."""
    from . import glass_spec
    glass = _glass_values()
    if light is None:
        light = THEME == "light"
    start = glass["panel_alpha_light" if light else "panel_alpha_dark"]
    return glass_spec.status_pill_alpha([p["ORANGE"], p["RED"]], p["BG"], glass_backdrop_colours(p), start)


def glass_status_pill_alpha() -> float:
    """glass_status_pill_alpha_for the active theme."""
    return glass_status_pill_alpha_for(palette(THEME_ID))


def glass_strip_alpha() -> float:
    """glass_strip_alpha_for the active theme."""
    return glass_strip_alpha_for(palette(THEME_ID))


def glass_panel_alpha() -> float:
    """The contrast-safe panel alpha for the active theme."""
    return glass_panel_alpha_for(palette(THEME_ID))


def _glass_qss(qss: str, c, g: dict, a: float) -> str:
    """The current style sheet with frosted (translucent) panels, a glass edge and larger corners."""
    r = int(g["radius_px"])
    edge_colour = c.INK if THEME == "light" else "#FFFFFF"      # white edge on the dark family, INK on the light one
    edge = rgba(edge_colour, g["edge_alpha"])
    top = rgba("#FFFFFF", g["top_highlight_alpha"])
    panel, fill = rgba(c.CARD, a), rgba(c.FILL, a)
    swaps = [
        (f"QMainWindow, QDialog {{ background: {c.BG}; }}", "QMainWindow, QDialog { background: transparent; }"),
        (f"QMainWindow > QWidget, QDialog {{ background: {c.BG}; }}",
         "QMainWindow > QWidget, QDialog { background: transparent; }"),
        (f"QTabWidget#root, QTabWidget#root > QStackedWidget {{ background: {c.BG}; }}",
         "QTabWidget#root, QTabWidget#root > QStackedWidget { background: transparent; }"),
        (f"QFrame#card {{ background: {c.CARD}; border: 1px solid {c.CARD_BORDER}; border-radius: 14px; }}",
         f"QFrame#card {{ background: {panel}; border: 1px solid {edge}; border-top: 1px solid {top}; "
         f"border-radius: {r}px; }}"),
        (f"QLabel#pill {{ background: {c.FILL};", f"QLabel#pill {{ background: {fill};"),
        (f"QFrame#stat {{ background: {c.FILL}; border-radius: 10px; }}",
         f"QFrame#stat {{ background: {fill}; border: 1px solid {edge}; border-top: 1px solid {top}; "
         f"border-radius: {r}px; }}"),
        (f"    background: {c.FILL}; border: 1px solid transparent; border-radius: 8px; padding: 5px 9px;",
         f"    background: {fill}; border: 1px solid {edge}; border-radius: 8px; padding: 5px 9px;"),
        (f"QFrame#segmented {{ background: {c.FILL};", f"QFrame#segmented {{ background: {fill};"),
        (f"QTabBar::tab {{ background: {c.FILL};", f"QTabBar::tab {{ background: {fill};"),
        (f"QMessageBox, QInputDialog {{ background: {c.CARD}; }}", "QMessageBox, QInputDialog { background: transparent; }"),
    ]
    for old, new in swaps:
        qss = qss.replace(old, new, 1)
    # rows of controls and labels drawn straight on the window (widgets.glass_strip, the main tab bar): frosted like a card
    strip = rgba(c.CARD, glass_strip_alpha_for(vars(c)))
    pill = rgba(c.BG, glass_status_pill_alpha_for(vars(c)))
    return (qss + f"#glassStrip {{ background: {strip}; border: 1px solid {edge}; border-radius: 6px; }}\n"
            f'QLabel[glassPill="true"] {{ background: {pill}; border: 1px solid {edge}; border-radius: 6px; }}\n'
            f"#glassStrip QLabel#caption {{ color: {c.TEXT_2}; }}\n")


def _chevron_file() -> str:
    """The combo-box arrow, as a small SVG file (style sheets can only load images from files)."""
    import tempfile
    from pathlib import Path
    colour = palette(THEME_ID)["TEXT_2"]
    path = Path(tempfile.gettempdir()) / f"squigmatch-chevron-{colour.lstrip('#')}.svg"
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10" viewBox="0 0 10 10">'
           f'<path d="M2 3.5 L5 6.5 L8 3.5" fill="none" stroke="{colour}" stroke-width="1.6" '
           f'stroke-linecap="round" stroke-linejoin="round"/></svg>')
    try:
        if not path.exists() or path.read_text(encoding="utf-8") != svg:
            path.write_text(svg, encoding="utf-8")
    except OSError:
        return ""
    return path.as_posix()


def apply(app, theme: str | None = None, style_name: str | None = None) -> None:
    """Fusion + the active theme's palette + the style sheet, on the whole application (dialogs included).

    `theme` (optional) is passed to set_theme first; `style_name` (optional) to set_style. Applying a second time does nothing.
    """
    from PyQt6.QtGui import QColor, QFont, QPalette

    if getattr(app, "_squigmatch_styled", False):
        return
    if theme is not None:
        set_theme(theme)
    if style_name is not None:
        set_style(style_name)
    app.setStyle("Fusion")
    pal = QPalette()
    roles = {QPalette.ColorRole.Window: BG, QPalette.ColorRole.WindowText: TEXT, QPalette.ColorRole.Base: FILL,
             QPalette.ColorRole.AlternateBase: CARD, QPalette.ColorRole.Text: TEXT, QPalette.ColorRole.Button: FILL,
             QPalette.ColorRole.ButtonText: TEXT, QPalette.ColorRole.Highlight: ACCENT,
             QPalette.ColorRole.HighlightedText: ON_ACCENT, QPalette.ColorRole.ToolTipBase: FILL,
             QPalette.ColorRole.ToolTipText: TEXT, QPalette.ColorRole.PlaceholderText: TEXT_3,
             QPalette.ColorRole.Link: ACCENT_HOVER}
    for role, colour in roles.items():
        pal.setColor(role, QColor(colour))
    pal.setColor(QPalette.ColorGroup.Disabled, QPalette.ColorRole.Text, QColor(TEXT_3))
    pal.setColor(QPalette.ColorGroup.Disabled, QPalette.ColorRole.ButtonText, QColor(TEXT_3))
    app.setPalette(pal)
    font = QFont(FONT)
    font.setPointSizeF(10)
    app.setFont(font)
    app.setStyleSheet(stylesheet(palette(THEME_ID), STYLE_ID).replace("__CHEVRON__", _chevron_file()))
    app._squigmatch_styled = True


def dark_title_bar(widget) -> None:
    """Windows 11: the title bar follows the theme. Dark and true black darken it (coloured like the window);
    the light theme asks for the normal light frame, so it does not stay dark when the system is dark."""
    if sys.platform != "win32":
        return
    try:
        import ctypes
        hwnd = int(widget.winId())
        dwm = ctypes.windll.dwmapi
        if THEME in ("dark", "black"):
            on = ctypes.c_int(1)
            dwm.DwmSetWindowAttribute(hwnd, 20, ctypes.byref(on), ctypes.sizeof(on))      # immersive dark mode
            h = palette(THEME_ID)["BG"].lstrip("#")
            colour = ctypes.c_uint(int(h[4:6] + h[2:4] + h[0:2], 16))                    # COLORREF is 0x00BBGGRR
        else:
            off = ctypes.c_int(0)
            dwm.DwmSetWindowAttribute(hwnd, 20, ctypes.byref(off), ctypes.sizeof(off))
            colour = ctypes.c_uint(0xFFFFFFFF)                                           # DWMWA_COLOR_DEFAULT
        dwm.DwmSetWindowAttribute(hwnd, 35, ctypes.byref(colour), ctypes.sizeof(colour))  # caption colour
    except (AttributeError, OSError):
        pass
