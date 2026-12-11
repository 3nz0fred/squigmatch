"""The shared Glass test vectors (tests/data/glass_vectors.json): per theme, the palette colours the contrast rules use
and the two numbers they produce (backdrop peak alpha, panel alpha). The Android Glass tests read the same file and
must reproduce the numbers. Regenerate deliberately: GLASS_WRITE_VECTORS=1."""
import json
import os
import unittest
from pathlib import Path

from squigmatch.ui import glass_spec, style, themes

FILE = Path(__file__).resolve().parent / "data" / "glass_vectors.json"

DOC = (
    "Shared Glass test vectors, written by tests/test_glass_vectors.py (GLASS_WRITE_VECTORS=1 rewrites). One entry per "
    "theme under 'themes'. Every number below is reproducible from the colours in the same entry.\n"
    "ENTRIES. 'dark', 'black', 'light' are the Windows built-in themes (Apple hex colours): Android has no such "
    "themes, so these three are function-only cases (colours in, numbers out) for the contrast functions. Every other "
    "key is 'presetId@family': a colour-theme preset drawn in the family dark, black or light, where the colours come "
    "from the generated Material roles of that preset in that family. 'black' differs from 'dark' only in that the "
    "roles are generated with true black (trueBlack = true: the surface tones are black, near-black cards), "
    "and its family start alpha is the dark one.\n"
    "FIELDS (all colours '#RRGGBB'). family = dark | black | light (never computed from the colours). bg = surface "
    "(window colour), card = surfaceContainerLow (panel colour), text = onSurface, text2 = onSurfaceVariant, accent = "
    "primary, accent_hover = mix(primary, onSurface, 0.18) per channel (the link colour; round half to even), caption "
    "= text2 (the status caption is drawn in text2 on a strip), glass_primary / glass_secondary / glass_tertiary = "
    "the primary / secondary / tertiary roles (the three backdrop blob colours; for the built-ins accent / teal / "
    "pink).\n"
    "FORMULAS. Channels are c = byte / 255 (double). Linear value: c / 12.92 when c <= 0.04045, else ((c + 0.055) / "
    "1.055) ** 2.4. Luminance L = 0.2126 R + 0.7152 G + 0.0722 B (linear). contrast(a, b) = (max(La, Lb) + 0.05) / "
    "(min(La, Lb) + 0.05). composite(top, alpha, under) per channel: round_half_even((t * alpha + u * (1 - alpha)) "
    "* 255) with t and u the 0..1 channels, evaluated in that order in double precision, written as two hex digits.\n"
    "peak_alpha = backdrop_peak_alpha([text], [glass_primary, glass_secondary, glass_tertiary], bg, start = "
    "backdrop.stops[0] = 0.55, floor = 0.10). Text colours that do not reach 4.5 against plain bg are skipped (that "
    "failure predates the style); if every text colour is skipped the result is start. Loop: a = start (the "
    "unrounded value); while a > floor + 1e-9: if every kept text colour reaches contrast >= 4.5 over every "
    "composite(blob, a, bg) return a; else a = round(a - 0.05, 2) (re-rounded to 2 decimals each step). The loop "
    "ends by returning floor, untested.\n"
    "panel_alpha = safe_panel_alpha(text, card, backs, start) with backs = [composite(blob, peak_alpha, bg) for each "
    "blob] + [bg] and start = panel_alpha_dark 0.14 for the dark and black families, panel_alpha_light 0.55 for light. "
    "Loop: a = start; while a < 0.85 - 1e-9: if contrast(text, composite(card, a, b)) >= 4.5 for every b in backs "
    "return a; else a = round(a + 0.05, 2). Ends by returning 0.85 (the cap), untested. So steps start from the "
    "unrounded start (0.14, 0.19, 0.24 ...), not a snapped grid.\n"
    "strip_alpha (the frosted strips under rows of text drawn on the window: top bars, link rows, captions, the tab "
    "bar) = the maximum of safe_panel_alpha(t, card, backs, start) over t in [text, text2, accent, accent_hover] "
    "(caption is text2, so it is covered), skipping any t that does not reach 4.5 against plain bg; if all are "
    "skipped the result is start. It uses the same backs and start as panel_alpha.\n"
    "status_pill_alpha (the pill behind a status label such as the rig warning, drawn only while it has text) is "
    "filled with bg (the window colour, not card) at this alpha. Colours: warning and danger are the semantic orange "
    "and red (fixed inputs, not generated from the theme; for the presets they are the family base orange and red). "
    "Rule: for t in [warning, danger]: need(t) = min(4.5, contrast(t, bg)). Loop: a = start (the unrounded family "
    "start as for panel_alpha); while a < 1.0 - 1e-9: if for every t and every b in backs (the same backs as "
    "panel_alpha) contrast(t, composite(bg, a, b)) >= need(t) return a; else a = round(a + 0.05, 2). The loop ends "
    "by returning 1.0, untested: the cap is 1.00, where the pill is exactly the window colour and a label reads as "
    "it does on the plain window (Current). So a status colour is never worse than Current. No colour is skipped.\n"
    "BUILT-INS: for 'dark', 'black' and 'light' the fields accent_hover, warning, danger and every other colour are "
    "fixed input hexes (Apple colours), not derived: accent_hover is NOT the mix formula there (dark #409CFF, light "
    "#0064D6)."
)


