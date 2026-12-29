"""The look: Material colour roles (the same ones the Android app uses) drawn as rounded cards and pill controls.

Every colour the interface uses is defined here, so the graph, the widgets and the style sheet agree. Each palette
key names a role by what it means (ACCENT is the primary role, TERTIARY a warning, ERROR an error, ...); no widget
holds a colour literal of its own.

Themes: "dark" (Android's default dark), "black" (true black, for OLED screens) and "light".
`set_theme()` makes one the active theme: the colours below become that theme's colours. `apply_look()` switches the
running app (palette, style sheet, Glass, then `LOOK.changed`); widgets that fix a colour when built restyle on it.
"""
from __future__ import annotations

import sys
from functools import lru_cache
from types import SimpleNamespace

from PyQt6.QtCore import QObject, pyqtSignal
from PyQt6.QtGui import QFont

from . import themes

THEMES = ("dark", "black", "light")
THEME_LABELS = {"dark": "Dark", "black": "True black", "light": "Light"}
DEFAULT_THEME = "dark"

# The three built-in palettes are Android's resolved default schemes (squigmatch/data/default_scheme.json) through
# the same mapper every generated theme uses (themes.roles_to_palette).
PALETTES = {f: themes.roles_to_palette(themes.default_roles(f), f, themes.default_chart(f == "light"))
            for f in THEMES}
# Generated themes (a preset or a custom theme drawn from a seed colour): id -> (base theme it is drawn in, colours).
# ui/themes.py makes the colours; register_theme() adds them, then set_theme(id) works like for the three above.
_GENERATED: dict = {}


def register_theme(theme_id: str, family: str, colours: dict, colourfulness: int = 1) -> None:
    """Add a generated theme. `family` ("dark", "black" or "light") is the base it is drawn in: code that only needs
    to know dark from light reads THEME, which is the family. `colourfulness` (0-3) caps its Glass wash."""
    if family not in PALETTES:
        raise ValueError(f"unknown base theme {family!r}")
    _GENERATED[theme_id] = (family, dict(PALETTES[family], **colours), int(colourfulness))


def colourfulness_of(theme_id: str | None = None) -> int:
    """The colourfulness (0-3) of a theme id (the active theme by default). The built-in Dark / True black / Light take
    the default preset's level, 1."""
    entry = _GENERATED.get(THEME_ID if theme_id is None else theme_id)
    return entry[2] if entry else 1


def palette(name: str) -> dict:
    """All colours of one theme (roles and curve colours), as a new dict."""
    if name in _GENERATED:
        p = dict(_GENERATED[name][1])
    elif name in PALETTES:
        p = dict(PALETTES[name])
    else:
        raise ValueError(f"unknown theme {name!r}")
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
          "INK SEGMENT_ON SEGMENT_ON_TEXT ON_ACCENT "
          "SOURCE TARGET POST EQ CURVE_ERROR GLASS_PRIMARY GLASS_SECONDARY GLASS_TERTIARY PRIMARY_CONTAINER "
          "ON_PRIMARY_CONTAINER SECONDARY_CONTAINER ON_SECONDARY_CONTAINER TERTIARY TERTIARY_CONTAINER "
          "ON_TERTIARY_CONTAINER ERROR ERROR_CONTAINER ON_ERROR_CONTAINER OUTLINE ACCENT_TEXT TERTIARY_TEXT ERROR_TEXT").split()
_p = palette(DEFAULT_THEME)
(BG, CARD, CARD_BORDER, FILL, FILL_HOVER, FILL_PRESSED, SEPARATOR, TEXT, TEXT_2, TEXT_3, ACCENT, ACCENT_HOVER,
 INK, SEGMENT_ON, SEGMENT_ON_TEXT, ON_ACCENT,
 SOURCE, TARGET, POST, EQ, CURVE_ERROR, GLASS_PRIMARY, GLASS_SECONDARY, GLASS_TERTIARY, PRIMARY_CONTAINER,
 ON_PRIMARY_CONTAINER, SECONDARY_CONTAINER, ON_SECONDARY_CONTAINER, TERTIARY, TERTIARY_CONTAINER,
 ON_TERTIARY_CONTAINER, ERROR, ERROR_CONTAINER, ON_ERROR_CONTAINER, OUTLINE, ACCENT_TEXT, TERTIARY_TEXT, ERROR_TEXT) = (_p[k] for k in _NAMES)
SIDE_COLOUR = _p["SIDE_COLOUR"]

# The colours of compared slots on the device tab: Android's CompareColours (shared/device/ui/SharedDeviceParts.kt), same order. Fixed
# colours, not roles: the shown slot is ACCENT and is never in this list.
COMPARE_COLOURS = ("#FF9F43", "#34D399", "#F472B6", "#C084FC", "#22D3EE", "#FECA57")

FONT = "Segoe UI Variable Text" if sys.platform == "win32" else "SF Pro Text"
FONT_DISPLAY = "Segoe UI Variable Display" if sys.platform == "win32" else "SF Pro Display"
FONT_MONO = "Cascadia Mono" if sys.platform == "win32" else "SF Mono"
FONT_STACK = f"'{FONT}', 'Segoe UI', 'Helvetica Neue', sans-serif"

# One set of corner sizes and text sizes for every widget (px). Corners: RADIUS names what is rounded; a button is a pill
# (radius = half its fixed height, declared next to that height in its rule). TRACK_RADIUS are the thin things (a
# progress bar, a scroll-bar handle, a check box mark) that no token fits. TYPE is (size px, weight) by the text's role.
RADIUS = {"panel": 20, "menu": 12, "input": 12, "chip": 8}
GAP = 12   # the space between neighbouring panels and cards, everywhere (layouts and splitter handles alike)
TRACK_RADIUS = {"track": 2, "scrollbar": 3, "check": 4, "slider": 3, "slider_handle": 10}
# Heights (px) of the button classes as they render, from the QSS padding and the 13 px text. Nothing fixes them in the
# style sheet (code sizes some buttons itself); they only give each class its pill radius, half the height.
SEGMENT_PADDING = 10      # horizontal padding (px) of a segment; widgets._SegmentButton reserves the tick inside it
BUTTON_HEIGHT = {"default": 29, "start": 37, "round": 34, "chip": 24, "segment": 25,
                 "showAll": 26, "linkBtn": 21, "legendX": 15}
