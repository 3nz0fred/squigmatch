"""The look: a dark theme in the style of macOS / iOS (system colours, rounded cards, pill controls).

Every colour the interface uses is defined here, so the graph, the widgets and the style sheet agree.
"""
from __future__ import annotations

import sys

# ---- palette (Apple's dark-mode system colours)
BG = "#0E0E11"            # window
CARD = "#1C1C1E"          # grouped content
CARD_BORDER = "#2A2A2D"
FILL = "#2C2C2E"          # controls
FILL_HOVER = "#3A3A3C"
FILL_PRESSED = "#48484A"
SEPARATOR = "#38383A"
TEXT = "#F5F5F7"
TEXT_2 = "#AEAEB2"        # secondary
TEXT_3 = "#7C7C80"        # tertiary / captions
ACCENT = "#0A84FF"
ACCENT_HOVER = "#409CFF"
GREEN = "#30D158"
ORANGE = "#FF9F0A"
YELLOW = "#FFD60A"
RED = "#FF453A"
PINK = "#FF375F"
PURPLE = "#BF5AF2"
TEAL = "#64D2FF"
INDIGO = "#5E5CE6"

# ---- what each curve is drawn in
SOURCE = TEAL
TARGET = ORANGE
POST = GREEN
EQ = PURPLE
ERROR = RED
SIDE_COLOUR = {"source": SOURCE, "target": TARGET}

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


