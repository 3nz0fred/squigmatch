"""Fix round after review-rest-S: the user's own lists and settings survive a damaged or busy file and a second
window; a poor connection never costs the index; share codes and downloads are bounded; no network here."""
import base64
import io
import json
import os
import threading
import time
import zlib
from pathlib import Path
from unittest import mock

import numpy as np
import pytest
import requests

from squigmatch import compare, dsp, library, online_presets as op, presets, rigs, safe_file, squig, target_curves
from squigmatch.measurements import Measurement
from squigmatch.ui import ui_settings
from squigmatch_mobile import session as sm
from tests.test_online_presets import OPRA_LINES


@pytest.fixture(autouse=True)
def home(tmp_path, monkeypatch):
    monkeypatch.setattr(squig, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(squig, "MEASUREMENT_CACHE", tmp_path / "measurements")
    return tmp_path


def item(name):
    return library.LibraryItem(kind="iem", model=name, base_url="https://a.squig.link/data/", file=name)


def owned(path):
    return [i.model for i in library.Library(path).get("iem", library.OWNED)]


def busy(monkeypatch, path):
    """Reading `path` fails as it does while another program holds it."""
    real = Path.read_bytes
    held = {"on": True}

    def read_bytes(self):
        if held["on"] and self == Path(path):
            raise PermissionError(13, "The file is in use")
        return real(self)
    monkeypatch.setattr(Path, "read_bytes", read_bytes)
    return held


# ------------------------------------------------------------------------------------------ library.json
def test_damaged_library_is_kept_as_a_copy(home):
    path = home / "library.json"
    library.Library(path).add("iem", library.OWNED, item("A"))
    path.write_bytes(path.read_bytes()[:-20])
    cut = path.read_bytes()
    lib = library.Library(path)
    assert lib.problem
    lib.add("iem", library.OWNED, item("NEW"))
    assert (home / "library.json.bak").read_bytes() == cut
    assert owned(path) == ["NEW"]


def test_busy_library_is_never_saved_over(home, monkeypatch):
    path = home / "library.json"
    lib = library.Library(path)
    for name in "ABC":
        lib.add("iem", library.OWNED, item(name))
    before = path.read_bytes()
    held = busy(monkeypatch, path)
    late = library.Library(path)
    with pytest.raises(OSError, match="not saving over"):
        late.add("iem", library.OWNED, item("NEW"))
    assert late.get("iem", library.OWNED) == []
    held["on"] = False
    assert path.read_bytes() == before
    assert [i.model for i in late.get("iem", library.OWNED)] == ["A", "B", "C"]


def test_two_windows_keep_each_others_favourites(home):
    path = home / "library.json"
    one, two = library.Library(path), library.Library(path)
    one.add("iem", library.FAVOURITES, item("FROM-1"))
    two.add("iem", library.FAVOURITES, item("FROM-2"))
    one.add("iem", library.FAVOURITES, item("FROM-1b"))
    assert [i.model for i in library.Library(path).get("iem", library.FAVOURITES)] == ["FROM-1", "FROM-2", "FROM-1b"]
    assert one.contains("iem", library.FAVOURITES, item("FROM-2"))


def test_library_keeps_a_copy_before_dropping_unusable_entries(home):
    path = home / "library.json"
    path.write_text(json.dumps({"version": 1, "items": {"iem": {"owned": [{"model": 5}, {"model": "OK"}]}}}))
    before = path.read_bytes()
    library.Library(path).add("iem", library.OWNED, item("NEW"))
    assert (home / "library.json.bak").read_bytes() == before


def test_a_failed_save_leaves_the_library_as_it_was(home, monkeypatch):
    lib = library.Library(home / "library.json")
    monkeypatch.setattr("os.replace", mock.Mock(side_effect=OSError(28, "disk full")))
    with pytest.raises(OSError, match="Could not save"):
        lib.add("iem", library.OWNED, item("A"))
    assert not lib.contains("iem", library.OWNED, item("A"))


# ------------------------------------------------------------------------------------------ ui.json
def saved_ui():
    ui_settings.save_ui({"profiles": {"P": {"a": 1}}, "custom_themes": {"Mine": {"seed": "#123456"}}})
    return ui_settings.ui_path().read_bytes()


def test_busy_ui_json_is_not_overwritten_by_one_setting(monkeypatch):
    before = saved_ui()
    held = busy(monkeypatch, ui_settings.ui_path())
    started = time.monotonic()
    assert ui_settings.set_setting("theme", "light") is False
    assert time.monotonic() - started < 1.0
    assert ui_settings.save_graph_colours({}) is False
    assert ui_settings.save_profiles({}) is False
    held["on"] = False
    assert ui_settings.ui_path().read_bytes() == before


def test_a_read_that_fails_once_loses_nothing(monkeypatch):
    saved_ui()
    real, fails = Path.read_bytes, [1]

    def read_bytes(self):
        if self == ui_settings.ui_path() and fails:
            fails.pop()
            raise PermissionError(13, "in use")
        return real(self)
    monkeypatch.setattr(Path, "read_bytes", read_bytes)
    assert ui_settings.set_setting("theme", "light") is True
    assert set(ui_settings.load_ui()) == {"profiles", "custom_themes", "theme"}


def test_damaged_ui_json_is_kept_as_a_copy():
    cut = saved_ui()[:-10]
    ui_settings.ui_path().write_bytes(cut)
    assert ui_settings.set_setting("theme", "light") is True
    assert ui_settings.ui_path().with_name("ui.json.bak").read_bytes() == cut
    ui_settings.ui_path().write_bytes(cut + b"x")
    assert ui_settings.set_setting("theme", "dark") is True
    copies = [p.read_bytes() for p in ui_settings.ui_path().parent.glob("ui.json*.bak")]
    assert sorted(copies) == sorted([cut, cut + b"x"])


def test_themes_and_profiles_change_only_their_own_entry():
    ui_settings.save_ui({"custom_themes": {"Old": {"seed": "#123456"}, "Broken": 5}, "profiles": {"P": {"a": 1}}})
    spec = ui_settings.load_custom_themes()["Old"]
    assert ui_settings.store_custom_theme("New", spec) == ""
    assert ui_settings.rename_custom_theme("Old", "Older") == ""
    assert ui_settings.delete_custom_theme("New")
    assert set(ui_settings.load_ui()["custom_themes"]) == {"Older", "Broken"}
    assert ui_settings.edit_profiles(lambda p: p.__setitem__("Q", {"b": 2}))
    assert set(ui_settings.load_profiles()) == {"P", "Q"}


# ------------------------------------------------------------------------------------------ compare-sets.json
def one_set():
    cs = compare.CompareSet()
    cs.add(compare.CurveRef(id="", model="M", base_url="https://a.squig.link/data/", file="M"))
    return cs


def test_busy_compare_sets_are_not_moved_aside(home, monkeypatch):
    store = compare.SetStore(home / "compare-sets.json")
    for name in "abc":
        store.save(name, one_set())
    held = busy(monkeypatch, store.path)
    with pytest.raises(OSError, match="Could not read"):
        store.list()
    with pytest.raises(OSError):
        store.save("d", one_set())
    held["on"] = False
    assert len(store.list()) == 3
    assert not list(home.glob("*.bak"))


def test_two_writers_keep_every_compare_set(home):
    errors = []

    def writer(tag):
        store = compare.SetStore(home / "compare-sets.json")
        for n in range(20):
            try:
                store.save(f"{tag}{n}", one_set())
            except (OSError, ValueError) as e:
                errors.append(e)
    threads = [threading.Thread(target=writer, args=(t,)) for t in "xy"]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    assert not errors
    assert len(compare.SetStore(home / "compare-sets.json").list()) == 40


def test_compare_sets_keep_a_copy_before_dropping_bad_entries(home):
    path = home / "compare-sets.json"
    path.write_text(json.dumps({"version": 1, "sets": [{"id": 1}]}))
    before = path.read_bytes()
    compare.SetStore(path).save("new", one_set())
    assert (home / "compare-sets.json.bak").read_bytes() == before


# ------------------------------------------------------------------------------------------ the index
def phones(base, n):
    return [{"model": f"{base} {i}", "brand": "B", "short": str(i), "reviewer": base, "rig": "711", "kind": "iem",
             "base_url": f"https://{base}.squig.link/data/", "label": f"{base} {i}",
             "variants": [{"name": "Default", "file": str(i)}]} for i in range(n)]


def targets(*names):
    return [squig.DBTarget(n, "711", f"https://{n}.squig.link/data/") for n in names]


def old_index(entries, age):
    path = squig.index_cache_path("iem")
    path.write_text(json.dumps(entries), encoding="utf-8")
    os.utime(path, (time.time() - age, time.time() - age))


def index(monkeypatch, books, listed=True):
    def fetch(db):
        got = books[db.reviewer]
        if isinstance(got, Exception):
            raise got
        return got
    monkeypatch.setattr(squig, "_directory", lambda kind: (targets(*books), listed))
    monkeypatch.setattr(squig, "fetch_phonebook", fetch)
    said = []
    return squig.build_index(progress=said.append), said[-1]


def test_expired_index_is_used_offline_and_the_status_says_so(monkeypatch):
    old_index(phones("a", 200), 4 * 86400)
    got, said = index(monkeypatch, {"a": requests.ConnectionError("offline")}, listed=False)
    assert len(got) == 200
    assert "saved" in said and "200" in said


def test_failed_databases_keep_their_entries_and_are_counted(monkeypatch):
    old_index(phones("a", 100) + phones("b", 100), 4 * 86400)
    got, said = index(monkeypatch, {"a": phones("a", 60), "b": requests.Timeout("slow")})
    assert len(got) == 160
    assert "1 of 2 databases answered" in said
    path = squig.index_cache_path("iem")
    assert len(json.loads(path.read_text(encoding="utf-8"))) == 160
    assert squig.load_cached_index("iem") is not None
    os.utime(path, (time.time() - 4 * 3600,) * 2)
    assert squig.load_cached_index("iem") is None          # a partial index only lasts 3 hours


def test_a_missing_directory_keeps_the_other_databases(monkeypatch):
    old_index(phones("a", 100) + phones("z", 100), 4 * 86400)
    got, said = index(monkeypatch, {"a": phones("a", 100)}, listed=False)
    assert len(got) == 200
    assert "1 of 2 databases answered" in said


def test_one_bad_phone_book_does_not_stop_the_index(monkeypatch):
    got, said = index(monkeypatch, {"a": phones("a", 60), "b": TypeError("'int' object is not iterable")})
    assert len(got) == 60 and "1 of 2" in said
    good = [{"name": "B", "phones": [{"name": "N", "file": "N"}]}]
    assert len(squig.parse_phonebook([{"name": "X", "phones": 5}] + good, targets("a")[0])) == 1
    sites = [{"username": "a", "dbs": 5}, {"username": "b", "dbs": [7]}, {"username": "c", "dbs": [{}]}]
    assert [t.base_url for t in squig.parse_directory(sites)] == ["https://c.squig.link/data/"]


# ------------------------------------------------------------------------------------------ downloads
def response(body=b"", status=200, headers=None):
    r = requests.Response()
    r.status_code, r.raw = status, io.BytesIO(body)
    r.headers.update(headers or {})
    return r


def serve(monkeypatch, *responses):
    sess = mock.Mock()
    sess.get = mock.Mock(side_effect=list(responses))
    monkeypatch.setattr(squig, "http", lambda: sess)
    monkeypatch.setattr(op, "_session", lambda: sess)
    return sess


def test_downloads_are_capped(home, monkeypatch):
    monkeypatch.setattr(squig, "MAX_BYTES", 1000)
    serve(monkeypatch, response(b"1" * 2000))
    with pytest.raises(requests.RequestException, match="too large"):
        squig.cached_get_text("https://a.squig.link/data/x.txt")
    assert not list((home / "measurements").glob("*"))
    monkeypatch.setattr(op, "OPRA_MAX_BYTES", 1000)
    serve(monkeypatch, response(b"1" * 2000))
    with pytest.raises(requests.RequestException):
        op.download_opra_lines()


def test_downloads_have_an_overall_deadline(monkeypatch):
    monkeypatch.setattr(squig, "DOWNLOAD_DEADLINE_S", -1.0)
    serve(monkeypatch, response(b"1" * 200))
    with pytest.raises(requests.RequestException, match="too long"):
        squig.cached_get_text("https://a.squig.link/data/y.txt")


@pytest.mark.parametrize("url", ["http://example.com/x", "https://127.0.0.1/x", "https://192.168.1.1/x",
                                 "https://[::1]/x", "https://169.254.1.1/x", "https://10.0.0.1:8/x",
                                 "https://[::ffff:127.0.0.1]/x", "file:///c:/x"])
def test_share_code_addresses_must_be_public_https(monkeypatch, url):
    sess = serve(monkeypatch)
    with squig.untrusted(), pytest.raises(requests.RequestException, match="not allowed"):
        squig.cached_get_text(url)
    assert not sess.get.called


def test_share_code_redirects_are_checked_too(monkeypatch):
    sess = serve(monkeypatch, response(status=302, headers={"Location": "https://127.0.0.1/x"}))
    with squig.untrusted(), pytest.raises(requests.RequestException, match="not allowed"):
        squig.cached_get_text("https://a.squig.link/data/r.txt")
    assert sess.get.call_count == 1 and sess.get.call_args.kwargs["allow_redirects"] is False


def test_fetching_a_shared_curve_is_guarded_and_known_databases_work(monkeypatch):
    seen = []
    with monkeypatch.context() as m:
        m.setattr(squig, "download_measurement", lambda *a, **k: seen.append(squig.guarded()))
        sm.CompareSession.fetch(compare.CurveRef(id="r", model="M", base_url="https://a.squig.link/data/", file="M"))
    assert seen == [True] and not squig.guarded()
    serve(monkeypatch, response(b"20 90\n" * 40))
    with squig.untrusted():
        assert squig.cached_get_text("https://timmyv.squig.link/data/M%20L.txt")


def test_share_code_is_cut_to_the_curve_limit_before_any_download():
    cs = compare.CompareSet()
    for n in range(300):
        cs.add(compare.CurveRef(id="", model=f"M{n}", base_url="https://a.squig.link/data/", file=f"M{n}"))
    cset, notes = sm.CompareSession({}, compare.SetStore()).parse_share(compare.encode_share(cs))
    assert len(cset.curves) == compare.SHARE_CURVES == 10
    assert any("first 10 of 300" in n for n in notes)


# ------------------------------------------------------------------------------------------ damaged input
HUGE = "1" + "0" * 400


@pytest.mark.parametrize("payload", ['{"v":2,"set":{"curves":[{"id":"a","kind":"target","offset_db":%s}]}}' % HUGE,
                                     "[" * 100000 + "]" * 100000], ids=["huge", "deep"])
def test_damaged_files_give_the_plain_message(payload, home):
    code = "sm2:" + base64.urlsafe_b64encode(zlib.compress(payload.encode())).decode().rstrip("=")
    with pytest.raises(ValueError, match="damaged|newer"):
        compare.decode_share(code)
    with pytest.raises(ValueError, match="JSON|converter"):
        rigs.install_converter_text(payload, True)
    lib = presets.Library(home / "presets.json")
    try:
        assert lib.import_library(payload)["added"] == 0
    except ValueError as e:
        assert "preset file" in str(e)


def test_huge_numbers_in_a_preset_or_converter(home):
    text = '{"presets":[{"name":"x","eq":{"preamp":%s,"bands":[]}}]}' % HUGE
    assert presets.Library(home / "presets.json").import_library(text)["added"] == 0
    f = [20 * 2 ** n for n in range(10)]
    with pytest.raises(ValueError, match="finite"):
        rigs.install_converter({"freqs": f, "db": [int(HUGE)] * 10}, True)


# ------------------------------------------------------------------------------------------ OPRA, config.js, rigs
def opra_lines(extra_first=False):
    other = json.dumps({"type": "eq", "id": "other", "data": {
        "author": "someone", "type": "parametric_eq", "product_id": "sennheiser::hd650",
        "parameters": {"gain_db": 0, "bands": [{"type": "peak_dip", "frequency": 100, "gain_db": 12, "q": 1}]}}})
    return ([other] if extra_first else []) + list(OPRA_LINES)


def test_opra_result_still_opens_its_own_eq_after_a_refresh(monkeypatch):
    monkeypatch.setattr(op, "download_opra_lines", lambda: opra_lines())
    hit = next(r for r in op.search("hd 650", "opra") if r["author"] == "oratory1990")
    monkeypatch.setattr(op, "download_opra_lines", lambda: opra_lines(extra_first=True))
    op.load_index("opra", force=True)
    assert op.fetch(hit).eq["preamp"] == -6.0
    old = {k: v for k, v in hit.items() if k != "eq_id"}
    with pytest.raises(op.OnlineError):
        op.fetch(dict(old, id="0"))


def test_config_js_is_read_as_utf8(monkeypatch):
    text = 'const targets = [{ type:"Δ", files:["a"] }];'
    r = response(text.encode("utf-8"), headers={"Content-Type": "text/javascript"})
    r.encoding = "ISO-8859-1"
    serve(monkeypatch, r)
    assert "Δ" in target_curves.fetch_config(targets("a")[0])


def measurement(offset, hi):
    return Measurement(spl=np.full(dsp.FREQ_GRID.size, 80.0) + offset * (dsp.FREQ_GRID > 3000),
                       valid=dsp.FREQ_GRID <= hi, label="m", model="m", reviewer="r", rig="711", variant="Default",
                       short="m", base_url="u", file="m")


def pairs(monkeypatch, hi):
    urls = []

    def book(db):
        urls.append(db.base_url)
        return [{"model": "m", "base_url": db.base_url}]
    monkeypatch.setattr(squig, "fetch_phonebook", book)
    monkeypatch.setattr(squig, "download_measurement",
                        lambda e, *a: measurement(8.0 if "5128" in e["base_url"] else 0.0, hi))
    return urls


def test_build_converter_is_guarded_and_requires_consent(home, monkeypatch):
    from squigmatch_mobile import bridge
    monkeypatch.setattr(bridge, "_ctx", {"rigs": rigs})
    pairs(monkeypatch, 12000)
    seen = []
    for method in ("fetch_phonebook", "download_measurement"):
        def guarded(*args, fn=getattr(squig, method)):
            seen.append(squig.guarded())
            return fn(*args)
        monkeypatch.setattr(squig, method, guarded)
    text = bridge.rig_converter_derive("https://a/711", "https://a/5128")
    result = json.loads(text)
    assert seen == [True] * 4 and not squig.guarded()
    assert result["pairs"] == 1 and abs(result["db"][-1] - 8) < 0.2
    assert not json.loads(bridge.rig_converter())["installed"]
    with pytest.raises(ValueError, match="confirm"):
        bridge.rig_converter_import(text, False)
    assert json.loads(bridge.rig_converter_import(text, True))["source"] == result["source"]
    with pytest.raises(ValueError):
        bridge.rig_converter_derive("http://a", "https://b")
    assert json.loads(bridge.rig_converter())["source"] == result["source"]


def test_converter_holds_the_last_value_and_adds_the_slash(monkeypatch):
    urls = pairs(monkeypatch, 12000)
    _freqs, db, n = rigs.derive_rig_compensation("https://a/711/data", "https://a/5128/data/")
    assert urls == ["https://a/711/data/", "https://a/5128/data/"]
    assert abs(db[-1] - 8.0) < 0.2 and n == 1


def test_converter_refuses_poor_coverage_equal_addresses_and_no_common_iem(monkeypatch):
    pairs(monkeypatch, 7500)
    with pytest.raises(RuntimeError, match="10 kHz"):
        rigs.derive_rig_compensation("https://a/711/", "https://a/5128/")
    with pytest.raises(RuntimeError, match="same"):
        rigs.derive_rig_compensation("https://a/711", "https://a/711/")
    monkeypatch.setattr(squig, "fetch_phonebook", lambda db: [{"model": db.base_url}])
    with pytest.raises(RuntimeError, match="both"):
        rigs.derive_rig_compensation("https://a/711/", "https://a/5128/")


# ------------------------------------------------------------------------------------------ Qt: foreign text
QT_SCRIPT = r"""
import os, sys, tempfile
os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp()
from PyQt6.QtCore import Qt
from PyQt6.QtWidgets import QApplication, QMessageBox
app = QApplication(sys.argv)
from squigmatch import compare, library
from squigmatch.ui import compare_tab, compare_refs, compare_graph, widgets
IMG = '<img src="file://server/share/x.png">'
PLAIN = Qt.TextFormat.PlainText
assert widgets.label(IMG).textFormat() == PLAIN
card = widgets.Card(IMG)
assert card.title_lbl.textFormat() == PLAIN
def safe(tip):
    assert "<img" not in tip or not Qt.mightBeRichText(tip), tip
class Tab: pass
ref = compare.CurveRef(id="a", model=IMG, label=IMG)
row = compare_tab.CurveRow(Tab(), ref, None, None, 0, None)
assert row.name_lbl.textFormat() == PLAIN and row.state_lbl.textFormat() == PLAIN
safe(row.name_lbl.toolTip())
bad = compare_tab.CurveRow(Tab(), ref, IMG, None, 0, None)
assert "<img" not in bad.state_lbl.text(); safe(bad.state_lbl.toolTip())
rr = compare_refs.RefRow(Tab(), ref, IMG, IMG, "")
assert rr.name_lbl.textFormat() == PLAIN and rr.state_lbl.textFormat() == PLAIN
safe(rr.name_lbl.toolTip())
g = compare_graph.CompareGraph()
g.values_at = lambda f: [(IMG, "#ffffff", 1.0)]
g.baseline_label = lambda: IMG
assert "<img" not in g.hover_html(1000.0)
g.y_label = lambda: "dB vs " + IMG
g.set_result({})
assert g.plot.getAxis("left").label.toPlainText().startswith("dB vs " + IMG), g.plot.getAxis("left").label.toPlainText()
g.restyle()
assert IMG in g.plot.getAxis("left").label.toPlainText()

# the baseline of a share code may be a reference curve, and a long code is cut
from squigmatch.ui.main_window import MainWindow
w = MainWindow()
ct = w.compare_tab
ct._start_load = lambda *a, **k: None
cs = compare.CompareSet()
cs.add(compare.CurveRef(id="", model="M", base_url="https://a.squig.link/data/", file="M"))
r = cs.add_reference(compare.CurveRef(id="r", kind="target", name="T", base_url="https://a.squig.link/data/"))
cs.baseline_id = r.id
ct.import_text(compare.encode_share(cs))
assert ct.cset.baseline_id == "r", ct.cset.baseline_id
for n in range(40):
    cs.add(compare.CurveRef(id="", model=f"M{n}", base_url="https://a.squig.link/data/", file=f"M{n}"))
notes = ct.import_text(compare.encode_share(cs))
assert len(ct.cset.curves) == compare.SHARE_CURVES, len(ct.cset.curves)
assert any("first 10" in n for n in notes), notes

shown = []
for name in ("warning", "information", "critical"):
    setattr(QMessageBox, name, staticmethod(lambda *a, **k: shown.append(a[2])))
ct.add_reference({"name": IMG + " 711 to 5128", "rig": "711", "base_url": "u"})
assert shown, "no message"
safe(shown[-1])

# messages of a match between shared curves
ws = w.workspaces["iem"]
now = ws._curves_now
ws._curves_now = lambda: {"err": 0, "fit_ok": False, "warn": "Source is " + IMG}
ws._start_fit()
safe(shown[-1])
assert "Source is" in shown[-1]
ws._curves_now = now
ws._fail("Download failed")(IMG + " is missing")
assert "is missing" in shown[-1]
safe(shown[-1])

# an empty star means "add", also when another window has added it since
item = library.LibraryItem(kind="iem", model="M")
now_item, ws.current_item = ws.current_item, lambda side: item
ws._update_list_buttons()
assert library.Library(ws.library.path).toggle("iem", library.FAVOURITES, item)
assert ws.library.contains("iem", library.FAVOURITES, item)
ws._toggle_list("source", library.FAVOURITES)
assert ws.status_lbl.text().startswith("Added"), ws.status_lbl.text()
ws.current_item = now_item

# a list that cannot be saved says so instead of failing
ws = w.workspaces["iem"]
def refuse(*a, **k):
    raise OSError("Could not read your saved lists; not saving over them.")
ws.library.toggle = refuse
ws.current_item = lambda side: library.LibraryItem(kind="iem", model="M")
ws._toggle_list("source", "owned")
assert "not saving over" in ws.status_lbl.text()

from squigmatch.ui.rig_converter import DeriveDialog
assert DeriveDialog().status.textFormat() == PLAIN
from squigmatch.ui.library_window import LibraryWindow
assert LibraryWindow(ws).count_lbl.textFormat() == PLAIN
print("DONE", flush=True)
"""


def test_foreign_text_and_share_import_in_qt():
    from tests.test_audio_and_ui import _run_qt_script
    r = _run_qt_script(QT_SCRIPT)
    assert r.returncode == 0 and "DONE" in r.stdout, r.stderr[-4000:]


def test_a_refusing_database_keeps_the_saved_index(monkeypatch):
    for status in (401, 403):
        monkeypatch.setattr(squig, "capped_get", lambda *a, _s=status: response(status=_s))
        monkeypatch.setattr(squig, "http", lambda: None)
        with pytest.raises(requests.HTTPError):
            squig.fetch_phonebook(targets("a")[0])


def test_an_almost_empty_answer_keeps_the_saved_index(monkeypatch):
    old_index(phones("a", 200) + phones("b", 50), 4 * 86400)
    got, said = index(monkeypatch, {"a": [], "b": phones("b", 3)})
    assert len(got) == 250
    assert "saved" in said and "250" in said
    assert len(json.loads(squig.index_cache_path("iem").read_text(encoding="utf-8"))) == 250


def test_a_small_first_index_still_works(monkeypatch):
    got, said = index(monkeypatch, {"a": phones("a", 3)})
    assert len(got) == 3 and "Ready" in said


def test_local_files_do_not_use_up_the_share_limit():
    cs = compare.CompareSet()
    for n in range(3):
        cs.add(compare.CurveRef(id="", kind="local", name=f"L{n}", file=f"L{n}.txt"))
    for n in range(9):
        cs.add(compare.CurveRef(id="", model=f"M{n}", base_url="https://a.squig.link/data/", file=f"M{n}"))
    got, notes = sm.CompareSession({}).parse_share(compare.encode_share(cs), 10)
    assert [c.model for c in got.curves] == [f"M{n}" for n in range(9)], notes


@pytest.mark.parametrize("raw", ["  Padded  ", "x" * 60])
def test_a_theme_with_an_untidy_name_can_be_renamed_and_deleted(raw):
    name = raw.strip()[:40]
    ui_settings.save_ui({"custom_themes": {raw: {"seed": "#123456"}}})
    assert list(ui_settings.load_custom_themes()) == [name]
    assert ui_settings.rename_custom_theme(name, "New") == ""
    assert list(ui_settings.load_ui()["custom_themes"]) == ["New"]
    ui_settings.save_ui({"custom_themes": {raw: {"seed": "#123456"}, name: {"seed": "#654321"}}})
    assert ui_settings.delete_custom_theme(name)
    assert ui_settings.load_ui()["custom_themes"] == {}


def test_a_deeply_nested_converter_file_gives_the_plain_message(home, monkeypatch):
    from squigmatch.ui import rig_converter
    shown = []
    monkeypatch.setattr(rig_converter, "_error", lambda _parent, text: shown.append(text))
    path = home / "deep.json"
    path.write_text("[" * 100000, encoding="utf-8")
    assert rig_converter.install_file(None, path) is False
    assert shown == ["That file is not valid JSON."]


# ------------------------------------------------------------------------------------------ a held ui.json
def test_after_a_failed_read_or_lock_wait_the_next_tries_do_not_wait(monkeypatch):
    saved_ui()
    held = busy(monkeypatch, ui_settings.ui_path())
    started = time.monotonic()
    for _ in range(20):
        assert ui_settings.load_ui() == {}
        assert ui_settings.set_setting("theme", "light") is False
    assert time.monotonic() - started < 1.0
    held["on"] = False
    with safe_file.locked(ui_settings.ui_path()):
        ui_settings._failed.clear()
        started = time.monotonic()
        for _ in range(20):
            assert ui_settings.set_setting("theme", "light") is False
        assert time.monotonic() - started < 1.0
    assert ui_settings.set_setting("theme", "light") is True      # an attempt is still made


def test_the_look_is_saved_in_one_write(monkeypatch):
    writes, real = [], safe_file.write
    monkeypatch.setattr(safe_file, "write", lambda *a, **k: (writes.append(a[0]), real(*a, **k)))
    assert ui_settings.save_look("glass", "light", "")
    assert len(writes) == 1
    assert (ui_settings.load_style(), ui_settings.load_theme(), ui_settings.load_theme_id()) == ("glass", "light", "")


HELD_SCRIPT = r"""
import os, sys, tempfile, json
from pathlib import Path
home = Path(tempfile.mkdtemp())
os.environ["SQUIGMATCH_HOME"] = str(home)
case = os.environ["HELD_CASE"]
import requests
def offline(*a, **k):
    raise requests.ConnectionError("offline")
requests.Session.request = offline
from squigmatch import compare
cs = compare.CompareSet()
cs.add(compare.CurveRef(id="", model="Kept", base_url="https://a.squig.link/data/", file="Kept"))
ui = home / "ui.json"
ui.write_text(json.dumps({"check_updates": False, "compare_last": cs.to_dict(), "manual_eq": {"preamp": -3.0,
    "bands": [{"type": "PK", "fc": 100.0, "gain": 3.0, "q": 1.0, "enabled": True}]}}), encoding="utf-8")
before = ui.read_bytes()
real, held = Path.read_bytes, [True]
def read_bytes(self):
    if held[0] and self.name == "ui.json":
        raise PermissionError(13, "The file is in use")
    return real(self)
Path.read_bytes = read_bytes
from PyQt6.QtWidgets import QApplication, QMessageBox
app = QApplication(sys.argv)
shown = []
QMessageBox.warning = staticmethod(lambda *a, **k: shown.append(a[1:3]))
from squigmatch.ui import compare_tab, main_window, ui_settings
compare_tab.CompareTab._start_load = lambda *a, **k: None
main_window.MainWindow._check_for_update = lambda self: None
main_window.catalogue.refresh = lambda **k: None
w = main_window.MainWindow()
ed, ct = w.eq_editor, w.compare_tab
ct.ensure_restored()
for _ in range(5):
    app.processEvents()
assert not shown, "before the window is up"
w.show_start_notices()
assert not ed.model.bands and not ct.cset.curves
assert len(shown) == 1 and shown[0][0] == "Settings" and "nothing will be saved over" in shown[0][1], shown

def new_work():
    if case != "new-comparison":
        ed.model.add(2000.0, "PK", -2.0, 1.0)
        ed.save_now()
    if case != "new-eq":
        ct.cset.add(compare.CurveRef(id="", model="New", base_url="https://a.squig.link/data/", file="New"))
        ct._changed()

if case.startswith("new"):
    new_work()
    assert real(ui) == before                       # still held: nothing is saved
if case != "new-still-held":
    held[0] = False
    ui_settings._failed.clear()
if case == "shown":
    ed.set_active(True)
    ct.ensure_restored()
    assert [b.fc for b in ed.model.bands] == [100.0] and [c.model for c in ct.cset.curves] == ["Kept"]
    assert not ed.model.can_undo and not ed.undo_btn.isEnabled()
w.close()
copies = [real(p) for p in home.glob("ui.json*.bak")]
if case in ("new", "new-eq", "new-comparison"):
    data = json.loads(real(ui))
    eq, model = 100.0 if case == "new-comparison" else 2000.0, "Kept" if case == "new-eq" else "New"
    assert [b["fc"] for b in data["manual_eq"]["bands"]] == [eq], data["manual_eq"]
    assert [c["model"] for c in data["compare_last"]["curves"]] == [model], data["compare_last"]
    assert before in copies, len(copies)
else:
    assert real(ui) == before and not copies, (copies, real(ui))
assert len(shown) == 1, shown
print("DONE", flush=True)
"""


@pytest.mark.parametrize("case", ["closed", "shown", "new", "new-eq", "new-comparison", "new-still-held"])
def test_a_window_started_while_ui_json_is_held_saves_nothing_over_it(case):
    from tests.test_audio_and_ui import _run_qt_script
    r = _run_qt_script(HELD_SCRIPT, HELD_CASE=case, SQUIGMATCH_NO_DEVICE_SCAN="1")
    assert r.returncode == 0 and "DONE" in r.stdout, r.stderr[-4000:]


def test_a_damaged_saved_list_is_announced_once_the_window_is_up():
    from tests.test_audio_and_ui import _run_qt_script
    r = _run_qt_script(r"""
        import os, tempfile
        home = os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp()
        with open(os.path.join(home, "library.json"), "w", encoding="utf-8") as f:
            f.write("{ not json")
        from PyQt6.QtWidgets import QApplication, QMessageBox
        app = QApplication(sys.argv)
        from squigmatch import squig
        assert os.path.samefile(squig.CONFIG_DIR, home), squig.CONFIG_DIR
        shown = []
        squig.build_index = lambda *a, **k: []      # the start must not wait for the network
        import time
        from squigmatch.ui import app as gui, loading
        QMessageBox.warning = staticmethod(lambda parent, *a, **k: shown.append((*a[:2], parent.isVisible(),
            [t for t in app.topLevelWidgets() if isinstance(t, loading.LoadingWindow) and t.isVisible()])))
        w = gui._start_with_loading_window(app, index_wait_s=1)
        assert not shown, "shown while the loading window was up"
        end = time.monotonic() + 10
        while not shown and time.monotonic() < end:
            app.processEvents(); time.sleep(0.02)
        assert len(shown) == 1 and shown[0][0] == "Saved lists" and "damaged" in shown[0][1], shown
        assert shown[0][2] and not shown[0][3], shown
        print("DONE", flush=True)
    """)
    assert r.returncode == 0 and "DONE" in r.stdout, r.stderr[-4000:]


def test_a_star_never_undoes_what_another_window_just_did(tmp_path):
    a, b = library.Library(tmp_path / "library.json"), library.Library(tmp_path / "library.json")
    item = library.LibraryItem(kind="iem", model="M")
    assert b.toggle("iem", library.FAVOURITES, item)
    assert a.toggle("iem", library.FAVOURITES, item)            # a's star was still empty: the click means "add"
    again = library.Library(tmp_path / "library.json")
    assert again.contains("iem", library.FAVOURITES, item) and len(again.items["iem"][library.FAVOURITES]) == 1
    assert not a.toggle("iem", library.FAVOURITES, item)
    assert not b.toggle("iem", library.FAVOURITES, item)        # b's star was still full: "remove"
    assert not library.Library(tmp_path / "library.json").contains("iem", library.FAVOURITES, item)
    assert b.toggle("iem", library.FAVOURITES, item)
    assert a.contains("iem", library.FAVOURITES, item)          # read again, but a's button still shows an empty star
    assert a.toggle("iem", library.FAVOURITES, item, shown=False)
    assert library.Library(tmp_path / "library.json").contains("iem", library.FAVOURITES, item)


@pytest.mark.parametrize("close_ms,slow_s", [(350, 0), (50, 0.6)])
def test_closing_before_the_start_up_messages_still_ends_the_app(close_ms, slow_s):
    from tests.test_audio_and_ui import _run_qt_script
    r = _run_qt_script(r"""
        import os, tempfile, time
        home = os.environ["SQUIGMATCH_HOME"] = tempfile.mkdtemp()
        for name in ("library.json", "ui.json"):
            with open(os.path.join(home, name), "w", encoding="utf-8") as f:
                f.write("{ not json")
        from PyQt6.QtCore import QTimer
        from PyQt6.QtWidgets import QApplication, QMessageBox
        app = QApplication(sys.argv)
        from squigmatch import squig
        squig.build_index = lambda *a, **k: []
        from squigmatch.ui import app as gui, main_window
        # Keep the startup checks offline. Simulate a stalled request during the slow close.
        import threading
        release = threading.Event()
        started = threading.Event()
        def check(*args):
            started.set()
            if float(os.environ["SLOW_S"]):
                release.wait(12)
        main_window._quiet_update_check = check
        main_window.catalogue.refresh = lambda **kwargs: None
        main_window.ui_settings.check_updates_on_start = lambda: True
        slow, stop = float(os.environ["SLOW_S"]), main_window.MainWindow.closeEvent
        def close_event(self, event):
            stop(self, event)
            end = time.monotonic() + slow
            while time.monotonic() < end:
                app.processEvents(); time.sleep(0.01)
        main_window.MainWindow.closeEvent = close_event
        w = gui._start_with_loading_window(app, index_wait_s=1)
        late = []
        def give_up():
            print("Closing:", w._closing, "visible:", [type(x).__name__ for x in app.topLevelWidgets() if x.isVisible()], file=sys.stderr)
            late.append(1)
            for box in app.topLevelWidgets():
                if isinstance(box, QMessageBox):
                    box.done(0)
            app.exit(3)
        QTimer.singleShot(int(os.environ["CLOSE_MS"]), w.close)
        QTimer.singleShot(6000, give_up)
        result = app.exec()
        release.set()
        assert started.is_set(), "startup check did not run"
        assert result == 0 and not late, "the app was still running"
        print("DONE", flush=True)
    """, CLOSE_MS=str(close_ms), SLOW_S=str(slow_s))
    assert r.returncode == 0 and "DONE" in r.stdout, r.stderr[-4000:]