TYPE = {"heading": (22, 600), "title": (16, 600), "body": (13, 400), "label": (12, 500), "caption": (11, 400)}


def font(role: str) -> QFont:
    """The app font (then Segoe UI, so Qt never settles for a blocky fallback) at a TYPE role's size and weight."""
    size, weight = TYPE[role]
    f = QFont()
    f.setFamilies([FONT, "Segoe UI"])
    f.setPixelSize(size)
    f.setWeight(QFont.Weight(weight))
    return f


def pill(widget, height: int) -> None:
    """Round a button that code sizes itself (setFixedSize / setMinimumHeight) into a pill: radius = half its height."""
    widget.setStyleSheet(f"border-radius: {height // 2}px;")


def type_css(role: str, weight: int | None = None) -> str:
    """The style-sheet text of a TYPE role: its size and weight (`weight` overrides where a selector's weight means more)."""
    size, w = TYPE[role]
    return f"font-size: {size}px; font-weight: {weight or w};"


# Material's state layers: the text colour laid over the fill (hover, pressed), and a disabled control (text at 0.38 on text at 0.12).
STATE = {"hover": 0.08, "pressed": 0.12, "disabled_text": 0.38, "disabled_fill": 0.12}


def state(fill: str, text: str, which: str) -> str:
    """`fill` with its text colour laid over it at the state layer's opacity (which: "hover" or "pressed")."""
    return themes.mix(fill, text, STATE[which])


# "A hint of depth" (Flat and Glass): the values of the mockup the user approved.
DEPTH = {
    "shadow_alpha": {"dark": 0.35, "light": 0.10}, "shadow_blur": 18, "shadow_offset": 6,
    "edge_light": {"dark": 0.05, "light": 0.8},
    "sheen": {"dark": 0.22, "light": 0.18}, "sheen_stop": 0.55,
    "input_top": {"dark": 0.45, "light": 0.10},
    "thumb_shadow": 0.35,
}
MIN_TEXT_CONTRAST = 4.5


def depth_family(bg: str) -> str:
    """"light" for a light window colour, else "dark" (dark and black share their depth values)."""
    return "light" if themes.luminance(bg) > 0.5 else "dark"


def sheen_alpha(accent: str, on_accent: str, family: str) -> float:
    """The white sheen's alpha at the top of a primary button: the design value, lowered (never below 0) just enough
    that the label colour still reaches 4.5:1 over the lightest point of the sheen."""
    a = DEPTH["sheen"][family]
    while a > 0 and themes.contrast_ratio(themes.mix(accent, "#FFFFFF", a), on_accent) < MIN_TEXT_CONTRAST:
        a = max(0.0, round(a - 0.01, 4))
    return a


def sheen(base: str, on: str, family: str) -> str:
    """A QSS background for a filled button: `base` with the sheen over the top, fading out at 55%."""
    a = sheen_alpha(base, on, family)
    if a <= 0:
        return base
    top = themes.mix(base, "#FFFFFF", a)
    return (f"qlineargradient(x1: 0, y1: 0, x2: 0, y2: 1, stop: 0 {top}, stop: {DEPTH['sheen_stop']} {base}, stop: 1 {base})")


def rgba(hex_colour: str, alpha: float) -> str:
    """'#RRGGBB' + 0..1 alpha -> 'rgba(r, g, b, a)' for style sheets."""
    h = hex_colour.lstrip("#")
    r, g, b = (int(h[i:i + 2], 16) for i in (0, 2, 4))
    return f"rgba({r}, {g}, {b}, {alpha:.3f})"


def hexa(hex_colour: str, alpha: float) -> str:
    """'#RRGGBB' + 0..1 alpha -> '#RRGGBBAA' (what pyqtgraph reads)."""
    return f"{hex_colour}{int(round(alpha * 255)):02x}"


def stylesheet(p: dict, style_name: str = "flat") -> str:
    """The application style sheet for the colours in `p` (a dict from palette()). `style_name` "glass" gives the
    frosted-panel look (when its values are available); anything else ("flat", or the old name "current") gives the flat look."""
    qss = _current_qss(p)
    if style_name == "glass":
        glass = _glass_values()
        if glass is not None:
            return _glass_qss(qss, SimpleNamespace(**p), glass, glass_panel_alpha_for(p))
    return qss


