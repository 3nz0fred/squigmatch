import unittest

import numpy as np

from squigmatch import dsp, export
from squigmatch.dsp import FREQ_GRID, PEQFilter
from squigmatch.manual_eq import (MAX_BANDS, MAX_UNDO, SET_POINTS, Band, ManualEq, next_set_point, q_for_octaves,
                                  spread_bands)

APO_SAMPLE = """# Headphone EQ (Equalizer APO export)
# Preamp is set so the peaks do not clip
Preamp: -5.8 dB
Filter 1: ON LSC Fc 105 Hz Gain 4.1 dB Q 0.70
Filter 2:   ON  PK  Fc 2795 Hz  Gain -2.3 dB  Q 1.40   # a dip at 2.8 kHz
Filter 3: OFF PK Fc 6900 Hz Gain 3.0 dB Q 2.10
Filter 4: ON HSC Fc 9800 Hz Gain -4.5 dB Q 0.80
"""

AUTOEQ_SAMPLE = (
    "Preamp: -6.1 dB\r\n"
    "Filter 1: ON PK Fc 45 Hz Gain 2.1 dB Q 0.70\r\n"
    "Filter 2: ON LS Fc 105 Hz Gain 4.4 dB Q 0.70\r\n"
    "Filter 3: ON PEQ Fc 4300 Hz Gain -1.8 dB Q 2.20\r\n"
    "Filter 4: ON HS Fc 10000 Hz Gain -3.0 dB Q 0.70\r\n"
)


def _three():
    eq = ManualEq()
    eq.add(3000.0, "PK", 2.0, 1.0)
    eq.add(100.0, "LSC", -3.0, 0.7)
    eq.add(8000.0, "HSC", 1.5, 0.9)
    return eq


class ClampingTests(unittest.TestCase):
    def test_add_clamps_every_field(self):
        eq = ManualEq()
        i = eq.add(5.0, "PK", 99.0, 0.01)
        b = eq.bands[i]
        self.assertEqual((b.fc, b.gain, b.q), (20.0, 30.0, 0.1))
        i = eq.add(1e9, "PK", -99.0, 1000.0)
        b = eq.bands[i]
        self.assertEqual((b.fc, b.gain, b.q), (20000.0, -30.0, 30.0))

    def test_set_field_clamps_and_returns_stored_value(self):
        eq = _three()
        self.assertEqual(eq.set_field(0, "gain", 45), 30.0)
        self.assertEqual(eq.set_field(0, "q", 0.0), 0.1)
        self.assertEqual(eq.set_field(0, "fc", 1e6), 20000.0)
        self.assertEqual(eq.set_field(0, "type", "LS"), "LSC")
        self.assertIs(eq.set_field(0, "enabled", 0), False)
        self.assertEqual(eq.bands[0], Band("LSC", 20000.0, 30.0, 0.1, False))

    def test_bad_values_are_rejected(self):
        eq = _three()
        with self.assertRaises(ValueError):
            eq.set_field(0, "fc", float("nan"))
        with self.assertRaises(ValueError):
            eq.set_field(0, "type", "LP")
        with self.assertRaises(ValueError):
            eq.set_field(0, "colour", 1)
        with self.assertRaises(IndexError):
            eq.set_field(7, "gain", 1.0)

    def test_preamp_is_clamped_to_slider_range(self):
        eq = ManualEq()
        self.assertEqual(eq.set_preamp(5.0), 0.0)
        self.assertEqual(eq.set_preamp(-99.0), -30.0)
        self.assertEqual(ManualEq(preamp=-40.0).preamp, -30.0)


