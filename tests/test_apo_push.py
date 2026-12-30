"""Push to APO from the Compose app (C2, I7, M12): the user's files, the profiles already assigned and config.txt
survive, and the result says what really plays where. Only temp folders; the output list is faked."""
from __future__ import annotations

import json
from pathlib import Path

import pytest

from squigmatch import apo_outputs, apo_push, export, squig
from squigmatch.apo_outputs import Output
from squigmatch_mobile import bridge

KA15 = "{aaaaaaaa-0000-0000-0000-000000000001}"
SPEAKERS = "{bbbbbbbb-0000-0000-0000-000000000002}"
HDMI = "{cccccccc-0000-0000-0000-000000000003}"
USER = "Preamp: -1 dB\r\nInclude: mine.txt\r\n"


def out(guid, name, installed=True, active=True):
    return Output(guid, name, "", 1 if active else 4, installed)


@pytest.fixture
def pc(tmp_path, monkeypatch):
    """(APO config folder, the list of outputs to edit, this app's record path)."""
    record = tmp_path / "home" / "apo-outputs.json"
    monkeypatch.setattr(squig, "CONFIG_DIR", record.parent)
    outputs = [out(KA15, "KA15"), out(SPEAKERS, "Speakers", installed=False), out(HDMI, "HDMI")]
    monkeypatch.setattr(apo_outputs, "list_outputs", lambda: list(outputs))
    cfg = tmp_path / "config"
    cfg.mkdir()
    (cfg / "config.txt").write_bytes(USER.encode())
    yield cfg, outputs, record
    # Direct bridge calls bypass the sidecar request loop and its write gate cleanup.
    from squigmatch.hwpeq import service
    service.call_finished()


def eq(preamp=-4.0, gain=3.0):
    return json.dumps({"preamp": preamp, "bands": [{"type": "PK", "fc": 1000, "gain": gain, "q": 1.4}]})


def push(cfg, name, guid=None, **kw):
    return json.loads(bridge.apo_desk_push(eq(), name, guid, str(cfg), **kw))


def preview(cfg, name, guid=None, text=None):
    return json.loads(bridge.apo_desk_preview(text or eq(), name, guid, str(cfg)))


def problem(excinfo):
    return json.loads(bridge.problem_details(str(excinfo.value)))


def snapshot(cfg):
    return {p.name: p.read_bytes() for p in cfg.iterdir()}


def block(cfg):
    return export.apo_read_block(export.decode_config((cfg / "config.txt").read_bytes())[0])


def qt_setup(cfg, default="peace.txt", per_output=None):
    """config.txt as the Qt app leaves it; its record is in another home, so ours stays empty."""
    per_output = {KA15: "ka15.txt"} if per_output is None else per_output
    raw = export.apo_updated_config_assignments(USER.encode(), default, per_output, [KA15, SPEAKERS, HDMI])
    (cfg / "config.txt").write_bytes(raw)
    return raw


def test_a_file_squigmatch_did_not_write_is_never_replaced_unasked(pc):
    cfg, _outputs, record = pc
    (cfg / "peace.txt").write_bytes(b"# my own\nPreamp: -2 dB\n")
    before = snapshot(cfg)
    p = preview(cfg, "peace")
    assert p["replaces"] == "foreign" and p["needs_overwrite"] is True
    with pytest.raises(Exception, match="wasn't written by SquigMatch") as e:
        push(cfg, "peace")
    assert problem(e)["code"] == "apo_foreign_file" and problem(e)["data"]["path"] == str(cfg / "peace.txt")
    assert snapshot(cfg) == before and not record.exists()
    r = push(cfg, "peace", overwrite=True)
    assert r["ok"] and Path(r["profile_backup"]).read_bytes() == b"# my own\nPreamp: -2 dB\n"
    assert export.is_squigmatch_profile((cfg / "peace.txt").read_bytes())
    assert push(cfg, "peace")["profile_backup"] == ""      # our own file now: replaced without asking


