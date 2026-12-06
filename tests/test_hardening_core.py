"""8.5 hardening, core side: shelf default Q, strongest-N import, load_fit preamp, task supersede, User-Agent."""
import textwrap
import unittest

from squigmatch import __version__, manual_eq, online_presets, squig
from tests.test_audio_and_ui import _run_qt_script


class ManualEqImportTests(unittest.TestCase):
    def test_shelf_without_q_defaults_to_0707_and_peaking_to_1(self):
        eq, _w = manual_eq.ManualEq.from_text(
            "Filter 1: ON LS Fc 105 Hz Gain 3 dB\nFilter 2: ON HSC Fc 8000 Hz Gain -2 dB\n"
            "Filter 3: ON PK Fc 1000 Hz Gain 2 dB\nFilter 4: ON LSC Fc 90 Hz Gain 1 dB Q 0.5\n")
        self.assertEqual([b.q for b in eq.bands], [0.707, 0.707, 1.0, 0.5])

    def test_more_than_max_bands_keeps_the_strongest_in_file_order(self):
        # 14 lines: the two weakest (0.1 dB) come first and last, so "first 12" and "strongest 12" differ.
        gains = [0.1] + [float(g) for g in range(1, 13)] + [0.1]
        text = "".join(f"Filter {i}: ON PK Fc {100 * (i + 1)} Hz Gain {g} dB Q 1.0\n" for i, g in enumerate(gains))
        eq, warnings = manual_eq.ManualEq.from_text(text)
        self.assertEqual(len(eq.bands), manual_eq.MAX_BANDS)
        self.assertEqual([b.gain for b in eq.bands], [float(g) for g in range(1, 13)])
        self.assertEqual([b.fc for b in eq.bands], sorted(b.fc for b in eq.bands))
        self.assertTrue(any("strongest" in w and "2" in w for w in warnings), warnings)


class UserAgentTests(unittest.TestCase):
    def test_user_agent_carries_the_version_everywhere(self):
        self.assertEqual(squig.USER_AGENT, f"SquigMatch/{__version__}")
        self.assertEqual(online_presets.USER_AGENT, squig.USER_AGENT)
        self.assertEqual(squig.http().headers["User-Agent"], squig.USER_AGENT)

    def test_opra_is_fetched_over_https(self):
        self.assertTrue(online_presets.OPRA_URL.startswith("https://"))


class QtTests(unittest.TestCase):
    def _run(self, body):
        r = _run_qt_script("import os, sys, tempfile\nos.environ.setdefault('QT_QPA_PLATFORM', 'offscreen')\n"
                           "os.environ['SQUIGMATCH_HOME'] = tempfile.mkdtemp(prefix='sm-hard-')\n"
                           + textwrap.dedent(body))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

    def test_superseded_task_gets_its_stop_flag(self):
        self._run("""
            import time
            from PySide6.QtCore import QCoreApplication, QTimer
            from squigmatch.ui.tasks import TaskRunner
            app = QCoreApplication(sys.argv)
            runner = TaskRunner()
            seen = {}
            def slow(_r, should_stop):
                for _ in range(100):
                    if should_stop():
                        seen["stopped"] = True
                        return None
                    time.sleep(0.02)
                return "late"
            runner.start("c", slow, lambda r: None)
            QTimer.singleShot(100, lambda: runner.start("c", lambda _r, _s: "new", lambda r: None))
            QTimer.singleShot(900, app.quit)
            app.exec()
            runner.shutdown()
            assert seen.get("stopped"), seen
            print("OK")
        """)

    def test_load_fit_uses_the_preamp_of_the_kept_filters(self):
        self._run("""
            from PySide6.QtWidgets import QApplication
            app = QApplication(sys.argv)
            from squigmatch import dsp
            from squigmatch.dsp import PEQFilter
            from squigmatch.manual_eq import strongest_filters
            from squigmatch.ui.main_window import MainWindow
            w = MainWindow(); ed = w.eq_editor
            # 12 peaks, plus one weaker boost on the first: dropped by strongest_filters, so the two preamps differ
            filters = [PEQFilter("PK", 100.0 * (i + 1), 1.5, 1.0) for i in range(12)] + [PEQFilter("PK", 100.0, 1.0, 1.0)]
            kept = strongest_filters(filters)
            assert len(kept) == 12 and filters[-1] not in kept
            class WS:
                def active_filters(self): return filters
            ed.workspaces = {"iem": WS()}
            ed.load_fit("iem")
            assert abs(ed.model.preamp - dsp.preamp_for(kept)) < 1e-6, (ed.model.preamp, dsp.preamp_for(kept))
            assert abs(dsp.preamp_for(kept) - dsp.preamp_for(filters)) > 1e-3
            print("OK")
        """)


if __name__ == "__main__":
    unittest.main()