class BandLimitTests(unittest.TestCase):
    def test_12_bands_then_refuses(self):
        self.assertEqual(MAX_BANDS, 12)
        eq = ManualEq()
        for k in range(MAX_BANDS):
            eq.add(100.0 + k)
        self.assertEqual(len(eq.bands), 12)
        with self.assertRaises(ValueError):
            eq.add(1000.0)
        with self.assertRaises(ValueError):
            eq.duplicate(0)
        self.assertEqual(len(eq.bands), 12)

    def test_constructor_and_fit_import_respect_the_limit(self):
        with self.assertRaises(ValueError):
            ManualEq([Band("PK", 1000.0, 0.0, 1.0)] * 13)
        # A bigger fit opens with its 12 strongest bands, still in frequency order
        filters = [PEQFilter("PK", 100.0 + k, 0.5 + 0.1 * k, 1.0) for k in range(20)]
        eq = ManualEq.from_filters(filters)
        self.assertEqual(len(eq.bands), 12)
        self.assertEqual([b.fc for b in eq.bands], [100.0 + k for k in range(8, 20)])


class EditTests(unittest.TestCase):
    def test_add_remove_duplicate_move_sort(self):
        eq = _three()
        self.assertEqual([b.fc for b in eq.bands], [3000.0, 100.0, 8000.0])
        eq.sort()
        self.assertEqual([b.fc for b in eq.bands], [100.0, 3000.0, 8000.0])
        self.assertEqual(eq.bands[0].type, "LSC")
        j = eq.duplicate(1)
        self.assertEqual(j, 2)
        self.assertEqual(eq.bands[2], eq.bands[1])
        eq.move(0, fc=250.0, gain=-6.5)
        self.assertEqual((eq.bands[0].fc, eq.bands[0].gain), (250.0, -6.5))
        eq.move(0, fc=5.0)  # clamped, gain unchanged
        self.assertEqual((eq.bands[0].fc, eq.bands[0].gain), (20.0, -6.5))
        eq.remove(2)
        self.assertEqual(len(eq.bands), 3)
        eq.remove(0)
        self.assertEqual([b.fc for b in eq.bands], [3000.0, 8000.0])

    def test_flatten_and_reset(self):
        eq = _three()
        eq.set_preamp(-4.0)
        eq.flatten()
        self.assertTrue(all(b.gain == 0.0 for b in eq.bands))
        self.assertEqual(eq.preamp, -4.0)
        eq.reset()
        self.assertEqual((eq.bands, eq.preamp), ([], 0.0))

    def test_bypass_keeps_band_and_hides_it_from_curves(self):
        eq = _three()
        eq.bypass(1)
        self.assertFalse(eq.bands[1].enabled)
        eq.bypass(1, bypassed=False)
        self.assertTrue(eq.bands[1].enabled)
        eq.bypass(0)
        self.assertEqual(len(eq.bands), 3)
        self.assertEqual(len(eq.to_filters()), 2)

    def test_band_response_for_a_bypassed_band_still_computes(self):
        eq = _three()
        eq.bypass(0)
        np.testing.assert_allclose(eq.band_response_db(0),
                                   dsp.cascade_db([PEQFilter("PK", 3000.0, 2.0, 1.0)]))


class CurveTests(unittest.TestCase):
    def test_response_equals_cascade_of_enabled_filters(self):
        eq = _three()
        eq.bypass(2)
        ref = dsp.cascade_db([PEQFilter("PK", 3000.0, 2.0, 1.0), PEQFilter("LSC", 100.0, -3.0, 0.7)])
        np.testing.assert_allclose(eq.response_db(), ref, atol=1e-12)
        self.assertEqual(eq.response_db().shape, FREQ_GRID.shape)
        np.testing.assert_allclose(eq.response_db(np.array([1000.0])),
                                   dsp.cascade_db(eq.to_filters(), np.array([1000.0])))

    def test_bypass_excluded_from_response(self):
        eq = _three()
        before = eq.response_db()
        eq.bypass(0)
        after = eq.response_db()
        self.assertFalse(np.allclose(before, after))
        only = ManualEq([eq.bands[1], eq.bands[2]])
        np.testing.assert_allclose(after, only.response_db(), atol=1e-12)

    def test_avoid_clipping_makes_peak_non_positive(self):
        eq = ManualEq([Band("PK", 1000.0, 12.0, 2.0), Band("HSC", 9000.0, 4.0, 0.7)], preamp=0.0)
        self.assertGreater(eq.clipping_over_db(), 10.0)
        new = eq.avoid_clipping()
        self.assertEqual(new, eq.preamp)
        self.assertLessEqual(eq.peak_db(), 0.05)
        self.assertGreater(eq.peak_db(), -0.11)  # rounded down to 0.1 dB, not further
        self.assertEqual(eq.clipping_over_db(), 0.0)
        self.assertAlmostEqual(eq.preamp * 10, round(eq.preamp * 10), places=9)  # on the 0.1 dB grid

    def test_avoid_clipping_with_only_cuts_leaves_preamp_at_zero(self):
        eq = ManualEq([Band("PK", 1000.0, -6.0, 2.0)], preamp=-3.0)
        self.assertEqual(eq.avoid_clipping(), 0.0)

    def test_peak_includes_preamp(self):
        eq = ManualEq([Band("PK", 1000.0, 6.0, 2.0)], preamp=-2.0)
        self.assertAlmostEqual(eq.curve_peak_db(), 6.0, places=6)
        self.assertAlmostEqual(eq.peak_db(), 4.0, places=6)
        self.assertAlmostEqual(eq.clipping_over_db(), 4.0, places=6)


