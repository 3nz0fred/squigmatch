"""Material 3 Expressive styling for Toga widgets.

Toga's Pack style sets colours and fonts everywhere. The things that make it look like Material 3 (rounded
cards, pill buttons, connected button groups, filled text fields, tinted switches, a dark status bar) need
the native Android views, which Chaquopy exposes to Python. Each helper here does both: Pack colours on
every platform, and on Android the native shape on top. Off Android the native part is skipped, so the
same code runs on a PC and in the tests (toga_dummy).
"""
from __future__ import annotations

import toga
from toga.style import Pack

from . import theme as t


def on_android() -> bool:
    return toga.platform.current_platform == "android"


def _px(widget, dp: float) -> float:
    """dp -> device pixels for a widget's activity."""
    return float(dp) * widget._impl._native_activity.getResources().getDisplayMetrics().density


def _colour(hex_colour: str) -> int:
    from android.graphics import Color
    return Color.parseColor(hex_colour)


def _shape(widget, fill: str, radius_dp=t.PILL, corners=None, stroke: str | None = None):
    """A rounded rectangle drawable. corners: (top-left, top-right, bottom-right, bottom-left) radii in dp."""
    from android.graphics.drawable import GradientDrawable
    d = GradientDrawable()
    d.setShape(GradientDrawable.RECTANGLE)
    d.setColor(_colour(fill))
    if corners is not None:
        radii = []
        for r in corners:
            radii += [_px(widget, r), _px(widget, r)]
        d.setCornerRadii(radii)
    else:
        d.setCornerRadius(_px(widget, radius_dp))
    if stroke:
        d.setStroke(int(_px(widget, 1)), _colour(stroke))
    return d


def _ripple(widget, content, ripple_colour: str):
    from android.content.res import ColorStateList
    from android.graphics.drawable import RippleDrawable
    return RippleDrawable(ColorStateList.valueOf(_colour(ripple_colour)), content, None)


# ---------------------------------------------------------------------------------------------- containers
def card(*children, tone: str = t.SURFACE_CONTAINER, gap: int = 10, margin=(6, 12)) -> toga.Box:
    """A large rounded surface (28 dp corners) holding its children with 18 dp of inner space."""
    inner = toga.Box(children=list(children), style=Pack(direction="column", gap=gap, margin=(18, 18, 20, 18)))
    outer = toga.Box(children=[inner], style=Pack(direction="column", margin=margin))
    surface(outer, tone, t.CARD_RADIUS)
    return outer


def surface(box: toga.Box, tone: str, radius_dp: float = t.CARD_RADIUS):
    """Give a box a rounded background (plain background colour off Android)."""
    if on_android():
        box._impl.native.setBackground(_shape(box, tone, radius_dp))
        box._impl.native.setClipToOutline(True)
    else:
        box.style.background_color = tone
    return box


def tonal(*children, tone: str, radius_dp: float = 20, pad=(12, 16, 12, 16), gap=4, **style) -> toga.Box:
    """A small rounded tonal surface with inner padding around its children (status strip, tiles)."""
    inner = toga.Box(children=list(children), style=Pack(direction="column", gap=gap, margin=pad))
    return surface(toga.Box(children=[inner], style=Pack(direction="column", **style)), tone, radius_dp)


def spacer() -> toga.Box:
    return toga.Box(style=Pack(flex=1))


def row(*children, gap=8, align="center", **style) -> toga.Box:
    return toga.Box(children=list(children), style=Pack(direction="row", gap=gap, align_items=align, **style))


def column(*children, gap=8, **style) -> toga.Box:
    return toga.Box(children=list(children), style=Pack(direction="column", gap=gap, **style))


# ---------------------------------------------------------------------------------------------- text
def text(value="", size=t.BODY, colour=t.ON_SURFACE, bold=False, **style) -> toga.Label:
    return toga.Label(value, style=Pack(font_size=size, color=colour, font_weight="bold" if bold else "normal",
                                        **style))


# ---------------------------------------------------------------------------------------------- buttons
BUTTON_KINDS = {
    # kind: (container, label, ripple)
    "filled": (t.PRIMARY, t.ON_PRIMARY, t.ON_PRIMARY_CONTAINER),
    "tonal": (t.SECONDARY_CONTAINER, t.ON_SECONDARY_CONTAINER, t.OUTLINE),
    "tertiary": (t.TERTIARY_CONTAINER, t.ON_TERTIARY_CONTAINER, t.OUTLINE),
    "surface": (t.SURFACE_HIGHEST, t.ON_SURFACE, t.OUTLINE),
    "danger": (t.ERROR_CONTAINER, "#FFDAD6", t.ERROR),
    "text": (None, t.PRIMARY, t.SURFACE_HIGHEST),
}


def button(label, on_press=None, kind="tonal", height=48, corners=None, **style) -> toga.Button:
    """A Material 3 button: pill-shaped (or with the given corner radii), no shadow, sentence case."""
    b = toga.Button(label, on_press=on_press, style=Pack(**{"height": height, "font_size": t.BODY, **style}))
    paint(b, kind, corners)
    return b


