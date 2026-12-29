"""Wavelet (GraphicEQ) text read as bands: what the EQ tab of both apps imports and pastes."""
import json
import re
import threading
import time
import unittest
from unittest import mock

import numpy as np

from squigmatch import dsp, export, graphic_eq, optimizer
from squigmatch.dsp import PEQFilter
from squigmatch.manual_eq import ManualEq
from squigmatch_mobile import bridge

RANGE = (dsp.FREQ_GRID >= 20.0) & (dsp.FREQ_GRID <= 16000.0)
DENSE = np.geomspace(20.0, 16000.0, 40001)   # far finer than anything the fit looks at

FIVE = [PEQFilter("LSC", 105.0, 5.0, 0.7), PEQFilter("PK", 250.0, -2.0, 0.8), PEQFilter("PK", 2750.0, 3.0, 1.2),
        PEQFilter("PK", 6000.0, -4.0, 3.0), PEQFilter("HSC", 9000.0, 3.0, 0.7)]


def read(text):
    return json.loads(bridge.eq_from_text(text))


def response(doc):
    return dsp.cascade_db([PEQFilter(b["type"], b["fc"], b["gain"], b["q"]) for b in doc["bands"]])


def line_on_grid(text):
    pairs = [p.split() for p in text.split(":", 1)[1].split(";") if p.strip()]
    return np.interp(np.log(dsp.FREQ_GRID), np.log([float(f) for f, _ in pairs]), [float(g) for _, g in pairs])


def dense_off(doc, text, preamp_line=0.0):
    """preamp + bands minus the line, on the dense grid."""
    pairs = [p.split() for p in text.split("GraphicEQ:", 1)[1].split(";") if p.strip()]
    line = np.interp(np.log(DENSE), np.log([float(f) for f, _ in pairs]), [float(g) for _, g in pairs])
    filters = [PEQFilter(b["type"], b["fc"], b["gain"], b["q"]) for b in doc["bands"]]
    return doc["preamp"] + dsp.cascade_db(filters, DENSE) - line - preamp_line


def peak(doc):
    filters = [PEQFilter(b["type"], b["fc"], b["gain"], b["q"]) for b in doc["bands"]]
    return doc["preamp"] + float(np.max(dsp.cascade_db(filters, DENSE)))


def said(doc):
    return " ".join(doc["warnings"])