def test_assignments_in_config_txt_are_kept_although_this_app_never_made_them(pc):
    cfg, _outputs, _record = pc
    raw = qt_setup(cfg)
    r = push(cfg, "Mine")
    assert block(cfg)["outputs"] == {KA15: "ka15.txt"}
    assert block(cfg)["default"] == "Mine.txt" and set(block(cfg)["others"]) == {SPEAKERS, HDMI}
    assert Path(r["config_backup"]).read_bytes() == raw and Path(r["config_backup"]).parent == cfg
    assert (cfg / "config.txt").read_bytes().startswith(USER.encode())
    assert r["target"] == "all other outputs" and r["uses_file"] == ["Speakers", "HDMI"]
    assert r["keeps_own"] == [{"guid": KA15, "label": "KA15", "file": "ka15.txt"}]
    assert "for all other outputs: Mine.txt" in r["message"] and "KA15 (ka15.txt)" in r["message"]
    assert r["not_installed"] == ["Speakers"] and "isn't installed on Speakers" in r["message"]
    assert not list(cfg.glob("*.tmp"))


def test_one_output_push_keeps_the_default_and_the_others(pc):
    cfg, _outputs, _record = pc
    qt_setup(cfg)
    r = push(cfg, "Sp", SPEAKERS)
    assert block(cfg) == {"default": "peace.txt", "others": [HDMI], "maybe_others": None,
                          "outputs": {KA15: "ka15.txt", SPEAKERS: "Sp.txt"}}
    assert r["target"] == "Speakers" and r["uses_file"] == ["Speakers"]
    # a lone "other output" reads back as the default, not as that output's own profile
    push(cfg, "Again")
    assert block(cfg)["default"] == "Again.txt" and block(cfg)["others"] == [HDMI]


def test_outputs_windows_no_longer_lists_stay_in_the_default(pc):
    cfg, outputs, _record = pc
    qt_setup(cfg)
    outputs.clear()
    r = push(cfg, "Mine")
    assert set(block(cfg)["others"]) == {SPEAKERS, HDMI} and block(cfg)["outputs"] == {KA15: "ka15.txt"}
    assert any("couldn't be read" in w for w in r["warnings"])


def test_a_push_that_would_reach_nothing_is_a_failure(pc):
    cfg, outputs, _record = pc
    qt_setup(cfg, default=None)
    outputs.clear()
    before = snapshot(cfg)
    with pytest.raises(Exception, match="Nothing would play") as e:
        push(cfg, "Mine")
    assert problem(e)["code"] == "apo_reaches_nothing" and snapshot(cfg) == before


@pytest.mark.parametrize("damage", [
    lambda t: t.replace("Include: ka15.txt", "Include: ka15.txt\r\nPreamp: -9 dB"),
    lambda t: t.replace("\r\n" + export.APO_END_MARKER, ""),
    lambda t: t.replace(f"Device: {KA15}", "Device: Headphones"),
    lambda t: t + export.APO_MARKER + "\r\nInclude: x.txt\r\n",
])
def test_a_block_that_cannot_be_understood_changes_nothing(pc, damage):
    cfg, _outputs, _record = pc
    qt_setup(cfg)
    path = cfg / "config.txt"
    path.write_bytes(damage(path.read_bytes().decode()).encode())
    before = snapshot(cfg)
    for call in (preview, push):
        with pytest.raises(Exception, match="can't read its own block") as e:
            call(cfg, "Mine")
        assert problem(e)["code"] == "apo_block_unreadable"
    assert snapshot(cfg) == before
    assert json.loads(bridge.apo_desk_status())["outputs"] is not None