STYLE = f"""
* {{ font-family: {FONT_STACK}; font-size: 13px; color: {TEXT}; }}
QMainWindow, QDialog {{ background: {BG}; }}
QWidget {{ background: transparent; }}
QMainWindow > QWidget, QDialog {{ background: {BG}; }}
QToolTip {{ background: {FILL}; color: {TEXT}; border: 1px solid {SEPARATOR}; border-radius: 6px; padding: 5px 8px; }}

/* cards */
QFrame#card {{ background: {CARD}; border: 1px solid {CARD_BORDER}; border-radius: 14px; }}
QLabel#cardTitle {{ font-family: '{FONT_DISPLAY}', '{FONT}', 'Segoe UI'; font-size: 15px; font-weight: 600; }}
QLabel#caption {{ color: {TEXT_3}; font-size: 12px; }}
QLabel#secondary {{ color: {TEXT_2}; }}
QLabel#sectionLabel {{ color: {TEXT_2}; font-size: 12px; font-weight: 600; }}
QLabel#pill {{ background: {FILL}; color: {TEXT_2}; border-radius: 9px; padding: 2px 9px; font-size: 11px; font-weight: 600; }}
QLabel#warning {{ color: {ORANGE}; }}
QLabel#danger {{ color: {RED}; font-weight: 600; }}
QLabel#placebo {{ color: {PURPLE}; font-weight: 600; }}
QLabel#statValue {{ font-family: '{FONT_DISPLAY}', '{FONT}', 'Segoe UI'; font-size: 20px; font-weight: 600; }}
QLabel#statLabel {{ color: {TEXT_3}; font-size: 11px; font-weight: 600; }}
QFrame#stat {{ background: {FILL}; border-radius: 10px; }}
QFrame#separator {{ background: {SEPARATOR}; max-height: 1px; min-height: 1px; border: none; }}

/* text fields and boxes */
QLineEdit, QComboBox, QSpinBox, QDoubleSpinBox {{
    background: {FILL}; border: 1px solid transparent; border-radius: 8px; padding: 5px 9px; min-height: 20px;
    selection-background-color: {ACCENT}; }}
QLineEdit:hover, QComboBox:hover, QSpinBox:hover, QDoubleSpinBox:hover {{ background: {FILL_HOVER}; }}
QLineEdit:focus, QSpinBox:focus, QDoubleSpinBox:focus {{ border: 1px solid {ACCENT}; background: {FILL}; }}
QLineEdit#search {{ border-radius: 10px; padding: 7px 12px; font-size: 14px; }}
QLineEdit:disabled, QComboBox:disabled, QSpinBox:disabled, QDoubleSpinBox:disabled {{ color: {TEXT_3}; background: {CARD}; }}
QComboBox::drop-down {{ border: none; width: 22px; }}
QComboBox::down-arrow {{ image: url(__CHEVRON__); width: 10px; height: 10px; margin-right: 8px; }}
QComboBox QAbstractItemView {{ background: {FILL}; border: 1px solid {SEPARATOR}; border-radius: 8px; padding: 4px;
    selection-background-color: {ACCENT}; outline: none; }}
QSpinBox::up-button, QSpinBox::down-button, QDoubleSpinBox::up-button, QDoubleSpinBox::down-button {{ width: 0; border: none; }}
QPlainTextEdit, QListWidget, QTableWidget, QTableView {{
    background: {FILL}; border: none; border-radius: 10px; padding: 4px; selection-background-color: {rgba(ACCENT, 0.45)};
    alternate-background-color: {rgba('#FFFFFF', 0.025)}; }}
QPlainTextEdit {{ font-family: '{FONT_MONO}', Consolas, monospace; font-size: 12px; }}
QTableWidget, QTableView {{ gridline-color: transparent; }}
QTableWidget::item, QTableView::item {{ padding: 3px 6px; border-bottom: 1px solid {rgba('#FFFFFF', 0.05)}; }}
QHeaderView {{ background: transparent; }}
QHeaderView::section {{ background: transparent; color: {TEXT_3}; padding: 5px 6px; border: none;
    border-bottom: 1px solid {SEPARATOR}; font-size: 11px; font-weight: 600; }}
QTableCornerButton::section {{ background: transparent; border: none; }}

/* buttons */
QPushButton, QToolButton {{ background: {FILL}; border: none; border-radius: 8px; padding: 6px 13px; font-weight: 500; }}
QPushButton:hover, QToolButton:hover {{ background: {FILL_HOVER}; }}
QPushButton:pressed, QToolButton:pressed {{ background: {FILL_PRESSED}; }}
QPushButton:disabled, QToolButton:disabled {{ color: {TEXT_3}; background: {rgba(FILL, 0.6)}; }}
QPushButton#primary, QPushButton#start {{ background: {ACCENT}; color: white; font-weight: 600; }}
QPushButton#primary:hover, QPushButton#start:hover {{ background: {ACCENT_HOVER}; }}
QPushButton#primary:disabled, QPushButton#start:disabled {{ background: {rgba(ACCENT, 0.3)}; color: {rgba('#FFFFFF', 0.5)}; }}
QPushButton#start {{ font-size: 14px; padding: 10px 18px; border-radius: 10px; }}
QPushButton#stop {{ background: {rgba(RED, 0.16)}; color: {RED}; font-weight: 600; font-size: 14px; padding: 10px 18px;
    border-radius: 10px; }}
QPushButton#stop:hover {{ background: {rgba(RED, 0.26)}; }}
QPushButton#stop:disabled {{ background: {rgba(FILL, 0.6)}; color: {TEXT_3}; }}
QPushButton#tinted {{ background: {rgba(ACCENT, 0.16)}; color: {ACCENT_HOVER}; font-weight: 600; }}
QPushButton#tinted:hover {{ background: {rgba(ACCENT, 0.26)}; }}
QPushButton#plain, QToolButton#plain {{ background: transparent; color: {ACCENT_HOVER}; padding: 6px 8px; }}
QPushButton#plain:hover, QToolButton#plain:hover {{ background: {rgba(ACCENT, 0.12)}; }}
QPushButton#round {{ background: {FILL}; border-radius: 17px; min-width: 34px; max-width: 34px; min-height: 34px;
    max-height: 34px; padding: 0; font-size: 16px; }}
QPushButton#round:hover {{ background: {FILL_HOVER}; }}
QToolButton#star[on="true"] {{ color: {YELLOW}; }}
QToolButton#mine[on="true"] {{ color: {GREEN}; }}
QPushButton#chip {{ background: transparent; border: 1px solid {SEPARATOR}; border-radius: 13px; padding: 3px 11px;
    color: {TEXT_2}; font-size: 12px; }}
QPushButton#chip:checked {{ background: {FILL}; border: 1px solid {FILL}; color: {TEXT}; }}
QPushButton#chip:hover {{ border: 1px solid {TEXT_3}; }}

/* segmented control */
QFrame#segmented {{ background: {FILL}; border-radius: 9px; }}
QPushButton#segment {{ background: transparent; border-radius: 7px; padding: 4px 10px; color: {TEXT_2}; font-weight: 500; }}
QPushButton#segment:hover {{ color: {TEXT}; }}
QPushButton#segment:checked {{ background: #636366; color: white; font-weight: 600; }}
QPushButton#segment[placebo="true"] {{ color: {rgba(PURPLE, 0.85)}; }}
QPushButton#segment[placebo="true"]:checked {{ background: {PURPLE}; color: white; }}

/* top-level tabs: a centred segmented control */
QTabWidget::pane {{ border: none; }}
QTabWidget::tab-bar {{ alignment: center; }}
QTabBar {{ background: transparent; }}
QTabBar::tab {{ background: {FILL}; color: {TEXT_2}; padding: 6px 26px; margin: 8px 0 4px 0; border: none; font-weight: 600; }}
QTabBar::tab:first {{ border-top-left-radius: 9px; border-bottom-left-radius: 9px; }}
QTabBar::tab:last {{ border-top-right-radius: 9px; border-bottom-right-radius: 9px; }}
QTabBar::tab:only-one {{ border-radius: 9px; }}
QTabBar::tab:selected {{ background: #636366; color: white; }}
QTabBar::tab:hover:!selected {{ color: {TEXT}; }}
QTabWidget#inner QTabBar::tab {{ padding: 4px 16px; margin: 0 0 8px 0; font-size: 12px; }}

/* progress, scroll bars, splitter */
QProgressBar {{ background: {FILL}; border: none; border-radius: 2px; max-height: 4px; min-height: 4px; }}
QProgressBar::chunk {{ background: {ACCENT}; border-radius: 2px; }}
QScrollArea {{ border: none; }}
QScrollBar:vertical {{ background: transparent; width: 10px; margin: 2px; }}
QScrollBar::handle:vertical {{ background: {rgba('#FFFFFF', 0.18)}; border-radius: 3px; min-height: 30px; margin: 0 2px; }}
QScrollBar::handle:vertical:hover {{ background: {rgba('#FFFFFF', 0.32)}; }}
QScrollBar:horizontal {{ background: transparent; height: 10px; margin: 2px; }}
QScrollBar::handle:horizontal {{ background: {rgba('#FFFFFF', 0.18)}; border-radius: 3px; min-width: 30px; margin: 2px 0; }}
QScrollBar::add-line, QScrollBar::sub-line {{ width: 0; height: 0; }}
QScrollBar::add-page, QScrollBar::sub-page {{ background: transparent; }}
QSplitter::handle {{ background: transparent; width: 12px; }}
QMenu {{ background: {FILL}; border: 1px solid {SEPARATOR}; border-radius: 8px; padding: 4px; }}
QMenu::item {{ padding: 5px 14px; border-radius: 5px; }}
QMenu::item:selected {{ background: {ACCENT}; }}
QMessageBox, QInputDialog {{ background: {CARD}; }}
QCheckBox {{ spacing: 8px; }}
QCheckBox::indicator {{ width: 16px; height: 16px; border-radius: 5px; background: {FILL_HOVER}; }}
QCheckBox::indicator:checked {{ background: {ACCENT}; }}
"""


