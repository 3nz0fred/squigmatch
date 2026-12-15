"""The knob and EQ-ball numbers Windows copies from Android are read from the Android source, so drift on either side
fails here (the Windows side is also pinned by tests/test_control_roles.py)."""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
EQ = ROOT / "android/app/src/main/java/app/squigmatch/android/eq"
VIEWS, GRAPH = EQ / "EqBandViews.kt", EQ / "EqGraph.kt"
PY = (ROOT / "squigmatch/ui/eq_editor.py")


@unittest.skipUnless(VIEWS.exists() and GRAPH.exists(), "the Android source is only present in a repository checkout")
class AndroidMirrorTests(unittest.TestCase):
    def test_knob_body_gradient_stops(self):
        kt = VIEWS.read_text(encoding="utf-8")
        self.assertIn("listOf(Color(0xFFFFFFFF), Color(0xFFF1F1F5), Color(0xFFC9C9D0))", kt)
        self.assertIn("listOf(mix(base, white, 0.30f), mix(base, white, 0.08f), mix(base, black, 0.7f))", kt)
        py = PY.read_text(encoding="utf-8")
        self.assertIn('stops = (QColor("#FFFFFF"), QColor("#F1F1F5"), QColor("#C9C9D0"))', py)
        self.assertIn("_oklab_mix(base, white, 0.30), _oklab_mix(base, white, 0.08), _oklab_mix(base, black, 0.7)", py)

    def test_knob_glow_alphas_and_widths(self):
        kt = VIEWS.read_text(encoding="utf-8")
        self.assertIn("alpha = if (dragging) 0.20f else 0.10f", kt)
        self.assertIn("Stroke(g.w * 2.6f", kt)
        self.assertIn("alpha = if (dragging) 0.40f else 0.22f", kt)
        self.assertIn("Stroke(g.w * 1.6f", kt)
        self.assertIn("((w * 2.6, 0.10, 0.20), (w * 1.6, 0.22, 0.40))", PY.read_text(encoding="utf-8"))

    def test_ball_halo_and_bypass_ring(self):
        kt = GRAPH.read_text(encoding="utf-8")
        self.assertIn("colour.copy(alpha = 0.28f), radius = radius * 1.7f", kt)
        self.assertIn("colour.copy(alpha = 0.7f), radius = radius", kt)
        self.assertIn("colour.copy(alpha = 0.8f)", kt)
        from squigmatch.ui import eq_editor
        self.assertEqual((eq_editor.HALO_ALPHA, eq_editor.HALO_SCALE), (0.28, 1.7))
        self.assertEqual((eq_editor.BYPASS_RING_ALPHA, eq_editor.BYPASS_TEXT_ALPHA), (0.7, 0.8))


if __name__ == "__main__":
    unittest.main()