def _current_qss(p: dict) -> str:
    c = SimpleNamespace(**p)
    fam = depth_family(c.BG)
    return f"""
* {{ font-family: {FONT_STACK}; font-size: {TYPE['body'][0]}px; color: {c.TEXT}; }}
QMainWindow, QDialog {{ background: {c.BG}; }}
QWidget {{ background: transparent; }}
QMainWindow > QWidget, QDialog {{ background: {c.BG}; }}
QTabWidget#root, QTabWidget#root > QStackedWidget {{ background: {c.BG}; }}
QToolTip {{ background: {c.FILL}; color: {c.TEXT}; border: 1px solid {c.SEPARATOR}; border-radius: {RADIUS['chip']}px; padding: 5px 8px; }}

/* cards */
QFrame#card {{ background: {c.CARD}; border: 1px solid {c.CARD_BORDER}; border-radius: {RADIUS['panel']}px; }}
QFrame#toolbar {{ background: {c.CARD}; border: 1px solid {c.CARD_BORDER}; border-radius: {RADIUS['panel']}px; }}
QLabel#cardTitle {{ font-family: '{FONT_DISPLAY}', '{FONT}', 'Segoe UI'; {type_css('title')} }}
QLabel#caption {{ color: {c.TEXT_3}; {type_css('caption')} }}
QLabel#secondary {{ color: {c.TEXT_2}; }}
QLabel#sectionLabel {{ color: {c.TEXT_2}; {type_css('label', 600)} }}
QLabel#pill {{ background: {c.FILL}; color: {c.TEXT_2}; border-radius: {RADIUS['chip']}px; padding: 2px 9px; {type_css('caption', 600)} }}
QLabel#warning {{ color: {c.TERTIARY_TEXT}; }}
QLabel#danger {{ color: {c.ERROR_TEXT}; font-weight: 600; }}
QLabel#placebo {{ color: {c.TERTIARY_TEXT}; font-weight: 600; }}
QLabel#statValue {{ font-family: '{FONT_DISPLAY}', '{FONT}', 'Segoe UI'; {type_css('heading')} }}
QLabel#statLabel {{ color: {c.TEXT_3}; {type_css('caption', 600)} }}
QFrame#stat {{ background: {c.FILL}; border-radius: {RADIUS['menu']}px; }}
QFrame#separator {{ background: {c.SEPARATOR}; max-height: 1px; min-height: 1px; border: none; }}

/* text fields and boxes */
QLineEdit, QComboBox, QSpinBox, QDoubleSpinBox {{
    background: {c.FILL}; border: 1px solid transparent; border-radius: {RADIUS['input']}px; padding: 5px 9px; min-height: 20px;
    selection-background-color: {c.SECONDARY_CONTAINER}; selection-color: {c.ON_SECONDARY_CONTAINER};
    border-top: 1px solid {rgba('#000000', DEPTH['input_top'][fam])}; }}
QLineEdit:hover, QComboBox:hover, QSpinBox:hover, QDoubleSpinBox:hover {{ background: {c.FILL_HOVER}; }}
QLineEdit:focus, QComboBox:focus, QSpinBox:focus, QDoubleSpinBox:focus {{ border: 1px solid {c.ACCENT}; background: {c.FILL}; }}
QLineEdit#search {{ border-radius: {RADIUS['input']}px; padding: 5px 12px; min-height: 20px; }}
QLineEdit:disabled, QComboBox:disabled, QSpinBox:disabled, QDoubleSpinBox:disabled {{ color: {c.TEXT_3}; }}
QComboBox::drop-down {{ border: none; width: 22px; }}
QComboBox::down-arrow {{ image: url(__CHEVRON__); width: 10px; height: 10px; margin-right: 8px; }}
QComboBox QAbstractItemView {{ background: {c.FILL}; border: 1px solid {c.SEPARATOR}; border-radius: {RADIUS['menu']}px; padding: 4px;
    selection-background-color: {c.SECONDARY_CONTAINER}; selection-color: {c.ON_SECONDARY_CONTAINER}; outline: none; }}
QSpinBox::up-button, QSpinBox::down-button, QDoubleSpinBox::up-button, QDoubleSpinBox::down-button {{ width: 0; border: none; }}
QPlainTextEdit, QListWidget, QTableWidget, QTableView {{
    background: {c.FILL}; border: none; border-radius: {RADIUS['menu']}px; padding: 4px; selection-background-color: {c.SECONDARY_CONTAINER}; selection-color: {c.ON_SECONDARY_CONTAINER};
    alternate-background-color: {rgba(c.INK, 0.025)}; }}
QPlainTextEdit {{ font-family: '{FONT_MONO}', Consolas, monospace; {type_css('label', 400)} }}
QTableWidget, QTableView {{ gridline-color: transparent; }}
QTableWidget::item, QTableView::item {{ padding: 3px 6px; border-bottom: 1px solid {rgba(c.INK, 0.05)}; }}
QHeaderView {{ background: transparent; }}
QHeaderView::section {{ background: transparent; color: {c.TEXT_3}; padding: 5px 6px; border: none;
    border-bottom: 1px solid {c.SEPARATOR}; {type_css('caption', 600)} }}
QTableCornerButton::section {{ background: transparent; border: none; }}

/* buttons: filled (primary, start), tonal (default, tinted, stop), outlined (chip, show-all), text (plain).
   Hover and pressed lay the text colour over the fill at 0.08 and 0.12; disabled is Material's: text at 0.38 on text at 0.12. */
QPushButton, QToolButton {{ border: none; font-weight: 500; }}
QToolButton {{ background: {c.FILL}; border-radius: {RADIUS['chip']}px; padding: 6px 13px; }}
QPushButton {{ background: {c.SECONDARY_CONTAINER}; color: {c.ON_SECONDARY_CONTAINER}; border-radius: {BUTTON_HEIGHT['default'] // 2}px; padding: 6px 13px; }}
QToolButton::menu-indicator {{ image: none; width: 0; }}
QToolButton:hover {{ background: {c.FILL_HOVER}; }}
QToolButton:pressed {{ background: {c.FILL_PRESSED}; }}
QPushButton:hover {{ background: {state(c.SECONDARY_CONTAINER, c.ON_SECONDARY_CONTAINER, 'hover')}; }}
QPushButton:pressed {{ background: {state(c.SECONDARY_CONTAINER, c.ON_SECONDARY_CONTAINER, 'pressed')}; }}
QPushButton#primary, QPushButton#start {{ background: {sheen(c.ACCENT, c.ON_ACCENT, fam)}; color: {c.ON_ACCENT}; font-weight: 600; }}
QPushButton#primary:hover, QPushButton#start:hover {{ background: {sheen(state(c.ACCENT, c.ON_ACCENT, 'hover'), c.ON_ACCENT, fam)}; }}
QPushButton#primary:pressed, QPushButton#start:pressed {{ background: {sheen(state(c.ACCENT, c.ON_ACCENT, 'pressed'), c.ON_ACCENT, fam)}; }}
QPushButton#start {{ padding: 10px 18px; border-radius: {BUTTON_HEIGHT['start'] // 2}px; }}
QPushButton#stop {{ background: {c.ERROR_CONTAINER}; color: {c.ON_ERROR_CONTAINER}; font-weight: 600; padding: 10px 18px;
    border-radius: {BUTTON_HEIGHT['start'] // 2}px; }}
QPushButton#stop:hover {{ background: {state(c.ERROR_CONTAINER, c.ON_ERROR_CONTAINER, 'hover')}; }}
QPushButton#stop:pressed {{ background: {state(c.ERROR_CONTAINER, c.ON_ERROR_CONTAINER, 'pressed')}; }}
QPushButton#tinted {{ background: {c.PRIMARY_CONTAINER}; color: {c.ON_PRIMARY_CONTAINER}; font-weight: 600; }}
QPushButton#tinted:hover {{ background: {state(c.PRIMARY_CONTAINER, c.ON_PRIMARY_CONTAINER, 'hover')}; }}
QPushButton#tinted:pressed {{ background: {state(c.PRIMARY_CONTAINER, c.ON_PRIMARY_CONTAINER, 'pressed')}; }}
QPushButton#plain, QToolButton#plain {{ background: transparent; color: {c.ACCENT_TEXT}; padding: 6px 8px; }}
QPushButton#plain:hover, QToolButton#plain:hover {{ background: {rgba(c.ACCENT_TEXT, STATE['hover'])}; }}
QPushButton#plain:pressed, QToolButton#plain:pressed {{ background: {rgba(c.ACCENT_TEXT, STATE['pressed'])}; }}
QPushButton#stepper {{ background: transparent; color: {c.TEXT}; padding: 6px 8px; }}
QPushButton#stepper:hover {{ background: {state(c.FILL, c.TEXT, 'hover')}; }}
QPushButton#stepper:pressed {{ background: {state(c.FILL, c.TEXT, 'pressed')}; }}
QToolButton#tonalTool {{ background: {c.SECONDARY_CONTAINER}; color: {c.ON_SECONDARY_CONTAINER}; }}
QToolButton#tonalTool:hover {{ background: {state(c.SECONDARY_CONTAINER, c.ON_SECONDARY_CONTAINER, 'hover')}; }}
QToolButton#tonalTool:pressed {{ background: {state(c.SECONDARY_CONTAINER, c.ON_SECONDARY_CONTAINER, 'pressed')}; }}
QPushButton#round {{ background: {c.SECONDARY_CONTAINER}; border-radius: {BUTTON_HEIGHT['round'] // 2}px; min-width: 34px; max-width: 34px; min-height: 34px;
    max-height: 34px; padding: 0; {type_css('title', 500)} }}
QPushButton#round:hover {{ background: {state(c.SECONDARY_CONTAINER, c.ON_SECONDARY_CONTAINER, 'hover')}; }}
QPushButton#round:pressed {{ background: {state(c.SECONDARY_CONTAINER, c.ON_SECONDARY_CONTAINER, 'pressed')}; }}
QToolButton#tonalTool[on="true"] {{ background: {c.PRIMARY_CONTAINER}; color: {c.ON_PRIMARY_CONTAINER}; }}
QToolButton#tonalTool[on="true"]:hover {{ background: {state(c.PRIMARY_CONTAINER, c.ON_PRIMARY_CONTAINER, 'hover')}; }}
QToolButton#tonalTool[on="true"]:pressed {{ background: {state(c.PRIMARY_CONTAINER, c.ON_PRIMARY_CONTAINER, 'pressed')}; }}
QPushButton#chip {{ background: transparent; border: 1px solid {c.OUTLINE}; border-radius: {BUTTON_HEIGHT['chip'] // 2}px; padding: 3px 11px;
    color: {c.TEXT_2}; {type_css('label')} }}
QPushButton#chip:hover {{ background: {rgba(c.TEXT, STATE['hover'])}; }}
QPushButton#chip:pressed {{ background: {rgba(c.TEXT, STATE['pressed'])}; }}
QPushButton#chip:checked {{ background: {c.SECONDARY_CONTAINER}; border: 1px solid {c.SECONDARY_CONTAINER}; color: {c.ON_SECONDARY_CONTAINER}; }}
QPushButton#chip:checked:hover {{ background: {state(c.SECONDARY_CONTAINER, c.ON_SECONDARY_CONTAINER, 'hover')}; }}
QPushButton#chip:checked:pressed {{ background: {state(c.SECONDARY_CONTAINER, c.ON_SECONDARY_CONTAINER, 'pressed')}; }}
QPushButton:disabled, QToolButton:disabled, QPushButton#primary:disabled, QPushButton#start:disabled, QPushButton#stop:disabled,
QPushButton#tinted:disabled, QPushButton#round:disabled, QToolButton#tonalTool:disabled {{ color: {rgba(c.TEXT, STATE['disabled_text'])}; background: {rgba(c.TEXT, STATE['disabled_fill'])}; }}
QPushButton#plain:disabled, QToolButton#plain:disabled, QPushButton#stepper:disabled, QPushButton#chip:disabled {{
    color: {rgba(c.TEXT, STATE['disabled_text'])}; background: transparent; border-color: {rgba(c.TEXT, STATE['disabled_fill'])}; }}
QPushButton#chip:checked:disabled {{ color: {rgba(c.TEXT, STATE['disabled_text'])}; background: {rgba(c.TEXT, STATE['disabled_fill'])}; border-color: transparent; }}

/* segmented control */
QFrame#segmented {{ background: {c.FILL}; border-radius: {RADIUS['input']}px; }}
QPushButton#segment {{ background: transparent; border-radius: {BUTTON_HEIGHT['segment'] // 2}px; padding: 4px {SEGMENT_PADDING}px; color: {c.TEXT_2}; font-weight: 500; }}
QPushButton#segment:hover {{ color: {c.TEXT}; background: {rgba(c.TEXT, STATE['hover'])}; }}
QPushButton#segment:pressed {{ background: {rgba(c.TEXT, STATE['pressed'])}; }}
QPushButton#segment:checked {{ background: {c.SEGMENT_ON}; color: {c.SEGMENT_ON_TEXT}; font-weight: 600; }}
QPushButton#segment:checked:hover {{ background: {state(c.SEGMENT_ON, c.SEGMENT_ON_TEXT, 'hover')}; color: {c.SEGMENT_ON_TEXT}; }}
QPushButton#segment[placebo="true"] {{ color: {c.TERTIARY_TEXT}; }}
QPushButton#segment[placebo="true"]:checked {{ background: {c.TERTIARY_CONTAINER}; color: {c.ON_TERTIARY_CONTAINER}; }}
QPushButton#segment[placebo="true"]:checked:hover {{ background: {state(c.TERTIARY_CONTAINER, c.ON_TERTIARY_CONTAINER, 'hover')}; color: {c.ON_TERTIARY_CONTAINER}; }}
QPushButton#segment:disabled {{ background: transparent; color: {rgba(c.TEXT, STATE['disabled_text'])}; }}
QPushButton#segment:checked:disabled {{ background: {rgba(c.TEXT, STATE['disabled_fill'])}; color: {rgba(c.TEXT, STATE['disabled_text'])}; }}

/* top-level tabs: a centred row of text tabs; the selected one is a SECONDARY_CONTAINER pill; Glass frosts the bar itself */
QTabWidget::pane {{ border: none; }}
QTabWidget#root::pane {{ margin-top: 5px; }}
QTabWidget::tab-bar {{ alignment: center; }}
QTabBar {{ background: transparent; }}
QTabBar::tab {{ background: transparent; color: {c.TEXT_2}; padding: 6px 26px; margin: 8px 0 4px 0; border: none; border-radius: {RADIUS['input']}px; font-weight: 600; }}
QTabWidget#root > QTabBar::tab {{ margin: 5px 0 5px 0; }}
QTabWidget#root > QTabBar::tab:first {{ margin-left: 6px; }}
QTabWidget#root > QTabBar::tab:last {{ margin-right: 6px; }}
QTabBar::tab:selected {{ background: {c.SECONDARY_CONTAINER}; color: {c.ON_SECONDARY_CONTAINER}; }}
QTabBar::tab:hover:!selected {{ color: {c.TEXT}; background: {rgba(c.TEXT, STATE['hover'])}; }}
QTabBar::tab:disabled {{ color: {rgba(c.TEXT, STATE['disabled_text'])}; }}
QTabWidget#inner QTabBar::tab {{ padding: 4px 16px; margin: 0 0 8px 0; {type_css('label', 600)} }}

/* progress, scroll bars, splitter */
QProgressBar {{ background: {c.FILL}; border: none; border-radius: {TRACK_RADIUS['track']}px; max-height: 4px; min-height: 4px; }}
QProgressBar::chunk {{ background: {c.ACCENT}; border-radius: {TRACK_RADIUS['track']}px; }}
QScrollArea {{ border: none; }}
QScrollBar:vertical {{ background: transparent; width: 10px; margin: 2px; }}
QScrollBar::handle:vertical {{ background: {rgba(c.INK, 0.18)}; border-radius: {TRACK_RADIUS['scrollbar']}px; min-height: 30px; margin: 0 2px; }}
QScrollBar::handle:vertical:hover {{ background: {rgba(c.INK, 0.32)}; }}
QScrollBar:horizontal {{ background: transparent; height: 10px; margin: 2px; }}
QScrollBar::handle:horizontal {{ background: {rgba(c.INK, 0.18)}; border-radius: {TRACK_RADIUS['scrollbar']}px; min-width: 30px; margin: 2px 0; }}
QScrollBar::add-line, QScrollBar::sub-line {{ width: 0; height: 0; }}
QScrollBar::add-page, QScrollBar::sub-page {{ background: transparent; }}
QSplitter::handle {{ background: transparent; width: 12px; }}
QMenu {{ background: {c.FILL}; border: 1px solid {c.SEPARATOR}; border-radius: {RADIUS['menu']}px; padding: 4px; }}
QMenu::item {{ padding: 5px 14px; border-radius: {RADIUS['chip']}px; }}
QMenu::item:selected {{ background: {c.SECONDARY_CONTAINER}; color: {c.ON_SECONDARY_CONTAINER}; }}
QMessageBox, QInputDialog {{ background: {c.CARD}; }}
/* plain sliders (Compare's reference ranges, the theme editor): Material, as GrabSlider paints: ACCENT bar and handle over a SECONDARY_CONTAINER track */
QSlider::groove:horizontal {{ height: 6px; background: {c.SECONDARY_CONTAINER}; border-radius: {TRACK_RADIUS['slider']}px; }}
QSlider::sub-page:horizontal {{ background: {c.ACCENT}; border-radius: {TRACK_RADIUS['slider']}px; }}
QSlider::handle:horizontal {{ background: {c.ACCENT}; width: 20px; height: 20px; margin: -7px 0; border-radius: {TRACK_RADIUS['slider_handle']}px; }}
QSlider::groove:horizontal:disabled {{ background: {rgba(c.TEXT, STATE['disabled_fill'])}; }}
QSlider::sub-page:horizontal:disabled, QSlider::handle:horizontal:disabled {{ background: {rgba(c.TEXT, STATE['disabled_text'])}; }}
QCheckBox {{ spacing: 8px; }}
QCheckBox::indicator {{ width: 14px; height: 14px; border: 2px solid {c.OUTLINE}; border-radius: {TRACK_RADIUS['check']}px; background: transparent; }}
QCheckBox::indicator:checked {{ background: {c.ACCENT}; border-color: {c.ACCENT}; image: url(__TICK__); }}
QCheckBox::indicator:disabled {{ border-color: {rgba(c.TEXT, STATE['disabled_text'])}; }}
QCheckBox::indicator:checked:disabled {{ background: {rgba(c.TEXT, STATE['disabled_text'])}; border-color: transparent; image: url(__TICK_OFF__); }}
"""


