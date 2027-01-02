"""The one-time copy of the Qt app's lists, presets, recent EQs and comparisons into the new app's folder."""
import json
import os
import re
import subprocess
import sys
from pathlib import Path

import pytest

from squigmatch import band_colours, compare, eq_history, library, presets, qt_import, safe_file
from squigmatch.hwpeq import service

ROOT = Path(__file__).resolve().parents[1]
FILES = ("library.json", "presets.json", "eq_history.json", "compare-sets.json", "band-colours.json", "device-slot-names.json")


def eq(gain=3.0):
    return {"preamp": -gain, "bands": [{"type": "PK", "fc": 1000.0, "gain": gain, "q": 1.0, "enabled": True}]}


def item(model, **more):
    return library.LibraryItem(kind="iem", model=model, base_url="https://a.example/", file=model, **more)


def comparison(*models):
    cset = compare.CompareSet()
    for m in models:
        cset.add(compare.CurveRef(id=m, kind="measurement", label=m, base_url="https://a.example/", model=m, variant="Default", file=m))
    return cset


@pytest.fixture
def folders(tmp_path):
    """The Qt app's folder, filled by the stores themselves, and the new app's empty one."""
    qt, home = tmp_path / "qt", tmp_path / "home"
    qt.mkdir()
    home.mkdir()
    lib = library.Library(qt / "library.json")
    lib.add("iem", "owned", item("One"))
    lib.add("iem", "favourites", item("Two"))
    pre = presets.Library(qt / "presets.json")
    pre.set_favourite(pre.save("Warm", eq(), kind="iem", notes="mine").id, True)
    pre.save("Bright", eq(5.0))
    for n in range(3):
        eq_history.record_eq(f"EQ {n}", eq(n + 1.0), "match", "iem", path=qt / "eq_history.json")
    compare.SetStore(qt / "compare-sets.json").save("Mine", comparison("One", "Two"))
    colours = band_colours.default_state()
    band_colours.save_scheme(colours, "Mine", ["#112233", "#445566"])
    assert band_colours.save_state(colours, qt / "band-colours.json")
    (qt / "device-slot-names.json").write_text(json.dumps({"dev": {"7": "Rock", "8": "Night"}}))
    (qt / "ui.json").write_text(json.dumps({"compare_last": comparison("Three").to_dict()}), encoding="utf-8")
    return qt, home


def snapshot(folder):
    return {p.name: (p.read_bytes(), p.stat().st_mtime_ns) for p in folder.iterdir()}


def names(home):
    return sorted((e["name"] for e in compare.SetStore(home / "compare-sets.json").list()), key=str.casefold)


def test_an_empty_folder_gets_everything_and_the_old_one_is_only_read(folders):
    qt, home = folders
    before = snapshot(qt)
    said = qt_import.run(qt, home)
    assert said == ("Also copied from your earlier SquigMatch app: 2 items in your lists, 2 presets, 3 recent EQs, "
                    "1 saved comparison, your band colours, 2 device slot names, the comparison you had open.")
    assert snapshot(qt) == before
    lib = library.Library(home / "library.json")
    assert [i.model for i in lib.get("iem", "owned")] == ["One"]
    assert [i.model for i in lib.get("iem", "favourites")] == ["Two"]
    old, new = (presets.Library(f / "presets.json").list() for f in (qt, home))
    assert new == old and [p.favourite for p in new if p.name == "Warm"] == [True]
    assert eq_history.load_history(home / "eq_history.json") == eq_history.load_history(qt / "eq_history.json")
    assert names(home) == [compare.LAST_SET_NAME, "Mine"]
    assert band_colours.load_state(home / "band-colours.json") == band_colours.load_state(qt / "band-colours.json")
    assert json.loads((home / "device-slot-names.json").read_text()) == {"dev": {"7": "Rock", "8": "Night"}}


