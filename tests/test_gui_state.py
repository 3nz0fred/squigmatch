"""GUI state after the user changes their mind: late fits and downloads, duplicates, the library window."""
import unittest

from tests.test_audio_and_ui import _run_qt_script

SCRIPT = r"""
import os, pathlib, tempfile, time, threading
import numpy as np
home = tempfile.mkdtemp(prefix="sm-gui-state-")
os.environ["SQUIGMATCH_HOME"] = home
from squigmatch import squig, measurements, dsp, library
from tests.util import iem_like_curve, fr_text

def fake_entry(model, brand, variants, rev="Rev"):
    return {"model": model, "brand": brand, "short": model[len(brand):].strip(), "reviewer": rev, "rig": "711",
            "kind": "iem", "base_url": "https://" + rev.lower() + ".test/data/",
            "variants": [{"name": v, "file": model + " " + v} for v in variants],
            "label": model + "  —  [" + rev + " | 711]"}
P8 = fake_entry("Kiwi Ears Performer 8s", "Kiwi Ears", ["Default"])
MK4 = fake_entry("ThieAudio Monarch MkIV", "ThieAudio", ["mode: standard", "mode: rumble"])
Z1R = fake_entry("Sony IER-Z1R", "Sony", ["Default"])
B2A = fake_entry("Moondrop Blessing 2", "Moondrop", ["Default"], rev="Alpha")
B2Z = fake_entry("Moondrop Blessing 2", "Moondrop", ["Default"], rev="Zed")
INDEX = sorted([P8, MK4, Z1R, B2A, B2Z], key=lambda e: e["label"].lower())
squig.build_index = lambda force_refresh=False, progress=None, max_workers=16, kind="iem": INDEX if kind == "iem" else []
from squigmatch import target_curves
target_curves.build_index = lambda *a, **k: []  # no network
SLOW = {}
def fake_download(entry, variant=None, use_cache=True):
    variant = variant or entry["variants"][0]
    time.sleep(SLOW.get(entry["reviewer"], 0))
    seed = sum(map(ord, entry["model"] + variant["name"]))
    return measurements.Measurement(spl=iem_like_curve(seed), valid=np.ones(dsp.FREQ_GRID.size, bool),
                                    label=entry["model"] + " — " + entry["reviewer"], model=entry["model"],
                                    reviewer=entry["reviewer"], rig="711", variant=variant["name"], brand=entry["brand"],
                                    short=entry["short"], base_url=entry["base_url"], file=variant["file"])
squig.download_measurement = fake_download

from squigmatch.ui.errors import install_exception_hooks
install_exception_hooks()
from PySide6.QtCore import Qt
from PySide6.QtWidgets import QApplication, QMessageBox, QFileDialog
app = QApplication(sys.argv)
ANSWER = {"q": QMessageBox.StandardButton.No}
QMessageBox.question = staticmethod(lambda *a, **k: ANSWER["q"])
for name in ("warning", "information", "critical"):
    setattr(QMessageBox, name, staticmethod(lambda *a, **k: print("DIALOG", a[1:3], flush=True)))
from squigmatch.ui.main_window import MainWindow

def pump(sec=0.3):
    end = time.time() + sec
    while time.time() < end:
        app.processEvents(); time.sleep(0.01)
def wait(cond, sec=60):
    end = time.time() + sec
    while not cond() and time.time() < end:
        app.processEvents(); time.sleep(0.02)
    return cond()
def stack(side):
    return [(m.model, m.reviewer) for m in ws.stacks[side]]

w = MainWindow()
ws = w.workspaces["iem"]
wait(lambda: ws.index)
def load(side, entry):
    ws.load_entry(side, entry, 0)
    wait(lambda: ws.stacks[side] and ws.stacks[side][0].model == entry["model"] and ws.stacks[side][0].reviewer == entry["reviewer"])

# 1. A fit still running when the source changes is discarded, not applied to the new pair
load("source", P8); load("target", MK4)
ws.bands_spin.setValue(30); ws._start_fit(); pump(0.2)
load("source", Z1R)
wait(lambda: ws.start_btn.isEnabled())
print("LATE_FIT", len(ws.base_filters), ws.fit_result is None, "|", ws.status_lbl.text()[:15])

# 2. A finished fit is cleared when another IEM is loaded
ws.bands_spin.setValue(5); ws._start_fit(); wait(lambda: ws.fit_result is not None and ws.start_btn.isEnabled())
fitted = len(ws.base_filters)
load("source", P8)
print("CLEARED", fitted > 0, len(ws.base_filters), "fitted for a different pair" in ws.status_lbl.text())

# 3. A slow '+ Stack' download is dropped once the user has loaded something else
load("source", B2A)
SLOW["Zed"] = 1.0
ws.search["source"].setText(B2Z["label"]); ws._stack_one("source"); pump(0.1)
load("source", Z1R); pump(1.5)
print("STALE_STACK", stack("source"), "|", ws.status_lbl.text()[:9])
SLOW.clear()

# 4. '+ Stack' with nothing new to add doesn't count the same curve twice
ws._stack_one("source"); pump(0.5)
print("DUPLICATE", stack("source"), "|", ws.status_lbl.text())

# 5. A local file added to a squig.link average keeps it fittable
fr = pathlib.Path(home) / "mine.txt"
fr.write_text(fr_text(dsp.FREQ_GRID, iem_like_curve(9)), encoding="utf-8")
QFileDialog.getOpenFileName = staticmethod(lambda *a, **k: (str(fr), ""))
ANSWER["q"] = QMessageBox.StandardButton.No   # "No" = add to the average
ws._import_file("source"); pump(0.2)
c = ws._curves_now()
print("IMPORT_ADD", len(ws.stacks["source"]), ws.summaries["source"].rig, c.get("fit_ok"))

# 6. Library window: a model row marked because one variant is a favourite can be switched off
load("target", MK4)
ws.variant_combo["target"].setCurrentIndex(1); wait(lambda: ws.stacks["target"][0].variant == "mode: rumble")
ws._toggle_list("target", library.FAVOURITES)
ws.open_library(); pump()
lw = ws.library_window
row = next(n for n, r in enumerate(lw.model.rows) if r[0].model == "ThieAudio Monarch MkIV")
lw.table.selectRow(row)
print("MODEL_ROW", lw.model.rows[row][1], repr(lw.model._cell(row, 0)))
lw.toggle(library.FAVOURITES)
favs = ws.library.get("iem", library.FAVOURITES)
print("STAR_OFF", favs, repr(lw.model._cell(next(n for n, r in enumerate(lw.model.rows) if r[0].model == "ThieAudio Monarch MkIV"), 0)),
      "| still selected:", lw.selected_item().model if lw.selected_item() else None)
lw.tips.setText("mode"); lw.apply()
ws._toggle_list("target", library.FAVOURITES)
cells = {r[1]: lw.model._cell(n, 0) for n, r in enumerate(lw.model.rows)}
print("VARIANT_ROWS", cells)
lw.tips.clear(); lw.apply()

# 7. Sorting keeps the selected item, not the row number
pick = next(n for n, r in enumerate(lw.model.rows) if r[0].model == "Sony IER-Z1R")
lw.table.selectRow(pick)
lw.table.sortByColumn(3, Qt.SortOrder.DescendingOrder); pump(0.1)
print("SORTED", lw.selected_item().model)
w.close(); pump()
print("DONE", flush=True)
"""


class GuiStateTests(unittest.TestCase):
    def test_changing_your_mind_never_mixes_up_pairs(self):
        r = _run_qt_script(SCRIPT)
        out = r.stdout
        self.assertEqual(r.returncode, 0, r.stderr[-3000:])
        self.assertIn("DONE", out, r.stderr[-3000:] + out[-2000:])
        self.assertNotIn("DIALOG", out)
        self.assertIn("LATE_FIT 0 True | Fit discarded:", out)
        self.assertIn("CLEARED True 0 True", out)
        self.assertIn("STALE_STACK [('Sony IER-Z1R', 'Rev')] | Not added", out)
        self.assertIn("DUPLICATE [('Sony IER-Z1R', 'Rev')] | Sony IER-Z1R — Rev is already in the source average.", out)
        self.assertIn("IMPORT_ADD 2 711 True", out)
        self.assertIn("MODEL_ROW 2 variants '★'", out)
        self.assertIn("STAR_OFF [] '' | still selected: ThieAudio Monarch MkIV", out)
        self.assertIn("VARIANT_ROWS {'mode: standard': '', 'mode: rumble': '★'}", out)
        self.assertIn("SORTED Sony IER-Z1R", out)


if __name__ == "__main__":
    unittest.main()