# ---- the optional Glass style (values: squigmatch/data/styles.json, via glass_spec)
STYLE_ID = "flat"      # the material in use: "flat" (once called "current") or "glass"
MATERIALS = ("flat", "glass")


def _glass_values() -> dict | None:
    from . import glass_spec
    return glass_spec.glass_values()


def set_style(name: str) -> None:
    """Make `name` ("flat" or "glass"; "current" is the old name of "flat") the active style; an unknown name, or Glass
    without its values, is "flat"."""
    global STYLE_ID
    from . import glass_spec
    STYLE_ID = "glass" if name == "glass" and "glass" in glass_spec.STYLES and _glass_values() is not None else "flat"


def is_glass() -> bool:
    return STYLE_ID == "glass"


def glass_blob_colours(p: dict | None = None) -> list[str]:
    """The backdrop blob colours of palette `p`, in the order of the blobs in styles.json (each role goes through
    glass_spec.blob_colour_key: GLASS_PRIMARY / _SECONDARY / _TERTIARY)."""
    from . import glass_spec
    p = p or palette(THEME_ID)
    return [p[glass_spec.blob_colour_key(b[0])] for b in _glass_values()["backdrop"]["blobs"]]


@lru_cache(maxsize=256)
def _peak_cached(text: str, blobs: tuple, bg: str, start: float) -> float:
    from . import glass_spec
    return glass_spec.backdrop_peak_alpha([text], list(blobs), bg, start=start)