def test_custom_fit_profiles_arrive_once_and_leave_qt_untouched(folders):
    from squigmatch import devices

    qt, home = folders
    profile = {"name": "Studio", "max_bands": 7, "gain_step": 0.25, "shelves": False}
    rows = [profile, {"name": "Disabled", "enabled": False, "max_bands": 2},
            {"name": "Broken", "max_bands": "1e999"}]
    (qt / "devices.json").write_text(json.dumps({"devices": rows}))
    before = snapshot(qt)
    said = qt_import.run(qt, home)
    assert "1 custom fitting profile" in said and "1 saved item" in said
    assert snapshot(qt) == before
    assert json.loads((home / "devices.json").read_text()) == {"devices": [profile]}
    assert set(json.loads((home / qt_import.MARK).read_text())["done"]) <= qt_import._KINDS.keys()
    (home / "devices.json").write_text(json.dumps(devices.EXAMPLE_USER_FILE, indent=2))
    assert qt_import.run(qt, home) is None
    assert json.loads((home / "devices.json").read_text()) == devices.EXAMPLE_USER_FILE


@pytest.mark.parametrize("existing", ["[]", "{broken", '[{"name":"Mine","max_bands":4}]'])
def test_existing_fit_list_is_never_replaced(folders, existing):
    qt, home = folders
    (qt / "devices.json").write_text('[{"name":"Studio","max_bands":7}]')
    (home / "devices.json").write_text(existing)
    qt_import.run(qt, home)
    assert (home / "devices.json").read_text() == existing


def test_older_preview_with_windows_example_can_import_fit_profiles(folders):
    from squigmatch import devices

    qt, home = folders
    (home / qt_import.MARK).write_text(json.dumps({"version": 1, "done": list(qt_import._KINDS)}))
    example = json.dumps(devices.EXAMPLE_USER_FILE, indent=2).replace("\n", "\r\n")
    (home / "devices.json").write_bytes(example.encode())
    (qt / "devices.json").write_text('[{"name":"Studio","max_bands":7}]')
    assert "1 custom fitting profile" in qt_import.run(qt, home)
    assert json.loads((home / "devices.json").read_text())["devices"][0]["name"] == "Studio"


def test_it_happens_once(folders):
    qt, home = folders
    qt_import.run(qt, home)
    lib = library.Library(home / "library.json")
    lib.remove("iem", "owned", item("One"))
    after = snapshot(home)
    assert qt_import.run(qt, home) is None
    assert snapshot(home) == after      # what was removed here doesn't come back


@pytest.mark.parametrize("record", [
    "{", "null", '{}', '{"version":2,"done":[]}', '{"version":true,"done":[]}',
    '{"version":1,"done":"lists"}', '{"version":1,"done":[{}]}', '{"version":1,"done":["future"]}',
])
def test_an_unusable_import_record_never_replays_deletions(folders, record):
    qt, home = folders
    qt_import.run(qt, home)
    library.Library(home / "library.json").remove("iem", "owned", item("One"))
    mark = home / qt_import.MARK
    original = mark.read_bytes()
    mark.write_text(record)
    before = snapshot(qt), snapshot(home)
    assert "qt-import.json" in qt_import.run(qt, home)
    assert before == (snapshot(qt), snapshot(home))
    mark.write_bytes(original)
    assert qt_import.run(qt, home) is None
    assert not library.Library(home / "library.json").get("iem", "owned")


def test_doing_it_again_after_a_lost_mark_adds_nothing(folders):
    qt, home = folders
    qt_import.run(qt, home)
    (home / qt_import.MARK).unlink()
    before = {n: (home / n).read_bytes() for n in FILES}
    assert qt_import.run(qt, home) is None
    assert {n: (home / n).read_bytes() for n in FILES} == before


