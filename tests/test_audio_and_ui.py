import json
import os
import subprocess
import sys
import tempfile
import textwrap
import time
import unittest
from pathlib import Path

import numpy as np
from scipy.signal import sosfilt

from squigmatch import audio, dsp, squig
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

    def test_loudness_match_holds_for_every_test_signal(self):
        """With a bass boost, the kick-drum signal used to play 5 dB louder than its 'matched' bypass."""
        eng = audio.AudioEngine()
        eng.set_filters([PEQFilter("LSC", 105, 8, 0.707), PEQFilter("PK", 3000, -4, 1.0)])

        def k_weighted_db(mode):
            eng.mode, eng._pos, eng._zi = mode, 0, None
            x = np.vstack([eng.render(4096) for _ in range(117)]).astype(np.float64)[4096:]  # ~10 s: the whole loop
            y = sosfilt(dsp.K_WEIGHT_SOS_48K, x, axis=0)
            return 10 * np.log10(np.mean(y ** 2))

        for source in ("bass_transient", "harmonic_pad", "sine_sweep", "pink_noise"):
            eng.set_source(source)
            self.assertAlmostEqual(k_weighted_db("eq"), k_weighted_db("bypass"), delta=0.5, msg=source)
        eng.custom_audio = (0.2 * np.sin(2 * np.pi * 60 * np.arange(48000) / 48000))[:, None].repeat(2, axis=1).astype(np.float32)
        eng.set_source("custom_file")
        self.assertAlmostEqual(k_weighted_db("eq"), k_weighted_db("bypass"), delta=0.5, msg="custom file")


def _run_qt_script(body: str, **env):
    # A hang prints every thread's stack (stderr) and ends the script before the 180 s timeout, so a stuck test
    # says where it is stuck instead of just timing out.
    code = ("import sys, faulthandler; faulthandler.dump_traceback_later(150, exit=True)\n"
            "sys.path.insert(0, r'%s')\n" % ROOT + textwrap.dedent(body))
    return subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, timeout=180,
                          encoding="utf-8", errors="replace",
                          env={**os.environ, "QT_QPA_PLATFORM": "offscreen", "PYTHONIOENCODING": "utf-8",
                               "SQUIGMATCH_EXIT_DEBUG": "1", **env})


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
def fake_entry(model, brand, variants, rig, kind, rev="Rev"):
    vs = [{"name": v, "file": model + " " + v} for v in variants]
    return {"model": model, "brand": brand, "short": model[len(brand):].strip(), "reviewer": rev, "rig": rig,
            "kind": kind, "base_url": "https://" + rev.lower() + ".test/data/", "variants": vs,
            "label": model + "  —  [" + rev + " | " + rig + "]"}
FAKE = {"iem": [fake_entry("Kiwi Ears Performer 8s", "Kiwi Ears", ["Default"], "711", "iem"),
                fake_entry("ThieAudio Monarch MkIV", "ThieAudio", ["mode: standard", "mode: rumble"], "711", "iem"),
                fake_entry("Moondrop Blessing 2", "Moondrop", ["no filter", "tips: Spinfit W1"], "711", "iem"),
                fake_entry("Moondrop Blessing 2", "Moondrop", ["Default"], "711", "iem", rev="Aaa"),
                fake_entry("MOONDROP Blessing2", "MOONDROP", ["Default"], "711", "iem", rev="Bbb"),
                fake_entry("Moondrop Blessing 2", "Moondrop", ["Default"], "5128", "iem", rev="Other rig"),
                fake_entry("Moondrop Blessing 2", "Moondrop", ["Default"], "711", "iem", rev="Zed")],
        "headphone": [fake_entry("Sennheiser HD 600", "Sennheiser", ["Default"], "hp", "headphone")]}
squig.build_index = lambda force_refresh=False, progress=None, max_workers=16, kind="iem": FAKE[kind]
from squigmatch import target_curves
CURVES = {"iem": target_curves.merge_curves(
              target_curves.db_curves(squig.DBTarget("Super* Review", "711", "https://squig.link/data/"),
                                      'targets = [{ type:"Reference", files:["Super 22", "Harman IE 2019"] }];')
              + target_curves.db_curves(squig.DBTarget("Big 5128", "5128", "https://big.test/5128/data/"),
                                        'targets = [{ type:"Reference", files:["Harman IE 2019"] }];')),
          "headphone": target_curves.merge_curves(target_curves.db_curves(
              squig.DBTarget("Super* Review", "hp", "https://squig.link/headphones/data/", "headphone"),
              'targets = [{ type:"Reference", files:["Harman 2015", "Sennheiser HD 600"] }];'))}