def test_preview_changes_nothing_and_matches_the_push(pc):
    cfg, _outputs, record = pc
    before = snapshot(cfg)
    p = preview(cfg, "Mine")
    assert snapshot(cfg) == before and not record.exists()
    assert p["first_time"] and p["config_changes"] and p["replaces"] == "none" and p["target"] == "all outputs"
    assert p["message"].startswith("Will be active in Equalizer APO: Mine.txt.")
    r = push(cfg, "Mine")
    for key in ("file", "path", "target", "uses_file", "keeps_own", "warnings"):
        assert r[key] == p[key], key
    again = preview(cfg, "Mine")
    assert not again["first_time"] and not again["config_changes"] and again["replaces"] == "squigmatch"
    assert push(cfg, "Mine")["config_backup"] == ""


def test_reusing_another_outputs_file_name_says_that_output_changes_too(pc):
    cfg, _outputs, _record = pc
    push(cfg, "ka15", KA15)
    r = push(cfg, "ka15", SPEAKERS)
    assert r["uses_file"] == ["KA15", "Speakers"] and "KA15 already uses ka15.txt" in r["message"]


def test_clipping_is_warned_about(pc):
    cfg, _outputs, _record = pc
    loud = preview(cfg, "Loud", text=eq(preamp=6.0, gain=10.0))
    assert any("can clip" in w for w in loud["warnings"])
    assert not any("can clip" in w for w in preview(cfg, "Quiet", text=eq(preamp=-4.0, gain=3.0))["warnings"])


def test_a_failed_config_write_leaves_both_files_as_they_were(pc, monkeypatch):
    cfg, _outputs, record = pc
    push(cfg, "Mine")
    (cfg / "Mine.txt").write_bytes(b"# SquigMatch profile: older\n")
    push_before = {n: b for n, b in snapshot(cfg).items() if not n.startswith("config.txt.")}
    real = apo_push._replace

    def fail_on_config(path, data, **kw):
        if Path(path).name == "config.txt":
            raise PermissionError(13, "denied")
        real(path, data, **kw)

    monkeypatch.setattr(apo_push, "_replace", fail_on_config)
    r = push(cfg, "Mine", KA15)
    assert r["needs_admin"] is True and "nothing was changed" in r["message"]
    assert {n: b for n, b in snapshot(cfg).items() if not n.startswith("config.txt.")} == push_before


def test_a_record_that_cannot_be_saved_is_reported(pc, monkeypatch):
    cfg, _outputs, _record = pc
    monkeypatch.setattr(apo_outputs, "save_assignments", lambda *a, **k: False)
    r = push(cfg, "Mine")
    assert r["record_saved"] is False and "couldn't be saved" in r["message"]


def test_status_reads_the_assignments_from_config_txt(pc, monkeypatch):
    cfg, _outputs, _record = pc
    qt_setup(cfg)
    monkeypatch.setattr(bridge, "_find_apo_config_dir", lambda: cfg)
    status = json.loads(bridge.apo_desk_status())
    assert status["block_readable"] and status["default_file"] == "peace.txt"
    assert {o["label"]: o["assigned"] for o in status["outputs"]}["KA15"] == "ka15.txt"


def confirmed(cfg, name, guid=None, **kw):
    """Push what preview() showed, as the new app does."""
    seen = preview(cfg, name, guid)["seen"]
    return lambda: push(cfg, name, guid, seen=seen, **kw)


def test_a_push_of_what_was_shown_goes_through(pc):
    cfg, _outputs, _record = pc
    qt_setup(cfg)
    assert confirmed(cfg, "Mine")()["ok"]
    assert confirmed(cfg, "Mine", SPEAKERS)()["ok"]


def test_another_window_removing_a_profile_after_the_preview_stops_the_push(pc):
    cfg, _outputs, _record = pc
    (cfg / "ref.txt").write_bytes(b"# ref\n")
    qt_setup(cfg, default=None, per_output={KA15: "ref.txt"})
    go = confirmed(cfg, "mine")
    bridge.apo_desk_remove(KA15, "ref.txt", str(cfg))
    before = snapshot(cfg)
    with pytest.raises(Exception, match="changed since") as e:
        go()
    assert problem(e)["code"] == "apo_changed_since_preview" and snapshot(cfg) == before