def test_what_the_new_app_has_stays_and_is_not_doubled(folders):
    qt, home = folders
    lib = library.Library(home / "library.json")
    lib.add("iem", "owned", item("New"))
    lib.add("iem", "owned", item("One"))
    pre = presets.Library(home / "presets.json")
    kept = pre.save("Warm", eq())
    pre.save("Bright", eq(1.0))     # same name, another EQ: both stay
    eq_history.record_eq("EQ 1", eq(2.0), "editor", path=home / "eq_history.json")
    store = compare.SetStore(home / "compare-sets.json")
    store.save("mine", comparison("Other"))
    store.save(compare.LAST_SET_NAME, comparison("Now"))
    said = qt_import.run(qt, home)
    assert "1 item in your lists, 1 preset, 2 recent EQs, 1 saved comparison, your band colours, 2 device slot names, the comparison" in said
    assert [i.model for i in library.Library(home / "library.json").get("iem", "owned")] == ["New", "One"]
    found = presets.Library(home / "presets.json").list()
    assert [p.name for p in found] == ["Bright", "Bright", "Warm"] and kept in found
    assert len(eq_history.load_history(home / "eq_history.json")) == 3
    assert names(home) == [compare.LAST_SET_NAME, compare.LAST_SET_NAME + " (earlier app)", "mine", "Mine (earlier app)"]
    now = next(e for e in store.list() if e["name"] == compare.LAST_SET_NAME)
    assert [c.model for c in store.load(now["id"]).curves] == ["Now"]


def test_a_preset_id_used_twice_gets_a_new_one(folders):
    qt, home = folders
    one = presets.Library(qt / "presets.json").list()[0]
    (home / "presets.json").write_text(json.dumps({"version": 1, "presets": [{**one.to_dict(), "name": "Else"}]}))
    qt_import.run(qt, home)
    found = presets.Library(home / "presets.json").list()
    assert len(found) == 3 and len({p.id for p in found}) == 3


def test_history_keeps_the_newest_thirty(tmp_path):
    def entries(tag, day):
        return {"version": 1, "entries": [{"id": f"{tag}{n}", "label": f"{tag} {n}", "kind": "", "source": "match", "eq": eq(),
                                           "created": f"2026-{day}T10:{n:02}:00"} for n in reversed(range(20))]}
    here = tmp_path / "eq_history.json"
    here.write_text(json.dumps(entries("new", "12-01")))
    assert eq_history.merge(json.dumps(entries("old", "11-01")).encode(), here) == (10, 0)
    found = eq_history.load_history(here)
    assert len(found) == 30 and [e.label for e in found[:20]] == [f"new {n}" for n in reversed(range(20))]
    assert found[20].label == "old 19"


def test_a_set_called_last_comparison_is_not_opened_as_the_last_one(tmp_path):
    raw = json.dumps({"version": 1, "sets": [{"id": "a", "name": "last comparison", "set": comparison("X").to_dict()}]})
    store = compare.SetStore(tmp_path / "compare-sets.json")
    assert store.merge(raw.encode()) == (1, 0)
    assert store.merge(raw.encode()) == (0, 0)
    assert names(tmp_path) == ["last comparison (earlier app)"]


def test_damaged_files_and_entries_are_left_out_and_said(folders):
    qt, home = folders
    (qt / "presets.json").write_text("{half")
    data = json.loads((qt / "library.json").read_text())
    data["items"]["iem"]["owned"].append({"no": "model"})
    (qt / "library.json").write_text(json.dumps(data))
    before = snapshot(qt)
    said = qt_import.run(qt, home)
    assert "1 saved item there could not be read and was left out." in said
    assert "Not copied, because the file there is damaged: your presets." in said
    assert snapshot(qt) == before and not (home / "presets.json").exists()
    assert len(library.Library(home / "library.json").get("iem", "owned")) == 1
    assert qt_import.run(qt, home) is None


def test_a_file_that_is_busy_is_tried_again(folders, monkeypatch):
    qt, home = folders
    real = safe_file.read_bytes

    def busy(path, *a):
        if Path(path) == qt / "presets.json":
            raise PermissionError(13, "in use")
        return real(path, *a)
    monkeypatch.setattr(safe_file, "read_bytes", busy)
    assert "will try again at the next start" in qt_import.run(qt, home)
    monkeypatch.setattr(safe_file, "read_bytes", real)
    assert qt_import.run(qt, home) == "Also copied from your earlier SquigMatch app: 2 presets."