def _entries() -> dict:
    out = {}
    cases = [(t, t, style.PALETTES[t]) for t in style.THEMES]
    for spec in themes.load_presets():
        seen = set()
        for choice in ("dark", "black", "light"):
            fam = themes.resolve_family(spec, choice)
            if fam not in seen:
                seen.add(fam)
                cases.append((f"{spec['id']}@{fam}", fam, themes.to_windows_palette(spec, fam, style.PALETTES[fam])))
    for key, fam, p in cases:
        peak = style.backdrop_peak_alpha_for(p)
        blobs = style.glass_blob_colours(p)
        out[key] = {
            "family": fam, "bg": p["BG"], "card": p["CARD"], "text": p["TEXT"], "text2": p["TEXT_2"],
            "accent": p["ACCENT"], "accent_hover": p["ACCENT_HOVER"], "caption": p["TEXT_2"],
            "glass_primary": blobs[0], "glass_secondary": blobs[1], "glass_tertiary": blobs[2],
            "peak_alpha": peak, "panel_alpha": style.glass_panel_alpha_for(p, light=(fam == "light")),
            "strip_alpha": style.glass_strip_alpha_for(p, light=(fam == "light")),
            "warning": p["ORANGE"], "danger": p["RED"],
            "status_pill_alpha": style.glass_status_pill_alpha_for(p, light=(fam == "light")),
        }
    return out


def _document() -> dict:
    return {"_doc": DOC, "themes": _entries()}


class VectorTests(unittest.TestCase):
    def test_vectors_file_is_current(self):
        doc = _document()
        if os.environ.get("GLASS_WRITE_VECTORS"):
            FILE.write_text(json.dumps(doc, indent=1) + "\n", encoding="utf-8")
        self.assertEqual(json.loads(FILE.read_text(encoding="utf-8")), doc)

    def test_vectors_cover_the_themes_and_presets(self):
        data = json.loads(FILE.read_text(encoding="utf-8"))["themes"]
        for t in style.THEMES:
            self.assertIn(t, data)
        for spec in themes.load_presets():
            self.assertTrue(any(k.startswith(spec["id"] + "@") for k in data), spec["id"])
        self.assertGreater(len(data), 20)

    def test_vector_numbers_follow_the_rules(self):
        for key, e in json.loads(FILE.read_text(encoding="utf-8"))["themes"].items():
            blobs = [e["glass_primary"], e["glass_secondary"], e["glass_tertiary"]]
            self.assertEqual(e["peak_alpha"], glass_spec.backdrop_peak_alpha(
                [e["text"]], blobs, e["bg"]), key)
            seen = [glass_spec.composite(b, e["peak_alpha"], e["bg"]) for b in blobs] + [e["bg"]]
            g = glass_spec.glass_values()
            start = g["panel_alpha_light" if e["family"] == "light" else "panel_alpha_dark"]
            self.assertEqual(e["panel_alpha"], glass_spec.safe_panel_alpha(e["text"], e["card"], seen, start), key)
            self.assertEqual(e["strip_alpha"], glass_spec.strip_alpha(
                [e["text"], e["text2"], e["accent"], e["accent_hover"]], e["card"], seen, e["bg"], start), key)
            self.assertEqual(e["caption"], e["text2"])
            self.assertEqual(e["status_pill_alpha"], glass_spec.status_pill_alpha(
                [e["warning"], e["danger"]], e["bg"], seen, start), key)
            self.assertLessEqual(e["status_pill_alpha"], 1.0)
