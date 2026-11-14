import subprocess
import sys
import textwrap
import unittest
from pathlib import Path

import numpy as np
from scipy.signal import sosfilt

from squigmatch import audio, dsp
from squigmatch.dsp import PEQFilter

ROOT = Path(__file__).resolve().parents[1]


class AudioEngineTests(unittest.TestCase):
    def test_band_count_changes_between_blocks_never_break_rendering(self):
        eng = audio.AudioEngine()
        for n in (1, 7, 2, 12, 0, 5):
            eng.set_filters([PEQFilter("PK", 200 * (i + 1), 3, 1) for i in range(n)])
            out = eng.render(1024)
            self.assertEqual(out.shape, (1024, 2))
            self.assertTrue(np.all(np.isfinite(out)))

    def test_short_custom_buffer_wraps(self):
        eng = audio.AudioEngine()
        eng.custom_audio = np.ones((100, 2), np.float32) * 0.1
        eng.set_source("custom_file")
        self.assertEqual(eng.render(1024).shape, (1024, 2))

    def test_loudness_matched_bypass_is_as_loud_as_eq(self):
        eng = audio.AudioEngine()
        eng.set_source("pink_noise")
        eng.set_filters([PEQFilter("LSC", 100, 8, 0.7), PEQFilter("PK", 3000, 6, 1.0), PEQFilter("HSC", 8000, -5, 0.7)])

        def k_weighted_db(mode):
            eng.mode, eng._pos, eng._zi = mode, 0, None
            x = np.vstack([eng.render(1024) for _ in range(200)]).astype(np.float64)[20000:]
            y = sosfilt(dsp.K_WEIGHT_SOS_48K, x, axis=0)
            return 10 * np.log10(np.mean(y ** 2))

        self.assertAlmostEqual(k_weighted_db("eq"), k_weighted_db("bypass"), delta=0.5)


def _run_qt_script(body: str):
    code = "import sys; sys.path.insert(0, r'%s')\n" % ROOT + textwrap.dedent(body)
    return subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, timeout=180,
                          encoding="utf-8", errors="replace",
                          env={**__import__("os").environ, "QT_QPA_PLATFORM": "offscreen", "PYTHONIOENCODING": "utf-8"})


class QtSafetyTests(unittest.TestCase):
    def test_exception_in_slot_does_not_abort_the_app(self):
        r = _run_qt_script("""
            from squigmatch.ui.errors import install_exception_hooks
            install_exception_hooks()
            from PyQt6.QtCore import QCoreApplication, QTimer
            app = QCoreApplication(sys.argv)
            def boom(): raise PermissionError("simulated export failure")
            QTimer.singleShot(10, boom)
            QTimer.singleShot(300, app.quit)
            app.exec()
            print("ALIVE")
        """)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("ALIVE", r.stdout)

    def test_stale_task_results_are_dropped(self):
        r = _run_qt_script("""
            import time
            from PyQt6.QtCore import QCoreApplication, QTimer
            from squigmatch.ui.tasks import TaskRunner
            app = QCoreApplication(sys.argv)
            runner = TaskRunner()
            got = []
            def slow(_r, _s): time.sleep(0.6); return "A (picked first)"
            def fast(_r, _s): time.sleep(0.1); return "B (picked last)"
            runner.start("source", slow, got.append)
            QTimer.singleShot(50, lambda: runner.start("source", fast, got.append))
            QTimer.singleShot(1200, app.quit)
            app.exec()
            print("GOT", got)
        """)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("GOT ['B (picked last)']", r.stdout)


