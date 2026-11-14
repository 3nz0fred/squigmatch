"""Listener preference layer (tilt / bass / treble / ear-gain), built from real exportable filters.

The target curve on screen is drawn from the *same* filters that get exported, so what you see
is exactly what you get (the old version drew an ideal tilt but exported a rough shelf pair).
"""
from __future__ import annotations

from dataclasses import dataclass

import numpy as np

from . import dsp
from .dsp import PEQFilter

# A dB/octave tilt pivoting at 1 kHz, made of 4 gentle shelves spaced 2.5 octaves apart.
# Deviation from an ideal straight tilt through 1 kHz: up to about 0.3 dB per dB/oct over 20 Hz - 20 kHz
# (largest around 11 kHz).
TILT_SHELF_FCS = (40.0, 226.0, 1280.0, 7241.0)
TILT_SHELF_Q = 0.6
TILT_OCT_PER_SHELF = 2.5

BASS_FC, BASS_Q = 105.0, 0.707
EARGAIN_FC, EARGAIN_Q = 2750.0, 1.5
TREBLE_FC, TREBLE_Q = 4500.0, 0.707


@dataclass(frozen=True)
class Preferences:
    tilt_db_oct: float = 0.0
    bass_db: float = 0.0
    treble_db: float = 0.0
    eargain_db: float = 0.0

    def is_flat(self) -> bool:
        return all(abs(v) < 0.01 for v in (self.tilt_db_oct, self.bass_db, self.treble_db, self.eargain_db))

    def summary(self) -> str:
        parts = []
        if abs(self.tilt_db_oct) >= 0.01:
            parts.append(f"Tilt {self.tilt_db_oct:+.2f} dB/oct")
        if abs(self.bass_db) >= 0.01:
            parts.append(f"Bass {self.bass_db:+.1f} dB")
        if abs(self.treble_db) >= 0.01:
            parts.append(f"Treble {self.treble_db:+.1f} dB")
        if abs(self.eargain_db) >= 0.01:
            parts.append(f"Ear gain {self.eargain_db:+.1f} dB")
        return ", ".join(parts) if parts else "Flat"


def preference_filters(p: Preferences) -> list[PEQFilter]:
    out = []
    if abs(p.tilt_db_oct) >= 0.01:
        g = round(TILT_OCT_PER_SHELF * p.tilt_db_oct, 2)
        for fc in TILT_SHELF_FCS:
            # Below the pivot use low shelves with the opposite sign: same slope, no wasted preamp.
            out.append(PEQFilter("LSC", fc, -g, TILT_SHELF_Q) if fc < 1000 else PEQFilter("HSC", fc, g, TILT_SHELF_Q))
    if abs(p.bass_db) >= 0.01:
        out.append(PEQFilter("LSC", BASS_FC, round(p.bass_db, 2), BASS_Q))
    if abs(p.eargain_db) >= 0.01:
        out.append(PEQFilter("PK", EARGAIN_FC, round(p.eargain_db, 2), EARGAIN_Q))
    if abs(p.treble_db) >= 0.01:
        out.append(PEQFilter("HSC", TREBLE_FC, round(p.treble_db, 2), TREBLE_Q))
    return out


def preference_contour_db(p: Preferences) -> np.ndarray:
    """Response of the preference filters, pivoted to 0 dB around 1 kHz for display."""
    resp = dsp.cascade_db(preference_filters(p))
    return resp - dsp.level_at(resp, 1000.0)