class UndoTests(unittest.TestCase):
    def test_each_setter_is_one_step(self):
        eq = ManualEq()
        eq.add(1000.0)
        eq.set_field(0, "gain", 3.0)
        eq.set_preamp(-2.0)
        self.assertTrue(eq.undo())
        self.assertEqual(eq.preamp, 0.0)
        self.assertTrue(eq.undo())
        self.assertEqual(eq.bands[0].gain, 0.0)
        self.assertTrue(eq.undo())
        self.assertEqual(eq.bands, [])
        self.assertFalse(eq.undo())
        self.assertFalse(eq.can_undo)

    def test_redo_restores_and_a_new_change_cuts_the_redo_branch(self):
        eq = ManualEq()
        eq.add(1000.0)
        eq.add(2000.0)
        eq.undo()
        self.assertTrue(eq.can_redo)
        self.assertTrue(eq.redo())
        self.assertEqual(len(eq.bands), 2)
        eq.undo()
        eq.set_field(0, "gain", 5.0)  # new change: the 'add 2000 Hz' redo is gone
        self.assertFalse(eq.can_redo)
        self.assertFalse(eq.redo())
        eq.undo()
        self.assertEqual(len(eq.bands), 1)
        self.assertEqual(eq.bands[0].gain, 0.0)

    def test_begin_end_coalesces_a_drag_into_one_step(self):
        eq = _three()
        start = eq.bands[0].fc
        eq.begin_change()
        for f in (400.0, 800.0, 1200.0):
            eq.move(0, fc=f, gain=1.0 + f / 1000)
        eq.end_change()
        self.assertEqual(eq.bands[0].fc, 1200.0)
        self.assertTrue(eq.undo())  # one undo takes the whole drag back...
        self.assertEqual(eq.bands[0].fc, start)
        self.assertEqual(len(eq.bands), 3)  # ...and the three adds before it are still there
        self.assertTrue(eq.can_undo)
        self.assertTrue(eq.redo())
        self.assertEqual(eq.bands[0].fc, 1200.0)

    def test_empty_or_no_op_change_is_not_a_step(self):
        eq = _three()
        n = len(eq._undo)
        eq.begin_change()
        eq.end_change()
        eq.begin_change()
        eq.move(0, fc=eq.bands[0].fc)  # same value
        eq.end_change()
        eq.set_field(0, "gain", eq.bands[0].gain)
        self.assertEqual(len(eq._undo), n)

    def test_nested_changes_count_as_one(self):
        eq = _three()
        eq.begin_change()
        eq.begin_change()
        eq.set_preamp(-1.0)
        eq.end_change()
        eq.set_field(0, "gain", 9.0)
        self.assertFalse(eq.undo())  # undo is refused while a change is open
        eq.end_change()
        self.assertEqual(eq.preamp, -1.0)
        self.assertTrue(eq.undo())
        self.assertEqual((eq.preamp, eq.bands[0].gain), (0.0, 2.0))
        with self.assertRaises(RuntimeError):
            eq.end_change()

    def test_undo_history_is_capped_at_100_steps(self):
        eq = ManualEq()
        for k in range(MAX_UNDO + 5):
            eq.set_preamp(-(k % 30) - 1.0 - k * 0.001)
        steps = 0
        while eq.undo():
            steps += 1
        self.assertEqual(steps, MAX_UNDO)

    def test_avoid_clipping_and_flatten_are_steps(self):
        eq = ManualEq([Band("PK", 1000.0, 6.0, 1.0)])
        eq.avoid_clipping()
        eq.flatten()
        eq.undo()
        self.assertLess(eq.preamp, 0.0)
        eq.undo()
        self.assertEqual(eq.preamp, 0.0)