GUI_SCRIPT = r"""
import os, pathlib, tempfile, time
import numpy as np
home = tempfile.mkdtemp(prefix="sm-gui-")
os.environ["SQUIGMATCH_HOME"] = home
from squigmatch import squig
def fake_entry(model, brand, variants, rig, kind):
    vs = [{"name": v, "file": model + " " + v} for v in variants]
    return {"model": model, "brand": brand, "short": model[len(brand):].strip(), "reviewer": "Rev", "rig": rig,
            "kind": kind, "base_url": "https://fake.test/data/", "variants": vs,
            "label": model + "  —  [Rev | " + rig + "]"}
FAKE = {"iem": [fake_entry("Kiwi Ears Performer 8s", "Kiwi Ears", ["Default"], "711", "iem"),
                fake_entry("ThieAudio Monarch MkIV", "ThieAudio", ["mode: standard", "mode: rumble"], "711", "iem"),
                fake_entry("Moondrop Blessing 2", "Moondrop", ["no filter", "tips: Spinfit W1"], "711", "iem")],
        "headphone": [fake_entry("Sennheiser HD 600", "Sennheiser", ["Default"], "hp", "headphone")]}
squig.build_index = lambda force_refresh=False, progress=None, max_workers=16, kind="iem": FAKE[kind]
from squigmatch.ui.errors import install_exception_hooks
install_exception_hooks()
from PyQt6.QtWidgets import QApplication, QMessageBox, QInputDialog
app = QApplication(sys.argv)
QMessageBox.question = staticmethod(lambda *a, **k: QMessageBox.StandardButton.Yes)
for name in ("warning", "information", "critical"):
    setattr(QMessageBox, name, staticmethod(lambda *a, **k: print("DIALOG", a[1:3], flush=True)))
names = iter(["Performer 8s to Monarch MkIV", "Second: profile?"])
QInputDialog.getText = staticmethod(lambda *a, **k: (next(names), True))
apo = pathlib.Path(home) / "apo_config"
apo.mkdir()
(apo / "config.txt").write_text("Preamp: -2 dB\n", encoding="utf-8")
from squigmatch.ui import workspace as wsmod
wsmod.APO_CONFIG_DIRS = (apo,)
from squigmatch.ui.main_window import MainWindow
from squigmatch import library, measurements, dsp
from squigmatch.dsp import PEQFilter
from tests.util import iem_like_curve, fr_text

def pump(sec=0.3):
    end = time.time() + sec
    while time.time() < end:
        app.processEvents(); time.sleep(0.01)

def wait(cond, sec=60):
    end = time.time() + sec
    while not cond() and time.time() < end:
        app.processEvents(); time.sleep(0.02)

w = MainWindow(); w.show(); pump()
print("TABS", [w.tabs.tabText(i) for i in range(w.tabs.count())])
ws = w.workspaces["iem"]
wait(lambda: ws.index)
ones = np.ones(dsp.FREQ_GRID.size, bool)
src = measurements.Measurement(spl=iem_like_curve(1), valid=ones, label="Kiwi Ears Performer 8s — Rev",
                               model="Kiwi Ears Performer 8s", reviewer="Rev", rig="711", brand="Kiwi Ears", short="Performer 8s")
tgt_curve = iem_like_curve(1) + dsp.cascade_db([PEQFilter("PK", 3000, 4, 1.0), PEQFilter("LSC", 90, 3, 0.7)])
tgt = measurements.Measurement(spl=tgt_curve, valid=ones, label="ThieAudio Monarch MkIV — Rev",
                               model="ThieAudio Monarch MkIV", reviewer="Rev", rig="711", brand="ThieAudio", short="Monarch MkIV")
ws.entries["source"], ws.entries["target"] = ws.index[0], ws.index[1]
ws._add_measurements("source", [src], True)
ws._add_measurements("target", [tgt], True)
print("PROFILE", ws.profile_name())
ws.bands_spin.setValue(40); pump(0.1)
print("PLACEBO", ws.placebo_lbl.isVisible(), "|", ws.start_btn.text())
ws._start_fit(); wait(lambda: ws.fit_result is not None and ws.start_btn.isEnabled())
print("FIT", ws.fit_result.requested_bands, len(ws.base_filters) + ws.fit_result.dropped_bands, "|", ws.status_lbl.text()[:22])
ws._push_apo()
print("FILES", sorted(p.name for p in apo.iterdir()))
print("CONFIG1", (apo / "config.txt").read_text(encoding="utf-8").splitlines()[-1])
ws._push_apo()
cfg = (apo / "config.txt").read_text(encoding="utf-8")
print("CONFIG2", cfg.splitlines()[-1], "| markers", cfg.count("SquigMatch active profile"), "| kept", "Preamp: -2 dB" in cfg)
print("APOHEADER", [l for l in (apo / "Performer 8s to Monarch MkIV.txt").read_text(encoding="utf-8").splitlines() if l.startswith("# Profile")])

ws._toggle_list("source", library.OWNED)
ws._toggle_list("target", library.FAVOURITES)
q = ws.quick["source"]
print("QUICK", [q.itemText(i) for i in range(q.count())])
print("BUTTONS", ws.fav_btn["target"].text(), ws.mine_btn["source"].text())
ws.open_library(); pump()
lw = ws.library_window
lw.tips.setText("spinfit"); lw.apply()
print("LIB_TIPS", lw.model.rowCount(), [r[1] for r in lw.model.rows])
lw.tips.clear(); lw.brand.setCurrentIndex(lw.brand.findData("ThieAudio")); lw.apply()
print("LIB_BRAND", [r[0].model for r in lw.model.rows])
lw.clear_filters(); lw.scope.setCurrentIndex(2); lw.apply()
print("LIB_FAVS", [(r[0].model, r[0].variant) for r in lw.model.rows])

fr = pathlib.Path(home) / "my_measurement.txt"
fr.write_text(fr_text(dsp.FREQ_GRID, iem_like_curve(3)), encoding="utf-8")
ws.load_item("target", library.LibraryItem(kind="iem", model="my_measurement", path=str(fr)))
wait(lambda: ws.stacks["target"] and ws.stacks["target"][0].source_path)
print("LOCAL", ws.stacks["target"][0].model, "|", ws.profile_name())

w.tabs.setCurrentIndex(1); pump()
hp = w.workspaces["headphone"]
wait(lambda: hp.index)
print("HP", len(hp.index), hp.comp_chk.isVisibleTo(hp), hp.search["source"].placeholderText()[:23])
w.close(); pump()
print("DONE", flush=True)
"""