def backdrop_peak_alpha_for(p: dict, level: int | None = None) -> float:
    """The strongest the blobs may be painted so body text (TEXT) keeps 4.5:1 over every blob; it starts at the first
    backdrop stop in styles.json, capped by wash_cap for the theme's colourfulness `level` (the active theme's by
    default). Other text on the window sits on frosted strips (#glassStrip), not on the blobs."""
    from . import glass_spec
    level = colourfulness_of() if level is None else level
    start = glass_spec.wash_start(_glass_values()["backdrop"], level)
    return _peak_cached(p["TEXT"], tuple(glass_blob_colours(p)), p["BG"], start)


def backdrop_peak_alpha() -> float:
    """backdrop_peak_alpha_for the active theme."""
    return backdrop_peak_alpha_for(palette(THEME_ID))


def glass_backdrop_colours(p: dict | None = None, level: int | None = None) -> list[str]:
    """The colours text on a frosted panel can sit over: each blob as painted at its peak over the window colour,
    and the plain window colour."""
    from . import glass_spec
    p = p or palette(THEME_ID)
    peak = backdrop_peak_alpha_for(p, level)
    return [glass_spec.composite(b, peak, p["BG"]) for b in glass_blob_colours(p)] + [p["BG"]]


def glass_panel_texts(p: dict) -> list[str]:
    """Every text colour the app draws on panels, strips and the toolbar (body, secondary, caption, link, warning and
    error text): the Glass alpha is solved over all of them, each skipped if it already fails 4.5:1 on the plain window."""
    return [p["TEXT"], p["TEXT_2"], p["TEXT_3"], p["ACCENT_TEXT"], p["TERTIARY_TEXT"], p["ERROR_TEXT"]]


