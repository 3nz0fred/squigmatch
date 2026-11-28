"""Material 3 Expressive, dark scheme: the colour roles, shapes and type sizes the phone app uses.

Colours are the standard M3 dark roles (tone 80 accents on tone 6-24 surfaces) from a blue seed, with
the curve colours matching the PC app (teal source, orange target, green source + EQ, purple EQ).
Shapes follow M3 Expressive: large rounded cards (28 dp), fully rounded buttons and fields.

Toga's Pack only sets colours and fonts, so on Android `style_native()` adds the rounded shapes, switch
tints and ripple through the native views (Chaquopy). Everywhere else those calls do nothing.
"""
from __future__ import annotations

# ---- colour roles (M3 dark)
BACKGROUND = "#111318"
SURFACE = "#111318"
SURFACE_LOW = "#191C20"
SURFACE_CONTAINER = "#1D2024"
SURFACE_HIGH = "#282A2F"
SURFACE_HIGHEST = "#33353A"
ON_SURFACE = "#E2E2E9"
ON_SURFACE_VARIANT = "#C4C6D0"
OUTLINE = "#8E9099"
OUTLINE_VARIANT = "#44474F"
PRIMARY = "#A8C7FF"
ON_PRIMARY = "#0A305F"
PRIMARY_CONTAINER = "#284777"
ON_PRIMARY_CONTAINER = "#D6E3FF"
SECONDARY_CONTAINER = "#3E4759"
ON_SECONDARY_CONTAINER = "#DAE2F9"
TERTIARY = "#E3BADA"
TERTIARY_CONTAINER = "#5B3D57"
ON_TERTIARY_CONTAINER = "#FFD7F5"
ERROR = "#FFB4AB"
ERROR_CONTAINER = "#93000A"

# ---- what each curve is drawn in (tone-80 versions of the PC app's colours)
SOURCE = "#7FD3FF"
TARGET = "#FFB95C"
POST = "#7DDB8F"
EQ = "#D7B3FF"
ERR = "#FFB4AB"
SIDE_COLOUR = {"source": SOURCE, "target": TARGET}

# ---- shape (dp) and type (sp)
CARD_RADIUS = 28
FIELD_RADIUS = 16
PILL = 999
DISPLAY = 28
HEADLINE = 20
TITLE = 16
BODY = 14
LABEL = 12
