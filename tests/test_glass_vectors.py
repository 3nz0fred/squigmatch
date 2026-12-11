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
    "Shared Glass test vectors, written by tests/test_glass_vectors.py (GLASS_WRITE_VECTORS=1 rewrites). One entry "
    "per theme under 'themes': the three built-in themes (dark, black, light) and every preset in each family it "
    "allows, keyed 'id@family'. Fields: 'family' = dark | black | light (the theme's family; light vs dark is never "
    "computed from colours); bg, card, text, text2, accent = the window colour, panel colour (Windows CARD = M3 "
    "surfaceContainerLow), TEXT, TEXT_2 and ACCENT as '#RRGGBB'; glass_primary, glass_secondary, glass_tertiary = "
    "the three backdrop blob colours as '#RRGGBB' (the theme's primary / secondary / tertiary roles); peak_alpha = "
    "glass_spec.backdrop_peak_alpha([text], [the three blobs], bg, start=backdrop.stops[0], "
    "floor=0.10): the strongest blob alpha, from 0.55 down in 0.05 steps rounded to 2 dp, at which text still reads "
    "4.5:1 over every blob composited at that alpha on bg (text2 and accent are recorded but do not drive the peak: "
    "secondary text and links sit on frosted strips, not on the blobs); "
    "panel_alpha = glass_spec.safe_panel_alpha(text, card, [composite(blob, peak_alpha, bg) for each blob] + [bg], "
    "start) with start = panel_alpha_dark (0.14) for the dark and black families or panel_alpha_light (0.55) for "
    "light: raised in 0.05 steps, each step rounded to 2 dp, capped at 0.85, until text reads 4.5:1 over "
    "composite(card, alpha, c) for every c in that list. composite() rounds each channel to the nearest integer "
    "(round half to even in Python, so use the same rounding) and contrast_ratio is WCAG 2.x."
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
            "accent": p["ACCENT"], "glass_primary": blobs[0], "glass_secondary": blobs[1], "glass_tertiary": blobs[2],
            "peak_alpha": peak, "panel_alpha": style.glass_panel_alpha_for(p, light=(fam == "light")),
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