class GuiIntegrationTests(unittest.TestCase):
    def test_tabs_library_placebo_and_apo_push(self):
        r = _run_qt_script(GUI_SCRIPT)
        out = r.stdout
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("DONE", out, r.stderr[-3000:])
        self.assertNotIn("DIALOG", out)
        self.assertIn("TABS ['IEMs', 'Headphones']", out)
        self.assertIn("PROFILE Performer 8s to Monarch MkIV", out)
        self.assertIn("PLACEBO True | ▶ Fit EQ (placebo strength)", out)
        self.assertIn("FIT 40 40", out)
        self.assertIn("'Performer 8s to Monarch MkIV.txt'", out)
        self.assertIn("CONFIG1 Include: Performer 8s to Monarch MkIV.txt", out)
        self.assertIn("CONFIG2 Include: Second profile.txt | markers 1 | kept True", out)
        self.assertIn("APOHEADER ['# Profile: Performer 8s to Monarch MkIV']", out)
        self.assertIn("— My IEMs —", out)
        self.assertIn("BUTTONS ★ ✓ Mine", out)
        self.assertIn("LIB_TIPS 1 ['tips: Spinfit W1']", out)
        self.assertIn("LIB_BRAND ['ThieAudio Monarch MkIV']", out)
        self.assertIn("LIB_FAVS [('ThieAudio Monarch MkIV', 'mode: standard')]", out)
        self.assertIn("LOCAL my_measurement | Performer 8s to my_measurement", out)
        self.assertIn("HP 1 False Search source headphone", out)


if __name__ == "__main__":
    unittest.main()