target_curves.build_index = lambda kind="iem", force_refresh=False, progress=None, max_workers=16, dbs=None, verify=True: CURVES[kind]
from squigmatch.ui.errors import install_exception_hooks
install_exception_hooks()
from PyQt6.QtWidgets import QApplication, QMessageBox, QInputDialog
app = QApplication(sys.argv)
TAG, NAMES, FAIL = ["DIALOG"], ["Performer 8s to Monarch MkIV", "Second: profile?"], [None]
ANSWERS = {"Replace this file?": QMessageBox.StandardButton.No}
QMessageBox.question = staticmethod(lambda *a, **k: ANSWERS.get(a[1], QMessageBox.StandardButton.Yes))
for name in ("warning", "information", "critical"):
    setattr(QMessageBox, name, staticmethod(lambda *a, **k: print(TAG[0], a[1], flush=True)))
QInputDialog.getText = staticmethod(lambda *a, **k: (NAMES.pop(0), True))
apo = pathlib.Path(home) / "apo_config"
apo.mkdir()
(apo / "config.txt").write_bytes(b"Preamp: -2 dB\r\n")
from squigmatch.ui import workspace as wsmod
wsmod.APO_CONFIG_DIRS = (apo,)
wsmod._push_dialog = lambda parent, default_name, outputs, assignments: (NAMES.pop(0), "")  # "All outputs"
wsmod.apo_outputs.list_outputs = lambda *a, **k: []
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

before = (apo / "config.txt").read_bytes()
print("CONFIG_BYTES", before.startswith(b"Preamp: -2 dB\r\n\r\n# SquigMatch active profile"), before.count(b"\n") == before.count(b"\r\n"))
TAG[0] = "REFUSED"
NAMES.append(" Config. "); ws._push_apo()
print("RESERVED", (apo / "config.txt").read_bytes() == before, len([p for p in apo.iterdir() if ".squigmatch-backup-" not in p.name]))
(apo / "peace.txt").write_bytes(b"# Peace's own file\r\n")
NAMES.append("peace"); ws._push_apo()
print("FOREIGN", (apo / "peace.txt").read_bytes() == b"# Peace's own file\r\n", (apo / "config.txt").read_bytes() == before)
ansi = "# Kopfh\u00f6rer\r\nPreamp: -4 dB\r\n".encode("cp1252")
(apo / "config.txt").write_bytes(ansi)
NAMES.append("HD 600 to 300\u03a9"); ws._push_apo()
print("ANSI", (apo / "config.txt").read_bytes() == ansi, len([p for p in apo.iterdir() if ".squigmatch-backup-" not in p.name]), "|", ws.status_lbl.text()[:11])
(apo / "config.txt").write_bytes(before)
# A protected folder: direct writes are refused, so the push asks for admin rights once and writes both files that way
from squigmatch import elevate
real_write = pathlib.Path.write_bytes
def refuse(self, data):
    if self.parent == apo:
        raise PermissionError("Access is denied")
    return real_write(self, data)
pathlib.Path.write_bytes = refuse
from squigmatch import apo_push
real_replace = apo_push._replace
def refuse_swap(path, data, **kw):
    if pathlib.Path(path).parent == apo:
        raise PermissionError("Access is denied")
    return real_replace(path, data, **kw)
apo_push._replace = refuse_swap
ADMIN = []
def fake_admin(files, timeout_s=120.0, runner=None, **kw):
    ADMIN.append(sorted(p.name for p in files if ".squigmatch-backup-" not in p.name))
    for path, data in files.items():
        real_write(path, data)
elevate.write_files_as_admin = fake_admin
elevate.available = lambda: True
NAMES.append("Admin push"); ws._push_apo()
print("ADMIN", ADMIN, (apo / "Admin push.txt").exists(), "Admin push.txt" in (apo / "config.txt").read_text(encoding="utf-8"),
      "|", ws.status_lbl.text())
def declined(files, timeout_s=120.0, runner=None, **kw):
    raise elevate.ElevationCancelled()
