"""Compare references, the Tilt panel and the rig converter dialogs (Windows), offscreen in a subprocess."""
import unittest

from tests.test_audio_and_ui import _run_qt_script

SCRIPT = r"""
import os, tempfile, time, json
import numpy as np
home = tempfile.mkdtemp(prefix="sm-compare-refs-")
os.environ["SQUIGMATCH_HOME"] = home
from squigmatch import squig, measurements, dsp, compare, target_curves, rigs
from tests.util import iem_like_curve

def fake_entry(model, brand, rev="Rev", rig="711"):
    return {"model": model, "brand": brand, "short": model[len(brand):].strip(), "reviewer": rev, "rig": rig,
            "kind": "iem", "base_url": "https://" + rev.lower() + ".test/data/",
            "variants": [{"name": "Default", "file": model}], "label": model + "  —  [" + rev + " | " + rig + "]"}
P8 = fake_entry("Kiwi Ears Performer 8s", "Kiwi Ears")
MK4 = fake_entry("ThieAudio Monarch MkIV", "ThieAudio")
Z1R = fake_entry("Sony IER-Z1R", "Sony", rig="5128")
INDEX = sorted([P8, MK4, Z1R], key=lambda e: e["label"].lower())

def curve(name, rig, rev="Rev"):
    return {"name": name, "reviewer": rev, "rig": rig, "base_url": "https://rev.test/data/", "url": "https://rev.test/data/x.txt",
            "label": name + " | " + rig, "category": "standard",
            "sources": [{"reviewer": rev, "rig": rig, "base_url": "https://rev.test/data/", "url": "https://rev.test/data/x.txt"}]}
JM1 = curve("JM-1 DF", "5128")
SUPER = curve("Super 22", "711")
H = curve("Harman IE 2019", "711")
CONV = curve("711 to 5128", "711")
squig.build_index = lambda force_refresh=False, progress=None, max_workers=16, kind="iem": INDEX if kind == "iem" else []
target_curves.build_index = lambda *a, **k: [JM1, SUPER, H]

def fake_download(entry, variant=None, use_cache=True):
    variant = variant or entry["variants"][0]
    return measurements.Measurement(spl=iem_like_curve(sum(map(ord, entry["model"]))), valid=np.ones(dsp.FREQ_GRID.size, bool),
                                    label=entry["model"] + " — " + entry["reviewer"], model=entry["model"], reviewer=entry["reviewer"],
                                    rig=entry["rig"], variant="Default", brand=entry["brand"], short=entry["short"],
                                    base_url=entry["base_url"], file=variant["file"])
squig.download_measurement = fake_download
def fake_curve(c, use_cache=True):
    return measurements.Measurement(spl=np.full(dsp.FREQ_GRID.size, 80.0) + 3 * np.sin(np.arange(dsp.FREQ_GRID.size) / 40.0),
                                    valid=np.ones(dsp.FREQ_GRID.size, bool), label=c["name"] + " target — " + c["reviewer"],
                                    model=c["name"], reviewer=c["reviewer"], rig=c["rig"], base_url=c["base_url"], file="x.txt", short=c["name"])
target_curves.download_curve = fake_curve

from squigmatch.ui.errors import install_exception_hooks
install_exception_hooks()
from PySide6.QtWidgets import QApplication, QMessageBox
app = QApplication(sys.argv)
DIALOGS = []
for name in ("warning", "information", "critical", "question"):
    setattr(QMessageBox, name, staticmethod(lambda *a, _n=name, **k: (DIALOGS.append((_n, a[2] if len(a) > 2 else "")), QMessageBox.StandardButton.Yes)[1]))
from squigmatch.ui.main_window import MainWindow
from squigmatch.ui import rig_converter
from squigmatch.ui.settings_window import SettingsWindow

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
ct = w.compare_tab
w.tabs.setCurrentWidget(ct); pump()
ct.ensure_restored()
ct.add_entry(P8)
ct.add_entry(MK4)
wait(lambda: len(ct.loaded) == 2)

# --- references: their own section, list and cap
assert ct.ref_list.count() == 0 and ct.ref_empty.isVisible() and ct.add_ref_btn.isEnabled()
r1 = ct.add_reference(JM1)
r2 = ct.add_reference(SUPER)
wait(lambda: len(ct.loaded) == 4)
assert ct.ref_list.count() == 2 and ct.curve_list.count() == 2, (ct.ref_list.count(), ct.curve_list.count())
assert [c.id for c in ct.cset.curves] and r1.id not in [c.id for c in ct.cset.curves]
by = {s["id"]: s for s in ct.result["series"]}
assert by[r1.id]["dashed"] and by[r1.id]["reference"] and not by[ct.cset.curves[0].id]["dashed"]
assert r1.colour in compare.REF_PALETTE and r2.colour != r1.colour
assert ct.add_reference(JM1).id == r1.id and ct.ref_list.count() == 2        # the same target twice is one reference
ct.add_reference(H); ct.add_reference(curve("Diffuse", "711"))
assert ct.ref_list.count() == 4 and not ct.add_ref_btn.isEnabled()
DIALOGS.clear()
assert ct.add_reference(curve("Fifth", "711")) is None and DIALOGS and "Up to 4" in DIALOGS[-1][1]
assert ct.add_reference(CONV) is None and "conversion" in DIALOGS[-1][1]
ct.clear_curves()
assert ct.curve_list.count() == 0 and ct.ref_list.count() == 4 and len(ct.cset.references) == 4   # Clear leaves references
ct.set_reference(r1.id, hidden=True)
assert ct.ref_widget(r1.id).hide_btn.isChecked() is False
ct.remove_curve(r2.id)
assert ct.ref_list.count() == 3 and ct.cset.get_ref(r2.id) is None
ct.set_reference(r1.id, hidden=False)
print("OK references")

# --- tilt
ct.add_entry(P8); wait(lambda: len(ct.loaded) >= 4)
panel = ct.tilt_panel
assert not compare.tilt_active(ct.cset.tilt)
panel.spins["tilt_db_oct"].setValue(-0.8)
assert ct.cset.tilt["tilt_db_oct"] == -0.8 and panel.sliders["tilt_db_oct"].value() == -8
lbl = {s["id"]: s["label"] for s in ct.result["series"]}[r1.id]
assert "tilt −0.8" in lbl, lbl
assert "tilt" in ct.ref_widget(r1.id).name_lbl.text()
panel.sliders["bass_db"].setValue(60)                       # 6.0 dB on the slider
assert ct.cset.tilt["bass_db"] == 6.0 and panel.spins["bass_db"].value() == 6.0
panel.reset_btn.click()
assert not compare.tilt_active(ct.cset.tilt) and panel.spins["tilt_db_oct"].value() == 0
panel.spins["ear_db"].setValue(2.0)
code = compare.encode_share(ct.cset)
back = compare.decode_share(code)
assert code.startswith("sm2:") and len(back.references) == 3 and back.tilt["ear_db"] == 2.0
panel.reset_btn.click()
print("OK tilt")

# --- persistence: references and tilt come back
panel.spins["tilt_db_oct"].setValue(-1.0)
want = ct.cset.to_dict()
from squigmatch.ui.compare_tab import CompareTab
ct2 = CompareTab(w.workspaces); ct2.ensure_restored()
assert ct2.cset.to_dict() == want and ct2.tilt_panel.spins["tilt_db_oct"].value() == -1.0
wait(lambda: len(ct2.loaded) == len(want["curves"]) + len(want["references"]))
assert ct2.ref_list.count() == 3
ct2.shutdown()
print("OK persistence")

# --- rig converter: the acknowledgement gates the install
good = {"source": "test", "freqs": [20, 50, 100, 200, 500, 1000, 5000, 10000, 20000], "db": [0, 0, 0, 0, 0, 1, 4, 5, 3]}
path = os.path.join(home, "conv.json"); open(path, "w").write(json.dumps(good))
bad = os.path.join(home, "bad.json"); open(bad, "w").write("{nope")
asked = []
assert not rigs.compensation_available()
assert rig_converter.install_file(None, bad, lambda p: asked.append(1) or True) is False and not asked      # explained, never asked
assert not rig_converter.install_file(None, path, lambda p: asked.append("cancel") or False) and not rigs.compensation_available()
assert asked == ["cancel"] and not rigs.acknowledged()
assert rig_converter.install_file(None, path, lambda p: True)
assert rigs.compensation_available() and rigs.acknowledged()
# the real dialog has the two buttons, and Cancel does not accept
box_texts = []
class FakeBox:
    class Icon: Warning = 1
    class ButtonRole: AcceptRole = 0; RejectRole = 1
    def __init__(self, parent=None): self.b = []
    def setIcon(self, i): pass
    def setWindowTitle(self, t): box_texts.append(t)
    def setText(self, t): box_texts.append(t)
    def addButton(self, text, role): self.b.append(text); box_texts.append(text); return text
    def buttons(self): return self.b
    def setDefaultButton(self, b): pass
    def exec(self): pass
    def clickedButton(self): return self.b[0]
orig = rig_converter.QMessageBox
rig_converter.QMessageBox = FakeBox
assert rig_converter.acknowledge() is True
rig_converter.QMessageBox = orig
assert "I understand, use it" in box_texts and "Cancel" in box_texts and any("rough matching" in t for t in box_texts)
print("OK converter dialog flow")

# --- Compare: a 5128 target never warns; IEM vs IEM offers the converter; converted badge once installed
rigs.remove_converter()
ct.clear_curves(); ct.cset.references.clear(); ct.loaded.clear()
ct.add_reference(JM1); ct.add_entry(P8); wait(lambda: len(ct.loaded) == 2)
assert ct.rig_lbl.isHidden() and ct.note_lbl.text().startswith("JM-1 DF is a 5128 target; shown as-is on 711"), (ct.rig_lbl.text(), ct.note_lbl.text(), ct.result.get("notes"), [(c.label, c.rig) for c in ct.cset.all_refs()])
assert ct.note_lbl.isVisibleTo(ct) and not ct.converter_btn.isVisibleTo(ct)
ct.add_entry(Z1R); wait(lambda: len(ct.loaded) == 3)
assert "different rigs" in ct.rig_lbl.text() and ct.converter_btn.isVisibleTo(ct)
rig_converter.acknowledge = lambda parent=None: True
orig_get = rig_converter.QFileDialog.getOpenFileName
rig_converter.QFileDialog.getOpenFileName = staticmethod(lambda *a, **k: (path, ""))
ct.converter_btn.click()
assert rigs.compensation_available() and not ct.converter_btn.isVisibleTo(ct)
conv = [s for s in ct.result["series"] if s["converted"]]
assert conv, ct.result["series"]
row_texts = " ".join(ct.row_widget(c.id).state_lbl.text() for c in ct.cset.curves)
assert "converted 5128→711".replace("converted ", "") in row_texts, row_texts
print("OK compare converter")

# --- settings card: status, remove
card = SettingsWindow([], ws).findChildren(rig_converter.ConverterCard)[0]
assert "Installed" in card.status.text() and card.remove_btn.isEnabled()
card._ask = lambda p: True
card._remove()
assert not rigs.compensation_available() and not card.remove_btn.isEnabled() and "None installed" in card.status.text()
print("OK settings card")

# --- Match: a target curve on another rig is never blocked
from squigmatch.ui.workspace import Workspace
m711 = fake_download(P8); m5128 = fake_download(Z1R)
ws.stacks["source"] = [m711]; ws.stacks["target"] = [m5128]; ws._target_curve = (JM1, m5128)
ws._refresh()
c = ws._last
assert c["fit_ok"] and "5128 target; shown as-is on 711" in c["warn"] and not ws.converter_btn.isVisibleTo(ws) and c["converted"] == ""
ws._target_curve = None            # an IEM measurement against an IEM measurement: still protected
ws._refresh()
c = ws._last
assert not c["fit_ok"] and "differ by several dB" in c["warn"] and ws.converter_btn.isVisibleTo(ws)
rig_converter.QFileDialog.getOpenFileName = staticmethod(lambda *a, **k: (path, ""))
ws.converter_btn.click()
c = ws._last
assert c["fit_ok"] and c["converted"] == "converted 5128→711" and ws.rig_badge_lbl.isVisibleTo(ws), (c["warn"], c["converted"])
print("OK match rig rules")
print("ALL_DONE")
"""


class CompareRefsUiTests(unittest.TestCase):
    def test_references_tilt_and_converter(self):
        r = _run_qt_script(SCRIPT + "\nsys.stdout.flush(); sys.stderr.flush()\n")  # no os._exit(0): under PySide6 it crashes while Qt threads exist
        out = r.stdout[-3000:] + r.stderr[-3500:]
        self.assertEqual(r.returncode, 0, out)
        for marker in ("OK references", "OK tilt", "OK persistence", "OK converter dialog flow", "OK compare converter",
                       "OK settings card", "OK match rig rules", "ALL_DONE"):
            self.assertIn(marker, r.stdout, out)


if __name__ == "__main__":
    unittest.main()
