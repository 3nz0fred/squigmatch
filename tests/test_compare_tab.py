"""The Compare tab (Windows), offscreen: a fake index and fake downloads, run in a subprocess like test_gui_state."""
import unittest

from tests.test_audio_and_ui import _run_qt_script

SCRIPT = r"""
import os, tempfile, time
import numpy as np
home = tempfile.mkdtemp(prefix="sm-compare-tab-")
os.environ["SQUIGMATCH_HOME"] = home
from squigmatch import squig, measurements, dsp, compare, target_curves
from tests.util import iem_like_curve, fr_text

def fake_entry(model, brand, variants, rev="Rev"):
    return {"model": model, "brand": brand, "short": model[len(brand):].strip(), "reviewer": rev, "rig": "711",
            "kind": "iem", "base_url": "https://" + rev.lower() + ".test/data/",
            "variants": [{"name": v, "file": model + " " + v if v != "Default" else model} for v in variants],
            "label": model + "  —  [" + rev + " | 711]"}
P8 = fake_entry("Kiwi Ears Performer 8s", "Kiwi Ears", ["Default"])
MK4 = fake_entry("ThieAudio Monarch MkIV", "ThieAudio", ["Default", "mode: rumble"])
Z1R = fake_entry("Sony IER-Z1R", "Sony", ["Default"])
BAD = fake_entry("Broken Model", "Broken", ["Default"])
INDEX = sorted([P8, MK4, Z1R, BAD], key=lambda e: e["label"].lower())
CURVE = {"name": "Harman IE 2019", "reviewer": "Rev", "rig": "711", "base_url": "https://rev.test/data/",
         "url": "https://rev.test/data/Harman.txt", "label": "Harman IE 2019  ·  Rev | 711", "category": "standard",
         "sources": [{"reviewer": "Rev", "rig": "711", "base_url": "https://rev.test/data/", "url": "https://rev.test/data/Harman.txt"}]}
squig.build_index = lambda force_refresh=False, progress=None, max_workers=16, kind="iem": INDEX if kind == "iem" else []
target_curves.build_index = lambda *a, **k: [CURVE]
BROKEN = {"on": True}
def fake_download(entry, variant=None, use_cache=True):
    variant = variant or entry["variants"][0]
    if entry["model"] == "Broken Model" and BROKEN["on"]:
        raise FileNotFoundError("No measurement files found for Broken Model")
    seed = sum(map(ord, entry["model"] + variant["name"]))
    spl = iem_like_curve(seed)
    chans, names = None, None
    if entry["model"] == P8["model"]:     # separate left and right files, with a left/right mismatch around 1 kHz
        bump = 12.0 * np.exp(-0.5 * (np.log2(dsp.FREQ_GRID / 1000.0) / 0.8) ** 2)
        chans, names = [spl.copy(), spl + bump], ["L", "R"]
    return measurements.Measurement(spl=spl, valid=np.ones(dsp.FREQ_GRID.size, bool),
                                    label=entry["model"] + (" [" + variant["name"] + "]" if variant["name"] != "Default" else "") + " — " + entry["reviewer"],
                                    model=entry["model"], reviewer=entry["reviewer"], rig="711", variant=variant["name"],
                                    brand=entry["brand"], short=entry["short"], base_url=entry["base_url"],
                                    file=variant["file"], channels_db=chans, channel_names=names)
squig.download_measurement = fake_download
def fake_curve(curve, use_cache=True):
    return measurements.Measurement(spl=np.full(dsp.FREQ_GRID.size, 80.0) + 3 * np.sin(np.arange(dsp.FREQ_GRID.size) / 40.0),
                                    valid=np.ones(dsp.FREQ_GRID.size, bool), label=curve["name"] + " target — " + curve["reviewer"],
                                    model=curve["name"], reviewer=curve["reviewer"], rig="711", base_url=curve["base_url"],
                                    file="Harman.txt", short=curve["name"])
target_curves.download_curve = fake_curve

from squigmatch.ui.errors import install_exception_hooks
install_exception_hooks()
from PySide6.QtWidgets import QApplication, QMessageBox
app = QApplication(sys.argv)
for name in ("warning", "information", "critical", "question"):
    setattr(QMessageBox, name, staticmethod(lambda *a, **k: print("DIALOG", a[1:3], flush=True)))
from squigmatch.ui.main_window import MainWindow
from squigmatch.ui.compare_tab import CompareTab, ShareDialog

def wait(cond, sec=60):
    end = time.time() + sec
    while not cond() and time.time() < end:
        app.processEvents(); time.sleep(0.02)
    assert cond(), "timed out"
def pump(sec=0.2):
    end = time.time() + sec
    while time.time() < end:
        app.processEvents(); time.sleep(0.01)

w = MainWindow(); w.show()
ws = w.workspaces["iem"]
wait(lambda: ws.index and ws.curves)
shown = []
ct = w.compare_tab
ct.show_workspace = lambda kind: shown.append(kind)
w.tabs.setCurrentWidget(ct); pump()
assert [w.tabs.tabText(i) for i in range(w.tabs.count())][2:4] == ["Compare", "EQ editor"]

# search finds an entry and clicking the result adds the curve
ct.search_edit.setText("kiwi"); pump()
assert ct.results.count() == 1, ct.results.count()
ct._result_clicked(ct.results.item(0))
r_mk = ct.add_entry(MK4)
r_t = ct.add_target(CURVE)
r_p8 = next(c for c in ct.cset.curves if c.model == P8["model"])
wait(lambda: len(ct.loaded) == 3)
assert len(ct.graph.items) == 3, len(ct.graph.items)
assert ct.graph.is_dashed(r_t.id) and not ct.graph.is_dashed(r_p8.id) and not ct.graph.is_dashed(r_mk.id)
print("OK three curves, target dashed")

# the list: a row per curve, a variant dropdown only where there are several variants, the imbalance "!"
assert ct.curve_list.count() == 3
assert ct.row_widget(r_mk.id).variant_combo is not None and ct.row_widget(r_p8.id).variant_combo is None
assert not ct.row_widget(r_p8.id).flag.isHidden(), "L/R mismatch should flag"
assert ct.row_widget(r_mk.id).flag.isHidden()
print("OK rows")

# hide removes a curve from the graph
ct.set_curve(r_mk.id, hidden=True)
assert len(ct.graph.items) == 2 and r_mk.id not in ct.graph.items
ct.row_widget(r_mk.id).hide_btn.setChecked(True)      # the eye button shows it again
assert len(ct.graph.items) == 3
print("OK hide")

# baseline: that curve is a flat 0 dB line, others are differences, y label and hover say so
base_idx = ct.baseline_combo.findData(r_p8.id)
ct.baseline_combo.setCurrentIndex(base_idx)
assert np.allclose(ct.graph.plotted(r_p8.id), 0.0)
assert not np.allclose(ct.graph.plotted(r_mk.id), 0.0)
assert ct.graph.y_label().startswith("dB vs Kiwi Ears")
html = ct.graph.hover_html(1000.0)
assert "vs Kiwi Ears" in html and len(ct.graph.values_at(1000.0)) == 3
ct.baseline_combo.setCurrentIndex(0)
assert ct.graph.y_label() == "dB" and ct.cset.baseline_id is None
print("OK baseline")

# normalisation mode changes the plotted data (and the axis label in phon mode)
before = ct.graph.plotted(r_mk.id).copy()
ct.norm_combo.setCurrentIndex(2)
after = ct.graph.plotted(r_mk.id)
assert not np.allclose(before, after) and ct.cset.norm["mode"] == "phon" and ct.graph.y_label() == "dB (phon)"
assert abs(float(np.nanmean(after)) - 60.0) < 25
ct.norm_combo.setCurrentIndex(1); ct.hz_spin.setValue(1000)
assert ct.cset.norm["mode"] == "hz" and ct.cset.norm["hz"] == 1000.0
assert abs(float(np.interp(1000.0, dsp.FREQ_GRID, ct.graph.plotted(r_mk.id)))) < 3
ct.norm_combo.setCurrentIndex(0)
print("OK normalise")

# smoothing changes the data
raw = ct.graph.plotted(r_mk.id).copy()
ct.smooth_combo.setCurrentIndex(4)
assert not np.allclose(raw, ct.graph.plotted(r_mk.id))
ct.smooth_combo.setCurrentIndex(0)

# channels: L/R are on offer only while a visible curve has both files
item = lambda i: ct.channel_combo.model().item(i).isEnabled()
assert item(1) and item(2)
ct.channel_combo.setCurrentIndex(1); left = ct.graph.plotted(r_p8.id).copy()
ct.channel_combo.setCurrentIndex(2); right = ct.graph.plotted(r_p8.id).copy()
assert not np.allclose(left, right)
ct.channel_combo.setCurrentIndex(0)
ct.set_curve(r_p8.id, hidden=True)
assert not item(1) and not item(2) and ct.channel_combo.toolTip()
ct.set_curve(r_p8.id, hidden=False)
assert item(1)
print("OK channels")

# offset moves a curve by its dB
a = ct.graph.plotted(r_mk.id).copy()
ct.row_widget(r_mk.id).offset.setValue(2.5)
assert np.allclose(ct.graph.plotted(r_mk.id) - a, 2.5, atol=0.01)
ct.row_widget(r_mk.id).offset.setValue(0.0)

# variant dropdown: same row, new file
row = ct.row_widget(r_mk.id)
row.variant_combo.setCurrentIndex(1)
wait(lambda: r_mk.id in ct.loaded and ct.loaded[r_mk.id].variant == "mode: rumble")
assert ct.cset.get(r_mk.id).variant == "mode: rumble" and len(ct.cset.curves) == 3
print("OK variant")

# errors show on the row and retry works
rb = ct.add_entry(BAD)
wait(lambda: ct.state.get(rb.id) not in (None, "loading"))
row = ct.row_widget(rb.id)
assert row.retry_btn is not None and "No measurement files" in ct.state[rb.id]
BROKEN["on"] = False
row.retry_btn.click()
wait(lambda: rb.id in ct.loaded)
ct.remove_curve(rb.id)
assert rb.id not in ct.loaded and ct.curve_list.count() == 3
print("OK error and retry")

# a local file
lm = squig.local_measurement_from_text(fr_text(dsp.FREQ_GRID, iem_like_curve(3)), "my own")
ct.add_local(lm)
assert len(ct.graph.items) == 4
ct.remove_curve(next(c.id for c in ct.cset.curves if c.kind == "local"))

# share: code round trip through the dialog functions and import
ct.set_curve(r_mk.id, offset_db=1.5, pinned=True)
ct.smooth_combo.setCurrentIndex(2)
code, link = ct.share_texts()
assert code.startswith("sm2:")
dlg = ShareDialog(code, link)
assert dlg.code_edit.text() == code and (dlg.link_edit is None) == (link is None)
if link:
    assert dlg.link_edit.text() == link and "?share=" in link
want = ct.cset.to_dict()
ct.clear_curves()                      # the pinned one stays
assert [c.id for c in ct.cset.curves] == [r_mk.id]
notes = ct.import_text(code)
assert ct.cset.to_dict() == want, (ct.cset.to_dict(), want)
wait(lambda: len(ct.loaded) == 3)
assert len(ct.graph.items) == 3 and ct.smooth_combo.currentData() == 1 / 12
if link:
    ct.clear_curves(); ct.remove_curve(r_mk.id)
    ct.import_text(link)
    wait(lambda: len(ct.cset.curves) >= 2 and len(ct.loaded) == len(ct.cset.curves))
    assert {c.model for c in ct.cset.curves if c.kind == "measurement"} == {P8["model"], MK4["model"]}
    ct.import_text(code)
try:
    ct.import_text("nonsense"); raise SystemExit("no error for nonsense")
except ValueError:
    pass
wait(lambda: len(ct.loaded) == len(ct.cset.curves) == 3)
print("OK share")

# CSV and PNG export
csv_path = os.path.join(home, "out.csv"); png_path = os.path.join(home, "out.png")
ct.export_csv(csv_path)
text = open(csv_path, encoding="utf-8").read()
assert text.splitlines()[0].startswith("frequency_hz,") and len(text.splitlines()) == 480, (text[:200], len(text.splitlines()))
saved = ct.export_png(png_path)
assert saved and os.path.getsize(png_path) > 1000, (saved, ct.graph.size(), os.path.exists(png_path))
print("OK export")

# saved sets
ct.store.save("my set", ct.cset)
sid = ct.store.list()[0]["id"]
ct.clear_curves(); ct.remove_curve(r_mk.id)
assert not ct.cset.curves
ct.open_set(sid)
wait(lambda: len(ct.loaded) == 3)
assert len(ct.cset.curves) == 3

# hand-offs
ids = {c.model: c.id for c in ct.cset.curves}
ct._select_ids([ids[P8["model"]]])
ct.use_selected("source")
assert ws.stacks["source"] and ws.stacks["source"][0].model == P8["model"] and shown[-1] == "iem"
assert ws.search["source"].text() == P8["label"]
ct._select_ids([ids[MK4["model"]]])
ct.use_selected("target")
assert ws.stacks["target"] and ws.stacks["target"][0].model == MK4["model"]
print("OK use as source/target")
ws.stacks["source"], ws.stacks["target"] = [], []
fits = []
ws._start_fit = lambda: fits.append(1)
ct._select_ids([ids[P8["model"]], ids[MK4["model"]]])
ct.match_selected()
assert ws.stacks["source"][0].model == P8["model"] and ws.stacks["target"][0].model == MK4["model"] and fits
ct.add_entry(Z1R)
wait(lambda: len(ct.loaded) == 4)
ct._select_ids([ids[P8["model"]], next(c.id for c in ct.cset.curves if c.model == Z1R["model"])])
ct.stack_selected("target")
assert len(ws.stacks["target"]) == 2
ct._select_ids([next(c.id for c in ct.cset.curves if c.kind == "target")])
assert not ct.use_source_btn.isEnabled() and ct.use_target_btn.isEnabled()
print("OK match and stack")

# persistence: a second tab (a restart) brings the same comparison back, lazily
ct.set_curve(ids[P8["model"]], colour="#123456", offset_db=-1.0)
ct.norm_combo.setCurrentIndex(1); ct.hz_spin.setValue(700)
want = ct.cset.to_dict()
ct2 = CompareTab(w.workspaces)
assert not ct2.cset.curves
ct2.ensure_restored()
assert ct2.cset.to_dict() == want, (ct2.cset.to_dict(), want)
wait(lambda: len(ct2.loaded) == len(want["curves"]))
assert len(ct2.graph.items) == len(want["curves"]) and ct2.norm_combo.currentData() == "hz" and ct2.hz_spin.value() == 700
ct2.shutdown(); ct.shutdown()
print("OK persistence")
print("ALL_DONE")
"""


class CompareTabTests(unittest.TestCase):
    def test_compare_tab(self):
        r = _run_qt_script(SCRIPT + "\nsys.stdout.flush(); sys.stderr.flush()\n")  # no os._exit(0): under PySide6 it crashes while Qt threads exist
        self.assertEqual(r.returncode, 0, r.stdout[-2500:] + r.stderr[-3000:])
        for marker in ("OK three curves, target dashed", "OK hide", "OK baseline", "OK normalise", "OK channels",
                       "OK variant", "OK error and retry", "OK share", "OK export", "OK use as source/target",
                       "OK match and stack", "OK persistence", "ALL_DONE"):
            self.assertIn(marker, r.stdout, r.stdout[-2500:] + r.stderr[-3000:])


if __name__ == "__main__":
    unittest.main()