def _chevron_file() -> str:
    """The combo-box arrow, as a small SVG file (style sheets can only load images from files)."""
    import tempfile
    from pathlib import Path
    path = Path(tempfile.gettempdir()) / "squigmatch-chevron.svg"
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10" viewBox="0 0 10 10">'
           f'<path d="M2 3.5 L5 6.5 L8 3.5" fill="none" stroke="{TEXT_2}" stroke-width="1.6" '
           f'stroke-linecap="round" stroke-linejoin="round"/></svg>')
    try:
        if not path.exists() or path.read_text(encoding="utf-8") != svg:
            path.write_text(svg, encoding="utf-8")
    except OSError:
        return ""
    return path.as_posix()


def apply(app) -> None:
    """Fusion + a dark palette + the style sheet, on the whole application (dialogs included)."""
    from PyQt6.QtGui import QColor, QFont, QPalette

    if getattr(app, "_squigmatch_styled", False):
        return
    app.setStyle("Fusion")
    pal = QPalette()
    roles = {QPalette.ColorRole.Window: BG, QPalette.ColorRole.WindowText: TEXT, QPalette.ColorRole.Base: FILL,
             QPalette.ColorRole.AlternateBase: CARD, QPalette.ColorRole.Text: TEXT, QPalette.ColorRole.Button: FILL,
             QPalette.ColorRole.ButtonText: TEXT, QPalette.ColorRole.Highlight: ACCENT,
             QPalette.ColorRole.HighlightedText: "#FFFFFF", QPalette.ColorRole.ToolTipBase: FILL,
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
    app.setStyleSheet(STYLE.replace("__CHEVRON__", _chevron_file()))
    app._squigmatch_styled = True


def dark_title_bar(widget) -> None:
    """Windows 11: dark title bar coloured like the window, so the frame matches the theme."""
    if sys.platform != "win32":
        return
    try:
        import ctypes
        hwnd = int(widget.winId())
        dwm = ctypes.windll.dwmapi
        on = ctypes.c_int(1)
        dwm.DwmSetWindowAttribute(hwnd, 20, ctypes.byref(on), ctypes.sizeof(on))      # immersive dark mode
        h = BG.lstrip("#")
        colour = ctypes.c_int(int(h[4:6] + h[2:4] + h[0:2], 16))                       # COLORREF is 0x00BBGGRR
        dwm.DwmSetWindowAttribute(hwnd, 35, ctypes.byref(colour), ctypes.sizeof(colour))  # caption colour
    except (AttributeError, OSError):
        pass