class GraphicEqImport(unittest.TestCase):
    def check_fit(self, text, within, preamp_line=0.0):
        doc = read((f"Preamp: {preamp_line} dB\n" if preamp_line else "") + text)
        self.assertLessEqual(len(doc["bands"]), 12)
        m = re.search(r"Wavelet fit within ([\d.]+) dB: (\d+) bands? \(20 Hz to 16 kHz\)", said(doc))
        self.assertIsNotNone(m, said(doc))
        self.assertEqual(int(m.group(2)), len(doc["bands"]))
        low = re.search(r"plays ([\d.]+) dB quieter", said(doc))
        real = float(np.max(np.abs(dense_off(doc, text, preamp_line) + (float(low.group(1)) if low else 0.0))))
        self.assertLessEqual(real, float(m.group(1)) + 0.06)     # the number is not an understatement
        self.assertGreater(real, float(m.group(1)) - 0.16)       # ...and is the real one, to 0.1 dB
        self.assertLessEqual(real, within)
        return doc

    def test_our_own_export_comes_back_with_the_same_shape_and_level(self):
        text = export.wavelet_from_filters(FIVE)
        doc = self.check_fit(text, 0.6)
        again = export.wavelet_from_filters(ManualEq.from_dict(doc).to_filters())
        diff = (line_on_grid(again) - line_on_grid(text))[RANGE]
        self.assertLess(float(np.ptp(diff - np.median(diff))), 1.2)
        self.assertLessEqual(peak(doc), 0.01)   # the line's headroom is kept

    def test_shelves_and_a_preamp_survive_the_round_trip(self):
        eq = {"preamp": -7.0, "bands": [{"type": "LSC", "fc": 100.0, "gain": 6.0, "q": 0.7, "enabled": True},
                                        {"type": "HSC", "fc": 8000.0, "gain": -5.0, "q": 0.7, "enabled": True}]}
        text = json.loads(bridge.eq_export(json.dumps(eq), "wavelet"))["text"]
        doc = self.check_fit(text, 0.4)
        again = json.loads(bridge.eq_export(json.dumps(doc), "wavelet"))["text"]
        self.assertLess(float(np.max(np.abs(line_on_grid(again) - line_on_grid(text))[RANGE])), 0.7)

    def test_a_preamp_line_beside_the_curve_counts(self):
        line = export.wavelet_from_filters(FIVE[:1])
        plain, with_preamp = read(line), read("Preamp: -3 dB\n" + line)
        self.assertAlmostEqual(with_preamp["preamp"], plain["preamp"] - 3.0, places=1)

    def test_odd_but_readable_text(self):
        want = read("GraphicEQ: 20 -6.5; 200 -6.5; 1000 -1.5; 5000 -6.5; 20000 -6.5")
        self.assertTrue(want["bands"])
        for text in ("\ufeffgraphiceq :  20   -6,5 ;200 -6,5;1000 -1,5; 5000 -6,5; 20000 -6,5;\r\n",
                     "# a comment\r\nGraphicEQ: 5000 -6.5; 20 -6.5; 20000 -6.5; 1000 -1.5; 200 -6.5;;",
                     "GraphicEQ: 20 -6.5; 200 -6.5; 1000 9; 1000 -1.5; 5000 -6.5; 20000 -6.5"):
            doc = read(text)
            self.assertEqual((doc["bands"], doc["preamp"]), (want["bands"], want["preamp"]), text)

    def test_unreadable_points_are_left_out_and_counted(self):
        doc = read("GraphicEQ: 20 -6; 100 nan; 200 inf; 300 1e999; 400 5000; 1e12 3; -5 2; words; 700; 1000 -1; 20000 -6")
        self.assertTrue(doc["bands"])
        self.assertIn("8 points", said(doc))

    def test_too_little_too_much_and_nothing(self):
        for text in ("GraphicEQ:", "GraphicEQ: 1000 -3", "GraphicEQ: 1000 -3; 1000 -4", "GraphicEQ: nonsense; more",
                     "GraphicEQ: " + "; ".join(f"{20 + i} 0" for i in range(6000)),
                     "GraphicEQ: 20 1; 30 2;" + " " * 300_000):
            doc = read(text)
            self.assertEqual((doc["bands"], doc["preamp"]), ([], 0.0), text[:40])
            self.assertIn("Wavelet", said(doc), text[:40])

    def test_thousands_of_points(self):
        pts = "; ".join(f"{f:.3f} {g:.3f}" for f, g in zip(np.geomspace(20, 20000, 4000),
                                                           dsp.cascade_db(FIVE[2:3], np.geomspace(20, 20000, 4000)) - 4))
        self.check_fit("GraphicEQ: " + pts, 0.6)

    def test_a_flat_line_needs_no_bands(self):
        doc = read(export.wavelet_from_filters([]))
        self.assertEqual(doc["bands"], [])
        self.assertAlmostEqual(doc["preamp"], -0.2, places=2)
        self.assertIn("flat", said(doc))

    def test_a_bad_fit_still_loads_with_its_number(self):
        f = np.geomspace(20, 20000, 127)
        pts = "; ".join(f"{a:.0f} {-10 + (8 if i % 4 < 2 else -8)}" for i, a in enumerate(f))
        doc = self.check_fit("GraphicEQ: " + pts, 40.0)
        self.assertTrue(doc["bands"])

    def test_filter_lines_win(self):
        doc = read("Preamp: -2 dB\nFilter 1: ON PK Fc 1000 Hz Gain 2 dB Q 1\nGraphicEQ: 20 -9; 20000 -9\n")
        self.assertEqual([b["fc"] for b in doc["bands"]], [1000.0])
        self.assertEqual(doc["preamp"], -2.0)
        self.assertEqual(doc["warnings"], ["line 3: GraphicEQ line skipped, the Filter lines were used"])

    def test_only_the_first_curve_is_used(self):
        doc = read("GraphicEQ: 20 -5; 1000 0; 20000 -5\nGraphicEQ: 20 0; 1000 -9; 20000 0\n")
        first = read("GraphicEQ: 20 -5; 1000 0; 20000 -5")
        self.assertEqual(doc["bands"], first["bands"])
        self.assertIn("first", said(doc))

    def test_preamp_and_bands_never_go_above_zero_and_a_lowering_is_said(self):
        shape = [(20, 6), (100, 6), (300, 0), (20000, 0)]
        for offset, preamp_line in ((1, 0), (0.1, 0), (0, 0), (-1, 0), (-7, 0), (0, -2), (-7, -2)):
            text = "GraphicEQ: " + "; ".join(f"{f} {g + offset}" for f, g in shape)
            doc = self.check_fit(text, 0.6, preamp_line)
            over = 6.0 + offset + preamp_line           # how far the line itself goes above 0
            self.assertLessEqual(peak(doc), 0.01, (offset, preamp_line))
            low = re.search(r"plays ([\d.]+) dB quieter", said(doc))
            if over > 0.3:
                self.assertIsNotNone(low, (offset, preamp_line, said(doc)))
                self.assertAlmostEqual(float(low.group(1)), over, delta=0.35)
            elif over < -0.3:
                self.assertIsNone(low, (offset, preamp_line, said(doc)))

    def test_a_line_quieter_than_the_preamp_can_go_says_it_plays_louder(self):
        doc = read("GraphicEQ: 20 -50; 20000 -50")
        self.assertEqual(doc["preamp"], -30.0)
        self.assertIn("20.0 dB louder", said(doc))

    def test_the_number_holds_between_the_grid_points(self):
        narrow = export.wavelet_from_filters([PEQFilter("PK", 137, -8, 20), PEQFilter("LSC", 105, 4, 0.7)])
        self.check_fit(narrow, 2.0)
        self.check_fit("GraphicEQ: 20 -6; 1000 -6; 1003 4; 1006 -6; 20000 -6", 11.0)

    def test_a_switched_off_filter_does_not_beat_the_curve(self):
        line = "GraphicEQ: 20 -6; 200 -6; 1000 -1; 5000 -6; 20000 -6"
        doc = read("Filter 1: OFF PK Fc 1000 Hz Gain 2 dB Q 1\n" + line)
        self.assertEqual(doc["bands"], read(line)["bands"])
        self.assertIn("Switched-off", said(doc))

    def test_thousands_commas(self):
        want = read("GraphicEQ: 20 -6; 1000 -1.5; 10000 -6; 20000 -6")
        got = read("GraphicEQ: 20 -6; 1,000 -1.5; 10,000 -6; 20,000 -6")
        self.assertTrue(want["bands"])
        self.assertEqual((got["bands"], got["preamp"]), (want["bands"], want["preamp"]))

    def test_a_wrapped_curve_is_read_whole_or_not_at_all(self):
        want = read("GraphicEQ: 20 -6; 200 -6; 1000 -1; 5000 -6; 20000 -6")
        for text in ("GraphicEQ: 20 -6; 200 -6;\n1000 -1; 5000 -6; 20000 -6\n",
                     "GraphicEQ:\n20 -6; 200 -6; 1000\n-1; 5000 -6;\n\n20000 -6"):
            doc = read(text)
            self.assertEqual((doc["bands"], doc["preamp"]), (want["bands"], want["preamp"]), text)
            self.assertNotIn("not understood", said(doc))
        for text in ("GraphicEQ: 20 -6; 200 -6; 10\n00 -1; 5000 -6", "GraphicEQ: 20 -6; 200 -6;\n1000 -1dB; 5000 -6"):
            doc = read(text)
            self.assertEqual(doc["bands"], [], text)
            self.assertIn("several lines", said(doc), text)

    def test_an_empty_curve_line_does_not_hide_a_good_one(self):
        line = "GraphicEQ: 20 -6; 200 -6; 1000 -1; 5000 -6; 20000 -6"
        for first in ("GraphicEQ:", "GraphicEQ: junk", "GraphicEQ: 20 1"):
            self.assertEqual(read(first + "\n" + line)["bands"], read(line)["bands"], first)

    def test_a_very_long_text_still_gives_its_filter_lines(self):
        doc = read("Preamp: -2 dB\nFilter 1: ON PK Fc 1000 Hz Gain 2 dB Q 1\nGraphicEQ: 20 1" + "; 30 1" * 50_000)
        self.assertEqual(([b["fc"] for b in doc["bands"]], doc["preamp"]), ([1000.0], -2.0))

    def test_a_newer_curve_or_a_stop_ends_an_older_fit(self):
        f = np.geomspace(20, 20000, 127)
        jagged = "GraphicEQ: " + "; ".join(f"{a:.0f} {-10 + (8 if i % 4 < 2 else -8)}" for i, a in enumerate(f))
        for newer in (lambda: read("GraphicEQ: 20 -6; 1000 -1; 20000 -6"), bridge.eq_fit_stop):
            got = []
            older = threading.Thread(target=lambda: got.append(read(jagged)))
            older.start()
            time.sleep(0.4)
            newer()
            older.join(1.5)
            self.assertFalse(older.is_alive())
            self.assertEqual(got[0]["bands"], [])
            self.assertIn("stopped", said(got[0]))

    def test_notes_after_the_curve_are_not_part_of_it(self):
        line = "GraphicEQ: 20 -6; 200 -6; 1000 -1; 5000 -6; 20000 -6"
        want = read(line)["bands"]
        for note in ("---", "- note", "2024 version", "1. first try", "-- \n2024 version"):
            doc = read(line + "\n" + note)
            self.assertEqual(doc["bands"], want, (note, said(doc)))

    def test_a_true_minus_sign_is_a_minus(self):
        line = "GraphicEQ: 20 -6; 200 -6; 1000 -1; 5000 -6; 20000 -6"
        doc = read(line.replace("-", "\u2212"))
        self.assertEqual((doc["bands"], doc["preamp"]), (read(line)["bands"], read(line)["preamp"]))

    def test_at_the_preamp_floor_it_never_claims_it_cannot_clip(self):
        for text in ("GraphicEQ: 20 -60; 20000 60", "GraphicEQ: 20 40; 200 40; 1000 0; 20000 0\nPreamp: -30 dB"):
            doc = read(text)
            self.assertEqual(doc["preamp"], -30.0)
            self.assertGreater(peak(doc), 0.5)
            self.assertIn("can still clip", said(doc))
            self.assertNotIn("cannot clip", said(doc))

    def test_many_short_lines_are_quick(self):
        for text in ("GraphicEQ: 20 1\n" * 12_000, "GraphicEQ:\n" + "1;\n" * 60_000):
            self.assertLessEqual(len(text), graphic_eq.MAX_CHARS)
            began = time.monotonic()
            read(text)
            self.assertLess(time.monotonic() - began, 0.6, text[:20])

    def test_the_old_reader_is_unchanged(self):
        eq, warnings = ManualEq.from_text("GraphicEQ: 20 0; 1000 1")
        self.assertEqual(eq.bands, [])
        self.assertIn("not read here", warnings[0])


class GivingUpInTheTidyUp(unittest.TestCase):
    def test_a_stop_while_a_band_is_being_moved_keeps_the_better_fit(self):
        target = dsp.cascade_db(FIVE)
        cfg = optimizer.OptimizerConfig(n_bands=6, smoothing=False)
        state = {"before": None, "moved": False}
        insert = optimizer._best_insertion

        def progress(info):
            if info["bands"] == cfg.n_bands:
                state["before"] = info["rmse"]

        def bad_move(*args):
            if state["before"] is None:
                return insert(*args)
            state["moved"] = True           # the tidy-up's move: a plainly worse place, then time is up
            return np.array([3.0, 12.0, 0.0]), 1

        with mock.patch.object(optimizer, "_best_insertion", bad_move):
            result = optimizer.fit(np.zeros_like(target), target, cfg, progress=progress,
                                   should_stop=lambda: state["moved"])
        self.assertTrue(result.stopped)
        self.assertLessEqual(result.rmse_db, state["before"] * 1.005)


if __name__ == "__main__":
    unittest.main()