elevate.write_files_as_admin = declined
NAMES.append("Declined push"); ws._push_apo()
print("DECLINED", (apo / "Declined push.txt").exists(), "|", ws.status_lbl.text()[:40])
pathlib.Path.write_bytes = real_write
apo_push._replace = real_replace
TAG[0] = "DIALOG"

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

def fake_download(entry, variant=None, use_cache=True):
    variant = variant or entry["variants"][0]
    if entry["reviewer"] == FAIL[0]:
        raise FileNotFoundError("gone")
    return measurements.Measurement(spl=iem_like_curve(7), valid=ones, label=entry["model"] + " — " + entry["reviewer"],
                                    model=entry["model"], reviewer=entry["reviewer"], rig=entry["rig"], variant=variant["name"],
                                    brand=entry["brand"], short=entry["short"], base_url=entry["base_url"], file=variant["file"])
squig.download_measurement = fake_download
FAIL[0] = "Rev"   # the reviewer that was searched for can't be downloaded: the first curve is someone else's
ws.search["source"].setText(FAKE["iem"][2]["label"])
ws._stack_all("source"); wait(lambda: len(ws.stacks["source"]) == 3)
item = ws.current_item("source")
print("STACK", [m.reviewer for m in ws.stacks["source"]], "| saves", item.reviewer, item.base_url, "|", ws.status_lbl.text())
ws._toggle_list("source", library.OWNED)
print("MINE", [(i.reviewer, i.model) for i in ws.library.get("iem", library.OWNED)][-1], ws.mine_btn["source"].text())

# Target curves: the second dropdown on the target card
def fake_curve(curve, use_cache=True):
    return measurements.Measurement(spl=iem_like_curve(11), valid=ones, label=target_curves.measurement_label(curve),
                                    model=curve["name"], reviewer=curve["reviewer"], rig=curve["rig"], short=curve["name"],
                                    base_url=curve["base_url"], file=curve["name"] + " Target.txt")
target_curves.download_curve = fake_curve
wait(lambda: ws.curves_loaded)
cc = ws.curve_combo
print("CURVE_ITEMS", [cc.itemText(i) for i in range(cc.count())])
ws._on_curve_text("super 22")
wait(lambda: ws.target_curve() is not None)
print("CURVE", ws.search["target"].text(), "|", ws.rig_lbl["target"].text(), "|", cc.currentText(), "|", ws.profile_name())
ws._swap()
print("SWAP", ws.status_lbl.text()[:40], ws.stacks["source"][0].model)
ws._toggle_list("target", library.OWNED)
print("CURVE_MINE", ws.status_lbl.text()[:40], ws.mine_btn["target"].isEnabled())
ws._toggle_list("target", library.FAVOURITES)
print("CURVE_STAR", ws.fav_btn["target"].text(), [ws.quick["target"].itemText(i) for i in range(ws.quick["target"].count())
                                                 if "◎" in ws.quick["target"].itemText(i)],
      any("◎" in ws.quick["source"].itemText(i) for i in range(ws.quick["source"].count())))
ws._start_fit(); wait(lambda: ws.fit_result is not None and ws.start_btn.isEnabled() and ws.base_filters)
print("CURVE_FIT", len(ws.base_filters) > 0, ws._names()[1])
snap = ws.settings_snapshot()
print("SNAP", snap["target_curve"]["name"], snap["target_curve"]["rig"])
ws._choose("target", FAKE["iem"][3]["label"]); wait(lambda: ws.stacks["target"][0].model == "Moondrop Blessing 2")
print("BACK", ws.target_curve() is None, repr(cc.currentText()), ws.rig_lbl["target"].text(), ws.mine_btn["target"].isEnabled())
ws.apply_snapshot(snap); wait(lambda: ws.target_curve() is not None)
print("RESTORED", ws.target_curve()["name"], cc.currentText())
fav = [i for i in ws.library.get("iem", library.FAVOURITES) if i.is_curve][0]
ws.load_item("source", fav)
print("CURVE_SOURCE", ws.status_lbl.text()[:44])
ws._on_curve_text("harman 5128"); wait(lambda: ws.target_curve()["rig"] == "5128")
print("CURVE_RIG", ws.rig_warn.text()[:40], ws._last["fit_ok"])
old = {k: v for k, v in snap.items() if k != "target_curve"}
ws.apply_snapshot(old)
print("OLD_SNAP", ws.target_curve()["name"])