def paint(b: toga.Button, kind: str, corners=None):
    """(Re)colour a button: used for selected / unselected segments too."""
    bg, fg, ripple = BUTTON_KINDS[kind]
    b.style.color = fg
    b._m3 = (kind, corners)
    if not on_android():
        b.style.background_color = bg or "transparent"
        return
    n = b._impl.native
    content = _shape(b, bg or t.SURFACE, corners=corners) if bg else _shape(b, t.SURFACE, corners=corners)
    if not bg:
        content.setAlpha(0)
    n.setBackground(_ripple(b, content, ripple))
    n.setAllCaps(False)
    n.setStateListAnimator(None)
    n.setElevation(0)
    n.setTextColor(_colour(fg))
    if not b.enabled:
        n.setAlpha(0.45)
    else:
        n.setAlpha(1.0)


def set_enabled(b: toga.Button, on: bool):
    """Enable / disable with the Material 38% look on Android."""
    b.enabled = on
    if on_android():
        b._impl.native.setAlpha(1.0 if on else 0.45)


def group(labels, on_press, selected=None, height=44, gap=2):
    """A connected button group (M3 Expressive): outer corners fully round, inner corners small.
    Returns (row box, buttons). on_press(index)."""
    buttons = []
    n = len(labels)
    for i, label in enumerate(labels):
        b = toga.Button(label, on_press=lambda w, i=i: on_press(i), style=Pack(flex=1, height=height, font_size=t.BODY))
        b._corners = _group_corners(i, n, height)
        buttons.append(b)
    box = row(*buttons, gap=gap)
    select(buttons, selected)
    return box, buttons


def _group_corners(i, n, height):
    full, inner = height / 2, 8
    left = full if i == 0 else inner
    right = full if i == n - 1 else inner
    return (left, right, right, left)


def select(buttons, index):
    """Highlight one segment of a group (None: none)."""
    for i, b in enumerate(buttons):
        on = i == index
        corners = getattr(b, "_corners", None)
        if on and corners is not None:
            corners = tuple(min(c * 3, 24) if c < 12 else c for c in corners)  # selected segment rounds out
        paint(b, "filled" if on else "surface", corners)


# ---------------------------------------------------------------------------------------------- inputs
def field(widget, tone: str = t.SURFACE_HIGHEST):
    """A filled, rounded text field / selection / number input."""
    widget.style.color = t.ON_SURFACE
    widget.style.font_size = t.BODY
    if not on_android():
        widget.style.background_color = tone
        return widget
    n = widget._impl.native
    pad_h, pad_v = int(_px(widget, 16)), int(_px(widget, 12))
    background = _shape(widget, tone, t.FIELD_RADIUS)
    is_dropdown = hasattr(n, "setPopupBackgroundDrawable")
    if is_dropdown:  # a replaced background loses the arrow: draw one at the end
        from android import R
        from android.graphics.drawable import LayerDrawable
        from android.view import Gravity
        arrow = widget._impl._native_activity.getDrawable(R.drawable.arrow_down_float).mutate()
        arrow.setTint(_colour(t.ON_SURFACE_VARIANT))
        background = LayerDrawable([background, arrow])
        size = int(_px(widget, 16))
        background.setLayerSize(1, size, size)
        background.setLayerGravity(1, Gravity.CENTER_VERTICAL | Gravity.END)
        background.setLayerInsetEnd(1, pad_h)
        n.setPopupBackgroundDrawable(_shape(widget, t.SURFACE_HIGH, t.FIELD_RADIUS))
    n.setBackground(background)
    n.setPadding(pad_h, pad_v, pad_h + (int(_px(widget, 24)) if is_dropdown else 0), pad_v)
    if hasattr(n, "setHintTextColor"):
        n.setHintTextColor(_colour(t.ON_SURFACE_VARIANT))
    return widget


def switch(widget: toga.Switch):
    """M3 switch colours: primary track when on, outlined dark track when off."""
    widget.style.color = t.ON_SURFACE
    widget.style.font_size = t.BODY
    if not on_android():
        return widget
    from android.content.res import ColorStateList
    checked, unchecked = [16842912], [-16842912]  # android.R.attr.state_checked
    n = widget._impl.native
    n.setThumbTintList(ColorStateList([checked, unchecked], [_colour(t.ON_PRIMARY), _colour(t.OUTLINE)]))
    n.setTrackTintList(ColorStateList([checked, unchecked], [_colour(t.PRIMARY), _colour(t.SURFACE_HIGHEST)]))
    n.setTextColor(_colour(t.ON_SURFACE))
    return widget


def progress(widget: toga.ProgressBar):
    if on_android():
        from android.content.res import ColorStateList
        n = widget._impl.native
        n.setProgressTintList(ColorStateList.valueOf(_colour(t.PRIMARY)))
        n.setProgressBackgroundTintList(ColorStateList.valueOf(_colour(t.SURFACE_HIGHEST)))
    return widget


# ---------------------------------------------------------------------------------------------- window
def window(app):
    """Dark status bar, navigation bar and app bar in the surface colour (edge to edge look)."""
    if not on_android():
        return
    from android.graphics.drawable import ColorDrawable
    activity = app._impl.native
    win = activity.getWindow()
    win.setStatusBarColor(_colour(t.BACKGROUND))
    win.setNavigationBarColor(_colour(t.BACKGROUND))
    try:
        bar = activity.getSupportActionBar()
        if bar is not None:
            bar.setBackgroundDrawable(ColorDrawable(_colour(t.BACKGROUND)))
            bar.setElevation(0)
            bar.hide()  # the page has its own large title (M3 large top app bar)
    except Exception:  # noqa: BLE001 - an activity without an app bar
        pass