def glass_panel_alpha_for(p: dict, light: bool | None = None, level: int | None = None) -> float:
    """The panel alpha for palette `p`: the family's start value, raised until every text colour (glass_panel_texts)
    reads on every backdrop colour as painted. Light vs dark is the theme's own family (never computed from the colours); `light` overrides the
    active theme's family."""
    from . import glass_spec
    glass = _glass_values()
    if light is None:
        light = THEME == "light"
    start = glass["panel_alpha_light" if light else "panel_alpha_dark"]
    return glass_spec.strip_alpha(glass_panel_texts(p), p["CARD"], glass_backdrop_colours(p, level), p["BG"], start)


def glass_strip_alpha_for(p: dict, light: bool | None = None, level: int | None = None) -> float:
    """The alpha of the frosted strips and the toolbar (rows of text on the window) for palette `p`: the panel's text
    colours plus ACCENT (the caption is drawn in TEXT_2 on a strip), each skipped if it already fails 4.5:1 on the
    plain window colour."""
    from . import glass_spec
    glass = _glass_values()
    if light is None:
        light = THEME == "light"
    start = glass["panel_alpha_light" if light else "panel_alpha_dark"]
    return glass_spec.strip_alpha(glass_panel_texts(p) + [p["ACCENT"]], p["CARD"],
                                  glass_backdrop_colours(p, level), p["BG"], start)