class ParseTests(unittest.TestCase):
    def test_realistic_apo_file(self):
        eq, warnings = ManualEq.from_text(APO_SAMPLE)
        self.assertEqual(warnings, [])
        self.assertAlmostEqual(eq.preamp, -5.8)
        self.assertEqual([b.type for b in eq.bands], ["LSC", "PK", "PK", "HSC"])
        self.assertEqual([b.enabled for b in eq.bands], [True, True, False, True])
        self.assertEqual((eq.bands[1].fc, eq.bands[1].gain, eq.bands[1].q), (2795.0, -2.3, 1.4))
        self.assertEqual(len(eq.to_filters()), 3)

    def test_autoeq_parametric_eq_with_crlf_and_aliases(self):
        eq, warnings = ManualEq.from_text(AUTOEQ_SAMPLE)
        self.assertEqual(warnings, [])
        self.assertAlmostEqual(eq.preamp, -6.1)
        self.assertEqual([b.type for b in eq.bands], ["PK", "LSC", "PK", "HSC"])
        self.assertEqual(eq.bands[3].fc, 10000.0)
        self.assertTrue(all(b.enabled for b in eq.bands))

    def test_shelf_and_peak_spellings(self):
        text = ("Preamp: 0 dB\nFilter 1: ON LSQ Fc 100 Hz Gain 1 dB Q 0.7\nFilter 2: ON HSQ Fc 8000 Hz Gain 1 dB Q 0.7\n"
                "Filter 3: ON PEQ Fc 1000 Hz Gain 1 dB Q 1\nFilter 4: ON HS Fc 9000 Hz Gain 1 dB Q 1\n")
        eq, warnings = ManualEq.from_text(text)
        self.assertEqual(warnings, [])
        self.assertEqual([b.type for b in eq.bands], ["LSC", "HSC", "PK", "HSC"])

    def test_filter_without_number_and_missing_on_off(self):
        eq, warnings = ManualEq.from_text("Preamp: -2 dB\nFilter: ON PK Fc 1000 Hz Gain 2 dB Q 1.0\nFilter: PK Fc 500 Hz Gain 1 dB Q 2\n")
        self.assertEqual(warnings, [])
        self.assertEqual(len(eq.bands), 2)
        self.assertTrue(eq.bands[1].enabled)

    def test_comments_blank_lines_and_extra_spaces(self):
        text = "\n\n   # only a comment\n  Preamp:    -3.5   dB  # inline comment\n\n   Filter   1 :  ON   PK   Fc  1000   Hz   Gain  2.0  dB   Q  1.0\n"
        eq, warnings = ManualEq.from_text(text)
        self.assertEqual(warnings, [])
        self.assertEqual(eq.preamp, -3.5)
        self.assertEqual(eq.bands[0].fc, 1000.0)

    def test_comma_decimals_are_not_read_and_are_reported(self):
        text = "Preamp: -5,8 dB\nFilter 1: ON PK Fc 105 Hz Gain 4,1 dB Q 0.70\nFilter 2: ON PK Fc 300 Hz Gain 1.0 dB Q 1.0\n"
        eq, warnings = ManualEq.from_text(text)
        self.assertEqual(len(eq.bands), 1)
        self.assertEqual(eq.bands[0].fc, 300.0)
        self.assertEqual(eq.preamp, 0.0)
        self.assertEqual(len(warnings), 2)
        self.assertTrue(any("line 1" in w and "preamp" in w for w in warnings))
        self.assertTrue(any("line 2" in w and "Gain" in w for w in warnings))

    def test_unknown_types_are_skipped_and_reported(self):
        text = ("Preamp: -1 dB\nFilter 1: ON PK Fc 100 Hz Gain 1 dB Q 1\n"
                "Filter 2: ON LP Fc 12000 Hz Gain 0 dB Q 0.7\n"
                "Filter 3: ON BP Fc 500 Hz Gain 0 dB Q 2\n"
                "GraphicEQ: 20 0.0; 1000 1.0\n")
        eq, warnings = ManualEq.from_text(text)
        self.assertEqual([b.fc for b in eq.bands], [100.0])
        self.assertEqual(len(warnings), 3)
        self.assertIn("'LP'", warnings[0])
        self.assertIn("line 3", warnings[0])
        self.assertIn("line 4", warnings[1])
        self.assertIn("'BP'", warnings[1])
        self.assertIn("GraphicEQ", warnings[2])

    def test_values_outside_limits_are_clamped_with_a_warning(self):
        eq, warnings = ManualEq.from_text("Filter 1: ON PK Fc 5 Hz Gain 40 dB Q 50\n")
        self.assertEqual((eq.bands[0].fc, eq.bands[0].gain, eq.bands[0].q), (20.0, 30.0, 30.0))
        self.assertEqual(len(warnings), 3)

    def test_missing_frequency_and_empty_input(self):
        eq, warnings = ManualEq.from_text("Filter 1: ON PK Gain 1 dB Q 1\n")
        self.assertEqual(eq.bands, [])
        self.assertIn("no Fc", warnings[0])
        eq, warnings = ManualEq.from_text("")
        self.assertEqual((eq.bands, eq.preamp), ([], 0.0))
        self.assertEqual(len(warnings), 1)

    def test_more_than_12_bands_in_a_file(self):
        text = "".join(f"Filter {k}: ON PK Fc {100 + k} Hz Gain 1 dB Q 1\n" for k in range(1, 16))
        eq, warnings = ManualEq.from_text(text)
        self.assertEqual(len(eq.bands), 12)
        self.assertEqual(len(warnings), 1)  # one note: 15 found, the 12 strongest kept, 3 dropped
        self.assertIn("3", warnings[0])