def test_another_window_using_the_name_after_the_preview_stops_the_push(pc):
    cfg, _outputs, _record = pc
    go = confirmed(cfg, "mine", HDMI)
    push(cfg, "mine", KA15)
    before = snapshot(cfg)
    with pytest.raises(Exception, match="changed since"):
        go()
    assert snapshot(cfg) == before


def test_a_change_during_the_write_is_not_planned_around(pc, monkeypatch):
    cfg, _outputs, _record = pc
    go = confirmed(cfg, "mine")
    real, done = apo_push._replace, []

    def replace(path, data, **kw):
        if not done:                    # another program writes config.txt just before we do
            done.append(1)
            (cfg / "config.txt").write_bytes(USER.encode() + b"# more\r\n")
        real(path, data, **kw)
    monkeypatch.setattr(apo_push, "_replace", replace)
    with pytest.raises(Exception, match="changed since"):
        go()
    assert not (cfg / "mine.txt").exists()
    assert (cfg / "config.txt").read_bytes() == USER.encode() + b"# more\r\n"


def test_a_chosen_folder_without_config_txt_is_refused(pc, tmp_path):
    wrong = tmp_path / "documents"
    wrong.mkdir()
    for call in (preview, push):
        with pytest.raises(Exception, match="no config.txt") as e:
            call(wrong, "mine")
        assert problem(e)["code"] == "apo_no_config" and str(wrong) in str(e.value)
    assert not list(wrong.iterdir())


def test_the_installed_folder_without_config_txt_is_reported_as_such(pc, monkeypatch):
    cfg = pc[0]
    (cfg / "config.txt").unlink()
    monkeypatch.setattr(bridge, "_find_apo_config_dir", lambda: cfg)
    assert json.loads(bridge.apo_desk_preview(eq(), "mine"))["has_config"] is False


def test_hidden_disconnected_outputs_of_the_same_name_get_no_id(pc):
    cfg, outputs, _record = pc
    outputs[:] = [out(KA15, "Headphones"), out(SPEAKERS, "Headphones", active=False), out(HDMI, "HDMI")]
    p = preview(cfg, "mine", KA15)
    assert p["uses_file"] == ["Headphones"] and p["target"] == "Headphones"
    s = json.loads(bridge.apo_desk_status(str(cfg)))
    assert [o["label"] for o in s["outputs"] if o["guid"] != HDMI] == ["Headphones"]
    push(cfg, "mine", KA15)
    s = json.loads(bridge.apo_desk_status(str(cfg)))
    assert [a["label"] for a in s["assignments"]] == ["Headphones"]


def test_an_output_unplugged_before_its_push_is_still_told_apart(pc):
    cfg, outputs, _record = pc
    outputs[:] = [out(KA15, "Headphones", active=False), out(SPEAKERS, "Headphones")]
    p = preview(cfg, "mine", KA15)
    assert p["target"] == "Headphones [id aaaa]" and p["uses_file"] == ["Headphones [id aaaa]"]


def test_outputs_with_the_same_name_can_be_told_apart(pc):
    cfg, outputs, _record = pc
    outputs[:] = [out(KA15, "Headphones"), out(SPEAKERS, "Headphones"), out(HDMI, "HDMI")]
    p = preview(cfg, "mine", KA15)
    assert p["uses_file"] == ["Headphones [id aaaa]"] and p["target"] == "Headphones [id aaaa]"
    push(cfg, "mine", KA15)
    push(cfg, "other", SPEAKERS)
    s = json.loads(bridge.apo_desk_status(str(cfg)))
    names = ["Headphones [id aaaa]", "Headphones [id bbbb]"]
    assert sorted(a["label"] for a in s["assignments"]) == names
    assert sorted(o["label"] for o in s["outputs"] if o["guid"] != HDMI) == names
    assert [k["label"] for k in preview(cfg, "third", HDMI)["keeps_own"] if k["guid"] == KA15] == names[:1]