def glass_status_pill_alpha_for(p: dict, light: bool | None = None, level: int | None = None) -> float:
    """The alpha of the BG-coloured pill behind a status label on a strip (the rig warning: TERTIARY, or ERROR when it is
    an error): each colour reads min(4.5, its contrast on the plain window) over every painted blob, so it is never
    worse than in Current; the cap is 1.00 (the plain window colour)."""
    from . import glass_spec
    glass = _glass_values()
    if light is None:
        light = THEME == "light"
    start = glass["panel_alpha_light" if light else "panel_alpha_dark"]
    return glass_spec.status_pill_alpha([p["TERTIARY"], p["ERROR"]], p["BG"], glass_backdrop_colours(p, level), start)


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
    fam = depth_family(c.BG)
    edge_colour = c.INK if THEME == "light" else "#FFFFFF"      # white edge on the dark family, INK on the light one
    edge = rgba(edge_colour, g["edge_alpha"])
    top = rgba("#FFFFFF", g["top_highlight_alpha"])
    panel, fill, fill_hover = rgba(c.CARD, a), rgba(c.FILL, a), rgba(c.FILL_HOVER, a)
    strip = rgba(c.CARD, glass_strip_alpha_for(vars(c)))
    swaps = [
        (f"QMainWindow, QDialog {{ background: {c.BG}; }}", "QMainWindow, QDialog { background: transparent; }"),
        (f"QMainWindow > QWidget, QDialog {{ background: {c.BG}; }}",
         "QMainWindow > QWidget, QDialog { background: transparent; }"),
        (f"QTabWidget#root, QTabWidget#root > QStackedWidget {{ background: {c.BG}; }}",
         "QTabWidget#root, QTabWidget#root > QStackedWidget { background: transparent; }"),
        (f"QFrame#card {{ background: {c.CARD}; border: 1px solid {c.CARD_BORDER}; border-radius: {RADIUS['panel']}px; }}",
         f"QFrame#card {{ background: {panel}; border: 1px solid {edge}; border-top: 1px solid {top}; "
         f"border-radius: {r}px; }}"),
        (f"QFrame#toolbar {{ background: {c.CARD}; border: 1px solid {c.CARD_BORDER}; border-radius: {RADIUS['panel']}px; }}",
         f"QFrame#toolbar {{ background: {strip}; border: 1px solid {edge}; border-top: 1px solid {top}; "
         f"border-radius: {r}px; }}"),
        (f"QLabel#pill {{ background: {c.FILL};", f"QLabel#pill {{ background: {fill};"),
        (f"QFrame#stat {{ background: {c.FILL}; border-radius: {RADIUS['menu']}px; }}",
         f"QFrame#stat {{ background: {fill}; border: 1px solid {edge}; border-top: 1px solid {top}; "
         f"border-radius: {r}px; }}"),
        (f"    background: {c.FILL}; border: 1px solid transparent; border-radius: {RADIUS['input']}px; padding: 5px 9px;",
         f"    background: {fill}; border: 1px solid {edge}; border-radius: {RADIUS['input']}px; padding: 5px 9px;"),
        (f"    border-top: 1px solid {rgba('#000000', DEPTH['input_top'][fam])}; }}", "    }"),
        (f"QLineEdit:hover, QComboBox:hover, QSpinBox:hover, QDoubleSpinBox:hover {{ background: {c.FILL_HOVER}; }}",
         f"QLineEdit:hover, QComboBox:hover, QSpinBox:hover, QDoubleSpinBox:hover {{ background: {fill_hover}; }}"),
        (f"QLineEdit:focus, QComboBox:focus, QSpinBox:focus, QDoubleSpinBox:focus {{ border: 1px solid {c.ACCENT}; background: {c.FILL}; }}",
         f"QLineEdit:focus, QComboBox:focus, QSpinBox:focus, QDoubleSpinBox:focus {{ border: 1px solid {c.ACCENT}; background: {fill}; }}"),
        (f"QPlainTextEdit, QListWidget, QTableWidget, QTableView {{\n    background: {c.FILL};",
         f"QPlainTextEdit, QListWidget, QTableWidget, QTableView {{\n    background: {fill};"),
        (f"QFrame#segmented {{ background: {c.FILL};", f"QFrame#segmented {{ background: {fill};"),
        (f"QMessageBox, QInputDialog {{ background: {c.CARD}; }}", "QMessageBox, QInputDialog { background: transparent; }"),
    ]
    for old, new in swaps:
        qss = qss.replace(old, new, 1)
    # rows of controls and labels drawn straight on the window (widgets.glass_strip, the main tab bar): frosted like a card
    pill = rgba(c.BG, glass_status_pill_alpha_for(vars(c)))
    chip = RADIUS["chip"]
    return (qss + f"#glassStrip {{ background: {strip}; border: 1px solid {edge}; border-radius: {chip}px; }}\n"
            f'QLabel[glassPill="true"] {{ background: {pill}; border: 1px solid {edge}; border-radius: {chip}px; padding: 2px 9px; }}\n'
            f"#glassStrip QLabel#caption, QFrame#toolbar QLabel#caption {{ color: {c.TEXT_2}; }}\n")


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


def tick_file(colour: str) -> str:
    """A check-box tick in `colour`, as a small SVG file (style sheets can only load images from files)."""
    import tempfile
    from pathlib import Path
    path = Path(tempfile.gettempdir()) / f"squigmatch-tick-{colour.lstrip('#')}.svg"
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" width="12" height="12" viewBox="0 0 12 12">'
           f'<path d="M2.4 6.3 L5 8.9 L9.7 3.4" fill="none" stroke="{colour}" stroke-width="1.9" '
           f'stroke-linecap="round" stroke-linejoin="round"/></svg>')
    try:
        if not path.exists() or path.read_text(encoding="utf-8") != svg:
            path.write_text(svg, encoding="utf-8")
    except OSError:
        return ""
    return path.as_posix()


def fill_assets(qss: str) -> str:
    """The style sheet with its image placeholders (the combo arrow, the check-box ticks) pointing at real files."""
    p = palette(THEME_ID)
    return (qss.replace("__CHEVRON__", _chevron_file()).replace("__TICK_OFF__", tick_file(p["CARD"]))
            .replace("__TICK__", tick_file(p["ON_ACCENT"])))