class ExportTests(unittest.TestCase):
    def test_apo_text_keeps_bypassed_bands_as_off_lines(self):
        eq, _ = ManualEq.from_text(APO_SAMPLE)
        text = eq.to_apo_text(header_lines=("exported",))
        self.assertTrue(text.startswith("# exported\nPreamp: -5.80 dB\n"))
        self.assertIn("Filter 3: OFF PK Fc 6900 Hz Gain 3.00 dB Q 2.100", text)
        self.assertIn("Filter 1: ON LSC Fc 105 Hz Gain 4.10 dB Q 0.700", text)

    def test_round_trip_apo(self):
        eq, _ = ManualEq.from_text(APO_SAMPLE)
        back, warnings = ManualEq.from_text(eq.to_apo_text())
        self.assertEqual(warnings, [])
        self.assertAlmostEqual(back.preamp, eq.preamp, places=2)
        self.assertEqual(len(back.bands), len(eq.bands))
        for a, b in zip(eq.bands, back.bands):
            self.assertEqual(a.type, b.type)
            self.assertEqual(a.enabled, b.enabled)
            self.assertAlmostEqual(a.fc, b.fc, delta=a.fc * 1e-5)
            self.assertAlmostEqual(a.gain, b.gain, places=2)
            self.assertAlmostEqual(a.q, b.q, places=3)

    def test_round_trip_autoeq(self):
        eq, _ = ManualEq.from_text(AUTOEQ_SAMPLE)
        text = eq.to_autoeq_text()
        self.assertIn("Q 0.70", text)
        back, warnings = ManualEq.from_text(text)
        self.assertEqual(warnings, [])
        self.assertEqual([(b.type, b.fc, b.gain) for b in back.bands], [(b.type, b.fc, round(b.gain, 2)) for b in eq.bands])

    def test_to_filters_and_from_filters(self):
        filters = [PEQFilter("PK", 1000.0, 3.0, 1.5), PEQFilter("LSC", 90.0, -2.0, 0.7)]
        eq = ManualEq.from_filters(filters, preamp=-3.1)
        self.assertEqual(eq.to_filters(), filters)
        self.assertEqual(eq.preamp, -3.1)
        eq.bypass(0)
        self.assertEqual(eq.to_filters(), [filters[1]])

    def test_wavelet_export_matches_existing_export_of_the_enabled_bands(self):
        eq = _three()
        eq.bypass(0)
        self.assertEqual(export.wavelet_from_filters(eq.to_filters()),
                         export.wavelet_from_filters([PEQFilter("LSC", 100.0, -3.0, 0.7),
                                                      PEQFilter("HSC", 8000.0, 1.5, 0.9)]))

    def test_dict_round_trip(self):
        eq = _three()
        eq.bypass(1)
        d = eq.to_dict()
        self.assertEqual(set(d), {"preamp", "bands"})
        self.assertEqual(ManualEq.from_dict(d).to_dict(), d)


