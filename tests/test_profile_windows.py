"""The packaged self-test's idea of a good fit (packaging/profile_windows.py)."""
import json
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "packaging"))
try:
    import profile_windows as p
except (ImportError, AttributeError):       # no psutil, or not Windows
    p = None
pytestmark = pytest.mark.skipif(p is None, reason="needs Windows and psutil")


def fit(home, off=0.0, filters=10, ok=True, points=256):
    eq = [0.0] * 256
    eq[20:241:10] = p.FIT_EQ
    eq[120] += off
    (home / "fit.json").write_text(json.dumps({"ok": ok, "state": {"curves": {"eq": eq[:points], "filters": [{}] * filters, "preamp": -4.5}}}))


def test_another_processors_filters_with_the_same_sound_pass(tmp_path):
    fit(tmp_path, off=0.12)
    assert p.verify_fit(tmp_path, p.FIT_EQ) == "fit within 0.12 dB"


@pytest.mark.parametrize("wrong", [dict(off=0.5), dict(off=float("nan")), dict(filters=9), dict(ok=False), dict(points=0), dict(points=200)])
def test_a_wrong_fit_fails(tmp_path, wrong):
    fit(tmp_path, **wrong)
    with pytest.raises(ValueError, match="Unexpected fit"):
        p.verify_fit(tmp_path, p.FIT_EQ)


@pytest.mark.parametrize("fail", [False, True])
def test_archive_uses_a_separate_copy_and_recovers_from_a_failed_check(tmp_path, monkeypatch, fail):
    import prepare_startup_archive as archive
    import check_preview_notices

    src, dest = tmp_path / "plain", tmp_path / "local preview"
    cfg = Path("app/SquigMatch.cfg")
    (src / cfg).parent.mkdir(parents=True)
    original = "[JavaOptions]\njava-options=-Xmx256m\n"
    (src / cfg).write_text(original)
    monkeypatch.setattr(check_preview_notices, "check_notices", lambda folder: None)
    cache = dest / "app/startup.jsa"
    steps = []

    def exercise(folder, *options):
        assert folder == dest
        text = (folder / cfg).read_text()
        if options:
            assert options[0].startswith("-XX:DumpLoadedClassList=")
            steps.append("train")
        elif "-Xshare:on" in text:
            assert cache.exists()
            steps.append("strict")
        else:
            assert "-Xshare:auto" in text and "$APPDIR/startup.jsa" in text
            steps.append("cached" if cache.exists() else "fallback")
            if fail:
                raise RuntimeError("test failure")
        return {"ready": 100}

    def dump(command, *, cwd, env, **kwargs):
        assert command == [dest / "SquigMatch.exe"]
        assert env["SQUIGMATCH_NO_DEVICE_SCAN"] == "1"
        assert env["SQUIGMATCH_HOME"] == str(cwd)
        assert "-Xshare:dump" in env["JAVA_TOOL_OPTIONS"]
        cache.write_bytes(b"test")

    monkeypatch.setattr(archive, "exercise", exercise)
    monkeypatch.setattr(archive.subprocess, "run", dump)
    if fail:
        with pytest.raises(RuntimeError, match="test failure"):
            archive.prepare(src, dest)
        assert (dest / cfg).read_text() == original
    else:
        archive.prepare(src, dest)
        assert steps == ["train", "strict", "fallback", "cached"]
    assert cache.exists()
    assert (src / cfg).read_text() == original
    with pytest.raises(ValueError):
        archive.prepare(src, dest)
    with pytest.raises(ValueError):
        archive.prepare(src, src / "nested")


def test_icon_profile_balances_order_uses_fresh_homes_and_excludes_warmup(tmp_path, monkeypatch, capsys):
    import profile_icons as icons
    import csv
    full, reduced = tmp_path / "full", tmp_path / "reduced"
    visits = []
    monkeypatch.setattr(icons, "fingerprint", lambda folder, reduced: {})

    def exercise(folder, app, home, idle_seconds):
        assert not (home / "visited").exists()
        (home / "visited").touch()
        assert json.loads((home / "ui.json").read_text())["check_updates"] is False
        assert p.environment(home)["SQUIGMATCH_NO_DEVICE_SCAN"] == "1"
        visits.append((folder.name, idle_seconds))
        return {"ready": 100 if len(visits) <= 2 else 10, "private8": 42}

    monkeypatch.setattr(p, "run", exercise)
    out = tmp_path / "pairs.csv"
    icons.compare(full, reduced, out, pairs=4, idle_pairs=2)
    assert visits[2:6] == [("full", 8), ("reduced", 8), ("reduced", 8), ("full", 8)]
    assert visits[6:] == [("full", 25), ("reduced", 25), ("reduced", 25), ("full", 25)]
    with out.open() as stream:
        assert len(list(csv.DictReader(stream))) == 10
    assert "ready medians 10" in capsys.readouterr().out