def test_a_failed_save_is_tried_again(folders, monkeypatch):
    qt, home = folders
    real = safe_file.write
    monkeypatch.setattr(safe_file, "write", lambda *a, **k: (_ for _ in ()).throw(OSError(28, "disk full")))
    assert "will try again" in qt_import.run(qt, home)
    assert not any((home / n).exists() for n in FILES)
    monkeypatch.setattr(safe_file, "write", real)
    assert "2 presets" in qt_import.run(qt, home)


def test_colours_and_slot_names_chosen_here_stay(folders):
    qt, home = folders
    mine = band_colours.default_state()
    band_colours.save_scheme(mine, "Mine", ["#ABCDEF", "#FEDCBA"])
    band_colours.save_scheme(mine, "Other", ["#000000", "#FFFFFF"])
    band_colours.save_state(mine, home / "band-colours.json")
    (home / "device-slot-names.json").write_text(json.dumps({"dev": {"7": "Jazz"}, "two": {"1": "A"}}))
    said = qt_import.run(qt, home)
    assert "1 device slot name," in said and "band colours" not in said
    assert band_colours.load_state(home / "band-colours.json") == mine
    assert json.loads((home / "device-slot-names.json").read_text()) == {"dev": {"7": "Jazz", "8": "Night"}, "two": {"1": "A"}}


def test_a_new_colour_scheme_is_added_without_being_chosen(tmp_path):
    here = tmp_path / "band-colours.json"
    state = band_colours.default_state()
    band_colours.save_scheme(state, "Here", ["#000000", "#FFFFFF"])
    band_colours.save_state(state, here)
    other = {"scheme": "There", "saved": {"There": ["#112233", "#445566"], "Bad": ["nope"]}}
    assert band_colours.merge(json.dumps(other).encode(), here) == (1, 1)
    found = band_colours.load_state(here)
    assert found["scheme"] == "Here" and list(found["saved"]) == ["Here", "There"]


def test_damaged_slot_names_are_left_out(tmp_path):
    raw = json.dumps({"dev": {"7": " Rock  n ", "x": "A", "8": 3}, "bad": []}).encode()
    assert service.merge_slot_names(raw, tmp_path / "names.json") == (1, 3)
    assert json.loads((tmp_path / "names.json").read_text()) == {"dev": {"7": "Rock n"}}


def test_nothing_there(tmp_path):
    (tmp_path / "home").mkdir()
    assert qt_import.run(tmp_path / "none", tmp_path / "home") is None
    assert not list((tmp_path / "home").iterdir())


def test_the_new_app_uses_the_same_name_for_its_open_comparison():
    text = (ROOT / "android/shared/src/commonMain/kotlin/app/squigmatch/shared/compare/CompareDtos.kt").read_text(encoding="utf-8")
    assert re.search(r'const val LAST_SET_NAME = "([^"]+)"', text).group(1) == compare.LAST_SET_NAME


def test_the_worker_copies_before_it_answers(folders):
    qt, home = folders
    asks = [("qt_import_message",), ("presets_list", "all", ""), ("qt_import_message",)]
    env = {k: v for k, v in os.environ.items() if k != "SQUIGMATCH_HOME"}
    with subprocess.Popen([sys.executable, "-m", "squigmatch_mobile.sidecar", "--home", str(home), "--import-from", str(qt)],
                          cwd=ROOT, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as proc:
        got = []
        for n, (fn, *args) in enumerate(asks):
            proc.stdin.write(json.dumps({"id": n, "fn": fn, "args": args}).encode() + b"\n")
            proc.stdin.flush()
            reply = json.loads(proc.stdout.readline())
            assert reply["ok"], reply
            got.append(json.loads(reply["result"]))
        proc.stdin.close()
        proc.wait(30)
    assert got[0].startswith("Also copied") and len(got[1]) == 2 and got[2] is None