def _install(app) -> None:
    """The active theme's QPalette, the app font and the application style sheet, on `app`."""
    from PyQt6.QtGui import QColor, QFont, QPalette

    app.setStyle("Fusion")
    pal = QPalette()
    roles = {QPalette.ColorRole.Window: BG, QPalette.ColorRole.WindowText: TEXT, QPalette.ColorRole.Base: FILL,
             QPalette.ColorRole.AlternateBase: CARD, QPalette.ColorRole.Text: TEXT, QPalette.ColorRole.Button: FILL,
             QPalette.ColorRole.ButtonText: TEXT, QPalette.ColorRole.Highlight: ACCENT,
             QPalette.ColorRole.HighlightedText: ON_ACCENT, QPalette.ColorRole.ToolTipBase: FILL,
             QPalette.ColorRole.ToolTipText: TEXT, QPalette.ColorRole.PlaceholderText: TEXT_3,
             QPalette.ColorRole.Link: ACCENT_TEXT}
    for role, colour in roles.items():
        pal.setColor(role, QColor(colour))
    pal.setColor(QPalette.ColorGroup.Disabled, QPalette.ColorRole.Text, QColor(TEXT_3))
    pal.setColor(QPalette.ColorGroup.Disabled, QPalette.ColorRole.ButtonText, QColor(TEXT_3))
    app.setPalette(pal)
    font = QFont(FONT)
    font.setPointSizeF(10)
    app.setFont(font)
    app.setStyleSheet(fill_assets(stylesheet(palette(THEME_ID), STYLE_ID)))


def apply(app, theme: str | None = None, style_name: str | None = None) -> None:
    """Fusion + the active theme's palette + the style sheet, on the whole application (dialogs included).

    `theme` (optional) is passed to set_theme first; `style_name` (optional) to set_style. Applying a second time does
    nothing (apply_look is the way to change the look of a running app).
    """
    if getattr(app, "_squigmatch_styled", False):
        return
    if theme is not None:
        set_theme(theme)
    if style_name is not None:
        set_style(style_name)
    _install(app)
    app._squigmatch_styled = True


class _Look(QObject):
    """`changed` fires after apply_look has switched the palette, style sheet and Glass state: widgets that fixed a colour
    when they were built restyle on it. It must never be connected to anything that runs while dragging."""
    changed = pyqtSignal()


LOOK = _Look()


LOOK_SERIAL = 0     # counts apply_look calls: part of every cache key for a pixmap or colour that depends on the look

_listeners: list = []      # (weak ref to the widget, function) -- one Qt connection serves them all


def _dispatch() -> None:
    """Drop the listeners whose widget is gone, then call the rest (one failing does not stop the others)."""
    from PyQt6 import sip
    _listeners[:] = [(r, c) for r, c in _listeners if r() is not None and not sip.isdeleted(r())]
    for ref, call in list(_listeners):
        widget = ref()
        if widget is None or sip.isdeleted(widget):       # destroyed by an earlier restyle
            continue
        try:
            call(widget)
        except Exception:  # noqa: BLE001
            sys.excepthook(*sys.exc_info())


LOOK.changed.connect(_dispatch)


def listener_count() -> int:
    """How many widgets are registered for look changes (dead ones are dropped as they are found)."""
    return len(_listeners)


def on_look(widget, fn) -> None:
    """Run `fn()` on every look change for as long as `widget` lives. Nothing is connected per widget: a registry of
    weak references is walked by one slot, so a destroyed widget leaves nothing behind (dead entries go on the next
    switch or the next registration)."""
    import weakref
    from PyQt6 import sip
    if len(_listeners) > 256 and len(_listeners) % 64 == 0:       # a screen that rebuilds rows must not grow it forever
        _listeners[:] = [e for e in _listeners if e[0]() is not None and not sip.isdeleted(e[0]())]
    _listeners.append((weakref.ref(widget), _Bound(widget, fn)))


class _Bound:
    """`fn` as a call: a bound method of `widget` is kept as its function, so the registry does not keep the widget alive."""

    def __init__(self, widget, fn):
        self._func = fn.__func__ if getattr(fn, "__self__", None) is widget else None
        self._fn = None if self._func else fn

    def __call__(self, widget):
        return self._func(widget) if self._func else self._fn()


def apply_look(app, material: str, mode: str, theme_id: str = "") -> None:
    """Switch the running app to a look, with no restart: `material` ("flat" or "glass"; "current" is "flat"), `mode`
    ("dark", "black" or "light") and `theme_id` ("" for the standard colours, a preset id or "custom:<name>")."""
    from PyQt6.QtWidgets import QApplication, QGraphicsView, QWidget
    from . import glass_paint, ui_settings
    global LOOK_SERIAL
    LOOK_SERIAL += 1

    mode = mode if mode in THEMES else DEFAULT_THEME
    set_theme(ui_settings.resolve_theme(mode, theme_id or ""))        # 1. the globals
    set_style(material)
    _install(app)                                                      # 2. QPalette and the app style sheet
    app._squigmatch_styled = True
    if is_glass():                                                     # 3. Glass on or off, app-wide
        glass_paint.install_app_backdrops(app)
    else:
        glass_paint.uninstall_app_backdrops(app)
    windows = [w for w in QApplication.topLevelWidgets() if w.isWindow()]
    for w in windows:                                                  # 4. backdrops and plot backgrounds
        if is_glass():
            if glass_paint.wants_backdrop(w):
                glass_paint.install_backdrop(w)
                glass_paint.refresh_backdrop(w)
        else:
            glass_paint.uninstall_backdrop(w)
        for view in w.findChildren(QGraphicsView):
            if hasattr(view, "setBackground"):
                glass_paint.set_plot_background(view)
    for w in windows:                                                  # 5. the OS title bar
        if w.isVisible():
            dark_title_bar(w)
    LOOK.changed.emit()                                                # 6. widgets that fixed a colour restyle
    for w in QApplication.allWidgets():                                # 7. painted widgets repaint
        if isinstance(w, QWidget):
            w.update()


def dark_title_bar(widget) -> None:
    """Windows 11: the title bar follows the theme. Dark and true black darken it (coloured like the window);
    the light theme asks for the normal light frame, so it does not stay dark when the system is dark."""
    import os
    if sys.platform != "win32" or os.environ.get("QT_QPA_PLATFORM") == "offscreen":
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