class SortedInsertAndFullResetTests(unittest.TestCase):
    def test_insert_sorted_keeps_frequency_order_and_is_one_undo_step(self):
        eq = ManualEq()
        for fc in (1000.0, 100.0, 10000.0, 300.0, 3000.0):
            eq.insert_sorted(fc)
        self.assertEqual([b.fc for b in eq.bands], [100.0, 300.0, 1000.0, 3000.0, 10000.0])
        i = eq.insert_sorted(500.0, "LSC", 2.0, 0.7, False)
        self.assertEqual(i, 2)
        self.assertEqual(eq.bands[2], Band("LSC", 500.0, 2.0, 0.7, False))
        self.assertTrue(eq.undo())
        self.assertEqual([b.fc for b in eq.bands], [100.0, 300.0, 1000.0, 3000.0, 10000.0])

    def test_insert_sorted_does_not_reorder_existing_bands(self):
        eq = _three()                                   # 3000, 100, 8000
        i = eq.insert_sorted(5000.0)
        self.assertEqual(i, 2)                          # just before the first band with a higher frequency
        self.assertEqual([b.fc for b in eq.bands], [3000.0, 100.0, 5000.0, 8000.0])
        self.assertEqual(eq.insert_sorted(20000.0), 4)
        self.assertEqual(eq.insert_sorted(1.0), 0)      # clamped to 20 Hz, first
        self.assertEqual(eq.bands[0].fc, 20.0)

    def test_insert_sorted_respects_the_band_limit(self):
        eq = ManualEq([Band("PK", 100.0 * (k + 1), 0.0, 1.0) for k in range(MAX_BANDS)])
        with self.assertRaises(ValueError):
            eq.insert_sorted(1000.0)
        self.assertEqual(len(eq.bands), MAX_BANDS)

    def test_spread_bands(self):
        self.assertEqual(spread_bands(0), [])
        for n in range(1, MAX_BANDS + 1):
            bands = spread_bands(n)
            fcs = [b.fc for b in bands]
            self.assertEqual(len(fcs), n)
            self.assertEqual(fcs, sorted(set(fcs)))
            self.assertTrue(all(b.type == "PK" and b.gain == 0.0 and b.enabled for b in bands))
            self.assertTrue(all(20.0 <= f <= 20000.0 for f in fcs))
            self.assertEqual(len({b.q for b in bands}), 1)
            # centred: the first and last sit half a segment in from 20 Hz and 20 kHz
            seg = 3.0 / n
            self.assertAlmostEqual(np.log10(fcs[0]) - np.log10(20.0), seg / 2, delta=0.03)
            self.assertAlmostEqual(np.log10(20000.0) - np.log10(fcs[-1]), seg / 2, delta=0.03)
        self.assertEqual([b.fc for b in spread_bands(10)],
                         [28.0, 56.0, 110.0, 220.0, 450.0, 890.0, 1800.0, 3600.0, 7100.0, 14000.0])
        self.assertAlmostEqual(spread_bands(10)[0].q, 1.42, places=2)     # ~1 octave per band
        self.assertEqual(spread_bands(1)[0].q, 0.1)                       # clamped to the Q range

    def test_q_for_octaves(self):
        self.assertAlmostEqual(q_for_octaves(1.0), 1.414, places=3)
        self.assertAlmostEqual(q_for_octaves(1 / 3), 4.318, places=2)
        self.assertEqual(q_for_octaves(20.0), 0.1)
        self.assertEqual(q_for_octaves(0.001), 30.0)

    def test_full_reset_keeps_the_count_and_resets_everything(self):
        eq = _three()
        eq.bypass(1)
        eq.set_preamp(-4.0)
        before = eq.to_dict()
        n_undo = len(eq._undo)
        eq.full_reset()
        self.assertEqual(eq.bands, spread_bands(3))
        self.assertEqual(eq.preamp, 0.0)
        self.assertEqual(len(eq._undo), n_undo + 1)
        self.assertTrue(eq.undo())
        self.assertEqual(eq.to_dict(), before)
        empty = ManualEq()
        empty.full_reset()
        self.assertEqual(empty.bands, [])
        self.assertFalse(empty.can_undo)