w.tabs.setCurrentIndex(1); pump()
hp = w.workspaces["headphone"]
wait(lambda: hp.index)
print("HP", len(hp.index), hp.comp_chk.isVisibleTo(hp), hp.search["source"].placeholderText()[:23])
wait(lambda: hp.curves_loaded)
print("HP_CURVES", [hp.curve_combo.itemText(i) for i in range(hp.curve_combo.count())])
w.close(); pump()
print("DONE", flush=True)
"""


class SelfTestTests(unittest.TestCase):
    def test_self_test_writes_a_report_and_exits(self):
        """The check packaging/smoke_test.py runs on the built exe, here run from source."""
        home = Path(tempfile.mkdtemp(prefix="sm-selftest-"))
        entries = [{"model": f"Test IEM {i}", "brand": "Test", "short": f"IEM {i}", "reviewer": "Rev", "rig": "711",
                    "kind": "iem", "base_url": "https://example.invalid/data/", "label": f"Test IEM {i}  —  [Rev | 711]",
                    "variants": [{"name": "Default", "file": f"Test IEM {i}"}]} for i in range(60)]
        (home / squig.index_cache_path(squig.KIND_IEM).name).write_text(json.dumps(entries), encoding="utf-8")
        report = home / "report.json"
        r = _run_qt_script(f"""
            from squigmatch.ui.app import main
            sys.exit(main(["--self-test", r"{report}"]))
        """, SQUIGMATCH_HOME=str(home))
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        got = json.loads(report.read_text(encoding="utf-8"))
        self.assertEqual((got["ok"], got["iems"], got["tabs"]), (True, 60, ["IEMs", "Headphones", "Compare", "EQ editor", "Device EQ"]))
        self.assertEqual(got["audio"], audio.AUDIO_AVAILABLE)
        self.assertGreater(got["colour_presets"], 5)
        self.assertIs(got["glass_values"], True)
        self.assertFalse((home / "error.log").exists())


class GuiIntegrationTests(unittest.TestCase):
    def test_tabs_library_placebo_and_apo_push(self):
        r = _run_qt_script(GUI_SCRIPT)
        out = r.stdout
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("DONE", out, r.stderr[-3000:])
        self.assertNotIn("DIALOG", out)
        self.assertIn("TABS ['IEMs', 'Headphones', 'Compare', 'EQ editor', 'Device EQ']", out)
        self.assertIn("PROFILE Performer 8s to Monarch MkIV", out)
        self.assertIn("PLACEBO True | Fit EQ  ·  placebo strength", out)
        self.assertIn("FIT 40 40", out)
        self.assertIn("'Performer 8s to Monarch MkIV.txt'", out)
        self.assertIn("CONFIG1 Include: Performer 8s to Monarch MkIV.txt", out)
        self.assertIn("CONFIG2 Include: Second profile.txt | markers 1 | kept True", out)
        self.assertIn("APOHEADER ['# Profile: Performer 8s to Monarch MkIV']", out)
        self.assertIn("CONFIG_BYTES True True", out)            # no BOM added, line endings kept
        self.assertIn("RESERVED True 3", out)                   # a profile named "config" never replaces config.txt
        self.assertIn("FOREIGN True True", out)                 # someone else's file is not overwritten unasked
        self.assertIn("ANSI True 4 | Not pushed:", out)         # a name config.txt can't hold: nothing written at all
        self.assertIn("ADMIN [['Admin push.txt', 'config.txt']] True True | Active in Equalizer APO: Admin push.txt", out)
        self.assertIn("DECLINED False | Not pushed: admin permission was decline", out)
        self.assertEqual(out.count("REFUSED Choose another name"), 2)
        self.assertIn("STACK ['Aaa', 'Bbb', 'Zed'] | saves Aaa https://aaa.test/data/ | Source: median of 3 reviewers' "
                      "measurements of Moondrop Blessing 2 (1 more could not be downloaded).", out)
        self.assertIn("MINE ('Aaa', 'Moondrop Blessing 2') ✓ Mine", out)
        self.assertIn("— My IEMs —", out)
        self.assertIn("BUTTONS ★ ✓ Mine", out)
        self.assertIn("LIB_TIPS 1 ['tips: Spinfit W1']", out)
        self.assertIn("LIB_BRAND ['ThieAudio Monarch MkIV']", out)
        self.assertIn("LIB_FAVS [('ThieAudio Monarch MkIV', 'mode: standard')]", out)
        self.assertIn("LOCAL my_measurement | Performer 8s to my_measurement", out)
        self.assertIn("HP 1 False Search headphones", out)
        self.assertIn("CURVE_ITEMS ['', '— Standard targets (2) —', 'Harman IE 2019  ·  Big 5128 | 5128', "
                      "'Harman IE 2019  ·  Super* Review | 711', '— Reviewer targets (1) —', 'Super 22  ·  Super* Review | 711']", out)
        self.assertIn("CURVE ◎ Super 22  ·  Super* Review target | target curve · 711 rig | "
                      "Super 22  ·  Super* Review | 711 | Blessing 2 to Super 22", out)
        self.assertIn("SWAP Not swapped: the target is a target curv Moondrop Blessing 2", out)
        self.assertIn("CURVE_MINE A target curve can be a favourite (☆), n False", out)
        self.assertIn("CURVE_STAR ★ ['◎ Super 22  —  Super* Review target | 711'] False", out)
        self.assertIn("CURVE_FIT True Super 22 target curve (Super* Review, 711)", out)
        self.assertIn("SNAP Super 22 711", out)
        self.assertIn("BACK True '' 711 rig True", out)
        self.assertIn("RESTORED Super 22 Super 22  ·  Super* Review | 711", out)
        self.assertIn("CURVE_SOURCE A target curve can only be the target — load", out)
        self.assertIn("CURVE_RIG This is a 5128 target; shown as-is on 71 True", out)   # a target curve never blocks over its rig
        self.assertIn("OLD_SNAP Harman IE 2019", out)
        self.assertIn("HP_CURVES ['', '— Standard targets (2) —', 'Harman 2015  ·  Super* Review | hp', "
                      "'Sennheiser HD 600  ·  Super* Review | hp']", out)


if __name__ == "__main__":
    unittest.main()


class ExitOrderTests(unittest.TestCase):
    def test_tasks_are_stopped_before_the_thread_pools_are_joined(self):
        # threading runs its exit hooks newest first: end_all_tasks must come after concurrent.futures' hook in the
        # list, or the pools are joined while tasks still submit to them and Python hangs at exit.
        r = _run_qt_script("""
            import threading
            from PyQt6.QtCore import QCoreApplication
            app = QCoreApplication([])
            from squigmatch.ui import tasks
            t = tasks.Task(1, lambda: None)
            import concurrent.futures.thread as cft
            names = [getattr(getattr(f, "func", f), "__name__", "") for f in threading._threading_atexits]
            assert "_python_exit" in names and "_exit_hook" in names, names
            assert names.index("_exit_hook") > names.index("_python_exit"), names
            print("OK")
        """)
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("OK", r.stdout)

    def _stuck_tasks_script(self, tail: str):
        return _run_qt_script(textwrap.dedent("""
            import time
            from concurrent.futures import ThreadPoolExecutor
            from PyQt6.QtCore import QCoreApplication
            app = QCoreApplication([])
            from squigmatch.ui import tasks
            def asleep(progress, stopped):           # stuck in a call that never looks at the stop flag
                time.sleep(60)
            def pools(progress, stopped):            # keeps submitting to thread pools, like the index downloads
                while True:
                    with ThreadPoolExecutor(4) as ex:
                        list(ex.map(lambda x: time.sleep(0.01), range(8)))
            running = [tasks.Task(i, fn) for i, fn in enumerate((asleep, pools, pools))]
            for t in running:
                t.start()
            time.sleep(0.5)
            print("end of script", flush=True)
        """) + tail)

    def test_exit_with_stuck_tasks_is_quick_and_keeps_the_exit_code(self):
        t0 = time.monotonic()
        r = self._stuck_tasks_script("")
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("end of script", r.stdout)
        self.assertLess(time.monotonic() - t0, 30)
        r = self._stuck_tasks_script("\nraise SystemError('boom')\n")
        self.assertEqual(r.returncode, 1, r.stderr[-3000:])
        self.assertIn("boom", r.stderr)