if __name__ == "__main__":
    unittest.main()


def test_from_dict_fills_fields_a_serializer_left_out():
    # The Android app sent default fields out (a "PK" band with no "type"): 9.0.0's fit-import "type" error.
    from squigmatch.manual_eq import ManualEq
    eq = ManualEq.from_dict({"bands": [{}, {"fc": 200.0, "gain": -3.0}]})
    assert [(b.type, b.fc, b.gain, b.q, b.enabled) for b in eq.bands] == [("PK", 1000.0, 0.0, 1.0, True),
                                                                        ("PK", 200.0, -3.0, 1.0, True)]
    assert eq.preamp == 0.0


def test_strongest_filters_ranks_a_notch_above_16_khz_last():
    from squigmatch.dsp import PEQFilter
    from squigmatch.manual_eq import strongest_filters
    f = [PEQFilter("PK", 19600, -25.0, 12.0), PEQFilter("PK", 1000, 3.0, 1.0), PEQFilter("PK", 3000, -2.0, 2.0),
         PEQFilter("HSC", 18000, 4.0, 0.7)]
    kept = strongest_filters(f, 2)
    assert [x.fc for x in kept] == [1000, 18000]    # the shelf is broad and audible; the 19.6 kHz notch isn't
    assert strongest_filters(f, 4) == f             # nothing dropped: order and content untouched


def test_next_set_point():
    assert len(SET_POINTS) == 12 and list(SET_POINTS) == sorted(SET_POINTS)
    assert next_set_point([]) == 20.0
    assert next_set_point([20.0]) == 32.0
    assert next_set_point([20.0, 32.0]) == 63.0
    assert next_set_point([66.0, 20.0, 32.0]) == 125.0       # 66 Hz is within 1/6 octave of 63: taken
    assert next_set_point([32.0, 63.0]) == 20.0              # a hole after a row delete is refilled
    assert next_set_point([20.0, 63.0, 125.0]) == 32.0
    assert next_set_point(list(SET_POINTS)) is None
    assert next_set_point([f * 1.05 for f in SET_POINTS]) is None
    assert next_set_point(list(SET_POINTS[1:])) == 20.0


def test_avoid_clipping_gives_a_5_db_boost_exactly_minus_5():
    eq = ManualEq([Band("LSC", 105.0, 5.0, 0.7)])
    assert eq.avoid_clipping() == -5.0
    assert eq.peak_db() <= 0.001
